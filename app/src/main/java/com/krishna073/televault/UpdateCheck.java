package com.krishna073.televault;

import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * In-app update check against GitHub Releases of krishna073/televault.
 *
 * Route: GET https://github.com/krishna073/televault/releases/latest with
 * redirects disabled, tag parsed from the Location header
 * (.../releases/tag/vX.Y.Z). The GitHub API is deliberately NOT used: its
 * unauthenticated rate limit is exhausted on mobile CGNAT IPs, which broke
 * update prompts for GoldLedger BD on Krishna's network.
 * Release assets are always named exactly televault.apk (lowercase).
 * Parsers are pure/static for off-device tests.
 */
public final class UpdateCheck {

    public static final String LATEST_PAGE_URL =
            "https://github.com/krishna073/televault/releases/latest";

    public static final class Release {
        public final String version;   // e.g. "1.0.1"
        public final String apkUrl;    // download URL of televault.apk
        Release(String version, String apkUrl) {
            this.version = version;
            this.apkUrl = apkUrl;
        }
    }

    /** Outcome of a check, so manual check can report honestly. */
    public static final class Result {
        public final Release newer;     // non-null only if a newer release exists
        public final boolean reached;   // true if GitHub answered at all
        Result(Release newer, boolean reached) {
            this.newer = newer;
            this.reached = reached;
        }
    }

    private UpdateCheck() {}

    public static Result checkDetailed(String currentVersion) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(LATEST_PAGE_URL).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("User-Agent", "TeleVault/" + currentVersion);
            int code = conn.getResponseCode();
            if (code < 300 || code >= 400) return new Result(null, false);
            String version = parseTagFromLocation(conn.getHeaderField("Location"));
            if (version == null) return new Result(null, false);
            Release latest = new Release(version, assetUrlFor(version));
            return new Result(isNewer(latest.version, currentVersion) ? latest : null, true);
        } catch (Exception e) {
            return new Result(null, false);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** ".../releases/tag/v1.0.1" -> "1.0.1"; null if not a version tag. */
    public static String parseTagFromLocation(String location) {
        if (location == null) return null;
        Matcher m = Pattern.compile("/releases/tag/v?([0-9]+(?:\\.[0-9]+)*)(?:[/?#].*)?$")
                .matcher(location.trim());
        return m.find() ? m.group(1) : null;
    }

    /** Release assets are always named exactly televault.apk. */
    public static String assetUrlFor(String version) {
        return "https://github.com/krishna073/televault/releases/download/v"
                + version + "/televault.apk";
    }

    /** Numeric dotted-version compare: isNewer("1.0.1","1.0") == true. */
    public static boolean isNewer(String candidate, String current) {
        if (candidate == null || current == null) return false;
        String[] a = candidate.split("\\.");
        String[] b = current.split("\\.");
        int len = Math.max(a.length, b.length);
        for (int i = 0; i < len; i++) {
            int av = i < a.length ? parseIntSafe(a[i]) : 0;
            int bv = i < b.length ? parseIntSafe(b[i]) : 0;
            if (av != bv) return av > bv;
        }
        return false;
    }

    private static int parseIntSafe(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }
}
