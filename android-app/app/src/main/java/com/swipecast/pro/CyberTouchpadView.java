package com.swipecast.pro;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

/**
 * Laptop-grade Precision Multi-Touch Trackpad View:
 * - 1 finger drag: Smooth velocity-accelerated cursor move
 * - 1 finger tap: Left click; double-tap & drag: Window drag / text selection
 * - 2 finger vertical/horizontal slide: Smooth 2D scroll
 * - 2 finger pinch/spread: Ctrl+Scroll Zoom
 * - 2 finger tap: Right click
 * - 3 finger swipe Up/Down/Left/Right: Task View / Show Desktop / Switch Virtual Desktops
 */
public class CyberTouchpadView extends View {
    public interface Listener {
        void onMove(int dx, int dy);
        void onAction(String action, int delta, int hdelta);
    }

    private Listener listener;
    private float sensitivity = 1.65f;
    private boolean dragLock = false;

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bracketPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hudPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF cardRect = new RectF();

    private String hudLabel = "PRECISION MULTI-TOUCH PAD";
    private long hudExpireMs = 0L;

    // Visual finger positions (up to 4 pointers)
    private int activePointers = 0;
    private final float[] ptrX = new float[4];
    private final float[] ptrY = new float[4];

    // Gesture state
    private int maxFingersInGesture = 0;
    private long gestureDownMs = 0L;
    private long lastTapUpMs = 0L;
    private boolean oneFingerDragging = false;
    private boolean gestureMoved = false;
    private boolean threeFingerFired = false;

    private int activePointerId = MotionEvent.INVALID_POINTER_ID;
    private float downX, downY, lastX, lastY;
    private float smoothDx = 0f, smoothDy = 0f;
    private float flingScrollY = 0f, flingScrollX = 0f;
    private final Runnable inertiaTick = new Runnable() {
        @Override
        public void run() {
            if (Math.abs(flingScrollY) < 2.5f && Math.abs(flingScrollX) < 2.5f) {
                flingScrollY = 0f;
                flingScrollX = 0f;
                return;
            }
            if (listener != null) {
                listener.onAction("scroll", Math.round(flingScrollY), Math.round(flingScrollX));
            }
            flingScrollY *= 0.84f;
            flingScrollX *= 0.84f;
            postDelayed(this, 16L);
        }
    };
    private float pendingDx = 0f, pendingDy = 0f;
    private long lastMoveSendMs = 0L;

    private float lastMidX, lastMidY, lastSpan;
    private float pendingScrollY = 0f, pendingScrollX = 0f, pendingZoom = 0f;
    private long lastScrollSendMs = 0L;
    private float down3X, down3Y;
    private Shader cachedBgShader, cachedBorderIdle, cachedBorderDrag;

    public CyberTouchpadView(Context context) {
        super(context);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(2.6f);

        gridPaint.setColor(Color.argb(18, 255, 255, 255));
        gridPaint.setStrokeWidth(1.0f);

        bracketPaint.setStyle(Paint.Style.STROKE);
        bracketPaint.setStrokeWidth(3.5f);
        bracketPaint.setStrokeCap(Paint.Cap.ROUND);
        bracketPaint.setColor(Color.parseColor("#D8DF54"));

        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(3.2f);

        hudPaint.setTextSize(dp(10.5f));
        hudPaint.setTypeface(Typeface.MONOSPACE);

        hintPaint.setTextAlign(Paint.Align.CENTER);
        hintPaint.setColor(Color.parseColor("#64748B"));
        hintPaint.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        hintPaint.setTextSize(dp(11.5f));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) return;
        cachedBgShader = new LinearGradient(0, 0, w, h,
                Color.argb(60, 102, 106, 134), Color.argb(46, 36, 34, 42), Shader.TileMode.CLAMP);
        cachedBorderIdle = new LinearGradient(0, 0, w, h,
                Color.argb(85, 255, 255, 255), Color.argb(35, 255, 255, 255), Shader.TileMode.CLAMP);
        cachedBorderDrag = new LinearGradient(0, 0, w, h,
                Color.parseColor("#D8DF54"), Color.parseColor("#B4714C"), Shader.TileMode.CLAMP);
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    public void setSensitivity(float s) {
        this.sensitivity = s;
        showHud("SENSITIVITY " + String.format("%.1fx", s));
    }

