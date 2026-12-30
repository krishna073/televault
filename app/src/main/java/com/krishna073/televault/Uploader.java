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
        public Job(File file, String name, String folder) {
            this.file = file; this.name = name; this.folder = folder;
        }
    }
    public interface Listener {
        void onProgress(String text, int percent, int doneCount, int totalCount);
        void onFinished(int ok, int failed, boolean cancelled);
        default void onPausedDailyLimit() {}
    }

    private final android.content.Context ctx;
    private final Td td;
    private final Store store;
    private final Listener listener;
    private final ArrayDeque<Job> queue = new ArrayDeque<>();
    private final android.os.Handler handler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    public boolean pausedDailyLimit = false;
    private Job current;
    private long currentMessageId = 0;
    private int currentFileId = 0;
    private int total = 0, ok = 0, failed = 0;
    private boolean cancelled = false;
    public boolean running = false;

    public Uploader(android.content.Context ctx, Td td, Store store, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.td = td; this.store = store; this.listener = listener;
    }

    public void add(Job j) { queue.add(j); total++; }
    public int pending() { return queue.size() + (current != null ? 1 : 0); }

    public void start() {
        if (running && !pausedDailyLimit) return;
        running = true;
        cancelled = false;
        pausedDailyLimit = false;
        next();
    }

    public void cancel() {
        cancelled = true;
        pausedDailyLimit = false;
        handler.removeCallbacksAndMessages(null);
        queue.clear();
        if (current != null && currentMessageId != 0) {
            td.send(new TdApi.DeleteMessages(td.chatId, new long[]{currentMessageId}, true), r -> {});
        }
        finishCurrent(false, true);
    }

    private void next() {
        if (cancelled) { finish(); return; }
        if (!queue.isEmpty() && store.dailyLimitReached()) {
            pausedDailyLimit = true;
            listener.onProgress("Daily limit reached — resumes tomorrow. Today: "
                    + store.todayCount() + " / " + store.dailyLimit(),
                    100, ok + failed, total);
            listener.onPausedDailyLimit();
            long delay = Meta.millisUntilTomorrow(System.currentTimeMillis());
            handler.postDelayed(() -> { if (running && pausedDailyLimit) start(); }, delay);
            return;
        }
        current = queue.poll();
        if (current == null) { finish(); return; }
        currentMessageId = 0; currentFileId = 0;
        if (current.file == null || !current.file.exists()) { failed++; cleanup(current); next(); return; }
        if (Meta.tooBig(current.file.length())) {
            failed++;
            listener.onProgress(current.name + " is over the 2 GB limit and was skipped.", 0, ok + failed, total);
            cleanup(current); next(); return;
        }
        listener.onProgress("Uploading " + current.name + " …", 0, ok + failed, total);
        TdApi.InputMessageDocument doc = new TdApi.InputMessageDocument(
                new TdApi.InputDocument(new TdApi.InputFileLocal(current.file.getAbsolutePath()), null, false),
                new TdApi.FormattedText(Meta.makeCaption(current.folder, current.name, current.hash, current.sourceId), new TdApi.TextEntity[0]));
        td.send(new TdApi.SendMessage(td.chatId, null, null, null, null, doc), r -> {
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
                    listener.onProgress("Could not upload " + current.name + ": "
                            + Meta.friendlyError(((TdApi.Error) r).message), 0, ok + failed, total);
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
                    listener.onProgress("Upload failed for " + current.name + ": "
                            + Meta.friendlyError(s.error == null ? "" : s.error.message), 0, ok + failed, total);
                    finishCurrent(false, false);
                }
            }
        } else if (u instanceof TdApi.UpdateFile) {
            TdApi.File f = ((TdApi.UpdateFile) u).file;
            if (f.id == currentFileId && f.remote != null && current.file != null) {
                long size = current.file.length();
                int pct = size > 0 ? (int) Math.min(99, f.remote.uploadedSize * 100 / size) : 0;
                listener.onProgress("Uploading " + current.name + " — " + pct + "% ("
                        + Meta.humanSize(f.remote.uploadedSize) + " of " + Meta.humanSize(size) + ")",
                        pct, ok + failed, total);
            }
        }
    }

    private void pauseForFlood(int waitSeconds) {
        Job retry = current;
        current = null;
        currentMessageId = 0; currentFileId = 0;
        if (retry != null) queue.addFirst(retry);
        listener.onProgress("Telegram asked to slow down. Pausing " + waitSeconds
                + " seconds, then resuming automatically.", 0, ok + failed, total);
        handler.postDelayed(() -> { if (running && !cancelled) next(); },
                Math.max(1000L, waitSeconds * 1000L));
    }

    private void finishCurrent(boolean success, boolean wasCancel) {
        if (current == null) { if (wasCancel) finish(); return; }
        Job done = current;
        current = null;
        if (success) {
            ok++;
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
            String lower = done.name == null ? "" : done.name.toLowerCase(java.util.Locale.US);
            e.kind = (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png")
                    || lower.endsWith(".webp") || lower.endsWith(".heic")) ? "photo"
                    : (lower.endsWith(".mp4") || lower.endsWith(".mov") || lower.endsWith(".mkv")
                    || lower.endsWith(".webm")) ? "video" : "file";
            IndexStore.upsertOne(ctx, e);
            if (done.mediaKey != null) {
                java.util.Set<String> md = store.mediaDone();
                md.add(done.mediaKey);
                store.saveMediaDone(md);
            }
        } else if (!wasCancel) {
            failed++;
        }
        cleanup(done);
        if (wasCancel || cancelled) finish();
        else if (queue.isEmpty()) next();
        else handler.postDelayed(this::next, 1500); // gentle pacing between uploads
    }

    private void cleanup(Job j) {
        if (j.deleteAfter && j.file != null) { try { j.file.delete(); } catch (Exception ignored) {} }
    }

    private void finish() {
        if (!running) return;
        running = false;
        current = null;
        listener.onFinished(ok, failed, cancelled);
        total = 0; ok = 0; failed = 0;
    }
}
