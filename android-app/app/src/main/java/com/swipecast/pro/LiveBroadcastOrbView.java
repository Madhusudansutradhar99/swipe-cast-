package com.swipecast.pro;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.view.View;

/**
 * Refined Matte Obsidian broadcast radar orb with Rose-Amber sweep ring.
 */
public class LiveBroadcastOrbView extends View {
    private final Paint orbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint wavePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private Shader idleOrbShader, liveOrbShader;
    private Shader idleSweepShader, liveSweepShader;
    private final ValueAnimator anim;

    private float angle = 0f;
    private float wave = 0f;
    private boolean live = false;

    public LiveBroadcastOrbView(Context context) {
        super(context);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeCap(Paint.Cap.ROUND);
        ringPaint.setStrokeWidth(7f);
        wavePaint.setStyle(Paint.Style.STROKE);
        wavePaint.setStrokeWidth(3.5f);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        textPaint.setLetterSpacing(0.05f);
        subPaint.setTextAlign(Paint.Align.CENTER);
        subPaint.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));

        anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(2400);
        anim.setRepeatCount(ValueAnimator.INFINITE);
        anim.addUpdateListener(a -> {
            if (!isShown()) return;
            angle = (angle + (live ? 4.0f : 1.4f)) % 360f;
            wave = (float) a.getAnimatedValue();
            invalidate();
        });
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) return;
        float cx = w * 0.5f;
        float cy = h * 0.5f;
        float baseR = Math.max(20f, Math.min(w, h) * 0.28f);

        idleOrbShader = new RadialGradient(cx, cy, baseR,
                Color.parseColor("#2A282F"), Color.parseColor("#161519"), Shader.TileMode.CLAMP);
        liveOrbShader = new RadialGradient(cx, cy, baseR,
                Color.parseColor("#6E4634"), Color.parseColor("#211917"), Shader.TileMode.CLAMP);

        idleSweepShader = new SweepGradient(cx, cy,
                new int[]{Color.parseColor("#D8DF54"), Color.argb(180, 255, 255, 255), Color.TRANSPARENT, Color.parseColor("#D8DF54")}, null);
        liveSweepShader = new SweepGradient(cx, cy,
                new int[]{Color.parseColor("#6EE7B7"), Color.parseColor("#D8DF54"), Color.TRANSPARENT, Color.parseColor("#6EE7B7")}, null);
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility == VISIBLE && isShown()) {
            if (!anim.isStarted()) anim.start();
            else anim.resume();
        } else if (anim.isRunning()) {
            anim.pause();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        anim.cancel();
    }

    public void setLive(boolean isLive) {
        this.live = isLive;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;
        float cx = w * 0.5f;
        float cy = h * 0.5f;
        float baseR = Math.min(w, h) * 0.28f;

        int waveCount = live ? 3 : 2;
        wavePaint.setColor(live ? Color.parseColor("#6EE7B7") : Color.parseColor("#D8DF54"));
        for (int i = 0; i < waveCount; i++) {
            float p = (wave + (i / (float) waveCount)) % 1.0f;
            float wr = baseR + p * baseR * 0.90f;
            wavePaint.setAlpha((int) ((1f - p) * (live ? 150 : 75)));
            canvas.drawCircle(cx, cy, wr, wavePaint);
        }

        orbPaint.setShader(live ? liveOrbShader : idleOrbShader);
        canvas.drawCircle(cx, cy, baseR, orbPaint);

        canvas.save();
        canvas.rotate(angle, cx, cy);
        ringPaint.setShader(live ? liveSweepShader : idleSweepShader);
        canvas.drawCircle(cx, cy, baseR + 12f, ringPaint);
        canvas.restore();

        textPaint.setTextSize(42f);
        textPaint.setColor(Color.parseColor("#F8FAFC"));
        canvas.drawText(live ? "● LIVE" : "MIRROR", cx, cy - 4f, textPaint);

        subPaint.setTextSize(24f);
        subPaint.setColor(Color.parseColor("#CBD5E1"));
        canvas.drawText(live ? "Tap to Stop" : "Tap to Cast Screen", cx, cy + 38f, subPaint);
    }
}
