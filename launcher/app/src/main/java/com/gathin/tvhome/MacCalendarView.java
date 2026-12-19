package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.View;

import java.util.Calendar;
import java.util.Locale;

/** Lightweight monthly calendar widget matching the macOS frosted card style. */
final class MacCalendarView extends View {
    private static final String[] DOW = {"S", "M", "T", "W", "T", "F", "S"};
    private final Paint monthPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dayPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint todayBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;

    MacCalendarView(Context context) {
        super(context);
        dp = getResources().getDisplayMetrics().density;
        monthPaint.setColor(0xF0FFFFFF);
        monthPaint.setTextSize(10f * dp);
        monthPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        monthPaint.setLetterSpacing(0.08f);

        dowPaint.setColor(0xAAFFFFFF);
        dowPaint.setTextSize(7.5f * dp);
        dowPaint.setTextAlign(Paint.Align.CENTER);
        dowPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));

        dayPaint.setColor(0xF0FFFFFF);
        dayPaint.setTextSize(8.2f * dp);
        dayPaint.setTextAlign(Paint.Align.CENTER);
        dayPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));

        todayBg.setColor(0xFFFFFFFF);
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        Calendar cal = Calendar.getInstance();
        int today = cal.get(Calendar.DAY_OF_MONTH);
        int maxDays = cal.getActualMaximum(Calendar.DAY_OF_MONTH);
        String month = cal.getDisplayName(Calendar.MONTH, Calendar.LONG, Locale.ENGLISH);
        if (month == null) month = "";
        cal.set(Calendar.DAY_OF_MONTH, 1);
        int firstCol = cal.get(Calendar.DAY_OF_WEEK) - 1; // 0 = Sun

        float padX = 12f * dp;
        float w = getWidth() - padX * 2f;
        float colW = w / 7f;
        float h = getHeight();

        c.drawText(month.toUpperCase(Locale.ENGLISH), padX + 2f * dp, 19f * dp, monthPaint);

        float dowY = 33f * dp;
        for (int i = 0; i < 7; i++) {
            float cx = padX + colW * (i + 0.5f);
            c.drawText(DOW[i], cx, dowY, dowPaint);
        }

        int totalCells = firstCol + maxDays;
        int rows = (totalCells + 6) / 7;
        float startY = 47f * dp;
        float rowH = Math.min(15.5f * dp, (h - startY - 8f * dp) / Math.max(rows, 5));
        float textOffset = (dayPaint.descent() + dayPaint.ascent()) / 2f;

        for (int d = 1; d <= maxDays; d++) {
            int idx = firstCol + d - 1;
            int col = idx % 7;
            int row = idx / 7;
            float cx = padX + colW * (col + 0.5f);
            float cy = startY + rowH * (row + 0.35f);
            if (d == today) {
                c.drawCircle(cx, cy, 6.8f * dp, todayBg);
                dayPaint.setColor(0xFF282570);
                dayPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            } else {
                dayPaint.setColor(0xECFFFFFF);
                dayPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
            }
            c.drawText(String.valueOf(d), cx, cy - textOffset, dayPaint);
        }
    }
}
