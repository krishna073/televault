package com.krishna073.televault;

import org.drinkless.tdlib.TdApi;

import java.io.File;
import java.util.ArrayDeque;
import java.util.Queue;

/** Sequential upload queue: one file at a time, progress + cancel. */
public final class Uploader {
    public static final class Job {
        public File file;
        public String name;
        public String folder;
        public String mediaKey;     // auto-backup dedupe key, may be null
        public boolean deleteAfter;
        public String hash;         // SHA-256 hex if computed during copy
        public long sourceId;       // MediaStore id if any
        public String sourcePath;   // source uri/path if known
        public int stallRetries;    // times the watchdog moved past this job
        public Job(File file, String name, String folder) {
            this.file = file; this.name = name; this.folder = folder;
        }
    }
    public interface Listener {
        void onProgress(String text, int percent, int doneCount, int totalCount);
        void onFinished(int ok, int failed, boolean cancelled);
        default void onPausedDailyLimit() {}
        /** One file settled (uploaded, failed or skipped): counts and lists
         *  update live from this, without waiting for a channel refresh.
         *  size/messageId/fileId are captured before cleanup. */
        default void onJobSettled(boolean success, Job job, long size,
                                  long messageId, int fileId) {}
    }

    private final android.content.Context ctx;
    private final Td td;
    private final Store store;
    private final Listener listener;
    private final ArrayDeque<Job> queue = new ArrayDeque<>();
    /** Guards every queue access: scan threads add jobs while the main
     *  thread polls them (v1.0.9 crash fix — unsynchronised deque
     *  access from two threads can corrupt the queue or crash). */
    private final Object queueLock = new Object();
    private final android.os.Handler handler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    public boolean pausedDailyLimit = false;
    private volatile Job current;
    private long currentMessageId = 0;
    private int currentFileId = 0;
    private int total = 0, ok = 0, failed = 0;
    private boolean cancelled = false;
    public volatile boolean running = false;
    // Stall watchdog state for the current job.
    private long lastProgressAt = 0;
    private String currentFailReason = "";
    private long lastUploaded = 0;
    private int generation = 0; // invalidates late callbacks after a stall retry
    private final Runnable watchdog = this::checkStall;
    // Connection watchdog (v1.0.11): consecutive stalls with no
    // progress/success between them mean the connection is dead.
    private int consecutiveStalls = 0;
    private long stallSinceAt = 0;      // first no-progress moment
    private long waitingSinceAt = 0;    // waiting for reconnect auth
    // Bounded recovery ladder (v1.0.12): soft probe -> proper
    // close-then-open restart -> honest pause with periodic retry.
    // v1.0.11's reconnect wedged forever; this must never do that.
    private int recoveryAttempt = 0;
    private boolean recovering = false;
    private String recoveryPhase = "";
    private boolean pausedConnection = false;
    private boolean pausedWifi = false;
    private boolean recoveryTickerRunning = false;
    /** A stalled file's pending Telegram message, to reconcile
     *  before resending so recovery cannot create a duplicate. */
    private long pendingCleanupMessageId = 0;
    private long pendingCleanupChatId = 0;
    private Job pendingCleanupJob = null;
    private android.net.ConnectivityManager.NetworkCallback networkCallback;

    // Listener callbacks must never kill the queue: an exception in
    // UI/notification code once left running=true with nothing ever
    // starting again (v1.0.11). Every callback goes through these.
    private void safeProgress(String text, int pct, int done, int totalCount) {
        UploadService.update(ctx, text);
        try { listener.onProgress(text, pct, done, totalCount); }
        catch (Throwable ignored) {}
    }
    private void safeSettled(boolean success, Job job, long size,
                             long messageId, int fileId) {
        try { listener.onJobSettled(success, job, size, messageId, fileId); }
        catch (Throwable ignored) {}
    }
    private void safeFinished(int okCount, int failedCount, boolean wasCancelled) {
        try { listener.onFinished(okCount, failedCount, wasCancelled); }
        catch (Throwable ignored) {}
    }
    private void safePaused() {
        try { listener.onPausedDailyLimit(); } catch (Throwable ignored) {}
    }
    private void noteProgressMade() {
        consecutiveStalls = 0;
        stallSinceAt = 0;
        recoveryAttempt = 0;
    }

    private boolean wifiBlocks() {
        return Meta.wifiOnlyBlocks(store.wifiOnly(),
                AutoBackup.isUnmetered(ctx));
    }

