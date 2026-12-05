package com.weatherwall.app;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Camera;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.LinearInterpolator;

import java.util.List;

/**
 * Часы в стиле flip clock: ЧЧ:ММ:СС, шесть карточек с двумя двоеточиями.
 * Часы и минуты перекидываются 3D-створками; секунды меняются сразу, без анимации,
 * чтобы табло не дёргалось каждую секунду.
 */
public class FlipClockView extends View {

    private static final long ANIM_DURATION = 520;
    private static final int DIGITS = 6;   // ЧЧ ММ СС
    private static final int ANIM_DIGITS = 4; // анимируем только часы и минуты

    private static class Digit {
        int cur = 0;
        int next = -1;
        boolean animating;
    }

    private final Digit[] digits = {
            new Digit(), new Digit(), new Digit(), new Digit(), new Digit(), new Digit()
    };
    private boolean initialized;
    private ValueAnimator anim;
    private float animFraction;

    private final Paint topPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bottomPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint seamPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cutoutPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint colonPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint digitPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint tilePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hourLabelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hourUnitPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hourTempPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Camera camera = new Camera();
    private final Matrix matrix = new Matrix();
    private final Path clipHalf = new Path();
    private final RectF halfRect = new RectF();

    private float radius;

    private boolean forecastMode;
    private List<WeatherRepository.Hour> hourly;
    private float secondsStartX;
    private OnSecondsAreaClickListener clickListener;

    /** Нажатие по области секунд (или прогноза) переключает режим. */
    public interface OnSecondsAreaClickListener {
        void onSecondsAreaClick();
    }

    public FlipClockView(Context context) {
        super(context);
        init();
    }

    public FlipClockView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public FlipClockView(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        init();
    }

