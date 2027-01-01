package com.krishna073.televault;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import org.drinkless.tdlib.Client;
import org.drinkless.tdlib.TdApi;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** One TDLib client for one account slot. All callbacks land on the main thread. */
public final class Td {
    public interface Listener {
        void onAuthState(TdApi.AuthorizationState state);
        void onReady(long chatId);
        void onChannelProblem(String message);
        void onUpdate(TdApi.Update update);
        void onError(String message);
    }
    public interface Callback { void run(TdApi.Object result); }

    public final int slot;
    private final Context ctx;
    private final Store store;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Client client;
    public volatile boolean ready = false;
    public volatile long chatId = 0;
    public volatile long myUserId = 0;
    private boolean paramsSent = false;
    private boolean closed = false;
    /** Live TDLib clients in this process. Two clients on one account
     *  database can lock each other and stall uploads, so the periodic
     *  BackupJob skips while the app itself is connected. */
    private static int aliveClients = 0;
    public static boolean anyAlive() { return aliveClients > 0; }

    public Td(Context ctx, Store store, int slot, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.store = store;
        this.slot = slot;
        this.listener = listener;
    }

    /** Returns false instead of crashing when TDLib cannot start
     *  (native library failure, damaged database, …). Startup must
     *  be fail-safe: Home opens even if Telegram cannot (v1.0.10). */
    public boolean start() {
        if (client != null) return true;
        try {
            client = Client.create(object -> {
                if (object instanceof TdApi.Update) {
                    TdApi.Update u = (TdApi.Update) object;
                    main.post(() -> handleUpdate(u));
                }
            }, null, null);
            aliveClients++;
            return true;
        } catch (Throwable t) {
            client = null;
            return false;
        }
    }

    public void close() {
        closed = true;
        if (client != null) {
            try { client.send(new TdApi.Close(), r -> {}); } catch (Throwable ignored) {}
            client = null;
            if (aliveClients > 0) aliveClients--;
        }
        ready = false;
    }

    /** Restart the Telegram connection in place (v1.0.11): the
     *  connection can die silently (network change, server drop)
     *  while auth still looks ready, and uploads then stall forever
     *  with no error. Closing and recreating the client on the same
     *  database re-runs the auth flow; the known channel id is kept,
     *  so onReady fires again once reconnected. Returns false if
     *  TDLib could not start — the caller keeps the queue and the
     *  watchdog will try again after the cooldown. */
    public boolean reconnect() {
        if (client != null) {
            try { client.send(new TdApi.Close(), r -> {}); } catch (Throwable ignored) {}
            client = null;
            if (aliveClients > 0) aliveClients--;
        }
        closed = false;
        ready = false;
        paramsSent = false;
        return start();
    }

    public void send(TdApi.Function<?> fn, Callback cb) {
        if (client == null) { if (cb != null) main.post(() -> runCallback(cb, new TdApi.Error(0, "Not connected"))); return; }
        try {
            client.send(fn, result -> { if (cb != null) main.post(() -> runCallback(cb, result)); });
        } catch (Throwable t) {
            if (cb != null) main.post(() -> runCallback(cb, new TdApi.Error(0, "Not connected")));
        }
    }

    private void runCallback(Callback cb, TdApi.Object result) {
        try { cb.run(result); }
        catch (Throwable t) {
            try { listener.onError("Something went wrong talking to Telegram. Please try again."); }
            catch (Throwable ignored) {}
        }
    }

    private void handleUpdate(TdApi.Update u) {
        if (closed) return;
        try { handleUpdateInner(u); }
        catch (Throwable t) {
            try { listener.onError("Something went wrong talking to Telegram. Please try again."); }
            catch (Throwable ignored) {}
        }
    }

    private void handleUpdateInner(TdApi.Update u) {
        listener.onUpdate(u);
        if (u instanceof TdApi.UpdateAuthorizationState) {
            TdApi.AuthorizationState st = ((TdApi.UpdateAuthorizationState) u).authorizationState;
            if (st instanceof TdApi.AuthorizationStateWaitTdlibParameters) {
                if (!paramsSent) { paramsSent = true; sendParameters(); }
            } else if (st instanceof TdApi.AuthorizationStateReady) {
                ready = true;
                onLoggedIn();
            } else if (st instanceof TdApi.AuthorizationStateClosed) {
                ready = false;
            }
            listener.onAuthState(st);
        }
    }

