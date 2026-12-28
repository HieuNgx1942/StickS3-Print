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
#include <time.h>

namespace UIApp {

RTC_NOINIT_ATTR static uint32_t g_rtcMagic;
RTC_NOINIT_ATTR static uint8_t  g_rtcBootFails;
RTC_NOINIT_ATTR static uint8_t  g_rtcInDocBuild;
static constexpr uint32_t RTC_MAGIC_VAL = 0x5333BEEF;
static uint32_t g_bootMs = 0;
static bool g_bootStable = false;

enum AppScreen : uint8_t {
  SCR_READER = 0,
  SCR_MENU,
  SCR_DOCS,
  SCR_LINK_INFO,
  SCR_IDLE,
};

static AppSettings g_cfg;
static PhoneLinkConfig g_phoneCfg;
static bool g_isTempView = false; // True when showing phone-pushed content in RAM (zero Flash wear!)
static volatile bool g_remoteRecPending = false;

static M5Canvas g_canvas(&M5.Display);
static M5Canvas g_wpCache(&M5.Display);
static bool g_wpReady = false;
static DocumentLayout g_doc;
static String g_currentRaw;
static std::vector<DocInfo> g_docList;
static int g_docCount = 0;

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
static String g_aiStatus;
static uint32_t g_aiStatusUntilMs = 0;

static int g_batPct = 100;
static bool g_charging = false;
static bool g_prevCharging = false;
static uint32_t g_lastBatMs = 0;
static uint32_t g_lastPurgeMs = 0;

static bool g_userInteracted = false;
static uint32_t g_aodEnterMs = 0;
static bool g_aodFromAuto = false;
static int32_t g_aodLastMinute = -1;
static uint8_t g_aodLastConnMode = 255;
static int g_aodLastDocCount = -1;
static bool g_aodLastTimeSynced = false;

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

static constexpr uint32_t DOUBLE_CLICK_MS    = 250;
static constexpr uint32_t HOLD_DELAY_MS      = 320;
static constexpr uint32_t REPEAT_STEP_MS     = 35;
static constexpr uint32_t AUTO_DIM_MS        = 40000;  // 40s idle -> soft dim (still readable!)
static constexpr uint32_t AUTO_SLEEP_MS      = 150000; // 2.5min idle (Wi-Fi OFF) -> sleep LCD
static constexpr uint32_t CHARGE_BOOT_AOD_MS = 5000;   // 5s after plug-in/boot without use -> AOD
static constexpr uint32_t CHARGE_IDLE_AOD_MS = 15000;  // 15s idle after use while charging -> AOD
static constexpr uint32_t CHARGE_AOD_SHOW_MS = 8000;   // show AOD 8s while charging -> screen OFF
static constexpr uint32_t AOD_SHOW_MS        = 10000;  // show static AOD 10s -> screen OFF
static constexpr uint32_t PURGE_INTERVAL_MS  = 300000; // 5min periodic 24h expiry purge
static constexpr uint32_t WIFI_IDLE_OFF_MS   = 600000; // 10min Wi-Fi idle -> auto stop Wi-Fi
static constexpr uint32_t BLE_IDLE_OFF_MS    = 900000; // 15min BLE disconnected -> auto stop BLE
static constexpr uint32_t SCROLL_SAVE_MS     = 15000;  // 15s debounce for NVS wear protection
static constexpr int32_t  SCROLL_SAVE_DELTA  = 40;

static uint8_t getConnMode() {
  if (WebPortal::isRunning()) return 2;
  if (BleLink::isConnected()) return 1;
  return 0;
}

static void refreshDocCount() {
  int cnt = (int)Storage::listDocs().size();
  if (cnt != g_docCount) {
    g_docCount = cnt;
    if (!g_sleeping) g_dirty = true;
  }
}

static String truncateUtf8Px(const String& in, int maxW, int px) {
  String out = in;
  while (out.length() > 3 && FontMgr::measureUtf8Px(out.c_str(), px) > maxW) {
    size_t cut = out.length() - 1;
    while (cut > 0 && ((uint8_t)out[cut] & 0xC0) == 0x80) cut--;
    out = out.substring(0, cut);
  }
  return out;
}

static void wakeScreen() {
  uint32_t now = millis();
  g_userInteracted = true;
  g_lastInputMs = now;
  if (g_screen == SCR_IDLE && g_aodFromAuto && g_currentRaw.length() > 0) {
    g_screen = SCR_READER;
    g_aodFromAuto = false;
    g_dirty = true;
  }
  if (g_sleeping) {
    M5.Display.wakeup();
    g_sleeping = false;
    if (g_screen == SCR_IDLE) g_aodEnterMs = now;
    g_dirty = true;
  }
  uint8_t targetBri = (g_screen == SCR_IDLE && !g_wpReady)
    ? 26
    : getBrightnessValue(g_cfg.brightnessIdx);
  if (g_dimmed || M5.Display.getBrightness() != targetBri) {
    M5.Display.setBrightness(targetBri);
    g_dimmed = (g_screen == SCR_IDLE && !g_wpReady);
  }
}

static void showToast(const String& msg, uint32_t durMs = 1500) {
  g_toast = msg;
  g_toastUntilMs = millis() + durMs;
  g_dirty = true;
}

static void setAiStatus(const String& msg, uint32_t durMs = 25000) {
  g_aiStatus = msg;
  g_aiStatusUntilMs = millis() + durMs;
  g_dirty = true;
}

static void clearAiStatus() {
  if (g_aiStatus.length() > 0) {
    g_aiStatus = "";
    g_aiStatusUntilMs = 0;
    g_dirty = true;
  }
}

static void reloadWallpaperCache() {
  g_wpCache.deleteSprite();
  g_wpReady = false;
  std::vector<uint8_t> jpg;
  if (!Storage::loadWallpaper(jpg) || jpg.empty()) return;

  int w = M5.Display.width();
  int h = M5.Display.height();
  g_wpCache.setColorDepth(16);
  g_wpCache.setPsram(true);
  if (!g_wpCache.createSprite(w, h)) return;
  g_wpCache.fillSprite(0x080D16);
  bool ok = g_wpCache.drawJpg(jpg.data(), jpg.size(), 0, 0, w, h, 0, 0, 0.0f, 0.0f, middle_center);
  if (ok) {
    g_wpReady = true;
  } else {
    g_wpCache.deleteSprite();
  }
}

static void recreateCanvas() {
  M5.Display.setRotation(g_cfg.rotation);
  int w = M5.Display.width();
  int h = M5.Display.height();
  g_canvas.deleteSprite();
  g_canvas.setColorDepth(16);
  g_canvas.setPsram(true);
  if (!g_canvas.createSprite(w, h)) {
    g_canvas.setPsram(false);
    g_canvas.createSprite(w, h);
  }
  reloadWallpaperCache();
}

static void enterIdleAod(uint32_t now, bool fromAuto = false) {
  g_screen = SCR_IDLE;
  g_aodFromAuto = fromAuto;
  g_lastInputMs = now;
  g_aodEnterMs = now;
  g_sleeping = false;
  if (!g_wpReady) {
    M5.Display.wakeup();
    M5.Display.setBrightness(26);
    g_dimmed = true;
  } else {
    M5.Display.wakeup();
    M5.Display.setBrightness(getBrightnessValue(g_cfg.brightnessIdx));
    g_dimmed = false;
  }
  g_dirty = true;
}

static void relayoutCurrentDoc(bool keepProgress) {
  float frac = 0.0f;
  int32_t oldMax = DocLayout::maxScrollY(g_doc);
  if (keepProgress && oldMax > 0) {
    frac = (float)g_scrollY / (float)oldMax;
  }
  FontMgr::setPreset((FontSizePreset)g_cfg.fontPreset);
  // Poison-doc crash guard: if ESP32 panics during layout, next boot sees g_rtcInDocBuild==1
  g_rtcInDocBuild = 1;
  DocLayout::build(g_cfg.lastDoc, g_currentRaw,
                   M5.Display.width(), M5.Display.height(),
                   g_cfg.showStatusBar, g_doc);
  g_rtcInDocBuild = 0;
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

static void restoreBrightness() {
  g_dimmed = false;
  uint8_t bri = getBrightnessValue(g_cfg.brightnessIdx);
  if (M5.Display.getBrightness() != bri) M5.Display.setBrightness(bri);
}

static void showTempContent(const String& title, const String& markdown, bool saveToFlash) {
  g_screen = SCR_READER;
  g_aodFromAuto = false;
  wakeScreen();
  restoreBrightness();
  clearAiStatus();
  // ALWAYS validate/layout in RAM FIRST before writing to LittleFS (never persist a crashing doc!)
  String fname = saveToFlash ? Storage::sanitizeName(title) : title;
  g_cfg.lastDoc = fname;
  g_isTempView = true;
  g_currentRaw = markdown;
  g_scrollY = g_targetScrollY = 0;
  g_scrollX = 0;
  g_panMode = false;
  relayoutCurrentDoc(false);
  g_screen = SCR_READER;

  if (saveToFlash) {
    if (Storage::writeDoc(fname, markdown)) {
      g_isTempView = false;
      g_cfg.lastScrollY = 0;
      Storage::saveSettings(g_cfg);
      refreshDocCount();
      showToast("Đã lưu: " + fname);
      return;
    }
    showToast("Đã hiện (lỗi lưu Flash)");
    return;
  }
  showToast("Đã nhận từ ĐT!");
}

static void showEmptyState() {
  g_cfg.lastDoc = "";
  g_isTempView = true;
  g_currentRaw = "";
  g_scrollY = g_targetScrollY = 0;
  g_scrollX = 0;
  g_panMode = false;
  enterIdleAod(millis(), false);
}

static void purgeAndRefresh() {
  String curDoc = g_cfg.lastDoc;
  bool hadSavedDoc = (!g_isTempView && curDoc.length() > 0);
  int purged = Storage::purgeExpiredDocs(86400);
  if (purged > 0) {
    if (g_screen == SCR_DOCS) {
      g_docList = Storage::listDocs();
      g_docCount = (int)g_docList.size();
      if (g_docList.empty()) g_docIdx = 0;
      else if (g_docIdx >= (int)g_docList.size()) g_docIdx = (int)g_docList.size() - 1;
      if (!g_sleeping) g_dirty = true;
    } else {
      refreshDocCount();
    }
    if (hadSavedDoc && !Storage::docExists(curDoc)) {
      showEmptyState();
      Storage::saveSettings(g_cfg);
      showToast("Đã xoá tệp quá 24h", 2000);
    }
  }
}

static void drawAodBatteryCapsule(int x, int y, int batW, int batH, int batPct, bool charging) {
  bool isFull = (charging && batPct >= 99);
  uint32_t borderCol = isFull ? 0x22C55E : ((!charging && batPct <= 15) ? 0xEF4444 : 0x64748B);
  uint32_t fillCol = charging
    ? (isFull ? 0x22C55E : 0x38BDF8)
    : ((batPct > 35) ? 0x22C55E : ((batPct > 15) ? 0xF59E0B : 0xEF4444));

  g_canvas.drawRoundRect(x, y, batW, batH, 3, borderCol);
  int nubH = std::max(4, batH / 2 - 1);
  g_canvas.fillRoundRect(x + batW, y + (batH - nubH) / 2, 2, nubH, 1, borderCol);

  int maxInW = batW - 4;
  int inH = batH - 4;
  int fillW = std::clamp<int>((maxInW * batPct + 50) / 100, 0, maxInW);
  if (fillW > 0) {
    g_canvas.fillRoundRect(x + 2, y + 2, fillW, inH, 1, fillCol);
  }

  if (charging && !isFull) {
    int bx = x + batW / 2;
    int by = y + batH / 2;
    int s = std::max(3, batH / 3);
    g_canvas.fillTriangle(bx + 1, by - s, bx - s + 1, by, bx + 1, by, 0xFACC15);
    g_canvas.fillTriangle(bx - 1, by, bx + s - 1, by, bx - 1, by + s, 0xFACC15);
  }
}

static void drawAodToast(int w, int h) {
  if (g_toast.length() == 0) return;
  const auto& th = getThemeColors((ThemeId)g_cfg.theme);
  const char* msg = g_toast.c_str();
  int tw = std::min<int>(w - 10, FontMgr::measureUtf8Px(msg, 11) + 16);
  int tx = (w - tw) / 2;
  int ty = h - 24;
  g_canvas.fillRoundRect(tx, ty, tw, 19, 6, th.glassCard);
  g_canvas.drawRoundRect(tx, ty, tw, 19, 6, th.accent);
  g_canvas.drawFastHLine(tx + 5, ty + 1, std::max<int>(1, tw - 10), th.glassSheen);
  int msgW = FontMgr::measureUtf8Px(msg, 11);
  int textX = tx + std::max<int>(6, (tw - msgW) / 2);
  FontMgr::drawUtf8Px(g_canvas, msg, textX, ty + 13, th.bold, 11);
}

static void renderIdleScreen() {
  int w = M5.Display.width();
  int h = M5.Display.height();
  bool portrait = (h > w);

  uint8_t connMode = getConnMode();
  bool synced = Storage::isTimeSynced();
  int64_t loc = synced ? Storage::localEpoch(g_cfg.tzOffsetMin) : 0;
  int32_t curMin = -1;
  char heroBuf[16];
  char subBuf[20];
  if (synced && loc > 0) {
    curMin = (int32_t)(loc / 60);
    time_t tt = (time_t)loc;
    struct tm tmNow{};
    gmtime_r(&tt, &tmNow);
    snprintf(heroBuf, sizeof(heroBuf), "%02d:%02d", tmNow.tm_hour, tmNow.tm_min);
    snprintf(subBuf, sizeof(subBuf), "%02d/%02d", tmNow.tm_mday, tmNow.tm_mon + 1);
  } else {
    synced = false;
    snprintf(heroBuf, sizeof(heroBuf), "StickS3");
    snprintf(subBuf, sizeof(subBuf), "Sẵn sàng");
  }

  g_aodLastConnMode = connMode;
  g_aodLastDocCount = g_docCount;
  g_aodLastTimeSynced = synced;
  g_aodLastMinute = curMin;

  int batPct = std::clamp<int>(g_batPct, 0, 100);
  bool isFull = (g_charging && batPct >= 99);
  const char* batLabel = g_charging
    ? (isFull ? "Đã sạc đầy" : "Đang sạc")
    : (batPct <= 15 ? "Pin yếu" : "Pin");
  uint32_t batLabelCol = g_charging
    ? (isFull ? 0x22C55E : 0x7DD3FC)
    : (batPct <= 15 ? 0xEF4444 : (g_wpReady ? 0x94A3B8 : 0x64748B));
  char pctBuf[12];
  snprintf(pctBuf, sizeof(pctBuf), "%d%%", batPct);

  const char* connLbl = (connMode == 2) ? "Wi-Fi" : ((connMode == 1) ? "BLE" : "Chờ BLE");
  uint32_t connDotCol = (connMode == 2) ? 0x38BDF8 : ((connMode == 1) ? 0x22C55E : 0x475569);
  uint32_t connTxtCol = (connMode == 0) ? (g_wpReady ? 0x94A3B8 : 0x64748B) : 0xE2E8F0;

  char docBuf[28];
  if (g_docCount > 0) {
    snprintf(docBuf, sizeof(docBuf), "%d tệp • 24h", g_docCount);
    if (FontMgr::measureUtf8Px(connLbl, 10) + FontMgr::measureUtf8Px(docBuf, 10) + 26 > w) {
      snprintf(docBuf, sizeof(docBuf), "%d tệp", g_docCount);
    }
  } else {
    snprintf(docBuf, sizeof(docBuf), "Trống");
  }

  if (g_wpReady) {
    g_wpCache.pushSprite(&g_canvas, 0, 0);
    // Clean dark semi-solid top strip
    g_canvas.fillRect(0, 0, w, 18, 0x060A12);
    g_canvas.drawFastHLine(0, 17, w, 0x1E293B);
    g_canvas.fillCircle(8, 9, 2, connDotCol);
    FontMgr::drawUtf8Px(g_canvas, connLbl, 14, 13, connTxtCol, 10);
    int dw = FontMgr::measureUtf8Px(docBuf, 10);
    FontMgr::drawUtf8Px(g_canvas, docBuf, w - dw - 6, 13, 0x94A3B8, 10);

    if (g_aiStatus.length() > 0) {
      String aiTxt = truncateUtf8Px(g_aiStatus, w - 8, 10);
      int aw = FontMgr::measureUtf8Px(aiTxt.c_str(), 10);
      g_canvas.fillRect(0, 18, w, 15, 0x060A12);
      FontMgr::drawUtf8Px(g_canvas, aiTxt.c_str(), std::max(4, (w - aw) / 2), 29, 0xFDE68A, 10);
    }

    if (portrait) {
      int barH = 60;
      int barY = h - barH;
      g_canvas.fillRect(0, barY, w, barH, 0x060A12);
      g_canvas.drawFastHLine(0, barY, w, 0x1E293B);

      int hw = FontMgr::measureUtf8Px(heroBuf, 18);
      int sw = FontMgr::measureUtf8Px(subBuf, 11);
      FontMgr::drawUtf8Px(g_canvas, heroBuf, (w - hw) / 2, barY + 21, 0xF8FAFC, 18);
      FontMgr::drawUtf8Px(g_canvas, subBuf, (w - sw) / 2, barY + 34, 0x94A3B8, 11);

      int batW = 24, batH = 11;
      int pctW = FontMgr::measureUtf8Px(pctBuf, 11);
      int lblW = FontMgr::measureUtf8Px(batLabel, 10);
      int totalW = batW + 2 + 5 + pctW + 5 + lblW;
      int sx = std::max(4, (w - totalW) / 2);
      int ry = barY + 49;
      drawAodBatteryCapsule(sx, ry - batH + 1, batW, batH, batPct, g_charging);
      FontMgr::drawUtf8Px(g_canvas, pctBuf, sx + batW + 7, ry, 0xF8FAFC, 11);
      FontMgr::drawUtf8Px(g_canvas, batLabel, sx + batW + 7 + pctW + 5, ry, batLabelCol, 10);
    } else {
      int barH = 42;
      int barY = h - barH;
      g_canvas.fillRect(0, barY, w, barH, 0x060A12);
      g_canvas.drawFastHLine(0, barY, w, 0x1E293B);

      FontMgr::drawUtf8Px(g_canvas, heroBuf, 10, barY + 22, 0xF8FAFC, 18);
      FontMgr::drawUtf8Px(g_canvas, subBuf, 10, barY + 35, 0x94A3B8, 10);

      int batW = 26, batH = 12;
      int pctW = FontMgr::measureUtf8Px(pctBuf, 13);
      int topRowW = batW + 2 + 6 + pctW;
      int rx = w - topRowW - 10;
      drawAodBatteryCapsule(rx, barY + 9, batW, batH, batPct, g_charging);
      FontMgr::drawUtf8Px(g_canvas, pctBuf, rx + batW + 8, barY + 20, 0xF8FAFC, 13);
      int lblW = FontMgr::measureUtf8Px(batLabel, 10);
      FontMgr::drawUtf8Px(g_canvas, batLabel, w - lblW - 10, barY + 35, batLabelCol, 10);
    }
  } else {
    g_canvas.fillSprite(0x000000);

    // Top strip: connection dot + label on left, cached doc count on right
    g_canvas.fillCircle(8, 9, 2, connDotCol);
    FontMgr::drawUtf8Px(g_canvas, connLbl, 14, 13, connTxtCol, 10);
    int dw = FontMgr::measureUtf8Px(docBuf, 10);
    FontMgr::drawUtf8Px(g_canvas, docBuf, w - dw - 6, 13, 0x64748B, 10);
    g_canvas.drawFastHLine(8, 19, w - 16, 0x111827);

    int cx = w / 2;
    if (portrait) {
      // Center hero
      int hw = FontMgr::measureUtf8Px(heroBuf, 18);
      int sw = FontMgr::measureUtf8Px(subBuf, 11);
      FontMgr::drawUtf8Px(g_canvas, heroBuf, cx - hw / 2, 92, 0xF8FAFC, 18);
      FontMgr::drawUtf8Px(g_canvas, subBuf, cx - sw / 2, 109, 0x64748B, 11);

      // Battery block
      int batW = 48, batH = 22;
      drawAodBatteryCapsule(cx - batW / 2 - 1, 126, batW, batH, batPct, g_charging);
      int pctW = FontMgr::measureUtf8Px(pctBuf, 15);
      FontMgr::drawUtf8Px(g_canvas, pctBuf, cx - pctW / 2, 168, 0xF8FAFC, 15);
      int lblW = FontMgr::measureUtf8Px(batLabel, 11);
      FontMgr::drawUtf8Px(g_canvas, batLabel, cx - lblW / 2, 184, batLabelCol, 11);
    } else {
      // Landscape 240x135 center hero
      int hw = FontMgr::measureUtf8Px(heroBuf, 18);
      int sw = FontMgr::measureUtf8Px(subBuf, 11);
      FontMgr::drawUtf8Px(g_canvas, heroBuf, cx - hw / 2, 52, 0xF8FAFC, 18);
      FontMgr::drawUtf8Px(g_canvas, subBuf, cx - sw / 2, 67, 0x64748B, 11);

      // Landscape battery row
      int batW = 30, batH = 14;
      int pctW = FontMgr::measureUtf8Px(pctBuf, 13);
      int lblW = FontMgr::measureUtf8Px(batLabel, 11);
      int totalW = batW + 2 + 6 + pctW + 7 + lblW;
      int sx = std::max(6, cx - totalW / 2);
      int batY = 81;
      drawAodBatteryCapsule(sx, batY, batW, batH, batPct, g_charging);
      FontMgr::drawUtf8Px(g_canvas, pctBuf, sx + batW + 8, batY + 11, 0xF8FAFC, 13);
      FontMgr::drawUtf8Px(g_canvas, batLabel, sx + batW + 8 + pctW + 7, batY + 11, batLabelCol, 11);
    }

    if (g_aiStatus.length() > 0) {
      String aiTxt = truncateUtf8Px(g_aiStatus, w - 8, 10);
      int aw = FontMgr::measureUtf8Px(aiTxt.c_str(), 10);
      FontMgr::drawUtf8Px(g_canvas, aiTxt.c_str(), std::max(4, cx - aw / 2), h - 22, 0xFDE68A, 10);
    }

    const char* hint = "2x A: AI  •  B: Menu";
    int hintW = FontMgr::measureUtf8Px(hint, 10);
    FontMgr::drawUtf8Px(g_canvas, hint, cx - hintW / 2, h - 8, 0x475569, 10);
  }

  drawAodToast(w, h);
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
  if (now - g_lastBatMs < 2500 && g_lastBatMs != 0) return;
  g_lastBatMs = now;
  int lvl = M5.Power.getBatteryLevel();
  bool chg = (M5.Power.isCharging() == m5::Power_Class::is_charging);
  bool changed = false;
  if (lvl >= 0 && lvl <= 100 && lvl != g_batPct) { g_batPct = lvl; changed = true; }
  if (chg != g_charging) { g_charging = chg; changed = true; }
  if (changed) {
    BleLink::notifyBattery(g_batPct, g_charging);
    if (!g_sleeping) g_dirty = true;
  }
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
      setAiStatus("Chờ AI trả lời...", 30000);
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
// Menu definitions (reordered & concise, zero emojis)
// =========================================================================
static constexpr int MENU_ITEM_COUNT = 13;

static String getMenuLabel(int idx) {
  LinkMode lm = WebPortal::getMode();
  switch (idx) {
    case 0: return "Thu âm AI";
    case 1: return "Tài liệu";
    case 2: return "Màn hình chờ";
    case 3: return g_isTempView ? "Lưu trang" : "Đã lưu";
    case 4: return String("Cỡ chữ: ") + FontMgr::getPresetLabel((FontSizePreset)g_cfg.fontPreset);
    case 5: return String("Giao diện: ") + getThemeColors((ThemeId)g_cfg.theme).name;
    case 6: {
      char briBuf[20];
      snprintf(briBuf, sizeof(briBuf), "Độ sáng: %u%%", (unsigned)getBrightnessPercent(g_cfg.brightnessIdx));
      return String(briBuf);
    }
    case 7: {
      const char* rotStr = (g_cfg.rotation == 0) ? "Dọc" : (g_cfg.rotation == 3 ? "Ngang 180" : "Ngang");
      return String("Xoay: ") + rotStr;
    }
    case 8: return String("Thanh trên: ") + (g_cfg.showStatusBar ? "Bật" : "Tắt");
    case 9: return String("Cuộn ngang: ") + (g_panMode ? "Bật" : (g_doc.hasWideMath ? "Tắt" : "Vừa"));
    case 10:
      if (!BleLink::isEnabled()) return "Bluetooth: Tắt";
      return BleLink::isConnected() ? "Bluetooth: Đã nối" : "Bluetooth: Chờ";
    case 11: return String("Wi-Fi AP: ") + (lm == LINK_AP ? "Bật" : "Tắt");
    case 12: return "Đóng";
    default: return "";
  }
}

static void activateMenuItem(int idx) {
  switch (idx) {
    case 0: // Thu âm AI
      startRecordToPhone(false);
      return;

    case 1: // Tài liệu
      g_docList = Storage::listDocs();
      g_docCount = (int)g_docList.size();
      g_docIdx = 0;
      for (size_t i = 0; i < g_docList.size(); i++) {
        if (g_docList[i].name == g_cfg.lastDoc) { g_docIdx = (int)i; break; }
      }
      g_screen = SCR_DOCS;
      break;

    case 2: // Màn hình chờ (Static AOD)
      enterIdleAod(millis(), false);
      break;

    case 3: // Lưu trang
      if (g_isTempView && g_currentRaw.length() > 0) {
        String fname = Storage::nextSavedDocName();
        if (Storage::writeDoc(fname, g_currentRaw)) {
          g_cfg.lastDoc = fname;
          g_doc.docName = fname;
          g_isTempView = false;
          Storage::saveSettings(g_cfg);
          refreshDocCount();
          g_screen = SCR_READER;
          showToast("Đã lưu: " + fname);
        } else {
          showToast("Lỗi lưu Flash");
        }
      } else {
        showToast("Đã lưu sẵn");
      }
      break;

    case 4: // Cỡ chữ
      g_cfg.fontPreset = (g_cfg.fontPreset + 1) % 3;
      relayoutCurrentDoc(true);
      Storage::saveSettings(g_cfg);
      break;

    case 5: // Giao diện
      g_cfg.theme = (g_cfg.theme + 1) % 4;
      Storage::saveSettings(g_cfg);
      break;

    case 6: // Độ sáng (10%..100% step 10%)
      g_cfg.brightnessIdx = (g_cfg.brightnessIdx + 1) % 10;
      M5.Display.setBrightness(getBrightnessValue(g_cfg.brightnessIdx));
      Storage::saveSettings(g_cfg);
      break;

    case 7: // Xoay: 1 -> 0 -> 3 -> 1
      if (g_cfg.rotation == 1) g_cfg.rotation = 0;
      else if (g_cfg.rotation == 0) g_cfg.rotation = 3;
      else g_cfg.rotation = 1;
      recreateCanvas();
      relayoutCurrentDoc(true);
      Storage::saveSettings(g_cfg);
      break;

    case 8: // Thanh trên
      g_cfg.showStatusBar = !g_cfg.showStatusBar;
      relayoutCurrentDoc(true);
      Storage::saveSettings(g_cfg);
      break;

    case 9: // Cuộn ngang
      if (g_doc.hasWideMath) {
        g_panMode = !g_panMode;
        if (!g_panMode) g_scrollX = 0;
        g_screen = SCR_READER;
        showToast(g_panMode ? "Cuộn ngang: Bật" : "Cuộn dọc");
      } else {
        showToast("Vừa khít màn hình");
      }
      break;

    case 10: // Bluetooth
      if (BleLink::isEnabled()) {
        BleLink::stop();
        showToast("Bluetooth: Tắt");
      } else {
        if (WebPortal::isRunning()) WebPortal::stop();
        BleLink::start();
        showToast("Bluetooth: Bật");
      }
      g_screen = SCR_READER;
      break;

    case 11: // Wi-Fi AP
      if (WebPortal::getMode() == LINK_AP) {
        WebPortal::stop();
        showToast("Wi-Fi AP: Tắt");
      } else {
        BleLink::stop();
        if (WebPortal::startApSetup()) {
          g_screen = SCR_LINK_INFO;
        } else {
          showToast("Lỗi Wi-Fi AP");
        }
      }
      break;

    case 12: // Đóng
      g_screen = (g_currentRaw.length() > 0) ? SCR_READER : SCR_IDLE;
      break;
  }
  g_dirty = true;
}

// =========================================================================
// Rendering Overlays (Mica / Liquid Glass)
// =========================================================================
static void renderMenu() {
  const auto& th = getThemeColors((ThemeId)g_cfg.theme);
  int w = M5.Display.width();
  int h = M5.Display.height();

  g_canvas.fillSprite(th.bg);
  g_canvas.fillRect(0, 0, w, 18, th.statusBg);
  g_canvas.drawFastHLine(0, 0, w, th.glassSheen);
  g_canvas.drawFastHLine(0, 17, w, th.rule);
  FontMgr::drawUtf8Px(g_canvas, "MENU", 8, 13, th.accent, 10);
  const char* hint = "A:Chọn  B:Xuống";
  int hw = FontMgr::measureUtf8Px(hint, 10);
  FontMgr::drawUtf8Px(g_canvas, hint, w - hw - 7, 13, th.statusFg, 10);

  int cardX = 5, cardY = 21, cardW = w - 10, cardH = h - 25;
  g_canvas.fillRoundRect(cardX, cardY, cardW, cardH, 7, th.glassCard);
  g_canvas.drawRoundRect(cardX, cardY, cardW, cardH, 7, th.menuBorder);
  g_canvas.drawFastHLine(cardX + 6, cardY + 1, cardW - 12, th.glassSheen);

  int rowH = 19;
  int topY = cardY + 4;
  int visRows = std::max(1, (cardH - 8) / rowH);
  int startIdx = 0;
  if (g_menuIdx >= visRows) startIdx = g_menuIdx - visRows + 1;

  for (int i = 0; i < visRows && (startIdx + i) < MENU_ITEM_COUNT; i++) {
    int item = startIdx + i;
    int y = topY + i * rowH;
    bool sel = (item == g_menuIdx);
    if (sel) {
      g_canvas.fillRoundRect(cardX + 4, y, cardW - 8, rowH - 2, 5, th.menuSelBg);
      g_canvas.drawRoundRect(cardX + 4, y, cardW - 8, rowH - 2, 5, th.accent);
      g_canvas.fillRect(cardX + 5, y + 3, 2, rowH - 8, th.accent);
    }
    String lbl = getMenuLabel(item);
    FontMgr::drawUtf8Px(g_canvas, lbl.c_str(), cardX + 12, y + 12, sel ? th.menuSelFg : th.fg, 13);
  }
}

static void renderDocList() {
  const auto& th = getThemeColors((ThemeId)g_cfg.theme);
  int w = M5.Display.width();
  int h = M5.Display.height();

  g_canvas.fillSprite(th.bg);
  g_canvas.fillRect(0, 0, w, 18, th.statusBg);
  g_canvas.drawFastHLine(0, 0, w, th.glassSheen);
  g_canvas.drawFastHLine(0, 17, w, th.rule);
  char hdr[32];
  snprintf(hdr, sizeof(hdr), "TÀI LIỆU (%d)", (int)g_docList.size());
  FontMgr::drawUtf8Px(g_canvas, hdr, 8, 13, th.accent, 10);
  const char* hint = "A:Mở  B:↓";
  int hw = FontMgr::measureUtf8Px(hint, 10);
  FontMgr::drawUtf8Px(g_canvas, hint, w - hw - 7, 13, th.statusFg, 10);

  int cardX = 5, cardY = 21, cardW = w - 10, cardH = h - 25;
  g_canvas.fillRoundRect(cardX, cardY, cardW, cardH, 7, th.glassCard);
  g_canvas.drawRoundRect(cardX, cardY, cardW, cardH, 7, th.menuBorder);
  g_canvas.drawFastHLine(cardX + 6, cardY + 1, cardW - 12, th.glassSheen);

  if (g_docList.empty()) {
    FontMgr::drawUtf8Px(g_canvas, "Trống", cardX + 12, cardY + 26, th.statusFg, 13);
    return;
  }

  int rowH = 20;
  int topY = cardY + 4;
  int visRows = std::max(1, (cardH - 8) / rowH);
  int startIdx = 0;
  if (g_docIdx >= visRows) startIdx = g_docIdx - visRows + 1;

  for (int i = 0; i < visRows && (startIdx + i) < (int)g_docList.size(); i++) {
    int idx = startIdx + i;
    int y = topY + i * rowH;
    bool sel = (idx == g_docIdx);
    if (sel) {
      g_canvas.fillRoundRect(cardX + 4, y, cardW - 8, rowH - 2, 5, th.menuSelBg);
      g_canvas.drawRoundRect(cardX + 4, y, cardW - 8, rowH - 2, 5, th.accent);
      g_canvas.fillRect(cardX + 5, y + 3, 2, rowH - 8, th.accent);
    }
    String name = g_docList[idx].name;
    if (name.endsWith(".md") || name.endsWith(".txt")) {
      name = name.substring(0, name.lastIndexOf('.'));
    }
    char szBuf[16];
    snprintf(szBuf, sizeof(szBuf), "%.1fK", g_docList[idx].sizeBytes / 1024.0f);
    int szW = FontMgr::measureUtf8Px(szBuf, 10);
    int maxNameW = cardW - szW - 28;
    while (name.length() > 3 && FontMgr::measureUtf8Px(name.c_str(), 13) > maxNameW) {
      name = name.substring(0, name.length() - 1);
    }
    FontMgr::drawUtf8Px(g_canvas, name.c_str(), cardX + 12, y + 13, sel ? th.menuSelFg : th.fg, 13);
    FontMgr::drawUtf8Px(g_canvas, szBuf, cardX + cardW - szW - 10, y + 13, sel ? th.menuSelFg : th.statusFg, 10);
  }
}

static void renderLinkInfo() {
  const auto& th = getThemeColors((ThemeId)g_cfg.theme);
  int w = M5.Display.width();
  int h = M5.Display.height();

  g_canvas.fillSprite(th.bg);
  g_canvas.fillRect(0, 0, w, 18, th.statusBg);
  g_canvas.drawFastHLine(0, 0, w, th.glassSheen);
  g_canvas.drawFastHLine(0, 17, w, th.rule);

  int cardX = 8, cardY = 24, cardW = w - 16, cardH = h - 32;
  g_canvas.fillRoundRect(cardX, cardY, cardW, cardH, 8, th.glassCard);
  g_canvas.drawRoundRect(cardX, cardY, cardW, cardH, 8, th.menuBorder);
  g_canvas.drawFastHLine(cardX + 6, cardY + 1, cardW - 12, th.glassSheen);

  int y = cardY + 19;
  if (WebPortal::getMode() == LINK_HOTSPOT) {
    FontMgr::drawUtf8Px(g_canvas, "HOTSPOT", 8, 13, th.accent, 10);
    FontMgr::drawUtf8Px(g_canvas, WebPortal::mdnsUrl().c_str(), cardX + 10, y, th.bold, 13); y += 18;
    FontMgr::drawUtf8Px(g_canvas, String("http://" + WebPortal::currentIP()).c_str(), cardX + 10, y, th.math, 13); y += 22;
    FontMgr::drawUtf8Px(g_canvas, "A/B: Đọc  •  Giữ B: Thu âm", cardX + 10, y, th.statusFg, 10);
  } else {
    FontMgr::drawUtf8Px(g_canvas, "WI-FI AP", 8, 13, th.accent, 10);
    FontMgr::drawUtf8Px(g_canvas, WebPortal::apSSID(), cardX + 10, y, th.bold, 13); y += 18;
    FontMgr::drawUtf8Px(g_canvas, String("Pass: " + String(WebPortal::apPass())).c_str(), cardX + 10, y, th.math, 13); y += 18;
    FontMgr::drawUtf8Px(g_canvas, "http://192.168.4.1", cardX + 10, y, th.accent, 13); y += 20;
    FontMgr::drawUtf8Px(g_canvas, "A/B: Quay lại", cardX + 10, y, th.statusFg, 10);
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

static void handleIdleButtons(uint32_t now) {
  if (M5.BtnB.wasClicked()) {
    g_screen = SCR_MENU;
    g_aodFromAuto = false;
    restoreBrightness();
    g_dirty = true;
    return;
  }
  if (M5.BtnA.wasClicked()) {
    if (g_aWaitDouble && (now - g_aLastClickMs <= DOUBLE_CLICK_MS)) {
      g_aWaitDouble = false;
      g_aodFromAuto = false;
      restoreBrightness();
      startRecordToPhone(false);
    } else {
      g_aWaitDouble = true;
      g_aLastClickMs = now;
    }
  }
  if (g_aWaitDouble && (now - g_aLastClickMs > DOUBLE_CLICK_MS)) {
    g_aWaitDouble = false;
    if (g_currentRaw.length() > 0) {
      g_screen = SCR_READER;
      g_aodFromAuto = false;
      restoreBrightness();
    } else {
      g_aodEnterMs = now;
    }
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
      Storage::deleteDoc(d.name);
    }
    g_docCount = 0;
    g_cfg = AppSettings();
    Storage::saveSettings(g_cfg);
    M5.Display.setBrightness(getBrightnessValue(g_cfg.brightnessIdx));
    recreateCanvas();
    showEmptyState();
    showToast("Đã khôi phục sạch S3!", 2500);
  } else {
    g_cfg.brightnessIdx = 3; // 40% default
    M5.Display.setBrightness(getBrightnessValue(g_cfg.brightnessIdx));
    g_panMode = false;
    g_scrollX = 0;
    g_scrollY = g_targetScrollY = 0;
    if (g_cfg.lastDoc.length() && Storage::docExists(g_cfg.lastDoc)) {
      openDocument(g_cfg.lastDoc, 0);
    } else {
      auto rem = Storage::listDocs();
      g_docCount = (int)rem.size();
      if (!rem.empty()) openDocument(rem[0].name, 0);
      else showEmptyState();
    }
    showToast("Đã sửa RAM & màn hình!", 2500);
  }
}

// =========================================================================
// Public API
// =========================================================================
void init() {
  // RTC crash counter: auto Safe Mode after 2 consecutive panic/WDT reboots OR panic inside DocLayout::build()
  if (g_rtcMagic != RTC_MAGIC_VAL) {
    g_rtcMagic = RTC_MAGIC_VAL;
    g_rtcBootFails = 0;
    g_rtcInDocBuild = 0;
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
  Storage::loadSettings(g_cfg);
  Storage::loadPhoneConfig(g_phoneCfg);

  M5.update();
  bool safeMode = (g_rtcInDocBuild == 1) || (g_rtcBootFails >= 2) || M5.BtnB.isPressed();
  g_rtcInDocBuild = 0;
  if (safeMode) {
    g_cfg.lastDoc = "";
    g_cfg.lastScrollY = 0;
    g_cfg.brightnessIdx = 3;
    Storage::saveSettings(g_cfg);
  }

  FontMgr::init();
  FontMgr::setPreset((FontSizePreset)g_cfg.fontPreset);

  M5.Display.setBrightness(getBrightnessValue(g_cfg.brightnessIdx));
  recreateCanvas();
  // Pre-allocate Bus_SPI::_dmadesc in internal DMA SRAM before Bluedroid fragments heap
  g_canvas.fillSprite(0x000000);
  g_canvas.pushSprite(0, 0);
  g_lastInputMs = millis();

  auto openCb = [](const String& name) {
    if (name.length() == 0) {
      wakeScreen();
      showEmptyState();
      Storage::saveSettings(g_cfg);
    } else {
      g_screen = SCR_READER;
      g_aodFromAuto = false;
      wakeScreen();
      restoreBrightness();
      openDocument(name, 0);
      showToast("Đã mở: " + name);
    }
  };
  auto dispCb = [](const String& title, const String& md, bool saveToFlash) {
    showTempContent(title, md, saveToFlash);
  };
  auto timeSyncCb = [](int64_t epochSec, int16_t tzOffsetMin) {
    Storage::syncRtcTime(epochSec, tzOffsetMin);
    if (g_cfg.tzOffsetMin != tzOffsetMin) {
      g_cfg.tzOffsetMin = tzOffsetMin;
      Storage::saveSettings(g_cfg);
    }
    purgeAndRefresh();
    g_dirty = true;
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
    g_screen = SCR_READER;
    g_aodFromAuto = false;
    wakeScreen();
    restoreBrightness();
    setAiStatus(status, 25000);
  });
  BleLink::setFixCallback(performFix);
  BleLink::setOpenDocCallback(openCb);
  auto sendListCb = []() {
    auto docs = Storage::listDocs();
    g_docCount = (int)docs.size();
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
      auto rem = Storage::listDocs();
      g_docCount = (int)rem.size();
      if (!rem.empty()) {
        openDocument(rem[0].name, 0);
      } else {
        showEmptyState();
        Storage::saveSettings(g_cfg);
      }
    } else {
      refreshDocCount();
    }
    showToast("Đã xoá: " + name, 1400);
    sendListCb();
  });
  BleLink::setClearUserDocsCallback([sendListCb]() {
    wakeScreen();
    auto docs = Storage::listDocs();
    for (const auto& d : docs) {
      Storage::deleteDoc(d.name);
    }
    g_docCount = 0;
    showEmptyState();
    Storage::saveSettings(g_cfg);
    showToast("Đã xoá hết tệp", 1600);
    sendListCb();
  });
  auto wpSaveCb = [](const uint8_t* data, size_t len) {
    wakeScreen();
    if (Storage::saveWallpaper(data, len)) {
      reloadWallpaperCache();
      enterIdleAod(millis(), false);
      showToast("Đã đặt ảnh nền!", 2000);
    } else {
      showToast("Lỗi lưu ảnh nền!", 2000);
    }
  };
  auto wpClearCb = []() {
    wakeScreen();
    Storage::deleteWallpaper();
    reloadWallpaperCache();
    showToast("Đã xoá ảnh nền!", 1600);
    g_dirty = true;
  };
  BleLink::setWallpaperCallback(wpSaveCb);
  BleLink::setClearWallpaperCallback(wpClearCb);
  BleLink::setTimeSyncCallback(timeSyncCb);

  SerialProto::init(openCb, [](const String& title, const String& md) {
    showTempContent(title, md, false);
  }, performFix);
  SerialProto::setWallpaperCallbacks([](const uint8_t*, size_t) {
    wakeScreen();
    reloadWallpaperCache();
    enterIdleAod(millis(), false);
    showToast("Đã đặt ảnh nền!", 2000);
  }, wpClearCb);
  SerialProto::setTimeSyncCallback(timeSyncCb);

  // Start BLE ON by default so Android App auto-connects with zero menu diving!
  BleLink::start();

  // Purge docs older than 24h before restoring lastDoc
  Storage::purgeExpiredDocs(86400);
  g_lastPurgeMs = millis();
  auto docs = Storage::listDocs();
  g_docCount = (int)docs.size();

  String target = g_cfg.lastDoc;
  int32_t startY = g_cfg.lastScrollY;
  if (safeMode) {
    // In Safe Mode, NEVER reopen any stored doc (breaks poison-doc bootloop guaranteed!)
    showEmptyState();
    showToast("Safe Mode: Đã tự phục hồi!", 3500);
  } else if (target.length() > 0 && Storage::docExists(target)) {
    openDocument(target, startY);
  } else if (!docs.empty()) {
    openDocument(docs[0].name, 0);
  } else {
    showEmptyState();
  }
  updateBattery();
  g_prevCharging = g_charging;
  g_userInteracted = false;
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

  // Periodic 24h expired-document purge every 5 minutes
  if (now - g_lastPurgeMs >= PURGE_INTERVAL_MS) {
    g_lastPurgeMs = now;
    purgeAndRefresh();
  }

  // Handle charger plug/unplug edge transitions cleanly (no bright flash on plug-in!)
  if (!g_prevCharging && g_charging) {
    if (g_sleeping) {
      enterIdleAod(now, g_currentRaw.length() > 0);
    } else if (!g_userInteracted) {
      g_lastInputMs = now;
    }
    if (g_screen == SCR_IDLE && !g_sleeping) {
      g_aodEnterMs = now;
      g_dirty = true;
    }
  } else if (g_prevCharging && !g_charging) {
    if (g_screen == SCR_IDLE && !g_sleeping) {
      g_aodEnterMs = now;
      g_dirty = true;
    }
  }
  g_prevCharging = g_charging;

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
  if ((g_sleeping || (g_dimmed && g_screen != SCR_IDLE)) &&
      (M5.BtnA.wasPressed() || M5.BtnB.wasPressed())) {
    wakeScreen();
    g_aWaitDouble = false;
    g_bWaitDouble = false;
    g_comboConsumed = true;
    delay(25);
    return;
  }
  if (anyBtnEvent) {
    g_userInteracted = true;
    g_lastInputMs = now;
    if (g_screen == SCR_IDLE) g_aodEnterMs = now;
  }

  if (g_toast.length() > 0 && now >= g_toastUntilMs) {
    g_toast = "";
    g_dirty = true;
  }
  if (g_aiStatus.length() > 0 && now >= g_aiStatusUntilMs) {
    g_aiStatus = "";
    g_dirty = true;
  }

  if (!g_sleeping) {
    switch (g_screen) {
      case SCR_READER:     handleReaderButtons(now); break;
      case SCR_MENU:       handleMenuButtons();      break;
      case SCR_DOCS:       handleDocListButtons();   break;
      case SCR_LINK_INFO:  handleLinkInfoButtons();  break;
      case SCR_IDLE:       handleIdleButtons(now);   break;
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

  // Unified static AOD auto screen-OFF (10s idle, 8s when charging)
  if (g_screen == SCR_IDLE && !g_sleeping) {
    uint32_t aodTimeout = g_charging ? CHARGE_AOD_SHOW_MS : AOD_SHOW_MS;
    if (!WebPortal::isRunning() && g_aiStatus.length() == 0 && (now - g_aodEnterMs >= aodTimeout)) {
      M5.Display.setBrightness(0);
      M5.Display.sleep();
      g_sleeping = true;
      g_dimmed = true;
    } else {
      // Zero animation redraws: mark dirty ONLY on real state/minute change
      uint8_t connMode = getConnMode();
      bool synced = Storage::isTimeSynced();
      int64_t loc = synced ? Storage::localEpoch(g_cfg.tzOffsetMin) : 0;
      bool effSynced = (synced && loc > 0);
      int32_t curMin = effSynced ? (int32_t)(loc / 60) : -1;
      if (connMode != g_aodLastConnMode ||
          g_docCount != g_aodLastDocCount ||
          effSynced != g_aodLastTimeSynced ||
          (effSynced && curMin != g_aodLastMinute)) {
        g_dirty = true;
      }
    }
  } else if (!g_sleeping && g_screen != SCR_LINK_INFO) {
    uint32_t idle = now - g_lastInputMs;
    if (g_charging && !WebPortal::isRunning() && g_aiStatus.length() == 0) {
      uint32_t aodAfter = g_userInteracted ? CHARGE_IDLE_AOD_MS : CHARGE_BOOT_AOD_MS;
      if (idle >= aodAfter) {
        enterIdleAod(now, true);
      }
    } else {
      if (!WebPortal::isRunning() && idle >= AUTO_SLEEP_MS) {
        M5.Display.setBrightness(0);
        M5.Display.sleep();
        g_sleeping = true;
        g_dimmed = true;
      } else if (!g_dimmed && idle >= AUTO_DIM_MS) {
        uint8_t dimVal = std::min<uint8_t>(26, getBrightnessValue(g_cfg.brightnessIdx));
        M5.Display.setBrightness(dimVal);
        g_dimmed = true;
      }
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
                          g_toast.length() ? g_toast.c_str() : nullptr,
                          g_aiStatus.length() ? g_aiStatus.c_str() : nullptr,
                          0);
        break;
      case SCR_MENU:      renderMenu();       break;
      case SCR_DOCS:      renderDocList();    break;
      case SCR_LINK_INFO: renderLinkInfo();   break;
      case SCR_IDLE:      renderIdleScreen(); break;
    }
    g_canvas.pushSprite(0, 0);
  }

  if (g_sleeping) delay(100);
  else if (animating || anyBtnEvent) delay(4);
  else delay(40);
}

} // namespace UIApp
