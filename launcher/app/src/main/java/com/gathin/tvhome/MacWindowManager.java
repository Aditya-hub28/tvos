package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Centralized macOS-inspired window manager supporting multiple coexisting windows, z-order,
 * focus, drag/resize within work area, 2 logical Spaces, minimized dock thumbnails, Mission
 * Control overview, and safe metadata persistence (never serializing Android Views).
 */
final class MacWindowManager implements MacWindow.Host {
    interface Callbacks {
        void onDesktopFocusRequested();
        void onWindowStateChanged(Collection<MacWindowState.Meta> metas, int activeSpace);
        void onSpaceChanged(int activeSpace);
        default void onDockWindowsChanged(List<View> dynamicViews) {}
    }

    private static final int MAX_SAVED_BOUNDS = 24;

    private final Context ctx;
    private final float dp;
    private final FrameLayout rootLayer;
    private final FrameLayout windowLayer;
    private final LinearLayout minimizedStrip;
    private final View minimizedContainer;
    private final Callbacks callbacks;

    private final Map<String, MacWindow> windows = new LinkedHashMap<>();
    private final Map<String, MacWindowState.Meta> savedBounds = new LinkedHashMap<>();
    private int activeSpace = 0;
    private int cycleIndex = 0;
    private MacMissionControlView missionControl;

    MacWindowManager(Context ctx, FrameLayout rootLayer, FrameLayout windowLayer,
                     View minimizedContainer, LinearLayout minimizedStrip, Callbacks callbacks) {
        this.ctx = ctx;
        this.dp = ctx.getResources().getDisplayMetrics().density;
        this.rootLayer = rootLayer;
        this.windowLayer = windowLayer;
        this.minimizedContainer = minimizedContainer;
        this.minimizedStrip = minimizedStrip;
        this.callbacks = callbacks;
    }

    void restoreSavedMeta(Collection<MacWindowState.Meta> metas, int savedActiveSpace) {
        savedBounds.clear();
        if (metas != null) {
            for (MacWindowState.Meta m : metas) {
                if (m != null && m.isValid()) savedBounds.put(m.id, m);
            }
        }
        activeSpace = MacWindowState.clampSpace(savedActiveSpace);
        if (callbacks != null) callbacks.onSpaceChanged(activeSpace);
    }

    int getActiveSpace() {
        return activeSpace;
    }

    boolean isMissionControlOpen() {
        return missionControl != null;
    }

    boolean hasVisibleWindow() {
        return MacWindowState.topVisibleId(collectMetas(), activeSpace) != null;
    }

    private int deskW() {
        return Math.max(px(640), rootLayer.getWidth());
    }

    private int deskH() {
        return Math.max(px(360), rootLayer.getHeight());
    }

    MacWindow findWindow(String id) {
        return windows.get(id);
    }

    Collection<MacWindow> allWindows() {
        return Collections.unmodifiableCollection(windows.values());
    }

