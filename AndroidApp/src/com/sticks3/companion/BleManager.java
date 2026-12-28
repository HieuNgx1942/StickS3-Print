package com.sticks3.companion;

import android.Manifest;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

public class BleManager {
    public static final String TARGET_NAME = "M5StickS3-Reader";
    public static final UUID SVC_UUID  = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e");
    public static final UUID RX_UUID   = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e");
    public static final UUID TX_UUID   = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e");
    public static final UUID CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    public interface Listener {
        void onState(String msg, boolean connected);
        void onBattery(int pct, boolean charging);
        void onVoiceProgress(int pct);
        void onVoiceStreaming(int bytesReceived, int elapsedMs);
        void onVoicePartial(byte[] adpcmSnapshot, int sampleRate, int elapsedMs);
        void onVoiceCancelled();
        void onVoiceReceived(short[] pcm, byte[] wavBytes, int sampleRate, int durationMs);
        void onTextProgress(int sentBytes, int totalBytes, int pct);
        void onTextSent(boolean ok, String info);
        void onDocListReceived(long usedBytes, long totalBytes, List<String[]> docs);
    }

    private static final String PREFS = "sticks3_prefs";
    private static final String KEY_LAST_S3_MAC = "last_s3_mac";

    private final Context ctx;
    private final Listener listener;
    private final SharedPreferences prefs;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic rxChar;
    private volatile boolean connected = false;
    private volatile boolean scanning = false;
    private volatile boolean manualDisconnect = false;
    private volatile boolean backgroundAutoConnect = false;
    private volatile boolean passiveConnecting = false;
    private Runnable scanTimeoutTask = null;
    private static final int MAX_AUDIO_ADPCM_BYTES = 4 * 1024 * 1024;
    private String lastDeviceMac = "";
    private int reconnectAttempts = 0;
    private static final int MAX_RECONNECT_ATTEMPTS = 5;
    private int mtuPayload = 20; // safe default until MTU callback succeeds

    private final Runnable reconnectTask = () -> {
        if (!manualDisconnect && !connected && !scanning) {
            if (backgroundAutoConnect) {
                startBackgroundStandby();
            } else {
                scanAndConnectInternal(true);
            }
        }
    };

    // TX queue (strictly serialized with retry + watchdog so txBusy can never deadlock)
    private static final int MAX_TX_RETRIES = 8;
    private static final long TX_WATCHDOG_MS = 2500L;
    private final Deque<byte[]> txQueue = new ArrayDeque<>();
    private boolean txBusy = false;
    private boolean sendingText = false;
    private byte[] inFlightPacket = null;
    private int inFlightRetries = 0;
    private boolean statusRequestedOnConnect = false;
    private int pendingFixMode = -1;
    private int txTextTotalBytes = 0;
    private int txTextSentBytes = 0;
    private int txLastPct = -1;
    private boolean txIsMultiChunk = false;

    private final Runnable txWatchdog = this::onTxWatchdog;

    private void onTxWatchdog() {
        byte[] timedOut = null;
        boolean abortText = false;
        boolean retryNext = false;
        synchronized (txQueue) {
            if (!txBusy) return;
            timedOut = inFlightPacket;
            txBusy = false;
            inFlightPacket = null;
            boolean isDataChunk = timedOut != null && timedOut.length > 0 && (timedOut[0] == 0x01 || timedOut[0] == 0x02);
            if (isDataChunk) {
                // Do not duplicate 0x02 chunks on timeout; abort cleanly so user gets a clear error
                txQueue.clear();
                sendingText = false;
                inFlightRetries = 0;
                abortText = true;
            } else if (timedOut != null && inFlightRetries < MAX_TX_RETRIES && isConnected()) {
                inFlightRetries++;
                txQueue.addFirst(timedOut);
                retryNext = true;
            } else {
                inFlightRetries = 0;
                if (!txQueue.isEmpty()) retryNext = true;
            }
            if (retryNext && isConnected()) flushNextLocked();
        }
        if (abortText) {
            mainHandler.post(() -> listener.onTextSent(false, "Mất đồng bộ BLE khi gửi (timeout), hãy gửi lại!"));
        }
    }

    // Incoming voice ADPCM reassembly
    private ByteArrayOutputStream audioStream = null;
    private int audioExpected = 0;
    private int audioSampleRate = 16000;
    private int audioDurMs = 0;
    private long streamStartMs = 0;
    private long lastPartialMs = 0;

