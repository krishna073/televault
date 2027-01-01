package com.krishna073.televault;

import java.util.Locale;

/** Pure-JVM helpers: caption metadata, dedupe keys, formatting. Unit-tested. */
public final class Meta {
    private Meta() {}

    public static final String PREFIX = "TELEVAULT/1";
    public static final long MAX_FILE_BYTES = 2_000_000_000L; // Telegram non-Premium limit ~2GB

    /** Clean caption (v1.0.5+, Krishna chose "name + folder"): the document
     *  keeps its original file name and the caption is one readable line,
     *  "📁 Pictures / Screenshots". Hash/source/exact-path metadata lives in
     *  the hidden televault-index.json channel file (VaultIndex), not here.
     *  Legacy TELEVAULT/1 captions are still parsed below. */
    public static String makeCaption(String folder, String name) {
        return makeCaption(folder, name, null, 0);
    }

    public static String makeCaption(String folder, String name, String hash, long sourceId) {
        return "\uD83D\uDCC1 " + folderCaptionDisplay(folder);
    }

    /** Readable folder for a caption: "DCIM / Camera",
     *  "Pictures / Screenshots"; long app paths collapse to the folder the
     *  user recognises ("Android/media/com.whatsapp/WhatsApp/Media/
     *  WhatsApp Images" -> "WhatsApp Images"). Exact path is in the index. */
    public static String folderCaptionDisplay(String folder) {
        String f = folder == null ? "" : folder.trim().replace('\\', '/');
        while (f.startsWith("/")) f = f.substring(1);
        while (f.endsWith("/")) f = f.substring(0, f.length() - 1);
        if (f.isEmpty() || f.equals("All files")) return "All files";
        String lower = f.toLowerCase(Locale.US);
        if (lower.startsWith("android/media/") || lower.startsWith("android/data/"))
            return folderDisplayName(f);
        return f.replace("/", " / ");
    }

