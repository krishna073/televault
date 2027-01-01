package com.krishna073.televault;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.drinkless.tdlib.TdApi;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.net.HttpURLConnection;
import java.net.URL;

public final class MainActivity extends Activity {
    static final int BG = 0xFF07090D, CARD = 0xFF111722, BORDER = 0xFF202A3A;
    static final int TEXT = 0xFFFFFFFF, MUTED = 0xFF93A1B5, BLUE = 0xFF229ED9, SKY = 0xFF55C7FF;
    static final int REQ_PICK = 11, REQ_PERM = 12;

    Store store;
    Td td;
    Uploader uploader;
    LinearLayout content;
    LinearLayout navBar;
    ScrollView scrollView;
    /** Inside-folder grid renders in pages so a 3,000-file folder stays
     *  smooth; thumbnails load only for the page actually shown. */
    static final int FOLDER_GRID_PAGE = 160;
    int folderGridShown = FOLDER_GRID_PAGE;
    String screen = "connecting"; // setup|phone|code|password|connecting|problem|home|gallery|preview|fullscreen|folders|settings
    String statusMsg = "";
    String problemMsg = "";
    String passwordHint = "";
    List<Td.Item> items = new ArrayList<>();
    boolean scanning = false;
    int pendingIndexFileId = 0;       // channel index download in flight
    long pendingIndexMessageId = 0;
    boolean backupScanning = false; // one auto-backup scan at a time
    String galleryFolder = null; // null = all
    String galleryKind = null; // null | photo | video
    final Map<Integer, List<ImageView>> thumbViews = new HashMap<>();
    final Map<Integer, Td.Item> downloading = new HashMap<>();
    final Map<Integer, String> thumbPaths = new HashMap<>();
    final Set<Integer> previewRequested = new HashSet<>();
    Td.Item previewItem = null;
    int downloadPercent = -1;
    boolean updateDialogShowing = false;
    File pendingUpdateApk = null;

