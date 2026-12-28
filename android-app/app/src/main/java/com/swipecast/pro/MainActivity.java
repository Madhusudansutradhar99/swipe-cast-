package com.swipecast.pro;

import android.Manifest;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.webkit.MimeTypeMap;
import android.media.MediaMetadataRetriever;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Base64;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Flagship SwipeCast Pro Android App:
 * - Clean modern dark-glass UI with Ripple feedback, rounded media cards, and smooth animations
 * - 4 Tabs: Swipe | Screen | Remote | Text
 * - Android 14+ Entire-Screen MediaProjection + HD 1440p quality
 * - PC Remote Control: Lock, Sleep, Restart, Shutdown, Volume, Play/Pause, Fullscreen
 */
public class MainActivity extends Activity {
    private static final int REQ_PICK_FILES = 1001;
    private static final int REQ_SCREEN_CAST = 1002;
    private static final int REQ_NOTIF_PERM = 1003;
    private static final int REQ_INSTALL_UNKNOWN = 1004;

    private final List<Uri> deck = new ArrayList<>();
    private int currentIdx = 0;
    private int activeTab = 0;
    private boolean hdMode = true;
    private boolean fsDirectTouch = true;
    private boolean fsDragActive = false;
    private long lastReliableMoveMs = 0L;

    private PortalSwipeView portalView;
    private PortalSwipeView.StarshipLaunchOverlay starshipOverlay;
    private LiveBroadcastOrbView broadcastOrb;
    private FrameLayout cardContainer;
    private ImageView previewImage;
    private TextView previewLabel;
    private TextView emptyHint;
    private TextView statusPill;
    private volatile boolean pcTransferActive = false;
    private TextView liveCastBanner;
    private EditText textBeamInput;
    private EditText remoteKeyInput;
    private ProgressBar uploadProgressBar;
    private TextView uploadTelemetryTxt;
    private LinearLayout transferOverlayCard;
    private CyberTouchpadView cyberTouchpad;
    private Button btnDragLock;
    private Button btnScreenCast;
    private Button btnQualityHd, btnQualityFast;
    private Button btnWatchPcCast, btnWatchPcPad, btnPadPcFs;
    private LinearLayout pcMonitorBox;
    private LiveScreenView pcMonitorCastImg, pcMonitorPadImg, pcMonitorFsImg;
    private TextView pcFpsTxt, pcFsStatusTxt;
    private volatile boolean pcMonitorOn = false;
    private final AtomicReference<byte[]> latestPcFrame = new AtomicReference<>(null);
    private final AtomicBoolean pcDecodeScheduled = new AtomicBoolean(false);
    private final java.util.Map<Long, Bitmap[]> pcFrameRings = new java.util.HashMap<>();
    private final java.util.Map<Long, Integer> pcFrameRingIdxMap = new java.util.HashMap<>();
    private long pcFpsWindowStart = 0L;
    private int pcFpsFrames = 0;
    private int pcLastFps = 0;

    private FrameLayout tabSwipePanel;
    private LinearLayout tabMirrorPanel;
    private LinearLayout tabRemotePanel;
    private LinearLayout tabTextPanel;
    private AnimatedTabBar bottomTabBar;
    private TextView heroMetricDeck, heroMetricSize, heroMetricLink;
    private TextView textCharCountTxt, recentClipChip1, recentClipChip2;

    private SimpleWsClient wsClient;
    private ZeroInstallHost zeroInstallHost;
    private TextView zeroInstallBanner;
    private TextView updateBanner;
    private volatile File pendingUpdateApk;
    private volatile int promptedUpdateCode = -1;
    private String latestUpdateUrl = "";
    private String latestUpdateName = "";
    private final ExecutorService ioPool = Executors.newCachedThreadPool();
    private final ExecutorService pcDownloadPool = Executors.newSingleThreadExecutor();
    private final ExecutorService udpPool = Executors.newSingleThreadExecutor();
    private final ExecutorService frameDecodePool = Executors.newSingleThreadExecutor();
    private DatagramSocket udpMouseSock;
    private volatile InetAddress udpMouseAddr;
    private final byte[] udpMousePkt = new byte[5];
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean scanningSubnet = new AtomicBoolean(false);
    private volatile boolean alive = true;

    private WifiManager.MulticastLock multicastLock;
    private String connectedHost = "";
    private int connectedPort = 8899;
    private String pcName = "PC";
    private String pcMac = "";
    private String clientId = "";
    private volatile long lastConnectAttemptMs = 0L;
    private volatile String connectingTarget = "";
    private final Set<String> seenPcTokens = Collections.synchronizedSet(new LinkedHashSet<>());
    private volatile long lastPingMs = -1L;
    private long lastSubnetScanMs = 0L;
    private String lastBannerTxt = "";
    private String lastStatusTxt = "";
    private boolean suppressLiveKeyWatch = false;

    private float downX, downY, dragX, dragY;
    private boolean isDragging = false;