    private void recoveryStatus() {
        long elapsed = stallSinceAt > 0
                ? System.currentTimeMillis() - stallSinceAt : 0;
        safeProgress(Meta.reconnectStatusText(
                recoveryAttempt, recoveryPhase, elapsed),
                0, ok + failed, total);
    }

    /** Watch network switches while the queue runs: tell TDLib the
     *  new network kind at once, and resume promptly when Wi-Fi
     *  returns during a Wi-Fi-only pause (v1.0.12). */
    private void registerNetworkCallback() {
        if (networkCallback != null) return;
        try {
            android.net.ConnectivityManager cm =
                    (android.net.ConnectivityManager) ctx.getSystemService(
                            android.content.Context.CONNECTIVITY_SERVICE);
            networkCallback =
                    new android.net.ConnectivityManager.NetworkCallback() {
                        @Override public void onAvailable(
                                android.net.Network n) { onNetworkChanged(); }
                        @Override public void onLost(
                                android.net.Network n) { onNetworkChanged(); }
                        @Override public void onCapabilitiesChanged(
                                android.net.Network n,
                                android.net.NetworkCapabilities c) {
                            onNetworkChanged();
                        }
                    };
            cm.registerDefaultNetworkCallback(networkCallback);
        } catch (Throwable ignored) { networkCallback = null; }
    }

    private void onNetworkChanged() {
        handler.post(() -> {
            if (td != null) td.setNetworkType(AutoBackup.networkKind(ctx));
            if (running && !cancelled && pausedWifi && !wifiBlocks()) {
                pausedWifi = false;
                if (recoveryAttempt > 0) beginRecovery();
                else next();
            }
        });
    }

    private void unregisterNetworkCallback() {
        if (networkCallback == null) return;
        try {
            android.net.ConnectivityManager cm =
                    (android.net.ConnectivityManager) ctx.getSystemService(
                            android.content.Context.CONNECTIVITY_SERVICE);
            cm.unregisterNetworkCallback(networkCallback);
        } catch (Throwable ignored) {}
        networkCallback = null;
    }

    // One upload queue at a time in this process: the periodic BackupJob
    // and the in-app uploader must never run side by side (two TDLib
    // clients on one database, duplicate queueing, copy-cache clashes).
    private static volatile Uploader activeUploader = null;
    public static boolean isOtherRunning(Uploader me) {
        return activeUploader != null && activeUploader != me
                && activeUploader.running;
    }
    public static boolean isAnyRunning() {
        return activeUploader != null && activeUploader.running;
    }

    public Uploader(android.content.Context ctx, Td td, Store store, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.td = td; this.store = store; this.listener = listener;
    }

    public void add(Job j) {
        synchronized (queueLock) { queue.add(j); }
        total++;
        persistQueue();
    }

    /** Snapshot current + queued jobs to the store, so app death
     *  loses nothing (v1.0.13). One writer at a time via queueLock
     *  ordering of the snapshot itself. */
    void persistQueue() {
        try {
            java.util.List<String> lines = new java.util.ArrayList<>();
            Job cur = current;
            if (cur != null) lines.add(encodeJob(cur));
            synchronized (queueLock) {
                for (Job j : queue) lines.add(encodeJob(j));
            }
            store.saveQueueLines(lines);
        } catch (Throwable ignored) {}
    }

    private static String encodeJob(Job j) {
        return Meta.encodeQueueJob(
                j.file == null ? "" : j.file.getAbsolutePath(),
                j.name, j.folder, j.mediaKey, j.hash, j.sourceId,
                j.sourcePath, j.deleteAfter);
    }

