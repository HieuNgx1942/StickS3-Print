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

    private static final String PREFS = "sticks3_prefs";
    private static final String KEY_AUTO_MODE     = "auto_mode";
    private static final String KEY_AUTO_PUSH_WEB = "auto_push_web";
    private static final String KEY_VOICE_ROUTE   = "voice_route";
    private static final String KEY_KEEP_SCREEN   = "keep_screen";
    private static final String KEY_AI_SITE       = "ai_site";

    private static final int MAX_DOC_BYTES = 395000;

    private BleManager ble;
    private UsbStickS3 usbHelper;
    private RemoteDebugBridge remoteBridge;
    private HotUpdater hotUpdater;
    private JSONObject hotConfig = new JSONObject();
    private SharedPreferences prefs;
    private PowerManager.WakeLock wakeLock;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private TextView tvStatus;
    private TextView tvTopAiPill;
    private Button btnConn;
    private Button[] tabBtns = new Button[4];
    private View[] tabViews = new View[4];

    // Tab 0: AI
    private WebView webView;
    private Switch swSaveWeb;
    private Switch swAutoPushWeb;
    private TextView tvWebInfo;
    private Uri pendingAutoUploadUri = null;
    private ValueCallback<Uri[]> webFileCallback = null;
    private long lastSessionBackupMs = 0L;

    // Tab 1: Tài liệu
    private TextView tvDocFile;
    private EditText etDocPreview;
    private Switch swAutoSendDoc;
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
    private Switch swSavePaste;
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
    private String lastRecognizedQuery = "";
    private volatile boolean voiceStreamingActive = false;
    private final AtomicBoolean partialSttBusy = new AtomicBoolean(false);
    private String lastSentCaption = "";
    private int lastBatPct = -1;
    private boolean lastBatCharging = false;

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
                tvStatus.setText("Đã nối • Pin " + lastBatPct + "%" + (lastBatCharging ? " (sạc)" : ""));
            } else {
                tvStatus.setText("Đã kết nối StickS3");
            }
            tvStatus.setTextColor(GlassUi.C_OK);
        } else {
            tvStatus.setText("Chưa kết nối");
            tvStatus.setTextColor(GlassUi.C_MUTED);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        autoModeEnabled = prefs.getBoolean(KEY_AUTO_MODE, true);
        autoPushWeb = prefs.getBoolean(KEY_AUTO_PUSH_WEB, true);
        voiceRoute = prefs.getInt(KEY_VOICE_ROUTE, 0);
        aiSite = prefs.getInt(KEY_AI_SITE, 0);
        keepScreenOn = prefs.getBoolean(KEY_KEEP_SCREEN, true);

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
    // Mica / Liquid Glass Shell (Tabs: AI | Tài liệu | Giọng nói | Hệ thống)
    // =========================================================================
    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(GlassUi.micaBackground());

        // Top glass header bar
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setBackground(GlassUi.glassRect(this, GlassUi.C_GLASS_BAR, 0, GlassUi.C_BORDER, 0));
        top.setPadding(dp(14), dp(10), dp(12), dp(8));
        top.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView tvTitle = GlassUi.text(this, "StickS3", 16f, GlassUi.C_TEXT, true);
        tvStatus = GlassUi.text(this, "Chưa kết nối", 11.0f, GlassUi.C_MUTED, false);
        tvStatus.setSingleLine(true);
        titleCol.addView(tvTitle);
        titleCol.addView(tvStatus);

        LinearLayout centerSlot = new LinearLayout(this);
        centerSlot.setGravity(Gravity.CENTER);
        centerSlot.setPadding(dp(6), 0, dp(6), 0);
        centerSlot.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tvTopAiPill = GlassUi.text(this, "", 10.5f, GlassUi.C_TEXT, true);
        tvTopAiPill.setSingleLine(true);
        tvTopAiPill.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tvTopAiPill.setGravity(Gravity.CENTER);
        tvTopAiPill.setBackground(GlassUi.glassRect(this, GlassUi.C_GLASS_SUB, 12, GlassUi.C_BORDER, 1));
        tvTopAiPill.setPadding(dp(8), dp(3), dp(8), dp(3));
        tvTopAiPill.setVisibility(View.GONE);
        centerSlot.addView(tvTopAiPill);

        Button btnFix = GlassUi.button(
            this, "Sửa", 0x14FFFFFF, GlassUi.C_TEXT, GlassUi.C_BORDER,
            GlassIcons.Kind.WRENCH, true, this::showFixDialog);
        LinearLayout.LayoutParams fixLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fixLp.rightMargin = dp(6);

        btnConn = GlassUi.button(
            this, "Kết nối", GlassUi.C_ACC, GlassUi.C_DARK_TXT, 0x44FFFFFF,
            GlassIcons.Kind.CONNECT, true, () -> {
                if (ble.isConnected()) {
                    ble.disconnect();
                } else {
                    requestNeededPermissions();
                }
            });

        top.addView(titleCol);
        top.addView(centerSlot);
        top.addView(btnFix, fixLp);
        top.addView(btnConn);
        root.addView(top);

        // Glass segmented tab bar
        LinearLayout tabWrap = new LinearLayout(this);
        tabWrap.setOrientation(LinearLayout.HORIZONTAL);
        tabWrap.setBackground(GlassUi.glassRect(this, 0x880B1322, 14, GlassUi.C_BORDER, 1));
        tabWrap.setPadding(dp(4), dp(4), dp(4), dp(4));
        LinearLayout.LayoutParams twLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        twLp.setMargins(dp(10), dp(4), dp(10), dp(6));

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
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
            b.setMinHeight(0);
            b.setMinimumHeight(0);
            b.setPadding(dp(4), dp(7), dp(4), dp(7));
            b.setTag(icons[i]);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(2), 0, dp(2), 0);
            b.setLayoutParams(lp);
            b.setOnClickListener(v -> switchTab(idx));
            tabBtns[i] = b;
            tabWrap.addView(b);
        }
        root.addView(tabWrap, twLp);

        // Content container
        FrameLayout content = new FrameLayout(this);
        content.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        tabViews[0] = buildAiTab();
        tabViews[1] = buildDocTab();
        tabViews[2] = buildVoiceTab();
        tabViews[3] = buildSystemTab();
        for (View v : tabViews) content.addView(v);
        root.addView(content);

        setContentView(root);
        switchTab(0);
    }

    private void switchTab(int idx) {
        for (int i = 0; i < 4; i++) {
            boolean active = (i == idx);
            tabViews[i].setVisibility(active ? View.VISIBLE : View.GONE);
            tabBtns[i].setBackground(GlassUi.tabBg(this, active));
            int fg = active ? GlassUi.C_TEXT : GlassUi.C_MUTED;
            tabBtns[i].setTextColor(fg);
            tabBtns[i].setTypeface(Typeface.DEFAULT, active ? Typeface.BOLD : Typeface.NORMAL);
            GlassIcons.Kind kind = (GlassIcons.Kind) tabBtns[i].getTag();
            Drawable ic = GlassIcons.get(this, kind, fg, 14);
            tabBtns[i].setCompoundDrawables(null, ic, null, null);
            tabBtns[i].setCompoundDrawablePadding(dp(2));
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

        tvWebInfo = GlassUi.text(this, "Sẵn sàng", 11f, GlassUi.C_MUTED, false);
        tvWebInfo.setBackgroundColor(GlassUi.C_GLASS_BAR);
        tvWebInfo.setPadding(dp(12), dp(5), dp(12), dp(2));
        box.addView(tvWebInfo);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(GlassUi.C_GLASS_BAR);
        bar.setPadding(dp(8), dp(5), dp(8), dp(9));
        bar.setGravity(Gravity.CENTER_VERTICAL);

        Button bPhoneMic = GlassUi.button(this, "Nói", 0x22FFFFFF, GlassUi.C_TEXT, GlassUi.C_BORDER,
            GlassIcons.Kind.MIC, true, () -> startPhoneSpeech(0));
        Button bS3Mic = GlassUi.button(this, "S3", 0x22FFFFFF, GlassUi.C_TEXT, GlassUi.C_BORDER,
            GlassIcons.Kind.CHIP, true, () -> {
                ble.triggerRemoteMic();
                tvWebInfo.setText("Đang gọi micro S3...");
            });
        Button bFileAi = GlassUi.button(this, "Tệp", 0x22FFFFFF, GlassUi.C_TEXT, GlassUi.C_BORDER,
            GlassIcons.Kind.FILE, true, () -> {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                startActivityForResult(i, REQ_AI_FILE);
            });

        swAutoPushWeb = GlassUi.glassSwitch(this, "Tự gửi", autoPushWeb);
        swAutoPushWeb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        swAutoPushWeb.setOnCheckedChangeListener((b, ch) -> {
            autoPushWeb = ch;
            prefs.edit().putBoolean(KEY_AUTO_PUSH_WEB, ch).apply();
            if (webView != null) {
                webView.evaluateJavascript("if(window.__sticks3&&window.__sticks3.setAutoPush)window.__sticks3.setAutoPush(" + ch + ");", null);
            }
        });

        swSaveWeb = GlassUi.glassSwitch(this, "Lưu", false);
        swSaveWeb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);

        Button bPush = GlassUi.button(this, "Gửi", GlassUi.C_ACC, GlassUi.C_DARK_TXT, 0x33FFFFFF,
            GlassIcons.Kind.SEND, true, this::extractGeminiAndSend);

        bar.addView(bPhoneMic, weightLp(0.85f, 36));
        bar.addView(bS3Mic, weightLp(0.75f, 36));
        bar.addView(bFileAi, weightLp(0.8f, 36));
        bar.addView(swAutoPushWeb, wrapLp(4));
        bar.addView(swSaveWeb, wrapLp(4));
        bar.addView(bPush, weightLp(0.85f, 36));
        box.addView(bar);
        return box;
    }

    // =========================================================================
    // Tab 1: Tài liệu & Bộ nhớ S3
    // =========================================================================
    private View buildDocTab() {
        ScrollView sv = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(12), dp(8), dp(12), dp(18));

        LinearLayout c = GlassUi.card(this, "Tài liệu");
        Button pick = GlassUi.primaryBtn(this, "Chọn tệp", GlassIcons.Kind.FILE, () -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_DOC);
        });
        c.addView(pick, matchWrapLp(0, 4));

        swAutoSendDoc = GlassUi.glassSwitch(this, "Tự gửi sau khi chọn", false);
        c.addView(swAutoSendDoc);

        tvDocFile = GlassUi.text(this, "Hỗ trợ docx, xlsx, pptx, doc, xls, ppt, odt, rtf, csv, html, txt, md", 11.2f, GlassUi.C_MUTED, false);
        tvDocFile.setPadding(0, dp(2), 0, dp(2));
        c.addView(tvDocFile);

        etDocPreview = GlassUi.edit(this, "Xem trước nội dung...", true);
        etDocPreview.setMinLines(8);
        c.addView(etDocPreview);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(9), 0, 0);
        row.addView(GlassUi.successBtn(this, "In RAM", GlassIcons.Kind.SEND, () -> pushToStickS3(selectedDocName, etDocPreview.getText().toString(), false)), weightLp(1f, 40));
        row.addView(GlassUi.warnBtn(this, "Lưu S3", GlassIcons.Kind.SAVE, () -> pushToStickS3(selectedDocName, etDocPreview.getText().toString(), true)), weightLp(1f, 40));
        row.addView(GlassUi.primaryBtn(this, "Hỏi AI", GlassIcons.Kind.AI, () -> sendDocTextToAi(selectedDocName, etDocPreview.getText().toString())), weightLp(1f, 40));
        c.addView(row);
        col.addView(c);

        // Card 2: Bộ nhớ S3
        LinearLayout fm = GlassUi.card(this, "Bộ nhớ S3");
        tvS3Storage = GlassUi.text(this, "Chưa tải danh sách", 11.5f, GlassUi.C_MUTED, false);
        fm.addView(tvS3Storage);

        s3StorageBar = new GlassUi.GlassBar(this);
        fm.addView(s3StorageBar.root);

        LinearLayout fmRow = new LinearLayout(this);
        fmRow.setOrientation(LinearLayout.HORIZONTAL);
        fmRow.setPadding(0, 0, 0, dp(8));
        fmRow.addView(GlassUi.primaryBtn(this, "Làm mới", GlassIcons.Kind.REFRESH, this::refreshS3DocList), weightLp(1f, 38));
        fmRow.addView(GlassUi.warnBtn(this, "Xoá hết", GlassIcons.Kind.TRASH, this::confirmDeleteUserDocs), weightLp(1f, 38));
        fm.addView(fmRow);

        s3FileListBox = new LinearLayout(this);
        s3FileListBox.setOrientation(LinearLayout.VERTICAL);
        fm.addView(s3FileListBox);

        col.addView(fm);
        sv.addView(col);
        return sv;
    }

    // =========================================================================
    // Tab 2: Giọng nói & Tra nhanh
    // =========================================================================
    private View buildVoiceTab() {
        ScrollView sv = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(12), dp(8), dp(12), dp(18));

        LinearLayout c1 = GlassUi.card(this, "Mic S3");
        tvVoiceStatus = GlassUi.text(this, "Nhấn 2x nút A trên S3 hoặc bấm Thu âm", 11.5f, GlassUi.C_MUTED, false);
        c1.addView(tvVoiceStatus);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setPadding(0, dp(8), 0, 0);
        row1.addView(GlassUi.successBtn(this, "Thu âm", GlassIcons.Kind.MIC, () -> {
            ble.triggerRemoteMic();
            tvVoiceStatus.setText("Đang gọi micro S3...");
        }), weightLp(1f, 40));
        btnPlayVoice = GlassUi.secondaryBtn(this, "Nghe", GlassIcons.Kind.PLAY, this::playLastVoice);
        btnPlayVoice.setEnabled(false);
        row1.addView(btnPlayVoice, weightLp(0.9f, 40));
        btnTranscribeLast = GlassUi.primaryBtn(this, "Dịch chữ", GlassIcons.Kind.TEXT, () -> {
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
        row1.addView(btnTranscribeLast, weightLp(1.1f, 40));
        c1.addView(row1);
        col.addView(c1);

        LinearLayout c2 = GlassUi.card(this, "Tra nhanh");
        etQuery = GlassUi.edit(this, "Câu hỏi...", false);
        c2.addView(etQuery);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setPadding(0, dp(8), 0, 0);
        row2.addView(GlassUi.secondaryBtn(this, "Nói", GlassIcons.Kind.MIC, () -> startPhoneSpeech(1)), weightLp(0.9f, 40));
        row2.addView(GlassUi.primaryBtn(this, "Wiki", GlassIcons.Kind.SEARCH, () -> searchWikiAndSend(etQuery.getText().toString().trim())), weightLp(1f, 40));
        row2.addView(GlassUi.warnBtn(this, "Hỏi AI", GlassIcons.Kind.AI, this::askOnGeminiTab), weightLp(1f, 40));
        c2.addView(row2);
        tvSearchStatus = GlassUi.text(this, "", 11.5f, GlassUi.C_MUTED, false);
        tvSearchStatus.setPadding(0, dp(4), 0, 0);
        c2.addView(tvSearchStatus);
        col.addView(c2);

        LinearLayout c3 = GlassUi.card(this, "Gửi nhanh");
        etPasteTitle = GlassUi.edit(this, "Tiêu đề", false);
        etPasteBody = GlassUi.edit(this, "Văn bản hoặc công thức LaTeX...", true);
        etPasteBody.setMinLines(4);
        c3.addView(etPasteTitle);
        c3.addView(etPasteBody);

        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        row3.setGravity(Gravity.CENTER_VERTICAL);
        row3.setPadding(0, dp(8), 0, 0);
        swSavePaste = GlassUi.glassSwitch(this, "Lưu Flash", false);
        row3.addView(swSavePaste, weightLp(1f, 38));
        row3.addView(GlassUi.successBtn(this, "Gửi S3", GlassIcons.Kind.SEND, () ->
            pushToStickS3(etPasteTitle.getText().toString(), etPasteBody.getText().toString(), swSavePaste.isChecked())), weightLp(1.1f, 40));
        c3.addView(row3);
        col.addView(c3);

        sv.addView(col);
        return sv;
    }

    // =========================================================================
    // Tab 3: Hệ thống (Tự động | Phiên AI | Cập nhật | Cứu hộ & MCP)
    // =========================================================================
    private View buildSystemTab() {
        ScrollView sv = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(12), dp(8), dp(12), dp(18));

        // Card 1: Tự động
        LinearLayout c1 = GlassUi.card(this, "Tự động");
        swAutoMode = GlassUi.glassSwitch(this, "Tự hỏi AI & gửi S3", autoModeEnabled);
        swAutoMode.setOnCheckedChangeListener((b, ch) -> {
            autoModeEnabled = ch;
            prefs.edit().putBoolean(KEY_AUTO_MODE, ch).apply();
        });
        c1.addView(swAutoMode);

        c1.addView(GlassUi.text(this, "Trang AI", 11.5f, GlassUi.C_MUTED, false));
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
        c1.addView(spAiSite);

        TextView lblRoute = GlassUi.text(this, "Xử lý mic S3", 11.5f, GlassUi.C_MUTED, false);
        lblRoute.setPadding(0, dp(6), 0, 0);
        c1.addView(lblRoute);
        spVoiceRoute = makeGlassSpinner(new String[]{
            "STT Offline -> AI -> S3",
            "STT Offline -> S3",
            "STT Offline -> Wiki -> S3",
            "Gửi WAV -> Gemini"
        }, voiceRoute, pos -> {
            voiceRoute = pos;
            prefs.edit().putInt(KEY_VOICE_ROUTE, pos).apply();
        });
        c1.addView(spVoiceRoute);

        swKeepScreen = GlassUi.glassSwitch(this, "Giữ sáng màn hình", keepScreenOn);
        swKeepScreen.setOnCheckedChangeListener((b, ch) -> {
            keepScreenOn = ch;
            prefs.edit().putBoolean(KEY_KEEP_SCREEN, ch).apply();
            applyKeepScreenFlag();
        });
        c1.addView(swKeepScreen);
        col.addView(c1);

        // Card 2: Phiên AI (raw WebView cookie DB backup/restore — safe for Google login)
        LinearLayout cSess = GlassUi.card(this, "Phiên AI");
        tvSessionInfo = GlassUi.text(this, AiSessionCache.getCacheSummary(this), 11.5f, GlassUi.C_MUTED, false);
        cSess.addView(tvSessionInfo);

        LinearLayout sRow = new LinearLayout(this);
        sRow.setOrientation(LinearLayout.HORIZONTAL);
        sRow.setPadding(0, dp(8), 0, 0);
        sRow.addView(GlassUi.primaryBtn(this, "Lưu", GlassIcons.Kind.SAVE, () ->
            AiSessionCache.backupNow(this, webView, (ok, summary) -> {
                tvSessionInfo.setText(summary);
                toast("Đã lưu DB cookie");
            })), weightLp(1f, 38));
        sRow.addView(GlassUi.secondaryBtn(this, "Xoá cookie", GlassIcons.Kind.TRASH, () ->
            new AlertDialog.Builder(this)
                .setTitle("Xoá cookie?")
                .setMessage("Dùng khi Google báo lỗi cookie để đăng nhập lại sạch.")
                .setPositiveButton("Xoá", (d, w) -> AiSessionCache.clearAllCookies(this, () -> {
                    tvSessionInfo.setText(AiSessionCache.getCacheSummary(this));
                    if (webView != null) webView.loadUrl(getAiSiteUrl(aiSite));
                    toast("Đã xoá sạch cookie");
                }))
                .setNegativeButton("Huỷ", null)
                .show()), weightLp(1.25f, 38));
        sRow.addView(GlassUi.secondaryBtn(this, "Xuất", GlassIcons.Kind.UPLOAD, () -> {
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("application/zip");
            i.putExtra(Intent.EXTRA_TITLE, "sticks3_ai_db.zip");
            startActivityForResult(i, REQ_EXPORT_SESSION);
        }), weightLp(0.95f, 38));
        sRow.addView(GlassUi.secondaryBtn(this, "Nhập", GlassIcons.Kind.DOWNLOAD, () -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_IMPORT_SESSION);
        }), weightLp(0.95f, 38));
        cSess.addView(sRow);
        col.addView(cSess);

        // Card 3: Cập nhật
        LinearLayout c2 = GlassUi.card(this, "Cập nhật");
        tvVersionInfo = GlassUi.text(this, "", 12f, GlassUi.C_TEXT, true);
        refreshVersionLabel();
        c2.addView(tvVersionInfo);

        etUpdateUrl = GlassUi.edit(this, HotUpdater.DEFAULT_OTA_URL, false);
        etUpdateUrl.setText(hotUpdater.getUpdateUrl());
        c2.addView(etUpdateUrl);

        LinearLayout uRow = new LinearLayout(this);
        uRow.setOrientation(LinearLayout.HORIZONTAL);
        uRow.setPadding(0, dp(8), 0, 0);
        uRow.addView(GlassUi.successBtn(this, "Kiểm tra", GlassIcons.Kind.REFRESH, () ->
            checkForUpdates(etUpdateUrl.getText().toString().trim(), false)), weightLp(1.1f, 40));
        uRow.addView(GlassUi.secondaryBtn(this, "Mặc định", GlassIcons.Kind.REFRESH, () -> {
            hotUpdater.resetHotToDefault();
            hotUpdater.setUpdateUrl(HotUpdater.DEFAULT_OTA_URL);
            etUpdateUrl.setText(HotUpdater.DEFAULT_OTA_URL);
            hotConfig = hotUpdater.loadConfig();
            injectHotBridge();
            refreshVersionLabel();
            tvUpdateStatus.setText("Đã đặt lại mặc định");
        }), weightLp(0.95f, 40));
        c2.addView(uRow);

        btnInstallApk = GlassUi.warnBtn(this, "Cài APK", GlassIcons.Kind.DOWNLOAD, () -> {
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
        c2.addView(btnInstallApk, matchWrapLp(8, 0));

        tvUpdateStatus = GlassUi.text(this, "Nguồn OTA: GitHub Pages 24/7", 11f, GlassUi.C_MUTED, false);
        tvUpdateStatus.setPadding(0, dp(6), 0, 0);
        c2.addView(tvUpdateStatus);
        col.addView(c2);

        // Card 4: Cứu hộ & MCP
        LinearLayout c3 = GlassUi.card(this, "Cứu hộ & MCP");
        btnToggleBridge = GlassUi.primaryBtn(this, "Bật MCP", GlassIcons.Kind.CHIP, this::toggleRemoteBridge);
        c3.addView(btnToggleBridge, matchWrapLp(2, 0));
        tvBridgeStatus = GlassUi.text(this, "MCP đang tắt", 11f, GlassUi.C_MUTED, false);
        tvBridgeStatus.setPadding(0, dp(5), 0, dp(6));
        c3.addView(tvBridgeStatus);

        LinearLayout fwRow = new LinearLayout(this);
        fwRow.setOrientation(LinearLayout.HORIZONTAL);
        fwRow.addView(GlassUi.dangerBtn(this, "Erase", GlassIcons.Kind.TRASH,
            () -> runUsbAction("Đang xoá sạch Flash...", cb -> usbHelper.eraseDeviceFull(cb))), weightLp(1f, 40));
        fwRow.addView(GlassUi.successBtn(this, "Nạp FW", GlassIcons.Kind.UPLOAD, () -> {
            String u = currentOtaUrl();
            runUsbAction("Đang tải & nạp FW...", cb -> RemoteDebugBridge.downloadAndFlashFirmware(MainActivity.this, u, usbHelper, cb));
        }), weightLp(1f, 40));
        fwRow.addView(GlassUi.warnBtn(this, "Sửa S3", GlassIcons.Kind.WRENCH, this::showFixDialog), weightLp(1f, 40));
        c3.addView(fwRow);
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
                v.setBackgroundColor(0xFF0F172A);
                if (v instanceof TextView) {
                    ((TextView) v).setTextColor(GlassUi.C_TEXT);
                    ((TextView) v).setPadding(dp(12), dp(10), dp(12), dp(10));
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

        for (String[] entry : lastS3Docs) {
            final String name = entry[0];
            long sz = 0;
            try { sz = Long.parseLong(entry[1]); } catch (Exception ignored) {}
            String szLabel = String.format(Locale.ROOT, "%.1f KB", sz / 1024.0);

            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.HORIZONTAL);
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setBackground(GlassUi.glassRect(this, GlassUi.C_GLASS_SUB, 12, GlassUi.C_BORDER, 1));
            item.setPadding(dp(10), dp(8), dp(8), dp(8));
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ilp.bottomMargin = dp(6);
            item.setLayoutParams(ilp);

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView tvName = GlassUi.text(this, name, 12f, GlassUi.C_TEXT, true);
            tvName.setSingleLine(true);
            info.addView(tvName);
            info.addView(GlassUi.text(this, szLabel, 10.5f, GlassUi.C_MUTED, false));
            item.addView(info);

            Button bOpen = GlassUi.button(this, "Mở", 0x1EFFFFFF, GlassUi.C_TEXT, 0x33FFFFFF,
                GlassIcons.Kind.OPEN, true, () -> openDocOnS3(name));
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            olp.rightMargin = dp(5);
            item.addView(bOpen, olp);

            Button bDel = GlassUi.button(this, "Xoá", 0x14FFFFFF, GlassUi.C_DANGER, 0x36D97777,
                GlassIcons.Kind.TRASH, true, () -> confirmDeleteOneDoc(name));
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
        new AlertDialog.Builder(this)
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
        new AlertDialog.Builder(this)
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
            "BLE: Khôi phục sạch"
        };
        new AlertDialog.Builder(this)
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
                }
            })
            .setNegativeButton("Đóng", null)
            .show();
    }

    private interface UsbRunner { void run(UsbStickS3.Callback cb); }

    private void runUsbAction(String initialMsg, UsbRunner runner) {
        tvStatus.setText(initialMsg);
        toast(initialMsg);
        runner.run(new UsbStickS3.Callback() {
            @Override
            public void onProgress(String msg) {
                tvStatus.setText(msg);
                if (tvDocFile != null) tvDocFile.setText(msg);
            }

            @Override
            public void onDone(boolean ok, String summary, String log) {
                tvStatus.setText(ok ? "Hoàn tất" : "Lỗi USB-C");
                if (tvDocFile != null) tvDocFile.setText(summary);
                String body = summary;
                if (log != null && !log.trim().isEmpty()) {
                    body += "\n\n" + log;
                }
                new AlertDialog.Builder(MainActivity.this)
                    .setTitle(ok ? "Hoàn tất" : "Thông báo")
                    .setMessage(body)
                    .setPositiveButton("OK", null)
                    .show();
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
                pushToStickS3("AI", text, swSaveWeb.isChecked());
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
                etPasteTitle.setText(title);
                etPasteBody.setText(clean);
                pushToStickS3(title, clean, swSaveWeb.isChecked());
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
                    } else if (swAutoSendDoc != null && swAutoSendDoc.isChecked() && !md.isEmpty()) {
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
                    pushToStickS3(title, md, swSavePaste.isChecked());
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
        btnConn.setText(connected ? "Ngắt" : "Kết nối");
        btnConn.setBackground(GlassUi.btnBg(
            this,
            connected ? 0x14FFFFFF : GlassUi.C_ACC,
            connected ? GlassUi.C_BORDER : 0x33FFFFFF,
            9));
        btnConn.setTextColor(connected ? GlassUi.C_TEXT : GlassUi.C_DARK_TXT);
        Drawable ic = GlassIcons.get(this, GlassIcons.Kind.CONNECT, connected ? GlassUi.C_TEXT : GlassUi.C_DARK_TXT, 14);
        btnConn.setCompoundDrawables(ic, null, null, null);
        applyKeepScreenFlag();
    }

    @Override
    public void onBattery(int pct, boolean charging) {
        lastBatPct = pct;
        lastBatCharging = charging;
        tvStatus.setText("Đã nối • Pin " + pct + "%" + (charging ? " (sạc)" : ""));
        tvStatus.setTextColor(GlassUi.C_OK);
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
                        pushToStickS3("Ghi_am", text, swSavePaste.isChecked());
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
                                    pushToStickS3("Ghi_am", text, swSavePaste.isChecked());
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
            mainHandler.postDelayed(this::refreshS3DocList, 600);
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
