package com.krishna073.televault;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Private prefs. api_id/api_hash and the TDLib database key are AES-GCM
 *  encrypted with an Android Keystore key that never leaves the phone. */
public final class Store {
    private final SharedPreferences p;

    public Store(Context c) { p = c.getSharedPreferences("televault", Context.MODE_PRIVATE); }

    // ---- accounts (slots 1 and 2) ----
    public int activeSlot() { return p.getInt("activeSlot", 1); }
    public void setActiveSlot(int s) { p.edit().putInt("activeSlot", s).apply(); }
    public static int other(int s) { return s == 1 ? 2 : 1; }

    public boolean hasCreds(int slot) { return getSecret("apiHash" + slot) != null; }
    public int apiId(int slot) {
        String v = getSecret("apiId" + slot);
        try { return v == null ? 0 : Integer.parseInt(v); } catch (Exception e) { return 0; }
    }
    public String apiHash(int slot) { return getSecret("apiHash" + slot); }
    public void saveCreds(int slot, int apiId, String apiHash) {
        putSecret("apiId" + slot, String.valueOf(apiId));
        putSecret("apiHash" + slot, apiHash.trim());
    }
    public void clearAccount(int slot) {
        p.edit().remove("apiId" + slot).remove("apiHash" + slot).remove("dbKey" + slot)
                .remove("name" + slot).remove("phone" + slot)
                .remove("userId" + slot).remove("loggedIn" + slot).apply();
    }
    public byte[] dbKey(int slot) {
        String v = getSecret("dbKey" + slot);
        if (v != null) {
            try {
                byte[] k = Base64.decode(v, Base64.NO_WRAP);
                if (k.length >= 16) return k;
            } catch (Exception ignored) {}
            // A saved key that no longer decodes must not be silently
            // replaced: the existing TDLib database is encrypted with
            // the old key, and opening it with a fresh one can abort
            // the process. Fail honestly; Reset connection clears it.
            throw new IllegalStateException("saved connection key is damaged");
        }
        byte[] k = new byte[32];
        new SecureRandom().nextBytes(k);
        putSecret("dbKey" + slot, Base64.encodeToString(k, Base64.NO_WRAP));
        return k;
    }
    public void clearDbKey(int slot) {
        p.edit().remove("dbKey" + slot).commit();
    }

    // ---- fail-safe startup (v1.0.10) ----
    /** True while a launch has not yet reached Home/ready. Written with
     *  commit() so even a native crash cannot lose it: if the previous
     *  launch died before Home, the next launch opens Home in safe
     *  mode instead of crashing in a loop (1 Jan 2027). */
    public boolean startupIncomplete() {
        try { return p.getBoolean("startupIncomplete", false); }
        catch (Exception e) { return false; }
    }
    public void setStartupIncomplete(boolean v) {
        p.edit().putBoolean("startupIncomplete", v).commit();
    }
    public long lastSeenVersionCode() {
        try { return p.getLong("lastSeenVersionCode", 0); }
        catch (Exception e) { return 0; }
    }
    public void setLastSeenVersionCode(long v) {
        p.edit().putLong("lastSeenVersionCode", v).apply();
    }
    public void saveIdentity(int slot, long userId, String name, String phone) {
        p.edit().putLong("userId" + slot, userId).putString("name" + slot, name)
                .putString("phone" + slot, phone).putBoolean("loggedIn" + slot, true).apply();
    }
    public long userId(int slot) { return p.getLong("userId" + slot, 0); }
    public String name(int slot) { return p.getString("name" + slot, ""); }
    public String phone(int slot) { return p.getString("phone" + slot, ""); }
    public boolean loggedIn(int slot) { return p.getBoolean("loggedIn" + slot, false); }

    // ---- shared TELEVAULT channel (same for both accounts) ----
    public long channelId() { return p.getLong("channelId", 0); }
    public void setChannelId(long id) { p.edit().putLong("channelId", id).apply(); }
    public String takeoverNote() { return p.getString("takeoverNote", ""); }
    public void setTakeoverNote(String s) { p.edit().putString("takeoverNote", s).apply(); }