    /** Opens a singleton window by ID or reuses/restores/focuses the existing instance. */
    MacWindow openOrFocus(String id, String type, String title, String iconGlyph,
                          int defWdp, int defHdp, int minWdp, int minHdp, View content) {
        MacWindow existing = windows.get(id);
        if (existing != null) {
            if (existing.spaceId != activeSpace) switchSpace(existing.spaceId);
            if (existing.state == MacWindowState.MINIMIZED) restoreWindow(existing);
            else bringToFront(existing);
            return existing;
        }

        int dw = deskW();
        int dh = deskH();
        int topInset = px(28);
        int botInset = px(82);

        int w = px(defWdp);
        int h = px(defHdp);
        int minW = px(minWdp);
        int minH = px(minHdp);

        int cascade = windows.size() % 5;
        int x = (dw - w) / 2 + px(cascade * 18 - 36);
        int y = topInset + Math.max(px(14), (dh - topInset - botInset - h) / 2) + px(cascade * 14 - 28);
        int rx = x, ry = y, rw = w, rh = h;

        MacWindowState.Meta prev = savedBounds.get(id);
        if (prev != null && prev.isValid()) {
            x = prev.x;
            y = prev.y;
            w = prev.w;
            h = prev.h;
            if (prev.restoreW > 0 && prev.restoreH > 0) {
                rx = prev.restoreX;
                ry = prev.restoreY;
                rw = prev.restoreW;
                rh = prev.restoreH;
            } else {
                rx = x; ry = y; rw = w; rh = h;
            }
        }

        MacWindowState.Bounds clamped = MacWindowState.clampBounds(x, y, w, h, minW, minH,
                dw, dh, topInset, botInset);
        MacWindowState.Bounds rClamped = MacWindowState.clampBounds(rx, ry, rw, rh, minW, minH,
                dw, dh, topInset, botInset);
        MacWindow win = new MacWindow(ctx, id, type, title, iconGlyph, activeSpace,
                clamped.x, clamped.y, clamped.w, clamped.h, minW, minH, content, this);
        win.restoreX = rClamped.x;
        win.restoreY = rClamped.y;
        win.restoreW = rClamped.w;
        win.restoreH = rClamped.h;
        win.zOrder = MacWindowState.nextZOrder(collectMetas());
        windows.put(id, win);
        windowLayer.addView(win);
        win.applyBounds(clamped.x, clamped.y, clamped.w, clamped.h);
        bringToFront(win);
        notifyStateChanged();
        return win;
    }

    @Override
    public void onWindowFocusRequested(MacWindow win) {
        bringToFront(win);
    }

    @Override
    public void onWindowClose(MacWindow win) {
        closeWindow(win);
    }

    @Override
    public void onWindowMinimize(MacWindow win) {
        minimizeWindow(win);
    }

    @Override
    public void onWindowToggleMaximize(MacWindow win) {
        toggleMaximize(win);
    }

    @Override
    public void onWindowDrag(MacWindow win, int dx, int dy, boolean startDrag) {
        int dw = deskW();
        int dh = deskH();
        int topInset = px(28);
        int botInset = px(82);
        if (win.state == MacWindowState.MAXIMIZED) {
            win.state = MacWindowState.NORMAL;
            MacWindowState.Bounds restored = MacWindowState.clampBounds(
                    win.restoreX, win.restoreY, win.restoreW, win.restoreH,
                    win.minW, win.minH, dw, dh, topInset, botInset);
            win.applyBounds(restored.x, restored.y, restored.w, restored.h);
        }
        MacWindowState.Bounds nb = MacWindowState.dragBounds(
                win.winX, win.winY, dx, dy, win.winW, win.winH,
                win.minW, win.minH, dw, dh, topInset, botInset);
        win.applyBounds(nb.x, nb.y, nb.w, nb.h);
        win.restoreX = nb.x;
        win.restoreY = nb.y;
    }

    @Override
    public void onWindowResize(MacWindow win, int dw, int dh) {
        if (win.state == MacWindowState.MAXIMIZED) return;
        MacWindowState.Bounds nb = MacWindowState.resizeBounds(
                win.winX, win.winY, win.winW, win.winH, dw, dh,
                win.minW, win.minH, deskW(), deskH(), px(28), px(82));
        win.applyBounds(nb.x, nb.y, nb.w, nb.h);
        win.restoreW = nb.w;
        win.restoreH = nb.h;
    }

    @Override
    public void onWindowBoundsCommitted(MacWindow win) {
        saveMeta(win);
        notifyStateChanged();
    }

    void closeWindow(MacWindow win) {
        if (win == null || !windows.containsKey(win.id)) return;
        if (missionControl != null) dismissMissionControl();
        MacWindowState.Meta m = win.toMeta();
        // Never persist stale MINIMIZED/focused flags after close; keep only normal restore bounds.
        savedBounds.remove(win.id);
        savedBounds.put(win.id, new MacWindowState.Meta(
                m.id, m.type, m.spaceId, m.restoreX, m.restoreY, m.restoreW, m.restoreH,
                m.restoreX, m.restoreY, m.restoreW, m.restoreH,
                MacWindowState.NORMAL, 0, false));
        pruneSavedBounds();
        windows.remove(win.id);
        windowLayer.removeView(win);
        win.release();
        cycleIndex = 0;
        refreshMinimizedDock();
        focusTopRemaining();
        notifyStateChanged();
    }

