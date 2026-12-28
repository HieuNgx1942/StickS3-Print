#pragma once
#include <Arduino.h>
#include <vector>
#include "types.h"

struct DocInfo {
  String name;
  size_t sizeBytes = 0;
};

namespace Storage {

constexpr size_t MAX_DOC_BYTES = 400 * 1024; // 400 KB per essay (layout lives in 8 MB PSRAM!)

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

// ---- 24h document expiry (lightweight uptime-age tracker, zero RTC overhead) ----
// Adds deltaSec to every tracked doc age and deletes docs with ageSec >= maxAgeSec.
// Untracked docs start at ageSec = 0. Returns number of docs deleted.
int advanceDocAgesAndPurge(uint32_t deltaSec, uint32_t maxAgeSec = 86400);
// Convenience wrapper equivalent to advanceDocAgesAndPurge(0, maxAgeSec).
int purgeExpiredDocs(uint32_t maxAgeSec = 86400);

} // namespace Storage
