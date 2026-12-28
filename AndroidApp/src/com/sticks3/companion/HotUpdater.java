package com.sticks3.companion;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Direct Hot-Update manager for StickS3 Companion:
 * - Updates gemini_bridge.js & config.json straight into filesDir/hot/ with ZERO APK reinstall.
 * - Detects when a native APK update is required/available and downloads + launches 1-tap install.
 */
public class HotUpdater {
    public static final int NATIVE_VERSION_CODE = 18;
    public static final String NATIVE_VERSION_NAME = "3.9";
    public static final String DEFAULT_OTA_URL = "https://hieungx1942.github.io/StickS3-Print";

    private static final String PREFS = "sticks3_prefs";
    private static final String KEY_URL = "update_url";
    private static final String KEY_HOT_VER = "hot_version";

    public interface UpdateCallback {
        void onHotUpdated(int hotVer, String changelog, boolean apkAvailable, String apkFullUrl, int latestNative);
        void onNativeRequired(int latestNative, String changelog, String apkFullUrl);
        void onUpToDate(int hotVer, int nativeVer, boolean apkAvailable, String apkFullUrl, int latestNative);
        void onError(String msg);
    }

    public interface ProgressCallback {
        void onProgress(int pct);
        void onDone(boolean ok, String msg);
    }

