#include "serial_proto.h"
#include "storage.h"
#include "font_manager.h"

namespace SerialProto {

static OpenDocCallback g_openCb = nullptr;
static DisplayCallback g_displayCb = nullptr;
static FixCallback g_fixCb = nullptr;
static String g_lineBuf;
static bool g_receivingRaw = false;
static bool g_rawIsDisplay = false;
static String g_putName;
static size_t g_putRemaining = 0;
static String g_putData;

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

  if (line.equalsIgnoreCase("LIST")) {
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
    if (byteLen <= 0 || byteLen > 400000) {
      Serial.println("ERR BAD_LEN");
      return;
    }
    g_rawIsDisplay = isDisp;
    g_putName = isDisp ? rawName : Storage::sanitizeName(rawName);
    g_putRemaining = (size_t)byteLen;
    g_putData = "";
    g_putData.reserve(g_putRemaining + 1);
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
  while (Serial.available()) {
    if (g_receivingRaw) {
      uint8_t buf[128];
      size_t want = std::min<size_t>(sizeof(buf), g_putRemaining);
      size_t got = Serial.readBytes((char*)buf, want);
      if (got > 0) {
        g_putData.concat((const char*)buf, (unsigned int)got);
        g_putRemaining -= got;
      }
      if (g_putRemaining == 0) {
        g_receivingRaw = false;
        String norm = FontMgr::normalizeVietnameseUtf8(g_putData);
        if (g_rawIsDisplay) {
          if (g_displayCb) g_displayCb(g_putName, norm);
          Serial.printf("OK DISPLAY %s %lu\n", g_putName.c_str(), (unsigned long)norm.length());
        } else if (Storage::writeDoc(g_putName, norm)) {
          if (g_openCb) g_openCb(g_putName);
          Serial.printf("OK PUT %s %lu\n", g_putName.c_str(), (unsigned long)norm.length());
        } else {
          Serial.println("ERR WRITE_FAIL");
        }
        g_putData = "";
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
