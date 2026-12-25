#pragma once
#include <Arduino.h>
#include <M5Unified.h>
#include <functional>
#include "types.h"

enum LinkMode : uint8_t {
  LINK_OFF = 0,
  LINK_HOTSPOT,
  LINK_AP,
};

namespace WebPortal {

using OpenDocCallback      = std::function<void(const String& docName)>;
using DisplayCallback      = std::function<void(const String& title, const String& markdown, bool saveToFlash)>;
using RemoteRecordCallback = std::function<void()>;

void setOpenDocCallback(OpenDocCallback cb);
void setDisplayCallback(DisplayCallback cb);
void setRemoteRecordCallback(RemoteRecordCallback cb);

// Mode 1: Connect StickS3 to phone's 2.4GHz Hotspot (mDNS: http://sticks3.local)
bool startHotspotLink(const PhoneLinkConfig& cfg, M5Canvas& canvas, const ThemeColors& theme);

// Mode 2: Start fallback AP M5StickS3-Reader (192.168.4.1) for setup or offline editing
bool startApSetup();

void stop();
bool isRunning();
LinkMode getMode();
void tick();
uint32_t idleMs();
void touchActivity();

const char* apSSID();
const char* apPass();
String currentIP();
String mdnsUrl();

} // namespace WebPortal
