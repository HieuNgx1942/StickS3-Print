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

} // namespace Storage
