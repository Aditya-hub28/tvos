package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;

/**
 * Abstract blue/purple macOS-inspired silk wave wallpaper rendered once into a cached Bitmap.
 * Zero bundled raster assets, zero per-frame redraw overhead.
 */
final class MacWallpaperView extends View {
    private Bitmap cache;
    private int cacheW;
    private int cacheH;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);

    MacWallpaperView(Context context) {
        super(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (cache == null || cacheW != w || cacheH != h) {
            if (cache != null) cache.recycle();
            cache = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            cacheW = w;
            cacheH = h;
            render(new Canvas(cache), w, h);
        }
        canvas.drawBitmap(cache, 0, 0, null);
    }

    private void render(Canvas c, float w, float h) {
        // Deep indigo-to-royal-blue base matching the reference silhouette.
        paint.setShader(new LinearGradient(0, 0, w, h,
                new int[]{0xFF1A1250, 0xFF33269C, 0xFF0E236B, 0xFF0A1442},
                new float[]{0f, 0.36f, 0.72f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, paint);

        // Luminous violet bloom in upper-left behind Calendar & World Clock.
        paint.setShader(new RadialGradient(w * 0.22f, h * 0.26f, w * 0.48f,
                new int[]{0xD96C4EF0, 0x664A32C2, 0x001A1250},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, paint);

        // Sweeping dark diagonal crest splitting the frame like silk folds.
        Path fold = new Path();
        fold.moveTo(0, h * 0.88f);
        fold.cubicTo(w * 0.26f, h * 0.62f, w * 0.48f, h * 0.20f, w * 0.86f, 0);
        fold.lineTo(w, 0);
        fold.lineTo(w, h);
        fold.lineTo(0, h);
        fold.close();
        paint.setShader(new LinearGradient(w * 0.12f, h * 0.78f, w * 0.92f, h * 0.08f,
                new int[]{0xFF060E33, 0xFF0D2B8C, 0xFF1849C4, 0xFF09164A},
                new float[]{0f, 0.35f, 0.70f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(fold, paint);

        // Bright silk ridge highlight flowing across center behind Spotlight.
        Path ridge = new Path();
        ridge.moveTo(w * 0.02f, h * 0.86f);
        ridge.cubicTo(w * 0.28f, h * 0.58f, w * 0.50f, h * 0.22f, w * 0.88f, 0);
        ridge.lineTo(w * 0.96f, 0);
        ridge.cubicTo(w * 0.58f, h * 0.30f, w * 0.38f, h * 0.66f, w * 0.10f, h * 0.94f);
        ridge.close();
        paint.setShader(new LinearGradient(w * 0.10f, h * 0.84f, w * 0.88f, h * 0.06f,
                new int[]{0x104A8BFF, 0x6680A8FF, 0x99A0BEFF, 0x20356BFF},
                new float[]{0f, 0.42f, 0.72f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(ridge, paint);

        // Second deep cobalt ribbon lower-center for depth.
        Path ribbon2 = new Path();
        ribbon2.moveTo(w * 0.18f, h);
        ribbon2.cubicTo(w * 0.38f, h * 0.58f, w * 0.68f, h * 0.24f, w, h * 0.10f);
        ribbon2.lineTo(w, h);
        ribbon2.close();
        paint.setShader(new LinearGradient(w * 0.30f, h, w * 0.95f, h * 0.18f,
                new int[]{0xFF0A1D66, 0xFF2054CC, 0xFF4F6FE0, 0xFF1A256E},
                new float[]{0f, 0.42f, 0.78f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(ribbon2, paint);

        // Soft lavender-periwinkle wave in bottom-right corner matching reference.
        Path corner = new Path();
        corner.moveTo(w * 0.54f, h);
        corner.cubicTo(w * 0.68f, h * 0.72f, w * 0.84f, h * 0.42f, w, h * 0.34f);
        corner.lineTo(w, h);
        corner.close();
        paint.setShader(new LinearGradient(w * 0.62f, h * 0.92f, w, h * 0.42f,
                new int[]{0xFF5660A8, 0xFF7D85C2, 0xFF475096},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(corner, paint);

        // Subtle dark scrims along menu bar & dock edges for crisp legibility.
        paint.setShader(new LinearGradient(0, 0, 0, h * 0.11f,
                0x52080A20, 0x00080A20, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h * 0.11f, paint);

        paint.setShader(new LinearGradient(0, h * 0.78f, 0, h,
                0x0006081E, 0x5506081E, Shader.TileMode.CLAMP));
        c.drawRect(0, h * 0.78f, w, h, paint);
        paint.setShader(null);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (cache != null) {
            cache.recycle();
            cache = null;
        }
    }
}
