#include "serial_proto.h"
#include "storage.h"
#include <esp_heap_caps.h>
#include <stdlib.h>
#include <algorithm>

namespace SerialProto {

static OpenDocCallback g_openCb = nullptr;
static DisplayCallback g_displayCb = nullptr;
static FixCallback g_fixCb = nullptr;
static WallpaperCallback g_wpCb = nullptr;
static SimpleCallback g_clearWpCb = nullptr;
static TimeSyncCallback g_timeSyncCb = nullptr;
static String g_lineBuf;
static bool g_receivingRaw = false;
static uint8_t g_rawMode = 0; // 0=PUT, 1=DISPLAY, 2=WALLPAPER
static String g_putName;
static size_t g_putExpected = 0;
static size_t g_putGot = 0;
static uint8_t* g_putBuf = nullptr;
static uint32_t g_lastRawMs = 0;

static constexpr uint32_t RAW_TIMEOUT_MS   = 10000;
static constexpr size_t   MAX_RAW_BYTES    = 400000;
static constexpr size_t   MAX_WP_BYTES     = 96000;
static constexpr int64_t  MIN_SYNCED_EPOCH = 1700000000LL;
static constexpr int64_t  MAX_VALID_EPOCH  = 4102444800LL;

static bool parseStrictInt64(const String& s, int64_t& out) {
  if (s.length() == 0) return false;
  const char* p = s.c_str();
  char* endPtr = nullptr;
  int64_t v = strtoll(p, &endPtr, 10);
  if (!endPtr || endPtr == p || *endPtr != '\0') return false;
  out = v;
  return true;
}

static void abortRaw() {
  if (g_putBuf) {
    free(g_putBuf);
    g_putBuf = nullptr;
  }
  g_receivingRaw = false;
  g_putExpected = 0;
  g_putGot = 0;
  g_putName = "";
}

void init(OpenDocCallback openCb, DisplayCallback displayCb, FixCallback fixCb) {
  g_openCb = std::move(openCb);
  g_displayCb = std::move(displayCb);
  g_fixCb = std::move(fixCb);
  g_lineBuf.reserve(128);
}

void setWallpaperCallbacks(WallpaperCallback wpCb, SimpleCallback clearWpCb) {
  g_wpCb = std::move(wpCb);
  g_clearWpCb = std::move(clearWpCb);
}

void setTimeSyncCallback(TimeSyncCallback cb) {
  g_timeSyncCb = std::move(cb);
}

static void handleCommand(const String& cmdLine) {
  String line = cmdLine;
  line.trim();
  if (line.length() == 0) return;

  if (line.equalsIgnoreCase("PING")) {
    Serial.println("PONG M5StickS3-PhoneClient");
    return;
  }

  if (line.equalsIgnoreCase("FIX_SOFT")) {
    if (g_fixCb) g_fixCb(0);
    Serial.println("OK FIX_SOFT");
    return;
  }

  if (line.equalsIgnoreCase("FIX_DEEP")) {
    if (g_fixCb) g_fixCb(1);
    Serial.println("OK FIX_DEEP");
    return;
  }

  if (line.equalsIgnoreCase("CLEAR_USER")) {
    auto docs = Storage::listDocs();
    int removed = 0;
    for (const auto& d : docs) {
      if (Storage::deleteDoc(d.name)) removed++;
    }
    if (g_openCb) g_openCb("");
    Serial.printf("OK CLEAR_USER %d\n", removed);
    return;
  }

  if (line.equalsIgnoreCase("LIST")) {
    Serial.printf("USED %lu %lu\n", (unsigned long)Storage::usedBytes(), (unsigned long)Storage::totalBytes());
    auto docs = Storage::listDocs();
    for (const auto& d : docs) {
      Serial.printf("DOC %s %lu\n", d.name.c_str(), (unsigned long)d.sizeBytes);
    }
    Serial.println("END");
    return;
  }

  if (line.startsWith("OPEN ") || line.startsWith("open ")) {
    String name = Storage::sanitizeName(line.substring(5));
    if (Storage::docExists(name)) {
      if (g_openCb) g_openCb(name);
      Serial.printf("OK OPEN %s\n", name.c_str());
    } else {
      Serial.println("ERR NOT_FOUND");
    }
    return;
  }

  if (line.startsWith("DEL ") || line.startsWith("del ")) {
    String name = Storage::sanitizeName(line.substring(4));
    if (Storage::deleteDoc(name)) {
      Serial.printf("OK DEL %s\n", name.c_str());
    } else {
      Serial.println("ERR NOT_FOUND");
    }
    return;
  }

  if (line.equalsIgnoreCase("CLEAR_WP")) {
    Storage::deleteWallpaper();
    if (g_clearWpCb) g_clearWpCb();
    Serial.println("OK CLEAR_WP");
    return;
  }

  if (line.equalsIgnoreCase("PET") || line.startsWith("PET ") || line.startsWith("pet ")) {
    Serial.println("OK PET 0");
    return;
  }

  if (line.startsWith("TIME ") || line.startsWith("time ")) {
    String rest = line.substring(5);
    rest.trim();
    int sp = rest.indexOf(' ');
    int64_t epochSec = 0;
    int16_t tzMin = 420;
    if (sp > 0) {
      String epStr = rest.substring(0, sp);
      epStr.trim();
      String tzStr = rest.substring(sp + 1);
      tzStr.trim();
      if (!parseStrictInt64(epStr, epochSec)) {
        Serial.println("ERR BAD_TIME");
        return;
      }
      if (tzStr.length() > 0) {
        int64_t tzParsed = 420;
        if (!parseStrictInt64(tzStr, tzParsed) || tzParsed < -720 || tzParsed > 840) {
          Serial.println("ERR BAD_TZ");
          return;
        }
        tzMin = (int16_t)tzParsed;
      }
    } else {
      if (!parseStrictInt64(rest, epochSec)) {
        Serial.println("ERR BAD_TIME");
        return;
      }
      AppSettings s;
      Storage::loadSettings(s);
      tzMin = s.tzOffsetMin;
    }
    if (epochSec < MIN_SYNCED_EPOCH || epochSec >= MAX_VALID_EPOCH) {
      Serial.println("ERR BAD_TIME");
      return;
    }
    if (g_timeSyncCb) {
      g_timeSyncCb(epochSec, tzMin);
    } else if (!Storage::syncRtcTime(epochSec, tzMin)) {
      Serial.println("ERR TIME_FAIL");
      return;
    }
    Serial.printf("OK TIME %lld\n", (long long)epochSec);
    return;
  }

  if (line.equalsIgnoreCase("HEAP")) {
    size_t intFree    = heap_caps_get_free_size(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT);
    size_t intLargest = heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT);
    size_t dmaFree    = heap_caps_get_free_size(MALLOC_CAP_DMA);
    size_t dmaLargest = heap_caps_get_largest_free_block(MALLOC_CAP_DMA);
    size_t psramFree  = heap_caps_get_free_size(MALLOC_CAP_SPIRAM);
    size_t docCount   = Storage::listDocs().size();
    int64_t rtcEpoch  = Storage::currentEpoch();
    Serial.printf("HEAP int_free=%lu int_largest=%lu dma_free=%lu dma_largest=%lu psram_free=%lu docs=%lu rtc=%lld\n",
                  (unsigned long)intFree,
                  (unsigned long)intLargest,
                  (unsigned long)dmaFree,
                  (unsigned long)dmaLargest,
                  (unsigned long)psramFree,
                  (unsigned long)docCount,
                  (long long)rtcEpoch);
    return;
  }