    /** Restore the persisted queue after app death. Copies that no
     *  longer exist, and files already in the vault index (sent
     *  before death but never settled), are dropped — never a
     *  duplicate upload. Returns how many jobs came back. */
    public int restorePersistedQueue() {
        int restored = 0;
        try {
            java.util.Set<String> index = store.indexKeys();
            java.util.Set<String> have = pendingMediaKeys();
            for (String line : store.queueLines()) {
                String[] d = Meta.decodeQueueJob(line);
                if (d == null) continue;
                java.io.File f = new java.io.File(d[0]);
                if (!f.exists()) continue;
                if (index.contains(Meta.dedupeKey(d[1], f.length())))
                    continue;
                if (!d[3].isEmpty() && have.contains(d[3])) continue;
                Job j = new Job(f, d[1], d[2]);
                j.mediaKey = d[3].isEmpty() ? null : d[3];
                j.hash = d[4].isEmpty() ? null : d[4];
                try { j.sourceId = Long.parseLong(d[5]); }
                catch (Exception ignored) {}
                j.sourcePath = d[6].isEmpty() ? null : d[6];
                j.deleteAfter = "1".equals(d[7]);
                synchronized (queueLock) { queue.add(j); }
                total++;
                restored++;
                if (j.mediaKey != null) have.add(j.mediaKey);
            }
            persistQueue();
        } catch (Throwable ignored) {}
        return restored;
    }
    public int pending() {
        synchronized (queueLock) {
            return queue.size() + (current != null ? 1 : 0);
        }
    }
    private boolean queueEmpty() {
        synchronized (queueLock) { return queue.isEmpty(); }
    }

    /** Media keys already queued/uploading, so a fresh scan never queues
     *  the same phone file twice while it waits its turn. */
    public java.util.Set<String> pendingMediaKeys() {
        java.util.Set<String> keys = new java.util.HashSet<>();
        Job cur = current;
        if (cur != null && cur.mediaKey != null) keys.add(cur.mediaKey);
        synchronized (queueLock) {
            for (Job j : queue) if (j.mediaKey != null) keys.add(j.mediaKey);
        }
        return keys;
    }

    public void start() {
        if (running && !pausedDailyLimit && !pausedConnection) return;
        activeUploader = this;
        running = true;
        cancelled = false;
        pausedDailyLimit = false;
        if (pausedConnection) {
            // Manual/start again after an honest pause: fresh ladder.
            pausedConnection = false;
            recoveryAttempt = 0;
        }
        if (td != null) td.setNetworkType(AutoBackup.networkKind(ctx));
        registerNetworkCallback();
        // Keep the process alive with the screen off / app in
        // background while the queue runs (v1.0.11).
        UploadService.start(ctx, "Backing up…");
        next();
    }

    /** A paused uploader with an empty queue stays running=true;
     *  when a scan refills the queue, start() would early-return
     *  and the new files would never move. Kick it (v1.0.13). */
    public void kickIfIdle() {
        if (!running || cancelled || recovering) return;
        if (current != null || queueEmpty()) return;
        if (pausedConnection || pausedDailyLimit) { start(); return; }
        handler.post(this::next);
    }

    public void cancel() {
        cancelled = true;
        pausedDailyLimit = false;
        pausedConnection = false;
        pausedWifi = false;
        recovering = false;
        unregisterNetworkCallback();
        generation++;
        handler.removeCallbacksAndMessages(null);
        synchronized (queueLock) { queue.clear(); }
        if (current != null && currentMessageId != 0) {
            td.send(new TdApi.DeleteMessages(td.chatId, new long[]{currentMessageId}, true), r -> {});
        }
        finishCurrent(false, true);
    }

