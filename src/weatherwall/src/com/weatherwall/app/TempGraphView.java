package com.weatherwall.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;

import java.util.List;

/** Линия температур по дням: максимум и минимум, точки и подписи. */
public class TempGraphView extends View {

    private final Paint hiPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint loPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private List<WeatherRepository.Day> days;

    public TempGraphView(Context context) {
        super(context);
        init();
    }

    public TempGraphView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        hiPaint.setColor(getColor(0xFF8AB4F8));
        hiPaint.setStyle(Paint.Style.STROKE);
        hiPaint.setStrokeWidth(dp(2.5f));
        loPaint.setColor(getColor(0xFF5F6368));
        loPaint.setStyle(Paint.Style.STROKE);
        loPaint.setStrokeWidth(dp(2f));
        dotPaint.setColor(getColor(0xFF8AB4F8));
        labelPaint.setColor(getColor(0xFF9AA0A6));
        labelPaint.setTextSize(sp(12));
        labelPaint.setTextAlign(Paint.Align.CENTER);
        gridPaint.setColor(0xFF23262F);
        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(dp(1));
    }

    public void setDays(List<WeatherRepository.Day> data) {
        days = data;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0 || days == null || days.isEmpty()) {
            return;
        }
        float min = Float.MAX_VALUE, max = -Float.MAX_VALUE;
        for (WeatherRepository.Day d : days) {
            if (!Double.isNaN(d.lo) && d.lo < min) min = (float) d.lo;
            if (!Double.isNaN(d.hi) && d.hi > max) max = (float) d.hi;
        }
        if (min == Float.MAX_VALUE || max == -Float.MAX_VALUE) {
            return;
        }
        if (max - min < 2f) {
            max = min + 2f;
        }
        float padX = dp(18), padTop = dp(14), padBottom = dp(18);
        float usableH = h - padTop - padBottom;
        float dx = (w - padX * 2) / Math.max(1, days.size() - 1);

        for (int i = 0; i < days.size(); i++) {
            float gx = padX + i * dx;
            canvas.drawLine(gx, padTop - dp(4), gx, h - padBottom + dp(4), gridPaint);
        }

        drawLine(canvas, true, min, max, padX, dx, padTop, usableH);
        drawLine(canvas, false, min, max, padX, dx, padTop, usableH);
    }

    private void drawLine(Canvas canvas, boolean high, float min, float max,
                          float padX, float dx, float padTop, float usableH) {
        Path path = new Path();
        boolean first = true;
        for (int i = 0; i < days.size(); i++) {
            WeatherRepository.Day d = days.get(i);
            double value = high ? d.hi : d.lo;
            if (Double.isNaN(value) || value > 900) {
                continue;
            }
            float x = padX + i * dx;
            float y = padTop + (max - (float) value) / (max - min) * usableH;
            if (first) {
                path.moveTo(x, y);
                first = false;
            } else {
                path.lineTo(x, y);
            }
            if (high) {
                canvas.drawCircle(x, y, dp(3.5f), dotPaint);
                canvas.drawText(String.format(java.util.Locale.getDefault(), "%d°",
                        Math.round(value)), x, y - dp(9), labelPaint);
            } else {
                canvas.drawCircle(x, y, dp(2.5f), loPaint);
            }
        }
        canvas.drawPath(path, high ? hiPaint : loPaint);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private float sp(float v) {
        return v * getResources().getDisplayMetrics().scaledDensity;
    }

    private int getColor(int c) {
        return c;
    }
}
