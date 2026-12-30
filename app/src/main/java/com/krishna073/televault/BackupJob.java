package com.krishna073.televault;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;

import org.drinkless.tdlib.TdApi;

/** Periodic auto backup. Respects the Wi-Fi-only setting (job network type +
 *  a runtime metered check, so mobile data is never used when Wi-Fi-only is on). */
public final class BackupJob extends JobService {
    private static final int JOB_ID = 4201;
    private Td td;
    private Uploader uploader;
    private boolean stopped = false;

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
        stopped = false;
        Store store = new Store(this);
        if (!store.autoBackup()) return false;
        if (store.dailyLimitReached()) return false; // periodic job retries tomorrow
        if (store.wifiOnly() && !AutoBackup.isUnmetered(this)) return false;
        // App already connected/uploading: a second TDLib client on the
        // same database can stall both. Next periodic run will catch up.
        if (Td.anyAlive() || Uploader.isAnyRunning()) return false;
        int slot = store.activeSlot();
        if (!store.hasCreds(slot) || !store.loggedIn(slot)) return false;
        notifyUser("TeleVault auto backup is running…");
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
                uploader = new Uploader(BackupJob.this, td, store, new Uploader.Listener() {
                    @Override public void onProgress(String text, int pct, int d, int t) {
                        notifyUser(text);
                    }
                    @Override public void onPausedDailyLimit() {
                        notifyUser("Daily limit reached — resumes tomorrow.");
                        finish(params);
                    }
                    @Override public void onFinished(int ok, int failed, boolean cancelled) {
                        if (ok > 0) notifyUser("TeleVault: " + ok + " file(s) backed up.");
                        // Hidden index catches up after the batch
                        // (throttled; not counted in the daily limit).
                        if (ok > 0 && !cancelled && ChannelIndexSync.maybeSync(
                                BackupJob.this, td, store, () -> finish(params))) {
                            // Safety: never hold the job open forever.
                            new android.os.Handler(getMainLooper()).postDelayed(
                                    () -> finish(params), 90_000);
                        } else {
                            finish(params);
                        }
                    }
                });
                new Thread(() -> {
                    AutoBackup.ScanResult r =
                            AutoBackup.queueNewMedia(BackupJob.this, store, uploader, 100);
                    if (r.queued == 0) {
                        if (!r.error.isEmpty()) notifyUser("TeleVault auto backup: " + r.message());
                        finish(params);
                    } else runOnUi(() -> uploader.start());
                }).start();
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

    private void notifyUser(String text) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel(
                        "backup", "Auto backup", NotificationManager.IMPORTANCE_LOW));
            }
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, "backup") : new Notification.Builder(this);
            b.setSmallIcon(android.R.drawable.stat_sys_upload)
                    .setContentTitle("TELEVAULT")
                    .setContentText(text)
                    .setOngoing(true);
            nm.notify(7, b.build());
        } catch (Exception ignored) {}
    }
}
