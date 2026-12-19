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
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * Dedicated macOS-inspired Mission Control full-screen overview showing Space pills
 * and rounded live-snapshot previews of all open internal windows.
 */
final class MacMissionControlView extends FrameLayout {
    interface Listener {
        void onSelectSpace(int spaceId);
        void onSelectWindow(MacWindow win);
        void onMoveWindowToSpace(MacWindow win, int targetSpace);
        void onDismiss();
    }

    private final float dp;

    MacMissionControlView(Context ctx, int activeSpace, List<MacWindow> allWindows,
                          boolean animateIn, Listener listener) {
        super(ctx);
        this.dp = getResources().getDisplayMetrics().density;
        setBackgroundColor(0xDA0B0E24);
        setClickable(true);
        setFocusable(true);
        setOnClickListener(v -> listener.onDismiss());

        LinearLayout shell = new LinearLayout(ctx);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setPadding(px(36), px(22), px(36), px(22));
        shell.setGravity(Gravity.CENTER_HORIZONTAL);

        // Header + Space switcher pills
        TextView heading = new TextView(ctx);
        heading.setText(R.string.mac_mission_control);
        heading.setTextColor(0xFFFFFFFF);
        heading.setTextSize(16f);
        heading.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        shell.addView(heading);

        LinearLayout spaceRow = new LinearLayout(ctx);
        spaceRow.setOrientation(LinearLayout.HORIZONTAL);
        spaceRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srLp.topMargin = px(12);
        for (int s = 0; s < MacWindowState.SPACE_COUNT; s++) {
            final int sid = s;
            int count = 0;
            for (MacWindow w : allWindows) if (w.spaceId == sid) count++;
            boolean active = sid == activeSpace;
            TextView pill = new TextView(ctx);
            pill.setText(ctx.getString(R.string.mac_space_pill, sid + 1, count));
            pill.setTextColor(0xFFFFFFFF);
            pill.setTextSize(11f);
            pill.setTypeface(Typeface.create(Typeface.SANS_SERIF, active ? Typeface.BOLD : Typeface.NORMAL));
            pill.setPadding(px(18), px(6), px(18), px(6));
            pill.setFocusable(true);
            pill.setClickable(true);
            pill.setBackground(pillBg(active ? 0x995B78FF : 0x33FFFFFF, active ? 0xFFFFFFFF : 0x55FFFFFF, 14));
            pill.setOnClickListener(v -> listener.onSelectSpace(sid));
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (s > 0) pLp.leftMargin = px(10);
            spaceRow.addView(pill, pLp);
        }
        shell.addView(spaceRow, srLp);

        // Spacious rounded window previews (non-cramped macOS layout)
        ScrollView sv = new ScrollView(ctx);
        LinearLayout rows = new LinearLayout(ctx);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setGravity(Gravity.CENTER_HORIZONTAL);
        int shown = 0;
        LinearLayout currentRow = null;
        for (MacWindow w : allWindows) {
            if (shown % 3 == 0) {
                currentRow = new LinearLayout(ctx);
                currentRow.setOrientation(LinearLayout.HORIZONTAL);
                currentRow.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.topMargin = px(18);
                rows.addView(currentRow, rLp);
            }
            currentRow.addView(previewCard(ctx, w, activeSpace, listener));
            shown++;
        }

        if (shown == 0) {
            TextView empty = new TextView(ctx);
            empty.setText(R.string.mac_mc_empty);
            empty.setTextColor(0xCCFFFFFF);
            empty.setTextSize(13f);
            empty.setPadding(0, px(80), 0, 0);
            rows.addView(empty);
        }
        sv.addView(rows);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        svLp.topMargin = px(14);
        shell.addView(sv, svLp);

        addView(shell, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Subtle lightweight entrance fade only on initial open
        if (animateIn) {
            setAlpha(0f);
            animate().alpha(1f).setDuration(140).start();
        }
    }

    private View previewCard(Context ctx, MacWindow win, int activeSpace, Listener listener) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(px(10), px(10), px(10), px(8));
        card.setFocusable(true);
        card.setClickable(true);
        boolean active = win.focused && win.state != MacWindowState.MINIMIZED && win.spaceId == activeSpace;
        card.setBackground(pillBg(active ? 0x553B55C8 : 0x33222A54,
                active ? 0xFFFFFFFF : 0x55FFFFFF, 16));
        card.setElevation(px(active ? 10 : 4));

        FrameLayout snapBox = new FrameLayout(ctx);
        GradientDrawable sb = new GradientDrawable();
        sb.setColor(0xFF141A38);
        sb.setCornerRadius(px(10));
        snapBox.setBackground(sb);
        Bitmap bmp = win.getSnapshot();
        if (!win.usesHardwareSurface() && bmp != null && !bmp.isRecycled()) {
            ImageView iv = new ImageView(ctx);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setImageBitmap(bmp);
            snapBox.addView(iv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            LinearLayout phBox = new LinearLayout(ctx);
            phBox.setOrientation(LinearLayout.VERTICAL);
            phBox.setGravity(Gravity.CENTER);
            phBox.setPadding(px(10), px(8), px(10), px(8));
            TextView ph = new TextView(ctx);
            ph.setText(win.iconGlyph);
            ph.setTextSize(26f);
            ph.setTextColor(0xEEFFFFFF);
            ph.setGravity(Gravity.CENTER);
            phBox.addView(ph);
            String sub = win.getPreviewSubtitle();
            if (sub != null && !sub.isEmpty()) {
                TextView st = new TextView(ctx);
                st.setText(sub);
                st.setTextSize(9.5f);
                st.setTextColor(0xCCBAC6FF);
                st.setSingleLine(true);
                st.setGravity(Gravity.CENTER);
                st.setPadding(0, px(6), 0, 0);
                phBox.addView(st);
            }
            snapBox.addView(phBox);
        }
        card.addView(snapBox, new LinearLayout.LayoutParams(px(210), px(124)));

        TextView title = new TextView(ctx);
        String tag = win.state == MacWindowState.MINIMIZED ? ctx.getString(R.string.mac_mc_min)
                : (active ? ctx.getString(R.string.mac_mc_active) : ctx.getString(R.string.mac_space_short, win.spaceId + 1));
        title.setText(ctx.getString(R.string.mac_mc_title, win.title, tag));
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(10.5f);
        title.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        title.setSingleLine(true);
        title.setPadding(0, px(6), 0, px(4));
        card.addView(title);

        int otherSpace = win.spaceId == 0 ? 1 : 0;
        TextView moveBtn = new TextView(ctx);
        moveBtn.setText(ctx.getString(R.string.mac_move_space, otherSpace + 1));
        moveBtn.setTextColor(0xE8FFFFFF);
        moveBtn.setTextSize(9f);
        moveBtn.setPadding(px(10), px(3), px(10), px(3));
        moveBtn.setFocusable(true);
        moveBtn.setClickable(true);
        moveBtn.setBackground(pillBg(0x33FFFFFF, 0x55FFFFFF, 10));
        moveBtn.setOnClickListener(v -> listener.onMoveWindowToSpace(win, otherSpace));
        card.addView(moveBtn);

        card.setOnClickListener(v -> listener.onSelectWindow(win));

        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(px(234), ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.leftMargin = px(10);
        cLp.rightMargin = px(10);
        return card;
    }

    private StateListDrawable pillBg(int normalFill, int focusStroke, int radiusDp) {
        StateListDrawable sld = new StateListDrawable();
        GradientDrawable f = new GradientDrawable();
        f.setColor(0x885B78FF);
        f.setCornerRadius(px(radiusDp));
        f.setStroke(px(2), 0xFFFFFFFF);
        GradientDrawable n = new GradientDrawable();
        n.setColor(normalFill);
        n.setCornerRadius(px(radiusDp));
        n.setStroke(px(1), focusStroke);
        sld.addState(new int[]{android.R.attr.state_focused}, f);
        sld.addState(new int[]{android.R.attr.state_pressed}, f);
        sld.addState(new int[]{}, n);
        return sld;
    }

    private int px(float v) {
        return Math.round(v * dp);
    }
}
