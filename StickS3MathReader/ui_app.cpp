#include "ui_app.h"
#include "types.h"
#include "font_manager.h"
#include "doc_layout.h"
#include "storage.h"
#include "web_server.h"
#include "serial_proto.h"
#include "voice_recorder.h"
#include "ble_link.h"
#include <M5Unified.h>
#include <esp_system.h>
#include <algorithm>

namespace UIApp {

RTC_NOINIT_ATTR static uint32_t g_rtcMagic;
RTC_NOINIT_ATTR static uint8_t  g_rtcBootFails;
static constexpr uint32_t RTC_MAGIC_VAL = 0x5333BEEF;
static uint32_t g_bootMs = 0;
static bool g_bootStable = false;

enum AppScreen : uint8_t {
  SCR_READER = 0,
  SCR_MENU,
  SCR_DOCS,
  SCR_LINK_INFO,
};

static AppSettings g_cfg;
static PhoneLinkConfig g_phoneCfg;
static bool g_isTempView = false; // True when showing phone-pushed content in RAM (zero Flash wear!)
static volatile bool g_remoteRecPending = false;

static M5Canvas g_canvas(&M5.Display);
static DocumentLayout g_doc;
static String g_currentRaw;
static std::vector<DocInfo> g_docList;

static AppScreen g_screen = SCR_READER;
static int g_menuIdx = 0;
static int g_docIdx = 0;

static int32_t g_scrollY = 0;
static int32_t g_targetScrollY = 0;
static int32_t g_scrollX = 0;
static bool g_panMode = false;
static bool g_dirty = true;
static bool g_pendingSavePos = false;
static uint32_t g_lastScrollChangeMs = 0;

static String g_toast;
static uint32_t g_toastUntilMs = 0;

static int g_batPct = 100;
static bool g_charging = false;
static uint32_t g_lastBatMs = 0;

// Button state machine (ONLY BtnA GPIO 11 and BtnB GPIO 12 — NEVER BtnPWR!)
static bool g_aWaitDouble = false;
static uint32_t g_aLastClickMs = 0;
static bool g_bWaitDouble = false;
static uint32_t g_bLastClickMs = 0;
static uint32_t g_aHoldRepeatMs = 0;
static uint32_t g_bHoldRepeatMs = 0;
static bool g_comboConsumed = false;
static uint32_t g_lastFrameMs = 0;

// Power / auto-dim / auto-sleep state
static uint32_t g_lastInputMs = 0;
static bool g_dimmed = false;
static bool g_sleeping = false;

static constexpr uint32_t DOUBLE_CLICK_MS   = 250;
static constexpr uint32_t HOLD_DELAY_MS     = 320;
static constexpr uint32_t REPEAT_STEP_MS    = 35;
static constexpr uint32_t AUTO_DIM_MS       = 45000;  // 45s idle -> dim backlight
static constexpr uint32_t AUTO_SLEEP_MS     = 180000; // 3min idle (Wi-Fi OFF) -> sleep LCD
static constexpr uint32_t WIFI_IDLE_OFF_MS  = 600000; // 10min Wi-Fi idle -> auto stop Wi-Fi
static constexpr uint32_t BLE_IDLE_OFF_MS   = 900000; // 15min BLE disconnected -> auto stop BLE
static constexpr uint32_t SCROLL_SAVE_MS    = 15000;  // 15s debounce for NVS wear protection
static constexpr int32_t  SCROLL_SAVE_DELTA = 40;

static void wakeScreen() {
  g_lastInputMs = millis();
  if (g_sleeping) {
    M5.Display.wakeup();
    g_sleeping = false;
    g_dirty = true;
  }
  if (g_dimmed || M5.Display.getBrightness() != getBrightnessValue(g_cfg.brightnessIdx)) {
    M5.Display.setBrightness(getBrightnessValue(g_cfg.brightnessIdx));
    g_dimmed = false;
  }
}

static void showToast(const String& msg, uint32_t durMs = 1500) {
  g_toast = msg;
  g_toastUntilMs = millis() + durMs;
  g_dirty = true;
}

static void recreateCanvas() {
  M5.Display.setRotation(g_cfg.rotation);
  int w = M5.Display.width();
  int h = M5.Display.height();
  g_canvas.deleteSprite();
  g_canvas.setColorDepth(16);
  g_canvas.setPsram(false);
  if (!g_canvas.createSprite(w, h)) {
    g_canvas.setPsram(true);
    g_canvas.createSprite(w, h);
  }
}

static void relayoutCurrentDoc(bool keepProgress) {
  float frac = 0.0f;
  int32_t oldMax = DocLayout::maxScrollY(g_doc);
  if (keepProgress && oldMax > 0) {
    frac = (float)g_scrollY / (float)oldMax;
  }
  FontMgr::setPreset((FontSizePreset)g_cfg.fontPreset);
  DocLayout::build(g_cfg.lastDoc, g_currentRaw,
                   M5.Display.width(), M5.Display.height(),
                   g_cfg.showStatusBar, g_doc);
  int32_t newMax = DocLayout::maxScrollY(g_doc);
  if (keepProgress) {
    g_scrollY = g_targetScrollY = std::clamp<int32_t>((int32_t)(frac * newMax), 0, newMax);
  } else {
    g_scrollY = g_targetScrollY = std::clamp<int32_t>(g_scrollY, 0, newMax);
  }
  g_scrollX = std::clamp<int32_t>(g_scrollX, 0, DocLayout::maxScrollX(g_doc));
  if (!g_doc.hasWideMath) {
    g_panMode = false;
    g_scrollX = 0;
  }
  g_dirty = true;
}

static void showTempContent(const String& title, const String& markdown, bool saveToFlash) {
  wakeScreen();
  if (saveToFlash) {
    String fname = Storage::sanitizeName(title);
    if (Storage::writeDoc(fname, markdown)) {
      g_cfg.lastDoc = fname;
      g_isTempView = false;
      g_currentRaw = markdown;
      g_scrollY = g_targetScrollY = 0;
      g_scrollX = 0;
      g_panMode = false;
      relayoutCurrentDoc(false);
      g_cfg.lastScrollY = 0;
      Storage::saveSettings(g_cfg);
      g_screen = SCR_READER;
      showToast("Đã lưu: " + fname);
      return;
    }
  }
  g_cfg.lastDoc = title;
  g_isTempView = true;
  g_currentRaw = markdown;
  g_scrollY = g_targetScrollY = 0;
  g_scrollX = 0;
  g_panMode = false;
  relayoutCurrentDoc(false);
  g_screen = SCR_READER;
  showToast("Đã nhận từ ĐT!");
}

static void openDocument(const String& name, int32_t initialScrollY = 0) {
  String content;
  if (!Storage::readDoc(name, content)) {
    showToast("Không mở được file!");
    return;
  }
  g_cfg.lastDoc = name;
  g_isTempView = false;
  g_currentRaw = std::move(content);
  g_scrollY = g_targetScrollY = initialScrollY;
  g_scrollX = 0;
  g_panMode = false;
  relayoutCurrentDoc(false);
  g_cfg.lastScrollY = g_scrollY;
  Storage::saveSettings(g_cfg);
  g_screen = SCR_READER;
  g_dirty = true;
}

static void updateBattery() {
  uint32_t now = millis();
  if (now - g_lastBatMs < 30000 && g_lastBatMs != 0) return;
  g_lastBatMs = now;
  int lvl = M5.Power.getBatteryLevel();
  bool chg = (M5.Power.isCharging() == m5::Power_Class::is_charging);
  bool changed = false;
  if (lvl >= 0 && lvl <= 100 && lvl != g_batPct) { g_batPct = lvl; changed = true; }
  if (chg != g_charging) { g_charging = chg; changed = true; }
  if (changed && !g_sleeping) g_dirty = true;
}

// =========================================================================
// Voice Record -> Phone App (BLE IMA-ADPCM or fallback Wi-Fi)
// =========================================================================
static void startRecordToPhone(bool fromRemote = false) {
  bool useBle = BleLink::isConnected();
  if (!fromRemote && !useBle && !WebPortal::isRunning()) {
    if (!BleLink::isEnabled()) {
      WebPortal::stop();
      BleLink::start();
    }
    showToast("Chưa kết nối App BLE!", 1800);
    g_screen = SCR_READER;
    g_dirty = true;
    return;
  }

  if (WebPortal::isRunning()) WebPortal::touchActivity();

  if (useBle) {
    bool sent = VoiceRec::recordAndStreamBle(g_canvas, getThemeColors((ThemeId)g_cfg.theme));
    g_lastInputMs = millis();
    g_screen = SCR_READER;
    g_dirty = true;
    if (sent) {
      showToast("Đang chờ ĐT hỏi AI...", 15000);
    }
    return;
  }

  bool ok = VoiceRec::recordClip(g_canvas, getThemeColors((ThemeId)g_cfg.theme));
  g_lastInputMs = millis();
  g_screen = SCR_READER;
  g_dirty = true;
  if (!ok) return;

  if (WebPortal::isRunning()) {
    WebPortal::touchActivity();
    showToast("Đã gửi ĐT (Wi-Fi)!", 2000);
  } else {
    showToast("Mất kết nối App!", 1800);
  }
}

// =========================================================================
// Menu definitions
// =========================================================================
static constexpr int MENU_ITEM_COUNT = 12;

static String getMenuLabel(int idx) {
  LinkMode lm = WebPortal::getMode();
  switch (idx) {
    case 0: return "Hỏi AI giọng nói (2×A)";
    case 1:
      if (!BleLink::isEnabled()) return "Bluetooth App: TẮT";
      return BleLink::isConnected() ? "Bluetooth App: ĐÃ NỐI" : "Bluetooth App: ĐANG CHỜ";
    case 2: return g_isTempView ? "Lưu trang hiện tại" : "Lưu trang (đã lưu)";
    case 3: return "Chọn tài liệu";
    case 4: return String("Wi-Fi AP dự phòng: ") + (lm == LINK_AP ? "BẬT" : "TẮT");
    case 5: return String("Cỡ chữ: ") + FontMgr::getPresetLabel((FontSizePreset)g_cfg.fontPreset);
    case 6: {
      const char* rotStr = (g_cfg.rotation == 0) ? "Dọc" : (g_cfg.rotation == 3 ? "Ngang 180" : "Ngang");
      return String("Xoay màn hình: ") + rotStr;
    }
    case 7: return String("Giao diện: ") + getThemeColors((ThemeId)g_cfg.theme).name;
    case 8: {
      static const char* briLabels[4] = { "20%", "45%", "70%", "90%" };
      return String("Độ sáng: ") + briLabels[g_cfg.brightnessIdx % 4];
    }
    case 9:  return String("Thanh trạng thái: ") + (g_cfg.showStatusBar ? "BẬT" : "TẮT");
    case 10: return String("Cuộn ngang CT: ") + (g_panMode ? "BẬT" : (g_doc.hasWideMath ? "TẮT" : "(vừa khít)"));
    case 11: return "Đóng Menu";
    default: return "";
  }
}

static void activateMenuItem(int idx) {
  switch (idx) {
    case 0: // Thu âm gửi App (BLE)
      startRecordToPhone(false);
      return;

    case 1: // Toggle Bluetooth BLE App link
      if (BleLink::isEnabled()) {
        BleLink::stop();
        showToast("Đã tắt Bluetooth App");
      } else {
        if (WebPortal::isRunning()) WebPortal::stop();
        BleLink::start();
        showToast("BLE bật: M5StickS3-Reader");
      }
      g_screen = SCR_READER;
      break;

    case 2: // Lưu nội dung tạm từ ĐT vào Flash
      if (g_isTempView && g_currentRaw.length() > 0) {
        String fname = Storage::nextSavedDocName();
        if (Storage::writeDoc(fname, g_currentRaw)) {
          g_cfg.lastDoc = fname;
          g_doc.docName = fname;
          g_isTempView = false;
          Storage::saveSettings(g_cfg);
          g_screen = SCR_READER;
          showToast("Đã lưu " + fname);
        } else {
          showToast("Lỗi lưu Flash/pin yếu!");
        }
      } else {
        showToast("Trang hiện tại đã lưu rồi");
      }
      break;

    case 3: // Chọn tài liệu
      g_docList = Storage::listDocs();
      g_docIdx = 0;
      for (size_t i = 0; i < g_docList.size(); i++) {
        if (g_docList[i].name == g_cfg.lastDoc) { g_docIdx = (int)i; break; }
      }
      g_screen = SCR_DOCS;
      break;

    case 4: // Wi-Fi AP dự phòng (192.168.4.1)
      if (WebPortal::getMode() == LINK_AP) {
        WebPortal::stop();
        showToast("Đã tắt Wi-Fi AP");
      } else {
        BleLink::stop();
        if (WebPortal::startApSetup()) {
          g_screen = SCR_LINK_INFO;
        } else {
          showToast("Lỗi bật Wi-Fi AP!");
        }
      }
      break;

    case 5: // Cycle Font Size
      g_cfg.fontPreset = (g_cfg.fontPreset + 1) % 3;
      relayoutCurrentDoc(true);
      Storage::saveSettings(g_cfg);
      break;

    case 6: // Cycle Rotation: 1 -> 0 -> 3 -> 1
      if (g_cfg.rotation == 1) g_cfg.rotation = 0;
      else if (g_cfg.rotation == 0) g_cfg.rotation = 3;
      else g_cfg.rotation = 1;
      recreateCanvas();
      relayoutCurrentDoc(true);
      Storage::saveSettings(g_cfg);
      break;

    case 7: // Cycle Theme
      g_cfg.theme = (g_cfg.theme + 1) % 4;
      Storage::saveSettings(g_cfg);
      break;

    case 8: // Cycle Brightness
      g_cfg.brightnessIdx = (g_cfg.brightnessIdx + 1) % 4;
      M5.Display.setBrightness(getBrightnessValue(g_cfg.brightnessIdx));
      Storage::saveSettings(g_cfg);
      break;

    case 9: // Toggle Status Bar
      g_cfg.showStatusBar = !g_cfg.showStatusBar;
      relayoutCurrentDoc(true);
      Storage::saveSettings(g_cfg);
      break;

    case 10: // Toggle horizontal pan mode for wide math
      if (g_doc.hasWideMath) {
        g_panMode = !g_panMode;
        if (!g_panMode) g_scrollX = 0;
        g_screen = SCR_READER;
        showToast(g_panMode ? "Cuộn ngang: A=→ B=←" : "Cuộn dọc bình thường");
      } else {
        showToast("Tài liệu vừa khít màn hình");
      }
      break;

    case 11: // Close Menu
      g_screen = SCR_READER;
      break;
  }
  g_dirty = true;
}

// =========================================================================
// Rendering Overlays
// =========================================================================
static void renderMenu() {
  const auto& th = getThemeColors((ThemeId)g_cfg.theme);
  int w = M5.Display.width();
  int h = M5.Display.height();

  g_canvas.fillSprite(th.menuBg);
  g_canvas.fillRect(0, 0, w, 18, th.statusBg);
  g_canvas.drawFastHLine(0, 17, w, th.accent);
  FontMgr::drawUtf8Px(g_canvas, "MENU  (B:↓  A:Chọn  Giữ B:Thoát)", 6, 13, th.accent, 10);

  int rowH = 18;
  int topY = 20;
  int visRows = std::max(1, (h - topY - 2) / rowH);
  int startIdx = 0;
  if (g_menuIdx >= visRows) startIdx = g_menuIdx - visRows + 1;

  for (int i = 0; i < visRows && (startIdx + i) < MENU_ITEM_COUNT; i++) {
    int item = startIdx + i;
    int y = topY + i * rowH;
    bool sel = (item == g_menuIdx);
    if (sel) {
      g_canvas.fillRoundRect(4, y, w - 8, rowH - 2, 3, th.menuSelBg);
    }
    String lbl = getMenuLabel(item);
    FontMgr::drawUtf8Px(g_canvas, lbl.c_str(), 10, y + 12, sel ? th.menuSelFg : th.fg, 13);
  }
}

static void renderDocList() {
  const auto& th = getThemeColors((ThemeId)g_cfg.theme);
  int w = M5.Display.width();
  int h = M5.Display.height();

  g_canvas.fillSprite(th.menuBg);
  g_canvas.fillRect(0, 0, w, 18, th.statusBg);
  g_canvas.drawFastHLine(0, 17, w, th.accent);
  char hdr[48];
  snprintf(hdr, sizeof(hdr), "TÀI LIỆU (%d)  A:Mở B:↓ Giữ B:←", (int)g_docList.size());
  FontMgr::drawUtf8Px(g_canvas, hdr, 6, 13, th.accent, 10);

  if (g_docList.empty()) {
    FontMgr::drawUtf8Px(g_canvas, "Chưa có tài liệu nào.", 10, 46, th.fg, 13);
    return;
  }

  int rowH = 20;
  int topY = 21;
  int visRows = std::max(1, (h - topY - 2) / rowH);
  int startIdx = 0;
  if (g_docIdx >= visRows) startIdx = g_docIdx - visRows + 1;

  for (int i = 0; i < visRows && (startIdx + i) < (int)g_docList.size(); i++) {
    int idx = startIdx + i;
    int y = topY + i * rowH;
    bool sel = (idx == g_docIdx);
    if (sel) {
      g_canvas.fillRoundRect(4, y, w - 8, rowH - 2, 3, th.menuSelBg);
    }
    String name = g_docList[idx].name;
    if (name.endsWith(".md") || name.endsWith(".txt")) {
      name = name.substring(0, name.lastIndexOf('.'));
    }
    char szBuf[16];
    snprintf(szBuf, sizeof(szBuf), "%.1fK", g_docList[idx].sizeBytes / 1024.0f);
    int szW = FontMgr::measureUtf8Px(szBuf, 10);
    int maxNameW = w - szW - 22;
    while (name.length() > 3 && FontMgr::measureUtf8Px(name.c_str(), 13) > maxNameW) {
      name = name.substring(0, name.length() - 1);
    }
    FontMgr::drawUtf8Px(g_canvas, name.c_str(), 9, y + 13, sel ? th.menuSelFg : th.fg, 13);
    FontMgr::drawUtf8Px(g_canvas, szBuf, w - szW - 9, y + 13, sel ? th.menuSelFg : th.statusFg, 10);
  }
}

static void renderLinkInfo() {
  const auto& th = getThemeColors((ThemeId)g_cfg.theme);
  int w = M5.Display.width();

  g_canvas.fillSprite(th.menuBg);
  g_canvas.fillRect(0, 0, w, 18, th.statusBg);
  g_canvas.drawFastHLine(0, 17, w, th.accent);

  int y = 35;
  if (WebPortal::getMode() == LINK_HOTSPOT) {
    FontMgr::drawUtf8Px(g_canvas, "ĐÃ KẾT NỐI ĐIỆN THOẠI", 6, 13, th.accent, 10);
    FontMgr::drawUtf8Px(g_canvas, "Mở trình duyệt ĐT vào:", 8, y, th.statusFg, 11); y += 18;
    FontMgr::drawUtf8Px(g_canvas, WebPortal::mdnsUrl().c_str(), 10, y, th.bold, 13); y += 19;
    FontMgr::drawUtf8Px(g_canvas, String("hoặc http://" + WebPortal::currentIP()).c_str(), 10, y, th.math, 13); y += 22;
    FontMgr::drawUtf8Px(g_canvas, "Nhấn A/B để đọc • Giữ B thu âm", 8, y, th.statusFg, 10);
  } else {
    FontMgr::drawUtf8Px(g_canvas, "WI-FI AP CÀI ĐẶT ĐANG BẬT", 6, 13, th.accent, 10);
    FontMgr::drawUtf8Px(g_canvas, "1. Kết nối Wi-Fi:", 8, y, th.statusFg, 11); y += 16;
    FontMgr::drawUtf8Px(g_canvas, WebPortal::apSSID(), 12, y, th.bold, 13); y += 18;
    FontMgr::drawUtf8Px(g_canvas, String("Mật khẩu: " + String(WebPortal::apPass())).c_str(), 12, y, th.math, 13); y += 19;
    FontMgr::drawUtf8Px(g_canvas, "2. Mở trình duyệt vào:", 8, y, th.statusFg, 11); y += 16;
    FontMgr::drawUtf8Px(g_canvas, "http://192.168.4.1", 12, y, th.accent, 13); y += 18;
    FontMgr::drawUtf8Px(g_canvas, "Nhấn A hoặc B để quay lại đọc", 8, y, th.statusFg, 10);
  }
}

// =========================================================================
// Input Handling (ONLY BtnA & BtnB!)
// =========================================================================
static void handleReaderButtons(uint32_t now) {
  if (M5.BtnA.isPressed() && M5.BtnB.isPressed()) {
    if (!g_comboConsumed) {
      g_comboConsumed = true;
      g_aWaitDouble = false;
      g_bWaitDouble = false;
      g_menuIdx = 0;
      g_screen = SCR_MENU;
      g_dirty = true;
    }
    return;
  }
  if (!M5.BtnA.isPressed() && !M5.BtnB.isPressed()) {
    g_comboConsumed = false;
  }
  if (g_comboConsumed) return;

  int32_t mScrollY = DocLayout::maxScrollY(g_doc);
  int32_t mScrollX = DocLayout::maxScrollX(g_doc);
  int32_t pageStep = std::max(36, (g_doc.contentH * 3) / 4);

  if (M5.BtnA.wasClicked()) {
    if (g_aWaitDouble && (now - g_aLastClickMs <= DOUBLE_CLICK_MS)) {
      g_aWaitDouble = false;
      g_bWaitDouble = false;
      startRecordToPhone(false);
      return;
    }
    g_aWaitDouble = true;
    g_aLastClickMs = now;
  }
  if (g_aWaitDouble && (now - g_aLastClickMs > DOUBLE_CLICK_MS)) {
    g_aWaitDouble = false;
    if (g_panMode) {
      g_scrollX = std::clamp<int32_t>(g_scrollX + 36, 0, mScrollX);
    } else {
      g_targetScrollY = std::clamp<int32_t>(g_targetScrollY + pageStep, 0, mScrollY);
      g_pendingSavePos = true;
      g_lastScrollChangeMs = now;
    }
    g_dirty = true;
  }
  if (M5.BtnA.pressedFor(HOLD_DELAY_MS) && now - g_aHoldRepeatMs >= REPEAT_STEP_MS) {
    g_aWaitDouble = false;
    g_aHoldRepeatMs = now;
    if (g_panMode) {
      g_scrollX = std::clamp<int32_t>(g_scrollX + 10, 0, mScrollX);
    } else {
      g_scrollY = g_targetScrollY = std::clamp<int32_t>(g_scrollY + 9, 0, mScrollY);
      g_pendingSavePos = true;
      g_lastScrollChangeMs = now;
    }
    g_dirty = true;
  }

  if (M5.BtnB.wasClicked()) {
    if (g_bWaitDouble && (now - g_bLastClickMs <= DOUBLE_CLICK_MS)) {
      g_bWaitDouble = false;
      g_menuIdx = 0; // First item is "Thu âm gửi ĐT (Mic)"!
      g_screen = SCR_MENU;
      g_dirty = true;
      return;
    }
    g_bWaitDouble = true;
    g_bLastClickMs = now;
  }
  if (g_bWaitDouble && (now - g_bLastClickMs > DOUBLE_CLICK_MS)) {
    g_bWaitDouble = false;
    if (g_panMode) {
      g_scrollX = std::clamp<int32_t>(g_scrollX - 36, 0, mScrollX);
    } else {
      g_targetScrollY = std::clamp<int32_t>(g_targetScrollY - pageStep, 0, mScrollY);
      g_pendingSavePos = true;
      g_lastScrollChangeMs = now;
    }
    g_dirty = true;
  }
  if (M5.BtnB.pressedFor(HOLD_DELAY_MS) && now - g_bHoldRepeatMs >= REPEAT_STEP_MS) {
    g_bWaitDouble = false;
    g_bHoldRepeatMs = now;
    if (g_panMode) {
      g_scrollX = std::clamp<int32_t>(g_scrollX - 10, 0, mScrollX);
    } else {
      g_scrollY = g_targetScrollY = std::clamp<int32_t>(g_scrollY - 9, 0, mScrollY);
      g_pendingSavePos = true;
      g_lastScrollChangeMs = now;
    }
    g_dirty = true;
  }
}

static void handleMenuButtons() {
  if (M5.BtnB.wasClicked()) {
    g_menuIdx = (g_menuIdx + 1) % MENU_ITEM_COUNT;
    g_dirty = true;
  }
  if (M5.BtnA.wasClicked()) {
    activateMenuItem(g_menuIdx);
    g_dirty = true;
  }
  if (M5.BtnB.wasHold()) {
    g_screen = SCR_READER;
    g_dirty = true;
  }
}

static void handleDocListButtons() {
  if (M5.BtnB.wasClicked() && !g_docList.empty()) {
    g_docIdx = (g_docIdx + 1) % (int)g_docList.size();
    g_dirty = true;
  }
  if (M5.BtnA.wasClicked()) {
    if (!g_docList.empty()) openDocument(g_docList[g_docIdx].name, 0);
    else { g_screen = SCR_READER; g_dirty = true; }
  }
  if (M5.BtnB.wasHold()) {
    g_screen = SCR_MENU;
    g_dirty = true;
  }
}

static void handleLinkInfoButtons() {
  if (M5.BtnA.wasClicked() || M5.BtnB.wasClicked()) {
    g_screen = SCR_READER;
    g_dirty = true;
  }
  if (M5.BtnB.wasHold()) {
    startRecordToPhone(true);
  }
}

static void performFix(uint8_t mode) {
  wakeScreen();
  if (mode == 1) {
    auto docs = Storage::listDocs();
    for (const auto& d : docs) {
      if (!d.name.startsWith("01_") && !d.name.startsWith("02_") && !d.name.startsWith("03_")) {
        Storage::deleteDoc(d.name);
      }
    }
    Storage::seedDefaultsIfEmpty();
    g_cfg = AppSettings();
    Storage::saveSettings(g_cfg);
    M5.Display.setBrightness(getBrightnessValue(g_cfg.brightnessIdx));
    recreateCanvas();
    openDocument("01_Bai_Van_Mau.md", 0);
    showToast("Đã khôi phục sạch S3!", 2500);
  } else {
    g_cfg.brightnessIdx = 1;
    M5.Display.setBrightness(getBrightnessValue(g_cfg.brightnessIdx));
    g_panMode = false;
    g_scrollX = 0;
    g_scrollY = g_targetScrollY = 0;
    Storage::seedDefaultsIfEmpty();
    openDocument("01_Bai_Van_Mau.md", 0);
    showToast("Đã sửa RAM & màn hình!", 2500);
  }
}

// =========================================================================
// Public API
// =========================================================================
void init() {
  // RTC crash counter: auto Safe Mode after 2 consecutive panic/WDT reboots
  if (g_rtcMagic != RTC_MAGIC_VAL) {
    g_rtcMagic = RTC_MAGIC_VAL;
    g_rtcBootFails = 0;
  }
  esp_reset_reason_t rr = esp_reset_reason();
  if (rr == ESP_RST_PANIC || rr == ESP_RST_INT_WDT || rr == ESP_RST_TASK_WDT || rr == ESP_RST_WDT) {
    if (g_rtcBootFails < 10) g_rtcBootFails++;
  } else {
    g_rtcBootFails = 0;
  }
  g_bootMs = millis();
  g_bootStable = false;

  Storage::init();
  Storage::seedDefaultsIfEmpty();
  Storage::loadSettings(g_cfg);
  Storage::loadPhoneConfig(g_phoneCfg);

  M5.update();
  bool safeMode = (g_rtcBootFails >= 2) || M5.BtnB.isPressed();
  if (safeMode) {
    g_cfg.lastDoc = "01_Bai_Van_Mau.md";
    g_cfg.lastScrollY = 0;
    g_cfg.brightnessIdx = 1;
    Storage::saveSettings(g_cfg);
  }

  FontMgr::init();
  FontMgr::setPreset((FontSizePreset)g_cfg.fontPreset);

  M5.Display.setBrightness(getBrightnessValue(g_cfg.brightnessIdx));
  recreateCanvas();
  g_lastInputMs = millis();

  auto openCb = [](const String& name) {
    wakeScreen();
    openDocument(name, 0);
    showToast("Đã mở: " + name);
  };
  auto dispCb = [](const String& title, const String& md, bool saveToFlash) {
    showTempContent(title, md, saveToFlash);
  };
  WebPortal::setOpenDocCallback(openCb);
  WebPortal::setDisplayCallback(dispCb);
  WebPortal::setRemoteRecordCallback([]() {
    g_remoteRecPending = true;
  });
  BleLink::setTextReceivedCallback(dispCb);
  BleLink::setRemoteMicCallback([]() {
    g_remoteRecPending = true;
  });
  BleLink::setStatusCallback([](const String& status) {
    wakeScreen();
    g_screen = SCR_READER;
    showToast(status, 12000);
  });
  BleLink::setFixCallback(performFix);
  BleLink::setOpenDocCallback(openCb);
  auto sendListCb = []() {
    auto docs = Storage::listDocs();
    String payload = "USED " + String((unsigned long)Storage::usedBytes()) + " " +
                     String((unsigned long)Storage::totalBytes()) + "\n";
    for (const auto& d : docs) {
      payload += d.name + "\t" + String((unsigned long)d.sizeBytes) + "\n";
    }
    BleLink::sendDocList(payload);
  };
  BleLink::setListDocsCallback(sendListCb);
  BleLink::setDeleteDocCallback([sendListCb](const String& name) {
    wakeScreen();
    Storage::deleteDoc(name);
    if (!g_isTempView && g_cfg.lastDoc == name) {
      Storage::seedDefaultsIfEmpty();
      auto rem = Storage::listDocs();
      if (!rem.empty()) openDocument(rem[0].name, 0);
    }
    showToast("Đã xoá: " + name, 1600);
    sendListCb();
  });
  SerialProto::init(openCb, [](const String& title, const String& md) {
    showTempContent(title, md, false);
  }, performFix);

  // Start BLE ON by default so Android App auto-connects with zero menu diving!
  BleLink::start();

  String target = g_cfg.lastDoc;
  int32_t startY = g_cfg.lastScrollY;
  if (!Storage::docExists(target)) {
    auto docs = Storage::listDocs();
    if (!docs.empty()) {
      target = docs[0].name;
      startY = 0;
    }
  }
  openDocument(target, startY);
  if (safeMode) {
    showToast("Safe Mode: Đã tự phục hồi!", 3500);
  }
  updateBattery();
}

void tick() {
  if (!g_bootStable && millis() - g_bootMs >= 4000) {
    g_bootStable = true;
    g_rtcBootFails = 0;
  }
  M5.update();
  WebPortal::tick();
  BleLink::tick(g_batPct, g_charging);
  SerialProto::tick();

  // Remote mic capture triggered from phone App (BLE) or Web
  if (g_remoteRecPending) {
    g_remoteRecPending = false;
    wakeScreen();
    startRecordToPhone(true);
    return;
  }

  uint32_t now = millis();
  updateBattery();

  // Auto-stop Wi-Fi after 10 min of inactivity
  if (WebPortal::isRunning() && WebPortal::idleMs() > WIFI_IDLE_OFF_MS) {
    WebPortal::stop();
    if (g_screen == SCR_LINK_INFO) g_screen = SCR_READER;
    showToast("Tự tắt Wi-Fi tiết kiệm pin");
  }
  // Auto-stop BLE if disconnected for >15 min to save battery
  if (BleLink::isEnabled() && BleLink::idleDisconnectedMs() > BLE_IDLE_OFF_MS) {
    BleLink::stop();
    g_dirty = true;
  }

  bool anyBtnEvent = M5.BtnA.wasPressed() || M5.BtnB.wasPressed() ||
                     M5.BtnA.isPressed()  || M5.BtnB.isPressed();
  if ((g_sleeping || g_dimmed) && (M5.BtnA.wasPressed() || M5.BtnB.wasPressed())) {
    wakeScreen();
    g_aWaitDouble = false;
    g_bWaitDouble = false;
    g_comboConsumed = true;
    delay(25);
    return;
  }
  if (anyBtnEvent) {
    g_lastInputMs = now;
  }

  if (g_toast.length() > 0 && now >= g_toastUntilMs) {
    g_toast = "";
    g_dirty = true;
  }

  if (!g_sleeping) {
    switch (g_screen) {
      case SCR_READER:    handleReaderButtons(now); break;
      case SCR_MENU:      handleMenuButtons();      break;
      case SCR_DOCS:      handleDocListButtons();   break;
      case SCR_LINK_INFO: handleLinkInfoButtons();  break;
    }
  }

  bool animating = false;
  if (g_scrollY != g_targetScrollY && (now - g_lastFrameMs >= 16)) {
    int32_t diff = g_targetScrollY - g_scrollY;
    int32_t step = (abs(diff) > 20) ? (diff / 3) : (diff > 0 ? std::min<int32_t>(diff, 8) : std::max<int32_t>(diff, -8));
    if (step == 0) step = diff;
    g_scrollY += step;
    g_dirty = true;
    animating = true;
  } else if (g_scrollY != g_targetScrollY) {
    animating = true;
  }

  // Only persist scroll position for saved LittleFS docs (zero Flash wear on temp phone views!)
  if (g_pendingSavePos && !g_isTempView && (now - g_lastScrollChangeMs > SCROLL_SAVE_MS)) {
    g_pendingSavePos = false;
    if (abs(g_targetScrollY - g_cfg.lastScrollY) >= SCROLL_SAVE_DELTA) {
      g_cfg.lastScrollY = g_targetScrollY;
      Storage::saveSettings(g_cfg);
    }
  }

  if (!g_sleeping && g_screen != SCR_LINK_INFO) {
    uint32_t idle = now - g_lastInputMs;
    if (!WebPortal::isRunning() && idle >= AUTO_SLEEP_MS) {
      M5.Display.setBrightness(0);
      M5.Display.sleep();
      g_sleeping = true;
      g_dimmed = true;
    } else if (!g_dimmed && idle >= AUTO_DIM_MS) {
      M5.Display.setBrightness(24);
      g_dimmed = true;
    }
  }

  if (g_dirty && !g_sleeping) {
    g_dirty = false;
    g_lastFrameMs = now;
    switch (g_screen) {
      case SCR_READER:
        DocLayout::render(g_canvas, g_doc, g_scrollY, g_scrollX,
                          getThemeColors((ThemeId)g_cfg.theme),
                          g_cfg.showStatusBar,
                          WebPortal::isRunning() || BleLink::isConnected(),
                          g_batPct, g_charging,
                          g_panMode,
                          g_toast.length() ? g_toast.c_str() : nullptr);
        break;
      case SCR_MENU:      renderMenu();     break;
      case SCR_DOCS:      renderDocList();  break;
      case SCR_LINK_INFO: renderLinkInfo(); break;
    }
    g_canvas.pushSprite(0, 0);
  }

  if (g_sleeping) delay(80);
  else if (animating || anyBtnEvent) delay(4);
  else delay(25);
}

} // namespace UIApp
