#include "storage.h"
#include <M5Unified.h>
#include <LittleFS.h>
#include <Preferences.h>
#include <algorithm>

namespace Storage {

static const char* DOCS_DIR = "/docs";
static const char* TMP_PATH = "/docs/.tmp_write";
static const char* WP_PATH  = "/wallpaper.jpg";
static const char* WP_TMP   = "/wallpaper.tmp";
static constexpr size_t MAX_WP_BYTES = 96 * 1024;
static const char* PREFS_NS      = "s3reader";
static const char* LINK_PREFS_NS = "s3link";
static constexpr size_t MAX_DOC_BYTES  = 400 * 1024; // 400 KB per essay (layout lives in 8 MB PSRAM!)
static constexpr size_t MIN_FREE_BYTES = 128 * 1024; // Keep headroom to prevent FS wear/corruption

static bool g_fsReady = false;
static bool g_hasCachedCfg = false;
static AppSettings g_lastSaved;
static bool g_hasCachedLink = false;
static PhoneLinkConfig g_lastSavedLink;

static String docPath(const String& name) {
  return String(DOCS_DIR) + "/" + name;
}

String sanitizeName(const String& raw) {
  String s = raw;
  s.trim();
  // Remove directory traversal and unsafe characters
  int slash = s.lastIndexOf('/');
  if (slash >= 0) s = s.substring(slash + 1);
  slash = s.lastIndexOf('\\');
  if (slash >= 0) s = s.substring(slash + 1);

  String clean;
  for (size_t i = 0; i < s.length(); i++) {
    char c = s[i];
    if (isalnum((unsigned char)c) || c == '_' || c == '-' || c == '.') {
      clean += c;
    } else if (c == ' ') {
      clean += '_';
    }
  }
  while (clean.startsWith(".")) clean = clean.substring(1);
  if (clean.length() == 0) clean = "tai_lieu.md";
  if (!clean.endsWith(".md") && !clean.endsWith(".txt")) {
    clean += ".md";
  }
  if (clean.length() > 48) {
    clean = clean.substring(0, 45) + ".md";
  }
  return clean;
}

bool init() {
  if (g_fsReady) return true;
  if (!LittleFS.begin(true)) {
    return false;
  }
  if (!LittleFS.exists(DOCS_DIR)) {
    LittleFS.mkdir(DOCS_DIR);
  }
  g_fsReady = true;
  return true;
}

std::vector<DocInfo> listDocs() {
  std::vector<DocInfo> list;
  if (!g_fsReady) return list;
  File dir = LittleFS.open(DOCS_DIR);
  if (!dir || !dir.isDirectory()) return list;

  File entry = dir.openNextFile();
  while (entry) {
    if (!entry.isDirectory()) {
      String fname = entry.name();
      int slash = fname.lastIndexOf('/');
      if (slash >= 0) fname = fname.substring(slash + 1);
      if (fname.length() > 0 && !fname.startsWith(".")) {
        DocInfo info;
        info.name = fname;
        info.sizeBytes = entry.size();
        list.push_back(std::move(info));
      }
    }
    entry.close();
    entry = dir.openNextFile();
  }
  dir.close();

  std::sort(list.begin(), list.end(), [](const DocInfo& a, const DocInfo& b) {
    return a.name.compareTo(b.name) < 0;
  });
  return list;
}

bool docExists(const String& name) {
  if (!g_fsReady) return false;
  return LittleFS.exists(docPath(name));
}

bool readDoc(const String& name, String& outContent) {
  outContent = "";
  if (!g_fsReady) return false;
  File f = LittleFS.open(docPath(name), "r");
  if (!f) return false;
  size_t sz = f.size();
  outContent.reserve(sz + 1);
  char buf[256];
  while (f.available()) {
    size_t n = f.readBytes(buf, sizeof(buf) - 1);
    buf[n] = '\0';
    outContent += buf;
  }
  f.close();
  return true;
}

bool writeDoc(const String& name, const String& content) {
  if (!g_fsReady) return false;
  if (content.length() > MAX_DOC_BYTES) return false;

  // Avoid brownout mid-Flash-erase on critically low battery
  int bat = M5.Power.getBatteryLevel();
  bool charging = (M5.Power.isCharging() == m5::Power_Class::is_charging);
  if (bat >= 0 && bat < 8 && !charging) {
    return false;
  }

  String safe = sanitizeName(name);
  String target = docPath(safe);

  // Skip Flash write entirely if existing content is byte-for-byte identical (reduces ROM wear)
  size_t existingSz = 0;
  if (LittleFS.exists(target)) {
    String existing;
    if (readDoc(safe, existing)) {
      existingSz = existing.length();
      if (existing == content) return true;
    }
  }

  // Keep minimum free LittleFS headroom to prevent heavy wear leveling amplification
  size_t freeBytes = (totalBytes() > usedBytes()) ? (totalBytes() - usedBytes()) : 0;
  size_t effectiveFree = freeBytes + existingSz;
  if (effectiveFree < content.length() + MIN_FREE_BYTES) {
    return false;
  }

  // Atomic write via temp file at 160 MHz for fast, glitch-free LittleFS commits
  uint32_t prevMhz = getCpuFrequencyMhz();
  if (prevMhz < 160) setCpuFrequencyMhz(160);
  if (LittleFS.exists(TMP_PATH)) {
    LittleFS.remove(TMP_PATH);
  }
  File f = LittleFS.open(TMP_PATH, "w");
  if (!f) {
    if (prevMhz < 160) setCpuFrequencyMhz(prevMhz);
    return false;
  }
  size_t written = f.print(content);
  f.flush();
  f.close();
  bool ok = false;
  if (written == content.length()) {
    if (LittleFS.exists(target)) {
      LittleFS.remove(target);
    }
    ok = LittleFS.rename(TMP_PATH, target);
  }
  if (!ok) LittleFS.remove(TMP_PATH);
  yield();
  if (prevMhz < 160) setCpuFrequencyMhz(prevMhz);
  return ok;
}

bool deleteDoc(const String& name) {
  if (!g_fsReady) return false;
  String safe = sanitizeName(name);
  if (!LittleFS.exists(docPath(safe))) return false;
  return LittleFS.remove(docPath(safe));
}

bool hasWallpaper() {
  return g_fsReady && LittleFS.exists(WP_PATH);
}

bool saveWallpaper(const uint8_t* data, size_t len) {
  if (!g_fsReady || !data || len < 4 || len > MAX_WP_BYTES) return false;
  // Require valid JPEG SOI marker (0xFF 0xD8)
  if (data[0] != 0xFF || data[1] != 0xD8) return false;
  int bat = M5.Power.getBatteryLevel();
  bool charging = (M5.Power.isCharging() == m5::Power_Class::is_charging);
  if (bat >= 0 && bat < 8 && !charging) return false;

  size_t existingSz = 0;
  if (LittleFS.exists(WP_PATH)) {
    File ef = LittleFS.open(WP_PATH, "r");
    if (ef) { existingSz = ef.size(); ef.close(); }
  }
  size_t freeBytes = (totalBytes() > usedBytes()) ? (totalBytes() - usedBytes()) : 0;
  if (freeBytes + existingSz < len + MIN_FREE_BYTES) return false;

  uint32_t prevMhz = getCpuFrequencyMhz();
  if (prevMhz < 160) setCpuFrequencyMhz(160);
  if (LittleFS.exists(WP_TMP)) LittleFS.remove(WP_TMP);
  File f = LittleFS.open(WP_TMP, "w");
  if (!f) {
    if (prevMhz < 160) setCpuFrequencyMhz(prevMhz);
    return false;
  }
  size_t written = f.write(data, len);
  f.flush();
  f.close();
  bool ok = false;
  if (written == len) {
    if (LittleFS.exists(WP_PATH)) LittleFS.remove(WP_PATH);
    ok = LittleFS.rename(WP_TMP, WP_PATH);
  }
  if (!ok) LittleFS.remove(WP_TMP);
  yield();
  if (prevMhz < 160) setCpuFrequencyMhz(prevMhz);
  return ok;
}

bool loadWallpaper(std::vector<uint8_t>& out) {
  out.clear();
  if (!g_fsReady || !LittleFS.exists(WP_PATH)) return false;
  File f = LittleFS.open(WP_PATH, "r");
  if (!f) return false;
  size_t sz = f.size();
  if (sz == 0 || sz > MAX_WP_BYTES) { f.close(); return false; }
  out.resize(sz);
  size_t got = f.read(out.data(), sz);
  f.close();
  if (got != sz) { out.clear(); return false; }
  return true;
}

bool deleteWallpaper() {
  if (!g_fsReady) return false;
  if (!LittleFS.exists(WP_PATH)) return true;
  return LittleFS.remove(WP_PATH);
}

size_t totalBytes() {
  return g_fsReady ? LittleFS.totalBytes() : 0;
}

size_t usedBytes() {
  return g_fsReady ? LittleFS.usedBytes() : 0;
}

void loadSettings(AppSettings& s) {
  Preferences p;
  if (!p.begin(PREFS_NS, true)) return;
  s.fontPreset    = p.getUChar("font", FONT_NORMAL);
  s.rotation      = p.getUChar("rot", 1);
  s.theme         = p.getUChar("theme", THEME_DARK);
  s.brightnessIdx = p.getUChar("bri", 3);
  s.showStatusBar = p.getBool("bar", true);
  s.showPet       = p.getBool("pet", true);
  s.lastDoc       = p.getString("doc", "");
  s.lastScrollY   = p.getInt("sy", 0);
  p.end();
  if (s.fontPreset > FONT_LARGE) s.fontPreset = FONT_NORMAL;
  if (s.theme > THEME_BLUE) s.theme = THEME_DARK;
  if (s.brightnessIdx > 9) s.brightnessIdx = 3;
  if (s.rotation != 0 && s.rotation != 1 && s.rotation != 3) s.rotation = 1;
  g_lastSaved = s;
  g_hasCachedCfg = true;
}

void saveSettings(const AppSettings& s) {
  // Diff-only NVS writes: do not open NVS RW if nothing changed (minimizes Flash wear)
  if (g_hasCachedCfg &&
      s.fontPreset    == g_lastSaved.fontPreset &&
      s.rotation      == g_lastSaved.rotation &&
      s.theme         == g_lastSaved.theme &&
      s.brightnessIdx == g_lastSaved.brightnessIdx &&
      s.showStatusBar == g_lastSaved.showStatusBar &&
      s.showPet       == g_lastSaved.showPet &&
      s.lastDoc       == g_lastSaved.lastDoc &&
      s.lastScrollY   == g_lastSaved.lastScrollY) {
    return;
  }

  Preferences p;
  if (!p.begin(PREFS_NS, false)) return;
  if (!g_hasCachedCfg || s.fontPreset    != g_lastSaved.fontPreset)    p.putUChar("font", s.fontPreset);
  if (!g_hasCachedCfg || s.rotation      != g_lastSaved.rotation)      p.putUChar("rot", s.rotation);
  if (!g_hasCachedCfg || s.theme         != g_lastSaved.theme)         p.putUChar("theme", s.theme);
  if (!g_hasCachedCfg || s.brightnessIdx != g_lastSaved.brightnessIdx) p.putUChar("bri", s.brightnessIdx);
  if (!g_hasCachedCfg || s.showStatusBar != g_lastSaved.showStatusBar) p.putBool("bar", s.showStatusBar);
  if (!g_hasCachedCfg || s.showPet       != g_lastSaved.showPet)       p.putBool("pet", s.showPet);
  if (!g_hasCachedCfg || s.lastDoc       != g_lastSaved.lastDoc)       p.putString("doc", s.lastDoc);
  if (!g_hasCachedCfg || s.lastScrollY   != g_lastSaved.lastScrollY)   p.putInt("sy", s.lastScrollY);
  p.end();

  g_lastSaved = s;
  g_hasCachedCfg = true;
}

void loadPhoneConfig(PhoneLinkConfig& c) {
  Preferences p;
  if (!p.begin(LINK_PREFS_NS, true)) return;
  c.hotspotSsid = p.getString("ssid", "");
  c.hotspotPass = p.getString("pass", "");
  p.end();
  c.hotspotSsid.trim();
  g_lastSavedLink = c;
  g_hasCachedLink = true;
}

void savePhoneConfig(const PhoneLinkConfig& c) {
  PhoneLinkConfig clean = c;
  clean.hotspotSsid.trim();
  if (g_hasCachedLink &&
      clean.hotspotSsid == g_lastSavedLink.hotspotSsid &&
      clean.hotspotPass == g_lastSavedLink.hotspotPass) {
    return;
  }
  Preferences p;
  if (!p.begin(LINK_PREFS_NS, false)) return;
  if (!g_hasCachedLink || clean.hotspotSsid != g_lastSavedLink.hotspotSsid) p.putString("ssid", clean.hotspotSsid);
  if (!g_hasCachedLink || clean.hotspotPass != g_lastSavedLink.hotspotPass) p.putString("pass", clean.hotspotPass);
  p.end();
  g_lastSavedLink = clean;
  g_hasCachedLink = true;
}

String nextSavedDocName() {
  char buf[24];
  for (int i = 1; i <= 999; i++) {
    snprintf(buf, sizeof(buf), "Note_%02d.md", i);
    if (!docExists(buf)) return String(buf);
  }
  return "Note_999.md";
}

void seedDefaultsIfEmpty() {
  // Intentionally empty: user manages all files manually, deleted files stay deleted.
}

} // namespace Storage
