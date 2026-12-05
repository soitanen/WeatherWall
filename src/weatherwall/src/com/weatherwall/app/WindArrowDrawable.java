package com.weatherwall.app;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;

/**
 * Стрелка ветра: хвост (серый) показывает, откуда дует,
 * наконечник (цветной) — куда. Поворот: 0° = стрелка вверх (на север).
 */
public class WindArrowDrawable extends Drawable {

    private final Paint fromPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint toPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float degrees;

    public WindArrowDrawable(int fromColor, int toColor) {
        fromPaint.setColor(fromColor);
        fromPaint.setStrokeWidth(2f);
        toPaint.setColor(toColor);
    }

    /** Куда дует ветер = метеорологическое направление «откуда» + 180°. */
    public void setDegrees(float d) {
        degrees = d;
        invalidateSelf();
    }

    @Override
    public void draw(Canvas c) {
        float cx = getBounds().centerX();
        float cy = getBounds().centerY();
        float s = Math.min(getBounds().width(), getBounds().height());
        c.save();
        c.rotate(degrees, cx, cy);

        // хвост — источник ветра
        c.drawLine(cx, cy + s * 0.36f, cx, cy - s * 0.12f, fromPaint);
        c.drawCircle(cx, cy + s * 0.36f, s * 0.055f, fromPaint);

        // наконечник — направление, куда дует
        Path head = new Path();
        head.moveTo(cx, cy - s * 0.42f);
        head.lineTo(cx - s * 0.17f, cy - s * 0.10f);
        head.lineTo(cx + s * 0.17f, cy - s * 0.10f);
        head.close();
        c.drawPath(head, toPaint);

        c.restore();
    }

    @Override
    public void setAlpha(int alpha) {
        fromPaint.setAlpha(alpha);
        toPaint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter cf) {
        fromPaint.setColorFilter(cf);
        toPaint.setColorFilter(cf);
        invalidateSelf();
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