    // ---- settings ----
    public boolean autoBackup() { return p.getBoolean("auto", false); }
    public void setAutoBackup(boolean v) { p.edit().putBoolean("auto", v).apply(); }
    public boolean wifiOnly() { return p.getBoolean("wifiOnly", true); }
    public void setWifiOnly(boolean v) { p.edit().putBoolean("wifiOnly", v).apply(); }

    // ---- daily upload limit (anti flood/ban) ----
    public boolean dailyLimitOn() { return p.getBoolean("dailyLimitOn", true); }
    public void setDailyLimitOn(boolean v) { p.edit().putBoolean("dailyLimitOn", v).apply(); }
    public int dailyLimit() { return p.getInt("dailyLimit", 50); }
    public void setDailyLimit(int v) { p.edit().putInt("dailyLimit", v).apply(); }
    public int todayCount() {
        String today = Meta.todayKey(System.currentTimeMillis());
        if (!today.equals(p.getString("uploadDay", ""))) return 0;
        return p.getInt("uploadCount", 0);
    }
    public void recordUpload() {
        String today = Meta.todayKey(System.currentTimeMillis());
        int count = today.equals(p.getString("uploadDay", "")) ? p.getInt("uploadCount", 0) : 0;
        p.edit().putString("uploadDay", today).putInt("uploadCount", count + 1).apply();
    }
    public boolean dailyLimitReached() {
        return Meta.limitReached(dailyLimitOn(), todayCount(), dailyLimit());
    }

    // ---- folders (virtual, stored in captions) ----
    public List<String> folders() {
        String s = p.getString("folders", "All files\nCamera");
        List<String> out = new ArrayList<>(Arrays.asList(s.split("\n")));
        if (!out.contains("All files")) out.add(0, "All files");
        if (!out.contains("Camera")) out.add("Camera");
        return out;
    }
    public void addFolder(String name) {
        List<String> f = folders();
        if (!f.contains(name)) { f.add(name); saveFolders(f); }
    }
    private void saveFolders(List<String> f) {
        StringBuilder sb = new StringBuilder();
        for (String x : f) { if (sb.length() > 0) sb.append('\n'); sb.append(x); }
        p.edit().putString("folders", sb.toString()).apply();
    }
    public String selectedFolder() { return p.getString("selFolder", "All files"); }
    public void setSelectedFolder(String f) { p.edit().putString("selFolder", f).apply(); }

    // ---- exact phone folders (TeraBox-style auto backup) ----
    /** Phone folders seen by the last scan, exact relative paths. */
    public List<String> knownPhoneFolders() {
        String s = p.getString("phoneFolders", "");
        List<String> out = new ArrayList<>();
        if (s != null && !s.isEmpty())
            for (String f : s.split("\n")) if (!f.isEmpty() && !out.contains(f)) out.add(f);
        java.util.Collections.sort(out, String.CASE_INSENSITIVE_ORDER);
        return out;
    }
    public void saveKnownPhoneFolders(java.util.Collection<String> folders) {
        List<String> all = knownPhoneFolders();
        for (String f : folders) if (f != null && !f.isEmpty() && !all.contains(f)) all.add(f);
        StringBuilder sb = new StringBuilder();
        for (String f : all) { if (sb.length() > 0) sb.append('\n'); sb.append(f); }
        p.edit().putString("phoneFolders", sb.toString()).apply();
    }
    public Set<String> disabledFolders() {
        return new HashSet<>(p.getStringSet("disabledFolders", new HashSet<>()));
    }
    public boolean folderAutoEnabled(String folder) {
        return Meta.folderAutoEnabled(disabledFolders(), folder);
    }
    public void setFolderAutoEnabled(String folder, boolean on) {
        Set<String> d = disabledFolders();
        if (on) d.remove(folder); else d.add(folder);
        p.edit().putStringSet("disabledFolders", d).apply();
    }

