package com.krishna073.televault;

import java.util.Locale;

/** Pure-JVM helpers: caption metadata, dedupe keys, formatting. Unit-tested. */
public final class Meta {
    private Meta() {}

    public static final String PREFIX = "TELEVAULT/1";
    public static final long MAX_FILE_BYTES = 2_000_000_000L; // Telegram non-Premium limit ~2GB

    /** Caption format (parseable, survives in the channel):
     *  TELEVAULT/1
     *  folder=<url-encoded>
     *  name=<url-encoded>            */
    public static String makeCaption(String folder, String name) {
        return makeCaption(folder, name, null, 0);
    }

    public static String makeCaption(String folder, String name, String hash, long sourceId) {
        StringBuilder sb = new StringBuilder(PREFIX);
        sb.append("\nfolder=").append(enc(folder == null || folder.isEmpty() ? "All files" : folder));
        sb.append("\nname=").append(enc(name == null ? "" : name));
        if (hash != null && !hash.isEmpty()) sb.append("\nhash=").append(hash);
        if (sourceId != 0) sb.append("\nsrc=").append(sourceId);
        return sb.toString();
    }

    public static final class Parsed {
        public String folder = "All files";
        public String name = "";
        public String hash = "";
        public long sourceId = 0;
        public boolean ours = false;
    }

    public static Parsed parseCaption(String caption, String fallbackName) {
        Parsed p = new Parsed();
        p.name = fallbackName == null ? "" : fallbackName;
        if (caption == null) return p;
        String[] lines = caption.split("\n");
        if (lines.length == 0 || !PREFIX.equals(lines[0].trim())) return p;
        p.ours = true;
        for (int i = 1; i < lines.length; i++) {
            String ln = lines[i].trim();
            if (ln.startsWith("folder=")) p.folder = dec(ln.substring(7));
            else if (ln.startsWith("hash=")) p.hash = ln.substring(5).trim();
            else if (ln.startsWith("src=")) {
                try { p.sourceId = Long.parseLong(ln.substring(4).trim()); } catch (Exception ignored) {}
            }
            else if (ln.startsWith("name=")) {
                String n = dec(ln.substring(5));
                if (!n.isEmpty()) p.name = n;
            }
        }
        if (p.folder == null || p.folder.isEmpty()) p.folder = "All files";
        return p;
    }

    public static String dedupeKey(String name, long size) {
        return (name == null ? "" : name.trim().toLowerCase(Locale.US)) + "|" + size;
    }

    public static String mediaKey(long mediaId, long size, long dateAdded) {
        return mediaId + "|" + size + "|" + dateAdded;
    }

    public static boolean tooBig(long size) { return size > MAX_FILE_BYTES; }

    public static String humanSize(long bytes) {
        if (bytes < 0) return "—";
        if (bytes < 1024) return bytes + " B";
        String[] u = {"KB", "MB", "GB", "TB"};
        double v = bytes;
        int i = -1;
        while (v >= 1024 && i < u.length - 1) { v /= 1024; i++; }
        return String.format(Locale.US, v >= 100 ? "%.0f %s" : "%.1f %s", v, u[i]);
    }

    public static String maskPhone(String phone) {
        if (phone == null || phone.isEmpty()) return "";
        String d = phone.replaceAll("[^0-9+]", "");
        if (d.length() <= 6) return d;
        return d.substring(0, Math.min(4, d.length())) + "•••" + d.substring(d.length() - 3);
    }