    // Incoming Flash doc list reassembly (TX 0x15 / 0x16)
    private ByteArrayOutputStream docListBuf = null;

    public BleManager(Context ctx, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.listener = listener;
        this.prefs = this.ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.lastDeviceMac = this.prefs.getString(KEY_LAST_S3_MAC, "");
        BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        if (bm != null) adapter = bm.getAdapter();
    }

    public String getLastDeviceMac() {
        return lastDeviceMac != null ? lastDeviceMac : "";
    }

    public boolean isBackgroundAutoConnect() {
        return backgroundAutoConnect;
    }

    public void setBackgroundAutoConnect(boolean enabled) {
        backgroundAutoConnect = enabled;
        if (enabled) {
            manualDisconnect = false;
            if (!connected && !scanning && !passiveConnecting) {
                startBackgroundStandby();
            }
        } else {
            mainHandler.removeCallbacks(reconnectTask);
            if (passiveConnecting && !connected) {
                closePassiveGatt();
            }
        }
    }

    private boolean hasConnectPermission() {
        if (Build.VERSION.SDK_INT >= 31) {
            return ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private boolean hasScanPermission() {
        if (Build.VERSION.SDK_INT >= 31) {
            return ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED;
        }
        return ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void closePassiveGatt() {
        passiveConnecting = false;
        BluetoothGatt g = gatt;
        if (g != null && !connected) {
            gatt = null;
            try { g.disconnect(); g.close(); } catch (Throwable ignored) {}
        }
    }

    public void onBluetoothStateChanged(boolean on) {
        if (!on) {
            connected = false;
            passiveConnecting = false;
            rxChar = null;
            stopScan();
            resetTxStateLocked(true);
            BluetoothGatt g = gatt;
            gatt = null;
            if (g != null) {
                try { g.close(); } catch (Throwable ignored) {}
            }
            postState("Bluetooth đang tắt", false);
        } else if (backgroundAutoConnect && !manualDisconnect && !connected) {
            mainHandler.removeCallbacks(reconnectTask);
            mainHandler.postDelayed(reconnectTask, 600L);
        }
    }

    public void startBackgroundStandby() {
        if (connected) return;
        if (adapter == null) {
            postState("Thiết bị không hỗ trợ BLE", false);
            return;
        }
        if (!adapter.isEnabled()) {
            postState("Bật Bluetooth để tự nối", false);
            return;
        }
        if (!hasConnectPermission()) {
            postState("Thiếu quyền Bluetooth", false);
            return;
        }
        stopScan();
        if (lastDeviceMac != null && !lastDeviceMac.isEmpty() && BluetoothAdapter.checkBluetoothAddress(lastDeviceMac)) {
            if (passiveConnecting && gatt != null) {
                return;
            }
            closePassiveGatt();
            try {
                BluetoothDevice dev = adapter.getRemoteDevice(lastDeviceMac);
                passiveConnecting = true;
                gatt = dev.connectGatt(ctx, true, gattCb, BluetoothDevice.TRANSPORT_LE);
                postState("Chờ bật S3 (tự nối nền)", false);
                return;
            } catch (Throwable ignored) {
                passiveConnecting = false;
            }
        }
        if (!hasScanPermission()) {
            postState("Thiếu quyền quét BLE", false);
            return;
        }
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) return;
        try {
            List<ScanFilter> filters = Collections.singletonList(
                new ScanFilter.Builder().setServiceUuid(new ParcelUuid(SVC_UUID)).build()
            );
            ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
                .build();
            scanning = true;
            scanner.startScan(filters, settings, scanCb);
            postState("Đang chờ S3 lần đầu (nền)", false);
        } catch (Throwable t) {
            scanning = false;
            postState("Lỗi quét BLE nền", false);
        }
    }

    public boolean isConnected() {
        return connected && gatt != null && rxChar != null;
    }

    public void scanAndConnect() {
        manualDisconnect = false;
        reconnectAttempts = 0;
        mainHandler.removeCallbacks(reconnectTask);
        closePassiveGatt();
        scanAndConnectInternal(false);
    }

    private void scanAndConnectInternal(boolean isAutoRetry) {
        if (adapter == null || !adapter.isEnabled()) {
            postState("Bật Bluetooth để kết nối", false);
            return;
        }
        if (!hasScanPermission() || !hasConnectPermission()) {
            postState("Thiếu quyền Bluetooth", false);
            return;
        }
        if (connected) {
            postState("Đã kết nối StickS3", true);
            return;
        }
        stopScan();
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) {
            postState("Thiết bị không hỗ trợ BLE", false);
            return;
        }
        postState(isAutoRetry ? "Đang nối lại S3..." : "Đang tìm StickS3...", false);
        scanning = true;
        try {
            List<ScanFilter> filters = Collections.singletonList(
                new ScanFilter.Builder().setServiceUuid(new ParcelUuid(SVC_UUID)).build()
            );
            ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build();
            scanner.startScan(filters, settings, scanCb);
        } catch (Throwable t) {
            scanning = false;
            postState("Lỗi quét BLE", false);
            return;
        }
        if (scanTimeoutTask != null) {
            mainHandler.removeCallbacks(scanTimeoutTask);
            scanTimeoutTask = null;
        }
        final Runnable timeout = () -> {
            if (scanning && !connected) {
                stopScan();
                if (!manualDisconnect && backgroundAutoConnect) {
                    startBackgroundStandby();
                } else if (!manualDisconnect && reconnectAttempts < MAX_RECONNECT_ATTEMPTS && isAutoRetry) {
                    scheduleAutoReconnect();
                } else {
                    postState("Không thấy StickS3", false);
                }
            }
        };
        scanTimeoutTask = timeout;
        mainHandler.postDelayed(timeout, 12000);
    }

    private void scheduleAutoReconnect() {
        if (manualDisconnect || reconnectAttempts >= MAX_RECONNECT_ATTEMPTS) return;
        reconnectAttempts++;
        long delayMs = reconnectAttempts * 2000L;
        mainHandler.removeCallbacks(reconnectTask);
        mainHandler.postDelayed(reconnectTask, delayMs);
    }

    public void disconnect() {
        manualDisconnect = true;
        reconnectAttempts = 0;
        passiveConnecting = false;
        mainHandler.removeCallbacks(reconnectTask);
        stopScan();
        resetTxStateLocked(false);
        if (gatt != null) {
            try { gatt.disconnect(); gatt.close(); } catch (Exception ignored) {}
            gatt = null;
        }
        rxChar = null;
        connected = false;
        postState("Chưa kết nối", false);
    }

    private void resetTxStateLocked(boolean notifyAbort) {
        boolean wasSendingText;
        mainHandler.removeCallbacks(txWatchdog);
        synchronized (txQueue) {
            wasSendingText = sendingText;
            txQueue.clear();
            txBusy = false;
            sendingText = false;
            inFlightPacket = null;
            inFlightRetries = 0;
        }
        docListBuf = null;
        audioStream = null;
        if (notifyAbort && wasSendingText) {
            mainHandler.post(() -> listener.onTextSent(false, "Mất kết nối BLE khi đang gửi"));
        }
    }

    private void stopScan() {
        if (scanTimeoutTask != null) {
            mainHandler.removeCallbacks(scanTimeoutTask);
            scanTimeoutTask = null;
        }
        if (scanning && scanner != null) {
            try { scanner.stopScan(scanCb); } catch (Exception ignored) {}
        }
        scanning = false;
    }

    private final ScanCallback scanCb = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, ScanResult result) {
            if (!hasConnectPermission()) return;
            BluetoothDevice dev = result.getDevice();
            if (dev == null) return;
            String name = null;
            try { name = dev.getName(); } catch (Throwable ignored) {}
            boolean matchUuid = false;
            if (result.getScanRecord() != null && result.getScanRecord().getServiceUuids() != null) {
                for (ParcelUuid pu : result.getScanRecord().getServiceUuids()) {
                    if (SVC_UUID.equals(pu.getUuid())) { matchUuid = true; break; }
                }
            }
            if (matchUuid || TARGET_NAME.equals(name)) {
                stopScan();
                postState("Đang kết nối StickS3...", false);
                try {
                    String addr = dev.getAddress();
                    if (addr != null && BluetoothAdapter.checkBluetoothAddress(addr)) {
                        lastDeviceMac = addr;
                        prefs.edit().putString(KEY_LAST_S3_MAC, addr).apply();
                    }
                } catch (Throwable ignored) {}
                closePassiveGatt();
                if (gatt != null) {
                    try { gatt.close(); } catch (Throwable ignored) {}
                    gatt = null;
                }
                passiveConnecting = false;
                try {
                    gatt = dev.connectGatt(ctx, false, gattCb, BluetoothDevice.TRANSPORT_LE);
                } catch (Throwable t) {
                    postState("Lỗi kết nối BLE", false);
                }
            }
        }
    };

    private final BluetoothGattCallback gattCb = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                if (gatt != null && gatt != g) {
                    try { gatt.close(); } catch (Throwable ignored) {}
                }
                gatt = g;
                connected = true;
                passiveConnecting = false;
                reconnectAttempts = 0;
                mainHandler.removeCallbacks(reconnectTask);
                try {
                    String addr = g.getDevice() != null ? g.getDevice().getAddress() : null;
                    if (addr != null && BluetoothAdapter.checkBluetoothAddress(addr)) {
                        lastDeviceMac = addr;
                        prefs.edit().putString(KEY_LAST_S3_MAC, addr).apply();
                    }
                } catch (Throwable ignored) {}
                postState("Đang cấu hình BLE...", true);
                try {
                    if (!g.requestMtu(517)) {
                        g.discoverServices();
                    }
                } catch (Throwable t) {
                    try { g.discoverServices(); } catch (Throwable ignored) {}
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                if (gatt != null && gatt != g) {
                    try { g.close(); } catch (Throwable ignored) {}
                    return;
                }
                connected = false;
                passiveConnecting = false;
                rxChar = null;
                statusRequestedOnConnect = false;
                if (gatt == g) gatt = null;
                try { g.close(); } catch (Exception ignored) {}
                resetTxStateLocked(true);
                if (!manualDisconnect) {
                    if (backgroundAutoConnect) {
                        postState("Mất kết nối — chờ bật S3", false);
                        mainHandler.removeCallbacks(reconnectTask);
                        mainHandler.postDelayed(reconnectTask, 1500L);
                    } else {
                        postState("Mất kết nối — đang nối lại...", false);
                        scheduleAutoReconnect();
                    }
                } else {
                    postState("Đã ngắt kết nối", false);
                }
            }
        }

        @Override
        public void onMtuChanged(BluetoothGatt g, int mtu, int status) {
            if (mtu > 23) {
                mtuPayload = Math.max(20, Math.min(480, mtu - 4));
            }
            try { g.discoverServices(); } catch (Throwable ignored) {}
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            BluetoothGattService svc = g.getService(SVC_UUID);
            if (svc == null) {
                postState("Sai firmware trên StickS3", false);
                return;
            }
            rxChar = svc.getCharacteristic(RX_UUID);
            BluetoothGattCharacteristic txChar = svc.getCharacteristic(TX_UUID);
            if (rxChar == null || txChar == null) {
                postState("Thiếu đặc tính BLE", false);
                return;
            }
            statusRequestedOnConnect = false;
            g.setCharacteristicNotification(txChar, true);
            BluetoothGattDescriptor cccd = txChar.getDescriptor(CCCD_UUID);
            if (cccd != null) {
                if (Build.VERSION.SDK_INT >= 33) {
                    g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                } else {
                    cccd.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                    g.writeDescriptor(cccd);
                }
                // Safety fallback if OEM drops onDescriptorWrite
                mainHandler.postDelayed(() -> {
                    if (!statusRequestedOnConnect && isConnected()) {
                        statusRequestedOnConnect = true;
                        if (pendingFixMode >= 0) {
                            int m = pendingFixMode;
                            pendingFixMode = -1;
                            sendFix(m);
                        } else {
                            requestStatus();
                        }
                    }
                }, 600);
            } else {
                statusRequestedOnConnect = true;
                mainHandler.postDelayed(() -> {
                    if (!isConnected()) return;
                    if (pendingFixMode >= 0) {
                        int m = pendingFixMode;
                        pendingFixMode = -1;
                        sendFix(m);
                    } else {
                        runStatusSafe();
                    }
                }, 200);
            }
            postState("Đã kết nối StickS3", true);
        }

        private void runStatusSafe() {
            if (isConnected()) {
                requestStatus();
            }
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            if (!statusRequestedOnConnect && isConnected()) {
                statusRequestedOnConnect = true;
                mainHandler.postDelayed(() -> {
                    if (!isConnected()) return;
                    if (pendingFixMode >= 0) {
                        int m = pendingFixMode;
                        pendingFixMode = -1;
                        sendFix(m);
                    } else {
                        requestStatus();
                    }
                }, 120);
            }
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            boolean doneSending = false;
            boolean failedAbort = false;
            boolean emitProgress = false;
            int progSent = 0, progTotal = 0, progPct = 0;
            mainHandler.removeCallbacks(txWatchdog);
            synchronized (txQueue) {
                byte[] donePkt = inFlightPacket;
                txBusy = false;
                inFlightPacket = null;

                if (status != BluetoothGatt.GATT_SUCCESS) {
                    if (donePkt != null && inFlightRetries < MAX_TX_RETRIES && isConnected()) {
                        inFlightRetries++;
                        txQueue.addFirst(donePkt);
                        mainHandler.postDelayed(() -> {
                            synchronized (txQueue) {
                                if (!txBusy && isConnected()) flushNextLocked();
                            }
                        }, 60);
                        return;
                    }
                    inFlightRetries = 0;
                    txQueue.clear();
                    if (sendingText) {
                        sendingText = false;
                        failedAbort = true;
                    }
                } else {
                    inFlightRetries = 0;
                    if (donePkt != null && donePkt.length > 1 && donePkt[0] == 0x02 && sendingText) {
                        txTextSentBytes = Math.min(txTextTotalBytes, txTextSentBytes + (donePkt.length - 1));
                        if (txTextTotalBytes > 0) {
                            int pct = (int) ((txTextSentBytes * 100L) / txTextTotalBytes);
                            if (pct >= txLastPct + 5 || txTextSentBytes >= txTextTotalBytes) {
                                txLastPct = pct;
                                emitProgress = true;
                                progSent = txTextSentBytes;
                                progTotal = txTextTotalBytes;
                                progPct = pct;
                            }
                        }
                    }
                    if (!txQueue.isEmpty()) {
                        long paceMs = txIsMultiChunk ? 3L : 0L;
                        if (paceMs > 0) {
                            mainHandler.postDelayed(() -> {
                                synchronized (txQueue) {
                                    if (!txBusy && isConnected()) flushNextLocked();
                                }
                            }, paceMs);
                        } else {
                            flushNextLocked();
                        }
                    } else if (sendingText) {
                        sendingText = false;
                        doneSending = true;
                    }
                }
            }
            if (emitProgress) {
                final int s = progSent, t = progTotal, p = progPct;
                mainHandler.post(() -> listener.onTextProgress(s, t, p));
            }
            if (failedAbort) {
                mainHandler.post(() -> listener.onTextSent(false,
                    "Lỗi gửi BLE (mã " + status + "), hãy bấm gửi lại!"));
            } else if (doneSending) {
                mainHandler.post(() -> listener.onTextSent(true, "Đã in sắc nét lên StickS3!"));
            }
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            handleNotify(c.getValue());
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
            handleNotify(value);
        }
    };

    private void handleNotify(byte[] data) {
        if (data == null || data.length == 0) return;
        int cmd = data[0] & 0xFF;
        if (cmd == 0x10 && data.length >= 11) {
            audioExpected = readLE32(data, 1);
            audioSampleRate = readLE32(data, 5);
            audioDurMs = readLE16(data, 9);
            streamStartMs = System.currentTimeMillis();
            lastPartialMs = 0;
            audioStream = new ByteArrayOutputStream(Math.max(4096, audioExpected));
            if (audioExpected > 0) {
                mainHandler.post(() -> listener.onVoiceProgress(0));
            } else {
                mainHandler.post(() -> listener.onVoiceStreaming(0, 0));
            }
        } else if (cmd == 0x11 && audioStream != null && data.length > 1) {
            if (audioStream.size() + (data.length - 1) <= MAX_AUDIO_ADPCM_BYTES) {
                audioStream.write(data, 1, data.length - 1);
            }
            if (audioExpected > 0) {
                int pct = Math.min(100, audioStream.size() * 100 / audioExpected);
                mainHandler.post(() -> listener.onVoiceProgress(pct));
            } else {
                int bytes = audioStream.size();
                int estMs = (int) (bytes * 2000L / Math.max(1, audioSampleRate));
                mainHandler.post(() -> listener.onVoiceStreaming(bytes, estMs));
                long nowMs = System.currentTimeMillis();
                if (bytes >= 4000 && (nowMs - lastPartialMs) >= 900L) {
                    lastPartialMs = nowMs;
                    byte[] snap = audioStream.toByteArray();
                    int sr = audioSampleRate > 0 ? audioSampleRate : 16000;
                    mainHandler.post(() -> listener.onVoicePartial(snap, sr, estMs));
                }
            }
        } else if (cmd == 0x12 && audioStream != null) {
            lastPartialMs = 0;
            byte[] adpcm = audioStream.toByteArray();
            int sr = audioSampleRate > 0 ? audioSampleRate : 16000;
            int dur = (data.length >= 9)
                ? readLE32(data, 5)
                : (audioDurMs > 0 ? audioDurMs : (int) (adpcm.length * 2000L / sr));
            audioStream = null;
            ImaAdpcm.DecodedAudio dec = ImaAdpcm.decodeToPcmAndWav(adpcm, sr);
            mainHandler.post(() -> listener.onVoiceReceived(dec.pcm, dec.wav, sr, dur));
        } else if (cmd == 0x14) {
            lastPartialMs = 0;
            audioStream = null;
            mainHandler.post(listener::onVoiceCancelled);
        } else if (cmd == 0x13 && data.length >= 3) {
            int bat = data[1] & 0xFF;
            boolean chg = data[2] != 0;
            mainHandler.post(() -> listener.onBattery(bat, chg));
        } else if (cmd == 0x15 && data.length > 1) {
            if (docListBuf == null) docListBuf = new ByteArrayOutputStream(512);
            docListBuf.write(data, 1, data.length - 1);
        } else if (cmd == 0x16) {
            String raw = (docListBuf != null)
                ? new String(docListBuf.toByteArray(), StandardCharsets.UTF_8)
                : "";
            docListBuf = null;
            long used = 0;
            long total = 0;
            List<String[]> docs = new ArrayList<>();
            for (String line : raw.split("\n")) {
                line = line.trim();
                if (line.isEmpty()) continue;
                if (line.startsWith("USED ")) {
                    String[] p = line.split("\\s+");
                    if (p.length >= 3) {
                        try { used = Long.parseLong(p[1]); } catch (Exception ignored) {}
                        try { total = Long.parseLong(p[2]); } catch (Exception ignored) {}
                    }
                } else {
                    int tab = line.indexOf('\t');
                    if (tab > 0) {
                        String name = line.substring(0, tab).trim();
                        String size = line.substring(tab + 1).trim();
                        docs.add(new String[]{name, size});
                    }
                }
            }
            final long fUsed = used, fTotal = total;
            mainHandler.post(() -> listener.onDocListReceived(fUsed, fTotal, docs));
        }
    }

    public void requestDocList() {
        if (!isConnected()) return;
        docListBuf = new ByteArrayOutputStream(512);
        enqueuePacket(new byte[]{0x07}, false);
    }

    public void openDocOnS3(String name) {
        if (!isConnected() || name == null || name.trim().isEmpty()) return;
        byte[] nb = trimUtf8Bytes(name.trim(), Math.min(64, Math.max(8, mtuPayload - 1)));
        byte[] pkt = new byte[1 + nb.length];
        pkt[0] = 0x08;
        System.arraycopy(nb, 0, pkt, 1, nb.length);
        enqueuePacket(pkt, false);
    }

    public void deleteDocOnS3(String name) {
        if (!isConnected() || name == null || name.trim().isEmpty()) return;
        byte[] nb = trimUtf8Bytes(name.trim(), Math.min(64, Math.max(8, mtuPayload - 1)));
        byte[] pkt = new byte[1 + nb.length];
        pkt[0] = 0x09;
        System.arraycopy(nb, 0, pkt, 1, nb.length);
        enqueuePacket(pkt, false);
    }

    public void clearUserDocsOnS3() {
        if (!isConnected()) return;
        enqueuePacket(new byte[]{0x0A}, false);
    }

    public void clearWallpaperOnS3() {
        if (!isConnected()) return;
        enqueuePacket(new byte[]{0x0B}, false);
    }

    public void sendWallpaper(byte[] jpegBytes) {
        if (!isConnected()) {
            listener.onTextSent(false, "Chưa kết nối StickS3!");
            return;
        }
        if (jpegBytes == null || jpegBytes.length == 0 || jpegBytes.length > 96 * 1024) {
            listener.onTextSent(false, "Kích thước ảnh nền không hợp lệ!");
            return;
        }

        // [0x01, flags=0x02(wallpaper), totalLen(u32 LE), titleLen=0(u16 LE)]
        byte[] hdr = new byte[8];
        hdr[0] = 0x01;
        hdr[1] = 0x02;
        putLE32(hdr, 2, jpegBytes.length);
        putLE16(hdr, 6, 0);

        int maxChunk = Math.max(19, mtuPayload - 1);
        mainHandler.removeCallbacks(txWatchdog);
        synchronized (txQueue) {
            txQueue.clear();
            txBusy = false;
            inFlightPacket = null;
            inFlightRetries = 0;

            sendingText = true;
            txTextTotalBytes = jpegBytes.length;
            txTextSentBytes = 0;
            txLastPct = -1;
            txIsMultiChunk = (jpegBytes.length > maxChunk);

            txQueue.add(hdr);
            int off = 0;
            while (off < jpegBytes.length) {
                int n = Math.min(maxChunk, jpegBytes.length - off);
                byte[] chunk = new byte[1 + n];
                chunk[0] = 0x02;
                System.arraycopy(jpegBytes, off, chunk, 1, n);
                txQueue.add(chunk);
                off += n;
            }
            mainHandler.post(() -> listener.onTextProgress(0, jpegBytes.length, 0));
            flushNextLocked();
        }
    }

    public void requestStatus() {
        enqueuePacket(new byte[]{0x04}, false);
    }

    public void sendStatus(String status) {
        if (!isConnected() || status == null || status.isEmpty()) return;
        byte[] sBytes = trimUtf8Bytes(status, 140);
        byte[] pkt = new byte[1 + sBytes.length];
        pkt[0] = 0x05;
        System.arraycopy(sBytes, 0, pkt, 1, sBytes.length);
        enqueuePacket(pkt, false);
    }

    public void sendLiveCaption(String caption) {
        if (!isConnected() || caption == null || caption.trim().isEmpty()) return;
        byte[] sBytes = trimUtf8Bytes(caption.trim(), 136);
        byte[] pkt = new byte[1 + sBytes.length];
        pkt[0] = 0x05;
        System.arraycopy(sBytes, 0, pkt, 1, sBytes.length);
        synchronized (txQueue) {
            // Drop stale queued 0x05 captions so live display always shows the latest words
            Iterator<byte[]> it = txQueue.iterator();
            while (it.hasNext()) {
                byte[] q = it.next();
                if (q != null && q.length > 0 && q[0] == 0x05) it.remove();
            }
            txQueue.add(pkt);
            if (!txBusy) flushNextLocked();
        }
    }

    public void triggerRemoteMic() {
        if (!isConnected()) {
            listener.onTextSent(false, "Chưa kết nối StickS3!");
            return;
        }
        enqueuePacket(new byte[]{0x03}, false);
    }

    public void sendFix(int mode) {
        byte[] pkt = new byte[]{0x06, (byte) mode};
        if (!isConnected()) {
            pendingFixMode = mode;
            postState("Đang chờ S3 kết nối để tự Fix...", false);
            scanAndConnect();
            return;
        }
        pendingFixMode = -1;
        mainHandler.removeCallbacks(txWatchdog);
        synchronized (txQueue) {
            txQueue.clear();
            txBusy = false;
            sendingText = false;
            inFlightPacket = null;
            inFlightRetries = 0;
            txQueue.add(pkt);
            flushNextLocked();
        }
        mainHandler.post(() -> listener.onTextSent(true,
            mode == 1 ? "Đã gửi lệnh Khôi phục sạch lên StickS3!" : "Đã gửi lệnh Fix nhanh lên StickS3!"));
    }

    static byte[] trimUtf8Bytes(String s, int maxBytes) {
        if (s == null || s.isEmpty() || maxBytes <= 0) return new byte[0];
        byte[] all = s.getBytes(StandardCharsets.UTF_8);
        if (all.length <= maxBytes) return all;
        int end = maxBytes;
        // Walk back so we never slice in the middle of a multi-byte UTF-8 sequence
        while (end > 0 && (all[end] & 0xC0) == 0x80) end--;
        return Arrays.copyOf(all, end);
    }

    public boolean isSending() {
        synchronized (txQueue) {
            return sendingText || txBusy;
        }
    }

    private String lastTextSig = "";
    private long lastTextSentAt = 0L;

    public void sendText(String title, String markdown, boolean saveToFlash) {
        if (!isConnected()) {
            listener.onTextSent(false, "Chưa kết nối StickS3!");
            return;
        }
        String cleanBody = (markdown == null) ? "" : markdown.replaceAll("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]", "");
        if (cleanBody.trim().isEmpty()) {
            listener.onTextSent(false, "Nội dung rỗng!");
            return;
        }
        String sig = (saveToFlash ? "1:" : "0:") + cleanBody.hashCode() + ":" + cleanBody.length();
        long nowMs = System.currentTimeMillis();
        synchronized (txQueue) {
            if (sendingText && sig.equals(lastTextSig) && (nowMs - lastTextSentAt) < 2500L) {
                return;
            }
            lastTextSig = sig;
            lastTextSentAt = nowMs;
        }

        // Keep header packet (8 + titleLen) strictly <= mtuPayload!
        String safeTitle = (title == null || title.trim().isEmpty()) ? "App_Push" : title.trim();
        safeTitle = safeTitle.replaceAll("[\\u0000-\\u001F]", "");
        int maxTitleBytes = Math.min(48, Math.max(8, mtuPayload - 8));
        byte[] tBytes = trimUtf8Bytes(safeTitle, maxTitleBytes);
        byte[] body = trimUtf8Bytes(cleanBody, 395000);

        byte[] hdr = new byte[8 + tBytes.length];
        hdr[0] = 0x01;
        hdr[1] = (byte) (saveToFlash ? 1 : 0);
        putLE32(hdr, 2, body.length);
        putLE16(hdr, 6, tBytes.length);
        System.arraycopy(tBytes, 0, hdr, 8, tBytes.length);

        int maxChunk = Math.max(19, mtuPayload - 1);
        mainHandler.removeCallbacks(txWatchdog);
        synchronized (txQueue) {
            txQueue.clear();
            txBusy = false;
            inFlightPacket = null;
            inFlightRetries = 0;

            sendingText = true;
            txTextTotalBytes = body.length;
            txTextSentBytes = 0;
            txLastPct = -1;
            txIsMultiChunk = (body.length > maxChunk);

            txQueue.add(hdr);
            int off = 0;
            while (off < body.length) {
                int n = Math.min(maxChunk, body.length - off);
                byte[] chunk = new byte[1 + n];
                chunk[0] = 0x02;
                System.arraycopy(body, off, chunk, 1, n);
                txQueue.add(chunk);
                off += n;
            }
            mainHandler.post(() -> listener.onTextProgress(0, body.length, 0));
            flushNextLocked();
        }
    }

    private void enqueuePacket(byte[] pkt, boolean markText) {
        synchronized (txQueue) {
            if (markText) sendingText = true;
            txQueue.add(pkt);
            if (!txBusy) flushNextLocked();
        }
    }

    private void flushNextLocked() {
        if (gatt == null || rxChar == null || txQueue.isEmpty()) {
            txBusy = false;
            inFlightPacket = null;
            inFlightRetries = 0;
            mainHandler.removeCallbacks(txWatchdog);
            return;
        }
        byte[] next = txQueue.pollFirst();
        if (next == null) {
            txBusy = false;
            return;
        }
        txBusy = true;
        inFlightPacket = next;
        boolean started;
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                int res = gatt.writeCharacteristic(rxChar, next, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
                started = (res == BluetoothStatusCodes.SUCCESS);
            } else {
                rxChar.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
                rxChar.setValue(next);
                started = gatt.writeCharacteristic(rxChar);
            }
        } catch (Exception e) {
            started = false;
        }

        if (started) {
            mainHandler.removeCallbacks(txWatchdog);
            mainHandler.postDelayed(txWatchdog, TX_WATCHDOG_MS);
        } else {
            txBusy = false;
            if (inFlightRetries < MAX_TX_RETRIES && isConnected()) {
                inFlightRetries++;
                txQueue.addFirst(next);
                inFlightPacket = null;
                mainHandler.postDelayed(() -> {
                    synchronized (txQueue) {
                        if (!txBusy && isConnected()) flushNextLocked();
                    }
                }, 50);
            } else {
                boolean wasText = sendingText;
                inFlightPacket = null;
                inFlightRetries = 0;
                txQueue.clear();
                sendingText = false;
                if (wasText) {
                    mainHandler.post(() -> listener.onTextSent(false, "Lỗi gửi BLE (busy/timeout)"));
                }
            }
        }
    }

    private void postState(String msg, boolean conn) {
        mainHandler.post(() -> listener.onState(msg, conn));
    }

    private static int readLE16(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8);
    }
    private static int readLE32(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8)
             | ((b[o + 2] & 0xFF) << 16) | ((b[o + 3] & 0xFF) << 24);
    }
    private static void putLE16(byte[] b, int o, int v) {
        b[o] = (byte) (v & 0xFF);
        b[o + 1] = (byte) ((v >> 8) & 0xFF);
    }
    private static void putLE32(byte[] b, int o, int v) {
        b[o] = (byte) (v & 0xFF);
        b[o + 1] = (byte) ((v >> 8) & 0xFF);
        b[o + 2] = (byte) ((v >> 16) & 0xFF);
        b[o + 3] = (byte) ((v >> 24) & 0xFF);
    }
}
