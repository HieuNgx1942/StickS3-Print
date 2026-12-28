#include "storage.h"
#include <M5Unified.h>
#include <LittleFS.h>
#include <Preferences.h>
#include <algorithm>
#include <limits.h>

namespace Storage {

static const char* DOCS_DIR  = "/docs";
static const char* TMP_PATH  = "/docs/.tmp_write";
static const char* META_PATH = "/docs/.meta";
static const char* META_TMP  = "/docs/.meta.tmp";
static const char* WP_PATH   = "/wallpaper.jpg";
static const char* WP_TMP    = "/wallpaper.tmp";
static constexpr size_t   MAX_WP_BYTES     = 96 * 1024;
static const char*        PREFS_NS         = "s3reader";
static const char*        LINK_PREFS_NS    = "s3link";
static constexpr size_t   MAX_DOC_BYTES    = 400 * 1024; // 400 KB per essay (layout lives in 8 MB PSRAM!)
static constexpr size_t   MIN_FREE_BYTES   = 128 * 1024; // Keep headroom to prevent FS wear/corruption

struct DocMeta {
  String   name;
  uint32_t ageSec = 0;
};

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

static std::vector<DocMeta> loadMeta() {
  std::vector<DocMeta> out;
  if (!g_fsReady || !LittleFS.exists(META_PATH)) return out;
  File f = LittleFS.open(META_PATH, "r");
  if (!f) return out;

  char lineBuf[257];
  while (f.available()) {
    size_t len = 0;
    bool overflow = false;
    while (f.available()) {
      int ch = f.read();
      if (ch < 0 || ch == '\n') break;
      if (ch == '\r') continue;
      if (len < sizeof(lineBuf) - 1) {
        lineBuf[len++] = (char)ch;
      } else {
        overflow = true;
      }
    }
    if (overflow || len == 0) continue;
    lineBuf[len] = '\0';

    char* t1 = strchr(lineBuf, '\t');
    if (!t1 || t1 == lineBuf) continue;
    *t1 = '\0';
    const char* namePtr = lineBuf;
    if (namePtr[0] == '.' || namePtr[0] == '\0') continue;

    char* f1 = t1 + 1;
    // Accept only simple <name>\t<ageSec>; ignore trailing legacy columns cleanly
    char* t2 = strchr(f1, '\t');
    if (t2) *t2 = '\0';

    char* end1 = nullptr;
    unsigned long long ageVal = strtoull(f1, &end1, 10);
    if (!end1 || end1 == f1 || *end1 != '\0') continue;
    // Ignore legacy epoch timestamps written by v3.6 (>= 1e9) by resetting age to 0
    uint32_t age = (ageVal >= 100000000ULL) ? 0U : (uint32_t)std::min<unsigned long long>(ageVal, UINT32_MAX);

    DocMeta m;
    m.name = String(namePtr);
    m.ageSec = age;
    out.push_back(std::move(m));
  }
  f.close();
  return out;
}

static bool atomicReplace(const char* tmpPath, const char* dstPath) {
  if (LittleFS.rename(tmpPath, dstPath)) return true;
  // Fallback for FS wrappers that reject overwrite-in-place
  if (LittleFS.exists(dstPath)) LittleFS.remove(dstPath);
  return LittleFS.rename(tmpPath, dstPath);
}

static bool saveMeta(const std::vector<DocMeta>& meta) {
  if (!g_fsReady) return false;
  if (meta.empty()) {
    if (LittleFS.exists(META_TMP)) LittleFS.remove(META_TMP);
    if (LittleFS.exists(META_PATH)) return LittleFS.remove(META_PATH);
    return true;
  }
  String payload;
  payload.reserve(meta.size() * 48 + 16);
  char row[128];
  for (const auto& m : meta) {
    int n = snprintf(row, sizeof(row), "%s\t%lu\n",
                     m.name.c_str(), (unsigned long)m.ageSec);
    if (n <= 0 || (size_t)n >= sizeof(row)) continue;
    payload.concat(row, (unsigned int)n);
  }

  size_t freeBytes = (totalBytes() > usedBytes()) ? (totalBytes() - usedBytes()) : 0;
  if (freeBytes < payload.length() + 4096) {
    return false;
  }

  if (LittleFS.exists(META_TMP)) LittleFS.remove(META_TMP);
  File f = LittleFS.open(META_TMP, "w");
  if (!f) return false;
  size_t written = payload.length() > 0
      ? f.write((const uint8_t*)payload.c_str(), payload.length())
      : 0;
  f.flush();
  f.close();

  bool ok = (written == payload.length()) && atomicReplace(META_TMP, META_PATH);
  if (!ok) LittleFS.remove(META_TMP);
  return ok;
}

static bool upsertMeta(const String& name, uint32_t ageSec) {
  auto meta = loadMeta();
  for (auto& m : meta) {
    if (m.name == name) {
      m.ageSec = ageSec;
      return saveMeta(meta);
    }
  }
  DocMeta m;
  m.name = name;
  m.ageSec = ageSec;
  meta.push_back(std::move(m));
  return saveMeta(meta);
}

static bool removeMeta(const String& name) {
  auto meta = loadMeta();
  bool found = false;
  for (auto it = meta.begin(); it != meta.end(); ) {
    if (it->name == name) {
      it = meta.erase(it);
      found = true;
    } else {
      ++it;
    }
  }
  if (!found) return true;
  return saveMeta(meta);
}

bool init() {
  if (g_fsReady) return true;
  if (!LittleFS.begin(true)) {
    return false;
  }
  if (!LittleFS.exists(DOCS_DIR)) {
    LittleFS.mkdir(DOCS_DIR);
  }
  // Clean up any stale temporary files left by a previous power loss
  if (LittleFS.exists(TMP_PATH)) LittleFS.remove(TMP_PATH);
  if (LittleFS.exists(META_TMP)) LittleFS.remove(META_TMP);
  if (LittleFS.exists(WP_TMP))   LittleFS.remove(WP_TMP);
  g_fsReady = true;
  return true;
}

int advanceDocAgesAndPurge(uint32_t deltaSec, uint32_t maxAgeSec) {
  if (!g_fsReady) return 0;
  auto docs = listDocs();
  auto meta = loadMeta();
  bool dirty = false;
  int deleted = 0;

  std::vector<DocMeta> nextMeta;
  nextMeta.reserve(docs.size());

  for (const auto& doc : docs) {
    int idx = -1;
    for (size_t i = 0; i < meta.size(); i++) {
      if (meta[i].name == doc.name) { idx = (int)i; break; }
    }

    DocMeta m;
    if (idx < 0) {
      m.name = doc.name;
      m.ageSec = 0;
      dirty = true;
    } else {
      m = meta[idx];
      if (deltaSec > 0) {
        uint64_t nextAge = (uint64_t)m.ageSec + (uint64_t)deltaSec;
        uint32_t satAge = (nextAge > UINT32_MAX) ? UINT32_MAX : (uint32_t)nextAge;
        if (satAge != m.ageSec) {
          m.ageSec = satAge;
          dirty = true;
        }
      }
    }

    if (m.ageSec >= maxAgeSec) {
      if (LittleFS.remove(docPath(doc.name))) {
        deleted++;
      }
      dirty = true;
    } else {
      nextMeta.push_back(std::move(m));
    }
  }

  // Drop orphan metadata entries that no longer exist in /docs
  if (nextMeta.size() != meta.size()) dirty = true;
  if (nextMeta.empty() && LittleFS.exists(META_PATH)) dirty = true;
  if (dirty) saveMeta(nextMeta);
  return deleted;
}

int purgeExpiredDocs(uint32_t maxAgeSec) {
  return advanceDocAgesAndPurge(0, maxAgeSec);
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

  // Ensure physical free space for TMP_PATH while target still exists, plus post-rename headroom
  size_t freeBytes = (totalBytes() > usedBytes()) ? (totalBytes() - usedBytes()) : 0;
  size_t effectiveFree = freeBytes + existingSz;
  if (freeBytes < content.length() + 4096 || effectiveFree < content.length() + MIN_FREE_BYTES) {
    return false;
  }

  // Atomic write via temp file without changing CPU frequency (keeps BLE clock rock solid)
  if (LittleFS.exists(TMP_PATH)) {
    LittleFS.remove(TMP_PATH);
  }
  File f = LittleFS.open(TMP_PATH, "w");
  if (!f) {
    return false;
  }
  size_t written = f.print(content);
  f.flush();
  f.close();
  bool ok = (written == content.length()) && atomicReplace(TMP_PATH, target.c_str());
  if (!ok) {
    LittleFS.remove(TMP_PATH);
  } else {
    upsertMeta(safe, 0);
  }
  yield();
  return ok;
}

bool deleteDoc(const String& name) {
  if (!g_fsReady) return false;
  String safe = sanitizeName(name);
  if (!LittleFS.exists(docPath(safe))) return false;
  bool ok = LittleFS.remove(docPath(safe));
  if (ok) removeMeta(safe);
  return ok;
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
  if (freeBytes < len + 4096 || freeBytes + existingSz < len + MIN_FREE_BYTES) return false;

  // Keep CPU frequency steady for BLE stability during LittleFS wallpaper commit
  if (LittleFS.exists(WP_TMP)) LittleFS.remove(WP_TMP);
  File f = LittleFS.open(WP_TMP, "w");
  if (!f) {
    return false;
  }
  size_t written = f.write(data, len);
  f.flush();
  f.close();
  bool ok = (written == len) && atomicReplace(WP_TMP, WP_PATH);
  if (!ok) LittleFS.remove(WP_TMP);
  yield();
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
