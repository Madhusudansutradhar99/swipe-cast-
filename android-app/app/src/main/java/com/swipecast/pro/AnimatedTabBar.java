package com.swipecast.pro;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.OvershootInterpolator;

/**
 * Refined Matte Obsidian 4-tab floating dock with subtle Rose-Amber highlight pill & crisp typography.
 */
public class AnimatedTabBar extends View {
    public interface OnTabSelectedListener {
        void onTabSelected(int index);
    }

    private final String[] labels = {"Swipe", "Cast", "Pad & Keys", "Text"};
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bgRect = new RectF();
    private final RectF pillRect = new RectF();

    private int activeIdx = 0;
    private float indicatorPos = 0f;
    private OnTabSelectedListener listener;

    public AnimatedTabBar(Context context) {
        super(context);
        bgPaint.setColor(Color.parseColor("#121215"));
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(2.0f);
        strokePaint.setColor(Color.argb(38, 255, 255, 255));
        pillBorderPaint.setStyle(Paint.Style.STROKE);
        pillBorderPaint.setStrokeWidth(1.8f);
        pillBorderPaint.setColor(Color.argb(90, 255, 255, 255));
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        textPaint.setLetterSpacing(0.03f);
    }

    public void setOnTabSelectedListener(OnTabSelectedListener l) {
        this.listener = l;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0) {
            pillPaint.setShader(new LinearGradient(
                    0f, 0f, w, h,
                    Color.argb(56, 255, 255, 255),
                    Color.argb(30, 255, 255, 255),
                    Shader.TileMode.CLAMP
            ));
        }
    }

    public void setSelectedTab(int index) {
        if (index < 0 || index >= labels.length) return;
        activeIdx = index;
        ValueAnimator anim = ValueAnimator.ofFloat(indicatorPos, (float) index);
        anim.setDuration(220);
        anim.setInterpolator(new OvershootInterpolator(0.75f));
        anim.addUpdateListener(a -> {
            indicatorPos = (float) a.getAnimatedValue();
            invalidate();
        });
        anim.start();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            float tabW = getWidth() / (float) labels.length;
            int tapped = Math.max(0, Math.min(labels.length - 1, (int) (event.getX() / tabW)));
            if (tapped != activeIdx) {
                setSelectedTab(tapped);
                if (listener != null) listener.onTabSelected(tapped);
            }
            return true;
        }
        return super.onTouchEvent(event);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        bgRect.set(2f, 2f, w - 2f, h - 2f);

        canvas.drawRoundRect(bgRect, 34f, 34f, bgPaint);
        canvas.drawRoundRect(bgRect, 34f, 34f, strokePaint);

        float tabW = (w - 16f) / labels.length;
        float px = 8f + indicatorPos * tabW;
        pillRect.set(px, 8f, px + tabW, h - 8f);
        canvas.drawRoundRect(pillRect, 26f, 26f, pillPaint);
        canvas.drawRoundRect(pillRect, 26f, 26f, pillBorderPaint);

        textPaint.setTextSize(33f);
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float textY = h * 0.5f - (fm.ascent + fm.descent) * 0.5f;

        for (int i = 0; i < labels.length; i++) {
            float cx = 8f + i * tabW + tabW * 0.5f;
            float dist = Math.abs(indicatorPos - i);
            textPaint.setColor(dist < 0.5f ? Color.parseColor("#FFFFFF") : Color.parseColor("#9B99A3"));
            canvas.drawText(labels[i], cx, textY, textPaint);
        }
    }
}
