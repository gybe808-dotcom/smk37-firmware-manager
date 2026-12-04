// SPDX-License-Identifier: GPL-3.0-only
package org.smk37.fwmanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.smk37.fwmanager.core.Backup;
import org.smk37.fwmanager.core.Catalog;
import org.smk37.fwmanager.core.Fwsc;
import org.smk37.fwmanager.core.InstallException;
import org.smk37.fwmanager.core.Proto;
import org.smk37.fwmanager.core.Updater;

import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int PICK = 1, EXPORT = 2;
    private static final int M_RESUME = 1, M_ALLOW = 2, M_UPDATE = 3, M_LOG = 4, M_ABOUT = 5, M_BACKUP = 6;

    /** One row of the list: a catalog package, a file of the user's own, or a backup. */
    private static final class Item {
        final Catalog.Entry entry; final Catalog.Variant variant;   // catalog
        final FirmwareLibrary.Entry file;                            // my files
        final BackupStore.Entry backup;                              // backups
        Item(Catalog.Entry e, Catalog.Variant v) { entry = e; variant = v; file = null; backup = null; }
        Item(FirmwareLibrary.Entry f) { entry = null; variant = null; file = f; backup = null; }
        Item(BackupStore.Entry b) { entry = null; variant = null; file = null; backup = b; }
        String title() {
            if (entry != null) return entry.name;
            if (backup != null) return backup.firmware.isEmpty() ? backup.name() : backup.firmware;
            return file.file.getName().replaceFirst("(?i)\\.fwsc$", "");
        }
        String key() { return entry != null ? "c:" + entry.id : backup != null ? "b:" + backup.bin.getName() : "f:" + file.file.getName(); }
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private AndroidMidiBus bus;
    private FirmwareLibrary lib;
    private CatalogStore store;
    private BackupStore backups;
    private BackupStore.Entry pendingExport;
    private SharedPreferences prefs;
    private final List<Item> items = new ArrayList<>();
    private boolean catalogMode = true, backupsTab = false, allowOther = false;
    private volatile boolean busy = false;
    private Proto.Identity lastId;
    private String model;            // the site's model key: elite, pro, mke, fm1
    private String selectedKey;      // the selected row (Item.key)
    private final StringBuilder log = new StringBuilder();

    private TextView kbDot, kbTitle, kbSub, btnCheck, btnModel, tabCatalog, tabFiles, tabBackups, listInfo, listAction;
    private TextView selTitle, selSub, btnInstall, stepText, allowNote, btnMenu;
    private ListView list;
    private RowAdapter adapter;
    private ProgressBar progress;
    private LinearLayout idlePanel, busyPanel;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        bus = new AndroidMidiBus(this);
        lib = new FirmwareLibrary(this);
        store = new CatalogStore(this);
        backups = new BackupStore(this);
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        model = prefs.getString("model", "elite");
        edgeToEdge();
        buildUi();
        try { store.load(); } catch (Exception e) { log("catalog: " + e.getMessage()); }
        showMode(true);
        if (store.catalog() == null) ui.post(this::refreshCatalog);   // first launch: fetch genkigenki's catalog
        if (!bus.available()) setKeyboard(Ui.BAD, "No MIDI support", "This phone doesn't have Android's MIDI service.");
        handleIncoming(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) { super.onNewIntent(intent); handleIncoming(intent); }

    private int dp(float v) { return Ui.dp(this, v); }

    // ---- layout ---------------------------------------------------------------------------------------------

    /** Draw behind the status and navigation bars on every Android version, and pad by their size. */
    @SuppressWarnings("deprecation")
    private void edgeToEdge() {
        Window w = getWindow();
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 30) w.setDecorFitsSystemWindows(false);
        else w.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    @SuppressWarnings("deprecation")
    private void padForBars(View root, View bottom) {
        root.setOnApplyWindowInsetsListener((v, ins) -> {
            int l, t, r, bt;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets i = ins.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                l = i.left; t = i.top; r = i.right; bt = i.bottom;
            } else {
                l = ins.getSystemWindowInsetLeft(); t = ins.getSystemWindowInsetTop(); r = ins.getSystemWindowInsetRight(); bt = ins.getSystemWindowInsetBottom();
            }
            v.setPadding(l, t, r, 0);
            bottom.setPadding(dp(16), dp(14), dp(16), bt + dp(14));
            return ins;
        });
    }

    private void buildUi() {
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Ui.BG);

        // header
        LinearLayout head = Ui.row(this);
        head.setPadding(dp(20), dp(14), dp(8), dp(6));
        TextView title = Ui.text(this, "SMK-37 Firmware", 24, Ui.TEXT, true);
        head.addView(title, Ui.weight(1));
        btnMenu = Ui.text(this, "⋮", 26, Ui.TEXT2, true);
        btnMenu.setGravity(Gravity.CENTER);
        btnMenu.setBackground(Ui.touchable(this, 0x00000000, 22, 0, 0));
        btnMenu.setClickable(true);
        btnMenu.setOnClickListener(v -> showMenu());
        head.addView(btnMenu, new LinearLayout.LayoutParams(dp(44), dp(44)));
        root.addView(head, Ui.fill());

        // keyboard card
        LinearLayout card = Ui.column(this);
        card.setBackground(Ui.round(this, Ui.SURFACE, 18, Ui.LINE, 1));
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout kb = Ui.row(this);
        kbDot = Ui.text(this, "●", 14, Ui.TEXT3, false);
        kb.addView(kbDot, Ui.margins(this, Ui.wrap(), 0, 0, 10, 0));
        LinearLayout kbText = Ui.column(this);
        kbTitle = Ui.oneLine(Ui.text(this, "No keyboard checked yet", 16, Ui.TEXT, true));
        kbSub = Ui.text(this, "Connect it with a USB-C OTG cable, then tap Check.", 13, Ui.TEXT2, false);
        kbText.addView(kbTitle); kbText.addView(kbSub);
        kb.addView(kbText, Ui.weight(1));
        card.addView(kb, Ui.fill());
        LinearLayout kbBtns = Ui.row(this);
        btnCheck = Ui.button(this, "Check keyboard");
        btnCheck.setOnClickListener(v -> check());
        btnModel = Ui.button(this, "");
        btnModel.setOnClickListener(v -> pickModel());
        kbBtns.addView(btnCheck, Ui.weight(1));
        kbBtns.addView(Ui.space(this, 10, 1));
        kbBtns.addView(btnModel, Ui.weight(1));
        card.addView(kbBtns, Ui.margins(this, Ui.fill(), 0, 12, 0, 0));
        root.addView(card, Ui.margins(this, Ui.fill(), 16, 4, 16, 0));
        updateModelButton();

        // segmented tabs
        LinearLayout seg = Ui.row(this);
        seg.setBackground(Ui.round(this, Ui.SURFACE, 14, Ui.LINE, 1));
        seg.setPadding(dp(4), dp(4), dp(4), dp(4));
        tabCatalog = segment("Catalog");
        tabFiles = segment("My files");
        tabBackups = segment("Backups");
        tabCatalog.setOnClickListener(v -> { if (!busy) showMode(true); });
        tabFiles.setOnClickListener(v -> { if (!busy) showMode(false); });
        tabBackups.setOnClickListener(v -> { if (!busy) showBackups(); });
        seg.addView(tabCatalog, Ui.weight(1));
        seg.addView(tabFiles, Ui.weight(1));
        seg.addView(tabBackups, Ui.weight(1));
        root.addView(seg, Ui.margins(this, Ui.fill(), 16, 14, 16, 0));

        // list header: count + action
        LinearLayout lh = Ui.row(this);
        listInfo = Ui.oneLine(Ui.text(this, "", 12.5f, Ui.TEXT3, false));   // always one line: the list never moves
        lh.addView(listInfo, Ui.weight(1));
        listAction = Ui.link(this, "");
        listAction.setOnClickListener(v -> { if (busy) return; if (backupsTab) backupHelp(); else if (catalogMode) refreshCatalog(); else pick(); });
        lh.addView(listAction, Ui.wrap());
        root.addView(lh, Ui.margins(this, Ui.fill(), 20, 6, 10, 2));

        // the list
        list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        list.setClipToPadding(false);
        list.setPadding(dp(16), 0, dp(16), dp(8));
        list.setVerticalScrollBarEnabled(false);
        list.setItemsCanFocus(false);
        list.setFocusable(false);           // a focused row never scrolls anything into view by itself
        adapter = new RowAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> {
            if (busy) return;
            Item it = items.get(pos);
            if (it.key().equals(selectedKey)) { showDetails(it); return; }   // a second tap: the details
            selectedKey = it.key();
            adapter.notifyDataSetChanged();
            updateSelection();
        });
        list.setOnItemLongClickListener((p, v, pos, id) -> { showDetails(items.get(pos)); return true; });
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // bottom panel: the selection and Install, or the progress while busy
        LinearLayout bottom = Ui.column(this);
        GradientDrawable panel = new GradientDrawable();
        panel.setColor(Ui.SURFACE);
        float r = dp(22);
        panel.setCornerRadii(new float[]{ r, r, r, r, 0, 0, 0, 0 });
        bottom.setBackground(panel);
        bottom.setElevation(dp(8));

        idlePanel = Ui.column(this);
        LinearLayout selRow = Ui.row(this);
        LinearLayout selText = Ui.column(this);
        selTitle = Ui.oneLine(Ui.text(this, "", 16, Ui.TEXT, true));
        selSub = Ui.oneLine(Ui.text(this, "", 12.5f, Ui.TEXT2, false));
        selText.addView(selTitle); selText.addView(selSub);
        selRow.addView(selText, Ui.weight(1));
        TextView details = Ui.link(this, "Details");
        details.setOnClickListener(v -> { Item it = selected(); if (it != null) showDetails(it); });
        selRow.addView(details, Ui.wrap());
        idlePanel.addView(selRow, Ui.fill());
        allowNote = Ui.text(this, "⚠  Other update modes allowed (⋮ menu to turn off)", 12, Ui.WARN, false);
        allowNote.setVisibility(View.GONE);
        idlePanel.addView(allowNote, Ui.margins(this, Ui.fill(), 0, 6, 0, 0));
        btnInstall = Ui.primaryButton(this, "Install");
        btnInstall.setOnClickListener(v -> { if (backupsTab) confirmBackup(); else startInstall(false); });
        idlePanel.addView(btnInstall, Ui.margins(this, Ui.fill(), 0, 12, 0, 0));
        bottom.addView(idlePanel, Ui.fill());

        busyPanel = Ui.column(this);
        stepText = Ui.text(this, "", 14, Ui.TEXT, true);
        stepText.setMaxLines(2);
        busyPanel.addView(stepText, Ui.fill());
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        progress.setProgressTintList(ColorStateList.valueOf(Ui.ACCENT));
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(Ui.LINE));
        busyPanel.addView(progress, Ui.margins(this, Ui.fill(), 0, 10, 0, 4));
        LinearLayout busyRow = Ui.row(this);
        TextView keep = Ui.text(this, "Keep the cable connected and the app open.", 12, Ui.TEXT2, false);
        busyRow.addView(keep, Ui.weight(1));
        TextView showLog = Ui.link(this, "Show log");
        showLog.setOnClickListener(v -> showLog());
        busyRow.addView(showLog, Ui.wrap());
        busyPanel.addView(busyRow, Ui.fill());
        busyPanel.setVisibility(View.GONE);
        bottom.addView(busyPanel, Ui.fill());

        root.addView(bottom, Ui.fill());
        padForBars(root, bottom);
        setContentView(root);
    }

    private TextView segment(String s) {
        TextView t = Ui.text(this, s, 14, Ui.TEXT2, true);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(38));
        t.setClickable(true);
        return t;
    }

    private void styleTabs() {
        for (TextView t : new TextView[]{ tabCatalog, tabFiles, tabBackups }) {
            boolean on = backupsTab ? t == tabBackups : catalogMode ? t == tabCatalog : t == tabFiles;
            t.setTextColor(on ? Ui.ACCENT : Ui.TEXT2);
            t.setBackground(on ? Ui.round(this, Ui.ACCENT_DIM, 11, 0, 0) : Ui.touchable(this, 0x00000000, 11, 0, 0));
        }
    }

    // ---- the rows -------------------------------------------------------------------------------------------

    private final class RowAdapter extends BaseAdapter {
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int i) { return items.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int pos, View convert, ViewGroup parent) {
            Item it = items.get(pos);
            boolean sel = it.key().equals(selectedKey);
            LinearLayout outer = new LinearLayout(MainActivity.this);
            outer.setPadding(0, dp(5), 0, dp(5));
            LinearLayout card = Ui.column(MainActivity.this);
            card.setBackground(Ui.round(MainActivity.this, sel ? Ui.SURFACE2 : Ui.SURFACE, 16, sel ? Ui.ACCENT : Ui.LINE, sel ? 2 : 1));
            card.setPadding(dp(16), dp(13), dp(16), dp(14));

            LinearLayout top = Ui.row(MainActivity.this);
            TextView name = Ui.oneLine(Ui.text(MainActivity.this, it.title(), 16, Ui.TEXT, true));
            top.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            String ver = it.entry != null ? "v" + it.entry.version : it.backup != null ? backupDate(it.backup) : it.file.pkg != null ? it.file.pkg.product : "";
            if (!ver.isEmpty()) top.addView(Ui.oneLine(Ui.text(MainActivity.this, ver, 12.5f, Ui.TEXT3, false)), Ui.margins(MainActivity.this, Ui.wrap(), 10, 0, 0, 0));
            card.addView(top, Ui.fill());

            String desc = it.entry != null ? it.entry.description
                    : it.backup != null ? "Firmware, patches and settings" + (it.backup.unitId.isEmpty() ? "" : " · unit " + it.backup.unitId.substring(0, Math.min(8, it.backup.unitId.length())))
                    : it.file.pkg == null ? "Not usable: " + it.file.error
                    : it.file.pkg.isOfficial() ? "Official M-Vave firmware" : it.file.pkg.isFm1() ? "FM-1 firmware" : "Custom firmware";
            if (!desc.isEmpty()) {
                TextView d = Ui.text(MainActivity.this, desc, 13.5f, Ui.TEXT2, false);
                d.setMaxLines(2); d.setEllipsize(TextUtils.TruncateAt.END);
                d.setLineSpacing(0, 1.1f);
                card.addView(d, Ui.margins(MainActivity.this, Ui.fill(), 0, 4, 0, 0));
            }

            LinearLayout badges = Ui.row(MainActivity.this);
            List<TextView> bs = new ArrayList<>();
            if (it.entry != null) {
                CatalogStore.Where w = store.where(it.variant);
                bs.add(w == CatalogStore.Where.INCLUDED ? Ui.chip(MainActivity.this, "Included", Ui.ACCENT)
                        : w == CatalogStore.Where.DOWNLOADED ? Ui.chip(MainActivity.this, "Downloaded", Ui.GOOD)
                        : Ui.chip(MainActivity.this, "Download", Ui.TEXT2));
                if (!it.entry.tag.isEmpty()) bs.add(Ui.chip(MainActivity.this, it.entry.tag, Ui.TEXT3));
                if (it.entry.warn != null) bs.add(Ui.chip(MainActivity.this, "⚠ Read first", Ui.WARN));
            } else if (it.backup != null) {
                bs.add(it.backup.complete() && !it.backup.crc.isEmpty() ? Ui.chip(MainActivity.this, "✓ Verified", Ui.GOOD) : Ui.chip(MainActivity.this, "Incomplete", Ui.BAD));
                bs.add(Ui.chip(MainActivity.this, (it.backup.size / 1024) + " KB", Ui.TEXT3));
                if (it.backup.loader.contains("MIDI mode")) bs.add(Ui.chip(MainActivity.this, "MIDI mode", Ui.TEXT3));
            } else if (it.file.pkg != null) {
                Fwsc.Package p = it.file.pkg;
                bs.add(p.filesOk ? Ui.chip(MainActivity.this, "✓ Checksums OK", Ui.GOOD) : Ui.chip(MainActivity.this, "✗ Damaged", Ui.BAD));
                if (p.mvaveStyleCustom()) bs.add(Ui.chip(MainActivity.this, "M-Vave layout", Ui.WARN));
                bs.add(Ui.chip(MainActivity.this, (p.size / 1024) + " KB", Ui.TEXT3));
            }
            for (int i = 0; i < bs.size(); i++) badges.addView(bs.get(i), Ui.margins(MainActivity.this, Ui.wrap(), 0, 0, 6, 0));
            if (!bs.isEmpty()) card.addView(badges, Ui.margins(MainActivity.this, Ui.fill(), 0, 10, 0, 0));

            outer.addView(card, Ui.fill());
            return outer;
        }
    }

    private void showMode(boolean catalog) {
        catalogMode = catalog;
        backupsTab = false;
        styleTabs();
        listAction.setText(catalog ? "Update" : "+ Import");
        btnInstall.setText("Install");
        items.clear();
        if (catalog) {
            Catalog c = store.catalog();
            if (c != null) for (Catalog.Entry e : c.entries) {
                Catalog.Variant v = e.variants.get(model);
                if (v != null) items.add(new Item(e, v));
            }
            String src = c == null ? "not downloaded yet: tap Update" : store.fromSite()
                    ? "updated " + DateFormat.getDateInstance(DateFormat.MEDIUM).format(new Date(store.pageDate()))
                    : "included snapshot";
            listInfo.setText(c == null ? "genkigenki's catalog · " + src : items.size() + " for the " + shortModel() + " · genkigenki · " + src);
        } else {
            for (FirmwareLibrary.Entry e : lib.list()) items.add(new Item(e));
            listInfo.setText(items.isEmpty() ? "Your own .fwsc files" : items.size() + (items.size() == 1 ? " file" : " files") + " · your own .fwsc files");
        }
        if (selected() == null) selectedKey = null;
        adapter.notifyDataSetChanged();
        list.setSelection(0);              // each tab starts at its top
        updateSelection();
    }

    private void showBackups() {
        catalogMode = false;
        backupsTab = true;
        styleTabs();
        listAction.setText("How it works");
        btnInstall.setText("Back up keyboard");
        items.clear();
        for (BackupStore.Entry e : backups.list()) items.add(new Item(e));
        listInfo.setText(items.isEmpty() ? "No backups yet" : items.size() + (items.size() == 1 ? " backup" : " backups") + " · newest first");
        if (selected() == null) selectedKey = null;
        adapter.notifyDataSetChanged();
        list.setSelection(0);
        updateSelection();
    }

    private static String backupDate(BackupStore.Entry b) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(\\d{4})(\\d{2})(\\d{2})-(\\d{2})(\\d{2})").matcher(b.saved);
        if (m.find()) return m.group(1) + "-" + m.group(2) + "-" + m.group(3) + " " + m.group(4) + ":" + m.group(5);
        return DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(b.modified));
    }

    private Item selected() {
        if (selectedKey == null) return null;
        for (Item it : items) if (it.key().equals(selectedKey)) return it;
        return null;
    }

    private void updateSelection() {
        Item it = selected();
        allowNote.setVisibility(allowOther && !backupsTab ? View.VISIBLE : View.GONE);
        if (backupsTab) {
            selTitle.setText(it != null ? it.title() + "  ·  " + backupDate(it.backup) : "Back up this keyboard");
            selSub.setText(it != null ? "Tap Details to save a copy or remove it" : "The whole flash: firmware, patches and settings");
            btnInstall.setAlpha(busy ? 0.4f : 1f);
            btnInstall.setEnabled(!busy);
            return;
        }
        if (it == null) {
            selTitle.setText(items.isEmpty() && !catalogMode ? "No files yet" : "Choose a firmware");
            selSub.setText(items.isEmpty() && !catalogMode ? "Tap + Import to add a .fwsc file" : "Tap one in the list");
        } else {
            selTitle.setText(it.title() + (it.entry != null ? "  " + it.entry.version : ""));
            selSub.setText(it.entry != null ? it.variant.product + (store.where(it.variant) == CatalogStore.Where.ONLINE ? " · downloads first" : "")
                    : it.file.pkg != null ? it.file.pkg.product : "not usable");
        }
        btnInstall.setAlpha(it == null || busy ? 0.4f : 1f);
        btnInstall.setEnabled(it != null && !busy);
    }

    private void setBusy(boolean b) {
        busy = b;
        idlePanel.setVisibility(b ? View.GONE : View.VISIBLE);
        busyPanel.setVisibility(b ? View.VISIBLE : View.GONE);
        for (TextView t : new TextView[]{ btnCheck, btnModel, listAction, btnMenu, tabCatalog, tabFiles, tabBackups }) { t.setEnabled(!b); t.setAlpha(b ? 0.45f : 1f); }
        if (b) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        updateSelection();
    }

    private void setKeyboard(int dot, String title, String sub) {
        kbDot.setTextColor(dot);
        kbTitle.setText(title);
        kbSub.setText(sub);
    }

    // ---- menu, dialogs, log -----------------------------------------------------------------------------------

    private AlertDialog.Builder dialog() { return new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert); }

    private void alert(String title, String msg) {
        ui.post(() -> dialog().setTitle(title).setMessage(msg).setPositiveButton("OK", null).show());
    }

    private void showMenu() {
        PopupMenu pm = new PopupMenu(this, btnMenu);
        Menu m = pm.getMenu();
        m.add(0, M_RESUME, 0, "Resume an interrupted update");
        m.add(0, M_ALLOW, 1, "Allow other update modes").setCheckable(true).setChecked(allowOther);
        m.add(0, M_UPDATE, 2, "Update catalog from genkigenki's site");
        m.add(0, M_BACKUP, 2, "Back up keyboard");
        m.add(0, M_LOG, 3, "Show log");
        m.add(0, M_ABOUT, 4, "About");
        pm.setOnMenuItemClickListener(this::onMenu);
        pm.show();
    }

    private boolean onMenu(MenuItem mi) {
        switch (mi.getItemId()) {
            case M_RESUME: startInstall(true); return true;
            case M_ALLOW:
                if (allowOther) { allowOther = false; updateSelection(); }
                else dialog().setTitle("Allow other update modes?")
                        .setMessage("Needed for packages built in M-Vave's own layout, like Baud Girl's SMK-37+VA: they bring an update mode genkigenki's rules don't accept.\n\nWith this on, the app also writes to update modes it doesn't know. Only use packages made for your keyboard. It stays on until you close the app.")
                        .setPositiveButton("Allow", (d, w) -> { allowOther = true; updateSelection(); })
                        .setNegativeButton("Cancel", null).show();
                return true;
            case M_UPDATE: refreshCatalog(); return true;
            case M_BACKUP: showBackups(); confirmBackup(); return true;
            case M_LOG: showLog(); return true;
            case M_ABOUT:
                alert("SMK-37 Firmware Manager", "Installs firmware on the M-Vave SMK-37 Pro / Elite, MKE-P37, Starrykey 37 Play and FM-1 over USB.\n\n"
                        + "Flashing code ported from the Felucca / SLOOP installer (Leo Kuroshita, GPL-3.0) as used on genkigenki's SMK37 site. "
                        + "Backups: ported from M-Flasher for the web, with m-bootloader's helper (Julius Vitkauskas, MIT License). "
                        + "Catalog firmwares belong to their authors, under their own licenses.\n\nUnofficial and experimental. Use at your own risk.\n\nLicense: GPL-3.0-only");
                return true;
        }
        return false;
    }

    private void log(String s) {
        String line = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + "  " + s + "\n";
        ui.post(() -> log.append(line));
    }

    private void showLog() {
        TextView t = Ui.text(this, log.length() == 0 ? "Nothing yet." : log.toString(), 11.5f, Ui.TEXT2, false);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextIsSelectable(true);
        t.setPadding(dp(20), dp(8), dp(20), dp(8));
        ScrollView sv = new ScrollView(this);
        sv.addView(t);
        sv.post(() -> sv.fullScroll(View.FOCUS_DOWN));
        dialog().setTitle("Log").setView(sv)
                .setPositiveButton("Close", null)
                .setNeutralButton("Copy", (d, w) -> {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(ClipData.newPlainText("SMK-37 log", log.toString()));
                    Toast.makeText(this, "Log copied", Toast.LENGTH_SHORT).show();
                }).show();
    }

    // ---- keyboard model -------------------------------------------------------------------------------------

    private int modelIndex() { for (int i = 0; i < Catalog.MODELS.length; i++) if (Catalog.MODELS[i].equals(model)) return i; return 0; }
    private String shortModel() { return Catalog.MODEL_NAMES[modelIndex()].replace(" / Starrykey 37 Play", ""); }
    private void updateModelButton() { btnModel.setText(shortModel() + "  ▾"); }

    private void setModel(String m) {
        model = m;
        prefs.edit().putString("model", m).apply();
        updateModelButton();
        if (catalogMode) showMode(true);
    }

    private void pickModel() {
        dialog().setTitle("Which keyboard is it?")
                .setSingleChoiceItems(Catalog.MODEL_NAMES, modelIndex(), (d, w) -> { setModel(Catalog.MODELS[w]); d.dismiss(); })
                .setNegativeButton("Cancel", null).show();
    }

    // ---- details, import, remove --------------------------------------------------------------------------------

    private void showDetails(Item it) {
        if (it.backup != null) { showBackupDetails(it); return; }
        StringBuilder m = new StringBuilder();
        if (it.entry != null) {
            Catalog.Entry e = it.entry; Catalog.Variant v = it.variant;
            if (e.warn != null) m.append("⚠ ").append(e.warn).append("\n\n");
            if (!e.description.isEmpty()) m.append(e.description).append("\n\n");
            for (String f : e.features) m.append("•  ").append(f).append("\n");
            if (!e.features.isEmpty()) m.append("\n");
            if (!e.tag.isEmpty()) m.append("Status: ").append(e.tag).append("\n");
            if (!e.source.isEmpty()) m.append("Source: ").append(e.source).append("\n");
            m.append("Identity: ").append(v.product).append("\nSize: ").append(v.size / 1024).append(" KB")
                    .append("\nFile: ").append(v.fileName()).append("\nSHA-256: ").append(v.sha256);
        } else if (it.file.pkg == null) {
            m.append(it.file.error);
        } else {
            Fwsc.Package p = it.file.pkg;
            if (p.mvaveStyleCustom()) m.append("Built in M-Vave's own layout: it brings an M-Vave-style update mode, so installing it needs \"Allow other update modes\" (the app offers it when you install).\n\n");
            m.append("Identity: ").append(p.product).append("\nModel: ").append(p.model).append("\nVersion: ").append(p.version)
                    .append("\nSize: ").append(p.size).append(" bytes\nFiles inside: ").append(p.fileCount).append("\nInterleave blocks: ").append(p.blocks)
                    .append("\nChecksums: ").append(p.filesOk ? "OK" : "DO NOT MATCH (damaged)").append("\nSHA-256: ").append(p.sha256);
        }
        AlertDialog.Builder d = dialog().setTitle(it.title() + (it.entry != null ? "  " + it.entry.version : "")).setMessage(m.toString()).setPositiveButton("Close", null);
        if (it.file != null) d.setNegativeButton("Remove", (x, w) -> confirmRemove(it));
        d.show();
    }

    private void confirmRemove(Item it) {
        dialog().setTitle("Remove " + it.title() + "?")
                .setMessage("This only removes the file from the app. The keyboard is not touched.")
                .setPositiveButton("Remove", (d, w) -> { lib.delete(it.file); if (it.key().equals(selectedKey)) selectedKey = null; showMode(false); })
                .setNegativeButton("Cancel", null).show();
    }

    private void refreshCatalog() {
        if (busy) return;
        setBusy(true);
        progress.setIndeterminate(true);
        stepText.setText("Fetching genkigenki's catalog…");
        worker.execute(() -> {
            try {
                int before = store.catalog() == null ? 0 : store.catalog().entries.size();
                Catalog c = store.refresh();
                log("catalog updated from " + Catalog.SITE + ": " + c.entries.size() + " firmwares (was " + before + ")");
                ui.post(() -> { showMode(true); Toast.makeText(this, "Catalog updated", Toast.LENGTH_SHORT).show(); });
            } catch (Exception e) {
                log("catalog update failed: " + e.getMessage());
                alert(store.catalog() == null ? "Catalog not downloaded" : "Catalog not updated", "Could not read genkigenki's site (" + e.getMessage() + ")."
                        + (store.catalog() == null ? " Check the internet connection, then tap Update. Your own files in My files work without it." : " The current catalog stays."));
            } finally { ui.post(() -> { progress.setIndeterminate(false); setBusy(false); }); }
        });
    }

    private void pick() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(i, PICK);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == EXPORT) {
            BackupStore.Entry e = pendingExport;
            pendingExport = null;
            if (res != RESULT_OK || data == null || data.getData() == null || e == null) return;
            try {
                backups.export(e, data.getData());
                log("saved a copy of " + e.bin.getName());
                Toast.makeText(this, "Copy saved", Toast.LENGTH_SHORT).show();
            } catch (Exception ex) {
                alert("Not saved", "The copy couldn't be written there (" + ex.getMessage() + "). The backup is still in the app.");
            }
            return;
        }
        if (req != PICK || res != RESULT_OK || data == null) return;
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
        else if (data.getData() != null) uris.add(data.getData());
        importAll(uris);
    }

    private void handleIncoming(Intent intent) {
        if (intent == null) return;
        Uri u = null;
        if (Intent.ACTION_VIEW.equals(intent.getAction())) u = intent.getData();
        else if (Intent.ACTION_SEND.equals(intent.getAction())) u = intent.getParcelableExtra(Intent.EXTRA_STREAM);
        if (u != null) { List<Uri> l = new ArrayList<>(); l.add(u); importAll(l); }
    }

    private void importAll(List<Uri> uris) {
        String last = null;
        for (Uri u : uris) {
            try {
                FirmwareLibrary.Entry e = lib.importUri(u);
                last = "f:" + e.file.getName();
                log("imported " + e.file.getName() + ": " + e.pkg.product + (e.pkg.filesOk ? "" : " (DAMAGED: checksums do not match)"));
            } catch (Exception ex) {
                log("import failed: " + ex.getMessage());
                alert("Not imported", "This file is not a firmware package the keyboard can take:\n\n" + ex.getMessage());
            }
        }
        if (last != null) selectedKey = last;
        showMode(false);
    }

    // ---- keyboard -----------------------------------------------------------------------------------------------

    private Updater updater() {
        return new Updater(bus, new Updater.Listener() {
            @Override public void step(String step, long n, String detail) { ui.post(() -> showStep(step, n, detail)); }
            @Override public void log(String line) { MainActivity.this.log(line); }
        });
    }

    private Updater.Options options(boolean allow) {
        Updater.Options o = new Updater.Options();
        o.allowOtherLoader = allow;
        return o;
    }

    private void showStep(String step, long n, String detail) {
        switch (step) {
            case "start":   progress.setProgress(0); stepText.setText("Starting…"); break;
            case "verify":  stepText.setText("Step 1 of 2 · the keyboard checks the package"); break;
            case "loader":  stepText.setText("The keyboard restarts into update mode…"); break;
            case "wait":    stepText.setText("Waiting for update mode… " + n + " s"); break;
            case "noreq":   stepText.setText("Waiting for the keyboard to ask for data… " + n + " s"); break;
            case "write": {
                long total = Math.max(1, Long.parseLong(detail));
                int pct = (int) Math.min(100, n * 100 / total);
                progress.setProgress((int) Math.min(1000, n * 1000 / total));
                stepText.setText("Step 2 of 2 · writing " + pct + "%");
                break;
            }
            case "written": progress.setProgress(1000); stepText.setText("Written. The keyboard restarts…"); break;
            case "reboot":  stepText.setText("The keyboard restarts…"); break;
            case "back":    stepText.setText("Waiting for the keyboard to come back… " + n + " s"); break;
            case "done":    stepText.setText("Done: " + detail); break;
            default:        stepText.setText(step);
        }
    }

    private void check() {
        if (busy) return;
        setKeyboard(Ui.TEXT3, "Looking for the keyboard…", "");
        btnCheck.setEnabled(false); btnCheck.setAlpha(0.45f);
        final Updater.Options o = options(false);
        worker.execute(() -> {
            try {
                Proto.Identity id = updater().identify(o);
                lastId = id;
                String key = Catalog.modelKey(id);
                ui.post(() -> {
                    if (id == null) setKeyboard(Ui.BAD, "No keyboard found", "Check the cable and OTG adapter, and close other apps or Chrome tabs using it.");
                    else if (id.isLoader()) setKeyboard(Ui.WARN, "In update mode · " + id.text, "An update was interrupted: choose the same firmware, then ⋮ → Resume.");
                    else setKeyboard(Ui.GOOD, id.text, describeRunning(id) + (key == null ? " · check the model is right" : ""));
                    if (key != null && !key.equals(model)) setModel(key);
                });
            } catch (InterruptedException ignored) {
            } finally { ui.post(() -> { btnCheck.setEnabled(true); btnCheck.setAlpha(1f); }); }
        });
    }

    private static String describeRunning(Proto.Identity id) {
        if (Proto.otherSmk(id)) return "Has its own updater: use that one to leave it";
        if (Proto.oldStock(id)) return "M-Vave firmware older than V016: update with M-Vave's updater first";
        if (id.text.matches("^.+_0\\d\\d$")) return "Official M-Vave firmware";
        return "Custom firmware";
    }

    /** Resolves the selection to a package (downloading a catalog package if needed), then asks to confirm. */
    private void startInstall(boolean resume) {
        if (busy) return;
        Item it = selected();
        if (it == null) { Toast.makeText(this, resume ? "First choose the firmware the update was writing" : "Choose a firmware first", Toast.LENGTH_SHORT).show(); return; }
        if (it.file != null) {
            if (it.file.pkg == null) { alert("Not usable", it.file.error); return; }
            confirmInstall(it, it.file.pkg, resume);
            return;
        }
        setBusy(true);
        stepText.setText("Preparing " + it.title() + "…");
        progress.setProgress(0);
        worker.execute(() -> {
            try {
                byte[] b = store.bytes(it.variant);
                if (b == null) {
                    log("downloading " + it.variant.url());
                    b = store.download(it.variant, (d, t) -> ui.post(() -> {
                        stepText.setText("Downloading " + it.title() + "… " + d / 1024 + " KB");
                        if (t > 0) progress.setProgress((int) (d * 1000 / t));
                    }));
                    log("downloaded and verified " + it.variant.fileName());
                }
                Fwsc.Package p = Fwsc.parse(b);
                ui.post(() -> { setBusy(false); adapter.notifyDataSetChanged(); confirmInstall(it, p, resume); });
            } catch (Exception e) {
                log("cannot get " + it.variant.fileName() + ": " + e.getMessage());
                alert("Package not available", e.getMessage() + "\n\nIt needs the internet once to download.");
                ui.post(() -> setBusy(false));
            }
        });
    }

    private void confirmInstall(Item it, Fwsc.Package pkg, boolean resume) {
        if (!pkg.filesOk) { alert("Damaged package", "This file's checksums don't match, so it isn't sent to the keyboard."); return; }
        if (lastId != null && !Proto.sameKeyboard(lastId.model, pkg.model)) {
            alert("Wrong device", "This package is for " + pkg.model + ", the keyboard is " + lastId.text + ". FM-1 and SMK-37 firmwares never mix.");
            return;
        }
        StringBuilder m = new StringBuilder();
        m.append(pkg.product);
        if (lastId != null) m.append("  →  replaces ").append(lastId.text);
        m.append("\n\n");
        if (it.entry != null && it.entry.warn != null) m.append("⚠ ").append(it.entry.warn).append("\n\n");
        m.append("•  Keep the cable connected and the app open until it says Done.\n");
        m.append("•  Presets and patterns are not backed up by this app.\n");
        boolean needAllow = pkg.mvaveStyleCustom() && !allowOther;
        if (needAllow)
            m.append("•  This package is built in M-Vave's own layout and brings its own update mode. \"Allow and install\" writes to it; plain \"Install\" stops before writing when it appears.\n");
        else if (!pkg.isOfficial() && !allowOther)
            m.append("•  If the keyboard switches to an update mode the app doesn't know, it stops before writing and tells you.\n");
        if (allowOther) m.append("•  Other update modes are allowed: only use packages made for your keyboard.\n");
        m.append("\nUnofficial and experimental: use at your own risk.");
        String verb = resume ? "Resume" : "Install";
        AlertDialog.Builder d = dialog().setTitle(verb + " " + it.title() + "?").setMessage(m.toString()).setNegativeButton("Cancel", null);
        if (needAllow) {
            d.setPositiveButton("Allow and " + verb.toLowerCase(Locale.ROOT), (x, w) -> { allowOther = true; updateSelection(); run(it, pkg, resume, true); });
            d.setNeutralButton(verb, (x, w) -> run(it, pkg, resume, false));
        } else {
            d.setPositiveButton(verb, (x, w) -> run(it, pkg, resume, allowOther));
        }
        d.show();
    }

    private void run(Item it, Fwsc.Package pkg, boolean resume, boolean allow) {
        setBusy(true);
        progress.setProgress(0);
        stepText.setText("Starting…");
        final Updater.Options o = options(allow);
        log((resume ? "resume: " : "install: ") + it.title() + " (" + pkg.product + ")" + (allow ? " [other update modes allowed]" : ""));
        worker.execute(() -> {
            try {
                Updater up = updater();
                String now = resume ? up.resume(pkg, o) : up.install(pkg, o);
                log("done: the keyboard reports " + now);
                lastId = null;
                ui.post(() -> setKeyboard(Ui.GOOD, now, "Installed just now"));
                alert("Done", "The keyboard now runs " + now + ".");
            } catch (InstallException ex) {
                log("stopped (" + ex.code + "): " + ex.getMessage());
                String extra = "foreign".equals(ex.code) && !allow
                        ? "\n\nIf you trust that this package is made for your keyboard, turn on ⋮ → Allow other update modes, then ⋮ → Resume."
                        : "";
                alert(ex.written ? "Update interrupted" : "Nothing was written", ex.getMessage() + extra);
            } catch (InterruptedException ignored) {
            } catch (RuntimeException ex) {
                log("error: " + ex);
                alert("Error", ex.toString());
            } finally { ui.post(() -> setBusy(false)); }
        });
    }

    // ---- backups --------------------------------------------------------------------------------------------

    private String appVersion() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Exception e) { return "?"; }
    }

    private void backupHelp() {
        alert("Backups", "A backup is the keyboard's whole memory (1 MB): the firmware, your patches, patterns and settings, exactly as they are. "
                + "Restoring it brings everything back together, for example after trying another firmware.\n\n"
                + "How: the firmware can't read its own memory over MIDI, so the app sends it a small helper (about 8 KB, from m-bootloader) through its update route. "
                + "The keyboard restarts into the helper, the app reads everything and checks it against the chip's own checksum, then the keyboard goes back to its firmware. "
                + "Your firmware, patches and settings stay as they are.\n\n"
                + "With m-bootloader installed, you can also back up from its MIDI MODE (hold SEQ PLAY at power-on), even with no firmware.\n\n"
                + "Backups are saved in M-Flasher's format. To restore one, use M-Flasher (on a computer, or in Chrome at jvitkauskas.github.io/m-apps/flasher/web/). "
                + "Save copies somewhere safe: Details → Save a copy.");
    }

    private void confirmBackup() {
        if (busy) return;
        StringBuilder m = new StringBuilder();
        String id = lastId == null ? null : lastId.text;
        if (id != null) {
            String why = Backup.cannotStart(id);
            if (why != null && !id.toLowerCase(Locale.ROOT).startsWith("ota-")) { alert("Can't back up from here", "Not on this firmware: " + why); return; }
            m.append("Keyboard: ").append(id).append("\n\n");
        }
        m.append("Saves the keyboard's whole memory: firmware, patches, patterns and settings.\n\n");
        m.append("•  The keyboard takes a small helper (about 8 KB) through its update route and restarts into it. Your firmware and settings stay as they are.\n");
        m.append("•  Reading takes a few minutes. Keep the cable connected and the app open.\n");
        m.append("•  Then the keyboard goes back to its firmware by itself (or switch it off and on).\n");
        if (id != null && !Backup.routeTested(id) && Backup.cannotStart(id) == null)
            m.append("\n⚠ The helper hasn't been tried on ").append(id).append(" yet. M-Vave's firmware takes it; custom firmware may refuse it (nothing changes then).\n");
        if (id == null) m.append("\nTip: tap Check keyboard first, so the app can tell you whether this firmware takes the helper.\n");
        dialog().setTitle("Back up the keyboard?").setMessage(m.toString())
                .setPositiveButton("Back up", (d, w) -> runBackup())
                .setNegativeButton("Cancel", null).show();
    }

    private void runBackup() {
        setBusy(true);
        progress.setIndeterminate(false);
        progress.setProgress(0);
        stepText.setText("Looking for the keyboard…");
        log("backup: start");
        Backup.Listener l = new Backup.Listener() {
            @Override public void step(String step, long n, long total) { ui.post(() -> showBackupStep(step, n, total)); }
            @Override public void log(String line) { MainActivity.this.log(line); }
        };
        worker.execute(() -> {
            try {
                Backup.Result r = new Backup(bus, l, backups.packages()).run(new Backup.Options());
                BackupStore.Entry e = backups.save(r, appVersion());
                log("backup saved: " + e.bin.getName() + ", SHA-256 " + r.sha256);
                ui.post(() -> {
                    selectedKey = "b:" + e.bin.getName();
                    showBackups();
                    if (r.firmware != null) setKeyboard(Ui.GOOD, r.firmware, "Backed up just now");
                    dialog().setTitle("Backup saved")
                            .setMessage("The keyboard's whole memory (" + r.flash.length / 1024 + " KB) was read and checked against the chip's own checksum, in "
                                    + r.millis / 1000 + " s.\n\nIt's kept in the app. Save a copy somewhere safe too, like Google Drive: if the app is uninstalled, its backups go with it.")
                            .setPositiveButton("Save a copy…", (d, w) -> exportBackup(e))
                            .setNegativeButton("Later", null).show();
                });
            } catch (InstallException ex) {
                log("backup stopped (" + ex.code + "): " + ex.getMessage());
                alert("Backup not made", ex.getMessage());
            } catch (InterruptedException ignored) {
            } catch (Exception ex) {
                log("backup error: " + ex);
                alert("Backup not made", ex.toString());
            } finally { ui.post(() -> setBusy(false)); }
        });
    }

    private void showBackupStep(String step, long n, long total) {
        switch (step) {
            case "helper":
                progress.setProgress((int) (total > 0 ? n * 1000 / total : 0));
                stepText.setText("Sending the backup helper…");
                break;
            case "restart": progress.setProgress(0); stepText.setText("The keyboard restarts into the helper…"); break;
            case "wait":    stepText.setText("Waiting for the helper… " + n + " s"); break;
            case "read":
                progress.setProgress((int) (total > 0 ? n * 1000 / total : 0));
                stepText.setText("Reading the memory · " + (total > 0 ? n * 100 / total : 0) + "%");
                break;
            case "check":   stepText.setText("Checking against the chip's own checksum…"); break;
            case "back":    stepText.setText("Sending the keyboard back to its firmware… " + n + " s"); break;
            case "done":    progress.setProgress(1000); stepText.setText("Backup done"); break;
            default:        stepText.setText(step);
        }
    }

    private void showBackupDetails(Item it) {
        BackupStore.Entry b = it.backup;
        String m = "Saved: " + backupDate(b)
                + "\nFirmware: " + (b.firmware.isEmpty() ? "unknown" : b.firmware)
                + "\nSize: " + b.size + " bytes" + (b.complete() ? "" : " (not a full backup!)")
                + (b.crc.isEmpty() ? "" : "\nCRC-32: " + b.crc + " (matched the chip's)")
                + (b.unitId.isEmpty() ? "" : "\nUnit: " + b.unitId)
                + (b.loader.isEmpty() ? "" : "\nRead by: " + b.loader)
                + "\nFile: " + b.bin.getName()
                + "\n\nTo restore it, use M-Flasher (computer, or Chrome: jvitkauskas.github.io/m-apps/flasher/web/) and choose Restore a backup.";
        dialog().setTitle(it.title()).setMessage(m)
                .setPositiveButton("Save a copy…", (d, w) -> exportBackup(b))
                .setNeutralButton("Close", null)
                .setNegativeButton("Remove", (d, w) -> dialog().setTitle("Remove this backup?")
                        .setMessage("It's deleted from the app. Copies you saved elsewhere stay.")
                        .setPositiveButton("Remove", (x, y) -> { backups.delete(b); if (it.key().equals(selectedKey)) selectedKey = null; showBackups(); })
                        .setNegativeButton("Cancel", null).show())
                .show();
    }

    private void exportBackup(BackupStore.Entry e) {
        pendingExport = e;
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/octet-stream");
        i.putExtra(Intent.EXTRA_TITLE, e.bin.getName());
        startActivityForResult(i, EXPORT);
    }

    @Override public void onBackPressed() {
        if (busy) { Toast.makeText(this, "Busy: wait until it's done", Toast.LENGTH_SHORT).show(); return; }
        super.onBackPressed();
    }
}
