import com.krishna073.televault.Meta;
import com.krishna073.televault.PreviewCache;
import com.krishna073.televault.UpdateCheck;
import com.krishna073.televault.VaultIndex;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;

public class MetaTest {
    static int passed = 0;
    static void check(boolean cond, String name) {
        if (!cond) throw new AssertionError("FAIL: " + name);
        passed++;
        System.out.println("ok - " + name);
    }
    static File writeBytes(File f, int bytes, long modified) throws Exception {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(new byte[bytes]);
        }
        f.setLastModified(modified);
        return f;
    }

    public static void main(String[] args) throws Exception {
        // Clean caption (v1.0.5): one readable folder line, no metadata.
        String cap = Meta.makeCaption("Pictures/Screenshots", "IMG 001.jpg", "abc123", 4242);
        check(cap.equals("\uD83D\uDCC1 Pictures / Screenshots"),
                "clean caption is folder only");
        check(!cap.contains("hash") && !cap.contains("abc123") && !cap.contains("%2F"),
                "clean caption carries no encoded metadata");
        Meta.Parsed p = Meta.parseCaption(cap, "IMG 001.jpg");
        check(p.ours, "clean caption recognised as ours");
        check(p.folder.equals("Pictures/Screenshots"), "clean caption exact folder back");
        check(p.name.equals("IMG 001.jpg"), "name is original document name");
        check(Meta.makeCaption("DCIM/Camera", "x.jpg")
                .equals("\uD83D\uDCC1 DCIM / Camera"), "clean caption DCIM/Camera");
        check(Meta.makeCaption(
                "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images",
                "IMG-1.jpg").equals("\uD83D\uDCC1 WhatsApp Images"),
                "long WhatsApp path collapses to display folder");
        check(Meta.makeCaption("All files", "x.pdf")
                .equals("\uD83D\uDCC1 All files"), "clean caption All files");
        Meta.Parsed pw = Meta.parseCaption("\uD83D\uDCC1 WhatsApp Images", "IMG-1.jpg");
        check(pw.ours && pw.folder.equals("WhatsApp Images"),
                "display-only folder parsed until index merge");

        // Legacy caption (v1.0-v1.0.4) still parses fully.
        String legacy = "TELEVAULT/1\nfolder=Android%2Fmedia%2Fcom.whatsapp%2FWhatsApp"
                + "%2FMedia%2FWhatsApp+Images\nname=IMG-20260607-WA0019.jpg"
                + "\nhash=c0a350f9\nsrc=21119";
        Meta.Parsed pl = Meta.parseCaption(legacy,
                "21119-236690164395558-IMG-20260607-WA0019.jpg");
        check(pl.ours, "legacy caption recognised");
        check(pl.folder.equals("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images"),
                "legacy exact folder decoded");
        check(pl.name.equals("IMG-20260607-WA0019.jpg"),
                "legacy original name beats prefixed document name");
        check(pl.hash.equals("c0a350f9") && pl.sourceId == 21119,
                "legacy hash/source still read");
        // Dedupe identity is the same across caption formats.
        check(Meta.dedupeKey(pl.name, 367700)
                .equals(Meta.dedupeKey("IMG-20260607-WA0019.jpg", 367700)),
                "dedupe same across legacy and clean formats");

        Meta.Parsed p3 = Meta.parseCaption("just a normal caption", "doc.pdf");
        check(!p3.ours && p3.name.equals("doc.pdf") && p3.folder.equals("All files"),
                "foreign caption falls back");

        check(Meta.dedupeKey("Photo.JPG", 100).equals(Meta.dedupeKey("photo.jpg", 100)),
                "dedupe key case-insensitive");
        check(!Meta.dedupeKey("photo.jpg", 100).equals(Meta.dedupeKey("photo.jpg", 101)),
                "dedupe key size matters");
        check(Meta.mediaKey(1, 2, 3).equals("1|2|3"), "media key format");

        check(Meta.tooBig(2_000_000_001L), "over 2GB is too big");
        check(!Meta.tooBig(2_000_000_000L), "exactly 2GB allowed");
        check(!Meta.tooBig(-1), "unknown size not blocked");

        check(Meta.humanSize(500).equals("500 B"), "human B");
        check(Meta.humanSize(1536).equals("1.5 KB"), "human KB");
        check(Meta.humanSize(5_000_000).equals("4.8 MB"), "human MB");

        check(Meta.maskPhone("+8801712345678").equals("+880•••678"), "phone masked");
        check(Meta.friendlyError("FLOOD_WAIT_42").contains("42 seconds"), "flood wait seconds");
        check(Meta.friendlyError("PHONE_CODE_INVALID").contains("wrong"), "bad code message");
        check(Meta.friendlyError("API_ID_INVALID").contains("my.telegram.org"), "bad api message");

        // daily limit logic
        check(Meta.limitReached(true, 50, 50), "limit reached at 50/50");
        check(!Meta.limitReached(true, 49, 50), "not reached at 49/50");
        check(!Meta.limitReached(false, 500, 50), "limit off never blocks");
        check(Meta.limitReached(true, 100, 100), "limit reached at 100/100");
        // Asia/Dhaka date: 2026-12-30T18:30:00Z is already 2026-12-31 in Dhaka (UTC+6)
        long utc1830 = java.time.Instant.parse("2026-12-30T18:30:00Z").toEpochMilli();
        check(Meta.todayKey(utc1830).equals("2026-12-31"), "Dhaka date rolls over at 18:00 UTC");
        long utc1700 = java.time.Instant.parse("2026-12-30T17:00:00Z").toEpochMilli();
        check(Meta.todayKey(utc1700).equals("2026-12-30"), "Dhaka date before midnight");
        long until = Meta.millisUntilTomorrow(utc1700);
        check(until > 3600_000L && until <= 3660_000L, "millis until tomorrow ~1h");
        check(Meta.floodWaitSeconds("FLOOD_WAIT_42") == 42, "flood wait parse");
        check(Meta.floodWaitSeconds("PHONE_CODE_INVALID") == -1, "non-flood error");
        check(Meta.floodWaitSeconds(null) == -1, "null flood parse");

        // update check (redirect route, no GitHub API)
        check("1.0.1".equals(UpdateCheck.parseTagFromLocation(
                "https://github.com/krishna073/televault/releases/tag/v1.0.1")), "tag parse v1.0.1");
        check(UpdateCheck.parseTagFromLocation("https://github.com/login") == null, "non-tag location null");
        check(UpdateCheck.parseTagFromLocation(null) == null, "null location null");
        check(UpdateCheck.isNewer("1.0.1", "1.0"), "1.0.1 newer than 1.0");
        check(!UpdateCheck.isNewer("1.0.1", "1.0.1"), "same version not newer");
        check(!UpdateCheck.isNewer("1.0", "1.0.1"), "older not newer");
        check(UpdateCheck.isNewer("1.10", "1.9"), "1.10 newer than 1.9");
        check(UpdateCheck.assetUrlFor("1.0.1").equals(
                "https://github.com/krishna073/televault/releases/download/v1.0.1/televault.apk"),
                "asset name exactly televault.apk");
        check(!UpdateCheck.LATEST_PAGE_URL.contains("api.github.com"), "no GitHub API route");

        check(UpdateCheck.isNewer("1.0.2", "1.0.1"), "1.0.2 newer than 1.0.1");
        check(PreviewCache.CAP_BYTES == 200L * 1024 * 1024, "preview cache cap is 200 MB");

        // preview cache eviction: cap, oldest first, non-cache files untouched
        File root = Files.createTempDirectory("televault-cache-test").toFile();
        File cacheDir = new File(root, "preview-cache");
        cacheDir.mkdirs();
        File downloads = new File(root, "Downloads-TeleVault");
        downloads.mkdirs();
        File original = writeBytes(new File(downloads, "original.jpg"), 5000, 1000);
        File index = writeBytes(new File(root, "index.tsv"), 2000, 1000);
        long t = System.currentTimeMillis() - 100000;
        File old1 = writeBytes(new File(cacheDir, "preview-1.jpg"), 400, t);
        File old2 = writeBytes(new File(cacheDir, "preview-2.jpg"), 400, t + 1000);
        File newest = writeBytes(new File(cacheDir, "preview-3.jpg"), 400, t + 2000);
        check(PreviewCache.size(cacheDir) == 1200, "cache size sums cache files only");
        long freed = PreviewCache.enforceCap(cacheDir, 500);
        check(freed == 800, "eviction frees oldest bytes first");
        check(!old1.exists() && !old2.exists(), "oldest previews evicted");
        check(newest.exists(), "newest preview kept under cap");
        check(PreviewCache.size(cacheDir) <= 500, "cache at or under cap after eviction");
        check(original.exists() && original.length() == 5000, "downloaded original never evicted");
        check(index.exists(), "local index never evicted");

        // LRU: touching a file makes it survive the next eviction
        File a = writeBytes(new File(cacheDir, "preview-4.jpg"), 300, t + 3000);
        PreviewCache.touch(newest);
        PreviewCache.enforceCap(cacheDir, 450);
        check(!a.exists() && newest.exists(), "recently used preview survives (LRU)");

        // put() copies into cache and enforces the hard cap
        File src = writeBytes(new File(root, "thumb-source.png"), 300, t);
        File put = PreviewCache.put(cacheDir, 99, src);
        check(put != null && put.exists() && put.getName().equals("preview-99.png"),
                "put copies preview into cache");
        check(PreviewCache.find(cacheDir, 99) != null, "find returns cached preview");
        check(PreviewCache.size(cacheDir) <= PreviewCache.CAP_BYTES, "put keeps cache under 200 MB cap");

        long cleared = PreviewCache.clear(cacheDir);
        check(cleared > 0 && PreviewCache.size(cacheDir) == 0, "clear empties preview cache");
        check(original.exists() && index.exists(), "clear never touches originals or index");

        // auto-backup scan fix (v1.0.3): queue cap = remaining daily allowance
        check(Meta.queueCap(true, 2, 50, 100) == 48, "queue cap is remaining daily allowance");
        check(Meta.queueCap(true, 50, 50, 100) == 0, "queue cap zero at daily limit");
        check(Meta.queueCap(true, 60, 50, 100) == 0, "queue cap never negative");
        check(Meta.queueCap(false, 500, 50, 100) == 100, "limit off uses caller cap");
        check(Meta.queueCap(true, 0, 50, 10) == 10, "caller cap wins when smaller");

        // camera-file detection: Pixel DCIM/Camera, bucket fallback, screenshots excluded
        check(Meta.isCameraFile("DCIM/Camera/", "Camera"), "Pixel DCIM/Camera is camera");
        check(Meta.isCameraFile("dcim/camera/", null), "dcim path case-insensitive");
        check(Meta.isCameraFile("DCIM", null), "bare DCIM is camera");
        check(!Meta.isCameraFile("Pictures/Screenshots/", "Screenshots"), "screenshots are not camera");
        check(!Meta.isCameraFile("Download/", "Download"), "downloads are not camera");
        check(Meta.isCameraFile(null, "Camera"), "bucket Camera fallback");
        check(!Meta.isCameraFile(null, null), "unknown location is not camera");

        // honest scan messages (no silent failure)
        check(Meta.scanMessage(1240, 18, 3, 3, "", false, false)
                .equals("Found 1240 files in 18 folders, 3 new — uploading 3."),
                "scan message files in folders");
        check(Meta.scanMessage(0, 0, 0, "", false, false).contains("Allow all"),
                "scan message zero found names permission");
        check(Meta.scanMessage(0, 0, 0, "", true, false).contains("limited"),
                "scan message partial permission named");
        check(Meta.scanMessage(10, 0, 0, "", false, false).contains("already backed up"),
                "scan message all done");
        check(Meta.scanMessage(10, 5, 0, "", false, true).contains("daily limit"),
                "scan message daily limit");
        check(Meta.scanMessage(0, 0, 0, "IllegalArgumentException: Invalid token LIMIT", false, false)
                .contains("Invalid token LIMIT"), "scan message surfaces real error");

        // exact phone folders (TeraBox-style)
        check(Meta.normalizeFolderPath("DCIM/Camera/", "Camera").equals("DCIM/Camera"),
                "folder path exact DCIM/Camera");
        check(Meta.normalizeFolderPath("Pictures/Screenshots/", null).equals("Pictures/Screenshots"),
                "folder path exact Screenshots");
        check(Meta.normalizeFolderPath("WhatsApp/Media/WhatsApp Images/", null)
                .equals("WhatsApp/Media/WhatsApp Images"), "folder path WhatsApp exact");
        check(Meta.normalizeFolderPath("/DCIM//Camera/", null).equals("DCIM/Camera"),
                "folder path slashes normalised, case kept");
        check(Meta.normalizeFolderPath("../../etc/", null).equals("etc"),
                "folder path cannot escape with ..");
        check(Meta.normalizeFolderPath("", "Camera").equals("Camera"), "folder bucket fallback");
        check(Meta.normalizeFolderPath(null, null).equals("Phone"), "folder empty fallback");

        java.util.Set<String> disabled = new java.util.HashSet<>();
        check(Meta.folderAutoEnabled(disabled, "DCIM/Camera"), "folder auto on by default");
        disabled.add("Pictures/Screenshots");
        check(!Meta.folderAutoEnabled(disabled, "Pictures/Screenshots"), "folder toggle off filters");
        check(Meta.folderAutoEnabled(disabled, "DCIM/Camera"), "other folders stay on");

        check(Meta.restoreRelativePath("DCIM/Camera", "photo").equals("DCIM/Camera"),
                "restore photo to exact folder");
        check(Meta.restoreRelativePath("Pictures/Screenshots", "photo")
                .equals("Pictures/Screenshots"), "restore screenshot to exact folder");
        check(Meta.restoreRelativePath("Camera", "photo").equals("DCIM/Camera"),
                "legacy Camera restores to DCIM/Camera");
        check(Meta.restoreRelativePath("Documents/Tax", "file").equals("Download/Documents/Tax"),
                "other files restore under Downloads/same path");
        check(Meta.restoreRelativePath("Download/Receipts", "file").equals("Download/Receipts"),
                "download folder not doubled");
        check(Meta.uniqueName("IMG.jpg", 0).equals("IMG.jpg"), "unique name first");
        check(Meta.uniqueName("IMG.jpg", 1).equals("IMG (1).jpg"), "unique name never overwrites");
        check(Meta.uniqueName("archive.tar.gz", 2).equals("archive.tar (2).gz"),
                "unique name keeps extension");

        // folder cards (v1.0.4, Google Photos Collections style)
        check(Meta.folderDisplayName("DCIM/Camera").equals("Camera"),
                "display name DCIM/Camera -> Camera");
        check(Meta.folderDisplayName("Pictures/Screenshots").equals("Screenshots"),
                "display name Screenshots");
        check(Meta.folderDisplayName("WhatsApp/Media/WhatsApp Images")
                .equals("WhatsApp Images"), "display name WhatsApp Images");
        check(Meta.folderDisplayName("Download").equals("Download"),
                "display name single segment");
        check(Meta.folderDisplayName("DCIM/Camera/").equals("Camera"),
                "display name trailing slash");
        check(Meta.folderDisplayName("Family").equals("Family"),
                "display name manual folder");
        check(Meta.folderDisplayName("").equals("All files")
                && Meta.folderDisplayName(null).equals("All files"),
                "display name empty fallback");
        check(Meta.itemsLabel(3036).equals("3,036 items"), "items label grouped");
        check(Meta.itemsLabel(496).equals("496 items"), "items label plain");
        check(Meta.itemsLabel(1).equals("1 item"), "items label singular");
        check(Meta.itemsLabel(0).equals("0 items"), "items label zero");
        check(Meta.folderBadge(true, 21).equals("\u2713 Safe"), "badge safe when backed up");
        check(Meta.folderBadge(true, 0).equals("ON"), "badge ON when empty");
        check(Meta.folderBadge(false, 21).equals("OFF"), "badge OFF wins over safe");
        check(Meta.compareFolders("DCIM/Camera", 3036, "Pictures/Screenshots", 496) < 0,
                "folder sort biggest first");
        check(Meta.compareFolders("Telegram", 7, "Facebook", 12) > 0,
                "folder sort smaller later");
        check(Meta.compareFolders("DCIM/Camera", 5, "Pictures/Camera", 5) < 0,
                "folder sort equal counts by path");

        // date grouping for the inside-folder grid (Asia/Dhaka)
        long nowMs = java.time.Instant.parse("2026-12-30T07:53:00Z").toEpochMilli();
        check(Meta.dateGroupLabel(nowMs / 1000, nowMs).equals("Today"),
                "date group today");
        check(Meta.dateGroupLabel(nowMs / 1000 - 86400, nowMs).equals("Yesterday"),
                "date group yesterday");
        check(Meta.dateGroupLabel(nowMs / 1000 - 2 * 86400, nowMs)
                .equals("28 Dec 2026"), "date group older date");
        check(Meta.dateGroupLabel(0, nowMs).equals("Earlier"), "date group unknown");
        check(Meta.dateGroupKey(nowMs / 1000).equals("2026-12-30"),
                "date group key Dhaka day");
        // 18:30 UTC is already the next day in Dhaka
        long lateUtc = java.time.Instant.parse("2026-12-30T18:30:00Z").toEpochMilli();
        check(Meta.dateGroupKey(lateUtc / 1000).equals("2026-12-31"),
                "date group key rolls over in Dhaka");

        // queue cap must subtract already-pending (108 in progress bug)
        check(Meta.effectiveQueueCap(true, 2, 50, 100, 0) == 48,
                "effective cap empty queue");
        check(Meta.effectiveQueueCap(true, 2, 50, 100, 48) == 0,
                "effective cap full queue adds nothing");
        check(Meta.effectiveQueueCap(true, 2, 50, 100, 108) == 0,
                "effective cap over-full queue never negative");
        check(Meta.effectiveQueueCap(true, 25, 50, 100, 10) == 15,
                "effective cap pending subtracted");
        check(Meta.effectiveQueueCap(false, 0, 50, 100, 30) == 70,
                "effective cap limit off still bounded by caller cap");

        // stall watchdog states
        check(Meta.stallState(1000, 1000 + 30_000) == 0, "stall progressing");
        check(Meta.stallState(1000, 1000 + 60_000) == 1, "stall warn at 60s");
        check(Meta.stallState(1000, 1000 + 179_000) == 1, "stall still waiting");
        check(Meta.stallState(1000, 1000 + 240_000) == 2, "stall retry at bound");

        // long filename middle truncation
        String longName = "AQMtS5fCgu9a_-gQ4FpjDlKHgojGkyEg.mp4";
        String shortened = Meta.shortName(longName, 30);
        check(shortened.length() <= 30 && shortened.endsWith(".mp4")
                && shortened.contains("\u2026"), "short name keeps extension");
        check(Meta.shortName("IMG_001.jpg", 42).equals("IMG_001.jpg"),
                "short name untouched when short");
        check(Meta.shortName(null, 42).equals(""), "short name null safe");

        // stall retry/skip decision (v1.0.11): skip to Needs attention
        // on the second stall, not the third — three stalls per file
        // across 49 queued files silently rotated for over an hour
        // on a dead connection (1 Jan 2027).
        check(Meta.stallAction(0) == 1, "stall first time retries");
        check(Meta.stallAction(1) == 2, "stall second time skips to needs attention");
        check(Meta.stallAction(2) == 2, "stall later times still skip");

        // connection watchdog (v1.0.11): 3 consecutive no-progress
        // stalls = dead connection, restart it (with cooldown).
        check(!Meta.shouldReconnect(0, 0, 1_000_000), "no reconnect when progressing");
        check(!Meta.shouldReconnect(2, 0, 1_000_000), "no reconnect at 2 stalls");
        check(Meta.shouldReconnect(3, 0, 1_000_000), "reconnect at 3 dead stalls");
        check(Meta.shouldReconnect(5, 0, 1_000_000), "reconnect beyond 3 stalls");
        check(!Meta.shouldReconnect(3, 1_000_000, 1_060_000),
                "reconnect cooldown blocks back-to-back restarts");
        check(Meta.shouldReconnect(3, 1_000_000, 1_120_000),
                "reconnect allowed after cooldown");

        // honest stall elapsed text for Home
        check(Meta.stallElapsedText(45_000).equals("45s"), "stall elapsed seconds");
        check(Meta.stallElapsedText(200_000).equals("3m 20s"), "stall elapsed minutes");
        check(Meta.stallElapsedText(3_900_000).equals("1h 5m"), "stall elapsed hours");
        check(Meta.stallElapsedText(-5).equals("0s"), "stall elapsed negative safe");

        // copy-cache budget counts copies from earlier scans too
        long copyCap = 200L * 1024 * 1024;
        check(Meta.copyFits(0, 0, 500L * 1024 * 1024, copyCap, 0),
                "one huge video may queue alone");
        check(!Meta.copyFits(150L * 1024 * 1024, 0, 100L * 1024 * 1024, copyCap, 0),
                "existing copies count against budget");
        check(Meta.copyFits(100L * 1024 * 1024, 50L * 1024 * 1024,
                40L * 1024 * 1024, copyCap, 3), "copies within budget fit");
        check(!Meta.copyFits(0, 190L * 1024 * 1024, 20L * 1024 * 1024, copyCap, 5),
                "scan copies stop at budget");

        // small files get a short stall bound (Facebook mp4 at 0% bug)
        check(Meta.stallRetryMs(3L * 1024 * 1024) == 90_000L,
                "small file stall bound 90s");
        check(Meta.stallRetryMs(500L * 1024 * 1024) == 240_000L,
                "large file stall bound 240s");
        check(Meta.stallState(0, 89_000, 3L * 1024 * 1024) == 1,
                "small file waiting before bound");
        check(Meta.stallState(0, 90_000, 3L * 1024 * 1024) == 2,
                "small file retries at 90s");

        // progress update matching: id, path, or active same-size upload
        check(Meta.progressMatches(7, 7, null, "/x/a.mp4", false, 0, 100),
                "progress match by file id");
        check(Meta.progressMatches(9, 7, "/x/a.mp4", "/x/a.mp4", false, 0, 100),
                "progress match by local path after renumber");
        check(Meta.progressMatches(9, 7, null, "/x/a.mp4", true, 100, 100),
                "progress match active same size");
        check(!Meta.progressMatches(9, 7, "/x/b.mp4", "/x/a.mp4", true, 50, 100),
                "progress no match other file");
        check(!Meta.progressMatches(9, 0, null, "/x/a.mp4", false, 100, 100),
                "progress no match inactive unknown");

        // Needs attention failed-upload records
        String rec = Meta.encodeFailed("AQ long name.mp4", "Download", 3100000,
                "Upload stalled \u2014 skipped for now", 1798600000L,
                "42|3100000|123", "content://media/external/video/media/42");
        String[] dec = Meta.decodeFailed(rec);
        check(dec != null && dec[1].equals("AQ long name.mp4")
                && dec[2].equals("Download") && dec[3].equals("3100000")
                && dec[4].contains("stalled") && dec[6].equals("42|3100000|123"),
                "failed record round-trip");
        check(Meta.decodeFailed("garbage") == null, "failed record malformed rejected");
        check(Meta.failedKey("42|1|2", "a.mp4", "Download").equals("m:42|1|2"),
                "failed key prefers media key");
        check(Meta.failedKey(null, "a.mp4", "Download").equals("n:a.mp4|Download"),
                "failed key name+folder fallback");
        long failNow = java.time.Instant.parse("2026-12-30T07:53:00Z").toEpochMilli();
        check(Meta.failedBlocksScan(failNow / 1000, failNow),
                "failed today blocks auto re-queue loop");
        check(!Meta.failedBlocksScan(failNow / 1000 - 86400, failNow),
                "failed yesterday may retry on later scan");

        // Hidden channel index (televault-index.json)
        VaultIndex.Record ir = new VaultIndex.Record();
        ir.name = "IMG \"quoted\" \\ name.jpg";
        ir.folder = "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images";
        ir.size = 367700; ir.hash = "c0a350f9"; ir.sourceId = 21119;
        ir.mediaKey = "21119|367700|1798600000";
        ir.sourcePath = "content://media/external/images/media/21119";
        ir.uploadDate = 1798600000L; ir.messageId = 987654321L; ir.fileId = 55;
        ir.kind = "photo"; ir.mime = "image/jpeg";
        String json = VaultIndex.toJson(java.util.Collections.singletonList(ir), 1798600100L);
        java.util.List<VaultIndex.Record> parsedIdx = VaultIndex.parseJson(json);
        check(parsedIdx.size() == 1, "index json one record");
        VaultIndex.Record pr = parsedIdx.get(0);
        check(pr.name.equals(ir.name) && pr.folder.equals(ir.folder)
                && pr.size == 367700 && pr.hash.equals("c0a350f9")
                && pr.sourceId == 21119 && pr.mediaKey.equals(ir.mediaKey)
                && pr.messageId == 987654321L && pr.fileId == 55
                && pr.kind.equals("photo"), "index json round-trip all fields");
        check(VaultIndex.parseJson("not json").isEmpty(), "damaged index parses empty");
        check(VaultIndex.parseJson("").isEmpty(), "empty index parses empty");
        check(VaultIndex.isIndexFile("televault-index.json")
                && !VaultIndex.isIndexFile("IMG-1.jpg"), "index file recognised");

        // Merge: clean-caption scan (display folder) + index (exact path)
        VaultIndex.Record scanned = new VaultIndex.Record();
        scanned.name = "IMG-20260607-WA0019.jpg";
        scanned.folder = "WhatsApp Images";
        scanned.size = 367700; scanned.messageId = 987654321L; scanned.fileId = 77;
        java.util.List<VaultIndex.Record> merged = VaultIndex.merge(
                java.util.Collections.singletonList(scanned), parsedIdx);
        check(merged.get(0).folder.equals(ir.folder),
                "index merge restores exact folder");
        check(merged.get(0).mediaKey.equals(ir.mediaKey)
                && merged.get(0).hash.equals("c0a350f9")
                && merged.get(0).fileId == 77,
                "index merge fills media key/hash, scanned file id wins");
        // Merge by name+size when message ids differ (rebuilt/second account)
        VaultIndex.Record scanned2 = VaultIndex.copy(scanned);
        scanned2.name = ir.name; scanned2.messageId = 111; scanned2.hash = "";
        check(VaultIndex.merge(java.util.Collections.singletonList(scanned2), parsedIdx)
                .get(0).folder.equals(ir.folder),
                "index merge by name+size dedupe identity");

        // Index sync throttle: first immediately, then few/day with a gap
        long t0 = 1798600000000L;
        check(VaultIndex.shouldSync(0, 0, t0), "first index sync immediate");
        check(!VaultIndex.shouldSync(t0, 1, t0 + 60_000), "index sync gap enforced");
        check(VaultIndex.shouldSync(t0, 1, t0 + VaultIndex.MIN_SYNC_GAP_MS),
                "index sync allowed after gap");
        check(!VaultIndex.shouldSync(t0, VaultIndex.MAX_SYNCS_PER_DAY,
                t0 + 6 * 3600_000L), "index sync daily cap enforced");

        // Live counts (v1.0.6): kind from name the moment an upload lands
        check(Meta.kindForName("IMG_001.JPG").equals("photo"), "kind photo jpg");
        check(Meta.kindForName("clip.mp4").equals("video"), "kind video mp4");
        check(Meta.kindForName("AQMtS5fCgu9a.mp4").equals("video"),
                "kind facebook video");
        check(Meta.kindForName("doc.pdf").equals("file"), "kind file pdf");
        check(Meta.kindForName(null).equals("file"), "kind null safe");

        // v1.0.7 honesty fixes (31 Dec 2026: 1 vs 146, 28/100 stuck,
        // false takeover warning, dead notification tap)
        check(Meta.partialScan(146, 1), "partial scan 1 of 146 detected");
        check(Meta.partialScan(146, 72), "partial scan under half detected");
        check(!Meta.partialScan(146, 146), "full scan not partial");
        check(!Meta.partialScan(146, 100), "scan over half not partial");
        check(!Meta.partialScan(5, 1), "tiny vault scan not partial");
        check(Meta.isTakeoverSuccess(Meta.takeoverSuccessNote(2), 2),
                "takeover success note recognised");
        check(!Meta.isTakeoverSuccess(Meta.takeoverSuccessNote(2), 1),
                "takeover success is per account");
        check(Meta.noteAfterTakeoverFailure(Meta.takeoverSuccessNote(2), 2,
                "Telegram did not let the app add Account 2")
                .equals(Meta.takeoverSuccessNote(2)),
                "failed re-add never overwrites takeover success");
        check(Meta.noteAfterTakeoverFailure("", 2, "could not add")
                .equals("could not add"),
                "real takeover failure still reported");
        check(Meta.shouldAutoRescan(true, true, true, false, false, false),
                "rescan on open: auto on, Wi-Fi, allowance left");
        check(!Meta.shouldAutoRescan(true, true, false, false, false, false),
                "rescan blocked on metered when Wi-Fi only");
        check(Meta.shouldAutoRescan(true, false, false, false, false, false),
                "rescan allowed metered when Wi-Fi only off");
        check(!Meta.shouldAutoRescan(false, true, true, false, false, false),
                "rescan off when auto backup off");
        check(!Meta.shouldAutoRescan(true, true, true, true, false, false),
                "rescan stops at daily limit");
        check(!Meta.shouldAutoRescan(true, true, true, false, true, false),
                "rescan not doubled while scanning");
        check(!Meta.shouldAutoRescan(true, true, true, false, false, true),
                "rescan not doubled while other uploader runs");
        check(Meta.homeStatus(true, false, true, false, 100, 72, "")
                .equals("Backing up\u2026"), "home status uploading");
        check(Meta.homeStatus(false, true, true, false, 100, 72, "")
                .equals("Checking vault\u2026"), "home status checking");
        check(Meta.homeStatus(false, false, true, false, 100, 0, "")
                .equals("All backed up"),
                "all backed up only when scan found nothing left");
        check(Meta.homeStatus(false, false, true, false, 100, 72, "")
                .equals("More to back up"),
                "not all backed up while 72 remain (28/100 bug)");
        check(Meta.homeStatus(false, false, true, true, 100, 72, "")
                .equals("Daily limit reached"), "home status daily limit");
        check(Meta.homeStatus(false, false, false, false, 100, 0, "")
                .equals("Auto backup is off"), "home status auto off");
        check(Meta.homeStatus(false, false, true, false, 0, 0, "")
                .equals("Checking vault\u2026"), "home status before first scan");
        check(Meta.homeStatus(false, false, true, false, 100, 0, "boom")
                .equals("Backup needs a check"), "home status scan error honest");

        // v1.0.9 crash fix + Krishna's 10-second rule (31 Dec 2026:
        // "auto upload starts 10 seconds after entering the app")
        check(Meta.AUTO_UPLOAD_DELAY_MS == 10_000L,
                "auto upload delay is exactly 10 seconds");
        check(!Meta.shouldAutoRescan(true, true, true, false, false, true),
                "no silent rescan while an uploader is running");
        // Merge race, pure-record half: merging a snapshot taken before
        // a new upload settled must not lose or shift existing records.
        VaultIndex.Record snap1 = new VaultIndex.Record();
        snap1.name = "a.jpg"; snap1.folder = "Camera"; snap1.size = 10;
        snap1.messageId = 501;
        VaultIndex.Record snap2 = new VaultIndex.Record();
        snap2.name = "b.jpg"; snap2.folder = "Screenshots"; snap2.size = 20;
        snap2.messageId = 502;
        VaultIndex.Record idx1 = VaultIndex.copy(snap1);
        idx1.folder = "DCIM/Camera"; idx1.mediaKey = "1|10|100";
        VaultIndex.Record idx2 = VaultIndex.copy(snap2);
        idx2.folder = "Pictures/Screenshots"; idx2.mediaKey = "2|20|100";
        java.util.List<VaultIndex.Record> raceMerged = VaultIndex.merge(
                java.util.Arrays.asList(snap1, snap2),
                java.util.Arrays.asList(idx1, idx2));
        check(raceMerged.size() == 2
                && raceMerged.get(0).folder.equals("DCIM/Camera")
                && raceMerged.get(1).folder.equals("Pictures/Screenshots"),
                "snapshot merge keeps exact folders per file");

        // v1.0.12 recovery ladder: soft probe, proper restarts, then
        // an honest pause — never infinite "reconnecting…" (the
        // v1.0.11 reconnect opened a new client before the old one
        // closed and wedged for 7+ minutes on Krishna's phone).
        check(Meta.recoveryAction(1) == Meta.RECOVERY_SOFT,
                "recovery attempt 1 is soft probe");
        check(Meta.recoveryAction(2) == Meta.RECOVERY_RESTART,
                "recovery attempt 2 is full restart");
        check(Meta.recoveryAction(3) == Meta.RECOVERY_RESTART,
                "recovery attempt 3 is full restart again");
        check(Meta.recoveryAction(4) == Meta.RECOVERY_PAUSE,
                "recovery attempt 4 pauses honestly");
        check(Meta.recoveryAction(99) == Meta.RECOVERY_PAUSE,
                "recovery ladder is capped, never infinite");
        check(Meta.CONNECTION_PAUSED_TEXT.contains("uploads paused")
                && Meta.CONNECTION_PAUSED_TEXT.contains("retry automatically"),
                "paused text is honest and promises retry");
        check(Meta.reconnectStatusText(2, "waiting for Telegram", 80_000)
                .equals("Reconnecting\u2026 attempt 2, waiting for Telegram (1m 20s)"),
                "reconnect status shows attempt, phase, elapsed");
        check(Meta.reconnectStatusText(1, "checking connection", 5_000)
                .contains("attempt 1"),
                "reconnect status attempt 1");
        // Generation guard: a closing client's late updates (Closed /
        // WaitTdlibParameters) must not touch the replacement.
        check(Meta.acceptGeneration(3, 3), "current generation accepted");
        check(!Meta.acceptGeneration(2, 3),
                "old generation late update rejected");
        check(!Meta.acceptGeneration(4, 3),
                "future generation update rejected");
        check(!Meta.acceptGeneration(0, 0),
                "no client generation rejected");
        // Network switch Wi-Fi -> LTE (seen 1 Jan 2027): kind mapping
        // for SetNetworkType and honest Wi-Fi-only pause.
        check(Meta.networkKind(false, false, false) == Meta.NET_NONE,
                "no network kind");
        check(Meta.networkKind(true, true, false) == Meta.NET_WIFI,
                "wifi network kind");
        check(Meta.networkKind(true, false, true) == Meta.NET_MOBILE,
                "mobile network kind after wifi drop");
        check(Meta.networkKind(true, false, false) == Meta.NET_OTHER,
                "other network kind");
        check(Meta.wifiOnlyBlocks(true, false),
                "wifi-only blocks metered mobile data");
        check(!Meta.wifiOnlyBlocks(true, true),
                "wifi-only allows unmetered wifi");
        check(!Meta.wifiOnlyBlocks(false, false),
                "wifi-only off allows mobile data");
        check(Meta.WIFI_PAUSED_TEXT.contains("Wi-Fi only"),
                "wifi pause text names the reason");

        // v1.0.13 persistent auto-scan demand: transient unmet
        // conditions retry instead of silently dropping the scan
        // (Krishna had to press "Back up new files now" by hand).
        check(Meta.autoScanWaitReason(true, true, true, false, false,
                false, false, true, true) == Meta.AUTO_WAIT_READY,
                "auto scan ready when all conditions met");
        check(Meta.autoScanWaitReason(true, true, false, false, false,
                false, false, true, true) == Meta.AUTO_WAIT_WIFI,
                "auto scan waits for wifi during network switch");
        check(Meta.autoScanWaitReason(true, false, false, false, false,
                false, false, false, true) == Meta.AUTO_WAIT_CONNECTION,
                "auto scan waits for telegram connection");
        check(Meta.autoScanWaitReason(true, false, false, false, false,
                false, true, true, true) == Meta.AUTO_WAIT_BUSY,
                "auto scan waits while uploader busy with files");
        check(Meta.autoScanWaitReason(true, false, false, false, false,
                false, false, true, true) == Meta.AUTO_WAIT_READY,
                "empty paused uploader does not block auto scan");
        check(Meta.autoScanShouldRetry(Meta.AUTO_WAIT_WIFI)
                && Meta.autoScanShouldRetry(Meta.AUTO_WAIT_CONNECTION)
                && Meta.autoScanShouldRetry(Meta.AUTO_WAIT_BUSY)
                && Meta.autoScanShouldRetry(Meta.AUTO_WAIT_PERMISSION),
                "transient auto scan waits retry");
        check(!Meta.autoScanShouldRetry(Meta.AUTO_WAIT_OFF)
                && !Meta.autoScanShouldRetry(Meta.AUTO_WAIT_LIMIT),
                "off/limit end auto scan demand honestly");
        check(Meta.AUTO_RESCAN_RETRY_MS == 30_000L,
                "auto scan retry interval 30 seconds");
        check(Meta.autoScanWaitText(Meta.AUTO_WAIT_WIFI)
                .contains("waiting for Wi-Fi"),
                "home wait text names wifi");
        check(Meta.autoScanWaitText(Meta.AUTO_WAIT_DELAY)
                .contains("few seconds"),
                "home wait text for entry delay");
        // Repeated onReady must not postpone the entry deadline.
        check(Meta.autoScanDeadline(50_000, 45_000, true) == 50_000,
                "entry deadline fixed by first scheduling");
        check(Meta.autoScanDeadline(0, 40_000, true) == 50_000,
                "entry deadline is entry plus 10 seconds");
        check(Meta.autoScanDeadline(0, 40_000, false) == 40_000,
                "batch-end demand is immediate");
        // Connecting timeout escalates to safe Home (re-entry fault).
        check(!Meta.connectingTimedOut(0, 999_999),
                "no connecting timeout when not connecting");
        check(!Meta.connectingTimedOut(10_000, 10_000 + 24_999),
                "connecting allowed its full time");
        check(Meta.connectingTimedOut(10_000,
                10_000 + Meta.CONNECTING_TIMEOUT_MS),
                "connecting times out to safe home");

        // Persisted queue line round-trip (app death loses nothing).
        String qline = Meta.encodeQueueJob("/cache/a b/IMG 1.jpg",
                "IMG 1.jpg", "DCIM/Camera", "7|100|5", "abc", 7,
                "content://media/7", true);
        String[] qd = Meta.decodeQueueJob(qline);
        check(qd != null && qd[0].equals("/cache/a b/IMG 1.jpg")
                && qd[1].equals("IMG 1.jpg")
                && qd[2].equals("DCIM/Camera")
                && qd[3].equals("7|100|5") && qd[5].equals("7")
                && qd[7].equals("1"),
                "persisted queue job round-trips");
        check(Meta.decodeQueueJob("garbage") == null
                && Meta.decodeQueueJob("") == null
                && Meta.decodeQueueJob(null) == null,
                "malformed queue lines rejected");

        System.out.println("ALL " + passed + " TESTS PASSED");
    }
}
