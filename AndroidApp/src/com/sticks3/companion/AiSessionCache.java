package com.sticks3.companion;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;
import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Iterator;
import java.util.Locale;

/**
 * Persistent AI account session cache (cookies + origin localStorage).
 * Saves atomically to filesDir/ai_session_cache.json and mirrors to externalFilesDir
 * so Google/Gemini, ChatGPT, and Duck.ai logins survive APK updates seamlessly.
 * Security: NEVER logs cookie or token values anywhere.
 */
public class AiSessionCache {
    private static final String FILE_NAME = "ai_session_cache.json";
    private static final String[] DOMAINS = new String[]{
        "https://google.com",
        "https://www.google.com",
        "https://accounts.google.com",
        "https://gemini.google.com",
        "https://myaccount.google.com",
        "https://ogs.google.com",
        "https://chatgpt.com",
        "https://openai.com",
        "https://auth.openai.com",
        "https://duck.ai",
        "https://duckduckgo.com"
    };

    public interface StatusCallback {
        void onDone(boolean ok, String summary);
    }

    private static File primaryFile(Context ctx) {
        return new File(ctx.getFilesDir(), FILE_NAME);
    }

    private static File mirrorFile(Context ctx) {
        File ext = ctx.getExternalFilesDir(null);
        return ext != null ? new File(ext, FILE_NAME) : null;
    }

    private static JSONObject loadCacheJson(Context ctx) {
        File p = primaryFile(ctx);
        JSONObject obj = readJsonFile(p);
        if (obj != null) return obj;
        File m = mirrorFile(ctx);
        if (m != null) {
            obj = readJsonFile(m);
            if (obj != null) return obj;
        }
        return new JSONObject();
    }

    private static JSONObject readJsonFile(File f) {
        if (f == null || !f.exists() || f.length() == 0) return null;
        try (FileInputStream fis = new FileInputStream(f); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) != -1) out.write(buf, 0, n);
            return new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void saveCacheAtomic(Context ctx, JSONObject obj) throws Exception {
        byte[] bytes = obj.toString().getBytes(StandardCharsets.UTF_8);
        writeAtomic(primaryFile(ctx), bytes);
        File m = mirrorFile(ctx);
        if (m != null) {
            try { writeAtomic(m, bytes); } catch (Exception ignored) {}
        }
    }

