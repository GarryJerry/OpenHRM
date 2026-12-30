// SPDX-License-Identifier: GPL-3.0-only
package com.garry.health;

import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import java.util.Locale;

public class HealthView extends View {
    public static final int STATE_IDLE = 0;
    public static final int STATE_WAITING = 1;
    public static final int STATE_MEASURING = 2;
    public static final int STATE_COMPLETE = 3;

    private static final float REF_W = 1440f;
    private static final float MIN_LOGICAL_H = 2100f;

    private static final int TARGET_NONE = 0;
    private static final int TARGET_AGE = 3;
    private static final int TARGET_SETTINGS = 4;
    private static final int TARGET_START = 5;

    public interface Listener {
        void onAgeClicked();
        void onSettingsClicked();
        void onStartStopClicked();
    }

    private Listener listener;

    private int state = STATE_IDLE;
    private boolean hrValid = false;
    private boolean spo2Valid = false;
    private float hr = 0f;
    private float spo2 = 0f;
    private int age = ThemeHelper.NO_AGE;

    private boolean hrEstValid = false;
    private float hrEstScore = 0.5f;
    private float hrShownScore = 0.5f;
    private String hrEstLabel;
    private boolean spo2EstValid = false;
    private float spo2EstScore = 0.5f;
    private float spo2ShownScore = 0.5f;
    private String spo2EstLabel;
    private long lastAnimMs = 0L;

    private boolean fingerPresent = false;
    private boolean detailedWaveform = false;
    private float[] waveIr;
    private float[] waveRed;
    private String statusText;
    private boolean ledOk = true;
    private boolean sensorMissing = false;

    private int pressedTarget = TARGET_NONE;
    private long animStart = SystemClock.uptimeMillis();

    // Theme-derived colors.
    private int bgColor = 0xFF000000;
    private int textPrimary = 0xFFFFFFFF;
    private int textSecondary = 0xFFBEBEBE;
    private int accentColor = 0xFF009688;
    private int onAccent = 0xFFFFFFFF;
    private int cardColor = 0xFF2B2B2B;
    private int cardPressed = 0xFF3C3C3C;
    private int gridColor = 0x22FFFFFF;
    private int traceRed = 0xFFFF8A80;
    private int barStart = 0xFF8C3A3A;
    private int barMid = 0xFF2F8A45;
    private boolean darkTheme = true;

    // Responsive transform (logical coordinate space -> pixels).
    private float viewScale = 1f;
    private float offX = 0f;
    private float logicalH = 2560f;

    // Computed layout in logical coordinates.
    private float gearCenterX = 1344f;
    private float gearCenterY = 152f;
    private float statusBaseline = 870f;
    private float graphLeft = 120f;
    private float graphTop = 930f;
    private float graphWidth = 1200f;
    private float graphBottom = 1570f;
    private float estimateRow1Baseline = 1630f;
    private float estimateRow2Baseline = 1780f;
    private float ageBoxTop = 1900f;
    private float ageBoxLeft = 1084f;
    private float ageBoxW = 128f;
    private float ageBoxH = 72f;
    private float buttonTop = 2030f;
    private float buttonHeight = 140f;
    private float buttonLeft = 480f;
    private float buttonWidth = 480f;
    private float disclaimerBaseline = 2300f;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface light = Typeface.create("sans-serif-light", Typeface.NORMAL);
    private final Typeface regular = Typeface.create("sans-serif", Typeface.NORMAL);
    private final Typeface medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final RectF rect = new RectF();
    private final Path path = new Path();
    private Drawable gearDrawable;

    public HealthView(Context context) {
        super(context);
        stroke.setStyle(Paint.Style.STROKE);
        text.setStyle(Paint.Style.FILL);
        gearDrawable = context.getDrawable(R.drawable.ic_settings);
        statusText = context.getString(R.string.status_idle);
        String needed = context.getString(R.string.estimate_measurement_needed);
        hrEstLabel = needed;
        spo2EstLabel = needed;
        applyTheme();
    }