  if (line.equalsIgnoreCase("PURGE")) {
    int removed = Storage::purgeExpiredDocs(86400);
    Serial.printf("OK PURGE %d\n", removed);
    return;
  }

  if (line.startsWith("WALLPAPER ") || line.startsWith("wallpaper ")) {
    String lenStr = line.substring(10);
    lenStr.trim();
    int64_t byteLen = 0;
    if (!parseStrictInt64(lenStr, byteLen) || byteLen <= 0 || byteLen > (int64_t)MAX_WP_BYTES) {
      Serial.println("ERR BAD_LEN");
      return;
    }
    abortRaw();
    uint8_t* buf = (uint8_t*)heap_caps_malloc((size_t)byteLen + 1, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!buf) buf = (uint8_t*)malloc((size_t)byteLen + 1);
    if (!buf) {
      Serial.println("ERR OOM");
      return;
    }
    g_rawMode = 2;
    g_putName = "wallpaper.jpg";
    g_putBuf = buf;
    g_putExpected = (size_t)byteLen;
    g_putGot = 0;
    g_lastRawMs = millis();
    g_receivingRaw = true;
    Serial.println("READY");
    return;
  }

  if (line.startsWith("PUT ") || line.startsWith("put ") ||
      line.startsWith("DISPLAY ") || line.startsWith("display ")) {
    bool isDisp = (line.startsWith("DISPLAY ") || line.startsWith("display "));
    String rest = line.substring(isDisp ? 8 : 4);
    rest.trim();
    int sp = rest.lastIndexOf(' ');
    if (sp <= 0) {
      Serial.println("ERR USAGE: PUT|DISPLAY <name> <byteLen>");
      return;
    }
    String rawName = rest.substring(0, sp);
    String lenStr = rest.substring(sp + 1);
    lenStr.trim();
    int64_t byteLen = 0;
    if (!parseStrictInt64(lenStr, byteLen) || byteLen <= 0 || byteLen > (int64_t)MAX_RAW_BYTES) {
      Serial.println("ERR BAD_LEN");
      return;
    }
    abortRaw();
    uint8_t* buf = (uint8_t*)heap_caps_malloc((size_t)byteLen + 1, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!buf) buf = (uint8_t*)malloc((size_t)byteLen + 1);
    if (!buf) {
      Serial.println("ERR OOM");
      return;
    }
    g_rawMode = isDisp ? 1 : 0;
    g_putName = isDisp ? rawName : Storage::sanitizeName(rawName);
    g_putBuf = buf;
    g_putExpected = (size_t)byteLen;
    g_putGot = 0;
    g_lastRawMs = millis();
    g_receivingRaw = true;
    Serial.println("READY");
    return;
  }

