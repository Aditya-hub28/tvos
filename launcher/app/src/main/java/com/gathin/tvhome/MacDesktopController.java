package com.gathin.tvhome;

import android.app.ActivityManager;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextClock;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * macOS-inspired Android TV desktop environment tailored for 1280x720 (961x541dp @ 213dpi).
 *
 * Dock architecture fix: the bottom dock is a standalone fixed FrameLayout/LinearLayout anchored at
 * Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL — completely outside any RecyclerView — so D-pad focus
 * changes never scroll, shift, or reflow the dock.
 */
final class MacDesktopController {
    private static final String STOCK_PKG = "com.google.android.apps.tv.launcherx";
    private static final String STOCK_ACT = "com.google.android.apps.tv.launcherx.home.HomeActivity";
    private static final String GOOGLE_TV_TILE_KEY = "__switch_google_tv__";

    private static final class AppEntry {
        final String key;
        final String label;
        final Drawable icon;
        final Runnable launch;

        AppEntry(String key, String label, Drawable icon, Runnable launch) {
            this.key = key;
            this.label = label;
            this.icon = icon;
            this.launch = launch;
        }
    }

    private final MainActivity act;
    private final float dp;
    private final Runnable onInputs;
    private final Runnable onSettings;

    private FrameLayout root;
    private MacWorldClockView worldClock;
    private MacCalendarView calendarView;
    private TextView wifiPill;
    private TextView sysLine1;
    private TextView sysLine2;
    private TextView sysLine3;
    private TextView dockTooltip;
    private LinearLayout dockBar;
    private View dockWinSep;
    private LinearLayout dockSystemStrip;
    private final List<View> dockSlots = new ArrayList<>();
    private final List<View> dockAppDots = new ArrayList<>();
    private final List<MacDesktopStore.Item> dockPinnedItems = new ArrayList<>();
    private final List<View> dockWindowSlots = new ArrayList<>();
    private final List<View> dockSystemSlots = new ArrayList<>();
    private final List<View> menuItems = new ArrayList<>();
    private final List<View> quickButtons = new ArrayList<>();
    private final List<View> folderViews = new ArrayList<>();
    private View spotlightBtn;
    private View cardGoogleTv;
    private View cardAssistant;
    private Dialog activeDialog;
    private BroadcastReceiver tickReceiver;
    private BroadcastReceiver storageHotplugReceiver;
    private boolean storageRegistered;
    private List<MacDockModel.UsbVolume> mountedUsb = new ArrayList<>();
    private MacDesktopStore.Data desktopData;
    private MacWindowManager windowManager;
    private MacFinderWindow finderWindow;
    private FrameLayout windowLayer;
    private FrameLayout fullscreenLayer;
    private TextView spacePill;
    private boolean tickRegistered;

    MacDesktopController(MainActivity act, Runnable onInputs, Runnable onSettings) {
        this.act = act;
        this.dp = act.getResources().getDisplayMetrics().density;
        this.onInputs = onInputs;
        this.onSettings = onSettings;
    }

    private int px(float v) {
        return Math.round(v * dp);
    }

    View build() {
        desktopData = MacDesktopStore.loadOrSeed(act.getFilesDir());
        root = new FrameLayout(act);
        root.setClipChildren(false);
        root.setClipToPadding(false);

        // 1. Abstract blue/purple macOS-inspired silk wave wallpaper (cached Bitmap)
        root.addView(new MacWallpaperView(act), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 2. Top menu bar (y = 0..28dp)
        LinearLayout topBar = buildTopMenuBar();
        root.addView(topBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, px(28), Gravity.TOP));

        // 3. Top-left widgets: Monthly Calendar + 4 Analog World Clocks (y = 38..162dp)
        LinearLayout topWidgets = buildTopWidgets();
        FrameLayout.LayoutParams twLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, px(124), Gravity.TOP | Gravity.START);
        twLp.leftMargin = px(22);
        twLp.topMargin = px(38);
        root.addView(topWidgets, twLp);

        // 4. Right desktop folders (2x3 grid read from MacDesktopStore, clear of Spotlight & Dock)
        LinearLayout folders = buildDesktopFolders();
        FrameLayout.LayoutParams flLp = new FrameLayout.LayoutParams(
                px(178), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        flLp.rightMargin = px(18);
        flLp.topMargin = px(42);
        root.addView(folders, flLp);

        // 5. Center Spotlight Search bar + 4 circular quick buttons (y = 194dp)
        LinearLayout spotlightRow = buildSpotlightRow();
        FrameLayout.LayoutParams spLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, px(46), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        spLp.topMargin = px(194);
        root.addView(spotlightRow, spLp);

        // 6. Lower-left real System Info card + dual action cards (y = 266..406dp)
        LinearLayout lowerLeft = buildLowerLeftWidgets();
        FrameLayout.LayoutParams llLp = new FrameLayout.LayoutParams(
                px(258), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        llLp.leftMargin = px(22);
        llLp.topMargin = px(266);
        root.addView(lowerLeft, llLp);

        // 7. Floating dock tooltip above the dock (zero reflow!)
        dockTooltip = new TextView(act);
        dockTooltip.setTextColor(0xFFFFFFFF);
        dockTooltip.setTextSize(11.5f);
        dockTooltip.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        dockTooltip.setSingleLine(true);
        dockTooltip.setPadding(px(12), px(4), px(12), px(4));
        dockTooltip.setBackground(roundBox(0xCC1E2448, 0x55FFFFFF, 10, 1));
        dockTooltip.setAlpha(0f);
        FrameLayout.LayoutParams ttLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        ttLp.bottomMargin = px(92);
        root.addView(dockTooltip, ttLp);

        // 8. Unified floating translucent 3-section macOS Dock (Apps | Running/Minimized | Stacks/System)
        dockBar = new LinearLayout(act);
        dockBar.setOrientation(LinearLayout.HORIZONTAL);
        dockBar.setGravity(Gravity.CENTER_VERTICAL);
        dockBar.setPadding(px(10), px(6), px(10), px(6));
        dockBar.setClipChildren(false);
        dockBar.setClipToPadding(false);
        GradientDrawable dockBg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x587F8AD6, 0x3E1E2656});
        dockBg.setCornerRadius(px(20));
        dockBg.setStroke(px(1), 0x6EFFFFFF);
        dockBar.setBackground(dockBg);
        dockBar.setElevation(px(8));

        // Section A (Left): exact 12 customizable pinned apps
        LinearLayout appsStrip = buildFixedDock();
        dockBar.addView(appsStrip, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Subtle non-focusable separator before dynamic windows (shown only when windows exist)
        dockWinSep = makeDockSeparator();
        dockWinSep.setVisibility(View.GONE);
        dockBar.addView(dockWinSep);

        // Section B (Middle): dynamic running & minimized windows (bounded scroll, never overflows 720p)
        LinearLayout minInner = new LinearLayout(act);
        android.widget.HorizontalScrollView minPill = MacWindowManager.createMinimizedPill(
                act, minInner, px(MacDockModel.WIN_STRIP_MAX_W_DP));
        dockBar.addView(minPill, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, px(48)));

        // Subtle non-focusable separator before system/folder stacks
        dockBar.addView(makeDockSeparator());

        // Section C (Right): Downloads, Documents, User Folders stack, USB (hot-plug only), Trash (pending)
        dockSystemStrip = new LinearLayout(act);
        dockSystemStrip.setOrientation(LinearLayout.HORIZONTAL);
        dockSystemStrip.setGravity(Gravity.CENTER_VERTICAL);
        dockSystemStrip.setClipChildren(false);
        dockSystemStrip.setClipToPadding(false);
        dockBar.addView(dockSystemStrip, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams dkLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, px(64), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        dkLp.bottomMargin = px(10);
        root.addView(dockBar, dkLp);

        // 9. Internal macOS Window Layer (above desktop, below Mission Control & fullscreen video)
        windowLayer = new FrameLayout(act);
        windowLayer.setClipChildren(false);
        root.addView(windowLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 10. Fullscreen WebView video overlay (above windowLayer, menu bar, dock)
        fullscreenLayer = new FrameLayout(act);
        fullscreenLayer.setBackgroundColor(Color.BLACK);
        fullscreenLayer.setVisibility(View.GONE);
        root.addView(fullscreenLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        windowManager = new MacWindowManager(act, root, windowLayer, minPill, minInner,
                new MacWindowManager.Callbacks() {
                    @Override public void onDesktopFocusRequested() {
                        if (!dockSlots.isEmpty()) dockSlots.get(0).requestFocus();
                    }
                    @Override public void onWindowStateChanged(java.util.Collection<MacWindowState.Meta> metas, int sp) {
                        desktopData = desktopData.withWindowState(sp, metas);
                        MacDesktopStore.saveAsync(new java.io.File(act.getFilesDir(), MacDesktopStore.FILE_NAME), desktopData);
                        updatePinnedRunningDots();
                    }
                    @Override public void onSpaceChanged(int sp) {
                        if (spacePill != null) spacePill.setText(act.getString(R.string.mac_space_short, sp + 1));
                        updatePinnedRunningDots();
                    }
                    @Override public void onDockWindowsChanged(List<View> dynamicViews) {
                        dockWindowSlots.clear();
                        if (dynamicViews != null) dockWindowSlots.addAll(dynamicViews);
                        if (dockWinSep != null) {
                            dockWinSep.setVisibility(dockWindowSlots.isEmpty() ? View.GONE : View.VISIBLE);
                        }
                        updatePinnedRunningDots();
                        wireDockFocusChain();
                    }
                });
        windowManager.restoreSavedMeta(desktopData.windowMetas, desktopData.activeSpace);

        refreshUsbAndSystemDock();
        assignIdsAndFocusGraph();
        refreshDynamicData();
        registerTimeTick();
        registerStorageHotplug();

        // Start focus cleanly on the first dock app (Chrome).
        root.post(() -> {
            if (!dockSlots.isEmpty()) dockSlots.get(0).requestFocus();
        });
        return root;
    }

    private LinearLayout buildTopMenuBar() {
        LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(px(16), 0, px(16), 0);
        bar.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x58111530, 0x38111530}));

        // Left decorative prism icon (NOT Apple's logo!)
        TextView brand = new TextView(act);
        brand.setText("\u2726");
        brand.setTextColor(0xF0FFFFFF);
        brand.setTextSize(12.5f);
        brand.setPadding(px(4), 0, px(10), 0);
        bar.addView(brand);

