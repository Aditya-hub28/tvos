package com.gathin.tvhome;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.MediaController;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * macOS Finder-inspired USB-only File Manager window living inside {@link MacWindowManager}.
 * Strictly excludes APK installation/management and internal-storage user-file destinations.
 */
final class MacFinderWindow extends LinearLayout implements MacWindow.Lifecycle {
    interface Host {
        void onRequestPickUsb();
        void onOpenPreviewWindow(String id, String title, String glyph, View content, MacWindow.Lifecycle lc);
    }

    private final Context ctx;
    private final float dp;
    private final Host host;
    private final MacFinderSaf saf;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "mac-finder-io");
        t.setDaemon(true);
        return t;
    });

    private final TextView breadcrumb;
    private final EditText searchBox;
    private final TextView btnSort;
    private final TextView btnView;
    private final LinearLayout sidebar;
    private final LinearLayout mainHost;
    private final ScrollView listScroll;
    private final LinearLayout itemsContainer;
    private final LinearLayout usbPrompt;
    private final LinearLayout progressBarRow;
    private final ProgressBar progressBar;
    private final TextView progressText;
    private final LinearLayout pageBar;
    private final TextView pageLabel;
    private final TextView footer;

    private Uri treeUri;
    private String currentDocId;
    private String currentParentDocId;
    private String currentLabel = "USB Root";
    private boolean inTrash;
    private final Deque<String[]> backStack = new ArrayDeque<>();
    private final Deque<String[]> fwdStack = new ArrayDeque<>();
    private final List<MacFinderModel.Entry> rawEntries = new ArrayList<>();
    private List<MacFinderModel.Entry> filteredEntries = new ArrayList<>();
    private final Set<String> selectedDocIds = new LinkedHashSet<>();
    private MacFinderModel.Clipboard clipboard;
    private int sortBy = MacFinderModel.SORT_NAME;
    private boolean sortAsc = true;
    private int viewMode = MacFinderModel.VIEW_LIST;
    private int currentPage = 0;
    private long freeBytes = -1L;
    private long totalBytes = -1L;
    private AtomicBoolean activeCancel = new AtomicBoolean(false);
    private volatile boolean destroyed;

    MacFinderWindow(Context ctx, Host host) {
        super(ctx);
        this.ctx = ctx;
        this.dp = ctx.getResources().getDisplayMetrics().density;
        this.host = host;
        this.saf = new MacFinderSaf(ctx);

        setOrientation(VERTICAL);
        setBackgroundColor(0xFF121731);

        // 1. Top Finder toolbar
        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(px(6), px(4), px(6), px(4));
        top.setBackgroundColor(0xFF1C2344);

        top.addView(toolBtn("\u25C0", this::goBack), toolLp());
        top.addView(toolBtn("\u25B6", this::goForward), toolLp());
        top.addView(toolBtn("\u2B06", this::goUp), toolLp());

        breadcrumb = new TextView(ctx);
        breadcrumb.setTextColor(0xF0FFFFFF);
        breadcrumb.setTextSize(10.5f);
        breadcrumb.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        breadcrumb.setSingleLine(true);
        breadcrumb.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        breadcrumb.setPadding(px(6), 0, px(6), 0);
        top.addView(breadcrumb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        searchBox = new EditText(ctx);
        searchBox.setHint(R.string.mac_fm_search_hint);
        searchBox.setHintTextColor(0x88BAC6FF);
        searchBox.setTextColor(0xFFFFFFFF);
        searchBox.setTextSize(10f);
        searchBox.setSingleLine(true);
        searchBox.setPadding(px(8), px(2), px(8), px(2));
        searchBox.setBackground(roundBg(0xFF0E132B, 0x447B8CE0, 8));
        searchBox.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                currentPage = 0;
                renderEntries();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(px(110), px(24));
        sLp.rightMargin = px(4);
        top.addView(searchBox, sLp);

        btnSort = toolBtn("Sort", this::cycleSort);
        btnView = toolBtn(ctx.getString(R.string.mac_fm_grid), this::toggleViewMode);
        top.addView(btnSort, toolLp());
        top.addView(btnView, toolLp());
        top.addView(toolBtn(ctx.getString(R.string.mac_fm_select_all), this::selectAll), toolLp());
        top.addView(toolBtn(ctx.getString(R.string.mac_fm_new_folder), () -> promptCreate(true)), toolLp());
        top.addView(toolBtn(ctx.getString(R.string.mac_fm_new_txt), () -> promptCreate(false)), toolLp());
        top.addView(toolBtn("\u21BB", this::reload), toolLp());
        addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(34)));

        // 2. Async operation progress strip (hidden when idle)
        progressBarRow = new LinearLayout(ctx);
        progressBarRow.setOrientation(HORIZONTAL);
        progressBarRow.setGravity(Gravity.CENTER_VERTICAL);
        progressBarRow.setBackgroundColor(0xFF232C56);
        progressBarRow.setPadding(px(8), px(3), px(8), px(3));
        progressBarRow.setVisibility(View.GONE);
        progressBar = new ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBarRow.addView(progressBar, new LinearLayout.LayoutParams(px(140), px(8)));
        progressText = new TextView(ctx);
        progressText.setTextColor(0xE8FFFFFF);
        progressText.setTextSize(9.5f);
        progressText.setPadding(px(8), 0, px(8), 0);
        progressText.setSingleLine(true);
        progressBarRow.addView(progressText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        progressBarRow.addView(toolBtn(ctx.getString(R.string.mac_fm_cancel), () -> activeCancel.set(true)));
        addView(progressBarRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 3. Body: Sidebar + Main Area
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(HORIZONTAL);

        sidebar = new LinearLayout(ctx);
        sidebar.setOrientation(VERTICAL);
        sidebar.setBackgroundColor(0xFF161C3A);
        sidebar.setPadding(px(6), px(6), px(6), px(6));
        buildSidebar();
        body.addView(sidebar, new LinearLayout.LayoutParams(px(116), ViewGroup.LayoutParams.MATCH_PARENT));

        mainHost = new LinearLayout(ctx);
        mainHost.setOrientation(VERTICAL);
        mainHost.setBackgroundColor(0xFF101428);

        usbPrompt = buildUsbRequiredView();
        mainHost.addView(usbPrompt, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        listScroll = new ScrollView(ctx);
        itemsContainer = new LinearLayout(ctx);
        itemsContainer.setOrientation(VERTICAL);
        itemsContainer.setPadding(px(8), px(6), px(8), px(6));
        listScroll.addView(itemsContainer);
        mainHost.addView(listScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Pagination strip for large USB folders
        pageBar = new LinearLayout(ctx);
        pageBar.setOrientation(HORIZONTAL);
        pageBar.setGravity(Gravity.CENTER);
        pageBar.setBackgroundColor(0xFF151B38);
        pageBar.setPadding(px(6), px(2), px(6), px(2));
        pageBar.setVisibility(View.GONE);
        pageBar.addView(toolBtn(ctx.getString(R.string.mac_fm_prev_page), () -> {
            if (currentPage > 0) { currentPage--; renderEntries(); }
        }), toolLp());
        pageLabel = new TextView(ctx);
        pageLabel.setTextColor(0xCCFFFFFF);
        pageLabel.setTextSize(9.5f);
        pageLabel.setPadding(px(10), 0, px(10), 0);
        pageBar.addView(pageLabel);
        pageBar.addView(toolBtn(ctx.getString(R.string.mac_fm_next_page), () -> {
            int pages = Math.max(1, (filteredEntries.size() + MacFinderModel.PAGE_SIZE - 1) / MacFinderModel.PAGE_SIZE);
            if (currentPage + 1 < pages) { currentPage++; renderEntries(); }
        }), toolLp());
        mainHost.addView(pageBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(28)));

        body.addView(mainHost, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 4. Capacity footer
        footer = new TextView(ctx);
        footer.setTextColor(0xBBBAC6FF);
        footer.setTextSize(9.5f);
        footer.setPadding(px(10), px(3), px(10), px(3));
        footer.setBackgroundColor(0xFF181F3D);
        addView(footer, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(22)));

        onUsbStateChanged();
    }

    private void buildSidebar() {
        sidebar.removeAllViews();
        sidebar.addView(sideBtn("\uD83D\uDCBE " + ctx.getString(R.string.mac_fm_usb_root), this::openUsbRoot));
        sidebar.addView(sideBtn("\uD83D\uDDD1 " + ctx.getString(R.string.mac_fm_trash), this::openTrash));
        sidebar.addView(sideGap());
        if (!inTrash) {
            sidebar.addView(sideBtn(ctx.getString(R.string.mac_fm_copy), () -> setClipboard(MacFinderModel.CLIP_COPY)));
            sidebar.addView(sideBtn(ctx.getString(R.string.mac_fm_cut), () -> setClipboard(MacFinderModel.CLIP_CUT)));
            sidebar.addView(sideBtn(ctx.getString(R.string.mac_fm_paste), this::pasteClipboard));
            sidebar.addView(sideBtn(ctx.getString(R.string.mac_fm_dup), this::duplicateSelected));
            sidebar.addView(sideBtn(ctx.getString(R.string.mac_fm_rename), this::promptRenameSelected));
            sidebar.addView(sideBtn(ctx.getString(R.string.mac_fm_info), this::showInfoSelected));
            sidebar.addView(sideBtn(ctx.getString(R.string.mac_fm_del_trash), this::moveSelectedToTrash));
        } else {
            sidebar.addView(sideBtn(ctx.getString(R.string.mac_fm_restore), this::restoreSelectedFromTrash));
            sidebar.addView(sideBtn(ctx.getString(R.string.mac_fm_del_perm), this::confirmPermanentDelete));
            sidebar.addView(sideBtn(ctx.getString(R.string.mac_fm_empty_trash), this::confirmEmptyTrash));
        }
        sidebar.addView(sideGap());
        sidebar.addView(sideBtn(ctx.getString(R.string.mac_fm_select_usb), () -> {
            if (host != null) host.onRequestPickUsb();
        }));
    }

    private LinearLayout buildUsbRequiredView() {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(px(28), px(20), px(28), px(20));

        TextView icon = new TextView(ctx);
        icon.setText("\uD83D\uDCBE");
        icon.setTextSize(34f);
        box.addView(icon);

        TextView t = new TextView(ctx);
        t.setText(R.string.mac_fm_usb_req_title);
        t.setTextColor(0xFFFFFFFF);
        t.setTextSize(14f);
        t.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        t.setPadding(0, px(8), 0, px(4));
        box.addView(t);

        TextView b = new TextView(ctx);
        b.setText(R.string.mac_fm_usb_req_body);
        b.setTextColor(0xCCBAC6FF);
        b.setTextSize(10.5f);
        b.setGravity(Gravity.CENTER);
        box.addView(b);

        TextView pick = toolBtn(ctx.getString(R.string.mac_fm_select_usb), () -> {
            if (host != null) host.onRequestPickUsb();
        });
        pick.setPadding(px(16), px(7), px(16), px(7));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = px(14);
        box.addView(pick, lp);
        return box;
    }

    void onUsbTreePicked(Uri uri, int flags) {
        if (!saf.persistTreeUri(uri, flags)) {
            Toast.makeText(ctx, R.string.mac_fm_primary_blocked, Toast.LENGTH_LONG).show();
            return;
        }
        backStack.clear();
        fwdStack.clear();
        onUsbStateChanged();
    }

    void onUsbStateChanged() {
        activeCancel.set(true);
        Uri valid = saf.getValidTreeUri();
        if (valid == null) {
            treeUri = null;
            currentDocId = null;
            rawEntries.clear();
            filteredEntries.clear();
            selectedDocIds.clear();
            showUsbPrompt(true);
            breadcrumb.setText(R.string.mac_fm_usb_req_title);
            footer.setText(R.string.mac_fm_usb_lost);
            return;
        }
        treeUri = valid;
        inTrash = false;
        buildSidebar();
        showUsbPrompt(false);
        currentDocId = saf.getLastDirDoc(valid);
        currentParentDocId = DocumentsContract.getTreeDocumentId(valid);
        currentLabel = ctx.getString(R.string.mac_fm_usb_root);
        reload();
    }

    private void showUsbPrompt(boolean show) {
        usbPrompt.setVisibility(show ? View.VISIBLE : View.GONE);
        listScroll.setVisibility(show ? View.GONE : View.VISIBLE);
        if (show) pageBar.setVisibility(View.GONE);
    }

    private void openUsbRoot() {
        if (treeUri == null) { onUsbStateChanged(); return; }
        navigateTo(DocumentsContract.getTreeDocumentId(treeUri), ctx.getString(R.string.mac_fm_usb_root), false, true);
    }

    private void openTrash() {
        if (treeUri == null) { Toast.makeText(ctx, R.string.mac_fm_usb_req_title, Toast.LENGTH_SHORT).show(); return; }
        runIo("Opening Trash…", () -> {
            String trashId = saf.ensureTrashDir(treeUri);
            ui.post(() -> navigateTo(trashId, ctx.getString(R.string.mac_fm_trash), true, true));
        });
    }

    private void navigateTo(String docId, String label, boolean trashMode, boolean pushHistory) {
        if (treeUri == null || docId == null) return;
        if (pushHistory && currentDocId != null && !currentDocId.equals(docId)) {
            backStack.push(new String[]{currentDocId, currentLabel, inTrash ? "1" : "0"});
            fwdStack.clear();
        }
        currentParentDocId = currentDocId;
        currentDocId = docId;
        currentLabel = label;
        inTrash = trashMode;
        currentPage = 0;
        selectedDocIds.clear();
        if (!inTrash) saf.saveLastDirDoc(docId);
        buildSidebar();
        reload();
    }

    private void goBack() {
        if (backStack.isEmpty()) return;
        fwdStack.push(new String[]{currentDocId, currentLabel, inTrash ? "1" : "0"});
        String[] prev = backStack.pop();
        navigateTo(prev[0], prev[1], "1".equals(prev[2]), false);
    }

    private void goForward() {
        if (fwdStack.isEmpty()) return;
        backStack.push(new String[]{currentDocId, currentLabel, inTrash ? "1" : "0"});
        String[] next = fwdStack.pop();
        navigateTo(next[0], next[1], "1".equals(next[2]), false);
    }

    private void goUp() {
        if (treeUri == null) return;
        String rootDoc = DocumentsContract.getTreeDocumentId(treeUri);
        if (inTrash || rootDoc.equals(currentDocId)) {
            openUsbRoot();
            return;
        }
        if (currentParentDocId != null && !currentParentDocId.equals(currentDocId)) {
            navigateTo(currentParentDocId, ctx.getString(R.string.mac_fm_usb_root), false, true);
        } else {
            openUsbRoot();
        }
    }

    private void reload() {
        if (treeUri == null || currentDocId == null) { onUsbStateChanged(); return; }
        final Uri u = treeUri;
        final String d = currentDocId;
        final boolean trashView = inTrash;
        breadcrumb.setText(currentLabel);
        io.execute(() -> {
            try {
                List<MacFinderModel.Entry> list = saf.listChildren(u, d);
                long[] sp = saf.querySpace(u, d);
                if (destroyed) return;
                ui.post(() -> {
                    rawEntries.clear();
                    rawEntries.addAll(list);
                    freeBytes = sp[0];
                    totalBytes = sp[1];
                    renderEntries();
                    updateFooter(trashView);
                });
            } catch (IOException e) {
                if (destroyed) return;
                ui.post(() -> {
                    Toast.makeText(ctx, R.string.mac_fm_usb_lost, Toast.LENGTH_SHORT).show();
                    onUsbStateChanged();
                });
            }
        });
    }

    private void updateFooter(boolean trashView) {
        if (freeBytes >= 0 && totalBytes > 0) {
            footer.setText(ctx.getString(R.string.mac_fm_cap,
                    MacFinderModel.formatBytes(freeBytes),
                    MacFinderModel.formatBytes(totalBytes),
                    filteredEntries.size()));
        } else {
            footer.setText(ctx.getString(R.string.mac_fm_cap_unknown, filteredEntries.size()));
        }
        if (trashView) breadcrumb.setText(R.string.mac_fm_trash);
    }

    private void renderEntries() {
        itemsContainer.removeAllViews();
        filteredEntries = MacFinderModel.filterAndSort(
                rawEntries, searchBox.getText().toString(), sortBy, sortAsc, !inTrash);

        if (filteredEntries.isEmpty()) {
            TextView empty = new TextView(ctx);
            empty.setText(R.string.mac_fm_empty);
            empty.setTextColor(0xAAFFFFFF);
            empty.setTextSize(11.5f);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, px(40), 0, 0);
            itemsContainer.addView(empty);
            pageBar.setVisibility(View.GONE);
            return;
        }

        int totalPages = Math.max(1, (filteredEntries.size() + MacFinderModel.PAGE_SIZE - 1) / MacFinderModel.PAGE_SIZE);
        if (currentPage >= totalPages) currentPage = totalPages - 1;
        List<MacFinderModel.Entry> slice = MacFinderModel.pageSlice(filteredEntries, currentPage, MacFinderModel.PAGE_SIZE);
        pageBar.setVisibility(totalPages > 1 ? View.VISIBLE : View.GONE);
        pageLabel.setText(ctx.getString(R.string.mac_fm_page_lbl, currentPage + 1, totalPages));

        if (viewMode == MacFinderModel.VIEW_GRID) {
            int cols = 4;
            for (int r = 0; r < slice.size(); r += cols) {
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(HORIZONTAL);
                for (int c = 0; c < cols && r + c < slice.size(); c++) {
                    row.addView(buildGridTile(slice.get(r + c)));
                }
                itemsContainer.addView(row);
            }
        } else {
            for (MacFinderModel.Entry e : slice) {
                itemsContainer.addView(buildListRow(e));
            }
        }
    }

    private View buildListRow(MacFinderModel.Entry e) {
        boolean sel = selectedDocIds.contains(e.docId);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(px(8), px(6), px(8), px(6));
        row.setFocusable(true);
        row.setClickable(true);
        row.setBackground(itemBg(sel));

        TextView icon = new TextView(ctx);
        icon.setText(glyphFor(e));
        icon.setTextSize(14f);
        row.addView(icon, new LinearLayout.LayoutParams(px(26), ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView name = new TextView(ctx);
        name.setText(e.name);
        name.setTextColor(0xF5FFFFFF);
        name.setTextSize(11f);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView size = new TextView(ctx);
        size.setText(e.isDir ? "--" : MacFinderModel.formatBytes(e.size));
        size.setTextColor(0xBBBAC6FF);
        size.setTextSize(10f);
        row.addView(size, new LinearLayout.LayoutParams(px(72), ViewGroup.LayoutParams.WRAP_CONTENT));

        attachItemInteractions(row, e);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = px(2);
        row.setLayoutParams(lp);
        return row;
    }

    private View buildGridTile(MacFinderModel.Entry e) {
        boolean sel = selectedDocIds.contains(e.docId);
        LinearLayout tile = new LinearLayout(ctx);
        tile.setOrientation(VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(px(6), px(8), px(6), px(6));
        tile.setFocusable(true);
        tile.setClickable(true);
        tile.setBackground(itemBg(sel));

        TextView icon = new TextView(ctx);
        icon.setText(glyphFor(e));
        icon.setTextSize(22f);
        tile.addView(icon);

        TextView name = new TextView(ctx);
        name.setText(e.name);
        name.setTextColor(0xF5FFFFFF);
        name.setTextSize(9.5f);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        name.setGravity(Gravity.CENTER);
        tile.addView(name);

        attachItemInteractions(tile, e);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(128), px(84));
        lp.setMargins(px(4), px(4), px(4), px(4));
        tile.setLayoutParams(lp);
        return tile;
    }

    private void attachItemInteractions(View v, MacFinderModel.Entry e) {
        v.setOnClickListener(view -> {
            if (selectedDocIds.contains(e.docId) && selectedDocIds.size() == 1) {
                openEntry(e);
            } else {
                selectedDocIds.clear();
                selectedDocIds.add(e.docId);
                renderEntries();
            }
        });
        v.setOnLongClickListener(view -> {
            showContextMenu(e);
            return true;
        });
        v.setOnGenericMotionListener((view, ev) -> {
            if (ev.getActionMasked() == MotionEvent.ACTION_BUTTON_PRESS
                    && ev.getButtonState() == MotionEvent.BUTTON_SECONDARY) {
                showContextMenu(e);
                return true;
            }
            return false;
        });
    }

    private void showContextMenu(MacFinderModel.Entry e) {
        if (!selectedDocIds.contains(e.docId)) {
            selectedDocIds.clear();
            selectedDocIds.add(e.docId);
            renderEntries();
        }
        String[] opts = inTrash
                ? new String[]{ctx.getString(R.string.mac_fm_restore), ctx.getString(R.string.mac_fm_del_perm), ctx.getString(R.string.mac_fm_info)}
                : new String[]{"Open", ctx.getString(R.string.mac_fm_copy), ctx.getString(R.string.mac_fm_cut),
                ctx.getString(R.string.mac_fm_dup), ctx.getString(R.string.mac_fm_rename),
                ctx.getString(R.string.mac_fm_info), ctx.getString(R.string.mac_fm_del_trash)};
        new AlertDialog.Builder(ctx)
                .setTitle(e.name)
                .setItems(opts, (d, which) -> {
                    if (inTrash) {
                        if (which == 0) restoreSelectedFromTrash();
                        else if (which == 1) confirmPermanentDelete();
                        else showInfoSelected();
                    } else {
                        switch (which) {
                            case 0: openEntry(e); break;
                            case 1: setClipboard(MacFinderModel.CLIP_COPY); break;
                            case 2: setClipboard(MacFinderModel.CLIP_CUT); break;
                            case 3: duplicateSelected(); break;
                            case 4: promptRenameSelected(); break;
                            case 5: showInfoSelected(); break;
                            case 6: moveSelectedToTrash(); break;
                            default: break;
                        }
                    }
                }).show();
    }

    private void openEntry(MacFinderModel.Entry e) {
        if (e.isDir) {
            navigateTo(e.docId, e.name, inTrash, true);
            return;
        }
        String kind = MacFinderModel.previewType(e.name, e.mime);
        if (MacFinderModel.PREVIEW_UNSUPPORTED.equals(kind)) {
            Toast.makeText(ctx, R.string.mac_fm_unsupported, Toast.LENGTH_SHORT).show();
            return;
        }
        if (MacFinderModel.PREVIEW_TEXT.equals(kind)) openTextPreview(e);
        else if (MacFinderModel.PREVIEW_IMAGE.equals(kind)) openImagePreview(e);
        else if (MacFinderModel.PREVIEW_VIDEO.equals(kind)) openVideoPreview(e);
        else if (MacFinderModel.PREVIEW_PDF.equals(kind)) openPdfPreview(e);
        else if (MacFinderModel.PREVIEW_ZIP.equals(kind)) openZipPreview(e);
    }

    private void openTextPreview(MacFinderModel.Entry e) {
        io.execute(() -> {
            try {
                String text = saf.readTextPreview(e.uri);
                ui.post(() -> {
                    ScrollView sv = new ScrollView(ctx);
                    TextView tv = new TextView(ctx);
                    tv.setText(text);
                    tv.setTextColor(0xF0FFFFFF);
                    tv.setTextSize(10.5f);
                    tv.setTypeface(Typeface.MONOSPACE);
                    tv.setPadding(px(10), px(8), px(10), px(8));
                    sv.addView(tv);
                    host.onOpenPreviewWindow("preview:" + e.docId, e.name, "\uD83D\uDCC4", sv, null);
                });
            } catch (IOException ex) {
                ui.post(() -> Toast.makeText(ctx, ctx.getString(R.string.mac_fm_op_err, ex.getMessage()), Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void openImagePreview(MacFinderModel.Entry e) {
        io.execute(() -> {
            Bitmap bmp = null;
            try {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inJustDecodeBounds = true;
                try (InputStream i1 = ctx.getContentResolver().openInputStream(Uri.parse(e.uri))) {
                    BitmapFactory.decodeStream(i1, null, opts);
                }
                int sample = 1;
                while (opts.outWidth / sample > 1024 || opts.outHeight / sample > 640) sample *= 2;
                opts.inJustDecodeBounds = false;
                opts.inSampleSize = sample;
                try (InputStream i2 = ctx.getContentResolver().openInputStream(Uri.parse(e.uri))) {
                    bmp = BitmapFactory.decodeStream(i2, null, opts);
                }
            } catch (Exception ignored) {}
            final Bitmap result = bmp;
            ui.post(() -> {
                if (result == null) {
                    Toast.makeText(ctx, R.string.mac_fm_unsupported, Toast.LENGTH_SHORT).show();
                    return;
                }
                ImageView iv = new ImageView(ctx);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iv.setImageBitmap(result);
                host.onOpenPreviewWindow("preview:" + e.docId, e.name, "\uD83D\uDDBC", iv,
                        new MacWindow.Lifecycle() {
                            @Override public void onDestroyContent() {
                                iv.setImageDrawable(null);
                                if (!result.isRecycled()) result.recycle();
                            }
                        });
            });
        });
    }

    private void openVideoPreview(MacFinderModel.Entry e) {
        FrameLayout box = new FrameLayout(ctx);
        VideoView vv = new VideoView(ctx);
        vv.setMediaController(new MediaController(ctx));
        vv.setVideoURI(Uri.parse(e.uri));
        box.addView(vv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        vv.setOnPreparedListener(mp -> vv.start());
        vv.setOnErrorListener((mp, what, extra) -> {
            Toast.makeText(ctx, R.string.mac_fm_unsupported, Toast.LENGTH_SHORT).show();
            return true;
        });
        host.onOpenPreviewWindow("preview:" + e.docId, e.name, "\uD83C\uDFAC", box,
                new MacWindow.Lifecycle() {
                    @Override public void onHostPause() { vv.pause(); }
                    @Override public void onDestroyContent() { vv.stopPlayback(); }
                    @Override public boolean usesHardwareSurface() { return true; }
                });
    }

    private void openPdfPreview(MacFinderModel.Entry e) {
        io.execute(() -> {
            try {
                ParcelFileDescriptor pfd = ctx.getContentResolver().openFileDescriptor(Uri.parse(e.uri), "r");
                if (pfd == null) throw new IOException("Cannot open PDF");
                PdfRenderer renderer = new PdfRenderer(pfd);
                int count = renderer.getPageCount();
                if (count <= 0) {
                    renderer.close();
                    pfd.close();
                    throw new IOException("Empty PDF");
                }
                final int[] idx = {0};
                final Bitmap[] curBmp = {null};
                ui.post(() -> {
                    LinearLayout box = new LinearLayout(ctx);
                    box.setOrientation(VERTICAL);
                    ImageView iv = new ImageView(ctx);
                    iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    TextView pageTv = new TextView(ctx);
                    pageTv.setTextColor(0xFFFFFFFF);
                    pageTv.setTextSize(10f);

                    Runnable showPage = () -> {
                        if (curBmp[0] != null && !curBmp[0].isRecycled()) curBmp[0].recycle();
                        PdfRenderer.Page p = renderer.openPage(idx[0]);
                        int w = Math.min(800, p.getWidth());
                        int h = Math.max(100, Math.round(w * (p.getHeight() / (float) p.getWidth())));
                        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                        b.eraseColor(0xFFFFFFFF);
                        p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                        p.close();
                        curBmp[0] = b;
                        iv.setImageBitmap(b);
                        pageTv.setText(ctx.getString(R.string.mac_fm_page_lbl, idx[0] + 1, count));
                    };

                    LinearLayout nav = new LinearLayout(ctx);
                    nav.setOrientation(HORIZONTAL);
                    nav.setGravity(Gravity.CENTER);
                    nav.addView(toolBtn(ctx.getString(R.string.mac_fm_prev_page), () -> {
                        if (idx[0] > 0) { idx[0]--; showPage.run(); }
                    }), toolLp());
                    nav.addView(pageTv);
                    nav.addView(toolBtn(ctx.getString(R.string.mac_fm_next_page), () -> {
                        if (idx[0] + 1 < count) { idx[0]++; showPage.run(); }
                    }), toolLp());
                    box.addView(nav, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(30)));
                    box.addView(iv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
                    showPage.run();

                    host.onOpenPreviewWindow("preview:" + e.docId, e.name, "\uD83D\uDCD5", box,
                            new MacWindow.Lifecycle() {
                                @Override public void onDestroyContent() {
                                    iv.setImageDrawable(null);
                                    if (curBmp[0] != null && !curBmp[0].isRecycled()) curBmp[0].recycle();
                                    try { renderer.close(); } catch (Exception ignored) {}
                                    try { pfd.close(); } catch (Exception ignored) {}
                                }
                            });
                });
            } catch (Exception ex) {
                ui.post(() -> Toast.makeText(ctx, R.string.mac_fm_unsupported, Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void openZipPreview(MacFinderModel.Entry e) {
        io.execute(() -> {
            try {
                List<MacFinderModel.ZipItem> items = saf.listZip(e.uri);
                ui.post(() -> {
                    LinearLayout box = new LinearLayout(ctx);
                    box.setOrientation(VERTICAL);
                    final String[] chosen = {null};

                    LinearLayout bar = new LinearLayout(ctx);
                    bar.setOrientation(HORIZONTAL);
                    bar.addView(toolBtn(ctx.getString(R.string.mac_fm_extract_all), () -> extractZipToUsb(e, null)), toolLp());
                    bar.addView(toolBtn(ctx.getString(R.string.mac_fm_extract_sel), () -> {
                        if (chosen[0] != null) extractZipToUsb(e, chosen[0]);
                    }), toolLp());
                    box.addView(bar);

                    ScrollView sv = new ScrollView(ctx);
                    LinearLayout list = new LinearLayout(ctx);
                    list.setOrientation(VERTICAL);
                    for (MacFinderModel.ZipItem zi : items) {
                        TextView tv = new TextView(ctx);
                        tv.setText((zi.isDir ? "\uD83D\uDCC1 " : "\uD83D\uDCC4 ") + zi.safePath);
                        tv.setTextColor(0xF0FFFFFF);
                        tv.setTextSize(10f);
                        tv.setPadding(px(8), px(4), px(8), px(4));
                        tv.setFocusable(true);
                        tv.setOnClickListener(v -> chosen[0] = zi.safePath);
                        list.addView(tv);
                    }
                    sv.addView(list);
                    box.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
                    host.onOpenPreviewWindow("zip:" + e.docId, e.name, "\uD83D\uDCE6", box, null);
                });
            } catch (IOException ex) {
                ui.post(() -> Toast.makeText(ctx, ctx.getString(R.string.mac_fm_op_err, ex.getMessage()), Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void extractZipToUsb(MacFinderModel.Entry zipEntry, String onlyEntry) {
        if (treeUri == null || currentDocId == null) return;
        runIo("Extracting…", () -> {
            int n = saf.extractZip(treeUri, currentDocId, zipEntry.uri, onlyEntry, activeCancel,
                    (lbl, done, tot) -> updateProgress(lbl, done, tot));
            ui.post(() -> {
                Toast.makeText(ctx, "Extracted " + n + " file(s) to USB", Toast.LENGTH_SHORT).show();
                reload();
            });
        });
    }

    // ---- File operations (all async on USB only) ----

    private List<MacFinderModel.Entry> selectedEntries() {
        List<MacFinderModel.Entry> out = new ArrayList<>();
        for (MacFinderModel.Entry e : rawEntries) {
            if (selectedDocIds.contains(e.docId)) out.add(e);
        }
        return out;
    }

    private void selectAll() {
        selectedDocIds.clear();
        for (MacFinderModel.Entry e : filteredEntries) selectedDocIds.add(e.docId);
        renderEntries();
    }

    private void setClipboard(String mode) {
        List<MacFinderModel.Entry> sel = selectedEntries();
        if (sel.isEmpty()) return;
        clipboard = new MacFinderModel.Clipboard(mode, sel);
        Toast.makeText(ctx, (MacFinderModel.CLIP_CUT.equals(mode) ? "Cut " : "Copied ") + sel.size() + " item(s)", Toast.LENGTH_SHORT).show();
    }

    private void pasteClipboard() {
        if (treeUri == null || currentDocId == null || clipboard == null || clipboard.isEmpty()) return;
        final MacFinderModel.Clipboard clip = clipboard;
        final String dest = currentDocId;
        runIo("Pasting…", () -> {
            for (MacFinderModel.Entry e : clip.items) {
                if (activeCancel.get()) break;
                if (MacFinderModel.CLIP_CUT.equals(clip.mode)) {
                    saf.moveOrCopyDelete(treeUri, currentParentDocId != null ? currentParentDocId : dest,
                            dest, e, activeCancel, (l, d, t) -> updateProgress(l, d, t));
                } else {
                    saf.copyEntry(treeUri, dest, e, activeCancel, (l, d, t) -> updateProgress(l, d, t));
                }
            }
            if (MacFinderModel.CLIP_CUT.equals(clip.mode)) clipboard = null;
            ui.post(() -> {
                Toast.makeText(ctx, R.string.mac_fm_op_done, Toast.LENGTH_SHORT).show();
                reload();
            });
        });
    }

    private void duplicateSelected() {
        if (treeUri == null || currentDocId == null) return;
        List<MacFinderModel.Entry> sel = selectedEntries();
        if (sel.isEmpty()) return;
        runIo("Duplicating…", () -> {
            for (MacFinderModel.Entry e : sel) {
                if (activeCancel.get()) break;
                saf.copyEntry(treeUri, currentDocId, e, activeCancel, (l, d, t) -> updateProgress(l, d, t));
            }
            ui.post(this::reload);
        });
    }

    private void promptCreate(boolean isDir) {
        if (treeUri == null || currentDocId == null || inTrash) return;
        EditText in = new EditText(ctx);
        in.setHint(isDir ? "Folder name" : "notes.txt");
        new AlertDialog.Builder(ctx)
                .setTitle(isDir ? R.string.mac_fm_new_folder : R.string.mac_fm_new_txt)
                .setView(in)
                .setPositiveButton("Create", (d, w) -> {
                    String name = in.getText().toString().trim();
                    if (!MacFinderModel.isValidEntryName(name)) return;
                    runIo("Creating…", () -> {
                        if (isDir) saf.createFolder(treeUri, currentDocId, name);
                        else saf.createTextFile(treeUri, currentDocId, name);
                        ui.post(this::reload);
                    });
                })
                .setNegativeButton(R.string.mac_fm_cancel, null)
                .show();
    }

    private void promptRenameSelected() {
        List<MacFinderModel.Entry> sel = selectedEntries();
        if (treeUri == null || sel.size() != 1) return;
        MacFinderModel.Entry target = sel.get(0);
        EditText in = new EditText(ctx);
        in.setText(target.name);
        new AlertDialog.Builder(ctx)
                .setTitle(R.string.mac_fm_rename)
                .setView(in)
                .setPositiveButton(R.string.mac_save, (d, w) -> {
                    String n = in.getText().toString().trim();
                    if (!MacFinderModel.isValidEntryName(n)) return;
                    runIo("Renaming…", () -> {
                        saf.rename(treeUri, target.docId, n);
                        ui.post(this::reload);
                    });
                })
                .setNegativeButton(R.string.mac_fm_cancel, null)
                .show();
    }

    private void showInfoSelected() {
        List<MacFinderModel.Entry> sel = selectedEntries();
        if (sel.isEmpty()) return;
        MacFinderModel.Entry e = sel.get(0);
        new AlertDialog.Builder(ctx)
                .setTitle(R.string.mac_fm_info)
                .setMessage(ctx.getString(R.string.mac_fm_props, e.name, e.isDir ? "Folder" : "File",
                        MacFinderModel.formatBytes(e.size), e.mime))
                .setPositiveButton("OK", null)
                .show();
    }

    private void moveSelectedToTrash() {
        if (treeUri == null || currentDocId == null) return;
        List<MacFinderModel.Entry> sel = selectedEntries();
        if (sel.isEmpty()) return;
        runIo("Moving to Trash…", () -> {
            for (MacFinderModel.Entry e : sel) {
                if (activeCancel.get()) break;
                saf.moveToTrash(treeUri, currentDocId, e, activeCancel);
            }
            ui.post(this::reload);
        });
    }

    private void restoreSelectedFromTrash() {
        if (treeUri == null || currentDocId == null) return;
        List<MacFinderModel.Entry> sel = selectedEntries();
        if (sel.isEmpty()) return;
        runIo("Restoring…", () -> {
            for (MacFinderModel.Entry e : sel) {
                if (activeCancel.get()) break;
                saf.restoreFromTrash(treeUri, currentDocId, e, activeCancel);
            }
            ui.post(this::reload);
        });
    }

    private void confirmPermanentDelete() {
        List<MacFinderModel.Entry> sel = selectedEntries();
        if (treeUri == null || sel.isEmpty()) return;
        new AlertDialog.Builder(ctx)
                .setTitle(R.string.mac_fm_del_perm)
                .setMessage(ctx.getString(R.string.mac_fm_confirm_del, sel.size()))
                .setPositiveButton("Delete", (d, w) -> runIo("Deleting…", () -> {
                    for (MacFinderModel.Entry e : sel) {
                        if (activeCancel.get()) break;
                        saf.deletePermanent(treeUri, e.docId);
                    }
                    ui.post(this::reload);
                }))
                .setNegativeButton(R.string.mac_fm_cancel, null)
                .show();
    }

    private void confirmEmptyTrash() {
        if (treeUri == null) return;
        new AlertDialog.Builder(ctx)
                .setTitle(R.string.mac_fm_empty_trash)
                .setMessage(R.string.mac_fm_confirm_empty)
                .setPositiveButton("Empty", (d, w) -> runIo("Emptying Trash…", () -> {
                    saf.emptyTrash(treeUri, activeCancel);
                    ui.post(this::reload);
                }))
                .setNegativeButton(R.string.mac_fm_cancel, null)
                .show();
    }

    private void cycleSort() {
        sortBy = (sortBy + 1) % 4;
        String[] labels = {"Name", "Size", "Date", "Type"};
        btnSort.setText(labels[sortBy]);
        renderEntries();
    }

    private void toggleViewMode() {
        viewMode = viewMode == MacFinderModel.VIEW_LIST ? MacFinderModel.VIEW_GRID : MacFinderModel.VIEW_LIST;
        btnView.setText(viewMode == MacFinderModel.VIEW_GRID ? R.string.mac_fm_list : R.string.mac_fm_grid);
        renderEntries();
    }

    @FunctionalInterface
    private interface IoTask {
        void run() throws IOException;
    }

    private void runIo(String label, IoTask task) {
        activeCancel = new AtomicBoolean(false);
        progressText.setText(label);
        progressBar.setProgress(0);
        progressBarRow.setVisibility(View.VISIBLE);
        io.execute(() -> {
            try {
                task.run();
            } catch (IOException e) {
                ui.post(() -> Toast.makeText(ctx,
                        ctx.getString(R.string.mac_fm_op_err, e.getMessage() != null ? e.getMessage() : "I/O error"),
                        Toast.LENGTH_LONG).show());
            } finally {
                ui.post(() -> progressBarRow.setVisibility(View.GONE));
            }
        });
    }

    private void updateProgress(String label, long done, long total) {
        int pct = total > 0 ? (int) Math.min(100, (done * 100L) / total) : 50;
        ui.post(() -> {
            progressText.setText(label);
            progressBar.setProgress(pct);
        });
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent ev) {
        if (ev.getAction() == KeyEvent.ACTION_DOWN && !searchBox.hasFocus()) {
            int c = ev.getKeyCode();
            if (ev.isCtrlPressed() && c == KeyEvent.KEYCODE_C) { setClipboard(MacFinderModel.CLIP_COPY); return true; }
            if (ev.isCtrlPressed() && c == KeyEvent.KEYCODE_X) { setClipboard(MacFinderModel.CLIP_CUT); return true; }
            if (ev.isCtrlPressed() && c == KeyEvent.KEYCODE_V) { pasteClipboard(); return true; }
            if (ev.isCtrlPressed() && c == KeyEvent.KEYCODE_A) { selectAll(); return true; }
            if (c == KeyEvent.KEYCODE_FORWARD_DEL) {
                if (inTrash) confirmPermanentDelete();
                else moveSelectedToTrash();
                return true;
            }
            if (c == KeyEvent.KEYCODE_F2) { promptRenameSelected(); return true; }
            if (c == KeyEvent.KEYCODE_DEL) { goUp(); return true; }
        }
        return super.dispatchKeyEvent(ev);
    }

    @Override
    public void onDestroyContent() {
        destroyed = true;
        activeCancel.set(true);
        io.shutdownNow();
        rawEntries.clear();
        filteredEntries.clear();
        selectedDocIds.clear();
    }

    private String glyphFor(MacFinderModel.Entry e) {
        if (e.isDir) return "\uD83D\uDCC1";
        String k = MacFinderModel.previewType(e.name, e.mime);
        if (MacFinderModel.PREVIEW_IMAGE.equals(k)) return "\uD83D\uDDBC";
        if (MacFinderModel.PREVIEW_VIDEO.equals(k)) return "\uD83C\uDFAC";
        if (MacFinderModel.PREVIEW_PDF.equals(k)) return "\uD83D\uDCD5";
        if (MacFinderModel.PREVIEW_ZIP.equals(k)) return "\uD83D\uDCE6";
        return "\uD83D\uDCC4";
    }

    private TextView toolBtn(String text, Runnable onClick) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(0xF0FFFFFF);
        tv.setTextSize(9.5f);
        tv.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        tv.setPadding(px(7), px(3), px(7), px(3));
        tv.setGravity(Gravity.CENTER);
        tv.setFocusable(true);
        tv.setClickable(true);
        tv.setBackground(pillBg(0x2AFFFFFF));
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private TextView sideBtn(String text, Runnable onClick) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(0xE8FFFFFF);
        tv.setTextSize(9.5f);
        tv.setPadding(px(7), px(5), px(6), px(5));
        tv.setSingleLine(true);
        tv.setFocusable(true);
        tv.setClickable(true);
        tv.setBackground(pillBg(0x00000000));
        tv.setOnClickListener(v -> onClick.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = px(2);
        tv.setLayoutParams(lp);
        return tv;
    }

    private View sideGap() {
        View v = new View(ctx);
        v.setBackgroundColor(0x28FFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(1));
        lp.topMargin = px(5);
        lp.bottomMargin = px(5);
        v.setLayoutParams(lp);
        return v;
    }

    private LinearLayout.LayoutParams toolLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, px(24));
        lp.rightMargin = px(3);
        return lp;
    }

    private StateListDrawable itemBg(boolean selected) {
        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_focused}, roundBg(0x557088FF, 0xFFFFFFFF, 8));
        sld.addState(new int[]{android.R.attr.state_pressed}, roundBg(0x557088FF, 0xFFFFFFFF, 8));
        sld.addState(new int[]{}, roundBg(selected ? 0x445B78FF : 0x00000000, selected ? 0x88FFFFFF : 0x00000000, 8));
        return sld;
    }

    private StateListDrawable pillBg(int normalFill) {
        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_focused}, roundBg(0x557088FF, 0xFFFFFFFF, 7));
        sld.addState(new int[]{android.R.attr.state_pressed}, roundBg(0x557088FF, 0xFFFFFFFF, 7));
        sld.addState(new int[]{}, roundBg(normalFill, normalFill == 0 ? 0x00000000 : 0x33FFFFFF, 7));
        return sld;
    }

    private GradientDrawable roundBg(int fill, int stroke, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(px(radiusDp));
        if (stroke != 0) gd.setStroke(px(1), stroke);
        return gd;
    }

    private int px(float v) {
        return Math.round(v * dp);
    }
}
