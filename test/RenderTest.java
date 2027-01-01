package com.krishna073.televault;

import android.app.Notification;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.Uri;
import android.provider.MediaStore;
import android.view.View;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertEquals;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w412dp-h915dp",
        manifest = "/home/hatch/workspace/televault/.build/build14/AndroidManifest.xml",
        resourceDir = "/home/hatch/workspace/televault/app/src/main/res")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class RenderTest {

    private void shot(MainActivity a, String name) throws Exception {
        ShadowLooper.idleMainLooper();
        View root = a.getWindow().getDecorView();
        int w = 1080, h = 2400;
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, w, h);
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        root.draw(new Canvas(bmp));
        File out = new File("/home/hatch/workspace/televault/" + name);
        try (FileOutputStream fos = new FileOutputStream(out)) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
        }
        assertTrue(out.length() > 10000);
        System.out.println("rendered " + out.getAbsolutePath() + " " + out.length() + " bytes");
    }

    private boolean hasText(View v, String text) {
        if (v instanceof android.widget.TextView
                && text.equals(((android.widget.TextView) v).getText().toString())) return true;
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++)
                if (hasText(g.getChildAt(i), text)) return true;
        }
        return false;
    }

    private boolean hasTextContaining(View v, String text) {
        if (v instanceof android.widget.TextView
                && ((android.widget.TextView) v).getText().toString().contains(text)) return true;
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++)
                if (hasTextContaining(g.getChildAt(i), text)) return true;
        }
        return false;
    }

    private View findClickableRow(View v, String text) {
        if (v instanceof android.widget.TextView
                && text.equals(((android.widget.TextView) v).getText().toString())) {
            View p = (View) v.getParent();
            while (p != null && !p.hasOnClickListeners()) p = (View) p.getParent();
            return p;
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View found = findClickableRow(g.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    @Test public void renderScreens() throws Exception {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).create().start().resume().get();
        assertNotNull(a);
        // first launch: setup screen (no credentials stored)
        assertTrue(a.screen.equals("setup"));
        shot(a, "test-render-setup.png");

        // seed a logged-in look for home/settings renders (sample data only)
        a.store.saveIdentity(1, 111, "Krishna", "+8801712345678");
        a.store.saveIdentity(2, 222, "Krishna Backup", "+8801812345678");
        a.store.setTakeoverNote("Account 2 is an administrator of the TELEVAULT channel. "
                + "If one account is lost, the other keeps full control of every file.");
        a.store.saveCounts(12480, 9200, 840, System.currentTimeMillis());
        List<Td.Item> items = new ArrayList<>();
        String[][] seed = {
                {"IMG_20261230_001.jpg", "photo", "DCIM/Camera", "4200000"},
                {"family-trip.mp4", "video", "DCIM/Camera", "184000000"},
                {"passport-scan.pdf", "file", "Download", "840000"},
                {"IMG_20261229_114.jpg", "photo", "Pictures/Screenshots", "3100000"},
                {"IMG-20261228-WA0001.jpg", "photo", "WhatsApp/Media/WhatsApp Images", "900000"},
                {"IMG_20261225_077.jpg", "photo", "DCIM/Camera", "5100000"},
                {"Screenshot_20261224.png", "photo", "Pictures/Screenshots", "700000"},
        };
        for (int i = 0; i < seed.length; i++) {
            Td.Item it = new Td.Item();
            it.messageId = 1000 + i;
            it.name = seed[i][0];
            it.kind = seed[i][1];
            it.folder = seed[i][2];
            it.size = Long.parseLong(seed[i][3]);
            it.date = (int) (System.currentTimeMillis() / 1000) - i * 86400;
            if (it.kind.equals("video")) it.duration = 161;
            items.add(it);
        }
        // seed a real preview image in the capped preview cache (sample only)
        File cacheDir = PreviewCache.dir(a);
        Bitmap sample = Bitmap.createBitmap(900, 1400, Bitmap.Config.ARGB_8888);
        Canvas sc = new Canvas(sample);
        android.graphics.Paint paint = new android.graphics.Paint();
        for (int y = 0; y < 1400; y += 8) {
            paint.setColor(android.graphics.Color.rgb(
                    40 + y * 180 / 1400, 120, 220 - y * 140 / 1400));
            sc.drawRect(0, y, 900, y + 8, paint);
        }
        File sampleFile = new File(cacheDir, "preview-9001.jpg");
        try (FileOutputStream fos = new FileOutputStream(sampleFile)) {
            sample.compress(Bitmap.CompressFormat.JPEG, 90, fos);
        }
        items.get(0).thumbFileId = 9001;
        items.get(0).previewFileId = 9001;
        items.get(0).previewWidth = 900;
        items.get(0).previewHeight = 1400;
        items.get(0).fileId = 7001;
        // second cached cover (Screenshots card); other folders have no
        // cached thumbnail and must show the placeholder, downloading nothing
        Bitmap sample2 = Bitmap.createBitmap(900, 700, Bitmap.Config.ARGB_8888);
        Canvas sc2 = new Canvas(sample2);
        for (int y = 0; y < 700; y += 8) {
            paint.setColor(android.graphics.Color.rgb(
                    230 - y * 140 / 700, 110 + y * 90 / 700, 90));
            sc2.drawRect(0, y, 900, y + 8, paint);
        }
        File sampleFile2 = new File(cacheDir, "preview-9002.jpg");
        try (FileOutputStream fos = new FileOutputStream(sampleFile2)) {
            sample2.compress(Bitmap.CompressFormat.JPEG, 90, fos);
        }
        items.get(3).thumbFileId = 9002;
        items.get(3).fileId = 7004;
        a.items = items;
        a.store.addFolder("Family");
        a.store.addFolder("Documents");
        a.screen = "home";
        a.render();
        shot(a, "test-render-home.png");

        a.screen = "gallery";
        a.render();
        shot(a, "test-render-gallery.png");

        a.store.setLastAutoScan(System.currentTimeMillis() / 1000);
        a.store.saveLastScan(1240, 18, 3, 3, "");
        a.store.saveKnownPhoneFolders(java.util.Arrays.asList(
                "DCIM/Camera", "Pictures/Screenshots", "WhatsApp/Media/WhatsApp Images",
                "Download", "Telegram", "Facebook"));
        a.store.setFolderAutoEnabled("WhatsApp/Media/WhatsApp Images", false);
        a.screen = "folders";
        a.render();
        // Google Photos-style cards: display name, count, exact path, badge
        assertTrue("Camera card", hasText(a.content, "Camera"));
        assertTrue("Camera count", hasTextContaining(a.content, "3 items"));
        assertTrue("exact path kept", hasText(a.content, "DCIM/Camera"));
        assertTrue("Screenshots card", hasText(a.content, "Screenshots"));
        assertTrue("safe badge", hasText(a.content, "\u2713 Safe"));
        assertTrue("off badge", hasText(a.content, "OFF"));
        assertTrue("folders screen downloads nothing", a.downloading.isEmpty());
        shot(a, "test-render-folders.png");

        a.galleryFolder = "DCIM/Camera";
        a.screen = "foldergrid";
        a.render();
        assertTrue("grid title is display name", hasText(a.content, "Camera"));
        assertTrue("grid Today group", hasText(a.content, "Today"));
        assertTrue("grid Yesterday group", hasText(a.content, "Yesterday"));
        assertTrue("grid downloads no original", a.downloading.isEmpty());
        shot(a, "test-render-foldergrid.png");

        a.screen = "choosefolders";
        a.render();
        shot(a, "test-render-choosefolders.png");

        // Needs attention: failed list add/remove, mediaDone untouched
        a.store.recordFailed("AQMtS5fCgu9a_-gQ4FpjDlKHgojGkyEg.mp4", "Download",
                3100000, "Upload stalled \u2014 skipped for now",
                "42|3100000|123", "content://media/external/video/media/42");
        a.store.recordFailed("IMG_20261229_114.jpg", "Pictures/Screenshots",
                3100000, "File could not be read", "43|3100000|124", "");
        assertEquals(2, a.store.failedCount());
        assertTrue("failures never marked done",
                !a.store.mediaDone().contains("42|3100000|123"));
        a.screen = "needsattention";
        a.render();
        assertTrue("needs attention title", hasText(a.content, "Needs attention"));
        assertTrue("needs attention count line", hasTextContaining(a.content,
                "2 files could not be uploaded. Everything else is safe."));
        assertTrue("stalled reason shown", hasTextContaining(a.content, "Upload stalled"));
        assertTrue("retry all button", hasText(a.content, "Retry all"));
        shot(a, "test-render-needsattention.png");
        // a later success removes it from the list
        a.store.removeFailed("42|3100000|123",
                "AQMtS5fCgu9a_-gQ4FpjDlKHgojGkyEg.mp4", "Download");
        assertEquals(1, a.store.failedCount());
        a.store.removeFailed("43|3100000|124", "IMG_20261229_114.jpg",
                "Pictures/Screenshots");
        assertEquals(0, a.store.failedCount());

        a.screen = "settings";
        a.render();
        shot(a, "test-render-settings.png");

        // Preview B: gallery tap must open preview WITHOUT downloading the original
        a.screen = "gallery";
        a.render();
        View row = findClickableRow(a.content, "IMG_20261230_001.jpg");
        assertNotNull("gallery row found", row);
        row.performClick();
        ShadowLooper.idleMainLooper();
        assertEquals("preview", a.screen);
        assertTrue("viewing must not start an original download", a.downloading.isEmpty());
        shot(a, "test-render-preview-photo.png");

        // full-screen view from the preview (pinch zoom screen)
        a.screen = "fullscreen";
        a.render();
        ShadowLooper.idleMainLooper();
        assertEquals("fullscreen", a.screen);
        assertTrue("full screen must not download the original", a.downloading.isEmpty());
        shot(a, "test-render-fullscreen.png");
        a.onBackPressed();
        assertEquals("preview", a.screen);

        // video preview variant
        a.openPreview(items.get(1));
        ShadowLooper.idleMainLooper();
        assertEquals("preview", a.screen);
        assertTrue("video preview must not download", a.downloading.isEmpty());
        shot(a, "test-render-preview-video.png");

        // document preview variant
        a.openPreview(items.get(2));
        ShadowLooper.idleMainLooper();
        shot(a, "test-render-preview-file.png");
    }

    /** v1.0.6: cold start shows persisted-index counts immediately (never
     *  "1 file"), and a settled upload updates Home/Today live, keeping
     *  the current screen and scroll position. */
    @Test public void liveCountsFromLocalIndex() throws Exception {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).create().start().resume().get();
        a.store.saveIdentity(1, 111, "Krishna", "+8801712345678");
        // Seed the persisted local index: 100 photos + 16 videos = 116,
        // exactly Krishna's real numbers when the bug showed "1 file".
        for (int i = 0; i < 116; i++) {
            IndexStore.Entry e = new IndexStore.Entry();
            boolean video = i >= 100;
            e.name = video ? "clip-" + i + ".mp4" : "photo-" + i + ".jpg";
            e.size = 100000 + i;
            e.folder = video ? "Download" : "DCIM/Camera";
            e.uploadDate = System.currentTimeMillis() / 1000 - i * 3600;
            e.messageId = 5000 + i;
            e.fileId = 6000 + i;
            e.kind = video ? "video" : "photo";
            e.hash = "hash" + i;
            IndexStore.upsertOne(a, e);
        }
        // Simulate cold start: no items in memory, wrong saved counts.
        a.items = new ArrayList<>();
        a.store.saveCounts(1, 1, 0, System.currentTimeMillis());
        a.loadLocalIndexItems();
        assertEquals(116, a.items.size());
        a.screen = "home";
        a.render();
        ShadowLooper.idleMainLooper();
        assertTrue("cold start total 116", hasText(a.content, "116"));
        assertTrue("cold start photos", hasTextContaining(a.content, "100 items"));
        assertTrue("cold start videos", hasTextContaining(a.content, "16 items"));

        // One upload settles: counts move live, no Refresh, screen+scroll kept.
        a.scrollView.scrollTo(0, 300);
        int scrollBefore = a.scrollView.getScrollY();
        a.store.recordUpload(); // Uploader does this before the callback
        Uploader.Job job = new Uploader.Job(
                new File(a.getCacheDir(), "new-photo.jpg"),
                "new-photo.jpg", "DCIM/Camera");
        a.handleJobSettled(true, job, 4200000, 9999, 8888);
        ShadowLooper.idleMainLooper();
        // coalesced render is delayed 350ms
        Robolectric.getForegroundThreadScheduler()
                .advanceBy(500, java.util.concurrent.TimeUnit.MILLISECONDS);
        ShadowLooper.idleMainLooper();
        assertEquals("screen kept", "home", a.screen);
        assertEquals(117, a.items.size());
        assertTrue("live total 117", hasText(a.content, "117"));
        assertTrue("live photos 101", hasTextContaining(a.content, "101 items"));
        assertTrue("live today count",
                hasTextContaining(a.content, "Today: 1 / 50"));
        assertEquals("scroll kept", scrollBefore, a.scrollView.getScrollY());

        // A failed upload updates Needs attention count live too.
        a.store.recordFailed("bad.mp4", "Download", 123,
                "Upload stalled \u2014 skipped for now", "9|123|1", "");
        Uploader.Job bad = new Uploader.Job(
                new File(a.getCacheDir(), "bad.mp4"), "bad.mp4", "Download");
        a.handleJobSettled(false, bad, 123, 0, 0);
        Robolectric.getForegroundThreadScheduler()
                .advanceBy(500, java.util.concurrent.TimeUnit.MILLISECONDS);
        ShadowLooper.idleMainLooper();
        assertEquals(117, a.items.size());
        assertTrue("needs attention live",
                hasTextContaining(a.content, "1 file needs attention"));
    }

    /** v1.0.7: Krishna's exact 31 Dec numbers — 146 files (127 photos,
     *  19 videos, 28 folders) on cold start, and a partial channel
     *  reconciliation returning 1 file must never shrink the count. */
    @Test public void coldStart146AndPartialScanNeverShrinks() throws Exception {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).create().start().resume().get();
        new File(a.getFilesDir(), "index.tsv").delete();
        a.store.saveIdentity(1, 111, "Krishna", "+8801712345678");
        for (int i = 0; i < 146; i++) {
            IndexStore.Entry e = new IndexStore.Entry();
            boolean video = i >= 127;
            e.name = video ? "clip-" + i + ".mp4" : "photo-" + i + ".jpg";
            e.size = 200000 + i;
            e.folder = "Folder" + (i % 28);
            e.uploadDate = System.currentTimeMillis() / 1000 - i * 3600;
            e.messageId = 20000 + i;
            e.fileId = 30000 + i;
            e.kind = video ? "video" : "photo";
            e.hash = "hash" + i;
            IndexStore.upsertOne(a, e);
        }
        a.items = new ArrayList<>();
        a.store.saveCounts(1, 1, 0, System.currentTimeMillis()); // the bug's saved state
        a.loadLocalIndexItems();
        assertEquals(146, a.items.size());
        a.screen = "home";
        a.render();
        ShadowLooper.idleMainLooper();
        assertTrue("cold start total 146", hasText(a.content, "146"));
        assertTrue("cold start photos 127", hasTextContaining(a.content, "127 items"));
        assertTrue("cold start videos 19", hasTextContaining(a.content, "19 items"));

        // Partial reconciliation: Telegram returns only 1 known file.
        List<Td.Item> partial = new ArrayList<>();
        partial.add(a.items.get(0));
        a.items = MainActivity.unionItems(a.items, partial);
        assertEquals("union keeps 146", 146, a.items.size());
        a.applyItems();
        assertEquals("saved counts never shrink", 146, a.store.counts()[0]);
        a.render();
        ShadowLooper.idleMainLooper();
        assertTrue("home still 146 after partial scan", hasText(a.content, "146"));

        // A genuinely new scanned file still joins the union.
        Td.Item fresh = new Td.Item();
        fresh.messageId = 99999; fresh.name = "fresh.jpg"; fresh.size = 123;
        fresh.folder = "DCIM/Camera"; fresh.kind = "photo";
        fresh.date = (int) (System.currentTimeMillis() / 1000);
        List<Td.Item> oneFresh = new ArrayList<>();
        oneFresh.add(fresh);
        a.items = MainActivity.unionItems(a.items, oneFresh);
        assertEquals(147, a.items.size());
        shot(a, "test-render-home.png");
    }

    /** v1.0.7: notification tap opens the app; completion is not ongoing. */
    @Test public void notificationTapOpensApp() {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).create().start().resume().get();
        Notification done = BackupJob.buildNotification(a, "TeleVault: 72 file(s) backed up.", false);
        assertNotNull("completion has tap action", done.contentIntent);
        Intent saved = org.robolectric.Shadows.shadowOf(done.contentIntent).getSavedIntent();
        assertNotNull(saved);
        assertEquals(MainActivity.class.getName(), saved.getComponent().getClassName());
        assertTrue("completion not ongoing",
                (done.flags & Notification.FLAG_ONGOING_EVENT) == 0);
        assertTrue("completion auto-cancels on tap",
                (done.flags & Notification.FLAG_AUTO_CANCEL) != 0);
        Notification progress = BackupJob.buildNotification(a, "Uploading photo.jpg", true);
        assertNotNull("progress has tap action", progress.contentIntent);
        assertTrue("progress is ongoing",
                (progress.flags & Notification.FLAG_ONGOING_EVENT) != 0);
    }

    /** v1.0.7: after process death the queue refills on rescan up to
     *  today's remaining allowance (28 done of 100 -> 72 queued of 80
     *  waiting), and stops at the daily limit. */
    @Test public void queueRefillsToRemainingAllowance() throws Exception {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).create().start().resume().get();
        a.getSharedPreferences("televault", android.content.Context.MODE_PRIVATE)
                .edit().clear().commit();
        a.store = new Store(a);
        org.robolectric.Shadows.shadowOf(a.getApplication()).grantPermissions(
                android.Manifest.permission.READ_MEDIA_IMAGES,
                android.Manifest.permission.READ_MEDIA_VIDEO);
        a.store.setDailyLimitOn(true);
        a.store.setDailyLimit(100);
        for (int i = 0; i < 28; i++) a.store.recordUpload();
        assertEquals(28, a.store.todayCount());

        seedMediaCursor(a);
        Uploader.Listener noop = new Uploader.Listener() {
            @Override public void onProgress(String t, int p, int d, int total) {}
            @Override public void onFinished(int ok, int failed, boolean cancelled) {}
        };
        Uploader up = new Uploader(a, null, a.store, noop);
        AutoBackup.ScanResult r = AutoBackup.queueNewMedia(a, a.store, up, 100);
        assertEquals("scan error empty: " + r.error, "", r.error);
        assertEquals("80 waiting files seen as new", 80, r.newFiles);
        assertEquals("queue refills to remaining allowance", 72, r.queued);
        assertEquals(72, up.pending());

        // At the daily limit a rescan queues nothing more.
        seedMediaCursor(a);
        for (int i = 0; i < 72; i++) a.store.recordUpload();
        assertEquals(100, a.store.todayCount());
        Uploader up2 = new Uploader(a, null, a.store, noop);
        AutoBackup.ScanResult r2 = AutoBackup.queueNewMedia(a, a.store, up2, 100);
        assertEquals("nothing queued at daily limit", 0, r2.queued);
        assertTrue(r2.dailyLimitReached);
    }

    /** v1.0.9 crash race: an upload settles (new item at position 0)
     *  while an index merge from an earlier snapshot is in flight.
     *  Applying the merge must not crash, must not shift folders onto
     *  the wrong files, and must leave the new item untouched. */
    @Test public void mergeRaceSettledUploadSurvives() throws Exception {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).create().start().resume().get();
        Td.Item one = new Td.Item();
        one.messageId = 501; one.name = "a.jpg"; one.size = 10;
        one.folder = "Camera"; one.kind = "photo";
        Td.Item two = new Td.Item();
        two.messageId = 502; two.name = "b.jpg"; two.size = 20;
        two.folder = "Screenshots"; two.kind = "photo";
        a.items = new ArrayList<>(java.util.Arrays.asList(one, two));

        VaultIndex.Record idx1 = new VaultIndex.Record();
        idx1.name = "a.jpg"; idx1.size = 10; idx1.messageId = 501;
        idx1.folder = "DCIM/Camera"; idx1.mediaKey = "1|10|100";
        VaultIndex.Record idx2 = new VaultIndex.Record();
        idx2.name = "b.jpg"; idx2.size = 20; idx2.messageId = 502;
        idx2.folder = "Pictures/Screenshots"; idx2.mediaKey = "2|20|100";
        List<VaultIndex.Record> index = java.util.Arrays.asList(idx1, idx2);

        // Snapshot taken on the main thread, as mergeIndexRecordsAsync does.
        List<VaultIndex.Record> scanned =
                MainActivity.recordsFromItems(new ArrayList<>(a.items));

        // Upload settles mid-merge: new item lands at position 0.
        Uploader.Job job = new Uploader.Job(
                new File(a.getCacheDir(), "c.jpg"), "c.jpg", "DCIM/Camera");
        job.mediaKey = "3|30|100";
        a.handleJobSettled(true, job, 30, 503, 777);
        assertEquals(3, a.items.size());
        assertEquals("c.jpg", a.items.get(0).name);

        List<VaultIndex.Record> merged = VaultIndex.merge(scanned, index);
        MainActivity.applyMergedRecords(a.items, merged);
        assertEquals("new item untouched", "DCIM/Camera", a.items.get(0).folder);
        assertEquals("new item media key kept", "3|30|100", a.items.get(0).mediaKey);
        assertEquals("a.jpg exact folder", "DCIM/Camera", one.folder);
        assertEquals("a.jpg media key", "1|10|100", one.mediaKey);
        assertEquals("b.jpg exact folder", "Pictures/Screenshots", two.folder);
        assertEquals("b.jpg media key", "2|20|100", two.mediaKey);

        // End-to-end async path: background merge, main-thread apply.
        one.folder = "Camera";
        a.mergeIndexRecordsAsync(index, () -> {});
        long deadline = System.currentTimeMillis() + 5000;
        while (!"DCIM/Camera".equals(one.folder)
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
            ShadowLooper.idleMainLooper();
        }
        assertEquals("async merge applied on main thread",
                "DCIM/Camera", one.folder);
        assertEquals(3, a.items.size());
    }

    private void armAutoBackup(MainActivity a) throws Exception {
        // Clear any uploader leaked by an earlier test in this JVM.
        java.lang.reflect.Field f = Uploader.class.getDeclaredField("activeUploader");
        f.setAccessible(true);
        f.set(null, null);
        a.getSharedPreferences("televault", android.content.Context.MODE_PRIVATE)
                .edit().clear().commit();
        a.store = new Store(a);
        a.store.setAutoBackup(true);
        a.store.setWifiOnly(false);
        org.robolectric.Shadows.shadowOf(a.getApplication()).grantPermissions(
                android.Manifest.permission.READ_MEDIA_IMAGES,
                android.Manifest.permission.READ_MEDIA_VIDEO);
        a.td = new Td(a, a.store, 1, new Td.Listener() {
            @Override public void onAuthState(org.drinkless.tdlib.TdApi.AuthorizationState s) {}
            @Override public void onReady(long chatId) {}
            @Override public void onChannelProblem(String m) {}
            @Override public void onUpdate(org.drinkless.tdlib.TdApi.Update u) {}
            @Override public void onError(String m) {}
        });
        a.td.chatId = 12345;
        a.uploader = new Uploader(a, a.td, a.store, new Uploader.Listener() {
            @Override public void onProgress(String t, int p, int d, int total) {}
            @Override public void onFinished(int ok, int failed, boolean cancelled) {}
        });
        a.backupScanning = false;
    }

    /** Krishna's rule (31 Dec 2026): auto upload starts 10 seconds
     *  after entering the app — not before — and re-entering does not
     *  stack timers. Manual backup is still immediate. */
    @Test public void autoUploadStartsAfter10Seconds() throws Exception {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).create().start().resume().get();
        armAutoBackup(a);
        a.store.setLastAutoScan(0);

        a.scheduleAutoRescanOnEntry();
        assertNotNull(a.pendingAutoRescan);
        long entryDeadline = a.autoScanDeadlineAt;
        a.scheduleAutoRescanOnEntry(); // repeated onReady: no postponing
        assertNotNull(a.pendingAutoRescan);
        assertEquals("deadline fixed by first scheduling",
                entryDeadline, a.autoScanDeadlineAt);
        assertTrue("no scan on entry", !a.backupScanning);

        Robolectric.getForegroundThreadScheduler()
                .advanceBy(9_999, java.util.concurrent.TimeUnit.MILLISECONDS);
        ShadowLooper.idleMainLooper();
        assertTrue("no auto scan before 10s", !a.backupScanning);
        assertEquals("no scan recorded before 10s", 0, a.store.lastAutoScan());
        assertNotNull("timer still armed at 9.999s", a.pendingAutoRescan);

        Robolectric.getForegroundThreadScheduler()
                .advanceBy(2, java.util.concurrent.TimeUnit.MILLISECONDS);
        ShadowLooper.idleMainLooper();
        assertTrue("timer fired at 10s", a.pendingAutoRescan == null);
        long deadline = System.currentTimeMillis() + 5000;
        while (a.store.lastAutoScan() == 0
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
            ShadowLooper.idleMainLooper();
        }
        assertTrue("auto scan ran after 10s", a.store.lastAutoScan() > 0);

        // Manual backup now: immediate, and cancels the entry timer.
        armAutoBackup(a);
        a.scheduleAutoRescanOnEntry();
        assertNotNull(a.pendingAutoRescan);
        a.backupNow();
        assertTrue("manual cancels entry timer", a.pendingAutoRescan == null);
        assertTrue("manual scan starts immediately", a.backupScanning);
    }

    /** v1.0.9: no silent rescan while our own uploader is running;
     *  batch end is what refills the queue. */
    @Test public void noRescanWhileUploaderRunning() throws Exception {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).create().start().resume().get();
        armAutoBackup(a);
        // Busy with files queued: demand stays pending, no double scan.
        a.uploader.add(new Uploader.Job(null, "x.jpg", "DCIM/Camera"));
        a.uploader.running = true;
        a.maybeAutoRescan();
        assertTrue("no rescan while uploading", !a.backupScanning);
        assertTrue("demand stays pending while busy", a.autoScanPending);
        assertEquals(Meta.AUTO_WAIT_BUSY, a.autoScanWaitReason);
        // Paused with an empty queue must not block the refill scan.
        a.cancelPendingAutoRescan();
        a.uploader.running = true;
        // drain the queued job without running the queue
        java.lang.reflect.Field qf = Uploader.class.getDeclaredField("queue");
        qf.setAccessible(true);
        ((java.util.Deque<?>) qf.get(a.uploader)).clear();
        a.maybeAutoRescan();
        assertTrue("empty paused uploader does not block scan",
                a.backupScanning);
    }

    /** v1.0.13: a transient unmet condition (Wi-Fi check during a
     *  network switch) keeps the demand pending and the scan runs
     *  by itself on retry / network return — no manual press. */
    @Test public void autoScanRetriesAfterTransientWifiWait() throws Exception {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).create().start().resume().get();
        armAutoBackup(a);
        a.store.setLastAutoScan(0);
        a.store.setWifiOnly(true);
        // Robolectric has no unmetered network: the Wi-Fi check fails.
        a.maybeAutoRescan();
        assertTrue("no scan while wifi check fails", !a.backupScanning);
        assertTrue("demand pending, not dropped", a.autoScanPending);
        assertEquals(Meta.AUTO_WAIT_WIFI, a.autoScanWaitReason);
        // Wi-Fi returns: network callback retries at once.
        a.store.setWifiOnly(false);
        a.autoScanDeadlineAt = android.os.SystemClock.uptimeMillis();
        a.onAutoScanNetworkChanged();
        ShadowLooper.idleMainLooper();
        long deadline = System.currentTimeMillis() + 5000;
        while (a.store.lastAutoScan() == 0
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
            ShadowLooper.idleMainLooper();
        }
        assertTrue("scan ran by itself after wifi return",
                a.store.lastAutoScan() > 0);
        assertTrue("demand fulfilled", !a.autoScanPending);
    }

    /** v1.0.13: leaving and re-entering must not sit on Connecting
     *  forever — timeout opens safe Home with recovery buttons. */
    @Test public void connectingTimeoutOpensSafeHome() throws Exception {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).create().start().resume().get();
        armAutoBackup(a);
        a.screen = "connecting";
        a.statusMsg = "Connecting\u2026";
        a.render();
        assertTrue(a.screen.equals("connecting"));
        Robolectric.getForegroundThreadScheduler().advanceBy(
                Meta.CONNECTING_TIMEOUT_MS + 10_000,
                java.util.concurrent.TimeUnit.MILLISECONDS);
        ShadowLooper.idleMainLooper();
        assertTrue("safe home after connecting timeout",
                a.screen.equals("home") && a.safeMode);
        assertTrue("try connecting again offered",
                hasText(a.getWindow().getDecorView(),
                        "Try connecting again"));
        assertTrue("reset connection offered",
                hasText(a.getWindow().getDecorView(),
                        "Reset connection"));
        shot(a, "test-render-home-safe.png");
    }

    /** v1.0.13: ready state reached but callback missed on re-entry
     *  still lands on Home via the connecting watchdog. */
    @Test public void missedReadyCallbackStillReachesHome() throws Exception {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).create().start().resume().get();
        armAutoBackup(a);
        a.td.ready = true;
        a.td.chatId = 12345;
        a.screen = "connecting";
        a.statusMsg = "Connecting\u2026";
        a.render();
        Robolectric.getForegroundThreadScheduler().advanceBy(
                6_000, java.util.concurrent.TimeUnit.MILLISECONDS);
        ShadowLooper.idleMainLooper();
        assertTrue("home after missed ready callback",
                a.screen.equals("home") && !a.safeMode);
        assertTrue("auto backup demand armed", a.autoScanPending);
    }

    /** v1.0.9: scan threads add jobs while the main thread reads the
     *  queue — synchronised access must not corrupt or lose jobs. */
    @Test public void uploaderQueueConcurrentAccess() throws Exception {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).create().start().resume().get();
        Uploader up = new Uploader(a, null, new Store(a), new Uploader.Listener() {
            @Override public void onProgress(String t, int p, int d, int total) {}
            @Override public void onFinished(int ok, int failed, boolean cancelled) {}
        });
        Thread[] threads = new Thread[4];
        for (int t = 0; t < threads.length; t++) {
            final int base = t * 125;
            threads[t] = new Thread(() -> {
                for (int i = 0; i < 125; i++) {
                    Uploader.Job j = new Uploader.Job(null,
                            "f" + (base + i) + ".jpg", "DCIM/Camera");
                    j.mediaKey = (base + i) + "|1|1";
                    up.add(j);
                    up.pending();
                    up.pendingMediaKeys();
                }
            });
        }
        for (Thread t : threads) t.start();
        for (Thread t : threads) t.join();
        assertEquals(500, up.pending());
        assertEquals(500, up.pendingMediaKeys().size());
    }

    /** v1.0.10 fail-safe startup: upgrading with Krishna's real data
     *  shape (161 files, 28 folders, Bengali names, logged in, daily
     *  limit 100) must open Home in safe mode, never crash on launch
     *  (1 Jan 2027: v1.0.9 splash-only crash loop). */
    @Test public void upgradeSafeModeOpensHomeWith161() throws Exception {
        android.content.Context app = org.robolectric.RuntimeEnvironment.getApplication();
        // Persisted local index from the old version, incl. bad lines.
        StringBuilder sb = new StringBuilder();
        sb.append("garbage line\n\nshort\tline\n");
        for (int i = 0; i < 161; i++) {
            boolean video = i >= 140;
            String name = i % 17 == 0 ? "ছবি-" + i + ".jpg"
                    : (video ? "VID_" + i + ".mp4" : "IMG_" + i + ".jpg");
            String folder = "Pictures/Folder" + (i % 28);
            sb.append(Meta.enc(name)).append('\t').append(100000 + i).append('\t')
                    .append(Meta.enc(folder)).append('\t').append(1767000000 + i).append('\t')
                    .append(0).append('\t').append(Meta.enc("")).append('\t')
                    .append(5000 + i).append('\t').append(6000 + i).append('\t')
                    .append("").append('\t').append(video ? "video" : "photo").append('\t')
                    .append(Meta.enc(video ? "video/mp4" : "image/jpeg")).append('\t')
                    .append(Meta.enc("")).append('\n');
        }
        try (FileOutputStream fos = new FileOutputStream(
                new File(app.getFilesDir(), "index.tsv"))) {
            fos.write(sb.toString().getBytes("UTF-8"));
        }
        app.getSharedPreferences("televault", android.content.Context.MODE_PRIVATE)
                .edit()
                .putBoolean("loggedIn1", true)
                .putString("name1", "পিঁপড়া বিদ্যা")
                .putInt("cTotal", 161).putInt("cPhotos", 140).putInt("cVideos", 21)
                .putLong("cWhen", System.currentTimeMillis())
                .putBoolean("auto", true)
                .putInt("dailyLimit", 100)
                .putString("uploadDay", Meta.todayKey(System.currentTimeMillis()))
                .putInt("uploadCount", 42)
                .commit();

        MainActivity a = Robolectric.buildActivity(MainActivity.class)
                .create().start().resume().get();
        assertEquals("home", a.screen);
        assertTrue("safe mode on first upgraded launch", a.safeMode);
        assertEquals(161, a.items.size());
        assertEquals(161, a.currentCounts()[0]);
        assertTrue(hasText(a.getWindow().getDecorView(), "Try connecting again"));
        assertTrue(hasText(a.getWindow().getDecorView(), "Reset connection"));
        shot(a, "test-render-home-safe.png");

        // TDLib init failure (native lib cannot load here, standing in
        // for any phone-side start failure) must land back on safe
        // Home, not crash the launch.
        a.startTd(1);
        assertEquals("home", a.screen);
        assertTrue(a.safeMode);
        assertEquals(161, a.items.size());
    }

    /** v1.0.10: a previous launch that never reached Home (startup
     *  marker still set) opens safe Home next time — no crash loop. */
    @Test public void incompleteStartupOpensSafeHome() throws Exception {
        android.content.Context app = org.robolectric.RuntimeEnvironment.getApplication();
        app.getSharedPreferences("televault", android.content.Context.MODE_PRIVATE)
                .edit()
                .putBoolean("loggedIn1", true)
                .putString("name1", "Krishna")
                .putBoolean("startupIncomplete", true)
                .putLong("lastSeenVersionCode", 11)
                .commit();
        MainActivity a = Robolectric.buildActivity(MainActivity.class)
                .create().start().resume().get();
        assertEquals("home", a.screen);
        assertTrue(a.safeMode);
        assertTrue(hasText(a.getWindow().getDecorView(), "Opened safely"));
    }

    /** v1.0.11: a listener exception while a job settles must not
     *  kill the queue (running=true, nothing ever starting again was
     *  one path to the hour-long silent stall, 1 Jan 2027). */
    @Test public void listenerExceptionDoesNotKillQueue() throws Exception {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).create().start().resume().get();
        a.getSharedPreferences("televault", android.content.Context.MODE_PRIVATE)
                .edit().clear().commit();
        Store store = new Store(a);
        store.setWifiOnly(false);
        final boolean[] finished = {false};
        Uploader up = new Uploader(a, null, store, new Uploader.Listener() {
            @Override public void onProgress(String t, int p, int d, int total) {
                throw new RuntimeException("ui boom");
            }
            @Override public void onJobSettled(boolean ok, Uploader.Job j, long size,
                                               long mid, int fid) {
                throw new RuntimeException("settled boom");
            }
            @Override public void onFinished(int ok, int failed, boolean cancelled) {
                finished[0] = true;
                throw new RuntimeException("finished boom");
            }
        });
        File real = new File(a.getCacheDir(), "real.jpg");
        try (FileOutputStream fos = new FileOutputStream(real)) { fos.write(new byte[10]); }
        Uploader.Job current = new Uploader.Job(real, "real.jpg", "DCIM/Camera");
        Uploader.Job missing = new Uploader.Job(
                new File(a.getCacheDir(), "gone.jpg"), "gone.jpg", "DCIM/Camera");
        up.add(missing);
        java.lang.reflect.Field runningF = Uploader.class.getField("running");
        runningF.setBoolean(up, true);
        java.lang.reflect.Field currentF = Uploader.class.getDeclaredField("current");
        currentF.setAccessible(true);
        currentF.set(up, current);
        java.lang.reflect.Method finishCurrent = Uploader.class
                .getDeclaredMethod("finishCurrent", boolean.class, boolean.class);
        finishCurrent.setAccessible(true);
        finishCurrent.invoke(up, true, false); // must not throw
        ShadowLooper.idleMainLooper(3, java.util.concurrent.TimeUnit.SECONDS);
        assertTrue("queue reached finish despite listener exceptions", finished[0]);
        assertEquals(0, up.pending());
        assertTrue("uploader no longer running", !up.running);
        assertEquals("missing file recorded for needs attention",
                1, store.failedCount());
    }

    /** v1.0.11: a file stalling a second time goes to Needs
     *  attention and the queue moves on, instead of rotating. */
    @Test public void secondStallSkipsToNeedsAttention() throws Exception {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).create().start().resume().get();
        a.getSharedPreferences("televault", android.content.Context.MODE_PRIVATE)
                .edit().clear().commit();
        Store store = new Store(a);
        Uploader up = new Uploader(a, null, store, new Uploader.Listener() {
            @Override public void onProgress(String t, int p, int d, int total) {}
            @Override public void onFinished(int ok, int failed, boolean cancelled) {}
        });
        File real = new File(a.getCacheDir(), "stuck.mp4");
        try (FileOutputStream fos = new FileOutputStream(real)) { fos.write(new byte[10]); }
        Uploader.Job job = new Uploader.Job(real, "stuck.mp4", "Download");
        job.stallRetries = 1; // already stalled once
        Uploader.class.getField("running").setBoolean(up, true);
        java.lang.reflect.Field currentF = Uploader.class.getDeclaredField("current");
        currentF.setAccessible(true);
        currentF.set(up, job);
        java.lang.reflect.Method stallRetry = Uploader.class
                .getDeclaredMethod("stallRetry");
        stallRetry.setAccessible(true);
        stallRetry.invoke(up);
        assertEquals("second stall recorded in needs attention",
                1, store.failedCount());
        assertEquals(0, up.pending());
    }

    /** v1.0.11: foreground upload service shows an ongoing
     *  tap-to-open notification and stops cleanly. */
    @Test public void uploadServiceForegroundNotification() {
        android.content.Context app = org.robolectric.RuntimeEnvironment.getApplication();
        UploadService svc = Robolectric.buildService(UploadService.class)
                .create().get();
        svc.onStartCommand(null, 0, 1);
        assertTrue(UploadService.isRunning());
        android.app.NotificationManager nm = (android.app.NotificationManager)
                app.getSystemService(android.content.Context.NOTIFICATION_SERVICE);
        org.robolectric.shadows.ShadowNotificationManager shadow =
                org.robolectric.Shadows.shadowOf(nm);
        Notification n = shadow.getNotification(UploadService.NOTIFICATION_ID);
        assertNotNull("foreground notification posted", n);
        assertNotNull("notification tap opens app", n.contentIntent);
        Intent saved = org.robolectric.Shadows.shadowOf(n.contentIntent)
                .getSavedIntent();
        assertEquals(MainActivity.class.getName(),
                saved.getComponent().getClassName());
        assertTrue("notification ongoing",
                (n.flags & Notification.FLAG_ONGOING_EVENT) != 0);
        svc.onDestroy();
        assertTrue(!UploadService.isRunning());
    }

    /** v1.0.12: with Telegram unreachable, recovery climbs the
     *  bounded ladder (soft probe -> restarts) and then pauses
     *  honestly with the file still queued — never the infinite
     *  "reconnecting…" of v1.0.11, never Needs attention. */
    @Test public void recoveryLadderPausesHonestly() throws Exception {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).create().start().resume().get();
        a.getSharedPreferences("televault", android.content.Context.MODE_PRIVATE)
                .edit().clear().commit();
        Store store = new Store(a);
        store.setWifiOnly(false);
        Td td = new Td(a, store, 1, new Td.Listener() {
            @Override public void onAuthState(org.drinkless.tdlib.TdApi.AuthorizationState s) {}
            @Override public void onReady(long chatId) {}
            @Override public void onChannelProblem(String m) {}
            @Override public void onUpdate(org.drinkless.tdlib.TdApi.Update u) {}
            @Override public void onError(String m) {}
        });
        final java.util.List<String> texts = new ArrayList<>();
        Uploader up = new Uploader(a, td, store, new Uploader.Listener() {
            @Override public void onProgress(String t, int p, int d, int total) {
                texts.add(t);
            }
            @Override public void onFinished(int ok, int failed, boolean cancelled) {}
        });
        File real = new File(a.getCacheDir(), "waiting.jpg");
        try (FileOutputStream fos = new FileOutputStream(real)) { fos.write(new byte[10]); }
        up.add(new Uploader.Job(real, "waiting.jpg", "DCIM/Camera"));
        up.start();
        // Pretend Telegram has already been unreachable for a minute
        // so the next waiting tick enters the recovery ladder.
        java.lang.reflect.Field waitingF = Uploader.class
                .getDeclaredField("waitingSinceAt");
        waitingF.setAccessible(true);
        waitingF.setLong(up, System.currentTimeMillis() - 61_000);
        java.lang.reflect.Field stallF = Uploader.class
                .getDeclaredField("stallSinceAt");
        stallF.setAccessible(true);
        stallF.setLong(up, System.currentTimeMillis() - 61_000);
        // Waiting-for-Telegram minute, soft probe, two restart waits:
        // simulated time runs the whole ladder.
        ShadowLooper.idleMainLooper(5, java.util.concurrent.TimeUnit.MINUTES);
        boolean sawAttempt = false;
        for (String t : texts) if (t.contains("attempt 2")) sawAttempt = true;
        assertTrue("status showed recovery attempt", sawAttempt);
        assertEquals("final status is the honest pause",
                Meta.CONNECTION_PAUSED_TEXT, texts.get(texts.size() - 1));
        assertEquals("file stays queued, not lost", 1, up.pending());
        assertEquals("file not dumped into needs attention",
                0, store.failedCount());
        up.cancel();
    }

    /** v1.0.13: the exact upload queue survives app death and
     *  restores without duplicating files already in the vault. */
    @Test public void persistedQueueSurvivesAppDeath() throws Exception {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).create().start().resume().get();
        armAutoBackup(a);
        File f1 = new File(a.getCacheDir(), "q1.jpg");
        File f2 = new File(a.getCacheDir(), "q2.jpg");
        try (FileOutputStream o = new FileOutputStream(f1)) { o.write(new byte[10]); }
        try (FileOutputStream o = new FileOutputStream(f2)) { o.write(new byte[20]); }
        Uploader.Job j1 = new Uploader.Job(f1, "q1.jpg", "DCIM/Camera");
        j1.mediaKey = "1|10|1"; j1.deleteAfter = true;
        Uploader.Job j2 = new Uploader.Job(f2, "q2.jpg", "DCIM/Camera");
        j2.mediaKey = "2|20|1"; j2.deleteAfter = true;
        a.uploader.add(j1);
        a.uploader.add(j2);
        assertEquals(2, a.store.queueLines().size());
        // q2 actually reached the vault before the app died.
        java.util.Set<String> idx = a.store.indexKeys();
        idx.add(Meta.dedupeKey("q2.jpg", 20));
        a.store.saveIndexKeys(idx);
        // Simulate app death: brand-new uploader, same store.
        Uploader fresh = new Uploader(a, a.td, a.store, new Uploader.Listener() {
            @Override public void onProgress(String t, int p, int d, int total) {}
            @Override public void onFinished(int ok, int failed, boolean cancelled) {}
        });
        int restored = fresh.restorePersistedQueue();
        assertEquals("only the unsent file returns", 1, restored);
        assertEquals(1, fresh.pending());
        assertTrue(fresh.pendingMediaKeys().contains("1|10|1"));
        // Restoring again never duplicates.
        assertEquals(0, fresh.restorePersistedQueue());
        assertEquals(1, fresh.pending());
    }

    /** 80 waiting camera photos in a fake MediaStore (Robolectric's
     *  shadow resolver returns no cursor for the Bundle query unless
     *  one is registered). */
    private void seedMediaCursor(MainActivity a) {
        android.content.ContentResolver cr = a.getContentResolver();
        org.robolectric.fakes.RoboCursor images = new org.robolectric.fakes.RoboCursor();
        images.setColumnNames(java.util.Arrays.asList(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_ADDED,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.BUCKET_DISPLAY_NAME));
        Object[][] rows = new Object[80][];
        for (int i = 0; i < 80; i++) {
            rows[i] = new Object[]{i + 1, "seed-" + i + ".jpg", 1000,
                    1700000000 + i, "DCIM/Camera", "Camera"};
            Uri uri = android.content.ContentUris.withAppendedId(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, i + 1);
            org.robolectric.Shadows.shadowOf(cr).registerInputStreamSupplier(uri,
                    () -> new java.io.ByteArrayInputStream(new byte[1000]));
        }
        images.setResults(rows);
        org.robolectric.Shadows.shadowOf(cr).setCursor(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, images);
        org.robolectric.fakes.RoboCursor videos = new org.robolectric.fakes.RoboCursor();
        videos.setColumnNames(java.util.Arrays.asList(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_ADDED,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.BUCKET_DISPLAY_NAME));
        videos.setResults(new Object[0][]);
        org.robolectric.Shadows.shadowOf(cr).setCursor(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI, videos);
    }
}
