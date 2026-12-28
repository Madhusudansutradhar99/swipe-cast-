package com.swipecast.pro;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.WindowManager;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Zero-lag, auto-reconnecting, auto-rotating (Portrait & Landscape) MediaProjection service.
 * Uses a 1-slot AtomicReference latest-frame buffer so frames never pile up on Wi-Fi.
 */
public class ScreenCastService extends Service {
    public static volatile boolean isRunning = false;
    public static volatile String lastError = "";
    public static volatile int currentFps = 0;
    public static final String ACTION_STATE = "com.swipecast.pro.CAST_STATE";
    public static final String EXTRA_CODE = "result_code";
    public static final String EXTRA_DATA = "result_data";
    public static final String EXTRA_HOST = "ws_host";
    public static final String EXTRA_PORT = "ws_port";
    public static final String EXTRA_HD = "hd_mode";

    private MediaProjection mediaProjection;
    private MediaProjection.Callback projectionCallback;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private HandlerThread workerThread;
    private Handler workerHandler;
    private DisplayManager displayManager;
    private DisplayManager.DisplayListener displayListener;

    private final AtomicReference<byte[]> latestFrame = new AtomicReference<>(null);
    private final Object captureLock = new Object();
    private final Object frameSignal = new Object();
    private final ByteArrayOutputStream jpegOut = new ByteArrayOutputStream(96 * 1024);
    private Bitmap reusablePadBmp;
    private Bitmap reusableCropBmp;
    private volatile boolean serviceAlive = false;
    private Thread senderThread;
    private SimpleWsClient wsClient;

    private String targetHost;
    private int targetPort;
    private int capW = 720;
    private int capH = 1280;
    private int densityDpi = 320;
    private boolean hdMode = true;
    private long lastFrameMs = 0L;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startForegroundSafe();

        int code = intent.getIntExtra(EXTRA_CODE, -1);
        Intent data = intent.getParcelableExtra(EXTRA_DATA);
        targetHost = intent.getStringExtra(EXTRA_HOST);
        targetPort = intent.getIntExtra(EXTRA_PORT, 8899);
        hdMode = intent.getBooleanExtra(EXTRA_HD, true);
        if (data == null || targetHost == null || targetHost.isEmpty()) {
            notifyFailure("PC not connected");
            stopSelf();
            return START_NOT_STICKY;
        }

        lastError = "";
        serviceAlive = true;
        isRunning = true;
        sendBroadcast(new Intent(ACTION_STATE).setPackage(getPackageName()));

