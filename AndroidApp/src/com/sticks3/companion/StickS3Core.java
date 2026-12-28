package com.sticks3.companion;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.MutableContextWrapper;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Base64;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Process-wide runtime shared by StickS3BackgroundService and MainActivity.
 * Keeps BLE auto-connect, Voice/Offline-STT pipeline, Wiki search, and AI
 * WebView
 * alive even when the screen is off or MainActivity is closed.
 */
public class StickS3Core implements BleManager.Listener, ShizukuBridge.Listener {
    public static final String PREFS = "sticks3_prefs";
    public static final String KEY_BG_ENABLED = "bg_enabled";
    public static final String KEY_WHITELIST_ENABLED = "whitelist_enabled";
    public static final String KEY_SHIZUKU_MODE = "shizuku_mode";
    public static final String KEY_AUTO_MODE = "auto_mode";
    public static final String KEY_AUTO_PUSH_WEB = "auto_push_web";
    public static final String KEY_SAVE_WEB_FLASH = "save_web_flash";
    public static final String KEY_SAVE_PASTE_FLASH = "save_paste_flash";
    public static final String KEY_VOICE_ROUTE = "voice_route";
    public static final String KEY_KEEP_SCREEN = "keep_screen";
    public static final String KEY_AI_SITE = "ai_site";

    public static final int MAX_DOC_BYTES = 395000;
    private static final long AI_WATCHDOG_MS = 28000L;

    public interface UiBridge {
        void onBleState(String msg, boolean connected);

        void onBattery(int pct, boolean charging);

        void onTopAiStatus(String msg);

        void onRestoreTopConnStatus();

        void onWebInfo(String msg);

        void onVoiceStatus(String msg);

        void onVoiceAudioReady(File wavFile, short[] pcm, int sampleRate, int durationMs);

        void onSearchStatus(String msg);

        void onPasteContent(String title, String body);

        void onQueryText(String query);

        void onTextProgress(int sentBytes, int totalBytes, int pct);

        void onTextSent(boolean ok, String info, boolean refreshDocs);

        void onDocListReceived(long usedBytes, long totalBytes, List<String[]> docs);

        void onSessionInfoUpdated(String summary);

        void onToast(String msg);

        void onWhitelistOrShizukuChanged();
        UsbStickS3 getUsbFallback();

        boolean onOpenWebFileChooser(ValueCallback<Uri[]> cb, WebChromeClient.FileChooserParams params);
    }

    public interface NotificationUpdater {
        void updateNotification(String text, boolean connected);
    }

    private static volatile StickS3Core INSTANCE;

    public static StickS3Core get(Context ctx) {
        if (INSTANCE == null) {
            synchronized (StickS3Core.class) {
                if (INSTANCE == null) {
                    INSTANCE = new StickS3Core(ctx.getApplicationContext());
                }
            }
        }
        return INSTANCE;
    }

    private final Context appCtx;
    private final SharedPreferences prefs;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final PowerManager.WakeLock wakeLock;
    private final HotUpdater hotUpdater;
    private final BleManager ble;

    private JSONObject hotConfig;
    private WebView webView;
    private MutableContextWrapper webViewCtx;
    private FrameLayout attachedHost;
    private UiBridge ui;
    private NotificationUpdater notifUpdater;

    private Uri pendingAutoUploadUri = null;
    private long lastSessionBackupMs = 0L;
    private volatile boolean voiceStreamingActive = false;
    private final AtomicBoolean partialSttBusy = new AtomicBoolean(false);
    private String lastSentCaption = "";
    private String lastGeminiDoneSig = "";
    private long lastGeminiDoneAt = 0L;
    private boolean pendingSaveDocRefresh = false;
    private volatile boolean aiWaitingReply = false;
    private volatile boolean shizukuAutoApplied = false;
    private volatile boolean webPageLoaded = false;
    private Runnable pendingWebAction = null;
    private long pendingWebActionAt = 0L;
    private Runnable pendingWebFallbackTask = null;
    private boolean sttWarmedUp = false;

    // Cached state so MainActivity displays latest info immediately when reopened
    public volatile String lastBleStateMsg = "Chưa kết nối";
    public volatile boolean lastBleConnected = false;
    public volatile int lastBatPct = -1;
    public volatile boolean lastBatCharging = false;
    public volatile String lastAiStatus = "";
    public volatile String lastWebInfo = "Sẵn sàng";
    public volatile String lastVoiceStatus = "Nhấn 2x nút A trên S3 hoặc bấm Thu âm S3";
    public volatile String lastRecognizedQuery = "";
    public volatile File lastWavFile = null;
    public volatile short[] lastPcm = null;
    public volatile int lastSampleRate = 16000;
    public volatile String lastAiTitle = "";
    public volatile String lastAiBody = "";

    private final Runnable aiWatchdog = this::onAiWatchdogTimeout;

    private void onAiWatchdogTimeout() {
        if (aiWaitingReply) {
            aiWaitingReply = false;
            releaseWakeLock();
            String msg = "AI chậm - mở ĐT kiểm tra";
            ble.sendStatus(msg);
            setAiStatus(msg);
            setWebInfo(msg);
            updateNotif(msg);
        }
    }