    private void next() {
        if (cancelled) { finish(); return; }
        // Recovery ladder in flight: callbacks drive the steps; this
        // ticker only keeps the honest status/elapsed fresh.
        if (recovering) {
            recoveryStatus();
            if (!recoveryTickerRunning) {
                recoveryTickerRunning = true;
                handler.postDelayed(() -> {
                    recoveryTickerRunning = false;
                    if (running && !cancelled) next();
                }, 5_000);
            }
            return;
        }
        if (pausedConnection) {
            safeProgress(Meta.CONNECTION_PAUSED_TEXT, 0, ok + failed, total);
            return; // periodic retry timer resumes the ladder
        }
        // Wi-Fi-only: a switch to mobile data pauses uploads honestly
        // instead of silently spending Krishna's mobile data.
        if (!queueEmpty() && wifiBlocks()) {
            pausedWifi = true;
            safeProgress(Meta.WIFI_PAUSED_TEXT, 0, ok + failed, total);
            handler.postDelayed(() -> { if (running && !cancelled) next(); },
                    15_000);
            return;
        }
        if (pausedWifi) {
            pausedWifi = false;
            if (td != null) td.setNetworkType(AutoBackup.networkKind(ctx));
            if (recoveryAttempt > 0) { beginRecovery(); return; }
        }
        // After a connection restart, auth/channel take a few seconds:
        // wait honestly instead of failing files into Needs attention.
        // Waiting over a minute with files queued means the connection
        // is not coming back by itself: enter the recovery ladder.
        if (td != null && !queueEmpty() && (!td.ready || td.chatId == 0)) {
            long now = System.currentTimeMillis();
            if (waitingSinceAt == 0) waitingSinceAt = now;
            long waited = now - waitingSinceAt;
            if (stallSinceAt == 0) stallSinceAt = waitingSinceAt;
            if (waited > 60_000) { beginRecovery(); return; }
            safeProgress(Meta.reconnectStatusText(
                    Math.max(1, recoveryAttempt), "waiting for Telegram",
                    now - stallSinceAt), 0, ok + failed, total);
            handler.postDelayed(() -> { if (running && !cancelled) next(); },
                    5_000);
            return;
        }
        waitingSinceAt = 0;
        if (!queueEmpty() && store.dailyLimitReached()) {
            pausedDailyLimit = true;
            UploadService.stop(ctx); // resumes tomorrow / next job run
            safeProgress("Daily limit reached — resumes tomorrow. Today: "
                    + store.todayCount() + " / " + store.dailyLimit(),
                    100, ok + failed, total);
            safePaused();
            long delay = Meta.millisUntilTomorrow(System.currentTimeMillis());
            handler.postDelayed(() -> { if (running && pausedDailyLimit) start(); }, delay);
            return;
        }
        synchronized (queueLock) { current = queue.poll(); }
        if (current == null) { finish(); return; }
        currentMessageId = 0; currentFileId = 0;
        if (current.file == null || !current.file.exists()) {
            failed++;
            store.recordFailed(current.name, current.folder, 0,
                    "File could not be read", current.mediaKey, current.sourcePath);
            Job bad = current; current = null;
            safeSettled(false, bad, 0, 0, 0);
            cleanup(bad); next(); return;
        }
        if (Meta.tooBig(current.file.length())) {
            failed++;
            store.recordFailed(current.name, current.folder, current.file.length(),
                    "Over the 2 GB limit", current.mediaKey, current.sourcePath);
            safeProgress(Meta.shortName(current.name, 42) + " is over the 2 GB limit and was skipped.", 0, ok + failed, total);
            Job big = current; long bigSize = big.file.length(); current = null;
            safeSettled(false, big, bigSize, 0, 0);
            cleanup(big); next(); return;
        }
        // A stalled attempt may have left a pending Telegram message.
        // Reconcile it before resending so recovery never duplicates
        // a file in the channel (v1.0.12).
        if (pendingCleanupMessageId != 0
                && pendingCleanupJob == current) {
            reconcilePending(current);
            return;
        }
        if (pendingCleanupMessageId != 0) {
            // Belongs to a file already skipped to Needs attention:
            // its delete was already attempted; never settle this
            // different job against that old message.
            pendingCleanupMessageId = 0;
            pendingCleanupChatId = 0;
            pendingCleanupJob = null;
        }
        sendJob(current);
    }

    private void sendJob(Job toSend) {
        current = toSend;
        safeProgress("Uploading " + Meta.shortName(current.name, 42)
                + " (" + Meta.humanSize(current.file.length()) + ") …",
                0, ok + failed, total);
        lastProgressAt = System.currentTimeMillis();
        lastUploaded = 0;
        final int gen = ++generation;
        final Job job = current; // same job, captured for stale checks
        handler.removeCallbacks(watchdog);
        handler.postDelayed(watchdog, 15_000);
        TdApi.InputMessageDocument doc = new TdApi.InputMessageDocument(
                new TdApi.InputDocument(new TdApi.InputFileLocal(current.file.getAbsolutePath()), null, false),
                new TdApi.FormattedText(Meta.makeCaption(current.folder, current.name, current.hash, current.sourceId), new TdApi.TextEntity[0]));
        td.send(new TdApi.SendMessage(td.chatId, null, null, null, null, doc), r -> {
            if (gen != generation || current != job) return; // stale after stall retry
            if (r instanceof TdApi.Message) {
                TdApi.Message m = (TdApi.Message) r;
                currentMessageId = m.id;
                Td.Item it = Td.parseMessage(m);
                if (it != null) currentFileId = it.fileId;
                if (m.sendingState == null) finishCurrent(true, false); // already sent
            } else if (r instanceof TdApi.Error) {
                int wait = Meta.floodWaitSeconds(((TdApi.Error) r).message);
                if (wait > 0) pauseForFlood(wait);
                else {
                    currentFailReason = Meta.friendlyError(((TdApi.Error) r).message);
                    safeProgress("Could not upload " + Meta.shortName(current.name, 42) + ": "
                            + currentFailReason, 0, ok + failed, total);
                    finishCurrent(false, false);
                }
            }
        });
    }

