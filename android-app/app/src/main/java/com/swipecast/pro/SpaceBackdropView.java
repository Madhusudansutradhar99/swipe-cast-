package com.swipecast.pro;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;

/**
 * Frosted Dark Glassmorphic backdrop inspired by modern dark-glass studio dashboards.
 */
public class SpaceBackdropView extends View {
    private Bitmap cachedBg;

    public SpaceBackdropView(Context context) {
        super(context);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) return;
        if (cachedBg != null) {
            cachedBg.recycle();
        }
        cachedBg = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(cachedBg);

        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setShader(new LinearGradient(
                0f, 0f, w * 0.45f, h,
                Color.parseColor("#242227"),
                Color.parseColor("#131215"),
                Shader.TileMode.CLAMP
        ));
        c.drawRect(0f, 0f, w, h, bg);

        Paint orb = new Paint(Paint.ANTI_ALIAS_FLAG);
        // Warm terracotta-bronze studio smudge (matching Bento Glassmorphism)
        orb.setShader(new RadialGradient(
                w * 0.65f, h * 0.34f, w * 0.72f,
                Color.argb(66, 158, 96, 64),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP
        ));
        c.drawCircle(w * 0.65f, h * 0.34f, w * 0.72f, orb);

        // Dusty lavender-slate glass ambiance (top-left)
        orb.setShader(new RadialGradient(
                w * 0.22f, h * 0.20f, w * 0.68f,
                Color.argb(56, 102, 106, 134),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP
        ));
        c.drawCircle(w * 0.22f, h * 0.20f, w * 0.68f, orb);

        // Subtle warm charcoal vignette bottom
        orb.setShader(new RadialGradient(
                w * 0.45f, h * 0.88f, w * 0.62f,
                Color.argb(38, 132, 86, 62),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP
        ));
        c.drawCircle(w * 0.45f, h * 0.88f, w * 0.62f, orb);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (cachedBg != null && !cachedBg.isRecycled()) {
            canvas.drawBitmap(cachedBg, 0f, 0f, null);
        } else {
            canvas.drawColor(Color.parseColor("#18171B"));
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (cachedBg != null) {
            cachedBg.recycle();
            cachedBg = null;
        }
    }
}