    private void sendParameters() {
      try {
        File base = new File(ctx.getFilesDir(), "tdlib" + slot);
        File db = new File(base, "db"); File files = new File(base, "files");
        db.mkdirs(); files.mkdirs();
        TdApi.SetTdlibParameters p = new TdApi.SetTdlibParameters();
        p.useTestDc = false;
        p.databaseDirectory = db.getAbsolutePath();
        p.filesDirectory = files.getAbsolutePath();
        p.databaseEncryptionKey = store.dbKey(slot);
        p.useFileDatabase = true;
        p.useChatInfoDatabase = true;
        p.useMessageDatabase = true;
        p.useSecretChats = false;
        p.apiId = store.apiId(slot);
        p.apiHash = store.apiHash(slot);
        p.systemLanguageCode = "en";
        p.deviceModel = Build.MODEL == null ? "Android" : Build.MODEL;
        p.systemVersion = Build.VERSION.RELEASE == null ? "" : Build.VERSION.RELEASE;
        try {
            p.applicationVersion = ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Exception e) { p.applicationVersion = "1.0.2"; }
        send(p, r -> { if (r instanceof TdApi.Error) listener.onError(errText((TdApi.Error) r)); });
      } catch (Throwable t) {
        listener.onChannelProblem("The saved Telegram connection on this phone is damaged, "
                + "so the app could not open it. Your files are safe in the TELEVAULT channel. "
                + "Go back and use Reset connection, then log in again.");
      }
    }

    private void onLoggedIn() {
        send(new TdApi.GetMe(), r -> {
            if (r instanceof TdApi.User) {
                TdApi.User me = (TdApi.User) r;
                myUserId = me.id;
                String name = (me.firstName + " " + (me.lastName == null ? "" : me.lastName)).trim();
                store.saveIdentity(slot, me.id, name, me.phoneNumber == null ? "" : me.phoneNumber);
            }
            ensureChannel();
        });
    }

    /** Find the shared TELEVAULT channel; create it only if no account knows one yet.
     *  If the other account created it but this account is not a member yet, we must
     *  NOT create a duplicate — report the problem so Krishna adds this account. */
    private void ensureChannel() {
        long known = store.channelId();
        if (known != 0) {
            send(new TdApi.GetChat(known), r -> {
                if (r instanceof TdApi.Chat && isVaultChannel((TdApi.Chat) r)) {
                    chatId = known;
                    afterChannel();
                } else {
                    searchChannel(true);
                }
            });
        } else {
            searchChannel(false);
        }
    }

    private void searchChannel(boolean knownButUnreachable) {
        send(new TdApi.SearchChats("TELEVAULT", null, 20), r -> {
            if (r instanceof TdApi.Chats) {
                long[] ids = ((TdApi.Chats) r).chatIds;
                checkChats(ids, 0, knownButUnreachable);
            } else if (knownButUnreachable) {
                notMemberYet();
            } else {
                createChannel();
            }
        });
    }

    private void checkChats(long[] ids, int i, boolean knownButUnreachable) {
        if (i >= ids.length) {
            if (knownButUnreachable) notMemberYet(); else createChannel();
            return;
        }
        send(new TdApi.GetChat(ids[i]), r -> {
            if (r instanceof TdApi.Chat && isVaultChannel((TdApi.Chat) r)) {
                chatId = ids[i];
                store.setChannelId(chatId);
                afterChannel();
            } else {
                checkChats(ids, i + 1, knownButUnreachable);
            }
        });
    }

    private boolean isVaultChannel(TdApi.Chat c) {
        return "TELEVAULT".equals(c.title)
                && c.type instanceof TdApi.ChatTypeSupergroup
                && ((TdApi.ChatTypeSupergroup) c.type).isChannel;
    }

