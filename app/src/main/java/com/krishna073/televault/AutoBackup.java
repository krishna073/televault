package com.krishna073.televault;

import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Finds new camera photos/videos in MediaStore and queues them for upload. */
public final class AutoBackup {
    private AutoBackup() {}

    public static boolean isUnmetered(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            if (n == null) return false;
            NetworkCapabilities cap = cm.getNetworkCapabilities(n);
            return cap != null && cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        } catch (Exception e) { return false; }
    }

    public static boolean hasNetwork(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            return cm.getActiveNetwork() != null;
        } catch (Exception e) { return false; }
    }

    private static final class Media {
        long id; String name; long size; long dateAdded; Uri uri;
    }

    /** Returns number queued. Copies each file to cache (TDLib needs a real path). */
    public static int queueNewMedia(Context ctx, Store store, Uploader uploader, int maxItems) {
        Set<String> done = store.mediaDone();
        Set<String> index = store.indexKeys();
        List<Media> found = new ArrayList<>();
        collect(ctx, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, found);
        collect(ctx, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, found);
        found.sort((a, b) -> Long.compare(a.dateAdded, b.dateAdded));
        int queued = 0;
        File dir = new File(ctx.getCacheDir(), "autobackup");
        dir.mkdirs();
        for (Media m : found) {
            if (queued >= maxItems) break;
            String key = Meta.mediaKey(m.id, m.size, m.dateAdded);
            if (done.contains(key)) continue;
            if (index.contains(Meta.dedupeKey(m.name, m.size))) {
                done.add(key); // already in the vault under this name+size
                continue;
            }
            if (Meta.tooBig(m.size)) { done.add(key); continue; }
            String[] hashOut = new String[1];
            File copy = copyToCache(ctx, m, dir, hashOut);
            if (copy == null) continue;
            Uploader.Job job = new Uploader.Job(copy, m.name, "Camera");
            job.mediaKey = key;
            job.hash = hashOut[0];
            job.sourceId = m.id;
            job.sourcePath = m.uri.toString();
            job.deleteAfter = true;
            uploader.add(job);
            queued++;
        }
        store.saveMediaDone(done);
        store.setLastAutoScan(System.currentTimeMillis() / 1000);
        return queued;
    }

    private static void collect(Context ctx, Uri collection, List<Media> out) {
        String[] proj = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_ADDED,
                MediaStore.MediaColumns.RELATIVE_PATH};
        String sel = null; String[] args = null;
        if (Build.VERSION.SDK_INT >= 29) {
            sel = MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?";
            args = new String[]{"DCIM%"};
        }
        try (Cursor c = ctx.getContentResolver().query(collection, proj, sel, args,
                MediaStore.MediaColumns.DATE_ADDED + " DESC LIMIT 1000")) {
            if (c == null) return;
            while (c.moveToNext()) {
                Media m = new Media();
                m.id = c.getLong(0);
                m.name = c.getString(1);
                m.size = c.getLong(2);
                m.dateAdded = c.getLong(3);
                if (m.name == null || m.name.isEmpty()) continue;
                m.uri = ContentUris.withAppendedId(collection, m.id);
                out.add(m);
            }
        } catch (Exception ignored) {}
    }

    private static File copyToCache(Context ctx, Media m, File dir, String[] hashOut) {
        File out = new File(dir, m.id + "-" + new File(m.name).getName());
        try (InputStream in = ctx.getContentResolver().openInputStream(m.uri);
             FileOutputStream fos = new FileOutputStream(out)) {
            if (in == null) return null;
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[128 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) { fos.write(buf, 0, n); md.update(buf, 0, n); }
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format(java.util.Locale.US, "%02x", b));
            hashOut[0] = sb.toString();
            return out;
        } catch (Exception e) {
            try { out.delete(); } catch (Exception ignored) {}
            return null;
        }
    }
}