        TextView mDesktop = menuPill("Desktop", true, () -> {
            if (!dockSlots.isEmpty()) dockSlots.get(0).requestFocus();
        });
        TextView mApps = menuPill("Apps", false, this::showAppsOverlay);
        TextView mSearch = menuPill("Search", false, this::showSpotlightOverlay);
        TextView mMission = menuPill(act.getString(R.string.mac_mission_control), false, () -> {
            if (windowManager != null) windowManager.toggleMissionControl();
        });
        spacePill = menuPill("S1", false, () -> {
            if (windowManager != null) windowManager.switchSpace(windowManager.getActiveSpace() == 0 ? 1 : 0);
        });
        bar.addView(mDesktop);
        bar.addView(mApps);
        bar.addView(mSearch);
        bar.addView(mMission);
        bar.addView(spacePill);
        menuItems.add(mDesktop);
        menuItems.add(mApps);
        menuItems.add(mSearch);
        menuItems.add(mMission);
        menuItems.add(spacePill);

        View spacer = new View(act);
        bar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        wifiPill = menuPill("Wi-Fi", false, () -> safeStart(new Intent(Settings.ACTION_WIFI_SETTINGS)));
        TextView mInputs = menuPill("Inputs", false, onInputs);
        TextView mSettings = menuPill("Settings", false, this::showSettingsMenu);
        bar.addView(wifiPill);
        bar.addView(mInputs);
        bar.addView(mSettings);
        menuItems.add(wifiPill);
        menuItems.add(mInputs);
        menuItems.add(mSettings);

