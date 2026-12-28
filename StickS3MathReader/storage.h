#pragma once
#include <Arduino.h>
#include <vector>
#include "types.h"

struct DocInfo {
  String name;
  size_t sizeBytes = 0;
};

namespace Storage {

bool init();
void seedDefaultsIfEmpty();

std::vector<DocInfo> listDocs();
bool readDoc(const String& name, String& outContent);
bool writeDoc(const String& name, const String& content);
bool deleteDoc(const String& name);
bool docExists(const String& name);

bool hasWallpaper();
bool saveWallpaper(const uint8_t* data, size_t len);
bool loadWallpaper(std::vector<uint8_t>& out);
bool deleteWallpaper();

size_t totalBytes();
size_t usedBytes();

void loadSettings(AppSettings& s);
void saveSettings(const AppSettings& s);

void loadPhoneConfig(PhoneLinkConfig& c);
void savePhoneConfig(const PhoneLinkConfig& c);
String nextSavedDocName();

// Sanitize filename to safe /docs/<name>.md format
String sanitizeName(const String& raw);

// ---- Real time (RX8130 hardware RTC) & 24h document expiry ----
// True once the RTC holds a phone-synced UTC time (survives reboot while RTC is powered).
bool isTimeSynced();
// UTC Unix seconds; returns 0 if unsynced.
int64_t currentEpoch();
// Local Unix seconds (currentEpoch() + tzOffsetMin * 60); returns 0 if unsynced.
int64_t localEpoch(int16_t tzOffsetMin);
// Validates epochSec >= 1700000000, writes RX8130 + settimeofday, backfills epoch==0 meta entries.
bool syncRtcTime(int64_t epochSec, int16_t tzOffsetMin);
// Deletes every doc in /docs older than maxAgeSec (synced epoch, or raw RTC seconds when offline).
// Untracked docs get timestamped on first scan. Returns number of docs deleted.
int purgeExpiredDocs(uint32_t maxAgeSec = 86400);

} // namespace Storage