    private void init() {
        topPaint.setColor(getColor(R.color.surface_hi));       // верхняя створка чуть светлее
        bottomPaint.setColor(getColor(R.color.surface_lo));    // нижняя чуть темнее
        seamPaint.setColor(getColor(R.color.bg));
        cutoutPaint.setColor(getColor(R.color.bg));
        shadePaint.setColor(0xFF000000);
        colonPaint.setColor(getColor(R.color.text_secondary));
        digitPaint.setColor(getColor(R.color.text_primary));
        digitPaint.setTypeface(Typeface.create("sans-serif-black", Typeface.NORMAL));
        digitPaint.setTextAlign(Paint.Align.CENTER);

        tilePaint.setColor(getColor(R.color.surface));
        hourLabelPaint.setColor(getColor(R.color.text_secondary));
        hourLabelPaint.setTextAlign(Paint.Align.CENTER);
        hourLabelPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        hourUnitPaint.setColor(getColor(R.color.text_tertiary));
        hourUnitPaint.setTextAlign(Paint.Align.CENTER);
        hourTempPaint.setColor(getColor(R.color.text_primary));
        hourTempPaint.setTextAlign(Paint.Align.CENTER);
        hourTempPaint.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));

        setClickable(true);
        radius = dp(10);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private int getColor(int res) {
        return getContext().getColor(res);
    }

    /**
     * Обновляет время. Вызывается раз в секунду; анимация стартует только при смене
     * часов или минут, секунды перерисовываются мгновенно.
     */
    public void setTime(int hours, int minutes, int seconds) {
        int[] target = {hours / 10, hours % 10, minutes / 10, minutes % 10,
                seconds / 10, seconds % 10};

        if (!initialized) {
            for (int i = 0; i < DIGITS; i++) {
                digits[i].cur = target[i];
            }
            initialized = true;
            invalidate();
            return;
        }

        boolean changed = false;
        for (int i = 0; i < ANIM_DIGITS; i++) {
            if (digits[i].cur != target[i]) {
                changed = true;
                break;
            }
        }
        if (!changed) {
            // секунды: просто меняем цифры без анимации
            boolean secondsChanged = false;
            for (int i = ANIM_DIGITS; i < DIGITS; i++) {
                if (digits[i].cur != target[i]) {
                    digits[i].cur = target[i];
                    digits[i].next = -1;
                    digits[i].animating = false;
                    secondsChanged = true;
                }
            }
            if (secondsChanged) {
                invalidate();
            }
            return;
        }

        // если предыдущая анимация ещё идёт — мгновенно завершаем её
        if (anim != null && anim.isRunning()) {
            anim.cancel();
        }
        for (int i = 0; i < ANIM_DIGITS; i++) {
            digits[i].next = target[i];
            digits[i].animating = digits[i].next != digits[i].cur;
        }
        for (int i = ANIM_DIGITS; i < DIGITS; i++) {
            digits[i].cur = target[i];
            digits[i].next = -1;
            digits[i].animating = false;
        }
        anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(ANIM_DURATION);
        anim.setInterpolator(new LinearInterpolator());
        anim.addUpdateListener(a -> {
            animFraction = (float) a.getAnimatedValue();
            invalidate();
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator a) {
                for (int i = 0; i < DIGITS; i++) {
                    if (digits[i].next >= 0) {
                        digits[i].cur = digits[i].next;
                    }
                    digits[i].next = -1;
                    digits[i].animating = false;
                }
                anim = null;
                invalidate();
            }
        });
        anim.start();
    }

    public void setOnSecondsAreaClickListener(OnSecondsAreaClickListener listener) {
        this.clickListener = listener;
    }

    /** Показывать вместо секунд почасовой прогноз. */
    public void setForecastMode(boolean on) {
        if (forecastMode != on) {
            forecastMode = on;
            invalidate();
        }
    }

    public boolean isForecastMode() {
        return forecastMode;
    }

    public void setHourly(List<WeatherRepository.Hour> hours) {
        hourly = hours;
        if (forecastMode) {
            invalidate();
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event.getAction() == MotionEvent.ACTION_UP
                && event.getX() >= secondsStartX && clickListener != null) {
            clickListener.onSecondsAreaClick();
            performClick();
        }
        return super.onTouchEvent(event);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth() - getPaddingLeft() - getPaddingRight();
        float h = getHeight() - getPaddingTop() - getPaddingBottom();
        if (w <= 0 || h <= 0) {
            return;
        }

        // геометрия: 6 карточек, 2 двоеточия и 4 зазора.
        // Карточки вытянуты по вертикали и занимают всю доступную высоту;
        // если не влезают по ширине — уменьшаем до ширины экрана.
        final float gapUnit = 0.10f;
        final float colonUnit = 0.42f;
        final float cardAspect = 0.44f; // ширина / высота карточки (было ~0.715)
        float units = DIGITS + 2 * colonUnit + (DIGITS - 2) * gapUnit; // 7.24
        float ch = h;
        float cw = ch * cardAspect;
        if (cw * units > w) {
            cw = w / units;
            ch = cw / cardAspect;
        }
        float totalW = units * cw;
        float x0 = getPaddingLeft() + (w - totalW) / 2f;
        float y0 = getPaddingTop() + (h - ch) / 2f;
        float gap = gapUnit * cw;
        float colonW = colonUnit * cw;

        float digitSize = ch * 0.72f;
        digitPaint.setTextSize(digitSize);
        Paint.FontMetrics fm = digitPaint.getFontMetrics();
        float cy = y0 + ch / 2f;
        float digitBaseY = cy - (fm.ascent + fm.descent) / 2f;

        float x = x0;
        for (int i = 0; i < DIGITS; i++) {
            if (i == ANIM_DIGITS) {
                secondsStartX = x;
                if (forecastMode) {
                    drawHourly(canvas, x, y0, getPaddingLeft() + w - x, ch);
                    break;
                }
            }
            drawCard(canvas, x, y0, cw, ch, digits[i], digitBaseY, i, animFraction);
            x += cw;
            if (i == 1 || (i == 3 && !forecastMode)) {
                float colonX = x + colonW / 2f;
                float r = cw * 0.075f;
                canvas.drawCircle(colonX, cy - ch * 0.13f, r, colonPaint);
                canvas.drawCircle(colonX, cy + ch * 0.13f, r, colonPaint);
                x += colonW;
            }
            if (i < DIGITS - 1) {
                x += gap;
            }
        }
    }

    /** 12 часов в два ряда по 6 колонок на месте секунд. */
    private void drawHourly(Canvas canvas, float x, float y, float w, float h) {
        int n = hourly == null ? 0 : Math.min(12, hourly.size());
        if (n <= 0) {
            hourLabelPaint.setTextSize(h * 0.06f);
            canvas.drawText("нет прогноза", x + w / 2f, y + h / 2f, hourLabelPaint);
            return;
        }
        final int cols = 6;
        float tileW = w / cols;
        float tileH = h / 2f;
        float pad = dp(3);
        hourLabelPaint.setTextSize(tileH * 0.20f);
        hourUnitPaint.setTextSize(tileH * 0.085f);
        hourTempPaint.setTextSize(tileH * 0.23f);

        for (int i = 0; i < n; i++) {
            WeatherRepository.Hour hour = hourly.get(i);
            int row = i / cols, col = i % cols;
            float tx = x + col * tileW + pad;
            float ty = y + row * tileH + pad;
            float tw = tileW - pad * 2f;
            float th = tileH - pad * 2f;
            canvas.drawRoundRect(tx, ty, tx + tw, ty + th, dp(7), dp(7), tilePaint);

            int hh = hour.hourOfDay;
            String digit = hh < 0 ? "--" : String.valueOf(hh);
            float labelBase = ty + th * 0.22f;
            canvas.drawText(digit, tx + tw / 2f, labelBase, hourLabelPaint);
            canvas.drawText(hh < 0 ? "" : RuPlural.hour(getContext(), hh),
                    tx + tw / 2f, labelBase + th * 0.10f, hourUnitPaint);

            float iconSize = Math.min(tw * 0.65f, th * 0.27f);
            Drawable icon = getResources().getDrawable(
                    SymbolMapper.iconFor(hour.symbol), getContext().getTheme());
            if (icon != null) {
                int left = Math.round(tx + (tw - iconSize) / 2f);
                int top = Math.round(ty + th * 0.38f);
                icon.setBounds(left, top, Math.round(left + iconSize), Math.round(top + iconSize));
                icon.draw(canvas);
            }

            Paint.FontMetrics fm = hourTempPaint.getFontMetrics();
            float tempBase = ty + th - th * 0.04f - (fm.ascent + fm.descent) / 2f;
            String temp = Double.isNaN(hour.temp) ? "--°"
                    : String.format(java.util.Locale.getDefault(), "%d°", Math.round(hour.temp));
            canvas.drawText(temp, tx + tw / 2f, tempBase, hourTempPaint);
        }
    }

    /** Рисует одну карточку-цифру (со створками при анимации) + разрез и вырезы. */
    private void drawCard(Canvas canvas, float x, float y, float cw, float chh,
                          Digit d, float digitBaseY, int index, float fraction) {
        float halfH = chh / 2f;
        float seamY = y + halfH;

        if (!d.animating) {
            drawHalf(canvas, x, y, cw, halfH, true, d.cur, 0f, digitBaseY);
            drawHalf(canvas, x, seamY, cw, halfH, false, d.cur, 0f, digitBaseY);
        } else {
            // окна анимации со сдвигом: цифры перекидываются чуть последовательно
            float start = index * 0.08f;
            float t = (fraction - start) / 0.76f;
            t = t < 0f ? 0f : t > 1f ? 1f : t;
            float t1 = t < 0.5f ? t / 0.5f : 1f;              // фаза 1: старый верх падает
            float t2 = t < 0.5f ? 0f : (t - 0.5f) / 0.5f;     // фаза 2: новый низ открывается

            drawHalf(canvas, x, seamY, cw, halfH, false, d.next, 0f, digitBaseY);
            drawHalf(canvas, x, seamY, cw, halfH, false, d.cur, 90f * t2, digitBaseY);
            if (t < 0.5f) {
                drawHalf(canvas, x, y, cw, halfH, true, d.cur, -90f * t1, digitBaseY);
            } else {
                drawHalf(canvas, x, y, cw, halfH, true, d.next, -90f * (1f - t2), digitBaseY);
            }
        }

        // линия разреза и классические вырезы-«полукруги» по краям
        canvas.drawRect(x, seamY - dp(1.2f), x + cw, seamY + dp(1.2f), seamPaint);
        float r = dp(3.4f);
        canvas.drawCircle(x, seamY, r, cutoutPaint);
        canvas.drawCircle(x + cw, seamY, r, cutoutPaint);
    }

    /**
     * Рисует половину карточки, при angleDeg != 0 повёрнутую вокруг шарнира
     * на линии разреза (3D-перекидывание).
     */
    private void drawHalf(Canvas canvas, float x, float yTop, float cw, float chh,
                          boolean isTop, int digit, float angleDeg, float digitBaseY) {
        canvas.save();
        if (angleDeg != 0f) {
            float pivotX = x + cw / 2f;
            float pivotY = isTop ? yTop + chh : yTop;
            camera.save();
            camera.rotateX(angleDeg);
            camera.getMatrix(matrix);
            camera.restore();
            matrix.preTranslate(-pivotX, -pivotY);
            matrix.postTranslate(pivotX, pivotY);
            canvas.concat(matrix);
        }

        halfRect.set(x, yTop, x + cw, yTop + chh);
        clipHalf.reset();
        float r = radius;
        if (isTop) {
            clipHalf.addRoundRect(halfRect,
                    new float[]{r, r, r, r, 0, 0, 0, 0}, Path.Direction.CW);
        } else {
            clipHalf.addRoundRect(halfRect,
                    new float[]{0, 0, 0, 0, r, r, r, r}, Path.Direction.CW);
        }
        canvas.clipPath(clipHalf);

        Paint bg = isTop ? topPaint : bottomPaint;
        canvas.drawRect(x - dp(1), yTop - dp(1), x + cw + dp(1), yTop + chh + dp(1), bg);
        canvas.drawText(String.valueOf(digit), x + cw / 2f, digitBaseY, digitPaint);

        if (angleDeg != 0f) {
            shadePaint.setAlpha((int) (Math.abs(angleDeg) / 90f * 110f));
            canvas.drawRect(x - dp(1), yTop - dp(1), x + cw + dp(1), yTop + chh + dp(1), shadePaint);
        }
        canvas.restore();
    }
}