    void minimizeWindow(MacWindow win) {
        if (win == null || win.state == MacWindowState.MINIMIZED) return;
        win.captureSnapshot();
        MacWindow.Lifecycle lc = win.getLifecycle();
        if (lc != null) lc.onHostPause();
        win.state = MacWindowState.MINIMIZED;
        win.focused = false;
        win.setVisibility(View.GONE);
        win.setFocusedVisual(false);
        refreshMinimizedDock();
        focusTopRemaining();
        notifyStateChanged();
    }

    void restoreWindow(MacWindow win) {
        if (win == null) return;
        if (win.spaceId != activeSpace) switchSpace(win.spaceId);
        win.state = MacWindowState.NORMAL;
        win.setVisibility(View.VISIBLE);
        MacWindowState.Bounds b = MacWindowState.clampBounds(
                win.winX, win.winY, win.winW, win.winH, win.minW, win.minH,
                deskW(), deskH(), px(28), px(82));
        win.applyBounds(b.x, b.y, b.w, b.h);
        MacWindow.Lifecycle lc = win.getLifecycle();
        if (lc != null) lc.onHostResume();
        refreshMinimizedDock();
        bringToFront(win);
        notifyStateChanged();
    }

    void toggleMaximize(MacWindow win) {
        if (win == null) return;
        int dw = deskW();
        int dh = deskH();
        int topInset = px(28);
        int botInset = px(82);
        if (win.state == MacWindowState.MAXIMIZED) {
            win.state = MacWindowState.NORMAL;
            MacWindowState.Bounds r = MacWindowState.clampBounds(
                    win.restoreX, win.restoreY, win.restoreW, win.restoreH,
                    win.minW, win.minH, dw, dh, topInset, botInset);
            win.applyBounds(r.x, r.y, r.w, r.h);
        } else {
            win.restoreX = win.winX;
            win.restoreY = win.winY;
            win.restoreW = win.winW;
            win.restoreH = win.winH;
            win.state = MacWindowState.MAXIMIZED;
            MacWindowState.Bounds m = MacWindowState.maximizeBounds(dw, dh, topInset, botInset, px(10));
            win.applyBounds(m.x, m.y, m.w, m.h);
        }
        bringToFront(win);
        saveMeta(win);
        notifyStateChanged();
    }

    void bringToFront(MacWindow target) {
        bringToFrontInternal(target, true);
    }

    private void bringToFrontInternal(MacWindow target, boolean syncCycle) {
        if (target == null) return;
        String currentTop = MacWindowState.topVisibleId(collectMetas(), activeSpace);
        boolean alreadyTop = target.id.equals(currentTop);
        if (!alreadyTop) {
            target.zOrder = MacWindowState.nextZOrder(collectMetas());
            target.bringToFront();
        }
        boolean wasFocused = target.focused;
        for (MacWindow w : windows.values()) {
            boolean f = w == target && w.state != MacWindowState.MINIMIZED && w.spaceId == activeSpace;
            boolean prevW = w.focused;
            if (prevW != f) w.setFocusedVisual(f);
            if (prevW && !f) {
                MacWindow.Lifecycle plc = w.getLifecycle();
                if (plc != null) plc.onHostPause();
            }
        }
        if (target.state != MacWindowState.MINIMIZED && target.spaceId == activeSpace) {
            if (syncCycle) syncCycleIndexTo(target.id);
            if (!wasFocused) {
                MacWindow.Lifecycle lc = target.getLifecycle();
                if (lc != null) lc.onHostResume();
            }
            if (!target.hasFocus()) target.requestFocus();
        }
        refreshMinimizedDock();
    }

    private void syncCycleIndexTo(String targetId) {
        List<String> ids = new ArrayList<>();
        for (MacWindow w : windows.values()) if (w.spaceId == activeSpace) ids.add(w.id);
        Collections.sort(ids);
        int idx = MacWindowState.findCycleIndex(ids, targetId);
        if (idx >= 0) cycleIndex = idx;
    }

