package com.sticks3.companion;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;
import android.webkit.WebView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Raw Chromium WebView Cookie DB backup/restore (preserves exact Domain, HttpOnly, SameSite,
 * __Host-, __Secure- attributes without ever re-injecting strings via CookieManager.setCookie()).
 *
 * Includes a one-time cleanup migration for v3.0's duplicate-cookie bug that caused Google
 * "problem with cookies" errors on accounts.google.com.
 */
public class AiSessionCache {
    private static final String PREFS = "sticks3_prefs";
    private static final String KEY_COOKIE_FIX_V31 = "cookie_fix_v31_done";
    private static final String KEY_PENDING_RESTORE = "pending_db_restore_v31";
    private static final String KEY_SAVED_AT = "ai_db_saved_at";
    private static final String DB_ZIP_NAME = "ai_session_db.zip";
    private static final String LEGACY_JSON_NAME = "ai_session_cache.json";

    private static final String[] DB_REL_PATHS = new String[]{
        "Default/Cookies",
        "Default/Cookies-wal",
        "Default/Cookies-shm",
        "Default/Cookies-journal",
        "Cookies",
        "Cookies-wal",
        "Cookies-shm",
        "Cookies-journal",
        "Local State"
    };

    public interface StatusCallback {
        void onDone(boolean ok, String summary);
    }

    private static File webViewDir(Context ctx) {
        return new File(ctx.getDataDir(), "app_webview");
    }

    private static File primaryZip(Context ctx) {
        return new File(ctx.getFilesDir(), DB_ZIP_NAME);
    }

    private static File mirrorZip(Context ctx) {
        File ext = ctx.getExternalFilesDir(null);
        return ext != null ? new File(ext, DB_ZIP_NAME) : null;
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String getCacheSummary(Context ctx) {
        File z = primaryZip(ctx);
        if (!z.exists() || z.length() == 0) {
            File m = mirrorZip(ctx);
            if (m != null && m.exists() && m.length() > 0) z = m;
        }
        long ts = prefs(ctx).getLong(KEY_SAVED_AT, 0L);
        if (prefs(ctx).getBoolean(KEY_PENDING_RESTORE, false)) {
            return "Đang chờ mở lại app để khôi phục DB";
        }
        if (!z.exists() || z.length() == 0 || ts <= 0) {
            return "Chưa có bản sao lưu DB cookie.";
        }
        String tStr = new SimpleDateFormat("HH:mm dd/MM", Locale.ROOT).format(new Date(ts));
        long kb = Math.max(1, (z.length() + 512) / 1024);
        return "Đã lưu DB (" + kb + " KB) • " + tStr;
    }

    /**
     * MUST be called in onCreate() BEFORE creating any WebView or calling CookieManager.getInstance()!
     * Only restores if a forced import is queued OR if the WebView Cookies DB is missing/empty.
     */
    public static void restoreDbIfMissingBeforeWebView(Context ctx) {
        try {
            File wvDir = webViewDir(ctx);
            File dbNew = new File(wvDir, "Default/Cookies");
            File dbOld = new File(wvDir, "Cookies");
            boolean forced = prefs(ctx).getBoolean(KEY_PENDING_RESTORE, false);
            boolean missing = (!dbNew.exists() || dbNew.length() < 4096) &&
                              (!dbOld.exists() || dbOld.length() < 4096);
            if (!forced && !missing) return;

            File src = primaryZip(ctx);
            if (!src.exists() || src.length() == 0) {
                File m = mirrorZip(ctx);
                if (m != null && m.exists() && m.length() > 0) src = m;
            }
            if (!src.exists() || src.length() == 0) {
                if (forced) prefs(ctx).edit().putBoolean(KEY_PENDING_RESTORE, false).apply();
                return;
            }

            if (extractZipToWebViewDir(src, wvDir)) {
                prefs(ctx).edit()
                    .putBoolean(KEY_PENDING_RESTORE, false)
                    .putBoolean(KEY_COOKIE_FIX_V31, true)
                    .apply();
            }
        } catch (Exception ignored) {}
    }

    /**
     * One-time cleanup of duplicate/corrupt Google cookies injected by v3.0's string-based setCookie().
     */
    public static void cleanupLegacyCorruptCookiesOnce(Context ctx, Runnable onReady) {
        SharedPreferences p = prefs(ctx);
        if (p.getBoolean(KEY_COOKIE_FIX_V31, false)) {
            if (onReady != null) onReady.run();
            return;
        }
        try {
            new File(ctx.getFilesDir(), LEGACY_JSON_NAME).delete();
            File ext = ctx.getExternalFilesDir(null);
            if (ext != null) new File(ext, LEGACY_JSON_NAME).delete();
        } catch (Exception ignored) {}

        try {
            CookieManager cm = CookieManager.getInstance();
            cm.removeAllCookies(ignored -> {
                try { cm.flush(); } catch (Exception ignored2) {}
                p.edit().putBoolean(KEY_COOKIE_FIX_V31, true).apply();
                if (onReady != null) new Handler(Looper.getMainLooper()).post(onReady);
            });
        } catch (Exception e) {
            p.edit().putBoolean(KEY_COOKIE_FIX_V31, true).apply();
            if (onReady != null) onReady.run();
        }
    }

    public static void clearAllCookies(Context ctx, Runnable onDone) {
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.removeAllCookies(ignored -> {
                try { cm.flush(); } catch (Exception ignored2) {}
                try { primaryZip(ctx).delete(); } catch (Exception ignored3) {}
                try {
                    File m = mirrorZip(ctx);
                    if (m != null) m.delete();
                } catch (Exception ignored4) {}
                prefs(ctx).edit().remove(KEY_SAVED_AT).putBoolean(KEY_PENDING_RESTORE, false).apply();
                if (onDone != null) new Handler(Looper.getMainLooper()).post(onDone);
            });
        } catch (Exception e) {
            if (onDone != null) onDone.run();
        }
    }