    /** Re-reads system theme colors so the view follows light/dark mode. */
    public void applyTheme() {
        int[] attrs = new int[]{
                android.R.attr.colorBackground,
                android.R.attr.textColorPrimary,
                android.R.attr.textColorSecondary,
                android.R.attr.colorAccent
        };
        TypedArray ta = getContext().obtainStyledAttributes(attrs);
        bgColor = ta.getColor(0, 0xFF000000);
        textPrimary = ta.getColor(1, 0xFFFFFFFF);
        textSecondary = ta.getColor(2, 0xFFBEBEBE);
        accentColor = ta.getColor(3, 0xFF009688);
        ta.recycle();

        // colorBackground may carry alpha; composite over black/white for decision.
        bgColor |= 0xFF000000;
        darkTheme = luminance(bgColor) < 0.5;
        cardColor = blend(bgColor, textPrimary, darkTheme ? 0.14f : 0.10f);
        cardPressed = blend(bgColor, textPrimary, darkTheme ? 0.24f : 0.19f);
        gridColor = withAlpha(textPrimary, darkTheme ? 30 : 24);
        traceRed = darkTheme ? 0xFFFF8A80 : 0xFFD32F2F;
        barStart = darkTheme ? 0xFF8C3A3A : 0xFFE57373;
        barMid = darkTheme ? 0xFF2F8A45 : 0xFF4CAF50;
        onAccent = luminance(accentColor) > 0.55 ? 0xFF000000 : 0xFFFFFFFF;
        setBackgroundColor(bgColor);
        invalidate();
    }

    public int getThemeBackgroundColor() {
        return bgColor;
    }

    public boolean isDarkTheme() {
        return darkTheme;
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }

