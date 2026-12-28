package com.sticks3.companion;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * Foreground Service (connectedDevice) that keeps BLE auto-connect, Offline STT,
 * Wiki search, and the persistent AI WebView alive with screen off / app closed.
 */
public class StickS3BackgroundService extends Service {
    public static final String CHANNEL_ID = "sticks3_bg_channel";
    public static final int NOTIF_ID = 3801;

    public static final String ACTION_START         = "com.sticks3.companion.ACTION_START_BG";
    public static final String ACTION_STOP_BG       = "com.sticks3.companion.ACTION_STOP_BG";
    public static final String ACTION_REMOTE_MIC    = "com.sticks3.companion.ACTION_REMOTE_MIC";
    public static final String ACTION_REFRESH_NOTIF = "com.sticks3.companion.ACTION_REFRESH_NOTIF";

    private boolean btReceiverRegistered = false;
    private StickS3Core core;

    private final BroadcastReceiver btStateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!BluetoothAdapter.ACTION_STATE_CHANGED.equals(intent.getAction())) return;
            int st = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR);
            if (st == BluetoothAdapter.STATE_ON) {
                StickS3Core.get(context).onBluetoothAdapterStateChanged(true);
            } else if (st == BluetoothAdapter.STATE_OFF || st == BluetoothAdapter.STATE_TURNING_OFF) {
                StickS3Core.get(context).onBluetoothAdapterStateChanged(false);
            }
        }
    };

    public static boolean hasBlePermissions(Context ctx) {
        if (Build.VERSION.SDK_INT >= 31) {
            return ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                && ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED;
        }
        return ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean startIfAllowed(Context ctx) {
        StickS3Core c = StickS3Core.get(ctx);
        if (!c.isBackgroundEnabled() || !hasBlePermissions(ctx)) return false;
        Intent i = new Intent(ctx, StickS3BackgroundService.class);
        i.setAction(ACTION_START);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void stopService(Context ctx) {
        try {
            Intent i = new Intent(ctx, StickS3BackgroundService.class);
            ctx.stopService(i);
        } catch (Throwable ignored) {}
    }

    @Override
    public void onCreate() {
        super.onCreate();
        core = StickS3Core.get(this);
        ensureChannel();
        core.setNotificationUpdater(this::postNotification);

        try {
            IntentFilter f = new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(btStateReceiver, f, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(btStateReceiver, f);
            }
            btReceiverRegistered = true;
        } catch (Throwable ignored) {}
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;

        if (ACTION_STOP_BG.equals(action)) {
            core.setBackgroundEnabled(false);
            core.notifyBgConfigChanged();
            core.getBle().setBackgroundAutoConnect(false);
            if (!core.hasAttachedUi()) {
                core.getBle().disconnect();
                core.destroyWebViewNow();
            }
            stopForegroundCompat();
            stopSelf();
            return START_NOT_STICKY;
        }

        if (ACTION_REMOTE_MIC.equals(action)) {
            if (core.getBle().isConnected()) {
                core.getBle().triggerRemoteMic();
            }
            postNotification(core.buildNotificationText(), core.getBle().isConnected());
            return START_STICKY;
        }

        if (!core.isBackgroundEnabled() || !hasBlePermissions(this)) {
            stopForegroundCompat();
            stopSelf();
            return START_NOT_STICKY;
        }

        Notification notif = buildNotification(core.buildNotificationText(), core.getBle().isConnected());
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTIF_ID, notif);
            }
        } catch (Throwable t) {
            RemoteDebugBridge.log("BG startForeground failed: " + t.getMessage());
            stopSelf();
            return START_NOT_STICKY;
        }

        if (!ACTION_REFRESH_NOTIF.equals(action)) {
            core.ensureBackgroundReady();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (btReceiverRegistered) {
            try { unregisterReceiver(btStateReceiver); } catch (Throwable ignored) {}
            btReceiverRegistered = false;
        }
        if (core != null) {
            core.setNotificationUpdater(null);
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void stopForegroundCompat() {
        try {
            if (Build.VERSION.SDK_INT >= 24) {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(true);
            }
        } catch (Throwable ignored) {}
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(
            CHANNEL_ID, "Kết nối nền StickS3", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Giữ BLE tự nối khi bật StickS3 và xử lý AI/giọng nói nền");
        ch.setShowBadge(false);
        ch.enableLights(false);
        ch.enableVibration(false);
        nm.createNotificationChannel(ch);
    }

    private void postNotification(String text, boolean connected) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        nm.notify(NOTIF_ID, buildNotification(text, connected));
    }

    private Notification buildNotification(String text, boolean connected) {
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) piFlags |= PendingIntent.FLAG_IMMUTABLE;

        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPi = PendingIntent.getActivity(this, 10, openIntent, piFlags);

        Intent stopIntent = new Intent(this, StickS3BackgroundService.class);
        stopIntent.setAction(ACTION_STOP_BG);
        PendingIntent stopPi = PendingIntent.getService(this, 11, stopIntent, piFlags);

        Notification.Builder nb = (Build.VERSION.SDK_INT >= 26)
            ? new Notification.Builder(this, CHANNEL_ID)
            : new Notification.Builder(this);

        nb.setContentTitle("StickS3 AI")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentIntent(openPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true);

        if (connected) {
            Intent micIntent = new Intent(this, StickS3BackgroundService.class);
            micIntent.setAction(ACTION_REMOTE_MIC);
            PendingIntent micPi = PendingIntent.getService(this, 12, micIntent, piFlags);
            nb.addAction(0, "Thu âm", micPi);
        }
        nb.addAction(0, "Tắt nền", stopPi);

        return nb.build();
    }
}
