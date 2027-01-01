package com.krishna073.televault;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Finds new camera photos/videos in MediaStore and queues them for upload.
 *
 *  v1.0.3 fix: the old query put "LIMIT 1000" inside the sortOrder string.
 *  Android 11+ (targetSdk 30+) rejects that with
 *  IllegalArgumentException("Invalid token LIMIT"), and the old
 *  catch (Exception ignored) swallowed it, so every scan silently found
 *  nothing and the app said "No new camera files". The query now uses the
 *  structured Bundle arguments on API 30+ (plain sort, no LIMIT, below),
 *  filters DCIM/Camera in code, and reports every failure honestly. */
public final class AutoBackup {
    private AutoBackup() {}

    /** Copies queued for one scan never exceed this total (one single larger
     *  video is still allowed, or it could never back up). */
    static final long COPY_CACHE_CAP_BYTES = 200L * 1024 * 1024;

    public static boolean isUnmetered(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            if (n == null) return false;
            NetworkCapabilities cap = cm.getNetworkCapabilities(n);
            return cap != null && cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        } catch (Exception e) { return false; }
    }

    /** Current network kind for TDLib's SetNetworkType (Meta.NET_*).
     *  TDLib must be told when Wi-Fi drops to mobile data or it keeps
     *  using dead sockets and uploads stall silently (v1.0.12). */
    public static int networkKind(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            if (n == null) return Meta.NET_NONE;
            NetworkCapabilities cap = cm.getNetworkCapabilities(n);
            if (cap == null) return Meta.NET_OTHER;
            return Meta.networkKind(true,
                    cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                    cap.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR));
        } catch (Exception e) { return Meta.NET_OTHER; }
    }

    public static boolean hasNetwork(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            return cm.getActiveNetwork() != null;
        } catch (Exception e) { return false; }
    }

    /** 2 = full access, 1 = limited/partial (Android 14 selected photos),
     *  0 = no access. */
    public static int permissionState(Context c) {
        if (Build.VERSION.SDK_INT >= 33) {
            boolean images = c.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)
                    == PackageManager.PERMISSION_GRANTED;
            boolean video = c.checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO)
                    == PackageManager.PERMISSION_GRANTED;
            if (images && video) return 2;
            if (Build.VERSION.SDK_INT >= 34
                    && c.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                            == PackageManager.PERMISSION_GRANTED) return 1;
            return (images || video) ? 1 : 0;
        }
        if (Build.VERSION.SDK_INT >= 23) {
            return c.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                    == PackageManager.PERMISSION_GRANTED ? 2 : 0;
        }
        return 2;
    }

    public static final class ScanResult {
        public int found;          // image/video files seen in all phone folders
        public int folders;        // distinct exact phone folders seen
        public int folderOff;      // skipped: folder auto-backup toggle off
        public int newFiles;       // not backed up yet (before caps)
        public int queued;         // copied + queued this scan
        public int alreadyDone;    // skipped: uploaded before (mediaDone)
        public int alreadyQueued;  // skipped: already waiting in the queue
        public int alreadyInVault; // skipped: same name+size already in channel
        public int tooBig;         // skipped: over 2 GB (not marked done)
        public int copyFailed;     // could not copy to cache
        public String error = "";  // first real failure, never swallowed
        public boolean partialPermission;
        public boolean dailyLimitReached;

        public String message() {
            if (queued == 0 && alreadyQueued > 0 && error.isEmpty())
                return alreadyQueued + " file(s) already in the upload queue.";
            return Meta.scanMessage(found, folders, newFiles, queued, error,
                    partialPermission, dailyLimitReached);
        }
    }

    private static final class Media {
        long id; String name; long size; long dateAdded; Uri uri;
        String folder; // exact phone relative path, e.g. DCIM/Camera
    }

    /** Scans camera media, queues the oldest new files first, capped by the
     *  caller's maxItems, today's remaining daily allowance, and a 200 MB
     *  copy-cache budget. Always returns an honest ScanResult. */
    public static ScanResult queueNewMedia(Context ctx, Store store, Uploader uploader, int maxItems) {
        ScanResult r = new ScanResult();
        r.partialPermission = permissionState(ctx) == 1;
        r.dailyLimitReached = store.dailyLimitReached();
        // Subtract files already waiting: repeated scans must not stack
        // another allowance-worth onto the queue (108 in progress bug).
        int cap = Meta.effectiveQueueCap(store.dailyLimitOn(), store.todayCount(),
                store.dailyLimit(), maxItems, uploader.pending());
        java.util.Set<String> pendingKeys = uploader.pendingMediaKeys();
        // Needs-attention files: no silent re-queue loop the same day;
        // Retry all, or a later day's scan, tries them again.
        java.util.Set<String> failedToday =
                store.failedMediaKeysBlockingScan(System.currentTimeMillis());

        Set<String> done = store.mediaDone();
        Set<String> index = store.indexKeys();
        List<Media> found = new ArrayList<>();
        collect(ctx, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, found, r);
        collect(ctx, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, found, r);
        found.sort((a, b) -> Long.compare(a.dateAdded, b.dateAdded));
        r.found = found.size();
        java.util.Set<String> folderSet = new java.util.HashSet<>();
        for (Media m : found) folderSet.add(m.folder);
        r.folders = folderSet.size();
        store.saveKnownPhoneFolders(folderSet);
        java.util.Set<String> disabled = store.disabledFolders();

        File dir = new File(ctx.getCacheDir(), "autobackup");
        dir.mkdirs();
        // Stale copies from an earlier scan are just copies (originals are in
        // DCIM); clear them only when NO queue (app or job) holds copies —
        // clearing under a live queue deletes files mid-upload.
        if (uploader.pending() == 0 && !Uploader.isOtherRunning(uploader)) clearDir(dir);
        long existingBytes = dirSize(dir);

        long copiedBytes = 0;
        for (Media m : found) {
            if (!Meta.folderAutoEnabled(disabled, m.folder)) { r.folderOff++; continue; }
            String key = Meta.mediaKey(m.id, m.size, m.dateAdded);
            if (done.contains(key)) { r.alreadyDone++; continue; }
            if (pendingKeys.contains(key)) { r.alreadyQueued++; continue; }
            if (failedToday.contains(key)) { r.alreadyQueued++; continue; }
            if (index.contains(Meta.dedupeKey(m.name, m.size))) {
                done.add(key); // already in the vault under this name+size
                r.alreadyInVault++;
                continue;
            }
            if (Meta.tooBig(m.size)) { r.tooBig++; continue; } // not marked done
            r.newFiles++;
            if (r.queued >= cap) continue; // count the rest, copy nothing more
            if (!Meta.copyFits(existingBytes, copiedBytes, m.size,
                    COPY_CACHE_CAP_BYTES, r.queued))
                continue; // next scan (after these upload) takes the rest
            String[] hashOut = new String[1];
            String[] errOut = new String[1];
            File copy = copyToCache(ctx, m, dir, hashOut, errOut);
            if (copy == null) {
                r.copyFailed++;
                if (r.error.isEmpty())
                    r.error = "could not read " + m.name
                            + (errOut[0] == null ? "" : " (" + errOut[0] + ")");
                continue;
            }
            Uploader.Job job = new Uploader.Job(copy, m.name, m.folder);
            job.mediaKey = key;
            job.hash = hashOut[0];
            job.sourceId = m.id;
            job.sourcePath = m.uri.toString();
            job.deleteAfter = true;
            uploader.add(job);
            r.queued++;
            copiedBytes += Math.max(0, m.size);
        }
        store.saveMediaDone(done);
        store.setLastAutoScan(System.currentTimeMillis() / 1000);
        store.saveLastScan(r.found, r.folders, r.newFiles, r.queued, r.error);
        return r;
    }

    private static long dirSize(File dir) {
        long total = 0;
        File[] files = dir.listFiles();
        if (files != null) for (File f : files)
            total += f.isDirectory() ? dirSize(f) : f.length();
        return total;
    }

    private static void clearDir(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory()) clearDir(f);
            try { f.delete(); } catch (Exception ignored) {}
        }
    }

    private static void collect(Context ctx, Uri collection, List<Media> out, ScanResult r) {
        boolean hasRelativePath = Build.VERSION.SDK_INT >= 29;
        String[] proj = hasRelativePath
                ? new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                        MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_ADDED,
                        MediaStore.MediaColumns.RELATIVE_PATH,
                        MediaStore.MediaColumns.BUCKET_DISPLAY_NAME}
                : new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                        MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_ADDED,
                        MediaStore.MediaColumns.BUCKET_DISPLAY_NAME};
        try (Cursor c = query(ctx, collection, proj)) {
            if (c == null) {
                if (r.error.isEmpty()) r.error = "MediaStore returned nothing";
                return;
            }
            while (c.moveToNext()) {
                String relativePath = hasRelativePath ? c.getString(4) : null;
                String bucket = c.getString(hasRelativePath ? 5 : 4);
                Media m = new Media();
                m.folder = Meta.normalizeFolderPath(relativePath, bucket);
                m.id = c.getLong(0);
                m.name = c.getString(1);
                m.size = c.getLong(2);
                m.dateAdded = c.getLong(3);
                if (m.name == null || m.name.isEmpty()) continue;
                m.uri = ContentUris.withAppendedId(collection, m.id);
                out.add(m);
            }
        } catch (Exception e) {
            // Never swallow: this exact silence hid the LIMIT bug in v1.0-v1.0.2.
            if (r.error.isEmpty())
                r.error = e.getClass().getSimpleName()
                        + (e.getMessage() == null ? "" : ": " + e.getMessage());
        }
    }

    private static Cursor query(Context ctx, Uri collection, String[] proj) {
        ContentResolver resolver = ctx.getContentResolver();
        if (Build.VERSION.SDK_INT >= 30) {
            Bundle args = new Bundle();
            args.putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS,
                    new String[]{MediaStore.MediaColumns.DATE_ADDED});
            args.putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION,
                    ContentResolver.QUERY_SORT_DIRECTION_ASCENDING);
            return resolver.query(collection, proj, args, null);
        }
        // Older Android: plain sort order, no LIMIT token.
        return resolver.query(collection, proj, null, null,
                MediaStore.MediaColumns.DATE_ADDED + " ASC");
    }

    private static File copyToCache(Context ctx, Media m, File dir,
                                    String[] hashOut, String[] errOut) {
        // Original file name only (v1.0.5): Telegram shows the local
        // basename, so uniqueness lives in a per-job subfolder, never in
        // a numeric prefix on the name Krishna sees in the channel.
        File sub = new File(dir, m.id + "-" + System.nanoTime());
        sub.mkdirs();
        File out = new File(sub, new File(m.name).getName());
        try (InputStream in = ctx.getContentResolver().openInputStream(m.uri);
             FileOutputStream fos = new FileOutputStream(out)) {
            if (in == null) { errOut[0] = "file could not be opened"; return null; }
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[128 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) { fos.write(buf, 0, n); md.update(buf, 0, n); }
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format(java.util.Locale.US, "%02x", b));
            hashOut[0] = sb.toString();
            return out;
        } catch (Exception e) {
            errOut[0] = e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : ": " + e.getMessage());
            try { out.delete(); } catch (Exception ignored) {}
            return null;
        }
    }
}
