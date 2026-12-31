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
        manifest = "/home/hatch/workspace/televault/.build/build8/AndroidManifest.xml",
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
