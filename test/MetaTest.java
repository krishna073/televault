import com.krishna073.televault.Meta;
import com.krishna073.televault.UpdateCheck;

public class MetaTest {
    static int passed = 0;
    static void check(boolean cond, String name) {
        if (!cond) throw new AssertionError("FAIL: " + name);
        passed++;
        System.out.println("ok - " + name);
    }
    public static void main(String[] args) {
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

        System.out.println("ALL " + passed + " TESTS PASSED");
    }
}