    private StickS3Core(Context appCtx) {
        this.appCtx = appCtx;
        this.prefs = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.hotUpdater = new HotUpdater(appCtx);
        this.hotConfig = this.hotUpdater.loadConfig();

        PowerManager pm = (PowerManager) appCtx.getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "StickS3:VoiceAI");
            wakeLock.setReferenceCounted(false);
        } else {
            wakeLock = null;
        }

        // Restore raw WebView cookie DB BEFORE creating any WebView or touching
        // CookieManager
        AiSessionCache.restoreDbIfMissingBeforeWebView(appCtx);

        this.ble = new BleManager(appCtx, this);
        ShizukuBridge.addListener(this);
    }

    // =========================================================================
    // Preferences Getters / Setters
    // =========================================================================
    public SharedPreferences getPrefs() {
        return prefs;
    }

    public HotUpdater getHotUpdater() {
        return hotUpdater;
    }

    public JSONObject getHotConfig() {
        return hotConfig;
    }

    public void reloadHotConfig() {
        hotConfig = hotUpdater.loadConfig();
    }

    public BleManager getBle() {
        return ble;
    }

    public boolean isBackgroundEnabled() {
        return prefs.getBoolean(KEY_BG_ENABLED, true);
    }

    public void setBackgroundEnabled(boolean v) {
        prefs.edit().putBoolean(KEY_BG_ENABLED, v).apply();
    }

    public boolean isWhitelistEnabled() {
        return prefs.getBoolean(KEY_WHITELIST_ENABLED, false);
    }

    public void setWhitelistEnabled(boolean v) {
        prefs.edit().putBoolean(KEY_WHITELIST_ENABLED, v).apply();
        if (!v) shizukuAutoApplied = false;
    }

    public boolean isShizukuModeEnabled() {
        return prefs.getBoolean(KEY_SHIZUKU_MODE, false);
    }

    public void setShizukuModeEnabled(boolean v) {
        prefs.edit().putBoolean(KEY_SHIZUKU_MODE, v).apply();
        if (!v) shizukuAutoApplied = false;
    }

    public boolean isAutoModeEnabled() {
        return prefs.getBoolean(KEY_AUTO_MODE, true);
    }

    public void setAutoModeEnabled(boolean v) {
        prefs.edit().putBoolean(KEY_AUTO_MODE, v).apply();
    }

    public boolean isAutoPushWeb() {
        return prefs.getBoolean(KEY_AUTO_PUSH_WEB, true);
    }

    public void setAutoPushWeb(boolean v) {
        prefs.edit().putBoolean(KEY_AUTO_PUSH_WEB, v).apply();
        if (webView != null) {
            webView.evaluateJavascript(
                    "if(window.__sticks3&&window.__sticks3.setAutoPush)window.__sticks3.setAutoPush(" + v + ");",
                    null);
        }
    }

    public boolean isSaveWebToFlash() {
        return prefs.getBoolean(KEY_SAVE_WEB_FLASH, false);
    }

    public void setSaveWebToFlash(boolean v) {
        prefs.edit().putBoolean(KEY_SAVE_WEB_FLASH, v).apply();
    }

    public boolean isSavePasteToFlash() {
        return prefs.getBoolean(KEY_SAVE_PASTE_FLASH, false);
    }

    public void setSavePasteToFlash(boolean v) {
        prefs.edit().putBoolean(KEY_SAVE_PASTE_FLASH, v).apply();
    }

    public int getVoiceRoute() {
        return prefs.getInt(KEY_VOICE_ROUTE, 0);
    }

    public void setVoiceRoute(int v) {
        prefs.edit().putInt(KEY_VOICE_ROUTE, v).apply();
    }

    public int getAiSite() {
        return prefs.getInt(KEY_AI_SITE, 0);
    }

    public void setAiSite(int v) {
        prefs.edit().putInt(KEY_AI_SITE, v).apply();
    }

    public boolean isKeepScreenOn() {
        return prefs.getBoolean(KEY_KEEP_SCREEN, true);
    }

    public void setKeepScreenOn(boolean v) {
        prefs.edit().putBoolean(KEY_KEEP_SCREEN, v).apply();
    }

    public String getAiSiteUrl(int site) {
        if (site == 1)
            return hotConfig.optString("chatgptUrl", "https://chatgpt.com");
        if (site == 2)
            return hotConfig.optString("duckAiUrl", "https://duck.ai");
        return hotConfig.optString("geminiUrl", "https://gemini.google.com/app");
    }

    // =========================================================================
    // UI Bridge & Notification Updater
    // =========================================================================
    public void attachUi(UiBridge bridge) {
        this.ui = bridge;
    }

    public void detachUi(UiBridge bridge) {
        if (this.ui == bridge) {
            this.ui = null;
        }
    }

    public boolean hasAttachedUi() {
        return ui != null;
    }

    public void notifyBgConfigChanged() {
        mainHandler.post(() -> {
            UiBridge b = ui;
            if (b != null) b.onWhitelistOrShizukuChanged();
        });
    }

    public void setNotificationUpdater(NotificationUpdater updater) {
        this.notifUpdater = updater;
    }

    public String buildNotificationText() {
        if (ble.isConnected()) {
            String base = (lastBatPct >= 0)
                    ? ("Đã nối • Pin " + lastBatPct + "%" + (lastBatCharging ? " (sạc)" : ""))
                    : "Đã kết nối StickS3";
            if (aiWaitingReply && lastAiStatus != null && !lastAiStatus.isEmpty()) {
                return base + " • " + lastAiStatus;
            }
            return base;
        }
        String mac = ble.getLastDeviceMac();
        if (mac != null && !mac.isEmpty()) {
            return "Chờ bật StickS3 (BLE tự nối)";
        }
        return lastBleStateMsg != null && !lastBleStateMsg.isEmpty()
                ? lastBleStateMsg
                : "Đang chờ bật StickS3";
    }

    private void updateNotif(String overrideText) {
        NotificationUpdater u = notifUpdater;
        if (u == null)
            return;
        mainHandler.post(() -> {
            NotificationUpdater nu = notifUpdater;
            if (nu != null) {
                nu.updateNotification(
                        overrideText != null ? overrideText : buildNotificationText(),
                        ble.isConnected());
            }
        });
    }

    // =========================================================================
    // Background Readiness & WakeLock
    // =========================================================================
    public void ensureBackgroundReady() {
        if (!sttWarmedUp) {
            sttWarmedUp = true;
            mainHandler.postDelayed(() -> LocalSttEngine.warmUpAsync(appCtx), 1200);
        }
        mainHandler.post(() -> ensureWebView(false));
        ble.setBackgroundAutoConnect(isBackgroundEnabled());
    }

    public void onBluetoothAdapterStateChanged(boolean on) {
        ble.onBluetoothStateChanged(on);
        updateNotif(null);
    }

    public void acquireWakeLock() {
        try {
            if (wakeLock != null && !wakeLock.isHeld()) {
                wakeLock.acquire(90_000L);
            }
        } catch (Throwable ignored) {
        }
    }

    public void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Throwable ignored) {
        }
    }

    // =========================================================================
    // Persistent WebView (survives Activity close & screen off)
    // =========================================================================
    @SuppressLint("SetJavaScriptEnabled")
    public WebView ensureWebView(boolean loadInitialUrl) {
        if (webView != null)
            return webView;
        webViewCtx = new MutableContextWrapper(appCtx);
        final WebView wv = new WebView(webViewCtx);
        WebSettings ws = wv.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);
        ws.setAllowFileAccess(true);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        String ua = ws.getUserAgentString().replace("; wv", "").replace("Version/4.0 ", "");
        ws.setUserAgentString(ua);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true);

        wv.addJavascriptInterface(new GeminiJsBridge(), "StickS3Bridge");
        wv.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> filePathCallback,
                    FileChooserParams params) {
                if (pendingAutoUploadUri != null) {
                    Uri u = pendingAutoUploadUri;
                    pendingAutoUploadUri = null;
                    filePathCallback.onReceiveValue(new Uri[] { u });
                    return true;
                }
                UiBridge b = ui;
                if (b != null) {
                    return b.onOpenWebFileChooser(filePathCallback, params);
                }
                filePathCallback.onReceiveValue(null);
                return false;
            }
        });
        wv.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return false;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                boolean httpPage = (url != null && (url.startsWith("http://") || url.startsWith("https://")));
                webPageLoaded = httpPage;
                injectHotBridge();
                if (httpPage && pendingWebAction != null) {
                    final Runnable act = pendingWebAction;
                    final long at = pendingWebActionAt;
                    pendingWebAction = null;
                    if (pendingWebFallbackTask != null) {
                        mainHandler.removeCallbacks(pendingWebFallbackTask);
                        pendingWebFallbackTask = null;
                    }
                    if (System.currentTimeMillis() - at < 15000L) {
                        mainHandler.postDelayed(act, 350L);
                    }
                }
                long now = System.currentTimeMillis();
                if (now - lastSessionBackupMs > 25000L) {
                    lastSessionBackupMs = now;
                    AiSessionCache.backupNow(appCtx, view, (ok, summary) -> {
                        UiBridge b = ui;
                        if (b != null)
                            b.onSessionInfoUpdated(summary);
                    });
                }
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                RemoteDebugBridge.log("WebView renderer died — rebuilding cleanly");
                mainHandler.post(() -> rebuildWebViewAfterCrash());
                return true;
            }
        });

        webPageLoaded = false;
        webView = wv;
        wv.onResume();
        wv.resumeTimers();

        final String targetUrl = getAiSiteUrl(getAiSite());
        AiSessionCache.cleanupLegacyCorruptCookiesOnce(appCtx, () -> {
            if (webView != null && (loadInitialUrl || webView.getUrl() == null || webView.getUrl().isEmpty())) {
                webView.loadUrl(targetUrl);
            }
        });
        return wv;
    }

    private void rebuildWebViewAfterCrash() {
        FrameLayout prevHost = attachedHost;
        Activity prevAct = null;
        if (webViewCtx != null && webViewCtx.getBaseContext() instanceof Activity) {
            prevAct = (Activity) webViewCtx.getBaseContext();
        }
        destroyWebViewNow();
        WebView fresh = ensureWebView(true);
        if (prevHost != null && prevAct != null && !prevAct.isDestroyed()) {
            attachWebView(prevAct, prevHost);
        }
        setWebInfo("Đã phục hồi AI Web");
        if (ble.isConnected() && aiWaitingReply) {
            aiWaitingReply = false;
            mainHandler.removeCallbacks(aiWatchdog);
            releaseWakeLock();
            ble.sendStatus("Đã phục hồi Web AI");
        }
        if (fresh != null) {
            fresh.onResume();
            fresh.resumeTimers();
        }
    }

    public void attachWebView(Activity act, FrameLayout host) {
        WebView wv = ensureWebView(false);
        if (webViewCtx != null) {
            webViewCtx.setBaseContext(act);
        }
        if (wv.getParent() instanceof ViewGroup) {
            ((ViewGroup) wv.getParent()).removeView(wv);
        }
        attachedHost = host;
        host.removeAllViews();
        host.addView(wv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        wv.onResume();
        wv.resumeTimers();
    }

    public void detachWebView(Activity act) {
        if (webView == null)
            return;
        if (attachedHost != null && webView.getParent() == attachedHost) {
            attachedHost.removeView(webView);
        }
        attachedHost = null;
        if (webViewCtx != null) {
            webViewCtx.setBaseContext(appCtx);
        }
        // Keep timers/JS alive in background when background mode is ON
        if (isBackgroundEnabled()) {
            webView.onResume();
            webView.resumeTimers();
        }
    }

    public void destroyWebViewNow() {
        webPageLoaded = false;
        pendingWebAction = null;
        if (pendingWebFallbackTask != null) {
            mainHandler.removeCallbacks(pendingWebFallbackTask);
            pendingWebFallbackTask = null;
        }
        WebView wv = webView;
        webView = null;
        attachedHost = null;
        if (wv != null) {
            try {
                if (wv.getParent() instanceof ViewGroup) {
                    ((ViewGroup) wv.getParent()).removeView(wv);
                }
                wv.destroy();
            } catch (Throwable ignored) {
            }
        }
        webViewCtx = null;
    }

    public void loadAiSite(int site) {
        setAiSite(site);
        webPageLoaded = false;
        WebView wv = ensureWebView(false);
        wv.loadUrl(getAiSiteUrl(site));
    }

    public void injectHotBridge() {
        if (webView == null)
            return;
        String script = hotUpdater.readHotFile("gemini_bridge.js");
        if (!script.isEmpty()) {
            webView.evaluateJavascript(
                    script + "\nif(window.__sticks3&&window.__sticks3.setAutoPush)window.__sticks3.setAutoPush("
                            + isAutoPushWeb() + ");",
                    null);
        }
    }

    public void ensureBridgeThen(Runnable action) {
        WebView wv = ensureWebView(true);
        String curUrl = wv.getUrl();
        boolean ready = webPageLoaded && curUrl != null
            && (curUrl.startsWith("http://") || curUrl.startsWith("https://"));
        if (!ready) {
            pendingWebAction = () -> ensureBridgeThen(action);
            pendingWebActionAt = System.currentTimeMillis();
            if (pendingWebFallbackTask != null) {
                mainHandler.removeCallbacks(pendingWebFallbackTask);
            }
            pendingWebFallbackTask = () -> {
                Runnable act = pendingWebAction;
                pendingWebAction = null;
                pendingWebFallbackTask = null;
                if (act != null && webView != null) {
                    webPageLoaded = true;
                    act.run();
                }
            };
            mainHandler.postDelayed(pendingWebFallbackTask, 12000L);
            if (curUrl == null || curUrl.isEmpty() || "about:blank".equals(curUrl)) {
                wv.loadUrl(getAiSiteUrl(getAiSite()));
            }
            return;
        }
        String script = hotUpdater.readHotFile("gemini_bridge.js");
        if (script.isEmpty()) {
            action.run();
            return;
        }
        wv.evaluateJavascript(
                script + "\nif(window.__sticks3&&window.__sticks3.setAutoPush)window.__sticks3.setAutoPush("
                        + isAutoPushWeb() + ");",
                v -> action.run());
    }

    // =========================================================================
    // AI, Voice, Wiki & S3 Push Pipeline (works foreground OR background)
    // =========================================================================
    public void sendDocTextToAi(String fileName, String rawText) {
        String md = OfficeConverter.normalizeLatex(rawText);
        if (md.isEmpty()) {
            postToast("Nội dung trống");
            return;
        }
        pendingAutoUploadUri = null;
        aiWaitingReply = true;
        mainHandler.removeCallbacks(aiWatchdog);
        mainHandler.postDelayed(aiWatchdog, AI_WATCHDOG_MS);
        setAiStatus("Đang gửi tệp AI...");
        setWebInfo("Đang gửi tệp vào AI...");
        ble.sendStatus("Đang gửi tệp AI...");
        ensureBridgeThen(() -> {
            String js = "window.__sticks3.sendFileAsText(" + JSONObject.quote(fileName) + "," +
                    JSONObject.quote(md) + ",true," + hotConfig.toString() + ")";
            webView.evaluateJavascript(js, null);
        });
    }

    public void runGeminiAutoText(String question) {
        pendingAutoUploadUri = null;
        aiWaitingReply = true;
        mainHandler.removeCallbacks(aiWatchdog);
        mainHandler.postDelayed(aiWatchdog, AI_WATCHDOG_MS);
        String qShort = question.length() > 24 ? question.substring(0, 24) + "..." : question;
        setAiStatus("Đang gửi AI...");
        setWebInfo("Hỏi AI: " + qShort);
        ble.sendStatus("Đang gửi AI...");
        updateNotif(null);
        ensureBridgeThen(() -> {
            String js = "window.__sticks3.askText(" + JSONObject.quote(question) + "," + hotConfig.toString() + ")";
            webView.evaluateJavascript(js, null);
        });
    }

    public void runGeminiAutoAudio(File wavFile) {
        if (wavFile == null || !wavFile.exists()) {
            releaseWakeLock();
            return;
        }
        lastRecognizedQuery = "";
        aiWaitingReply = true;
        mainHandler.removeCallbacks(aiWatchdog);
        mainHandler.postDelayed(aiWatchdog, AI_WATCHDOG_MS);
        setAiStatus("Đang gửi ghi âm AI...");
        setWebInfo("Đang gửi WAV lên Gemini...");
        ble.sendStatus("Đang gửi ghi âm AI...");
        updateNotif(null);
        pendingAutoUploadUri = Uri.fromFile(wavFile);
        new Thread(() -> {
            try {
                byte[] wavBytes = readFileBytes(wavFile);
                String b64 = Base64.encodeToString(wavBytes, Base64.NO_WRAP);
                mainHandler.post(() -> ensureBridgeThen(() -> {
                    String js = "window.__sticks3.askAudio(" + JSONObject.quote(b64) + ",'sticks3_voice.wav',"
                            + hotConfig.toString() + ")";
                    webView.evaluateJavascript(js, null);
                }));
            } catch (Exception e) {
                mainHandler.post(() -> {
                    pendingAutoUploadUri = null;
                    aiWaitingReply = false;
                    mainHandler.removeCallbacks(aiWatchdog);
                    setWebInfo("Lỗi WAV: " + e.getMessage());
                    ble.sendStatus("Lỗi WAV");
                    releaseWakeLock();
                });
            }
        }, "StickS3-WavUpload").start();
    }

    public void extractGeminiAndSend(UsbStickS3 usbFallback) {
        ensureBridgeThen(
                () -> webView.evaluateJavascript("window.__sticks3 ? window.__sticks3.extractLatest() : ''", value -> {
                    if (value == null || value.equals("null")) {
                        setWebInfo("Chưa có câu trả lời");
                        return;
                    }
                    try {
                        String text = new JSONArray("[" + value + "]").getString(0);
                        text = OfficeConverter.normalizeLatex(text);
                        if (text.isEmpty()) {
                            setWebInfo("Chưa có câu trả lời");
                            return;
                        }
                        boolean save = isSaveWebToFlash();
                        String outTitle = save
                                ? ("AI_" + new SimpleDateFormat("HHmmss", Locale.ROOT).format(new Date()))
                                : "AI";
                        lastAiTitle = outTitle;
                        lastAiBody = text;
                        UiBridge b = ui;
                        if (b != null)
                            b.onPasteContent(outTitle, text);
                        pushToStickS3(outTitle, text, save, usbFallback);
                    } catch (Exception e) {
                        setWebInfo("Lỗi đọc: " + e.getMessage());
                    }
                }));
    }

    public void searchWikiAndSend(String q, UsbStickS3 usbFallback) {
        if (q == null || q.isEmpty()) {
            postToast("Nhập câu hỏi");
            return;
        }
        setSearchStatus("Đang tra Wiki...");
        ble.sendStatus("Đang tra Wiki...");
        new Thread(() -> {
            try {
                String sUrl = "https://vi.wikipedia.org/w/api.php?action=query&list=search&srlimit=1&format=json&srsearch="
                        +
                        URLEncoder.encode(q, "UTF-8");
                JSONObject sr = new JSONObject(httpGet(sUrl));
                JSONArray hits = sr.getJSONObject("query").getJSONArray("search");
                if (hits.length() == 0) {
                    mainHandler.post(() -> {
                        setSearchStatus("Không thấy trên Wiki");
                        if (isAutoModeEnabled())
                            runGeminiAutoText(q);
                        else
                            releaseWakeLock();
                    });
                    return;
                }
                JSONObject hit = hits.getJSONObject(0);
                String title = hit.getString("title");
                int pageId = hit.getInt("pageid");
                String eUrl = "https://vi.wikipedia.org/w/api.php?action=query&prop=extracts&exintro=1&explaintext=1&format=json&pageids="
                        + pageId;
                JSONObject er = new JSONObject(httpGet(eUrl));
                JSONObject pages = er.getJSONObject("query").getJSONObject("pages");
                Iterator<String> it = pages.keys();
                String extract = it.hasNext() ? pages.getJSONObject(it.next()).optString("extract", "").trim() : "";
                if (extract.isEmpty()) {
                    mainHandler.post(() -> {
                        setSearchStatus("Chưa có tóm tắt");
                        releaseWakeLock();
                    });
                    return;
                }
                if (extract.length() > 3000)
                    extract = extract.substring(0, 3000) + "...";
                String md = "# " + title + "\n\n" + extract + "\n\n---\nWikipedia tiếng Việt";
                mainHandler.post(() -> {
                    releaseWakeLock();
                    lastAiTitle = title;
                    lastAiBody = md;
                    UiBridge b = ui;
                    if (b != null)
                        b.onPasteContent(title, md);
                    pushToStickS3(title, md, isSavePasteToFlash(), usbFallback);
                    setSearchStatus("Đã gửi: " + title);
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    releaseWakeLock();
                    setSearchStatus("Lỗi mạng: " + e.getMessage());
                    ble.sendStatus("Lỗi mạng");
                });
            }
        }, "StickS3-Wiki").start();
    }

    public void pushToStickS3(String title, String rawMarkdown, boolean save, UsbStickS3 usbFallback) {
        String md = OfficeConverter.normalizeLatex(rawMarkdown);
        if (md.isEmpty()) {
            postToast("Nội dung trống");
            return;
        }
        String safeTitle = (title == null || title.trim().isEmpty()) ? "StickS3" : title.trim();
        byte[] utf8 = md.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_DOC_BYTES) {
            int end = MAX_DOC_BYTES;
            while (end > 0 && (utf8[end] & 0xC0) == 0x80)
                end--;
            md = new String(utf8, 0, end, StandardCharsets.UTF_8);
            utf8 = md.getBytes(StandardCharsets.UTF_8);
            postToast("Vượt 395 KB — tự cắt phần đầu");
        }
        String kb = String.format(Locale.ROOT, "%.1f", utf8.length / 1024.0);

        if (ble.isConnected()) {
            pendingSaveDocRefresh = save;
            String msg = "Đang gửi " + safeTitle + " (" + kb + " KB)...";
            setWebInfo(msg);
            ble.sendText(safeTitle, md, save);
            return;
        }
        UsbStickS3 usb = (usbFallback != null) ? usbFallback : (ui != null ? ui.getUsbFallback() : null);
        if (usb != null && usb.hasConnectedStickS3()) {
            final String fTitle = safeTitle;
            final String fMd = md;
            String msg = "Gửi USB-C " + fTitle + " (" + kb + " KB)...";
            setWebInfo(msg);
            usb.sendDocOverUsb(fTitle, fMd, save, new UsbStickS3.Callback() {
                @Override
                public void onProgress(String p) {
                    setWebInfo(p);
                    UiBridge b = ui;
                    if (b != null)
                        b.onTextSent(true, p, false);
                }

                @Override
                public void onDone(boolean ok, String summary, String log) {
                    setWebInfo(summary);
                    setSearchStatus(summary);
                    postToast(summary);
                    UiBridge b = ui;
                    if (b != null)
                        b.onTextSent(ok, summary, ok && save);
                }
            });
            return;
        }
        String err = "Chưa kết nối S3 (BLE hoặc USB-C)";
        setWebInfo(err);
        setSearchStatus(err);
        postToast(err);
    }

    private class GeminiJsBridge {
        @JavascriptInterface
        public void onGeminiStatus(String msg) {
            mainHandler.post(() -> {
                setAiStatus(msg);
                setWebInfo(msg);
                ble.sendStatus(msg);
                updateNotif(null);
            });
        }

        @JavascriptInterface
        public void onGeminiDone(String title, String markdown) {
            mainHandler.post(() -> {
                pendingAutoUploadUri = null;
                aiWaitingReply = false;
                mainHandler.removeCallbacks(aiWatchdog);
                releaseWakeLock();
                String clean = OfficeConverter.normalizeLatex(markdown);
                if (clean.isEmpty()) {
                    setWebInfo("AI trả về rỗng");
                    ble.sendStatus("AI trả về rỗng");
                    updateNotif(null);
                    return;
                }
                String sig = clean.hashCode() + ":" + clean.length();
                long nowMs = System.currentTimeMillis();
                if (sig.equals(lastGeminiDoneSig) && (nowMs - lastGeminiDoneAt) < 8000L) {
                    return;
                }
                lastGeminiDoneSig = sig;
                lastGeminiDoneAt = nowMs;

                boolean save = isSaveWebToFlash();
                String outTitle = (title == null || title.trim().isEmpty()) ? "AI" : title.trim();
                if (save && "AI".equals(outTitle)) {
                    outTitle = "AI_" + new SimpleDateFormat("HHmmss", Locale.ROOT).format(new Date());
                }
                lastAiTitle = outTitle;
                lastAiBody = clean;
                UiBridge b = ui;
                if (b != null)
                    b.onPasteContent(outTitle, clean);
                pushToStickS3(outTitle, clean, save, null);
                updateNotif(null);
            });
        }

        @JavascriptInterface
        public void onGeminiError(String err) {
            mainHandler.post(() -> {
                pendingAutoUploadUri = null;
                aiWaitingReply = false;
                mainHandler.removeCallbacks(aiWatchdog);
                releaseWakeLock();
                setWebInfo("Lỗi AI: " + err);
                setAiStatus("Lỗi AI");
                ble.sendStatus("Lỗi AI");
                postToast(err);
                updateNotif(null);
                mainHandler.postDelayed(() -> {
                    UiBridge b = ui;
                    if (b != null)
                        b.onRestoreTopConnStatus();
                }, 2000);
            });
        }

        @JavascriptInterface
        public void onGeminiNeedLoginFallback(String reason) {
            mainHandler.post(() -> {
                pendingAutoUploadUri = null;
                aiWaitingReply = false;
                mainHandler.removeCallbacks(aiWatchdog);
                if (lastRecognizedQuery != null && !lastRecognizedQuery.isEmpty()) {
                    String q = lastRecognizedQuery;
                    lastRecognizedQuery = "";
                    setWebInfo("Chuyển Wiki: " + q);
                    ble.sendStatus("Tra Wiki...");
                    searchWikiAndSend(q, null);
                    return;
                }
                releaseWakeLock();
                setWebInfo(reason);
                ble.sendStatus("Cần đăng nhập");
                postToast(reason);
                updateNotif(null);
            });
        }
    }

    // =========================================================================
    // BleManager.Listener (always active while process/service runs)
    // =========================================================================
    @Override
    public void onState(String msg, boolean connected) {
        lastBleStateMsg = msg;
        lastBleConnected = connected;
        RemoteDebugBridge.log("BLE: " + msg);
        UiBridge b = ui;
        if (b != null)
            b.onBleState(msg, connected);
        updateNotif(null);
    }

    @Override
    public void onBattery(int pct, boolean charging) {
        lastBatPct = pct;
        lastBatCharging = charging;
        UiBridge b = ui;
        if (b != null)
            b.onBattery(pct, charging);
        updateNotif(null);
    }

    @Override
    public void onVoiceProgress(int pct) {
        String s = "Nhận âm thanh: " + pct + "%";
        setVoiceStatus(s);
        setWebInfo(s);
    }

    @Override
    public void onVoiceStreaming(int bytesReceived, int elapsedMs) {
        if (!voiceStreamingActive) {
            voiceStreamingActive = true;
            lastSentCaption = "";
            acquireWakeLock();
        }
        String s = String.format(Locale.ROOT, "Đang thu: %.1fs (%d KB)", elapsedMs / 1000.0, bytesReceived / 1024);
        if (lastSentCaption.isEmpty()) {
            setVoiceStatus(s);
            setWebInfo(s);
        }
    }

    @Override
    public void onVoicePartial(byte[] adpcmSnapshot, int sampleRate, int elapsedMs) {
        if (!voiceStreamingActive || adpcmSnapshot == null || adpcmSnapshot.length < 4000)
            return;
        if (!partialSttBusy.compareAndSet(false, true))
            return;

        new Thread(() -> {
            try {
                short[] fullPcm = ImaAdpcm.decodeToPcmOnly(adpcmSnapshot);
                if (fullPcm.length < 4000) {
                    partialSttBusy.set(false);
                    return;
                }
                int maxSamples = 192000;
                short[] slice = (fullPcm.length > maxSamples)
                        ? java.util.Arrays.copyOfRange(fullPcm, fullPcm.length - maxSamples, fullPcm.length)
                        : fullPcm;
                LocalSttEngine.transcribe(appCtx, slice, sampleRate, new LocalSttEngine.Callback() {
                    @Override
                    public void onResult(String text) {
                        partialSttBusy.set(false);
                        if (!voiceStreamingActive)
                            return;
                        String clean = (text == null) ? "" : text.trim();
                        if (clean.isEmpty() || clean.equals(lastSentCaption))
                            return;
                        lastSentCaption = clean;
                        setVoiceStatus(clean);
                        setWebInfo(clean);
                        if (ble.isConnected()) {
                            ble.sendLiveCaption(clean);
                        }
                    }

                    @Override
                    public void onError(String reason) {
                        partialSttBusy.set(false);
                    }
                });
            } catch (Throwable ignored) {
                partialSttBusy.set(false);
            }
        }, "StickS3-LiveSTT").start();
    }

    @Override
    public void onVoiceCancelled() {
        voiceStreamingActive = false;
        lastSentCaption = "";
        releaseWakeLock();
        setVoiceStatus("Đã huỷ thu");
        setWebInfo("Đã huỷ thu");
    }

    @Override
    public void onVoiceReceived(short[] pcm, byte[] wavBytes, int sampleRate, int durationMs) {
        voiceStreamingActive = false;
        lastSentCaption = "";
        try {
            File f = new File(appCtx.getCacheDir(), "sticks3_voice.wav");
            try (FileOutputStream fos = new FileOutputStream(f)) {
                fos.write(wavBytes);
            }
            lastWavFile = f;
            lastPcm = pcm;
            lastSampleRate = sampleRate;
            String msg = String.format(Locale.ROOT, "Đã nhận %.1fs (%d KB)", durationMs / 1000.0,
                    wavBytes.length / 1024);
            setVoiceStatus(msg);
            UiBridge b = ui;
            if (b != null)
                b.onVoiceAudioReady(f, pcm, sampleRate, durationMs);

            if (!isAutoModeEnabled()) {
                setWebInfo(msg);
                releaseWakeLock();
                return;
            }

            acquireWakeLock();
            int route = getVoiceRoute();
            if (route == 3) {
                runGeminiAutoAudio(f);
                return;
            }

            ble.sendStatus("Đang dịch chữ...");
            setWebInfo("Đang dịch offline...");
            updateNotif("Đang dịch giọng nói...");
            LocalSttEngine.transcribe(appCtx, pcm, sampleRate, new LocalSttEngine.Callback() {
                @Override
                public void onResult(String text) {
                    dispatchRecognizedVoice(text, route, f);
                }

                @Override
                public void onError(String reason) {
                    long silenceMs = hotConfig.optLong("sttSilenceMs", 2800L);
                    setVoiceStatus("Fallback STT (" + reason + ")");
                    AudioTranscriber.transcribePcm(appCtx, pcm, sampleRate, silenceMs, new AudioTranscriber.Callback() {
                        @Override
                        public void onResult(String text) {
                            mainHandler.post(() -> dispatchRecognizedVoice(text, route, f));
                        }

                        @Override
                        public void onFallbackNeeded(String fbReason) {
                            mainHandler.post(() -> {
                                setVoiceStatus("Gửi WAV trực tiếp");
                                runGeminiAutoAudio(f);
                            });
                        }
                    });
                }
            });
        } catch (Exception e) {
            releaseWakeLock();
            setVoiceStatus("Lỗi WAV: " + e.getMessage());
            ble.sendStatus("Lỗi âm thanh");
        }
    }

    private void dispatchRecognizedVoice(String text, int route, File wavFile) {
        lastRecognizedQuery = text;
        lastAiTitle = "Ghi_am";
        lastAiBody = text;
        setVoiceStatus(text);
        UiBridge b = ui;
        if (b != null) {
            b.onQueryText(text);
            b.onPasteContent("Ghi_am", text);
        }
        if (route == 1) {
            releaseWakeLock();
            pushToStickS3("Ghi_am", text, isSavePasteToFlash(), null);
        } else if (route == 2) {
            searchWikiAndSend(text, null);
        } else {
            runGeminiAutoText(text);
        }
    }

    @Override
    public void onTextProgress(int sentBytes, int totalBytes, int pct) {
        setAiStatus("Đang gửi S3: " + pct + "%");
        UiBridge b = ui;
        if (b != null)
            b.onTextProgress(sentBytes, totalBytes, pct);
    }

    @Override
    public void onTextSent(boolean ok, String info) {
        RemoteDebugBridge.log("TX " + (ok ? "OK" : "FAIL") + ": " + info);
        postToast(info);
        setAiStatus(ok ? "Đã gửi S3" : "Lỗi gửi S3");
        setWebInfo(info);
        setSearchStatus(info);
        boolean doRefresh = ok && pendingSaveDocRefresh;
        pendingSaveDocRefresh = false;
        UiBridge b = ui;
        if (b != null)
            b.onTextSent(ok, info, doRefresh);
        updateNotif(null);
        mainHandler.postDelayed(() -> {
            UiBridge cur = ui;
            if (cur != null)
                cur.onRestoreTopConnStatus();
        }, 1500);
    }

    @Override
    public void onDocListReceived(long usedBytes, long totalBytes, List<String[]> docs) {
        UiBridge b = ui;
        if (b != null)
            b.onDocListReceived(usedBytes, totalBytes, docs);
    }

    // =========================================================================
    // ShizukuBridge.Listener
    // =========================================================================
    @Override
    public void onShizukuChanged() {
        if (!ShizukuBridge.isBinderAlive()) {
            shizukuAutoApplied = false;
        } else if (isWhitelistEnabled() && isShizukuModeEnabled() && ShizukuBridge.hasPermission() && !shizukuAutoApplied) {
            shizukuAutoApplied = true;
            ShizukuBridge.applyDeepWhitelist(appCtx, (ok, summary, detail) -> {
                RemoteDebugBridge.log("Shizuku auto-whitelist: " + summary);
                UiBridge b = ui;
                if (b != null)
                    b.onWhitelistOrShizukuChanged();
            });
        }
        UiBridge b = ui;
        if (b != null)
            b.onWhitelistOrShizukuChanged();
    }

    @Override
    public void onPermissionResult(int requestCode, boolean granted) {
        if (granted && isWhitelistEnabled() && isShizukuModeEnabled()) {
            shizukuAutoApplied = true;
            ShizukuBridge.applyDeepWhitelist(appCtx, (ok, summary, detail) -> {
                postToast(summary);
                UiBridge b = ui;
                if (b != null)
                    b.onWhitelistOrShizukuChanged();
            });
        }
        UiBridge b = ui;
        if (b != null)
            b.onWhitelistOrShizukuChanged();
    }

    // =========================================================================
    // Helpers
    // =========================================================================
    private void setAiStatus(String msg) {
        lastAiStatus = msg != null ? msg : "";
        UiBridge b = ui;
        if (b != null && !lastAiStatus.isEmpty())
            b.onTopAiStatus(lastAiStatus);
    }

    private void setWebInfo(String msg) {
        lastWebInfo = msg != null ? msg : "";
        UiBridge b = ui;
        if (b != null)
            b.onWebInfo(lastWebInfo);
    }

    private void setVoiceStatus(String msg) {
        lastVoiceStatus = msg != null ? msg : "";
        UiBridge b = ui;
        if (b != null)
            b.onVoiceStatus(lastVoiceStatus);
    }

    private void setSearchStatus(String msg) {
        UiBridge b = ui;
        if (b != null)
            b.onSearchStatus(msg);
    }

    private void postToast(String msg) {
        UiBridge b = ui;
        if (b != null && msg != null && !msg.isEmpty())
            b.onToast(msg);
    }

    private String httpGet(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(10000);
        conn.setRequestProperty("User-Agent", "StickS3Companion/" + HotUpdater.NATIVE_VERSION_NAME);
        try (InputStream is = conn.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1)
                out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    private static byte[] readFileBytes(File f) throws Exception {
        try (FileInputStream fis = new FileInputStream(f); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) != -1)
                baos.write(buf, 0, n);
            return baos.toByteArray();
        }
    }
}
