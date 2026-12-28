package com.sticks3.companion;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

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
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Deque;
import java.util.Locale;

/**
 * User-controlled Remote MCP Debug & Recovery Bridge.
 * Lets PC inspect StickS3 over the phone's USB-C OTG cable, erase device, and reinstall full firmware
 * securely through the configured HTTPS/LAN OTA relay server.
 */
public class RemoteDebugBridge {
    private static final String TOKEN = "S3MCP2026";
    private static final int MAX_LOGS = 120;
    private static final Deque<String> LOG_RING = new ArrayDeque<>();
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss", Locale.ROOT);

    public interface StatusListener {
        void onBridgeStatus(boolean running, String status);
    }

    private final Context ctx;
    private final UsbStickS3 usb;
    private final BleManager ble;
    private final StatusListener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean running = false;
    private String baseUrl = "";
    private String pollBaseUrl = "";
    private Thread worker;

    public RemoteDebugBridge(Context ctx, UsbStickS3 usb, BleManager ble, StatusListener listener) {
        this.ctx = ctx.getApplicationContext();
        this.usb = usb;
        this.ble = ble;
        this.listener = listener;
    }

    public static synchronized void log(String msg) {
        if (msg == null || msg.isEmpty()) return;
        if (LOG_RING.size() >= MAX_LOGS) LOG_RING.pollFirst();
        LOG_RING.addLast("[" + FMT.format(new Date()) + "] " + msg);
    }

    private static synchronized JSONArray snapshotLogs() {
        JSONArray arr = new JSONArray();
        for (String s : LOG_RING) arr.put(s);
        return arr;
    }

    public boolean isRunning() {
        return running;
    }

    public synchronized void start(String rawUrl) {
        String clean = (rawUrl == null) ? "" : rawUrl.trim();
        String lower = clean.toLowerCase(Locale.ROOT);
        if (!clean.isEmpty() && !lower.startsWith("http://") && !lower.startsWith("https://")) {
            clean = "https://" + clean;
        }
        while (clean.endsWith("/")) clean = clean.substring(0, clean.length() - 1);
        if (clean.isEmpty()) {
            postStatus(false, "Chưa có URL server cập nhật ở tab Cài đặt!");
            return;
        }
        baseUrl = clean;
        if (running) return;
        running = true;
        log("MCP Bridge started -> " + baseUrl);
        postStatus(true, "Cầu nối MCP ĐANG BẬT → chờ lệnh từ PC...");

        worker = new Thread(this::pollLoop, "StickS3-MCP-Bridge");
        worker.start();
    }

    public synchronized void stop() {
        if (!running) return;
        running = false;
        log("MCP Bridge stopped");
        postStatus(false, "Cầu nối MCP đã tắt.");
    }

    private void pollLoop() {
        pollBaseUrl = baseUrl;
        String lowerBase = baseUrl.toLowerCase(Locale.ROOT);
        if (lowerBase.contains("github.io") || lowerBase.contains("githubusercontent.com")) {
            try {
                String cfgStr = httpGetText(baseUrl + "/config.json?t=" + System.currentTimeMillis());
                JSONObject cfg = new JSONObject(cfgStr);
                String bridge = cfg.optString("mcpBridgeUrl", "").trim();
                while (bridge.endsWith("/")) bridge = bridge.substring(0, bridge.length() - 1);
                String lowerBridge = bridge.toLowerCase(Locale.ROOT);
                if (lowerBridge.startsWith("http://") || lowerBridge.startsWith("https://")) {
                    pollBaseUrl = bridge;
                    log("MCP bridge resolved from config.json -> " + pollBaseUrl);
                    postStatus(true, "Cầu nối MCP kết nối qua " + pollBaseUrl);
                } else {
                    running = false;
                    postStatus(false, "GitHub Pages chỉ phát OTA/FW 24/7 (tĩnh). Chưa có mcpBridgeUrl trong config.json — hãy nhờ AI mở cầu nối MCP hoặc dùng Cloudflare Worker!");
                    return;
                }
            } catch (Exception e) {
                running = false;
                postStatus(false, "Không đọc được mcpBridgeUrl từ config.json: " + e.getMessage());
                return;
            }
        }

        while (running) {
            try {
                JSONObject state = new JSONObject();
                state.put("appVersion", HotUpdater.NATIVE_VERSION_NAME + " (" + HotUpdater.NATIVE_VERSION_CODE + ")");
                state.put("androidSdk", Build.VERSION.SDK_INT);
                state.put("abi", (Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0) ? Build.SUPPORTED_ABIS[0] : "unknown");
                state.put("bleConnected", ble != null && ble.isConnected());
                state.put("usbDevices", usb != null ? usb.describeUsbDevices() : "null");
                state.put("recentLogs", snapshotLogs());

                String resp = httpPostJson(pollBaseUrl + "/bridge/poll?token=" + TOKEN, state.toString(), 10000);
                JSONObject cmd = new JSONObject(resp);
                if (!cmd.optBoolean("idle", false) && cmd.has("id") && cmd.has("tool")) {
                    String id = cmd.getString("id");
                    String tool = cmd.getString("tool");
                    JSONObject args = cmd.optJSONObject("args");
                    if (args == null) args = new JSONObject();
                    log("MCP EXEC: " + tool);
                    postStatus(true, "Đang chạy lệnh từ xa: " + tool + "...");
                    executeCommand(id, tool, args);
                }
            } catch (Exception e) {
                postStatus(true, "Đang nối lại MCP (" + e.getClass().getSimpleName() + ")...");
            }
            try {
                Thread.sleep(1200);
            } catch (InterruptedException ignored) {
                break;
            }
        }
    }