    public static void flushCookiesOnly() {
        try {
            CookieManager.getInstance().flush();
        } catch (Exception ignored) {}
    }

    public static String backupRawWebViewDb(Context ctx) {
        flushCookiesOnly();
        try {
            File wvDir = webViewDir(ctx);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            int count = 0;
            try (ZipOutputStream zos = new ZipOutputStream(baos)) {
                for (String rel : DB_REL_PATHS) {
                    File f = new File(wvDir, rel);
                    if (!f.exists() || !f.isFile() || f.length() == 0) continue;
                    ZipEntry e = new ZipEntry(rel);
                    zos.putNextEntry(e);
                    try (FileInputStream fis = new FileInputStream(f)) {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = fis.read(buf)) != -1) zos.write(buf, 0, n);
                    }
                    zos.closeEntry();
                    count++;
                }
            }
            if (count == 0) return getCacheSummary(ctx);

            byte[] zipBytes = baos.toByteArray();
            writeAtomic(primaryZip(ctx), zipBytes);
            File m = mirrorZip(ctx);
            if (m != null) {
                try { writeAtomic(m, zipBytes); } catch (Exception ignored) {}
            }
            prefs(ctx).edit().putLong(KEY_SAVED_AT, System.currentTimeMillis()).apply();
            return getCacheSummary(ctx);
        } catch (Exception e) {
            return "Lỗi sao lưu DB cookie";
        }
    }

    public static void backupNow(Context ctx, WebView webView, StatusCallback cb) {
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            String summary = backupRawWebViewDb(ctx);
            if (cb != null) main.post(() -> cb.onDone(true, summary));
        }, "StickS3-DB-Backup").start();
    }

    public static boolean exportToStream(Context ctx, OutputStream os) {
        try {
            backupRawWebViewDb(ctx);
            File z = primaryZip(ctx);
            if (!z.exists() || z.length() == 0) return false;
            try (FileInputStream fis = new FileInputStream(z)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = fis.read(buf)) != -1) os.write(buf, 0, n);
            }
            os.flush();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static String importFromStream(Context ctx, InputStream is) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) out.write(buf, 0, n);
            byte[] data = out.toByteArray();
            if (data.length < 22 || data[0] != 'P' || data[1] != 'K') return null;

            writeAtomic(primaryZip(ctx), data);
            File m = mirrorZip(ctx);
            if (m != null) {
                try { writeAtomic(m, data); } catch (Exception ignored) {}
            }
            prefs(ctx).edit()
                .putLong(KEY_SAVED_AT, System.currentTimeMillis())
                .putBoolean(KEY_PENDING_RESTORE, true)
                .apply();
            return "Đã nhập DB — hãy tắt hẳn & mở lại app";
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean extractZipToWebViewDir(File zipFile, File wvDir) {
        boolean any = false;
        if (!wvDir.exists()) wvDir.mkdirs();
        try (ZipInputStream zis = new ZipInputStream(new FileInputStream(zipFile))) {
            ZipEntry entry;
            byte[] buf = new byte[8192];
            while ((entry = zis.getNextEntry()) != null) {
                String name = entry.getName().replace('\\', '/');
                if (name.contains("..") || name.startsWith("/")) continue;
                boolean allowed = false;
                for (String rel : DB_REL_PATHS) {
                    if (rel.equals(name)) { allowed = true; break; }
                }
                if (!allowed) continue;

                File target = new File(wvDir, name);
                File parent = target.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                try (FileOutputStream fos = new FileOutputStream(target)) {
                    int n;
                    while ((n = zis.read(buf)) != -1) fos.write(buf, 0, n);
                }
                zis.closeEntry();
                any = true;
            }
        } catch (Exception ignored) {
            return false;
        }
        return any;
    }

    private static void writeAtomic(File target, byte[] data) throws Exception {
        File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(data);
            fos.getFD().sync();
        }
        if (target.exists() && !target.delete()) {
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
}
