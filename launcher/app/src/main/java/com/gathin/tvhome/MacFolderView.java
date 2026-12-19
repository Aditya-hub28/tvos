package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/** Crisp macOS-inspired purple folder icon rendered natively without raster assets. */
final class MacFolderView extends View {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glyph = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final Path tab = new Path();
    private final int kind; // 0 = Projects, 1 = Lectures, 2 = Downloads

    MacFolderView(Context context, int kind) {
        super(context);
        this.kind = kind;
        glyph.setColor(0xE8FFFFFF);
        glyph.setStrokeWidth(Math.max(1.5f, getResources().getDisplayMetrics().density * 1.4f));
        glyph.setStrokeCap(Paint.Cap.ROUND);
        glyph.setStrokeJoin(Paint.Join.ROUND);
        glyph.setStyle(Paint.Style.STROKE);
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;
        float pad = w * 0.08f;
        float top = h * 0.14f;
        float rad = h * 0.11f;

        // Folder back tab
        tab.reset();
        tab.moveTo(pad, top + rad);
        tab.quadTo(pad, top, pad + rad, top);
        tab.lineTo(w * 0.42f, top);
        tab.lineTo(w * 0.50f, top + h * 0.10f);
        tab.lineTo(w - pad - rad, top + h * 0.10f);
        tab.quadTo(w - pad, top + h * 0.10f, w - pad, top + h * 0.10f + rad);
        tab.lineTo(w - pad, h - h * 0.10f);
        tab.lineTo(pad, h - h * 0.10f);
        tab.close();
        p.setShader(new LinearGradient(0, top, 0, h, 0xFF6B3FD6, 0xFF4924A8, Shader.TileMode.CLAMP));
        c.drawPath(tab, p);

        // Front sheet
        r.set(pad, top + h * 0.17f, w - pad, h - h * 0.08f);
        p.setShader(new LinearGradient(0, r.top, 0, r.bottom, 0xFF966BFF, 0xFF5D34C6, Shader.TileMode.CLAMP));
        c.drawRoundRect(r, rad, rad, p);

        // Top specular rim
        p.setShader(null);
        p.setColor(0x45FFFFFF);
        c.drawRect(r.left + rad, r.top + 1, r.right - rad, r.top + 2.5f, p);

        // Minimal centre glyph distinguishing Projects / Lectures / Downloads
        float cx = r.centerX();
        float cy = r.centerY() + h * 0.01f;
        float s = Math.min(r.width(), r.height()) * 0.24f;
        if (kind == 0) {
            // Code brackets < >
            c.drawLine(cx - s * 0.5f, cy - s * 0.7f, cx - s * 1.1f, cy, glyph);
            c.drawLine(cx - s * 1.1f, cy, cx - s * 0.5f, cy + s * 0.7f, glyph);
            c.drawLine(cx + s * 0.5f, cy - s * 0.7f, cx + s * 1.1f, cy, glyph);
            c.drawLine(cx + s * 1.1f, cy, cx + s * 0.5f, cy + s * 0.7f, glyph);
        } else if (kind == 1) {
            // Play triangle
            Path tri = new Path();
            tri.moveTo(cx - s * 0.5f, cy - s * 0.75f);
            tri.lineTo(cx + s * 0.8f, cy);
            tri.lineTo(cx - s * 0.5f, cy + s * 0.75f);
            tri.close();
            glyph.setStyle(Paint.Style.FILL);
            c.drawPath(tri, glyph);
            glyph.setStyle(Paint.Style.STROKE);
        } else {
            // Download arrow
            c.drawLine(cx, cy - s * 0.85f, cx, cy + s * 0.55f, glyph);
            c.drawLine(cx - s * 0.55f, cy + s * 0.05f, cx, cy + s * 0.6f, glyph);
            c.drawLine(cx + s * 0.55f, cy + s * 0.05f, cx, cy + s * 0.6f, glyph);
            c.drawLine(cx - s * 0.8f, cy + s * 0.85f, cx + s * 0.8f, cy + s * 0.85f, glyph);
        }
    }
}
