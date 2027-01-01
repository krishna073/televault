package com.krishna073.televault;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/** Foreground service held only while uploads are running (v1.0.11):
 *  without it Android could freeze/kill the process when the screen
 *  went off or the app went to background, and the queue silently
 *  stopped for an hour (1 Jan 2027). Shows one ongoing notification;
 *  tapping it opens the app. Stops itself when the queue finishes,
 *  is cancelled, or pauses at the daily limit. Wi-Fi-only and the
 *  daily limit are still enforced by the uploader itself. */
public final class UploadService extends Service {
    static final int NOTIFICATION_ID = 8;
    private static volatile boolean running = false;
    private static volatile String lastText = "Backing up…";
    private static long lastNotifyAt = 0;
    private PowerManager.WakeLock wakeLock;

    public static boolean isRunning() { return running; }

    /** Start (or update) the foreground notification. Safe to call
     *  from anywhere: if Android refuses a background foreground-
     *  service start, fall back to a plain ongoing notification so
     *  the upload is still visible, never crash. */
    public static void start(Context c, String text) {
        if (text != null && !text.isEmpty()) lastText = text;
        try {
            Intent i = new Intent(c, UploadService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Throwable t) {
            notifyPlain(c);
        }
    }

    /** Throttled progress text update while already running. */
    public static void update(Context c, String text) {
        if (!running || text == null || text.isEmpty()) return;
        long now = System.currentTimeMillis();
        if (text.equals(lastText) || now - lastNotifyAt < 2000) return;
        lastText = text;
        lastNotifyAt = now;
        try {
            NotificationManager nm = (NotificationManager)
                    c.getSystemService(Context.NOTIFICATION_SERVICE);
            ensureChannel(c, nm);
            nm.notify(NOTIFICATION_ID, buildNotification(c, text));
        } catch (Throwable ignored) {}
    }

    public static void stop(Context c) {
        try { c.stopService(new Intent(c, UploadService.class)); }
        catch (Throwable ignored) {}
        try {
            NotificationManager nm = (NotificationManager)
                    c.getSystemService(Context.NOTIFICATION_SERVICE);
            nm.cancel(NOTIFICATION_ID);
        } catch (Throwable ignored) {}
    }

    private static void notifyPlain(Context c) {
        try {
            NotificationManager nm = (NotificationManager)
                    c.getSystemService(Context.NOTIFICATION_SERVICE);
            ensureChannel(c, nm);
            nm.notify(NOTIFICATION_ID, buildNotification(c, lastText));
        } catch (Throwable ignored) {}
    }

    private static void ensureChannel(Context c, NotificationManager nm) {
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(
                    "backup", "Auto backup", NotificationManager.IMPORTANCE_LOW));
        }
    }

    static Notification buildNotification(Context c, String text) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(c, "backup") : new Notification.Builder(c);
        Intent open = new Intent(c, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent tap = PendingIntent.getActivity(c, 8, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        b.setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle("TELEVAULT")
                .setContentText(text)
                .setContentIntent(tap)
                .setOngoing(true)
                .setAutoCancel(false);
        return b.build();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        running = true;
        try {
            NotificationManager nm = (NotificationManager)
                    getSystemService(NOTIFICATION_SERVICE);
            ensureChannel(this, nm);
            Notification n = buildNotification(this, lastText);
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, n,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIFICATION_ID, n);
            }
        } catch (Throwable t) {
            // Never let the keep-alive mechanism crash the upload.
            notifyPlain(this);
        }
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                        "televault:upload");
                wakeLock.setReferenceCounted(false);
            }
            if (!wakeLock.isHeld()) wakeLock.acquire(6 * 60 * 60 * 1000L);
        } catch (Throwable ignored) {}
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        running = false;
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Throwable ignored) {}
        wakeLock = null;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
