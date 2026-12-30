package com.krishna073.televault;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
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

public final class MainActivity extends Activity {
    static final int BG = 0xFF07090D, CARD = 0xFF111722, BORDER = 0xFF202A3A;
    static final int TEXT = 0xFFFFFFFF, MUTED = 0xFF93A1B5, BLUE = 0xFF229ED9, SKY = 0xFF55C7FF;
    static final int REQ_PICK = 11, REQ_PERM = 12;

    Store store;
    Td td;
    Uploader uploader;
    LinearLayout content;
    LinearLayout navBar;
    String screen = "connecting"; // setup|phone|code|password|connecting|problem|home|gallery|folders|settings
    String statusMsg = "";
    String problemMsg = "";
    String passwordHint = "";
    List<Td.Item> items = new ArrayList<>();
    boolean scanning = false;
    String galleryFolder = null; // null = all
    final Map<Integer, List<ImageView>> thumbViews = new HashMap<>();
    final Map<Integer, Td.Item> downloading = new HashMap<>();
    int uploadPercent = -1;
    String uploadText = "";

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        store = new Store(this);
        buildShell();
        int slot = store.activeSlot();
        if (store.hasCreds(slot)) {
            screen = "connecting";
            render();
            startTd(slot);
        } else {
            screen = "setup";
            render();
        }
    }

    @Override protected void onDestroy() {
        if (td != null) td.close();
        super.onDestroy();
    }

    // ---------- shell ----------
    void buildShell() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        ScrollView scroll = new ScrollView(this);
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
                || screen.equals("folders") || screen.equals("settings");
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
        content.removeAllViews();
        thumbViews.clear();
        switch (screen) {
            case "setup": renderSetup(); break;
            case "phone": renderPhone(); break;
            case "code": renderCode(); break;
            case "password": renderPassword(); break;
            case "problem": renderProblem(); break;
            case "gallery": renderGallery(); break;
            case "folders": renderFolders(); break;
            case "settings": renderSettings(); break;
            case "home": renderHome(); break;
            default: renderConnecting(); break;
        }
        renderNav();
    }

    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    // ---------- TDLib lifecycle ----------
    void startTd(int slot) {
        if (td != null) td.close();
        uploader = null;
        items = new ArrayList<>();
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
                    screen = "connecting"; statusMsg = "Finding your TELEVAULT channel…"; render();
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
                screen = "home";
                render();
                refreshItems();
                BackupJob.schedule(MainActivity.this, store);
            }
            @Override public void onChannelProblem(String message) {
                screen = "problem"; problemMsg = message; render();
            }
            @Override public void onUpdate(TdApi.Update u) {
                if (uploader != null) uploader.handleUpdate(u);
                if (u instanceof TdApi.UpdateFile) onFileUpdate(((TdApi.UpdateFile) u).file);
            }
            @Override public void onError(String message) { toast(message); }
        });
        uploader = new Uploader(this, td, store, new Uploader.Listener() {
            @Override public void onProgress(String text, int percent, int done, int total) {
                uploadText = text; uploadPercent = percent;
                if (screen.equals("home")) render();
            }
            @Override public void onFinished(int ok, int failed, boolean cancelled) {
                uploadPercent = -1;
                uploadText = cancelled ? "Upload cancelled."
                        : ok + " file(s) backed up" + (failed > 0 ? ", " + failed + " failed." : ".");
                toast(uploadText);
                refreshItems();
                if (screen.equals("home") || screen.equals("gallery")) render();
            }
        });
        td.start();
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
        add(tv("Version 1.0", 12, MUTED, false));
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
        int[] counts = currentCounts();
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setBackground(cardBg(0xFF101826, 0xFF1E3A52, 24));
        hero.setPadding(dp(18), dp(18), dp(18), dp(18));
        LinearLayout hr = row();
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.addView(tv(uploadPercent >= 0 ? "Backing up…" : "All backed up", 12, MUTED, false));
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
                store.folders().size() + " folders", "folders"),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        View gap2 = new View(this); gap2.setLayoutParams(new LinearLayout.LayoutParams(dp(11), 1));
        grid2.addView(gap2);
        int pending = uploader == null ? 0 : uploader.pending();
        String uploadSub = store.dailyLimitReached()
                ? "Daily limit reached — resumes tomorrow"
                : pending > 0 ? pending + " in progress"
                : store.dailyLimitOn()
                        ? "Today: " + store.todayCount() + " / " + store.dailyLimit()
                        : "Today: " + store.todayCount() + " uploaded";
        grid2.addView(statCard("↥", 0xFF3A2B12, 0xFFFFC65C, "Uploads", uploadSub, "home"),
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
        refresh.setOnClickListener(v -> refreshItems());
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
        c.addView(tv(sub, 12, MUTED, false));
        c.setOnClickListener(v -> { screen = goTo; render(); });
        return c;
    }

    int[] currentCounts() {
        if (!items.isEmpty() || store.countsWhen() == 0) {
            int photos = 0, videos = 0;
            for (Td.Item it : items) {
                if (it.kind.equals("photo")) photos++;
                else if (it.kind.equals("video")) videos++;
            }
            if (!items.isEmpty()) return new int[]{items.size(), photos, videos};
        }
        return store.counts();
    }

    void refreshItems() {
        if (td == null || td.chatId == 0 || scanning) return;
        scanning = true;
        if (screen.equals("home")) render();
        td.scanHistory(1000, (list, error) -> {
            scanning = false;
            if (error != null) { toast(error); render(); return; }
            items = list;
            int[] c = currentCounts();
            store.saveCounts(c[0], c[1], c[2], System.currentTimeMillis());
            Set<String> idx = new HashSet<>();
            for (Td.Item it : items) idx.add(Meta.dedupeKey(it.name, it.size));
            store.saveIndexKeys(idx);
            IndexStore.upsertAll(this, items);
            render();
        });
    }

    // ---------- gallery ----------
    void renderGallery() {
        header(); space(16);
        add(tv("Gallery", 24, TEXT, true)); space(6);
        add(tv(items.size() + " files · tap a file to download and open it", 12, MUTED, false));
        space(12);
        // folder chips
        LinearLayout chips = row();
        List<String> chipNames = new ArrayList<>();
        chipNames.add("All");
        chipNames.addAll(store.folders());
        for (String name : chipNames) {
            boolean selected = name.equals("All") ? galleryFolder == null : name.equals(galleryFolder);
            TextView chip = tv(name, 12, selected ? Color.WHITE : MUTED, selected);
            chip.setPadding(dp(12), dp(7), dp(12), dp(7));
            chip.setBackground(selected ? blueGradient(99) : cardBg(CARD, BORDER, 99));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(8);
            chip.setLayoutParams(lp);
            chip.setOnClickListener(v -> {
                galleryFolder = name.equals("All") ? null : name;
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
        if (it.thumbFileId != 0) requestThumb(it.thumbFileId, thumb);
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
        r.setOnClickListener(v -> downloadItem(it));
        fullWidth(r, 0);
        return r;
    }

    void requestThumb(int fileId, ImageView view) {
        List<ImageView> list = thumbViews.get(fileId);
        if (list == null) { list = new ArrayList<>(); thumbViews.put(fileId, list); }
        list.add(view);
        if (td != null) td.send(new TdApi.DownloadFile(fileId, 8, 0, 0, false), r -> {
            if (r instanceof TdApi.File) onFileUpdate((TdApi.File) r);
        });
    }

    void onFileUpdate(TdApi.File f) {
        if (f.local != null && f.local.isDownloadingCompleted
                && f.local.path != null && !f.local.path.isEmpty()) {
            List<ImageView> views = thumbViews.get(f.id);
            if (views != null) {
                Bitmap bmp = BitmapFactory.decodeFile(f.local.path);
                if (bmp != null) for (ImageView v : views) v.setImageBitmap(bmp);
            }
            Td.Item it = downloading.remove(f.id);
            if (it != null) saveAndOpen(it, new File(f.local.path));
        } else if (downloading.containsKey(f.id) && f.local != null) {
            Td.Item it = downloading.get(f.id);
            long size = it.size > 0 ? it.size : f.expectedSize;
            if (size > 0) {
                int pct = (int) (f.local.downloadedSize * 100 / size);
                uploadText = "Downloading " + it.name + " — " + pct + "%";
            }
        }
    }

    void downloadItem(Td.Item it) {
        if (it.localPath != null && !it.localPath.isEmpty() && new File(it.localPath).exists()) {
            saveAndOpen(it, new File(it.localPath));
            return;
        }
        toast("Downloading " + it.name + " …");
        downloading.put(it.fileId, it);
        td.send(new TdApi.DownloadFile(it.fileId, 32, 0, 0, false), r -> {
            if (r instanceof TdApi.File) onFileUpdate((TdApi.File) r);
            else if (r instanceof TdApi.Error) {
                downloading.remove(it.fileId);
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
                saveToDownloads(it, dest);
                runOnUiThread(() -> {
                    toast("Saved to Downloads/TeleVault");
                    openFile(dest, it.mime);
                });
            } catch (Exception e) {
                runOnUiThread(() -> toast("Could not save the file: " + e.getMessage()));
            }
        }).start();
    }

    void saveToDownloads(Td.Item it, File src) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.Downloads.DISPLAY_NAME, new File(it.name).getName());
                v.put(MediaStore.Downloads.MIME_TYPE,
                        it.mime == null || it.mime.isEmpty() ? "application/octet-stream" : it.mime);
                v.put(MediaStore.Downloads.RELATIVE_PATH,
                        Environment.DIRECTORY_DOWNLOADS + "/TeleVault");
                Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri != null) {
                    try (OutputStream out = getContentResolver().openOutputStream(uri);
                         InputStream in = new FileInputStream(src)) {
                        byte[] buf = new byte[128 * 1024]; int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    }
                }
            } else {
                File dir = new File(Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_DOWNLOADS), "TeleVault");
                dir.mkdirs();
                copyFile(src, new File(dir, new File(it.name).getName()));
            }
        } catch (Exception ignored) {}
    }

    void openFile(File f, String mime) {
        try {
            Uri uri = Uri.parse("content://com.krishna073.televault.files/" + Uri.encode(f.getName()));
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, mime == null || mime.isEmpty() ? "*/*" : mime);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(i);
        } catch (Exception e) {
            toast("Saved. No app found to open it — find it in Downloads/TeleVault.");
        }
    }

    static void copyFile(File src, File dest) throws Exception {
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(dest)) {
            byte[] buf = new byte[128 * 1024]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }


    // ---------- folders ----------
    void renderFolders() {
        header(); space(16);
        add(tv("Folders", 24, TEXT, true)); space(6);
        add(tv("New uploads go to the selected folder. Tap a folder to select it.", 12, MUTED, false));
        space(14);
        Map<String, Integer> counts = new HashMap<>();
        for (Td.Item it : items) counts.put(it.folder, counts.containsKey(it.folder) ? counts.get(it.folder) + 1 : 1);
        for (String folder : store.folders()) {
            LinearLayout r = row();
            boolean selected = folder.equals(store.selectedFolder());
            r.setBackground(cardBg(selected ? 0xFF12283D : CARD, selected ? BLUE : BORDER, 18));
            r.setPadding(dp(16), dp(15), dp(16), dp(15));
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.addView(tv(folder, 15, TEXT, true));
            int n = counts.containsKey(folder) ? counts.get(folder) : 0;
            texts.addView(tv(n + " files" + (selected ? " · uploads go here" : ""), 12, MUTED, false));
            r.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            r.addView(tv(selected ? "●" : "○", 16, selected ? SKY : MUTED, true));
            r.setOnClickListener(v -> { store.setSelectedFolder(folder); render(); });
            add(r); fullWidth(r, 0); space(10);
        }
        Button create = primaryButton("+ Create folder");
        add(create); fullWidth(create, 6);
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
        Button upload = ghostButton("Upload files to “" + store.selectedFolder() + "”");
        add(upload); fullWidth(upload, 11);
        upload.setOnClickListener(v -> pickFiles());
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
        c2.addView(toggleRow("Auto backup camera photos & videos", store.autoBackup(),
                v -> setAutoBackup(v)));
        c2.addView(toggleRow("Wi-Fi only (never use mobile data)", store.wifiOnly(), v -> {
            store.setWifiOnly(v);
            BackupJob.schedule(this, store);
        }));
        Button now = ghostButton("Back up new camera files now");
        c2.addView(now); fullWidth(now, 12);
        now.setOnClickListener(v -> backupNow());
        add(c2); fullWidth(c2, 0); space(14);

        add(tv("STORAGE", 11, MUTED, true)); space(8);
        LinearLayout c3 = card();
        c3.addView(tv("Private Telegram channel: TELEVAULT", 14, TEXT, false));
        TextView st = tv("Both accounts share this one channel. Files are uploaded as documents, "
                + "so original quality is kept. One file can be up to 2 GB.", 12, MUTED, false);
        st.setPadding(0, dp(6), 0, 0);
        c3.addView(st);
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

        Button logout = ghostButton("Log out Account " + store.activeSlot());
        add(logout); fullWidth(logout, 0);
        logout.setOnClickListener(v -> confirmLogout());
        space(16);
        add(tv("TELEVAULT · Version 1.0", 12, MUTED, false));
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
        if (on) requestMediaPermissions();
        BackupJob.schedule(this, store);
        toast(on ? "Auto backup is on" + (store.wifiOnly() ? " (Wi-Fi only)." : ".")
                : "Auto backup is off.");
        render();
    }

    void backupNow() {
        if (td == null || td.chatId == 0) { toast("Wait until the vault is ready."); return; }
        if (store.wifiOnly() && !AutoBackup.isUnmetered(this)) {
            toast("Wi-Fi only is on and this connection is metered, so nothing was uploaded.");
            return;
        }
        requestMediaPermissions();
        toast("Checking camera files…");
        new Thread(() -> {
            int n = AutoBackup.queueNewMedia(this, store, uploader, 100);
            runOnUiThread(() -> {
                if (n == 0) toast("No new camera files to back up.");
                else { screen = "home"; render(); uploader.start(); }
            });
        }).start();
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
                File copy = new File(dir, System.currentTimeMillis() + "-" + new File(p.name).getName());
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
