#include "ble_link.h"
#include "font_manager.h"
#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLEUtils.h>
#include <BLE2902.h>
#include <algorithm>
#include <string.h>

namespace BleLink {

static const char* DEV_NAME = "M5StickS3-Reader";
static const char* SVC_UUID = "6e400001-b5a3-f393-e0a9-e50e24dcca9e";
static const char* RX_UUID  = "6e400002-b5a3-f393-e0a9-e50e24dcca9e"; // Phone -> S3 (WRITE / WRITE_NR)
static const char* TX_UUID  = "6e400003-b5a3-f393-e0a9-e50e24dcca9e"; // S3 -> Phone (NOTIFY)

static constexpr uint32_t MAX_TEXT_BYTES = 400 * 1024;
static constexpr uint32_t MAX_WP_BYTES   = 96 * 1024;
static constexpr size_t   TX_CHUNK_BYTES = 360;

static BLEServer*         g_server  = nullptr;
static BLECharacteristic* g_txChar  = nullptr;
static BLECharacteristic* g_rxChar  = nullptr;

static bool          g_inited         = false;
static bool          g_enabled        = false;
static volatile bool g_connected      = false;
static volatile uint32_t g_disconnectedMs = 0;

static TextReceivedCallback g_textCb      = nullptr;
static RemoteMicCallback    g_remoteMicCb = nullptr;
static StatusCallback       g_statusCb    = nullptr;
static FixCallback          g_fixCb       = nullptr;
static DocNameCallback      g_openDocCb   = nullptr;
static DocNameCallback      g_delDocCb    = nullptr;
static ListDocsCallback     g_listDocsCb  = nullptr;
static ListDocsCallback     g_clearDocsCb = nullptr;
static WallpaperCallback    g_wpCb        = nullptr;
static ListDocsCallback     g_clearWpCb   = nullptr;
static TimeSyncCallback     g_timeSyncCb  = nullptr;

// Pending events consumed safely on main loop (never touch Display/LittleFS inside BLE callback!)
static volatile bool g_rxDone         = false;
static volatile bool g_recTrigger     = false;
static volatile bool g_statusReq      = false;
static volatile bool g_needReAdv      = false;
static volatile bool g_statusMsgReady = false;
static char          g_rxStatusBuf[161] = {0};
static volatile bool g_fixPending     = false;
static volatile uint8_t g_fixMode     = 0;
static volatile bool g_listDocsReq    = false;
static volatile bool g_clearDocsReq   = false;
static volatile bool g_clearWpReq     = false;
static volatile bool g_timeSyncReq    = false;
static int64_t       g_timeSyncEpoch  = 0;
static int16_t       g_timeSyncTz     = 420;

// Thread-safe 8-slot ring queue for rapid OPEN/DEL BLE commands
struct DocOp {
  uint8_t op; // 0x08=open, 0x09=delete
  char name[65];
};
static constexpr size_t DOC_Q_SIZE = 8;
static DocOp  g_docQ[DOC_Q_SIZE];
static size_t g_docQHead = 0;
static size_t g_docQTail = 0;

// Live voice streaming state with smooth AGC
static bool     g_streaming        = false;
static int32_t  g_streamPred       = 0;
static int      g_streamIdx        = 0;
static uint32_t g_streamTotalBytes = 0;
static size_t   g_streamChunkMax   = 180;
static float    g_streamGain       = 2.0f;

// RX Text Reassembly (PSRAM)
static uint8_t* g_rxBuf        = nullptr;
static uint32_t g_rxTotal      = 0;
static uint32_t g_rxGot        = 0;
static bool     g_rxSave       = false;
static bool     g_rxIsWallpaper = false;
static char     g_rxTitleBuf[65] = "App_Push";
static portMUX_TYPE g_mux   = portMUX_INITIALIZER_UNLOCKED;

static void drawProgressUi(M5Canvas& cv, const ThemeColors& th,
                           const char* header, const char* line1, int pct) {
  int w = cv.width();
  int h = cv.height();
  cv.fillSprite(th.bg);
  cv.fillRect(0, 0, w, 18, th.statusBg);
  cv.drawFastHLine(0, 0, w, th.glassSheen);
  cv.drawFastHLine(0, 17, w, th.rule);
  FontMgr::drawUtf8Px(cv, header, 8, 13, th.accent, 10);

  int cardX = 8, cardY = 26, cardW = w - 16, cardH = h - 38;
  cv.fillRoundRect(cardX, cardY, cardW, cardH, 8, th.glassCard);
  cv.drawRoundRect(cardX, cardY, cardW, cardH, 8, th.menuBorder);
  cv.drawFastHLine(cardX + 6, cardY + 1, cardW - 12, th.glassSheen);

  int cy = cardY + cardH / 2 - 8;
  int w1 = FontMgr::measureUtf8Px(line1, 13);
  FontMgr::drawUtf8Px(cv, line1, std::max<int>(cardX + 6, (w - w1) / 2), cy, th.bold, 13);

  int bx = cardX + 12, bw = cardW - 24, by = cardY + cardH - 18;
  cv.fillRoundRect(bx, by, bw, 7, 3, th.scrollTrack);
  cv.drawRoundRect(bx, by, bw, 7, 3, th.menuBorder);
  int fw = (bw * std::clamp<int>(pct, 0, 100)) / 100;
  if (fw > 2) cv.fillRoundRect(bx, by, fw, 7, 3, th.accent);

  cv.pushSprite(0, 0);
}

static uint16_t readLE16(const uint8_t* p) {
  return (uint16_t)p[0] | ((uint16_t)p[1] << 8);
}
static uint32_t readLE32(const uint8_t* p) {
  return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}
static uint64_t readLE64(const uint8_t* p) {
  return (uint64_t)readLE32(p) | ((uint64_t)readLE32(p + 4) << 32);
}
static void writeLE16(uint8_t* p, uint16_t v) {
  p[0] = (uint8_t)(v & 0xFF);
  p[1] = (uint8_t)((v >> 8) & 0xFF);
}
static void writeLE32(uint8_t* p, uint32_t v) {
  p[0] = (uint8_t)(v & 0xFF);
  p[1] = (uint8_t)((v >> 8) & 0xFF);
  p[2] = (uint8_t)((v >> 16) & 0xFF);
  p[3] = (uint8_t)((v >> 24) & 0xFF);
}

class ServerCB : public BLEServerCallbacks {
  void onConnect(BLEServer*) override {
    g_connected = true;
    g_needReAdv = false;
  }
  void onDisconnect(BLEServer*) override {
    g_disconnectedMs = millis();
    g_connected = false;
    if (g_enabled) g_needReAdv = true;
    // Free any aborted partial RX buffer immediately; keep completed buffer (g_rxDone) for tick()
    uint8_t* oldBuf = nullptr;
    portENTER_CRITICAL(&g_mux);
    if (!g_rxDone && g_rxBuf) {
      oldBuf = g_rxBuf;
      g_rxBuf = nullptr;
      g_rxTotal = 0;
      g_rxGot = 0;
      g_rxIsWallpaper = false;
    }
    portEXIT_CRITICAL(&g_mux);
    if (oldBuf) free(oldBuf);
  }
};

class RxCB : public BLECharacteristicCallbacks {
  void onWrite(BLECharacteristic* pChar) override {
    const uint8_t* data = pChar->getData();
    size_t len = pChar->getLength();
    if (!data || len == 0) return;

    uint8_t cmd = data[0];
    if (cmd == 0x01 && len >= 8) {
      // [0x01, flags(bit0=save, bit1=wallpaperJpeg), totalLen(u32 LE), titleLen(u16 LE), titleUtf8...]
      bool saveFlag = (data[1] & 0x01) != 0;
      bool isWp = (data[1] & 0x02) != 0;
      uint32_t totalLen = readLE32(data + 2);
      uint16_t titleLen = readLE16(data + 6);
      uint32_t maxAllowed = isWp ? MAX_WP_BYTES : MAX_TEXT_BYTES;
      if (totalLen == 0 || totalLen > maxAllowed) return;
      if (8u + titleLen > len) titleLen = (uint16_t)(len - 8u);

      uint8_t* newBuf = (uint8_t*)ps_malloc(totalLen + 1);
      if (!newBuf) return;

      uint8_t* oldBuf = nullptr;
      portENTER_CRITICAL(&g_mux);
      if (!g_enabled) {
        portEXIT_CRITICAL(&g_mux);
        free(newBuf);
        return;
      }
      oldBuf = g_rxBuf;
      g_rxBuf = newBuf;
      g_rxTotal = totalLen;
      g_rxGot = 0;
      g_rxSave = saveFlag;
      g_rxIsWallpaper = isWp;
      g_rxDone = false;
      if (titleLen > 0) {
        size_t tCopy = std::min<size_t>(titleLen, 64);
        memcpy(g_rxTitleBuf, data + 8, tCopy);
        g_rxTitleBuf[tCopy] = '\0';
      } else {
        strcpy(g_rxTitleBuf, isWp ? "wallpaper.jpg" : "App_Push");
      }
      portEXIT_CRITICAL(&g_mux);
      if (oldBuf) free(oldBuf);
    } else if (cmd == 0x02 && len > 1) {
      portENTER_CRITICAL(&g_mux);
      if (g_rxBuf && !g_rxDone && g_rxGot < g_rxTotal) {
        size_t copyLen = std::min<size_t>(len - 1, g_rxTotal - g_rxGot);
        memcpy(g_rxBuf + g_rxGot, data + 1, copyLen);
        g_rxGot += (uint32_t)copyLen;
        if (g_rxGot >= g_rxTotal) {
          g_rxBuf[g_rxTotal] = '\0';
          g_rxDone = true;
        }
      }
      portEXIT_CRITICAL(&g_mux);
    } else if (cmd == 0x03) {
      g_recTrigger = true;
    } else if (cmd == 0x04) {
      g_statusReq = true;
    } else if (cmd == 0x05 && len > 1) {
      size_t n = std::min<size_t>(len - 1, 160);
      portENTER_CRITICAL(&g_mux);
      memcpy(g_rxStatusBuf, data + 1, n);
      g_rxStatusBuf[n] = '\0';
      g_statusMsgReady = true;
      portEXIT_CRITICAL(&g_mux);
    } else if (cmd == 0x06) {
      uint8_t mode = (len >= 2) ? data[1] : 0;
      portENTER_CRITICAL(&g_mux);
      g_fixMode = mode;
      g_fixPending = true;
      portEXIT_CRITICAL(&g_mux);
    } else if (cmd == 0x07) {
      g_listDocsReq = true;
    } else if (cmd == 0x0A) {
      g_clearDocsReq = true;
    } else if (cmd == 0x0B) {
      g_clearWpReq = true;
    } else if (cmd == 0x0C) {
      // Legacy pet toggle command: silently ignored for backward compatibility
    } else if (cmd == 0x0D && len >= 11) {
      // [0x0D, epochSec(u64 LE, 8 bytes), tzOffsetMin(i16 LE, 2 bytes)]
      uint64_t ep = readLE64(data + 1);
      int16_t tz = (int16_t)readLE16(data + 9);
      portENTER_CRITICAL(&g_mux);
      g_timeSyncEpoch = (int64_t)ep;
      g_timeSyncTz = tz;
      g_timeSyncReq = true;
      portEXIT_CRITICAL(&g_mux);
    } else if ((cmd == 0x08 || cmd == 0x09) && len > 1) {
      size_t n = std::min<size_t>(len - 1, 64);
      portENTER_CRITICAL(&g_mux);
      size_t nextHead = (g_docQHead + 1) % DOC_Q_SIZE;
      if (nextHead != g_docQTail) {
        g_docQ[g_docQHead].op = cmd;
        memcpy(g_docQ[g_docQHead].name, data + 1, n);
        g_docQ[g_docQHead].name[n] = '\0';
        g_docQHead = nextHead;
      }
      portEXIT_CRITICAL(&g_mux);
    }
  }
};

// =========================================================================
// Standard IMA-ADPCM 4-bit Encoder (4:1 compression, ~8 KB/s @ 16kHz)
// =========================================================================
static const int8_t IMA_INDEX_TABLE[16] = {
  -1, -1, -1, -1, 2, 4, 6, 8,
  -1, -1, -1, -1, 2, 4, 6, 8
};

static const int16_t IMA_STEP_TABLE[89] = {
  7, 8, 9, 10, 11, 12, 13, 14, 16, 17,
  19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
  50, 55, 60, 66, 73, 80, 88, 97, 107, 118,
  130, 143, 157, 173, 190, 209, 230, 253, 279, 307,
  337, 371, 408, 449, 494, 544, 598, 658, 724, 796,
  876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
  2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358,
  5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
  15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767
};

static uint8_t encodeImaNibble(int16_t sample, int32_t& pred, int& idx) {
  int32_t step = IMA_STEP_TABLE[idx];
  int32_t diff = (int32_t)sample - pred;
  uint8_t nibble = 0;
  if (diff < 0) {
    nibble = 8;
    diff = -diff;
  }
  int32_t delta = step >> 3;
  if (diff >= step)       { nibble |= 4; diff -= step;      delta += step; }
  if (diff >= (step >> 1)) { nibble |= 2; diff -= step >> 1; delta += step >> 1; }
  if (diff >= (step >> 2)) { nibble |= 1;                    delta += step >> 2; }
  if (nibble & 8) pred -= delta;
  else            pred += delta;
  if (pred > 32767)  pred = 32767;
  if (pred < -32768) pred = -32768;
  idx += IMA_INDEX_TABLE[nibble];
  if (idx < 0)  idx = 0;
  if (idx > 88) idx = 88;
  return nibble;
}

// =========================================================================
// Public API
// =========================================================================
void setTextReceivedCallback(TextReceivedCallback cb) { g_textCb = std::move(cb); }
void setRemoteMicCallback(RemoteMicCallback cb)       { g_remoteMicCb = std::move(cb); }
void setStatusCallback(StatusCallback cb)             { g_statusCb = std::move(cb); }
void setFixCallback(FixCallback cb)                   { g_fixCb = std::move(cb); }
void setOpenDocCallback(DocNameCallback cb)           { g_openDocCb = std::move(cb); }
void setDeleteDocCallback(DocNameCallback cb)         { g_delDocCb = std::move(cb); }
void setListDocsCallback(ListDocsCallback cb)         { g_listDocsCb = std::move(cb); }
void setClearUserDocsCallback(ListDocsCallback cb)    { g_clearDocsCb = std::move(cb); }
void setWallpaperCallback(WallpaperCallback cb)       { g_wpCb = std::move(cb); }
void setClearWallpaperCallback(ListDocsCallback cb)   { g_clearWpCb = std::move(cb); }
void setTimeSyncCallback(TimeSyncCallback cb)         { g_timeSyncCb = std::move(cb); }

void notifyBattery(int batteryPct, bool isCharging) {
  if (!g_connected || !g_txChar) return;
  uint8_t pkt[3] = { 0x13, (uint8_t)std::clamp<int>(batteryPct, 0, 100), (uint8_t)(isCharging ? 1 : 0) };
  g_txChar->setValue(pkt, sizeof(pkt));
  g_txChar->notify();
}

void sendDocList(const String& payload) {
  if (!g_connected || !g_txChar) return;
  uint16_t mtu = g_server ? g_server->getPeerMTU(g_server->getConnId()) : 23;
  size_t maxChunk = std::clamp<size_t>((mtu > 23 ? (size_t)(mtu - 4) : 20) - 1, 19, TX_CHUNK_BYTES);
  const uint8_t* bytes = (const uint8_t*)payload.c_str();
  size_t total = payload.length();
  size_t sent = 0;
  uint8_t pkt[1 + TX_CHUNK_BYTES];
  pkt[0] = 0x15;
  while (sent < total && g_connected) {
    size_t n = std::min<size_t>(maxChunk, total - sent);
    memcpy(pkt + 1, bytes + sent, n);
    g_txChar->setValue(pkt, 1 + n);
    g_txChar->notify();
    sent += n;
    delay(8);
  }
  if (g_connected) {
    uint8_t endPkt[1] = { 0x16 };
    g_txChar->setValue(endPkt, 1);
    g_txChar->notify();
    delay(8);
  }
}

bool start() {
  if (!g_inited) {
    BLEDevice::init(DEV_NAME);
    BLEDevice::setMTU(517);
    g_server = BLEDevice::createServer();
    g_server->setCallbacks(new ServerCB());

    BLEService* svc = g_server->createService(SVC_UUID);
    g_txChar = svc->createCharacteristic(TX_UUID, BLECharacteristic::PROPERTY_NOTIFY);
    g_txChar->addDescriptor(new BLE2902());

    g_rxChar = svc->createCharacteristic(RX_UUID,
      BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_WRITE_NR);
    g_rxChar->setCallbacks(new RxCB());

    svc->start();
    BLEAdvertising* adv = BLEDevice::getAdvertising();
    adv->addServiceUUID(SVC_UUID);
    adv->setScanResponse(true);
    adv->setMinPreferred(0x06);
    adv->setMaxPreferred(0x12);
    g_inited = true;
  }
  g_enabled = true;
  g_disconnectedMs = millis();
  if (!g_connected) {
    BLEDevice::startAdvertising();
  }
  return true;
}

void stop() {
  g_enabled = false;
  g_needReAdv = false;
  if (g_inited) {
    BLEDevice::getAdvertising()->stop();
    if (g_connected && g_server) {
      g_server->disconnect(g_server->getConnId());
    }
  }
  g_connected = false;
  uint8_t* oldBuf = nullptr;
  portENTER_CRITICAL(&g_mux);
  oldBuf = g_rxBuf;
  g_rxBuf = nullptr;
  g_rxTotal = 0;
  g_rxGot = 0;
  g_rxDone = false;
  g_timeSyncReq = false;
  portEXIT_CRITICAL(&g_mux);
  if (oldBuf) free(oldBuf);
}

bool isEnabled()   { return g_enabled; }
bool isConnected() { return g_connected; }
uint32_t idleDisconnectedMs() {
  if (!g_enabled || g_connected) return 0;
  return millis() - g_disconnectedMs;
}

void tick(int batteryPct, bool isCharging) {
  if (!g_enabled) return;

  if (g_needReAdv && !g_connected) {
    g_needReAdv = false;
    delay(60);
    BLEDevice::startAdvertising();
  }

  if (g_statusReq && g_connected && g_txChar) {
    g_statusReq = false;
    uint8_t pkt[3] = { 0x13, (uint8_t)std::clamp<int>(batteryPct, 0, 100), (uint8_t)(isCharging ? 1 : 0) };
    g_txChar->setValue(pkt, sizeof(pkt));
    g_txChar->notify();
  }

  if (g_recTrigger) {
    g_recTrigger = false;
    if (g_remoteMicCb) g_remoteMicCb();
  }

  if (g_statusMsgReady) {
    char msg[161];
    portENTER_CRITICAL(&g_mux);
    memcpy(msg, g_rxStatusBuf, sizeof(msg));
    g_statusMsgReady = false;
    portEXIT_CRITICAL(&g_mux);
    if (g_statusCb && msg[0]) {
      g_statusCb(String(msg));
    }
  }

  if (g_fixPending) {
    uint8_t mode = 0;
    portENTER_CRITICAL(&g_mux);
    mode = g_fixMode;
    g_fixPending = false;
    portEXIT_CRITICAL(&g_mux);
    if (g_fixCb) g_fixCb(mode);
  }

  if (g_listDocsReq) {
    g_listDocsReq = false;
    if (g_listDocsCb) g_listDocsCb();
  }

  if (g_clearDocsReq) {
    g_clearDocsReq = false;
    if (g_clearDocsCb) g_clearDocsCb();
  }

  if (g_clearWpReq) {
    g_clearWpReq = false;
    if (g_clearWpCb) g_clearWpCb();
  }

  if (g_timeSyncReq) {
    int64_t ep = 0;
    int16_t tz = 420;
    portENTER_CRITICAL(&g_mux);
    ep = g_timeSyncEpoch;
    tz = g_timeSyncTz;
    g_timeSyncReq = false;
    portEXIT_CRITICAL(&g_mux);
    if (g_timeSyncCb) g_timeSyncCb(ep, tz);
  }

  while (true) {
    DocOp item;
    bool hasItem = false;
    portENTER_CRITICAL(&g_mux);
    if (g_docQTail != g_docQHead) {
      item = g_docQ[g_docQTail];
      g_docQTail = (g_docQTail + 1) % DOC_Q_SIZE;
      hasItem = true;
    }
    portEXIT_CRITICAL(&g_mux);
    if (!hasItem) break;
    if (item.op == 0x08 && g_openDocCb && item.name[0]) g_openDocCb(String(item.name));
    if (item.op == 0x09 && g_delDocCb && item.name[0]) g_delDocCb(String(item.name));
  }

  if (g_rxDone) {
    uint8_t* buf = nullptr;
    uint32_t total = 0;
    bool save = false;
    bool isWp = false;
    char titleBuf[65];
    portENTER_CRITICAL(&g_mux);
    if (g_rxDone && g_rxBuf) {
      buf = g_rxBuf;
      total = g_rxTotal;
      save = g_rxSave;
      isWp = g_rxIsWallpaper;
      memcpy(titleBuf, g_rxTitleBuf, sizeof(titleBuf));
      g_rxBuf = nullptr;
      g_rxTotal = 0;
      g_rxGot = 0;
      g_rxIsWallpaper = false;
      g_rxDone = false;
    }
    portEXIT_CRITICAL(&g_mux);

    if (buf && total > 0) {
      if (isWp) {
        if (g_wpCb) g_wpCb(buf, total);
      } else if (g_textCb) {
        // Pass raw UTF-8; doc_layout.cpp performs Vietnamese normalization once
        String md((const char*)buf, total);
        g_textCb(String(titleBuf), md, save);
      }
    }
    if (buf) free(buf);
  }
}

bool consumeLiveStatus(String& out) {
  if (!g_statusMsgReady) return false;
  char msg[161];
  portENTER_CRITICAL(&g_mux);
  if (!g_statusMsgReady) {
    portEXIT_CRITICAL(&g_mux);
    return false;
  }
  memcpy(msg, g_rxStatusBuf, sizeof(msg));
  g_statusMsgReady = false;
  portEXIT_CRITICAL(&g_mux);
  if (!msg[0]) return false;
  out = FontMgr::normalizeVietnameseUtf8(String(msg));
  return out.length() > 0;
}

void clearLiveStatus() {
  portENTER_CRITICAL(&g_mux);
  g_statusMsgReady = false;
  g_rxStatusBuf[0] = '\0';
  portEXIT_CRITICAL(&g_mux);
}

bool beginVoiceStream(uint32_t sampleRate) {
  if (!g_connected || !g_txChar) return false;
  uint16_t mtu = 23;
  if (g_server) {
    mtu = g_server->getPeerMTU(g_server->getConnId());
  }
  size_t payload = (mtu > 23) ? (size_t)(mtu - 4) : 20;
  g_streamChunkMax = std::clamp<size_t>(payload > 1 ? payload - 1 : 19, 19, TX_CHUNK_BYTES);
  g_streamPred = 0;
  g_streamIdx = 0;
  g_streamTotalBytes = 0;
  g_streamGain = 2.0f;
  g_streaming = true;

  // [0x10, 0(u32 LE = live stream), sampleRate(u32 LE), 0(u16 LE)]
  uint8_t hdr[11];
  hdr[0] = 0x10;
  writeLE32(hdr + 1, 0);
  writeLE32(hdr + 5, sampleRate);
  writeLE16(hdr + 9, 0);
  g_txChar->setValue(hdr, sizeof(hdr));
  g_txChar->notify();
  delay(15);
  return true;
}

bool sendVoicePcmChunk(const int16_t* pcm, size_t sampleCount) {
  if (!g_streaming || !g_connected || !g_txChar || !pcm || sampleCount < 2) return false;

  size_t adpcmLen = (sampleCount + 1) / 2;
  uint8_t stackBuf[512];
  uint8_t* adpcm = (adpcmLen <= sizeof(stackBuf)) ? stackBuf : (uint8_t*)malloc(adpcmLen);
  if (!adpcm) return false;

  // Smooth real-time AGC (target RMS ~4000, gain 1.0..6.0x) with soft limiting
  int64_t sumSq = 0;
  for (size_t i = 0; i < sampleCount; i++) {
    int32_t v = pcm[i];
    sumSq += (int64_t)v * v;
  }
  float rms = sqrtf((float)sumSq / (float)sampleCount);
  if (rms > 80.0f) {
    float desired = 4000.0f / rms;
    desired = std::clamp<float>(desired, 1.0f, 6.0f);
    g_streamGain = g_streamGain * 0.65f + desired * 0.35f;
  }
  const float gain = g_streamGain;

  for (size_t i = 0; i < sampleCount; i += 2) {
    int32_t s0 = (int32_t)((float)pcm[i] * gain);
    if (s0 > 31500) s0 = 31500 + (s0 - 31500) / 4;
    if (s0 < -31500) s0 = -31500 + (s0 + 31500) / 4;
    s0 = std::clamp<int32_t>(s0, -32768, 32767);
    int32_t s1 = (i + 1 < sampleCount) ? (int32_t)((float)pcm[i + 1] * gain) : 0;
    if (s1 > 31500) s1 = 31500 + (s1 - 31500) / 4;
    if (s1 < -31500) s1 = -31500 + (s1 + 31500) / 4;
    s1 = std::clamp<int32_t>(s1, -32768, 32767);
    uint8_t n0 = encodeImaNibble((int16_t)s0, g_streamPred, g_streamIdx);
    uint8_t n1 = encodeImaNibble((int16_t)s1, g_streamPred, g_streamIdx);
    adpcm[i / 2] = (uint8_t)((n0 & 0x0F) | ((n1 & 0x0F) << 4));
  }

  uint8_t pkt[1 + TX_CHUNK_BYTES];
  pkt[0] = 0x11;
  size_t sent = 0;
  while (sent < adpcmLen && g_connected) {
    size_t n = std::min<size_t>(g_streamChunkMax, adpcmLen - sent);
    memcpy(pkt + 1, adpcm + sent, n);
    g_txChar->setValue(pkt, 1 + n);
    g_txChar->notify();
    sent += n;
    g_streamTotalBytes += (uint32_t)n;
    if (sent < adpcmLen) delay(3);
  }

  if (adpcm != stackBuf) free(adpcm);
  return g_connected;
}

bool endVoiceStream(uint32_t durationMs) {
  if (!g_streaming) return false;
  g_streaming = false;
  if (!g_connected || !g_txChar) return false;

  // 9-byte end packet: [0x12, totalBytes(u32 LE), durationMs(u32 LE)]
  uint8_t endPkt[9];
  endPkt[0] = 0x12;
  writeLE32(endPkt + 1, g_streamTotalBytes);
  writeLE32(endPkt + 5, durationMs);
  g_txChar->setValue(endPkt, sizeof(endPkt));
  g_txChar->notify();
  delay(15);
  return true;
}

void cancelVoiceStream() {
  if (!g_streaming) return;
  g_streaming = false;
  if (g_connected && g_txChar) {
    uint8_t pkt[1] = { 0x14 };
    g_txChar->setValue(pkt, sizeof(pkt));
    g_txChar->notify();
    delay(10);
  }
}

bool sendPcmAsAdpcm(const int16_t* pcm, size_t sampleCount, uint32_t sampleRate,
                    M5Canvas& canvas, const ThemeColors& theme) {
  if (!g_connected || !g_txChar || !pcm || sampleCount < 2) return false;

  // Encode 16-bit PCM -> 4-bit IMA-ADPCM (2 samples per byte, low nibble first)
  size_t adpcmLen = (sampleCount + 1) / 2;
  uint8_t* adpcm = (uint8_t*)ps_malloc(adpcmLen);
  if (!adpcm) return false;

  int32_t pred = 0;
  int idx = 0;
  for (size_t i = 0; i < sampleCount; i += 2) {
    uint8_t n0 = encodeImaNibble(pcm[i], pred, idx);
    uint8_t n1 = (i + 1 < sampleCount) ? encodeImaNibble(pcm[i + 1], pred, idx) : 0;
    adpcm[i / 2] = (uint8_t)((n0 & 0x0F) | ((n1 & 0x0F) << 4));
  }

  uint32_t durMs = (uint32_t)((sampleCount * 1000ULL) / sampleRate);

  // [0x10, totalAdpcmBytes(u32 LE), sampleRate(u32 LE), durationMs(u16 LE)]
  uint8_t hdr[11];
  hdr[0] = 0x10;
  writeLE32(hdr + 1, (uint32_t)adpcmLen);
  writeLE32(hdr + 5, sampleRate);
  writeLE16(hdr + 9, (uint16_t)std::min<uint32_t>(65535U, durMs));
  g_txChar->setValue(hdr, sizeof(hdr));
  g_txChar->notify();
  delay(20);

  uint16_t mtu = g_server ? g_server->getPeerMTU(g_server->getConnId()) : 23;
  size_t maxChunk = std::clamp<size_t>((mtu > 23 ? (size_t)(mtu - 5) : 19), 19, TX_CHUNK_BYTES);
  uint8_t pkt[1 + TX_CHUNK_BYTES];
  pkt[0] = 0x11;
  size_t sent = 0;
  int lastPct = -1;
  while (sent < adpcmLen && g_connected) {
    size_t n = std::min<size_t>(maxChunk, adpcmLen - sent);
    memcpy(pkt + 1, adpcm + sent, n);
    g_txChar->setValue(pkt, 1 + n);
    g_txChar->notify();
    sent += n;

    int pct = (int)(sent * 100 / adpcmLen);
    if (pct >= lastPct + 10 || sent == adpcmLen) {
      lastPct = pct;
      drawProgressUi(canvas, theme, "GỬI ÂM THANH", "Đang truyền BLE...", pct);
    }
    delay(10);
  }

  free(adpcm);
  if (!g_connected) return false;

  uint8_t endPkt[9];
  endPkt[0] = 0x12;
  writeLE32(endPkt + 1, (uint32_t)adpcmLen);
  writeLE32(endPkt + 5, durMs);
  g_txChar->setValue(endPkt, sizeof(endPkt));
  g_txChar->notify();
  delay(15);
  return true;
}

} // namespace BleLink
