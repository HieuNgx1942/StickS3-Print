package com.sticks3.companion;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.OpenableColumns;
import android.speech.RecognizerIntent;
import android.util.Base64;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity implements BleManager.Listener {
    private static final int REQ_PERM           = 101;
    private static final int REQ_SPEECH         = 102;
    private static final int REQ_DOC            = 103;
    private static final int REQ_WEB_FILE       = 104;
    private static final int REQ_AI_FILE        = 105;
    private static final int REQ_EXPORT_SESSION = 106;
    private static final int REQ_IMPORT_SESSION = 107;
    private static final int REQ_WALLPAPER      = 108;

    private static final String PREFS = "sticks3_prefs";
    private static final String KEY_AUTO_MODE     = "auto_mode";
    private static final String KEY_AUTO_PUSH_WEB = "auto_push_web";
    private static final String KEY_VOICE_ROUTE   = "voice_route";
    private static final String KEY_KEEP_SCREEN   = "keep_screen";
    private static final String KEY_AI_SITE       = "ai_site";
    private static final String KEY_SHOW_PET      = "show_pet";

    private static final int MAX_DOC_BYTES = 395000;

    private BleManager ble;
    private UsbStickS3 usbHelper;
    private RemoteDebugBridge remoteBridge;
    private HotUpdater hotUpdater;
    private JSONObject hotConfig = new JSONObject();
    private SharedPreferences prefs;
    private PowerManager.WakeLock wakeLock;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private View vStatusDot;
    private TextView tvStatus;
    private TextView tvTopAiPill;
    private Button btnConn;
    private Button[] tabBtns = new Button[4];
    private View[] tabViews = new View[4];

    // Tab 0: AI
    private WebView webView;
    private boolean saveWebToFlash = false;
    private TextView tvWebInfo;
    private Uri pendingAutoUploadUri = null;
    private ValueCallback<Uri[]> webFileCallback = null;
    private long lastSessionBackupMs = 0L;

    // Tab 1: Tài liệu
    private TextView tvDocFile;
    private EditText etDocPreview;
    private boolean autoSendDoc = false;
    private String selectedDocName = "Tai_lieu.md";
    private TextView tvS3Storage;
    private GlassUi.GlassBar s3StorageBar;
    private LinearLayout s3FileListBox;
    private List<String[]> lastS3Docs = new ArrayList<>();
    private boolean pendingSaveDocRefresh = false;

    // Tab 2: Giọng nói
    private TextView tvVoiceStatus;
    private Button btnPlayVoice;
    private Button btnTranscribeLast;
    private EditText etQuery;
    private TextView tvSearchStatus;
    private EditText etPasteTitle, etPasteBody;
    private boolean savePasteToFlash = false;
    private File lastWavFile;
    private short[] lastPcm;
    private int lastSampleRate = 16000;
    private MediaPlayer mediaPlayer;

    // Tab 3: Hệ thống
    private Switch swAutoMode;
    private Spinner spAiSite;
    private Spinner spVoiceRoute;
    private Switch swKeepScreen;
    private TextView tvSessionInfo;
    private TextView tvVersionInfo;
    private EditText etUpdateUrl;
    private TextView tvUpdateStatus;
    private Button btnInstallApk;
    private Button btnToggleBridge;
    private TextView tvBridgeStatus;
    private String pendingApkUrl = null;

    private int speechTarget = 0; // 0 = AI tab, 1 = Wiki search
    private boolean autoModeEnabled = true;
    private boolean autoPushWeb = true;
    private int voiceRoute = 0;
    private int aiSite = 0;
    private boolean keepScreenOn = true;
    private boolean showPetOnS3 = true;
    private Switch swShowPet;
    private String lastRecognizedQuery = "";
    private volatile boolean voiceStreamingActive = false;
    private final AtomicBoolean partialSttBusy = new AtomicBoolean(false);
    private String lastSentCaption = "";
    private int lastBatPct = -1;
    private boolean lastBatCharging = false;

    private volatile boolean usbActionBusy = false;
    private AlertDialog usbProgressDialog = null;
    private TextView usbProgressMsg = null;
    private String lastGeminiDoneSig = "";
    private long lastGeminiDoneAt = 0L;

    private void setTopAiStatus(String msg) {
        if (msg == null || msg.isEmpty()) return;
        if (tvTopAiPill != null) {
            tvTopAiPill.setText(msg);
            tvTopAiPill.setVisibility(View.VISIBLE);
        }
    }

    private void restoreTopConnStatus() {
        if (tvTopAiPill != null) {
            tvTopAiPill.setVisibility(View.GONE);
            tvTopAiPill.setText("");
        }
        if (tvStatus == null) return;
        if (ble != null && ble.isConnected()) {
            if (lastBatPct >= 0) {
                tvStatus.setText("Pin " + lastBatPct + "%" + (lastBatCharging ? " • đang sạc" : ""));
            } else {
                tvStatus.setText("Đã kết nối");
            }
            tvStatus.setTextColor(GlassUi.C_OK);
            if (vStatusDot != null) vStatusDot.setBackground(GlassUi.statusDot(this, GlassUi.C_OK));
        } else {
            tvStatus.setText("Chưa kết nối");
            tvStatus.setTextColor(GlassUi.C_MUTED);
            if (vStatusDot != null) vStatusDot.setBackground(GlassUi.statusDot(this, GlassUi.C_SUBTLE));
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final Thread.UncaughtExceptionHandler prevHandler = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, ex) -> {
            try {
                java.io.StringWriter sw = new java.io.StringWriter();
                ex.printStackTrace(new java.io.PrintWriter(sw));
                File f = new File(getFilesDir(), "last_crash.txt");
                try (FileOutputStream fos = new FileOutputStream(f)) {
                    fos.write(sw.toString().getBytes(StandardCharsets.UTF_8));
                }
            } catch (Throwable ignored) {}
            if (prevHandler != null) prevHandler.uncaughtException(t, ex);
        });
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        autoModeEnabled = prefs.getBoolean(KEY_AUTO_MODE, true);
        autoPushWeb = prefs.getBoolean(KEY_AUTO_PUSH_WEB, true);
        voiceRoute = prefs.getInt(KEY_VOICE_ROUTE, 0);
        aiSite = prefs.getInt(KEY_AI_SITE, 0);
        keepScreenOn = prefs.getBoolean(KEY_KEEP_SCREEN, true);
        showPetOnS3 = prefs.getBoolean(KEY_SHOW_PET, true);

        hotUpdater = new HotUpdater(this);
        hotConfig = hotUpdater.loadConfig();

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "StickS3:VoiceAI");
            wakeLock.setReferenceCounted(false);
        }

        // Restore raw WebView cookie DB (only if missing or queued import) BEFORE creating WebView!
        AiSessionCache.restoreDbIfMissingBeforeWebView(this);

        ble = new BleManager(this, this);
        usbHelper = new UsbStickS3(this);
        remoteBridge = new RemoteDebugBridge(this, usbHelper, ble, (running, msg) -> {
            if (tvBridgeStatus != null) {
                tvBridgeStatus.setText(msg);
                tvBridgeStatus.setTextColor(running ? GlassUi.C_OK : GlassUi.C_MUTED);
            }
            if (btnToggleBridge != null) {
                btnToggleBridge.setText(running ? "Tắt MCP" : "Bật MCP");
                btnToggleBridge.setBackground(GlassUi.btnBg(
                    this,
                    running ? 0x16FFFFFF : GlassUi.C_ACC,
                    running ? 0x38FFFFFF : 0x33FFFFFF, 11));
                btnToggleBridge.setTextColor(running ? GlassUi.C_TEXT : GlassUi.C_DARK_TXT);
            }
            if (tvStatus != null && running) {
                tvStatus.setText(msg);
            }
        });

        buildUi();
        applyKeepScreenFlag();
        requestNeededPermissions();
        handleIncomingIntent(getIntent());

        // Silent background update check against permanent GitHub Pages OTA URL
        String savedUrl = hotUpdater.getUpdateUrl();
        if (!savedUrl.isEmpty()) {
            checkForUpdates(savedUrl, true);
        }

        // Pre-warm offline Vietnamese STT model cleanly
        mainHandler.postDelayed(() -> LocalSttEngine.warmUpAsync(this), 1800);
    }

    @Override
    protected void onPause() {
        super.onPause();
        AiSessionCache.backupNow(this, webView, null);
    }

    @Override
    protected void onStop() {
        super.onStop();
        AiSessionCache.flushCookiesOnly();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    @Override
    protected void onDestroy() {
        AiSessionCache.flushCookiesOnly();
        releaseWakeLock();
        stopAudio();
        if (remoteBridge != null) remoteBridge.stop();
        if (ble != null) ble.disconnect();
        if (usbHelper != null) usbHelper.close();
        super.onDestroy();
    }

    private void acquireWakeLock() {
        try {
            if (wakeLock != null && !wakeLock.isHeld()) {
                wakeLock.acquire(90_000L);
            }
        } catch (Exception ignored) {}
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Exception ignored) {}
    }

    private void applyKeepScreenFlag() {
        if (keepScreenOn) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    private void requestNeededPermissions() {
        List<String> perms = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED)
                perms.add(Manifest.permission.BLUETOOTH_SCAN);
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
                perms.add(Manifest.permission.BLUETOOTH_CONNECT);
        } else {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
                perms.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            perms.add(Manifest.permission.RECORD_AUDIO);

        if (!perms.isEmpty()) {
            requestPermissions(perms.toArray(new String[0]), REQ_PERM);
        } else {
            ble.scanAndConnect();
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        if (req == REQ_PERM) {
            ble.scanAndConnect();
        }
    }

    // =========================================================================
    // Obsidian Smoked Mica Shell (Minimal Header + Bottom Navigation)
    // =========================================================================
    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(GlassUi.micaBackground());

        // Minimal Top Header (56dp)
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setBackground(GlassUi.barBg(this, true));
        top.setPadding(dp(16), dp(10), dp(14), dp(10));
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setMinimumHeight(dp(56));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView tvTitle = GlassUi.text(this, "StickS3", 16.5f, GlassUi.C_TEXT, true);
        LinearLayout statusLine = new LinearLayout(this);
        statusLine.setOrientation(LinearLayout.HORIZONTAL);
        statusLine.setGravity(Gravity.CENTER_VERTICAL);
        statusLine.setPadding(0, dp(1), 0, 0);
        vStatusDot = new View(this);
        vStatusDot.setBackground(GlassUi.statusDot(this, GlassUi.C_SUBTLE));
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(7), dp(7));
        dotLp.rightMargin = dp(5);
        statusLine.addView(vStatusDot, dotLp);
        tvStatus = GlassUi.text(this, "Chưa kết nối", 11.2f, GlassUi.C_MUTED, false);
        tvStatus.setSingleLine(true);
        statusLine.addView(tvStatus);
        titleCol.addView(tvTitle);
        titleCol.addView(statusLine);

        LinearLayout centerSlot = new LinearLayout(this);
        centerSlot.setGravity(Gravity.CENTER);
        centerSlot.setPadding(dp(8), 0, dp(8), 0);
        centerSlot.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tvTopAiPill = GlassUi.text(this, "", 10.5f, GlassUi.C_TEXT, true);
        tvTopAiPill.setSingleLine(true);
        tvTopAiPill.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tvTopAiPill.setGravity(Gravity.CENTER);
        tvTopAiPill.setBackground(GlassUi.glassRect(this, GlassUi.C_SURFACE_BTN, 99, 0x30FFFFFF, 1));
        tvTopAiPill.setPadding(dp(10), dp(4), dp(10), dp(4));
        tvTopAiPill.setVisibility(View.GONE);
        centerSlot.addView(tvTopAiPill);

        btnConn = GlassUi.button(
            this, "Kết nối", GlassUi.C_ACC, GlassUi.C_DARK_TXT, 0x33FFFFFF,
            GlassIcons.Kind.CONNECT, true, () -> {
                if (ble.isConnected()) {
                    ble.disconnect();
                } else {
                    requestNeededPermissions();
                }
            });
        btnConn.setBackground(GlassUi.btnBg(this, GlassUi.C_ACC, 0x33FFFFFF, 99));
        btnConn.setPadding(dp(13), dp(7), dp(13), dp(7));

        top.addView(titleCol);
        top.addView(centerSlot);
        top.addView(btnConn);
        root.addView(top);

        // Full-height Content Frame
        FrameLayout content = new FrameLayout(this);
        content.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        tabViews[0] = buildAiTab();
        tabViews[1] = buildDocTab();
        tabViews[2] = buildVoiceTab();
        tabViews[3] = buildSystemTab();
        for (View v : tabViews) content.addView(v);
        root.addView(content);

        // Sleek Bottom Navigation Bar
        LinearLayout navBar = new LinearLayout(this);
        navBar.setOrientation(LinearLayout.HORIZONTAL);
        navBar.setBackground(GlassUi.barBg(this, false));
        navBar.setPadding(dp(10), dp(7), dp(10), dp(8));
        navBar.setGravity(Gravity.CENTER_VERTICAL);

        String[] labels = {"AI", "Tài liệu", "Giọng nói", "Hệ thống"};
        GlassIcons.Kind[] icons = {
            GlassIcons.Kind.AI,
            GlassIcons.Kind.DOC,
            GlassIcons.Kind.MIC,
            GlassIcons.Kind.SETTINGS
        };
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            Button b = new Button(this);
            b.setText(labels[i]);
            b.setAllCaps(false);
            b.setSingleLine(true);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            b.setMinHeight(0);
            b.setMinimumHeight(0);
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setStateListAnimator(null);
            b.setPadding(dp(4), dp(6), dp(4), dp(6));
            b.setTag(icons[i]);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(3), 0, dp(3), 0);
            b.setLayoutParams(lp);
            b.setOnClickListener(v -> switchTab(idx));
            tabBtns[i] = b;
            navBar.addView(b);
        }
        root.addView(navBar);

        setContentView(root);
        switchTab(0);
    }

    private void switchTab(int idx) {
        for (int i = 0; i < 4; i++) {
            boolean active = (i == idx);
            tabViews[i].setVisibility(active ? View.VISIBLE : View.GONE);
            tabBtns[i].setBackground(GlassUi.navPillBg(this, active));
            int fg = active ? GlassUi.C_TEXT : GlassUi.C_MUTED;
            tabBtns[i].setTextColor(fg);
            tabBtns[i].setTypeface(Typeface.DEFAULT, active ? Typeface.BOLD : Typeface.NORMAL);
            GlassIcons.Kind kind = (GlassIcons.Kind) tabBtns[i].getTag();
            Drawable ic = GlassIcons.get(this, kind, fg, 18);
            tabBtns[i].setCompoundDrawables(null, ic, null, null);
            tabBtns[i].setCompoundDrawablePadding(dp(3));
        }
        if (idx == 1 && isS3Available()) {
            refreshS3DocList();
        } else if (idx == 3 && tvSessionInfo != null) {
            tvSessionInfo.setText(AiSessionCache.getCacheSummary(this));
        }
    }

    private boolean isS3Available() {
        return (ble != null && ble.isConnected()) || (usbHelper != null && usbHelper.hasConnectedStickS3());
    }

    // Unified output pipeline: BLE primary, USB-C OTG automatic fallback
    private void pushToStickS3(String title, String rawMarkdown, boolean save) {
        String md = OfficeConverter.normalizeLatex(rawMarkdown);
        if (md.isEmpty()) {
            toast("Nội dung trống");
            return;
        }
        String safeTitle = (title == null || title.trim().isEmpty()) ? "StickS3" : title.trim();
        byte[] utf8 = md.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_DOC_BYTES) {
            int end = MAX_DOC_BYTES;
            while (end > 0 && (utf8[end] & 0xC0) == 0x80) end--;
            md = new String(utf8, 0, end, StandardCharsets.UTF_8);
            utf8 = md.getBytes(StandardCharsets.UTF_8);
            toast("Vượt 395 KB — tự cắt phần đầu");
        }
        String kb = String.format(Locale.ROOT, "%.1f", utf8.length / 1024.0);

        if (ble != null && ble.isConnected()) {
            pendingSaveDocRefresh = save;
            String msg = "Đang gửi " + safeTitle + " (" + kb + " KB)...";
            if (tvDocFile != null) tvDocFile.setText(msg);
            if (tvWebInfo != null) tvWebInfo.setText(msg);
            ble.sendText(safeTitle, md, save);
            return;
        }
        if (usbHelper != null && usbHelper.hasConnectedStickS3()) {
            final String fTitle = safeTitle;
            final String fMd = md;
            String msg = "Gửi USB-C " + fTitle + " (" + kb + " KB)...";
            if (tvDocFile != null) tvDocFile.setText(msg);
            if (tvWebInfo != null) tvWebInfo.setText(msg);
            usbHelper.sendDocOverUsb(fTitle, fMd, save, new UsbStickS3.Callback() {
                @Override public void onProgress(String p) {
                    if (tvDocFile != null) tvDocFile.setText(p);
                    if (tvWebInfo != null) tvWebInfo.setText(p);
                }
                @Override public void onDone(boolean ok, String summary, String log) {
                    if (tvDocFile != null) tvDocFile.setText(summary);
                    if (tvWebInfo != null) tvWebInfo.setText(summary);
                    if (tvSearchStatus != null) tvSearchStatus.setText(summary);
                    toast(summary);
                    if (ok && save) {
                        mainHandler.postDelayed(MainActivity.this::refreshS3DocList, 600);
                    }
                }
            });
            return;
        }
        String err = "Chưa kết nối S3 (BLE hoặc USB-C)";
        if (tvDocFile != null) tvDocFile.setText(err);
        if (tvWebInfo != null) tvWebInfo.setText(err);
        if (tvSearchStatus != null) tvSearchStatus.setText(err);
        toast(err);
    }

    // =========================================================================
    // Tab 0: AI Web
    // =========================================================================
    @SuppressLint("SetJavaScriptEnabled")
    private View buildAiTab() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        webView = new WebView(this);
        webView.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        WebSettings ws = webView.getSettings();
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
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);

        webView.addJavascriptInterface(new GeminiJsBridge(), "StickS3Bridge");
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView wv, ValueCallback<Uri[]> filePathCallback, FileChooserParams params) {
                if (pendingAutoUploadUri != null) {
                    Uri u = pendingAutoUploadUri;
                    pendingAutoUploadUri = null;
                    filePathCallback.onReceiveValue(new Uri[]{u});
                    return true;
                }
                if (webFileCallback != null) {
                    webFileCallback.onReceiveValue(null);
                }
                webFileCallback = filePathCallback;
                try {
                    startActivityForResult(params.createIntent(), REQ_WEB_FILE);
                    return true;
                } catch (Exception e) {
                    webFileCallback = null;
                    return false;
                }
            }
        });
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return false;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                injectHotBridge();
                long now = System.currentTimeMillis();
                if (now - lastSessionBackupMs > 25000L) {
                    lastSessionBackupMs = now;
                    AiSessionCache.backupNow(MainActivity.this, view, (ok, summary) -> {
                        if (tvSessionInfo != null) tvSessionInfo.setText(summary);
                    });
                }
            }
        });

        // One-time cleanup of duplicate cookies from v3.0 before loading Google/Gemini
        AiSessionCache.cleanupLegacyCorruptCookiesOnce(this, () -> webView.loadUrl(getAiSiteUrl(aiSite)));
        box.addView(webView);

        // Floating 2-tier Glass Dock (clean, uncluttered)
        LinearLayout dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.VERTICAL);
        dock.setBackground(GlassUi.barBg(this, false));
        dock.setPadding(dp(12), dp(8), dp(12), dp(9));

        // Tier 1: Status caption + compact pill toggles
        LinearLayout tier1 = new LinearLayout(this);
        tier1.setOrientation(LinearLayout.HORIZONTAL);
        tier1.setGravity(Gravity.CENTER_VERTICAL);
        tier1.setPadding(dp(2), 0, dp(2), dp(8));

        tvWebInfo = GlassUi.text(this, "Sẵn sàng", 11.2f, GlassUi.C_MUTED, false);
        tvWebInfo.setSingleLine(true);
        tvWebInfo.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tier1.addView(tvWebInfo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView pillAuto = GlassUi.pillToggle(this, "Tự gửi", autoPushWeb, ch -> {
            autoPushWeb = ch;
            prefs.edit().putBoolean(KEY_AUTO_PUSH_WEB, ch).apply();
            if (webView != null) {
                webView.evaluateJavascript("if(window.__sticks3&&window.__sticks3.setAutoPush)window.__sticks3.setAutoPush(" + ch + ");", null);
            }
        });
        LinearLayout.LayoutParams p1Lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p1Lp.leftMargin = dp(8);
        tier1.addView(pillAuto, p1Lp);

        TextView pillSave = GlassUi.pillToggle(this, "Lưu", saveWebToFlash, ch -> saveWebToFlash = ch);
        LinearLayout.LayoutParams p2Lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p2Lp.leftMargin = dp(6);
        tier1.addView(pillSave, p2Lp);
        dock.addView(tier1);

        // Tier 2: 4 balanced action buttons
        LinearLayout tier2 = new LinearLayout(this);
        tier2.setOrientation(LinearLayout.HORIZONTAL);
        tier2.setGravity(Gravity.CENTER_VERTICAL);

        tier2.addView(GlassUi.secondaryBtn(this, "Nói", GlassIcons.Kind.MIC, () -> startPhoneSpeech(0)), rowBtnLp(1f, 40, 0, 4));
        tier2.addView(GlassUi.secondaryBtn(this, "Mic S3", GlassIcons.Kind.CHIP, () -> {
            ble.triggerRemoteMic();
            tvWebInfo.setText("Đang gọi micro S3...");
        }), rowBtnLp(1.05f, 40, 4, 4));
        tier2.addView(GlassUi.secondaryBtn(this, "Tệp", GlassIcons.Kind.FILE, () -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_AI_FILE);
        }), rowBtnLp(0.95f, 40, 4, 4));
        tier2.addView(GlassUi.primaryBtn(this, "Gửi S3", GlassIcons.Kind.SEND, this::extractGeminiAndSend), rowBtnLp(1.1f, 40, 4, 0));

        dock.addView(tier2);
        box.addView(dock);
        return box;
    }

    // =========================================================================
    // Tab 1: Tài liệu & Bộ nhớ StickS3
    // =========================================================================
    private View buildDocTab() {
        ScrollView sv = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(14), dp(16), dp(22));

        // Card 1: Gửi tài liệu
        LinearLayout c = GlassUi.card(this, "Gửi tài liệu");

        LinearLayout pickRow = new LinearLayout(this);
        pickRow.setOrientation(LinearLayout.HORIZONTAL);
        pickRow.setGravity(Gravity.CENTER_VERTICAL);
        pickRow.addView(GlassUi.primaryBtn(this, "Chọn tệp", GlassIcons.Kind.FILE, () -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_DOC);
        }), rowBtnLp(1f, 42, 0, 8));
        pickRow.addView(GlassUi.pillToggle(this, "Tự gửi", autoSendDoc, ch -> autoSendDoc = ch));
        c.addView(pickRow);

        tvDocFile = GlassUi.text(this, "DOCX, XLSX, PPTX, ODT, RTF, CSV, HTML, TXT, MD", 11.2f, GlassUi.C_MUTED, false);
        tvDocFile.setPadding(0, dp(10), 0, dp(2));
        c.addView(tvDocFile);

        etDocPreview = GlassUi.edit(this, "Xem trước nội dung...", true);
        etDocPreview.setMinLines(3);
        etDocPreview.setMaxLines(6);
        c.addView(etDocPreview);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(12), 0, 0);
        row.addView(GlassUi.primaryBtn(this, "In RAM", GlassIcons.Kind.SEND, () -> pushToStickS3(selectedDocName, etDocPreview.getText().toString(), false)), rowBtnLp(1f, 42, 0, 4));
        row.addView(GlassUi.secondaryBtn(this, "Lưu S3", GlassIcons.Kind.SAVE, () -> pushToStickS3(selectedDocName, etDocPreview.getText().toString(), true)), rowBtnLp(1f, 42, 4, 4));
        row.addView(GlassUi.secondaryBtn(this, "Hỏi AI", GlassIcons.Kind.AI, () -> sendDocTextToAi(selectedDocName, etDocPreview.getText().toString())), rowBtnLp(1f, 42, 4, 0));
        c.addView(row);
        col.addView(c);

        // Card 2: Bộ nhớ StickS3 (clean header + divider-separated rows)
        LinearLayout fm = GlassUi.card(this, null);

        LinearLayout fmHeader = new LinearLayout(this);
        fmHeader.setOrientation(LinearLayout.HORIZONTAL);
        fmHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView fmTitle = GlassUi.text(this, "Bộ nhớ StickS3", 14f, GlassUi.C_TEXT, true);
        fmHeader.addView(fmTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button bRef = GlassUi.ghostBtn(this, "Làm mới", GlassIcons.Kind.REFRESH, true, this::refreshS3DocList);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.rightMargin = dp(6);
        fmHeader.addView(bRef, brLp);
        fmHeader.addView(GlassUi.compactDangerBtn(this, "Xoá hết", GlassIcons.Kind.TRASH, this::confirmDeleteUserDocs));
        fm.addView(fmHeader);

        tvS3Storage = GlassUi.text(this, "Chưa tải danh sách", 11.5f, GlassUi.C_MUTED, false);
        tvS3Storage.setPadding(0, dp(8), 0, 0);
        fm.addView(tvS3Storage);

        s3StorageBar = new GlassUi.GlassBar(this);
        fm.addView(s3StorageBar.root);

        s3FileListBox = new LinearLayout(this);
        s3FileListBox.setOrientation(LinearLayout.VERTICAL);
        fm.addView(s3FileListBox);

        col.addView(fm);
        sv.addView(col);
        return sv;
    }

    // =========================================================================
    // Tab 2: Giọng nói & Tra nhanh (2 clean cards)
    // =========================================================================
    private View buildVoiceTab() {
        ScrollView sv = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(14), dp(16), dp(22));

        // Card 1: Giọng nói & Tra nhanh
        LinearLayout c1 = GlassUi.card(this, "Giọng nói & Tra nhanh");
        tvVoiceStatus = GlassUi.text(this, "Nhấn 2x nút A trên S3 hoặc bấm Thu âm S3", 11.5f, GlassUi.C_MUTED, false);
        c1.addView(tvVoiceStatus);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setPadding(0, dp(10), 0, 0);
        row1.addView(GlassUi.primaryBtn(this, "Thu âm S3", GlassIcons.Kind.MIC, () -> {
            ble.triggerRemoteMic();
            tvVoiceStatus.setText("Đang gọi micro S3...");
        }), rowBtnLp(1.2f, 42, 0, 4));
        btnPlayVoice = GlassUi.secondaryBtn(this, "Nghe", GlassIcons.Kind.PLAY, this::playLastVoice);
        btnPlayVoice.setEnabled(false);
        row1.addView(btnPlayVoice, rowBtnLp(0.9f, 42, 4, 4));
        btnTranscribeLast = GlassUi.secondaryBtn(this, "Dịch", GlassIcons.Kind.TEXT, () -> {
            if (lastPcm == null || lastPcm.length < 1600) {
                toast("Chưa có bản ghi");
                return;
            }
            tvVoiceStatus.setText("Đang dịch offline...");
            LocalSttEngine.transcribe(this, lastPcm, lastSampleRate, new LocalSttEngine.Callback() {
                @Override public void onResult(String text) {
                    lastRecognizedQuery = text;
                    etQuery.setText(text);
                    etPasteTitle.setText("Ghi_am");
                    etPasteBody.setText(text);
                    tvVoiceStatus.setText(text);
                }
                @Override public void onError(String reason) {
                    tvVoiceStatus.setText("Lỗi STT: " + reason);
                }
            });
        });
        btnTranscribeLast.setEnabled(false);
        row1.addView(btnTranscribeLast, rowBtnLp(0.9f, 42, 4, 0));
        c1.addView(row1);

        c1.addView(GlassUi.divider(this));

        etQuery = GlassUi.edit(this, "Nhập hoặc nói câu hỏi...", false);
        c1.addView(etQuery);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setPadding(0, dp(10), 0, 0);
        row2.addView(GlassUi.secondaryBtn(this, "Nói", GlassIcons.Kind.MIC, () -> startPhoneSpeech(1)), rowBtnLp(0.9f, 40, 0, 4));
        row2.addView(GlassUi.secondaryBtn(this, "Wiki", GlassIcons.Kind.SEARCH, () -> searchWikiAndSend(etQuery.getText().toString().trim())), rowBtnLp(0.95f, 40, 4, 4));
        row2.addView(GlassUi.primaryBtn(this, "Hỏi AI", GlassIcons.Kind.AI, this::askOnGeminiTab), rowBtnLp(1.1f, 40, 4, 0));
        c1.addView(row2);

        tvSearchStatus = GlassUi.text(this, "", 11.2f, GlassUi.C_MUTED, false);
        tvSearchStatus.setPadding(0, dp(6), 0, 0);
        c1.addView(tvSearchStatus);
        col.addView(c1);

        // Card 2: Soạn & Gửi nhanh
        LinearLayout c2 = GlassUi.card(this, "Soạn & Gửi nhanh");
        etPasteTitle = GlassUi.edit(this, "Tiêu đề", false);
        etPasteBody = GlassUi.edit(this, "Văn bản hoặc công thức LaTeX...", true);
        etPasteBody.setMinLines(3);
        etPasteBody.setMaxLines(6);
        c2.addView(etPasteTitle);
        c2.addView(etPasteBody);

        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        row3.setGravity(Gravity.CENTER_VERTICAL);
        row3.setPadding(0, dp(12), 0, 0);
        row3.addView(GlassUi.pillToggle(this, "Lưu Flash", savePasteToFlash, ch -> savePasteToFlash = ch));
        row3.addView(GlassUi.primaryBtn(this, "Gửi S3", GlassIcons.Kind.SEND, () ->
            pushToStickS3(etPasteTitle.getText().toString(), etPasteBody.getText().toString(), savePasteToFlash)), rowBtnLp(1f, 42, 10, 0));
        c2.addView(row3);
        col.addView(c2);

        sv.addView(col);
        return sv;
    }

    // =========================================================================
    // Tab 3: Hệ thống (Clean Grouped Settings, 2-col button rows)
    // =========================================================================
    private View buildSystemTab() {
        ScrollView sv = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(16), dp(10), dp(16), dp(24));

        // Card 1: Cài đặt chung
        col.addView(GlassUi.sectionLabel(this, "Cài đặt chung"));
        LinearLayout c1 = GlassUi.card(this, null);

        swAutoMode = GlassUi.glassSwitch(this, "Tự hỏi AI & gửi S3", autoModeEnabled);
        swAutoMode.setOnCheckedChangeListener((b, ch) -> {
            autoModeEnabled = ch;
            prefs.edit().putBoolean(KEY_AUTO_MODE, ch).apply();
        });
        c1.addView(swAutoMode);
        c1.addView(GlassUi.divider(this));

        swKeepScreen = GlassUi.glassSwitch(this, "Giữ sáng màn hình", keepScreenOn);
        swKeepScreen.setOnCheckedChangeListener((b, ch) -> {
            keepScreenOn = ch;
            prefs.edit().putBoolean(KEY_KEEP_SCREEN, ch).apply();
            applyKeepScreenFlag();
        });
        c1.addView(swKeepScreen);
        c1.addView(GlassUi.divider(this));

        spAiSite = makeGlassSpinner(new String[]{"Gemini Web", "ChatGPT", "Duck.ai"}, aiSite, pos -> {
            if (pos != aiSite) {
                aiSite = pos;
                prefs.edit().putInt(KEY_AI_SITE, pos).apply();
                if (webView != null) {
                    webView.loadUrl(getAiSiteUrl(pos));
                    toast("Trang AI: " + new String[]{"Gemini Web", "ChatGPT", "Duck.ai"}[pos]);
                }
            }
        });
        c1.addView(GlassUi.settingRow(this, "Trang AI", spAiSite));
        c1.addView(GlassUi.divider(this));

        spVoiceRoute = makeGlassSpinner(new String[]{
            "STT -> AI -> S3",
            "STT -> S3",
            "STT -> Wiki -> S3",
            "WAV -> Gemini"
        }, voiceRoute, pos -> {
            voiceRoute = pos;
            prefs.edit().putInt(KEY_VOICE_ROUTE, pos).apply();
        });
        c1.addView(GlassUi.settingRow(this, "Xử lý mic S3", spVoiceRoute));
        col.addView(c1);

        // Card 1b: Màn hình chờ & Ảnh nền S3
        col.addView(GlassUi.sectionLabel(this, "Màn hình chờ S3"));
        LinearLayout cWp = GlassUi.card(this, null);
        swShowPet = GlassUi.glassSwitch(this, "Hiện Chibi Pet", showPetOnS3);
        swShowPet.setOnCheckedChangeListener((b, ch) -> {
            showPetOnS3 = ch;
            prefs.edit().putBoolean(KEY_SHOW_PET, ch).apply();
            if (ble != null && ble.isConnected()) {
                ble.setPetEnabledOnS3(ch);
                toast(ch ? "Chibi Pet: Bật" : "Chibi Pet: Tắt");
            } else if (usbHelper != null && usbHelper.hasConnectedStickS3()) {
                usbHelper.setPetEnabledOverUsb(ch, new UsbStickS3.Callback() {
                    @Override public void onProgress(String msg) {}
                    @Override public void onDone(boolean ok, String summary, String log) { toast(summary); }
                });
            }
        });
        cWp.addView(swShowPet);
        cWp.addView(GlassUi.divider(this));
        LinearLayout wpRow = new LinearLayout(this);
        wpRow.setOrientation(LinearLayout.HORIZONTAL);
        wpRow.addView(GlassUi.primaryBtn(this, "Chọn ảnh nền", GlassIcons.Kind.IMAGE, () -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("image/*");
            startActivityForResult(i, REQ_WALLPAPER);
        }), rowBtnLp(1.25f, 40, 0, 4));
        wpRow.addView(GlassUi.dangerBtn(this, "Xoá ảnh nền", GlassIcons.Kind.TRASH, () ->
            new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("Xoá ảnh nền?")
                .setMessage("Quay về nền sao tối mặc định trên StickS3.")
                .setPositiveButton("Xoá", (d, w) -> {
                    if (ble != null && ble.isConnected()) {
                        ble.clearWallpaperOnS3();
                        toast("Đã xoá ảnh nền");
                    } else if (usbHelper != null && usbHelper.hasConnectedStickS3()) {
                        usbHelper.clearWallpaperOverUsb(new UsbStickS3.Callback() {
                            @Override public void onProgress(String msg) {}
                            @Override public void onDone(boolean ok, String summary, String log) { toast(summary); }
                        });
                    } else {
                        toast("Chưa kết nối S3");
                    }
                })
                .setNegativeButton("Huỷ", null)
                .show()), rowBtnLp(1f, 40, 4, 0));
        cWp.addView(wpRow);
        col.addView(cWp);

        // Card 2: Phiên AI (raw WebView cookie DB backup/restore — safe for Google login)
        col.addView(GlassUi.sectionLabel(this, "Phiên AI"));
        LinearLayout cSess = GlassUi.card(this, null);
        tvSessionInfo = GlassUi.text(this, AiSessionCache.getCacheSummary(this), 11.5f, GlassUi.C_MUTED, false);
        cSess.addView(tvSessionInfo);

        LinearLayout sRow1 = new LinearLayout(this);
        sRow1.setOrientation(LinearLayout.HORIZONTAL);
        sRow1.setPadding(0, dp(10), 0, 0);
        sRow1.addView(GlassUi.primaryBtn(this, "Lưu phiên", GlassIcons.Kind.SAVE, () ->
            AiSessionCache.backupNow(this, webView, (ok, summary) -> {
                tvSessionInfo.setText(summary);
                toast("Đã lưu DB cookie");
            })), rowBtnLp(1f, 40, 0, 4));
        sRow1.addView(GlassUi.dangerBtn(this, "Xoá cookie", GlassIcons.Kind.TRASH, () ->
            new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("Xoá cookie?")
                .setMessage("Dùng khi Google báo lỗi cookie để đăng nhập lại sạch.")
                .setPositiveButton("Xoá", (d, w) -> AiSessionCache.clearAllCookies(this, () -> {
                    tvSessionInfo.setText(AiSessionCache.getCacheSummary(this));
                    if (webView != null) webView.loadUrl(getAiSiteUrl(aiSite));
                    toast("Đã xoá sạch cookie");
                }))
                .setNegativeButton("Huỷ", null)
                .show()), rowBtnLp(1f, 40, 4, 0));
        cSess.addView(sRow1);

        LinearLayout sRow2 = new LinearLayout(this);
        sRow2.setOrientation(LinearLayout.HORIZONTAL);
        sRow2.setPadding(0, dp(8), 0, 0);
        sRow2.addView(GlassUi.secondaryBtn(this, "Xuất file", GlassIcons.Kind.UPLOAD, () -> {
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("application/zip");
            i.putExtra(Intent.EXTRA_TITLE, "sticks3_ai_db.zip");
            startActivityForResult(i, REQ_EXPORT_SESSION);
        }), rowBtnLp(1f, 40, 0, 4));
        sRow2.addView(GlassUi.secondaryBtn(this, "Nhập file", GlassIcons.Kind.DOWNLOAD, () -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_IMPORT_SESSION);
        }), rowBtnLp(1f, 40, 4, 0));
        cSess.addView(sRow2);
        col.addView(cSess);

        // Card 3: Cập nhật
        col.addView(GlassUi.sectionLabel(this, "Cập nhật"));
        LinearLayout c2 = GlassUi.card(this, null);
        tvVersionInfo = GlassUi.text(this, "", 12.5f, GlassUi.C_TEXT, true);
        refreshVersionLabel();
        c2.addView(tvVersionInfo);

        tvUpdateStatus = GlassUi.text(this, "Nguồn OTA: GitHub Pages 24/7", 11.2f, GlassUi.C_MUTED, false);
        tvUpdateStatus.setPadding(0, dp(3), 0, 0);
        c2.addView(tvUpdateStatus);

        etUpdateUrl = GlassUi.edit(this, HotUpdater.DEFAULT_OTA_URL, false);
        etUpdateUrl.setText(hotUpdater.getUpdateUrl());
        etUpdateUrl.setVisibility(View.GONE);

        LinearLayout uRow = new LinearLayout(this);
        uRow.setOrientation(LinearLayout.HORIZONTAL);
        uRow.setPadding(0, dp(10), 0, 0);
        uRow.addView(GlassUi.primaryBtn(this, "Kiểm tra", GlassIcons.Kind.REFRESH, () ->
            checkForUpdates(etUpdateUrl.getText().toString().trim(), false)), rowBtnLp(1.2f, 40, 0, 4));
        uRow.addView(GlassUi.secondaryBtn(this, "Mặc định", GlassIcons.Kind.REFRESH, () -> {
            hotUpdater.resetHotToDefault();
            hotUpdater.setUpdateUrl(HotUpdater.DEFAULT_OTA_URL);
            etUpdateUrl.setText(HotUpdater.DEFAULT_OTA_URL);
            hotConfig = hotUpdater.loadConfig();
            injectHotBridge();
            refreshVersionLabel();
            tvUpdateStatus.setText("Đã đặt lại mặc định");
        }), rowBtnLp(1.05f, 40, 4, 4));
        uRow.addView(GlassUi.ghostBtn(this, "URL", null, false, () -> {
            boolean show = (etUpdateUrl.getVisibility() != View.VISIBLE);
            etUpdateUrl.setVisibility(show ? View.VISIBLE : View.GONE);
        }), rowBtnLp(0.65f, 40, 4, 0));
        c2.addView(uRow);
        c2.addView(etUpdateUrl);

        btnInstallApk = GlassUi.primaryBtn(this, "Cài APK", GlassIcons.Kind.DOWNLOAD, () -> {
            if (pendingApkUrl == null || pendingApkUrl.isEmpty()) return;
            btnInstallApk.setEnabled(false);
            tvUpdateStatus.setText("Đang lưu phiên AI & tải APK...");
            hotUpdater.downloadApkAndInstall(this, pendingApkUrl, new HotUpdater.ProgressCallback() {
                @Override public void onProgress(int pct) {
                    tvUpdateStatus.setText("Đang tải APK: " + pct + "%");
                }
                @Override public void onDone(boolean ok, String msg) {
                    btnInstallApk.setEnabled(true);
                    tvUpdateStatus.setText(msg);
                }
            });
        });
        btnInstallApk.setVisibility(View.GONE);
        c2.addView(btnInstallApk, matchWrapLp(10, 0));
        col.addView(c2);

        // Card 4: Thiết bị & Cứu hộ
        col.addView(GlassUi.sectionLabel(this, "Thiết bị & Cứu hộ"));
        LinearLayout c3 = GlassUi.card(this, null);
        tvBridgeStatus = GlassUi.text(this, "MCP đang tắt", 11.5f, GlassUi.C_MUTED, false);
        c3.addView(tvBridgeStatus);

        LinearLayout fwRow1 = new LinearLayout(this);
        fwRow1.setOrientation(LinearLayout.HORIZONTAL);
        fwRow1.setPadding(0, dp(10), 0, 0);
        fwRow1.addView(GlassUi.secondaryBtn(this, "Sửa S3", GlassIcons.Kind.WRENCH, this::showFixDialog), rowBtnLp(1f, 40, 0, 4));
        fwRow1.addView(GlassUi.primaryBtn(this, "Nạp FW", GlassIcons.Kind.UPLOAD, () -> {
            String u = currentOtaUrl();
            runUsbAction("Đang tải & nạp FW...", cb -> RemoteDebugBridge.downloadAndFlashFirmware(MainActivity.this, u, usbHelper, cb));
        }), rowBtnLp(1f, 40, 4, 0));
        c3.addView(fwRow1);

        LinearLayout fwRow2 = new LinearLayout(this);
        fwRow2.setOrientation(LinearLayout.HORIZONTAL);
        fwRow2.setPadding(0, dp(8), 0, 0);
        btnToggleBridge = GlassUi.secondaryBtn(this, "Bật MCP", GlassIcons.Kind.CHIP, this::toggleRemoteBridge);
        fwRow2.addView(btnToggleBridge, rowBtnLp(1f, 40, 0, 4));
        fwRow2.addView(GlassUi.dangerBtn(this, "Erase Flash", GlassIcons.Kind.TRASH,
            () -> runUsbAction("Đang xoá sạch Flash...", cb -> usbHelper.eraseDeviceFull(cb))), rowBtnLp(1f, 40, 4, 0));
        c3.addView(fwRow2);
        col.addView(c3);

        sv.addView(col);
        return sv;
    }

    private interface IntCb { void onSelect(int pos); }

    private Spinner makeGlassSpinner(String[] items, int selected, IntCb cb) {
        Spinner sp = new Spinner(this);
        sp.setBackground(GlassUi.glassRect(this, GlassUi.C_GLASS_SUB, 10, GlassUi.C_BORDER, 1));
        sp.setPadding(dp(8), dp(4), dp(8), dp(4));
        ArrayAdapter<String> ad = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, items) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View v = super.getView(position, convertView, parent);
                if (v instanceof TextView) {
                    ((TextView) v).setTextColor(GlassUi.C_TEXT);
                    ((TextView) v).setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                }
                return v;
            }
            @Override
            public View getDropDownView(int position, View convertView, ViewGroup parent) {
                View v = super.getDropDownView(position, convertView, parent);
                v.setBackgroundColor(GlassUi.C_GLASS_CARD);
                if (v instanceof TextView) {
                    ((TextView) v).setTextColor(GlassUi.C_TEXT);
                    ((TextView) v).setPadding(dp(14), dp(11), dp(14), dp(11));
                }
                return v;
            }
        };
        sp.setAdapter(ad);
        sp.setSelection(Math.max(0, Math.min(items.length - 1, selected)));
        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) { cb.onSelect(pos); }
            @Override public void onNothingSelected(AdapterView<?> p) {}
        });
        return sp;
    }

    private String currentOtaUrl() {
        if (etUpdateUrl != null) {
            String t = etUpdateUrl.getText().toString().trim();
            if (!t.isEmpty()) return t;
        }
        return hotUpdater.getUpdateUrl();
    }

    private void refreshVersionLabel() {
        if (tvVersionInfo == null) return;
        tvVersionInfo.setText("APK v" + HotUpdater.NATIVE_VERSION_NAME +
            " (code " + HotUpdater.NATIVE_VERSION_CODE + ") • Hot v" + hotUpdater.getLocalHotVersion());
    }

    private void checkForUpdates(String url, boolean silent) {
        if (!silent) tvUpdateStatus.setText("Đang kiểm tra...");
        hotUpdater.checkAndUpdate(url, new HotUpdater.UpdateCallback() {
            @Override
            public void onHotUpdated(int hotVer, String changelog, boolean apkAvail, String apkUrl, int latestNative) {
                hotConfig = hotUpdater.loadConfig();
                injectHotBridge();
                refreshVersionLabel();
                tvUpdateStatus.setText("Đã cập nhật Hot v" + hotVer);
                toast("Hot v" + hotVer);
                showApkButtonIfNeeded(apkAvail, apkUrl, latestNative);
            }

            @Override
            public void onNativeRequired(int latestNative, String changelog, String apkUrl) {
                tvUpdateStatus.setText("Có APK mới (code " + latestNative + ")");
                toast("Có bản APK mới");
                showApkButtonIfNeeded(true, apkUrl, latestNative);
            }

            @Override
            public void onUpToDate(int hotVer, int nativeVer, boolean apkAvail, String apkUrl, int latestNative) {
                if (!silent) {
                    tvUpdateStatus.setText("Đã mới nhất (code " + nativeVer + " • Hot v" + hotVer + ")");
                }
                showApkButtonIfNeeded(apkAvail, apkUrl, latestNative);
            }

            @Override
            public void onError(String msg) {
                if (!silent) tvUpdateStatus.setText(msg);
            }
        });
    }

    private void showApkButtonIfNeeded(boolean show, String apkUrl, int latestNative) {
        if (show && apkUrl != null && !apkUrl.isEmpty()) {
            pendingApkUrl = apkUrl;
            btnInstallApk.setText("Cài APK mới (code " + latestNative + ")");
            btnInstallApk.setVisibility(View.VISIBLE);
        } else {
            pendingApkUrl = null;
            btnInstallApk.setVisibility(View.GONE);
        }
    }

    // =========================================================================
    // StickS3 Flash File Manager (BLE + USB-C)
    // =========================================================================
    private void refreshS3DocList() {
        if (tvS3Storage == null) return;
        if (ble.isConnected()) {
            tvS3Storage.setText("Đang tải (BLE)...");
            ble.requestDocList();
            return;
        }
        if (usbHelper != null && usbHelper.hasConnectedStickS3()) {
            tvS3Storage.setText("Đang tải (USB-C)...");
            usbHelper.listDocsOverUsb(new UsbStickS3.Callback() {
                @Override public void onProgress(String msg) { tvS3Storage.setText(msg); }
                @Override public void onDone(boolean ok, String summary, String log) {
                    if (!ok) {
                        tvS3Storage.setText(summary);
                        return;
                    }
                    long used = 0, total = 0, sumBytes = 0;
                    List<String[]> docs = new ArrayList<>();
                    if (log != null) {
                        for (String line : log.split("\n")) {
                            line = line.trim();
                            if (line.startsWith("USED ")) {
                                String[] p = line.split("\\s+");
                                if (p.length >= 3) {
                                    try { used = Long.parseLong(p[1]); } catch (Exception ignored) {}
                                    try { total = Long.parseLong(p[2]); } catch (Exception ignored) {}
                                }
                            } else if (line.startsWith("DOC ")) {
                                String[] p = line.split("\\s+");
                                if (p.length >= 2) {
                                    String name = p[1].trim();
                                    long sz = 0;
                                    if (p.length >= 3) {
                                        try { sz = Long.parseLong(p[2].trim()); } catch (Exception ignored) {}
                                    }
                                    sumBytes += sz;
                                    docs.add(new String[]{name, String.valueOf(sz)});
                                }
                            }
                        }
                    }
                    renderS3DocList(used > 0 ? used : sumBytes, total, docs, "USB-C");
                }
            });
            return;
        }
        tvS3Storage.setText("Chưa kết nối S3");
        if (s3StorageBar != null) s3StorageBar.setProgress(0);
    }

    private void renderS3DocList(long usedBytes, long totalBytes, List<String[]> docs, String via) {
        if (tvS3Storage == null || s3FileListBox == null) return;
        lastS3Docs = (docs != null) ? new ArrayList<>(docs) : new ArrayList<>();
        s3FileListBox.removeAllViews();

        String usedKb = String.format(Locale.ROOT, "%.1f", usedBytes / 1024.0);
        if (totalBytes > 0) {
            int pct = (int) Math.min(100, (usedBytes * 100L) / Math.max(1L, totalBytes));
            tvS3Storage.setText(via + ": " + usedKb + " / " + (totalBytes / 1024) + " KB (" + pct + "%) • " + lastS3Docs.size() + " tệp");
            if (s3StorageBar != null) s3StorageBar.setProgress(pct);
        } else {
            tvS3Storage.setText(via + ": " + lastS3Docs.size() + " tệp (~" + usedKb + " KB)");
            if (s3StorageBar != null) s3StorageBar.setProgress(lastS3Docs.isEmpty() ? 0 : 25);
        }
        tvS3Storage.setTextColor(lastS3Docs.isEmpty() ? GlassUi.C_MUTED : GlassUi.C_OK);

        if (lastS3Docs.isEmpty()) {
            s3FileListBox.addView(GlassUi.text(this, "Trống", 12f, GlassUi.C_MUTED, false));
            return;
        }

        for (int idx = 0; idx < lastS3Docs.size(); idx++) {
            String[] entry = lastS3Docs.get(idx);
            final String name = entry[0];
            long sz = 0;
            try { sz = Long.parseLong(entry[1]); } catch (Exception ignored) {}
            String szLabel = String.format(Locale.ROOT, "%.1f KB", sz / 1024.0);

            if (idx > 0) {
                s3FileListBox.addView(GlassUi.divider(this));
            }

            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.HORIZONTAL);
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setPadding(0, dp(3), 0, dp(3));

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView tvName = GlassUi.text(this, name, 12.8f, GlassUi.C_TEXT, true);
            tvName.setSingleLine(true);
            tvName.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            info.addView(tvName);
            info.addView(GlassUi.text(this, szLabel, 11f, GlassUi.C_MUTED, false));
            item.addView(info);

            Button bOpen = GlassUi.ghostBtn(this, "Mở", GlassIcons.Kind.OPEN, true, () -> openDocOnS3(name));
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            olp.leftMargin = dp(8);
            olp.rightMargin = dp(6);
            item.addView(bOpen, olp);

            Button bDel = GlassUi.compactDangerBtn(this, "Xoá", GlassIcons.Kind.TRASH, () -> confirmDeleteOneDoc(name));
            item.addView(bDel);

            s3FileListBox.addView(item);
        }
    }

    private void openDocOnS3(String name) {
        if (ble.isConnected()) {
            ble.openDocOnS3(name);
            toast("Mở: " + name);
        } else if (usbHelper != null && usbHelper.hasConnectedStickS3()) {
            usbHelper.serialCommand("OPEN " + name, 600, new UsbStickS3.Callback() {
                @Override public void onProgress(String msg) {}
                @Override public void onDone(boolean ok, String summary, String log) {
                    toast(ok ? ("Đã mở: " + name) : summary);
                }
            });
        } else {
            toast("Chưa kết nối S3");
        }
    }

    private void confirmDeleteOneDoc(String name) {
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("Xoá tệp?")
            .setMessage(name)
            .setPositiveButton("Xoá", (d, w) -> deleteDocOnS3(name))
            .setNegativeButton("Huỷ", null)
            .show();
    }

    private void deleteDocOnS3(String name) {
        if (ble.isConnected()) {
            ble.deleteDocOnS3(name);
            toast("Đã xoá: " + name);
            mainHandler.postDelayed(this::refreshS3DocList, 450);
        } else if (usbHelper != null && usbHelper.hasConnectedStickS3()) {
            usbHelper.serialCommand("DEL " + name, 600, new UsbStickS3.Callback() {
                @Override public void onProgress(String msg) {}
                @Override public void onDone(boolean ok, String summary, String log) {
                    toast(ok ? ("Đã xoá: " + name) : summary);
                    refreshS3DocList();
                }
            });
        } else {
            toast("Chưa kết nối S3");
        }
    }

    private void confirmDeleteUserDocs() {
        int count = lastS3Docs.size();
        if (count == 0) {
            toast("Bộ nhớ đang trống");
            return;
        }
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("Xoá hết " + count + " tệp?")
            .setMessage("Xoá toàn bộ tệp trong Flash StickS3.")
            .setPositiveButton("Xoá hết", (d, w) -> {
                if (ble.isConnected()) {
                    ble.clearUserDocsOnS3();
                    toast("Đang xoá hết tệp...");
                    mainHandler.postDelayed(this::refreshS3DocList, 600);
                } else if (usbHelper != null && usbHelper.hasConnectedStickS3()) {
                    usbHelper.clearUserDocsOverUsb(new UsbStickS3.Callback() {
                        @Override public void onProgress(String msg) { tvS3Storage.setText(msg); }
                        @Override public void onDone(boolean ok, String summary, String log) {
                            toast(summary);
                            refreshS3DocList();
                        }
                    });
                } else {
                    toast("Chưa kết nối S3");
                }
            })
            .setNegativeButton("Huỷ", null)
            .show();
    }

    // =========================================================================
    // Rescue & Remote MCP Bridge
    // =========================================================================
    private void toggleRemoteBridge() {
        if (remoteBridge == null) return;
        if (remoteBridge.isRunning()) {
            remoteBridge.stop();
            toast("Đã tắt MCP");
            return;
        }
        String u = currentOtaUrl();
        if (u.isEmpty()) {
            switchTab(3);
            toast("Chưa có URL server");
            return;
        }
        hotUpdater.setUpdateUrl(u);
        remoteBridge.start(u);
    }

    private void showFixDialog() {
        boolean brOn = remoteBridge != null && remoteBridge.isRunning();
        String[] options = {
            brOn ? "Tắt MCP" : "Bật MCP",
            "USB-C: Nạp lại FW",
            "USB-C: Erase Flash",
            "USB-C: Cứu bootloop",
            "USB-C: Reset & đọc log",
            "BLE: Sửa nhanh",
            "BLE: Khôi phục sạch",
            "Xem log lỗi App"
        };
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("Cứu hộ S3")
            .setItems(options, (d, which) -> {
                if (which == 0) {
                    toggleRemoteBridge();
                } else if (which == 1) {
                    String u = currentOtaUrl();
                    runUsbAction("Đang tải & nạp FW...",
                        cb -> RemoteDebugBridge.downloadAndFlashFirmware(MainActivity.this, u, usbHelper, cb));
                } else if (which == 2) {
                    runUsbAction("Đang xoá Flash...", cb -> usbHelper.eraseDeviceFull(cb));
                } else if (which == 3) {
                    runUsbAction("Đang cứu bootloop...", cb -> usbHelper.rescueBootloopRomErase(cb));
                } else if (which == 4) {
                    runUsbAction("Đang reset & đọc log...", cb -> usbHelper.softFixAndReadLog(cb));
                } else if (which == 5) {
                    ble.sendFix(0);
                } else if (which == 6) {
                    ble.sendFix(1);
                } else if (which == 7) {
                    showLastCrashLog();
                }
            })
            .setNegativeButton("Đóng", null)
            .show();
    }

    private void showLastCrashLog() {
        File f = new File(getFilesDir(), "last_crash.txt");
        String txt = "Chưa ghi nhận lỗi văng App nào.";
        if (f.exists() && f.length() > 0) {
            try {
                byte[] b = readFileBytes(f);
                txt = new String(b, StandardCharsets.UTF_8);
                if (txt.length() > 4000) txt = txt.substring(0, 4000);
            } catch (Exception e) {
                txt = "Lỗi đọc log: " + e.getMessage();
            }
        }
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("Log lỗi App")
            .setMessage(txt)
            .setPositiveButton("OK", null)
            .setNeutralButton("Xoá log", (d, w) -> { try { f.delete(); } catch (Exception ignored) {} })
            .show();
    }

    private interface UsbRunner { void run(UsbStickS3.Callback cb); }

    private void dismissUsbProgress() {
        try {
            if (usbProgressDialog != null && usbProgressDialog.isShowing()) {
                usbProgressDialog.dismiss();
            }
        } catch (Exception ignored) {}
        usbProgressDialog = null;
        usbProgressMsg = null;
    }

    private void runUsbAction(String initialMsg, UsbRunner runner) {
        if (usbActionBusy) {
            toast("Đang thực hiện tác vụ USB-C...");
            return;
        }
        usbActionBusy = true;
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) { usbActionBusy = false; return; }
            tvStatus.setText(initialMsg);
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(20), dp(16), dp(20), dp(16));
            usbProgressMsg = GlassUi.text(this, initialMsg, 12.8f, GlassUi.C_TEXT, false);
            box.addView(usbProgressMsg);
            dismissUsbProgress();
            usbProgressDialog = new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("Xử lý USB-C")
                .setView(box)
                .setCancelable(false)
                .create();
            usbProgressDialog.show();
        });

        runner.run(new UsbStickS3.Callback() {
            @Override
            public void onProgress(String msg) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (tvStatus != null) tvStatus.setText(msg);
                    if (tvDocFile != null) tvDocFile.setText(msg);
                    if (usbProgressMsg != null) usbProgressMsg.setText(msg);
                });
            }

            @Override
            public void onDone(boolean ok, String summary, String log) {
                usbActionBusy = false;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    dismissUsbProgress();
                    if (tvStatus != null) tvStatus.setText(ok ? "Hoàn tất" : "Lỗi USB-C");
                    if (tvDocFile != null) tvDocFile.setText(summary);
                    String body = summary;
                    if (log != null && !log.trim().isEmpty()) {
                        body += "\n\n" + log;
                    }
                    new AlertDialog.Builder(MainActivity.this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                        .setTitle(ok ? "Hoàn tất" : "Thông báo")
                        .setMessage(body)
                        .setPositiveButton("OK", null)
                        .show();
                });
            }
        });
    }

    // =========================================================================
    // Hot-Injected AI Web JS Bridge
    // =========================================================================
    private void injectHotBridge() {
        String script = hotUpdater.readHotFile("gemini_bridge.js");
        if (!script.isEmpty()) {
            webView.evaluateJavascript(script + "\nif(window.__sticks3&&window.__sticks3.setAutoPush)window.__sticks3.setAutoPush(" + autoPushWeb + ");", null);
        }
    }

    private void ensureBridgeThen(Runnable action) {
        String script = hotUpdater.readHotFile("gemini_bridge.js");
        if (script.isEmpty()) {
            action.run();
            return;
        }
        webView.evaluateJavascript(script + "\nif(window.__sticks3&&window.__sticks3.setAutoPush)window.__sticks3.setAutoPush(" + autoPushWeb + ");", v -> action.run());
    }

    private void extractGeminiAndSend() {
        ensureBridgeThen(() -> webView.evaluateJavascript("window.__sticks3 ? window.__sticks3.extractLatest() : ''", value -> {
            if (value == null || value.equals("null")) {
                tvWebInfo.setText("Chưa có câu trả lời");
                return;
            }
            try {
                String text = new JSONArray("[" + value + "]").getString(0);
                text = OfficeConverter.normalizeLatex(text);
                if (text.isEmpty()) {
                    tvWebInfo.setText("Chưa có câu trả lời");
                    return;
                }
                etPasteTitle.setText("AI");
                etPasteBody.setText(text);
                pushToStickS3("AI", text, saveWebToFlash);
            } catch (Exception e) {
                tvWebInfo.setText("Lỗi đọc: " + e.getMessage());
            }
        }));
    }

    private String getAiSiteUrl(int site) {
        if (site == 1) return hotConfig.optString("chatgptUrl", "https://chatgpt.com");
        if (site == 2) return hotConfig.optString("duckAiUrl", "https://duck.ai");
        return hotConfig.optString("geminiUrl", "https://gemini.google.com/app");
    }

    private void sendDocTextToAi(String fileName, String rawText) {
        String md = OfficeConverter.normalizeLatex(rawText);
        if (md.isEmpty()) {
            toast("Nội dung trống");
            return;
        }
        pendingAutoUploadUri = null;
        switchTab(0);
        setTopAiStatus("Đang gửi tệp AI...");
        tvWebInfo.setText("Đang gửi tệp vào AI...");
        ble.sendStatus("Đang gửi tệp AI...");
        ensureBridgeThen(() -> {
            String js = "window.__sticks3.sendFileAsText(" + JSONObject.quote(fileName) + "," +
                JSONObject.quote(md) + ",true," + hotConfig.toString() + ")";
            webView.evaluateJavascript(js, null);
        });
    }

    private void runGeminiAutoText(String question) {
        pendingAutoUploadUri = null;
        switchTab(0);
        String qShort = question.length() > 24 ? question.substring(0, 24) + "..." : question;
        setTopAiStatus("Đang gửi AI...");
        tvWebInfo.setText("Hỏi AI: " + qShort);
        ble.sendStatus("Đang gửi AI...");
        ensureBridgeThen(() -> {
            String js = "window.__sticks3.askText(" + JSONObject.quote(question) + "," + hotConfig.toString() + ")";
            webView.evaluateJavascript(js, null);
        });
    }

    private void runGeminiAutoAudio(File wavFile) {
        if (wavFile == null || !wavFile.exists()) {
            releaseWakeLock();
            return;
        }
        lastRecognizedQuery = "";
        switchTab(0);
        setTopAiStatus("Đang gửi ghi âm AI...");
        tvWebInfo.setText("Đang gửi WAV lên Gemini...");
        ble.sendStatus("Đang gửi ghi âm AI...");
        pendingAutoUploadUri = Uri.fromFile(wavFile);
        new Thread(() -> {
            try {
                byte[] wavBytes = readFileBytes(wavFile);
                String b64 = Base64.encodeToString(wavBytes, Base64.NO_WRAP);
                runOnUiThread(() -> ensureBridgeThen(() -> {
                    String js = "window.__sticks3.askAudio(" + JSONObject.quote(b64) + ",'sticks3_voice.wav'," + hotConfig.toString() + ")";
                    webView.evaluateJavascript(js, null);
                }));
            } catch (Exception e) {
                runOnUiThread(() -> {
                    pendingAutoUploadUri = null;
                    tvWebInfo.setText("Lỗi WAV: " + e.getMessage());
                    ble.sendStatus("Lỗi WAV");
                    releaseWakeLock();
                });
            }
        }).start();
    }

    private class GeminiJsBridge {
        @JavascriptInterface
        public void onGeminiStatus(String msg) {
            runOnUiThread(() -> {
                setTopAiStatus(msg);
                tvWebInfo.setText(msg);
                ble.sendStatus(msg);
            });
        }

        @JavascriptInterface
        public void onGeminiDone(String title, String markdown) {
            runOnUiThread(() -> {
                pendingAutoUploadUri = null;
                releaseWakeLock();
                String clean = OfficeConverter.normalizeLatex(markdown);
                if (clean.isEmpty()) {
                    tvWebInfo.setText("AI trả về rỗng");
                    ble.sendStatus("AI trả về rỗng");
                    return;
                }
                // Deduplicate identical AI reply within 8s so Lưu + Tự gửi never flood/bootloop S3
                String sig = clean.hashCode() + ":" + clean.length();
                long nowMs = System.currentTimeMillis();
                if (sig.equals(lastGeminiDoneSig) && (nowMs - lastGeminiDoneAt) < 8000L) {
                    return;
                }
                lastGeminiDoneSig = sig;
                lastGeminiDoneAt = nowMs;

                String outTitle = (title == null || title.trim().isEmpty()) ? "AI" : title.trim();
                if (saveWebToFlash && "AI".equals(outTitle)) {
                    outTitle = "AI_" + new java.text.SimpleDateFormat("HHmmss", Locale.ROOT).format(new java.util.Date());
                }
                etPasteTitle.setText(outTitle);
                etPasteBody.setText(clean);
                pushToStickS3(outTitle, clean, saveWebToFlash);
            });
        }

        @JavascriptInterface
        public void onGeminiError(String err) {
            runOnUiThread(() -> {
                pendingAutoUploadUri = null;
                releaseWakeLock();
                tvWebInfo.setText("Lỗi AI: " + err);
                setTopAiStatus("Lỗi AI");
                ble.sendStatus("Lỗi AI");
                toast(err);
                mainHandler.postDelayed(MainActivity.this::restoreTopConnStatus, 2000);
            });
        }

        @JavascriptInterface
        public void onGeminiNeedLoginFallback(String reason) {
            runOnUiThread(() -> {
                pendingAutoUploadUri = null;
                if (lastRecognizedQuery != null && !lastRecognizedQuery.isEmpty()) {
                    String q = lastRecognizedQuery;
                    lastRecognizedQuery = "";
                    tvWebInfo.setText("Chuyển Wiki: " + q);
                    ble.sendStatus("Tra Wiki...");
                    searchWikiAndSend(q);
                    return;
                }
                releaseWakeLock();
                tvWebInfo.setText(reason);
                ble.sendStatus("Cần đăng nhập");
                toast(reason);
            });
        }
    }

    // =========================================================================
    // Speech Recognition, File Loading, Session Export/Import & Wiki
    // =========================================================================
    private void startPhoneSpeech(int target) {
        speechTarget = target;
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN");
        i.putExtra(RecognizerIntent.EXTRA_PROMPT, "Nói câu hỏi...");
        try {
            startActivityForResult(i, REQ_SPEECH);
        } catch (Exception e) {
            toast("Chưa bật Voice Typing");
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_WEB_FILE) {
            if (webFileCallback != null) {
                Uri[] results = WebChromeClient.FileChooserParams.parseResult(res, data);
                webFileCallback.onReceiveValue(results);
                webFileCallback = null;
            }
            return;
        }
        if (res != RESULT_OK || data == null) return;

        if (req == REQ_SPEECH) {
            ArrayList<String> list = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (list != null && !list.isEmpty()) {
                String q = list.get(0).trim();
                if (speechTarget == 0) {
                    copyToClipboard(q);
                    runGeminiAutoText(q);
                } else {
                    etQuery.setText(q);
                    searchWikiAndSend(q);
                }
            }
        } else if (req == REQ_DOC) {
            Uri uri = data.getData();
            if (uri != null) loadDocFromUri(uri, false);
        } else if (req == REQ_AI_FILE) {
            Uri uri = data.getData();
            if (uri != null) loadDocFromUri(uri, true);
        } else if (req == REQ_EXPORT_SESSION) {
            Uri uri = data.getData();
            if (uri != null) {
                try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                    boolean ok = os != null && AiSessionCache.exportToStream(this, os);
                    toast(ok ? "Đã xuất phiên AI" : "Lỗi xuất phiên");
                } catch (Exception e) {
                    toast("Lỗi xuất: " + e.getMessage());
                }
            }
        } else if (req == REQ_WALLPAPER) {
            Uri uri = data.getData();
            if (uri != null) openWallpaperCropDialog(uri);
        } else if (req == REQ_IMPORT_SESSION) {
            Uri uri = data.getData();
            if (uri != null) {
                try (InputStream is = getContentResolver().openInputStream(uri)) {
                    String summary = is != null ? AiSessionCache.importFromStream(this, is) : null;
                    if (summary != null) {
                        if (tvSessionInfo != null) tvSessionInfo.setText(summary);
                        toast(summary);
                    } else {
                        toast("Tệp DB không hợp lệ (.zip)");
                    }
                } catch (Exception e) {
                    toast("Lỗi nhập: " + e.getMessage());
                }
            }
        }
    }

    private void openWallpaperCropDialog(Uri uri) {
        toast("Đang mở ảnh...");
        new Thread(() -> {
            try {
                final Bitmap bmp = WallpaperCropView.decodeSampledFromUri(this, uri, 1600);
                runOnUiThread(() -> {
                    if (bmp == null) {
                        toast("Không đọc được ảnh");
                        return;
                    }
                    LinearLayout box = new LinearLayout(this);
                    box.setOrientation(LinearLayout.VERTICAL);
                    box.setPadding(dp(14), dp(10), dp(14), dp(8));

                    WallpaperCropView cropView = new WallpaperCropView(this);
                    cropView.setBitmap(bmp);
                    cropView.setAspectRatio(240, 135);

                    final TextView[] ratioPills = new TextView[2];
                    LinearLayout ratioRow = new LinearLayout(this);
                    ratioRow.setOrientation(LinearLayout.HORIZONTAL);
                    ratioRow.setGravity(Gravity.CENTER);
                    ratioRow.setPadding(0, 0, 0, dp(8));

                    Runnable updatePills = () -> {
                        boolean land = cropView.getTargetWidth() > cropView.getTargetHeight();
                        ratioPills[0].setBackground(GlassUi.glassRect(this, land ? 0x2AFFFFFF : GlassUi.C_GLASS_SUB, 99, land ? 0x48FFFFFF : GlassUi.C_BORDER_SUB, 1));
                        ratioPills[0].setTextColor(land ? GlassUi.C_TEXT : GlassUi.C_MUTED);
                        ratioPills[1].setBackground(GlassUi.glassRect(this, !land ? 0x2AFFFFFF : GlassUi.C_GLASS_SUB, 99, !land ? 0x48FFFFFF : GlassUi.C_BORDER_SUB, 1));
                        ratioPills[1].setTextColor(!land ? GlassUi.C_TEXT : GlassUi.C_MUTED);
                    };

                    ratioPills[0] = GlassUi.text(this, "Ngang 240×135 (16:9)", 11.2f, GlassUi.C_TEXT, true);
                    ratioPills[0].setGravity(Gravity.CENTER);
                    ratioPills[0].setPadding(dp(10), dp(6), dp(10), dp(6));
                    ratioPills[0].setOnClickListener(v -> {
                        cropView.setAspectRatio(240, 135);
                        updatePills.run();
                    });

                    ratioPills[1] = GlassUi.text(this, "Dọc 135×240 (9:16)", 11.2f, GlassUi.C_MUTED, true);
                    ratioPills[1].setGravity(Gravity.CENTER);
                    ratioPills[1].setPadding(dp(10), dp(6), dp(10), dp(6));
                    ratioPills[1].setOnClickListener(v -> {
                        cropView.setAspectRatio(135, 240);
                        updatePills.run();
                    });
                    updatePills.run();

                    ratioRow.addView(ratioPills[0], rowBtnLp(1f, 32, 0, 4));
                    ratioRow.addView(ratioPills[1], rowBtnLp(1f, 32, 4, 0));
                    box.addView(ratioRow);

                    LinearLayout.LayoutParams cvLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(270));
                    box.addView(cropView, cvLp);

                    LinearLayout zoomRow = new LinearLayout(this);
                    zoomRow.setOrientation(LinearLayout.HORIZONTAL);
                    zoomRow.setPadding(0, dp(8), 0, dp(4));
                    zoomRow.addView(GlassUi.ghostBtn(this, "Thu nhỏ", null, true, () -> cropView.zoomBy(0.8f)), rowBtnLp(1f, 34, 0, 4));
                    zoomRow.addView(GlassUi.ghostBtn(this, "Vừa khung", null, true, cropView::resetFit), rowBtnLp(1f, 34, 4, 4));
                    zoomRow.addView(GlassUi.ghostBtn(this, "Phóng to", null, true, () -> cropView.zoomBy(1.25f)), rowBtnLp(1f, 34, 4, 0));
                    box.addView(zoomRow);

                    TextView hint = GlassUi.text(this, "Kéo để di chuyển • Chụm 2 ngón để phóng to", 11f, GlassUi.C_MUTED, false);
                    hint.setGravity(Gravity.CENTER);
                    hint.setPadding(0, dp(2), 0, 0);
                    box.addView(hint);

                    AlertDialog dlg = new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                        .setTitle("Cắt ảnh nền StickS3")
                        .setView(box)
                        .setNegativeButton("Huỷ", (d, w) -> bmp.recycle())
                        .setPositiveButton("Đặt làm nền S3", (d, w) -> {
                            byte[] jpg = cropView.exportCroppedJpeg();
                            bmp.recycle();
                            if (jpg == null || jpg.length == 0) {
                                toast("Lỗi cắt ảnh");
                                return;
                            }
                            if (ble != null && ble.isConnected()) {
                                ble.sendWallpaper(jpg);
                                toast("Đang gửi ảnh nền (" + (jpg.length / 1024) + " KB)...");
                            } else if (usbHelper != null && usbHelper.hasConnectedStickS3()) {
                                usbHelper.sendWallpaperOverUsb(jpg, new UsbStickS3.Callback() {
                                    @Override public void onProgress(String msg) { toast(msg); }
                                    @Override public void onDone(boolean ok, String summary, String log) { toast(summary); }
                                });
                            } else {
                                toast("Chưa kết nối S3 (BLE hoặc USB-C)");
                            }
                        })
                        .create();
                    dlg.show();
                });
            } catch (Exception e) {
                runOnUiThread(() -> toast("Lỗi mở ảnh: " + e.getMessage()));
            }
        }).start();
    }

    private void loadDocFromUri(Uri uri, boolean sendToAiAfter) {
        String fname = queryDisplayName(uri);
        selectedDocName = fname;
        if (!sendToAiAfter) switchTab(1);
        tvDocFile.setText("Đang đọc: " + fname);
        if (sendToAiAfter) tvWebInfo.setText("Đang đọc: " + fname);
        new Thread(() -> {
            try (InputStream is = getContentResolver().openInputStream(uri)) {
                String md = OfficeConverter.readFileToMarkdown(is, fname);
                runOnUiThread(() -> {
                    etDocPreview.setText(md);
                    int totalBytes = md.getBytes(StandardCharsets.UTF_8).length;
                    String totalKb = String.format(Locale.ROOT, "%.1f", totalBytes / 1024.0);
                    tvDocFile.setText(fname + " (" + totalKb + " KB" +
                        (totalBytes > MAX_DOC_BYTES ? " • quá 395 KB" : "") + ")");
                    if (sendToAiAfter) {
                        sendDocTextToAi(fname, md);
                    } else if (autoSendDoc && !md.isEmpty()) {
                        pushToStickS3(fname, md, false);
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    String err = "Lỗi đọc tệp: " + e.getMessage();
                    tvDocFile.setText(err);
                    if (sendToAiAfter) tvWebInfo.setText(err);
                });
            }
        }).start();
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) return c.getString(idx);
            }
        } catch (Exception ignored) {}
        String path = uri.getLastPathSegment();
        return (path != null && !path.isEmpty()) ? path : "tai_lieu.md";
    }

    private void searchWikiAndSend(String q) {
        if (q == null || q.isEmpty()) { toast("Nhập câu hỏi"); return; }
        tvSearchStatus.setText("Đang tra Wiki...");
        ble.sendStatus("Đang tra Wiki...");
        new Thread(() -> {
            try {
                String sUrl = "https://vi.wikipedia.org/w/api.php?action=query&list=search&srlimit=1&format=json&srsearch=" +
                    URLEncoder.encode(q, "UTF-8");
                JSONObject sr = new JSONObject(httpGet(sUrl));
                JSONArray hits = sr.getJSONObject("query").getJSONArray("search");
                if (hits.length() == 0) {
                    runOnUiThread(() -> {
                        tvSearchStatus.setText("Không thấy trên Wiki");
                        if (autoModeEnabled) runGeminiAutoText(q);
                    });
                    return;
                }
                JSONObject hit = hits.getJSONObject(0);
                String title = hit.getString("title");
                int pageId = hit.getInt("pageid");
                String eUrl = "https://vi.wikipedia.org/w/api.php?action=query&prop=extracts&exintro=1&explaintext=1&format=json&pageids=" + pageId;
                JSONObject er = new JSONObject(httpGet(eUrl));
                JSONObject pages = er.getJSONObject("query").getJSONObject("pages");
                Iterator<String> it = pages.keys();
                String extract = it.hasNext() ? pages.getJSONObject(it.next()).optString("extract", "").trim() : "";
                if (extract.isEmpty()) {
                    runOnUiThread(() -> {
                        tvSearchStatus.setText("Chưa có tóm tắt");
                        releaseWakeLock();
                    });
                    return;
                }
                if (extract.length() > 3000) extract = extract.substring(0, 3000) + "...";
                String md = "# " + title + "\n\n" + extract + "\n\n---\nWikipedia tiếng Việt";
                runOnUiThread(() -> {
                    releaseWakeLock();
                    etPasteTitle.setText(title);
                    etPasteBody.setText(md);
                    pushToStickS3(title, md, savePasteToFlash);
                    tvSearchStatus.setText("Đã gửi: " + title);
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    releaseWakeLock();
                    tvSearchStatus.setText("Lỗi mạng: " + e.getMessage());
                    ble.sendStatus("Lỗi mạng");
                });
            }
        }).start();
    }

    private void askOnGeminiTab() {
        String q = etQuery.getText().toString().trim();
        if (!q.isEmpty()) {
            copyToClipboard(q);
            runGeminiAutoText(q);
        } else {
            switchTab(0);
        }
    }

    private String httpGet(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(10000);
        conn.setRequestProperty("User-Agent", "StickS3Companion/" + HotUpdater.NATIVE_VERSION_NAME);
        try (InputStream is = conn.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    private void handleIncomingIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_VIEW.equals(action) && intent.getData() != null) {
            loadDocFromUri(intent.getData(), false);
            return;
        }
        if (Intent.ACTION_SEND.equals(action)) {
            Uri stream = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (stream != null) {
                loadDocFromUri(stream, false);
                return;
            }
            String shared = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (shared != null && !shared.trim().isEmpty()) {
                String md = OfficeConverter.normalizeLatex(shared);
                switchTab(2);
                etPasteTitle.setText("Chia_se");
                etPasteBody.setText(md);
                if (isS3Available()) {
                    pushToStickS3("Chia_se", md, false);
                } else {
                    toast("Đã nạp nội dung chia sẻ");
                }
            }
        }
    }

    private void playLastVoice() {
        if (lastWavFile == null || !lastWavFile.exists()) return;
        stopAudio();
        try {
            mediaPlayer = new MediaPlayer();
            mediaPlayer.setDataSource(lastWavFile.getAbsolutePath());
            mediaPlayer.prepare();
            mediaPlayer.start();
        } catch (Exception e) {
            toast("Lỗi phát âm thanh");
        }
    }

    private void stopAudio() {
        if (mediaPlayer != null) {
            try { mediaPlayer.stop(); mediaPlayer.release(); } catch (Exception ignored) {}
            mediaPlayer = null;
        }
    }

    // =========================================================================
    // BleManager.Listener Callbacks
    // =========================================================================
    @Override
    public void onState(String msg, boolean connected) {
        RemoteDebugBridge.log("BLE: " + msg);
        tvStatus.setText(msg);
        tvStatus.setTextColor(connected ? GlassUi.C_OK : GlassUi.C_MUTED);
        if (vStatusDot != null) {
            vStatusDot.setBackground(GlassUi.statusDot(this, connected ? GlassUi.C_OK : GlassUi.C_SUBTLE));
        }
        btnConn.setText(connected ? "Ngắt" : "Kết nối");
        btnConn.setBackground(GlassUi.btnBg(
            this,
            connected ? GlassUi.C_SURFACE_BTN : GlassUi.C_ACC,
            connected ? 0x24FFFFFF : 0x33FFFFFF,
            99));
        btnConn.setPadding(dp(13), dp(7), dp(13), dp(7));
        btnConn.setTextColor(connected ? GlassUi.C_TEXT : GlassUi.C_DARK_TXT);
        Drawable ic = GlassIcons.get(this, GlassIcons.Kind.CONNECT, connected ? GlassUi.C_TEXT : GlassUi.C_DARK_TXT, 14);
        btnConn.setCompoundDrawables(ic, null, null, null);
        applyKeepScreenFlag();
    }

    @Override
    public void onBattery(int pct, boolean charging) {
        lastBatPct = pct;
        lastBatCharging = charging;
        tvStatus.setText("Pin " + pct + "%" + (charging ? " • đang sạc" : ""));
        tvStatus.setTextColor(GlassUi.C_OK);
        if (vStatusDot != null) vStatusDot.setBackground(GlassUi.statusDot(this, GlassUi.C_OK));
    }

    @Override
    public void onVoiceProgress(int pct) {
        String s = "Nhận âm thanh: " + pct + "%";
        tvVoiceStatus.setText(s);
        tvWebInfo.setText(s);
    }

    @Override
    public void onVoiceStreaming(int bytesReceived, int elapsedMs) {
        if (!voiceStreamingActive) {
            voiceStreamingActive = true;
            lastSentCaption = "";
        }
        String s = String.format(Locale.ROOT, "Đang thu: %.1fs (%d KB)", elapsedMs / 1000.0, bytesReceived / 1024);
        if (lastSentCaption.isEmpty()) {
            tvVoiceStatus.setText(s);
            tvWebInfo.setText(s);
        }
    }

    @Override
    public void onVoicePartial(byte[] adpcmSnapshot, int sampleRate, int elapsedMs) {
        if (!voiceStreamingActive || adpcmSnapshot == null || adpcmSnapshot.length < 4000) return;
        if (!partialSttBusy.compareAndSet(false, true)) return;

        new Thread(() -> {
            try {
                short[] fullPcm = ImaAdpcm.decodeToPcmOnly(adpcmSnapshot);
                if (fullPcm.length < 4000) {
                    partialSttBusy.set(false);
                    return;
                }
                // Decode at most the trailing ~12s (192000 samples @ 16kHz) so live captions stay responsive
                int maxSamples = 192000;
                short[] slice = (fullPcm.length > maxSamples)
                    ? java.util.Arrays.copyOfRange(fullPcm, fullPcm.length - maxSamples, fullPcm.length)
                    : fullPcm;
                LocalSttEngine.transcribe(MainActivity.this, slice, sampleRate, new LocalSttEngine.Callback() {
                    @Override
                    public void onResult(String text) {
                        partialSttBusy.set(false);
                        if (!voiceStreamingActive) return;
                        String clean = (text == null) ? "" : text.trim();
                        if (clean.isEmpty() || clean.equals(lastSentCaption)) return;
                        lastSentCaption = clean;
                        tvVoiceStatus.setText(clean);
                        tvWebInfo.setText(clean);
                        if (ble != null && ble.isConnected()) {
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
        tvVoiceStatus.setText("Đã huỷ thu");
        tvWebInfo.setText("Đã huỷ thu");
    }

    @Override
    public void onVoiceReceived(short[] pcm, byte[] wavBytes, int sampleRate, int durationMs) {
        voiceStreamingActive = false;
        lastSentCaption = "";
        try {
            File f = new File(getCacheDir(), "sticks3_voice.wav");
            try (FileOutputStream fos = new FileOutputStream(f)) {
                fos.write(wavBytes);
            }
            lastWavFile = f;
            lastPcm = pcm;
            lastSampleRate = sampleRate;
            btnPlayVoice.setEnabled(true);
            btnTranscribeLast.setEnabled(true);
            String msg = String.format(Locale.ROOT, "Đã nhận %.1fs (%d KB)", durationMs / 1000.0, wavBytes.length / 1024);
            tvVoiceStatus.setText(msg);

            if (!autoModeEnabled) {
                tvWebInfo.setText(msg);
                switchTab(2);
                return;
            }

            acquireWakeLock();
            if (voiceRoute == 3) {
                runGeminiAutoAudio(f);
                return;
            }

            ble.sendStatus("Đang dịch chữ...");
            tvWebInfo.setText("Đang dịch offline...");
            LocalSttEngine.transcribe(this, pcm, sampleRate, new LocalSttEngine.Callback() {
                @Override
                public void onResult(String text) {
                    lastRecognizedQuery = text;
                    etQuery.setText(text);
                    etPasteTitle.setText("Ghi_am");
                    etPasteBody.setText(text);
                    tvVoiceStatus.setText(text);
                    if (voiceRoute == 1) {
                        releaseWakeLock();
                        pushToStickS3("Ghi_am", text, savePasteToFlash);
                    } else if (voiceRoute == 2) {
                        searchWikiAndSend(text);
                    } else {
                        runGeminiAutoText(text);
                    }
                }

                @Override
                public void onError(String reason) {
                    long silenceMs = hotConfig.optLong("sttSilenceMs", 2800L);
                    tvVoiceStatus.setText("Fallback STT (" + reason + ")");
                    AudioTranscriber.transcribePcm(MainActivity.this, pcm, sampleRate, silenceMs, new AudioTranscriber.Callback() {
                        @Override
                        public void onResult(String text) {
                            runOnUiThread(() -> {
                                lastRecognizedQuery = text;
                                etQuery.setText(text);
                                tvVoiceStatus.setText(text);
                                if (voiceRoute == 1) {
                                    releaseWakeLock();
                                    pushToStickS3("Ghi_am", text, savePasteToFlash);
                                } else if (voiceRoute == 2) {
                                    searchWikiAndSend(text);
                                } else {
                                    runGeminiAutoText(text);
                                }
                            });
                        }

                        @Override
                        public void onFallbackNeeded(String fbReason) {
                            runOnUiThread(() -> {
                                tvVoiceStatus.setText("Gửi WAV trực tiếp");
                                runGeminiAutoAudio(f);
                            });
                        }
                    });
                }
            });
        } catch (Exception e) {
            releaseWakeLock();
            tvVoiceStatus.setText("Lỗi WAV: " + e.getMessage());
            ble.sendStatus("Lỗi âm thanh");
        }
    }

    @Override
    public void onTextProgress(int sentBytes, int totalBytes, int pct) {
        String s = String.format(Locale.ROOT, "Đang gửi S3: %d%% (%.1f/%.1f KB)",
            pct, sentBytes / 1024.0, totalBytes / 1024.0);
        setTopAiStatus("Đang gửi S3: " + pct + "%");
        if (tvDocFile != null) tvDocFile.setText(s);
        if (tvWebInfo != null) tvWebInfo.setText(s);
    }

    @Override
    public void onTextSent(boolean ok, String info) {
        RemoteDebugBridge.log("TX " + (ok ? "OK" : "FAIL") + ": " + info);
        toast(info);
        setTopAiStatus(ok ? "Đã gửi S3" : "Lỗi gửi S3");
        if (tvDocFile != null) tvDocFile.setText(info);
        if (tvWebInfo != null) tvWebInfo.setText(info);
        if (tvSearchStatus != null) tvSearchStatus.setText(info);
        mainHandler.postDelayed(this::restoreTopConnStatus, 1500);
        if (ok && pendingSaveDocRefresh) {
            pendingSaveDocRefresh = false;
            mainHandler.postDelayed(() -> {
                if (ble != null && !ble.isSending()) refreshS3DocList();
            }, 1400);
        } else {
            pendingSaveDocRefresh = false;
        }
    }

    @Override
    public void onDocListReceived(long usedBytes, long totalBytes, List<String[]> docs) {
        renderS3DocList(usedBytes, totalBytes, docs, "BLE");
    }

    // =========================================================================
    // Layout Helpers
    // =========================================================================
    private int dp(float v) {
        return GlassUi.dp(this, v);
    }

    private LinearLayout.LayoutParams rowBtnLp(float w, int hDp, int leftDp, int rightDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(hDp), w);
        lp.leftMargin = dp(leftDp);
        lp.rightMargin = dp(rightDp);
        return lp;
    }

    private LinearLayout.LayoutParams weightLp(float w, int hDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(hDp), w);
        lp.setMargins(dp(2.5f), 0, dp(2.5f), 0);
        return lp;
    }

    private LinearLayout.LayoutParams wrapLp(int marginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(marginDp), 0, dp(marginDp), 0);
        return lp;
    }

    private LinearLayout.LayoutParams matchWrapLp(int topDp, int bottomDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        lp.bottomMargin = dp(bottomDp);
        return lp;
    }

    private void copyToClipboard(String txt) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("StickS3", txt));
    }

    private static byte[] readFileBytes(File f) throws Exception {
        try (FileInputStream fis = new FileInputStream(f); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) != -1) baos.write(buf, 0, n);
            return baos.toByteArray();
        }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
