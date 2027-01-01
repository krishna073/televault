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
    private long lastReconnectAt = 0;
    private long waitingSinceAt = 0;    // waiting for reconnect auth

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
        if (running && !pausedDailyLimit) return;
        activeUploader = this;
        running = true;
        cancelled = false;
        pausedDailyLimit = false;
        // Keep the process alive with the screen off / app in
        // background while the queue runs (v1.0.11).
        UploadService.start(ctx, "Backing up…");
        next();
    }

    public void cancel() {
        cancelled = true;
        pausedDailyLimit = false;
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
        // After a connection restart, auth/channel take a few seconds:
        // wait honestly instead of failing files into Needs attention.
        if (td != null && !queueEmpty() && (!td.ready || td.chatId == 0)) {
            long now = System.currentTimeMillis();
            if (waitingSinceAt == 0) waitingSinceAt = now;
            long waited = now - waitingSinceAt;
            safeProgress("Connection lost — reconnecting… (no progress for "
                    + Meta.stallElapsedText(
                            stallSinceAt > 0 ? now - stallSinceAt : waited)
                    + ")", 0, ok + failed, total);
            if (waited > 180_000
                    && Meta.shouldReconnect(Meta.CONNECTION_DEAD_STALLS,
                            lastReconnectAt, now)) {
                lastReconnectAt = now;
                try { td.reconnect(); } catch (Throwable ignored) {}
            }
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
        safeProgress("Uploading " + Meta.shortName(current.name, 42)
                + " (" + Meta.humanSize(current.file.length()) + ") …",
                0, ok + failed, total);
        lastProgressAt = System.currentTimeMillis();
        lastUploaded = 0;
        final int gen = ++generation;
        final Job job = current;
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

    private void stallRetry() {
        Job job = current;
        if (job == null) return;
        generation++; // late callbacks for this attempt are now stale
        handler.removeCallbacks(watchdog);
        if (currentMessageId != 0) {
            // Remove the stuck pending message so a retry cannot duplicate it.
            td.send(new TdApi.DeleteMessages(td.chatId,
                    new long[]{currentMessageId}, true), r -> {});
        }
        current = null;
        currentMessageId = 0; currentFileId = 0;
        // Connection watchdog: several files in a row with zero
        // progress means the connection is dead, not the files.
        // Restart it and put this file back at the front without
        // counting the stall against it (v1.0.11).
        consecutiveStalls++;
        if (stallSinceAt == 0) stallSinceAt = lastProgressAt;
        long now = System.currentTimeMillis();
        if (Meta.shouldReconnect(consecutiveStalls, lastReconnectAt, now)) {
            lastReconnectAt = now;
            consecutiveStalls = 0;
            synchronized (queueLock) { queue.addFirst(job); }
            safeProgress("Connection lost — reconnecting… (no progress for "
                    + Meta.stallElapsedText(now - stallSinceAt) + ")",
                    0, ok + failed, total);
            boolean restarted = false;
            try { restarted = td != null && td.reconnect(); }
            catch (Throwable ignored) {}
            if (!restarted) {
                safeProgress("Connection lost — reconnecting… "
                        + "Telegram could not restart yet, will keep trying.",
                        0, ok + failed, total);
            }
            if (!cancelled) handler.postDelayed(this::next, 5_000);
            return;
        }
        job.stallRetries++;
        if (Meta.stallAction(job.stallRetries - 1) == 2) {
            failed++;
            safeProgress("Skipped " + Meta.shortName(job.name, 42)
                    + " — no upload progress after retries. "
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
                    + " — moving to the next file, will retry this one after.",
                    0, ok + failed, total);
        }
        if (!cancelled) handler.postDelayed(this::next, 1500);
    }

    private void pauseForFlood(int waitSeconds) {
        generation++;
        handler.removeCallbacks(watchdog);
        if (currentMessageId != 0) {
            // Delete the failed/pending message so the retry cannot
            // duplicate it in the channel.
            td.send(new TdApi.DeleteMessages(td.chatId,
                    new long[]{currentMessageId}, true), r -> {});
        }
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
        running = false;
        if (activeUploader == this) activeUploader = null;
        handler.removeCallbacks(watchdog);
        current = null;
        UploadService.stop(ctx);
        safeFinished(ok, failed, cancelled);
        total = 0; ok = 0; failed = 0;
    }
}