        TextClock dateClock = new TextClock(act);
        dateClock.setFormat12Hour("EEE MMM d   h:mm a");
        dateClock.setFormat24Hour("EEE MMM d   HH:mm");
        dateClock.setTextColor(0xF5FFFFFF);
        dateClock.setTextSize(10.5f);
        dateClock.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        dateClock.setPadding(px(10), 0, px(2), 0);
        bar.addView(dateClock);
        return bar;
    }

    private TextView menuPill(String label, boolean bold, Runnable onClick) {
        TextView tv = new TextView(act);
        tv.setText(label);
        tv.setTextColor(0xF2FFFFFF);
        tv.setTextSize(10.5f);
        tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, bold ? Typeface.BOLD : Typeface.NORMAL));
        tv.setPadding(px(9), px(3), px(9), px(3));
        tv.setFocusable(true);
        tv.setClickable(true);
        tv.setBackground(focusStateBg(0x00000000, 0x48FFFFFF, 0x00000000, 0x99FFFFFF, 8));
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private LinearLayout buildTopWidgets() {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);

        // Monthly Calendar card (real current month; click opens Calendar window)
        FrameLayout calCard = glassCard(140, 124, 16);
        calendarView = new MacCalendarView(act);
        calCard.setFocusable(true);
        calCard.setClickable(true);
        calCard.setOnClickListener(v -> {
            if (windowManager != null) {
                windowManager.openOrFocus("widget:calendar", "calendar", "Calendar", "\uD83D\uDCC5",
                        340, 290, 240, 210, new MacCalendarView(act));
            }
        });
        calCard.addView(calendarView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        row.addView(calCard);

        // World Clock card (4 real analog clocks; click opens World Clock window)
        FrameLayout clkCard = glassCard(262, 124, 16);
        worldClock = new MacWorldClockView(act);
        clkCard.setFocusable(true);
        clkCard.setClickable(true);
        clkCard.setOnClickListener(v -> {
            if (windowManager != null) {
                windowManager.openOrFocus("widget:worldclock", "world_clock", "World Clock", "\uD83D\uDD52",
                        460, 220, 300, 160, new MacWorldClockView(act));
            }
        });
        clkCard.addView(worldClock, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(px(262), px(124));
        cLp.leftMargin = px(10);
        row.addView(clkCard, cLp);
        return row;
    }

    private LinearLayout buildSpotlightRow() {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);

        LinearLayout pill = new LinearLayout(act);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(px(16), 0, px(16), 0);
        pill.setFocusable(true);
        pill.setClickable(true);
        pill.setBackground(focusStateBg(0xC6E4E9FF, 0xECFFFFFF, 0x66FFFFFF, 0xFFFFFFFF, 22));
        TextView mag = new TextView(act);
        mag.setText("\uD83D\uDD0D");
        mag.setTextSize(13f);
        pill.addView(mag);
        TextView hint = new TextView(act);
        hint.setText("  Spotlight Search");
        hint.setTextColor(0xD81A1F3D);
        hint.setTextSize(14f);
        hint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        pill.addView(hint);
        pill.setOnClickListener(v -> showSpotlightOverlay());
        pill.setOnFocusChangeListener((v, f) -> scaleSimple(v, f, 1.03f));
        spotlightBtn = pill;
        row.addView(pill, new LinearLayout.LayoutParams(px(284), px(42)));

        // 4 circular quick-access buttons beside Spotlight (matching reference)
        String[] labels = {"\u25A6", "\u25CE", "\u21C4", "\u2699"};
        String[] tips = {"All Apps", "Chrome", "Switch to Google TV", "Settings"};
        Runnable[] actions = {
                this::showAppsOverlay,
                () -> launchPackage("com.android.chrome"),
                this::switchToGoogleTv,
                this::showSettingsMenu
        };
        for (int i = 0; i < 4; i++) {
            TextView btn = new TextView(act);
            btn.setText(labels[i]);
            btn.setContentDescription(tips[i]);
            btn.setTextColor(0xE81A1F3D);
            btn.setTextSize(16f);
            btn.setGravity(Gravity.CENTER);
            btn.setFocusable(true);
            btn.setClickable(true);
            btn.setBackground(focusStateBg(0xBEE0E6FF, 0xF5FFFFFF, 0x66FFFFFF, 0xFFFFFFFF, 21));
            int idx = i;
            btn.setOnClickListener(v -> actions[idx].run());
            btn.setOnFocusChangeListener((v, f) -> {
                scaleSimple(v, f, 1.10f);
                if (f) hint.setText("  " + tips[idx]);
                else hint.setText("  Spotlight Search");
            });
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(px(40), px(40));
            bLp.leftMargin = px(8);
            row.addView(btn, bLp);
            quickButtons.add(btn);
        }
        return row;
    }

    private LinearLayout buildDesktopFolders() {
        LinearLayout grid = new LinearLayout(act);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setClipChildren(false);
        grid.setClipToPadding(false);

        List<MacDesktopStore.Folder> folders = desktopData.folders;
        int cols = 2;
        for (int r = 0; r < folders.size(); r += cols) {
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setClipChildren(false);
            row.setClipToPadding(false);
            for (int c = 0; c < cols && r + c < folders.size(); c++) {
                final int idx = r + c;
                final MacDesktopStore.Folder folder = folders.get(idx);
                LinearLayout item = new LinearLayout(act);
                item.setOrientation(LinearLayout.VERTICAL);
                item.setGravity(Gravity.CENTER_HORIZONTAL);
                item.setPadding(px(4), px(4), px(4), px(4));
                item.setFocusable(true);
                item.setClickable(true);
                item.setContentDescription(folder.name);
                item.setBackground(focusStateBg(0x00000000, 0x38FFFFFF, 0x00000000, 0xAAFFFFFF, 12));

                item.addView(new MacFolderView(act, idx % 3), new LinearLayout.LayoutParams(px(54), px(42)));

                TextView title = new TextView(act);
                title.setText(folder.name);
                title.setTextColor(0xFFFFFFFF);
                title.setTextSize(8.2f);
                title.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
                title.setShadowLayer(3f, 0f, 1f, 0xAA000000);
                title.setGravity(Gravity.CENTER);
                title.setMaxLines(2);
                item.addView(title);

                item.setOnClickListener(v -> showFolderOverlay(folder, item));
                item.setOnFocusChangeListener((v, f) -> scaleSimple(v, f, 1.07f));

                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(84), px(78));
                if (c > 0) lp.leftMargin = px(8);
                row.addView(item, lp);
                folderViews.add(item);
            }
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (r > 0) rLp.topMargin = px(8);
            grid.addView(row, rLp);
        }
        return grid;
    }

    private void showFolderOverlay(MacDesktopStore.Folder folder, View origin) {
        if (windowManager == null) return;
        List<MacDesktopStore.Item> entries = desktopData.folderItems(folder.id);
        View body;
        if (entries.isEmpty()) {
            TextView empty = new TextView(act);
            empty.setText(R.string.mac_folder_empty);
            empty.setTextColor(0xCCFFFFFF);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(px(12), px(24), px(12), px(24));
            body = empty;
        } else {
            ScrollView scroll = new ScrollView(act);
            LinearLayout grid = new LinearLayout(act);
            grid.setOrientation(LinearLayout.VERTICAL);
            grid.setGravity(Gravity.CENTER_HORIZONTAL);
            PackageManager pm = act.getPackageManager();
            int cols = 3;
            final List<View> tiles = new ArrayList<>();
            for (int r = 0; r < entries.size(); r += cols) {
                LinearLayout row = new LinearLayout(act);
                row.setOrientation(LinearLayout.HORIZONTAL);
                for (int c = 0; c < cols && r + c < entries.size(); c++) {
                    MacDesktopStore.Item item = entries.get(r + c);
                    boolean avail = isItemAvailable(pm, item);
                    LinearLayout tile = new LinearLayout(act);
                    tile.setOrientation(LinearLayout.VERTICAL);
                    tile.setGravity(Gravity.CENTER_HORIZONTAL);
                    tile.setPadding(px(6), px(6), px(6), px(5));
                    tile.setFocusable(true);
                    tile.setClickable(true);
                    tile.setBackground(focusStateBg(0x22FFFFFF, 0x557088FF, 0x28FFFFFF, 0xFFFFFFFF, 12));
                    if (!avail) tile.setAlpha(0.55f);

                    tile.addView(createDockIcon(pm, item, avail), new LinearLayout.LayoutParams(px(36), px(36)));

                    TextView label = new TextView(act);
                    label.setText(item.name);
                    label.setTextColor(0xFFFFFFFF);
                    label.setTextSize(9f);
                    label.setGravity(Gravity.CENTER);
                    label.setMaxLines(2);
                    label.setPadding(0, px(3), 0, 0);
                    tile.addView(label);

                    if (!avail) {
                        TextView st = new TextView(act);
                        st.setText(MacDesktopStore.TYPE_PENDING.equals(item.type)
                                ? R.string.mac_pending : R.string.mac_unavailable);
                        st.setTextColor(0xCCFFD580);
                        st.setTextSize(7.2f);
                        tile.addView(st);
                    }

                    tile.setOnClickListener(v -> launchItem(item));
                    tile.setOnFocusChangeListener((v, f) -> scaleSimple(v, f, 1.05f));

                    LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(px(124), px(82));
                    if (c > 0) tLp.leftMargin = px(8);
                    row.addView(tile, tLp);
                    tiles.add(tile);
                }
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (r > 0) rLp.topMargin = px(8);
                grid.addView(row, rLp);
            }
            scroll.addView(grid);
            body = scroll;

            int baseId = 0x6200 + (Math.abs(folder.id.hashCode()) % 4000);
            int total = tiles.size();
            for (int i = 0; i < total; i++) tiles.get(i).setId(baseId + i);
            for (int i = 0; i < total; i++) {
                View t = tiles.get(i);
                t.setNextFocusLeftId(tiles.get(MacDesktopStore.gridNeighbor(i, total, cols, 0, -1)).getId());
                t.setNextFocusRightId(tiles.get(MacDesktopStore.gridNeighbor(i, total, cols, 0, 1)).getId());
                t.setNextFocusUpId(tiles.get(MacDesktopStore.gridNeighbor(i, total, cols, -1, 0)).getId());
                t.setNextFocusDownId(tiles.get(MacDesktopStore.gridNeighbor(i, total, cols, 1, 0)).getId());
            }
        }
        windowManager.openOrFocus("folder:" + folder.id, "folder",
                act.getString(R.string.mac_folder_header, folder.name, entries.size()),
                "\uD83D\uDCC1", 430, 290, 300, 190, body);
    }

    private void showInfoOverlay() {
        if (windowManager == null) return;
        TextView body = new TextView(act);
        body.setTextColor(0xE8E8EEFF);
        body.setTextSize(11.5f);
        body.setPadding(px(12), px(10), px(12), px(10));
        body.setText(act.getString(R.string.mac_info_body,
                "3.7", Build.VERSION.RELEASE, Build.VERSION.SDK_INT,
                sysLine1 != null ? sysLine1.getText() : "",
                sysLine2 != null ? sysLine2.getText() : "",
                sysLine3 != null ? sysLine3.getText() : ""));
        windowManager.openOrFocus("util:info", "info",
                act.getString(R.string.mac_info_title), "\u2139", 360, 180, 260, 140, body);
    }

    private LinearLayout panelBox;

    private void showSettingsMenu() {
        Dialog d = makePanel(R.string.settings);
        LinearLayout list = panelBox;
        addSmallBtn(list, act.getString(R.string.mac_customize), () -> { d.dismiss(); showCustomizeMenu(); });
        addSmallBtn(list, act.getString(R.string.mac_tv_settings), () -> { d.dismiss(); onSettings.run(); });
        styleDialog(d, px(320));
        d.show();
        activeDialog = d;
    }

    private void showCustomizeMenu() {
        Dialog d = makePanel(R.string.mac_customize);
        LinearLayout box = panelBox;
        addSmallBtn(box, act.getString(R.string.mac_dock), () -> { d.dismiss(); showDockEditor(); });
        addSmallBtn(box, act.getString(R.string.mac_folders), () -> { d.dismiss(); showFoldersPicker(); });
        final boolean[] armed = {false};
        TextView resetBtn = addSmallBtn(box, act.getString(R.string.mac_reset), null);
        resetBtn.setOnClickListener(v -> {
            if (!armed[0]) {
                armed[0] = true;
                resetBtn.setText(R.string.mac_reset_confirm);
                return;
            }
            d.dismiss();
            desktopData = MacDesktopStore.resetDefaults(act.getFilesDir());
            act.recreate();
        });
        styleDialog(d, px(340));
        d.show();
        activeDialog = d;
    }

    private void showDockEditor() {
        Dialog d = makePanel(R.string.mac_dock);
        LinearLayout box = panelBox;
        ScrollView sv = new ScrollView(act);
        LinearLayout list = new LinearLayout(act);
        list.setOrientation(LinearLayout.VERTICAL);
        List<MacDesktopStore.Item> items = desktopData.dockItems();
        for (int i = 0; i < items.size(); i++) {
            final int idx = i;
            MacDesktopStore.Item it = items.get(i);
            list.addView(editRow(it.name,
                    () -> applyEdit(desktopData.moveDockItem(idx, idx - 1), d, this::showDockEditor),
                    () -> applyEdit(desktopData.moveDockItem(idx, idx + 1), d, this::showDockEditor),
                    () -> applyEdit(desktopData.removeDockItem(idx), d, this::showDockEditor)));
        }
        sv.addView(list);
        box.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(240)));
        addSmallBtn(box, act.getString(R.string.mac_add_item), () -> {
            d.dismiss();
            showAddItemPicker(null, null);
        });
        styleDialog(d, px(440));
        d.show();
        activeDialog = d;
    }

    private void showFoldersPicker() {
        Dialog d = makePanel(R.string.mac_folders);
        LinearLayout box = panelBox;
        for (MacDesktopStore.Folder f : desktopData.folders) {
            addSmallBtn(box, f.name, () -> { d.dismiss(); showFolderEditor(f.id); });
        }
        styleDialog(d, px(360));
        d.show();
        activeDialog = d;
    }

    private void showFolderEditor(String folderId) {
        MacDesktopStore.Folder target = null;
        for (MacDesktopStore.Folder f : desktopData.folders) if (f.id.equals(folderId)) { target = f; break; }
        if (target == null) return;
        Dialog d = makePanel(R.string.mac_folders);
        LinearLayout box = panelBox;
        EditText nameIn = new EditText(act);
        nameIn.setText(target.name);
        nameIn.setSingleLine(true);
        nameIn.setTextColor(0xFFFFFFFF);
        nameIn.setBackground(roundBox(0x33FFFFFF, 0x66FFFFFF, 10, 1));
        nameIn.setPadding(px(10), px(6), px(10), px(6));
        box.addView(nameIn);
        addSmallBtn(box, act.getString(R.string.mac_rename), () ->
                applyEdit(desktopData.renameFolder(folderId, nameIn.getText().toString()), d, () -> showFolderEditor(folderId)));

        ScrollView sv = new ScrollView(act);
        LinearLayout list = new LinearLayout(act);
        list.setOrientation(LinearLayout.VERTICAL);
        List<MacDesktopStore.Item> items = desktopData.folderItems(folderId);
        for (int i = 0; i < items.size(); i++) {
            final int idx = i;
            list.addView(editRow(items.get(i).name,
                    () -> applyEdit(desktopData.moveFolderItem(folderId, idx, idx - 1), d, () -> showFolderEditor(folderId)),
                    () -> applyEdit(desktopData.moveFolderItem(folderId, idx, idx + 1), d, () -> showFolderEditor(folderId)),
                    () -> applyEdit(desktopData.removeFolderItem(folderId, idx), d, () -> showFolderEditor(folderId))));
        }
        sv.addView(list);
        box.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(190)));
        addSmallBtn(box, act.getString(R.string.mac_add_item), () -> {
            d.dismiss();
            showAddItemPicker(folderId, () -> showFolderEditor(folderId));
        });
        addSmallBtn(box, act.getString(R.string.mac_add_url), () -> {
            d.dismiss();
            showAddUrlDialog(folderId);
        });
        styleDialog(d, px(440));
        d.show();
        activeDialog = d;
    }

    private void showAddItemPicker(String folderId, Runnable reopen) {
        Dialog d = makePanel(R.string.mac_add_item);
        LinearLayout box = panelBox;
        ScrollView sv = new ScrollView(act);
        LinearLayout list = new LinearLayout(act);
        list.setOrientation(LinearLayout.VERTICAL);
        for (MacDesktopStore.Item it : desktopData.items.values()) {
            addSmallBtn(list, it.name, () -> {
                MacDesktopStore.Data next = folderId == null
                        ? desktopData.addDockItem(it.id)
                        : desktopData.addFolderItem(folderId, it.id);
                applyEdit(next, d, reopen == null ? this::showDockEditor : reopen);
            });
        }
        sv.addView(list);
        box.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(260)));
        styleDialog(d, px(380));
        d.show();
        activeDialog = d;
    }

    private void showAddUrlDialog(String folderId) {
        Dialog d = makePanel(R.string.mac_add_url);
        LinearLayout box = panelBox;
        EditText nameIn = new EditText(act);
        nameIn.setHint(R.string.mac_add_url);
        nameIn.setSingleLine(true);
        nameIn.setTextColor(0xFFFFFFFF);
        nameIn.setBackground(roundBox(0x33FFFFFF, 0x66FFFFFF, 10, 1));
        nameIn.setPadding(px(10), px(6), px(10), px(6));
        EditText urlIn = new EditText(act);
        urlIn.setText("https://");
        urlIn.setSingleLine(true);
        urlIn.setTextColor(0xFFFFFFFF);
        urlIn.setBackground(roundBox(0x33FFFFFF, 0x66FFFFFF, 10, 1));
        urlIn.setPadding(px(10), px(6), px(10), px(6));
        box.addView(nameIn);
        box.addView(urlIn);
        addSmallBtn(box, act.getString(R.string.mac_save), () -> {
            String nm = nameIn.getText().toString().trim();
            String url = urlIn.getText().toString().trim();
            String id = nm.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "_") + "_" + (desktopData.items.size() + 1);
            try {
                MacDesktopStore.Data next = desktopData.addUrlItem(id, nm, url).addFolderItem(folderId, id);
                applyEdit(next, d, () -> showFolderEditor(folderId));
            } catch (IllegalArgumentException e) {
                Toast.makeText(act, e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        });
        styleDialog(d, px(400));
        d.show();
        activeDialog = d;
    }

    private void applyEdit(MacDesktopStore.Data next, Dialog d, Runnable reopen) {
        if (next == desktopData) return;
        if (MacDesktopStore.saveAtomic(new java.io.File(act.getFilesDir(), MacDesktopStore.FILE_NAME), next)) {
            desktopData = next;
            d.dismiss();
            act.recreate();
        }
    }

    private Dialog makePanel(int titleRes) {
        closeDialog();
        Dialog d = new Dialog(act);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(px(16), px(14), px(16), px(12));
        box.setBackground(roundBox(0xEE1A2044, 0x66FFFFFF, 18, 1));
        TextView t = new TextView(act);
        t.setText(titleRes);
        t.setTextColor(0xFFFFFFFF);
        t.setTextSize(14f);
        t.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        t.setPadding(0, 0, 0, px(8));
        box.addView(t);
        panelBox = box;
        d.setContentView(box);
        return d;
    }

    private TextView addSmallBtn(LinearLayout parent, String text, Runnable onClick) {
        TextView b = new TextView(act);
        b.setText(text);
        b.setTextColor(0xFFFFFFFF);
        b.setTextSize(11.5f);
        b.setPadding(px(12), px(7), px(12), px(7));
        b.setFocusable(true);
        b.setClickable(true);
        b.setBackground(focusStateBg(0x28FFFFFF, 0x5A7088FF, 0x22FFFFFF, 0xFFFFFFFF, 10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = px(5);
        if (onClick != null) b.setOnClickListener(v -> onClick.run());
        parent.addView(b, lp);
        return b;
    }

    private LinearLayout editRow(String name, Runnable onUp, Runnable onDown, Runnable onRem) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, px(3), 0, px(3));
        TextView lbl = new TextView(act);
        lbl.setText(name);
        lbl.setTextColor(0xFFFFFFFF);
        lbl.setTextSize(11f);
        lbl.setSingleLine(true);
        row.addView(lbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(tinyBtn(R.string.mac_up, onUp));
        row.addView(tinyBtn(R.string.mac_down, onDown));
        row.addView(tinyBtn(R.string.mac_remove, onRem));
        return row;
    }

    private TextView tinyBtn(int labelRes, Runnable onClick) {
        TextView b = new TextView(act);
        b.setText(labelRes);
        b.setTextColor(0xFFFFFFFF);
        b.setTextSize(11f);
        b.setGravity(Gravity.CENTER);
        b.setPadding(px(8), px(4), px(8), px(4));
        b.setFocusable(true);
        b.setClickable(true);
        b.setBackground(focusStateBg(0x22FFFFFF, 0x5A7088FF, 0x22FFFFFF, 0xFFFFFFFF, 8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = px(4);
        b.setLayoutParams(lp);
        b.setOnClickListener(v -> onClick.run());
        return b;
    }

    private LinearLayout buildLowerLeftWidgets() {
        LinearLayout wrap = new LinearLayout(act);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setClipChildren(false);

        // Real System Status card (replaces weather slot honestly — NO fake weather!)
        FrameLayout sysCard = glassCard(258, 78, 16);
        LinearLayout sl = new LinearLayout(act);
        sl.setOrientation(LinearLayout.VERTICAL);
        sl.setPadding(px(14), px(7), px(14), px(7));
        sl.setGravity(Gravity.CENTER_VERTICAL);
        TextView hdr = new TextView(act);
        hdr.setText("SYSTEM STATUS");
        hdr.setTextColor(0xB8FFFFFF);
        hdr.setTextSize(8f);
        hdr.setLetterSpacing(0.10f);
        hdr.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        sl.addView(hdr);

        sysLine1 = makeStatLine(11.5f, true);
        sysLine2 = makeStatLine(9.5f, false);
        sysLine3 = makeStatLine(9.0f, false);
        sl.addView(sysLine1);
        sl.addView(sysLine2);
        sl.addView(sysLine3);
        sysCard.setFocusable(true);
        sysCard.setClickable(true);
        sysCard.setOnClickListener(v -> showInfoOverlay());
        sysCard.addView(sl);
        wrap.addView(sysCard);

        // Dual action cards row below (Switch to Google TV + Assistant)
        LinearLayout dual = new LinearLayout(act);
        dual.setOrientation(LinearLayout.HORIZONTAL);
        dual.setClipChildren(false);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dLp.topMargin = px(10);

        cardGoogleTv = buildActionCard("\u21C4", "Google TV", "Switch launcher", this::switchToGoogleTv);
        cardAssistant = buildActionCard("\uD83C\uDF99", "Assistant", "Voice search", this::openAssistant);
        dual.addView(cardGoogleTv, new LinearLayout.LayoutParams(px(124), px(64)));
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(px(124), px(64));
        aLp.leftMargin = px(10);
        dual.addView(cardAssistant, aLp);
        wrap.addView(dual, dLp);
        return wrap;
    }

    private TextView makeStatLine(float sp, boolean bold) {
        TextView tv = new TextView(act);
        tv.setTextColor(bold ? 0xFFFFFFFF : 0xD8E8EEFF);
        tv.setTextSize(sp);
        tv.setSingleLine(true);
        if (bold) tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tv.setPadding(0, px(1.5f), 0, 0);
        return tv;
    }

    private View buildActionCard(String glyph, String title, String subtitle, Runnable onClick) {
        LinearLayout card = new LinearLayout(act);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(px(12), px(6), px(12), px(6));
        card.setFocusable(true);
        card.setClickable(true);
        card.setBackground(focusStateBg(0x366B7AC6, 0x628095F0, 0x44FFFFFF, 0xFFFFFFFF, 14));

        TextView icon = new TextView(act);
        icon.setText(glyph);
        icon.setTextColor(0xFFFFFFFF);
        icon.setTextSize(15f);
        card.addView(icon);

        TextView t = new TextView(act);
        t.setText(title);
        t.setTextColor(0xFFFFFFFF);
        t.setTextSize(10.5f);
        t.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        t.setSingleLine(true);
        card.addView(t);

        TextView s = new TextView(act);
        s.setText(subtitle);
        s.setTextColor(0xC2FFFFFF);
        s.setTextSize(8f);
        s.setSingleLine(true);
        card.addView(s);

        card.setOnClickListener(v -> onClick.run());
        card.setOnFocusChangeListener((v, f) -> scaleSimple(v, f, 1.05f));
        return card;
    }

    private View makeDockSeparator() {
        View sep = new View(act);
        sep.setFocusable(false);
        sep.setClickable(false);
        sep.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        sep.setBackgroundColor(0x48FFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(1), px(34));
        lp.leftMargin = px(5);
        lp.rightMargin = px(5);
        sep.setLayoutParams(lp);
        return sep;
    }

    private LinearLayout buildFixedDock() {
        LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setClipChildren(false);
        bar.setClipToPadding(false);

        dockSlots.clear();
        dockAppDots.clear();
        dockPinnedItems.clear();

        PackageManager pm = act.getPackageManager();
        List<MacDesktopStore.Item> items = desktopData.dockItems();
        for (int i = 0; i < items.size(); i++) {
            final int slotIdx = i;
            final MacDesktopStore.Item item = items.get(i);
            final boolean available = isItemAvailable(pm, item);
            final String tooltipText = available ? item.name
                    : item.name + (MacDesktopStore.TYPE_PENDING.equals(item.type) ? " (Not installed)" : " (Unavailable)");

            LinearLayout slot = new LinearLayout(act);
            slot.setOrientation(LinearLayout.VERTICAL);
            slot.setGravity(Gravity.CENTER);
            slot.setFocusable(true);
            slot.setClickable(true);
            slot.setClipChildren(false);
            slot.setContentDescription(tooltipText);
            slot.setBackground(focusStateBg(0x00000000, 0x38FFFFFF, 0x00000000, 0xFFFFFFFF, 12));
            if (!available) slot.setAlpha(0.55f);

            View iconView = createDockIcon(pm, item, available);
            slot.addView(iconView, new LinearLayout.LayoutParams(px(34), px(34)));

            // Subtle macOS running indicator dot (visible only when an internal window for this item is open).
            View dot = new View(act);
            GradientDrawable dbg = new GradientDrawable();
            dbg.setShape(GradientDrawable.OVAL);
            dbg.setColor(0xEEFFFFFF);
            dot.setBackground(dbg);
            dot.setVisibility(View.INVISIBLE);
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(px(3), px(3));
            dLp.topMargin = px(2);
            slot.addView(dot, dLp);
            dockAppDots.add(dot);
            dockPinnedItems.add(item);

            slot.setOnClickListener(v -> launchItem(item));
            // Hover displays tooltip without stealing keyboard focus.
            slot.setOnHoverListener((v, ev) -> {
                if (ev.getActionMasked() == android.view.MotionEvent.ACTION_HOVER_ENTER) {
                    showDockTooltipForView(slot, tooltipText);
                } else if (ev.getActionMasked() == android.view.MotionEvent.ACTION_HOVER_EXIT && !anyDockFocused()) {
                    dockTooltip.animate().cancel();
                    dockTooltip.animate().alpha(0f).setDuration(90).start();
                }
                return false;
            });
            slot.setOnFocusChangeListener((v, focused) -> {
                if (focused) {
                    applyDockMagnification(slotIdx);
                    showDockTooltip(slotIdx, tooltipText);
                } else if (!anyDockFocused()) {
                    applyDockMagnification(-1);
                    dockTooltip.animate().cancel();
                    dockTooltip.animate().alpha(0f).setDuration(90).start();
                }
            });

            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                    px(MacDockModel.APP_SLOT_W_DP), px(48));
            if (i > 0) sLp.leftMargin = px(MacDockModel.APP_SLOT_GAP_DP);
            bar.addView(slot, sLp);
            dockSlots.add(slot);
        }
        return bar;
    }

    private void updatePinnedRunningDots() {
        if (windowManager == null) return;
        List<MacWindowState.Meta> open = windowManager.openWindowMetas();
        int sp = windowManager.getActiveSpace();
        for (int i = 0; i < dockPinnedItems.size() && i < dockAppDots.size(); i++) {
            boolean running = MacDockModel.isPinnedItemRunning(dockPinnedItems.get(i).id, open, sp);
            dockAppDots.get(i).setVisibility(running ? View.VISIBLE : View.INVISIBLE);
        }
    }

    private void refreshUsbAndSystemDock() {
        if (dockSystemStrip == null) return;
        mountedUsb = detectMountedUsbVolumes();
        List<MacDockModel.SystemSlot> sys = MacDockModel.buildSystemSlots(mountedUsb);
        dockSystemStrip.removeAllViews();
        dockSystemSlots.clear();

        for (int i = 0; i < sys.size(); i++) {
            final MacDockModel.SystemSlot ss = sys.get(i);
            final String tip = ss.pending ? ss.label + " (Pending)" : ss.label;
            FrameLayout slot = new FrameLayout(act);
            slot.setFocusable(true);
            slot.setClickable(true);
            slot.setContentDescription(tip);
            slot.setBackground(focusStateBg(0x00000000, 0x38FFFFFF, 0x00000000, 0xFFFFFFFF, 11));
            if (!ss.available) slot.setAlpha(0.55f);

            TextView ic = new TextView(act);
            ic.setText(ss.glyph);
            ic.setTextColor(ss.available ? 0xFFFFFFFF : 0xCCFFD580);
            ic.setTextSize(16f);
            ic.setGravity(Gravity.CENTER);
            slot.addView(ic, new FrameLayout.LayoutParams(px(30), px(30), Gravity.CENTER));

            slot.setOnClickListener(v -> openSystemDockSlot(ss));
            slot.setOnHoverListener((v, ev) -> {
                if (ev.getActionMasked() == android.view.MotionEvent.ACTION_HOVER_ENTER) {
                    showDockTooltipForView(slot, tip);
                } else if (ev.getActionMasked() == android.view.MotionEvent.ACTION_HOVER_EXIT && !anyDockFocused()) {
                    dockTooltip.animate().cancel();
                    dockTooltip.animate().alpha(0f).setDuration(90).start();
                }
                return false;
            });
            slot.setOnFocusChangeListener((v, focused) -> {
                scaleSimple(v, focused, 1.12f);
                if (focused) {
                    applyDockMagnification(-1);
                    showDockTooltipForView(slot, tip);
                } else if (!anyDockFocused()) {
                    dockTooltip.animate().cancel();
                    dockTooltip.animate().alpha(0f).setDuration(90).start();
                }
            });

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    px(MacDockModel.SYS_SLOT_W_DP), px(44));
            if (i > 0) lp.leftMargin = px(MacDockModel.SYS_SLOT_GAP_DP);
            dockSystemStrip.addView(slot, lp);
            dockSystemSlots.add(slot);
        }
        wireDockFocusChain();
    }

    private List<MacDockModel.UsbVolume> detectMountedUsbVolumes() {
        List<MacDockModel.UsbVolume> raw = new ArrayList<>();
        try {
            android.os.storage.StorageManager sm =
                    (android.os.storage.StorageManager) act.getSystemService(Context.STORAGE_SERVICE);
            if (sm != null) {
                for (android.os.storage.StorageVolume sv : sm.getStorageVolumes()) {
                    if (!sv.isRemovable()) continue;
                    boolean mounted = Environment.MEDIA_MOUNTED.equals(sv.getState());
                    String label = sv.getDescription(act);
                    String path = "";
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        java.io.File dir = sv.getDirectory();
                        if (dir != null) path = dir.getAbsolutePath();
                    }
                    if (mounted && path.isEmpty()) path = "/storage/" + (sv.getUuid() != null ? sv.getUuid() : "usb");
                    raw.add(new MacDockModel.UsbVolume(label, path, mounted));
                }
            }
        } catch (RuntimeException ignored) {}
        return MacDockModel.activeUsbVolumes(raw);
    }

    private void openSystemDockSlot(MacDockModel.SystemSlot ss) {
        if (windowManager == null) return;
        if (MacDockModel.SYS_TRASH.equals(ss.id)) {
            Toast.makeText(act, R.string.mac_dock_trash_pending, Toast.LENGTH_SHORT).show();
            return;
        }
        if (MacDockModel.SYS_FOLDERS.equals(ss.id)) {
            openFoldersStackWindow();
            return;
        }
        if (MacDockModel.SYS_USB.equals(ss.id)) {
            openUsbWindow();
            return;
        }
        if (MacDockModel.SYS_DOWNLOADS.equals(ss.id)) {
            openDirectoryStackWindow(MacDockModel.SYS_DOWNLOADS, "Downloads", "\u2B07",
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS));
            return;
        }
        if (MacDockModel.SYS_DOCUMENTS.equals(ss.id)) {
            openDirectoryStackWindow(MacDockModel.SYS_DOCUMENTS, "Documents", "\uD83D\uDCC4",
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS));
        }
    }

    private void openFoldersStackWindow() {
        ScrollView sv = new ScrollView(act);
        LinearLayout list = new LinearLayout(act);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(px(8), px(6), px(8), px(8));
        for (MacDesktopStore.Folder f : desktopData.folders) {
            list.addView(buildAppRow(new AppEntry(f.id, f.name + " (" + f.itemIds.size() + ")", null,
                    () -> showFolderOverlay(f, null)), null));
        }
        sv.addView(list);
        windowManager.openOrFocus(MacDockModel.SYS_FOLDERS, "stack", "Folders", "\uD83D\uDCC1",
                340, 260, 240, 180, sv);
    }

    private void openDirectoryStackWindow(String winId, String title, String glyph, java.io.File dir) {
        ScrollView sv = new ScrollView(act);
        LinearLayout list = new LinearLayout(act);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(px(10), px(8), px(10), px(8));
        java.io.File[] files = null;
        try {
            if (dir != null && dir.exists() && dir.canRead()) files = dir.listFiles();
        } catch (SecurityException ignored) {}
        if (files == null || files.length == 0) {
            TextView tv = new TextView(act);
            tv.setText(R.string.mac_stack_empty);
            tv.setTextColor(0xCCBAC6FF);
            tv.setTextSize(11f);
            tv.setPadding(px(8), px(16), px(8), px(16));
            list.addView(tv);
        } else {
            int max = Math.min(files.length, 40);
            for (int i = 0; i < max; i++) {
                java.io.File f = files[i];
                TextView row = new TextView(act);
                row.setText((f.isDirectory() ? "\uD83D\uDCC1 " : "\uD83D\uDCC4 ") + f.getName());
                row.setTextColor(0xF0FFFFFF);
                row.setTextSize(11f);
                row.setPadding(px(8), px(5), px(8), px(5));
                row.setSingleLine(true);
                list.addView(row);
            }
        }
        sv.addView(list);
        windowManager.openOrFocus(winId, "stack", title, glyph, 380, 260, 260, 180, sv);
    }

    private void openUsbWindow() {
        List<MacDockModel.UsbVolume> vols = detectMountedUsbVolumes();
        if (vols.isEmpty()) {
            refreshUsbAndSystemDock();
            Toast.makeText(act, R.string.mac_usb_none, Toast.LENGTH_SHORT).show();
            return;
        }
        openFinderWindow();
    }

    private void openFinderWindow() {
        if (windowManager == null) return;
        MacWindow existing = windowManager.findWindow("util:finder");
        if (existing != null) {
            windowManager.openOrFocus("util:finder", "finder", act.getString(R.string.mac_fm_title),
                    "\uD83D\uDDC2", 740, 420, 460, 290, null);
            return;
        }
        MacFinderWindow fw = new MacFinderWindow(act, new MacFinderWindow.Host() {
            @Override public void onRequestPickUsb() {
                try {
                    act.startActivityForResult(new MacFinderSaf(act).buildPickUsbIntent(), MacFinderSaf.REQ_USB_TREE);
                } catch (ActivityNotFoundException | SecurityException e) {
                    Toast.makeText(act, R.string.mac_fm_usb_req_title, Toast.LENGTH_SHORT).show();
                }
            }
            @Override public void onOpenPreviewWindow(String id, String title, String glyph,
                                                      View content, MacWindow.Lifecycle lc) {
                MacWindow pw = windowManager.openOrFocus(id, "preview", title, glyph,
                        600, 360, 320, 220, content);
                if (lc != null) pw.setLifecycle(lc);
            }
        });
        finderWindow = fw;
        MacWindow win = windowManager.openOrFocus("util:finder", "finder",
                act.getString(R.string.mac_fm_title), "\uD83D\uDDC2", 740, 420, 460, 290, fw);
        win.setLifecycle(new MacWindow.Lifecycle() {
            @Override public void onDestroyContent() {
                fw.onDestroyContent();
                if (finderWindow == fw) finderWindow = null;
            }
        });
    }

    void handleActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == MacFinderSaf.REQ_USB_TREE && resultCode == android.app.Activity.RESULT_OK
                && data != null && data.getData() != null) {
            if (finderWindow != null) {
                finderWindow.onUsbTreePicked(data.getData(), data.getFlags());
            } else {
                new MacFinderSaf(act).persistTreeUri(data.getData(), data.getFlags());
            }
            refreshUsbAndSystemDock();
        }
    }

    /** Applies lightweight wave magnification across the fixed dock with zero allocations. */
    private void applyDockMagnification(int focusedIdx) {
        int n = dockSlots.size();
        for (int i = 0; i < n; i++) {
            View v = dockSlots.get(i);
            float scale = MacDesktopStore.dockScale(i, focusedIdx);
            float lift = px(MacDesktopStore.dockLiftDp(i, focusedIdx));
            v.animate().cancel();
            v.animate().scaleX(scale).scaleY(scale).translationY(lift).setDuration(110).start();
        }
    }

    private View createDockIcon(PackageManager pm, MacDesktopStore.Item item, boolean available) {
        Drawable d = null;
        if (MacDesktopStore.TYPE_NATIVE.equals(item.type) && available) {
            d = loadIcon(pm, item.target);
        } else if (MacDesktopStore.TYPE_URL.equals(item.type)) {
            d = loadIcon(pm, "local.tvshortcut." + item.id);
        }
        if (d != null) {
            ImageView iv = new ImageView(act);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setImageDrawable(d);
            return iv;
        }
        TextView badge = new TextView(act);
        badge.setText(monogramFor(item.id));
        badge.setTextColor(available ? 0xFFFFFFFF : 0xCCFFFFFF);
        badge.setTextSize(13f);
        badge.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(roundBox(badgeColorFor(item.id, available), 0x44FFFFFF, 11, 1));
        return badge;
    }

    private static String monogramFor(String id) {
        switch (id) {
            case "gmail": return "GM";
            case "drive": return "GD";
            case "leetcode": return "LC";
            case "github": return "GH";
            case "vscode": return "VS";
            case "chatgpt": return "AI";
            case "file_manager": return "FM";
            default: return id.length() >= 2 ? id.substring(0, 2).toUpperCase(Locale.ROOT) : id.toUpperCase(Locale.ROOT);
        }
    }

    private static int badgeColorFor(String id, boolean available) {
        if (!available) return 0xFF3E445A;
        switch (id) {
            case "gmail": return 0xFFD93025;
            case "drive": return 0xFF1A73E8;
            case "leetcode": return 0xFFE68A00;
            case "github": return 0xFF24292F;
            case "vscode": return 0xFF007ACC;
            case "chatgpt": return 0xFF10A37F;
            default: return 0xFF4F5D95;
        }
    }

    private boolean isItemAvailable(PackageManager pm, MacDesktopStore.Item item) {
        if ("file_manager".equals(item.id) || "finder".equals(item.target)) return true;
        if (!item.isLaunchable()) return false;
        if (MacWindowState.GOOGLE_TV_HELPER_PKG.equals(item.target)) {
            return isNativeLaunchable(pm, MacWindowState.GOOGLE_TV_PKG);
        }
        if (MacDesktopStore.TYPE_NATIVE.equals(item.type)) {
            return isNativeLaunchable(pm, item.target);
        }
        return true;
    }

    private static boolean isNativeLaunchable(PackageManager pm, String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        try {
            if (!pm.getApplicationInfo(pkg, 0).enabled) return false;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
        return pm.getLeanbackLaunchIntentForPackage(pkg) != null || pm.getLaunchIntentForPackage(pkg) != null;
    }

    private boolean anyDockFocused() {
        for (View v : dockSlots) if (v.hasFocus()) return true;
        for (View v : dockWindowSlots) if (v.hasFocus()) return true;
        for (View v : dockSystemSlots) if (v.hasFocus()) return true;
        return false;
    }

    private void showDockTooltip(int idx, String label) {
        if (idx < 0 || idx >= dockSlots.size()) return;
        showDockTooltipForView(dockSlots.get(idx), label);
    }

    private void showDockTooltipForView(View target, String label) {
        if (target == null || dockTooltip == null || root == null) return;
        dockTooltip.setText(label);
        dockTooltip.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        int[] rootLoc = new int[2];
        int[] targetLoc = new int[2];
        root.getLocationInWindow(rootLoc);
        target.getLocationInWindow(targetLoc);
        float centerX = (targetLoc[0] - rootLoc[0]) + target.getWidth() / 2f;
        float tx = Math.max(px(16), Math.min(root.getWidth() - dockTooltip.getMeasuredWidth() - px(16),
                centerX - dockTooltip.getMeasuredWidth() / 2f));
        dockTooltip.setTranslationX(tx);
        dockTooltip.animate().cancel();
        dockTooltip.animate().alpha(1f).setDuration(110).start();
    }

    private void assignIdsAndFocusGraph() {
        int nextId = 0x5100;
        for (View v : menuItems) v.setId(nextId++);
        spotlightBtn.setId(nextId++);
        for (View v : quickButtons) v.setId(nextId++);
        for (View v : folderViews) v.setId(nextId++);
        cardGoogleTv.setId(nextId++);
        cardAssistant.setId(nextId++);
        for (View v : dockSlots) v.setId(nextId++);

        // Top menu bar horizontal clamping & Down targets
        int fCount = folderViews.size();
        int dCount = dockSlots.size();
        for (int i = 0; i < menuItems.size(); i++) {
            View v = menuItems.get(i);
            v.setNextFocusLeftId(i == 0 ? v.getId() : menuItems.get(i - 1).getId());
            v.setNextFocusRightId(i == menuItems.size() - 1 ? v.getId() : menuItems.get(i + 1).getId());
            v.setNextFocusUpId(v.getId());
            v.setNextFocusDownId(i >= 4 && fCount > 0 ? folderViews.get(0).getId() : spotlightBtn.getId());
        }

        // Spotlight + 4 circular buttons
        spotlightBtn.setNextFocusLeftId(cardGoogleTv.getId());
        spotlightBtn.setNextFocusRightId(quickButtons.get(0).getId());
        spotlightBtn.setNextFocusUpId(menuItems.get(Math.min(1, menuItems.size() - 1)).getId());
        if (dCount > 0) spotlightBtn.setNextFocusDownId(dockSlots.get(Math.min(1, dCount - 1)).getId());

        int rightFromQuick = fCount > 1 ? folderViews.get(1).getId()
                : (fCount > 0 ? folderViews.get(0).getId() : quickButtons.get(quickButtons.size() - 1).getId());
        for (int i = 0; i < quickButtons.size(); i++) {
            View b = quickButtons.get(i);
            b.setNextFocusLeftId(i == 0 ? spotlightBtn.getId() : quickButtons.get(i - 1).getId());
            b.setNextFocusRightId(i == quickButtons.size() - 1 ? rightFromQuick : quickButtons.get(i + 1).getId());
            b.setNextFocusUpId(menuItems.get(Math.min(i + 2, menuItems.size() - 1)).getId());
            if (dCount > 0) b.setNextFocusDownId(dockSlots.get(Math.min(i + 2, dCount - 1)).getId());
        }

        // Right desktop folders (2-column deterministic grid)
        for (int i = 0; i < fCount; i++) {
            View f = folderViews.get(i);
            int up = MacDesktopStore.gridNeighbor(i, fCount, 2, -1, 0);
            int dn = MacDesktopStore.gridNeighbor(i, fCount, 2, 1, 0);
            int lf = MacDesktopStore.gridNeighbor(i, fCount, 2, 0, -1);
            int rt = MacDesktopStore.gridNeighbor(i, fCount, 2, 0, 1);
            f.setNextFocusUpId(up == i ? menuItems.get(menuItems.size() - 1).getId() : folderViews.get(up).getId());
            f.setNextFocusDownId(dn == i && dCount > 0 ? dockSlots.get(Math.min(10, dCount - 1)).getId()
                    : folderViews.get(dn).getId());
            f.setNextFocusLeftId(lf == i ? quickButtons.get(quickButtons.size() - 1).getId() : folderViews.get(lf).getId());
            f.setNextFocusRightId(folderViews.get(rt).getId());
        }

        // Lower-left dual action cards
        cardGoogleTv.setNextFocusLeftId(cardGoogleTv.getId());
        cardGoogleTv.setNextFocusRightId(cardAssistant.getId());
        cardGoogleTv.setNextFocusUpId(spotlightBtn.getId());
        if (dCount > 0) cardGoogleTv.setNextFocusDownId(dockSlots.get(0).getId());

        cardAssistant.setNextFocusLeftId(cardGoogleTv.getId());
        cardAssistant.setNextFocusRightId(spotlightBtn.getId());
        cardAssistant.setNextFocusUpId(spotlightBtn.getId());
        if (dCount > 0) cardAssistant.setNextFocusDownId(dockSlots.get(0).getId());

        // Safe alignment for Spotlight / quick buttons / dock when folder count varies
        if (dCount > 0) {
            spotlightBtn.setNextFocusDownId(dockSlots.get(Math.min(3, dCount - 1)).getId());
            for (int i = 0; i < quickButtons.size(); i++) {
                quickButtons.get(i).setNextFocusDownId(dockSlots.get(Math.min(5 + i, dCount - 1)).getId());
            }
        }
        int lastFolderId = fCount > 0 ? folderViews.get(fCount - 1).getId() : quickButtons.get(quickButtons.size() - 1).getId();
        if (fCount > 0) {
            quickButtons.get(quickButtons.size() - 1).setNextFocusRightId(folderViews.get(0).getId());
            menuItems.get(menuItems.size() - 1).setNextFocusDownId(folderViews.get(0).getId());
        }
        // Unified 3-section bottom dock focus graph (skips non-focusable separators)
        wireDockFocusChain();
    }

    private void wireDockFocusChain() {
        if (menuItems.isEmpty() || quickButtons.isEmpty() || spotlightBtn == null
                || spotlightBtn.getId() == View.NO_ID) return;
        int fCount = folderViews.size();
        int lastFolderId = fCount > 0 ? folderViews.get(fCount - 1).getId() : quickButtons.get(quickButtons.size() - 1).getId();

        // Ensure stable IDs for dynamically rebuilt window & system slots.
        int dynId = 0x5600;
        for (View v : dockWindowSlots) {
            if (v.getId() == View.NO_ID) v.setId(dynId++);
        }
        int sysId = 0x5800;
        for (View v : dockSystemSlots) {
            if (v.getId() == View.NO_ID) v.setId(sysId++);
        }

        List<View> chain = new ArrayList<>(dockSlots.size() + dockWindowSlots.size() + dockSystemSlots.size());
        chain.addAll(dockSlots);
        chain.addAll(dockWindowSlots);
        chain.addAll(dockSystemSlots);
        if (chain.isEmpty()) return;

        int total = chain.size();
        for (int i = 0; i < total; i++) {
            View v = chain.get(i);
            v.setNextFocusLeftId(i == 0 ? v.getId() : chain.get(i - 1).getId());
            v.setNextFocusRightId(i == total - 1 ? v.getId() : chain.get(i + 1).getId());
            v.setNextFocusDownId(v.getId());
        }
        for (int i = 0; i < dockSlots.size(); i++) {
            View s = dockSlots.get(i);
            if (i <= 4) s.setNextFocusUpId(spotlightBtn.getId());
            else if (i <= 8) s.setNextFocusUpId(quickButtons.get(i - 5).getId());
            else s.setNextFocusUpId(lastFolderId);
        }
        for (View v : dockWindowSlots) v.setNextFocusUpId(lastFolderId);
        for (View v : dockSystemSlots) v.setNextFocusUpId(lastFolderId);
    }

    private void showSpotlightOverlay() {
        closeDialog();
        Dialog d = new Dialog(act);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(px(18), px(16), px(18), px(14));
        box.setBackground(roundBox(0xEA1A2044, 0x66FFFFFF, 20, 1));

        TextView title = new TextView(act);
        title.setText("Spotlight Search");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(15f);
        title.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        box.addView(title);

        EditText input = new EditText(act);
        input.setHint("Search apps (YouTube, Chrome, GitHub, Google TV...)");
        input.setHintTextColor(0x99FFFFFF);
        input.setTextColor(0xFFFFFFFF);
        input.setSingleLine(true);
        input.setTextSize(13f);
        input.setPadding(px(12), px(8), px(12), px(8));
        input.setBackground(roundBox(0x44FFFFFF, 0x88FFFFFF, 12, 1));
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        iLp.topMargin = px(10);
        box.addView(input, iLp);

        ScrollView scroll = new ScrollView(act);
        LinearLayout results = new LinearLayout(act);
        results.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(results);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, px(240));
        sLp.topMargin = px(10);
        box.addView(scroll, sLp);

        List<AppEntry> all = collectAllApps();
        Runnable[] populate = new Runnable[1];
        populate[0] = () -> {
            String q = input.getText().toString().trim().toLowerCase(Locale.ROOT);
            results.removeAllViews();
            int shown = 0;
            for (AppEntry e : all) {
                if (!q.isEmpty() && !e.label.toLowerCase(Locale.ROOT).contains(q)
                        && !e.key.toLowerCase(Locale.ROOT).contains(q)) continue;
                results.addView(buildAppRow(e, d));
                shown++;
            }
            if (shown == 0) {
                TextView empty = new TextView(act);
                empty.setText("No matching apps");
                empty.setTextColor(0xBBFFFFFF);
                empty.setPadding(px(10), px(14), px(10), px(14));
                results.addView(empty);
            }
        };
        populate[0].run();

        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { populate[0].run(); }
            @Override public void afterTextChanged(Editable s) {}
        });
        input.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                    && results.getChildCount() > 0) {
                results.getChildAt(0).requestFocus();
                return true;
            }
            return false;
        });

        d.setContentView(box);
        styleDialog(d, px(460));
        d.show();
        activeDialog = d;
        input.requestFocus();
    }

    private void showAppsOverlay() {
        closeDialog();
        Dialog d = new Dialog(act);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(px(18), px(16), px(18), px(14));
        box.setBackground(roundBox(0xEA1A2044, 0x66FFFFFF, 20, 1));

        TextView title = new TextView(act);
        title.setText("Applications");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(15f);
        title.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        box.addView(title);

        ScrollView scroll = new ScrollView(act);
        LinearLayout list = new LinearLayout(act);
        list.setOrientation(LinearLayout.VERTICAL);
        for (AppEntry e : collectAllApps()) list.addView(buildAppRow(e, d));
        scroll.addView(list);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, px(300));
        sLp.topMargin = px(10);
        box.addView(scroll, sLp);

        d.setContentView(box);
        styleDialog(d, px(420));
        d.show();
        activeDialog = d;
        if (list.getChildCount() > 0) list.getChildAt(0).requestFocus();
    }

    private View buildAppRow(AppEntry entry, Dialog dialog) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(px(10), px(7), px(10), px(7));
        row.setFocusable(true);
        row.setClickable(true);
        row.setBackground(focusStateBg(0x00000000, 0x457088FF, 0x00000000, 0xBBFFFFFF, 10));

        ImageView iv = new ImageView(act);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        if (entry.icon != null) iv.setImageDrawable(entry.icon);
        row.addView(iv, new LinearLayout.LayoutParams(px(28), px(28)));

        TextView tv = new TextView(act);
        tv.setText(entry.label);
        tv.setTextColor(0xFFFFFFFF);
        tv.setTextSize(12.5f);
        tv.setPadding(px(12), 0, 0, 0);
        tv.setSingleLine(true);
        row.addView(tv);

        row.setOnClickListener(v -> {
            if (dialog != null) dialog.dismiss();
            entry.launch.run();
        });
        return row;
    }

    private List<AppEntry> collectAllApps() {
        Map<String, AppEntry> map = new LinkedHashMap<>();
        PackageManager pm = act.getPackageManager();

        // Guaranteed entry for dual-launcher switch.
        map.put(GOOGLE_TV_TILE_KEY, new AppEntry(GOOGLE_TV_TILE_KEY, "Switch to Google TV",
                loadIcon(pm, "local.tvshortcut.googletv"), this::switchToGoogleTv));

        // Explicit full Chrome entry (standard LAUNCHER activity).
        Drawable chromeIcon = loadIcon(pm, "com.android.chrome");
        if (chromeIcon != null) {
            map.put("com.android.chrome", new AppEntry("com.android.chrome", "Chrome", chromeIcon,
                    () -> launchPackage("com.android.chrome")));
        }

        Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        List<ResolveInfo> resolved = pm.queryIntentActivities(q, 0);
        for (ResolveInfo ri : resolved) {
            String pkg = ri.activityInfo.packageName;
            if (pkg.equals(act.getPackageName()) || pkg.equals("local.tvshortcut.googletv") || map.containsKey(pkg)) {
                continue;
            }
            CharSequence l = ri.loadLabel(pm);
            String label = l != null ? l.toString() : pkg;
            map.put(pkg, new AppEntry(pkg, label, ri.loadIcon(pm), () -> launchPackage(pkg)));
        }

        List<AppEntry> list = new ArrayList<>(map.values());
        Collections.sort(list, Comparator.comparing(a -> a.label.toLowerCase(Locale.ROOT)));
        return list;
    }

    private Drawable loadIcon(PackageManager pm, String pkg) {
        try {
            return pm.getApplicationIcon(pkg);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    void launchItem(MacDesktopStore.Item item) {
        if (item == null) return;
        if ("file_manager".equals(item.id) || "finder".equals(item.target)) {
            openFinderWindow();
            return;
        }
        if (MacDesktopStore.TYPE_PENDING.equals(item.type)) {
            Toast.makeText(act, item.name + " is not installed yet", Toast.LENGTH_SHORT).show();
            return;
        }
        if (MacDesktopStore.TYPE_URL.equals(item.type)) {
            openBrowserWindow(item);
        } else if (MacDesktopStore.TYPE_ACTION.equals(item.type)) {
            if ("inputs".equals(item.target)) showInputsOverlay();
            else if ("info".equals(item.target)) showInfoOverlay();
            else Toast.makeText(act, item.name, Toast.LENGTH_SHORT).show();
        } else {
            if (MacWindowState.GOOGLE_TV_HELPER_PKG.equals(item.target)) {
                switchToGoogleTv();
                return;
            }
            if (!isNativeLaunchable(act.getPackageManager(), item.target)) {
                Toast.makeText(act, item.name + " is unavailable", Toast.LENGTH_SHORT).show();
                return;
            }
            launchPackage(item.target);
        }
    }

    /** Phase 5B: opens supported TYPE_URL shortcuts directly inside CleanYourTV's MacWindowManager. */
    private void openBrowserWindow(MacDesktopStore.Item item) {
        if (windowManager == null) return;
        String safeUrl = MacBrowserPolicy.normalizeInputUrl(item.target);
        if (safeUrl == null) {
            Toast.makeText(act, R.string.mac_br_blocked_scheme, Toast.LENGTH_SHORT).show();
            return;
        }
        String winId = "browser:" + item.id;
        MacWindow existing = windowManager.findWindow(winId);
        if (existing != null) {
            windowManager.openOrFocus(winId, "browser", item.name, "\uD83C\uDF10", 720, 410, 380, 250, null);
            return;
        }
        MacBrowserWindow bw = new MacBrowserWindow(act, winId, safeUrl, item.name,
                new MacBrowserWindow.FullscreenHost() {
                    @Override public void onEnterFullscreen(View customView, android.webkit.WebChromeClient.CustomViewCallback cb) {
                        if (fullscreenLayer == null) return;
                        fullscreenLayer.removeAllViews();
                        fullscreenLayer.addView(customView, new FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                        fullscreenLayer.setVisibility(View.VISIBLE);
                        fullscreenLayer.bringToFront();
                    }
                    @Override public void onExitFullscreen() {
                        hideFullscreenOverlay();
                    }
                    @Override public void onOpenInChrome(String url) {
                        launchWebUrl(url);
                    }
                });
        MacWindow win = windowManager.openOrFocus(winId, "browser", item.name, "\uD83C\uDF10",
                720, 410, 380, 250, bw);
        bw.attachOwner(win);
        win.setLifecycle(bw);
        if (windowManager.isMissionControlOpen()) windowManager.dismissMissionControl();
    }

    boolean launchWebUrl(String rawUrl) {
        if (!MacDesktopStore.isValidWebUrl(rawUrl)) {
            Toast.makeText(act, "Invalid URL", Toast.LENGTH_SHORT).show();
            return false;
        }
        android.net.Uri uri = android.net.Uri.parse(rawUrl.trim());
        Intent chrome = new Intent(Intent.ACTION_VIEW, uri)
                .setPackage(MacDesktopStore.CHROME_PKG)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            act.startActivity(chrome);
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            Intent any = new Intent(Intent.ACTION_VIEW, uri)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                act.startActivity(any);
                return true;
            } catch (ActivityNotFoundException | SecurityException e2) {
                Toast.makeText(act, "Chrome is not available", Toast.LENGTH_SHORT).show();
                return false;
            }
        }
    }

    private void launchPackage(String pkg) {
        PackageManager pm = act.getPackageManager();
        Intent intent = pm.getLeanbackLaunchIntentForPackage(pkg);
        if (intent == null) intent = pm.getLaunchIntentForPackage(pkg);
        if (intent == null) {
            Toast.makeText(act, "App not installed: " + pkg, Toast.LENGTH_SHORT).show();
            return;
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        safeStart(intent);
    }

    private void switchToGoogleTv() {
        Intent intent = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .setComponent(new ComponentName(STOCK_PKG, STOCK_ACT))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            act.startActivity(intent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(act, "Google TV Home unavailable", Toast.LENGTH_SHORT).show();
        }
    }

    private void openAssistant() {
        Intent intent = new Intent(Intent.ACTION_VOICE_COMMAND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            act.startActivity(intent);
        } catch (ActivityNotFoundException e) {
            launchPackage("com.google.android.katniss");
        }
    }

    private void safeStart(Intent intent) {
        try {
            act.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(act, "Unable to open", Toast.LENGTH_SHORT).show();
        }
    }

    void refreshDynamicData() {
        if (worldClock != null) worldClock.invalidate();
        if (calendarView != null) calendarView.invalidate();
        updateWifiStatus();
        updateSystemStats();
    }

    private void updateWifiStatus() {
        if (wifiPill == null) return;
        String text = "Wi-Fi";
        try {
            ConnectivityManager cm = (ConnectivityManager) act.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network net = cm != null ? cm.getActiveNetwork() : null;
            NetworkCapabilities nc = cm != null && net != null ? cm.getNetworkCapabilities(net) : null;
            if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                WifiManager wm = (WifiManager) act.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                WifiInfo info = wm != null ? wm.getConnectionInfo() : null;
                String ssid = info != null ? info.getSSID() : null;
                if (!TextUtils.isEmpty(ssid) && !"<unknown ssid>".equals(ssid)) {
                    text = "\u25CE " + ssid.replace("\"", "");
                } else {
                    text = "\u25CE Connected";
                }
            } else if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                text = "Ethernet";
            } else {
                text = "Offline";
            }
        } catch (SecurityException ignored) {
            text = "Wi-Fi";
        }
        wifiPill.setText(text);
    }

    private void updateSystemStats() {
        if (sysLine1 == null) return;
        ActivityManager am = (ActivityManager) act.getSystemService(Context.ACTIVITY_SERVICE);
        if (am != null) {
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            long totalMb = mi.totalMem / (1024L * 1024L);
            long usedMb = (mi.totalMem - mi.availMem) / (1024L * 1024L);
            sysLine1.setText(String.format(Locale.ENGLISH, "RAM: %d / %d MB", usedMb, totalMb));
        }
        try {
            StatFs sf = new StatFs(Environment.getDataDirectory().getPath());
            long freeMb = sf.getAvailableBytes() / (1024L * 1024L);
            sysLine2.setText(String.format(Locale.ENGLISH, "Storage free: %.1f GB", freeMb / 1024.0));
        } catch (RuntimeException ignored) {
            sysLine2.setText("Storage: unavailable");
        }
        String dns = Settings.Global.getString(act.getContentResolver(), "private_dns_specifier");
        String dnsMode = Settings.Global.getString(act.getContentResolver(), "private_dns_mode");
        String dnsLabel = "hostname".equals(dnsMode) && !TextUtils.isEmpty(dns) ? dns : "Automatic";
        sysLine3.setText("DNS: " + dnsLabel);
    }

    private void registerTimeTick() {
        if (tickRegistered) return;
        if (tickReceiver == null) {
            tickReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    refreshDynamicData();
                }
            };
        }
        IntentFilter f = new IntentFilter(Intent.ACTION_TIME_TICK);
        f.addAction(Intent.ACTION_DATE_CHANGED);
        f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            act.registerReceiver(tickReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            act.registerReceiver(tickReceiver, f);
        }
        tickRegistered = true;
    }

    private void unregisterTimeTick() {
        if (!tickRegistered || tickReceiver == null) return;
        try { act.unregisterReceiver(tickReceiver); } catch (IllegalArgumentException ignored) {}
        tickRegistered = false;
    }

    private void registerStorageHotplug() {
        if (storageRegistered) return;
        if (storageHotplugReceiver == null) {
            storageHotplugReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    refreshUsbAndSystemDock();
                    if (finderWindow != null) finderWindow.onUsbStateChanged();
                }
            };
        }
        IntentFilter sf = new IntentFilter();
        sf.addAction(Intent.ACTION_MEDIA_MOUNTED);
        sf.addAction(Intent.ACTION_MEDIA_UNMOUNTED);
        sf.addAction(Intent.ACTION_MEDIA_REMOVED);
        sf.addAction(Intent.ACTION_MEDIA_EJECT);
        sf.addDataScheme("file");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            act.registerReceiver(storageHotplugReceiver, sf, Context.RECEIVER_NOT_EXPORTED);
        } else {
            act.registerReceiver(storageHotplugReceiver, sf);
        }
        storageRegistered = true;
    }

    private void unregisterStorageHotplug() {
        if (!storageRegistered || storageHotplugReceiver == null) return;
        try { act.unregisterReceiver(storageHotplugReceiver); } catch (IllegalArgumentException ignored) {}
        storageRegistered = false;
    }

    void onHostStart() {
        registerTimeTick();
        registerStorageHotplug();
        refreshDynamicData();
        refreshUsbAndSystemDock();
    }

    void onHostResume() {
        refreshDynamicData();
        refreshUsbAndSystemDock();
        if (windowManager != null) windowManager.onHostResume();
    }

    void onHostPause() {
        if (windowManager != null) windowManager.onHostPause();
    }

    void onHostStop() {
        unregisterTimeTick();
        unregisterStorageHotplug();
    }

    void onTrimMemory(int level) {
        if (windowManager != null) windowManager.onTrimMemory(level);
    }

    void showInputsOverlay() {
        closeDialog();
        Dialog d = new Dialog(act);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(px(18), px(16), px(18), px(14));
        box.setBackground(roundBox(0xEA1A2044, 0x66FFFFFF, 20, 1));

        TextView title = new TextView(act);
        title.setText("Inputs & Sources");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(15f);
        title.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        box.addView(title);

        LinearLayout list = new LinearLayout(act);
        list.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lLp.topMargin = px(10);

        TvInputManager tim = (TvInputManager) act.getSystemService(Context.TV_INPUT_SERVICE);
        if (tim != null) {
            for (TvInputInfo info : tim.getTvInputList()) {
                if (!info.isPassthroughInput()) continue;
                CharSequence labelCs = info.loadLabel(act);
                String label = labelCs != null ? labelCs.toString() : info.getId();
                String id = info.getId();
                list.addView(buildAppRow(new AppEntry(id, label, null, () -> {
                    Intent i = new Intent(Intent.ACTION_VIEW,
                            TvContract.buildChannelUriForPassthroughInput(id))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    safeStart(i);
                }), d));
            }
        }
        // Live TV tuner app
        list.addView(buildAppRow(new AppEntry("com.mediatek.wwtv.tvcenter", "Live TV", null,
                () -> launchPackage("com.mediatek.wwtv.tvcenter")), d));

        box.addView(list, lLp);
        d.setContentView(box);
        styleDialog(d, px(360));
        d.show();
        activeDialog = d;
        if (list.getChildCount() > 0) list.getChildAt(0).requestFocus();
    }

    private void hideFullscreenOverlay() {
        if (fullscreenLayer == null || fullscreenLayer.getVisibility() != View.VISIBLE) return;
        fullscreenLayer.removeAllViews();
        fullscreenLayer.setVisibility(View.GONE);
    }

    private boolean isFullscreenActive() {
        return fullscreenLayer != null && fullscreenLayer.getVisibility() == View.VISIBLE;
    }

    /** Pure-Java back/escape action ordering for fullscreen overlay (tested on JVM). */
    static String resolveOverlayAction(boolean fullscreenActive, boolean escapeKey, boolean webViewFocused) {
        if (fullscreenActive) return "exit_fullscreen";
        if (escapeKey && webViewFocused) return "pass_to_webview";
        return "delegate";
    }

    /** Routes Ctrl+Up (Mission Control), Alt+Tab (window cycle), and Escape cleanly; Escape always exits fullscreen. */
    boolean handleKeyEvent(KeyEvent ev) {
        if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
        int code = ev.getKeyCode();
        View cur = act.getCurrentFocus();
        if (code == KeyEvent.KEYCODE_ESCAPE) {
            String actKind = resolveOverlayAction(isFullscreenActive(), true, cur instanceof android.webkit.WebView);
            if ("exit_fullscreen".equals(actKind)) return handleBack();
            if ("pass_to_webview".equals(actKind)) return false;
            if (cur instanceof EditText) return false;
            return handleBack();
        }
        if (cur instanceof EditText) return false;
        if (ev.isCtrlPressed() && code == KeyEvent.KEYCODE_DPAD_UP) {
            if (windowManager != null) windowManager.toggleMissionControl();
            return true;
        }
        if (ev.isAltPressed() && code == KeyEvent.KEYCODE_TAB) {
            return windowManager != null && windowManager.cycleWindowFocus();
        }
        return false;
    }

    boolean handleBack() {
        if (isFullscreenActive()) {
            if (windowManager != null) windowManager.exitAllFullscreen();
            hideFullscreenOverlay();
            return true;
        }
        if (activeDialog != null && activeDialog.isShowing()) {
            activeDialog.dismiss();
            activeDialog = null;
            return true;
        }
        if (windowManager != null && windowManager.handleBack()) {
            return true;
        }
        if (!dockSlots.isEmpty() && !dockSlots.get(0).hasFocus()) {
            dockSlots.get(0).requestFocus();
        }
        return true;
    }

    void destroy() {
        closeDialog();
        if (fullscreenLayer != null) {
            fullscreenLayer.removeAllViews();
            fullscreenLayer.setVisibility(View.GONE);
        }
        if (windowManager != null) {
            windowManager.destroyAll();
            windowManager = null;
        }
        unregisterTimeTick();
        unregisterStorageHotplug();
        tickReceiver = null;
        storageHotplugReceiver = null;
    }

    private void closeDialog() {
        if (activeDialog != null && activeDialog.isShowing()) activeDialog.dismiss();
        activeDialog = null;
    }

    private void styleDialog(Dialog d, int widthPx) {
        Window w = d.getWindow();
        if (w == null) return;
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        WindowManager.LayoutParams lp = w.getAttributes();
        lp.width = widthPx;
        lp.gravity = Gravity.CENTER;
        w.setAttributes(lp);
    }

    private FrameLayout glassCard(int widthDp, int heightDp, int radiusDp) {
        FrameLayout f = new FrameLayout(act);
        f.setLayoutParams(new LinearLayout.LayoutParams(px(widthDp), px(heightDp)));
        f.setBackground(roundBox(0x366B7AC6, 0x4CFFFFFF, radiusDp, 1));
        return f;
    }

    private GradientDrawable roundBox(int fill, int stroke, int radiusDp, int strokeDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(px(radiusDp));
        if (strokeDp > 0 && stroke != 0) gd.setStroke(px(strokeDp), stroke);
        return gd;
    }

    private StateListDrawable focusStateBg(int normalFill, int focusFill, int normalStroke, int focusStroke, int radiusDp) {
        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_focused}, roundBox(focusFill, focusStroke, radiusDp, 2));
        sld.addState(new int[]{android.R.attr.state_pressed}, roundBox(focusFill, focusStroke, radiusDp, 2));
        sld.addState(new int[]{}, roundBox(normalFill, normalStroke, radiusDp, normalStroke == 0 ? 0 : 1));
        return sld;
    }

    private void scaleSimple(View v, boolean focused, float scale) {
        v.animate().cancel();
        v.animate().scaleX(focused ? scale : 1f).scaleY(focused ? scale : 1f).setDuration(110).start();
    }
}
