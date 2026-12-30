package com.krishna073.televault;

import android.content.Context;

import org.drinkless.tdlib.TdApi;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Publishes the hidden televault-index.json to the channel so captions can
 *  stay clean. Throttled (VaultIndex.shouldSync: first time immediately,
 *  then a few times a day with a minimum gap), never counted in the user's
 *  daily file limit, and replaces the previous index message so only the
 *  latest stays in the channel. */
public final class ChannelIndexSync {
    private ChannelIndexSync() {}

    private static long pendingMessageId = 0;
    private static List<Long> pendingReplaceIds = new ArrayList<>();
    private static Runnable pendingDone = null;

    public static File localIndexFile(Context ctx) {
        File dir = new File(ctx.getFilesDir(), "index-sync");
        dir.mkdirs();
        return new File(dir, VaultIndex.FILE_NAME);
    }

    /** Maybe publish now. Returns true if a sync was started (done runs when
     *  it settles, success or failure); false if throttled/not ready. */
    public static boolean maybeSync(Context ctx, Td td, Store store, Runnable done) {
        if (td == null || td.chatId == 0 || pendingMessageId != 0) return false;
        if (!VaultIndex.shouldSync(store.lastIndexSyncAt(), store.indexSyncsToday(),
                System.currentTimeMillis())) return false;
        List<VaultIndex.Record> records = IndexStore.records(ctx);
        if (records.isEmpty()) return false;
        // Record the attempt first: even a flood-wait failure must not
        // retry in a loop.
        store.recordIndexSyncAttempt();
        final File file = localIndexFile(ctx);
        final String json = VaultIndex.toJson(records, System.currentTimeMillis() / 1000);
        new Thread(() -> {
            boolean written = false;
            try (OutputStreamWriter w = new OutputStreamWriter(
                    new FileOutputStream(file), StandardCharsets.UTF_8)) {
                w.write(json);
                written = true;
            } catch (Exception ignored) {}
            if (!written) { if (done != null) done.run(); return; }
            // Previous index messages (known from scan/prefs) are deleted
            // once the new one is safely in, so only the latest remains.
            List<Long> replace = new ArrayList<>();
            if (store.indexMessageId() != 0) replace.add(store.indexMessageId());
            if (td.indexMessageId != 0 && !replace.contains(td.indexMessageId))
                replace.add(td.indexMessageId);
            synchronized (td.oldIndexMessageIds) {
                for (Long id : td.oldIndexMessageIds)
                    if (!replace.contains(id)) replace.add(id);
            }
            TdApi.InputMessageDocument doc = new TdApi.InputMessageDocument(
                    new TdApi.InputDocument(new TdApi.InputFileLocal(
                            file.getAbsolutePath()), null, false),
                    new TdApi.FormattedText(VaultIndex.CAPTION, new TdApi.TextEntity[0]));
            td.send(new TdApi.SendMessage(td.chatId, null, null, null, null, doc), r -> {
                if (r instanceof TdApi.Message) {
                    TdApi.Message m = (TdApi.Message) r;
                    if (m.sendingState == null) {
                        finishSync(td, store, m.id, replace);
                        if (done != null) done.run();
                    } else {
                        pendingMessageId = m.id;
                        pendingReplaceIds = replace;
                        pendingDone = done;
                    }
                } else {
                    // Flood wait or other error: attempt already recorded,
                    // next allowed sync will try again. Never loop.
                    if (done != null) done.run();
                }
            });
        }).start();
        return true;
    }

    /** Forward TDLib updates here (MainActivity + BackupJob). */
    public static void handleUpdate(Td td, Store store, TdApi.Update u) {
        if (pendingMessageId == 0) return;
        if (u instanceof TdApi.UpdateMessageSendSucceeded) {
            TdApi.UpdateMessageSendSucceeded s = (TdApi.UpdateMessageSendSucceeded) u;
            if (s.oldMessageId == pendingMessageId) {
                long newId = s.message != null ? s.message.id : pendingMessageId;
                List<Long> replace = pendingReplaceIds;
                Runnable done = pendingDone;
                pendingMessageId = 0; pendingReplaceIds = new ArrayList<>(); pendingDone = null;
                finishSync(td, store, newId, replace);
                if (done != null) done.run();
            }
        } else if (u instanceof TdApi.UpdateMessageSendFailed) {
            TdApi.UpdateMessageSendFailed s = (TdApi.UpdateMessageSendFailed) u;
            if (s.oldMessageId == pendingMessageId) {
                Runnable done = pendingDone;
                pendingMessageId = 0; pendingReplaceIds = new ArrayList<>(); pendingDone = null;
                if (done != null) done.run();
            }
        }
    }

    private static void finishSync(Td td, Store store, long newMessageId,
                                   List<Long> replaceIds) {
        store.setIndexMessageId(newMessageId);
        store.setMergedIndexMessageId(newMessageId);
        td.indexMessageId = newMessageId;
        List<Long> delete = new ArrayList<>();
        for (Long id : replaceIds) if (id != 0 && id != newMessageId) delete.add(id);
        if (!delete.isEmpty()) {
            long[] ids = new long[delete.size()];
            for (int i = 0; i < delete.size(); i++) ids[i] = delete.get(i);
            td.send(new TdApi.DeleteMessages(td.chatId, ids, true), r -> {});
            synchronized (td.oldIndexMessageIds) { td.oldIndexMessageIds.clear(); }
        }
    }
}