    // ---- cached counts / dedupe / auto-backup state ----
    public void saveCounts(int total, int photos, int videos, long when) {
        p.edit().putInt("cTotal", total).putInt("cPhotos", photos)
                .putInt("cVideos", videos).putLong("cWhen", when).apply();
    }
    public int[] counts() {
        return new int[]{p.getInt("cTotal", 0), p.getInt("cPhotos", 0), p.getInt("cVideos", 0)};
    }
    public long countsWhen() { return p.getLong("cWhen", 0); }

    public Set<String> indexKeys() { return new HashSet<>(p.getStringSet("indexKeys", new HashSet<>())); }
    public void saveIndexKeys(Set<String> s) { p.edit().putStringSet("indexKeys", s).apply(); }

    public Set<String> mediaDone() { return new HashSet<>(p.getStringSet("mediaDone", new HashSet<>())); }
    public void saveMediaDone(Set<String> s) { p.edit().putStringSet("mediaDone", s).apply(); }

    // ---- hidden channel index sync (televault-index.json, v1.0.5) ----
    // Throttled to a few times a day; never counted in the daily file limit.
    public long lastIndexSyncAt() { return p.getLong("indexSyncAt", 0); }
    public int indexSyncsToday() {
        String today = Meta.todayKey(System.currentTimeMillis());
        return today.equals(p.getString("indexSyncDay", ""))
                ? p.getInt("indexSyncCount", 0) : 0;
    }
    public void recordIndexSyncAttempt() {
        String today = Meta.todayKey(System.currentTimeMillis());
        int count = today.equals(p.getString("indexSyncDay", ""))
                ? p.getInt("indexSyncCount", 0) : 0;
        p.edit().putString("indexSyncDay", today)
                .putInt("indexSyncCount", count + 1)
                .putLong("indexSyncAt", System.currentTimeMillis()).apply();
    }
    /** Message id of the index file currently in the channel (0 = none known). */
    public long indexMessageId() { return p.getLong("indexMessageId", 0); }
    public void setIndexMessageId(long id) {
        p.edit().putLong("indexMessageId", id).apply();
    }
    /** Index message already downloaded + merged on this phone. */
    public long mergedIndexMessageId() { return p.getLong("mergedIndexMessageId", 0); }
    public void setMergedIndexMessageId(long id) {
        p.edit().putLong("mergedIndexMessageId", id).apply();
    }

    // ---- Persisted upload queue (v1.0.13): ordered lines, so the
    // exact queue survives app death and resumes on re-entry. ----
    public List<String> queueLines() {
        String raw = p.getString("uploadQueue", "");
        List<String> out = new ArrayList<>();
        if (raw != null && !raw.isEmpty())
            for (String line : raw.split("\n", -1))
                if (!line.isEmpty()) out.add(line);
        return out;
    }
    public void saveQueueLines(List<String> lines) {
        p.edit().putString("uploadQueue",
                lines == null ? "" : String.join("\n", lines)).apply();
    }