    private void createChannel() {
        send(new TdApi.CreateNewSupergroupChat("TELEVAULT", false, true,
                "TeleVault private backup. Do not delete.", null, 0, false), r -> {
            if (r instanceof TdApi.Chat) {
                chatId = ((TdApi.Chat) r).id;
                store.setChannelId(chatId);
                afterChannel();
            } else if (r instanceof TdApi.Error) {
                listener.onChannelProblem("Could not create the TELEVAULT channel: "
                        + Meta.friendlyError(((TdApi.Error) r).message));
            }
        });
    }

    private void notMemberYet() {
        listener.onChannelProblem("This account is not a member of the TELEVAULT channel yet.\n\n"
                + "Switch to the other account in Settings and open TeleVault once — it will try to add "
                + "this account automatically. If that fails, open Telegram with the other account, open the "
                + "TELEVAULT channel, tap its name, then Administrators, and add this account there. "
                + "Then come back and switch to this account again.");
    }

    private void afterChannel() {
        listener.onReady(chatId);
        tryAddOtherAccount();
    }

    /** Takeover: make sure the other account is an administrator of the
     *  same channel. Check first — if it already is admin (Krishna set
     *  this up by hand on 30 Dec 2026), Telegram rejects adding it again,
     *  and that rejection must never overwrite the success state with a
     *  false warning. */
    public void tryAddOtherAccount() {
        int other = Store.other(slot);
        long otherId = store.userId(other);
        if (otherId == 0 || otherId == myUserId || chatId == 0) return;
        send(new TdApi.GetChatMember(chatId, new TdApi.MessageSenderUser(otherId)), r -> {
            if (r instanceof TdApi.ChatMember) {
                TdApi.ChatMemberStatus st = ((TdApi.ChatMember) r).status;
                if (st instanceof TdApi.ChatMemberStatusAdministrator
                        || st instanceof TdApi.ChatMemberStatusCreator) {
                    store.setTakeoverNote(Meta.takeoverSuccessNote(other));
                    return;
                }
                if (st instanceof TdApi.ChatMemberStatusMember
                        || st instanceof TdApi.ChatMemberStatusRestricted) {
                    promoteOtherAccount(other, otherId, true);
                    return;
                }
            }
            addOtherAccount(other, otherId);
        });
    }

    private void addOtherAccount(int other, long otherId) {
        send(new TdApi.AddChatMember(chatId, otherId, 0), r -> {
            boolean added = r instanceof TdApi.FailedToAddMembers
                    && ((TdApi.FailedToAddMembers) r).failedToAddMembers.length == 0;
            promoteOtherAccount(other, otherId, added);
        });
    }

    private void promoteOtherAccount(int other, long otherId, boolean isMember) {
        TdApi.ChatAdministratorRights rights = new TdApi.ChatAdministratorRights(
                true, true, true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, false);
        send(new TdApi.SetChatMemberStatus(chatId, new TdApi.MessageSenderUser(otherId),
                new TdApi.ChatMemberStatusAdministrator(true, rights)), r2 -> {
            if (r2 instanceof TdApi.Ok) {
                store.setTakeoverNote(Meta.takeoverSuccessNote(other));
            } else if (isMember) {
                store.setTakeoverNote(Meta.noteAfterTakeoverFailure(
                        store.takeoverNote(), other,
                        "Account " + other + " was added to the TELEVAULT channel, "
                        + "but could not be made administrator automatically. In Telegram, open TELEVAULT, "
                        + "tap its name, then Administrators, and promote that account."));
            } else {
                store.setTakeoverNote(Meta.noteAfterTakeoverFailure(
                        store.takeoverNote(), other,
                        "Telegram did not let the app add Account " + other + " automatically "
                        + "(privacy settings can block this). In Telegram with this account, open the TELEVAULT "
                        + "channel, tap its name, then Administrators, and add the other account there."));
            }
        });
    }

    public static String errText(TdApi.Error e) { return Meta.friendlyError(e.message); }