    /** Friendly English error from a TDLib error message. */
    public static String friendlyError(String raw) {
        if (raw == null || raw.isEmpty()) return "Something went wrong. Please try again.";
        String m = raw.toUpperCase(Locale.US);
        if (m.contains("FLOOD_WAIT")) {
            String secs = raw.replaceAll("[^0-9]", "");
            return "Too many tries. Telegram asks to wait" + (secs.isEmpty() ? " a while" : " " + secs + " seconds") + ", then try again.";
        }
        if (m.contains("PHONE_CODE_INVALID") || m.contains("CODE_INVALID"))
            return "That code is wrong. Check the code Telegram sent and try again.";
        if (m.contains("PHONE_CODE_EXPIRED"))
            return "That code has expired. Go back and request a new code.";
        if (m.contains("PASSWORD_HASH_INVALID"))
            return "That two-step password is wrong. Try again.";
        if (m.contains("API_ID_INVALID") || m.contains("API_HASH") || m.contains("APP_ID"))
            return "The api_id / api_hash look wrong. Copy them again from my.telegram.org.";
        if (m.contains("PHONE_NUMBER_INVALID"))
            return "That phone number looks wrong. Use the full number with country code, like +8801…";
        if (m.contains("PHONE_NUMBER_BANNED"))
            return "Telegram says this number is banned. This account cannot be used.";
        if (m.contains("NETWORK") || m.contains("TIMEOUT") || m.contains("CONNECTION"))
            return "No connection to Telegram. Check your internet and try again.";
        return raw;
    }

    /** Calendar day in Asia/Dhaka, e.g. 2026-12-30. */
    public static String todayKey(long nowMillis) {
        java.util.Calendar c = java.util.Calendar.getInstance(
                java.util.TimeZone.getTimeZone("Asia/Dhaka"));
        c.setTimeInMillis(nowMillis);
        return String.format(Locale.US, "%04d-%02d-%02d",
                c.get(java.util.Calendar.YEAR),
                c.get(java.util.Calendar.MONTH) + 1,
                c.get(java.util.Calendar.DAY_OF_MONTH));
    }

    public static boolean limitReached(boolean limitOn, int countToday, int limit) {
        return limitOn && limit > 0 && countToday >= limit;
    }

    /** How many auto-backup files may be copied/queued in one scan: never more
     *  than the caller's cap, and never more than today's remaining allowance. */
    public static int queueCap(boolean limitOn, int countToday, int limit, int maxItems) {
        int cap = Math.max(0, maxItems);
        if (limitOn && limit > 0) cap = Math.min(cap, Math.max(0, limit - countToday));
        return cap;
    }

    /** Camera files live in DCIM (Pixel: DCIM/Camera/); bucket name is the
     *  fallback for older Android versions without RELATIVE_PATH. */
    public static boolean isCameraFile(String relativePath, String bucketName) {
        if (relativePath != null) {
            String rp = relativePath.trim().toLowerCase(Locale.US).replace('\\', '/');
            if (rp.equals("dcim") || rp.startsWith("dcim/")) return true;
        }
        return bucketName != null && bucketName.trim().equalsIgnoreCase("Camera");
    }

    /** Exact phone folder, TeraBox-style: "DCIM/Camera", "Pictures/Screenshots",
     *  "WhatsApp/Media/WhatsApp Images". Case is preserved; only slashes are
     *  normalised and "." / ".." segments dropped so restore can never escape. */
    public static String normalizeFolderPath(String relativePath, String bucketName) {
        String raw = relativePath == null ? "" : relativePath.trim().replace('\\', '/');
        StringBuilder sb = new StringBuilder();
        for (String seg : raw.split("/")) {
            String t = seg.trim();
            if (t.isEmpty() || t.equals(".") || t.equals("..")) continue;
            if (sb.length() > 0) sb.append('/');
            sb.append(t);
        }
        if (sb.length() > 0) return sb.toString();
        if (bucketName != null && !bucketName.trim().isEmpty()) return bucketName.trim();
        return "Phone";
    }

    public static boolean folderAutoEnabled(java.util.Set<String> disabled, String folder) {
        return disabled == null || !disabled.contains(folder);
    }