    void exitAllFullscreen() {
        for (MacWindow w : windows.values()) {
            MacWindow.Lifecycle lc = w.getLifecycle();
            if (lc != null) lc.onForceExitFullscreen();
        }
    }

    void switchSpace(int spaceId) {
        exitAllFullscreen();
        int next = MacWindowState.clampSpace(spaceId);
        activeSpace = next;
        for (MacWindow w : windows.values()) {
            boolean visible = w.spaceId == activeSpace && w.state != MacWindowState.MINIMIZED;
            w.setVisibility(visible ? View.VISIBLE : View.GONE);
            w.setFocusedVisual(false);
            if (!visible) {
                MacWindow.Lifecycle lc = w.getLifecycle();
                if (lc != null) lc.onHostPause();
            }
        }
        cycleIndex = 0;
        refreshMinimizedDock();
        focusTopRemaining();
        if (callbacks != null) callbacks.onSpaceChanged(activeSpace);
        notifyStateChanged();
    }

    void moveWindowToSpace(MacWindow win, int targetSpace) {
        if (win == null) return;
        win.spaceId = MacWindowState.clampSpace(targetSpace);
        boolean visible = win.spaceId == activeSpace && win.state != MacWindowState.MINIMIZED;
        win.setVisibility(visible ? View.VISIBLE : View.GONE);
        MacWindow.Lifecycle lc = win.getLifecycle();
        if (lc != null) {
            if (visible) lc.onHostResume();
            else lc.onHostPause();
        }
        saveMeta(win);
        refreshMinimizedDock();
        notifyStateChanged();
    }

    void toggleMissionControl() {
        exitAllFullscreen();
        if (missionControl != null) {
            dismissMissionControl();
            return;
        }
        // Snapshot only non-hardware visible windows when entering overview (no continuous capture)
        for (MacWindow w : windows.values()) {
            if (w.getVisibility() == View.VISIBLE) w.captureSnapshot();
        }
        showMissionControlOverlay(true);
    }