    // ---- gallery item ----
    public static final class Item {
        public long messageId;
        public String name = "";
        public String folder = "All files";
        public long size = 0;
        public int date = 0;
        public String kind = "file"; // photo | video | file
        public String mime = "";
        public int fileId = 0;
        public int thumbFileId = 0;
        /** Largest preview that is NOT the original file (medium photo size
         *  or document/video thumbnail). 0 = no preview available. */
        public int previewFileId = 0;
        public int previewWidth = 0;
        public int previewHeight = 0;
        public String localPath = "";
        public String hash = "";
        public int duration = 0;
        public long sourceId = 0;
        public String mediaKey = ""; // from channel index merge, may be empty
    }

    public interface ItemsCallback { void run(List<Item> items, String error); }

    /** Newest hidden index file seen by the last scan (0 = none), plus any
     *  older index messages to clean up. The index file itself is never
     *  shown in the gallery. */
    public volatile long indexMessageId = 0;
    public volatile int indexFileId = 0;
    public volatile String indexLocalPath = "";
    public final java.util.List<Long> oldIndexMessageIds =
            java.util.Collections.synchronizedList(new ArrayList<>());

    /** Scan channel history (newest first), capped, and parse TeleVault
     *  captions (legacy TELEVAULT/1 and clean 📁 lines both). */
    public void scanHistory(int cap, ItemsCallback cb) {
        List<Item> out = new ArrayList<>();
        indexMessageId = 0; indexFileId = 0; indexLocalPath = "";
        oldIndexMessageIds.clear();
        if (chatId == 0) { cb.run(out, "Channel not ready yet."); return; }
        // Open the chat first so TDLib loads its history; reconciling
        // against a not-yet-loaded channel is how a 146-file vault
        // briefly reported "1 file" (31 Dec 2026).
        send(new TdApi.OpenChat(chatId), r -> scanPage(0, cap, out, 0, cb));
    }

    private void scanPage(long fromId, int cap, List<Item> out, int seen,
                          ItemsCallback cb) {
        if (chatId == 0) { cb.run(out, "Channel not ready yet."); return; }
        send(new TdApi.GetChatHistory(chatId, fromId, 0, 100, false), r -> {
            if (r instanceof TdApi.Error) { cb.run(out, errText((TdApi.Error) r)); return; }
            if (!(r instanceof TdApi.Messages)) { cb.run(out, null); return; }
            TdApi.Messages ms = (TdApi.Messages) r;
            if (ms.messages.length == 0) { cb.run(out, null); return; }
            long lastId = 0;
            for (TdApi.Message m : ms.messages) {
                lastId = m.id;
                Item it = parseMessage(m);
                if (it == null) continue;
                if (VaultIndex.isIndexFile(it.name)) {
                    // Hidden metadata file: remember the newest, queue
                    // older ones for cleanup, never show it as a file.
                    if (indexMessageId == 0) {
                        indexMessageId = it.messageId;
                        indexFileId = it.fileId;
                        indexLocalPath = it.localPath == null ? "" : it.localPath;
                    } else {
                        oldIndexMessageIds.add(it.messageId);
                    }
                    continue;
                }
                out.add(it);
            }
            int seenNow = seen + ms.messages.length;
            // Keep paging while the channel says more history exists —
            // a first page of a single message is a partial load, not
            // the whole vault. Stop only at the cap, at the true end,
            // or if paging stops advancing.
            boolean more = out.size() < cap && lastId != 0 && lastId != fromId
                    && seenNow < cap + 500
                    && (ms.messages.length >= 2 || seenNow < ms.totalCount);
            if (!more) cb.run(out, null);
            else scanPage(lastId, cap, out, seenNow, cb);
        });
    }