    private static int blend(int base, int over, float fraction) {
        int br = (base >> 16) & 0xFF, bg = (base >> 8) & 0xFF, bb = base & 0xFF;
        int or = (over >> 16) & 0xFF, og = (over >> 8) & 0xFF, ob = over & 0xFF;
        int r = Math.round(br + (or - br) * fraction);
        int g = Math.round(bg + (og - bg) * fraction);
        int b = Math.round(bb + (ob - bb) * fraction);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static float luminance(int color) {
        double r = ((color >> 16) & 0xFF) / 255.0;
        double g = ((color >> 8) & 0xFF) / 255.0;
        double b = (color & 0xFF) / 255.0;
        return (float) (0.2126 * r + 0.7152 * g + 0.0722 * b);
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    public void setAge(int age) {
        this.age = age;
        if (getWidth() > 0 && getHeight() > 0) {
            computeLayout(getWidth(), getHeight());
        }
        invalidate();
    }

    public void setState(int state) {
        this.state = state;
        invalidate();
    }

    public void setReadings(boolean hrValid, float hr, boolean spo2Valid, float spo2) {
        this.hrValid = hrValid;
        this.hr = hr;
        this.spo2Valid = spo2Valid;
        this.spo2 = spo2;
        invalidate();
    }

    public void setHrEstimate(boolean valid, float score, String label) {
        this.hrEstValid = valid;
        this.hrEstScore = Math.max(0f, Math.min(1f, score));
        this.hrEstLabel = label;
        invalidate();
    }

    public void setSpo2Estimate(boolean valid, float score, String label) {
        this.spo2EstValid = valid;
        this.spo2EstScore = Math.max(0f, Math.min(1f, score));
        this.spo2EstLabel = label;
        invalidate();
    }

    public void setWaveform(boolean fingerPresent, float[] waveIr, float[] waveRed) {
        this.fingerPresent = fingerPresent;
        this.waveIr = waveIr;
        this.waveRed = waveRed;
        invalidate();
    }

    /** Simple (single pulse trace) is the default; detailed adds the RED trace. */
    public void setDetailedWaveform(boolean detailed) {
        this.detailedWaveform = detailed;
        invalidate();
    }

    public void setStatus(String status) {
        this.statusText = status;
        invalidate();
    }

    public void resetAnimation() {
        animStart = SystemClock.uptimeMillis();
        lastAnimMs = 0L;
    }

    /**
     * Advances the assessment bar markers toward their targets using a
     * time-based exponential ease so updates glide instead of jumping.
     * Returns true while either marker is still moving.
     */
    private boolean advanceAnimations(long now) {
        long dt = lastAnimMs == 0L ? 16L : now - lastAnimMs;
        lastAnimMs = now;
        if (dt <= 0L) dt = 16L;
        if (dt > 80L) dt = 80L;
        float k = 1f - (float) Math.exp(-dt / 180.0);
        boolean moving = false;
        if (Math.abs(hrEstScore - hrShownScore) > 0.0005f) {
            hrShownScore += (hrEstScore - hrShownScore) * k;
            moving = true;
        } else {
            hrShownScore = hrEstScore;
        }
        if (Math.abs(spo2EstScore - spo2ShownScore) > 0.0005f) {
            spo2ShownScore += (spo2EstScore - spo2ShownScore) * k;
            moving = true;
        } else {
            spo2ShownScore = spo2EstScore;
        }
        return moving;
    }

    private void computeLayout(int w, int h) {
        if (w <= 0 || h <= 0) return;
        viewScale = Math.min(w / REF_W, h / MIN_LOGICAL_H);
        if (viewScale <= 0f) viewScale = 1f;
        offX = (w - REF_W * viewScale) / 2f;
        logicalH = h / viewScale;

        // Fixed upper section.
        gearCenterX = 1344f;
        gearCenterY = 152f;
        statusBaseline = 870f;
        graphLeft = 120f;
        graphTop = 930f;
        graphWidth = REF_W - 2f * graphLeft;

        // Bottom-anchored section.
        disclaimerBaseline = logicalH - 55f;
        float buttonBottom = disclaimerBaseline - 140f;
        buttonHeight = 140f;
        buttonTop = buttonBottom - buttonHeight;
        buttonLeft = 480f;
        buttonWidth = 480f;

        float ageBottom = buttonTop - 60f;
        ageBoxH = 72f;
        ageBoxTop = ageBottom - ageBoxH;
        ageBoxLeft = 1084f;
        ageBoxW = 128f;

        estimateRow1Baseline = ageBoxTop - 270f;
        estimateRow2Baseline = estimateRow1Baseline + 150f;

        boolean showBars = age >= 0;
        graphBottom = showBars
                ? (estimateRow1Baseline - 60f)
                : (ageBoxTop - 60f);
        float minGraphBottom = graphTop + 260f;
        if (graphBottom < minGraphBottom) graphBottom = minGraphBottom;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        computeLayout(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (getWidth() <= 0 || getHeight() <= 0) return;
        canvas.save();
        canvas.translate(offX, 0f);
        canvas.scale(viewScale, viewScale);

        long nowAbs = SystemClock.uptimeMillis();
        boolean animating = advanceAnimations(nowAbs);
        long now = nowAbs - animStart;
        float pulse = 0.60f + 0.40f * (float) (0.5 + 0.5 * Math.sin(now / 220.0));

        drawSettingsGear(canvas);
        drawReadings(canvas);
        drawStatus(canvas, pulse);
        drawGraph(canvas, pulse);
        drawEstimates(canvas);
        drawAgeRow(canvas);
        drawStartButton(canvas);
        drawDisclaimer(canvas);

        canvas.restore();
        if (animating) postInvalidateOnAnimation();
    }

    private void drawSettingsGear(Canvas canvas) {
        if (gearDrawable == null) return;
        // Standard Material Settings icon (24dp optical size), tinted monochrome.
        int color = pressedTarget == TARGET_SETTINGS ? textPrimary : textSecondary;
        gearDrawable.setTint(color);
        int size = 64;
        int left = Math.round(gearCenterX - size / 2f);
        int top = Math.round(gearCenterY - size / 2f);
        gearDrawable.setBounds(left, top, left + size, top + size);
        gearDrawable.draw(canvas);
    }

    private void drawReadings(Canvas canvas) {
        // Column labels.
        text.setTypeface(regular);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTextSize(46f);
        text.setColor(textSecondary);
        canvas.drawText(getContext().getString(R.string.hr_label), 360f, 360f, text);
        drawSpo2Label(canvas, 1080f, 360f, 46f, textSecondary, true);

        // Subtle vertical divider.
        stroke.setColor(withAlpha(textSecondary, 50));
        stroke.setStrokeWidth(2f);
        stroke.setPathEffect(null);
        canvas.drawLine(720f, 300f, 720f, 790f, stroke);

        // Heart-rate value.
        text.setTypeface(light);
        text.setTextAlign(Paint.Align.CENTER);
        text.setColor(textPrimary);
        if (hrValid) {
            text.setTextSize(250f);
            canvas.drawText(String.valueOf(Math.round(hr)), 360f, 690f, text);
        } else {
            text.setTextSize(170f);
            canvas.drawText(getContext().getString(R.string.placeholder_dash), 360f, 660f, text);
        }
        text.setTypeface(regular);
        text.setTextSize(52f);
        text.setColor(textSecondary);
        canvas.drawText(getContext().getString(R.string.unit_bpm), 360f, 765f, text);

        // SpO2 value.
        text.setTypeface(light);
        text.setColor(textPrimary);
        if (spo2Valid) {
            text.setTextSize(250f);
            canvas.drawText(String.valueOf(Math.round(spo2)), 1080f, 690f, text);
        } else {
            text.setTextSize(170f);
            canvas.drawText(getContext().getString(R.string.placeholder_dash), 1080f, 660f, text);
        }
        text.setTypeface(regular);
        text.setTextSize(52f);
        text.setColor(textSecondary);
        canvas.drawText(getContext().getString(R.string.unit_percent), 1080f, 765f, text);
    }

    private void drawSpo2Label(Canvas canvas, float cx, float baseline, float size,
                               int color, boolean centered) {
        Context ctx = getContext();
        String a = ctx.getString(R.string.spo2_label_o);
        String b = ctx.getString(R.string.spo2_label_two);
        String c = ctx.getString(R.string.spo2_label_saturation);
        text.setTextAlign(Paint.Align.LEFT);
        text.setTextSize(size);
        float w1 = text.measureText(a);
        text.setTextSize(size * 0.65f);
        float w2 = text.measureText(b);
        text.setTextSize(size);
        float w3 = text.measureText(c);
        float total = w1 + w2 + w3;
        float x = centered ? cx - total / 2f : cx;
        text.setColor(color);
        text.setTextSize(size);
        canvas.drawText(a, x, baseline, text);
        x += w1;
        text.setTextSize(size * 0.65f);
        canvas.drawText(b, x, baseline + size * 0.16f, text);
        x += w2;
        text.setTextSize(size);
        canvas.drawText(c, x, baseline, text);
        text.setTextAlign(Paint.Align.CENTER);
    }

    private void drawStatus(Canvas canvas, float pulse) {
        text.setTypeface(regular);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTextSize(38f);
        int color = textSecondary;
        if (state == STATE_WAITING) {
            int alpha = (int) (255 * pulse);
            color = withAlpha(textPrimary, alpha);
        } else if (state == STATE_MEASURING) {
            color = textPrimary;
        }
        text.setColor(color);
        canvas.drawText(statusText, 720f, statusBaseline, text);
    }

    private void drawGraph(Canvas canvas, float pulse) {
        float gx = graphLeft, gy = graphTop, gw = graphWidth, gh = graphBottom - graphTop;
        rect.set(gx, gy, gx + gw, gy + gh);
        path.reset();
        path.addRoundRect(rect, 36f, 36f, Path.Direction.CW);
        fill.setColor(cardColor);
        fill.setStyle(Paint.Style.FILL);
        fill.setShader(null);
        canvas.drawPath(path, fill);

        canvas.save();
        canvas.clipPath(path);

        // Subtle grid.
        stroke.setColor(gridColor);
        stroke.setStrokeWidth(2f);
        stroke.setPathEffect(null);
        for (int i = 1; i < 8; i++) {
            float x = gx + gw * i / 8f;
            canvas.drawLine(x, gy, x, gy + gh, stroke);
        }
        for (int i = 1; i < 4; i++) {
            float y = gy + gh * i / 4f;
            canvas.drawLine(gx, y, gx + gw, y, stroke);
        }

        boolean hasWave = waveIr != null && waveIr.length >= 10;
        boolean showWave = hasWave
                && (state == STATE_MEASURING || state == STATE_COMPLETE)
                && (fingerPresent || state == STATE_COMPLETE);

        if (showWave) {
            drawWaveforms(canvas, gx, gy, gw, gh);
        } else if (state == STATE_IDLE) {
            drawGraphIdle(canvas, gx, gy, gw, gh);
        } else if (state == STATE_COMPLETE) {
            text.setTypeface(regular);
            text.setTextAlign(Paint.Align.CENTER);
            text.setTextSize(44f);
            text.setColor(textSecondary);
            canvas.drawText(getContext().getString(R.string.status_complete),
                    720f, gy + gh / 2f + 15f, text);
        } else {
            drawFingerPrompt(canvas, gx, gy, gw, gh, pulse);
        }

        canvas.restore();
    }

    private void drawGraphIdle(Canvas canvas, float gx, float gy, float gw, float gh) {
        float cy = gy + gh / 2f;
        stroke.setColor(withAlpha(textSecondary, 130));
        stroke.setStrokeWidth(4f);
        stroke.setPathEffect(new DashPathEffect(new float[]{16f, 16f}, 0f));
        canvas.drawLine(gx + 70f, cy + 18f, gx + gw - 70f, cy + 18f, stroke);
        stroke.setPathEffect(null);
    }

    private void drawFingerPrompt(Canvas canvas, float gx, float gy, float gw, float gh, float pulse) {
        float cy = gy + gh / 2f;
        Context ctx = getContext();
        text.setTypeface(regular);
        text.setTextAlign(Paint.Align.CENTER);
        int alpha = (int) (255 * (0.62f + 0.38f * pulse));
        text.setColor(withAlpha(textPrimary, alpha));
        text.setTextSize(50f);
        canvas.drawText(ctx.getString(R.string.graph_finger_prompt_line1), 720f, cy - 42f, text);
        canvas.drawText(ctx.getString(R.string.graph_finger_prompt_line2), 720f, cy + 24f, text);
        text.setTextSize(33f);
        text.setColor(withAlpha(textSecondary, alpha));
        canvas.drawText(ctx.getString(R.string.graph_finger_prompt_cover), 720f, cy + 98f, text);
    }

    private void drawWaveforms(Canvas canvas, float gx, float gy, float gw, float gh) {
        float left = gx + 44f;
        float right = gx + gw - 44f;
        float centerY = gy + gh / 2f + 14f;
        float amp = Math.min(190f, Math.max(70f, gh * 0.30f));

        if (detailedWaveform) {
            if (waveIr != null) drawTrace(canvas, waveIr, left, right, centerY, amp, withAlpha(textPrimary, 235), 5f);
            if (waveRed != null) drawTrace(canvas, waveRed, left, right, centerY, amp, traceRed, 5f);

            Context ctx = getContext();
            text.setTypeface(regular);
            text.setTextAlign(Paint.Align.LEFT);
            text.setTextSize(30f);
            text.setColor(textPrimary);
            canvas.drawText(ctx.getString(R.string.graph_legend_ir), gx + 44f, gy + 58f, text);
            text.setColor(traceRed);
            canvas.drawText(ctx.getString(R.string.graph_legend_red), gx + 104f, gy + 58f, text);
        } else {
            // Simplified representation: a single primary pulse trace.
            if (waveIr != null) drawTrace(canvas, waveIr, left, right, centerY, amp, withAlpha(textPrimary, 235), 5f);
        }
    }

    private void drawTrace(Canvas canvas, float[] wave, float left, float right, float centerY,
                           float amp, int color, float width) {
        if (wave == null || wave.length < 2) return;
        path.reset();
        int n = wave.length;
        for (int i = 0; i < n; i++) {
            float x = left + (right - left) * i / (n - 1);
            float y = centerY - wave[i] * amp;
            if (i == 0) path.moveTo(x, y);
            else path.lineTo(x, y);
        }
        stroke.setColor(color);
        stroke.setStrokeWidth(width);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        stroke.setPathEffect(null);
        canvas.drawPath(path, stroke);

        if (state == STATE_MEASURING) {
            float lx = right;
            float ly = centerY - wave[n - 1] * amp;
            fill.setColor(color);
            fill.setStyle(Paint.Style.FILL);
            fill.setShader(null);
            canvas.drawCircle(lx, ly, 8f, fill);
        }
    }

    private void drawEstimateRow(Canvas canvas, float baseline, String label, boolean isSpo2,
                                 boolean valid, float score, String category) {
        float bx = 208f, bw = 1024f, bh = 42f;
        float by = baseline + 18f;

        // Left label.
        text.setTypeface(regular);
        text.setTextSize(34f);
        if (isSpo2) {
            drawSpo2Label(canvas, bx, baseline, 34f, textSecondary, false);
        } else {
            text.setTextAlign(Paint.Align.LEFT);
            text.setColor(textSecondary);
            canvas.drawText(label, bx, baseline, text);
        }

        // Right category.
        text.setTypeface(regular);
        text.setTextAlign(Paint.Align.RIGHT);
        text.setTextSize(38f);
        text.setColor(valid ? textPrimary : textSecondary);
        canvas.drawText(category, bx + bw, baseline, text);

        // Range bar.
        rect.set(bx, by, bx + bw, by + bh);
        path.reset();
        path.addRoundRect(rect, 10f, 10f, Path.Direction.CW);
        fill.setStyle(Paint.Style.FILL);
        fill.setShader(null);
        fill.setColor(cardColor);
        canvas.drawPath(path, fill);

        if (valid) {
            canvas.save();
            canvas.clipPath(path);
            LinearGradient grad;
            if (isSpo2) {
                // SpO2 is one-directional: low (red/dangerous) on the left to
                // healthy (green) on the right.
                grad = new LinearGradient(
                        bx, by, bx + bw, by,
                        new int[]{barStart, barMid},
                        new float[]{0f, 1f},
                        Shader.TileMode.CLAMP);
            } else {
                // Heart rate is symmetric: both very low and very high are worse.
                grad = new LinearGradient(
                        bx, by, bx + bw, by,
                        new int[]{barStart, barMid, barStart},
                        new float[]{0f, 0.5f, 1f},
                        Shader.TileMode.CLAMP);
            }
            fill.setShader(grad);
            canvas.drawRect(bx, by, bx + bw, by + bh, fill);
            fill.setShader(null);
            canvas.restore();

            float ix = bx + score * bw - 10f;
            if (ix < bx - 4f) ix = bx - 4f;
            if (ix > bx + bw - 16f) ix = bx + bw - 16f;
            fill.setColor(textPrimary);
            rect.set(ix, by - 7f, ix + 20f, by + bh + 7f);
            canvas.drawRoundRect(rect, 4f, 4f, fill);
        }
    }

    private void drawEstimates(Canvas canvas) {
        if (age < 0) return; // Range bars require a user age.
        drawEstimateRow(canvas, estimateRow1Baseline,
                getContext().getString(R.string.hr_label),
                false, hrEstValid, hrShownScore, hrEstLabel);
        drawEstimateRow(canvas, estimateRow2Baseline, "",
                true, spo2EstValid, spo2ShownScore, spo2EstLabel);
    }

    private void drawAgeRow(Canvas canvas) {
        text.setTypeface(regular);
        text.setTextAlign(Paint.Align.RIGHT);
        text.setTextSize(46f);
        text.setColor(textSecondary);
        canvas.drawText(getContext().getString(R.string.age_label),
                1072f, ageBoxTop + 48f, text);

        boolean pressed = pressedTarget == TARGET_AGE;
        fill.setColor(pressed ? cardPressed : cardColor);
        rect.set(ageBoxLeft, ageBoxTop, ageBoxLeft + ageBoxW, ageBoxTop + ageBoxH);
        canvas.drawRoundRect(rect, 14f, 14f, fill);

        text.setTextAlign(Paint.Align.CENTER);
        text.setColor(textPrimary);
        text.setTextSize(46f);
        String ageStr;
        if (age < 0) {
            ageStr = getContext().getString(R.string.placeholder_dash);
        } else if (age > 99) {
            ageStr = String.valueOf(age);
        } else {
            ageStr = String.format(Locale.getDefault(), "%02d", Math.max(0, age));
        }
        canvas.drawText(ageStr, ageBoxLeft + ageBoxW / 2f, ageBoxTop + 53f, text);
    }

    private void drawStartButton(Canvas canvas) {
        boolean pressed = pressedTarget == TARGET_START;
        int base = accentColor;
        fill.setColor(pressed ? blend(base, darkTheme ? 0xFF000000 : 0xFFFFFFFF, 0.18f) : base);
        rect.set(buttonLeft, buttonTop, buttonLeft + buttonWidth, buttonTop + buttonHeight);
        canvas.drawRoundRect(rect, 70f, 70f, fill);

        boolean running = state == STATE_WAITING || state == STATE_MEASURING;
        String label = getContext().getString(running
                ? R.string.action_stop : R.string.action_start);
        text.setTypeface(medium);
        text.setTextAlign(Paint.Align.CENTER);
        text.setColor(onAccent);
        text.setTextSize(54f);
        canvas.drawText(label, 720f, buttonTop + 89f, text);
    }

    private void drawDisclaimer(Canvas canvas) {
        text.setTypeface(regular);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTextSize(28f);
        text.setColor(withAlpha(textSecondary, 200));
        canvas.drawText(getContext().getString(R.string.disclaimer),
                720f, disclaimerBaseline, text);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        float x = (event.getX() - offX) / viewScale;
        float y = event.getY() / viewScale;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            pressedTarget = hitTest(x, y);
            invalidate();
            return pressedTarget != TARGET_NONE;
        } else if (action == MotionEvent.ACTION_MOVE) {
            int target = hitTest(x, y);
            if (target != pressedTarget) {
                pressedTarget = target;
                invalidate();
            }
            return true;
        } else if (action == MotionEvent.ACTION_UP) {
            int target = pressedTarget;
            pressedTarget = TARGET_NONE;
            invalidate();
            if (target != TARGET_NONE && hitTest(x, y) == target) {
                performClick();
                dispatch(target);
            }
            return true;
        } else if (action == MotionEvent.ACTION_CANCEL) {
            pressedTarget = TARGET_NONE;
            invalidate();
            return true;
        }
        return super.onTouchEvent(event);
    }

    @Override
    public boolean performClick() {
        super.performClick();
        return true;
    }

    private int hitTest(float x, float y) {
        float dx = x - gearCenterX, dy = y - gearCenterY;
        if (dx * dx + dy * dy <= 95f * 95f) return TARGET_SETTINGS;
        if (x >= 980f && x <= 1245f
                && y >= ageBoxTop - 25f && y <= ageBoxTop + ageBoxH + 20f) {
            return TARGET_AGE;
        }
        if (x >= buttonLeft - 10f && x <= buttonLeft + buttonWidth + 10f
                && y >= buttonTop - 15f && y <= buttonTop + buttonHeight + 15f) {
            return TARGET_START;
        }
        return TARGET_NONE;
    }

    private void dispatch(int target) {
        if (listener == null) return;
        switch (target) {
            case TARGET_AGE:
                listener.onAgeClicked();
                break;
            case TARGET_SETTINGS:
                listener.onSettingsClicked();
                break;
            case TARGET_START:
                listener.onStartStopClicked();
                break;
            default:
                break;
        }
    }
}