    private void showMissionControlOverlay(boolean animateIn) {
        if (missionControl != null) {
            rootLayer.removeView(missionControl);
            missionControl = null;
        }
        List<MacWindow> ordered = new ArrayList<>(windows.values());
        Collections.sort(ordered, Comparator.comparingInt((MacWindow w) -> -w.zOrder));
        missionControl = new MacMissionControlView(ctx, activeSpace, ordered, animateIn,
                new MacMissionControlView.Listener() {
                    @Override public void onSelectSpace(int spaceId) {
                        switchSpace(spaceId);
                        dismissMissionControl();
                    }
                    @Override public void onSelectWindow(MacWindow win) {
                        dismissMissionControl();
                        if (win.spaceId != activeSpace) switchSpace(win.spaceId);
                        if (win.state == MacWindowState.MINIMIZED) restoreWindow(win);
                        else bringToFront(win);
                    }
                    @Override public void onMoveWindowToSpace(MacWindow win, int targetSpace) {
                        moveWindowToSpace(win, targetSpace);
                        showMissionControlOverlay(false);
                    }
                    @Override public void onDismiss() {
                        dismissMissionControl();
                    }
                });
        rootLayer.addView(missionControl, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        missionControl.requestFocus();
    }

    void dismissMissionControl() {
        if (missionControl == null) return;
        rootLayer.removeView(missionControl);
        missionControl = null;
        focusTopRemaining();
    }

    /** Alt+Tab: cycles through all open windows on the active space (restoring minimized if chosen). */
    boolean cycleWindowFocus() {
        List<MacWindow> spaceWins = new ArrayList<>();
        for (MacWindow w : windows.values()) if (w.spaceId == activeSpace) spaceWins.add(w);
        if (spaceWins.isEmpty()) return false;
        Collections.sort(spaceWins, Comparator.comparing((MacWindow w) -> w.id));
        cycleIndex = MacWindowState.nextCycleIndex(cycleIndex, spaceWins.size());
        MacWindow next = spaceWins.get(cycleIndex);
        if (next.state == MacWindowState.MINIMIZED) restoreWindow(next);
        else bringToFrontInternal(next, false);
        return true;
    }

    boolean handleBack() {
        if (missionControl != null) {
            dismissMissionControl();
            return true;
        }
        String topId = MacWindowState.topVisibleId(collectMetas(), activeSpace);
        if (topId != null) {
            MacWindow top = windows.get(topId);
            if (top != null) {
                MacWindow.Lifecycle lc = top.getLifecycle();
                if (lc != null && lc.onBackPressed()) return true;
                closeWindow(top);
                return true;
            }
        }
        return false;
    }

    void onHostPause() {
        for (MacWindow w : windows.values()) {
            MacWindow.Lifecycle lc = w.getLifecycle();
            if (lc != null) lc.onHostPause();
        }
    }

    void onHostResume() {
        for (MacWindow w : windows.values()) {
            if (w.spaceId == activeSpace && w.state != MacWindowState.MINIMIZED) {
                MacWindow.Lifecycle lc = w.getLifecycle();
                if (lc != null) lc.onHostResume();
            }
        }
    }

    void onTrimMemory(int level) {
        if (missionControl == null) {
            for (MacWindow w : windows.values()) w.evictSnapshot();
        }
        for (MacWindow w : windows.values()) {
            MacWindow.Lifecycle lc = w.getLifecycle();
            if (lc != null) lc.onMemoryTrim(level);
        }
    }

    private void focusTopRemaining() {
        String topId = MacWindowState.topVisibleId(collectMetas(), activeSpace);
        if (topId != null && windows.containsKey(topId)) {
            bringToFront(windows.get(topId));
        } else if (callbacks != null) {
            callbacks.onDesktopFocusRequested();
        }
    }

    private void pruneSavedBounds() {
        int excess = MacWindowState.clampSavedLimit(savedBounds.size(), MAX_SAVED_BOUNDS);
        if (excess <= 0) return;
        List<String> keys = new ArrayList<>(savedBounds.keySet());
        for (int i = 0; i < excess && i < keys.size(); i++) {
            savedBounds.remove(keys.get(i));
        }
    }

    /** Returns metadata for currently open (non-closed) internal windows only. */
    List<MacWindowState.Meta> openWindowMetas() {
        List<MacWindowState.Meta> out = new ArrayList<>();
        for (MacWindow w : windows.values()) out.add(w.toMeta());
        return out;
    }

    /** Rebuilds the middle dynamic dock strip (running + minimized windows on active Space, capped). */
    void refreshMinimizedDock() {
        if (minimizedStrip == null || minimizedContainer == null) return;
        minimizedStrip.removeAllViews();
        List<MacWindowState.Meta> open = openWindowMetas();
        List<MacWindowState.Meta> shown = MacDockModel.dockWindows(open, activeSpace);
        List<View> views = new ArrayList<>();
        for (MacWindowState.Meta m : shown) {
            MacWindow w = windows.get(m.id);
            if (w == null) continue;
            View slot = buildDockWindowSlot(w);
            minimizedStrip.addView(slot);
            views.add(slot);
        }
        minimizedContainer.setVisibility(views.isEmpty() ? View.GONE : View.VISIBLE);
        if (callbacks != null) callbacks.onDockWindowsChanged(views);
    }

    private View buildDockWindowSlot(MacWindow win) {
        boolean isMin = win.state == MacWindowState.MINIMIZED;
        boolean isAct = win.focused && !isMin;

        LinearLayout thumb = new LinearLayout(ctx);
        thumb.setOrientation(LinearLayout.VERTICAL);
        thumb.setGravity(Gravity.CENTER);
        thumb.setPadding(px(3), px(3), px(3), px(2));
        thumb.setFocusable(true);
        thumb.setClickable(true);
        int descRes = isMin ? R.string.mac_win_min_tag : (isAct ? R.string.mac_win_active_tag : R.string.mac_win_run_tag);
        thumb.setContentDescription(ctx.getString(descRes, win.title));
        thumb.setAlpha(isMin ? 0.68f : 1f);

        StateListDrawable bg = new StateListDrawable();
        GradientDrawable focus = new GradientDrawable();
        focus.setColor(0x487088FF);
        focus.setCornerRadius(px(10));
        focus.setStroke(px(1.5f), 0xFFFFFFFF);
        GradientDrawable norm = new GradientDrawable();
        norm.setColor(isAct ? 0x336C86FF : 0x221E2654);
        norm.setCornerRadius(px(10));
        norm.setStroke(px(1), isAct ? 0x88FFFFFF : 0x33FFFFFF);
        bg.addState(new int[]{android.R.attr.state_focused}, focus);
        bg.addState(new int[]{android.R.attr.state_pressed}, focus);
        bg.addState(new int[]{}, norm);
        thumb.setBackground(bg);

        Bitmap snap = win.getSnapshot();
        if (!win.usesHardwareSurface() && snap != null && !snap.isRecycled()) {
            ImageView iv = new ImageView(ctx);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setImageBitmap(snap);
            thumb.addView(iv, new LinearLayout.LayoutParams(px(30), px(24)));
        } else {
            TextView ic = new TextView(ctx);
            ic.setText(win.iconGlyph);
            ic.setTextColor(0xFFFFFFFF);
            ic.setTextSize(13f);
            ic.setGravity(Gravity.CENTER);
            thumb.addView(ic, new LinearLayout.LayoutParams(px(30), px(24)));
        }

        // Subtle running/active indicator dot (macOS Dock style, no text clutter).
        View dot = new View(ctx);
        GradientDrawable dBg = new GradientDrawable();
        dBg.setShape(GradientDrawable.OVAL);
        dBg.setColor(isAct ? 0xFF7BE8FF : (isMin ? 0xAAFFD580 : 0xCCFFFFFF));
        dot.setBackground(dBg);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(px(isAct ? 5 : 3), px(3));
        dLp.topMargin = px(2);
        thumb.addView(dot, dLp);

        thumb.setOnClickListener(v -> {
            if (win.state == MacWindowState.MINIMIZED) restoreWindow(win);
            else bringToFront(win);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(36), px(42));
        lp.leftMargin = px(3);
        thumb.setLayoutParams(lp);
        return thumb;
    }

    private void saveMeta(MacWindow win) {
        savedBounds.put(win.id, win.toMeta());
    }

    Collection<MacWindowState.Meta> collectMetas() {
        Map<String, MacWindowState.Meta> out = new LinkedHashMap<>(savedBounds);
        for (MacWindow w : windows.values()) out.put(w.id, w.toMeta());
        return out.values();
    }

    private void notifyStateChanged() {
        if (callbacks != null) callbacks.onWindowStateChanged(collectMetas(), activeSpace);
    }

    void destroyAll() {
        dismissMissionControl();
        for (MacWindow w : windows.values()) {
            windowLayer.removeView(w);
            w.release();
        }
        windows.clear();
        if (minimizedStrip != null) minimizedStrip.removeAllViews();
    }

    private int px(float v) {
        return Math.round(v * dp);
    }

    /** Creates a bounded horizontally scrollable wrapper for minimized thumbnails so the dock never overflows 720p. */
    static HorizontalScrollView createMinimizedPill(Context ctx, LinearLayout innerStrip, int maxWidthPx) {
        float dp = ctx.getResources().getDisplayMetrics().density;
        HorizontalScrollView sv = new HorizontalScrollView(ctx) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int wSize = MeasureSpec.getSize(widthMeasureSpec);
                int wMode = MeasureSpec.getMode(widthMeasureSpec);
                int cap = maxWidthPx > 0 ? maxWidthPx : wSize;
                int bounded = wMode == MeasureSpec.UNSPECIFIED ? cap : Math.min(wSize, cap);
                super.onMeasure(MeasureSpec.makeMeasureSpec(bounded,
                        wMode == MeasureSpec.EXACTLY ? MeasureSpec.EXACTLY : MeasureSpec.AT_MOST),
                        heightMeasureSpec);
            }
        };
        sv.setHorizontalScrollBarEnabled(false);
        sv.setClipChildren(false);
        sv.setClipToPadding(false);
        innerStrip.setOrientation(LinearLayout.HORIZONTAL);
        innerStrip.setGravity(Gravity.CENTER_VERTICAL);
        sv.addView(innerStrip);
        sv.setVisibility(View.GONE);
        return sv;
    }
}