    private static void writeAtomic(File target, byte[] data) throws Exception {
        File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(data);
            fos.getFD().sync();
        }
        if (target.exists() && !target.delete()) {
            // Fallback direct overwrite if delete blocked
            try (FileOutputStream fos = new FileOutputStream(target)) {
                fos.write(data);
                fos.getFD().sync();
            }
            tmp.delete();
            return;
        }
        if (!tmp.renameTo(target)) {
            try (FileOutputStream fos = new FileOutputStream(target)) {
                fos.write(data);
                fos.getFD().sync();
            }
            tmp.delete();
        }
    }

    public static String getCacheSummary(Context ctx) {
        JSONObject obj = loadCacheJson(ctx);
        long ts = obj.optLong("updatedAt", 0L);
        JSONObject cookies = obj.optJSONObject("cookies");
        int domainCount = cookies != null ? cookies.length() : 0;
        if (ts <= 0 || domainCount == 0) {
            return "Chưa có bản lưu phiên AI.";
        }
        String tStr = new SimpleDateFormat("HH:mm dd/MM", Locale.ROOT).format(new Date(ts));
        return "Đã lưu " + domainCount + " miền • " + tStr;
    }

    public static void restoreCookiesBeforeLoad(Context ctx) {
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            JSONObject obj = loadCacheJson(ctx);
            JSONObject cookies = obj.optJSONObject("cookies");
            if (cookies == null || cookies.length() == 0) return;

            Iterator<String> it = cookies.keys();
            while (it.hasNext()) {
                String domainUrl = it.next();
                String raw = cookies.optString(domainUrl, "");
                if (raw.isEmpty()) continue;
                String[] parts = raw.split(";");
                for (String part : parts) {
                    String kv = part.trim();
                    if (kv.isEmpty() || !kv.contains("=")) continue;
                    cm.setCookie(domainUrl, kv + "; path=/; Secure");
                }
            }
            cm.flush();
        } catch (Exception ignored) {}
    }

    public static String flushAndBackupCookiesOnly(Context ctx) {
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.flush();
            JSONObject root = loadCacheJson(ctx);
            JSONObject cookiesObj = root.optJSONObject("cookies");
            if (cookiesObj == null) cookiesObj = new JSONObject();

            for (String domain : DOMAINS) {
                String c = cm.getCookie(domain);
                if (c != null && !c.trim().isEmpty()) {
                    cookiesObj.put(domain, c.trim());
                }
            }
            root.put("version", 1);
            root.put("updatedAt", System.currentTimeMillis());
            root.put("cookies", cookiesObj);
            if (!root.has("localStorage")) {
                root.put("localStorage", new JSONObject());
            }
            saveCacheAtomic(ctx, root);
            return getCacheSummary(ctx);
        } catch (Exception e) {
            return "Lỗi lưu phiên AI";
        }
    }

    public static void backupNow(Context ctx, WebView webView, StatusCallback cb) {
        final Handler main = new Handler(Looper.getMainLooper());
        String summary = flushAndBackupCookiesOnly(ctx);

        if (webView == null) {
            if (cb != null) main.post(() -> cb.onDone(true, summary));
            return;
        }
        String url = webView.getUrl();
        String origin = extractOrigin(url);
        if (origin == null || origin.isEmpty()) {
            if (cb != null) main.post(() -> cb.onDone(true, summary));
            return;
        }

        String js = "(function(){try{var o={};for(var i=0;i<localStorage.length;i++){var k=localStorage.key(i);o[k]=localStorage.getItem(k);}return JSON.stringify(o);}catch(e){return '';}})()";
        webView.evaluateJavascript(js, value -> {
            try {
                if (value != null && !value.equals("null") && !value.equals("\"\"")) {
                    String decoded = new JSONArray("[" + value + "]").getString(0);
                    if (decoded != null && !decoded.isEmpty() && decoded.startsWith("{")) {
                        JSONObject lsMap = new JSONObject(decoded);
                        if (lsMap.length() > 0 && lsMap.toString().length() <= 262144) {
                            JSONObject root = loadCacheJson(ctx);
                            JSONObject allLs = root.optJSONObject("localStorage");
                            if (allLs == null) allLs = new JSONObject();
                            allLs.put(origin, lsMap);
                            root.put("localStorage", allLs);
                            root.put("updatedAt", System.currentTimeMillis());
                            saveCacheAtomic(ctx, root);
                        }
                    }
                }
            } catch (Exception ignored) {}
            String done = getCacheSummary(ctx);
            if (cb != null) main.post(() -> cb.onDone(true, done));
        });
    }

    public static void restoreLocalStorageIfNeeded(Context ctx, WebView webView, String url) {
        if (webView == null) return;
        String origin = extractOrigin(url);
        if (origin == null || origin.isEmpty()) return;
        try {
            JSONObject root = loadCacheJson(ctx);
            JSONObject allLs = root.optJSONObject("localStorage");
            if (allLs == null) return;
            JSONObject saved = allLs.optJSONObject(origin);
            if (saved == null || saved.length() == 0) return;

            String jsonLiteral = JSONObject.quote(saved.toString());
            String js = "(function(){try{var d=JSON.parse(" + jsonLiteral + ");for(var k in d){if(d.hasOwnProperty(k)&&localStorage.getItem(k)===null){localStorage.setItem(k,d[k]);}}}catch(e){}})()";
            webView.evaluateJavascript(js, null);
        } catch (Exception ignored) {}
    }

    public static boolean exportToStream(Context ctx, OutputStream os) {
        try {
            flushAndBackupCookiesOnly(ctx);
            JSONObject obj = loadCacheJson(ctx);
            byte[] data = obj.toString(2).getBytes(StandardCharsets.UTF_8);
            os.write(data);
            os.flush();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static String importFromStream(Context ctx, InputStream is) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) out.write(buf, 0, n);
            String raw = new String(out.toByteArray(), StandardCharsets.UTF_8);
            JSONObject obj = new JSONObject(raw);
            if (!obj.has("cookies")) {
                return null;
            }
            obj.put("updatedAt", System.currentTimeMillis());
            saveCacheAtomic(ctx, obj);
            restoreCookiesBeforeLoad(ctx);
            return getCacheSummary(ctx);
        } catch (Exception e) {
            return null;
        }
    }

    private static String extractOrigin(String url) {
        if (url == null || url.isEmpty()) return null;
        try {
            Uri u = Uri.parse(url);
            String scheme = u.getScheme();
            String host = u.getHost();
            if (scheme == null || host == null) return null;
            if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme)) return null;
            String lower = host.toLowerCase(Locale.ROOT);
            if (lower.contains("google.com") || lower.contains("chatgpt.com") ||
                lower.contains("openai.com") || lower.contains("duck.ai") ||
                lower.contains("duckduckgo.com")) {
                return scheme + "://" + host;
            }
            return null;
        } catch (Exception ignored) {
            return null;
        }
    }
}