    private final Context ctx;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());

    public HotUpdater(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.prefs = this.ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public String getUpdateUrl() {
        String u = prefs.getString(KEY_URL, DEFAULT_OTA_URL);
        return (u == null || u.trim().isEmpty()) ? DEFAULT_OTA_URL : u;
    }

    private static String normalizeBaseUrl(String raw) {
        String clean = (raw == null) ? "" : raw.trim();
        if (clean.isEmpty()) return "";
        String lower = clean.toLowerCase(java.util.Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            clean = "http://" + clean;
        }
        while (clean.endsWith("/")) clean = clean.substring(0, clean.length() - 1);
        return clean;
    }

    public void setUpdateUrl(String url) {
        prefs.edit().putString(KEY_URL, normalizeBaseUrl(url)).apply();
    }

    public int getLocalHotVersion() {
        int stored = prefs.getInt(KEY_HOT_VER, 0);
        if (stored > 0) return stored;
        try {
            String raw = readAssetText("hot/manifest.json");
            return new JSONObject(raw).optInt("hotVersion", 1);
        } catch (Exception e) {
            return 1;
        }
    }

    public String readHotFile(String name) {
        File local = new File(new File(ctx.getFilesDir(), "hot"), name);
        if (local.exists() && local.length() > 0) {
            try (FileInputStream fis = new FileInputStream(local)) {
                return readAll(fis);
            } catch (Exception ignored) {}
        }
        try {
            return readAssetText("hot/" + name);
        } catch (Exception e) {
            return "";
        }
    }

    public JSONObject loadConfig() {
        try {
            String raw = readHotFile("config.json");
            if (!raw.isEmpty()) return new JSONObject(raw);
        } catch (Exception ignored) {}
        return new JSONObject();
    }

    public void resetHotToDefault() {
        File dir = new File(ctx.getFilesDir(), "hot");
        deleteDir(dir);
        prefs.edit().remove(KEY_HOT_VER).apply();
    }

    public void checkAndUpdate(String rawBaseUrl, UpdateCallback cb) {
        String baseUrl = normalizeBaseUrl(rawBaseUrl);
        if (baseUrl.isEmpty()) {
            main.post(() -> cb.onError("Chưa nhập URL máy chủ cập nhật"));
            return;
        }
        setUpdateUrl(baseUrl);
        final String fBase = baseUrl;

        new Thread(() -> {
            try {
                String manifestStr = httpGetText(fBase + "/manifest.json?t=" + System.currentTimeMillis());
                JSONObject m = new JSONObject(manifestStr);
                int remoteHot = m.optInt("hotVersion", 0);
                int minNative = m.optInt("minNativeVersion", NATIVE_VERSION_CODE);
                int latestNative = m.optInt("latestNativeVersion", minNative);
                String changelog = m.optString("changelog", "");
                String apkRel = m.optString("apkUrl", "StickS3Companion.apk");
                String apkFull = (apkRel.startsWith("http://") || apkRel.startsWith("https://"))
                    ? apkRel
                    : (fBase + "/" + apkRel);
                boolean apkAvail = latestNative > NATIVE_VERSION_CODE;

                if (minNative > NATIVE_VERSION_CODE) {
                    main.post(() -> cb.onNativeRequired(latestNative, changelog, apkFull));
                    return;
                }

                int localHot = getLocalHotVersion();
                if (remoteHot > localHot) {
                    JSONArray files = m.optJSONArray("files");
                    if (files == null || files.length() == 0) {
                        main.post(() -> cb.onError("manifest.json thiếu danh sách files"));
                        return;
                    }
                    File tmpDir = new File(ctx.getFilesDir(), "hot_tmp");
                    deleteDir(tmpDir);
                    if (!tmpDir.mkdirs()) {
                        main.post(() -> cb.onError("Không tạo được thư mục tạm"));
                        return;
                    }
                    for (int i = 0; i < files.length(); i++) {
                        String fn = files.getString(i);
                        if (fn == null || fn.trim().isEmpty() || fn.contains("..") || fn.contains("/") || fn.contains("\\")) continue;
                        byte[] data = httpGetBytes(fBase + "/" + fn + "?t=" + System.currentTimeMillis());
                        if (data.length == 0) {
                            deleteDir(tmpDir);
                            main.post(() -> cb.onError("File tải về rỗng: " + fn));
                            return;
                        }
                        try (FileOutputStream fos = new FileOutputStream(new File(tmpDir, fn))) {
                            fos.write(data);
                        }
                    }
                    try (FileOutputStream fos = new FileOutputStream(new File(tmpDir, "manifest.json"))) {
                        fos.write(manifestStr.getBytes(StandardCharsets.UTF_8));
                    }

                    File hotDir = new File(ctx.getFilesDir(), "hot");
                    deleteDir(hotDir);
                    if (!tmpDir.renameTo(hotDir)) {
                        // Fallback copy if rename fails
                        hotDir.mkdirs();
                        File[] list = tmpDir.listFiles();
                        if (list != null) {
                            for (File f : list) {
                                copyFile(f, new File(hotDir, f.getName()));
                            }
                        }
                        deleteDir(tmpDir);
                    }
                    prefs.edit().putInt(KEY_HOT_VER, remoteHot).apply();
                    main.post(() -> cb.onHotUpdated(remoteHot, changelog, apkAvail, apkFull, latestNative));
                } else {
                    main.post(() -> cb.onUpToDate(localHot, NATIVE_VERSION_CODE, apkAvail, apkFull, latestNative));
                }
            } catch (Exception e) {
                main.post(() -> cb.onError("Lỗi kiểm tra cập nhật: " + e.getMessage()));
            }
        }, "StickS3-HotUpdate").start();
    }

    public void downloadApkAndInstall(Activity act, String apkFullUrl, ProgressCallback cb) {
        // Flush & back up raw WebView cookie DB BEFORE launching APK installer
        AiSessionCache.backupRawWebViewDb(act);
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                String startUrl = apkFullUrl + (apkFullUrl.contains("?") ? "&" : "?") + "t=" + System.currentTimeMillis();
                conn = openWithRedirects(startUrl, 12000, 120000);
                int code = conn.getResponseCode();
                if (code != 200) {
                    main.post(() -> cb.onDone(false, "HTTP " + code));
                    return;
                }
                int total = conn.getContentLength();
                File outFile = new File(act.getCacheDir(), "update.apk");
                try (InputStream is = conn.getInputStream(); FileOutputStream fos = new FileOutputStream(outFile)) {
                    byte[] buf = new byte[8192];
                    int n;
                    long got = 0;
                    int lastPct = -1;
                    while ((n = is.read(buf)) != -1) {
                        fos.write(buf, 0, n);
                        got += n;
                        if (total > 0) {
                            int pct = (int) (got * 100 / total);
                            if (pct >= lastPct + 5) {
                                lastPct = pct;
                                main.post(() -> cb.onProgress(pct));
                            }
                        }
                    }
                }
                main.post(() -> {
                    cb.onProgress(100);
                    AiSessionCache.backupRawWebViewDb(act);
                    launchApkInstaller(act);
                    cb.onDone(true, "Đã tải APK — bấm Cài đặt");
                });
            } catch (Exception e) {
                main.post(() -> cb.onDone(false, "Lỗi tải APK: " + e.getMessage()));
            } finally {
                if (conn != null) conn.disconnect();
            }
        }, "StickS3-APK-DL").start();
    }

    private void launchApkInstaller(Activity act) {
        if (Build.VERSION.SDK_INT >= 26 && !act.getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(act, "Hãy cho phép StickS3 AI cài đặt ứng dụng (chỉ 1 lần)", Toast.LENGTH_LONG).show();
            Intent perm = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + act.getPackageName()));
            act.startActivity(perm);
            return;
        }
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(Uri.parse("content://com.sticks3.companion.apkprovider/update.apk"),
            "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        act.startActivity(i);
    }

    private String readAssetText(String path) throws Exception {
        try (InputStream is = ctx.getAssets().open(path)) {
            return readAll(is);
        }
    }

    private static String readAll(InputStream is) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) != -1) baos.write(buf, 0, n);
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String httpGetText(String u) throws Exception {
        return new String(httpGetBytes(u), StandardCharsets.UTF_8);
    }

    private static HttpURLConnection openWithRedirects(String urlStr, int connectMs, int readMs) throws Exception {
        String cur = urlStr;
        for (int hops = 0; hops < 6; hops++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(cur).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(connectMs);
            conn.setReadTimeout(readMs);
            conn.setRequestProperty("Cache-Control", "no-cache");
            conn.setRequestProperty("User-Agent", "StickS3Companion/" + NATIVE_VERSION_NAME);
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) throw new Exception("Redirect rỗng (HTTP " + code + ")");
                cur = new URL(new URL(cur), loc).toString();
                continue;
            }
            return conn;
        }
        throw new Exception("Quá nhiều lần chuyển hướng HTTP");
    }

    private static byte[] httpGetBytes(String urlStr) throws Exception {
        HttpURLConnection conn = openWithRedirects(urlStr, 8000, 15000);
        try {
            int code = conn.getResponseCode();
            if (code != 200) throw new Exception("HTTP " + code);
            try (InputStream is = conn.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) != -1) out.write(buf, 0, n);
                return out.toByteArray();
            }
        } finally {
            conn.disconnect();
        }
    }

    private static void copyFile(File src, File dst) throws Exception {
        try (FileInputStream fis = new FileInputStream(src); FileOutputStream fos = new FileOutputStream(dst)) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) != -1) fos.write(buf, 0, n);
        }
    }

    private static void deleteDir(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteDir(c);
        }
        f.delete();
    }
}
