package com.krishna073.televault;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Hidden channel index (televault-index.json): everything needed to rebuild
 *  the vault — name, exact folder path, size, SHA-256 hash, source/media key,
 *  upload date, Telegram message/file ids — so channel captions can stay
 *  clean ("📁 Pictures / Screenshots") from v1.0.5 on.
 *  Pure JVM (own tiny JSON writer/parser) so it is unit-testable. */
public final class VaultIndex {
    private VaultIndex() {}

    public static final String FILE_NAME = "televault-index.json";
    public static final String CAPTION = "\uD83D\uDD10 TeleVault index \u2014 please do not delete";

    public static final class Record {
        public String name = "";
        public String folder = "All files"; // exact phone path
        public long size = 0;
        public String hash = "";
        public long sourceId = 0;
        public String mediaKey = "";
        public String sourcePath = "";
        public long uploadDate = 0;         // epoch seconds
        public long messageId = 0;
        public int fileId = 0;
        public String kind = "file";
        public String mime = "";
    }

    public static boolean isIndexFile(String fileName) {
        return fileName != null && FILE_NAME.equalsIgnoreCase(fileName.trim());
    }

    /** Index sync throttle: first ever immediately, then at most
     *  MAX_PER_DAY per Asia/Dhaka day with a minimum gap, so the index
     *  never eats the daily file limit or floods Telegram. */
    public static final int MAX_SYNCS_PER_DAY = 4;
    public static final long MIN_SYNC_GAP_MS = 10 * 60_000L;

    public static boolean shouldSync(long lastSyncMillis, int syncsToday,
                                     long nowMillis) {
        if (lastSyncMillis <= 0) return true;
        if (syncsToday >= MAX_SYNCS_PER_DAY) return false;
        return nowMillis - lastSyncMillis >= MIN_SYNC_GAP_MS;
    }

    // ---- serialise ----