  if (line.startsWith("SETWIFI ") || line.startsWith("setwifi ")) {
    String rest = line.substring(8);
    int sep = rest.indexOf('|');
    PhoneLinkConfig c;
    Storage::loadPhoneConfig(c);
    if (sep >= 0) {
      c.hotspotSsid = rest.substring(0, sep);
      c.hotspotPass = rest.substring(sep + 1);
    } else {
      c.hotspotSsid = rest;
      c.hotspotPass = "";
    }
    c.hotspotSsid.trim();
    Storage::savePhoneConfig(c);
    Serial.printf("OK SETWIFI %s\n", c.hotspotSsid.c_str());
    return;
  }

  if (line.equalsIgnoreCase("WIFICONFIG")) {
    PhoneLinkConfig c;
    Storage::loadPhoneConfig(c);
    Serial.printf("SSID=%s HASPASS=%d\n", c.hotspotSsid.c_str(), c.hotspotPass.length() > 0 ? 1 : 0);
    return;
  }

  Serial.println("ERR UNKNOWN_CMD");
}

void tick() {
  if (g_receivingRaw && (millis() - g_lastRawMs > RAW_TIMEOUT_MS)) {
    abortRaw();
    Serial.println("ERR TIMEOUT");
  }

  while (Serial.available()) {
    if (g_receivingRaw && g_putBuf) {
      size_t remain = g_putExpected - g_putGot;
      size_t avail = (size_t)Serial.available();
      if (avail == 0) break;
      size_t want = std::min<size_t>(256, std::min<size_t>(remain, avail));
      size_t got = Serial.readBytes((char*)(g_putBuf + g_putGot), want);
      if (got > 0) {
        g_putGot += got;
        g_lastRawMs = millis();
      }
      if (g_putGot >= g_putExpected) {
        g_putBuf[g_putExpected] = '\0';
        uint8_t mode = g_rawMode;
        if (mode == 2) {
          size_t len = g_putExpected;
          uint8_t* wpBuf = g_putBuf;
          g_putBuf = nullptr;
          abortRaw();
          if (Storage::saveWallpaper(wpBuf, len)) {
            if (g_wpCb) g_wpCb(wpBuf, len);
            Serial.printf("OK WALLPAPER %lu\n", (unsigned long)len);
          } else {
            Serial.println("ERR WP_WRITE_FAIL");
          }
          free(wpBuf);
        } else {
          // Pass raw UTF-8; doc_layout.cpp performs Vietnamese normalization once
          String raw((const char*)g_putBuf, g_putExpected);
          String name = g_putName;
          abortRaw();
          if (mode == 1) {
            if (g_displayCb) g_displayCb(name, raw);
            Serial.printf("OK DISPLAY %s %lu\n", name.c_str(), (unsigned long)raw.length());
          } else if (Storage::writeDoc(name, raw)) {
            if (g_openCb) g_openCb(name);
            Serial.printf("OK PUT %s %lu\n", name.c_str(), (unsigned long)raw.length());
          } else {
            Serial.println("ERR WRITE_FAIL");
          }
        }
      }
    } else {
      char ch = (char)Serial.read();
      if (ch == '\n') {
        handleCommand(g_lineBuf);
        g_lineBuf = "";
      } else if (ch != '\r') {
        if (g_lineBuf.length() < 256) g_lineBuf += ch;
      }
    }
  }
}

} // namespace SerialProto
