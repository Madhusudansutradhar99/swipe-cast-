package com.swipecast.pro;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;

/**
 * Glassmorphic Starship Portal + Full-Stage Matte-Black Rocket Lift-Off Renderer
 * featuring molten white-amber plasma exhaust and billowing volumetric launch smoke clouds.
 */
public class PortalSwipeView extends View {
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint particlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shockPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF cardRect = new RectF();
    private final RectF specRect = new RectF();

    private Shader idleBgShader, armedBgShader, glassBorderShader, armedBorderShader, topSpecShader;
    private Shader outerIdleShader, outerArmedShader;

    private final float[] pX = {0.10f, 0.24f, 0.38f, 0.62f, 0.76f, 0.90f};
    private final float[] pPhase = {0.0f, 0.35f, 0.68f, 0.18f, 0.52f, 0.85f};

    private ValueAnimator spinner;
    private float spinAngle = 0f;
    private float armProgress = 0f;
    private float launchProgress = -1f;
    private boolean isArmed = false;

    public PortalSwipeView(Context context) {
        super(context);
        borderPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeCap(Paint.Cap.ROUND);
        badgeBgPaint.setStyle(Paint.Style.FILL);
        badgeBgPaint.setColor(Color.argb(190, 14, 15, 20));
        shockPaint.setStyle(Paint.Style.STROKE);
        shockPaint.setStrokeWidth(5.5f);

        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        textPaint.setLetterSpacing(0.05f);
        subPaint.setTextAlign(Paint.Align.CENTER);
        subPaint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));

        spinner = ValueAnimator.ofFloat(0f, 360f);
        spinner.setDuration(2600);
        spinner.setRepeatCount(ValueAnimator.INFINITE);
        spinner.addUpdateListener(a -> {
            if (!isShown()) return;
            spinAngle = (float) a.getAnimatedValue();
            float step = isArmed ? 0.036f : 0.016f;
            for (int i = 0; i < pPhase.length; i++) {
                pPhase[i] = (pPhase[i] + step) % 1.0f;
            }
            invalidate();
        });
        spinner.start();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) return;
        float badgeCx = 24f + Math.min(w, h) * 0.34f;
        float cy = h * 0.5f;

        idleBgShader = new LinearGradient(0f, 0f, w, h,
                Color.argb(72, 92, 86, 102), Color.argb(56, 146, 92, 60), Shader.TileMode.CLAMP);
        armedBgShader = new LinearGradient(0f, 0f, w, h,
                Color.argb(110, 184, 104, 52), Color.argb(95, 245, 158, 11), Shader.TileMode.CLAMP);

        glassBorderShader = new LinearGradient(0f, 0f, 0f, h,
                Color.argb(95, 255, 255, 255), Color.argb(32, 255, 255, 255), Shader.TileMode.CLAMP);
        armedBorderShader = new LinearGradient(0f, 0f, 0f, h,
                Color.argb(235, 255, 255, 255), Color.argb(220, 251, 191, 36), Shader.TileMode.CLAMP);

        topSpecShader = new LinearGradient(0f, 0f, 0f, h * 0.45f,
                Color.argb(52, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP);

        outerIdleShader = new SweepGradient(badgeCx, cy,
                new int[]{Color.parseColor("#FBBF24"), Color.argb(210, 255, 255, 255), Color.argb(40, 255, 255, 255), Color.parseColor("#FBBF24")}, null);
        outerArmedShader = new SweepGradient(badgeCx, cy,
                new int[]{Color.parseColor("#FFFFFF"), Color.parseColor("#FDE047"), Color.parseColor("#EA580C"), Color.parseColor("#FFFFFF")}, null);
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (spinner == null) return;
        if (visibility == VISIBLE && isShown()) {
            if (!spinner.isStarted()) spinner.start();
            else spinner.resume();
        } else if (spinner.isRunning()) {
            spinner.pause();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (spinner != null) spinner.cancel();
    }

    public void setArmed(boolean armed) {
        if (this.isArmed == armed) return;
        this.isArmed = armed;
        ValueAnimator anim = ValueAnimator.ofFloat(armProgress, armed ? 1f : 0f);
        anim.setDuration(150);
        anim.setInterpolator(new DecelerateInterpolator());
        anim.addUpdateListener(a -> {
            armProgress = (float) a.getAnimatedValue();
            invalidate();
        });
        anim.start();
    }

    public void triggerShockwave() {
        ValueAnimator launch = ValueAnimator.ofFloat(0f, 1f);
        launch.setDuration(750);
        launch.setInterpolator(new DecelerateInterpolator());
        launch.addUpdateListener(a -> {
            launchProgress = (float) a.getAnimatedValue();
            invalidate();
        });
        launch.start();
    }

    /**
     * Draw sleek matte-black Starship rocket, molten white-amber thruster plume,
     * and billowing illuminated volumetric smoke clouds matching user reference art.
     */
    public static void drawStarshipRocket(
            Canvas canvas, float cx, float cy, float scale, float flamePower, float phaseDeg,
            float smokeY, float smokeSpread, float smokeAlpha) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Path path = new Path();

        // 1. Volumetric dark storm clouds + warm exhaust-lit smoke billows at launchpad base
        if (!Float.isNaN(smokeY) && smokeAlpha > 0.02f) {
            float sp = Math.max(85f, smokeSpread);
            float[][] darkClouds = {
                    {-0.90f, 16f, 130f, 62f, 200f},
                    {0.90f, 16f, 130f, 62f, 200f},
                    {-0.55f, 4f, 112f, 54f, 220f},
                    {0.55f, 4f, 112f, 54f, 220f},
                    {-0.26f, -6f, 88f, 46f, 210f},
                    {0.26f, -6f, 88f, 46f, 210f},
                    {0f, 14f, 155f, 66f, 215f}
            };
            for (float[] c : darkClouds) {
                float wobble = (float) Math.sin(phaseDeg * 0.08f + c[0] * 5f) * 6f;
                float px = cx + c[0] * sp + wobble;
                float py = smokeY + c[1];
                float rad = c[2] * scale * 0.55f;
                rad = Math.max(rad, c[2] * 0.85f);
                p.setShader(new RadialGradient(px, py, rad,
                        new int[]{
                                Color.argb((int) (c[4] * smokeAlpha), 52, 56, 66),
                                Color.argb((int) (c[4] * 0.72f * smokeAlpha), 24, 26, 32),
                                Color.argb(0, 10, 11, 14)
                        },
                        new float[]{0f, 0.56f, 1f}, Shader.TileMode.CLAMP));
                canvas.save();
                canvas.scale(1f, c[3] / c[2], px, py);
                canvas.drawCircle(px, py, rad, p);
                canvas.restore();
            }

            // Inner exhaust-illuminated cream/golden-amber mist clouds
            float[][] litClouds = {
                    {-0.36f, 2f, 76f, 42f, 190f},
                    {0.36f, 2f, 76f, 42f, 190f},
                    {-0.16f, -6f, 58f, 34f, 215f},
                    {0.16f, -6f, 58f, 34f, 215f},
                    {0f, -2f, 68f, 38f, 230f}
            };
            for (float[] c : litClouds) {
                float px = cx + c[0] * sp * 0.70f;
                float py = smokeY + c[1];
                float rad = c[2] * 0.92f;
                p.setShader(new RadialGradient(px, py, rad,
                        new int[]{
                                Color.argb((int) (c[4] * smokeAlpha), 255, 224, 168),
                                Color.argb((int) (c[4] * 0.62f * smokeAlpha), 174, 158, 140),
                                Color.argb(0, 38, 36, 42)
                        },
                        new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
                canvas.save();
                canvas.scale(1f, c[3] / c[2], px, py);
                canvas.drawCircle(px, py, rad, p);
                canvas.restore();
            }
            p.setShader(null);
        }

        canvas.save();
        canvas.translate(cx, cy);
        canvas.scale(scale, scale);

        // 2. Molten white-yellow-amber vertical exhaust jet
        if (flamePower > 0.02f) {
            float flicker = (float) Math.sin(phaseDeg * 0.65f) * 4.5f;
            float fLen = 48f + flamePower * 84f + flicker;
            float nozY = 44f;

            p.setShader(new RadialGradient(0f, nozY + fLen * 0.42f, 48f + flamePower * 28f,
                    new int[]{
                            Color.argb(Math.min(225, (int) (145 + flamePower * 75)), 255, 235, 156),
                            Color.argb(Math.min(175, (int) (95 + flamePower * 55)), 245, 132, 22),
                            Color.argb(0, 180, 70, 12)
                    },
                    new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP));
            canvas.save();
            canvas.scale(1f, 1.45f, 0f, nozY + fLen * 0.42f);
            canvas.drawCircle(0f, nozY + fLen * 0.42f, 40f + flamePower * 20f, p);
            canvas.restore();

            p.setShader(new LinearGradient(0f, nozY, 0f, nozY + fLen,
                    new int[]{Color.argb(245, 255, 250, 212), Color.argb(225, 253, 186, 48), Color.argb(150, 234, 88, 12), Color.argb(0, 120, 35, 5)},
                    new float[]{0f, 0.35f, 0.78f, 1f}, Shader.TileMode.CLAMP));
            path.reset();
            path.moveTo(-12f, nozY);
            path.quadTo(-14.5f, nozY + fLen * 0.45f, -3.5f + flicker * 0.25f, nozY + fLen);
            path.lineTo(3.5f - flicker * 0.25f, nozY + fLen);
            path.quadTo(14.5f, nozY + fLen * 0.45f, 12f, nozY);
            path.close();
            canvas.drawPath(path, p);

            float coreLen = fLen * 0.72f;
            p.setShader(new LinearGradient(0f, nozY, 0f, nozY + coreLen,
                    new int[]{Color.WHITE, Color.argb(235, 254, 243, 160), Color.argb(0, 245, 158, 11)},
                    null, Shader.TileMode.CLAMP));
            path.reset();
            path.moveTo(-6.4f, nozY);
            path.quadTo(-7.2f, nozY + coreLen * 0.55f, 0f, nozY + coreLen);
            path.quadTo(7.2f, nozY + coreLen * 0.55f, 6.4f, nozY);
            path.close();
            canvas.drawPath(path, p);
            p.setShader(null);
        }

        // 3. Swept matte-slate aerodynamic lower legs / fins
        Paint strokeP = new Paint(Paint.ANTI_ALIAS_FLAG);
        strokeP.setStyle(Paint.Style.STROKE);
        strokeP.setStrokeWidth(1.0f);

        path.reset();
        path.moveTo(-13.5f, 4f);
        path.lineTo(-30f, 26f);
        path.lineTo(-30f, 48f);
        path.lineTo(-27f, 48f);
        path.lineTo(-26.5f, 30f);
        path.lineTo(-13f, 28f);
        path.close();
        p.setShader(new LinearGradient(-30f, 4f, -13f, 48f,
                new int[]{Color.parseColor("#363A45"), Color.parseColor("#181A20"), Color.parseColor("#090A0D")},
                null, Shader.TileMode.CLAMP));
        canvas.drawPath(path, p);
        strokeP.setColor(Color.argb(95, 175, 185, 200));
        canvas.drawPath(path, strokeP);

        path.reset();
        path.moveTo(13.5f, 4f);
        path.lineTo(30f, 26f);
        path.lineTo(30f, 48f);
        path.lineTo(27f, 48f);
        path.lineTo(26.5f, 30f);
        path.lineTo(13f, 28f);
        path.close();
        p.setShader(new LinearGradient(13f, 4f, 30f, 48f,
                new int[]{Color.parseColor("#252830"), Color.parseColor("#101216"), Color.parseColor("#060709")},
                null, Shader.TileMode.CLAMP));
        canvas.drawPath(path, p);
        strokeP.setColor(Color.argb(75, 120, 128, 142));
        canvas.drawPath(path, strokeP);

        // 4. Twin ribbed copper/charcoal thruster engine bells
        for (float bx : new float[]{-6.8f, 6.8f}) {
            p.setShader(new LinearGradient(bx - 5.5f, 36f, bx + 5.5f, 45f,
                    new int[]{Color.parseColor("#57463A"), Color.parseColor("#272320"), Color.parseColor("#121010")},
                    null, Shader.TileMode.CLAMP));
            path.reset();
            path.moveTo(bx - 4f, 35f);
            path.lineTo(bx + 4f, 35f);
            path.lineTo(bx + 5.8f, 45f);
            path.lineTo(bx - 5.8f, 45f);
            path.close();
            canvas.drawPath(path, p);
            strokeP.setColor(Color.argb((int) (110 + 130 * Math.min(1f, flamePower)), 251, 146, 60));
            canvas.drawPath(path, strokeP);
        }

        // 5. Sleek matte-black cylindrical hull + ogive nosecone
        path.reset();
        path.moveTo(0f, -66f);
        path.quadTo(14.5f, -42f, 14f, -28f);
        path.lineTo(14f, 36f);
        path.lineTo(-14f, 36f);
        path.lineTo(-14f, -28f);
        path.quadTo(-14.5f, -42f, 0f, -66f);
        path.close();
        p.setShader(new LinearGradient(-14.5f, 0f, 14.5f, 0f,
                new int[]{
                        Color.parseColor("#434856"),
                        Color.parseColor("#292C34"),
                        Color.parseColor("#14161B"),
                        Color.parseColor("#060709")
                },
                new float[]{0f, 0.18f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawPath(path, p);
        strokeP.setColor(Color.argb(90, 190, 200, 218));
        canvas.drawPath(path, strokeP);

        p.setShader(null);
        strokeP.setColor(Color.argb(115, 115, 125, 142));
        canvas.drawLine(-13.8f, -28f, 13.8f, -28f, strokeP);

        // Dorsal center spine blade
        path.reset();
        path.moveTo(-1.4f, -12f);
        path.lineTo(1.4f, -12f);
        path.lineTo(2.0f, 48f);
        path.lineTo(-2.0f, 48f);
        path.close();
        p.setColor(Color.parseColor("#20232B"));
        canvas.drawPath(path, p);

        if (flamePower > 0.1f) {
            strokeP.setStrokeWidth(1.4f);
            strokeP.setColor(Color.argb((int) (170 * Math.min(1f, flamePower)), 253, 186, 116));
            canvas.drawLine(-13f, 29f, -26.5f, 31f, strokeP);
            canvas.drawLine(13f, 29f, 26.5f, 31f, strokeP);
        }

        canvas.restore();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        float pad = 6f - armProgress * 3f;
        cardRect.set(pad, pad, w - pad, h - pad);

        bgPaint.setShader(isArmed ? armedBgShader : idleBgShader);
        canvas.drawRoundRect(cardRect, 26f, 26f, bgPaint);

        specRect.set(cardRect.left + 4f, cardRect.top + 2f, cardRect.right - 4f, cardRect.top + h * 0.44f);
        sheenPaint.setShader(topSpecShader);
        canvas.drawRoundRect(specRect, 24f, 24f, sheenPaint);

        // Rising golden plasma embers
        for (int i = 0; i < pX.length; i++) {
            float px = w * pX[i];
            float py = h * (0.90f - pPhase[i] * 0.80f);
            int alpha = (int) (Math.sin(pPhase[i] * Math.PI) * (isArmed ? 215 : 110));
            particlePaint.setColor(i % 2 == 0 ? Color.parseColor("#FFFFFF") : Color.parseColor("#FBBF24"));
            particlePaint.setAlpha(Math.max(0, Math.min(255, alpha)));
            canvas.drawCircle(px, py, 2.2f + armProgress * 2.2f, particlePaint);
        }

        borderPaint.setStrokeWidth(2.4f + armProgress * 2.2f);
        borderPaint.setShader(isArmed ? armedBorderShader : glassBorderShader);
        canvas.drawRoundRect(cardRect, 26f, 26f, borderPaint);

        // Fixed left circular Starship emblem (never collides with center title text!)
        float rOuter = Math.min(w, h) * (0.31f + armProgress * 0.04f);
        float badgeCx = cardRect.left + rOuter + 18f;
        float cy = h * 0.5f;

        canvas.drawCircle(badgeCx, cy, rOuter, badgeBgPaint);
        canvas.save();
        canvas.rotate(spinAngle, badgeCx, cy);
        ringPaint.setShader(isArmed ? outerArmedShader : outerIdleShader);
        ringPaint.setStrokeWidth(3.6f + armProgress * 2f);
        canvas.drawCircle(badgeCx, cy, rOuter, ringPaint);
        canvas.restore();

        drawStarshipRocket(canvas, badgeCx, cy + 2f, rOuter / 112f * 0.92f,
                0.35f + armProgress * 0.9f, spinAngle, Float.NaN, 0f, 0f);

        if (launchProgress >= 0f && launchProgress < 1f) {
            float sr = rOuter + launchProgress * (w * 0.48f);
            shockPaint.setColor(Color.WHITE);
            shockPaint.setAlpha((int) (200 * (1f - launchProgress)));
            canvas.drawCircle(w * 0.5f, cy, sr, shockPaint);
            shockPaint.setColor(Color.parseColor("#FBBF24"));
            shockPaint.setAlpha((int) (180 * (1f - launchProgress)));
            canvas.drawCircle(w * 0.5f, cy, sr * 0.65f, shockPaint);
        }

        float textCx = (badgeCx + rOuter + 12f + cardRect.right - 12f) * 0.5f;
        textPaint.setTextSize(26f + armProgress * 3f);
        textPaint.setColor(isArmed ? Color.parseColor("#FEF08A") : Color.parseColor("#FFFFFF"));
        canvas.drawText(isArmed ? "RELEASE FOR STARSHIP" : "STARSHIP PORTAL", textCx, cy - 3f, textPaint);

        subPaint.setTextSize(20f);
        subPaint.setColor(Color.parseColor("#D4D1DC"));
        canvas.drawText(
                isArmed ? "Igniting engines & launching..." : "Swipe card UP to launch to PC",
                textCx,
                cy + 27f,
                subPaint
        );
    }

    /**
     * Transparent full-tab overlay rendering the full matte-black Starship ignition & smoke lift-off.
     */
    public static class StarshipLaunchOverlay extends View {
        private final Paint phasePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float armLevel = 0f;
        private float launchT = -1f;
        private float phaseDeg = 0f;
        private ValueAnimator launchAnim;

        public StarshipLaunchOverlay(Context context) {
            super(context);
            setClickable(false);
            setFocusable(false);
        }

        public void setArmLevel(float arm01) {
            float clamped = Math.max(0f, Math.min(1f, arm01));
            if (Math.abs(this.armLevel - clamped) > 0.01f) {
                this.armLevel = clamped;
                phaseDeg = (phaseDeg + 18f) % 360f;
                invalidate();
            }
        }

        public void triggerStarshipLaunch() {
            if (launchAnim != null && launchAnim.isRunning()) launchAnim.cancel();
            setVisibility(VISIBLE);
            launchT = 0f;
            launchAnim = ValueAnimator.ofFloat(0f, 1f);
            launchAnim.setDuration(920);
            launchAnim.setInterpolator(new LinearInterpolator());
            launchAnim.addUpdateListener(a -> {
                launchT = (float) a.getAnimatedValue();
                phaseDeg = (launchT * 1080f) % 360f;
                invalidate();
            });
            launchAnim.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    launchT = -1f;
                    invalidate();
                }
            });
            launchAnim.start();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) return;
            if (launchT < 0f && armLevel <= 0.05f) return;

            float cx = w * 0.5f;
            float baseY = h * 0.64f;

            if (launchT >= 0f) {
                float t = launchT;
                float bgAlpha = (float) Math.sin(Math.min(1f, t) * Math.PI) * 0.86f;
                phasePaint.setColor(Color.argb((int) (255 * bgAlpha), 6, 7, 10));
                canvas.drawRect(0f, 0f, w, h, phasePaint);

                float liftK = t < 0.24f ? 0f : (float) Math.pow((t - 0.24f) / 0.76f, 2.25);
                float shakeX = (float) Math.sin(t * 78f) * (10f * (1f - liftK));
                float ry = baseY - liftK * (h * 0.88f);
                float rScale = (Math.min(w, h) / 290f) * (1.12f - liftK * 0.20f);
                float smokeAlpha = Math.min(1f, 0.50f + (float) Math.sin(Math.min(1f, t * 1.1f) * Math.PI) * 0.85f);

                drawStarshipRocket(
                        canvas,
                        cx + shakeX,
                        ry,
                        rScale,
                        Math.min(1.65f, 0.85f + t * 2.1f),
                        phaseDeg,
                        h - 56f,
                        w * (0.30f + t * 0.48f),
                        smokeAlpha
                );
            } else if (armLevel > 0.05f) {
                float rScale = (Math.min(w, h) / 360f);
                drawStarshipRocket(
                        canvas,
                        cx,
                        h - 155f * rScale - armLevel * 28f,
                        rScale,
                        0.35f + armLevel * 0.90f,
                        phaseDeg,
                        h - 32f,
                        w * (0.22f + armLevel * 0.24f),
                        0.32f + armLevel * 0.62f
                );
            }
        }
    }
}