    /** Where a download restores to. Photos/videos go back to the exact phone
     *  folder; legacy "Camera" maps to DCIM/Camera; other files go under
     *  Downloads/<same path>. */
    public static String restoreRelativePath(String folder, String kind) {
        String f = normalizeFolderPath(folder, null);
        boolean media = "photo".equals(kind) || "video".equals(kind);
        if (f.equals("Camera")) return media ? "DCIM/Camera" : "Download/Camera";
        if (f.equals("All files") || f.equals("Phone"))
            return "photo".equals(kind) ? "Pictures/TeleVault"
                    : "video".equals(kind) ? "Movies/TeleVault" : "Download/TeleVault";
        if (media) return f;
        return f.startsWith("Download/") || f.equals("Download") ? f : "Download/" + f;
    }

    /** "IMG.jpg" -> "IMG (1).jpg" so restore never overwrites silently. */
    public static String uniqueName(String name, int n) {
        if (n <= 0) return name;
        int dot = name == null ? -1 : name.lastIndexOf('.');
        if (dot <= 0) return name + " (" + n + ")";
        return name.substring(0, dot) + " (" + n + ")" + name.substring(dot);
    }

    /** Honest English result of one auto-backup scan. No silent failure:
     *  an error or a permission problem is named, with the counts seen. */
    public static String scanMessage(int found, int newFiles, int queued,
                                     String error, boolean partialPermission,
                                     boolean dailyLimitReached) {
        return scanMessage(found, 0, newFiles, queued, error,
                partialPermission, dailyLimitReached);
    }

    public static String scanMessage(int found, int folders, int newFiles, int queued,
                                     String error, boolean partialPermission,
                                     boolean dailyLimitReached) {
        if (error != null && !error.isEmpty())
            return "Camera scan failed: " + error;
        if (found == 0) {
            if (partialPermission)
                return "Found 0 files. Photos permission is limited — "
                        + "set TeleVault to Allow all in phone Settings.";
            return "Found 0 files — check Photos permission (Allow all).";
        }
        String base = "Found " + found + " file" + (found == 1 ? "" : "s")
                + (folders > 0 ? " in " + folders + " folder" + (folders == 1 ? "" : "s") : "")
                + ", " + newFiles + " new";
        if (queued > 0) return base + " — uploading " + queued + ".";
        if (newFiles > 0 && dailyLimitReached)
            return base + " — daily limit reached, resumes tomorrow.";
        if (newFiles > 0) return base + " — none queued, see Settings for the last scan.";
        return base + " — everything is already backed up.";
    }

    /** Seconds from a FLOOD_WAIT_n error, or -1 if not a flood wait. */
    public static int floodWaitSeconds(String raw) {
        if (raw == null) return -1;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("FLOOD_WAIT_(\\d+)").matcher(raw.toUpperCase(Locale.US));
        if (!m.find()) return -1;
        try { return Integer.parseInt(m.group(1)); } catch (Exception e) { return -1; }
    }

    /** Milliseconds until just after next Asia/Dhaka midnight. */
    public static long millisUntilTomorrow(long nowMillis) {
        java.util.Calendar c = java.util.Calendar.getInstance(
                java.util.TimeZone.getTimeZone("Asia/Dhaka"));
        c.setTimeInMillis(nowMillis);
        c.add(java.util.Calendar.DAY_OF_MONTH, 1);
        c.set(java.util.Calendar.HOUR_OF_DAY, 0);
        c.set(java.util.Calendar.MINUTE, 1);
        c.set(java.util.Calendar.SECOND, 0);
        c.set(java.util.Calendar.MILLISECOND, 0);
        return Math.max(60_000L, c.getTimeInMillis() - nowMillis);
    }

    static String enc(String s) {
        try { return java.net.URLEncoder.encode(s, "UTF-8"); }
        catch (Exception e) { return s; }
    }
    static String dec(String s) {
        try { return java.net.URLDecoder.decode(s, "UTF-8"); }
        catch (Exception e) { return s; }
    }
}