    // ---- Connection recovery ladder (v1.0.12) ----
    // Attempt 1: soft — tell TDLib the current network and probe with
    // a real request. Attempts 2-3: proper close-then-open restart,
    // verified by probe before uploads resume. After that: honest
    // pause, files stay queued, periodic retry. Never an infinite
    // "reconnecting…" again.
    private void beginRecovery() {
        if (recovering || cancelled || !running) return;
        if (queueEmpty() && current == null) return;
        if (wifiBlocks()) {
            pausedWifi = true;
            safeProgress(Meta.WIFI_PAUSED_TEXT, 0, ok + failed, total);
            handler.postDelayed(() -> { if (running && !cancelled) next(); },
                    15_000);
            return;
        }
        recoveryAttempt++;
        int action = Meta.recoveryAction(recoveryAttempt);
        if (action == Meta.RECOVERY_PAUSE) { pauseConnection(); return; }
        recovering = true;
        if (stallSinceAt == 0) stallSinceAt = System.currentTimeMillis();
        if (td != null) td.setNetworkType(AutoBackup.networkKind(ctx));
        if (action == Meta.RECOVERY_SOFT) {
            recoveryPhase = "checking connection";
            recoveryStatus();
            if (td == null) { recovering = false; beginRecovery(); return; }
            td.probe(Meta.PROBE_TIMEOUT_MS,
                    () -> { if (recovering) recoveryVerified(); },
                    () -> { if (recovering) { recovering = false; beginRecovery(); } });
        } else {
            recoveryPhase = "restarting connection";
            recoveryStatus();
            if (td == null) { recovering = false; beginRecovery(); return; }
            td.reconnect(() -> {
                if (!recovering) return;
                recoveryPhase = "waiting for Telegram";
                recoveryStatus();
                waitReadyThenProbe();
            });
        }
        handler.postDelayed(() -> { if (running && !cancelled) next(); }, 5_000);
    }

    private void waitReadyThenProbe() {
        final boolean[] done = {false};
        Runnable[] poll = new Runnable[1];
        poll[0] = () -> {
            if (done[0] || !recovering || cancelled || !running) return;
            if (td != null && td.ready && td.chatId != 0) {
                done[0] = true;
                recoveryPhase = "checking connection";
                recoveryStatus();
                td.probe(Meta.PROBE_TIMEOUT_MS,
                        () -> { if (recovering) recoveryVerified(); },
                        () -> { if (recovering) { recovering = false; beginRecovery(); } });
                return;
            }
            recoveryStatus();
            handler.postDelayed(poll[0], 2_000);
        };
        handler.postDelayed(poll[0], 2_000);
        handler.postDelayed(() -> {
            if (done[0] || !recovering) return;
            done[0] = true;
            recovering = false;
            beginRecovery();
        }, Meta.RESTART_READY_TIMEOUT_MS);
    }

    private void recoveryVerified() {
        recovering = false;
        recoveryAttempt = 0;
        consecutiveStalls = 0;
        stallSinceAt = 0;
        waitingSinceAt = 0;
        safeProgress("Connection restored — resuming uploads.",
                0, ok + failed, total);
        handler.postDelayed(() -> { if (running && !cancelled) next(); }, 1_000);
    }

    private void pauseConnection() {
        recovering = false;
        pausedConnection = true;
        safeProgress(Meta.CONNECTION_PAUSED_TEXT, 0, ok + failed, total);
        UploadService.stop(ctx); // nothing uploading; save battery
        handler.postDelayed(() -> {
            if (running && !cancelled && pausedConnection) {
                pausedConnection = false;
                recoveryAttempt = 0;
                UploadService.start(ctx, Meta.CONNECTION_PAUSED_TEXT);
                beginRecovery();
            }
        }, Meta.RECOVERY_PAUSE_RETRY_MS);
    }

