package com.sticks3.companion;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.RemoteException;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import moe.shizuku.server.IRemoteProcess;
import moe.shizuku.server.IShizukuApplication;
import moe.shizuku.server.IShizukuService;

/**
 * Pure-Java Shizuku v13 IPC client for deep background whitelisting on Android & Chinese OEM ROMs.
 * Zero androidx dependencies; connects through ShizukuProvider binder handoff.
 */
public class ShizukuBridge {
    public static final String MANAGER_PKG = "moe.shizuku.privileged.api";
    public static final int SERVER_API_VERSION = 13;
    public static final int REQ_CODE_PERM = 8301;

    private static final String BINDER_DESCRIPTOR = "moe.shizuku.server.IShizukuService";
    private static final int TX_ATTACH_APP_V13 = IBinder.FIRST_CALL_TRANSACTION + 17; // 18
    private static final int TX_ATTACH_APP_V11 = IBinder.FIRST_CALL_TRANSACTION + 13; // 14

    private static final String ATTACH_APP_API_VER = "shizuku:attach-api-version";
    private static final String ATTACH_APP_PKG = "shizuku:attach-package-name";
    private static final String BIND_REPLY_VER = "shizuku:attach-reply-version";
    private static final String BIND_REPLY_UID = "shizuku:attach-reply-uid";
    private static final String BIND_REPLY_GRANTED = "shizuku:attach-reply-permission-granted";
    private static final String PERM_REPLY_ALLOWED = "shizuku:request-permission-reply-allowed";

    public interface Listener {
        void onShizukuChanged();
        void onPermissionResult(int requestCode, boolean granted);
    }

    public interface ActionCallback {
        void onDone(boolean ok, String summary, String detail);
    }

    public static class ShellResult {
        public final int exitCode;
        public final String output;

        public ShellResult(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output != null ? output : "";
        }
    }

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArrayList<Listener> LISTENERS = new CopyOnWriteArrayList<>();

    private static volatile IBinder binder;
    private static volatile IShizukuService service;
    private static volatile int serverUid = -1;
    private static volatile int serverVersion = -1;
    private static volatile boolean permissionGranted = false;
    private static volatile boolean binderReady = false;
    private static volatile boolean preV11 = false;

    private static final IShizukuApplication APP_STUB = new IShizukuApplication.Stub() {
        @Override
        public void bindApplication(Bundle data) {
            if (data != null) {
                serverUid = data.getInt(BIND_REPLY_UID, -1);
                serverVersion = data.getInt(BIND_REPLY_VER, -1);
                permissionGranted = data.getBoolean(BIND_REPLY_GRANTED, false);
            }
            binderReady = true;
            notifyChanged();
        }

        @Override
        public void dispatchRequestPermissionResult(int requestCode, Bundle data) {
            boolean allowed = data != null && data.getBoolean(PERM_REPLY_ALLOWED, false);
            permissionGranted = allowed;
            notifyPermissionResult(requestCode, allowed);
            notifyChanged();
        }

        @Override
        public void showPermissionConfirmation(int requestUid, int requestPid, String requestPackageName, int requestCode) {
            // App client does not display confirmation UI
        }
    };

    private static final IBinder.DeathRecipient DEATH_RECIPIENT = () -> {
        binderReady = false;
        onBinderReceived(null, null);
    };

    public static void addListener(Listener l) {
        if (l != null && !LISTENERS.contains(l)) LISTENERS.add(l);
    }

    public static void removeListener(Listener l) {
        if (l != null) LISTENERS.remove(l);
    }

    private static void notifyChanged() {
        MAIN.post(() -> {
            for (Listener l : LISTENERS) {
                try { l.onShizukuChanged(); } catch (Throwable ignored) {}
            }
        });
    }

    private static void notifyPermissionResult(int reqCode, boolean granted) {
        MAIN.post(() -> {
            for (Listener l : LISTENERS) {
                try { l.onPermissionResult(reqCode, granted); } catch (Throwable ignored) {}
            }
        });
    }

    public static IBinder getBinder() {
        return binder;
    }

    public static boolean isBinderAlive() {
        IBinder b = binder;
        return b != null && b.pingBinder() && service != null;
    }

    public static boolean isReady() {
        return binderReady && isBinderAlive();
    }

    public static int getServerUid() {
        return serverUid;
    }

    public static int getServerVersion() {
        return serverVersion;
    }