    // ---- Needs attention: persistent failed uploads ----
    public static final class Failed {
        public String key = "", name = "", folder = "", reason = "";
        public long size = 0, timeSeconds = 0;
        public String mediaKey = "", sourcePath = "";
    }
    public List<Failed> failedList() {
        List<Failed> out = new ArrayList<>();
        for (String line : p.getStringSet("failedUploads", new HashSet<>())) {
            String[] d = Meta.decodeFailed(line);
            if (d == null) continue;
            Failed f = new Failed();
            f.key = d[0]; f.name = d[1]; f.folder = d[2];
            try { f.size = Long.parseLong(d[3]); } catch (Exception ignored) {}
            f.reason = d[4];
            try { f.timeSeconds = Long.parseLong(d[5]); } catch (Exception ignored) {}
            f.mediaKey = d[6]; f.sourcePath = d[7];
            out.add(f);
        }
        java.util.Collections.sort(out, (a, b) -> Long.compare(b.timeSeconds, a.timeSeconds));
        return out;
    }
    public int failedCount() { return failedList().size(); }
    /** Add or replace (same file failing again updates reason/time). */
    public void recordFailed(String name, String folder, long size, String reason,
                             String mediaKey, String sourcePath) {
        String key = Meta.failedKey(mediaKey, name, folder);
        Set<String> set = new HashSet<>(p.getStringSet("failedUploads", new HashSet<>()));
        set.removeIf(line -> {
            String[] d = Meta.decodeFailed(line);
            return d != null && d[0].equals(key);
        });
        set.add(Meta.encodeFailed(name, folder, size, reason,
                System.currentTimeMillis() / 1000, mediaKey, sourcePath));
        p.edit().putStringSet("failedUploads", set).apply();
    }
    /** A file that later succeeds leaves the list. */
    public void removeFailed(String mediaKey, String name, String folder) {
        String key = Meta.failedKey(mediaKey, name, folder);
        Set<String> set = new HashSet<>(p.getStringSet("failedUploads", new HashSet<>()));
        boolean changed = set.removeIf(line -> {
            String[] d = Meta.decodeFailed(line);
            return d != null && d[0].equals(key);
        });
        if (changed) p.edit().putStringSet("failedUploads", set).apply();
    }
    /** Media keys auto scans must not silently re-queue today. */
    public Set<String> failedMediaKeysBlockingScan(long nowMillis) {
        Set<String> keys = new HashSet<>();
        for (Failed f : failedList())
            if (!f.mediaKey.isEmpty() && Meta.failedBlocksScan(f.timeSeconds, nowMillis))
                keys.add(f.mediaKey);
        return keys;
    }
    /** New files the last scan found (before caps); drives the honest
     *  Home status — "All backed up" only when this is zero. */
    public int lastScanNewFiles() { return p.getInt("scanNew", 0); }
    public String lastScanError() { return p.getString("scanError", ""); }
    public long lastAutoScan() { return p.getLong("lastAutoScan", 0); }
    public void setLastAutoScan(long v) { p.edit().putLong("lastAutoScan", v).apply(); }
    public void saveLastScan(int found, int folders, int newFiles, int queued, String error) {
        p.edit().putInt("scanFound", found).putInt("scanFolders", folders)
                .putInt("scanNew", newFiles)
                .putInt("scanQueued", queued)
                .putString("scanError", error == null ? "" : error).apply();
    }
    /** English one-liner for Settings, or "" if no scan has run yet. */
    public String lastScanText() {
        long when = lastAutoScan();
        if (when == 0) return "";
        String time = new java.text.SimpleDateFormat("d MMM, h:mm a", java.util.Locale.US)
                .format(new java.util.Date(when * 1000));
        String err = p.getString("scanError", "");
        if (err != null && !err.isEmpty())
            return "Last scan " + time + ": failed — " + err;
        return "Last scan " + time + ": found " + p.getInt("scanFound", 0)
                + " files in " + p.getInt("scanFolders", 0) + " folders, "
                + p.getInt("scanNew", 0) + " new, "
                + p.getInt("scanQueued", 0) + " queued.";
    }

    // ---- Keystore AES-GCM ----
    private SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias("televault_key"))
            return ((KeyStore.SecretKeyEntry) ks.getEntry("televault_key", null)).getSecretKey();
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        kg.init(new KeyGenParameterSpec.Builder("televault_key",
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        return kg.generateKey();
    }
    private void putSecret(String name, String value) {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key());
            byte[] iv = c.getIV();
            byte[] ct = c.doFinal(value.getBytes("UTF-8"));
            String stored = Base64.encodeToString(iv, Base64.NO_WRAP) + ":"
                    + Base64.encodeToString(ct, Base64.NO_WRAP);
            p.edit().putString(name, stored).apply();
        } catch (Exception e) { /* never fall back to plaintext */ }
    }
    private String getSecret(String name) {
        try {
            String stored = p.getString(name, null);
            if (stored == null) return null;
            String[] parts = stored.split(":");
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key(),
                    new GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)));
            return new String(c.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), "UTF-8");
        } catch (Exception e) { return null; }
    }
}