    /** Before resending a stalled file, check its old pending
     *  message: if it actually sent during the outage, settle the
     *  job as success without resending; otherwise delete the
     *  pending copy first. Bounded by timeouts so a dead connection
     *  cannot wedge the queue here either. */
    private void reconcilePending(Job job) {
        final long mid = pendingCleanupMessageId;
        final long cid = pendingCleanupChatId != 0
                ? pendingCleanupChatId : td.chatId;
        final boolean[] done = {false};
        Runnable proceed = () -> {
            if (done[0]) return;
            done[0] = true;
            pendingCleanupMessageId = 0;
            pendingCleanupChatId = 0;
            pendingCleanupJob = null;
            if (running && !cancelled && current == job) sendJob(job);
        };
        handler.postDelayed(proceed, 15_000);
        td.send(new TdApi.GetMessage(cid, mid), r -> {
            if (done[0]) return;
            if (r instanceof TdApi.Message
                    && ((TdApi.Message) r).sendingState == null) {
                // It really sent: count it, never resend a duplicate.
                done[0] = true;
                pendingCleanupMessageId = 0;
                pendingCleanupChatId = 0;
                pendingCleanupJob = null;
                current = job;
                currentMessageId = ((TdApi.Message) r).id;
                Td.Item it = Td.parseMessage((TdApi.Message) r);
                if (it != null) currentFileId = it.fileId;
                finishCurrent(true, false);
                return;
            }
            // Pending/failed/not found: remove it, then resend fresh.
            td.send(new TdApi.DeleteMessages(cid, new long[]{mid}, true),
                    r2 -> proceed.run());
            handler.postDelayed(proceed, 5_000);
        });
    }

    public void handleUpdate(TdApi.Update u) {
        if (!running || current == null) return;
        if (u instanceof TdApi.UpdateMessageSendSucceeded) {
            TdApi.UpdateMessageSendSucceeded s = (TdApi.UpdateMessageSendSucceeded) u;
            if (s.oldMessageId == currentMessageId) {
                if (s.message != null) { currentMessageId = s.message.id;
                    Td.Item it = Td.parseMessage(s.message);
                    if (it != null) currentFileId = it.fileId; }
                finishCurrent(true, false);
            }
        } else if (u instanceof TdApi.UpdateMessageSendFailed) {
            TdApi.UpdateMessageSendFailed s = (TdApi.UpdateMessageSendFailed) u;
            if (s.oldMessageId == currentMessageId) {
                int wait = Meta.floodWaitSeconds(s.error == null ? "" : s.error.message);
                if (wait > 0) pauseForFlood(wait);
                else {
                    currentFailReason = Meta.friendlyError(
                            s.error == null ? "" : s.error.message);
                    safeProgress("Upload failed for " + Meta.shortName(current.name, 42) + ": "
                            + currentFailReason, 0, ok + failed, total);
                    finishCurrent(false, false);
                }
            }
        } else if (u instanceof TdApi.UpdateFile) {
            TdApi.File f = ((TdApi.UpdateFile) u).file;
            // Match by file id, local path, or active same-size upload —
            // otherwise progress sits at 0% while the upload moves.
            boolean mine = current.file != null && Meta.progressMatches(
                    f.id, currentFileId,
                    f.local == null ? null : f.local.path,
                    current.file.getAbsolutePath(),
                    f.remote != null && f.remote.isUploadingActive,
                    Td.sizeOf(f), current.file.length());
            if (mine && f.remote != null && current.file != null) {
                currentFileId = f.id;
                long size = current.file.length();
                if (f.remote.uploadedSize > lastUploaded) {
                    lastUploaded = f.remote.uploadedSize;
                    lastProgressAt = System.currentTimeMillis();
                    noteProgressMade();
                }
                int pct = size > 0 ? (int) Math.min(99, f.remote.uploadedSize * 100 / size) : 0;
                safeProgress("Uploading " + Meta.shortName(current.name, 42) + " — " + pct + "% ("
                        + Meta.humanSize(f.remote.uploadedSize) + " of " + Meta.humanSize(size) + ")",
                        pct, ok + failed, total);
            }
        }
    }

