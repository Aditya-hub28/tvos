package com.gathin.tvhome;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Lightweight macOS-style internal window with traffic-light controls (Close, Minimize, Maximize),
 * title-bar dragging, bottom-right resizing, focus elevation, and cached snapshot preview.
 */
final class MacWindow extends FrameLayout {
    interface Host {
        void onWindowFocusRequested(MacWindow win);
        void onWindowClose(MacWindow win);
        void onWindowMinimize(MacWindow win);
        void onWindowToggleMaximize(MacWindow win);
        void onWindowDrag(MacWindow win, int dx, int dy, boolean startDrag);
        void onWindowResize(MacWindow win, int dw, int dh);
        void onWindowBoundsCommitted(MacWindow win);
    }

    /** Optional lifecycle hooks for rich windowed content such as MacBrowserWindow (WebView). */
    interface Lifecycle {
        default void onHostPause() {}
        default void onHostResume() {}
        default void onDestroyContent() {}
        default boolean usesHardwareSurface() { return false; }
        default String getPreviewSubtitle() { return null; }
        default boolean onBackPressed() { return false; }
        default void onForceExitFullscreen() {}
        default void onMemoryTrim(int level) {}
    }

    final String id;
    final String type;
    String title;
    final String iconGlyph;
    final int minW;
    final int minH;
    int spaceId;
    int state = MacWindowState.NORMAL;
    int zOrder;
    int winX, winY, winW, winH;
    int restoreX, restoreY, restoreW, restoreH;
    boolean focused;

    private final float dp;
    private final GradientDrawable frameBg;
    private final GradientDrawable titleBg;
    private final TextView titleLabel;
    private final FrameLayout bodyHost;
    private final View contentHost;
    private Lifecycle lifecycle;
    private Bitmap snapshot;
    private float lastRawX, lastRawY;
    private boolean dragging, resizing;