    public static Item parseMessage(TdApi.Message m) {
        if (m == null || m.content == null) return null;
        Item it = new Item();
        it.messageId = m.id;
        it.date = m.date;
        String caption = "";
        if (m.content instanceof TdApi.MessageDocument) {
            TdApi.MessageDocument d = (TdApi.MessageDocument) m.content;
            it.name = d.document.fileName;
            it.mime = d.document.mimeType == null ? "" : d.document.mimeType;
            it.fileId = d.document.document.id;
            it.size = sizeOf(d.document.document);
            it.localPath = localOf(d.document.document);
            if (d.document.thumbnail != null) {
                it.thumbFileId = d.document.thumbnail.file.id;
                it.previewFileId = d.document.thumbnail.file.id;
                it.previewWidth = d.document.thumbnail.width;
                it.previewHeight = d.document.thumbnail.height;
            }
            caption = d.caption == null ? "" : d.caption.text;
            it.kind = it.mime.startsWith("image/") ? "photo"
                    : it.mime.startsWith("video/") ? "video" : "file";
        } else if (m.content instanceof TdApi.MessagePhoto) {
            TdApi.MessagePhoto ph = (TdApi.MessagePhoto) m.content;
            TdApi.PhotoSize best = null, small = null, medium = null;
            for (TdApi.PhotoSize s : ph.photo.sizes) {
                if (best == null || s.width > best.width) best = s;
                if (small == null || s.width < small.width) small = s;
            }
            // Medium preview: largest size that is not the original,
            // preferring at most ~1280px wide so viewing stays light.
            if (best != null) {
                for (TdApi.PhotoSize s : ph.photo.sizes) {
                    if (s.photo.id == best.photo.id) continue;
                    if (s.width <= 1280 && (medium == null || s.width > medium.width)) medium = s;
                }
                if (medium == null) {
                    for (TdApi.PhotoSize s : ph.photo.sizes) {
                        if (s.photo.id == best.photo.id) continue;
                        if (medium == null || s.width < medium.width) medium = s;
                    }
                }
            }
            if (best == null) return null;
            it.name = "photo-" + m.id + ".jpg";
            it.mime = "image/jpeg";
            it.kind = "photo";
            it.fileId = best.photo.id;
            it.size = sizeOf(best.photo);
            it.localPath = localOf(best.photo);
            if (small != null && small.photo.id != best.photo.id) it.thumbFileId = small.photo.id;
            if (medium != null) {
                it.previewFileId = medium.photo.id;
                it.previewWidth = medium.width;
                it.previewHeight = medium.height;
            } else if (it.thumbFileId != 0) {
                it.previewFileId = it.thumbFileId;
            }
            caption = ph.caption == null ? "" : ph.caption.text;
        } else if (m.content instanceof TdApi.MessageVideo) {
            TdApi.MessageVideo v = (TdApi.MessageVideo) m.content;
            it.name = v.video.fileName == null || v.video.fileName.isEmpty()
                    ? "video-" + m.id + ".mp4" : v.video.fileName;
            it.mime = v.video.mimeType == null ? "video/mp4" : v.video.mimeType;
            it.kind = "video";
            it.duration = v.video.duration;
            it.fileId = v.video.video.id;
            it.size = sizeOf(v.video.video);
            it.localPath = localOf(v.video.video);
            if (v.video.thumbnail != null) {
                it.thumbFileId = v.video.thumbnail.file.id;
                it.previewFileId = v.video.thumbnail.file.id;
                it.previewWidth = v.video.thumbnail.width;
                it.previewHeight = v.video.thumbnail.height;
            }
            caption = v.caption == null ? "" : v.caption.text;
        } else {
            return null;
        }
        if (it.previewFileId == it.fileId) it.previewFileId = 0;
        if (it.thumbFileId == it.fileId) it.thumbFileId = 0;
        Meta.Parsed parsed = Meta.parseCaption(caption, it.name);
        it.name = parsed.name;
        it.folder = parsed.folder;
        it.hash = parsed.hash;
        it.sourceId = parsed.sourceId;
        if (it.name == null || it.name.isEmpty()) it.name = "file-" + m.id;
        return it;
    }

    static long sizeOf(TdApi.File f) {
        if (f == null) return 0;
        return f.size > 0 ? f.size : f.expectedSize;
    }
    static String localOf(TdApi.File f) {
        if (f != null && f.local != null && f.local.isDownloadingCompleted
                && f.local.path != null && !f.local.path.isEmpty()) return f.local.path;
        return "";
    }
}
