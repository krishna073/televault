package com.krishna073.televault;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import org.drinkless.tdlib.TdApi;

/** Periodic auto backup. Respects the Wi-Fi-only setting (job network type +
 *  a runtime metered check, so mobile data is never used when Wi-Fi-only is on). */
public final class BackupJob extends JobService {
    private static final int JOB_ID = 4201;
    private Td td;
    private Uploader uploader;
    private boolean stopped = false;
    private int rounds = 0, totalOk = 0, totalFailed = 0;

    public static void schedule(Context c, Store store) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (!store.autoBackup()) { js.cancel(JOB_ID); return; }
        JobInfo.Builder b = new JobInfo.Builder(JOB_ID, new ComponentName(c, BackupJob.class))
                .setPeriodic(6 * 60 * 60 * 1000L)
                .setPersisted(true)
                .setRequiredNetworkType(store.wifiOnly()
                        ? JobInfo.NETWORK_TYPE_UNMETERED : JobInfo.NETWORK_TYPE_ANY);
        js.schedule(b.build());
    }

    @Override public boolean onStartJob(JobParameters params) {
      try {
        return onStartJobInner(params);
      } catch (Throwable t) {
        // Background work must never crash the process (v1.0.10).
        return false;
      }
    }

    private boolean onStartJobInner(JobParameters params) {
        stopped = false;
        Store store = new Store(this);
        // Safe mode / a launch that never reached Home: do not start
        // TDLib in the background either until Krishna reconnects.
        if (store.startupIncomplete()) return false;
        if (!store.autoBackup()) return false;
        if (store.dailyLimitReached()) return false; // periodic job retries tomorrow
        if (store.wifiOnly() && !AutoBackup.isUnmetered(this)) return false;
        // App already connected/uploading: a second TDLib client on the
        // same database can stall both. Next periodic run will catch up.
        if (Td.anyAlive() || Uploader.isAnyRunning()) return false;
        int slot = store.activeSlot();
        if (!store.hasCreds(slot) || !store.loggedIn(slot)) return false;
        notifyUser("TeleVault auto backup is running…", true);
        td = new Td(this, store, slot, new Td.Listener() {
            @Override public void onAuthState(TdApi.AuthorizationState s) {
                if (!(s instanceof TdApi.AuthorizationStateReady)
                        && !(s instanceof TdApi.AuthorizationStateWaitTdlibParameters)
                        && !(s instanceof TdApi.AuthorizationStateClosing)
                        && !(s instanceof TdApi.AuthorizationStateClosed)) {
                    finish(params); // needs interactive login; do not spin in background
                }
            }
            @Override public void onReady(long chatId) {
                // Reconnect (v1.0.11) fires onReady again: the running
                // uploader resumes itself, never create a second queue.
                if (uploader != null && uploader.running) return;
                uploader = new Uploader(BackupJob.this, td, store, new Uploader.Listener() {
                    @Override public void onProgress(String text, int pct, int d, int t) {
                        notifyUser(text, true);
                    }
                    @Override public void onPausedDailyLimit() {
                        notifyUser("Daily limit reached — resumes tomorrow.", false);
                        finish(params);
                    }
                    @Override public void onFinished(int ok, int failed, boolean cancelled) {
                        totalOk += ok; totalFailed += failed;
                        // A batch can end before today's allowance does
                        // (200 MB copy budget queues in chunks): rescan
                        // and keep going, bounded, until the limit or a
                        // scan finds nothing left.
                        if (!cancelled && rounds < 10 && !store.dailyLimitReached()
                                && !(store.wifiOnly() && !AutoBackup.isUnmetered(BackupJob.this))) {
                            rounds++;
                            // Persisted queue first (v1.0.13); scan refills after.
                try { uploader.restorePersistedQueue(); }
                catch (Throwable ignored) {}
                if (uploader.pending() > 0) uploader.start();
                else scanAndStart(params, store);
                            return;
                        }
                        if (totalOk > 0 || totalFailed > 0)
                            notifyUser("TeleVault: " + totalOk + " file(s) backed up"
                                    + (totalFailed > 0
                                            ? ", " + totalFailed + " need attention." : "."),
                                    false);
                        // Hidden index catches up after the batch
                        // (throttled; not counted in the daily limit).
                        if (totalOk > 0 && !cancelled && ChannelIndexSync.maybeSync(
                                BackupJob.this, td, store, () -> finish(params))) {
                            // Safety: never hold the job open forever.
                            new android.os.Handler(getMainLooper()).postDelayed(
                                    () -> finish(params), 90_000);
                        } else {
                            finish(params);
                        }
                    }
                });
                scanAndStart(params, store);
            }
            @Override public void onChannelProblem(String m) { finish(params); }
            @Override public void onUpdate(TdApi.Update u) {
                if (uploader != null) uploader.handleUpdate(u);
                ChannelIndexSync.handleUpdate(td, store, u);
            }
            @Override public void onError(String m) { finish(params); }
        });
        td.start();
        return true;
    }

    private void runOnUi(Runnable r) { new android.os.Handler(getMainLooper()).post(r); }

    /** Scan phone folders and start uploading whatever fits today's
     *  remaining allowance. When a rescan finds nothing left to queue,
     *  the job ends with an honest completion notification. */
    private void scanAndStart(JobParameters params, Store store) {
        new Thread(() -> {
            AutoBackup.ScanResult r;
            try {
                r = AutoBackup.queueNewMedia(BackupJob.this, store, uploader, 100);
            } catch (Exception e) {
                // Background scan failure: honest note, clean finish,
                // never a crash (v1.0.9).
                String error = e.getClass().getSimpleName()
                        + (e.getMessage() == null ? "" : ": " + e.getMessage());
                store.setLastAutoScan(System.currentTimeMillis() / 1000);
                store.saveLastScan(0, 0, 0, 0, error);
                notifyUser("TeleVault auto backup check failed: " + error, false);
                finish(params);
                return;
            }
            if (r.queued == 0) {
                if (!r.error.isEmpty())
                    notifyUser("TeleVault auto backup: " + r.message(), false);
                else if (totalOk > 0 || totalFailed > 0)
                    notifyUser("TeleVault: " + totalOk + " file(s) backed up"
                            + (totalFailed > 0
                                    ? ", " + totalFailed + " need attention." : "."),
                            false);
                if (totalOk > 0 && ChannelIndexSync.maybeSync(
                        BackupJob.this, td, store, () -> finish(params))) {
                    new android.os.Handler(getMainLooper()).postDelayed(
                            () -> finish(params), 90_000);
                } else {
                    finish(params);
                }
            } else runOnUi(() -> uploader.start());
        }).start();
    }

    private boolean finished = false;
    private void finish(JobParameters params) {
        if (finished) return;
        finished = true;
        if (td != null) { td.close(); td = null; }
        jobFinished(params, false);
    }

    @Override public boolean onStopJob(JobParameters params) {
        stopped = true;
        if (uploader != null && uploader.running) uploader.cancel();
        if (td != null) { td.close(); td = null; }
        return true; // retry later
    }

    /** Notification with a tap action that opens the app (bringing the
     *  existing task to front). Progress is ongoing; completion/failure
     *  is not, and dismisses on tap. */
    static Notification buildNotification(Context c, String text, boolean ongoing) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(c, "backup") : new Notification.Builder(c);
        Intent open = new Intent(c, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent tap = PendingIntent.getActivity(c, 7, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        b.setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle("TELEVAULT")
                .setContentText(text)
                .setContentIntent(tap)
                .setOngoing(ongoing)
                .setAutoCancel(!ongoing);
        return b.build();
    }

    private void notifyUser(String text, boolean ongoing) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel(
                        "backup", "Auto backup", NotificationManager.IMPORTANCE_LOW));
            }
            nm.notify(7, buildNotification(this, text, ongoing));
        } catch (Exception ignored) {}
    }
}
