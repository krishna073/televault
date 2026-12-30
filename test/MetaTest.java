import com.krishna073.televault.Meta;
import com.krishna073.televault.PreviewCache;
import com.krishna073.televault.UpdateCheck;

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
        String cap = Meta.makeCaption("Family Trip", "IMG 001.jpg", "abc123", 4242);
        Meta.Parsed p = Meta.parseCaption(cap, "fallback.jpg");
        check(p.ours, "caption recognised as ours");
        check(p.folder.equals("Family Trip"), "folder round-trip with space");
        check(p.name.equals("IMG 001.jpg"), "name round-trip with space");
        check(p.hash.equals("abc123"), "hash round-trip");
        check(p.sourceId == 4242, "source id round-trip");

        String cap2 = Meta.makeCaption("Camera", "a=b&c+d.mp4");
        Meta.Parsed p2 = Meta.parseCaption(cap2, "x");
        check(p2.name.equals("a=b&c+d.mp4"), "special chars in name round-trip");
        check(p2.hash.isEmpty() && p2.sourceId == 0, "optional fields absent");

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

        System.out.println("ALL " + passed + " TESTS PASSED");
    }
}
