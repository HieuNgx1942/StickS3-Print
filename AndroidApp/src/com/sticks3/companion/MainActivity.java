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
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.OpenableColumns;
import android.speech.RecognizerIntent;
import android.text.InputType;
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
import android.widget.*;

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
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity implements BleManager.Listener {
    private static final int REQ_PERM     = 101;
    private static final int REQ_SPEECH   = 102;
    private static final int REQ_DOC      = 103;
    private static final int REQ_WEB_FILE = 104;
    private static final int REQ_AI_FILE  = 105;

    private static final String PREFS = "sticks3_prefs";
    private static final String KEY_AUTO_MODE     = "auto_mode";
    private static final String KEY_AUTO_PUSH_WEB = "auto_push_web";
    private static final String KEY_VOICE_ROUTE   = "voice_route"; // 0=LOCAL_STT->AI, 1=LOCAL_STT->S3, 2=LOCAL_STT->WIKI, 3=GEMINI_AUDIO
    private static final String KEY_KEEP_SCREEN   = "keep_screen";
    private static final String KEY_AI_SITE       = "ai_site"; // 0=Gemini Web, 1=ChatGPT guest, 2=Duck.ai

    private static final int C_BG       = 0xFF0B1120;
    private static final int C_BAR      = 0xFF0F172A;
    private static final int C_CARD     = 0xFF162033;
    private static final int C_BORDER   = 0xFF2A3A55;
    private static final int C_TEXT     = 0xFFF1F5F9;
    private static final int C_MUTED    = 0xFF94A3B8;
    private static final int C_ACC      = 0xFF38BDF8;
    private static final int C_OK       = 0xFF22C55E;
    private static final int C_WARN     = 0xFFF59E0B;
    private static final int C_DARK_TXT = 0xFF062030;

    private BleManager ble;
    private UsbStickS3 usbHelper;
    private RemoteDebugBridge remoteBridge;
    private HotUpdater hotUpdater;
    private Button btnToggleBridge;
    private TextView tvBridgeStatus;
    private JSONObject hotConfig = new JSONObject();
    private SharedPreferences prefs;
    private PowerManager.WakeLock wakeLock;

    private TextView tvStatus;
    private Button btnConn;
    private Button[] tabBtns = new Button[4];
    private View[] tabViews = new View[4];

    // Tab 1: Gemini Web Pro
    private WebView webView;
    private CheckBox cbSaveWeb;
    private CheckBox cbAutoPushWeb;
    private TextView tvWebInfo;
    private Uri pendingAutoUploadUri = null;
    private ValueCallback<Uri[]> webFileCallback = null;

    // Tab 2: Mic & Wiki Search
    private TextView tvVoiceStatus;
    private Button btnPlayVoice;
    private Button btnTranscribeLast;
    private EditText etQuery;
    private TextView tvSearchStatus;
    private EditText etPasteTitle, etPasteBody;
    private CheckBox cbSavePaste;
    private File lastWavFile;
    private short[] lastPcm;
    private int lastSampleRate = 16000;
    private MediaPlayer mediaPlayer;

    // Tab 3: Office Suite (PSRAM 8MB, up to 400 KB) + StickS3 Flash File Manager
    private static final int MAX_DOC_BYTES = 395000;
    private TextView tvDocFile;
    private EditText etDocPreview;
    private CheckBox cbAutoSendDoc;
    private String selectedDocName = "Tai_lieu.md";
    private TextView tvS3Storage;
    private LinearLayout s3FileListBox;
    private List<String[]> lastS3Docs = new ArrayList<>();
    private boolean pendingSaveDocRefresh = false;

    // Tab 4: Settings & Direct Hot-Update
    private CheckBox cbAutoMode;
    private Spinner spAiSite;
    private Spinner spVoiceRoute;
    private CheckBox cbKeepScreen;
    private TextView tvVersionInfo;
    private EditText etUpdateUrl;
    private TextView tvUpdateStatus;
    private Button btnInstallApk;
    private String pendingApkUrl = null;

    private int speechTarget = 0; // 0 = Gemini Web, 1 = Search box
    private boolean autoModeEnabled = true;
    private boolean autoPushWeb = true;
    private int voiceRoute = 0;
    private int aiSite = 0;
    private boolean keepScreenOn = true;
    private String lastRecognizedQuery = "";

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

        ble = new BleManager(this, this);
        usbHelper = new UsbStickS3(this);
        remoteBridge = new RemoteDebugBridge(this, usbHelper, ble, (running, msg) -> {
            if (tvBridgeStatus != null) {
                tvBridgeStatus.setText(msg);
                tvBridgeStatus.setTextColor(running ? C_OK : C_MUTED);
            }
            if (btnToggleBridge != null) {
                btnToggleBridge.setText(running ? "🛑 Tắt Cầu nối MCP" : "🌐 Bật Cầu nối Sửa từ xa (MCP)");
                btnToggleBridge.setBackground(rounded(running ? C_WARN : C_ACC, dp(8), 0));
                btnToggleBridge.setTextColor(running ? 0xFF2B1800 : C_DARK_TXT);
            }
            if (tvStatus != null && running) {
                tvStatus.setText(msg);
            }
        });
        buildUi();
        applyKeepScreenFlag();
        requestNeededPermissions();
        handleIncomingIntent(getIntent());

        // Silent background Hot-Update check if server URL is configured
        String savedUrl = hotUpdater.getUpdateUrl();
        if (!savedUrl.isEmpty()) {
            checkForUpdates(savedUrl, true);
        }

        // Gently pre-warm on-device offline Vietnamese STT model 2s after launch
        new android.os.Handler(android.os.Looper.getMainLooper())
            .postDelayed(() -> LocalSttEngine.warmUpAsync(this), 2000);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    @Override
    protected void onDestroy() {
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
        if (keepScreenOn && ble != null && ble.isConnected()) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else if (keepScreenOn) {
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
    // Programmatic Dark UI (4 Tabs: AI Web, Mic & Tra, Tài liệu, Cài đặt)
    // =========================================================================
    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);

        // Top persistent BLE status bar
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setBackgroundColor(C_BAR);
        top.setPadding(dp(12), dp(8), dp(12), dp(8));
        top.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvTitle = makeText("StickS3 AI v" + HotUpdater.NATIVE_VERSION_NAME + " (BLE)", 15, C_ACC, true);
        tvStatus = makeText("Chưa kết nối", 12, C_MUTED, false);
        titleCol.addView(tvTitle);
        titleCol.addView(tvStatus);

        Button btnFix = makeCompactBtn("🔧 Fix S3", C_WARN, 0xFF2B1800, this::showFixDialog);
        LinearLayout.LayoutParams fixLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fixLp.rightMargin = dp(6);

        btnConn = makeBtn("Kết nối S3", C_ACC, C_DARK_TXT, () -> {
            if (ble.isConnected()) {
                ble.disconnect();
            } else {
                requestNeededPermissions();
            }
        });
        top.addView(titleCol);
        top.addView(btnFix, fixLp);
        top.addView(btnConn);
        root.addView(top);

        // Tab strip
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setBackgroundColor(C_BAR);
        tabs.setPadding(dp(6), 0, dp(6), dp(6));
        String[] labels = {"AI Web", "Mic & Tra", "Tài liệu", "Cài đặt"};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            Button b = new Button(this);
            b.setText(labels[i]);
            b.setAllCaps(false);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(36), 1f);
            lp.setMargins(dp(2), 0, dp(2), 0);
            b.setLayoutParams(lp);
            b.setOnClickListener(v -> switchTab(idx));
            tabBtns[i] = b;
            tabs.addView(b);
        }
        root.addView(tabs);

        // Content container
        FrameLayout content = new FrameLayout(this);
        content.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        tabViews[0] = buildWebTab();
        tabViews[1] = buildMicTab();
        tabViews[2] = buildDocTab();
        tabViews[3] = buildSettingsTab();
        for (View v : tabViews) content.addView(v);
        root.addView(content);

        setContentView(root);
        switchTab(0);
    }

    private void switchTab(int idx) {
        for (int i = 0; i < 4; i++) {
            tabViews[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
            tabBtns[i].setBackground(rounded(i == idx ? C_ACC : C_CARD, dp(8), i == idx ? 0 : C_BORDER));
            tabBtns[i].setTextColor(i == idx ? C_DARK_TXT : C_TEXT);
            tabBtns[i].setTypeface(null, i == idx ? Typeface.BOLD : Typeface.NORMAL);
        }
        if (idx == 2 && (ble.isConnected() || (usbHelper != null && usbHelper.hasConnectedStickS3()))) {
            refreshS3DocList();
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private View buildWebTab() {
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
            }
        });

        String startUrl = getAiSiteUrl(aiSite);
        webView.loadUrl(startUrl);
        box.addView(webView);

        tvWebInfo = makeText("Chưa login Google? Vẫn bấm 📎 File để gửi file (hoặc chọn ChatGPT/Duck.ai ở Cài đặt)!", 11, C_MUTED, false);
        tvWebInfo.setBackgroundColor(C_BAR);
        tvWebInfo.setPadding(dp(10), dp(4), dp(10), dp(2));
        box.addView(tvWebInfo);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(C_BAR);
        bar.setPadding(dp(6), dp(4), dp(6), dp(8));
        bar.setGravity(Gravity.CENTER_VERTICAL);

        Button bPhoneMic = makeCompactBtn("🎤 Nói", C_CARD, C_TEXT, () -> startPhoneSpeech(0));
        Button bS3Mic    = makeCompactBtn("🎙 S3", C_CARD, C_TEXT, () -> {
            ble.triggerRemoteMic();
            tvWebInfo.setText("Hãy nói vào StickS3 (không giới hạn 8s, nhấn A để hỏi AI)...");
        });
        Button bFileAi   = makeCompactBtn("📎 File", C_CARD, C_TEXT, () -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_AI_FILE);
        });
        cbAutoPushWeb = new CheckBox(this);
        cbAutoPushWeb.setText("Tự→S3");
        cbAutoPushWeb.setTextColor(C_OK);
        cbAutoPushWeb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        cbAutoPushWeb.setChecked(autoPushWeb);
        cbAutoPushWeb.setOnCheckedChangeListener((b, ch) -> {
            autoPushWeb = ch;
            prefs.edit().putBoolean(KEY_AUTO_PUSH_WEB, ch).apply();
            if (webView != null) {
                webView.evaluateJavascript("if(window.__sticks3&&window.__sticks3.setAutoPush)window.__sticks3.setAutoPush(" + ch + ");", null);
            }
        });

        cbSaveWeb = new CheckBox(this);
        cbSaveWeb.setText("Lưu");
        cbSaveWeb.setTextColor(C_MUTED);
        cbSaveWeb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);

        Button bPush = makeCompactBtn("📤 S3", C_OK, 0xFF042410, this::extractGeminiAndSend);

        bar.addView(bPhoneMic, weightLp(0.85f));
        bar.addView(bS3Mic, weightLp(0.75f));
        bar.addView(bFileAi, weightLp(0.9f));
        bar.addView(cbAutoPushWeb);
        bar.addView(cbSaveWeb);
        bar.addView(bPush, weightLp(0.9f));
        box.addView(bar);
        return box;
    }

    private View buildMicTab() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(C_BG);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(12), dp(10), dp(12), dp(16));

        LinearLayout c1 = makeCard();
        c1.addView(makeText("1. Mic không dây StickS3 (stream không giới hạn)", 14, C_ACC, true));
        tvVoiceStatus = makeText("Bấm đúp nút A (2×A) trên S3 để nói → tự hỏi AI & gửi ngược lên S3.", 12, C_MUTED, false);
        c1.addView(tvVoiceStatus);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setPadding(0, dp(8), 0, 0);
        row1.addView(makeBtn("🎙 Thu S3", C_OK, 0xFF042410, () -> {
            ble.triggerRemoteMic();
            tvVoiceStatus.setText("Đang gọi Mic trên StickS3 (không giới hạn 8s)...");
        }), weightLp(1f));
        btnPlayVoice = makeBtn("▶ Nghe", C_CARD, C_TEXT, this::playLastVoice);
        btnPlayVoice.setEnabled(false);
        row1.addView(btnPlayVoice, weightLp(0.85f));
        btnTranscribeLast = makeBtn("📝 Chuyển→chữ", C_ACC, C_DARK_TXT, () -> {
            if (lastPcm == null || lastPcm.length < 1600) {
                toast("Chưa có bản ghi từ S3!");
                return;
            }
            tvVoiceStatus.setText("Đang chuyển giọng → chữ offline trên ĐT...");
            LocalSttEngine.transcribe(this, lastPcm, lastSampleRate, new LocalSttEngine.Callback() {
                @Override public void onResult(String text) {
                    lastRecognizedQuery = text;
                    etQuery.setText(text);
                    etPasteTitle.setText("Ghi_am_S3");
                    etPasteBody.setText("# Ghi âm StickS3\n\n" + text);
                    tvVoiceStatus.setText("Offline STT: \"" + text + "\"");
                }
                @Override public void onError(String reason) {
                    tvVoiceStatus.setText("Lỗi STT offline: " + reason);
                }
            });
        });
        btnTranscribeLast.setEnabled(false);
        row1.addView(btnTranscribeLast, weightLp(1.15f));
        c1.addView(row1);
        col.addView(c1);

        LinearLayout c2 = makeCard();
        c2.addView(makeText("2. Tra nhanh bằng giọng nói ĐT (0 API Key)", 14, C_ACC, true));
        etQuery = makeEdit("Nhập hoặc nói câu hỏi tiếng Việt...", false);
        c2.addView(etQuery);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setPadding(0, dp(8), 0, 0);
        row2.addView(makeBtn("🎤 Nói ĐT", C_CARD, C_TEXT, () -> startPhoneSpeech(1)), weightLp(1f));
        row2.addView(makeBtn("🔍 Wiki → S3", C_ACC, C_DARK_TXT, () -> searchWikiAndSend(etQuery.getText().toString().trim())), weightLp(1.1f));
        row2.addView(makeBtn("✨ Gemini", C_WARN, 0xFF2B1800, this::askOnGeminiTab), weightLp(0.95f));
        c2.addView(row2);
        tvSearchStatus = makeText("", 12, C_MUTED, false);
        c2.addView(tvSearchStatus);
        col.addView(c2);

        LinearLayout c3 = makeCard();
        c3.addView(makeText("3. Dán / Chia sẻ nhanh lên StickS3", 14, C_ACC, true));
        c3.addView(makeText("Hỗ trợ Chia sẻ (Share) từ App Gemini, Chrome, ChatGPT, Zalo...", 11, C_MUTED, false));
        etPasteTitle = makeEdit("Tiêu đề (tùy chọn)", false);
        etPasteBody  = makeEdit("Dán văn bản hoặc công thức LaTeX (vd: $$\\frac{-b \\pm \\sqrt{b^2-4ac}}{2a}$$)", true);
        etPasteBody.setMinLines(4);
        c3.addView(etPasteTitle);
        c3.addView(etPasteBody);

        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        row3.setGravity(Gravity.CENTER_VERTICAL);
        row3.setPadding(0, dp(8), 0, 0);
        cbSavePaste = new CheckBox(this);
        cbSavePaste.setText("Lưu Flash S3");
        cbSavePaste.setTextColor(C_MUTED);
        row3.addView(cbSavePaste, weightLp(1f));
        row3.addView(makeBtn("▶ In ngay lên S3", C_OK, 0xFF042410, () -> {
            String md = OfficeConverter.normalizeLatex(etPasteBody.getText().toString());
            if (md.isEmpty()) {
                toast("Chưa có nội dung!");
                return;
            }
            ble.sendText(etPasteTitle.getText().toString(), md, cbSavePaste.isChecked());
        }), weightLp(1.2f));
        c3.addView(row3);
        col.addView(c3);

        sv.addView(col);
        return sv;
    }

    private View buildDocTab() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(C_BG);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(12), dp(10), dp(12), dp(16));

        LinearLayout c = makeCard();
        c.addView(makeText("Đọc trọn bộ Microsoft Office → StickS3", 14, C_ACC, true));
        c.addView(makeText("Hỗ trợ: .docx, .xlsx, .pptx, .doc, .xls, .ppt, .odt, .ods, .odp, .csv, .tsv, .rtf, .html, .txt, .md\nTự chuyển bảng biểu thành thẻ dễ đọc và công thức Word Equation (OMML) sang LaTeX 2D sắc nét!", 12, C_MUTED, false));

        Button pick = makeBtn("📂 Chọn file Office / Tài liệu", C_ACC, C_DARK_TXT, () -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_DOC);
        });
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = dp(10);
        c.addView(pick, plp);

        cbAutoSendDoc = new CheckBox(this);
        cbAutoSendDoc.setText("Tự gửi S3 ngay sau khi chọn file (không cần login Google)");
        cbAutoSendDoc.setTextColor(C_TEXT);
        cbAutoSendDoc.setChecked(false);
        c.addView(cbAutoSendDoc);

        tvDocFile = makeText("Chưa chọn file nào.", 12, C_MUTED, false);
        c.addView(tvDocFile);

        etDocPreview = makeEdit("Nội dung sau khi chuyển đổi sẽ hiện ở đây...", true);
        etDocPreview.setMinLines(10);
        c.addView(etDocPreview);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(10), 0, 0);
        row.addView(makeBtn("▶ In RAM (S3)", C_OK, 0xFF042410, () -> sendDocPreview(false)), weightLp(1f));
        row.addView(makeBtn("💾 Lưu S3", C_WARN, 0xFF2B1800, () -> sendDocPreview(true)), weightLp(0.9f));
        row.addView(makeBtn("✨ Hỏi AI file", C_ACC, C_DARK_TXT, () -> sendDocTextToAi(selectedDocName, etDocPreview.getText().toString())), weightLp(1.05f));
        c.addView(row);

        col.addView(c);

        // Card 2: StickS3 Flash File Manager (BLE + USB-C fallback)
        LinearLayout fm = makeCard();
        fm.addView(makeText("📁 Quản lý file trên StickS3 (Flash)", 14, C_ACC, true));
        tvS3Storage = makeText("Bấm \"Tải danh sách\" để xem các file đang lưu trên StickS3.", 12, C_MUTED, false);
        tvS3Storage.setPadding(0, dp(4), 0, dp(6));
        fm.addView(tvS3Storage);

        LinearLayout fmRow = new LinearLayout(this);
        fmRow.setOrientation(LinearLayout.HORIZONTAL);
        fmRow.setPadding(0, 0, 0, dp(8));
        fmRow.addView(makeBtn("🔄 Tải danh sách", C_ACC, C_DARK_TXT, this::refreshS3DocList), weightLp(1.05f));
        fmRow.addView(makeBtn("🧹 Xoá file đã tải", C_WARN, 0xFF2B1800, this::confirmDeleteUserDocs), weightLp(1f));
        fm.addView(fmRow);

        s3FileListBox = new LinearLayout(this);
        s3FileListBox.setOrientation(LinearLayout.VERTICAL);
        fm.addView(s3FileListBox);

        col.addView(fm);
        sv.addView(col);
        return sv;
    }

    private View buildSettingsTab() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(C_BG);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(12), dp(10), dp(12), dp(16));

        // Card 1: Hands-free Automation
        LinearLayout c1 = makeCard();
        c1.addView(makeText("1. Tự động hóa Mic StickS3 → AI → S3", 14, C_ACC, true));

        cbAutoMode = new CheckBox(this);
        cbAutoMode.setText("Tự động hỏi AI & gửi ngược lên S3 (không cần chạm ĐT)");
        cbAutoMode.setTextColor(C_TEXT);
        cbAutoMode.setChecked(autoModeEnabled);
        cbAutoMode.setOnCheckedChangeListener((b, ch) -> {
            autoModeEnabled = ch;
            prefs.edit().putBoolean(KEY_AUTO_MODE, ch).apply();
        });
        c1.addView(cbAutoMode);

        c1.addView(makeText("Trang AI mặc định (Tab AI Web):", 12, C_MUTED, false));
        spAiSite = new Spinner(this);
        String[] sites = {
            "Gemini Web (Pro / tài khoản Google)",
            "ChatGPT (không cần login Google)",
            "Duck.ai (không cần login)"
        };
        ArrayAdapter<String> siteAd = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, sites);
        siteAd.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spAiSite.setAdapter(siteAd);
        spAiSite.setSelection(Math.max(0, Math.min(2, aiSite)));
        spAiSite.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (view instanceof TextView) ((TextView) view).setTextColor(C_TEXT);
                if (pos != aiSite) {
                    aiSite = pos;
                    prefs.edit().putInt(KEY_AI_SITE, pos).apply();
                    if (webView != null) {
                        webView.loadUrl(getAiSiteUrl(pos));
                        toast("Đã chuyển trang AI: " + sites[pos]);
                    }
                }
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        c1.addView(spAiSite);

        c1.addView(makeText("Cách nhận diện giọng nói từ Mic S3:", 12, C_MUTED, false));
        spVoiceRoute = new Spinner(this);
        String[] routes = {
            "STT Offline trên ĐT (Sherpa-ONNX) → AI → S3",
            "STT Offline trên ĐT → In thẳng chữ lên S3",
            "STT Offline trên ĐT → Tra Wikipedia → S3",
            "Gửi thẳng file WAV lên Gemini Pro"
        };
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, routes);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spVoiceRoute.setAdapter(ad);
        spVoiceRoute.setSelection(Math.max(0, Math.min(3, voiceRoute)));
        spVoiceRoute.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (view instanceof TextView) ((TextView) view).setTextColor(C_TEXT);
                voiceRoute = pos;
                prefs.edit().putInt(KEY_VOICE_ROUTE, pos).apply();
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
        c1.addView(spVoiceRoute);

        cbKeepScreen = new CheckBox(this);
        cbKeepScreen.setText("Giữ màn hình ĐT sáng (tránh WebView ngủ khi rảnh tay)");
        cbKeepScreen.setTextColor(C_TEXT);
        cbKeepScreen.setChecked(keepScreenOn);
        cbKeepScreen.setOnCheckedChangeListener((b, ch) -> {
            keepScreenOn = ch;
            prefs.edit().putBoolean(KEY_KEEP_SCREEN, ch).apply();
            applyKeepScreenFlag();
        });
        c1.addView(cbKeepScreen);
        col.addView(c1);

        // Card 2: Direct Hot-Update & 1-Tap APK Update
        LinearLayout c2 = makeCard();
        c2.addView(makeText("2. Cập nhật trực tiếp (không cần cài lại APK)", 14, C_ACC, true));
        tvVersionInfo = makeText("", 12, C_OK, true);
        refreshVersionLabel();
        c2.addView(tvVersionInfo);
        c2.addView(makeText("• Cùng Wi-Fi: chạy START_UPDATE_SERVER.bat trên PC → nhập http://192.168.x.x:8765\n• Khác mạng (4G/5G/Wi-Fi khác): dùng link public https://... (GitHub Pages/Raw hoặc Cloudflare Tunnel).", 11, C_MUTED, false));

        etUpdateUrl = makeEdit("URL server (http://192.168.x.x:8765 hoặc https://...)", false);
        etUpdateUrl.setText(hotUpdater.getUpdateUrl());
        c2.addView(etUpdateUrl);

        LinearLayout uRow = new LinearLayout(this);
        uRow.setOrientation(LinearLayout.HORIZONTAL);
        uRow.setPadding(0, dp(8), 0, 0);
        uRow.addView(makeBtn("🔄 Cập nhật ngay", C_OK, 0xFF042410, () -> {
            String u = etUpdateUrl.getText().toString().trim();
            checkForUpdates(u, false);
        }), weightLp(1.1f));
        uRow.addView(makeBtn("↺ Mặc định", C_CARD, C_TEXT, () -> {
            hotUpdater.resetHotToDefault();
            hotConfig = hotUpdater.loadConfig();
            injectHotBridge();
            refreshVersionLabel();
            tvUpdateStatus.setText("Đã khôi phục script mặc định.");
        }), weightLp(0.9f));
        c2.addView(uRow);

        btnInstallApk = makeBtn("⬇ Cài bản APK mới", C_WARN, 0xFF2B1800, () -> {
            if (pendingApkUrl == null || pendingApkUrl.isEmpty()) return;
            btnInstallApk.setEnabled(false);
            tvUpdateStatus.setText("Đang tải APK mới...");
            hotUpdater.downloadApkAndInstall(this, pendingApkUrl, new HotUpdater.ProgressCallback() {
                @Override public void onProgress(int pct) {
                    tvUpdateStatus.setText("Đang tải APK... " + pct + "%");
                }
                @Override public void onDone(boolean ok, String msg) {
                    btnInstallApk.setEnabled(true);
                    tvUpdateStatus.setText(msg);
                }
            });
        });
        btnInstallApk.setVisibility(View.GONE);
        LinearLayout.LayoutParams apkLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        apkLp.topMargin = dp(8);
        c2.addView(btnInstallApk, apkLp);

        tvUpdateStatus = makeText("Chạy tools\\update_server.ps1 trên PC để lấy URL cập nhật.", 11, C_MUTED, false);
        tvUpdateStatus.setPadding(0, dp(6), 0, 0);
        c2.addView(tvUpdateStatus);
        col.addView(c2);

        // Card 3: Remote MCP USB-C Bridge + Full Erase/Reinstall Firmware
        LinearLayout c3 = makeCard();
        c3.addView(makeText("3. Cầu nối Sửa từ xa (MCP) & Erase/Flash USB-C", 14, C_ACC, true));
        c3.addView(makeText("Cắm cáp USB-C ↔ USB-C từ ĐT sang StickS3 rồi bật Cầu nối MCP để AI/PC kiểm tra log, Erase Device và nạp lại Firmware từ xa qua URL ở trên.", 11, C_MUTED, false));
        btnToggleBridge = makeBtn("🌐 Bật Cầu nối Sửa từ xa (MCP)", C_ACC, C_DARK_TXT, this::toggleRemoteBridge);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = dp(8);
        c3.addView(btnToggleBridge, brLp);
        tvBridgeStatus = makeText("Cầu nối MCP đang tắt.", 11, C_MUTED, false);
        tvBridgeStatus.setPadding(0, dp(6), 0, 0);
        c3.addView(tvBridgeStatus);
        LinearLayout fwRow = new LinearLayout(this);
        fwRow.setOrientation(LinearLayout.HORIZONTAL);
        fwRow.setPadding(0, dp(8), 0, 0);
        fwRow.addView(makeBtn("💣 Erase Device", C_WARN, 0xFF2B1800,
            () -> runUsbAction("Đang Erase Device qua cáp USB-C...", cb -> usbHelper.eraseDeviceFull(cb))), weightLp(1f));
        fwRow.addView(makeBtn("🔥 Cài lại FW v2.5", C_OK, 0xFF042410,
            () -> {
                String u = (etUpdateUrl != null && !etUpdateUrl.getText().toString().trim().isEmpty())
                    ? etUpdateUrl.getText().toString().trim()
                    : hotUpdater.getUpdateUrl();
                runUsbAction("Đang tải & nạp full Firmware v2.5...",
                    cb -> RemoteDebugBridge.downloadAndFlashFirmware(MainActivity.this, u, usbHelper, cb));
            }), weightLp(1.1f));
        c3.addView(fwRow);
        col.addView(c3);

        sv.addView(col);
        return sv;
    }

    private void refreshVersionLabel() {
        if (tvVersionInfo == null) return;
        tvVersionInfo.setText("Native APK: v" + HotUpdater.NATIVE_VERSION_NAME +
            " (code " + HotUpdater.NATIVE_VERSION_CODE + ")  •  Hot Script: v" + hotUpdater.getLocalHotVersion());
    }

    private void checkForUpdates(String url, boolean silent) {
        if (!silent) tvUpdateStatus.setText("Đang kiểm tra cập nhật...");
        hotUpdater.checkAndUpdate(url, new HotUpdater.UpdateCallback() {
            @Override
            public void onHotUpdated(int hotVer, String changelog, boolean apkAvail, String apkUrl, int latestNative) {
                hotConfig = hotUpdater.loadConfig();
                injectHotBridge();
                refreshVersionLabel();
                String msg = "Đã Hot-Update trực tiếp lên v" + hotVer + "! " + changelog;
                tvUpdateStatus.setText(msg);
                toast("Đã cập nhật trực tiếp Hot v" + hotVer + "!");
                showApkButtonIfNeeded(apkAvail, apkUrl, latestNative);
            }

            @Override
            public void onNativeRequired(int latestNative, String changelog, String apkUrl) {
                tvUpdateStatus.setText("Cần cài APK mới (code " + latestNative + "): " + changelog);
                toast("Có bản APK mới cần cập nhật!");
                showApkButtonIfNeeded(true, apkUrl, latestNative);
            }

            @Override
            public void onUpToDate(int hotVer, int nativeVer, boolean apkAvail, String apkUrl, int latestNative) {
                if (!silent) {
                    tvUpdateStatus.setText("Đã mới nhất (APK code " + nativeVer + ", Hot v" + hotVer + ").");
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
            btnInstallApk.setText("⬇ Cài bản APK mới (code " + latestNative + ")");
            btnInstallApk.setVisibility(View.VISIBLE);
        } else {
            pendingApkUrl = null;
            btnInstallApk.setVisibility(View.GONE);
        }
    }

    private void refreshS3DocList() {
        if (tvS3Storage == null) return;
        if (ble.isConnected()) {
            tvS3Storage.setText("Đang tải danh sách file qua BLE...");
            ble.requestDocList();
            return;
        }
        if (usbHelper != null && usbHelper.hasConnectedStickS3()) {
            tvS3Storage.setText("Đang tải danh sách file qua USB-C...");
            usbHelper.listDocsOverUsb(new UsbStickS3.Callback() {
                @Override public void onProgress(String msg) { tvS3Storage.setText(msg); }
                @Override public void onDone(boolean ok, String summary, String log) {
                    if (!ok) {
                        tvS3Storage.setText(summary);
                        return;
                    }
                    List<String[]> docs = new ArrayList<>();
                    long sumBytes = 0;
                    if (log != null) {
                        for (String line : log.split("\n")) {
                            line = line.trim();
                            if (line.startsWith("DOC ")) {
                                String[] p = line.split("\\s+");
                                if (p.length >= 2) {
                                    String name = p[1].trim();
                                    String szStr = (p.length >= 3) ? p[2].trim() : "0";
                                    long sz = 0;
                                    try { sz = Long.parseLong(szStr); } catch (Exception ignored) {}
                                    sumBytes += sz;
                                    docs.add(new String[]{name, String.valueOf(sz)});
                                }
                            }
                        }
                    }
                    renderS3DocList(sumBytes, 0, docs, "USB-C");
                }
            });
            return;
        }
        tvS3Storage.setText("Chưa kết nối StickS3 (bật BLE hoặc cắm cáp USB-C).");
    }

    private void renderS3DocList(long usedBytes, long totalBytes, List<String[]> docs, String via) {
        if (tvS3Storage == null || s3FileListBox == null) return;
        lastS3Docs = (docs != null) ? new ArrayList<>(docs) : new ArrayList<>();
        s3FileListBox.removeAllViews();

        String usedKb = String.format(Locale.ROOT, "%.1f", usedBytes / 1024.0);
        if (totalBytes > 0) {
            String totalKb = String.format(Locale.ROOT, "%.0f", totalBytes / 1024.0);
            int pct = (int) Math.min(100, (usedBytes * 100L) / Math.max(1L, totalBytes));
            tvS3Storage.setText("Bộ nhớ Flash (" + via + "): " + usedKb + " / " + totalKb + " KB (" + pct + "%) • " + lastS3Docs.size() + " file");
        } else {
            tvS3Storage.setText("Đã tải (" + via + "): " + lastS3Docs.size() + " file (~" + usedKb + " KB)");
        }
        tvS3Storage.setTextColor(lastS3Docs.isEmpty() ? C_MUTED : C_OK);

        if (lastS3Docs.isEmpty()) {
            s3FileListBox.addView(makeText("(Không có file nào trong Flash StickS3)", 12, C_MUTED, false));
            return;
        }

        for (String[] entry : lastS3Docs) {
            final String name = entry[0];
            long sz = 0;
            try { sz = Long.parseLong(entry[1]); } catch (Exception ignored) {}
            final String szLabel = String.format(Locale.ROOT, "%.1f KB", sz / 1024.0);
            boolean isSample = name.startsWith("01_") || name.startsWith("02_") || name.startsWith("03_");

            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.HORIZONTAL);
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setBackground(rounded(C_BG, dp(8), C_BORDER));
            item.setPadding(dp(8), dp(6), dp(8), dp(6));
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ilp.bottomMargin = dp(6);
            item.setLayoutParams(ilp);

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView tvName = makeText(name, 12, C_TEXT, true);
            tvName.setSingleLine(true);
            info.addView(tvName);
            info.addView(makeText(szLabel + (isSample ? " • Mẫu" : " • Đã tải"), 10, isSample ? C_ACC : C_MUTED, false));
            item.addView(info);

            Button bOpen = makeCompactBtn("👁 Mở", C_ACC, C_DARK_TXT, () -> openDocOnS3(name));
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            olp.rightMargin = dp(4);
            item.addView(bOpen, olp);

            Button bDel = makeCompactBtn("🗑 Xoá", C_WARN, 0xFF2B1800, () -> confirmDeleteOneDoc(name));
            item.addView(bDel);

            s3FileListBox.addView(item);
        }
    }

    private void openDocOnS3(String name) {
        if (ble.isConnected()) {
            ble.openDocOnS3(name);
            toast("Đang mở trên StickS3: " + name);
        } else if (usbHelper != null && usbHelper.hasConnectedStickS3()) {
            usbHelper.serialCommand("OPEN " + name, 600, new UsbStickS3.Callback() {
                @Override public void onProgress(String msg) {}
                @Override public void onDone(boolean ok, String summary, String log) {
                    toast(ok ? ("Đã mở: " + name) : summary);
                }
            });
        } else {
            toast("Chưa kết nối StickS3!");
        }
    }

    private void confirmDeleteOneDoc(String name) {
        new AlertDialog.Builder(this)
            .setTitle("Xoá file trên StickS3?")
            .setMessage("Bạn có chắc muốn xoá \"" + name + "\" khỏi Flash StickS3?")
            .setPositiveButton("Xoá", (d, w) -> deleteDocOnS3(name))
            .setNegativeButton("Huỷ", null)
            .show();
    }

    private void deleteDocOnS3(String name) {
        if (ble.isConnected()) {
            ble.deleteDocOnS3(name);
            toast("Đang xoá trên StickS3: " + name);
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(this::refreshS3DocList, 500);
        } else if (usbHelper != null && usbHelper.hasConnectedStickS3()) {
            usbHelper.serialCommand("DEL " + name, 600, new UsbStickS3.Callback() {
                @Override public void onProgress(String msg) {}
                @Override public void onDone(boolean ok, String summary, String log) {
                    toast(ok ? ("Đã xoá: " + name) : summary);
                    refreshS3DocList();
                }
            });
        } else {
            toast("Chưa kết nối StickS3!");
        }
    }

    private void confirmDeleteUserDocs() {
        List<String> toDelete = new ArrayList<>();
        for (String[] entry : lastS3Docs) {
            String n = entry[0];
            if (!n.startsWith("01_") && !n.startsWith("02_") && !n.startsWith("03_")) {
                toDelete.add(n);
            }
        }
        if (toDelete.isEmpty()) {
            toast("Không có file đã tải nào để xoá (giữ nguyên 3 file mẫu).");
            return;
        }
        new AlertDialog.Builder(this)
            .setTitle("Xoá " + toDelete.size() + " file đã tải?")
            .setMessage("Sẽ xoá toàn bộ " + toDelete.size() + " file người dùng đã lưu trên Flash (giữ nguyên 3 bài mẫu 01_/02_/03_).")
            .setPositiveButton("Xoá hết", (d, w) -> {
                if (ble.isConnected()) {
                    android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
                    for (int i = 0; i < toDelete.size(); i++) {
                        final String fn = toDelete.get(i);
                        h.postDelayed(() -> ble.deleteDocOnS3(fn), i * 180L);
                    }
                    h.postDelayed(this::refreshS3DocList, toDelete.size() * 180L + 500L);
                    toast("Đang xoá " + toDelete.size() + " file qua BLE...");
                } else if (usbHelper != null && usbHelper.hasConnectedStickS3()) {
                    new Thread(() -> {
                        for (String fn : toDelete) {
                            final Object lock = new Object();
                            usbHelper.serialCommand("DEL " + fn, 400, new UsbStickS3.Callback() {
                                @Override public void onProgress(String msg) {}
                                @Override public void onDone(boolean ok, String s, String l) {
                                    synchronized (lock) { lock.notifyAll(); }
                                }
                            });
                            synchronized (lock) {
                                try { lock.wait(1500); } catch (InterruptedException ignored) {}
                            }
                        }
                        runOnUiThread(() -> {
                            toast("Đã xoá " + toDelete.size() + " file qua USB-C!");
                            refreshS3DocList();
                        });
                    }).start();
                } else {
                    toast("Chưa kết nối StickS3!");
                }
            })
            .setNegativeButton("Huỷ", null)
            .show();
    }

    private void toggleRemoteBridge() {
        if (remoteBridge == null) return;
        if (remoteBridge.isRunning()) {
            remoteBridge.stop();
            toast("Đã tắt Cầu nối MCP");
            return;
        }
        String u = (etUpdateUrl != null && !etUpdateUrl.getText().toString().trim().isEmpty())
            ? etUpdateUrl.getText().toString().trim()
            : hotUpdater.getUpdateUrl();
        if (u.isEmpty()) {
            switchTab(3);
            toast("Nhập URL server OTA (https://...trycloudflare.com) trước!");
            return;
        }
        hotUpdater.setUpdateUrl(u);
        remoteBridge.start(u);
        toast("Đã bật Cầu nối Sửa từ xa (MCP)!");
    }

    private void showFixDialog() {
        boolean brOn = remoteBridge != null && remoteBridge.isRunning();
        String[] options = {
            brOn ? "🛑 Tắt Cầu nối Sửa từ xa (MCP)" : "🌐 Bật Cầu nối Sửa từ xa (MCP)",
            "🔥 Cáp USB-C: Erase + Cài lại Firmware v2.5 (1 chạm)",
            "💣 Cáp USB-C: Erase Device (Xoá sạch Flash)",
            "🔌 Cáp USB-C: Cứu Bootloop nhanh (Xoá NVS + File lỗi)",
            "🔌 Cáp USB-C: Fix nhanh + Reset + Đọc Log lỗi",
            "⚡ BLE: Fix nhanh RAM & Màn hình",
            "🧹 BLE: Khôi phục sạch Flash & Cài đặt"
        };
        new AlertDialog.Builder(this)
            .setTitle("Sửa lỗi & Cứu hộ StickS3")
            .setItems(options, (d, which) -> {
                if (which == 0) {
                    toggleRemoteBridge();
                } else if (which == 1) {
                    String u = (etUpdateUrl != null && !etUpdateUrl.getText().toString().trim().isEmpty())
                        ? etUpdateUrl.getText().toString().trim()
                        : hotUpdater.getUpdateUrl();
                    runUsbAction("Đang tải & nạp full Firmware v2.5...",
                        cb -> RemoteDebugBridge.downloadAndFlashFirmware(MainActivity.this, u, usbHelper, cb));
                } else if (which == 2) {
                    runUsbAction("Đang Erase Device qua cáp USB-C...", cb -> usbHelper.eraseDeviceFull(cb));
                } else if (which == 3) {
                    runUsbAction("Đang cứu Bootloop qua cáp USB-C...", cb -> usbHelper.rescueBootloopRomErase(cb));
                } else if (which == 4) {
                    runUsbAction("Đang sửa nhanh & đọc Log qua USB-C...", cb -> usbHelper.softFixAndReadLog(cb));
                } else if (which == 5) {
                    ble.sendFix(0);
                    toast("Đang gửi lệnh Fix nhanh qua BLE...");
                } else if (which == 6) {
                    ble.sendFix(1);
                    toast("Đang gửi lệnh Khôi phục sạch qua BLE...");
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
                tvStatus.setText(ok ? "Đã sửa StickS3 xong!" : "Fix S3 chưa thành công");
                if (tvDocFile != null) tvDocFile.setText(summary);
                String body = summary;
                if (log != null && !log.trim().isEmpty()) {
                    body += "\n\n--- Log StickS3 ---\n" + log;
                }
                new AlertDialog.Builder(MainActivity.this)
                    .setTitle(ok ? "Thành công" : "Thông báo")
                    .setMessage(body)
                    .setPositiveButton("OK", null)
                    .show();
            }
        });
    }

    private void sendDocPreview(boolean save) {
        boolean useUsb = !ble.isConnected() && usbHelper != null && usbHelper.hasConnectedStickS3();
        if (!ble.isConnected() && !useUsb) {
            String msg = "Chưa kết nối StickS3 (bật BLE hoặc cắm cáp USB-C)!";
            tvDocFile.setText(msg);
            toast(msg);
            return;
        }
        String md = OfficeConverter.normalizeLatex(etDocPreview.getText().toString());
        if (md.isEmpty()) { toast("Chưa có nội dung!"); return; }

        int totalBytes = md.getBytes(StandardCharsets.UTF_8).length;
        String title = selectedDocName;
        if (totalBytes > MAX_DOC_BYTES) {
            toast("File vượt ~395 KB — tự cắt phần đầu để vừa giới hạn PSRAM!");
            byte[] b = md.getBytes(StandardCharsets.UTF_8);
            int end = MAX_DOC_BYTES;
            while (end > 0 && (b[end] & 0xC0) == 0x80) end--;
            md = new String(b, 0, end, StandardCharsets.UTF_8);
            totalBytes = end;
        }
        String kb = String.format(Locale.ROOT, "%.1f", totalBytes / 1024.0);
        if (useUsb) {
            final String fTitle = title;
            final String fMd = md;
            tvDocFile.setText("Đang gửi " + fTitle + " (" + kb + " KB) qua cáp USB-C...");
            usbHelper.sendDocOverUsb(fTitle, fMd, save, new UsbStickS3.Callback() {
                @Override public void onProgress(String msg) { tvDocFile.setText(msg); }
                @Override public void onDone(boolean ok, String summary, String log) {
                    tvDocFile.setText(summary);
                    toast(summary);
                    if (ok && save) {
                        new android.os.Handler(android.os.Looper.getMainLooper())
                            .postDelayed(MainActivity.this::refreshS3DocList, 600);
                    }
                }
            });
            return;
        }
        pendingSaveDocRefresh = save;
        tvDocFile.setText("Đang gửi " + title + " (" + kb + " KB) lên S3...");
        ble.sendText(title, md, save);
    }

    // =========================================================================
    // Hot-Injected Gemini Web JS Bridge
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
                tvWebInfo.setText("Không tìm thấy câu trả lời. Hãy bôi đen rồi bấm lại.");
                return;
            }
            try {
                String text = new JSONArray("[" + value + "]").getString(0);
                text = OfficeConverter.normalizeLatex(text);
                if (text.isEmpty()) {
                    tvWebInfo.setText("Chưa có câu trả lời nào để gửi!");
                    return;
                }
                etPasteTitle.setText("Gemini_Pro");
                etPasteBody.setText(text);
                ble.sendText("Gemini_Pro", text, cbSaveWeb.isChecked());
                tvWebInfo.setText("Đang gửi " + text.length() + " ký tự sang StickS3...");
            } catch (Exception e) {
                tvWebInfo.setText("Lỗi trích xuất: " + e.getMessage());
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
            toast("Chưa có nội dung file!");
            return;
        }
        pendingAutoUploadUri = null;
        switchTab(0);
        tvWebInfo.setText("Đang gửi nội dung file \"" + fileName + "\" vào AI (không cần login Google)...");
        ble.sendStatus("Đang gửi file vào AI...");
        ensureBridgeThen(() -> {
            String js = "window.__sticks3.sendFileAsText(" + JSONObject.quote(fileName) + "," +
                JSONObject.quote(md) + ",true," + hotConfig.toString() + ")";
            webView.evaluateJavascript(js, null);
        });
    }

    private void runGeminiAutoText(String question) {
        pendingAutoUploadUri = null;
        switchTab(0);
        String qShort = question.length() > 28 ? question.substring(0, 28) + "…" : question;
        tvWebInfo.setText("Tự động hỏi AI: \"" + question + "\"");
        ble.sendStatus("Hỏi AI: " + qShort);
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
        tvWebInfo.setText("Đang gửi file ghi âm thẳng lên Gemini Web...");
        ble.sendStatus("Gửi ghi âm thẳng Gemini...");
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
                    tvWebInfo.setText("Lỗi đọc WAV: " + e.getMessage());
                    ble.sendStatus("Lỗi gửi ghi âm!");
                    releaseWakeLock();
                });
            }
        }).start();
    }

    private class GeminiJsBridge {
        @JavascriptInterface
        public void onGeminiStatus(String msg) {
            runOnUiThread(() -> {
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
                    tvWebInfo.setText("AI trả về rỗng.");
                    ble.sendStatus("AI trả về rỗng!");
                    return;
                }
                etPasteTitle.setText(title);
                etPasteBody.setText(clean);
                tvWebInfo.setText("Đã nhận câu trả lời (" + clean.length() + " ký tự) → đang gửi S3!");
                ble.sendText(title, clean, cbSaveWeb.isChecked());
            });
        }

        @JavascriptInterface
        public void onGeminiError(String err) {
            runOnUiThread(() -> {
                pendingAutoUploadUri = null;
                releaseWakeLock();
                tvWebInfo.setText("Lỗi AI: " + err);
                ble.sendStatus("Lỗi: " + err);
                toast(err);
            });
        }

        @JavascriptInterface
        public void onGeminiNeedLoginFallback(String reason) {
            runOnUiThread(() -> {
                pendingAutoUploadUri = null;
                if (lastRecognizedQuery != null && !lastRecognizedQuery.isEmpty()) {
                    String q = lastRecognizedQuery;
                    lastRecognizedQuery = "";
                    tvWebInfo.setText(reason + " → Tự tra Wikipedia: \"" + q + "\"");
                    ble.sendStatus("Chưa login → Tra Wiki...");
                    searchWikiAndSend(q);
                    return;
                }
                releaseWakeLock();
                String guide = reason + " — Hãy chọn ChatGPT/Duck.ai ở Cài đặt hoặc đăng nhập Google.";
                tvWebInfo.setText(guide);
                ble.sendStatus("Cần login hoặc đổi AI!");
                toast(guide);
            });
        }
    }

    // =========================================================================
    // Native Android Vietnamese Speech Recognition & Wikipedia Search
    // =========================================================================
    private void startPhoneSpeech(int target) {
        speechTarget = target;
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN");
        i.putExtra(RecognizerIntent.EXTRA_PROMPT, "Nói câu hỏi tiếng Việt...");
        try {
            startActivityForResult(i, REQ_SPEECH);
        } catch (Exception e) {
            toast("Máy chưa bật Google Voice Typing");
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
        }
    }

    private void loadDocFromUri(Uri uri) {
        loadDocFromUri(uri, false);
    }

    private void loadDocFromUri(Uri uri, boolean sendToAiAfter) {
        String fname = queryDisplayName(uri);
        selectedDocName = fname;
        if (!sendToAiAfter) switchTab(2);
        tvDocFile.setText("Đang chuyển đổi: " + fname + " ...");
        if (sendToAiAfter) {
            tvWebInfo.setText("Đang đọc file \"" + fname + "\" để gửi vào AI...");
        }
        new Thread(() -> {
            try (InputStream is = getContentResolver().openInputStream(uri)) {
                String md = OfficeConverter.readFileToMarkdown(is, fname);
                runOnUiThread(() -> {
                    if (sendToAiAfter) {
                        etDocPreview.setText(md);
                        tvDocFile.setText("Sẵn sàng: " + fname + " (" + md.length() + " ký tự)");
                        sendDocTextToAi(fname, md);
                    } else {
                        etDocPreview.setText(md);
                        int totalBytes = md.getBytes(StandardCharsets.UTF_8).length;
                        String totalKb = String.format(Locale.ROOT, "%.1f", totalBytes / 1024.0);
                        if (totalBytes > MAX_DOC_BYTES) {
                            tvDocFile.setText("Sẵn sàng: " + fname + " (~" + totalKb + " KB, vượt giới hạn 395 KB — sẽ cắt bớt khi gửi)");
                        } else {
                            tvDocFile.setText("Sẵn sàng: " + fname + " (~" + totalKb + " KB, " + md.length() + " ký tự • nguyên vẹn)");
                        }
                        if (cbAutoSendDoc != null && cbAutoSendDoc.isChecked() && !md.isEmpty()) {
                            sendDocPreview(false);
                        }
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    String err = "Lỗi đọc file: " + e.getMessage();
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
        if (q == null || q.isEmpty()) { toast("Nhập câu hỏi trước!"); return; }
        tvSearchStatus.setText("Đang tra Wikipedia tiếng Việt...");
        ble.sendStatus("Đang tra Wikipedia...");
        new Thread(() -> {
            try {
                String sUrl = "https://vi.wikipedia.org/w/api.php?action=query&list=search&srlimit=1&format=json&srsearch=" +
                    URLEncoder.encode(q, "UTF-8");
                JSONObject sr = new JSONObject(httpGet(sUrl));
                JSONArray hits = sr.getJSONObject("query").getJSONArray("search");
                if (hits.length() == 0) {
                    runOnUiThread(() -> {
                        tvSearchStatus.setText("Không thấy trên Wikipedia. Đang thử Gemini...");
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
                        tvSearchStatus.setText("Bài chưa có tóm tắt. Thử Gemini!");
                        releaseWakeLock();
                    });
                    return;
                }
                if (extract.length() > 2600) extract = extract.substring(0, 2600) + "…";
                String md = "# " + title + "\n\n" + extract + "\n\n---\nNguồn: Wikipedia tiếng Việt";
                runOnUiThread(() -> {
                    releaseWakeLock();
                    etPasteTitle.setText(title);
                    etPasteBody.setText(md);
                    ble.sendText(title, md, cbSavePaste.isChecked());
                    tvSearchStatus.setText("Đã tra & gửi S3: " + title);
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    releaseWakeLock();
                    tvSearchStatus.setText("Lỗi mạng: " + e.getMessage());
                    ble.sendStatus("Lỗi mạng Wiki!");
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
            loadDocFromUri(intent.getData());
            return;
        }
        if (Intent.ACTION_SEND.equals(action)) {
            Uri stream = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (stream != null) {
                loadDocFromUri(stream);
                return;
            }
            String shared = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (shared != null && !shared.trim().isEmpty()) {
                String md = OfficeConverter.normalizeLatex(shared);
                switchTab(1);
                etPasteTitle.setText("Chia_se");
                etPasteBody.setText(md);
                if (ble.isConnected()) {
                    ble.sendText("Chia_se", md, false);
                    toast("Đang gửi nội dung chia sẻ sang StickS3!");
                } else {
                    toast("Đã nạp nội dung chia sẻ — hãy kết nối StickS3!");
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
            toast("Không phát được âm thanh");
        }
    }

    private void stopAudio() {
        if (mediaPlayer != null) {
            try { mediaPlayer.stop(); mediaPlayer.release(); } catch (Exception ignored) {}
            mediaPlayer = null;
        }
    }

    // =========================================================================
    // BleManager.Listener Callbacks (Hands-Free Pipeline!)
    // =========================================================================
    @Override
    public void onState(String msg, boolean connected) {
        RemoteDebugBridge.log("BLE state: " + msg + " conn=" + connected);
        tvStatus.setText(msg);
        tvStatus.setTextColor(connected ? C_OK : C_MUTED);
        btnConn.setText(connected ? "Ngắt" : "Kết nối S3");
        btnConn.setBackground(rounded(connected ? C_CARD : C_ACC, dp(8), connected ? C_BORDER : 0));
        btnConn.setTextColor(connected ? C_TEXT : C_DARK_TXT);
        applyKeepScreenFlag();
    }

    @Override
    public void onBattery(int pct, boolean charging) {
        tvStatus.setText("Đã kết nối • Pin " + pct + "%" + (charging ? " ⚡" : ""));
    }

    @Override
    public void onVoiceProgress(int pct) {
        tvVoiceStatus.setText("Đang nhận âm thanh từ StickS3... " + pct + "%");
        tvWebInfo.setText("Đang nhận Mic S3: " + pct + "%");
    }

    @Override
    public void onVoiceStreaming(int bytesReceived, int elapsedMs) {
        String s = String.format(Locale.ROOT, "Đang thu trực tiếp từ S3... %.1fs (%d KB)",
            elapsedMs / 1000.0, bytesReceived / 1024);
        tvVoiceStatus.setText(s);
        tvWebInfo.setText(s);
    }

    @Override
    public void onVoiceCancelled() {
        tvVoiceStatus.setText("Đã hủy thu âm trên StickS3.");
        tvWebInfo.setText("Đã hủy thu âm trên StickS3.");
    }

    @Override
    public void onVoiceReceived(short[] pcm, byte[] wavBytes, int sampleRate, int durationMs) {
        try {
            File f = new File(getCacheDir(), "sticks3_voice.wav");
            try (FileOutputStream fos = new FileOutputStream(f)) {
                fos.write(wavBytes);
            }
            lastWavFile = f;
            lastPcm = pcm;
            lastSampleRate = sampleRate;
            btnPlayVoice.setEnabled(true);
            if (btnTranscribeLast != null) btnTranscribeLast.setEnabled(true);
            String msg = String.format(Locale.ROOT, "Đã nhận %.1fs (%d KB) từ Mic S3!",
                durationMs / 1000.0, wavBytes.length / 1024);
            tvVoiceStatus.setText(msg);

            if (!autoModeEnabled) {
                tvWebInfo.setText(msg);
                switchTab(1);
                return;
            }

            acquireWakeLock();
            if (voiceRoute == 3) {
                runGeminiAutoAudio(f);
                return;
            }

            // Primary: 100% On-Device Offline Vietnamese STT (Sherpa-ONNX Zipformer-30M)
            ble.sendStatus("Đang chuyển giọng → chữ (ĐT)...");
            tvWebInfo.setText("Đang nhận diện tiếng Việt offline trên ĐT...");
            LocalSttEngine.transcribe(this, pcm, sampleRate, new LocalSttEngine.Callback() {
                @Override
                public void onResult(String text) {
                    lastRecognizedQuery = text;
                    etQuery.setText(text);
                    etPasteTitle.setText("Ghi_am_S3");
                    etPasteBody.setText("# Ghi âm StickS3\n\n" + text);
                    tvVoiceStatus.setText("Nhận diện (Offline ĐT): \"" + text + "\"");
                    if (voiceRoute == 1) {
                        releaseWakeLock();
                        ble.sendText("Ghi_am_S3", "# Ghi âm StickS3\n\n" + text, cbSavePaste.isChecked());
                    } else if (voiceRoute == 2) {
                        searchWikiAndSend(text);
                    } else {
                        runGeminiAutoText(text);
                    }
                }

                @Override
                public void onError(String reason) {
                    // Fallback to Android 13+ SpeechRecognizer pipe, then WAV upload
                    long silenceMs = hotConfig.optLong("sttSilenceMs", 2800L);
                    tvVoiceStatus.setText("Offline STT fallback (" + reason + ")...");
                    AudioTranscriber.transcribePcm(MainActivity.this, pcm, sampleRate, silenceMs, new AudioTranscriber.Callback() {
                        @Override
                        public void onResult(String text) {
                            runOnUiThread(() -> {
                                lastRecognizedQuery = text;
                                etQuery.setText(text);
                                tvVoiceStatus.setText("Nhận diện: \"" + text + "\"");
                                if (voiceRoute == 1) {
                                    releaseWakeLock();
                                    ble.sendText("Ghi_am_S3", "# Ghi âm StickS3\n\n" + text, cbSavePaste.isChecked());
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
                                tvVoiceStatus.setText("Chuyển sang gửi thẳng WAV Gemini (" + fbReason + ")");
                                runGeminiAutoAudio(f);
                            });
                        }
                    });
                }
            });
        } catch (Exception e) {
            releaseWakeLock();
            tvVoiceStatus.setText("Lỗi xử lý WAV: " + e.getMessage());
            ble.sendStatus("Lỗi âm thanh!");
        }
    }

    @Override
    public void onTextProgress(int sentBytes, int totalBytes, int pct) {
        String s = String.format(Locale.ROOT, "Đang gửi BLE lên StickS3... %d%% (%.1f/%.1f KB)",
            pct, sentBytes / 1024.0, totalBytes / 1024.0);
        if (tvDocFile != null) tvDocFile.setText(s);
        tvWebInfo.setText(s);
    }

    @Override
    public void onTextSent(boolean ok, String info) {
        RemoteDebugBridge.log("BLE TX " + (ok ? "OK" : "FAIL") + ": " + info);
        toast(info);
        if (tvDocFile != null) tvDocFile.setText(info);
        tvWebInfo.setText(info);
        tvSearchStatus.setText(info);
        if (ok && pendingSaveDocRefresh) {
            pendingSaveDocRefresh = false;
            new android.os.Handler(android.os.Looper.getMainLooper())
                .postDelayed(this::refreshS3DocList, 600);
        } else {
            pendingSaveDocRefresh = false;
        }
    }

    @Override
    public void onDocListReceived(long usedBytes, long totalBytes, List<String[]> docs) {
        renderS3DocList(usedBytes, totalBytes, docs, "BLE");
    }

    // =========================================================================
    // UI Helpers
    // =========================================================================
    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable rounded(int fill, int radius, int stroke) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(radius);
        if (stroke != 0) gd.setStroke(dp(1), stroke);
        return gd;
    }

    private TextView makeText(String txt, int sp, int col, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(txt);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(col);
        if (bold) tv.setTypeface(null, Typeface.BOLD);
        return tv;
    }

    private LinearLayout makeCard() {
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setBackground(rounded(C_CARD, dp(12), C_BORDER));
        ll.setPadding(dp(12), dp(10), dp(12), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        ll.setLayoutParams(lp);
        return ll;
    }

    private EditText makeEdit(String hint, boolean multi) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setHintTextColor(C_MUTED);
        et.setTextColor(C_TEXT);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        et.setBackground(rounded(C_BG, dp(8), C_BORDER));
        et.setPadding(dp(10), dp(8), dp(10), dp(8));
        if (multi) {
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            et.setGravity(Gravity.TOP | Gravity.START);
        } else {
            et.setSingleLine(true);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        et.setLayoutParams(lp);
        return et;
    }

    private Button makeBtn(String txt, int bg, int fg, Runnable action) {
        Button b = new Button(this);
        b.setText(txt);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setTypeface(null, Typeface.BOLD);
        b.setTextColor(fg);
        b.setBackground(rounded(bg, dp(8), bg == C_CARD ? C_BORDER : 0));
        b.setPadding(dp(10), dp(6), dp(10), dp(6));
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private Button makeCompactBtn(String txt, int bg, int fg, Runnable action) {
        Button b = makeBtn(txt, bg, fg, action);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        b.setPadding(dp(6), dp(4), dp(6), dp(4));
        return b;
    }

    private LinearLayout.LayoutParams weightLp(float w) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(38), w);
        lp.setMargins(dp(2), 0, dp(2), 0);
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