    MacWindow(Context ctx, String id, String type, String title, String iconGlyph,
              int spaceId, int x, int y, int w, int h, int minW, int minH,
              View content, Host host) {
        super(ctx);
        this.id = id;
        this.type = type;
        this.title = title;
        this.iconGlyph = iconGlyph;
        this.spaceId = MacWindowState.clampSpace(spaceId);
        this.winX = this.restoreX = x;
        this.winY = this.restoreY = y;
        this.winW = this.restoreW = w;
        this.winH = this.restoreH = h;
        this.minW = minW;
        this.minH = minH;
        this.dp = getResources().getDisplayMetrics().density;

        setClipChildren(true);
        frameBg = new GradientDrawable();
        frameBg.setCornerRadius(px(14));
        frameBg.setColor(0xF0171D3C);
        frameBg.setStroke(px(1), 0x88FFFFFF);
        setBackground(frameBg);
        setElevation(px(8));

        LinearLayout shell = new LinearLayout(ctx);
        shell.setOrientation(LinearLayout.VERTICAL);

        // Title bar with macOS traffic-light controls (top-left)
        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(px(10), 0, px(12), 0);
        titleBg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x448B96D8, 0x22252E60});
        titleBg.setCornerRadii(new float[]{px(14), px(14), px(14), px(14), 0, 0, 0, 0});
        bar.setBackground(titleBg);

        bar.addView(trafficDot(ctx, 0xFFFF5F56, ctx.getString(R.string.mac_win_close), () -> host.onWindowClose(this)));
        bar.addView(trafficDot(ctx, 0xFFFFBD2E, ctx.getString(R.string.mac_win_min), () -> host.onWindowMinimize(this)));
        bar.addView(trafficDot(ctx, 0xFF27C93F, ctx.getString(R.string.mac_win_max), () -> host.onWindowToggleMaximize(this)));

        setDescendantFocusability(FOCUS_AFTER_DESCENDANTS);
        TextView label = new TextView(ctx);
        label.setText(ctx.getString(R.string.mac_win_title, iconGlyph, title));
        label.setTextColor(0xF4FFFFFF);
        label.setTextSize(11f);
        label.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        label.setSingleLine(true);
        label.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lLp.rightMargin = px(44); // optically balance traffic lights
        bar.addView(label, lLp);
        this.titleLabel = label;

        attachDragListener(bar, host);
        shell.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(30)));

        // Content container
        FrameLayout body = new FrameLayout(ctx);
        body.setPadding(px(8), px(6), px(8), px(8));
        body.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        this.bodyHost = body;
        this.contentHost = content;
        shell.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        addView(shell, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Bottom-right resize grip (20x20dp hit area)
        TextView grip = new TextView(ctx);
        grip.setText("\u25E2");
        grip.setTextColor(0x88FFFFFF);
        grip.setTextSize(11f);
        grip.setGravity(Gravity.BOTTOM | Gravity.END);
        grip.setPadding(0, 0, px(4), px(2));
        attachResizeListener(grip, host);
        addView(grip, new FrameLayout.LayoutParams(px(22), px(22), Gravity.BOTTOM | Gravity.END));

        // Clicking anywhere on an inactive window brings it forward
        setOnClickListener(v -> host.onWindowFocusRequested(this));
        setFocusedVisual(false);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN && !focused) {
            callOnClick();
        }
        return false;
    }

    void setLifecycle(Lifecycle lifecycle) {
        this.lifecycle = lifecycle;
    }

    Lifecycle getLifecycle() {
        return lifecycle;
    }

    void setTitleText(String newTitle) {
        if (newTitle == null || newTitle.trim().isEmpty()) return;
        this.title = newTitle.trim();
        titleLabel.setText(getContext().getString(R.string.mac_win_title, iconGlyph, this.title));
    }

    String getPreviewSubtitle() {
        return lifecycle != null ? lifecycle.getPreviewSubtitle() : null;
    }

    boolean usesHardwareSurface() {
        return lifecycle != null && lifecycle.usesHardwareSurface();
    }

    private View trafficDot(Context ctx, int color, String desc, Runnable onClick) {
        FrameLayout hit = new FrameLayout(ctx);
        hit.setFocusable(true);
        hit.setClickable(true);
        hit.setContentDescription(desc);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(px(22), px(22));
        hit.setLayoutParams(hLp);

        StateListDrawable ring = new StateListDrawable();
        GradientDrawable focusBg = new GradientDrawable();
        focusBg.setShape(GradientDrawable.OVAL);
        focusBg.setColor(0x38FFFFFF);
        focusBg.setStroke(px(1), 0xFFFFFFFF);
        ring.addState(new int[]{android.R.attr.state_focused}, focusBg);
        ring.addState(new int[]{android.R.attr.state_pressed}, focusBg);
        ring.addState(new int[]{}, new GradientDrawable());
        hit.setBackground(ring);

        View dot = new View(ctx);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(color);
        circle.setStroke(px(1), 0x33000000);
        dot.setBackground(circle);
        hit.addView(dot, new FrameLayout.LayoutParams(px(12), px(12), Gravity.CENTER));
        hit.setOnClickListener(v -> onClick.run());
        return hit;
    }

    @SuppressLint("ClickableViewAccessibility")
    private void attachDragListener(View bar, Host host) {
        bar.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    host.onWindowFocusRequested(this);
                    lastRawX = ev.getRawX();
                    lastRawY = ev.getRawY();
                    dragging = true;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!dragging) return false;
                    int dx = Math.round(ev.getRawX() - lastRawX);
                    int dy = Math.round(ev.getRawY() - lastRawY);
                    if (dx != 0 || dy != 0) {
                        lastRawX = ev.getRawX();
                        lastRawY = ev.getRawY();
                        host.onWindowDrag(this, dx, dy, false);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (dragging) {
                        dragging = false;
                        host.onWindowBoundsCommitted(this);
                    }
                    return true;
                default:
                    return false;
            }
        });
    }

    @SuppressLint("ClickableViewAccessibility")
    private void attachResizeListener(View grip, Host host) {
        grip.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    host.onWindowFocusRequested(this);
                    lastRawX = ev.getRawX();
                    lastRawY = ev.getRawY();
                    resizing = true;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!resizing) return false;
                    int dw = Math.round(ev.getRawX() - lastRawX);
                    int dh = Math.round(ev.getRawY() - lastRawY);
                    if (dw != 0 || dh != 0) {
                        lastRawX = ev.getRawX();
                        lastRawY = ev.getRawY();
                        host.onWindowResize(this, dw, dh);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (resizing) {
                        resizing = false;
                        host.onWindowBoundsCommitted(this);
                    }
                    return true;
                default:
                    return false;
            }
        });
    }

    void applyBounds(int x, int y, int w, int h) {
        winX = x;
        winY = y;
        winW = w;
        winH = h;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h, Gravity.TOP | Gravity.START);
        lp.leftMargin = x;
        lp.topMargin = y;
        setLayoutParams(lp);
    }

    void setFocusedVisual(boolean isFocused) {
        this.focused = isFocused;
        frameBg.setStroke(px(isFocused ? 1.5f : 1f), isFocused ? 0xCCFFFFFF : 0x44FFFFFF);
        frameBg.setColor(isFocused ? 0xF2192044 : 0xD8151A36);
        setElevation(px(isFocused ? 12 : 4));
    }

    void captureSnapshot() {
        if (usesHardwareSurface()) {
            evictSnapshot();
            return;
        }
        int sw = getWidth();
        int sh = getHeight();
        if (sw <= 0 || sh <= 0) return;
        int tw = 192;
        int th = Math.max(80, Math.round(tw * (sh / (float) sw)));
        if (snapshot != null && (snapshot.getWidth() != tw || snapshot.getHeight() != th)) {
            snapshot.recycle();
            snapshot = null;
        }
        if (snapshot == null) {
            snapshot = Bitmap.createBitmap(tw, th, Bitmap.Config.RGB_565);
        }
        Canvas c = new Canvas(snapshot);
        c.scale(tw / (float) sw, th / (float) sh);
        draw(c);
    }

    void evictSnapshot() {
        if (snapshot != null) {
            snapshot.recycle();
            snapshot = null;
        }
    }

    Bitmap getSnapshot() {
        return snapshot;
    }

    MacWindowState.Meta toMeta() {
        return new MacWindowState.Meta(id, type, spaceId, winX, winY, winW, winH,
                restoreX, restoreY, restoreW, restoreH, state, zOrder, focused);
    }

    void release() {
        evictSnapshot();
        if (lifecycle != null) {
            lifecycle.onDestroyContent();
            lifecycle = null;
        }
        bodyHost.removeView(contentHost);
        if (contentHost instanceof ViewGroup) {
            ((ViewGroup) contentHost).removeAllViews();
        }
    }

    private int px(float v) {
        return Math.round(v * dp);
    }
}