    public void setDragLock(boolean enabled) {
        this.dragLock = enabled;
        if (listener != null) {
            listener.onAction(enabled ? "left_down" : "left_up", 0, 0);
        }
        showHud(enabled ? "DRAG LOCK ENGAGED" : "DRAG LOCK RELEASED");
    }

    public boolean isDragLock() {
        return dragLock;
    }

    private void showHud(String msg) {
        hudLabel = msg;
        hudExpireMs = System.currentTimeMillis() + 1400L;
        invalidate();
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        int count = ev.getPointerCount();
        long now = System.currentTimeMillis();

        activePointers = (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
                ? 0 : Math.min(count, 4);
        for (int i = 0; i < activePointers; i++) {
            ptrX[i] = ev.getX(i);
            ptrY[i] = ev.getY(i);
        }

        switch (action) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                removeCallbacks(inertiaTick);
                flingScrollY = flingScrollX = 0f;
                activePointerId = ev.getPointerId(0);
                maxFingersInGesture = 1;
                gestureDownMs = now;
                gestureMoved = false;
                oneFingerDragging = false;
                threeFingerFired = false;
                downX = lastX = ev.getX(0);
                downY = lastY = ev.getY(0);
                smoothDx = smoothDy = 0f;
                pendingDx = pendingDy = 0f;
                lastMoveSendMs = 0L;
                // Laptop double-tap-and-drag detection
                if (!dragLock && (now - lastTapUpMs) < 270 && listener != null) {
                    oneFingerDragging = true;
                    listener.onAction("left_down", 0, 0);
                    showHud("1F DRAG & SELECT");
                }
                invalidate();
                return true;

            case MotionEvent.ACTION_POINTER_DOWN:
                maxFingersInGesture = Math.max(maxFingersInGesture, count);
                if (count == 2) {
                    if (oneFingerDragging && listener != null) {
                        listener.onAction("left_up", 0, 0);
                        oneFingerDragging = false;
                    }
                    lastMidX = (ev.getX(0) + ev.getX(1)) * 0.5f;
                    lastMidY = (ev.getY(0) + ev.getY(1)) * 0.5f;
                    lastSpan = (float) Math.hypot(ev.getX(1) - ev.getX(0), ev.getY(1) - ev.getY(0));
                    pendingScrollY = pendingScrollX = pendingZoom = 0f;
                    lastScrollSendMs = now;
                    showHud("2F SCROLL / PINCH / RIGHT TAP");
                } else if (count >= 3) {
                    down3X = (ev.getX(0) + ev.getX(1) + ev.getX(2)) / 3f;
                    down3Y = (ev.getY(0) + ev.getY(1) + ev.getY(2)) / 3f;
                    threeFingerFired = false;
                    showHud("3F SWIPE: TASK VIEW / DESKTOP");
                }
                invalidate();
                return true;

            case MotionEvent.ACTION_MOVE:
                if (count == 1 && maxFingersInGesture == 1) {
                    int idx = ev.findPointerIndex(activePointerId);
                    if (idx < 0) idx = 0;
                    float density = Math.max(1f, getResources().getDisplayMetrics().density);
                    int hist = ev.getHistorySize();
                    for (int h = 0; h <= hist; h++) {
                        float sx = (h < hist) ? ev.getHistoricalX(idx, h) : ev.getX(idx);
                        float sy = (h < hist) ? ev.getHistoricalY(idx, h) : ev.getY(idx);
                        float rawDx = sx - lastX;
                        float rawDy = sy - lastY;
                        lastX = sx;
                        lastY = sy;

                        // EMA jitter filter + laptop ballistic acceleration
                        smoothDx = smoothDx * 0.30f + rawDx * 0.70f;
                        smoothDy = smoothDy * 0.30f + rawDy * 0.70f;
                        float normDx = smoothDx / (density * 0.50f);
                        float normDy = smoothDy / (density * 0.50f);
                        float speedDp = (float) Math.hypot(normDx, normDy);
                        float gain = sensitivity * (0.78f + Math.min(2.6f, speedDp * 0.16f));
                        pendingDx += normDx * gain;
                        pendingDy += normDy * gain;
                    }
                    if (Math.hypot(lastX - downX, lastY - downY) > dp(6)) {
                        gestureMoved = true;
                    }
                    if (now - lastMoveSendMs >= 4) {
                        int sendX = (int) pendingDx;
                        int sendY = (int) pendingDy;
                        if (sendX != 0 || sendY != 0) {
                            pendingDx -= sendX;
                            pendingDy -= sendY;
                            if (listener != null) listener.onMove(sendX, sendY);
                            lastMoveSendMs = now;
                        }
                    }
                } else if (count == 2 && maxFingersInGesture == 2) {
                    float midX = (ev.getX(0) + ev.getX(1)) * 0.5f;
                    float midY = (ev.getY(0) + ev.getY(1)) * 0.5f;
                    float span = (float) Math.hypot(ev.getX(1) - ev.getX(0), ev.getY(1) - ev.getY(0));

                    float dMidX = midX - lastMidX;
                    float dMidY = midY - lastMidY;
                    float dSpan = span - lastSpan;
                    lastMidX = midX;
                    lastMidY = midY;
                    lastSpan = span;

                    if (Math.abs(dMidX) + Math.abs(dMidY) + Math.abs(dSpan) > dp(3)) {
                        gestureMoved = true;
                    }

                    pendingScrollY += dMidY * 3.0f;
                    pendingScrollX += dMidX * 3.0f;
                    pendingZoom += dSpan * 2.4f;
                    flingScrollY = flingScrollY * 0.4f + (dMidY * 2.4f) * 0.6f;
                    flingScrollX = flingScrollX * 0.4f + (-dMidX * 2.0f) * 0.6f;

                    if (now - lastScrollSendMs >= 12 && listener != null) {
                        if (Math.abs(pendingZoom) > dp(9) && Math.abs(dSpan) > (Math.abs(dMidX) + Math.abs(dMidY)) * 0.7f) {
                            int z = (int) pendingZoom;
                            if (z != 0) {
                                listener.onAction("zoom", z, 0);
                                pendingZoom -= z;
                            }
                            pendingScrollX = 0f;
                            pendingScrollY = 0f;
                            flingScrollX = flingScrollY = 0f;
                            showHud("2F PINCH ZOOM");
                            lastScrollSendMs = now;
                        } else if (Math.abs(pendingScrollY) >= 10f || Math.abs(pendingScrollX) >= 10f) {
                            int vDelta = Math.abs(pendingScrollY) >= 10f ? (int) pendingScrollY : 0;
                            int hDelta = Math.abs(pendingScrollX) >= 12f ? -(int) pendingScrollX : 0;
                            if (vDelta != 0 || hDelta != 0) {
                                listener.onAction("scroll", vDelta, hDelta);
                                pendingScrollY -= vDelta;
                                pendingScrollX += hDelta;
                                pendingZoom = 0f;
                                showHud(Math.abs(vDelta) >= Math.abs(hDelta) ? "2F VERTICAL SCROLL" : "2F HORIZONTAL SCROLL");
                                lastScrollSendMs = now;
                            }
                        }
                    }
                } else if (count >= 3 && !threeFingerFired) {
                    float cx3 = (ev.getX(0) + ev.getX(1) + ev.getX(2)) / 3f;
                    float cy3 = (ev.getY(0) + ev.getY(1) + ev.getY(2)) / 3f;
                    float dx3 = cx3 - down3X;
                    float dy3 = cy3 - down3Y;
                    float thresh = dp(36);
                    if (Math.abs(dx3) > thresh || Math.abs(dy3) > thresh) {
                        threeFingerFired = true;
                        gestureMoved = true;
                        if (listener != null) {
                            if (Math.abs(dy3) >= Math.abs(dx3)) {
                                if (dy3 < 0) {
                                    listener.onAction("task_view", 0, 0);
                                    showHud("3F UP -> TASK VIEW");
                                } else {
                                    listener.onAction("show_desktop", 0, 0);
                                    showHud("3F DOWN -> SHOW DESKTOP");
                                }
                            } else {
                                if (dx3 < 0) {
                                    listener.onAction("desktop_prev", 0, 0);
                                    showHud("3F LEFT -> PREV DESKTOP");
                                } else {
                                    listener.onAction("desktop_next", 0, 0);
                                    showHud("3F RIGHT -> NEXT DESKTOP");
                                }
                            }
                        }
                    }
                }
                invalidate();
                return true;

            case MotionEvent.ACTION_POINTER_UP:
                if (count == 2 && maxFingersInGesture == 2 && !gestureMoved && (now - gestureDownMs) < 260) {
                    if (listener != null) {
                        listener.onAction("right_click", 0, 0);
                        showHud("2F TAP -> RIGHT CLICK");
                    }
                    gestureMoved = true;
                }
                invalidate();
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                activePointerId = MotionEvent.INVALID_POINTER_ID;
                getParent().requestDisallowInterceptTouchEvent(false);
                if (maxFingersInGesture == 1) {
                    int fx = (int) pendingDx;
                    int fy = (int) pendingDy;
                    if (fx != 0 || fy != 0) {
                        if (listener != null) listener.onMove(fx, fy);
                    }
                    pendingDx = pendingDy = 0f;
                }
                if (oneFingerDragging) {
                    if (listener != null) listener.onAction("left_up", 0, 0);
                    oneFingerDragging = false;
                } else if (action == MotionEvent.ACTION_UP && !gestureMoved && (now - gestureDownMs) < 260) {
                    if (maxFingersInGesture == 1 && listener != null) {
                        listener.onAction("left_click", 0, 0);
                        lastTapUpMs = now;
                        showHud("LEFT CLICK");
                    } else if (maxFingersInGesture >= 3 && listener != null) {
                        listener.onAction("middle_click", 0, 0);
                        showHud("3F TAP -> MIDDLE CLICK");
                    }
                } else if (maxFingersInGesture == 2 && gestureMoved && (Math.abs(flingScrollY) > 6f || Math.abs(flingScrollX) > 6f)) {
                    post(inertiaTick);
                }
                activePointers = 0;
                invalidate();
                return true;
        }
        return super.onTouchEvent(ev);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        float r = dp(18);
        cardRect.set(2f, 2f, w - 2f, h - 2f);

        // Crimson-Obsidian cyber glass backdrop
        bgPaint.setShader(cachedBgShader);
        canvas.drawRoundRect(cardRect, r, r, bgPaint);

        // Precision cyber grid
        float step = dp(26);
        for (float x = step; x < w - step * 0.4f; x += step) {
            canvas.drawLine(x, dp(14), x, h - dp(14), gridPaint);
        }
        for (float y = step; y < h - step * 0.4f; y += step) {
            canvas.drawLine(dp(14), y, w - dp(14), y, gridPaint);
        }

        // Crimson-to-Gold glowing border
        borderPaint.setShader(dragLock ? cachedBorderDrag : cachedBorderIdle);
        canvas.drawRoundRect(cardRect, r, r, borderPaint);

        // HUD corner L-brackets
        float b = dp(14);
        float m = dp(10);
        canvas.drawLine(m, m + b, m, m, bracketPaint);
        canvas.drawLine(m, m, m + b, m, bracketPaint);
        canvas.drawLine(w - m - b, m, w - m, m, bracketPaint);
        canvas.drawLine(w - m, m, w - m, m + b, bracketPaint);
        canvas.drawLine(m, h - m - b, m, h - m, bracketPaint);
        canvas.drawLine(m, h - m, m + b, h - m, bracketPaint);
        canvas.drawLine(w - m - b, h - m, w - m, h - m, bracketPaint);
        canvas.drawLine(w - m, h - m - b, w - m, h - m, bracketPaint);

        // Live finger-tracking fiery plasma ripples (zero-alloc radial aura)
        for (int i = 0; i < activePointers; i++) {
            float fx = ptrX[i];
            float fy = ptrY[i];
            glowPaint.setShader(null);
            glowPaint.setColor(i == 0 ? Color.argb(55, 216, 223, 84) : Color.argb(55, 255, 255, 255));
            canvas.drawCircle(fx, fy, dp(28), glowPaint);

            ringPaint.setColor(i == 0 ? Color.parseColor("#D8DF54") : Color.parseColor("#FFFFFF"));
            canvas.drawCircle(fx, fy, dp(15), ringPaint);
        }

        // Top HUD capsule status
        boolean activeHud = System.currentTimeMillis() < hudExpireMs || activePointers > 0 || dragLock;
        hudPaint.setColor(Color.parseColor(activeHud ? "#D8DF54" : "#9E9CA5"));
        canvas.drawText(hudLabel, dp(22), dp(26), hudPaint);

        if (activePointers == 0) {
            float cy = h * 0.5f;
            hintPaint.setTextSize(dp(12));
            canvas.drawText("1-Finger: Move / Tap Click / Double-Tap Drag", w * 0.5f, cy - dp(12), hintPaint);
            canvas.drawText("2-Finger: Slide Scroll (V/H)  •  Pinch Zoom  •  Tap Right Click", w * 0.5f, cy + dp(8), hintPaint);
            canvas.drawText("3-Finger Swipe: ↑ Task View  •  ↓ Desktop  •  ←/→ Switch", w * 0.5f, cy + dp(28), hintPaint);
        }
    }
}