    private void executeCommand(String id, String tool, JSONObject args) {
        if ("device_info".equals(tool)) {
            JSONObject info = new JSONObject();
            try {
                info.put("appVersion", HotUpdater.NATIVE_VERSION_NAME + " (" + HotUpdater.NATIVE_VERSION_CODE + ")");
                info.put("androidSdk", Build.VERSION.SDK_INT);
                info.put("model", Build.MANUFACTURER + " " + Build.MODEL);
                info.put("bleConnected", ble != null && ble.isConnected());
                info.put("usbDevices", usb.describeUsbDevices());
                info.put("recentLogs", snapshotLogs());
            } catch (Exception ignored) {}
            sendResult(id, true, "OK", info.toString());
            return;
        }

        UsbStickS3.Callback cb = new UsbStickS3.Callback() {
            @Override
            public void onProgress(String msg) {
                postStatus(true, "MCP [" + tool + "]: " + msg);
            }

            @Override
            public void onDone(boolean ok, String summary, String logText) {
                sendResult(id, ok, summary, logText);
                postStatus(true, "Xong [" + tool + "]: " + summary.replace('\n', ' '));
            }
        };

        switch (tool) {
            case "usb_request_perm":
                usb.requestUsbPermissionOnly(cb);
                break;
            case "usb_read_log":
                usb.readRawLog(args.optInt("durationMs", 2500), cb);
                break;
            case "usb_hard_reset":
                usb.hardResetAndReadLog(args.optInt("durationMs", 3000), cb);
                break;
            case "usb_serial_cmd":
                usb.serialCommand(args.optString("cmd", "PING"), args.optInt("readMs", 1000), cb);
                break;
            case "usb_rom_probe":
                usb.romProbe(cb);
                break;
            case "usb_rom_erase":
                usb.romEraseCustom(args.optInt("offset", 0x009000), args.optInt("size", 0x5000),
                    args.optBoolean("resetAfter", false), cb);
                break;
            case "usb_erase_device":
                usb.eraseDeviceFull(cb);
                break;
            case "usb_flash_full":
                downloadAndFlashFirmware(ctx, baseUrl, usb, cb);
                break;
            case "ble_fix":
                int mode = args.optInt("mode", 0);
                if (ble != null) {
                    ble.sendFix(mode);
                    sendResult(id, true, "BLE Fix mode=" + mode + " armed/sent", "");
                } else {
                    sendResult(id, false, "ble=null", "");
                }
                break;
            case "ble_send_text":
                if (ble != null && ble.isConnected()) {
                    ble.sendText(args.optString("title", "MCP_Test"),
                        args.optString("text", "Hello from MCP"),
                        args.optBoolean("save", false));
                    sendResult(id, true, "Sent text over BLE", "");
                } else {
                    sendResult(id, false, "BLE not connected", "");
                }
                break;
            default:
                sendResult(id, false, "Unknown tool: " + tool, "");
        }
    }

