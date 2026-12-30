package com.krishna073.televault;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Dedicated cache for preview/thumbnail images only.
 * Hard cap: 200 MB, oldest (least recently used) evicted first.
 * Nothing outside this directory is ever deleted by this class —
 * Downloads/TeleVault originals and the local index are untouched.
 */
public final class PreviewCache {
    public static final long CAP_BYTES = 200L * 1024 * 1024; // 200 MB

    private PreviewCache() {}

    public static File dir(Context ctx) {
        File d = new File(ctx.getCacheDir(), "preview-cache");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    /** Cache file name for a TDLib preview/thumbnail file id. */
    static String fileNameFor(int fileId, String sourceName) {
        String ext = ".jpg";
        if (sourceName != null) {
            int dot = sourceName.lastIndexOf('.');
            if (dot >= 0 && dot < sourceName.length() - 1) {
                String e = sourceName.substring(dot).toLowerCase(java.util.Locale.US);
                if (e.matches("\\.[a-z0-9]{2,5}")) ext = e;
            }
        }
        return "preview-" + fileId + ext;
    }

    /** Existing cache entry for a file id, or null. Touches it (LRU). */
    public static File find(File dir, int fileId) {
        File[] files = dir == null ? null : dir.listFiles();
        if (files == null) return null;
        String prefix = "preview-" + fileId + ".";
        for (File f : files) {
            if (f.isFile() && f.getName().startsWith(prefix)) {
                touch(f);
                return f;
            }
        }
        return null;
    }

    /**
     * Copy a downloaded preview/thumbnail into the cache, then enforce the cap.
     * Returns the cache file, or null if the copy failed or the single preview
     * alone exceeds the cap (hard cap wins).
     */
    public static File put(File dir, int fileId, File src) {
        if (dir == null || src == null || !src.exists()) return null;
        if (!dir.exists()) dir.mkdirs();
        File dest = new File(dir, fileNameFor(fileId, src.getName()));
        try {
            if (!src.getCanonicalPath().equals(dest.getCanonicalPath())) {
                try (InputStream in = new FileInputStream(src);
                     OutputStream out = new FileOutputStream(dest)) {
                    byte[] buf = new byte[128 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
            }
        } catch (Exception e) {
            return null;
        }
        touch(dest);
        enforceCap(dir, CAP_BYTES);
        return dest.exists() ? dest : null;
    }

    public static void touch(File f) {
        if (f != null && f.exists()) f.setLastModified(System.currentTimeMillis());
    }

    /** Total bytes of regular files directly inside the cache dir. */
    public static long size(File dir) {
        long total = 0;
        File[] files = dir == null ? null : dir.listFiles();
        if (files == null) return 0;
        for (File f : files) if (f.isFile()) total += f.length();
        return total;
    }

    /**
     * Evict oldest-first until the cache is at or under capBytes.
     * Only regular files directly inside dir are candidates; anything
     * outside dir is never touched. Returns bytes freed.
     */
    public static long enforceCap(File dir, long capBytes) {
        if (dir == null || !dir.isDirectory()) return 0;
        List<File> files = new ArrayList<>();
        long total = 0;
        File[] listed = dir.listFiles();
        if (listed == null) return 0;
        for (File f : listed) {
            if (f.isFile() && isInside(dir, f)) {
                files.add(f);
                total += f.length();
            }
        }
        if (total <= capBytes) return 0;
        Collections.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        long freed = 0;
        for (File f : files) {
            if (total <= capBytes) break;
            long len = f.length();
            if (f.delete()) {
                total -= len;
                freed += len;
            }
        }
        return freed;
    }

    /** Delete every file inside the cache dir. Returns bytes freed. */
    public static long clear(File dir) {
        if (dir == null || !dir.isDirectory()) return 0;
        long freed = 0;
        File[] listed = dir.listFiles();
        if (listed == null) return 0;
        for (File f : listed) {
            if (f.isFile() && isInside(dir, f)) {
                long len = f.length();
                if (f.delete()) freed += len;
            }
        }
        return freed;
    }

    static boolean isInside(File dir, File f) {
        try {
            String dirPath = dir.getCanonicalPath();
            String filePath = f.getCanonicalPath();
            return filePath.startsWith(dirPath + File.separator);
        } catch (Exception e) {
            return false;
        }
    }
}