    /** Folder path back from a clean caption line: "Pictures / Screenshots"
     *  -> "Pictures/Screenshots" (exact); a display-only name like
     *  "WhatsApp Images" stays as-is until the channel index merge restores
     *  the exact path. */
    public static String folderFromCaptionDisplay(String display) {
        if (display == null) return "All files";
        String d = display.trim();
        if (d.isEmpty()) return "All files";
        StringBuilder sb = new StringBuilder();
        for (String seg : d.split("/")) {
            String t = seg.trim();
            if (t.isEmpty()) continue;
            if (sb.length() > 0) sb.append('/');
            sb.append(t);
        }
        return sb.length() == 0 ? "All files" : sb.toString();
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
        if (lines.length == 0) return p;
        String first = lines[0].trim();
        // Clean caption (v1.0.5+): "📁 Pictures / Screenshots". The file
        // name is the document's own original name (fallbackName).
        if (first.startsWith("\uD83D\uDCC1")) {
            p.ours = true;
            p.folder = folderFromCaptionDisplay(
                    first.substring("\uD83D\uDCC1".length()).trim());
            return p;
        }
        // Legacy caption (v1.0–v1.0.4): TELEVAULT/1 + encoded fields.
        if (!PREFIX.equals(first)) return p;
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

    /** Queue cap for a NEW scan: today's remaining allowance minus files
     *  already waiting in the upload queue. Without subtracting pending,
     *  every extra scan stacked another allowance-worth on the queue
     *  (108 "in progress" under a 50/day limit, 30 Dec 2026). */
    public static int effectiveQueueCap(boolean limitOn, int countToday, int limit,
                                        int maxItems, int alreadyPending) {
        return Math.max(0, queueCap(limitOn, countToday, limit, maxItems)
                - Math.max(0, alreadyPending));
    }

    /** Upload stall watchdog: warn after 60s without progress, move on
     *  after the size-scaled bound so one stuck file cannot block the
     *  queue forever. A file is skipped to Needs attention on its
     *  second stall (v1.0.11): three stalls per file across a 49-file
     *  queue meant a dead connection silently rotated for over an
     *  hour with nothing succeeding, failing or being reported
     *  (1 Jan 2027, 203 files / Today 38/100 for a full hour). */
    public static final long STALL_WARN_MS = 60_000L;
    public static final long STALL_RETRY_MS = 180_000L;
    public static final int MAX_STALL_RETRIES = 1;

    /** Consecutive no-progress stalls (different files, no progress or
     *  success in between) that mean the Telegram connection itself is
     *  dead, not the files: restart the connection instead of
     *  rotating the queue silently (v1.0.11). */
    public static final int CONNECTION_DEAD_STALLS = 3;
    /** Minimum gap between connection restarts, so a still-dead
     *  connection cannot loop restarts back to back. */
    public static final long RECONNECT_COOLDOWN_MS = 120_000L;

    public static boolean shouldReconnect(int consecutiveNoProgressStalls,
                                          long lastReconnectAtMillis,
                                          long nowMillis) {
        if (consecutiveNoProgressStalls < CONNECTION_DEAD_STALLS) return false;
        return lastReconnectAtMillis == 0
                || nowMillis - lastReconnectAtMillis >= RECONNECT_COOLDOWN_MS;
    }

    /** Honest elapsed-stall text for Home: "45s", "3m 20s", "1h 5m". */
    public static String stallElapsedText(long elapsedMs) {
        long s = Math.max(0, elapsedMs / 1000);
        if (s < 60) return s + "s";
        long m = s / 60;
        if (m < 60) return m + "m " + (s % 60) + "s";
        return (m / 60) + "h " + (m % 60) + "m";
    }

    /** 0 = progressing, 1 = waiting (show honest status), 2 = retry/skip. */
    public static int stallState(long lastProgressAtMillis, long nowMillis) {
        return stallState(lastProgressAtMillis, nowMillis, -1);
    }

    /** Per-file stall bound scaled by size: a small file (the Facebook
     *  mp4 Krishna saw stuck at 0%) gets 90s, not minutes of silence. */
    public static long stallRetryMs(long fileSize) {
        if (fileSize >= 0 && fileSize <= 10L * 1024 * 1024) return 90_000L;
        if (fileSize >= 0 && fileSize <= 100L * 1024 * 1024) return 150_000L;
        return 240_000L;
    }

    public static int stallState(long lastProgressAtMillis, long nowMillis,
                                 long fileSize) {
        long idle = nowMillis - lastProgressAtMillis;
        long retry = stallRetryMs(fileSize);
        if (idle >= retry) return 2;
        if (idle >= Math.min(STALL_WARN_MS, retry / 3)) return 1;
        return 0;
    }

    /** Does a TDLib file update belong to the uploading job? Match by id,
     *  by local path (TDLib may renumber the uploading file), or by an
     *  actively-uploading remote file of exactly the same size. Missing
     *  this match is how progress sits at 0% while the upload moves. */
    public static boolean progressMatches(int fileId, int currentFileId,
                                          String localPath, String currentPath,
                                          boolean uploadingActive,
                                          long remoteFileSize, long currentSize) {
        if (currentFileId != 0 && fileId == currentFileId) return true;
        if (localPath != null && !localPath.isEmpty()
                && localPath.equals(currentPath)) return true;
        return uploadingActive && currentSize > 0 && remoteFileSize == currentSize;
    }

    /** Middle-truncate a long file name for status lines:
     *  "AQMtS5fCgu9a...long....mp4" stays one line, extension visible. */
    public static String shortName(String name, int maxLen) {
        if (name == null) return "";
        if (maxLen < 8 || name.length() <= maxLen) return name;
        int tail = Math.min(12, maxLen / 3);
        int head = maxLen - tail - 1;
        return name.substring(0, head) + "\u2026" + name.substring(name.length() - tail);
    }

    /** After a stall: 1 = retry after the queue, 2 = skip for next scan.
     *  A skipped file is never marked done, so it is not lost. */
    public static int stallAction(int stallRetriesSoFar) {
        return stallRetriesSoFar >= MAX_STALL_RETRIES ? 2 : 1;
    }

    /** Copy-cache budget across ALL scans, not per scan: copies already on
     *  disk (queued from an earlier scan) count against the cap. One file
     *  larger than the cap may still queue alone so big videos can go. */
    public static boolean copyFits(long existingBytes, long copiedThisScan,
                                   long fileSize, long capBytes, int queuedThisScan) {
        if (queuedThisScan == 0 && existingBytes == 0) return true;
        return existingBytes + copiedThisScan + Math.max(0, fileSize) <= capBytes;
    }

    // ---- Needs attention (failed uploads, persistent) ----
    /** Identity of a failed file: media key when known, else name+folder. */
    public static String failedKey(String mediaKey, String name, String folder) {
        if (mediaKey != null && !mediaKey.isEmpty()) return "m:" + mediaKey;
        return "n:" + (name == null ? "" : name) + "|" + (folder == null ? "" : folder);
    }

    /** One persisted failed-upload record, tab-joined and URL-encoded so
     *  any file name/folder survives: key, name, folder, size, reason,
     *  timeSeconds, mediaKey, sourcePath. */
    public static String encodeFailed(String name, String folder, long size,
                                      String reason, long timeSeconds,
                                      String mediaKey, String sourcePath) {
        return enc(failedKey(mediaKey, name, folder)) + "\t" + enc(name == null ? "" : name)
                + "\t" + enc(folder == null ? "" : folder) + "\t" + size
                + "\t" + enc(reason == null ? "" : reason) + "\t" + timeSeconds
                + "\t" + enc(mediaKey == null ? "" : mediaKey)
                + "\t" + enc(sourcePath == null ? "" : sourcePath);
    }

    /** Returns {key,name,folder,size,reason,timeSeconds,mediaKey,sourcePath}
     *  or null for a malformed line. */
    public static String[] decodeFailed(String line) {
        if (line == null) return null;
        String[] p = line.split("\t", -1);
        if (p.length < 8) return null;
        return new String[]{dec(p[0]), dec(p[1]), dec(p[2]), p[3],
                dec(p[4]), p[5], dec(p[6]), dec(p[7])};
    }

    /** Calm behaviour: a listed failure is not silently re-queued by auto
     *  scans again the same Asia/Dhaka day (no loop); Retry all works any
     *  time, and a later day's scan may try it again. */
    public static boolean failedBlocksScan(long failedTimeSeconds, long nowMillis) {
        if (failedTimeSeconds <= 0) return false;
        return todayKey(failedTimeSeconds * 1000L).equals(todayKey(nowMillis));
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

    /** photo | video | file from the file name (live counts use this the
     *  moment an upload lands, before any channel refresh). */
    public static String kindForName(String name) {
        String n = name == null ? "" : name.toLowerCase(java.util.Locale.US);
        if (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png")
                || n.endsWith(".webp") || n.endsWith(".heic") || n.endsWith(".gif"))
            return "photo";
        if (n.endsWith(".mp4") || n.endsWith(".mov") || n.endsWith(".mkv")
                || n.endsWith(".webm") || n.endsWith(".3gp"))
            return "video";
        return "file";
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

    /** Card title for a folder: last path segment, Google Photos style.
     *  "DCIM/Camera" -> "Camera", "WhatsApp/Media/WhatsApp Images" ->
     *  "WhatsApp Images". The exact path is still shown small on the card. */
    public static String folderDisplayName(String folder) {
        if (folder == null) return "All files";
        String f = folder.trim().replace('\\', '/');
        while (f.endsWith("/")) f = f.substring(0, f.length() - 1);
        if (f.isEmpty()) return "All files";
        int slash = f.lastIndexOf('/');
        String last = slash >= 0 ? f.substring(slash + 1).trim() : f;
        return last.isEmpty() ? f : last;
    }

    /** "1 item" / "3,036 items" — backed-up count only; a per-folder phone
     *  total is shown only when a scan actually stored one (it does not yet),
     *  so the card never invents a denominator. */
    public static String itemsLabel(int n) {
        String grouped = java.text.NumberFormat.getNumberInstance(Locale.US)
                .format(Math.max(0, n));
        return grouped + (n == 1 ? " item" : " items");
    }

    /** Status badge on a folder cover. "✓ Safe" means files from this folder
     *  are backed up in the vault; it does not claim the whole phone folder
     *  is finished (that total is not stored). */
    public static String folderBadge(boolean autoEnabled, int backedUp) {
        if (!autoEnabled) return "OFF";
        return backedUp > 0 ? "\u2713 Safe" : "ON";
    }

    /** Folder cards: most backed-up first (Camera before Telegram), then
     *  display name, then exact path so equal names stay deterministic. */
    public static int compareFolders(String a, int countA, String b, int countB) {
        if (countA != countB) return Integer.compare(countB, countA);
        int byName = folderDisplayName(a).compareToIgnoreCase(folderDisplayName(b));
        if (byName != 0) return byName;
        return String.valueOf(a).compareToIgnoreCase(String.valueOf(b));
    }

    /** Date-group key for the inside-folder grid, Asia/Dhaka day of the
     *  date the index honestly stores (the backup/message date). */
    public static String dateGroupKey(long epochSeconds) {
        return epochSeconds <= 0 ? "earlier" : todayKey(epochSeconds * 1000L);
    }

    /** "Today" / "Yesterday" / "28 Dec 2026" for a grid section header. */
    public static String dateGroupLabel(long epochSeconds, long nowMillis) {
        if (epochSeconds <= 0) return "Earlier";
        String key = dateGroupKey(epochSeconds);
        if (key.equals(todayKey(nowMillis))) return "Today";
        if (key.equals(todayKey(nowMillis - 86400_000L))) return "Yesterday";
        java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat(
                "d MMM yyyy", Locale.US);
        fmt.setTimeZone(java.util.TimeZone.getTimeZone("Asia/Dhaka"));
        return fmt.format(new java.util.Date(epochSeconds * 1000L));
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

    // ---- v1.0.7 honesty fixes ----
    /** A channel reconciliation that returns far fewer files than we
     *  already know about is partial (history not loaded yet), never a
     *  reason to shrink the vault count. */
    public static boolean partialScan(int knownCount, int scannedCount) {
        return knownCount >= 10 && scannedCount < knownCount / 2;
    }

    public static String takeoverSuccessNote(int other) {
        return "Account " + other + " is an administrator of the TELEVAULT channel. "
                + "If one account is lost, the other keeps full control of every file.";
    }

    public static boolean isTakeoverSuccess(String note, int other) {
        return note != null && note.equals(takeoverSuccessNote(other));
    }

    /** A failed re-add attempt must never overwrite a known-good
     *  takeover state: Account 2 already being admin is exactly why
     *  Telegram rejects adding it again (31 Dec 2026 false warning). */
    public static String noteAfterTakeoverFailure(String existing, int other,
                                                  String failureNote) {
        return isTakeoverSuccess(existing, other) ? existing : failureNote;
    }

    /** Krishna's rule (31 Dec 2026): auto upload starts 10 seconds after
     *  entering the app, never the instant it opens. Manual actions and
     *  batch-end refill are not delayed. */
    public static final long AUTO_UPLOAD_DELAY_MS = 10_000L;

    /** Should opening the app (or finishing a batch) rescan phone folders
     *  and refill the upload queue? The queue is memory-only, so without
     *  this a killed process silently stops the day's backup short of
     *  the daily limit (28/100 on 31 Dec 2026). */
    public static boolean shouldAutoRescan(boolean autoBackupOn, boolean wifiOnly,
                                           boolean unmetered, boolean dailyLimitReached,
                                           boolean scanAlreadyRunning,
                                           boolean otherUploaderRunning) {
        if (!autoBackupOn || scanAlreadyRunning || otherUploaderRunning) return false;
        if (dailyLimitReached) return false;
        return !wifiOnly || unmetered;
    }

    // ---- Persistent auto-scan demand (v1.0.13) ----
    // v1.0.12 auto backup was one-shot: any condition unmet at the
    // 10-second timer fire (connection not ready, Wi-Fi check during
    // a Wi-Fi/LTE switch, uploader marked running) silently dropped
    // the scan forever, so Krishna had to press "Back up new files
    // now" by hand (1 Jan 2027). The demand now stays pending and
    // retries until a scan really runs, and Home says why it waits.
    public static final long AUTO_RESCAN_RETRY_MS = 30_000L;
    public static final int AUTO_WAIT_READY = 0;
    public static final int AUTO_WAIT_DELAY = 1;      // 10s entry rule
    public static final int AUTO_WAIT_OFF = 2;
    public static final int AUTO_WAIT_LIMIT = 3;
    public static final int AUTO_WAIT_WIFI = 4;
    public static final int AUTO_WAIT_CONNECTION = 5;
    public static final int AUTO_WAIT_PERMISSION = 6;
    public static final int AUTO_WAIT_BUSY = 7;       // scan/other queue

    /** Why a pending auto scan cannot run yet (AUTO_WAIT_READY = run
     *  it now). uploaderBusy means our own uploader is running WITH
     *  files queued; a paused uploader with an empty queue must not
     *  block the scan that would refill it. */
    public static int autoScanWaitReason(boolean autoBackupOn, boolean wifiOnly,
                                         boolean unmetered,
                                         boolean dailyLimitReached,
                                         boolean scanAlreadyRunning,
                                         boolean otherUploaderRunning,
                                         boolean uploaderBusy,
                                         boolean connectionReady,
                                         boolean permissionGranted) {
        if (!autoBackupOn) return AUTO_WAIT_OFF;
        if (dailyLimitReached) return AUTO_WAIT_LIMIT;
        if (!connectionReady) return AUTO_WAIT_CONNECTION;
        if (wifiOnly && !unmetered) return AUTO_WAIT_WIFI;
        if (!permissionGranted) return AUTO_WAIT_PERMISSION;
        if (scanAlreadyRunning || otherUploaderRunning || uploaderBusy)
            return AUTO_WAIT_BUSY;
        return AUTO_WAIT_READY;
    }

    /** Transient waits keep the demand pending and retry; off/limit
     *  are Krishna's own settings and end the demand honestly. */
    public static boolean autoScanShouldRetry(int waitReason) {
        return waitReason != AUTO_WAIT_READY
                && waitReason != AUTO_WAIT_OFF
                && waitReason != AUTO_WAIT_LIMIT;
    }

    /** Honest Home line while auto backup waits (screenshot-readable). */
    public static String autoScanWaitText(int waitReason) {
        switch (waitReason) {
            case AUTO_WAIT_DELAY:
                return "Auto backup will start in a few seconds\u2026";
            case AUTO_WAIT_WIFI:
                return "Auto backup waiting for Wi-Fi\u2026";
            case AUTO_WAIT_CONNECTION:
                return "Auto backup waiting for Telegram connection\u2026";
            case AUTO_WAIT_PERMISSION:
                return "Auto backup needs photo/video permission";
            case AUTO_WAIT_BUSY:
                return "Auto backup will check again shortly\u2026";
            default:
                return "";
        }
    }

    /** The 10-second entry deadline is fixed by the FIRST scheduling:
     *  repeated onReady callbacks from a flapping connection must not
     *  postpone auto backup forever. */
    public static long autoScanDeadline(long existingDeadlineAt, long now,
                                        boolean entryDelay) {
        if (existingDeadlineAt > 0) return existingDeadlineAt;
        return now + (entryDelay ? AUTO_UPLOAD_DELAY_MS : 0);
    }

    // ---- Connecting-screen timeout (v1.0.13) ----
    // Leaving and re-entering could leave the app on "Connecting…"
    // forever when the ready callback was missed or the channel
    // lookup hung (1 Jan 2027). Connecting now escalates to safe
    // Home; a late onReady still recovers the session by itself.
    public static final long CONNECTING_TIMEOUT_MS = 25_000L;

    public static boolean connectingTimedOut(long connectingSinceAt, long now) {
        return connectingSinceAt > 0
                && now - connectingSinceAt >= CONNECTING_TIMEOUT_MS;
    }

    /** Honest Home status line. "All backed up" only when a real scan
     *  found nothing left to upload — not merely because nothing is
     *  uploading right now. */
    public static String homeStatus(boolean uploading, boolean checking,
                                    boolean autoBackupOn, boolean dailyLimitReached,
                                    long lastScanAtSeconds, int lastScanNewFiles,
                                    String lastScanError) {
        if (uploading) return "Backing up\u2026";
        if (checking) return "Checking vault\u2026";
        if (!autoBackupOn) return "Auto backup is off";
        if (lastScanAtSeconds <= 0) return "Checking vault\u2026";
        if (lastScanError != null && !lastScanError.isEmpty())
            return "Backup needs a check";
        if (lastScanNewFiles <= 0) return "All backed up";
        if (dailyLimitReached) return "Daily limit reached";
        return "More to back up";
    }

    // ---- Connection recovery (v1.0.12) ----
    // v1.0.11 detected a dead connection honestly but its reconnect
    // opened a new TDLib client before the old one had closed, so the
    // two fought over one database and "reconnecting…" ran forever
    // (7+ minutes, 1 Jan 2027). Recovery is now a bounded ladder:
    // soft probe, proper close-then-open restart (twice), then an
    // honest pause with periodic retry. Files stay queued throughout.
    public static final int RECOVERY_SOFT = 1;    // SetNetworkType + probe
    public static final int RECOVERY_RESTART = 2; // close fully, then reopen
    public static final int RECOVERY_PAUSE = 3;   // honest pause, retry later
    public static final int MAX_RECOVERY_ATTEMPTS = 3;
    public static final long RECOVERY_PAUSE_RETRY_MS = 5 * 60_000L;
    public static final long PROBE_TIMEOUT_MS = 20_000L;
    public static final long RESTART_READY_TIMEOUT_MS = 60_000L;
    public static final String CONNECTION_PAUSED_TEXT =
            "Connection could not be restored \u2014 uploads paused, "
            + "will retry automatically.";

    /** What recovery attempt N (1-based) should do. */
    public static int recoveryAction(int attempt) {
        if (attempt <= 1) return RECOVERY_SOFT;
        if (attempt <= MAX_RECOVERY_ATTEMPTS) return RECOVERY_RESTART;
        return RECOVERY_PAUSE;
    }

    /** Screenshot-readable recovery status: step + elapsed, so one
     *  screenshot shows exactly where recovery is stuck. */
    public static String reconnectStatusText(int attempt, String phase,
                                             long elapsedMs) {
        return "Reconnecting\u2026 attempt " + Math.max(1, attempt)
                + ", " + phase + " (" + stallElapsedText(elapsedMs) + ")";
    }

    /** Only the current TDLib client's updates may touch app state.
     *  A closing client's late AuthorizationStateClosed /
     *  WaitTdlibParameters once corrupted the new client's state and
     *  left ready=false forever (v1.0.11 field failure). */
    public static boolean acceptGeneration(int updateGeneration,
                                           int currentGeneration) {
        return updateGeneration == currentGeneration && currentGeneration > 0;
    }

    // Network kinds told to TDLib via SetNetworkType.
    public static final int NET_NONE = 0;
    public static final int NET_WIFI = 1;
    public static final int NET_MOBILE = 2;
    public static final int NET_OTHER = 3;

    public static int networkKind(boolean hasNetwork, boolean wifi,
                                  boolean mobile) {
        if (!hasNetwork) return NET_NONE;
        if (wifi) return NET_WIFI;
        if (mobile) return NET_MOBILE;
        return NET_OTHER;
    }

    /** Wi-Fi-only uploads must pause honestly on metered data instead
     *  of silently uploading over LTE after a network switch. */
    public static boolean wifiOnlyBlocks(boolean wifiOnly, boolean unmetered) {
        return wifiOnly && !unmetered;
    }

    public static final String WIFI_PAUSED_TEXT =
            "Wi-Fi only is on \u2014 uploads paused until Wi-Fi returns.";

    // ---- Persisted upload queue (v1.0.13, stability) ----
    // The queue was memory-only: app death lost it and only a
    // rescan refilled auto media. Jobs now persist as plain lines
    // so the exact queue survives; one simple format, no new store.
    public static String encodeQueueJob(String path, String name,
                                        String folder, String mediaKey,
                                        String hash, long sourceId,
                                        String sourcePath,
                                        boolean deleteAfter) {
        return enc(path == null ? "" : path) + "\t"
                + enc(name == null ? "" : name) + "\t"
                + enc(folder == null ? "" : folder) + "\t"
                + enc(mediaKey == null ? "" : mediaKey) + "\t"
                + enc(hash == null ? "" : hash) + "\t" + sourceId + "\t"
                + enc(sourcePath == null ? "" : sourcePath) + "\t"
                + (deleteAfter ? "1" : "0");
    }

    /** {path,name,folder,mediaKey,hash,sourceId,sourcePath,deleteAfter}
     *  or null for a malformed line. */
    public static String[] decodeQueueJob(String line) {
        if (line == null || line.isEmpty()) return null;
        String[] p = line.split("\t", -1);
        if (p.length < 8 || p[0].isEmpty()) return null;
        return new String[]{dec(p[0]), dec(p[1]), dec(p[2]), dec(p[3]),
                dec(p[4]), p[5], dec(p[6]), p[7]};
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