    private final BroadcastReceiver castReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            updateScreenCastUi();
        }
    };

    private final Runnable statusTicker = new Runnable() {
        @Override
        public void run() {
            if (!alive) return;
            if (wsClient != null && wsClient.isOpen()) {
                try {
                    JSONObject pingObj = new JSONObject();
                    pingObj.put("kind", "ping");
                    pingObj.put("t", System.currentTimeMillis());
                    wsClient.sendText(pingObj.toString());
                } catch (Throwable ignored) {}
            } else if (zeroInstallHost != null && zeroInstallHost.hasClient()) {
                try {
                    JSONObject pingObj = new JSONObject();
                    pingObj.put("kind", "ping");
                    pingObj.put("t", System.currentTimeMillis());
                    zeroInstallHost.sendCommand(pingObj);
                } catch (Throwable ignored) {}
            } else {
                long now = System.currentTimeMillis();
                if (!connectedHost.isEmpty()) connectWebSocket(connectedHost, connectedPort);
                if (now - lastSubnetScanMs >= 3500L) {
                    lastSubnetScanMs = now;
                    scanSubnetAsync();
                }
            }
            updateZeroInstallBanner();
            if (ScreenCastService.isRunning && liveCastBanner != null) {
                String q = hdMode ? "HD" : "60Hz";
                liveCastBanner.setText("● LIVE STREAM (" + q + ")  •  " + ScreenCastService.currentFps + " FPS");
            }
            mainHandler.postDelayed(this, 1800);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        SharedPreferences prefs = getSharedPreferences("swipecast", MODE_PRIVATE);
        connectedHost = prefs.getString("host", "");
        connectedPort = prefs.getInt("port", 8899);
        pcMac = prefs.getString("mac", "");
        hdMode = prefs.getBoolean("hd_mode", true);
        clientId = prefs.getString("cid", "");
        if (clientId.isEmpty()) {
            clientId = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            prefs.edit().putString("cid", clientId).apply();
        }
        if (connectedHost.isEmpty()) {
            loadEmbeddedPcHint();
        }

        buildUi();
        startZeroInstallHost();
        handleIncomingIntent(getIntent());
        startUdpDiscovery();
        scanSubnetAsync();
        if (!connectedHost.isEmpty()) {
            connectWebSocket(connectedHost, connectedPort);
        }
        mainHandler.postDelayed(statusTicker, 1500);

        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(castReceiver, new IntentFilter(ScreenCastService.ACTION_STATE), Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(castReceiver, new IntentFilter(ScreenCastService.ACTION_STATE));
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateScreenCastUi();
        if (wsClient == null || !wsClient.isOpen()) {
            if (!connectedHost.isEmpty()) connectWebSocket(connectedHost, connectedPort);
            scanSubnetAsync();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIncomingIntent(intent);
    }

    private void loadEmbeddedPcHint() {
        try (InputStream is = getAssets().open("pc_hint.json")) {
            byte[] data = new byte[is.available()];
            int n = is.read(data);
            if (n > 0) {
                JSONObject o = new JSONObject(new String(data, 0, n));
                connectedHost = o.optString("ip", "");
                connectedPort = o.optInt("port", 8899);
                if (pcMac.isEmpty()) pcMac = o.optString("mac", "");
            }
        } catch (Throwable ignored) {}
    }

    private void buildUi() {
        FrameLayout outer = new FrameLayout(this);
        outer.addView(new SpaceBackdropView(this), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(14), dp(16), dp(14));

        // ==================== MOBILE BENTO STUDIO HEADER ====================
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        View cloverMark = new View(this) {
            private final Paint cp = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas c) {
                cp.setColor(Color.WHITE);
                float cx = getWidth() * 0.5f, cy = getHeight() * 0.5f, d = getWidth() * 0.22f, r = getWidth() * 0.145f;
                c.drawCircle(cx, cy - d, r, cp);
                c.drawCircle(cx, cy + d, r, cp);
                c.drawCircle(cx - d, cy, r, cp);
                c.drawCircle(cx + d, cy, r, cp);
            }
        };
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(34), dp(34));
        iconLp.rightMargin = dp(10);
        cloverMark.setBackground(surfaceCard("#99121215", "#991A191E", "#38FFFFFF", 11));
        topBar.addView(cloverMark, iconLp);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText("SwipeCast Studio");
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setTextColor(Color.parseColor("#F5F5F7"));
        title.setTextSize(17.5f);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        TextView hudSub = new TextView(this);
        hudSub.setText("GLASSMORPHIC WI-FI HUB");
        hudSub.setSingleLine(true);
        hudSub.setEllipsize(TextUtils.TruncateAt.END);
        hudSub.setTextColor(Color.parseColor("#9B99A3"));
        hudSub.setTextSize(9f);
        hudSub.setLetterSpacing(0.08f);
        titleCol.addView(title);
        titleCol.addView(hudSub);
        topBar.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        statusPill = new TextView(this);
        statusPill.setText("Scanning...");
        statusPill.setSingleLine(true);
        statusPill.setEllipsize(TextUtils.TruncateAt.END);
        statusPill.setGravity(Gravity.CENTER);
        statusPill.setTextSize(10.5f);
        statusPill.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        statusPill.setTextColor(Color.parseColor("#D8DF54"));
        statusPill.setPadding(dp(10), dp(6), dp(10), dp(6));
        statusPill.setBackground(surfaceCard("#7826242C", "#7818171C", "#42FFFFFF", 20));
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(dp(108), dp(29));
        spLp.leftMargin = dp(6);
        topBar.addView(statusPill, spLp);

        Button btnSettings = makeButton("⚙", "#322F38", "#1E1D22", "#55FFFFFF", 17);
        btnSettings.setTextSize(14f);
        btnSettings.setPadding(0, 0, 0, 0);
        LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(dp(34), dp(34));
        gLp.leftMargin = dp(6);
        btnSettings.setOnClickListener(v -> showSettingsDialog());
        topBar.addView(btnSettings, gLp);
        root.addView(topBar);

        LinearLayout zeroRow = new LinearLayout(this);
        zeroRow.setOrientation(LinearLayout.HORIZONTAL);
        zeroRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams zrLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        zrLp.topMargin = dp(9);

        zeroInstallBanner = new TextView(this);
        zeroInstallBanner.setSingleLine(true);
        zeroInstallBanner.setEllipsize(TextUtils.TruncateAt.END);
        zeroInstallBanner.setTextColor(Color.parseColor("#E4E4E7"));
        zeroInstallBanner.setTextSize(11f);
        zeroInstallBanner.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        zeroInstallBanner.setPadding(dp(12), dp(7), dp(12), dp(7));
        zeroInstallBanner.setBackground(surfaceCard("#6628262E", "#661A191F", "#38FFFFFF", 16));
        zeroInstallBanner.setOnClickListener(v -> showZeroInstallDialog());
        zeroRow.addView(zeroInstallBanner, weightLp(1f, 0, 6));

        Button btnZero = makeButton("0-Install", "#4A3A34", "#2B2427", "#66FFFFFF", 16);
        btnZero.setSingleLine(true);
        btnZero.setTextSize(10.5f);
        btnZero.setPadding(dp(10), dp(6), dp(10), dp(6));
        btnZero.setOnClickListener(v -> showZeroInstallDialog());
        zeroRow.addView(btnZero);

        Button btnPcLink = makeButton("💻 PC Link", "#FFFFFF", "#FFFFFF", "#FFFFFF", 16);
        btnPcLink.setTextColor(Color.parseColor("#111216"));
        btnPcLink.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        btnPcLink.setSingleLine(true);
        btnPcLink.setTextSize(10.5f);
        btnPcLink.setPadding(dp(11), dp(6), dp(11), dp(6));
        btnPcLink.setBackground(makeWhitePillBg());
        btnPcLink.setOnClickListener(v -> showPcInstallDialog());
        LinearLayout.LayoutParams pcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pcLp.leftMargin = dp(6);
        zeroRow.addView(btnPcLink, pcLp);

        root.addView(zeroRow, zrLp);
        updateZeroInstallBanner();

        updateBanner = new TextView(this);
        updateBanner.setSingleLine(true);
        updateBanner.setEllipsize(TextUtils.TruncateAt.END);
        updateBanner.setTextColor(Color.parseColor("#FEF3C7"));
        updateBanner.setTextSize(11.5f);
        updateBanner.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        updateBanner.setGravity(Gravity.CENTER);
        updateBanner.setPadding(dp(12), dp(7), dp(12), dp(7));
        updateBanner.setBackground(surfaceCard("#2D1C0B", "#1C1107", "#F59E0B", 12));
        updateBanner.setVisibility(View.GONE);
        updateBanner.setOnClickListener(v -> {
            if (!latestUpdateUrl.isEmpty()) downloadAndInstallUpdate(latestUpdateUrl, latestUpdateName);
        });
        LinearLayout.LayoutParams ubLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ubLp.topMargin = dp(6);
        root.addView(updateBanner, ubLp);

        // ==================== CONTENT STACK ====================
        FrameLayout contentStack = new FrameLayout(this);
        LinearLayout.LayoutParams stackLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        stackLp.topMargin = dp(12);
        stackLp.bottomMargin = dp(12);

        buildSwipeTab(contentStack);
        buildScreenTab(contentStack);
        buildRemoteTab(contentStack);
        buildTextTab(contentStack);

        // Zero-shift floating transfer progress card (overlaid cleanly across all tabs)
        transferOverlayCard = new LinearLayout(this);
        transferOverlayCard.setOrientation(LinearLayout.VERTICAL);
        transferOverlayCard.setBackground(surfaceCard("#EE0E1728", "#EE09101D", "#10B981", 14));
        transferOverlayCard.setPadding(dp(12), dp(8), dp(12), dp(8));
        transferOverlayCard.setVisibility(View.GONE);

        uploadTelemetryTxt = new TextView(this);
        uploadTelemetryTxt.setSingleLine(true);
        uploadTelemetryTxt.setEllipsize(TextUtils.TruncateAt.END);
        uploadTelemetryTxt.setIncludeFontPadding(false);
        uploadTelemetryTxt.setTextColor(Color.parseColor("#6EE7B7"));
        uploadTelemetryTxt.setTextSize(11.5f);
        uploadTelemetryTxt.setTypeface(Typeface.MONOSPACE);
        transferOverlayCard.addView(uploadTelemetryTxt, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        uploadProgressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        uploadProgressBar.setIndeterminate(false);
        uploadProgressBar.setMax(100);
        GradientDrawable track = new GradientDrawable();
        track.setColor(Color.parseColor("#1E293B"));
        track.setCornerRadius(dp(4));
        GradientDrawable fill = new GradientDrawable();
        fill.setColor(Color.parseColor("#10B981"));
        fill.setCornerRadius(dp(4));
        android.graphics.drawable.ClipDrawable clip = new android.graphics.drawable.ClipDrawable(
                fill, Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL);
        android.graphics.drawable.LayerDrawable layers = new android.graphics.drawable.LayerDrawable(
                new android.graphics.drawable.Drawable[]{track, clip});
        layers.setId(0, android.R.id.background);
        layers.setId(1, android.R.id.progress);
        uploadProgressBar.setProgressDrawable(layers);

        LinearLayout.LayoutParams upLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(7));
        upLp.topMargin = dp(6);
        transferOverlayCard.addView(uploadProgressBar, upLp);

        FrameLayout.LayoutParams ovCardLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP);
        ovCardLp.leftMargin = dp(6);
        ovCardLp.rightMargin = dp(6);
        ovCardLp.topMargin = dp(4);
        contentStack.addView(transferOverlayCard, ovCardLp);

        root.addView(contentStack, stackLp);

        // ==================== GLIDING 4-TAB BAR ====================
        bottomTabBar = new AnimatedTabBar(this);
        bottomTabBar.setOnTabSelectedListener(this::switchTab);
        root.addView(bottomTabBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));

        outer.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(outer);
    }

    private void buildSwipeTab(FrameLayout stack) {
        tabSwipePanel = new FrameLayout(this);
        LinearLayout swipeContent = new LinearLayout(this);
        swipeContent.setOrientation(LinearLayout.VERTICAL);

        portalView = new PortalSwipeView(this);
        swipeContent.addView(portalView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(88)));

        // Mobile Hero Frosted Bento Card (warm lavender -> terracotta smoky glass + bottom metric dock)
        LinearLayout heroBento = new LinearLayout(this);
        heroBento.setOrientation(LinearLayout.VERTICAL);
        heroBento.setBackground(surfaceCard("#94505264", "#946A4636", "#58FFFFFF", 22));
        heroBento.setPadding(dp(12), dp(12), dp(12), dp(12));
        LinearLayout.LayoutParams stageLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        stageLp.topMargin = dp(10);
        stageLp.bottomMargin = dp(10);

        FrameLayout stage = new FrameLayout(this);

        LinearLayout emptyBox = new LinearLayout(this);
        emptyBox.setOrientation(LinearLayout.VERTICAL);
        emptyBox.setGravity(Gravity.CENTER);
        emptyBox.setPadding(dp(18), dp(14), dp(18), dp(14));
        emptyBox.setOnClickListener(v -> pickFiles());

        TextView heroTitle = new TextView(this);
        heroTitle.setText("Optimize\nYour Cast");
        heroTitle.setTextColor(Color.parseColor("#FFFFFF"));
        heroTitle.setTextSize(26f);
        heroTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        heroTitle.setGravity(Gravity.CENTER);
        emptyBox.addView(heroTitle);

        emptyHint = new TextView(this);
        emptyHint.setText("Tap to pick photos, videos, or share here.\nSwipe UP into the Rocket Portal.");
        emptyHint.setTextColor(Color.parseColor("#D4D1DC"));
        emptyHint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        emptyHint.setTextSize(12.5f);
        emptyHint.setLineSpacing(dp(4), 1f);
        emptyHint.setGravity(Gravity.CENTER);
        emptyHint.setPadding(dp(8), dp(8), dp(8), dp(14));
        emptyBox.addView(emptyHint);

        Button emptyStartPill = makeWhitePillButton("Choose Files ->");
        emptyStartPill.setOnClickListener(v -> pickFiles());
        emptyBox.addView(emptyStartPill, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        stage.addView(emptyBox);

        cardContainer = new FrameLayout(this);
        cardContainer.setCameraDistance(9000f * getResources().getDisplayMetrics().density);
        cardContainer.setVisibility(View.GONE);
        LinearLayout cardInner = new LinearLayout(this);
        cardInner.setOrientation(LinearLayout.VERTICAL);
        cardInner.setGravity(Gravity.CENTER);
        cardInner.setPadding(dp(6), dp(6), dp(6), dp(6));

        previewImage = new ImageView(this);
        previewImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        clipRounded(previewImage, dp(16));
        cardInner.addView(previewImage, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        previewLabel = new TextView(this);
        previewLabel.setTextColor(Color.parseColor("#F5F5F7"));
        previewLabel.setTextSize(11f);
        previewLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        previewLabel.setGravity(Gravity.CENTER);
        previewLabel.setPadding(dp(12), dp(5), dp(12), dp(5));
        previewLabel.setBackground(surfaceCard("#99121215", "#991A191F", "#42FFFFFF", 16));
        LinearLayout.LayoutParams lblLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lblLp.topMargin = dp(8);
        cardInner.addView(previewLabel, lblLp);

        cardContainer.addView(cardInner, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        stage.addView(cardContainer);
        heroBento.addView(stage, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Floating Translucent Bottom Metric Bar inside Hero Card (exact reference dock style!)
        LinearLayout heroDock = new LinearLayout(this);
        heroDock.setOrientation(LinearLayout.HORIZONTAL);
        heroDock.setGravity(Gravity.CENTER_VERTICAL);
        heroDock.setBackground(surfaceCard("#42FFFFFF", "#24FFFFFF", "#58FFFFFF", 18));
        heroDock.setPadding(dp(12), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams hdLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hdLp.topMargin = dp(8);

        heroMetricDeck = new TextView(this);
        heroMetricSize = new TextView(this);
        heroMetricLink = new TextView(this);
        heroDock.addView(makeMetricCol(heroMetricDeck, "0", "● Deck", "#93C5FD"), weightLp(1f, 0, 4));
        heroDock.addView(makeMetricCol(heroMetricSize, "--", "● Size", "#F9A8D4"), weightLp(1f, 4, 4));
        heroDock.addView(makeMetricCol(heroMetricLink, "LAN", "● Link", "#D8DF54"), weightLp(1f, 4, 6));

        Button btnHeroArrow = new Button(this);
        btnHeroArrow.setText(">");
        btnHeroArrow.setTextColor(Color.WHITE);
        btnHeroArrow.setTextSize(14f);
        btnHeroArrow.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        btnHeroArrow.setPadding(0, 0, 0, 0);
        btnHeroArrow.setStateListAnimator(null);
        btnHeroArrow.setBackground(surfaceCard("#EE111216", "#EE111216", "#44FFFFFF", 20));
        btnHeroArrow.setOnClickListener(v -> flyAndSendCurrent());
        attachPressSpring(btnHeroArrow);
        heroDock.addView(btnHeroArrow, new LinearLayout.LayoutParams(dp(36), dp(36)));
        heroBento.addView(heroDock, hdLp);

        swipeContent.addView(heroBento, stageLp);
        setupSwipeTouch();

        LinearLayout navRow = new LinearLayout(this);
        navRow.setOrientation(LinearLayout.HORIZONTAL);
        Button btnPrev = makeButton("◀", "#2D2B33", "#1A191F", "#48FFFFFF", 18);
        Button btnBeam = makeButton("🚀 Rocket Cast", "#6D4635", "#43465C", "#78D8DF54", 18);
        Button btnNext = makeButton("▶", "#2D2B33", "#1A191F", "#48FFFFFF", 18);
        btnPrev.setOnClickListener(v -> {
            if (currentIdx > 0) { currentIdx--; animateCardSwitch(-1); }
        });
        btnNext.setOnClickListener(v -> {
            if (currentIdx < deck.size() - 1) { currentIdx++; animateCardSwitch(1); }
        });
        btnBeam.setOnClickListener(v -> flyAndSendCurrent());
        navRow.addView(btnPrev, new LinearLayout.LayoutParams(dp(50), ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams beamLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f);
        beamLp.leftMargin = dp(8);
        beamLp.rightMargin = dp(8);
        navRow.addView(btnBeam, beamLp);
        navRow.addView(btnNext, new LinearLayout.LayoutParams(dp(50), ViewGroup.LayoutParams.WRAP_CONTENT));
        swipeContent.addView(navRow);

        LinearLayout pickRow = new LinearLayout(this);
        pickRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams pickLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pickLp.topMargin = dp(8);
        Button btnPick = makeWhitePillButton("+ Choose Files");
        btnPick.setOnClickListener(v -> pickFiles());
        Button btnBeamAll = makeButton("Cast All", "#35333D", "#1E1D23", "#58FFFFFF", 18);
        btnBeamAll.setOnClickListener(v -> beamAllDeck());
        pickRow.addView(btnPick, weightLp(1.4f, 0, 6));
        pickRow.addView(btnBeamAll, weightLp(1f, 6, 0));
        swipeContent.addView(pickRow, pickLp);

        tabSwipePanel.addView(swipeContent, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        starshipOverlay = new PortalSwipeView.StarshipLaunchOverlay(this);
        tabSwipePanel.addView(starshipOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        stack.addView(tabSwipePanel);
    }

    private LinearLayout makeMetricCol(TextView valOut, String initVal, String subTxt, String dotColor) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        valOut.setText(initVal);
        valOut.setTextColor(Color.WHITE);
        valOut.setTextSize(15f);
        valOut.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        valOut.setSingleLine(true);
        TextView sub = new TextView(this);
        sub.setText(subTxt);
        sub.setTextColor(Color.parseColor(dotColor));
        sub.setTextSize(9.5f);
        sub.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        col.addView(valOut);
        col.addView(sub);
        return col;
    }

    private Button makeWhitePillButton(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Color.parseColor("#111216"));
        b.setTextSize(12.5f);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        b.setPadding(dp(18), dp(10), dp(18), dp(10));
        b.setStateListAnimator(null);
        b.setElevation(dp(4));
        b.setBackground(makeWhitePillBg());
        attachPressSpring(b);
        return b;
    }

    private Drawable makeWhitePillBg() {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.parseColor("#FFFFFF"));
        gd.setCornerRadius(dp(24));
        return new RippleDrawable(ColorStateList.valueOf(Color.argb(40, 0, 0, 0)), gd, null);
    }

    private void buildScreenTab(FrameLayout stack) {
        tabMirrorPanel = new LinearLayout(this);
        tabMirrorPanel.setOrientation(LinearLayout.VERTICAL);
        tabMirrorPanel.setGravity(Gravity.CENTER_HORIZONTAL);
        tabMirrorPanel.setVisibility(View.GONE);
        tabMirrorPanel.setBackground(surfaceCard("#942C2A32", "#941A191E", "#44FFFFFF", 22));
        tabMirrorPanel.setPadding(dp(18), dp(20), dp(18), dp(18));

        TextView mTitle = new TextView(this);
        mTitle.setText("Wireless Screen Mirror");
        mTitle.setTextColor(Color.parseColor("#FFFFFF"));
        mTitle.setTextSize(19f);
        mTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tabMirrorPanel.addView(mTitle);

        TextView mSub = new TextView(this);
        mSub.setText("Select 'Entire screen' to mirror YouTube, Photos, and Games live over Wi-Fi.");
        mSub.setTextColor(Color.parseColor("#B5B2BE"));
        mSub.setTextSize(12f);
        mSub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams msLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        msLp.topMargin = dp(6);
        tabMirrorPanel.addView(mSub, msLp);

        // Frosted quality selector capsule row
        LinearLayout qRow = new LinearLayout(this);
        qRow.setOrientation(LinearLayout.HORIZONTAL);
        qRow.setBackground(surfaceCard("#55121215", "#551A191E", "#30FFFFFF", 18));
        qRow.setPadding(dp(4), dp(4), dp(4), dp(4));
        LinearLayout.LayoutParams qLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qLp.topMargin = dp(12);
        btnQualityHd = makeButton("1440p Crisp", "#5B6180", "#3C3A44", "#58FFFFFF", 14);
        btnQualityFast = makeButton("960p Smooth", "#2E2C34", "#1D1C22", "#32FFFFFF", 14);
        btnQualityHd.setOnClickListener(v -> setQualityMode(true));
        btnQualityFast.setOnClickListener(v -> setQualityMode(false));
        LinearLayout.LayoutParams q1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        q1.rightMargin = dp(4);
        LinearLayout.LayoutParams q2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        q2.leftMargin = dp(4);
        qRow.addView(btnQualityHd, q1);
        qRow.addView(btnQualityFast, q2);
        tabMirrorPanel.addView(qRow, qLp);
        refreshQualityButtons();

        broadcastOrb = new LiveBroadcastOrbView(this);
        broadcastOrb.setOnClickListener(v -> toggleScreenCast());
        tabMirrorPanel.addView(broadcastOrb, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Live PC Desktop Monitor Container
        pcMonitorBox = new LinearLayout(this);
        pcMonitorBox.setOrientation(LinearLayout.VERTICAL);
        pcMonitorBox.setVisibility(View.GONE);
        pcMonitorBox.setBackground(surfaceCard("#CC161519", "#CC0D0C10", "#55D8DF54", 18));
        pcMonitorBox.setPadding(dp(8), dp(8), dp(8), dp(8));

        LinearLayout pcMonHdr = new LinearLayout(this);
        pcMonHdr.setOrientation(LinearLayout.HORIZONTAL);
        pcMonHdr.setGravity(Gravity.CENTER_VERTICAL);
        pcFpsTxt = new TextView(this);
        pcFpsTxt.setText("● PC MONITOR LIVE");
        pcFpsTxt.setTextColor(Color.parseColor("#D8DF54"));
        pcFpsTxt.setTextSize(11.5f);
        pcFpsTxt.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        Button btnPcFsView = makeButton("⛶ Fullscreen", "#3E3B46", "#25232A", "#48FFFFFF", 14);
        btnPcFsView.setPadding(dp(10), dp(4), dp(10), dp(4));
        btnPcFsView.setOnClickListener(v -> openFullscreenPcMonitor());
        pcMonHdr.addView(pcFpsTxt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        pcMonHdr.addView(btnPcFsView);
        pcMonitorBox.addView(pcMonHdr, rowMargins(0, 6));

        pcMonitorCastImg = new LiveScreenView(this);
        pcMonitorCastImg.setBackgroundColor(Color.parseColor("#0D0C10"));
        pcMonitorCastImg.setOnClickListener(v -> openFullscreenPcMonitor());
        pcMonitorBox.addView(pcMonitorCastImg, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout.LayoutParams pmbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        pmbLp.topMargin = dp(10);
        pmbLp.bottomMargin = dp(6);
        tabMirrorPanel.addView(pcMonitorBox, pmbLp);

        liveCastBanner = new TextView(this);
        liveCastBanner.setText("LIVE  •  0 FPS");
        liveCastBanner.setTextColor(Color.parseColor("#D8DF54"));
        liveCastBanner.setTextSize(12.5f);
        liveCastBanner.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        liveCastBanner.setGravity(Gravity.CENTER);
        liveCastBanner.setVisibility(View.GONE);
        tabMirrorPanel.addView(liveCastBanner);

        btnWatchPcCast = makeButton("🖥️ Watch PC Monitor: OFF", "#322F38", "#1E1D22", "#48FFFFFF", 16);
        btnWatchPcCast.setOnClickListener(v -> togglePcMonitor());
        tabMirrorPanel.addView(btnWatchPcCast, rowMargins(6, 0));

        LinearLayout castBtnRow = new LinearLayout(this);
        castBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams cbrLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cbrLp.topMargin = dp(8);

        btnScreenCast = makeWhitePillButton("Start Live Cast ->");
        btnScreenCast.setOnClickListener(v -> toggleScreenCast());
        Button btnPcFull = makeButton("PC Fullscreen", "#322F38", "#1E1D22", "#48FFFFFF", 18);
        btnPcFull.setOnClickListener(v -> sendPcControl("toggle_fullscreen", false));

        LinearLayout.LayoutParams cb1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f);
        cb1.rightMargin = dp(6);
        LinearLayout.LayoutParams cb2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cb2.leftMargin = dp(6);
        castBtnRow.addView(btnScreenCast, cb1);
        castBtnRow.addView(btnPcFull, cb2);
        tabMirrorPanel.addView(castBtnRow, cbrLp);

        stack.addView(tabMirrorPanel);
    }

    private void buildRemoteTab(FrameLayout stack) {
        tabRemotePanel = new LinearLayout(this);
        tabRemotePanel.setOrientation(LinearLayout.VERTICAL);
        tabRemotePanel.setVisibility(View.GONE);
        tabRemotePanel.setBackground(surfaceCard("#942C2A32", "#941A191E", "#44FFFFFF", 22));
        tabRemotePanel.setPadding(dp(12), dp(12), dp(12), dp(12));

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);

        LinearLayout remoteContent = new LinearLayout(this);
        remoteContent.setOrientation(LinearLayout.VERTICAL);

        LinearLayout padHdr = new LinearLayout(this);
        padHdr.setOrientation(LinearLayout.HORIZONTAL);
        padHdr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout hdrTxt = new LinearLayout(this);
        hdrTxt.setOrientation(LinearLayout.VERTICAL);
        TextView rTitle = new TextView(this);
        rTitle.setText("Studio Trackpad & Keys");
        rTitle.setTextColor(Color.parseColor("#FFFFFF"));
        rTitle.setTextSize(17.5f);
        rTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        TextView rSub = new TextView(this);
        rSub.setText("Precision multi-touch gestures, keys & Windows power");
        rSub.setTextColor(Color.parseColor("#9B99A3"));
        rSub.setTextSize(11f);
        hdrTxt.addView(rTitle);
        hdrTxt.addView(rSub);
        padHdr.addView(hdrTxt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button btnFullPad = makeWhitePillButton("⛶ Big Pad");
        btnFullPad.setPadding(dp(14), dp(7), dp(14), dp(7));
        btnFullPad.setOnClickListener(v -> openFullscreenTouchpad());
        padHdr.addView(btnFullPad);
        remoteContent.addView(padHdr, rowMargins(0, 8));

        LinearLayout pcPadRow = new LinearLayout(this);
        pcPadRow.setOrientation(LinearLayout.HORIZONTAL);
        btnWatchPcPad = makeButton("👁️ Live PC View: OFF", "#322F38", "#1E1D22", "#48FFFFFF", 14);
        btnWatchPcPad.setOnClickListener(v -> togglePcMonitor());
        btnPadPcFs = makeButton("⛶ Full PC", "#5B6180", "#3C3A44", "#58FFFFFF", 14);
        btnPadPcFs.setVisibility(View.GONE);
        btnPadPcFs.setOnClickListener(v -> openFullscreenPcMonitor());
        pcPadRow.addView(btnWatchPcPad, weightLp(1.5f, 0, 4));
        pcPadRow.addView(btnPadPcFs, weightLp(0.7f, 4, 0));
        remoteContent.addView(pcPadRow, rowMargins(0, 6));

        pcMonitorPadImg = new LiveScreenView(this);
        pcMonitorPadImg.setBackground(surfaceCard("#AA141318", "#AA0D0C10", "#48D8DF54", 14));
        pcMonitorPadImg.setPadding(dp(3), dp(3), dp(3), dp(3));
        pcMonitorPadImg.setVisibility(View.GONE);
        pcMonitorPadImg.setOnClickListener(v -> openFullscreenPcMonitor());
        LinearLayout.LayoutParams padMonLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(175));
        padMonLp.bottomMargin = dp(8);
        remoteContent.addView(pcMonitorPadImg, padMonLp);

        cyberTouchpad = new CyberTouchpadView(this);
        cyberTouchpad.setListener(new CyberTouchpadView.Listener() {
            @Override public void onMove(int dx, int dy) { sendMouseEvent("move", dx, dy, 0, 0); }
            @Override public void onAction(String action, int delta, int hdelta) { sendMouseEvent(action, 0, 0, delta, hdelta); }
        });
        LinearLayout.LayoutParams padLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(290));
        padLp.bottomMargin = dp(8);
        remoteContent.addView(cyberTouchpad, padLp);

        LinearLayout mouseBtnRow = new LinearLayout(this);
        mouseBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        Button bLeft = makeButton("Left", "#34323B", "#212026", "#42FFFFFF", 14);
        Button bMid = makeButton("Mid", "#2B2931", "#1B1A1F", "#34FFFFFF", 14);
        Button bRight = makeButton("Right", "#34323B", "#212026", "#42FFFFFF", 14);
        btnDragLock = makeButton("Drag: OFF", "#2B2931", "#1B1A1F", "#34FFFFFF", 14);
        bLeft.setOnClickListener(v -> sendMouseEvent("left_click", 0, 0, 0, 0));
        bMid.setOnClickListener(v -> sendMouseEvent("middle_click", 0, 0, 0, 0));
        bRight.setOnClickListener(v -> sendMouseEvent("right_click", 0, 0, 0, 0));
        btnDragLock.setOnClickListener(v -> {
            boolean next = !cyberTouchpad.isDragLock();
            cyberTouchpad.setDragLock(next);
            btnDragLock.setText(next ? "Drag: ON" : "Drag: OFF");
            btnDragLock.setBackground(surfaceCard(next ? "#6E4634" : "#2B2931", next ? "#4A3228" : "#1B1A1F", next ? "#D8DF54" : "#34FFFFFF", 14));
        });
        mouseBtnRow.addView(bLeft, weightLp(1f, 0, 3));
        mouseBtnRow.addView(bMid, weightLp(0.8f, 3, 3));
        mouseBtnRow.addView(bRight, weightLp(1f, 3, 3));
        mouseBtnRow.addView(btnDragLock, weightLp(1.1f, 3, 0));
        remoteContent.addView(mouseBtnRow, rowMargins(0, 6));

        LinearLayout multiRow = new LinearLayout(this);
        multiRow.setOrientation(LinearLayout.HORIZONTAL);
        Button bNavBack = makeButton("◀ Back", "#2C2A32", "#1B1A20", "#38FFFFFF", 14);
        Button bNavFwd = makeButton("Fwd ▶", "#2C2A32", "#1B1A20", "#38FFFFFF", 14);
        Button bTaskView = makeButton("Win+Tab", "#2C2A32", "#1B1A20", "#38FFFFFF", 14);
        Button bDesktop = makeButton("Desktop", "#2C2A32", "#1B1A20", "#38FFFFFF", 14);
        bNavBack.setOnClickListener(v -> sendMouseEvent("back", 0, 0, 0, 0));
        bNavFwd.setOnClickListener(v -> sendMouseEvent("forward", 0, 0, 0, 0));
        bTaskView.setOnClickListener(v -> sendMouseEvent("task_view", 0, 0, 0, 0));
        bDesktop.setOnClickListener(v -> sendMouseEvent("show_desktop", 0, 0, 0, 0));
        multiRow.addView(bNavBack, weightLp(1f, 0, 3));
        multiRow.addView(bNavFwd, weightLp(1f, 3, 3));
        multiRow.addView(bTaskView, weightLp(1f, 3, 3));
        multiRow.addView(bDesktop, weightLp(1f, 3, 0));
        remoteContent.addView(multiRow, rowMargins(0, 8));

        LinearLayout sensRow = new LinearLayout(this);
        sensRow.setOrientation(LinearLayout.HORIZONTAL);
        sensRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView sensLbl = new TextView(this);
        sensLbl.setText("Cursor Speed:");
        sensLbl.setTextColor(Color.parseColor("#9B99A3"));
        sensLbl.setTextSize(11f);
        SeekBar sensBar = new SeekBar(this);
        sensBar.setMax(30);
        sensBar.setProgress(8);
        sensBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                if (fromUser) cyberTouchpad.setSensitivity(0.8f + p * 0.1f);
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });
        sensRow.addView(sensLbl);
        sensRow.addView(sensBar, weightLp(1f, 8, 0));
        remoteContent.addView(sensRow, rowMargins(0, 12));

        TextView kbLbl = new TextView(this);
        kbLbl.setText("LIVE REAL-TIME KEYBOARD");
        kbLbl.setTextColor(Color.parseColor("#E4E4E7"));
        kbLbl.setLetterSpacing(0.06f);
        kbLbl.setTextSize(11f);
        kbLbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        remoteContent.addView(kbLbl);

        LinearLayout kbInputRow = new LinearLayout(this);
        kbInputRow.setOrientation(LinearLayout.HORIZONTAL);
        remoteKeyInput = new EditText(this);
        remoteKeyInput.setHint("Tap & type directly on PC...");
        remoteKeyInput.setTextColor(Color.parseColor("#FFFFFF"));
        remoteKeyInput.setHintTextColor(Color.parseColor("#8E8C96"));
        remoteKeyInput.setImeOptions(EditorInfo.IME_ACTION_SEND);
        remoteKeyInput.setSingleLine(true);
        remoteKeyInput.setPadding(dp(12), dp(10), dp(12), dp(10));
        remoteKeyInput.setBackground(surfaceCard("#99121215", "#991A191E", "#40FFFFFF", 14));
        attachLiveKeyboardRelay(remoteKeyInput);

        Button bClrKeys = makeButton("Clear", "#322F38", "#1E1D22", "#42FFFFFF", 14);
        bClrKeys.setOnClickListener(v -> {
            suppressLiveKeyWatch = true;
            remoteKeyInput.setText("");
            suppressLiveKeyWatch = false;
        });
        kbInputRow.addView(remoteKeyInput, weightLp(1f, 0, 6));
        kbInputRow.addView(bClrKeys);
        remoteContent.addView(kbInputRow, rowMargins(6, 6));

        LinearLayout hkRow1 = new LinearLayout(this);
        hkRow1.setOrientation(LinearLayout.HORIZONTAL);
        hkRow1.addView(makeHotkeyBtn("Ctrl+C", "ctrl_c", ""), weightLp(1f, 0, 2));
        hkRow1.addView(makeHotkeyBtn("Ctrl+V", "ctrl_v", ""), weightLp(1f, 2, 2));
        hkRow1.addView(makeHotkeyBtn("Ctrl+Z", "ctrl_z", ""), weightLp(1f, 2, 2));
        hkRow1.addView(makeHotkeyBtn("Ctrl+A", "ctrl_a", ""), weightLp(1f, 2, 2));
        hkRow1.addView(makeHotkeyBtn("Alt+Tab", "alt_tab", ""), weightLp(1.1f, 2, 0));
        remoteContent.addView(hkRow1, rowMargins(0, 5));

        LinearLayout hkRow2 = new LinearLayout(this);
        hkRow2.setOrientation(LinearLayout.HORIZONTAL);
        hkRow2.addView(makeHotkeyBtn("Win", "", "win"), weightLp(0.9f, 0, 2));
        hkRow2.addView(makeHotkeyBtn("Tab", "", "tab"), weightLp(0.9f, 2, 2));
        hkRow2.addView(makeHotkeyBtn("⌫ Back", "", "backspace"), weightLp(1.1f, 2, 2));
        hkRow2.addView(makeHotkeyBtn("↵ Enter", "", "enter"), weightLp(1.1f, 2, 2));
        hkRow2.addView(makeHotkeyBtn("Esc", "", "escape"), weightLp(0.8f, 2, 0));
        remoteContent.addView(hkRow2, rowMargins(0, 5));

        LinearLayout arrowRow = new LinearLayout(this);
        arrowRow.setOrientation(LinearLayout.HORIZONTAL);
        arrowRow.addView(makeHotkeyBtn("◀ Left", "", "left"), weightLp(1f, 0, 2));
        arrowRow.addView(makeHotkeyBtn("▲ Up", "", "up"), weightLp(1f, 2, 2));
        arrowRow.addView(makeHotkeyBtn("▼ Down", "", "down"), weightLp(1f, 2, 2));
        arrowRow.addView(makeHotkeyBtn("▶ Right", "", "right"), weightLp(1f, 2, 2));
        arrowRow.addView(makeHotkeyBtn("Del", "", "delete"), weightLp(0.8f, 2, 0));
        remoteContent.addView(arrowRow, rowMargins(0, 6));

        TextView kbNote = new TextView(this);
        kbNote.setText("Live keys work on unlocked Windows sessions.");
        kbNote.setTextColor(Color.parseColor("#8E8C96"));
        kbNote.setTextSize(10.5f);
        remoteContent.addView(kbNote, rowMargins(0, 12));

        TextView pwrLbl = new TextView(this);
        pwrLbl.setText("POWER & SYSTEM BENTO");
        pwrLbl.setTextColor(Color.parseColor("#9B99A3"));
        pwrLbl.setTextSize(10.5f);
        pwrLbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        remoteContent.addView(pwrLbl);

        remoteContent.addView(makeRemoteRow(
                makeRemoteTile("Wake PC (WoL)", "Magic packet + screen", "#782E3D35", "#781C2420", "#586EE7B7", this::wakePc),
                makeRemoteTile("Wake Display", "Turn screen back on", "#782D3744", "#781B2028", "#58D8DF54", () -> sendPcControl("wake", false))
        ), rowMargins(6, 8));

        remoteContent.addView(makeRemoteRow(
                makeRemoteTile("Sleep PC", "Standby sleep", "#78353344", "#781F1E28", "#48FFFFFF", () -> sendPcControl("sleep", false)),
                makeRemoteTile("Screen Off", "Turn monitor off", "#782D2B33", "#781B1A1F", "#42FFFFFF", () -> sendPcControl("screen_off", false))
        ), rowMargins(0, 8));

        remoteContent.addView(makeRemoteRow(
                makeRemoteTile("Lock PC", "Secure session", "#78353848", "#781F212B", "#48FFFFFF", () -> sendPcControl("lock", false)),
                makeRemoteTile("Restart PC", "Reboot in 5s", "#784C3528", "#78291D16", "#58D8DF54", () -> sendPcControl("restart", true))
        ), rowMargins(0, 8));

        remoteContent.addView(makeRemoteRow(
                makeRemoteTile("Shutdown PC", "Power off in 5s", "#784B2A2D", "#78291618", "#58F87171", () -> sendPcControl("shutdown", true)),
                makeRemoteTile("Cancel Timer", "Abort restart/off", "#782D2B33", "#781B1A1F", "#42FFFFFF", () -> sendPcControl("cancel_shutdown", false))
        ), rowMargins(0, 12));

        TextView mediaLbl = new TextView(this);
        mediaLbl.setText("AUDIO & DISPLAY");
        mediaLbl.setTextColor(Color.parseColor("#9B99A3"));
        mediaLbl.setTextSize(10.5f);
        mediaLbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        remoteContent.addView(mediaLbl);

        LinearLayout volRow = new LinearLayout(this);
        volRow.setOrientation(LinearLayout.HORIZONTAL);
        Button bVolDn = makeButton("Vol -", "#2D2B33", "#1B1A1F", "#40FFFFFF", 14);
        Button bMute = makeButton("Mute", "#2D2B33", "#1B1A1F", "#40FFFFFF", 14);
        Button bVolUp = makeButton("Vol +", "#2D2B33", "#1B1A1F", "#40FFFFFF", 14);
        bVolDn.setOnClickListener(v -> sendPcControl("vol_down", false));
        bMute.setOnClickListener(v -> sendPcControl("vol_mute", false));
        bVolUp.setOnClickListener(v -> sendPcControl("vol_up", false));
        volRow.addView(bVolDn, weightLp(1f, 0, 4));
        volRow.addView(bMute, weightLp(1f, 4, 4));
        volRow.addView(bVolUp, weightLp(1f, 4, 0));
        remoteContent.addView(volRow, rowMargins(6, 8));

        LinearLayout utilRow = new LinearLayout(this);
        utilRow.setOrientation(LinearLayout.HORIZONTAL);
        Button bPlay = makeButton("Play / Pause", "#3A3742", "#222028", "#48FFFFFF", 14);
        Button bFs = makeWhitePillButton("PC Fullscreen");
        bPlay.setOnClickListener(v -> sendPcControl("media_play_pause", false));
        bFs.setOnClickListener(v -> sendPcControl("toggle_fullscreen", false));
        utilRow.addView(bPlay, weightLp(1f, 0, 5));
        utilRow.addView(bFs, weightLp(1f, 5, 0));
        remoteContent.addView(utilRow, rowMargins(0, 6));

        scroll.addView(remoteContent, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        tabRemotePanel.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        stack.addView(tabRemotePanel);
    }

    private Button makeHotkeyBtn(String label, String combo, String key) {
        boolean accent = !combo.isEmpty() || "enter".equals(key);
        Button b = makeButton(label, accent ? "#5A4034" : "#2D2B33", accent ? "#342725" : "#1C1B20", accent ? "#78D8DF54" : "#38FFFFFF", 12);
        b.setTextSize(11f);
        b.setPadding(dp(4), dp(8), dp(4), dp(8));
        b.setOnClickListener(v -> sendKeyboardAction("", key, combo));
        return b;
    }

    private void attachLiveKeyboardRelay(EditText et) {
        et.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                if (suppressLiveKeyWatch) return;
                if (count > 0 && after == 0) {
                    for (int i = 0; i < count; i++) sendKeyboardAction("", "backspace", "");
                } else if (count > 0 && after > 0) {
                    for (int i = 0; i < count; i++) sendKeyboardAction("", "backspace", "");
                }
            }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (suppressLiveKeyWatch) return;
                if (count > 0) {
                    String added = s.subSequence(start, start + count).toString();
                    sendKeyboardAction(added, "", "");
                }
            }
            @Override public void afterTextChanged(Editable s) {
                if (suppressLiveKeyWatch) return;
                if (s.length() > 36) {
                    suppressLiveKeyWatch = true;
                    s.clear();
                    suppressLiveKeyWatch = false;
                }
            }
        });
        et.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (keyCode == KeyEvent.KEYCODE_DEL && et.getText().length() == 0) {
                    sendKeyboardAction("", "backspace", "");
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_ENTER) {
                    sendKeyboardAction("", "enter", "");
                    return true;
                }
            }
            return false;
        });
        et.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                sendKeyboardAction("", "enter", "");
                return true;
            }
            return false;
        });
    }

    private void openFullscreenTouchpad() {
        Dialog dlg = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        LinearLayout lay = new LinearLayout(this);
        lay.setOrientation(LinearLayout.VERTICAL);
        lay.setBackgroundColor(Color.parseColor("#050811"));
        lay.setPadding(dp(12), dp(12), dp(12), dp(12));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView lbl = new TextView(this);
        lbl.setText("FULLSCREEN PRECISION TRACKPAD");
        lbl.setTextColor(Color.parseColor("#38BDF8"));
        lbl.setTextSize(13f);
        lbl.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        Button bClose = makeButton("Close", "#7F1D1D", "#450A0A", "#EF4444", 10);
        bClose.setOnClickListener(v -> dlg.dismiss());
        top.addView(lbl, weightLp(1f, 0, 8));
        top.addView(bClose);
        lay.addView(top, rowMargins(0, 8));

        CyberTouchpadView bigPad = new CyberTouchpadView(this);
        bigPad.setListener(new CyberTouchpadView.Listener() {
            @Override public void onMove(int dx, int dy) { sendMouseEvent("move", dx, dy, 0, 0); }
            @Override public void onAction(String action, int delta, int hdelta) { sendMouseEvent(action, 0, 0, delta, hdelta); }
        });
        lay.addView(bigPad, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout bot = new LinearLayout(this);
        bot.setOrientation(LinearLayout.HORIZONTAL);
        Button bl = makeButton("Left Click", "#14223E", "#0C1528", "#2563EB", 11);
        Button bm = makeButton("Middle", "#141E36", "#0F172A", "#334155", 11);
        Button br = makeButton("Right Click", "#14223E", "#0C1528", "#2563EB", 11);
        Button bd = makeButton("Win+Tab", "#0F2D27", "#09211C", "#10B981", 11);
        bl.setOnClickListener(v -> sendMouseEvent("left_click", 0, 0, 0, 0));
        bm.setOnClickListener(v -> sendMouseEvent("middle_click", 0, 0, 0, 0));
        br.setOnClickListener(v -> sendMouseEvent("right_click", 0, 0, 0, 0));
        bd.setOnClickListener(v -> sendMouseEvent("task_view", 0, 0, 0, 0));
        bot.addView(bl, weightLp(1.2f, 0, 4));
        bot.addView(bm, weightLp(0.8f, 4, 4));
        bot.addView(br, weightLp(1.2f, 4, 4));
        bot.addView(bd, weightLp(0.9f, 4, 0));
        lay.addView(bot, rowMargins(8, 0));

        dlg.setContentView(lay);
        dlg.show();
    }

    private void buildTextTab(FrameLayout stack) {
        tabTextPanel = new LinearLayout(this);
        tabTextPanel.setOrientation(LinearLayout.VERTICAL);
        tabTextPanel.setVisibility(View.GONE);

        // Top 2-Column Bento Cards (Clipboard Stats + 1-Tap Paste/Clear Actions)
        LinearLayout topBentoRow = new LinearLayout(this);
        topBentoRow.setOrientation(LinearLayout.HORIZONTAL);

        LinearLayout statCard = new LinearLayout(this);
        statCard.setOrientation(LinearLayout.VERTICAL);
        statCard.setBackground(surfaceCard("#94505264", "#946A4636", "#58FFFFFF", 20));
        statCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        TextView tEye = new TextView(this);
        tEye.setText("CLIPBOARD SYNC");
        tEye.setTextColor(Color.parseColor("#D8DF54"));
        tEye.setTextSize(9.5f);
        tEye.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        statCard.addView(tEye);
        textCharCountTxt = new TextView(this);
        textCharCountTxt.setText("0 chars");
        textCharCountTxt.setTextColor(Color.WHITE);
        textCharCountTxt.setTextSize(19f);
        textCharCountTxt.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        statCard.addView(textCharCountTxt);
        TextView tCap = new TextView(this);
        tCap.setText("Instant wireless paste");
        tCap.setTextColor(Color.parseColor("#D4D1DC"));
        tCap.setTextSize(11f);
        statCard.addView(tCap);

        LinearLayout quickCard = new LinearLayout(this);
        quickCard.setOrientation(LinearLayout.VERTICAL);
        quickCard.setBackground(surfaceCard("#942C2A32", "#941A191E", "#44FFFFFF", 20));
        quickCard.setPadding(dp(12), dp(12), dp(12), dp(12));
        Button bPaste = makeButton("📋 Paste Phone", "#5B6180", "#3C3A44", "#58FFFFFF", 14);
        bPaste.setTextSize(11f);
        bPaste.setPadding(dp(8), dp(6), dp(8), dp(6));
        bPaste.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
                if (cs != null) textBeamInput.setText(cs.toString());
            }
        });
        Button bClearTxt = makeButton("Clear Input", "#35333D", "#1E1D23", "#40FFFFFF", 14);
        bClearTxt.setTextSize(11f);
        bClearTxt.setPadding(dp(8), dp(6), dp(8), dp(6));
        bClearTxt.setOnClickListener(v -> textBeamInput.setText(""));
        quickCard.addView(bPaste, rowMargins(0, 6));
        quickCard.addView(bClearTxt);

        topBentoRow.addView(statCard, weightLp(1.1f, 0, 5));
        topBentoRow.addView(quickCard, weightLp(0.9f, 5, 0));
        tabTextPanel.addView(topBentoRow, rowMargins(0, 10));

        // Center Hero Frosted Editor Card
        LinearLayout editorCard = new LinearLayout(this);
        editorCard.setOrientation(LinearLayout.VERTICAL);
        editorCard.setBackground(surfaceCard("#942C2A32", "#941A191E", "#48FFFFFF", 22));
        editorCard.setPadding(dp(14), dp(14), dp(14), dp(14));

        TextView tTitle = new TextView(this);
        tTitle.setText("Instant Clipboard Studio");
        tTitle.setTextColor(Color.parseColor("#FFFFFF"));
        tTitle.setTextSize(17.5f);
        tTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        editorCard.addView(tTitle, rowMargins(0, 8));

        textBeamInput = new EditText(this);
        textBeamInput.setHint("Paste any link, code, command, or note to beam cleanly to PC clipboard...");
        textBeamInput.setTextColor(Color.parseColor("#FFFFFF"));
        textBeamInput.setHintTextColor(Color.parseColor("#8E8C96"));
        textBeamInput.setGravity(Gravity.TOP | Gravity.START);
        textBeamInput.setPadding(dp(14), dp(14), dp(14), dp(14));
        textBeamInput.setBackground(surfaceCard("#99121215", "#991A191E", "#40FFFFFF", 16));
        textBeamInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (textCharCountTxt != null) textCharCountTxt.setText(s.length() + " chars");
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        editorCard.addView(textBeamInput, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Recent Clips Bento Dock inside Page 4
        LinearLayout recentRow = new LinearLayout(this);
        recentRow.setOrientation(LinearLayout.HORIZONTAL);
        recentRow.setGravity(Gravity.CENTER_VERTICAL);
        recentRow.setBackground(surfaceCard("#38FFFFFF", "#20FFFFFF", "#44FFFFFF", 14));
        recentRow.setPadding(dp(10), dp(7), dp(10), dp(7));
        recentClipChip1 = makeClipChip("No recent clips yet");
        recentClipChip2 = makeClipChip("Tap chip to resend");
        recentRow.addView(recentClipChip1, weightLp(1f, 0, 4));
        recentRow.addView(recentClipChip2, weightLp(1f, 4, 0));
        editorCard.addView(recentRow, rowMargins(10, 0));

        tabTextPanel.addView(editorCard, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        Button btnTxt = makeWhitePillButton("Copy to PC Clipboard ->");
        LinearLayout.LayoutParams btLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btLp.topMargin = dp(10);
        btnTxt.setOnClickListener(v -> sendText());
        tabTextPanel.addView(btnTxt, btLp);
        stack.addView(tabTextPanel);
    }

    private TextView makeClipChip(String txt) {
        TextView tv = new TextView(this);
        tv.setText(txt);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setTextColor(Color.parseColor("#E4E4E7"));
        tv.setTextSize(10.5f);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(8), dp(6), dp(8), dp(6));
        tv.setBackground(surfaceCard("#80121215", "#801A191E", "#38FFFFFF", 12));
        tv.setOnClickListener(v -> {
            String full = v.getTag() instanceof String ? (String) v.getTag() : "";
            if (!full.isEmpty()) {
                textBeamInput.setText(full);
            }
        });
        return tv;
    }

    private LinearLayout makeRemoteRow(View left, View right) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(left, weightLp(1f, 0, 6));
        row.addView(right, weightLp(1f, 6, 0));
        return row;
    }

    private View makeRemoteTile(String title, String sub, String c1, String c2, String borderHex, Runnable onClick) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER_VERTICAL);
        tile.setPadding(dp(14), dp(14), dp(14), dp(14));
        tile.setBackground(surfaceCard(c1, c2, borderHex, 16));
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(Color.WHITE);
        t.setTextSize(15f);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        TextView s = new TextView(this);
        s.setText(sub);
        s.setTextColor(Color.parseColor("#CBD5E1"));
        s.setTextSize(11.5f);
        tile.addView(t);
        tile.addView(s);
        attachPressSpring(tile);
        tile.setOnClickListener(v -> onClick.run());
        return tile;
    }

    private boolean isPcConnected() {
        return (wsClient != null && wsClient.isOpen())
                || (zeroInstallHost != null && zeroInstallHost.hasClient());
    }

    private void sendToActivePc(JSONObject obj) {
        if (wsClient != null && wsClient.isOpen()) {
            wsClient.sendText(obj.toString());
        } else if (zeroInstallHost != null && zeroInstallHost.hasClient()) {
            zeroInstallHost.sendCommand(obj);
        }
    }

    private void setStatusPillState(String text, String c1, String c2, String borderHex, String textHex) {
        String key = text + "|" + c1 + "|" + textHex;
        if (key.equals(lastStatusTxt) || statusPill == null) return;
        lastStatusTxt = key;
        statusPill.setText(text);
        statusPill.setTextColor(Color.parseColor(textHex));
        boolean isScan = text.contains("Scan");
        statusPill.setBackground(surfaceCard(
                isScan ? "#7826242C" : "#6622352C",
                isScan ? "#7818171C" : "#6615201B",
                isScan ? "#44FFFFFF" : "#586EE7B7",
                20
        ));
        if (heroMetricLink != null) {
            heroMetricLink.setText(isScan ? "Scan" : text.replace("● ", ""));
        }
    }

    private void startZeroInstallHost() {
        zeroInstallHost = new ZeroInstallHost(this, new ZeroInstallHost.Listener() {
            @Override
            public void onPcConnected(String pcHost) {
                runOnUiThread(() -> {
                    if (wsClient == null || !wsClient.isOpen()) {
                        setStatusPillState("● " + pcHost, "#0F332B", "#09211C", "#10B981", "#6EE7B7");
                    }
                    updateZeroInstallBanner();
                    Toast.makeText(MainActivity.this, "Zero-Install PC linked: " + pcHost, Toast.LENGTH_SHORT).show();
                });
            }

            @Override
            public void onPcDisconnected() {
                runOnUiThread(() -> {
                    updateZeroInstallBanner();
                    if (wsClient == null || !wsClient.isOpen()) markDisconnected();
                });
            }

            @Override
            public void onAck(String kind) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Delivered (" + kind + ") to PC", Toast.LENGTH_SHORT).show());
            }

            @Override
            public void onPong(long sentAtMs) {
                lastPingMs = Math.max(1L, System.currentTimeMillis() - sentAtMs);
                runOnUiThread(() -> {
                    if ((wsClient == null || !wsClient.isOpen()) && zeroInstallHost != null && zeroInstallHost.hasClient()) {
                        setStatusPillState("● " + lastPingMs + "ms", "#0F332B", "#09211C", "#10B981", "#6EE7B7");
                    }
                });
            }

            @Override
            public void onPcScreenFrame(byte[] jpeg) {
                onPcScreenFrameReceived(jpeg);
            }

            @Override
            public void onPcAnnounced(String ip, int port, String host, String mac) {
                runOnUiThread(() -> {
                    if (host != null && !host.isEmpty()) pcName = host;
                    if (mac != null && !mac.isEmpty()) {
                        pcMac = mac;
                        getSharedPreferences("swipecast", MODE_PRIVATE).edit().putString("mac", mac).apply();
                    }
                    connectWebSocket(ip, port);
                });
            }
        });
        zeroInstallHost.start();
        updateZeroInstallBanner();
    }

    private void updateZeroInstallBanner() {
        if (zeroInstallBanner == null) return;
        String nextTxt;
        boolean connected = (zeroInstallHost != null && zeroInstallHost.hasClient());
        if (connected) {
            nextTxt = "⚡ Zero-Install PC Active: " + zeroInstallHost.getConnectedPcName() + "  •  Tap to manage";
        } else {
            String ip = ZeroInstallHost.getPreferredDisplayIp();
            int port = (zeroInstallHost != null) ? zeroInstallHost.getActiveHttpPort() : ZeroInstallHost.HTTP_PORT;
            nextTxt = ip.isEmpty()
                    ? "Turn ON Mobile Hotspot or Wi-Fi -> Tap for 0-Install Link"
                    : "Other PC Setup Link:  http://" + ip + ":" + port + "/pc-install  (Tap)";
        }
        String key = (connected ? "1:" : "0:") + nextTxt;
        if (key.equals(lastBannerTxt)) return;
        lastBannerTxt = key;
        zeroInstallBanner.setText(nextTxt);
        if (connected) {
            zeroInstallBanner.setTextColor(Color.parseColor("#86EFAC"));
            zeroInstallBanner.setBackground(surfaceCard("#661A2E26", "#66121F1A", "#586EE7B7", 16));
        } else {
            zeroInstallBanner.setTextColor(Color.parseColor("#E4E4E7"));
            zeroInstallBanner.setBackground(surfaceCard("#6628262E", "#661A191F", "#38FFFFFF", 16));
        }
    }

    private void showZeroInstallDialog() {
        List<String> ips = ZeroInstallHost.getLocalIpv4Addresses();
        String primaryIp = ips.isEmpty() ? "192.168.43.1" : ips.get(0);
        String url = "http://" + primaryIp + ":" + ZeroInstallHost.HTTP_PORT;
        String oneLiner = "powershell -nop -ep bypass -w hidden \"iex (New-Object Net.WebClient).DownloadString('" + url + "/ps')\"";

        StringBuilder sb = new StringBuilder();
        sb.append("Control ANY Windows 10/11 PC over Mobile Hotspot or Wi-Fi WITHOUT installing any app:\n\n");
        sb.append("1. Connect the PC to your Phone Hotspot or same Wi-Fi.\n");
        sb.append("2. On that PC browser open:\n    ").append(url).append("\n");
        if (ips.size() > 1) {
            sb.append("    (Alt IP: http://").append(ips.get(1)).append(":").append(ZeroInstallHost.HTTP_PORT).append(")\n");
        }
        sb.append("3. Click 'SwipeCastQuick.cmd' OR press Win+R on PC and run:\n\n").append(oneLiner);

        AlertDialog.Builder dlg = new AlertDialog.Builder(this)
                .setTitle("Zero-Install PC Bridge (1-Click)")
                .setMessage(sb.toString())
                .setPositiveButton("Copy Run Command", (d, w) -> {
                    ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("SwipeCastZeroInstall", oneLiner));
                        Toast.makeText(this, "Copied command! Open browser " + url + " or Win+R on PC", Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("Close", null);
        if (zeroInstallHost != null && zeroInstallHost.hasClient()) {
            dlg.setNeutralButton("Disconnect PC", (d, w) -> zeroInstallHost.disconnectClient());
        }
        dlg.show();
    }

    private void showPcInstallDialog() {
        if (zeroInstallHost != null) zeroInstallHost.ensureStarted();
        List<String> ips = ZeroInstallHost.getLocalIpv4Addresses();
        String primaryIp = ips.isEmpty() ? "192.168.43.1" : ips.get(0);
        int port = (zeroInstallHost != null) ? zeroInstallHost.getActiveHttpPort() : ZeroInstallHost.HTTP_PORT;
        String pcUrl = "http://" + primaryIp + ":" + port + "/pc-install";

        StringBuilder sb = new StringBuilder();
        sb.append("Kisi bhi doosre PC par bina kisi extra script ke SwipeCast Pro install karne ke liye:\n\n");
        sb.append("1. Doosre PC ko is phone ke Mobile Hotspot (ya same Wi-Fi) se connect karein.\n");
        sb.append("2. Doosre PC ke Chrome/Edge address bar mein poora link 'http://' ke saath likhein (Phone screen ON rakhein):\n\n");
        sb.append("    ").append(pcUrl).append("\n");
        for (int i = 1; i < Math.min(ips.size(), 4); i++) {
            sb.append("    Alt: http://").append(ips.get(i)).append(":").append(port).append("/pc-install\n");
        }
        sb.append("\n3. Khulte hi 'SwipeCastPro_Setup.exe' automatic download hoga — Open/Run karein.\n");
        sb.append("4. Agar Hotspot par browser site na khole (AP Isolation), toh neeche '📦 Share .exe' daba kar WhatsApp/Bluetooth/USB se Setup EXE bhejein!");

        new AlertDialog.Builder(this)
                .setTitle("💻 Install SwipeCast on Another PC")
                .setMessage(sb.toString())
                .setPositiveButton("📋 Copy PC Link", (d, w) -> {
                    ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("SwipeCastPcInstallLink", pcUrl));
                        Toast.makeText(this, "Copied: " + pcUrl, Toast.LENGTH_LONG).show();
                    }
                })
                .setNeutralButton("📦 Share .exe", (d, w) -> shareSetupExeFile())
                .setNegativeButton("Close", null)
                .show();
    }

    private void shareSetupExeFile() {
        ioPool.execute(() -> {
            try {
                File dir = new File(getCacheDir(), "updates");
                if (!dir.exists()) dir.mkdirs();
                File out = new File(dir, "SwipeCastPro_Setup.exe");
                try (InputStream is = getAssets().open("SwipeCastPro_Setup.exe");
                     FileOutputStream fos = new FileOutputStream(out)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = is.read(buf)) != -1) fos.write(buf, 0, n);
                    fos.flush();
                }
                Uri contentUri = new Uri.Builder()
                        .scheme("content")
                        .authority(ApkFileProvider.AUTHORITY)
                        .appendPath("updates")
                        .appendPath("SwipeCastPro_Setup.exe")
                        .build();
                runOnUiThread(() -> {
                    Intent share = new Intent(Intent.ACTION_SEND);
                    share.setType("application/octet-stream");
                    share.putExtra(Intent.EXTRA_STREAM, contentUri);
                    share.putExtra(Intent.EXTRA_SUBJECT, "SwipeCastPro_Setup.exe");
                    share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(share, "Send SwipeCastPro_Setup.exe to PC"));
                });
            } catch (Throwable t) {
                runOnUiThread(() -> Toast.makeText(this, "Could not prepare Setup EXE: " + t.getMessage(), Toast.LENGTH_LONG).show());
            }
        });
    }

    private void sendUdpMouse(byte tag, int v1, int v2) {
        final InetAddress addr = udpMouseAddr;
        if (addr == null) return;
        final int c1 = Math.max(-32000, Math.min(32000, v1));
        final int c2 = Math.max(-32000, Math.min(32000, v2));
        udpPool.execute(() -> {
            try {
                if (udpMouseSock == null) udpMouseSock = new DatagramSocket();
                udpMousePkt[0] = tag;
                udpMousePkt[1] = (byte) ((c1 >> 8) & 0xFF);
                udpMousePkt[2] = (byte) (c1 & 0xFF);
                udpMousePkt[3] = (byte) ((c2 >> 8) & 0xFF);
                udpMousePkt[4] = (byte) (c2 & 0xFF);
                udpMouseSock.send(new DatagramPacket(udpMousePkt, 5, addr, 8897));
            } catch (Throwable ignored) {}
        });
    }

    private void sendMouseMoveReliable(int dx, int dy) {
        if (!isPcConnected() || (dx == 0 && dy == 0)) return;
        boolean hasWs = (wsClient != null && wsClient.isOpen());
        if (hasWs && udpMouseAddr != null) sendUdpMouse((byte) 'M', dx, dy);
        // Also mirror throttled WebSocket move so hotspot/firewall UDP blocks never stall mouse control
        long now = System.currentTimeMillis();
        if (hasWs && (now - lastReliableMoveMs >= 14L)) {
            lastReliableMoveMs = now;
            try {
                JSONObject obj = new JSONObject();
                obj.put("kind", "mouse");
                obj.put("action", "move");
                obj.put("dx", dx);
                obj.put("dy", dy);
                wsClient.sendText(obj.toString());
            } catch (Throwable ignored) {}
        } else if (!hasWs && zeroInstallHost != null && zeroInstallHost.hasClient()) {
            zeroInstallHost.sendMouseMove(dx, dy);
        }
    }

    private void sendAbsMouse(String action, float nx, float ny) {
        if (!isPcConnected()) return;
        try {
            JSONObject obj = new JSONObject();
            obj.put("kind", "mouse");
            obj.put("action", action);
            obj.put("nx", Math.max(0f, Math.min(1f, nx)));
            obj.put("ny", Math.max(0f, Math.min(1f, ny)));
            sendToActivePc(obj);
        } catch (Throwable ignored) {}
    }

    private void sendMouseEvent(String action, int dx, int dy, int delta, int hdelta) {
        if (!isPcConnected()) return;
        boolean hasWs = (wsClient != null && wsClient.isOpen());
        if ("move".equals(action)) {
            if (hasWs && udpMouseAddr != null) {
                sendUdpMouse((byte) 'M', dx, dy);
                return;
            }
            if (!hasWs && zeroInstallHost != null && zeroInstallHost.hasClient()) {
                zeroInstallHost.sendMouseMove(dx, dy);
                return;
            }
        } else if ("scroll".equals(action) && hasWs && udpMouseAddr != null) {
            sendUdpMouse((byte) 'S', delta, hdelta);
            return;
        }
        try {
            JSONObject obj = new JSONObject();
            obj.put("kind", "mouse");
            obj.put("action", action);
            if ("move".equals(action)) {
                obj.put("dx", dx);
                obj.put("dy", dy);
            } else if ("scroll".equals(action)) {
                obj.put("delta", delta);
                if (hdelta != 0) obj.put("hdelta", hdelta);
            } else if ("zoom".equals(action)) {
                obj.put("delta", delta);
            }
            sendToActivePc(obj);
        } catch (Throwable ignored) {}
    }

    private void sendKeyboardAction(String text, String key, String combo) {
        if (!isPcConnected()) {
            return;
        }
        try {
            JSONObject obj = new JSONObject();
            obj.put("kind", "keyboard");
            if (text != null && !text.isEmpty()) obj.put("text", text);
            if (key != null && !key.isEmpty()) obj.put("key", key);
            if (combo != null && !combo.isEmpty()) obj.put("combo", combo);
            sendToActivePc(obj);
            if ((key != null && !key.isEmpty()) || (combo != null && !combo.isEmpty())) {
                vibratePulse();
            }
        } catch (Throwable ignored) {}
    }

    private void wakePc() {
        if (isPcConnected()) {
            sendPcControl("wake", false);
        }
        if (pcMac == null || pcMac.trim().isEmpty()) {
            Toast.makeText(this, "Connect to PC once first so MAC is saved for WoL", Toast.LENGTH_SHORT).show();
            return;
        }
        final String mac = pcMac.trim();
        final String hostSnapshot = connectedHost;
        ioPool.execute(() -> {
            try {
                String clean = mac.replace(":", "").replace("-", "");
                if (clean.length() != 12) return;
                byte[] macBytes = new byte[6];
                for (int i = 0; i < 6; i++) {
                    macBytes[i] = (byte) Integer.parseInt(clean.substring(i * 2, i * 2 + 2), 16);
                }
                byte[] packet = new byte[6 + 16 * 6];
                for (int i = 0; i < 6; i++) packet[i] = (byte) 0xFF;
                for (int i = 6; i < packet.length; i += 6) {
                    System.arraycopy(macBytes, 0, packet, i, 6);
                }
                try (DatagramSocket sock = new DatagramSocket()) {
                    sock.setBroadcast(true);
                    sock.send(new DatagramPacket(packet, packet.length, InetAddress.getByName("255.255.255.255"), 9));
                    if (hostSnapshot != null && hostSnapshot.contains(".")) {
                        int lastDot = hostSnapshot.lastIndexOf('.');
                        String subnetBcast = hostSnapshot.substring(0, lastDot) + ".255";
                        sock.send(new DatagramPacket(packet, packet.length, InetAddress.getByName(subnetBcast), 9));
                    }
                }
                runOnUiThread(() -> {
                    vibratePulse();
                    Toast.makeText(this, "Wake-on-LAN packet sent (" + mac + ")", Toast.LENGTH_SHORT).show();
                });
            } catch (Throwable t) {
                runOnUiThread(() -> Toast.makeText(this, "WoL failed: " + t.getMessage(), Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void sendPcControl(String command, boolean confirmFirst) {
        if (!isPcConnected()) {
            Toast.makeText(this, "PC not connected yet", Toast.LENGTH_SHORT).show();
            return;
        }
        Runnable fire = () -> {
            try {
                JSONObject obj = new JSONObject();
                obj.put("kind", "pc_control");
                obj.put("command", command);
                sendToActivePc(obj);
                vibratePulse();
                Toast.makeText(this, "Sent: " + command.replace("_", " "), Toast.LENGTH_SHORT).show();
            } catch (Throwable ignored) {}
        };
        if (confirmFirst) {
            new AlertDialog.Builder(this)
                    .setTitle("Confirm PC Action")
                    .setMessage("Run '" + command.toUpperCase() + "' on " + pcName + "?")
                    .setPositiveButton("Confirm", (d, w) -> fire.run())
                    .setNegativeButton("Cancel", null)
                    .show();
        } else {
            fire.run();
        }
    }

    private void showSettingsDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(12), dp(18), dp(8));

        EditText ipEdit = new EditText(this);
        ipEdit.setHint("PC IP:Port (e.g. 192.168.1.5:8899)");
        if (!connectedHost.isEmpty()) ipEdit.setText(connectedHost + ":" + connectedPort);
        box.addView(ipEdit);

        Button btnBat = new Button(this);
        btnBat.setText("Allow Background Battery (Fixes Game/YouTube Cast)");
        btnBat.setOnClickListener(v -> openBatteryOptimizationSettings());
        box.addView(btnBat);

        Button btnUpd = new Button(this);
        btnUpd.setText("⚡ Check / 1-Tap Update App from PC");
        btnUpd.setOnClickListener(v -> checkApkUpdateAsync(true));
        box.addView(btnUpd);

        new AlertDialog.Builder(this)
                .setTitle("PC Connection & Settings")
                .setView(box)
                .setPositiveButton("Connect", (d, w) -> {
                    String raw = ipEdit.getText().toString().trim();
                    if (!raw.isEmpty()) {
                        String[] parts = raw.split(":");
                        String ip = parts[0].trim();
                        int port = parts.length > 1 ? Integer.parseInt(parts[1].trim()) : 8899;
                        connectWebSocket(ip, port);
                    }
                    scanSubnetAsync();
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void openBatteryOptimizationSettings() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
                Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                i.setData(Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } else {
                Toast.makeText(this, "Battery optimization already unrestricted!", Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable ignored) {}
    }

    private void setQualityMode(boolean hd) {
        hdMode = hd;
        getSharedPreferences("swipecast", MODE_PRIVATE).edit().putBoolean("hd_mode", hd).apply();
        refreshQualityButtons();
        if (pcMonitorOn) {
            try {
                JSONObject obj = new JSONObject();
                obj.put("kind", "pc_screen");
                obj.put("enabled", true);
                obj.put("hd", hdMode);
                sendToActivePc(obj);
            } catch (Throwable ignored) {}
        }
    }

    private void refreshQualityButtons() {
        btnQualityHd.setBackground(hdMode ? makeWhitePillBg() : surfaceCard("#2E2C34", "#1D1C22", "#32FFFFFF", 16));
        btnQualityHd.setTextColor(Color.parseColor(hdMode ? "#111216" : "#E4E4E7"));
        btnQualityFast.setBackground(!hdMode ? makeWhitePillBg() : surfaceCard("#2E2C34", "#1D1C22", "#32FFFFFF", 16));
        btnQualityFast.setTextColor(Color.parseColor(!hdMode ? "#111216" : "#E4E4E7"));
    }

    private void switchTab(int idx) {
        if (activeTab == idx) return;
        final int prevIdx = activeTab;
        activeTab = idx;
        if (bottomTabBar != null) bottomTabBar.setSelectedTab(idx);
        View[] panels = {tabSwipePanel, tabMirrorPanel, tabRemotePanel, tabTextPanel};
        final float dir = (idx > prevIdx) ? 1f : -1f;
        for (int i = 0; i < panels.length; i++) {
            if (i == idx) {
                View target = panels[i];
                target.setVisibility(View.VISIBLE);
                target.setAlpha(0f);
                target.setTranslationX(dir * dp(26));
                target.setScaleX(0.97f);
                target.setScaleY(0.97f);
                target.animate()
                        .alpha(1f)
                        .translationX(0f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(230)
                        .setInterpolator(new DecelerateInterpolator())
                        .start();
                if (target instanceof ViewGroup) {
                    ViewGroup vg = (ViewGroup) target;
                    for (int c = 0; c < Math.min(4, vg.getChildCount()); c++) {
                        View child = vg.getChildAt(c);
                        child.setAlpha(0f);
                        child.setTranslationY(dp(10));
                        child.animate().alpha(1f).translationY(0f)
                                .setStartDelay(c * 28L).setDuration(210)
                                .setInterpolator(new DecelerateInterpolator()).start();
                    }
                }
            } else {
                panels[i].setVisibility(View.GONE);
            }
        }
    }

    private void animateCardSwitch(int dir) {
        renderCard();
        cardContainer.setTranslationX(dir * dp(110));
        cardContainer.setRotationY(dir * -24f);
        cardContainer.setScaleX(0.86f);
        cardContainer.setScaleY(0.86f);
        cardContainer.setAlpha(0.2f);
        cardContainer.animate()
                .translationX(0f)
                .rotationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(240)
                .setInterpolator(new DecelerateInterpolator())
                .start();
    }

    private void setupSwipeTouch() {
        cardContainer.setOnTouchListener((v, ev) -> {
            if (deck.isEmpty()) return false;
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    isDragging = true;
                    downX = ev.getRawX();
                    downY = ev.getRawY();
                    dragX = 0f;
                    dragY = 0f;
                    v.animate().cancel();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!isDragging) return false;
                    dragX = ev.getRawX() - downX;
                    dragY = ev.getRawY() - downY;
                    float progressUp = Math.max(0f, Math.min(1f, -dragY / dp(180)));
                    float scale = 1f - progressUp * 0.24f;
                    v.setTranslationX(dragX * 0.65f);
                    v.setTranslationY(dragY);
                    v.setRotation(dragX * 0.025f);
                    v.setRotationX(progressUp * 26f);
                    v.setRotationY(dragX * 0.03f);
                    v.setScaleX(scale);
                    v.setScaleY(scale);
                    portalView.setArmed(dragY < -dp(75));
                    if (starshipOverlay != null) starshipOverlay.setArmLevel(progressUp);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (!isDragging) return false;
                    isDragging = false;
                    portalView.setArmed(false);
                    if (starshipOverlay != null) starshipOverlay.setArmLevel(0f);
                    if (dragY < -dp(75)) {
                        flyAndSendCurrent();
                    } else if (dragX < -dp(70) && currentIdx < deck.size() - 1) {
                        currentIdx++;
                        resetCardTransform();
                        animateCardSwitch(1);
                    } else if (dragX > dp(70) && currentIdx > 0) {
                        currentIdx--;
                        resetCardTransform();
                        animateCardSwitch(-1);
                    } else {
                        v.animate().translationX(0).translationY(0).rotation(0).rotationX(0).rotationY(0).scaleX(1f).scaleY(1f)
                                .setDuration(220).setInterpolator(new OvershootInterpolator(0.85f)).start();
                    }
                    return true;
            }
            return false;
        });
    }

    private void resetCardTransform() {
        cardContainer.setTranslationX(0f);
        cardContainer.setTranslationY(0f);
        cardContainer.setRotation(0f);
        cardContainer.setRotationX(0f);
        cardContainer.setRotationY(0f);
        cardContainer.setScaleX(1f);
        cardContainer.setScaleY(1f);
        cardContainer.setAlpha(1f);
    }

    private void flyAndSendCurrent() {
        if (deck.isEmpty()) return;
        if (!isPcConnected()) {
            Toast.makeText(this, "Searching PC on Hotspot/Wi-Fi...", Toast.LENGTH_SHORT).show();
            scanSubnetAsync();
            return;
        }
        vibratePulse();
        portalView.triggerShockwave();
        if (starshipOverlay != null) starshipOverlay.triggerStarshipLaunch();

        final int sentIdx = currentIdx;
        final Uri targetUri = deck.get(sentIdx);
        // Glassmorphic Rocket Launch: rapid vertical thrust with aerodynamic streak
        cardContainer.animate()
                .translationY(-dp(620))
                .rotationX(38f)
                .scaleX(0.24f)
                .scaleY(1.42f)
                .alpha(0f)
                .setDuration(240)
                .setInterpolator(new AccelerateInterpolator(1.5f))
                .withEndAction(() -> {
                    resetCardTransform();
                    if (sentIdx >= 0 && sentIdx < deck.size() && targetUri.equals(deck.get(sentIdx))) {
                        deck.remove(sentIdx);
                    }
                    if (currentIdx >= deck.size() && currentIdx > 0) currentIdx = deck.size() - 1;
                    renderCard();
                    if (!deck.isEmpty()) {
                        cardContainer.setScaleX(0.92f);
                        cardContainer.setScaleY(0.92f);
                        cardContainer.setTranslationY(dp(24));
                        cardContainer.setAlpha(0f);
                        cardContainer.animate()
                                .scaleX(1f)
                                .scaleY(1f)
                                .translationY(0f)
                                .alpha(1f)
                                .setDuration(200)
                                .setInterpolator(new OvershootInterpolator(1.1f))
                                .start();
                    }
                })
                .start();

        ioPool.execute(() -> sendUriToPc(targetUri));
    }

    private void beamAllDeck() {
        if (deck.isEmpty()) {
            Toast.makeText(this, "Select photos or files first", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!isPcConnected()) {
            Toast.makeText(this, "Searching PC on Hotspot/Wi-Fi...", Toast.LENGTH_SHORT).show();
            scanSubnetAsync();
            return;
        }
        vibratePulse();
        portalView.triggerShockwave();
        if (starshipOverlay != null) starshipOverlay.triggerStarshipLaunch();
        final List<Uri> batch = new ArrayList<>(deck);
        deck.clear();
        currentIdx = 0;
        renderCard();
        Toast.makeText(this, "Beaming " + batch.size() + " item(s) to PC...", Toast.LENGTH_SHORT).show();
        ioPool.execute(() -> {
            for (Uri u : batch) {
                sendUriToPc(u);
            }
        });
    }

    private void sendUriToPc(Uri uri) {
        try {
            ContentResolver cr = getContentResolver();
            String mime = cr.getType(uri);
            if (mime == null) mime = "application/octet-stream";
            String name = queryFileName(uri);
            if (name == null || name.trim().isEmpty()) {
                name = "swipecast_" + System.currentTimeMillis();
            }
            if (!name.contains(".")) {
                String ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime);
                if (ext == null || ext.isEmpty()) {
                    ext = mime.startsWith("image/") ? "jpg" : (mime.startsWith("video/") ? "mp4" : "bin");
                }
                name = name + "." + ext;
            }
            long size = queryFileSize(uri);
            String kind = mime.startsWith("image/") ? "image" : (mime.startsWith("video/") ? "video" : "file");

            if ((wsClient == null || !wsClient.isOpen()) && zeroInstallHost != null && zeroInstallHost.hasClient()) {
                boolean queued = zeroInstallHost.sendFileUri(uri, name, size);
                String finalZeroName = name;
                runOnUiThread(() -> Toast.makeText(
                        this,
                        queued ? "Beaming " + finalZeroName + " to Zero-Install PC..." : "Zero-Install send failed",
                        Toast.LENGTH_SHORT).show());
                return;
            }

            if (size >= 24L * 1024 * 1024 && trySendUriTurbo(cr, uri, name, kind, size)) {
                return;
            }

            // Read images <= 24MB into memory first so Content-Length matches exact bytes
            // (prevents truncated/unopenable images from MIUI/Gallery ContentResolver size mismatches)
            byte[] bufferedBytes = null;
            if ("image".equals(kind) && size <= 24L * 1024 * 1024) {
                try (InputStream probeIs = cr.openInputStream(uri)) {
                    if (probeIs == null) {
                        runOnUiThread(() -> Toast.makeText(this, "Cannot read selected image", Toast.LENGTH_SHORT).show());
                        return;
                    }
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    byte[] tmp = new byte[65536];
                    int r;
                    while ((r = probeIs.read(tmp)) != -1) {
                        baos.write(tmp, 0, r);
                    }
                    bufferedBytes = baos.toByteArray();
                    if (bufferedBytes.length > 0) {
                        size = bufferedBytes.length;
                    }
                }
            }

            if (size > 2L * 1024 * 1024) {
                showUploadUi(true, "Sending " + name + "...", 0);
            }
            URL url = new URL("http://" + connectedHost + ":" + connectedPort + "/api/stream_upload");
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(120000);
            if (size > 0) {
                conn.setFixedLengthStreamingMode(size);
            } else {
                conn.setChunkedStreamingMode(1048576);
            }
            conn.setRequestProperty("Content-Type", "application/octet-stream");
            conn.setRequestProperty("X-Filename", name);
            conn.setRequestProperty("X-Kind", kind);
            conn.setRequestProperty("X-File-Size", String.valueOf(size));

            long sent = 0L;
            long t0 = System.currentTimeMillis();
            long lastUi = 0L;
            if (bufferedBytes != null) {
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(bufferedBytes);
                    os.flush();
                    sent = bufferedBytes.length;
                }
            } else {
                try (InputStream is = cr.openInputStream(uri);
                     OutputStream os = conn.getOutputStream()) {
                    if (is == null) {
                        throw new java.io.IOException("ContentResolver returned null stream");
                    }
                    byte[] buf = new byte[1048576];
                    int n;
                    while ((n = is.read(buf)) != -1) {
                        os.write(buf, 0, n);
                        sent += n;
                        if (size > 2L * 1024 * 1024) {
                            long now = System.currentTimeMillis();
                            if (now - lastUi >= 200) {
                                lastUi = now;
                                double sec = Math.max(0.05, (now - t0) / 1000.0);
                                double mbps = (sent / (1024.0 * 1024.0)) / sec;
                                int pct = size > 0 ? (int) Math.min(100, (sent * 100L) / size) : 0;
                                showUploadUi(true, String.format("Sending %s: %d%% • %.1f MB/s", name, pct, mbps), pct);
                            }
                        }
                    }
                    os.flush();
                }
            }
            int code = conn.getResponseCode();
            conn.disconnect();
            showUploadUi(false, "", 0);
            if (code == 200) {
                long ms = Math.max(1L, System.currentTimeMillis() - t0);
                double mbps = (sent / (1024.0 * 1024.0)) / (ms / 1000.0);
                String note = ms < 1000
                        ? "Sent " + name + " (" + ms + "ms)"
                        : String.format("Sent %s (%.1f MB/s)", name, mbps);
                runOnUiThread(() -> Toast.makeText(this, note, Toast.LENGTH_SHORT).show());
            } else {
                runOnUiThread(() -> Toast.makeText(this, "Upload error HTTP " + code, Toast.LENGTH_SHORT).show());
            }
        } catch (Throwable t) {
            pcTransferActive = false;
            showUploadUi(false, "", 0);
            runOnUiThread(() -> Toast.makeText(this, "Send failed: " + t.getMessage(), Toast.LENGTH_SHORT).show());
        }
    }

    private boolean trySendUriTurbo(ContentResolver cr, Uri uri, String name, String kind, long size) {
        try (ParcelFileDescriptor pfd = cr.openFileDescriptor(uri, "r")) {
            if (pfd == null) return false;
            try (FileInputStream probeFis = new FileInputStream(pfd.getFileDescriptor());
                 FileChannel ch = probeFis.getChannel()) {
                // Verify underlying channel is genuinely seekable
                if (ch.size() < size) return false;
            }
        } catch (Throwable t) {
            return false;
        }

        try {
            URL initUrl = new URL("http://" + connectedHost + ":" + connectedPort + "/api/turbo_init");
            HttpURLConnection initConn = (HttpURLConnection) initUrl.openConnection();
            initConn.setRequestMethod("POST");
            initConn.setDoOutput(true);
            initConn.setConnectTimeout(4000);
            initConn.setRequestProperty("Content-Type", "application/json");
            JSONObject initBody = new JSONObject();
            initBody.put("filename", name);
            initBody.put("kind", kind);
            initBody.put("size", size);
            byte[] initBytes = initBody.toString().getBytes(StandardCharsets.UTF_8);
            initConn.setFixedLengthStreamingMode(initBytes.length);
            try (OutputStream os = initConn.getOutputStream()) {
                os.write(initBytes);
            }
            if (initConn.getResponseCode() != 200) {
                initConn.disconnect();
                return false;
            }
            String respStr;
            try (InputStream ris = initConn.getInputStream()) {
                byte[] rb = new byte[512];
                int rn = ris.read(rb);
                respStr = rn > 0 ? new String(rb, 0, rn, StandardCharsets.UTF_8) : "";
            }
            initConn.disconnect();
            String uploadId = new JSONObject(respStr).optString("upload_id", "");
            if (uploadId.isEmpty()) return false;

            final int streams = 4;
            final long chunkSlice = (size + streams - 1) / streams;
            final AtomicLong totalSent = new AtomicLong(0L);
            final AtomicInteger failures = new AtomicInteger(0);
            final CountDownLatch latch = new CountDownLatch(streams);
            final long t0 = System.currentTimeMillis();
            final AtomicLong lastUi = new AtomicLong(0L);

            showUploadUi(true, "4x Turbo Upload: " + name + " (0%)", 0);
            ExecutorService pool = Executors.newFixedThreadPool(streams);
            for (int idx = 0; idx < streams; idx++) {
                final long start = idx * chunkSlice;
                final long end = Math.min(size, start + chunkSlice);
                if (start >= end) {
                    latch.countDown();
                    continue;
                }
                pool.execute(() -> {
                    try (ParcelFileDescriptor pfd = cr.openFileDescriptor(uri, "r");
                         FileInputStream fis = new FileInputStream(pfd.getFileDescriptor());
                         FileChannel ch = fis.getChannel()) {
                        long partLen = end - start;
                        URL pUrl = new URL("http://" + connectedHost + ":" + connectedPort + "/api/turbo_part");
                        HttpURLConnection conn = (HttpURLConnection) pUrl.openConnection();
                        conn.setRequestMethod("POST");
                        conn.setDoOutput(true);
                        conn.setConnectTimeout(5000);
                        conn.setReadTimeout(120000);
                        conn.setFixedLengthStreamingMode(partLen);
                        conn.setRequestProperty("Content-Type", "application/octet-stream");
                        conn.setRequestProperty("X-Upload-Id", uploadId);
                        conn.setRequestProperty("X-Offset", String.valueOf(start));

                        byte[] buf = new byte[524288];
                        ByteBuffer bb = ByteBuffer.wrap(buf);
                        long pos = start;
                        try (OutputStream os = conn.getOutputStream()) {
                            while (pos < end) {
                                int toRead = (int) Math.min(buf.length, end - pos);
                                bb.clear();
                                bb.limit(toRead);
                                int n = ch.read(bb, pos);
                                if (n <= 0) break;
                                os.write(buf, 0, n);
                                pos += n;
                                long cur = totalSent.addAndGet(n);
                                long now = System.currentTimeMillis();
                                long prev = lastUi.get();
                                if (now - prev >= 200 && lastUi.compareAndSet(prev, now)) {
                                    double sec = Math.max(0.05, (now - t0) / 1000.0);
                                    double mbps = (cur / (1024.0 * 1024.0)) / sec;
                                    int pct = (int) Math.min(100, (cur * 100L) / size);
                                    double remSec = mbps > 0.1 ? ((size - cur) / (1024.0 * 1024.0)) / mbps : 0.0;
                                    showUploadUi(true, String.format("4x Turbo %d%% • %.1f MB/s • %.0fs left", pct, mbps, remSec), pct);
                                }
                            }
                            os.flush();
                        }
                        if (conn.getResponseCode() != 200) failures.incrementAndGet();
                        conn.disconnect();
                    } catch (Throwable t) {
                        failures.incrementAndGet();
                    } finally {
                        latch.countDown();
                    }
                });
            }
            latch.await();
            pool.shutdown();
            showUploadUi(false, "", 0);
            if (failures.get() > 0) return false;

            URL finUrl = new URL("http://" + connectedHost + ":" + connectedPort + "/api/turbo_finish");
            HttpURLConnection finConn = (HttpURLConnection) finUrl.openConnection();
            finConn.setRequestMethod("POST");
            finConn.setDoOutput(true);
            finConn.setRequestProperty("Content-Type", "application/json");
            byte[] finBytes = new JSONObject().put("upload_id", uploadId).toString().getBytes(StandardCharsets.UTF_8);
            finConn.setFixedLengthStreamingMode(finBytes.length);
            try (OutputStream os = finConn.getOutputStream()) {
                os.write(finBytes);
            }
            int fcode = finConn.getResponseCode();
            finConn.disconnect();
            if (fcode == 200) {
                double sec = Math.max(0.05, (System.currentTimeMillis() - t0) / 1000.0);
                double mbps = (size / (1024.0 * 1024.0)) / sec;
                runOnUiThread(() -> Toast.makeText(this, String.format("Turbo Sent %s (%.1f MB/s)", name, mbps), Toast.LENGTH_SHORT).show());
                return true;
            }
        } catch (Throwable ignored) {
            showUploadUi(false, "", 0);
        }
        return false;
    }

    private void showUploadUi(boolean visible, String label, int pct) {
        runOnUiThread(() -> {
            if (transferOverlayCard != null) {
                transferOverlayCard.setVisibility(visible ? View.VISIBLE : View.GONE);
            }
            if (uploadProgressBar != null) {
                uploadProgressBar.setProgress(Math.max(0, Math.min(100, pct)));
            }
            if (uploadTelemetryTxt != null && visible) {
                uploadTelemetryTxt.setText(label);
            }
        });
    }

    private void sendText() {
        String txt = textBeamInput.getText().toString().trim();
        if (txt.isEmpty()) return;
        if (!isPcConnected()) {
            Toast.makeText(this, "PC not connected yet", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            JSONObject obj = new JSONObject();
            obj.put("kind", "text");
            obj.put("text", txt);
            sendToActivePc(obj);
            if (recentClipChip1 != null && recentClipChip2 != null) {
                Object prevTag = recentClipChip1.getTag();
                if (prevTag instanceof String && !((String) prevTag).isEmpty()) {
                    recentClipChip2.setText((String) prevTag);
                    recentClipChip2.setTag(prevTag);
                }
                recentClipChip1.setText(txt);
                recentClipChip1.setTag(txt);
            }
            textBeamInput.setText("");
            vibratePulse();
            Toast.makeText(this, "Copied to PC clipboard", Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {}
    }

    private void renderCard() {
        if (heroMetricLink != null) {
            heroMetricLink.setText(isPcConnected() ? "Linked" : "Scan");
        }
        if (deck.isEmpty()) {
            if (heroMetricDeck != null) heroMetricDeck.setText("0");
            if (heroMetricSize != null) heroMetricSize.setText("--");
            if (emptyHint != null && emptyHint.getParent() instanceof View) {
                ((View) emptyHint.getParent()).setVisibility(View.VISIBLE);
            }
            emptyHint.setVisibility(View.VISIBLE);
            cardContainer.setVisibility(View.GONE);
            return;
        }
        if (emptyHint != null && emptyHint.getParent() instanceof View) {
            ((View) emptyHint.getParent()).setVisibility(View.GONE);
        }
        emptyHint.setVisibility(View.GONE);
        cardContainer.setVisibility(View.VISIBLE);

        Uri uri = deck.get(currentIdx);
        String name = queryFileName(uri);
        long sz = queryFileSize(uri);
        String szTxt = sz > 1024 * 1024 ? String.format("%.1fM", sz / (1024f * 1024f)) : Math.max(1L, sz / 1024) + "K";
        if (heroMetricDeck != null) heroMetricDeck.setText((currentIdx + 1) + "/" + deck.size());
        if (heroMetricSize != null) heroMetricSize.setText(szTxt);
        previewLabel.setText(name + "  •  " + szTxt);

        String mime = getContentResolver().getType(uri);
        if (mime != null && mime.startsWith("image/")) {
            ioPool.execute(() -> {
                try (InputStream is = getContentResolver().openInputStream(uri)) {
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inSampleSize = 2;
                    Bitmap bmp = BitmapFactory.decodeStream(is, null, opts);
                    runOnUiThread(() -> previewImage.setImageBitmap(bmp));
                } catch (Throwable ignored) {}
            });
        } else if (mime != null && mime.startsWith("video/")) {
            previewImage.setImageResource(android.R.drawable.ic_media_play);
            ioPool.execute(() -> {
                MediaMetadataRetriever mmr = new MediaMetadataRetriever();
                try {
                    mmr.setDataSource(this, uri);
                    Bitmap frame = mmr.getFrameAtTime(0);
                    if (frame != null) runOnUiThread(() -> previewImage.setImageBitmap(frame));
                } catch (Throwable ignored) {
                } finally {
                    try { mmr.release(); } catch (Throwable ignored) {}
                }
            });
        } else {
            previewImage.setImageResource(android.R.drawable.ic_menu_upload);
        }
    }

    private void pickFiles() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(intent, REQ_PICK_FILES);
    }

    private void toggleScreenCast() {
        if (ScreenCastService.isRunning) {
            stopService(new Intent(this, ScreenCastService.class));
            updateScreenCastUi();
            return;
        }
        if (connectedHost.isEmpty()) {
            Toast.makeText(this, "Searching PC on Wi-Fi — try again in 2s", Toast.LENGTH_SHORT).show();
            scanSubnetAsync();
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF_PERM);
            return;
        }
        requestMediaProjection();
    }

    private void requestMediaProjection() {
        MediaProjectionManager mgr = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                startActivityForResult(
                        mgr.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()),
                        REQ_SCREEN_CAST
                );
                return;
            } catch (Throwable ignored) {}
        }
        startActivityForResult(mgr.createScreenCaptureIntent(), REQ_SCREEN_CAST);
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        if (req == REQ_NOTIF_PERM) requestMediaProjection();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_PICK_FILES && res == RESULT_OK && data != null) {
            int start = deck.size();
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) deck.add(clip.getItemAt(i).getUri());
            } else if (data.getData() != null) {
                deck.add(data.getData());
            }
            if (deck.size() > start) {
                currentIdx = start;
                switchTab(0);
                animateCardSwitch(1);
                Toast.makeText(this, "Swipe UP to beam to PC", Toast.LENGTH_SHORT).show();
            }
        } else if (req == REQ_SCREEN_CAST && res == RESULT_OK && data != null) {
            Intent svc = new Intent(this, ScreenCastService.class);
            svc.putExtra(ScreenCastService.EXTRA_CODE, res);
            svc.putExtra(ScreenCastService.EXTRA_DATA, data);
            svc.putExtra(ScreenCastService.EXTRA_HOST, connectedHost);
            svc.putExtra(ScreenCastService.EXTRA_PORT, connectedPort);
            svc.putExtra(ScreenCastService.EXTRA_HD, hdMode);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc);
            else startService(svc);
            broadcastOrb.setLive(true);
            liveCastBanner.setVisibility(View.VISIBLE);
            btnScreenCast.setText("Stop Live Cast");
        } else if (req == REQ_INSTALL_UNKNOWN) {
            if (pendingUpdateApk != null && pendingUpdateApk.isFile()) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || getPackageManager().canRequestPackageInstalls()) {
                    triggerApkInstall(pendingUpdateApk);
                } else {
                    Toast.makeText(this, "Enable 'Allow from this source' to auto-update", Toast.LENGTH_LONG).show();
                }
            }
        }
    }

    private void updateScreenCastUi() {
        boolean running = ScreenCastService.isRunning;
        broadcastOrb.setLive(running);
        liveCastBanner.setVisibility(running ? View.VISIBLE : View.GONE);
        btnScreenCast.setText(running ? "Stop Live Cast" : "Start Live Cast");
    }

    private void handleIncomingIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        int start = deck.size();
        if (Intent.ACTION_SEND.equals(action)) {
            Uri u = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) deck.add(u);
            String txt = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (txt != null && textBeamInput != null) {
                textBeamInput.setText(txt);
                switchTab(3);
            }
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> uris = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (uris != null) deck.addAll(uris);
        }
        if (deck.size() > start) {
            currentIdx = start;
            switchTab(0);
            renderCard();
        }
    }

    private void startUdpDiscovery() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                multicastLock = wm.createMulticastLock("SwipeCastDiscovery");
                multicastLock.setReferenceCounted(false);
                multicastLock.acquire();
            }
        } catch (Throwable ignored) {}

        ioPool.execute(() -> {
            try (DatagramSocket sock = new DatagramSocket(8898)) {
                sock.setBroadcast(true);
                byte[] buf = new byte[1024];
                while (alive) {
                    DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                    sock.receive(pkt);
                    String raw = new String(pkt.getData(), 0, pkt.getLength());
                    JSONObject obj = new JSONObject(raw);
                    if ("SwipeCastPro".equals(obj.optString("app"))) {
                        String ip = obj.optString("ip");
                        int port = obj.optInt("port", 8899);
                        String host = obj.optString("host", "PC");
                        String mac = obj.optString("mac", "");
                        if (!mac.isEmpty() && !mac.equals(pcMac)) {
                            pcMac = mac;
                            getSharedPreferences("swipecast", MODE_PRIVATE).edit().putString("mac", mac).apply();
                        }
                        if (!ip.isEmpty() && (!ip.equals(connectedHost) || port != connectedPort || wsClient == null || !wsClient.isOpen())) {
                            runOnUiThread(() -> {
                                pcName = host;
                                connectWebSocket(ip, port);
                            });
                        }
                    }
                }
            } catch (Throwable ignored) {}
        });
    }

    private void scanSubnetAsync() {
        if (!scanningSubnet.compareAndSet(false, true)) return;
        ioPool.execute(() -> {
            try {
                List<String> localIps = ZeroInstallHost.getLocalIpv4Addresses();
                if (localIps.isEmpty()) return;

                List<String> prefixes = new ArrayList<>();
                for (String lip : localIps) {
                    int lastDot = lip.lastIndexOf('.');
                    if (lastDot > 0) {
                        String pref = lip.substring(0, lastDot + 1);
                        if (!prefixes.contains(pref)) prefixes.add(pref);
                    }
                }
                if (prefixes.isEmpty()) return;

                int[] ports = (connectedPort != 8899) ? new int[]{connectedPort, 8899} : new int[]{8899};
                ExecutorService probePool = Executors.newFixedThreadPool(36);
                AtomicBoolean found = new AtomicBoolean(false);

                for (String prefix : prefixes) {
                    for (int p : ports) {
                        for (int host = 1; host <= 254; host++) {
                            final String candidate = prefix + host;
                            final int port = p;
                            probePool.execute(() -> {
                                if (found.get() || !alive) return;
                                try {
                                    HttpURLConnection conn = (HttpURLConnection) new URL("http://" + candidate + ":" + port + "/api/health").openConnection();
                                    conn.setConnectTimeout(260);
                                    conn.setReadTimeout(260);
                                    if (conn.getResponseCode() == 200) {
                                        InputStream is = conn.getInputStream();
                                        byte[] buf = new byte[512];
                                        int n = is.read(buf);
                                        if (n > 0) {
                                            JSONObject o = new JSONObject(new String(buf, 0, n));
                                            if (o.optBoolean("ok", false) && found.compareAndSet(false, true)) {
                                                String hName = o.optString("host", "PC");
                                                String mac = o.optString("mac", "");
                                                runOnUiThread(() -> {
                                                    pcName = hName;
                                                    if (!mac.isEmpty()) {
                                                        pcMac = mac;
                                                        getSharedPreferences("swipecast", MODE_PRIVATE).edit().putString("mac", mac).apply();
                                                    }
                                                    connectWebSocket(candidate, port);
                                                });
                                            }
                                        }
                                    }
                                    conn.disconnect();
                                } catch (Throwable ignored) {}
                            });
                        }
                    }
                }
                probePool.shutdown();
                probePool.awaitTermination(3, java.util.concurrent.TimeUnit.SECONDS);
            } catch (Throwable ignored) {
            } finally {
                scanningSubnet.set(false);
            }
        });
    }

    private synchronized void connectWebSocket(String ip, int port) {
        String target = ip + ":" + port;
        long now = System.currentTimeMillis();
        if (wsClient != null && !wsClient.isClosed() && target.equals(connectedHost + ":" + connectedPort)) {
            if (wsClient.isOpen() || (target.equals(connectingTarget) && (now - lastConnectAttemptMs) < 4800L)) {
                return;
            }
        }
        connectedHost = ip;
        connectedPort = port;
        connectingTarget = target;
        lastConnectAttemptMs = now;
        try { udpMouseAddr = InetAddress.getByName(ip); } catch (Throwable ignored) {}
        getSharedPreferences("swipecast", MODE_PRIVATE).edit()
                .putString("host", ip).putInt("port", port).apply();

        SimpleWsClient oldWs = wsClient;
        wsClient = null;
        if (oldWs != null) oldWs.close();

        final SimpleWsClient[] holder = new SimpleWsClient[1];
        SimpleWsClient nextWs = new SimpleWsClient(ip, port, "/ws?cid=" + clientId, new SimpleWsClient.Listener() {
            @Override
            public void onOpen() {
                if (wsClient != holder[0]) return;
                runOnUiThread(() -> setStatusPillState("● " + pcName, "#0F332B", "#09211C", "#10B981", "#6EE7B7"));
                checkApkUpdateAsync(false);
            }

            @Override
            public void onTextMessage(String text) {
                if (wsClient != holder[0]) return;
                try {
                    JSONObject m = new JSONObject(text);
                    String tp = m.optString("type");
                    if ("ack".equals(tp)) {
                        runOnUiThread(() -> Toast.makeText(MainActivity.this, "Beamed to PC", Toast.LENGTH_SHORT).show());
                    } else if ("pong".equals(tp)) {
                        long sentAt = m.optLong("t", 0L);
                        if (sentAt > 0L) {
                            lastPingMs = Math.max(1L, System.currentTimeMillis() - sentAt);
                            if (!pcTransferActive) {
                                runOnUiThread(() -> setStatusPillState("● " + lastPingMs + "ms", "#0F332B", "#09211C", "#10B981", "#6EE7B7"));
                            }
                        }
                    } else if ("pc_file".equals(m.optString("kind"))) {
                        String token = m.optString("token", "");
                        if (!token.isEmpty()) {
                            synchronized (seenPcTokens) {
                                if (!seenPcTokens.add(token)) return;
                                if (seenPcTokens.size() > 200) {
                                    String first = seenPcTokens.iterator().next();
                                    seenPcTokens.remove(first);
                                }
                            }
                        }
                        String rawUrl = m.optString("url", "");
                        String url = (!token.isEmpty() && connectedHost != null && !connectedHost.isEmpty())
                                ? ("http://" + connectedHost + ":" + connectedPort + "/api/pc_file/" + token)
                                : rawUrl;
                        String fname = m.optString("filename", "pc_file.bin");
                        long fsize = m.optLong("size", 0L);
                        if (!url.isEmpty()) {
                            pcDownloadPool.execute(() -> downloadFileFromPc(url, fname, fsize));
                        }
                    }
                } catch (Throwable ignored) {}
            }

            @Override
            public void onBinaryMessage(byte[] data) {
                if (wsClient != holder[0]) return;
                onPcScreenFrameReceived(data);
            }

            @Override public void onClosed() { if (wsClient == holder[0]) markDisconnected(); }
            @Override public void onError(String err) { if (wsClient == holder[0]) markDisconnected(); }
        });
        holder[0] = nextWs;
        wsClient = nextWs;
        nextWs.connectAsync();
    }

    private void downloadFileFromPc(String urlStr, String filename, long size) {
        ContentResolver cr = getContentResolver();
        Uri outUri = null;
        File fallbackFile = null;
        try {
            runOnUiThread(() -> Toast.makeText(this, "Receiving from PC: " + filename, Toast.LENGTH_SHORT).show());
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Downloads.DISPLAY_NAME, filename);
                cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/SwipeCast");
                cv.put(MediaStore.Downloads.IS_PENDING, 1);
                outUri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            } else {
                File dir = new File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "SwipeCast");
                if (!dir.exists()) dir.mkdirs();
                fallbackFile = new File(dir, System.currentTimeMillis() + "_" + filename);
            }

            pcTransferActive = true;
            showUploadUi(true, "PC -> Phone: " + filename + " (0%)", 0);
            runOnUiThread(() -> setStatusPillState("⬇ Receiving...", "#14223A", "#0D1526", "#38BDF8", "#7DD3FC"));
            long t0 = System.currentTimeMillis();
            boolean ok = false;

            if (outUri != null) {
                // Direct sequential stream avoids Android MediaStore FUSE random-offset freezes on 2-3+ GB files
                ok = downloadSingleStream(cr, outUri, null, urlStr, filename, size, t0);
                if (ok) {
                    ContentValues doneCv = new ContentValues();
                    doneCv.put(MediaStore.Downloads.IS_PENDING, 0);
                    cr.update(outUri, doneCv, null, null);
                } else {
                    try { cr.delete(outUri, null, null); } catch (Throwable ignored) {}
                }
            } else if (fallbackFile != null) {
                ok = downloadSingleStream(cr, null, fallbackFile, urlStr, filename, size, t0);
            }

            pcTransferActive = false;
            showUploadUi(false, "", 0);
            if (ok) {
                long ms = Math.max(1L, System.currentTimeMillis() - t0);
                double mbps = (Math.max(1L, size) / (1024.0 * 1024.0)) / (ms / 1000.0);
                String msg = ms < 1000
                        ? "Saved to Downloads/SwipeCast: " + filename + " (" + ms + "ms)"
                        : String.format("Saved %s (%.1f MB/s)", filename, mbps);
                runOnUiThread(() -> {
                    vibratePulse();
                    setStatusPillState("● " + pcName, "#0F332B", "#09211C", "#10B981", "#6EE7B7");
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                });
            } else {
                runOnUiThread(() -> {
                    setStatusPillState("● " + pcName, "#0F332B", "#09211C", "#10B981", "#6EE7B7");
                    Toast.makeText(this, "PC->Phone failed: " + filename, Toast.LENGTH_LONG).show();
                });
            }
        } catch (Throwable t) {
            pcTransferActive = false;
            showUploadUi(false, "", 0);
            if (outUri != null) {
                try { cr.delete(outUri, null, null); } catch (Throwable ignored) {}
            }
            runOnUiThread(() -> Toast.makeText(this, "Receive error: " + t.getMessage(), Toast.LENGTH_LONG).show());
        }
    }

    private boolean downloadSingleStream(ContentResolver cr, Uri outUri, File fallbackFile,
                                         String urlStr, String filename, long size, long t0) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(urlStr).openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(30000);
            int code = c.getResponseCode();
            if (code != 200 && code != 206) {
                return false;
            }
            long expectedSize = size > 0 ? size : c.getContentLengthLong();
            long got = 0L;
            long lastUi = 0L;
            int lastPct = 0;
            try (InputStream is = c.getInputStream();
                 OutputStream rawOs = outUri != null ? cr.openOutputStream(outUri, "w") : new FileOutputStream(fallbackFile)) {
                if (rawOs == null) return false;
                try (java.io.BufferedOutputStream bos = new java.io.BufferedOutputStream(rawOs, 2 * 1024 * 1024)) {
                    byte[] buf = new byte[2 * 1024 * 1024];
                    int n;
                    while ((n = is.read(buf)) != -1) {
                        bos.write(buf, 0, n);
                        got += n;
                        if (expectedSize > 2L * 1024 * 1024) {
                            long now = System.currentTimeMillis();
                            if (now - lastUi >= 250) {
                                lastUi = now;
                                double sec = Math.max(0.05, (now - t0) / 1000.0);
                                double mbps = (got / (1024.0 * 1024.0)) / sec;
                                int pct = expectedSize > 0 ? (int) Math.min(100, (got * 100L) / expectedSize) : 0;
                                if (pct > lastPct) lastPct = pct;
                                showUploadUi(true, String.format("⚡ %d%% • %.1f MB/s • %s", lastPct, mbps, filename), lastPct);
                            }
                        }
                    }
                    bos.flush();
                }
            }
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private void markDisconnected() {
        wsClient = null;
        runOnUiThread(() -> {
            if (zeroInstallHost != null && zeroInstallHost.hasClient()) {
                setStatusPillState("● " + zeroInstallHost.getConnectedPcName(), "#0F332B", "#09211C", "#10B981", "#6EE7B7");
            } else {
                setStatusPillState("Scanning...", "#171A24", "#10131B", "#3B3122", "#FBBF24");
            }
        });
    }

    private long queryFileSize(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.SIZE);
                if (idx >= 0) return c.getLong(idx);
            }
        } catch (Throwable ignored) {}
        return 0L;
    }

    private String queryFileName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) return c.getString(idx);
            }
        } catch (Throwable ignored) {}
        return "file_" + System.currentTimeMillis();
    }

    private void vibratePulse() {
        try {
            Vibrator vib = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (vib != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vib.vibrate(VibrationEffect.createOneShot(32, VibrationEffect.DEFAULT_AMPLITUDE));
                } else {
                    vib.vibrate(32);
                }
            }
        } catch (Throwable ignored) {}
    }

    private void clipRounded(View v, final int radiusPx) {
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radiusPx);
            }
        });
        v.setClipToOutline(true);
    }

    private void attachPressSpring(View v) {
        v.setOnTouchListener((view, ev) -> {
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                view.animate().scaleX(0.95f).scaleY(0.95f).setDuration(80).start();
            } else if (ev.getActionMasked() == MotionEvent.ACTION_UP || ev.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                view.animate().scaleX(1f).scaleY(1f).setDuration(150).setInterpolator(new OvershootInterpolator()).start();
            }
            return false;
        });
    }

    private Button makeButton(String label, String cStart, String cEnd, String strokeHex, int radiusDp) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Color.parseColor("#F8FAFC"));
        b.setTextSize(12.5f);
        b.setLetterSpacing(0.02f);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setPadding(dp(15), dp(11), dp(15), dp(11));
        b.setStateListAnimator(null);
        b.setElevation(dp(4));
        Drawable base = new LiquidGlassDrawable(
                Color.parseColor(cStart),
                Color.parseColor(cEnd),
                Color.parseColor(strokeHex),
                dp(Math.max(radiusDp, 16)),
                getResources().getDisplayMetrics().density
        );
        RippleDrawable ripple = new RippleDrawable(ColorStateList.valueOf(Color.argb(72, 255, 255, 255)), base, null);
        b.setBackground(ripple);
        attachPressSpring(b);
        return b;
    }

    private static class LiquidGlassDrawable extends Drawable {
        private final int cStart;
        private final int cEnd;
        private final int accentStroke;
        private final float radius;
        private final float density;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF outerRect = new RectF();
        private final RectF pillRect = new RectF();
        private final RectF sheenRect = new RectF();

        LiquidGlassDrawable(int cStart, int cEnd, int accentStroke, float radius, float density) {
            this.cStart = cStart;
            this.cEnd = cEnd;
            this.accentStroke = accentStroke;
            this.radius = radius;
            this.density = density;
        }

        private int withAlpha(int col, int alpha) {
            return Color.argb(alpha, Color.red(col), Color.green(col), Color.blue(col));
        }

        @Override
        public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;

            float pad = 1.5f * density;
            outerRect.set(b.left, b.top, b.right, b.bottom);
            pillRect.set(b.left + pad, b.top + pad, b.right - pad, b.bottom - pad * 1.4f);
            float r = Math.min(radius, pillRect.height() * 0.5f);

            // 1. Colored caustic underglow halo (bottom refraction)
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(new RadialGradient(
                    pillRect.centerX(), pillRect.bottom,
                    Math.max(pillRect.width() * 0.65f, 12f),
                    new int[]{withAlpha(cStart, 115), withAlpha(accentStroke, 45), Color.TRANSPARENT},
                    new float[]{0f, 0.55f, 1f},
                    Shader.TileMode.CLAMP
            ));
            canvas.drawRoundRect(outerRect, r + pad, r + pad, paint);

            // 2. Deep glossy 3D obsidian core blended with smoky bronze-lavender glass tint
            int darkTop = Color.argb(232,
                    Math.min(255, (Color.red(cStart) * 42 + 32 * 58) / 100),
                    Math.min(255, (Color.green(cStart) * 42 + 30 * 58) / 100),
                    Math.min(255, (Color.blue(cStart) * 42 + 36 * 58) / 100));
            int darkBot = Color.argb(242,
                    Math.min(255, (Color.red(cEnd) * 45 + 18 * 55) / 100),
                    Math.min(255, (Color.green(cEnd) * 45 + 17 * 55) / 100),
                    Math.min(255, (Color.blue(cEnd) * 45 + 22 * 55) / 100));
            paint.setShader(new LinearGradient(
                    pillRect.left, pillRect.top, pillRect.left, pillRect.bottom,
                    new int[]{darkTop, darkBot}, null, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(pillRect, r, r, paint);

            // 3. Internal bottom chromatic caustic bounce
            paint.setShader(new LinearGradient(
                    pillRect.left, pillRect.centerY(), pillRect.right, pillRect.bottom,
                    new int[]{withAlpha(cStart, 10), withAlpha(cStart, 88), withAlpha(cEnd, 96)},
                    new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(pillRect, r, r, paint);

            // 4. Crisp top white specular meniscus arc
            float inset = 2.2f * density;
            sheenRect.set(pillRect.left + inset, pillRect.top + 1.2f * density,
                    pillRect.right - inset, pillRect.top + pillRect.height() * 0.46f);
            float sr = Math.max(2f, r - inset);
            paint.setShader(new LinearGradient(
                    sheenRect.left, sheenRect.top, sheenRect.left, sheenRect.bottom,
                    new int[]{Color.argb(122, 255, 255, 255), Color.argb(16, 255, 255, 255), Color.TRANSPARENT},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(sheenRect, sr, sr, paint);

            // 5. Refractive glass rim border (top bright white -> bottom accent tint)
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.25f * density);
            paint.setShader(new LinearGradient(
                    pillRect.left, pillRect.top, pillRect.right, pillRect.bottom,
                    new int[]{Color.argb(185, 255, 255, 255), withAlpha(accentStroke, 175), withAlpha(cStart, 210)},
                    new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(pillRect, r, r, paint);
            paint.setShader(null);
            paint.setStyle(Paint.Style.FILL);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter colorFilter) { paint.setColorFilter(colorFilter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private GradientDrawable surfaceCard(String c1, String c2, String strokeHex, int radiusDp) {
        int col1 = Color.parseColor(c1);
        int col2 = Color.parseColor(c2);
        int strokeCol = Color.parseColor(strokeHex);
        // Frosted dark glass translucency while preserving accent cards
        int a1 = Math.min(235, Color.alpha(col1));
        int a2 = Math.min(230, Color.alpha(col2));
        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{
                        Color.argb(a1, Color.red(col1), Color.green(col1), Color.blue(col1)),
                        Color.argb(a2, Color.red(col2), Color.green(col2), Color.blue(col2))
                }
        );
        gd.setStroke(dp(1), Color.argb(Math.max(85, Color.alpha(strokeCol)),
                Math.min(255, Color.red(strokeCol) + 32),
                Math.min(255, Color.green(strokeCol) + 32),
                Math.min(255, Color.blue(strokeCol) + 32)));
        gd.setCornerRadius(dp(radiusDp));
        return gd;
    }

    private LinearLayout.LayoutParams weightLp(float w, int leftDp, int rightDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
        lp.leftMargin = dp(leftDp);
        lp.rightMargin = dp(rightDp);
        return lp;
    }

    private LinearLayout.LayoutParams rowMargins(int topDp, int bottomDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        lp.bottomMargin = dp(bottomDp);
        return lp;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDestroy() {
        alive = false;
        if (pcMonitorOn) setPcMonitorEnabled(false);
        mainHandler.removeCallbacks(statusTicker);
        try { unregisterReceiver(castReceiver); } catch (Throwable ignored) {}
        try { if (multicastLock != null && multicastLock.isHeld()) multicastLock.release(); } catch (Throwable ignored) {}
        try { if (zeroInstallHost != null) zeroInstallHost.stop(); } catch (Throwable ignored) {}
        try { if (udpMouseSock != null) udpMouseSock.close(); } catch (Throwable ignored) {}
        ioPool.shutdownNow();
        pcDownloadPool.shutdownNow();
        udpPool.shutdownNow();
        frameDecodePool.shutdownNow();
        super.onDestroy();
    }

    private void togglePcMonitor() {
        setPcMonitorEnabled(!pcMonitorOn);
    }

    private void setPcMonitorEnabled(boolean on) {
        if (on && !isPcConnected()) {
            Toast.makeText(this, "Connect to PC first (Wi-Fi or Zero-Install)", Toast.LENGTH_SHORT).show();
            return;
        }
        pcMonitorOn = on;
        pcFpsWindowStart = System.currentTimeMillis();
        pcFpsFrames = 0;
        pcLastFps = 0;
        try {
            JSONObject obj = new JSONObject();
            obj.put("kind", "pc_screen");
            obj.put("enabled", on);
            obj.put("hd", hdMode);
            sendToActivePc(obj);
        } catch (Throwable ignored) {}

        runOnUiThread(() -> {
            if (pcMonitorBox != null) pcMonitorBox.setVisibility(on ? View.VISIBLE : View.GONE);
            if (broadcastOrb != null) broadcastOrb.setVisibility(on ? View.GONE : View.VISIBLE);
            if (pcMonitorPadImg != null) pcMonitorPadImg.setVisibility(on ? View.VISIBLE : View.GONE);
            if (btnPadPcFs != null) btnPadPcFs.setVisibility(on ? View.VISIBLE : View.GONE);
            if (btnWatchPcCast != null) {
                btnWatchPcCast.setText(on ? "🟢 PC Monitor: ON  (Tap to Stop)" : "🖥️ Watch PC Monitor: OFF");
                btnWatchPcCast.setBackground(surfaceCard(
                        on ? "#0E2B23" : "#141B2D",
                        on ? "#081C17" : "#0D121F",
                        on ? "#10B981" : "#334155", 14));
                btnWatchPcCast.setTextColor(Color.parseColor(on ? "#6EE7B7" : "#E2E8F0"));
            }
            if (btnWatchPcPad != null) {
                btnWatchPcPad.setText(on ? "🟢 Live PC View: ON" : "👁️ Live PC View: OFF");
                btnWatchPcPad.setBackground(surfaceCard(
                        on ? "#0E2B23" : "#141B2D",
                        on ? "#081C17" : "#0D121F",
                        on ? "#10B981" : "#334155", 12));
                btnWatchPcPad.setTextColor(Color.parseColor(on ? "#6EE7B7" : "#E2E8F0"));
            }
            if (!on) {
                latestPcFrame.set(null);
                if (pcFpsTxt != null) pcFpsTxt.setText("● PC MONITOR OFF");
                if (pcFsStatusTxt != null) pcFsStatusTxt.setText("● PC MONITOR OFF");
            } else {
                if (pcFpsTxt != null) pcFpsTxt.setText("● PC MONITOR LIVE  •  loading...");
            }
        });
    }

    private void onPcScreenFrameReceived(byte[] jpeg) {
        if (!pcMonitorOn || jpeg == null || jpeg.length < 32) return;
        latestPcFrame.set(jpeg);
        if (!pcDecodeScheduled.compareAndSet(false, true)) return;
        try {
            frameDecodePool.execute(() -> {
                try {
                    while (pcMonitorOn && alive) {
                        byte[] frame = latestPcFrame.getAndSet(null);
                        if (frame == null) break;
                        BitmapFactory.Options bounds = new BitmapFactory.Options();
                        bounds.inJustDecodeBounds = true;
                        BitmapFactory.decodeByteArray(frame, 0, frame.length, bounds);
                        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) continue;

                        long dimKey = (((long) bounds.outWidth) << 16) | (bounds.outHeight & 0xFFFFL);
                        Bitmap[] ring = pcFrameRings.get(dimKey);
                        if (ring == null) {
                            ring = new Bitmap[3];
                            pcFrameRings.put(dimKey, ring);
                        }
                        Integer idxObj = pcFrameRingIdxMap.get(dimKey);
                        int slot = (idxObj == null) ? 0 : idxObj;

                        BitmapFactory.Options opts = new BitmapFactory.Options();
                        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                        opts.inMutable = true;
                        Bitmap reuse = ring[slot];
                        if (reuse != null && !reuse.isRecycled()) {
                            opts.inBitmap = reuse;
                        }
                        Bitmap bmp = null;
                        try {
                            bmp = BitmapFactory.decodeByteArray(frame, 0, frame.length, opts);
                        } catch (IllegalArgumentException mismatch) {
                            opts.inBitmap = null;
                            bmp = BitmapFactory.decodeByteArray(frame, 0, frame.length, opts);
                        }
                        if (bmp == null) continue;
                        ring[slot] = bmp;
                        pcFrameRingIdxMap.put(dimKey, (slot + 1) % 3);

                        final Bitmap frameBmp = bmp;
                        if (pcMonitorCastImg != null && activeTab == 1) pcMonitorCastImg.setFrame(frameBmp);
                        if (pcMonitorPadImg != null && activeTab == 2) pcMonitorPadImg.setFrame(frameBmp);
                        if (pcMonitorFsImg != null) pcMonitorFsImg.setFrame(frameBmp);

                        long now = System.currentTimeMillis();
                        pcFpsFrames++;
                        if (pcFpsWindowStart == 0L) pcFpsWindowStart = now;
                        if (now - pcFpsWindowStart >= 1000L) {
                            pcLastFps = (int) Math.round(pcFpsFrames * 1000.0 / Math.max(1L, now - pcFpsWindowStart));
                            pcFpsFrames = 0;
                            pcFpsWindowStart = now;
                            final int fpsShow = pcLastFps;
                            final String label = "● LIVE PC (" + frameBmp.getWidth() + "×" + frameBmp.getHeight() + ") • " + fpsShow + " FPS";
                            mainHandler.post(() -> {
                                if (!pcMonitorOn) return;
                                if (pcFpsTxt != null) pcFpsTxt.setText(label);
                                if (pcFsStatusTxt != null) pcFsStatusTxt.setText(label);
                            });
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    pcDecodeScheduled.set(false);
                    if (pcMonitorOn && latestPcFrame.get() != null) {
                        onPcScreenFrameReceived(latestPcFrame.get());
                    }
                }
            });
        } catch (Throwable ignored) {
            pcDecodeScheduled.set(false);
        }
    }

    private void openFullscreenPcMonitor() {
        if (!pcMonitorOn) setPcMonitorEnabled(true);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);

        // Hide any open mobile soft keyboard cleanly so full landscape view is completely clear
        try {
            View cur = getCurrentFocus();
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null && cur != null) imm.hideSoftInputFromWindow(cur.getWindowToken(), 0);
        } catch (Throwable ignored) {}

        Dialog dlg = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        Window win = dlg.getWindow();
        if (win != null) {
            win.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                WindowManager.LayoutParams wlp = win.getAttributes();
                wlp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                win.setAttributes(wlp);
            }
            win.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        pcMonitorFsImg = new LiveScreenView(this);
        pcMonitorFsImg.setBackgroundColor(Color.BLACK);

        // Pure Direct-Touch & Trackpad Fullscreen Controller (Touch defaults ON so tapping icons clicks directly)
        final float[] fsState = new float[6]; // 0:lastX, 1:lastY, 2:downX, 3:downY, 4:accX, 5:accY
        final long[] fsTimes = new long[3];  // 0:downTime, 1:lastTapMs, 2:doubleTapDrag(0/1)
        final int[] fsPtrs = new int[1];     // 0:maxPtrs
        pcMonitorFsImg.setOnTouchListener((v, ev) -> {
            int act = ev.getActionMasked();
            int ptrs = ev.getPointerCount();
            long now = System.currentTimeMillis();
            if (act == MotionEvent.ACTION_DOWN) {
                fsState[0] = fsState[2] = ev.getX();
                fsState[1] = fsState[3] = ev.getY();
                fsState[4] = 0f;
                fsState[5] = 0f;
                fsTimes[0] = now;
                fsTimes[2] = 0L;
                fsPtrs[0] = 1;
                if (fsDirectTouch) {
                    float[] norm = mapImageNormCoords(pcMonitorFsImg, ev.getX(), ev.getY());
                    if (norm != null) sendAbsMouse("abs_move", norm[0], norm[1]);
                }
                if (!fsDragActive && fsTimes[1] > 0L && (now - fsTimes[1]) < 260L) {
                    sendMouseEvent("left_down", 0, 0, 0, 0);
                    fsTimes[2] = 1L; // double-tap & hold engages drag
                }
            } else if (act == MotionEvent.ACTION_POINTER_DOWN) {
                fsPtrs[0] = Math.max(fsPtrs[0], ptrs);
                if (ptrs >= 2) fsState[1] = (ev.getY(0) + ev.getY(1)) * 0.5f;
            } else if (act == MotionEvent.ACTION_MOVE) {
                if (ptrs == 1 && fsPtrs[0] == 1) {
                    if (fsDirectTouch) {
                        fsState[0] = ev.getX();
                        fsState[1] = ev.getY();
                        if ((now - lastReliableMoveMs) >= 12L) {
                            lastReliableMoveMs = now;
                            float[] norm = mapImageNormCoords(pcMonitorFsImg, ev.getX(), ev.getY());
                            if (norm != null) sendAbsMouse("abs_move", norm[0], norm[1]);
                        }
                    } else {
                        float rawDx = ev.getX() - fsState[0];
                        float rawDy = ev.getY() - fsState[1];
                        fsState[0] = ev.getX();
                        fsState[1] = ev.getY();
                        float spd = (float) Math.hypot(rawDx, rawDy);
                        float gain = 1.65f + Math.min(1.6f, spd * 0.045f);
                        fsState[4] += rawDx * gain;
                        fsState[5] += rawDy * gain;
                        int mx = (int) fsState[4];
                        int my = (int) fsState[5];
                        if (mx != 0 || my != 0) {
                            fsState[4] -= mx;
                            fsState[5] -= my;
                            sendMouseMoveReliable(mx, my);
                        }
                    }
                } else if (ptrs >= 2) {
                    float cy = (ev.getY(0) + ev.getY(1)) * 0.5f;
                    float dy = cy - fsState[1];
                    fsState[1] = cy;
                    int d = Math.round(dy * 2.5f);
                    if (d != 0) sendMouseEvent("scroll", 0, 0, d, 0);
                }
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                boolean wasDrag = (fsTimes[2] == 1L);
                if (wasDrag && !fsDragActive) {
                    sendMouseEvent("left_up", 0, 0, 0, 0);
                }
                long dt = now - fsTimes[0];
                double dist = Math.hypot(ev.getX() - fsState[2], ev.getY() - fsState[3]);
                if (act == MotionEvent.ACTION_UP && dist < dp(16) && dt < 450L) {
                    try { v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP); } catch (Throwable ignored) {}
                    if (fsPtrs[0] >= 2) {
                        if (fsDirectTouch) {
                            float[] norm = mapImageNormCoords(pcMonitorFsImg, ev.getX(), ev.getY());
                            if (norm != null) sendAbsMouse("abs_right_click", norm[0], norm[1]);
                            else sendMouseEvent("right_click", 0, 0, 0, 0);
                        } else {
                            sendMouseEvent("right_click", 0, 0, 0, 0);
                        }
                    } else {
                        if (fsDirectTouch) {
                            float[] norm = mapImageNormCoords(pcMonitorFsImg, ev.getX(), ev.getY());
                            if (norm != null) sendAbsMouse("abs_click", norm[0], norm[1]);
                            else sendMouseEvent("left_click", 0, 0, 0, 0);
                        } else {
                            sendMouseEvent("left_click", 0, 0, 0, 0);
                        }
                        fsTimes[1] = now;
                    }
                }
            }
            return true;
        });
        root.addView(pcMonitorFsImg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Collapsible HUD controls (hidden by default so ZERO overlay/keyboard bars block the full PC view!)
        LinearLayout overlay = new LinearLayout(this);
        overlay.setOrientation(LinearLayout.HORIZONTAL);
        overlay.setGravity(Gravity.CENTER_VERTICAL);
        overlay.setBackground(surfaceCard("#CC0B101C", "#CC070A12", "#6610B981", 16));
        overlay.setPadding(dp(10), dp(4), dp(6), dp(4));
        overlay.setVisibility(View.GONE);

        pcFsStatusTxt = new TextView(this);
        pcFsStatusTxt.setText("● LIVE PC");
        pcFsStatusTxt.setTextColor(Color.parseColor("#6EE7B7"));
        pcFsStatusTxt.setTextSize(11f);
        pcFsStatusTxt.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        overlay.addView(pcFsStatusTxt);

        Button bMode = makeButton(fsDirectTouch ? "🎯 Touch" : "🖱️ Glide", "#1A233A", "#111829", "#38BDF8", 10);
        bMode.setTextSize(11f);
        bMode.setPadding(dp(8), dp(2), dp(8), dp(2));
        bMode.setOnClickListener(v -> {
            fsDirectTouch = !fsDirectTouch;
            bMode.setText(fsDirectTouch ? "🎯 Touch" : "🖱️ Glide");
            Toast.makeText(this, fsDirectTouch
                    ? "Touch ON: Tap directly on icons"
                    : "Glide ON: Trackpad finger slide", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mLp.leftMargin = dp(8);
        overlay.addView(bMode, mLp);

        Button bToggleOff = makeButton("OFF", "#553B1D0A", "#55241005", "#F59E0B", 10);
        bToggleOff.setTextSize(11f);
        bToggleOff.setPadding(dp(8), dp(2), dp(8), dp(2));
        bToggleOff.setOnClickListener(v -> {
            setPcMonitorEnabled(!pcMonitorOn);
            bToggleOff.setText(pcMonitorOn ? "OFF" : "ON");
        });
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.leftMargin = dp(6);
        overlay.addView(bToggleOff, tLp);

        Button bClose = makeButton("✕", "#777F1D1D", "#77450A0A", "#EF4444", 10);
        bClose.setTextSize(11f);
        bClose.setPadding(dp(8), dp(2), dp(8), dp(2));
        bClose.setOnClickListener(v -> dlg.dismiss());
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.leftMargin = dp(6);
        overlay.addView(bClose, cLp);

        LinearLayout botBar = new LinearLayout(this);
        botBar.setOrientation(LinearLayout.HORIZONTAL);
        botBar.setBackground(surfaceCard("#CC0B101C", "#CC070A12", "#443B4E", 14));
        botBar.setPadding(dp(6), dp(4), dp(6), dp(4));
        botBar.setVisibility(View.GONE);
        Button fsLeft = makeButton("Left", "#18233A", "#101829", "#3B82F6", 10);
        Button fsRight = makeButton("Right", "#18233A", "#101829", "#3B82F6", 10);
        Button fsDrag = makeButton("Drag", "#18233A", "#101829", "#475569", 10);
        Button fsKey = makeButton("⌨ Type", "#1E182E", "#130F1F", "#A855F7", 10);
        for (Button fb : new Button[]{fsLeft, fsRight, fsDrag, fsKey}) {
            fb.setTextSize(11f);
            fb.setPadding(dp(10), dp(3), dp(10), dp(3));
        }
        fsLeft.setOnClickListener(v -> sendMouseEvent("left_click", 0, 0, 0, 0));
        fsRight.setOnClickListener(v -> sendMouseEvent("right_click", 0, 0, 0, 0));
        fsDrag.setOnClickListener(v -> {
            fsDragActive = !fsDragActive;
            sendMouseEvent(fsDragActive ? "left_down" : "left_up", 0, 0, 0, 0);
            fsDrag.setText(fsDragActive ? "Drag: ON" : "Drag");
        });
        fsKey.setOnClickListener(v -> {
            EditText et = new EditText(this);
            et.setHint("Type to PC & press Enter...");
            new AlertDialog.Builder(this)
                    .setTitle("Send Text / Key to PC")
                    .setView(et)
                    .setPositiveButton("Send + Enter", (dd, w) -> {
                        String s = et.getText().toString();
                        if (!s.isEmpty()) sendKeyboardAction(s, null, null);
                        sendKeyboardAction(null, "enter", null);
                    })
                    .setNeutralButton("Send Only", (dd, w) -> {
                        String s = et.getText().toString();
                        if (!s.isEmpty()) sendKeyboardAction(s, null, null);
                    })
                    .setNegativeButton("Esc", (dd, w) -> sendKeyboardAction(null, "escape", null))
                    .show();
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.rightMargin = dp(5);
        botBar.addView(fsLeft, blp);
        botBar.addView(fsRight, blp);
        botBar.addView(fsDrag, blp);
        botBar.addView(fsKey);

        // Single unobtrusive corner toggle dot ("☰") to show/hide HUD bars cleanly on demand
        Button hudBtn = makeButton("☰", "#660B101C", "#66070A12", "#446EE7B7", 14);
        hudBtn.setTextSize(12f);
        hudBtn.setTextColor(Color.parseColor("#B0FFFFFF"));
        hudBtn.setPadding(dp(9), dp(3), dp(9), dp(3));

        final Runnable autoHideHud = () -> {
            overlay.setVisibility(View.GONE);
            botBar.setVisibility(View.GONE);
            hudBtn.setVisibility(View.VISIBLE);
        };
        hudBtn.setOnClickListener(v -> {
            overlay.setVisibility(View.VISIBLE);
            botBar.setVisibility(View.VISIBLE);
            hudBtn.setVisibility(View.GONE);
            mainHandler.removeCallbacks(autoHideHud);
            mainHandler.postDelayed(autoHideHud, 4000L);
        });

        FrameLayout.LayoutParams ovLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        ovLp.topMargin = dp(8);
        ovLp.rightMargin = dp(10);
        root.addView(overlay, ovLp);

        FrameLayout.LayoutParams bPos = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        bPos.bottomMargin = dp(10);
        bPos.leftMargin = dp(10);
        root.addView(botBar, bPos);

        FrameLayout.LayoutParams hLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        hLp.topMargin = dp(6);
        hLp.rightMargin = dp(8);
        root.addView(hudBtn, hLp);

        dlg.setOnDismissListener(d -> {
            mainHandler.removeCallbacks(autoHideHud);
            if (fsDragActive) {
                fsDragActive = false;
                sendMouseEvent("left_up", 0, 0, 0, 0);
            }
            pcMonitorFsImg = null;
            pcFsStatusTxt = null;
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        });
        dlg.setContentView(root);
        dlg.show();
    }

    private static float[] mapImageNormCoords(LiveScreenView iv, float vx, float vy) {
        if (iv == null) return null;
        return iv.mapNorm(vx, vy);
    }

    private static final class LiveScreenView extends View {
        private volatile Bitmap frame;
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
        private final android.graphics.RectF dst = new android.graphics.RectF();

        LiveScreenView(Context ctx) {
            super(ctx);
        }

        void setFrame(Bitmap bmp) {
            this.frame = bmp;
            postInvalidate();
        }

        float[] mapNorm(float vx, float vy) {
            Bitmap b = this.frame;
            int vw = getWidth(), vh = getHeight();
            if (b == null || vw <= 0 || vh <= 0 || b.getWidth() <= 0 || b.getHeight() <= 0) return null;
            float dw = b.getWidth(), dh = b.getHeight();
            float scale = Math.min(vw / dw, vh / dh);
            float rw = dw * scale, rh = dh * scale;
            float left = (vw - rw) * 0.5f, top = (vh - rh) * 0.5f;
            return new float[]{
                    Math.max(0f, Math.min(1f, (vx - left) / rw)),
                    Math.max(0f, Math.min(1f, (vy - top) / rh))
            };
        }

        @Override
        protected void onDraw(android.graphics.Canvas canvas) {
            Bitmap b = this.frame;
            if (b == null || b.isRecycled()) return;
            int vw = getWidth(), vh = getHeight();
            if (vw <= 0 || vh <= 0) return;
            float dw = b.getWidth(), dh = b.getHeight();
            if (dw <= 0 || dh <= 0) return;
            float scale = Math.min(vw / dw, vh / dh);
            float rw = dw * scale, rh = dh * scale;
            float left = (vw - rw) * 0.5f, top = (vh - rh) * 0.5f;
            dst.set(left, top, left + rw, top + rh);
            canvas.drawBitmap(b, null, dst, paint);
        }
    }

    private long getLocalVersionCode() {
        try {
            android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) return pi.getLongVersionCode();
            return pi.versionCode;
        } catch (Throwable t) {
            return 1L;
        }
    }

    private void checkApkUpdateAsync(boolean manual) {
        final String host = connectedHost;
        final int port = connectedPort;
        if (host == null || host.isEmpty()) {
            if (manual) runOnUiThread(() -> Toast.makeText(this, "Connect to PC first to check updates", Toast.LENGTH_SHORT).show());
            return;
        }
        ioPool.execute(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL("http://" + host + ":" + port + "/api/apk-info");
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(3000);
                conn.setReadTimeout(3000);
                if (conn.getResponseCode() != 200) return;
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[2048];
                int n;
                try (InputStream is = conn.getInputStream()) {
                    while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
                }
                JSONObject info = new JSONObject(bos.toString("UTF-8"));
                if (!info.optBoolean("available", false)) {
                    if (manual) runOnUiThread(() -> Toast.makeText(this, "APK not found on PC", Toast.LENGTH_SHORT).show());
                    return;
                }
                int remoteCode = info.optInt("version_code", 1);
                String remoteName = info.optString("version_name", "1.0");
                String apkUrl = info.optString("url", "http://" + host + ":" + port + "/SwipeCast.apk");
                long apkSize = info.optLong("size", 0L);
                long localCode = getLocalVersionCode();
                latestUpdateUrl = apkUrl;
                latestUpdateName = remoteName;

                if (remoteCode > localCode) {
                    runOnUiThread(() -> {
                        if (updateBanner != null) {
                            updateBanner.setText("⬆ Update v" + remoteName + " Ready on PC  •  Tap for 1-Tap Update");
                            updateBanner.setVisibility(View.VISIBLE);
                        }
                        if (manual) {
                            downloadAndInstallUpdate(apkUrl, remoteName);
                        } else if (promptedUpdateCode != remoteCode) {
                            promptedUpdateCode = remoteCode;
                            String mbStr = apkSize > 0 ? String.format(" (%.1f MB)", apkSize / (1024.0 * 1024.0)) : "";
                            new AlertDialog.Builder(this)
                                    .setTitle("SwipeCast Update Ready")
                                    .setMessage("PC par naya version v" + remoteName + mbStr + " available hai. Bina QR scan / browser ke direct 1-tap update karein?")
                                    .setPositiveButton("⚡ 1-Tap Update", (d, w) -> downloadAndInstallUpdate(apkUrl, remoteName))
                                    .setNegativeButton("Later", null)
                                    .show();
                        }
                    });
                } else {
                    runOnUiThread(() -> {
                        if (updateBanner != null) updateBanner.setVisibility(View.GONE);
                        if (manual) {
                            new AlertDialog.Builder(this)
                                    .setTitle("Already Up to Date (v" + remoteName + ")")
                                    .setMessage("Latest version already installed hai. Phir bhi PC se fresh APK install karna hai?")
                                    .setPositiveButton("Reinstall APK", (d, w) -> downloadAndInstallUpdate(apkUrl, remoteName))
                                    .setNegativeButton("Close", null)
                                    .show();
                        }
                    });
                }
            } catch (Throwable t) {
                if (manual) runOnUiThread(() -> Toast.makeText(this, "Update check failed: " + t.getMessage(), Toast.LENGTH_SHORT).show());
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private void downloadAndInstallUpdate(String apkUrl, String versionName) {
        if (apkUrl == null || apkUrl.isEmpty()) return;
        LinearLayout lay = new LinearLayout(this);
        lay.setOrientation(LinearLayout.VERTICAL);
        lay.setPadding(dp(20), dp(14), dp(20), dp(14));
        TextView txt = new TextView(this);
        txt.setText("Downloading SwipeCast v" + versionName + "...");
        txt.setTextColor(Color.WHITE);
        txt.setTextSize(13.5f);
        ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(100);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(8));
        pbLp.topMargin = dp(10);
        lay.addView(txt);
        lay.addView(pb, pbLp);

        AlertDialog progDlg = new AlertDialog.Builder(this)
                .setTitle("⚡ 1-Tap Updating...")
                .setView(lay)
                .setCancelable(false)
                .create();
        progDlg.show();

        ioPool.execute(() -> {
            HttpURLConnection conn = null;
            try {
                File dir = new File(getCacheDir(), "updates");
                if (!dir.exists()) dir.mkdirs();
                File outFile = new File(dir, "SwipeCast.apk");
                File tmpFile = new File(dir, "SwipeCast.apk.tmp");
                conn = (HttpURLConnection) new URL(apkUrl).openConnection();
                conn.setConnectTimeout(5000);
                conn.setReadTimeout(15000);
                long total = conn.getContentLengthLong();
                long done = 0L;
                byte[] buf = new byte[32768];
                int n;
                try (InputStream is = conn.getInputStream(); FileOutputStream fos = new FileOutputStream(tmpFile)) {
                    while ((n = is.read(buf)) > 0) {
                        fos.write(buf, 0, n);
                        done += n;
                        if (total > 0) {
                            final int pct = (int) Math.min(100L, (done * 100L) / total);
                            runOnUiThread(() -> {
                                pb.setProgress(pct);
                                txt.setText("Downloading v" + versionName + "  •  " + pct + "%");
                            });
                        }
                    }
                    fos.getFD().sync();
                }
                if (outFile.exists()) outFile.delete();
                if (!tmpFile.renameTo(outFile)) throw new RuntimeException("Rename failed");
                runOnUiThread(() -> {
                    try { progDlg.dismiss(); } catch (Throwable ignored) {}
                    triggerApkInstall(outFile);
                });
            } catch (Throwable t) {
                runOnUiThread(() -> {
                    try { progDlg.dismiss(); } catch (Throwable ignored) {}
                    Toast.makeText(this, "Update download error: " + t.getMessage(), Toast.LENGTH_LONG).show();
                });
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private void triggerApkInstall(File apkFile) {
        try {
            pendingUpdateApk = apkFile;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !getPackageManager().canRequestPackageInstalls()) {
                Toast.makeText(this, "Turn ON 'Allow from this source' -> press Back to auto-install", Toast.LENGTH_LONG).show();
                Intent perm = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName()));
                startActivityForResult(perm, REQ_INSTALL_UNKNOWN);
                return;
            }
            Uri contentUri = Uri.parse("content://" + ApkFileProvider.AUTHORITY + "/" + apkFile.getName());
            Intent install = new Intent(Intent.ACTION_VIEW);
            install.setDataAndType(contentUri, "application/vnd.android.package-archive");
            install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(install);
        } catch (Throwable t) {
            Toast.makeText(this, "Install prompt error: " + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }
}