    /** Every 15s while a job is sending: honest waiting status after 60s
     *  without progress, bounded retry/skip after 180s. */
    private void checkStall() {
        if (!running || current == null || cancelled) return;
        // Network switched to mobile data mid-upload with Wi-Fi-only
        // on: pause this file honestly instead of spending mobile
        // data or stalling silently (v1.0.12).
        if (wifiBlocks()) { pauseForWifi(); return; }
        // Actively poll TDLib for progress: if UpdateFile events were
        // missed or matched to another id, this still moves the %.
        if (currentFileId != 0) {
            final Job job = current;
            td.send(new TdApi.GetFile(currentFileId), r -> {
                if (current != job || !(r instanceof TdApi.File)) return;
                TdApi.File f = (TdApi.File) r;
                if (f.remote != null && f.remote.uploadedSize > lastUploaded) {
                    lastUploaded = f.remote.uploadedSize;
                    lastProgressAt = System.currentTimeMillis();
                    noteProgressMade();
                    long size = job.file == null ? 0 : job.file.length();
                    int pct = size > 0
                            ? (int) Math.min(99, lastUploaded * 100 / size) : 0;
                    safeProgress("Uploading " + Meta.shortName(job.name, 42)
                            + " — " + pct + "% (" + Meta.humanSize(lastUploaded)
                            + " of " + Meta.humanSize(size) + ")",
                            pct, ok + failed, total);
                }
            });
        }
        long now = System.currentTimeMillis();
        long size0 = current.file == null ? -1 : current.file.length();
        int state = Meta.stallState(lastProgressAt, now, size0);
        if (state == 2) { stallRetry(); return; }
        if (state == 1) {
            long size = current.file == null ? 0 : current.file.length();
            int pct = size > 0 ? (int) Math.min(99, lastUploaded * 100 / size) : 0;
            safeProgress("Waiting for Telegram… "
                    + Meta.shortName(current.name, 42)
                    + " (" + Meta.humanSize(size) + ") — " + pct
                    + "%, no progress for " + ((now - lastProgressAt) / 1000)
                    + "s. Will retry automatically.",
                    pct, ok + failed, total);
        }
        handler.postDelayed(watchdog, 15_000);
    }

    /** Remember a stalled attempt's pending message and try to
     *  delete it now; if the delete cannot be confirmed (dead
     *  connection), reconcilePending() settles it before resend. */
    private void recordPendingCleanup() {
        if (currentMessageId == 0) return;
        final long mid = currentMessageId;
        pendingCleanupMessageId = mid;
        pendingCleanupChatId = td.chatId;
        pendingCleanupJob = current;
        td.send(new TdApi.DeleteMessages(td.chatId,
                new long[]{mid}, true), r -> {
            if (r instanceof TdApi.Ok && pendingCleanupMessageId == mid) {
                pendingCleanupMessageId = 0;
                pendingCleanupChatId = 0;
                pendingCleanupJob = null;
            }
        });
    }

    /** Wi-Fi dropped to mobile data mid-upload, Wi-Fi-only on: put
     *  the file back at the front and pause honestly until Wi-Fi
     *  returns. The pending message is reconciled before resend. */
    private void pauseForWifi() {
        Job job = current;
        if (job == null) return;
        generation++;
        handler.removeCallbacks(watchdog);
        recordPendingCleanup();
        current = null;
        currentMessageId = 0; currentFileId = 0;
        synchronized (queueLock) { queue.addFirst(job); }
        pausedWifi = true;
        safeProgress(Meta.WIFI_PAUSED_TEXT, 0, ok + failed, total);
        handler.postDelayed(() -> { if (running && !cancelled) next(); },
                15_000);
    }

    private void stallRetry() {
        Job job = current;
        if (job == null) return;
        generation++; // late callbacks for this attempt are now stale
        handler.removeCallbacks(watchdog);
        recordPendingCleanup();
        current = null;
        currentMessageId = 0; currentFileId = 0;
        // Connection watchdog: several files in a row with zero
        // progress means the connection is dead, not the files.
        // Enter the bounded recovery ladder and put this file back
        // at the front without counting the stall against it.
        consecutiveStalls++;
        if (stallSinceAt == 0) stallSinceAt = lastProgressAt;
        if (consecutiveStalls >= Meta.CONNECTION_DEAD_STALLS) {
            consecutiveStalls = 0;
            synchronized (queueLock) { queue.addFirst(job); }
            beginRecovery();
            return;
        }
        job.stallRetries++;
        if (Meta.stallAction(job.stallRetries - 1) == 2) {
            failed++;
            safeProgress("Skipped " + Meta.shortName(job.name, 42)
                    + " \u2014 no upload progress after retries. "
                    + "It will be tried again on the next backup.",
                    0, ok + failed, total);
            store.recordFailed(job.name, job.folder,
                    job.file == null ? 0 : job.file.length(),
                    "Upload stalled \u2014 skipped for now",
                    job.mediaKey, job.sourcePath);
            safeSettled(false, job,
                    job.file == null ? 0 : job.file.length(), 0, 0);
            cleanup(job); // copy deleted; not marked done, listed for retry
        } else {
            synchronized (queueLock) { queue.add(job); } // retry after the rest
            safeProgress("No progress on " + Meta.shortName(job.name, 42)
                    + " \u2014 moving to the next file, will retry this one after.",
                    0, ok + failed, total);
        }
        if (!cancelled) handler.postDelayed(this::next, 1500);
    }

