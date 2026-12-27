#include "serial_proto.h"
#include "storage.h"
#include "font_manager.h"
#include <esp_heap_caps.h>
#include <algorithm>

namespace SerialProto {

static OpenDocCallback g_openCb = nullptr;
static DisplayCallback g_displayCb = nullptr;
static FixCallback g_fixCb = nullptr;
static String g_lineBuf;
static bool g_receivingRaw = false;
static bool g_rawIsDisplay = false;
static String g_putName;
static size_t g_putExpected = 0;
static size_t g_putGot = 0;
static uint8_t* g_putBuf = nullptr;
static uint32_t g_lastRawMs = 0;

static constexpr uint32_t RAW_TIMEOUT_MS = 10000;
static constexpr size_t MAX_RAW_BYTES = 400000;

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
    long byteLen = rest.substring(sp + 1).toInt();
    if (byteLen <= 0 || (size_t)byteLen > MAX_RAW_BYTES) {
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
    g_rawIsDisplay = isDisp;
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
      size_t want = std::min<size_t>(256, remain);
      size_t got = Serial.readBytes((char*)(g_putBuf + g_putGot), want);
      if (got > 0) {
        g_putGot += got;
        g_lastRawMs = millis();
      }
      if (g_putGot >= g_putExpected) {
        g_putBuf[g_putExpected] = '\0';
        String norm = FontMgr::normalizeVietnameseUtf8(String((const char*)g_putBuf, g_putExpected));
        String name = g_putName;
        bool isDisp = g_rawIsDisplay;
        abortRaw();
        if (isDisp) {
          if (g_displayCb) g_displayCb(name, norm);
          Serial.printf("OK DISPLAY %s %lu\n", name.c_str(), (unsigned long)norm.length());
        } else if (Storage::writeDoc(name, norm)) {
          if (g_openCb) g_openCb(name);
          Serial.printf("OK PUT %s %lu\n", name.c_str(), (unsigned long)norm.length());
        } else {
          Serial.println("ERR WRITE_FAIL");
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