    /** Single source of truth: the installed package version. */
    String appVersion() {
        try {
            String v = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            if (v != null && !v.isEmpty()) return v;
        } catch (Exception ignored) {}
        return "1.0.13";
    }
    long appVersionCode() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
        } catch (Exception e) { return 0; }
    }
    int uploadPercent = -1;
    String uploadText = "";
    long lastProgressRenderAt = 0;
    int lastProgressPercent = -2;
    // Live count updates: coalesced re-renders that keep screen + scroll.
    final android.os.Handler liveHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    boolean liveRenderPending = false;
    long lastAutoRefreshAt = 0;
    /** Krishna's rule (31 Dec 2026): auto upload starts 10 seconds after
     *  entering the app, never the instant it opens — the channel check
     *  and list merge get time to settle first. One timer at a time:
     *  leaving/re-entering or switching account replaces it, and any
     *  manual upload action cancels it (manual is always immediate). */
    Runnable pendingAutoRescan = null;
    /** Persistent auto-scan demand (v1.0.13): stays pending and
     *  retries every 30s until a scan really runs. v1.0.12 dropped
     *  the one-shot attempt silently when any condition was unmet
     *  at timer fire, so auto backup never started by itself. */
    boolean autoScanPending = false;
    long autoScanDeadlineAt = 0;
    int autoScanWaitReason = Meta.AUTO_WAIT_READY;
    /** Connecting-screen watchdog (v1.0.13): re-entry could sit on
     *  "Connecting…" forever on a missed ready callback. */
    long connectingSinceAt = 0;
    Runnable connectingWatchdog = null;
    android.net.ConnectivityManager.NetworkCallback autoScanNetworkCallback = null;
    /** Fail-safe startup (v1.0.10): true when Home opened without
     *  starting Telegram because the previous launch never reached
     *  Home, this is the first launch after upgrading from a version
     *  that could crash on launch, or TDLib failed to start. Home,
     *  counts and the local index still work; connecting is one tap. */
    boolean safeMode = false;
    String safeModeMsg = "";

    /** Entry demand: 10-second rule, deadline fixed by the first
     *  scheduling — repeated onReady from a flapping connection
     *  must not postpone auto backup forever (v1.0.13). */
    void scheduleAutoRescanOnEntry() {
        requestAutoRescan(true);
    }

    void requestAutoRescan(boolean entryDelay) {
        autoScanPending = true;
        autoScanDeadlineAt = Meta.autoScanDeadline(autoScanDeadlineAt,
                android.os.SystemClock.uptimeMillis(), entryDelay);
        armAutoScanTimer();
        scheduleLiveRender();
    }

    private void armAutoScanTimer() {
        if (pendingAutoRescan != null) {
            liveHandler.removeCallbacks(pendingAutoRescan);
            pendingAutoRescan = null;
        }
        if (!autoScanPending) return;
        long delay = Math.max(0,
                autoScanDeadlineAt - android.os.SystemClock.uptimeMillis());
        pendingAutoRescan = () -> {
            pendingAutoRescan = null;
            attemptAutoRescan();
        };
        liveHandler.postDelayed(pendingAutoRescan, delay);
    }

    /** Try the pending auto scan now. Any unmet transient condition
     *  keeps the demand pending with a 30s retry and an honest Home
     *  reason — never a silent drop (v1.0.13). */
    void attemptAutoRescan() {
        if (!autoScanPending) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (now < autoScanDeadlineAt) {
            autoScanWaitReason = Meta.AUTO_WAIT_DELAY;
            armAutoScanTimer();
            scheduleLiveRender();
            return;
        }
        // Restored/queued files resume first; batch end re-demands
        // a refill scan. Wi-Fi-only and the daily limit still hold.
        if (uploader != null && uploader.pending() > 0 && !uploader.running
                && td != null && td.chatId != 0) {
            if (store.dailyLimitReached()) {
                autoScanWaitReason = Meta.AUTO_WAIT_LIMIT;
                autoScanDeadlineAt = now + Meta.AUTO_RESCAN_RETRY_MS;
                armAutoScanTimer();
                scheduleLiveRender();
                return;
            }
            if (store.wifiOnly() && !AutoBackup.isUnmetered(this)) {
                autoScanWaitReason = Meta.AUTO_WAIT_WIFI;
                autoScanDeadlineAt = now + Meta.AUTO_RESCAN_RETRY_MS;
                armAutoScanTimer();
                scheduleLiveRender();
                return;
            }
            autoScanPending = false;
            autoScanDeadlineAt = 0;
            autoScanWaitReason = Meta.AUTO_WAIT_READY;
            uploader.start();
            uploader.kickIfIdle();
            scheduleLiveRender();
            return;
        }
        int reason = Meta.autoScanWaitReason(
                store.autoBackup(), store.wifiOnly(),
                AutoBackup.isUnmetered(this), store.dailyLimitReached(),
                backupScanning, Uploader.isOtherRunning(uploader),
                uploader != null && uploader.running && uploader.pending() > 0,
                td != null && td.chatId != 0,
                AutoBackup.permissionState(this) != 0);
        autoScanWaitReason = reason;
        if (reason == Meta.AUTO_WAIT_READY) {
            autoScanPending = false;
            autoScanDeadlineAt = 0;
            if (!backupNow(true)) {
                // A guard raced us (Wi-Fi dropped mid-check): keep
                // the demand and retry instead of dropping it.
                autoScanPending = true;
                autoScanDeadlineAt = now + Meta.AUTO_RESCAN_RETRY_MS;
                armAutoScanTimer();
            }
            scheduleLiveRender();
            return;
        }
        if (!Meta.autoScanShouldRetry(reason)) {
            autoScanPending = false;
            autoScanDeadlineAt = 0;
            scheduleLiveRender();
            return;
        }
        autoScanDeadlineAt = now + Meta.AUTO_RESCAN_RETRY_MS;
        armAutoScanTimer();
        scheduleLiveRender();
    }

    void cancelPendingAutoRescan() {
        autoScanPending = false;
        autoScanDeadlineAt = 0;
        autoScanWaitReason = Meta.AUTO_WAIT_READY;
        if (pendingAutoRescan != null) {
            liveHandler.removeCallbacks(pendingAutoRescan);
            pendingAutoRescan = null;
        }
    }

    /** Wi-Fi returning must retry a pending auto scan at once, not
     *  at the next 30s tick (v1.0.13). */
    void registerAutoScanNetworkCallback() {
        if (autoScanNetworkCallback != null) return;
        try {
            android.net.ConnectivityManager cm =
                    (android.net.ConnectivityManager) getSystemService(
                            CONNECTIVITY_SERVICE);
            if (cm == null) return;
            autoScanNetworkCallback =
                    new android.net.ConnectivityManager.NetworkCallback() {
                        @Override public void onAvailable(
                                android.net.Network n) { onAutoScanNetworkChanged(); }
                        @Override public void onCapabilitiesChanged(
                                android.net.Network n,
                                android.net.NetworkCapabilities c) {
                            onAutoScanNetworkChanged();
                        }
                    };
            cm.registerDefaultNetworkCallback(autoScanNetworkCallback);
        } catch (Throwable ignored) { autoScanNetworkCallback = null; }
    }

    void onAutoScanNetworkChanged() {
        liveHandler.post(() -> {
            if (td != null) td.setNetworkType(AutoBackup.networkKind(this));
            if (autoScanPending
                    && android.os.SystemClock.uptimeMillis() >= autoScanDeadlineAt)
                attemptAutoRescan();
        });
    }

    private void unregisterAutoScanNetworkCallback() {
        if (autoScanNetworkCallback == null) return;
        try {
            android.net.ConnectivityManager cm =
                    (android.net.ConnectivityManager) getSystemService(
                            CONNECTIVITY_SERVICE);
            if (cm != null) cm.unregisterNetworkCallback(autoScanNetworkCallback);
        } catch (Throwable ignored) {}
        autoScanNetworkCallback = null;
    }

    /** Connecting must never be a dead end (v1.0.13): poll while the
     *  connecting screen shows — a missed ready callback goes Home,
     *  and after the timeout safe Home opens with counts/list and
     *  Try connecting again / Reset connection. A late onReady
     *  still recovers the session by itself. */
    void armConnectingWatchdog() {
        if (!"connecting".equals(screen)) return;
        if (connectingSinceAt == 0)
            connectingSinceAt = android.os.SystemClock.uptimeMillis();
        if (connectingWatchdog != null) return;
        connectingWatchdog = () -> {
            connectingWatchdog = null;
            if (!"connecting".equals(screen)) {
                connectingSinceAt = 0;
                return;
            }
            if (td != null && td.ready && td.chatId != 0) {
                // Ready callback was missed: Home now, auto backup
                // demand armed as on a normal onReady.
                connectingSinceAt = 0;
                safeMode = false;
                try { store.setStartupIncomplete(false); }
                catch (Throwable ignored) {}
                screen = "home";
                render();
                refreshItems(false);
                scheduleAutoRescanOnEntry();
                return;
            }
            if (Meta.connectingTimedOut(connectingSinceAt,
                    android.os.SystemClock.uptimeMillis())) {
                connectingSinceAt = 0;
                safeMode = true;
                safeModeMsg = "Connecting is taking too long, so Home "
                        + "opened safely. Your files are safe in the "
                        + "TELEVAULT channel. If Telegram connects, this "
                        + "screen will update by itself — or tap Try "
                        + "connecting again.";
                try { store.setStartupIncomplete(false); }
                catch (Throwable ignored) {}
                try { loadLocalIndexItems(); } catch (Throwable ignored) {}
                screen = "home";
                render();
                return;
            }
            armConnectingWatchdog();
        };
        liveHandler.postDelayed(connectingWatchdog, 5_000);
    }

    void cancelConnectingWatchdog() {
        connectingSinceAt = 0;
        if (connectingWatchdog != null) {
            liveHandler.removeCallbacks(connectingWatchdog);
            connectingWatchdog = null;
        }
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        store = new Store(this);
        // Preview cache hard cap (200 MB) also enforced on every app start.
        new Thread(() -> {
            try {
                PreviewCache.enforceCap(PreviewCache.dir(this), PreviewCache.CAP_BYTES);
            } catch (Throwable ignored) {}
        }).start();
        buildShell();
        registerAutoScanNetworkCallback();
        // Correct counts from the first frame: the persisted local index
        // is shown immediately, never a wrong "1 file" until Refresh.
        // A damaged index must never stop the app opening (v1.0.10).
        try { loadLocalIndexItems(); } catch (Throwable ignored) {}
        int slot = 1;
        try { slot = store.activeSlot(); } catch (Throwable ignored) {}
        if (slot != 1 && slot != 2) slot = 1;
        boolean loggedIn = false, hasCreds = false;
        try { loggedIn = store.loggedIn(slot); } catch (Throwable ignored) {}
        try { hasCreds = store.hasCreds(slot); } catch (Throwable ignored) {}
        // Fail-safe startup (v1.0.10): if the previous launch never
        // reached Home, or this is the first launch after upgrading
        // from a version without the startup marker (<=1.0.9 could
        // crash on launch with existing data, 1 Jan 2027), open Home
        // in safe mode first. Telegram connects on one tap, and a
        // crash loop is impossible.
        boolean previousIncomplete = false;
        long lastSeen = 0;
        try {
            previousIncomplete = store.startupIncomplete();
            lastSeen = store.lastSeenVersionCode();
        } catch (Throwable ignored) {}
        boolean upgradeFromOld = lastSeen == 0 && loggedIn && !items.isEmpty();
        try { store.setLastSeenVersionCode(Math.max(appVersionCode(), 11)); }
        catch (Throwable ignored) {}
        if ((previousIncomplete || upgradeFromOld) && (loggedIn || hasCreds)) {
            safeMode = true;
            safeModeMsg = previousIncomplete
                    ? "The app did not finish opening last time, so it opened safely "
                      + "without connecting. Your files are safe in the TELEVAULT channel."
                    : "The app was updated, so it opened safely first. "
                      + "Your files are safe in the TELEVAULT channel.";
            screen = "home";
            render();
        } else if (hasCreds) {
            try { store.setStartupIncomplete(true); } catch (Throwable ignored) {}
            screen = "connecting";
            render();
            // Start Telegram after the first frame is on screen, so a
            // connection failure can never hide the whole app.
            final int startSlot = slot;
            liveHandler.post(() -> startTd(startSlot));
        } else {
            screen = "setup";
            render();
        }
        try { checkForUpdate(false); } catch (Throwable ignored) {}
    }

    @Override protected void onResume() {
        super.onResume();
        // Permission granted in Settings / Wi-Fi back while away:
        // a pending auto scan retries on return (v1.0.13).
        if (autoScanPending
                && android.os.SystemClock.uptimeMillis() >= autoScanDeadlineAt)
            attemptAutoRescan();
        if (pendingUpdateApk != null && pendingUpdateApk.exists()
                && (Build.VERSION.SDK_INT < 26 || getPackageManager().canRequestPackageInstalls())) {
            File apk = pendingUpdateApk;
            pendingUpdateApk = null;
            launchInstaller(apk);
        }
    }

    @Override protected void onDestroy() {
        cancelPendingAutoRescan();
        cancelConnectingWatchdog();
        unregisterAutoScanNetworkCallback();
        // A normal exit (back button, update install) is not a crash:
        // clear the startup marker so the next launch connects as
        // usual. A crash never reaches onDestroy, so the marker
        // survives exactly the launches it must catch.
        try { if (store != null) store.setStartupIncomplete(false); }
        catch (Throwable ignored) {}
        if (td != null) td.close();
        super.onDestroy();
    }

    // ---------- shell ----------
    void buildShell() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        ScrollView scroll = new ScrollView(this);
        scrollView = scroll;
        scroll.setFillViewport(true);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(20), dp(18), dp(24));
        scroll.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        navBar = new LinearLayout(this);
        navBar.setOrientation(LinearLayout.HORIZONTAL);
        navBar.setBackgroundColor(0xFF0B0F16);
        navBar.setPadding(dp(8), dp(10), dp(8), dp(14));
        root.addView(navBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(root);
    }

    int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }

    GradientDrawable cardBg(int fill, int stroke, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radius));
        if (stroke != 0) g.setStroke(dp(1), stroke);
        return g;
    }
    GradientDrawable blueGradient(int radius) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFF229ED9, 0xFF176BFF});
        g.setCornerRadius(dp(radius));
        return g;
    }

    TextView tv(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
    void add(View v) { content.addView(v); }
    void space(int h) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(h)));
        content.addView(v);
    }
    LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }
    Button primaryButton(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setTextSize(15);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setAllCaps(false);
        b.setBackground(blueGradient(16));
        b.setPadding(dp(16), dp(14), dp(16), dp(14));
        return b;
    }
    Button ghostButton(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(SKY);
        b.setTextSize(14);
        b.setAllCaps(false);
        b.setBackground(cardBg(CARD, BORDER, 14));
        b.setPadding(dp(14), dp(11), dp(14), dp(11));
        return b;
    }
    EditText field(String hint, int inputType) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(0xFF5E6B7E);
        e.setTextColor(TEXT);
        e.setTextSize(16);
        e.setInputType(inputType);
        e.setBackground(cardBg(CARD, BORDER, 14));
        e.setPadding(dp(16), dp(14), dp(16), dp(14));
        e.setSingleLine(true);
        return e;
    }
    LinearLayout card() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(cardBg(CARD, BORDER, 20));
        l.setPadding(dp(16), dp(16), dp(16), dp(16));
        return l;
    }
    void fullWidth(View v, int topMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topMargin);
        v.setLayoutParams(lp);
    }

    void header() {
        LinearLayout r = row();
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_launcher);
        icon.setLayoutParams(new LinearLayout.LayoutParams(dp(46), dp(46)));
        r.addView(icon);
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(11), 0, 0, 0);
        titles.addView(tv("TELEVAULT", 17, TEXT, true));
        int slot = store.activeSlot();
        String sub = store.loggedIn(slot)
                ? "Account " + slot + " · " + store.name(slot)
                : "Unlimited backup";
        titles.addView(tv(sub, 11, MUTED, false));
        r.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (store.loggedIn(slot)) {
            TextView avatar = tv(initials(store.name(slot)), 14, Color.WHITE, true);
            avatar.setGravity(Gravity.CENTER);
            avatar.setBackground(blueGradient(99));
            avatar.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
            r.addView(avatar);
        }
        add(r);
    }
    String initials(String name) {
        if (name == null || name.trim().isEmpty()) return "K";
        return name.trim().substring(0, 1).toUpperCase(Locale.US);
    }

    void renderNav() {
        navBar.removeAllViews();
        boolean show = screen.equals("home") || screen.equals("gallery")
                || screen.equals("folders") || screen.equals("foldergrid")
                || screen.equals("choosefolders") || screen.equals("settings")
                || screen.equals("needsattention");
        navBar.setVisibility(show ? View.VISIBLE : View.GONE);
        if (!show) return;
        String[][] tabs = {{"home", "Home"}, {"gallery", "Gallery"},
                {"folders", "Folders"}, {"settings", "Settings"}};
        for (String[] tab : tabs) {
            TextView t = tv(tab[1], 12, screen.equals(tab[0]) ? SKY : 0xFF7E8CA0,
                    screen.equals(tab[0]));
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(6), 0, dp(6));
            t.setOnClickListener(v -> { screen = tab[0]; render(); });
            navBar.addView(t, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
    }

    void render() {
        try { renderInner(); }
        catch (Throwable t) {
            // A damaged saved value must never blank the app: show a
            // plain fallback with a way back to Home (v1.0.10).
            try {
                content.removeAllViews();
                content.setPadding(dp(18), dp(20), dp(18), dp(24));
                add(tv("TELEVAULT", 20, TEXT, true)); space(12);
                add(tv("Something saved on this phone could not be shown. "
                        + "Your files are safe in the TELEVAULT channel.", 14, MUTED, false));
                space(16);
                Button home = primaryButton("Open Home safely");
                add(home); fullWidth(home, 0);
                home.setOnClickListener(v -> {
                    safeMode = true;
                    safeModeMsg = "The app opened safely without connecting. "
                            + "Your files are safe in the TELEVAULT channel.";
                    screen = "home";
                    render();
                });
                navBar.setVisibility(View.GONE);
            } catch (Throwable ignored) {}
        }
    }

    void renderInner() {
        content.removeAllViews();
        thumbViews.clear();
        if (screen.equals("fullscreen")) content.setPadding(0, 0, 0, 0);
        else content.setPadding(dp(18), dp(20), dp(18), dp(24));
        switch (screen) {
            case "setup": renderSetup(); break;
            case "phone": renderPhone(); break;
            case "code": renderCode(); break;
            case "password": renderPassword(); break;
            case "problem": renderProblem(); break;
            case "gallery": renderGallery(); break;
            case "preview": renderPreview(); break;
            case "fullscreen": renderFullscreen(); break;
            case "folders": renderFolders(); break;
            case "foldergrid": renderFolderGrid(); break;
            case "choosefolders": renderChooseFolders(); break;
            case "needsattention": renderNeedsAttention(); break;
            case "settings": renderSettings(); break;
            case "home": renderHome(); break;
            default: renderConnecting(); break;
        }
        renderNav();
        armConnectingWatchdog();
    }

    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    // ---------- TDLib lifecycle ----------
    void startTd(int slot) {
      try {
        // A pending auto-scan demand survives (re)connect and
        // account switch; onReady retries it (v1.0.13).
        if (td != null) td.close();
        uploader = null;
        try { loadLocalIndexItems(); } catch (Throwable ignored) {}
        td = new Td(this, store, slot, new Td.Listener() {
            @Override public void onAuthState(TdApi.AuthorizationState st) {
                if (st instanceof TdApi.AuthorizationStateWaitPhoneNumber) {
                    screen = "phone"; render();
                } else if (st instanceof TdApi.AuthorizationStateWaitCode) {
                    screen = "code"; render();
                } else if (st instanceof TdApi.AuthorizationStateWaitPassword) {
                    passwordHint = ((TdApi.AuthorizationStateWaitPassword) st).passwordHint;
                    screen = "password"; render();
                } else if (st instanceof TdApi.AuthorizationStateReady) {
                    // A reconnect mid-session must not yank Krishna
                    // off Home/Gallery into a connecting screen.
                    if (!"home".equals(screen) && !"gallery".equals(screen)
                            && !"folders".equals(screen)
                            && !"foldergrid".equals(screen)
                            && !"settings".equals(screen)
                            && !"preview".equals(screen)
                            && !"fullscreen".equals(screen)
                            && !"needsattention".equals(screen)) {
                        screen = "connecting";
                        statusMsg = "Finding your TELEVAULT channel…";
                        render();
                    }
                } else if (st instanceof TdApi.AuthorizationStateWaitEmailAddress
                        || st instanceof TdApi.AuthorizationStateWaitEmailCode
                        || st instanceof TdApi.AuthorizationStateWaitRegistration
                        || st instanceof TdApi.AuthorizationStateWaitOtherDeviceConfirmation) {
                    screen = "problem";
                    problemMsg = "Telegram is asking for an extra step this app cannot do yet. "
                            + "Open the official Telegram app, finish that step there, then come back.";
                    render();
                }
            }
            @Override public void onReady(long chatId) {
                // Reached Home connected: this launch is healthy.
                cancelConnectingWatchdog();
                safeMode = false;
                try { store.setStartupIncomplete(false); } catch (Throwable ignored) {}
                try { loadLocalIndexItems(); } catch (Throwable ignored) {}
                if (td != null) td.setNetworkType(
                        AutoBackup.networkKind(MainActivity.this));
                // Reconnects fire onReady again: only leave setup/
                // connecting screens, never interrupt browsing.
                if ("connecting".equals(screen) || "setup".equals(screen)
                        || "phone".equals(screen) || "code".equals(screen)
                        || "password".equals(screen)
                        || "problem".equals(screen)) {
                    screen = "home";
                }
                render();
                refreshItems(false); // background, throttled; counts update live
                BackupJob.schedule(MainActivity.this, store);
                // The upload queue is memory-only: if the process died
                // mid-day, reopening must rescan and refill it up to
                // today's remaining allowance, or the day silently
                // stops short of the limit (28/100, 31 Dec 2026).
                // Krishna's rule: that auto upload starts 10 seconds
                // after entering, not instantly (31 Dec 2026).
                scheduleAutoRescanOnEntry();
                if (android.os.SystemClock.uptimeMillis() >= autoScanDeadlineAt)
                    attemptAutoRescan();
            }
            @Override public void onChannelProblem(String message) {
                screen = "problem"; problemMsg = message; render();
            }
            @Override public void onUpdate(TdApi.Update u) {
                if (uploader != null) uploader.handleUpdate(u);
                ChannelIndexSync.handleUpdate(td, store, u);
                if (u instanceof TdApi.UpdateFile) onFileUpdate(((TdApi.UpdateFile) u).file);
            }
            @Override public void onError(String message) { toast(message); }
        });
        uploader = new Uploader(this, td, store, new Uploader.Listener() {
            @Override public void onProgress(String text, int percent, int done, int total) {
                uploadText = text; uploadPercent = percent;
                // Throttle full Home re-renders: progress updates can fire
                // many times a second and rebuilding the screen each time
                // makes the app feel stuck.
                long now = System.currentTimeMillis();
                if (now - lastProgressRenderAt >= 500
                        || percent != lastProgressPercent) {
                    lastProgressRenderAt = now;
                    lastProgressPercent = percent;
                    scheduleLiveRender();
                }
            }
            @Override public void onJobSettled(boolean success, Uploader.Job job, long size,
                                     long messageId, int fileId) {
                handleJobSettled(success, job, size, messageId, fileId);
            }
            @Override public void onFinished(int ok, int failed, boolean cancelled) {
              try {
                uploadPercent = -1;
                uploadText = cancelled ? "Upload cancelled."
                        : ok + " file(s) backed up" + (failed > 0 ? ", " + failed + " failed." : ".");
                toast(uploadText);
                // Hidden index catches up after a batch (throttled, and
                // never counted in the daily file limit).
                if (ok > 0 && !cancelled)
                    ChannelIndexSync.maybeSync(MainActivity.this, td, store, null);
                scheduleLiveRender();
                refreshItems(false);
              } finally {
                // A batch can end before the daily allowance does
                // (the 200 MB copy budget queues in chunks): refill
                // until the limit or a scan finds nothing left.
                // In finally, so a toast/refresh error can never
                // silently end the session (12:56 field evidence:
                // 242 files, Today 75/100, uploads stopped).
                if (!cancelled) maybeAutoRescan();
              }
            }
        });
        // Exact queue survives app death (v1.0.13): restore it;
        // the entry auto-scan demand starts it after 10 seconds.
        try { uploader.restorePersistedQueue(); } catch (Throwable ignored) {}
        if (!td.start()) onTdStartFailure();
      } catch (Throwable t) {
        onTdStartFailure();
      }
    }

    /** Telegram could not start: stay on Home in safe mode with the
     *  local index and counts, never crash (v1.0.10). */
    void onTdStartFailure() {
        safeMode = true;
        safeModeMsg = "Telegram could not start on this phone just now. "
                + "Your files are safe in the TELEVAULT channel. "
                + "Try connecting again, or reset the connection.";
        try { store.setStartupIncomplete(false); } catch (Throwable ignored) {}
        screen = "home";
        render();
    }

    /** Safe-mode Home button: connect now (marker set first, so a
     *  native crash during connect reopens safe mode next launch). */
    void tryConnectFromSafeMode() {
        int slot = store.activeSlot();
        if (!store.hasCreds(slot)) {
            safeMode = false;
            screen = "setup";
            render();
            toast("Enter your api_id and api_hash again to reconnect.");
            return;
        }
        // Reuse a connection that is already up or still coming up
        // instead of tearing it down and wedging on Connecting
        // (v1.0.13 re-entry fault).
        if (td != null && td.slot == slot && td.ready && td.chatId != 0) {
            safeMode = false;
            screen = "home";
            render();
            scheduleAutoRescanOnEntry();
            return;
        }
        if (td != null && td.slot == slot && !td.isClosed()) {
            safeMode = false;
            screen = "connecting";
            statusMsg = "Connecting to Telegram…";
            render();
            return;
        }
        safeMode = false;
        try { store.setStartupIncomplete(true); } catch (Throwable ignored) {}
        screen = "connecting";
        statusMsg = "Connecting to Telegram…";
        render();
        liveHandler.post(() -> startTd(slot));
    }

    /** Safe-mode recovery: move the possibly damaged TDLib database
     *  aside (never delete it outright), forget its key, and log in
     *  fresh. Channel files, settings and the local index stay. */
    void confirmResetConnection() {
        int slot = store.activeSlot();
        new AlertDialog.Builder(this)
                .setTitle("Reset connection?")
                .setMessage("This moves the saved Telegram connection on this phone aside "
                        + "and logs in fresh. Telegram may send a new login code. "
                        + "Your files stay safe in the TELEVAULT channel, and your "
                        + "settings and file list stay on this phone.")
                .setPositiveButton("Reset connection", (d, w) -> resetConnection(slot))
                .setNegativeButton("Cancel", null)
                .show();
    }

    void resetConnection(int slot) {
        try {
            if (td != null) { td.close(); td = null; }
            File base = new File(getFilesDir(), "tdlib" + slot);
            if (base.exists()) {
                File aside = new File(getFilesDir(),
                        "tdlib" + slot + ".broken-" + System.currentTimeMillis());
                if (!base.renameTo(aside)) deleteRecursive(base);
            }
            store.clearDbKey(slot);
            safeMode = false;
            store.setStartupIncomplete(true);
            screen = "connecting";
            statusMsg = "Connecting to Telegram…";
            render();
            liveHandler.post(() -> startTd(slot));
        } catch (Throwable t) {
            onTdStartFailure();
        }
    }

    void switchAccount(int slot) {
        if (uploader != null && uploader.running) { toast("Wait for the upload to finish first."); return; }
        store.setActiveSlot(slot);
        if (store.hasCreds(slot)) {
            screen = "connecting"; statusMsg = "Switching to Account " + slot + "…"; render();
            startTd(slot);
        } else {
            if (td != null) td.close();
            screen = "setup"; render();
        }
    }

    // ---------- login screens ----------
    void renderSetup() {
        int slot = store.activeSlot();
        header(); space(26);
        add(tv("Set up Account " + slot, 26, TEXT, true)); space(8);
        add(tv("TeleVault uses your own Telegram account. First, get your free api_id and "
                + "api_hash from my.telegram.org → API development tools, then paste them here. "
                + "They stay encrypted on this phone only — never share them with anyone.", 14, MUTED, false));
        space(18);
        EditText apiId = field("api_id (numbers only)", InputType.TYPE_CLASS_NUMBER);
        add(apiId); fullWidth(apiId, 0);
        EditText apiHash = field("api_hash", InputType.TYPE_CLASS_TEXT);
        add(apiHash); fullWidth(apiHash, 12);
        Button go = primaryButton("Save and continue");
        add(go); fullWidth(go, 18);
        go.setOnClickListener(v -> {
            String idText = apiId.getText().toString().trim();
            String hash = apiHash.getText().toString().trim();
            int id;
            try { id = Integer.parseInt(idText); } catch (Exception e) { id = 0; }
            if (id <= 0) { toast("api_id must be a number."); return; }
            if (hash.length() < 16) { toast("api_hash looks too short. Copy the full hash."); return; }
            store.saveCreds(slot, id, hash);
            screen = "connecting"; statusMsg = "Connecting to Telegram…"; render();
            startTd(slot);
        });
        int other = Store.other(slot);
        if (store.loggedIn(other)) {
            Button back = ghostButton("Back to Account " + other + " (" + store.name(other) + ")");
            add(back); fullWidth(back, 12);
            back.setOnClickListener(v -> switchAccount(other));
        }
        space(16);
        add(tv("Version " + appVersion(), 12, MUTED, false));
    }

    void renderPhone() {
        int slot = store.activeSlot();
        header(); space(26);
        add(tv("Your phone number", 26, TEXT, true)); space(8);
        add(tv("Account " + slot + " — enter the Telegram number with country code. "
                + "Telegram will send a login code to that account.", 14, MUTED, false));
        space(18);
        EditText phone = field("+8801XXXXXXXXX", InputType.TYPE_CLASS_PHONE);
        phone.setText("+880");
        phone.setSelection(phone.getText().length());
        add(phone); fullWidth(phone, 0);
        Button go = primaryButton("Send login code");
        add(go); fullWidth(go, 18);
        go.setOnClickListener(v -> {
            String num = phone.getText().toString().trim();
            if (num.length() < 8) { toast("Enter the full number with country code."); return; }
            go.setEnabled(false); go.setText("Sending…");
            td.send(new TdApi.SetAuthenticationPhoneNumber(num, null), r -> {
                go.setEnabled(true); go.setText("Send login code");
                if (r instanceof TdApi.Error) toast(Td.errText((TdApi.Error) r));
            });
        });
    }

    void renderCode() {
        header(); space(26);
        add(tv("Enter the code", 26, TEXT, true)); space(8);
        add(tv("Telegram sent a login code to your Telegram app (or by SMS). Type it here. "
                + "Never share this code with anyone.", 14, MUTED, false));
        space(18);
        EditText code = field("Login code", InputType.TYPE_CLASS_NUMBER);
        add(code); fullWidth(code, 0);
        Button go = primaryButton("Log in");
        add(go); fullWidth(go, 18);
        go.setOnClickListener(v -> {
            String c = code.getText().toString().trim();
            if (c.isEmpty()) { toast("Type the code first."); return; }
            go.setEnabled(false); go.setText("Checking…");
            td.send(new TdApi.CheckAuthenticationCode(c), r -> {
                go.setEnabled(true); go.setText("Log in");
                if (r instanceof TdApi.Error) toast(Td.errText((TdApi.Error) r));
            });
        });
    }

    void renderPassword() {
        header(); space(26);
        add(tv("Two-step password", 26, TEXT, true)); space(8);
        add(tv("This account has a two-step verification password."
                + (passwordHint == null || passwordHint.isEmpty() ? "" : " Hint: " + passwordHint),
                14, MUTED, false));
        space(18);
        EditText pass = field("Password", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        add(pass); fullWidth(pass, 0);
        Button go = primaryButton("Continue");
        add(go); fullWidth(go, 18);
        go.setOnClickListener(v -> {
            String pw = pass.getText().toString();
            if (pw.isEmpty()) { toast("Type the password first."); return; }
            go.setEnabled(false); go.setText("Checking…");
            td.send(new TdApi.CheckAuthenticationPassword(pw), r -> {
                go.setEnabled(true); go.setText("Continue");
                if (r instanceof TdApi.Error) toast(Td.errText((TdApi.Error) r));
            });
        });
    }

    void renderConnecting() {
        header(); space(60);
        ProgressBar pb = new ProgressBar(this);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setGravity(Gravity.CENTER);
        wrap.addView(pb);
        add(wrap); space(18);
        TextView t = tv(statusMsg == null || statusMsg.isEmpty() ? "Connecting…" : statusMsg, 15, MUTED, false);
        t.setGravity(Gravity.CENTER);
        add(t);
    }

    void renderProblem() {
        header(); space(26);
        add(tv("One step needed", 26, TEXT, true)); space(12);
        LinearLayout c = card();
        c.addView(tv(problemMsg, 14, TEXT, false));
        add(c); fullWidth(c, 0);
        Button retry = primaryButton("Try again");
        add(retry); fullWidth(retry, 18);
        retry.setOnClickListener(v -> switchAccount(store.activeSlot()));
        int other = Store.other(store.activeSlot());
        if (store.hasCreds(other)) {
            Button sw = ghostButton("Switch to Account " + other);
            add(sw); fullWidth(sw, 12);
            sw.setOnClickListener(v -> switchAccount(other));
        }
    }

    // ---------- home ----------
    void renderHome() {
        header(); space(18);
        if (safeMode) {
            LinearLayout safe = card();
            safe.addView(tv("Opened safely", 16, TEXT, true));
            TextView msg = tv(safeModeMsg, 13, MUTED, false);
            msg.setPadding(0, dp(6), 0, 0);
            safe.addView(msg);
            Button tryBtn = primaryButton("Try connecting again");
            safe.addView(tryBtn); fullWidth(tryBtn, 12);
            tryBtn.setOnClickListener(v -> tryConnectFromSafeMode());
            Button resetBtn = ghostButton("Reset connection");
            safe.addView(resetBtn); fullWidth(resetBtn, 10);
            resetBtn.setOnClickListener(v -> confirmResetConnection());
            add(safe); fullWidth(safe, 0);
            space(12);
        }
        int[] counts = currentCounts();
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setBackground(cardBg(0xFF101826, 0xFF1E3A52, 24));
        hero.setPadding(dp(18), dp(18), dp(18), dp(18));
        LinearLayout hr = row();
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.addView(tv(Meta.homeStatus(
                uploadPercent >= 0 || (uploader != null && uploader.running),
                scanning || backupScanning, store.autoBackup(),
                store.dailyLimitReached(), store.lastAutoScan(),
                store.lastScanNewFiles(), store.lastScanError()), 12, MUTED, false));
        if (autoScanPending && uploadPercent < 0 && !backupScanning) {
            String wait = Meta.autoScanWaitText(
                    android.os.SystemClock.uptimeMillis() < autoScanDeadlineAt
                            ? Meta.AUTO_WAIT_DELAY : autoScanWaitReason);
            if (!wait.isEmpty())
                left.addView(tv(wait, 12, SKY, false));
        }
        left.addView(tv(String.format(Locale.US, "%,d", counts[0]), 30, TEXT, true));
        String when = store.countsWhen() > 0
                ? "files · checked " + new SimpleDateFormat("d MMM, h:mm a", Locale.US)
                        .format(new Date(store.countsWhen()))
                : "files in your vault";
        left.addView(tv(when, 12, 0xFFC7D2E0, false));
        hr.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView ring = tv(uploadPercent >= 0 ? uploadPercent + "%" : (counts[0] > 0 ? "✓" : "0"),
                20, SKY, true);
        ring.setGravity(Gravity.CENTER);
        GradientDrawable ringBg = new GradientDrawable();
        ringBg.setShape(GradientDrawable.OVAL);
        ringBg.setColor(0xFF0D121A);
        ringBg.setStroke(dp(5), BLUE);
        ring.setBackground(ringBg);
        ring.setLayoutParams(new LinearLayout.LayoutParams(dp(82), dp(82)));
        hr.addView(ring);
        hero.addView(hr);
        if (!uploadText.isEmpty()) {
            TextView ut = tv(uploadText, 12, SKY, false);
            ut.setPadding(0, dp(12), 0, 0);
            ut.setMaxLines(2);
            ut.setEllipsize(android.text.TextUtils.TruncateAt.END);
            hero.addView(ut);
        }
        if (uploader != null && uploader.running) {
            Button cancel = ghostButton("Cancel upload");
            hero.addView(cancel); fullWidth(cancel, 12);
            cancel.setOnClickListener(v -> uploader.cancel());
        }
        add(hero); fullWidth(hero, 0);

        space(12);
        LinearLayout grid1 = row();
        grid1.addView(statCard("◧", 0xFF173A52, SKY, "Photos", counts[1] + " items", "gallery"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        View gap = new View(this); gap.setLayoutParams(new LinearLayout.LayoutParams(dp(11), 1));
        grid1.addView(gap);
        grid1.addView(statCard("▶", 0xFF2A2147, 0xFFB7A6FF, "Videos", counts[2] + " items", "gallery"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        add(grid1);
        space(11);
        LinearLayout grid2 = row();
        grid2.addView(statCard("▣", 0xFF12352B, 0xFF55E0B0, "Folders",
                allFolderNames().size() + " folders", "folders"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        View gap2 = new View(this); gap2.setLayoutParams(new LinearLayout.LayoutParams(dp(11), 1));
        grid2.addView(gap2);
        int pending = uploader == null ? 0 : uploader.pending();
        int failedN = store.failedCount();
        String uploadSub = failedN > 0
                ? failedN + (failedN == 1 ? " file needs" : " files need") + " attention"
                : store.dailyLimitReached()
                ? "Daily limit reached — resumes tomorrow"
                : pending > 0 ? pending + " queued · Today: " + store.todayCount()
                        + (store.dailyLimitOn() ? " / " + store.dailyLimit() : "")
                : store.dailyLimitOn()
                        ? "Today: " + store.todayCount() + " / " + store.dailyLimit()
                        : "Today: " + store.todayCount() + " uploaded";
        grid2.addView(statCard("↥", 0xFF3A2B12, 0xFFFFC65C, "Uploads", uploadSub,
                failedN > 0 ? "needsattention" : "home"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        add(grid2);

        Button auto = primaryButton(store.autoBackup() ? "Auto backup is on" : "Turn on auto backup");
        add(auto); fullWidth(auto, 14);
        auto.setOnClickListener(v -> {
            if (!store.autoBackup()) setAutoBackup(true);
            else { screen = "settings"; render(); }
        });
        Button addFiles = ghostButton("+ Add files to “" + store.selectedFolder() + "”");
        add(addFiles); fullWidth(addFiles, 11);
        addFiles.setOnClickListener(v -> pickFiles());
        Button refresh = ghostButton(scanning ? "Checking vault…" : "Refresh vault");
        add(refresh); fullWidth(refresh, 11);
        refresh.setEnabled(!scanning);
        refresh.setOnClickListener(v -> refreshItems(true));
    }

    LinearLayout statCard(String glyph, int chipBg, int chipFg, String title, String sub, String goTo) {
        LinearLayout c = card();
        TextView chip = tv(glyph, 16, chipFg, true);
        chip.setGravity(Gravity.CENTER);
        chip.setBackground(cardBg(chipBg, 0, 11));
        chip.setLayoutParams(new LinearLayout.LayoutParams(dp(34), dp(34)));
        c.addView(chip);
        TextView t = tv(title, 15, TEXT, true);
        t.setPadding(0, dp(10), 0, 0);
        c.addView(t);
        TextView s = tv(sub, 12, MUTED, false);
        s.setSingleLine(true);
        s.setEllipsize(android.text.TextUtils.TruncateAt.END);
        c.addView(s);
        c.setOnClickListener(v -> { screen = goTo; render(); });
        return c;
    }

    int[] currentCounts() {
        if (!items.isEmpty() || store.countsWhen() == 0) {
            int photos = 0, videos = 0;
            for (Td.Item it : items) {
                if ("photo".equals(it.kind)) photos++;
                else if ("video".equals(it.kind)) videos++;
            }
            if (!items.isEmpty()) return new int[]{items.size(), photos, videos};
        }
        return store.counts();
    }

    void refreshItems() { refreshItems(true); }

    /** Channel refresh. Automatic ones (app open, batch finished) are
     *  throttled; the manual Refresh vault button always runs. Local
     *  counts are already correct, this only reconciles with Telegram. */
    void refreshItems(boolean manual) { refreshItems(manual, 0); }

    void refreshItems(boolean manual, int attempt) {
        if (td == null || td.chatId == 0 || scanning) return;
        long now = System.currentTimeMillis();
        if (!manual && now - lastAutoRefreshAt < 60_000) return;
        lastAutoRefreshAt = now;
        scanning = true;
        scheduleLiveRender();
        final int knownBefore = items.size();
        td.scanHistory(1000, (list, error) -> {
            scanning = false;
            if (error != null) { toast(error); scheduleLiveRender(); return; }
            // Union, never replace: a partial history load (1 file
            // returned for a 146-file vault) must not shrink the list
            // or the saved counts. Retry once so fresh data still lands.
            boolean partial = Meta.partialScan(knownBefore, list.size());
            items = unionItems(items, list);
            if (partial && attempt == 0)
                liveHandler.postDelayed(() -> refreshItems(true, 1), 4000);
            // Merge the hidden channel index (exact folders/hash/media
            // keys clean captions no longer carry), then fetch a newer
            // index from the channel if there is one. This is what makes
            // second-account takeover see everything exactly.
            // Thread rule (v1.0.9 crash fix): the live items list is
            // only ever touched on the main thread. Background threads
            // read files and merge plain records; results are applied
            // back on the main thread, matched by identity — a settled
            // upload landing mid-merge can no longer crash the app.
            Runnable afterMerge = () -> {
                applyItems();
                maybeFetchChannelIndex();
                // First index ever: publish one covering legacy files.
                if (td != null && td.indexMessageId == 0 && !items.isEmpty())
                    ChannelIndexSync.maybeSync(this, td, store, null);
            };
            new Thread(() -> {
                List<VaultIndex.Record> cached;
                try {
                    cached = readLocalIndex();
                } catch (Exception e) {
                    cached = new ArrayList<>();
                }
                final List<VaultIndex.Record> records = cached;
                runOnUiThread(() -> {
                    if (!records.isEmpty())
                        mergeIndexRecordsAsync(records, afterMerge);
                    else afterMerge.run();
                });
            }).start();
        });
    }

    /** Union of the known vault list and a fresh channel scan, matched
     *  by message id then name+size. Scanned fields win, but exact
     *  folder/hash/media key already known are never lost, and a
     *  partial scan can never shrink the vault. */
    static List<Td.Item> unionItems(List<Td.Item> existing, List<Td.Item> scanned) {
        List<Td.Item> out = new ArrayList<>();
        java.util.Map<Long, Td.Item> byMsg = new java.util.HashMap<>();
        java.util.Map<String, Td.Item> byKey = new java.util.HashMap<>();
        if (existing != null) for (Td.Item it : existing) {
            out.add(it);
            if (it.messageId != 0) byMsg.put(it.messageId, it);
            byKey.put(Meta.dedupeKey(it.name, it.size), it);
        }
        if (scanned != null) for (Td.Item s : scanned) {
            Td.Item match = s.messageId != 0 ? byMsg.get(s.messageId) : null;
            if (match == null) match = byKey.get(Meta.dedupeKey(s.name, s.size));
            if (match == null) {
                out.add(s);
                if (s.messageId != 0) byMsg.put(s.messageId, s);
                byKey.put(Meta.dedupeKey(s.name, s.size), s);
                continue;
            }
            // Fresh scan wins, richer known fields survive.
            if (match.folder != null && match.folder.contains("/")
                    && (s.folder == null || !s.folder.contains("/")))
                s.folder = match.folder;
            if ((s.hash == null || s.hash.isEmpty()) && match.hash != null)
                s.hash = match.hash;
            if ((s.mediaKey == null || s.mediaKey.isEmpty())
                    && match.mediaKey != null) s.mediaKey = match.mediaKey;
            if (s.sourceId == 0) s.sourceId = match.sourceId;
            if (s.thumbFileId == 0) s.thumbFileId = match.thumbFileId;
            if (s.previewFileId == 0) {
                s.previewFileId = match.previewFileId;
                s.previewWidth = match.previewWidth;
                s.previewHeight = match.previewHeight;
            }
            out.set(out.indexOf(match), s);
            if (s.messageId != 0) byMsg.put(s.messageId, s);
            byKey.put(Meta.dedupeKey(s.name, s.size), s);
        }
        java.util.Collections.sort(out,
                (a, b) -> Integer.compare(b.date, a.date));
        return out;
    }

    void applyItems() {
        int[] c = currentCounts();
        int[] saved = store.counts();
        // Counts never shrink from a partial reconciliation.
        if (c[0] >= saved[0] || saved[0] == 0)
            store.saveCounts(c[0], c[1], c[2], System.currentTimeMillis());
        Set<String> idx = store.indexKeys();
        Set<String> done = store.mediaDone();
        boolean doneChanged = false;
        for (Td.Item it : items) {
            idx.add(Meta.dedupeKey(it.name, it.size));
            if (it.mediaKey != null && !it.mediaKey.isEmpty()
                    && done.add(it.mediaKey)) doneChanged = true;
        }
        store.saveIndexKeys(idx);
        if (doneChanged) store.saveMediaDone(done);
        IndexStore.upsertAll(this, items);
        renderPreservingScroll();
    }

    // ---------- live counts (v1.0.6) ----------
    /** Load the persisted local index into items so Home/Gallery/Folders
     *  show correct counts immediately on app start, before any channel
     *  refresh returns. Merges by message id, then name+size. */
    void loadLocalIndexItems() {
        List<IndexStore.Entry> entries = IndexStore.load(this);
        if (entries.isEmpty()) return;
        java.util.Map<Long, Td.Item> byMsg = new java.util.HashMap<>();
        java.util.Set<String> keys = new java.util.HashSet<>();
        for (Td.Item it : items) {
            if (it.messageId != 0) byMsg.put(it.messageId, it);
            keys.add(Meta.dedupeKey(it.name, it.size));
        }
        for (IndexStore.Entry e : entries) {
            if (e.messageId != 0 && byMsg.containsKey(e.messageId)) continue;
            if (keys.contains(Meta.dedupeKey(e.name, e.size))) continue;
            Td.Item it = new Td.Item();
            it.messageId = e.messageId;
            it.name = e.name;
            it.folder = e.folder == null || e.folder.isEmpty() ? "All files" : e.folder;
            it.size = e.size;
            it.date = (int) e.uploadDate;
            it.kind = e.kind == null || e.kind.isEmpty()
                    ? Meta.kindForName(e.name) : e.kind;
            it.mime = e.mime == null ? "" : e.mime;
            it.fileId = e.fileId;
            it.hash = e.hash == null ? "" : e.hash;
            it.sourceId = e.sourceId;
            it.mediaKey = e.mediaKey == null ? "" : e.mediaKey;
            items.add(it);
            if (it.messageId != 0) byMsg.put(it.messageId, it);
            keys.add(Meta.dedupeKey(it.name, it.size));
        }
        java.util.Collections.sort(items,
                (a, b) -> Integer.compare(b.date, a.date));
        int[] c = currentCounts();
        if (c[0] > 0) store.saveCounts(c[0], c[1], c[2],
                store.countsWhen() > 0 ? store.countsWhen()
                        : System.currentTimeMillis());
    }

    /** One upload settled: fold it into the local list/counts at once so
     *  every visible number moves without Refresh or Telegram calls. */
    void handleJobSettled(boolean success, Uploader.Job job, long size,
                          long messageId, int fileId) {
        if (success && job != null) {
            Td.Item found = null;
            for (Td.Item it : items) {
                if ((messageId != 0 && it.messageId == messageId)
                        || Meta.dedupeKey(it.name, it.size)
                                .equals(Meta.dedupeKey(job.name, size))) {
                    found = it; break;
                }
            }
            if (found == null) {
                found = new Td.Item();
                items.add(0, found);
            }
            found.messageId = messageId;
            found.name = job.name;
            found.folder = job.folder == null || job.folder.isEmpty()
                    ? "All files" : job.folder;
            found.size = size;
            found.date = (int) (System.currentTimeMillis() / 1000);
            found.kind = Meta.kindForName(job.name);
            if (fileId != 0) found.fileId = fileId;
            found.hash = job.hash == null ? found.hash : job.hash;
            found.sourceId = job.sourceId;
            found.mediaKey = job.mediaKey == null ? "" : job.mediaKey;
            int[] c = currentCounts();
            store.saveCounts(c[0], c[1], c[2], System.currentTimeMillis());
        }
        scheduleLiveRender();
    }

    boolean isCountScreen() {
        return screen.equals("home") || screen.equals("gallery")
                || screen.equals("folders") || screen.equals("foldergrid")
                || screen.equals("choosefolders")
                || screen.equals("needsattention") || screen.equals("settings");
    }

    /** Coalesced (max ~3/sec) re-render of count screens only. Preview and
     *  fullscreen are never interrupted; their numbers are already updated
     *  in items for when the user comes back. */
    void scheduleLiveRender() {
        if (!isCountScreen() || liveRenderPending) return;
        liveRenderPending = true;
        liveHandler.postDelayed(() -> {
            liveRenderPending = false;
            if (isCountScreen()) renderPreservingScroll();
        }, 350);
    }

    void renderPreservingScroll() {
        final int y = scrollView == null ? 0 : scrollView.getScrollY();
        render();
        if (scrollView != null && y > 0)
            scrollView.post(() -> scrollView.scrollTo(0, y));
    }

    List<VaultIndex.Record> readLocalIndex() {
        File f = ChannelIndexSync.localIndexFile(this);
        if (!f.exists()) return new ArrayList<>();
        try {
            byte[] bytes = java.nio.file.Files.readAllBytes(f.toPath());
            return VaultIndex.parseJson(new String(bytes, "UTF-8"));
        } catch (Exception e) { return new ArrayList<>(); }
    }

    /** Plain-record snapshot of the vault list. Main thread only: this
     *  is the one place background merging reads item state from, and
     *  it reads a copy, never the live list. */
    static List<VaultIndex.Record> recordsFromItems(List<Td.Item> snapshot) {
        List<VaultIndex.Record> scanned = new ArrayList<>();
        if (snapshot == null) return scanned;
        for (Td.Item it : snapshot) {
            VaultIndex.Record r = new VaultIndex.Record();
            r.name = it.name; r.folder = it.folder; r.size = it.size;
            r.hash = it.hash; r.sourceId = it.sourceId;
            r.mediaKey = it.mediaKey == null ? "" : it.mediaKey;
            r.uploadDate = it.date; r.messageId = it.messageId;
            r.fileId = it.fileId; r.kind = it.kind; r.mime = it.mime;
            scanned.add(r);
        }
        return scanned;
    }

    /** Apply merged records to the current list, matched by message id
     *  then name+size — never by position. If an upload settled while
     *  the merge ran, its new item simply has no record yet and is
     *  left untouched; nothing shifts onto the wrong file. Main
     *  thread only. */
    static void applyMergedRecords(List<Td.Item> current,
                                   List<VaultIndex.Record> merged) {
        if (current == null || merged == null) return;
        Map<Long, VaultIndex.Record> byMsg = new HashMap<>();
        Map<String, VaultIndex.Record> byKey = new HashMap<>();
        for (VaultIndex.Record r : merged) {
            if (r.messageId != 0) byMsg.put(r.messageId, r);
            byKey.put(Meta.dedupeKey(r.name, r.size), r);
        }
        for (Td.Item it : current) {
            VaultIndex.Record r = it.messageId != 0 ? byMsg.get(it.messageId) : null;
            if (r == null) r = byKey.get(Meta.dedupeKey(it.name, it.size));
            if (r == null) continue;
            if (r.folder != null && !r.folder.isEmpty()) it.folder = r.folder;
            if (r.hash != null) it.hash = r.hash;
            it.sourceId = r.sourceId;
            if (r.mediaKey != null) it.mediaKey = r.mediaKey;
            if (it.name == null || it.name.isEmpty()) it.name = r.name;
        }
    }

    /** Merge index records off the main thread without ever touching
     *  the live list there: snapshot on the main thread, merge plain
     *  records in the background, apply back on the main thread.
     *  A background failure is reported honestly, never a crash. */
    void mergeIndexRecordsAsync(List<VaultIndex.Record> records, Runnable after) {
        final List<VaultIndex.Record> scanned =
                recordsFromItems(new ArrayList<>(items));
        new Thread(() -> {
            List<VaultIndex.Record> merged = null;
            String error = null;
            try {
                merged = VaultIndex.merge(scanned, records);
            } catch (Exception e) {
                error = e.getClass().getSimpleName()
                        + (e.getMessage() == null ? "" : ": " + e.getMessage());
            }
            final List<VaultIndex.Record> result = merged;
            final String mergeError = error;
            runOnUiThread(() -> {
                if (result != null) applyMergedRecords(items, result);
                else if (mergeError != null)
                    toast("Vault check could not finish: " + mergeError);
                if (after != null) after.run();
            });
        }).start();
    }

    void maybeFetchChannelIndex() {
        if (td == null || td.indexMessageId == 0 || td.indexFileId == 0) return;
        if (td.indexMessageId == store.mergedIndexMessageId()
                && ChannelIndexSync.localIndexFile(this).exists()) return;
        pendingIndexFileId = td.indexFileId;
        pendingIndexMessageId = td.indexMessageId;
        if (td.indexLocalPath != null && !td.indexLocalPath.isEmpty()
                && new File(td.indexLocalPath).exists()) {
            onIndexDownloaded(new File(td.indexLocalPath));
            return;
        }
        td.send(new TdApi.DownloadFile(td.indexFileId, 8, 0, 0, false), r -> {
            if (r instanceof TdApi.File) onFileUpdate((TdApi.File) r);
            else { pendingIndexFileId = 0; pendingIndexMessageId = 0; }
        });
    }

    void onIndexDownloaded(File downloaded) {
        final long messageId = pendingIndexMessageId;
        pendingIndexFileId = 0; pendingIndexMessageId = 0;
        new Thread(() -> {
            try {
                byte[] bytes = java.nio.file.Files.readAllBytes(downloaded.toPath());
                List<VaultIndex.Record> records =
                        VaultIndex.parseJson(new String(bytes, "UTF-8"));
                if (records.isEmpty()) return;
                // Keep our own copy so the next refresh merges instantly.
                File local = ChannelIndexSync.localIndexFile(this);
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(local)) {
                    out.write(bytes);
                }
                // Merge on the snapshot/main-thread path (v1.0.9):
                // background threads never touch the live list.
                runOnUiThread(() -> {
                    store.setMergedIndexMessageId(messageId);
                    store.setIndexMessageId(messageId);
                    mergeIndexRecordsAsync(records, this::applyItems);
                });
            } catch (Exception ignored) {}
        }).start();
    }

    // ---------- gallery ----------
    /** Every folder the user can see: manual folders, exact phone folders
     *  from the last scan, and folders present on vault items. */
    List<String> allFolderNames() {
        java.util.LinkedHashSet<String> set = new java.util.LinkedHashSet<>();
        set.addAll(store.folders());
        set.addAll(store.knownPhoneFolders());
        for (Td.Item it : items) if (it.folder != null && !it.folder.isEmpty()) set.add(it.folder);
        List<String> out = new ArrayList<>(set);
        java.util.Collections.sort(out, String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    void renderGallery() {
        header(); space(16);
        add(tv("Gallery", 24, TEXT, true)); space(6);
        add(tv(items.size() + " files · tap a file to preview it", 12, MUTED, false));
        space(12);
        // folder chips
        LinearLayout chips = row();
        List<String> chipNames = new ArrayList<>();
        chipNames.add("All");
        chipNames.add("Photos");
        chipNames.add("Videos");
        chipNames.addAll(allFolderNames());
        for (String name : chipNames) {
            boolean selected = name.equals("All") ? galleryFolder == null && galleryKind == null
                    : name.equals("Photos") ? "photo".equals(galleryKind)
                    : name.equals("Videos") ? "video".equals(galleryKind)
                    : name.equals(galleryFolder);
            TextView chip = tv(name, 12, selected ? Color.WHITE : MUTED, selected);
            chip.setPadding(dp(12), dp(7), dp(12), dp(7));
            chip.setBackground(selected ? blueGradient(99) : cardBg(CARD, BORDER, 99));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(8);
            chip.setLayoutParams(lp);
            chip.setOnClickListener(v -> {
                if (name.equals("All")) { galleryFolder = null; galleryKind = null; }
                else if (name.equals("Photos")) { galleryKind = "photo"; galleryFolder = null; }
                else if (name.equals("Videos")) { galleryKind = "video"; galleryFolder = null; }
                else { galleryFolder = name; galleryKind = null; }
                render();
            });
            chips.addView(chip);
        }
        ScrollView chipScroll = new ScrollView(this);
        // horizontal feel via nested scroll is limited; chips wrap in a horizontal scroller:
        android.widget.HorizontalScrollView hsv = new android.widget.HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.addView(chips);
        add(hsv);
        space(12);
        int shown = 0;
        for (Td.Item it : items) {
            if (galleryFolder != null && !galleryFolder.equals(it.folder)) continue;
            if (galleryKind != null && !galleryKind.equals(it.kind)) continue;
            shown++;
            add(itemRow(it));
            space(10);
        }
        if (shown == 0) {
            LinearLayout c = card();
            c.addView(tv(items.isEmpty()
                    ? "No files yet. Add files from Home, or turn on auto backup."
                    : "No files in this folder yet.", 14, MUTED, false));
            add(c); fullWidth(c, 0);
        }
        Button addFiles = primaryButton("+ Add files");
        add(addFiles); fullWidth(addFiles, 8);
        addFiles.setOnClickListener(v -> pickFiles());
    }

    LinearLayout itemRow(Td.Item it) {
        LinearLayout r = row();
        r.setBackground(cardBg(CARD, BORDER, 18));
        r.setPadding(dp(12), dp(12), dp(12), dp(12));
        ImageView thumb = new ImageView(this);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumb.setBackground(cardBg(0xFF173A52, 0, 12));
        thumb.setLayoutParams(new LinearLayout.LayoutParams(dp(54), dp(54)));
        r.addView(thumb);
        if (it.thumbFileId != 0 && it.thumbFileId != it.fileId) requestThumb(it.thumbFileId, thumb);
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(12), 0, 0, 0);
        TextView name = tv(it.name, 14, TEXT, true);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        texts.addView(name);
        String date = new SimpleDateFormat("d MMM yyyy", Locale.US).format(new Date(it.date * 1000L));
        texts.addView(tv(Meta.humanSize(it.size) + " · " + date + " · " + it.folder, 12, MUTED, false));
        texts.addView(tv(it.kind.equals("photo") ? "Photo" : it.kind.equals("video") ? "Video" : "File",
                11, SKY, false));
        r.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.setOnClickListener(v -> openPreview(it));
        fullWidth(r, 0);
        return r;
    }

    void requestThumb(int fileId, ImageView view) {
        requestPreviewImage(fileId, view, 320);
    }

    /**
     * Load a preview/thumbnail image through the capped preview cache.
     * Only preview file ids are ever passed here — never the original file.
     */
    void requestPreviewImage(int fileId, ImageView view, int maxDim) {
        if (fileId == 0) return;
        // Known cache path first: avoids listing the whole preview-cache
        // directory for every grid cell in a large folder.
        String known = thumbPaths.get(fileId);
        if (known != null && new File(known).exists()) {
            Bitmap bmp = decodeSampled(known, maxDim);
            if (bmp != null) { view.setImageBitmap(bmp); return; }
        }
        File cached = PreviewCache.find(PreviewCache.dir(this), fileId);
        if (cached != null) {
            thumbPaths.put(fileId, cached.getAbsolutePath());
            Bitmap bmp = decodeSampled(cached.getAbsolutePath(), maxDim);
            if (bmp != null) { view.setImageBitmap(bmp); return; }
        }
        List<ImageView> list = thumbViews.get(fileId);
        if (list == null) { list = new ArrayList<>(); thumbViews.put(fileId, list); }
        if (!list.contains(view)) list.add(view);
        if (td == null || previewRequested.contains(fileId)) return;
        previewRequested.add(fileId);
        td.send(new TdApi.DownloadFile(fileId, 8, 0, 0, false), r -> {
            if (r instanceof TdApi.File) onFileUpdate((TdApi.File) r);
            else previewRequested.remove(fileId);
        });
    }

    static Bitmap decodeSampled(String path, int maxDim) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, bounds);
            int sample = 1;
            while (bounds.outWidth / (sample * 2) >= maxDim
                    || bounds.outHeight / (sample * 2) >= maxDim) sample *= 2;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            return BitmapFactory.decodeFile(path, opts);
        } catch (Exception e) {
            return null;
        }
    }

    void onFileUpdate(TdApi.File f) {
        if (f.local != null && f.local.isDownloadingCompleted
                && f.local.path != null && !f.local.path.isEmpty()) {
            if (pendingIndexFileId != 0 && f.id == pendingIndexFileId) {
                onIndexDownloaded(new File(f.local.path));
                return;
            }
            Td.Item it = downloading.remove(f.id);
            if (it != null) {
                // Original file download (explicit Download button only).
                downloadPercent = -1;
                if (screen.equals("preview")) render();
                saveAndOpen(it, new File(f.local.path));
                return;
            }
            if (thumbViews.containsKey(f.id) || previewRequested.contains(f.id)) {
                // Preview/thumbnail: copy into the capped preview cache, then
                // drop TDLib's own local copy so previews cannot grow the app.
                previewRequested.remove(f.id);
                final int fileId = f.id;
                final String srcPath = f.local.path;
                new Thread(() -> {
                    File cached = PreviewCache.put(
                            PreviewCache.dir(this), fileId, new File(srcPath));
                    if (td != null) td.send(new TdApi.DeleteFile(fileId), r -> {});
                    if (cached == null) return;
                    Bitmap bmp = decodeSampled(cached.getAbsolutePath(), 1600);
                    runOnUiThread(() -> {
                        thumbPaths.put(fileId, cached.getAbsolutePath());
                        List<ImageView> views = thumbViews.get(fileId);
                        if (bmp != null && views != null) {
                            for (ImageView v : views) v.setImageBitmap(bmp);
                        }
                    });
                }).start();
                return;
            }
            thumbPaths.put(f.id, f.local.path);
        } else if (downloading.containsKey(f.id) && f.local != null) {
            Td.Item it = downloading.get(f.id);
            long size = it.size > 0 ? it.size : f.expectedSize;
            if (size > 0) {
                int pct = (int) (f.local.downloadedSize * 100 / size);
                if (pct != downloadPercent) {
                    downloadPercent = pct;
                    uploadText = "Downloading " + it.name + " — " + pct + "%";
                    if (screen.equals("preview")) render();
                }
            }
        }
    }

    void downloadItem(Td.Item it) {
        if (it.localPath != null && !it.localPath.isEmpty() && new File(it.localPath).exists()) {
            saveAndOpen(it, new File(it.localPath));
            return;
        }
        toast("Downloading " + it.name + " …");
        downloadPercent = 0;
        downloading.put(it.fileId, it);
        if (screen.equals("preview")) render();
        td.send(new TdApi.DownloadFile(it.fileId, 32, 0, 0, false), r -> {
            if (r instanceof TdApi.File) onFileUpdate((TdApi.File) r);
            else if (r instanceof TdApi.Error) {
                downloading.remove(it.fileId);
                downloadPercent = -1;
                if (screen.equals("preview")) render();
                toast(Td.errText((TdApi.Error) r));
            }
        });
    }

    void saveAndOpen(Td.Item it, File src) {
        new Thread(() -> {
            try {
                File dir = new File(getCacheDir(), "downloads");
                dir.mkdirs();
                File dest = new File(dir, new File(it.name).getName());
                copyFile(src, dest);
                String restoredTo = restoreToPhoneFolder(it, dest);
                runOnUiThread(() -> {
                    toast(restoredTo != null
                            ? "Saved to " + restoredTo
                            : "Saved in the app cache. Could not restore to the phone folder.");
                    openFile(dest, it.mime);
                });
            } catch (Exception e) {
                runOnUiThread(() -> toast("Could not save the file: " + e.getMessage()));
            }
        }).start();
    }

    /** Restore into the exact phone folder the file came from (photos/videos
     *  via MediaStore, other files under Downloads/<same path>). Never
     *  overwrites: a taken name becomes "name (1).ext". Returns the path
     *  shown to the user, or null if the restore failed. */
    String restoreToPhoneFolder(Td.Item it, File src) {
        String folder = Meta.restoreRelativePath(it.folder, it.kind);
        String baseName = new File(it.name).getName();
        String mime = it.mime == null || it.mime.isEmpty() ? "application/octet-stream" : it.mime;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                Uri collection = it.kind.equals("photo")
                        ? MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                        : it.kind.equals("video")
                        ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                        : MediaStore.Downloads.EXTERNAL_CONTENT_URI;
                for (int n = 0; n < 100; n++) {
                    String name = Meta.uniqueName(baseName, n);
                    if (mediaStoreNameTaken(collection, folder, name)) continue;
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                    v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                    v.put(MediaStore.MediaColumns.RELATIVE_PATH, folder);
                    v.put(MediaStore.MediaColumns.IS_PENDING, 1);
                    Uri uri = getContentResolver().insert(collection, v);
                    if (uri == null) continue;
                    try (OutputStream out = getContentResolver().openOutputStream(uri);
                         InputStream in = new FileInputStream(src)) {
                        if (out == null) throw new java.io.IOException("no output stream");
                        byte[] buf = new byte[128 * 1024]; int r;
                        while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
                    }
                    ContentValues done = new ContentValues();
                    done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    getContentResolver().update(uri, done, null, null);
                    return folder + "/" + name;
                }
                return null;
            }
            File dir = new File(Environment.getExternalStorageDirectory(), folder);
            dir.mkdirs();
            for (int n = 0; n < 100; n++) {
                File dest = new File(dir, Meta.uniqueName(baseName, n));
                if (dest.exists()) continue;
                copyFile(src, dest);
                return folder + "/" + dest.getName();
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    boolean mediaStoreNameTaken(Uri collection, String folder, String name) {
        try (Cursor c = getContentResolver().query(collection,
                new String[]{MediaStore.MediaColumns._ID},
                MediaStore.MediaColumns.RELATIVE_PATH + "=? AND "
                        + MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                new String[]{folder.endsWith("/") ? folder : folder + "/", name}, null)) {
            if (c != null && c.moveToFirst()) return true;
        } catch (Exception ignored) {}
        try (Cursor c = getContentResolver().query(collection,
                new String[]{MediaStore.MediaColumns._ID},
                MediaStore.MediaColumns.RELATIVE_PATH + "=? AND "
                        + MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                new String[]{folder, name}, null)) {
            return c != null && c.moveToFirst();
        } catch (Exception e) {
            return false;
        }
    }

    void openFile(File f, String mime) {
        try {
            Uri uri = Uri.parse("content://com.krishna073.televault.files/" + Uri.encode(f.getName()));
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, mime == null || mime.isEmpty() ? "*/*" : mime);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(i);
        } catch (Exception e) {
            toast("Saved. No app found to open it.");
        }
    }

    static void copyFile(File src, File dest) throws Exception {
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(dest)) {
            byte[] buf = new byte[128 * 1024]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }


    // ---------- preview (viewing never downloads the original) ----------
    void openPreview(Td.Item it) {
        previewItem = it;
        screen = "preview";
        render();
    }

    @Override public void onBackPressed() {
        if (screen.equals("fullscreen")) { screen = "preview"; render(); }
        else if (screen.equals("preview")) { screen = "gallery"; render(); }
        else if (screen.equals("foldergrid") || screen.equals("choosefolders")) {
            screen = "folders"; render();
        }
        else if (screen.equals("needsattention")) { screen = "home"; render(); }
        else super.onBackPressed();
    }

    File downloadedCopy(Td.Item it) {
        File cache = new File(new File(getCacheDir(), "downloads"), new File(it.name).getName());
        if (cache.exists() && (it.size <= 0 || cache.length() == it.size)) return cache;
        File pub = new File(new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS), "TeleVault"), new File(it.name).getName());
        if (pub.exists() && (it.size <= 0 || pub.length() == it.size)) return pub;
        return null;
    }

    static String durationText(int seconds) {
        if (seconds <= 0) return "";
        int m = seconds / 60, sec = seconds % 60;
        return String.format(Locale.US, "%d:%02d", m, sec);
    }

    LinearLayout detailRow(String label, String value, boolean divider) {
        LinearLayout r = row();
        r.setPadding(0, dp(7), 0, dp(7));
        if (divider) {
            // thin top divider via background on a wrapper is overkill; spacing separates rows
        }
        r.addView(tv(label, 13, MUTED, false),
                new LinearLayout.LayoutParams(dp(92), ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView v = tv(value, 13, TEXT, true);
        v.setGravity(Gravity.END);
        r.addView(v, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return r;
    }

    void renderPreview() {
        Td.Item it = previewItem;
        if (it == null) { screen = "gallery"; renderGallery(); return; }
        String title = it.kind.equals("photo") ? "Photo"
                : it.kind.equals("video") ? "Video" : "File";
        LinearLayout top = row();
        TextView back = tv("‹", 28, TEXT, false);
        back.setPadding(dp(4), 0, dp(16), 0);
        back.setOnClickListener(v -> { screen = "gallery"; render(); });
        top.addView(back);
        TextView ttl = tv(title, 16, TEXT, true);
        ttl.setGravity(Gravity.CENTER);
        top.addView(ttl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(tv("Safe ✓", 12, 0xFF2ED3A6, true));
        add(top);
        space(14);

        FrameLayout frame = new FrameLayout(this);
        GradientDrawable frameBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF173A52, 0xFF176BFF, 0xFF123B2A});
        frameBg.setCornerRadius(dp(24));
        frame.setBackground(frameBg);
        frame.setClipToOutline(true);
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        frame.addView(img, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // Medium preview may load for viewing — never the original file.
        int previewId = it.previewFileId != 0 ? it.previewFileId : it.thumbFileId;
        if (previewId != 0 && previewId != it.fileId) {
            requestPreviewImage(previewId, img, 1600);
        } else {
            TextView glyph = tv(it.kind.equals("video") ? "▶"
                    : it.kind.equals("photo") ? "◧" : "▣", 44, Color.WHITE, true);
            glyph.setGravity(Gravity.CENTER);
            frame.addView(glyph, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        if (it.kind.equals("video")) {
            TextView play = tv("▶", 24, 0xFF0B0D10, true);
            play.setGravity(Gravity.CENTER);
            GradientDrawable playBg = new GradientDrawable();
            playBg.setShape(GradientDrawable.OVAL);
            playBg.setColor(0xEBFFFFFF);
            play.setBackground(playBg);
            FrameLayout.LayoutParams playLp = new FrameLayout.LayoutParams(dp(68), dp(68));
            playLp.gravity = Gravity.CENTER;
            frame.addView(play, playLp);
            String badgeText = (it.duration > 0 ? durationText(it.duration) + " · " : "")
                    + Meta.humanSize(it.size);
            TextView badge = tv(badgeText, 11, Color.WHITE, true);
            badge.setPadding(dp(10), dp(5), dp(10), dp(5));
            badge.setBackground(cardBg(0xA6000000, 0, 99));
            FrameLayout.LayoutParams badgeLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            badgeLp.gravity = Gravity.BOTTOM | Gravity.END;
            badgeLp.setMargins(0, 0, dp(14), dp(14));
            frame.addView(badge, badgeLp);
        }
        if ((it.kind.equals("photo") || it.kind.equals("video"))
                && previewId != 0 && previewId != it.fileId) {
            TextView hint = tv("Tap for full screen · Pinch to zoom", 11, Color.WHITE, true);
            hint.setPadding(dp(11), dp(6), dp(11), dp(6));
            hint.setBackground(cardBg(0x99000000, 0, 99));
            FrameLayout.LayoutParams hintLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hintLp.gravity = Gravity.BOTTOM | Gravity.END;
            hintLp.setMargins(0, 0, dp(14), dp(it.kind.equals("video") ? 48 : 14));
            frame.addView(hint, hintLp);
            frame.setOnClickListener(v -> { screen = "fullscreen"; render(); });
        }
        add(frame);
        frame.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(430)));
        if (it.kind.equals("video")) {
            space(8);
            add(tv("Preview only — the full video is not downloaded.", 12, MUTED, false));
        }
        space(14);

        LinearLayout details = card();
        details.addView(detailRow("Name", it.name, false));
        details.addView(detailRow("Size", Meta.humanSize(it.size), true));
        details.addView(detailRow("Folder", it.folder, true));
        String backedUp = new SimpleDateFormat("d MMM yyyy, h:mm a", Locale.US)
                .format(new Date(it.date * 1000L));
        details.addView(detailRow("Backed up", backedUp, true));
        add(details); fullWidth(details, 0);

        boolean isDownloading = downloading.containsKey(it.fileId);
        File already = isDownloading ? null : downloadedCopy(it);
        Button dl;
        if (isDownloading) {
            dl = primaryButton(downloadPercent >= 0
                    ? "Downloading… " + downloadPercent + "%" : "Downloading…");
            dl.setEnabled(false);
        } else if (already != null) {
            dl = primaryButton("Open downloaded file");
            final File f = already;
            dl.setOnClickListener(v -> openFile(f, it.mime));
        } else {
            dl = primaryButton("↓ Download original");
            dl.setOnClickListener(v -> downloadItem(it));
        }
        add(dl); fullWidth(dl, 14);
        if (isDownloading) {
            Button cancel = ghostButton("Cancel download");
            add(cancel); fullWidth(cancel, 10);
            cancel.setOnClickListener(v -> {
                downloading.remove(it.fileId);
                downloadPercent = -1;
                if (td != null) td.send(new TdApi.CancelDownloadFile(it.fileId, false), r -> {});
                toast("Download cancelled.");
                render();
            });
        }
    }


    void renderFullscreen() {
        Td.Item it = previewItem;
        if (it == null) { screen = "gallery"; renderGallery(); return; }
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(Color.BLACK);
        ZoomImageView img = new ZoomImageView(this);
        frame.addView(img, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        int previewId = it.previewFileId != 0 ? it.previewFileId : it.thumbFileId;
        if (previewId != 0 && previewId != it.fileId) {
            requestPreviewImage(previewId, img, 2048);
        }
        TextView back = tv("‹", 32, Color.WHITE, false);
        back.setPadding(dp(18), dp(14), dp(22), dp(14));
        back.setBackground(cardBg(0x66000000, 0, 99));
        FrameLayout.LayoutParams backLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        backLp.gravity = Gravity.TOP | Gravity.START;
        backLp.setMargins(dp(14), dp(14), 0, 0);
        back.setOnClickListener(v -> { screen = "preview"; render(); });
        frame.addView(back, backLp);
        TextView name = tv(it.name, 12, Color.WHITE, true);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        name.setPadding(dp(12), dp(7), dp(12), dp(7));
        name.setBackground(cardBg(0x66000000, 0, 99));
        FrameLayout.LayoutParams nameLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nameLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        nameLp.setMargins(dp(24), 0, dp(24), dp(22));
        frame.addView(name, nameLp);
        add(frame);
        int h = getResources().getDisplayMetrics().heightPixels;
        frame.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, h));
    }

    // ---------- in-app auto-update (GitHub Releases) ----------
    void checkForUpdate(final boolean manual) {
        if (updateDialogShowing) return;
        final String current = appVersion();
        new Thread(() -> {
            UpdateCheck.Result result;
            try { result = UpdateCheck.checkDetailed(current); }
            catch (Throwable t) { result = new UpdateCheck.Result(null, false); }
            final UpdateCheck.Result checked = result;
            runOnUiThread(() -> {
                if (checked.newer != null) {
                    if (!manual) {
                        long laterUntil = getSharedPreferences("update", MODE_PRIVATE)
                                .getLong("later_" + checked.newer.version, 0);
                        if (System.currentTimeMillis() < laterUntil) return;
                    }
                    showUpdateDialog(checked.newer);
                } else if (manual) {
                    toast(checked.reached
                            ? "You are up to date (version " + current + ")."
                            : "Could not check for updates. Check your internet and try again.");
                }
            });
        }).start();
    }

    void showUpdateDialog(final UpdateCheck.Release release) {
        if (updateDialogShowing || isFinishing() || isDestroyed()) return;
        updateDialogShowing = true;
        new AlertDialog.Builder(this)
                .setTitle("New update available")
                .setMessage("TeleVault " + release.version + " is ready. "
                        + "You are on version " + appVersion() + ".")
                .setPositiveButton("Update now", (d, w) -> {
                    updateDialogShowing = false;
                    downloadUpdate(release);
                })
                .setNegativeButton("Later", (d, w) -> {
                    updateDialogShowing = false;
                    getSharedPreferences("update", MODE_PRIVATE).edit()
                            .putLong("later_" + release.version,
                                    System.currentTimeMillis() + 24L * 3600 * 1000)
                            .apply();
                })
                .setOnCancelListener(d -> updateDialogShowing = false)
                .show();
    }

    void downloadUpdate(final UpdateCheck.Release release) {
        final AlertDialog progress = new AlertDialog.Builder(this)
                .setTitle("Downloading update")
                .setMessage("TeleVault " + release.version + " — 0%")
                .setCancelable(false)
                .create();
        progress.show();
        new Thread(() -> {
            File dest = null;
            String error = null;
            HttpURLConnection conn = null;
            try {
                File dir = new File(getCacheDir(), "downloads");
                dir.mkdirs();
                dest = new File(dir, "televault.apk");
                conn = (HttpURLConnection) new URL(release.apkUrl).openConnection();
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(30000);
                conn.setRequestProperty("User-Agent", "TeleVault/" + appVersion());
                if (conn.getResponseCode() != 200)
                    throw new Exception("GitHub answered " + conn.getResponseCode());
                long total = conn.getContentLengthLong();
                long done = 0;
                int lastPct = -1;
                try (InputStream in = conn.getInputStream();
                     OutputStream out = new FileOutputStream(dest)) {
                    byte[] buf = new byte[128 * 1024]; int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        done += n;
                        if (total > 0) {
                            int pct = (int) (done * 100 / total);
                            if (pct != lastPct) {
                                lastPct = pct;
                                final int p = pct;
                                runOnUiThread(() -> progress.setMessage(
                                        "TeleVault " + release.version + " — " + p + "%"));
                            }
                        }
                    }
                }
            } catch (Exception e) {
                error = e.getMessage();
            } finally {
                if (conn != null) conn.disconnect();
            }
            final File apk = dest;
            final String err = error;
            runOnUiThread(() -> {
                progress.dismiss();
                if (err != null || apk == null || !apk.exists()) {
                    toast("Update download failed. Try again on a better connection.");
                    return;
                }
                if (!verifyUpdateApk(apk)) {
                    toast("The downloaded update did not verify, so it was not installed.");
                    return;
                }
                pendingUpdateApk = apk;
                if (Build.VERSION.SDK_INT >= 26
                        && !getPackageManager().canRequestPackageInstalls()) {
                    toast("Allow TeleVault to install updates, then come back.");
                    try {
                        Intent i = new Intent(android.provider.Settings
                                .ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + getPackageName()));
                        startActivity(i);
                    } catch (Exception e) {
                        pendingUpdateApk = null;
                        toast("Open Settings → Apps → TeleVault → Install unknown apps, "
                                + "allow it, then check for updates again.");
                    }
                    return;
                }
                pendingUpdateApk = null;
                launchInstaller(apk);
            });
        }).start();
    }

    /** Same package, newer versionCode, same signing certificate as installed. */
    boolean verifyUpdateApk(File apk) {
        try {
            int flags = Build.VERSION.SDK_INT >= 28
                    ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
            PackageInfo cand = getPackageManager().getPackageArchiveInfo(apk.getAbsolutePath(), flags);
            PackageInfo mine = getPackageManager().getPackageInfo(getPackageName(), flags);
            if (cand == null || !getPackageName().equals(cand.packageName)) return false;
            long candCode = Build.VERSION.SDK_INT >= 28
                    ? cand.getLongVersionCode() : cand.versionCode;
            if (candCode <= appVersionCode()) return false;
            Signature[] a = signaturesOf(cand), b = signaturesOf(mine);
            if (a == null || b == null || a.length == 0 || a.length != b.length) return false;
            for (int i = 0; i < a.length; i++) if (!a[i].equals(b[i])) return false;
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static Signature[] signaturesOf(PackageInfo pi) {
        if (Build.VERSION.SDK_INT >= 28 && pi.signingInfo != null)
            return pi.signingInfo.getApkContentsSigners();
        return pi.signatures;
    }

    void launchInstaller(File apk) {
        try {
            Uri uri = Uri.parse("content://com.krishna073.televault.files/"
                    + Uri.encode(apk.getName()));
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            toast("Could not open the installer. Download the update from GitHub instead.");
        }
    }

    // ---------- folders ----------
    /** Rounded-corner clip so cover/grid bitmaps match the card radius. */
    void roundClip(View v, final int radiusDp) {
        v.setClipToOutline(true);
        v.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(radiusDp));
            }
        });
    }

    /** Preview-cache entries by TDLib file id, listed once per screen.
     *  Folder covers come ONLY from here — opening Folders downloads
     *  nothing, and originals are never fetched for a cover. */
    Map<Integer, File> cachedPreviewFiles() {
        Map<Integer, File> map = new HashMap<>();
        File[] files = PreviewCache.dir(this).listFiles();
        if (files == null) return map;
        for (File f : files) {
            String name = f.getName();
            if (!f.isFile() || !name.startsWith("preview-")) continue;
            int dot = name.lastIndexOf('.');
            if (dot <= 8) continue;
            try {
                map.put(Integer.parseInt(name.substring(8, dot)), f);
            } catch (Exception ignored) {}
        }
        return map;
    }

    /** Newest backed-up file in the folder whose thumbnail is already in
     *  the preview cache, or null (placeholder cover, no download). */
    File folderCoverFile(String folder, Map<Integer, File> cached) {
        Td.Item best = null;
        for (Td.Item it : items) {
            if (!folder.equals(it.folder)) continue;
            if (it.thumbFileId == 0 || it.thumbFileId == it.fileId) continue;
            if (!cached.containsKey(it.thumbFileId)) continue;
            if (best == null || it.date > best.date
                    || (it.date == best.date && it.messageId > best.messageId)) best = it;
        }
        return best == null ? null : cached.get(best.thumbFileId);
    }

    /** ImageView that clips its bitmap to rounded corners while drawing,
     *  so covers/grid thumbnails match the card radius even when
     *  CENTER_CROP would crop baked-in rounded corners away. */
    static final class RoundedImageView extends ImageView {
        private final float radiusPx;
        RoundedImageView(android.content.Context ctx, float radiusPx) {
            super(ctx);
            this.radiusPx = radiusPx;
        }
        @Override protected void onDraw(android.graphics.Canvas canvas) {
            android.graphics.Path path = new android.graphics.Path();
            path.addRoundRect(new android.graphics.RectF(0, 0,
                    getWidth(), getHeight()), radiusPx, radiusPx,
                    android.graphics.Path.Direction.CW);
            canvas.save();
            canvas.clipPath(path);
            super.onDraw(canvas);
            canvas.restore();
        }
    }

    TextView coverBadge(String text) {
        int color = text.startsWith("\u2713") ? 0xFF2ED3A6
                : text.equals("OFF") ? MUTED : SKY;
        TextView badge = tv(text, 10, color, true);
        badge.setPadding(dp(8), dp(3), dp(8), dp(3));
        badge.setBackground(cardBg(0xB3000000, 0, 99));
        return badge;
    }

    /** One Google Photos Collections-style folder card. */
    LinearLayout folderCard(final String folder, int count, long bytes, File cover) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        FrameLayout coverBox = new FrameLayout(this);
        int[] palette = {0xFF173A52, 0xFF12352B, 0xFF2A1E3F, 0xFF3A2418, 0xFF1E2A4A};
        coverBox.setBackground(cardBg(
                palette[Math.abs(folder.hashCode()) % palette.length], BORDER, 18));
        roundClip(coverBox, 18);
        Bitmap bmp = cover == null ? null : decodeSampled(cover.getAbsolutePath(), 520);
        if (bmp != null) {
            ImageView img = new RoundedImageView(this, dp(18));
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            img.setImageBitmap(bmp);
            coverBox.addView(img, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            // Nothing cached yet: dark placeholder with the folder initial.
            TextView initial = tv(initials(Meta.folderDisplayName(folder)), 34, 0xFF5E7A99, true);
            initial.setGravity(Gravity.CENTER);
            coverBox.addView(initial, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        TextView badge = coverBadge(Meta.folderBadge(store.folderAutoEnabled(folder), count));
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.gravity = Gravity.TOP | Gravity.END;
        blp.setMargins(0, dp(8), dp(8), 0);
        coverBox.addView(badge, blp);
        col.addView(coverBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(118)));
        TextView name = tv(Meta.folderDisplayName(folder), 14, TEXT, true);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setPadding(0, dp(8), 0, 0);
        col.addView(name);
        col.addView(tv(Meta.itemsLabel(count)
                + (bytes > 0 ? " \u00b7 " + Meta.humanSize(bytes) : ""), 12, MUTED, false));
        if (!folder.equals(Meta.folderDisplayName(folder))) {
            TextView path = tv(folder, 11, 0xFF6E7E96, false);
            path.setSingleLine(true);
            path.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            col.addView(path);
        }
        col.setOnClickListener(v -> {
            galleryFolder = folder; galleryKind = null;
            folderGridShown = FOLDER_GRID_PAGE;
            screen = "foldergrid"; render();
            if (scrollView != null) scrollView.post(() -> scrollView.scrollTo(0, 0));
        });
        return col;
    }

    void renderFolders() {
        header(); space(16);
        add(tv("Folders", 24, TEXT, true)); space(6);
        add(tv("On this device \u2014 exact phone folder names, like TeraBox. "
                + "Tap a folder to see its files.", 12, MUTED, false));
        space(14);
        final Map<String, Integer> counts = new HashMap<>();
        Map<String, Long> sizes = new HashMap<>();
        for (Td.Item it : items) {
            counts.put(it.folder, counts.containsKey(it.folder) ? counts.get(it.folder) + 1 : 1);
            sizes.put(it.folder, (sizes.containsKey(it.folder) ? sizes.get(it.folder) : 0L)
                    + Math.max(0, it.size));
        }
        List<String> folders = allFolderNames();
        // Legacy empty defaults would duplicate real phone-folder cards
        // ("Camera" next to DCIM/Camera, empty "All files"): hide those
        // two only while they hold nothing. Upload target is unaffected.
        folders.removeIf(f -> !counts.containsKey(f)
                && (f.equals("All files")
                || (f.equals("Camera") && folders.contains("DCIM/Camera"))));
        java.util.Collections.sort(folders, (a, b) -> Meta.compareFolders(a,
                counts.containsKey(a) ? counts.get(a) : 0,
                b, counts.containsKey(b) ? counts.get(b) : 0));
        Map<Integer, File> cached = cachedPreviewFiles();
        for (int i = 0; i < folders.size(); i += 2) {
            LinearLayout gridRow = row();
            gridRow.setGravity(Gravity.TOP);
            for (int j = i; j < Math.min(i + 2, folders.size()); j++) {
                String folder = folders.get(j);
                int n = counts.containsKey(folder) ? counts.get(folder) : 0;
                long bytes = sizes.containsKey(folder) ? sizes.get(folder) : 0L;
                LinearLayout card = folderCard(folder, n, bytes,
                        folderCoverFile(folder, cached));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (j % 2 == 0) lp.rightMargin = dp(12);
                gridRow.addView(card, lp);
            }
            if (i + 1 >= folders.size()) {
                View spacer = new View(this);
                gridRow.addView(spacer, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            }
            add(gridRow); fullWidth(gridRow, 0); space(16);
        }
        Button choose = primaryButton("Choose folders for auto backup");
        add(choose); fullWidth(choose, 6);
        choose.setOnClickListener(v -> { screen = "choosefolders"; render(); });
        Button create = ghostButton("+ Create folder");
        add(create); fullWidth(create, 11);
        create.setOnClickListener(v -> {
            EditText input = field("Folder name", InputType.TYPE_CLASS_TEXT);
            new AlertDialog.Builder(this)
                    .setTitle("Create folder")
                    .setView(input)
                    .setPositiveButton("Create", (d, w) -> {
                        String name = input.getText().toString().trim();
                        if (name.isEmpty()) { toast("Type a folder name."); return; }
                        store.addFolder(name);
                        store.setSelectedFolder(name);
                        render();
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
        });
        Button upload = ghostButton("Upload files to \u201c" + store.selectedFolder() + "\u201d");
        add(upload); fullWidth(upload, 11);
        upload.setOnClickListener(v -> pickFiles());
    }

    /** Inside one folder: date-grouped 4-column thumbnail grid, dark
     *  premium. Grouped by the backup date the index stores. Rendered in
     *  pages (FOLDER_GRID_PAGE) so thousands of files stay smooth;
     *  thumbnails load only for the shown page, originals never. */
    void renderFolderGrid() {
        header(); space(14);
        TextView back = tv("\u2039  Folders", 14, SKY, true);
        back.setOnClickListener(v -> { screen = "folders"; render(); });
        add(back); space(10);
        String folder = galleryFolder == null ? "All files" : galleryFolder;
        TextView title = tv(Meta.folderDisplayName(folder), 22, TEXT, true);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        add(title); space(6);
        List<Td.Item> inFolder = new ArrayList<>();
        long bytes = 0;
        for (Td.Item it : items) if (folder.equals(it.folder)) {
            inFolder.add(it); bytes += Math.max(0, it.size);
        }
        java.util.Collections.sort(inFolder, (a, b) -> a.date != b.date
                ? Integer.compare(b.date, a.date)
                : Long.compare(b.messageId, a.messageId));
        String sub = (folder.equals(Meta.folderDisplayName(folder)) ? "" : folder + " \u00b7 ")
                + Meta.itemsLabel(inFolder.size())
                + (bytes > 0 ? " \u00b7 " + Meta.humanSize(bytes) : "")
                + " \u00b7 tap a file to preview it";
        add(tv(sub, 12, MUTED, false));
        space(14);
        if (inFolder.isEmpty()) {
            LinearLayout c = card();
            c.addView(tv("No files in this folder yet. Turn on auto backup and "
                    + "new files from this phone folder will appear here.", 14, MUTED, false));
            add(c); fullWidth(c, 0);
            return;
        }
        int shown = Math.min(folderGridShown, inFolder.size());
        long now = System.currentTimeMillis();
        int cell = (getResources().getDisplayMetrics().widthPixels - dp(36) - dp(18)) / 4;
        String currentGroup = null;
        LinearLayout gridRow = null;
        int inRow = 0;
        for (int i = 0; i < shown; i++) {
            final Td.Item it = inFolder.get(i);
            String group = Meta.dateGroupKey(it.date);
            if (!group.equals(currentGroup)) {
                if (gridRow != null && inRow > 0) { add(gridRow); fullWidth(gridRow, 0); space(6); }
                currentGroup = group;
                gridRow = null; inRow = 0;
                TextView head = tv(Meta.dateGroupLabel(it.date, now), 14, TEXT, true);
                head.setPadding(0, dp(6), 0, dp(8));
                add(head);
            }
            if (gridRow == null) { gridRow = row(); gridRow.setGravity(Gravity.TOP); }
            FrameLayout cellBox = new FrameLayout(this);
            cellBox.setBackground(cardBg(0xFF10151F, BORDER, 12));
            roundClip(cellBox, 12);
            ImageView thumb = new RoundedImageView(this, dp(12));
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setBackground(cardBg(0xFF173A52, 0, 12));
            cellBox.addView(thumb, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            if (it.thumbFileId != 0 && it.thumbFileId != it.fileId)
                requestThumb(it.thumbFileId, thumb);
            if (it.kind.equals("video") || it.kind.equals("file")) {
                TextView badge = tv(it.kind.equals("video")
                        ? "\u25b6 " + durationText(it.duration) : "FILE",
                        9, Color.WHITE, true);
                badge.setPadding(dp(6), dp(2), dp(6), dp(2));
                badge.setBackground(cardBg(0xB3000000, 0, 99));
                FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                blp.gravity = Gravity.BOTTOM | Gravity.END;
                blp.setMargins(0, 0, dp(5), dp(5));
                cellBox.addView(badge, blp);
            }
            cellBox.setOnClickListener(v -> openPreview(it));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(cell, cell);
            if (inRow < 3) lp.rightMargin = dp(6);
            gridRow.addView(cellBox, lp);
            inRow++;
            if (inRow == 4) {
                add(gridRow); fullWidth(gridRow, 0); space(6);
                gridRow = null; inRow = 0;
            }
        }
        if (gridRow != null && inRow > 0) { add(gridRow); fullWidth(gridRow, 0); space(6); }
        if (shown < inFolder.size()) {
            Button more = ghostButton("Show more \u2014 " + Meta.itemsLabel(shown)
                    + " of " + Meta.itemsLabel(inFolder.size()) + " shown");
            add(more); fullWidth(more, 10);
            more.setOnClickListener(v -> {
                final int y = scrollView == null ? 0 : scrollView.getScrollY();
                folderGridShown += FOLDER_GRID_PAGE;
                render();
                if (scrollView != null) scrollView.post(() -> scrollView.scrollTo(0, y));
            });
        }
    }

    /** Choose folders: per-folder auto-backup ON/OFF, blue ON pills. */
    void renderChooseFolders() {
        header(); space(14);
        TextView back = tv("\u2039  Folders", 14, SKY, true);
        back.setOnClickListener(v -> { screen = "folders"; render(); });
        add(back); space(10);
        add(tv("Choose folders", 24, TEXT, true)); space(6);
        add(tv("Auto backup is on for every folder unless you turn it off here. "
                + "Folders keep their exact phone names.", 12, MUTED, false));
        space(14);
        Map<String, Integer> counts = new HashMap<>();
        for (Td.Item it : items) counts.put(it.folder, counts.containsKey(it.folder) ? counts.get(it.folder) + 1 : 1);
        for (String folder : allFolderNames()) {
            final String f = folder;
            boolean on = store.folderAutoEnabled(folder);
            LinearLayout r = row();
            r.setBackground(cardBg(0xFF10151F, BORDER, 20));
            r.setPadding(dp(16), dp(13), dp(16), dp(13));
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            TextView fname = tv(folder, 15, TEXT, true);
            fname.setSingleLine(true);
            fname.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            texts.addView(fname);
            int n = counts.containsKey(folder) ? counts.get(folder) : 0;
            texts.addView(tv(n + " files backed up", 12, MUTED, false));
            r.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView pill = tv(on ? "ON" : "OFF", 12, on ? Color.WHITE : MUTED, true);
            pill.setGravity(Gravity.CENTER);
            pill.setPadding(dp(14), dp(7), dp(14), dp(7));
            pill.setBackground(on ? blueGradient(99) : cardBg(CARD, BORDER, 99));
            pill.setOnClickListener(v -> {
                store.setFolderAutoEnabled(f, !store.folderAutoEnabled(f));
                toast((store.folderAutoEnabled(f) ? "Auto backup on for " : "Auto backup off for ") + f);
                render();
            });
            r.addView(pill);
            add(r); fullWidth(r, 0); space(10);
        }
        Button now = primaryButton("Back up new files now");
        add(now); fullWidth(now, 6);
        now.setOnClickListener(v -> backupNow());
    }

    /** Needs attention: files that stalled/errored after bounded retries.
     *  They are skipped, never marked done, never deleted from the phone;
     *  Retry all re-queues them within Wi-Fi/daily-limit rules. */
    void renderNeedsAttention() {
        header(); space(14);
        TextView back = tv("\u2039  Home", 14, SKY, true);
        back.setOnClickListener(v -> { screen = "home"; render(); });
        add(back); space(10);
        add(tv("Needs attention", 24, TEXT, true)); space(6);
        List<Store.Failed> failed = store.failedList();
        add(tv(failed.size() + (failed.size() == 1 ? " file" : " files")
                + " could not be uploaded. Everything else is safe.",
                12, MUTED, false));
        space(14);
        if (failed.isEmpty()) {
            LinearLayout c = card();
            c.addView(tv("Nothing needs attention. Every file is safe.",
                    14, MUTED, false));
            add(c); fullWidth(c, 0);
            return;
        }
        for (Store.Failed f : failed) {
            LinearLayout c = card();
            TextView name = tv(Meta.shortName(f.name, 42), 14, TEXT, true);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            c.addView(name);
            c.addView(tv(f.folder + " \u00b7 " + Meta.humanSize(f.size), 12, MUTED, false));
            TextView reason = tv(f.reason, 12, 0xFFFFC65C, false);
            reason.setPadding(0, dp(4), 0, 0);
            c.addView(reason);
            add(c); fullWidth(c, 0); space(10);
        }
        Button retry = primaryButton("Retry all");
        add(retry); fullWidth(retry, 6);
        retry.setOnClickListener(v -> retryFailed());
        add(tv("Retry respects Wi-Fi only and today's daily limit. "
                + "Files stay on your phone either way.", 12, MUTED, false));
    }

    void retryFailed() {
        if (td == null || td.chatId == 0) { toast("Wait until the vault is ready."); return; }
        if (Uploader.isOtherRunning(uploader)) {
            toast("Auto backup is already running in the background.");
            return;
        }
        if (store.wifiOnly() && !AutoBackup.isUnmetered(this)) {
            toast("Wi-Fi only is on and this connection is metered, so nothing was uploaded.");
            return;
        }
        List<Store.Failed> failed = store.failedList();
        int allowance = Meta.effectiveQueueCap(store.dailyLimitOn(),
                store.todayCount(), store.dailyLimit(), failed.size(),
                uploader == null ? 0 : uploader.pending());
        if (allowance <= 0) {
            toast("Daily limit reached \u2014 retry tomorrow. Today: "
                    + store.todayCount() + " / " + store.dailyLimit());
            return;
        }
        cancelPendingAutoRescan(); // manual retry is immediate
        toast("Retrying failed files\u2026");
        new Thread(() -> {
            int queued = 0;
            File dir = new File(getCacheDir(), "autobackup");
            dir.mkdirs();
            for (Store.Failed f : failed) {
                if (queued >= allowance) break;
                if (f.sourcePath == null || f.sourcePath.isEmpty()) continue;
                File sub = new File(dir, "retry-" + System.nanoTime());
                sub.mkdirs();
                File copy = new File(sub, new File(f.name).getName());
                boolean okCopy = false;
                try (InputStream in = getContentResolver()
                        .openInputStream(Uri.parse(f.sourcePath));
                     FileOutputStream out = new FileOutputStream(copy)) {
                    if (in != null) {
                        byte[] buf = new byte[128 * 1024];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                        okCopy = copy.length() > 0;
                    }
                } catch (Exception ignored) {}
                if (!okCopy) {
                    try { copy.delete(); } catch (Exception ignored) {}
                    store.recordFailed(f.name, f.folder, f.size,
                            "File could not be read", f.mediaKey, f.sourcePath);
                    continue;
                }
                Uploader.Job job = new Uploader.Job(copy, f.name, f.folder);
                job.mediaKey = f.mediaKey.isEmpty() ? null : f.mediaKey;
                job.sourcePath = f.sourcePath;
                job.deleteAfter = true;
                uploader.add(job);
                queued++;
            }
            final int q = queued;
            runOnUiThread(() -> {
                if (q > 0) {
                    toast("Retrying " + q + " file(s)\u2026");
                    screen = "home"; render(); uploader.start();
                } else {
                    toast("Could not re-queue those files. They stay in Needs attention.");
                    render();
                }
            });
        }).start();
    }

    // ---------- settings ----------
    void renderSettings() {
        header(); space(16);
        add(tv("Settings", 24, TEXT, true)); space(14);

        add(tv("ACCOUNTS", 11, MUTED, true)); space(8);
        for (int slot = 1; slot <= 2; slot++) {
            final int s = slot;
            LinearLayout c = card();
            LinearLayout r = row();
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.addView(tv("Account " + s + (s == store.activeSlot() ? " · Active" : ""), 15, TEXT, true));
            String sub = store.loggedIn(s)
                    ? store.name(s) + " · " + Meta.maskPhone(store.phone(s))
                    : store.hasCreds(s) ? "Login not finished" : "Not set up yet";
            texts.addView(tv(sub, 12, MUTED, false));
            r.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (s != store.activeSlot()) {
                Button b = ghostButton(store.hasCreds(s) ? "Switch" : "Add");
                r.addView(b);
                b.setOnClickListener(v -> switchAccount(s));
            }
            c.addView(r);
            add(c); fullWidth(c, 0); space(10);
        }
        if (!store.takeoverNote().isEmpty()) {
            LinearLayout c = card();
            c.addView(tv("Takeover protection", 14, SKY, true));
            TextView note = tv(store.takeoverNote(), 13, MUTED, false);
            note.setPadding(0, dp(6), 0, 0);
            c.addView(note);
            add(c); fullWidth(c, 0); space(10);
        }

        add(tv("DAILY UPLOAD LIMIT", 11, MUTED, true)); space(8);
        LinearLayout cl = card();
        cl.addView(toggleRow("Daily upload limit (protects your account)",
                store.dailyLimitOn(), v -> { store.setDailyLimitOn(v); render(); }));
        LinearLayout choice = row();
        choice.setPadding(0, dp(8), 0, dp(4));
        for (int lim : new int[]{50, 100}) {
            final int l = lim;
            Button b = store.dailyLimit() == lim ? primaryButton(lim + " / day")
                    : ghostButton(lim + " / day");
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.rightMargin = lim == 50 ? dp(10) : 0;
            b.setLayoutParams(lp);
            b.setOnClickListener(v -> { store.setDailyLimit(l); render(); });
            choice.addView(b);
        }
        cl.addView(choice);
        TextView today = tv("Today: " + store.todayCount() + " / " + store.dailyLimit()
                + (store.dailyLimitReached() ? " — daily limit reached, resumes tomorrow." : ""),
                12, MUTED, false);
        today.setPadding(0, dp(8), 0, 0);
        cl.addView(today);
        TextView why = tv("When the limit is reached, uploads pause and continue tomorrow. "
                + "This keeps Telegram from flood-limiting or banning the account.",
                12, MUTED, false);
        why.setPadding(0, dp(6), 0, 0);
        cl.addView(why);
        add(cl); fullWidth(cl, 0); space(14);

        add(tv("AUTO BACKUP", 11, MUTED, true)); space(8);
        LinearLayout c2 = card();
        c2.addView(toggleRow("Auto backup all phone folders", store.autoBackup(),
                v -> setAutoBackup(v)));
        c2.addView(toggleRow("Wi-Fi only (never use mobile data)", store.wifiOnly(), v -> {
            store.setWifiOnly(v);
            BackupJob.schedule(this, store);
            if (autoScanPending) attemptAutoRescan();
        }));
        Button now = ghostButton("Back up new files now");
        c2.addView(now); fullWidth(now, 12);
        now.setOnClickListener(v -> backupNow());
        Button chooseFolders = ghostButton("Choose folders");
        c2.addView(chooseFolders); fullWidth(chooseFolders, 11);
        chooseFolders.setOnClickListener(v -> { screen = "choosefolders"; render(); });
        int failedN = store.failedCount();
        if (failedN > 0) {
            Button attention = ghostButton("Needs attention (" + failedN + ")");
            c2.addView(attention); fullWidth(attention, 11);
            attention.setOnClickListener(v -> { screen = "needsattention"; render(); });
        }
        String lastScan = store.lastScanText();
        if (!lastScan.isEmpty()) {
            TextView scanInfo = tv(lastScan, 12, MUTED, false);
            scanInfo.setPadding(0, dp(10), 0, 0);
            c2.addView(scanInfo);
        }
        add(c2); fullWidth(c2, 0); space(14);

        add(tv("STORAGE", 11, MUTED, true)); space(8);
        LinearLayout c3 = card();
        c3.addView(tv("Private Telegram channel: TELEVAULT", 14, TEXT, false));
        TextView st = tv("Both accounts share this one channel. Files are uploaded as documents, "
                + "so original quality is kept. One file can be up to 2 GB.", 12, MUTED, false);
        st.setPadding(0, dp(6), 0, 0);
        c3.addView(st);
        long cacheBytes = PreviewCache.size(PreviewCache.dir(this));
        TextView cacheInfo = tv("Preview cache: " + Meta.humanSize(cacheBytes)
                + " of 200 MB. Previews are kept small and the oldest are "
                + "removed automatically. Clearing never touches downloaded "
                + "originals in Downloads/TeleVault.", 12, MUTED, false);
        cacheInfo.setPadding(0, dp(10), 0, 0);
        c3.addView(cacheInfo);
        Button clearCache = ghostButton("Clear cache");
        c3.addView(clearCache); fullWidth(clearCache, 12);
        clearCache.setOnClickListener(v -> new Thread(() -> {
            long freed = PreviewCache.clear(PreviewCache.dir(this));
            runOnUiThread(() -> {
                thumbPaths.clear();
                toast("Preview cache cleared (" + Meta.humanSize(freed) + ").");
                render();
            });
        }).start());
        add(c3); fullWidth(c3, 0); space(14);

        add(tv("HOW IT WORKS", 11, MUTED, true)); space(8);
        LinearLayout c4 = card();
        c4.addView(tv("TeleVault keeps your files in a private TELEVAULT channel on your own "
                + "Telegram account. There is no TeleVault server.\n\n"
                + "Keep two accounts: both accounts are administrators of the same TELEVAULT "
                + "channel. If one account is lost, log in with the other account and every "
                + "file is still there, under your control.\n\n"
                + "Warning: if you lose both accounts, the files are gone. Telegram cloud chats "
                + "are not end-to-end encrypted, so do not keep the only copy of your most "
                + "important originals here.", 13, MUTED, false));
        add(c4); fullWidth(c4, 0); space(14);

        add(tv("UPDATES", 11, MUTED, true)); space(8);
        LinearLayout c5 = card();
        c5.addView(tv("TeleVault version " + appVersion(), 14, TEXT, false));
        Button checkUpdate = ghostButton("Check for updates");
        c5.addView(checkUpdate); fullWidth(checkUpdate, 12);
        checkUpdate.setOnClickListener(v -> checkForUpdate(true));
        add(c5); fullWidth(c5, 0); space(14);

        Button logout = ghostButton("Log out Account " + store.activeSlot());
        add(logout); fullWidth(logout, 0);
        logout.setOnClickListener(v -> confirmLogout());
        space(16);
        add(tv("TELEVAULT · Version " + appVersion(), 12, MUTED, false));
        space(14);

        LinearLayout about = card();
        about.setPadding(dp(12), dp(10), dp(12), dp(10));
        about.addView(tv("About", 11, SKY, true));
        TextView dev = tv("Developed by Krishna Dhar", 12, TEXT, false);
        dev.setPadding(0, dp(3), 0, 0);
        about.addView(dev);
        TextView fb = tv("facebook.com/krishnadhar002", 11, SKY, false);
        fb.setPadding(0, dp(2), 0, 0);
        fb.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://facebook.com/krishnadhar002")));
            } catch (Exception e) {
                toast("Could not open the link.");
            }
        });
        about.addView(fb);
        add(about); fullWidth(about, 0);
    }

    interface ToggleListener { void onChange(boolean v); }
    LinearLayout toggleRow(String label, boolean value, ToggleListener listener) {
        LinearLayout r = row();
        r.setPadding(0, dp(8), 0, dp(8));
        TextView t = tv(label, 14, TEXT, false);
        r.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch sw = new Switch(this);
        sw.setChecked(value);
        sw.setOnCheckedChangeListener((b, checked) -> listener.onChange(checked));
        r.addView(sw);
        return r;
    }

    void setAutoBackup(boolean on) {
        store.setAutoBackup(on);
        if (on) {
            requestMediaPermissions();
            requestAutoRescan(false);
        } else {
            cancelPendingAutoRescan();
        }
        BackupJob.schedule(this, store);
        toast(on ? "Auto backup is on" + (store.wifiOnly() ? " (Wi-Fi only)." : ".")
                : "Auto backup is off.");
        render();
    }

    /** Silent refill: on app open and after each batch, rescan phone
     *  folders and queue up to today's remaining allowance. No toasts,
     *  no permission prompts — manual "Back up new files now" keeps
     *  those. Respects auto-backup, Wi-Fi-only and the daily limit. */
    /** Batch-end / refill demand: immediate, but under the same
     *  persistent retry rule — a transient unmet condition keeps
     *  it pending instead of dropping it (v1.0.13). The entry
     *  10-second deadline, if still ahead, is honoured. */
    void maybeAutoRescan() {
        requestAutoRescan(false);
        if (android.os.SystemClock.uptimeMillis() >= autoScanDeadlineAt)
            attemptAutoRescan();
    }

    void backupNow() { backupNow(false); }

    /** Returns true when a scan actually started. */
    boolean backupNow(boolean silent) {
        if (backupScanning) {
            if (!silent) toast("Already checking all folders…");
            return false;
        }
        if (Uploader.isOtherRunning(uploader)) {
            if (!silent) toast("Auto backup is already running in the background.");
            return false;
        }
        if (td == null || td.chatId == 0) {
            if (!silent) toast("Wait until the vault is ready.");
            return false;
        }
        if (store.wifiOnly() && !AutoBackup.isUnmetered(this)) {
            if (!silent) toast("Wi-Fi only is on and this connection is metered, so nothing was uploaded.");
            return false;
        }
        if (!silent) {
            // Manual means now: the 10-second entry timer is moot.
            cancelPendingAutoRescan();
            requestMediaPermissions();
            toast("Checking all folders…");
        }
        backupScanning = true;
        scheduleLiveRender();
        final boolean silentScan = silent;
        new Thread(() -> {
            AutoBackup.ScanResult r = null;
            String scanError = null;
            try {
                r = AutoBackup.queueNewMedia(this, store, uploader, 100);
            } catch (Exception e) {
                // A background scan failure must never crash the app;
                // it surfaces as an honest scan error instead.
                scanError = e.getClass().getSimpleName()
                        + (e.getMessage() == null ? "" : ": " + e.getMessage());
            }
            final AutoBackup.ScanResult result = r;
            final String error = scanError;
            runOnUiThread(() -> {
                backupScanning = false;
                if (error != null) {
                    store.setLastAutoScan(System.currentTimeMillis() / 1000);
                    store.saveLastScan(0, 0, 0, 0, error);
                    if (!silent) toast("Backup check failed: " + error);
                    renderPreservingScroll();
                    return;
                }
                if (!silent) toast(result.message());
                if (result.queued > 0) {
                    if (!silent) screen = "home";
                    renderPreservingScroll();
                    uploader.start();
                    uploader.kickIfIdle();
                } else if (uploader.pending() > 0) {
                    // Files already queued behind a paused uploader:
                    // make sure they actually move.
                    uploader.start();
                    uploader.kickIfIdle();
                    renderPreservingScroll();
                } else {
                    // Honest status (last scan) shows on Home/Settings.
                    renderPreservingScroll();
                    // Nothing queued this scan but uploadable files
                    // remain (copy-cache cap): demand again shortly
                    // instead of stopping mid-day. Files that can
                    // never queue (too big / unreadable) do not loop.
                    if (silentScan && result.newFiles > 0
                            && result.tooBig + result.copyFailed
                                    < result.newFiles
                            && !store.dailyLimitReached()) {
                        autoScanPending = true;
                        autoScanDeadlineAt = android.os.SystemClock.uptimeMillis()
                                + Meta.AUTO_RESCAN_RETRY_MS;
                        armAutoScanTimer();
                    }
                }
            });
        }).start();
        return true;
    }

    void confirmLogout() {
        int slot = store.activeSlot();
        new AlertDialog.Builder(this)
                .setTitle("Log out Account " + slot + "?")
                .setMessage("Your files stay safe in the TELEVAULT channel. "
                        + "You can log in again with the same account, or switch to the other account.")
                .setPositiveButton("Log out", (d, w) -> doLogout(slot))
                .setNegativeButton("Cancel", null)
                .show();
    }

    void doLogout(int slot) {
        Runnable cleanup = () -> {
            if (td != null) td.close();
            store.clearAccount(slot);
            deleteRecursive(new File(getFilesDir(), "tdlib" + slot));
            screen = "setup";
            render();
        };
        if (td != null && td.ready) {
            td.send(new TdApi.LogOut(), r -> cleanup.run());
        } else {
            cleanup.run();
        }
    }

    static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursive(k);
        f.delete();
    }

    // ---------- manual upload ----------
    void pickFiles() {
        if (td == null || td.chatId == 0) { toast("Wait until the vault is ready."); return; }
        cancelPendingAutoRescan(); // manual upload is immediate
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(i, REQ_PICK);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK || resultCode != RESULT_OK || data == null) return;
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++)
                uris.add(data.getClipData().getItemAt(i).getUri());
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (!uris.isEmpty()) prepareUploads(uris);
    }

    static final class Picked {
        Uri uri; String name; long size;
    }

    void prepareUploads(List<Uri> uris) {
        toast("Preparing files…");
        new Thread(() -> {
            List<Picked> picked = new ArrayList<>();
            for (Uri uri : uris) {
                Picked p = new Picked();
                p.uri = uri;
                p.name = "file";
                p.size = -1;
                try (Cursor c = getContentResolver().query(uri,
                        new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE},
                        null, null, null)) {
                    if (c != null && c.moveToFirst()) {
                        if (c.getString(0) != null) p.name = c.getString(0);
                        if (!c.isNull(1)) p.size = c.getLong(1);
                    }
                } catch (Exception ignored) {}
                picked.add(p);
            }
            Set<String> index = store.indexKeys();
            List<Picked> dupes = new ArrayList<>();
            List<Picked> big = new ArrayList<>();
            for (Picked p : picked) {
                if (Meta.tooBig(p.size)) big.add(p);
                else if (index.contains(Meta.dedupeKey(p.name, p.size))) dupes.add(p);
            }
            runOnUiThread(() -> {
                if (!big.isEmpty()) {
                    StringBuilder sb = new StringBuilder();
                    for (Picked p : big) sb.append("• ").append(p.name)
                            .append(" (").append(Meta.humanSize(p.size)).append(")\n");
                    new AlertDialog.Builder(this)
                            .setTitle("Over the 2 GB limit")
                            .setMessage("Telegram allows up to 2 GB per file. These will be skipped:\n\n" + sb)
                            .setPositiveButton("Continue", (d, w) -> {
                                picked.removeAll(big);
                                checkDupes(picked, dupes);
                            })
                            .setNegativeButton("Cancel", null)
                            .show();
                } else {
                    checkDupes(picked, dupes);
                }
            });
        }).start();
    }

    void checkDupes(List<Picked> picked, List<Picked> dupes) {
        if (dupes.isEmpty()) { queuePicked(picked); return; }
        StringBuilder sb = new StringBuilder();
        for (Picked p : dupes) sb.append("• ").append(p.name).append("\n");
        new AlertDialog.Builder(this)
                .setTitle("Already in your vault?")
                .setMessage("These files look like they are already backed up (same name and size):\n\n" + sb)
                .setPositiveButton("Skip duplicates", (d, w) -> {
                    picked.removeAll(dupes);
                    queuePicked(picked);
                })
                .setNegativeButton("Upload anyway", (d, w) -> queuePicked(picked))
                .show();
    }

    void queuePicked(List<Picked> picked) {
        if (picked.isEmpty()) { toast("Nothing to upload."); return; }
        String folder = store.selectedFolder();
        new Thread(() -> {
            File dir = new File(getCacheDir(), "uploads");
            dir.mkdirs();
            int queued = 0;
            for (Picked p : picked) {
                File sub = new File(dir, System.currentTimeMillis() + "-" + System.nanoTime());
                sub.mkdirs();
                File copy = new File(sub, new File(p.name).getName());
                String hash = null;
                try (InputStream in = getContentResolver().openInputStream(p.uri);
                     OutputStream out = new FileOutputStream(copy)) {
                    if (in == null) continue;
                    java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
                    byte[] buf = new byte[128 * 1024]; int n;
                    while ((n = in.read(buf)) > 0) { out.write(buf, 0, n); md.update(buf, 0, n); }
                    hash = hex(md.digest());
                } catch (Exception e) {
                    try { copy.delete(); } catch (Exception ignored) {}
                    continue;
                }
                Uploader.Job job = new Uploader.Job(copy, p.name, folder);
                job.deleteAfter = true;
                job.hash = hash;
                job.sourcePath = p.uri.toString();
                uploader.add(job);
                queued++;
            }
            final int q = queued;
            runOnUiThread(() -> {
                if (q == 0) { toast("Could not read those files."); return; }
                screen = "home";
                render();
                uploader.start();
            });
        }).start();
    }

    static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format(Locale.US, "%02x", b));
        return sb.toString();
    }

    // ---------- permissions ----------
    void requestMediaPermissions() {
        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) != PackageManager.PERMISSION_GRANTED)
                need.add(Manifest.permission.READ_MEDIA_IMAGES);
            if (checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) != PackageManager.PERMISSION_GRANTED)
                need.add(Manifest.permission.READ_MEDIA_VIDEO);
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                need.add(Manifest.permission.POST_NOTIFICATIONS);
        } else if (Build.VERSION.SDK_INT >= 23) {
            if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
                need.add(Manifest.permission.READ_EXTERNAL_STORAGE);
        }
        if (!need.isEmpty()) requestPermissions(need.toArray(new String[0]), REQ_PERM);
    }
}
