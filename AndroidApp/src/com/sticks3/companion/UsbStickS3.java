package com.sticks3.companion;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

/**
 * Pure Android USB-Host OTG rescue, diagnostic, and full ESP32-S3 ROM flasher for M5Stack StickS3.
 * Works directly over a USB-C to USB-C cable from phone to StickS3 with ZERO PC required:
 *  - Soft Fix / Hard Reset / Boot log capture / Raw serial commands
 *  - Deep Flash cleanup (deletes non-sample docs)
 *  - ESP32-S3 ROM Bootloader re-enumeration-aware sync + probe
 *  - Custom region erase, full Erase Device, and full 4-partition firmware flashing
 *  - Direct USB-C document printing (DISPLAY / PUT)
 */
public class UsbStickS3 {
    public interface Callback {
        void onProgress(String msg);
        void onDone(boolean ok, String summary, String log);
    }

    private static final String ACTION_USB_PERM = "com.sticks3.companion.USB_PERM";
    private static final int ESP32S3_VID = 0x303A;
    private static final int ESP32S3_PID = 0x1001;

    private final Context ctx;
    private final UsbManager usbMgr;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Runnable pendingPermAction = null;
    private Callback pendingPermCb = null;
    private boolean receiverRegistered = false;

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!ACTION_USB_PERM.equals(intent.getAction())) return;
            boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
            RemoteDebugBridge.log("USB perm result: " + granted);
            Runnable act = pendingPermAction;
            Callback cb = pendingPermCb;
            pendingPermAction = null;
            pendingPermCb = null;
            if (granted && act != null) {
                act.run();
            } else if (cb != null) {
                postDone(cb, false, "Bạn chưa cấp quyền USB cho StickS3.", "");
            }
        }
    };

    public UsbStickS3(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.usbMgr = (UsbManager) this.ctx.getSystemService(Context.USB_SERVICE);
        try {
            IntentFilter f = new IntentFilter(ACTION_USB_PERM);
            if (Build.VERSION.SDK_INT >= 33) {
                this.ctx.registerReceiver(usbReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                this.ctx.registerReceiver(usbReceiver, f);
            }
            receiverRegistered = true;
        } catch (Exception ignored) {}
    }

    public void close() {
        if (receiverRegistered) {
            try { ctx.unregisterReceiver(usbReceiver); } catch (Exception ignored) {}
            receiverRegistered = false;
        }
    }

    public String describeUsbDevices() {
        if (usbMgr == null) return "UsbManager=null";
        HashMap<String, UsbDevice> map = usbMgr.getDeviceList();
        if (map == null || map.isEmpty()) return "none";
        StringBuilder sb = new StringBuilder();
        for (UsbDevice d : map.values()) {
            if (sb.length() > 0) sb.append(" | ");
            sb.append(String.format(Locale.ROOT, "VID=0x%04X PID=0x%04X name=%s intf=%d perm=%s",
                d.getVendorId(), d.getProductId(),
                d.getProductName() != null ? d.getProductName() : d.getDeviceName(),
                d.getInterfaceCount(),
                usbMgr.hasPermission(d)));
        }
        return sb.toString();
    }

    public UsbDevice findStickS3() {
        if (usbMgr == null) return null;
        HashMap<String, UsbDevice> map = usbMgr.getDeviceList();
        if (map == null || map.isEmpty()) return null;
        UsbDevice fallback = null;
        for (UsbDevice d : map.values()) {
            if (d.getVendorId() == ESP32S3_VID && d.getProductId() == ESP32S3_PID) {
                return d;
            }
            for (int i = 0; i < d.getInterfaceCount(); i++) {
                if (d.getInterface(i).getInterfaceClass() == UsbConstants.USB_CLASS_COMM) {
                    fallback = d;
                    break;
                }
            }
        }
        return fallback;
    }

    public boolean hasConnectedStickS3() {
        return findStickS3() != null;
    }

    public void requestUsbPermissionOnly(Callback cb) {
        withPermission(cb, (s, c) -> postDone(c, true, "Đã có quyền USB OTG cho StickS3!", describeUsbDevices()));
    }

    private void withPermission(Callback cb, DeviceTask task) {
        UsbDevice dev = findStickS3();
        if (dev == null) {
            postDone(cb, false, "Chưa thấy StickS3 qua cáp USB-C!\nHãy cắm cáp USB-C ↔ USB-C từ điện thoại sang StickS3 (bật OTG nếu máy yêu cầu).", describeUsbDevices());
            return;
        }
        if (usbMgr.hasPermission(dev)) {
            runAsync(dev, cb, task);
            return;
        }
        pendingPermCb = cb;
        pendingPermAction = () -> runAsync(dev, cb, task);
        Intent piIntent = new Intent(ACTION_USB_PERM);
        piIntent.setPackage(ctx.getPackageName());
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 31) {
            flags |= PendingIntent.FLAG_MUTABLE;
        }
        PendingIntent pi = PendingIntent.getBroadcast(ctx, 0, piIntent, flags);
        postProgress(cb, "Đang xin quyền USB OTG...");
        usbMgr.requestPermission(dev, pi);
    }

    private interface DeviceTask {
        void run(UsbSession s, Callback cb) throws Exception;
    }

    private void runAsync(UsbDevice dev, Callback cb, DeviceTask task) {
        new Thread(() -> {
            UsbSession s = null;
            try {
                s = openSession(dev);
                task.run(s, cb);
            } catch (Exception e) {
                RemoteDebugBridge.log("USB err: " + e.getMessage());
                postDone(cb, false, "Lỗi USB-C: " + e.getMessage(), describeUsbDevices());
            } finally {
                if (s != null) s.close();
            }
        }, "StickS3-USB").start();
    }

    // Re-enumeration-aware ROM sync (tries current session first so Download Mode stays untouched!)
    private UsbSession ensureRomSynced(UsbSession current, Callback cb) throws Exception {
        postProgress(cb, "Đang thử bắt tay ROM ESP32-S3...");
        drainQuietly(current, 120);
        for (int i = 0; i < 4; i++) {
            if (romSync(current)) return current;
            Thread.sleep(60);
        }

        // Not in Download Mode yet -> trigger USB-Serial/JTAG reset into Download Mode
        postProgress(cb, "Đang đưa StickS3 vào ROM Download Mode...");
        current.enterDownloadMode();
        current.close();
        Thread.sleep(500);

        UsbSession reopened = reopenAfterEnumeration(3500, cb);
        if (reopened == null) return null;

        postProgress(cb, "Đang bắt tay ROM ESP32-S3 (sau reset)...");
        drainQuietly(reopened, 120);
        for (int i = 0; i < 10; i++) {
            if (romSync(reopened)) return reopened;
            Thread.sleep(100);
        }
        reopened.close();
        return null;
    }

    private UsbSession reopenAfterEnumeration(int timeoutMs, Callback cb) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            UsbDevice dev = findStickS3();
            if (dev != null) {
                if (!usbMgr.hasPermission(dev)) {
                    postProgress(cb, "Xin cấp lại quyền USB sau reset...");
                    java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
                    final boolean[] granted = new boolean[]{false};
                    pendingPermCb = null;
                    pendingPermAction = () -> { granted[0] = true; latch.countDown(); };
                    Intent piIntent = new Intent(ACTION_USB_PERM);
                    piIntent.setPackage(ctx.getPackageName());
                    int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                    if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
                    PendingIntent pi = PendingIntent.getBroadcast(ctx, 1, piIntent, flags);
                    usbMgr.requestPermission(dev, pi);
                    latch.await(15, java.util.concurrent.TimeUnit.SECONDS);
                    pendingPermAction = null;
                    if (!usbMgr.hasPermission(dev)) {
                        throw new Exception("Thiết bị vừa reset lại và cần cấp quyền USB — hãy bấm lại nút (hoặc giữ Power S3 đến khi đèn xanh nháy rồi bấm lại).");
                    }
                }
                try {
                    return openSession(dev);
                } catch (Exception ignored) {}
            }
            Thread.sleep(180);
        }
        return null;
    }

    // =========================================================================
    // Public Diagnostics, Rescue, Erase & Full Firmware Flash
    // =========================================================================
    public void readRawLog(int durationMs, Callback cb) {
        int dur = Math.max(400, Math.min(8000, durationMs));
        withPermission(cb, (s, c) -> {
            postProgress(c, "Đang đọc log USB-C (" + dur + "ms)...");
            String txt = s.readText(dur);
            postDone(c, true, "Đã đọc " + txt.length() + " ký tự từ USB-C.", txt);
        });
    }

    public void hardResetAndReadLog(int durationMs, Callback cb) {
        int dur = Math.max(800, Math.min(8000, durationMs));
        withPermission(cb, (s, c) -> {
            postProgress(c, "Đang Reset cứng StickS3...");
            s.hardReset();
            s.close();
            Thread.sleep(350);
            UsbSession s2 = reopenAfterEnumeration(3000, c);
            if (s2 == null) {
                postDone(c, false, "Đã gửi Reset nhưng chưa thấy StickS3 kết nối lại USB.", describeUsbDevices());
                return;
            }
            try {
                postProgress(c, "Đang đọc log khởi động (" + dur + "ms)...");
                String log = s2.readText(dur);
                postDone(c, true, "Đã Reset cứng & đọc log (" + log.length() + " ký tự).", log);
            } finally {
                s2.close();
            }
        });
    }

    public void serialCommand(String cmd, int readMs, Callback cb) {
        int dur = Math.max(250, Math.min(5000, readMs));
        withPermission(cb, (s, c) -> {
            drainQuietly(s, 60);
            postProgress(c, "Đang gửi lệnh: " + cmd);
            s.writeLine(cmd);
            String reply = s.readText(dur);
            postDone(c, true, "Đã gửi lệnh `" + cmd + "` (" + reply.length() + " ký tự phản hồi).", reply);
        });
    }

    public void romProbe(Callback cb) {
        withPermission(cb, (s, c) -> {
            UsbSession rom = ensureRomSynced(s, c);
            if (rom == null) {
                postDone(c, false, "Không vào được ROM Download Mode.\nGiữ nút Power trên StickS3 đến khi đèn xanh nháy rồi bấm lại!", describeUsbDevices());
                return;
            }
            try {
                byte[] regPayload = new byte[4];
                putLE32(regPayload, 0, 0x40001000); // Chip magic register on ESP32-S3
                byte[] resp = romCommand(rom, 0x0A, regPayload, 1500);
                String magic = "unknown";
                if (resp != null && resp.length >= 8) {
                    int val = (resp[4] & 0xFF) | ((resp[5] & 0xFF) << 8)
                            | ((resp[6] & 0xFF) << 16) | ((resp[7] & 0xFF) << 24);
                    magic = String.format(Locale.ROOT, "0x%08X", val);
                }
                postDone(c, true, "ESP32-S3 ROM ONLINE! Chip magic = " + magic, "ROM SYNC OK, magic=" + magic);
            } finally {
                if (rom != s) rom.close();
            }
        });
    }

    public void romEraseCustom(int offset, int size, boolean resetAfter, Callback cb) {
        withPermission(cb, (s, c) -> {
            UsbSession rom = ensureRomSynced(s, c);
            if (rom == null) {
                postDone(c, false, "Không vào được ROM Download Mode.", describeUsbDevices());
                return;
            }
            try {
                romAttachAndSet8MB(rom);
                postProgress(c, String.format(Locale.ROOT, "Đang xoá Flash 0x%06X (%d KB)...", offset, size / 1024));
                boolean ok = romEraseRegion(rom, offset, size);
                if (ok && resetAfter) rom.hardReset();
                postDone(c, ok,
                    ok ? String.format(Locale.ROOT, "Đã xoá vùng 0x%06X (%d KB) thành công!", offset, size / 1024)
                       : String.format(Locale.ROOT, "Xoá vùng 0x%06X thất bại!", offset),
                    "");
            } finally {
                if (rom != s) rom.close();
            }
        });
    }

    public void rescueBootloopRomErase(Callback cb) {
        withPermission(cb, (s, c) -> {
            UsbSession rom = ensureRomSynced(s, c);
            if (rom == null) {
                postDone(c, false, "Không vào được ROM Download Mode.\nThử giữ nút Power trên StickS3 đến khi đèn xanh nhấp nháy rồi bấm lại!", describeUsbDevices());
                return;
            }
            try {
                postProgress(c, "Đang gắn SPI Flash 8MB...");
                romAttachAndSet8MB(rom);

                postProgress(c, "Đang xoá NVS cài đặt cũ (0x009000, 20KB)...");
                if (!romEraseRegion(rom, 0x009000, 0x5000)) {
                    postDone(c, false, "Xoá NVS thất bại. Hãy thử rút/cắm lại cáp USB-C!", "");
                    return;
                }

                postProgress(c, "Đang xoá header LittleFS chứa file lỗi (0x670000, 64KB)...");
                if (!romEraseRegion(rom, 0x670000, 0x10000)) {
                    postDone(c, false, "Xoá vùng file lỗi thất bại.", "");
                    return;
                }

                postProgress(c, "Đang khởi động lại StickS3...");
                rom.hardReset();
                postDone(c, true, "CỨU BOOTLOOP THÀNH CÔNG!\nĐã xoá NVS & file lỗi (giữ nguyên Firmware). StickS3 đang khởi động sạch về màn hình chờ!", "");
            } finally {
                if (rom != s) rom.close();
            }
        });
    }

    public void eraseDeviceFull(Callback cb) {
        withPermission(cb, (s, c) -> {
            UsbSession rom = ensureRomSynced(s, c);
            if (rom == null) {
                postDone(c, false, "Không vào được ROM Download Mode.\nGiữ nút Power trên StickS3 đến khi đèn xanh nháy rồi bấm lại!", describeUsbDevices());
                return;
            }
            try {
                postProgress(c, "Đang gắn SPI Flash 8MB...");
                romAttachAndSet8MB(rom);

                postProgress(c, "Erase 1/3: Bootloader + Partitions + NVS + OTA (0x000000, 64KB)...");
                if (!romEraseRegion(rom, 0x000000, 0x10000)) {
                    postDone(c, false, "Lỗi xoá vùng bootloader/NVS (0x000000).", "");
                    return;
                }

                postProgress(c, "Erase 2/3: App firmware (0x010000, 1920KB)...");
                if (!romEraseRegion(rom, 0x010000, 0x1E0000)) {
                    postDone(c, false, "Lỗi xoá vùng app0 (0x010000).", "");
                    return;
                }

                postProgress(c, "Erase 3/3: LittleFS tài liệu (0x670000, 256KB)...");
                if (!romEraseRegion(rom, 0x670000, 0x40000)) {
                    postDone(c, false, "Lỗi xoá vùng LittleFS (0x670000).", "");
                    return;
                }

                postDone(c, true, "Đã xoá sạch Flash (Bootloader, NVS, Firmware, LittleFS). Chọn Nạp FW để cài lại.", "");
            } finally {
                if (rom != s) rom.close();
            }
        });
    }

    public void eraseAndFlashFullFirmware(byte[] bootloader, byte[] partitions, byte[] bootApp0, byte[] appBin, Callback cb) {
        withPermission(cb, (s, c) -> {
            UsbSession rom = ensureRomSynced(s, c);
            if (rom == null) {
                postDone(c, false, "Không vào được ROM Download Mode.\nGiữ nút Power trên StickS3 đến khi đèn xanh nháy rồi bấm lại!", describeUsbDevices());
                return;
            }
            try {
                postProgress(c, "Đang gắn SPI Flash 8MB...");
                romAttachAndSet8MB(rom);

                postProgress(c, "Xoá sạch NVS (0x009000) & LittleFS cũ (0x670000)...");
                romEraseRegion(rom, 0x009000, 0x5000);
                romEraseRegion(rom, 0x670000, 0x20000);

                if (!romFlashImage(rom, "bootloader.bin", bootloader, 0x000000, c)) {
                    postDone(c, false, "Nạp bootloader.bin thất bại!", "");
                    return;
                }
                if (!romFlashImage(rom, "partitions.bin", partitions, 0x008000, c)) {
                    postDone(c, false, "Nạp partitions.bin thất bại!", "");
                    return;
                }
                if (!romFlashImage(rom, "boot_app0.bin", bootApp0, 0x00E000, c)) {
                    postDone(c, false, "Nạp boot_app0.bin thất bại!", "");
                    return;
                }
                if (!romFlashImage(rom, "firmware.bin", appBin, 0x010000, c)) {
                    postDone(c, false, "Nạp firmware.bin thất bại!", "");
                    return;
                }

                // FLASH_END (reboot flag = 1) + hard reset (ignore if ROM resets immediately)
                try {
                    byte[] endPayload = new byte[4];
                    putLE32(endPayload, 0, 1);
                    romCommand(rom, 0x04, endPayload, 1500);
                } catch (Exception ignored) {}
                postProgress(c, "Đang khởi động lại StickS3...");
                try { rom.hardReset(); } catch (Exception ignored) {}
                postDone(c, true, "Đã nạp xong Firmware. StickS3 đang khởi động lại.", "");
            } finally {
                if (rom != s) rom.close();
            }
        });
    }

    public void softFixAndReadLog(Callback cb) {
        withPermission(cb, (s, c) -> {
            postProgress(c, "Đang gửi lệnh FIX_SOFT qua cáp USB-C...");
            drainQuietly(s, 80);
            s.writeLine("FIX_SOFT");
            String r1 = s.readText(700);
            String combined = r1.trim();
            if (combined.contains("OK FIX_SOFT")) {
                postDone(c, true, "Đã sửa nhanh StickS3.", combined);
                return;
            }
            postProgress(c, "Không thấy phản hồi — đang Reset & đọc Log khởi động...");
            s.hardReset();
            s.close();
            Thread.sleep(350);
            UsbSession s2 = reopenAfterEnumeration(3000, c);
            if (s2 == null) {
                postDone(c, false, "Đã Reset nhưng chưa thấy StickS3 kết nối lại USB.", "");
                return;
            }
            try {
                String bootLog = s2.readText(2600).trim();
                if (bootLog.isEmpty()) {
                    postDone(c, false, "Đã reset nhưng chưa nhận được log. Nếu máy vẫn bật tắt liên tục, chọn Nạp FW.", "");
                } else {
                    postDone(c, true, "Đã Reset cứng StickS3 & đọc được log bên dưới.", bootLog);
                }
            } finally {
                s2.close();
            }
        });
    }

    public void deepFixOverSerial(Callback cb) {
        withPermission(cb, (s, c) -> {
            StringBuilder log = new StringBuilder();
            postProgress(c, "Đang dọn file lỗi qua cáp USB-C...");
            drainQuietly(s, 80);
            s.writeLine("FIX_DEEP");
            log.append(s.readText(800));

            s.writeLine("LIST");
            String listReply = s.readText(900);
            log.append(listReply);

            int deleted = 0;
            for (String line : listReply.split("\n")) {
                line = line.trim();
                if (line.startsWith("DOC ")) {
                    String[] parts = line.split("\\s+");
                    if (parts.length >= 2) {
                        String name = parts[1].trim();
                        s.writeLine("DEL " + name);
                        log.append(s.readText(350));
                        deleted++;
                    }
                }
            }

            String finalLog = log.toString().trim();
            boolean ok = finalLog.contains("OK FIX_DEEP") || deleted > 0;
            postDone(c, ok,
                ok ? ("Đã dọn sạch Flash (" + deleted + " tệp).")
                   : "Không nhận được phản hồi Serial. Hãy thử Nạp FW.",
                finalLog);
        });
    }

    public void listDocsOverUsb(Callback cb) {
        withPermission(cb, (s, c) -> {
            drainQuietly(s, 60);
            postProgress(c, "Đang đọc danh sách tệp USB-C...");
            sendTimeBestEffort(s);
            s.writeLine("LIST");
            String reply = s.readText(950);
            postDone(c, true, "Đã tải danh sách USB-C.", reply);
        });
    }

    public void clearUserDocsOverUsb(Callback cb) {
        withPermission(cb, (s, c) -> {
            drainQuietly(s, 60);
            postProgress(c, "Đang xoá toàn bộ tệp qua USB-C...");
            s.writeLine("CLEAR_USER");
            String resp = s.readText(900).trim();
            if (resp.contains("OK CLEAR_USER")) {
                postDone(c, true, "Đã xoá hết tệp trên StickS3.", resp);
                return;
            }
            // Fallback for older firmware without CLEAR_USER
            s.writeLine("LIST");
            String listReply = s.readText(900);
            int deleted = 0;
            for (String line : listReply.split("\n")) {
                line = line.trim();
                if (line.startsWith("DOC ")) {
                    String[] p = line.split("\\s+");
                    if (p.length >= 2) {
                        String n = p[1].trim();
                        s.writeLine("DEL " + n);
                        s.readText(300);
                        deleted++;
                    }
                }
            }
            postDone(c, true, "Đã xoá " + deleted + " tệp qua USB-C.", listReply);
        });
    }

    public void sendDocOverUsb(String title, String markdown, boolean saveToFlash, Callback cb) {
        withPermission(cb, (s, c) -> {
            String safeTitle = (title == null || title.trim().isEmpty()) ? "USB_Doc" : title.trim().replaceAll("\\s+", "_");
            safeTitle = safeTitle.replaceAll("[^a-zA-Z0-9._-]", "_");
            if (safeTitle.length() > 40) safeTitle = safeTitle.substring(0, 40);
            byte[] body = markdown.getBytes(StandardCharsets.UTF_8);
            if (body.length == 0 || body.length > 395000) {
                postDone(c, false, "Dung lượng không hợp lệ (" + body.length + " B)", "");
                return;
            }
            postProgress(c, "Đang gửi " + (body.length / 1024) + " KB qua cáp USB-C...");
            drainQuietly(s, 60);
            sendTimeBestEffort(s);
            String cmd = (saveToFlash ? "PUT " : "DISPLAY ") + safeTitle + " " + body.length;
            s.writeLine(cmd);
            String ack = s.readUntil("READY", 2000);
            if (!ack.contains("READY")) {
                postDone(c, false, "StickS3 chưa sẵn sàng nhận USB (phản hồi: " + ack.trim() + ")", ack);
                return;
            }
            int off = 0;
            while (off < body.length) {
                int n = Math.min(512, body.length - off);
                byte[] chunk = Arrays.copyOfRange(body, off, off + n);
                int written = s.conn.bulkTransfer(s.epOut, chunk, n, 2000);
                if (written <= 0) {
                    postDone(c, false, "Lỗi truyền USB tại byte " + off, "");
                    return;
                }
                off += written;
            }
            String done = s.readText(1800).trim();
            boolean ok = done.contains("OK ");
            postDone(c, ok, ok ? ("Đã gửi thẳng qua cáp USB-C: " + safeTitle) : ("Phản hồi USB: " + done), done);
        });
    }

    public void sendWallpaperOverUsb(byte[] jpegBytes, Callback cb) {
        withPermission(cb, (s, c) -> {
            if (jpegBytes == null || jpegBytes.length == 0 || jpegBytes.length > 96000) {
                postDone(c, false, "Dung lượng ảnh nền không hợp lệ", "");
                return;
            }
            postProgress(c, "Đang gửi ảnh nền (" + (jpegBytes.length / 1024) + " KB)...");
            drainQuietly(s, 60);
            s.writeLine("WALLPAPER " + jpegBytes.length);
            String ack = s.readUntil("READY", 2000);
            if (!ack.contains("READY")) {
                postDone(c, false, "StickS3 chưa sẵn sàng nhận ảnh nền: " + ack.trim(), ack);
                return;
            }
            int off = 0;
            while (off < jpegBytes.length) {
                int n = Math.min(512, jpegBytes.length - off);
                byte[] chunk = Arrays.copyOfRange(jpegBytes, off, off + n);
                int written = s.conn.bulkTransfer(s.epOut, chunk, n, 2000);
                if (written <= 0) {
                    postDone(c, false, "Lỗi truyền USB tại byte " + off, "");
                    return;
                }
                off += written;
            }
            String done = s.readText(1800).trim();
            boolean ok = done.contains("OK WALLPAPER");
            postDone(c, ok, ok ? "Đã đặt ảnh nền qua USB-C!" : ("Phản hồi USB: " + done), done);
        });
    }

    public void clearWallpaperOverUsb(Callback cb) {
        withPermission(cb, (s, c) -> {
            drainQuietly(s, 60);
            s.writeLine("CLEAR_WP");
            String done = s.readText(1000).trim();
            postDone(c, done.contains("OK CLEAR_WP"), "Đã xoá ảnh nền qua USB-C", done);
        });
    }

    /** Sync StickS3 RX8130 RTC over USB: "TIME <epochSec> <tzOffsetMin>". */
    public void syncTimeOverUsb(Callback cb) {
        withPermission(cb, (s, c) -> {
            drainQuietly(s, 60);
            s.writeLine(buildTimeCommand());
            String done = s.readText(600).trim();
            boolean ok = done.contains("OK TIME");
            postDone(c, ok, ok ? "Đã đồng bộ giờ StickS3 qua USB-C" : ("Phản hồi USB: " + done), done);
        });
    }

    private static String buildTimeCommand() {
        long nowMs = System.currentTimeMillis();
        int tzOffsetMin = java.util.TimeZone.getDefault().getOffset(nowMs) / 60000;
        return "TIME " + (nowMs / 1000L) + " " + tzOffsetMin;
    }

    /** Best-effort RTC sync piggybacked on routine USB commands; never fails the caller. */
    private void sendTimeBestEffort(UsbSession s) {
        try {
            s.writeLine(buildTimeCommand());
            drainQuietly(s, 120);
        } catch (Exception ignored) {}
    }

    // =========================================================================
    // ESP32-S3 ROM Bootloader SLIP Protocol
    // =========================================================================
    private void romAttachAndSet8MB(UsbSession s) throws Exception {
        byte[] attachPayload = new byte[8];
        romCommand(s, 0x0D, attachPayload, 2000); // SPI_ATTACH

        byte[] params = new byte[24];
        putLE32(params, 0, 0);        // id
        putLE32(params, 4, 8388608);  // 8MB
        putLE32(params, 8, 65536);    // block 64KB
        putLE32(params, 12, 4096);    // sector 4KB
        putLE32(params, 16, 256);     // page 256B
        putLE32(params, 20, 0xFFFF);  // statusMask
        romCommand(s, 0x0B, params, 2000); // SPI_SET_PARAMS
    }

    private boolean romSync(UsbSession s) throws Exception {
        byte[] payload = new byte[36];
        payload[0] = 0x07; payload[1] = 0x07; payload[2] = 0x12; payload[3] = 0x20;
        for (int i = 4; i < 36; i++) payload[i] = 0x55;
        byte[] pkt = buildSlipCommand(0x08, payload, 0);
        s.writeRaw(pkt);
        return readSlipPacket(s, 0x08, 300) != null;
    }

    private boolean romEraseRegion(UsbSession s, int offset, int size) throws Exception {
        int alignedSize = ((size + 4095) / 4096) * 4096;
        int curOff = offset;
        int rem = alignedSize;
        while (rem > 0) {
            int chunk = Math.min(rem, 256 * 1024);
            if (!romEraseChunk(s, curOff, chunk)) return false;
            curOff += chunk;
            rem -= chunk;
        }
        return true;
    }

    private boolean romEraseChunk(UsbSession s, int offset, int size) throws Exception {
        // Attempt 1: 20-byte FLASH_BEGIN (numPackets=0 erase-only)
        byte[] p20 = new byte[20];
        putLE32(p20, 0, size);
        putLE32(p20, 4, 0);
        putLE32(p20, 8, 0x4000);
        putLE32(p20, 12, offset);
        putLE32(p20, 16, 0);
        if (romCommand(s, 0x02, p20, 12000) != null) return true;

        // Attempt 2: 16-byte FLASH_BEGIN
        byte[] p16 = Arrays.copyOf(p20, 16);
        if (romCommand(s, 0x02, p16, 12000) != null) return true;

        // Attempt 3: Write 1 block of 1024 bytes of 0xFF (forces full sector erase on ESP32-S3 ROM)
        byte[] ffBegin = new byte[20];
        putLE32(ffBegin, 0, size);
        putLE32(ffBegin, 4, 1);
        putLE32(ffBegin, 8, 1024);
        putLE32(ffBegin, 12, offset);
        putLE32(ffBegin, 16, 0);
        if (romCommand(s, 0x02, ffBegin, 12000) == null) {
            if (romCommand(s, 0x02, Arrays.copyOf(ffBegin, 16), 12000) == null) return false;
        }
        byte[] ffBlock = new byte[1024];
        Arrays.fill(ffBlock, (byte) 0xFF);
        byte[] dataPkt = new byte[16 + 1024];
        putLE32(dataPkt, 0, 1024);
        putLE32(dataPkt, 4, 0);
        System.arraycopy(ffBlock, 0, dataPkt, 16, 1024);
        return romCommandWithChecksum(s, 0x03, dataPkt, espChecksum(ffBlock, 0, 1024), 4000) != null;
    }

    private boolean romFlashImage(UsbSession s, String label, byte[] bin, int offset, Callback cb) throws Exception {
        final int blockSize = 1024; // Official ESP32-S3 raw ROM write block size (prevents overflow)
        int numBlocks = (bin.length + blockSize - 1) / blockSize;
        int eraseSize = numBlocks * blockSize;

        postProgress(cb, "Chuẩn bị nạp " + label + " (" + numBlocks + " block)...");
        byte[] p20 = new byte[20];
        putLE32(p20, 0, eraseSize);
        putLE32(p20, 4, numBlocks);
        putLE32(p20, 8, blockSize);
        putLE32(p20, 12, offset);
        putLE32(p20, 16, 0);
        if (romCommand(s, 0x02, p20, 45000) == null) {
            if (romCommand(s, 0x02, Arrays.copyOf(p20, 16), 45000) == null) return false;
        }

        byte[] block = new byte[blockSize];
        byte[] dataPkt = new byte[16 + blockSize];
        int lastPct = -1;
        for (int seq = 0; seq < numBlocks; seq++) {
            Arrays.fill(block, (byte) 0xFF);
            int srcOff = seq * blockSize;
            int copyLen = Math.min(blockSize, bin.length - srcOff);
            System.arraycopy(bin, srcOff, block, 0, copyLen);

            putLE32(dataPkt, 0, blockSize);
            putLE32(dataPkt, 4, seq);
            putLE32(dataPkt, 8, 0);
            putLE32(dataPkt, 12, 0);
            System.arraycopy(block, 0, dataPkt, 16, blockSize);
            int csum = espChecksum(block, 0, blockSize);

            boolean ok = false;
            for (int r = 0; r < 4; r++) {
                if (romCommandWithChecksum(s, 0x03, dataPkt, csum, 5000) != null) {
                    ok = true;
                    break;
                }
                Thread.sleep(60);
            }
            if (!ok) return false;

            int pct = ((seq + 1) * 100) / numBlocks;
            if (pct >= lastPct + 5 || seq == numBlocks - 1) {
                lastPct = pct;
                postProgress(cb, "Đang nạp " + label + "... " + pct + "%");
            }
        }
        return true;
    }

    private static int espChecksum(byte[] data, int off, int len) {
        int acc = 0xEF;
        for (int i = 0; i < len; i++) {
            acc ^= (data[off + i] & 0xFF);
        }
        return acc & 0xFF;
    }

    private byte[] romCommand(UsbSession s, int op, byte[] payload, int timeoutMs) throws Exception {
        return romCommandWithChecksum(s, op, payload, 0, timeoutMs);
    }

    private byte[] romCommandWithChecksum(UsbSession s, int op, byte[] payload, int checksum, int timeoutMs) throws Exception {
        drainQuietly(s, 15);
        byte[] pkt = buildSlipCommand(op, payload, checksum);
        s.writeRaw(pkt);
        return readSlipPacket(s, op, timeoutMs);
    }

    private static byte[] buildSlipCommand(int op, byte[] data, int checksum) {
        byte[] hdr = new byte[8 + data.length];
        hdr[0] = 0x00; // request
        hdr[1] = (byte) op;
        putLE16(hdr, 2, data.length);
        putLE32(hdr, 4, checksum);
        System.arraycopy(data, 0, hdr, 8, data.length);

        ByteArrayOutputStream out = new ByteArrayOutputStream(hdr.length + 32);
        out.write(0xC0);
        for (byte b : hdr) {
            int v = b & 0xFF;
            if (v == 0xC0) { out.write(0xDB); out.write(0xDC); }
            else if (v == 0xDB) { out.write(0xDB); out.write(0xDD); }
            else out.write(v);
        }
        out.write(0xC0);
        return out.toByteArray();
    }

    private byte[] readSlipPacket(UsbSession s, int expectedOp, int timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        boolean inFrame = false;
        boolean esc = false;
        byte[] buf = new byte[256];

        while (System.currentTimeMillis() < deadline) {
            int n = s.conn.bulkTransfer(s.epIn, buf, buf.length, 100);
            if (n <= 0) continue;
            for (int i = 0; i < n; i++) {
                int v = buf[i] & 0xFF;
                if (v == 0xC0) {
                    if (inFrame && raw.size() >= 8) {
                        byte[] pkt = raw.toByteArray();
                        if ((pkt[0] & 0xFF) == 0x01 && (pkt[1] & 0xFF) == expectedOp) {
                            int valLen = (pkt[2] & 0xFF) | ((pkt[3] & 0xFF) << 8);
                            int statusOff = 8 + Math.max(0, valLen - 4);
                            if (pkt.length >= 10 && statusOff < pkt.length) {
                                if ((pkt[statusOff] & 0xFF) == 0) return pkt;
                            } else {
                                return pkt;
                            }
                        }
                    }
                    raw.reset();
                    inFrame = true;
                    esc = false;
                } else if (inFrame) {
                    if (esc) {
                        esc = false;
                        if (v == 0xDC) raw.write(0xC0);
                        else if (v == 0xDD) raw.write(0xDB);
                        else raw.write(v);
                    } else if (v == 0xDB) {
                        esc = true;
                    } else {
                        raw.write(v);
                    }
                }
            }
        }
        return null;
    }

    private void drainQuietly(UsbSession s, int ms) {
        long end = System.currentTimeMillis() + ms;
        byte[] tmp = new byte[256];
        while (System.currentTimeMillis() < end) {
            int n = s.conn.bulkTransfer(s.epIn, tmp, tmp.length, 20);
            if (n <= 0) break;
        }
    }

    // =========================================================================
    // USB CDC-ACM Session
    // =========================================================================
    private UsbSession openSession(UsbDevice dev) throws Exception {
        UsbDeviceConnection conn = usbMgr.openDevice(dev);
        if (conn == null) throw new Exception("Không mở được cổng USB-C.");

        UsbInterface ctrlIntf = null;
        UsbInterface dataIntf = null;
        UsbEndpoint epIn = null;
        UsbEndpoint epOut = null;

        for (int i = 0; i < dev.getInterfaceCount(); i++) {
            UsbInterface intf = dev.getInterface(i);
            if (intf.getInterfaceClass() == UsbConstants.USB_CLASS_COMM && ctrlIntf == null) {
                ctrlIntf = intf;
            } else if (intf.getInterfaceClass() == UsbConstants.USB_CLASS_CDC_DATA) {
                UsbEndpoint in = null, out = null;
                for (int e = 0; e < intf.getEndpointCount(); e++) {
                    UsbEndpoint ep = intf.getEndpoint(e);
                    if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                        if (ep.getDirection() == UsbConstants.USB_DIR_IN) in = ep;
                        else out = ep;
                    }
                }
                if (in != null && out != null) {
                    dataIntf = intf;
                    epIn = in;
                    epOut = out;
                }
            }
        }

        if (dataIntf == null || epIn == null || epOut == null) {
            conn.close();
            throw new Exception("Không tìm thấy endpoint dữ liệu CDC trên thiết bị USB.");
        }

        List<UsbInterface> claimed = new ArrayList<>();
        if (ctrlIntf != null && conn.claimInterface(ctrlIntf, true)) claimed.add(ctrlIntf);
        if (!conn.claimInterface(dataIntf, true)) {
            for (UsbInterface ci : claimed) conn.releaseInterface(ci);
            conn.close();
            throw new Exception("Không chiếm được giao diện dữ liệu USB-C.");
        }
        claimed.add(dataIntf);

        int ctrlIdx = (ctrlIntf != null) ? ctrlIntf.getId() : 0;
        byte[] lc = new byte[7];
        putLE32(lc, 0, 115200);
        lc[4] = 0; lc[5] = 0; lc[6] = 8;
        conn.controlTransfer(0x21, 0x20, 0, ctrlIdx, lc, lc.length, 500);

        return new UsbSession(conn, claimed, ctrlIdx, epIn, epOut);
    }

    private static class UsbSession {
        final UsbDeviceConnection conn;
        final List<UsbInterface> claimed;
        final int ctrlIdx;
        final UsbEndpoint epIn;
        final UsbEndpoint epOut;

        UsbSession(UsbDeviceConnection conn, List<UsbInterface> claimed, int ctrlIdx,
                   UsbEndpoint epIn, UsbEndpoint epOut) {
            this.conn = conn;
            this.claimed = claimed;
            this.ctrlIdx = ctrlIdx;
            this.epIn = epIn;
            this.epOut = epOut;
        }

        void setControlLines(boolean dtr, boolean rts) {
            int val = (dtr ? 1 : 0) | (rts ? 2 : 0);
            conn.controlTransfer(0x21, 0x22, val, ctrlIdx, null, 0, 500);
        }

        void hardReset() throws Exception {
            setControlLines(false, true);
            Thread.sleep(120);
            setControlLines(false, false);
            Thread.sleep(120);
        }

        void enterDownloadMode() throws Exception {
            setControlLines(false, false);
            Thread.sleep(80);
            setControlLines(true, false);
            Thread.sleep(80);
            setControlLines(true, true);
            Thread.sleep(100);
            setControlLines(true, false);
            Thread.sleep(100);
            setControlLines(false, false);
            Thread.sleep(80);
        }

        void writeLine(String line) {
            writeRaw((line + "\n").getBytes(StandardCharsets.UTF_8));
        }

        void writeRaw(byte[] data) {
            int off = 0;
            while (off < data.length) {
                int n = Math.min(512, data.length - off);
                byte[] chunk = (off == 0 && n == data.length) ? data : Arrays.copyOfRange(data, off, off + n);
                int w = conn.bulkTransfer(epOut, chunk, chunk.length, 1500);
                if (w <= 0) break;
                off += w;
            }
        }

        String readText(int timeoutMs) {
            long end = System.currentTimeMillis() + timeoutMs;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[256];
            while (System.currentTimeMillis() < end) {
                int n = conn.bulkTransfer(epIn, buf, buf.length, 100);
                if (n > 0) out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }

        String readUntil(String marker, int timeoutMs) {
            long end = System.currentTimeMillis() + timeoutMs;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[256];
            while (System.currentTimeMillis() < end) {
                int n = conn.bulkTransfer(epIn, buf, buf.length, 100);
                if (n > 0) {
                    out.write(buf, 0, n);
                    String s = new String(out.toByteArray(), StandardCharsets.UTF_8);
                    if (s.contains(marker)) return s;
                }
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }

        void close() {
            for (UsbInterface ci : claimed) {
                try { conn.releaseInterface(ci); } catch (Exception ignored) {}
            }
            try { conn.close(); } catch (Exception ignored) {}
        }
    }

    private void postProgress(Callback cb, String msg) {
        RemoteDebugBridge.log(msg);
        if (cb != null) main.post(() -> cb.onProgress(msg));
    }

    private void postDone(Callback cb, boolean ok, String summary, String log) {
        RemoteDebugBridge.log((ok ? "OK: " : "FAIL: ") + summary.replace('\n', ' '));
        if (cb != null) main.post(() -> cb.onDone(ok, summary, log));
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
