package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.View;

import java.util.Calendar;
import java.util.TimeZone;

/** Four analog macOS-style world clocks rendered natively on Canvas (updates once a minute). */
final class MacWorldClockView extends View {
    private static final String[] CITIES = {"New Delhi", "London", "New York", "Tokyo"};
    private static final String[] ZONES = {"Asia/Kolkata", "Europe/London", "America/New_York", "Asia/Tokyo"};

    private final Paint dialBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint numPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handHour = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handMin = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cityPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;

    MacWorldClockView(Context context) {
        super(context);
        dp = getResources().getDisplayMetrics().density;

        dialBg.setColor(0x42FFFFFF);
        tickPaint.setColor(0xBBFFFFFF);
        tickPaint.setStrokeWidth(1.0f * dp);
        tickPaint.setStrokeCap(Paint.Cap.ROUND);

        numPaint.setColor(0xFFFFFFFF);
        numPaint.setTextSize(6.4f * dp);
        numPaint.setTextAlign(Paint.Align.CENTER);
        numPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));

        handHour.setColor(0xFFFFFFFF);
        handHour.setStrokeWidth(2.0f * dp);
        handHour.setStrokeCap(Paint.Cap.ROUND);

        handMin.setColor(0xFFFFFFFF);
        handMin.setStrokeWidth(1.4f * dp);
        handMin.setStrokeCap(Paint.Cap.ROUND);

        dotPaint.setColor(0xFFFFB020);

        cityPaint.setColor(0xFFFFFFFF);
        cityPaint.setTextSize(8.2f * dp);
        cityPaint.setTextAlign(Paint.Align.CENTER);
        cityPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));

        subPaint.setColor(0xB8FFFFFF);
        subPaint.setTextSize(6.6f * dp);
        subPaint.setTextAlign(Paint.Align.CENTER);
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        long now = System.currentTimeMillis();
        TimeZone localTz = TimeZone.getDefault();
        Calendar localCal = Calendar.getInstance(localTz);
        localCal.setTimeInMillis(now);
        int localDay = localCal.get(Calendar.DAY_OF_YEAR);
        int localYear = localCal.get(Calendar.YEAR);
        int localOff = localTz.getOffset(now);

        float pad = 10f * dp;
        float slotW = (w - pad * 2f) / 4f;
        float r = Math.min(slotW * 0.41f, h * 0.25f);
        float cy = 14f * dp + r;

        for (int i = 0; i < 4; i++) {
            TimeZone tz = TimeZone.getTimeZone(ZONES[i]);
            Calendar cal = Calendar.getInstance(tz);
            cal.setTimeInMillis(now);
            float cx = pad + slotW * (i + 0.5f);

            c.drawCircle(cx, cy, r, dialBg);
            for (int t = 0; t < 12; t++) {
                double a = Math.toRadians(t * 30.0 - 90.0);
                float rIn = r * (t % 3 == 0 ? 0.78f : 0.85f);
                float rOut = r * 0.93f;
                c.drawLine(
                        cx + (float) Math.cos(a) * rIn, cy + (float) Math.sin(a) * rIn,
                        cx + (float) Math.cos(a) * rOut, cy + (float) Math.sin(a) * rOut,
                        tickPaint);
            }
            float noff = (numPaint.descent() + numPaint.ascent()) / 2f;
            c.drawText("12", cx, cy - r * 0.56f - noff, numPaint);
            c.drawText("6", cx, cy + r * 0.56f - noff, numPaint);
            c.drawText("9", cx - r * 0.58f, cy - noff, numPaint);
            c.drawText("3", cx + r * 0.58f, cy - noff, numPaint);

            int hr = cal.get(Calendar.HOUR);
            int min = cal.get(Calendar.MINUTE);
            double minA = Math.toRadians(min * 6.0 - 90.0);
            double hrA = Math.toRadians((hr + min / 60.0) * 30.0 - 90.0);
            c.drawLine(cx, cy,
                    cx + (float) Math.cos(hrA) * r * 0.48f,
                    cy + (float) Math.sin(hrA) * r * 0.48f, handHour);
            c.drawLine(cx, cy,
                    cx + (float) Math.cos(minA) * r * 0.68f,
                    cy + (float) Math.sin(minA) * r * 0.68f, handMin);
            c.drawCircle(cx, cy, 2.0f * dp, dotPaint);

            float textY = cy + r + 15f * dp;
            c.drawText(CITIES[i], cx, textY, cityPaint);

            int dayDiff = (cal.get(Calendar.YEAR) - localYear) * 365 + (cal.get(Calendar.DAY_OF_YEAR) - localDay);
            String dayLabel = dayDiff > 0 ? "Tomorrow" : dayDiff < 0 ? "Yesterday" : "Today";
            c.drawText(dayLabel, cx, textY + 11f * dp, subPaint);

            double diffHrs = (tz.getOffset(now) - localOff) / 3600000.0;
            String offStr = diffHrs == Math.rint(diffHrs)
                    ? String.format("%+.0fHRS", diffHrs)
                    : String.format("%+.1fHRS", diffHrs);
            c.drawText(offStr, cx, textY + 21f * dp, subPaint);
        }
    }
}