    public static void downloadAndFlashFirmware(Context ctx, String rawBaseUrl, UsbStickS3 usb, UsbStickS3.Callback cb) {
        final Handler mainHandler = new Handler(Looper.getMainLooper());
        final UsbStickS3.Callback safeCb = new UsbStickS3.Callback() {
            @Override
            public void onProgress(String msg) {
                log(msg);
                if (cb != null) mainHandler.post(() -> cb.onProgress(msg));
            }
            @Override
            public void onDone(boolean ok, String summary, String logText) {
                log((ok ? "OK: " : "FAIL: ") + (summary != null ? summary.replace('\n', ' ') : ""));
                if (cb != null) mainHandler.post(() -> cb.onDone(ok, summary, logText));
            }
        };

        String clean = (rawBaseUrl == null) ? "" : rawBaseUrl.trim();
        String lower = clean.toLowerCase(Locale.ROOT);
        if (!clean.isEmpty() && !lower.startsWith("http://") && !lower.startsWith("https://")) {
            clean = "https://" + clean;
        }
        while (clean.endsWith("/")) clean = clean.substring(0, clean.length() - 1);
        final String base = clean;

        new Thread(() -> {
            try {
                File cacheDir = new File(ctx.getFilesDir(), "fw");
                cacheDir.mkdirs();
                String[] names = {"bootloader.bin", "partitions.bin", "boot_app0.bin", "firmware.bin"};
                byte[][] bins = new byte[4][];
                for (int i = 0; i < 4; i++) {
                    String fn = names[i];
                    File f = new File(cacheDir, fn);
                    byte[] data = null;
                    if (!base.isEmpty()) {
                        safeCb.onProgress("Đang tải " + fn + " (" + (i + 1) + "/4)...");
                        try {
                            data = httpGetBytes(base + "/fw/" + fn + "?t=" + System.currentTimeMillis());
                            if (isValidFwBin(i, data)) {
                                try (FileOutputStream fos = new FileOutputStream(f)) {
                                    fos.write(data);
                                }
                            } else {
                                data = null;
                            }
                        } catch (Exception dlErr) {
                            if (f.exists() && f.length() > 0) {
                                byte[] cached = readFile(f);
                                if (isValidFwBin(i, cached)) {
                                    safeCb.onProgress("Dùng bản cache cục bộ: " + fn);
                                    data = cached;
                                }
                            }
                            if (data == null) throw dlErr;
                        }
                    } else if (f.exists() && f.length() > 0) {
                        byte[] cached = readFile(f);
                        if (isValidFwBin(i, cached)) data = cached;
                    }
                    if (data == null || !isValidFwBin(i, data)) {
                        safeCb.onDone(false, "Tệp " + fn + " không hợp lệ hoặc chưa tải được.", "");
                        return;
                    }
                    bins[i] = data;
                }
                usb.eraseAndFlashFullFirmware(bins[0], bins[1], bins[2], bins[3], safeCb);
            } catch (Exception e) {
                safeCb.onDone(false, "Lỗi tải Firmware: " + e.getMessage(), "");
            }
        }, "StickS3-FW-DL").start();
    }

    private static boolean isValidFwBin(int idx, byte[] data) {
        if (data == null) return false;
        if (idx == 0) return data.length >= 4096 && (data[0] & 0xFF) == 0xE9; // bootloader
        if (idx == 1) return data.length >= 512 && (data[0] & 0xFF) == 0xAA && (data[1] & 0xFF) == 0x50; // partitions
        if (idx == 2) return data.length == 8192; // boot_app0
        if (idx == 3) return data.length >= 65536 && (data[0] & 0xFF) == 0xE9; // app firmware
        return false;
    }

    private void sendResult(String id, boolean ok, String summary, String logText) {
        final String target = (pollBaseUrl != null && !pollBaseUrl.isEmpty()) ? pollBaseUrl : baseUrl;
        new Thread(() -> {
            try {
                JSONObject res = new JSONObject();
                res.put("id", id);
                res.put("ok", ok);
                res.put("summary", summary != null ? summary : "");
                res.put("log", logText != null ? logText : "");
                httpPostJson(target + "/bridge/result?token=" + TOKEN, res.toString(), 10000);
            } catch (Exception ignored) {}
        }, "StickS3-MCP-Res").start();
    }

    private void postStatus(boolean run, String msg) {
        if (listener != null) main.post(() -> listener.onBridgeStatus(run, msg));
    }

    private static String httpPostJson(String urlStr, String body, int timeoutMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setInstanceFollowRedirects(true);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(timeoutMs);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setRequestProperty("Cache-Control", "no-cache");
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        conn.setFixedLengthStreamingMode(bytes.length);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(bytes);
        }
        try (InputStream is = conn.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    private static String httpGetText(String urlStr) throws Exception {
        return new String(httpGetBytes(urlStr), StandardCharsets.UTF_8);
    }

    private static byte[] httpGetBytes(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(60000);
        conn.setRequestProperty("Cache-Control", "no-cache");
        try {
            int code = conn.getResponseCode();
            if (code != 200) throw new Exception("HTTP " + code + " for " + urlStr);
            try (InputStream is = conn.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) != -1) out.write(buf, 0, n);
                return out.toByteArray();
            }
        } finally {
            conn.disconnect();
        }
    }

    private static byte[] readFile(File f) throws Exception {
        try (FileInputStream fis = new FileInputStream(f); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) != -1) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }
}