    public static boolean isInstalled(Context ctx) {
        try {
            ctx.getPackageManager().getPackageInfo(MANAGER_PKG, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void onBinderReceived(IBinder newBinder, String packageName) {
        IBinder attachTarget = null;
        boolean shouldNotify = false;
        synchronized (LOCK) {
            if (binder == newBinder) return;

            IBinder old = binder;
            if (old != null) {
                try { old.unlinkToDeath(DEATH_RECIPIENT, 0); } catch (Throwable ignored) {}
            }

            if (newBinder == null) {
                binder = null;
                service = null;
                serverUid = -1;
                serverVersion = -1;
                permissionGranted = false;
                binderReady = false;
                preV11 = false;
                shouldNotify = true;
            } else {
                binder = newBinder;
                service = IShizukuService.Stub.asInterface(newBinder);
                permissionGranted = false;
                binderReady = false;
                preV11 = false;
                try {
                    newBinder.linkToDeath(DEATH_RECIPIENT, 0);
                } catch (Throwable ignored) {}
                attachTarget = newBinder;
            }
        }

        if (shouldNotify) {
            notifyChanged();
            return;
        }
        if (attachTarget == null) return;

        boolean attached = false;
        try {
            attached = attachApplicationV13(attachTarget, packageName);
        } catch (Throwable ignored) {}
        if (!attached) {
            try {
                attached = attachApplicationV11(attachTarget, packageName);
            } catch (Throwable ignored) {}
        }
        if (!attached) {
            synchronized (LOCK) {
                if (binder == attachTarget) {
                    preV11 = true;
                    binderReady = true;
                }
            }
            notifyChanged();
        }
    }

    private static boolean attachApplicationV13(IBinder b, String pkg) throws RemoteException {
        Bundle args = new Bundle();
        args.putInt(ATTACH_APP_API_VER, SERVER_API_VERSION);
        args.putString(ATTACH_APP_PKG, pkg);

        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(BINDER_DESCRIPTOR);
            data.writeStrongBinder(APP_STUB.asBinder());
            data.writeInt(1);
            args.writeToParcel(data, 0);
            boolean ok = b.transact(TX_ATTACH_APP_V13, data, reply, 0);
            if (!ok) return false;
            reply.readException();
            return true;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static boolean attachApplicationV11(IBinder b, String pkg) throws RemoteException {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(BINDER_DESCRIPTOR);
            data.writeStrongBinder(APP_STUB.asBinder());
            data.writeString(pkg);
            boolean ok = b.transact(TX_ATTACH_APP_V11, data, reply, 0);
            if (!ok) return false;
            reply.readException();
            return true;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    public static boolean hasPermission() {
        if (!isBinderAlive()) return false;
        if (permissionGranted) return true;
        if (preV11) return true;
        try {
            boolean granted = service.checkSelfPermission();
            permissionGranted = granted;
            return granted;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean requestPermission(int requestCode) {
        if (!isBinderAlive()) return false;
        try {
            service.requestPermission(requestCode);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean openShizukuApp(Context ctx) {
        try {
            Intent i = ctx.getPackageManager().getLaunchIntentForPackage(MANAGER_PKG);
            if (i == null) return false;
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static String getStatusLabel(Context ctx) {
        if (!isInstalled(ctx)) return "Chưa cài Shizuku";
        if (!isBinderAlive()) return "Shizuku chưa chạy";
        if (!hasPermission()) return "Chờ cấp quyền Shizuku";
        String mode = (serverUid == 0) ? "root" : ("adb uid " + serverUid);
        return "Sẵn sàng (" + mode + (serverVersion > 0 ? ", v" + serverVersion : "") + ")";
    }

    public static ShellResult execShell(String cmd, long timeoutMs) {
        if (cmd == null || cmd.trim().isEmpty()) {
            return new ShellResult(-1, "Lệnh rỗng");
        }
        IShizukuService svc = service;
        if (svc == null || !isBinderAlive()) {
            return new ShellResult(-1, "Shizuku chưa sẵn sàng");
        }
        IRemoteProcess proc = null;
        try {
            proc = svc.newProcess(new String[]{"sh", "-c", cmd + " 2>&1"}, null, null);
            if (proc == null) return new ShellResult(-1, "Không tạo được tiến trình Shizuku");
            ParcelFileDescriptor pfd = proc.getInputStream();
            final ByteArrayOutputStream baos = new ByteArrayOutputStream();
            Thread reader = null;
            if (pfd != null) {
                final InputStream is = new ParcelFileDescriptor.AutoCloseInputStream(pfd);
                reader = new Thread(() -> {
                    try {
                        byte[] buf = new byte[1024];
                        int n;
                        while ((n = is.read(buf)) != -1) {
                            baos.write(buf, 0, n);
                        }
                    } catch (Throwable ignored) {}
                    finally {
                        try { is.close(); } catch (Throwable ignored) {}
                    }
                }, "StickS3-ShizukuRead");
                reader.start();
            }

            int exit;
            boolean finished;
            try {
                finished = proc.waitForTimeout(Math.max(1000L, timeoutMs), "MILLISECONDS");
            } catch (Throwable t) {
                exit = proc.waitFor();
                finished = true;
            }
            if (finished) {
                try { exit = proc.exitValue(); } catch (Throwable t) { exit = 0; }
            } else {
                exit = -2;
                try { proc.destroy(); } catch (Throwable ignored) {}
            }
            if (reader != null) {
                try { reader.join(800); } catch (InterruptedException ignored) {}
            }
            String out = new String(baos.toByteArray(), StandardCharsets.UTF_8).trim();
            return new ShellResult(exit, out);
        } catch (Throwable t) {
            return new ShellResult(-1, "Lỗi: " + t.getMessage());
        } finally {
            if (proc != null) {
                try { proc.destroy(); } catch (Throwable ignored) {}
            }
        }
    }

    public static void applyDeepWhitelist(Context ctx, ActionCallback cb) {
        final String pkg = ctx.getPackageName();
        final int uid = Process.myUid();
        new Thread(() -> {
            if (!isBinderAlive() || !hasPermission()) {
                postCallback(cb, false, "Shizuku chưa chạy hoặc chưa cấp quyền", "");
                return;
            }
            List<String[]> coreCmds = new ArrayList<>();
            coreCmds.add(new String[]{"Doze Whitelist", "dumpsys deviceidle whitelist +" + pkg});
            coreCmds.add(new String[]{"RUN_IN_BACKGROUND", "cmd appops set " + pkg + " RUN_IN_BACKGROUND allow"});
            coreCmds.add(new String[]{"RUN_ANY_IN_BACKGROUND", "cmd appops set " + pkg + " RUN_ANY_IN_BACKGROUND allow"});
            coreCmds.add(new String[]{"WAKE_LOCK", "cmd appops set " + pkg + " WAKE_LOCK allow"});
            coreCmds.add(new String[]{"START_FOREGROUND", "cmd appops set " + pkg + " START_FOREGROUND allow"});
            coreCmds.add(new String[]{"Standby Bucket active", "am set-standby-bucket " + pkg + " active"});
            coreCmds.add(new String[]{"NetPolicy restrict-bg", "cmd netpolicy add restrict-background-whitelist " + uid});

            List<String[]> oemCmds = new ArrayList<>();
            oemCmds.add(new String[]{"OEM AUTO_START", "cmd appops set " + pkg + " AUTO_START allow"});
            oemCmds.add(new String[]{"OEM BOOT_COMPLETED", "cmd appops set " + pkg + " BOOT_COMPLETED allow"});
            oemCmds.add(new String[]{"OEM IGNORE_BATTERY", "cmd appops set " + pkg + " REQUEST_IGNORE_BATTERY_OPTIMIZATIONS allow"});

            int okCount = 0;
            StringBuilder log = new StringBuilder();
            for (String[] pair : coreCmds) {
                ShellResult r = execShell(pair[1], 6000);
                boolean ok = (r.exitCode == 0);
                if (ok) okCount++;
                log.append(ok ? "[OK] " : "[LỖI] ").append(pair[0]);
                if (!r.output.isEmpty()) log.append(": ").append(trimLine(r.output, 110));
                log.append("\n");
            }
            int oemOk = 0;
            for (String[] pair : oemCmds) {
                ShellResult r = execShell(pair[1], 5000);
                if (r.exitCode == 0) {
                    oemOk++;
                    log.append("[OK] ").append(pair[0]).append("\n");
                } else {
                    log.append("[BỎ QUA] ").append(pair[0]).append(" (ROM không hỗ trợ)\n");
                }
            }
            boolean allGood = okCount >= 5;
            String summary = "Shizuku Whitelist: " + okCount + "/" + coreCmds.size() + " mục cốt lõi"
                + (oemOk > 0 ? (" + " + oemOk + " mục OEM") : "");
            postCallback(cb, allGood, summary, log.toString().trim());
        }, "StickS3-ShizukuApply").start();
    }

    public static void removeDeepWhitelist(Context ctx, ActionCallback cb) {
        final String pkg = ctx.getPackageName();
        final int uid = Process.myUid();
        new Thread(() -> {
            if (!isBinderAlive() || !hasPermission()) {
                postCallback(cb, false, "Shizuku chưa chạy hoặc chưa cấp quyền", "");
                return;
            }
            String[][] cmds = new String[][]{
                {"Doze Whitelist (-)", "dumpsys deviceidle whitelist -" + pkg},
                {"RUN_ANY_IN_BACKGROUND", "cmd appops set " + pkg + " RUN_ANY_IN_BACKGROUND default"},
                {"RUN_IN_BACKGROUND", "cmd appops set " + pkg + " RUN_IN_BACKGROUND default"},
                {"NetPolicy remove", "cmd netpolicy remove restrict-background-whitelist " + uid},
                {"OEM AUTO_START", "cmd appops set " + pkg + " AUTO_START default"}
            };
            int okCount = 0;
            StringBuilder log = new StringBuilder();
            for (int i = 0; i < cmds.length; i++) {
                ShellResult r = execShell(cmds[i][1], 5000);
                if (r.exitCode == 0) {
                    okCount++;
                    log.append("[OK] ").append(cmds[i][0]).append("\n");
                } else {
                    log.append(i < 4 ? "[LỖI] " : "[BỎ QUA] ").append(cmds[i][0]);
                    if (!r.output.isEmpty()) log.append(": ").append(trimLine(r.output, 100));
                    log.append("\n");
                }
            }
            postCallback(cb, okCount >= 3, "Đã gỡ Whitelist Shizuku (" + okCount + "/" + cmds.length + ")", log.toString().trim());
        }, "StickS3-ShizukuRemove").start();
    }

    public static void queryDeepWhitelistStatus(Context ctx, ActionCallback cb) {
        final String pkg = ctx.getPackageName();
        final boolean androidIgnored = BackgroundWhitelistHelper.isBatteryOptimizationIgnored(ctx);
        new Thread(() -> {
            StringBuilder log = new StringBuilder();
            log.append("Android Doze (PowerManager): ").append(androidIgnored ? "KHÔNG hạn chế" : "Đang bị tối ưu pin").append("\n");
            log.append("Thiết bị: ").append(BackgroundWhitelistHelper.getDeviceRomLabel()).append("\n");
            log.append("Shizuku: ").append(getStatusLabel(ctx)).append("\n");

            if (!isBinderAlive() || !hasPermission()) {
                postCallback(cb, androidIgnored,
                    androidIgnored ? "Android đã whitelist (chưa dùng Shizuku)" : "Chưa whitelist pin",
                    log.toString().trim());
                return;
            }

            ShellResult doze = execShell("dumpsys deviceidle whitelist", 6000);
            boolean inDoze = doze.output.contains(pkg);
            ShellResult appops = execShell("cmd appops get " + pkg + " RUN_ANY_IN_BACKGROUND", 5000);
            ShellResult bucket = execShell("am get-standby-bucket " + pkg, 5000);

            log.append("dumpsys deviceidle whitelist: ").append(inDoze ? "CÓ" : "CHƯA").append("\n");
            log.append("RUN_ANY_IN_BACKGROUND: ").append(trimLine(appops.output, 80)).append("\n");
            log.append("Standby Bucket: ").append(trimLine(bucket.output, 40));

            String summary = (inDoze ? "Đã whitelist sâu" : "Chưa whitelist sâu")
                + " • Bucket=" + trimLine(bucket.output, 16);
            postCallback(cb, inDoze || androidIgnored, summary, log.toString().trim());
        }, "StickS3-ShizukuQuery").start();
    }

    private static String trimLine(String s, int max) {
        if (s == null) return "";
        String one = s.replace('\r', ' ').replace('\n', ' ').trim();
        return one.length() > max ? one.substring(0, max) + "..." : one;
    }

    private static void postCallback(ActionCallback cb, boolean ok, String summary, String detail) {
        if (cb == null) return;
        MAIN.post(() -> cb.onDone(ok, summary, detail));
    }
}