        try {
            MediaProjectionManager mgr = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            mediaProjection = mgr.getMediaProjection(code, data);
            if (mediaProjection == null) {
                notifyFailure("Screen capture permission denied");
                stopSelf();
                return START_NOT_STICKY;
            }

            workerThread = new HandlerThread("SwipeCastScreen", Process.THREAD_PRIORITY_URGENT_DISPLAY);
            workerThread.start();
            workerHandler = new Handler(workerThread.getLooper());

            projectionCallback = new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    stopSelf();
                }
            };
            mediaProjection.registerCallback(projectionCallback, workerHandler);

            startSenderThread();
            startCapture();
            registerRotationListener();
        } catch (Throwable t) {
            notifyFailure("Cast failed: " + t.getMessage());
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void startSenderThread() {
        senderThread = new Thread(() -> {
            long fpsWindowStart = System.currentTimeMillis();
            int sentCount = 0;

            while (serviceAlive) {
                if (wsClient == null || !wsClient.isOpen()) {
                    try {
                        wsClient = new SimpleWsClient(targetHost, targetPort, "/ws", new SimpleWsClient.Listener() {
                            @Override public void onOpen() {}
                            @Override public void onTextMessage(String text) {}
                            @Override public void onBinaryMessage(byte[] data) {}
                            @Override public void onClosed() {}
                            @Override public void onError(String err) {}
                        });
                        wsClient.connectAsync();
                        // Give handshake a moment to complete
                        for (int i = 0; i < 25 && serviceAlive && !wsClient.isOpen(); i++) {
                            Thread.sleep(50);
                        }
                    } catch (Throwable ignored) {}
                    if (wsClient == null || !wsClient.isOpen()) {
                        try { Thread.sleep(600); } catch (InterruptedException ignored) {}
                        continue;
                    }
                }

                byte[] frame = latestFrame.getAndSet(null);
                if (frame != null) {
                    boolean ok = wsClient.sendBinarySync(frame);
                    if (ok) {
                        sentCount++;
                    } else {
                        wsClient = null;
                    }
                } else {
                    synchronized (frameSignal) {
                        try { frameSignal.wait(80); } catch (InterruptedException ignored) {}
                    }
                }

                long now = System.currentTimeMillis();
                if (now - fpsWindowStart >= 1000) {
                    currentFps = sentCount;
                    sentCount = 0;
                    fpsWindowStart = now;
                }
            }
        }, "SwipeCastSender");
        senderThread.start();
    }

    private void computeCaptureDimensions() {
        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        densityDpi = dm.densityDpi;
        int sw = Math.max(1, dm.widthPixels);
        int sh = Math.max(1, dm.heightPixels);

        // HD mode uses 1080px longest side (Crisp 76); Smooth mode uses 720px (Ultra-fast 68)
        int maxSide = hdMode ? 1080 : 720;
        if (sw >= sh) {
            capW = maxSide;
            capH = Math.max(480, Math.round(sh * (maxSide / (float) sw)));
        } else {
            capH = maxSide;
            capW = Math.max(480, Math.round(sw * (maxSide / (float) sh)));
        }
        if (capW % 2 != 0) capW++;
        if (capH % 2 != 0) capH++;
    }

    private ImageReader buildImageReader(int w, int h) {
        ImageReader reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        final long minIntervalMs = hdMode ? 22L : 14L;
        reader.setOnImageAvailableListener(r -> {
            long now = System.currentTimeMillis();
            if (now - lastFrameMs < minIntervalMs) {
                Image skip = null;
                try { skip = r.acquireLatestImage(); } catch (Throwable ignored) {}
                if (skip != null) skip.close();
                return;
            }
            Image img = null;
            try {
                img = r.acquireLatestImage();
                if (img == null) return;
                lastFrameMs = now;

                int imgW = img.getWidth();
                int imgH = img.getHeight();
                Image.Plane[] planes = img.getPlanes();
                ByteBuffer buf = planes[0].getBuffer();
                int pixelStride = planes[0].getPixelStride();
                int rowStride = planes[0].getRowStride();
                int rowPadding = Math.max(0, rowStride - pixelStride * imgW);
                int padW = imgW + rowPadding / Math.max(1, pixelStride);

                if (reusablePadBmp == null || reusablePadBmp.getWidth() != padW || reusablePadBmp.getHeight() != imgH) {
                    if (reusablePadBmp != null) reusablePadBmp.recycle();
                    reusablePadBmp = Bitmap.createBitmap(padW, imgH, Bitmap.Config.ARGB_8888);
                }
                reusablePadBmp.copyPixelsFromBuffer(buf);

                Bitmap encodeTarget;
                if (padW != imgW) {
                    if (reusableCropBmp == null || reusableCropBmp.getWidth() != imgW || reusableCropBmp.getHeight() != imgH) {
                        if (reusableCropBmp != null) reusableCropBmp.recycle();
                        reusableCropBmp = Bitmap.createBitmap(imgW, imgH, Bitmap.Config.ARGB_8888);
                    }
                    new android.graphics.Canvas(reusableCropBmp).drawBitmap(reusablePadBmp, 0f, 0f, null);
                    encodeTarget = reusableCropBmp;
                } else {
                    encodeTarget = reusablePadBmp;
                }

                jpegOut.reset();
                encodeTarget.compress(Bitmap.CompressFormat.JPEG, hdMode ? 76 : 68, jpegOut);
                latestFrame.set(jpegOut.toByteArray());
                synchronized (frameSignal) {
                    frameSignal.notify();
                }
            } catch (Throwable ignored) {
            } finally {
                if (img != null) img.close();
            }
        }, workerHandler);
        return reader;
    }

    private void startCapture() {
        synchronized (captureLock) {
            computeCaptureDimensions();
            imageReader = buildImageReader(capW, capH);
            virtualDisplay = mediaProjection.createVirtualDisplay(
                    "SwipeCastScreen",
                    capW,
                    capH,
                    densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    imageReader.getSurface(),
                    null,
                    workerHandler
            );
        }
    }

    private void registerRotationListener() {
        displayManager = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
        if (displayManager == null) return;
        displayListener = new DisplayManager.DisplayListener() {
            @Override public void onDisplayAdded(int displayId) {}
            @Override public void onDisplayRemoved(int displayId) {}
            @Override
            public void onDisplayChanged(int displayId) {
                if (displayId != Display.DEFAULT_DISPLAY || !serviceAlive) return;
                synchronized (captureLock) {
                    int prevW = capW, prevH = capH;
                    computeCaptureDimensions();
                    if ((capW != prevW || capH != prevH) && virtualDisplay != null) {
                        ImageReader oldReader = imageReader;
                        ImageReader newReader = buildImageReader(capW, capH);
                        imageReader = newReader;
                        virtualDisplay.resize(capW, capH, densityDpi);
                        virtualDisplay.setSurface(newReader.getSurface());
                        if (oldReader != null) {
                            workerHandler.postDelayed(() -> {
                                try { oldReader.close(); } catch (Throwable ignored) {}
                            }, 200);
                        }
                    }
                }
            }
        };
        displayManager.registerDisplayListener(displayListener, workerHandler);
    }

    private void startForegroundSafe() {
        String chId = "swipecast_mirror";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    chId, "SwipeCast Live Mirror", NotificationManager.IMPORTANCE_LOW
            );
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, chId)
                : new Notification.Builder(this);
        b.setContentTitle("SwipeCast Pro")
                .setContentText("Live casting screen to PC...")
                .setSmallIcon(R.drawable.ic_launcher);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(101, b.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(101, b.build());
        }
    }

    private void notifyFailure(String msg) {
        lastError = msg;
        new Handler(Looper.getMainLooper()).post(() ->
                Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_LONG).show()
        );
    }

    @Override
    public void onDestroy() {
        serviceAlive = false;
        isRunning = false;
        currentFps = 0;
        sendBroadcast(new Intent(ACTION_STATE).setPackage(getPackageName()));
        try {
            if (displayManager != null && displayListener != null) {
                displayManager.unregisterDisplayListener(displayListener);
            }
        } catch (Throwable ignored) {}
        try { if (virtualDisplay != null) virtualDisplay.release(); } catch (Throwable ignored) {}
        try { if (imageReader != null) imageReader.close(); } catch (Throwable ignored) {}
        try {
            if (mediaProjection != null && projectionCallback != null) {
                mediaProjection.unregisterCallback(projectionCallback);
            }
        } catch (Throwable ignored) {}
        try { if (mediaProjection != null) mediaProjection.stop(); } catch (Throwable ignored) {}
        try { if (wsClient != null) wsClient.close(); } catch (Throwable ignored) {}
        try { if (senderThread != null) senderThread.interrupt(); } catch (Throwable ignored) {}
        try { if (workerThread != null) workerThread.quitSafely(); } catch (Throwable ignored) {}
        try { if (reusablePadBmp != null) reusablePadBmp.recycle(); } catch (Throwable ignored) {}
        try { if (reusableCropBmp != null) reusableCropBmp.recycle(); } catch (Throwable ignored) {}
        reusablePadBmp = null;
        reusableCropBmp = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
