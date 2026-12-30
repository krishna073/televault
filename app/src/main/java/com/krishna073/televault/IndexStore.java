package com.krishna073.televault;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Local per-file index (roadmap-ready): original name, size, folder, upload date,
 *  source MediaStore id/path, Telegram message/file ids, SHA-256 hash, kind, mime.
 *  Stored as escaped TSV in private storage; upserted on scan and on upload. */
public final class IndexStore {
    private IndexStore() {}

    public static final class Entry {
        public String name = "";
        public long size = 0;
        public String folder = "All files";
        public long uploadDate = 0;      // epoch seconds (Telegram message date)
        public long sourceId = 0;        // MediaStore id, 0 if none
        public String sourcePath = "";   // source uri/path if known
        public long messageId = 0;
        public int fileId = 0;
        public String hash = "";         // SHA-256 hex, may be empty for old files
        public String kind = "file";
        public String mime = "";
    }

    private static File file(Context c) { return new File(c.getFilesDir(), "index.tsv"); }

    public static synchronized List<Entry> load(Context c) {
        List<Entry> out = new ArrayList<>();
        File f = file(c);
        if (!f.exists()) return out;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split("\t", -1);
                if (p.length < 11) continue;
                Entry e = new Entry();
                e.name = Meta.dec(p[0]);
                e.size = parseLong(p[1]);
                e.folder = Meta.dec(p[2]);
                e.uploadDate = parseLong(p[3]);
                e.sourceId = parseLong(p[4]);
                e.sourcePath = Meta.dec(p[5]);
                e.messageId = parseLong(p[6]);
                e.fileId = (int) parseLong(p[7]);
                e.hash = p[8];
                e.kind = p[9];
                e.mime = Meta.dec(p[10]);
                out.add(e);
            }
        } catch (Exception ignored) {}
        return out;
    }

    public static synchronized void upsertAll(Context c, List<Td.Item> items) {
        Map<Long, Entry> byMsg = new LinkedHashMap<>();
        for (Entry e : load(c)) if (e.messageId != 0) byMsg.put(e.messageId, e);
        for (Td.Item it : items) {
            Entry e = byMsg.get(it.messageId);
            if (e == null) { e = new Entry(); byMsg.put(it.messageId, e); }
            e.name = it.name;
            e.size = it.size;
            e.folder = it.folder;
            e.uploadDate = it.date;
            if (it.sourceId != 0) e.sourceId = it.sourceId;
            e.messageId = it.messageId;
            e.fileId = it.fileId;
            if (it.hash != null && !it.hash.isEmpty()) e.hash = it.hash;
            e.kind = it.kind;
            e.mime = it.mime == null ? "" : it.mime;
        }
        save(c, new ArrayList<>(byMsg.values()));
    }

    public static synchronized void upsertOne(Context c, Entry entry) {
        List<Entry> all = load(c);
        boolean replaced = false;
        for (int i = 0; i < all.size(); i++) {
            Entry e = all.get(i);
            if ((entry.messageId != 0 && e.messageId == entry.messageId)
                    || (entry.hash != null && !entry.hash.isEmpty() && entry.hash.equals(e.hash))) {
                // keep any richer fields already known
                if (entry.sourcePath == null || entry.sourcePath.isEmpty()) entry.sourcePath = e.sourcePath;
                if (entry.sourceId == 0) entry.sourceId = e.sourceId;
                all.set(i, entry);
                replaced = true;
                break;
            }
        }
        if (!replaced) all.add(entry);
        save(c, all);
    }

    private static void save(Context c, List<Entry> entries) {
        File tmp = new File(c.getFilesDir(), "index.tsv.tmp");
        try (OutputStreamWriter w = new OutputStreamWriter(
                new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
            for (Entry e : entries) {
                w.write(Meta.enc(e.name) + "\t" + e.size + "\t" + Meta.enc(e.folder) + "\t"
                        + e.uploadDate + "\t" + e.sourceId + "\t" + Meta.enc(e.sourcePath) + "\t"
                        + e.messageId + "\t" + e.fileId + "\t" + (e.hash == null ? "" : e.hash) + "\t"
                        + e.kind + "\t" + Meta.enc(e.mime) + "\n");
            }
        } catch (Exception ignored) { return; }
        tmp.renameTo(file(c));
    }

    private static long parseLong(String s) {
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return 0; }
    }
}