    private void pauseForFlood(int waitSeconds) {
        generation++;
        handler.removeCallbacks(watchdog);
        // Delete the failed/pending message so the retry cannot
        // duplicate it in the channel (reconciled before resend).
        recordPendingCleanup();
        Job retry = current;
        current = null;
        currentMessageId = 0; currentFileId = 0;
        if (retry != null) synchronized (queueLock) { queue.addFirst(retry); }
        safeProgress("Telegram asked to slow down. Pausing " + waitSeconds
                + " seconds, then resuming automatically.", 0, ok + failed, total);
        handler.postDelayed(() -> { if (running && !cancelled) next(); },
                Math.max(1000L, waitSeconds * 1000L));
    }

    private void finishCurrent(boolean success, boolean wasCancel) {
        handler.removeCallbacks(watchdog);
        if (current == null) { if (wasCancel) finish(); return; }
        Job done = current;
        current = null;
        // Whatever bookkeeping/listener code does, the next file must
        // start (or the queue must finish): an exception here once
        // left running=true with the queue dead forever (v1.0.11).
        try {
        if (success) {
            noteProgressMade();
            ok++;
            store.removeFailed(done.mediaKey, done.name, done.folder);
            store.recordUpload();
            java.util.Set<String> idx = store.indexKeys();
            idx.add(Meta.dedupeKey(done.name, done.file == null ? 0 : done.file.length()));
            store.saveIndexKeys(idx);
            IndexStore.Entry e = new IndexStore.Entry();
            e.name = done.name;
            e.size = done.file == null ? 0 : done.file.length();
            e.folder = done.folder;
            e.uploadDate = System.currentTimeMillis() / 1000;
            e.sourceId = done.sourceId;
            e.sourcePath = done.sourcePath == null ? "" : done.sourcePath;
            e.messageId = currentMessageId;
            e.fileId = currentFileId;
            e.hash = done.hash == null ? "" : done.hash;
            e.mediaKey = done.mediaKey == null ? "" : done.mediaKey;
            e.kind = Meta.kindForName(done.name);
            IndexStore.upsertOne(ctx, e);
            if (done.mediaKey != null) {
                java.util.Set<String> md = store.mediaDone();
                md.add(done.mediaKey);
                store.saveMediaDone(md);
            }
        } else if (!wasCancel) {
            failed++;
            store.recordFailed(done.name, done.folder,
                    done.file == null ? 0 : done.file.length(),
                    currentFailReason.isEmpty() ? "Upload failed" : currentFailReason,
                    done.mediaKey, done.sourcePath);
        }
        currentFailReason = "";
        if (!wasCancel) safeSettled(success, done,
                done.file == null ? 0 : done.file.length(),
                currentMessageId, currentFileId);
        cleanup(done);
        } catch (Throwable ignored) {
            // Bookkeeping failure must not kill the queue.
        } finally {
            persistQueue();
            if (wasCancel || cancelled) finish();
            else if (queueEmpty()) next();
            else handler.postDelayed(this::next, 1500); // gentle pacing
        }
    }

    private void cleanup(Job j) {
        if (j.deleteAfter && j.file != null) {
            try { j.file.delete(); } catch (Exception ignored) {}
            // Per-job subfolder (original basename inside): remove if empty.
            try {
                File parent = j.file.getParentFile();
                if (parent != null) parent.delete();
            } catch (Exception ignored) {}
        }
    }

    private void finish() {
        if (!running) return;
        // Queue truly empty (or cancelled): nothing to restore.
        try { store.saveQueueLines(new java.util.ArrayList<>()); }
        catch (Throwable ignored) {}
        running = false;
        recovering = false;
        pausedConnection = false;
        pausedWifi = false;
        unregisterNetworkCallback();
        if (activeUploader == this) activeUploader = null;
        handler.removeCallbacks(watchdog);
        current = null;
        UploadService.stop(ctx);
        safeFinished(ok, failed, cancelled);
        total = 0; ok = 0; failed = 0;
    }
}