    public static String toJson(List<Record> records, long generatedAtSeconds) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"app\":\"TELEVAULT\",\"version\":1,\"generatedAt\":")
                .append(generatedAtSeconds).append(",\"files\":[");
        boolean first = true;
        for (Record r : records) {
            if (r == null || r.name == null || r.name.isEmpty()) continue;
            if (!first) sb.append(',');
            first = false;
            sb.append('{');
            str(sb, "name", r.name); sb.append(',');
            str(sb, "folder", r.folder == null ? "All files" : r.folder); sb.append(',');
            num(sb, "size", r.size); sb.append(',');
            str(sb, "hash", nz(r.hash)); sb.append(',');
            num(sb, "sourceId", r.sourceId); sb.append(',');
            str(sb, "mediaKey", nz(r.mediaKey)); sb.append(',');
            str(sb, "sourcePath", nz(r.sourcePath)); sb.append(',');
            num(sb, "uploadDate", r.uploadDate); sb.append(',');
            num(sb, "messageId", r.messageId); sb.append(',');
            num(sb, "fileId", r.fileId); sb.append(',');
            str(sb, "kind", nz(r.kind)); sb.append(',');
            str(sb, "mime", nz(r.mime));
            sb.append('}');
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String nz(String s) { return s == null ? "" : s; }

    private static void str(StringBuilder sb, String key, String value) {
        sb.append('"').append(key).append("\":\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        sb.append('"');
    }

    private static void num(StringBuilder sb, String key, long value) {
        sb.append('"').append(key).append("\":").append(value);
    }

    // ---- parse (tolerant mini JSON parser for our own format) ----

    public static List<Record> parseJson(String json) {
        List<Record> out = new ArrayList<>();
        if (json == null || json.isEmpty()) return out;
        try {
            Object root = new Parser(json).parseValue();
            if (!(root instanceof Map)) return out;
            Object files = ((Map<?, ?>) root).get("files");
            if (!(files instanceof List)) return out;
            for (Object o : (List<?>) files) {
                if (!(o instanceof Map)) continue;
                Map<?, ?> m = (Map<?, ?>) o;
                Record r = new Record();
                r.name = asString(m.get("name"));
                if (r.name.isEmpty()) continue;
                r.folder = asString(m.get("folder"));
                if (r.folder.isEmpty()) r.folder = "All files";
                r.size = asLong(m.get("size"));
                r.hash = asString(m.get("hash"));
                r.sourceId = asLong(m.get("sourceId"));
                r.mediaKey = asString(m.get("mediaKey"));
                r.sourcePath = asString(m.get("sourcePath"));
                r.uploadDate = asLong(m.get("uploadDate"));
                r.messageId = asLong(m.get("messageId"));
                r.fileId = (int) asLong(m.get("fileId"));
                r.kind = asString(m.get("kind"));
                if (r.kind.isEmpty()) r.kind = "file";
                r.mime = asString(m.get("mime"));
                out.add(r);
            }
        } catch (Exception ignored) {
            // A damaged index must never break the gallery; captions still work.
            return new ArrayList<>();
        }
        return out;
    }

    private static String asString(Object o) {
        return o instanceof String ? (String) o : "";
    }

    private static long asLong(Object o) {
        if (o instanceof Number) return ((Number) o).longValue();
        if (o instanceof String) {
            try { return Long.parseLong(((String) o).trim()); }
            catch (Exception e) { return 0; }
        }
        return 0;
    }

    private static final class Parser {
        private final String s;
        private int i;
        Parser(String s) { this.s = s; }

        Object parseValue() {
            skipWs();
            if (i >= s.length()) throw new IllegalArgumentException("empty");
            char c = s.charAt(i);
            if (c == '{') return parseObject();
            if (c == '[') return parseArray();
            if (c == '"') return parseString();
            if (c == 't' || c == 'f') { readLiteral(); return Boolean.FALSE; }
            if (c == 'n') { readLiteral(); return null; }
            return parseNumber();
        }

        private Map<String, Object> parseObject() {
            Map<String, Object> map = new HashMap<>();
            expect('{'); skipWs();
            if (peek('}')) { i++; return map; }
            while (true) {
                skipWs();
                String key = parseString();
                skipWs(); expect(':');
                map.put(key, parseValue());
                skipWs();
                if (peek(',')) { i++; continue; }
                expect('}');
                return map;
            }
        }

        private List<Object> parseArray() {
            List<Object> list = new ArrayList<>();
            expect('['); skipWs();
            if (peek(']')) { i++; return list; }
            while (true) {
                list.add(parseValue());
                skipWs();
                if (peek(',')) { i++; continue; }
                expect(']');
                return list;
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c == '\\' && i < s.length()) {
                    char e = s.charAt(i++);
                    switch (e) {
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'u':
                            if (i + 4 <= s.length()) {
                                sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                                i += 4;
                            }
                            break;
                        default: sb.append(e);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated string");
        }

        private Number parseNumber() {
            int start = i;
            while (i < s.length() && "-+0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
            String n = s.substring(start, i);
            try { return Long.parseLong(n); }
            catch (Exception e) { return Double.parseDouble(n); }
        }

        private void readLiteral() {
            while (i < s.length() && Character.isLetter(s.charAt(i))) i++;
        }

        private boolean peek(char c) { return i < s.length() && s.charAt(i) == c; }
        private void expect(char c) {
            skipWs();
            if (!peek(c)) throw new IllegalArgumentException("expected " + c);
            i++;
        }
        private void skipWs() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        }
    }

    // ---- merge ----

    /** Merge channel-index records into scanned records. Scanned data wins
     *  for live ids (message/file); the index fills what clean captions no
     *  longer carry: exact folder path, hash, source id, media key.
     *  Matching: messageId, then hash, then name+size (dedupe key) — the
     *  same identity across legacy and clean caption formats. */
    public static List<Record> merge(List<Record> scanned, List<Record> index) {
        List<Record> out = new ArrayList<>();
        if (scanned == null) return out;
        Map<Long, Record> byMessage = new HashMap<>();
        Map<String, Record> byHash = new HashMap<>();
        Map<String, Record> byDedupe = new HashMap<>();
        if (index != null) {
            for (Record r : index) {
                if (r.messageId != 0) byMessage.put(r.messageId, r);
                if (r.hash != null && !r.hash.isEmpty()) byHash.put(r.hash, r);
                byDedupe.put(Meta.dedupeKey(r.name, r.size), r);
            }
        }
        for (Record s : scanned) {
            Record m = copy(s);
            Record r = m.messageId != 0 ? byMessage.get(m.messageId) : null;
            if (r == null && m.hash != null && !m.hash.isEmpty()) r = byHash.get(m.hash);
            if (r == null) r = byDedupe.get(Meta.dedupeKey(m.name, m.size));
            if (r != null) {
                // Exact path from the index beats a display-only caption
                // folder ("WhatsApp Images"); keep scanned folder only when
                // the index has nothing better.
                if (r.folder != null && !r.folder.isEmpty()
                        && !"All files".equals(r.folder)) m.folder = r.folder;
                if ((m.hash == null || m.hash.isEmpty()) && r.hash != null) m.hash = r.hash;
                if (m.sourceId == 0) m.sourceId = r.sourceId;
                if ((m.mediaKey == null || m.mediaKey.isEmpty())) m.mediaKey = nz(r.mediaKey);
                if ((m.sourcePath == null || m.sourcePath.isEmpty())) m.sourcePath = nz(r.sourcePath);
                if (m.uploadDate == 0) m.uploadDate = r.uploadDate;
                if ((m.name == null || m.name.isEmpty())) m.name = r.name;
            }
            out.add(m);
        }
        return out;
    }

    public static Record copy(Record r) {
        Record c = new Record();
        c.name = nz(r.name); c.folder = r.folder == null ? "All files" : r.folder;
        c.size = r.size; c.hash = nz(r.hash); c.sourceId = r.sourceId;
        c.mediaKey = nz(r.mediaKey); c.sourcePath = nz(r.sourcePath);
        c.uploadDate = r.uploadDate; c.messageId = r.messageId;
        c.fileId = r.fileId; c.kind = nz(r.kind); c.mime = nz(r.mime);
        return c;
    }
}
