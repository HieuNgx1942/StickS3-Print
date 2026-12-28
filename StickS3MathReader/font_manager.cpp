#include "font_manager.h"
#include "font_10.h"
#include "font_11.h"
#include "font_13.h"
#include "font_15.h"
#include "font_18.h"

namespace FontMgr {

struct ResidentFont {
  int px;
  const uint8_t* data;
  size_t len;
  lgfx::PointerWrapper wrapper;
  lgfx::VLWfont vlw;
  int16_t baselineOffset; // maxAscent
  int16_t descentPx;      // maxDescent
  int16_t lineHeight;     // yAdvance
  int16_t mathAxis;       // pixels above baseline for fraction bar / operator center
};

static ResidentFont g_fonts[5] = {
  { 10, FONT_10_VLW, FONT_10_VLW_LEN, {}, {}, 0, 0, 0, 3 },
  { 11, FONT_11_VLW, FONT_11_VLW_LEN, {}, {}, 0, 0, 0, 3 },
  { 13, FONT_13_VLW, FONT_13_VLW_LEN, {}, {}, 0, 0, 0, 4 },
  { 15, FONT_15_VLW, FONT_15_VLW_LEN, {}, {}, 0, 0, 0, 4 },
  { 18, FONT_18_VLW, FONT_18_VLW_LEN, {}, {}, 0, 0, 0, 5 },
};

static FontSizePreset g_preset = FONT_NORMAL;
static bool g_initialized = false;

static int indexForLevel(FontLevel lvl) {
  switch (g_preset) {
    case FONT_SMALL:
      if (lvl == FONT_BODY) return 2;   // 13
      return 0;                         // 10
    case FONT_LARGE:
      if (lvl == FONT_BODY) return 4;   // 18
      if (lvl == FONT_SCRIPT) return 2; // 13
      return 0;                         // 10
    case FONT_NORMAL:
    default:
      if (lvl == FONT_BODY) return 3;   // 15
      if (lvl == FONT_SCRIPT) return 1; // 11
      return 0;                         // 10
  }
}

static int indexForPx(int px) {
  if (px <= 10) return 0;
  if (px <= 11) return 1;
  if (px <= 13) return 2;
  if (px <= 15) return 3;
  return 4;
}

bool init() {
  if (g_initialized) return true;
  bool ok = true;
  for (int i = 0; i < 5; i++) {
    g_fonts[i].wrapper.set(g_fonts[i].data, (uint32_t)g_fonts[i].len);
    if (!g_fonts[i].vlw.loadFont(&g_fonts[i].wrapper)) {
      ok = false;
      continue;
    }
    g_fonts[i].baselineOffset = (int16_t)g_fonts[i].vlw.maxAscent;
    g_fonts[i].descentPx      = (int16_t)g_fonts[i].vlw.maxDescent;
    g_fonts[i].lineHeight     = (int16_t)g_fonts[i].vlw.yAdvance;
    // Math axis sits roughly at half x-height above baseline
    int asc = g_fonts[i].vlw.ascent;
    g_fonts[i].mathAxis = (int16_t)std::max(3, (asc + 1) / 3 + 1);
  }
  g_initialized = true;
  return ok;
}

void setPreset(FontSizePreset preset) {
  g_preset = preset;
}

FontSizePreset getPreset() {
  return g_preset;
}

const char* getPresetLabel(FontSizePreset preset) {
  switch (preset) {
    case FONT_SMALL:  return "Nhỏ (13px)";
    case FONT_LARGE:  return "Lớn (18px)";
    case FONT_NORMAL:
    default:          return "Vừa (15px)";
  }
}

int getOpticalPx(FontLevel level) {
  return g_fonts[indexForLevel(level)].px;
}

const lgfx::VLWfont* getFont(FontLevel level) {
  return &g_fonts[indexForLevel(level)].vlw;
}

const lgfx::VLWfont* getFontByPx(int px) {
  return &g_fonts[indexForPx(px)].vlw;
}

int getAscent(FontLevel level) {
  return g_fonts[indexForLevel(level)].baselineOffset;
}

int getDescent(FontLevel level) {
  return g_fonts[indexForLevel(level)].descentPx;
}

int getLineHeight(FontLevel level) {
  return g_fonts[indexForLevel(level)].lineHeight;
}

int getMathAxis(FontLevel level) {
  return g_fonts[indexForLevel(level)].mathAxis;
}

int getSpaceWidth(FontLevel level) {
  const auto& rf = g_fonts[indexForLevel(level)];
  uint16_t idx = 0;
  if (rf.vlw._fontLoaded && rf.vlw.getUnicodeIndex(0x20, &idx) && rf.vlw.gxAdvance) {
    return rf.vlw.gxAdvance[idx];
  }
  return rf.vlw.spaceWidth;
}

uint32_t utf8NextCodepoint(const char*& p, const char* end) {
  if (p >= end) return 0;
  uint8_t c0 = (uint8_t)*p++;
  if (c0 < 0x80) return c0;
  if ((c0 & 0xE0) == 0xC0) {
    if (p < end && ((uint8_t)*p & 0xC0) == 0x80) {
      uint32_t c1 = (uint8_t)*p++;
      return ((uint32_t)(c0 & 0x1F) << 6) | (c1 & 0x3F);
    }
    return '?';
  }
  if ((c0 & 0xF0) == 0xE0) {
    if (p + 1 < end && ((uint8_t)p[0] & 0xC0) == 0x80 && ((uint8_t)p[1] & 0xC0) == 0x80) {
      uint32_t c1 = (uint8_t)*p++;
      uint32_t c2 = (uint8_t)*p++;
      return ((uint32_t)(c0 & 0x0F) << 12) | ((c1 & 0x3F) << 6) | (c2 & 0x3F);
    }
    return '?';
  }
  if ((c0 & 0xF8) == 0xF0) {
    // Skip 4-byte sequence (outside BMP)
    for (int i = 0; i < 3 && p < end && ((uint8_t)*p & 0xC0) == 0x80; i++) p++;
    return '?';
  }
  return '?';
}

void appendUtf8(String& out, uint32_t cp) {
  char buf[5];
  if (cp < 0x80) {
    buf[0] = (char)cp;
    buf[1] = 0;
  } else if (cp < 0x800) {
    buf[0] = (char)(0xC0 | (cp >> 6));
    buf[1] = (char)(0x80 | (cp & 0x3F));
    buf[2] = 0;
  } else if (cp < 0x10000) {
    buf[0] = (char)(0xE0 | (cp >> 12));
    buf[1] = (char)(0x80 | ((cp >> 6) & 0x3F));
    buf[2] = (char)(0x80 | (cp & 0x3F));
    buf[3] = 0;
  } else {
    buf[0] = '?';
    buf[1] = 0;
  }
  out += buf;
}

static int getCharAdvInternal(const ResidentFont& rf, uint16_t cp) {
  if (!rf.vlw._fontLoaded) return rf.px / 2;
  uint16_t idx = 0;
  if (rf.vlw.getUnicodeIndex(cp, &idx) && rf.vlw.gxAdvance) {
    return rf.vlw.gxAdvance[idx];
  }
  if (cp == 0x20 || cp == 0xA0) return rf.vlw.spaceWidth;
  return rf.vlw.spaceWidth;
}

int getCharAdvance(uint16_t cp, FontLevel level) {
  return getCharAdvInternal(g_fonts[indexForLevel(level)], cp);
}

static int measureSlice(const ResidentFont& rf, const char* s, size_t len) {
  int w = 0;
  const char* p = s;
  const char* end = s + len;
  while (p < end) {
    uint32_t cp = utf8NextCodepoint(p, end);
    if (cp == 0) break;
    w += getCharAdvInternal(rf, cp > 0xFFFF ? '?' : (uint16_t)cp);
  }
  return w;
}

int measureUtf8(const char* s, size_t len, FontLevel level) {
  return measureSlice(g_fonts[indexForLevel(level)], s, len);
}

int measureUtf8(const char* s, FontLevel level) {
  if (!s) return 0;
  return measureUtf8(s, strlen(s), level);
}

int measureUtf8Px(const char* s, int px) {
  if (!s) return 0;
  return measureSlice(g_fonts[indexForPx(px)], s, strlen(s));
}

static void drawSliceAtBaseline(M5Canvas& canvas, const ResidentFont& rf,
                                const char* s, size_t len, int32_t x, int32_t baselineY, uint32_t fgColor) {
  if (!s || len == 0 || !rf.vlw._fontLoaded) return;
  canvas.setFont(&rf.vlw);
  canvas.setTextSize(1);
  canvas.setTextDatum(lgfx::textdatum_t::top_left);
  canvas.setTextWrap(false);
  canvas.setTextColor(fgColor); // transparent background: smooth alpha blend directly on canvas!

  int32_t drawY = baselineY - rf.baselineOffset;
  int32_t cx = x;
  const char* p = s;
  const char* end = s + len;
  while (p < end) {
    uint32_t cp = utf8NextCodepoint(p, end);
    if (cp == 0) break;
    uint16_t u16 = cp > 0xFFFF ? '?' : (uint16_t)cp;
    cx += (int32_t)canvas.drawChar(u16, cx, drawY);
  }
}

void drawUtf8AtBaseline(M5Canvas& canvas, const char* s, size_t len,
                        int32_t x, int32_t baselineY, uint32_t fgColor, FontLevel level) {
  drawSliceAtBaseline(canvas, g_fonts[indexForLevel(level)], s, len, x, baselineY, fgColor);
}

void drawUtf8AtBaseline(M5Canvas& canvas, const char* s,
                        int32_t x, int32_t baselineY, uint32_t fgColor, FontLevel level) {
  if (!s) return;
  drawUtf8AtBaseline(canvas, s, strlen(s), x, baselineY, fgColor, level);
}

void drawUtf8Px(M5Canvas& canvas, const char* s, int32_t x, int32_t baselineY, uint32_t fgColor, int px) {
  if (!s) return;
  drawSliceAtBaseline(canvas, g_fonts[indexForPx(px)], s, strlen(s), x, baselineY, fgColor);
}

// ---------- Vietnamese NFD -> NFC normalizer ----------
struct CombineEntry {
  uint16_t base;
  uint16_t mark;
  uint16_t precomposed;
};

static const CombineEntry COMBINE_TABLE[] PROGMEM = {
  // Base vowels + grave(0300), acute(0301), circumflex(0302), tilde(0303), breve(0306),
  // hook above(0309), horn(031B), dot below(0323)
  // a / A
  { 'a', 0x0300, 0x00E0 }, { 'a', 0x0301, 0x00E1 }, { 'a', 0x0302, 0x00E2 }, { 'a', 0x0303, 0x00E3 },
  { 'a', 0x0306, 0x0103 }, { 'a', 0x0309, 0x1EA3 }, { 'a', 0x0323, 0x1EA1 },
  { 'A', 0x0300, 0x00C0 }, { 'A', 0x0301, 0x00C1 }, { 'A', 0x0302, 0x00C2 }, { 'A', 0x0303, 0x00C3 },
  { 'A', 0x0306, 0x0102 }, { 'A', 0x0309, 0x1EA2 }, { 'A', 0x0323, 0x1EA0 },
  // â / Â
  { 0x00E2, 0x0301, 0x1EA5 }, { 0x00E2, 0x0300, 0x1EA7 }, { 0x00E2, 0x0309, 0x1EA9 }, { 0x00E2, 0x0303, 0x1EAB }, { 0x00E2, 0x0323, 0x1EAD },
  { 0x00C2, 0x0301, 0x1EA4 }, { 0x00C2, 0x0300, 0x1EA6 }, { 0x00C2, 0x0309, 0x1EA8 }, { 0x00C2, 0x0303, 0x1EAA }, { 0x00C2, 0x0323, 0x1EAC },
  // ă / Ă
  { 0x0103, 0x0301, 0x1EAF }, { 0x0103, 0x0300, 0x1EB1 }, { 0x0103, 0x0309, 0x1EB3 }, { 0x0103, 0x0303, 0x1EB5 }, { 0x0103, 0x0323, 0x1EB7 },
  { 0x0102, 0x0301, 0x1EAE }, { 0x0102, 0x0300, 0x1EB0 }, { 0x0102, 0x0309, 0x1EB2 }, { 0x0102, 0x0303, 0x1EB4 }, { 0x0102, 0x0323, 0x1EB6 },
  // e / E
  { 'e', 0x0300, 0x00E8 }, { 'e', 0x0301, 0x00E9 }, { 'e', 0x0302, 0x00EA }, { 'e', 0x0303, 0x1EBD }, { 'e', 0x0309, 0x1EBB }, { 'e', 0x0323, 0x1EB9 },
  { 'E', 0x0300, 0x00C8 }, { 'E', 0x0301, 0x00C9 }, { 'E', 0x0302, 0x00CA }, { 'E', 0x0303, 0x1EBC }, { 'E', 0x0309, 0x1EBA }, { 'E', 0x0323, 0x1EB8 },
  // ê / Ê
  { 0x00EA, 0x0301, 0x1EBF }, { 0x00EA, 0x0300, 0x1EC1 }, { 0x00EA, 0x0309, 0x1EC3 }, { 0x00EA, 0x0303, 0x1EC5 }, { 0x00EA, 0x0323, 0x1EC7 },
  { 0x00CA, 0x0301, 0x1EBE }, { 0x00CA, 0x0300, 0x1EC0 }, { 0x00CA, 0x0309, 0x1EC2 }, { 0x00CA, 0x0303, 0x1EC4 }, { 0x00CA, 0x0323, 0x1EC6 },
  // i / I
  { 'i', 0x0300, 0x00EC }, { 'i', 0x0301, 0x00ED }, { 'i', 0x0303, 0x0129 }, { 'i', 0x0309, 0x1EC9 }, { 'i', 0x0323, 0x1ECB },
  { 'I', 0x0300, 0x00CC }, { 'I', 0x0301, 0x00CD }, { 'I', 0x0303, 0x0128 }, { 'I', 0x0309, 0x1EC8 }, { 'I', 0x0323, 0x1ECA },
  // o / O
  { 'o', 0x0300, 0x00F2 }, { 'o', 0x0301, 0x00F3 }, { 'o', 0x0302, 0x00F4 }, { 'o', 0x0303, 0x00F5 }, { 'o', 0x0309, 0x1ECF }, { 'o', 0x031B, 0x01A1 }, { 'o', 0x0323, 0x1ECD },
  { 'O', 0x0300, 0x00D2 }, { 'O', 0x0301, 0x00D3 }, { 'O', 0x0302, 0x00D4 }, { 'O', 0x0303, 0x00D5 }, { 'O', 0x0309, 0x1ECE }, { 'O', 0x031B, 0x01A0 }, { 'O', 0x0323, 0x1ECC },
  // ô / Ô
  { 0x00F4, 0x0301, 0x1ED1 }, { 0x00F4, 0x0300, 0x1ED3 }, { 0x00F4, 0x0309, 0x1ED5 }, { 0x00F4, 0x0303, 0x1ED7 }, { 0x00F4, 0x0323, 0x1ED9 },
  { 0x00D4, 0x0301, 0x1ED0 }, { 0x00D4, 0x0300, 0x1ED2 }, { 0x00D4, 0x0309, 0x1ED4 }, { 0x00D4, 0x0303, 0x1ED6 }, { 0x00D4, 0x0323, 0x1ED8 },
  // ơ / Ơ
  { 0x01A1, 0x0301, 0x1EDB }, { 0x01A1, 0x0300, 0x1EDD }, { 0x01A1, 0x0309, 0x1EDF }, { 0x01A1, 0x0303, 0x1EE1 }, { 0x01A1, 0x0323, 0x1EE3 },
  { 0x01A0, 0x0301, 0x1EDA }, { 0x01A0, 0x0300, 0x1EDC }, { 0x01A0, 0x0309, 0x1EDE }, { 0x01A0, 0x0303, 0x1EE0 }, { 0x01A0, 0x0323, 0x1EE2 },
  // u / U
  { 'u', 0x0300, 0x00F9 }, { 'u', 0x0301, 0x00FA }, { 'u', 0x0303, 0x0169 }, { 'u', 0x0309, 0x1EE7 }, { 'u', 0x031B, 0x01B0 }, { 'u', 0x0323, 0x1EE5 },
  { 'U', 0x0300, 0x00D9 }, { 'U', 0x0301, 0x00DA }, { 'U', 0x0303, 0x0168 }, { 'U', 0x0309, 0x1EE6 }, { 'U', 0x031B, 0x01AF }, { 'U', 0x0323, 0x1EE4 },
  // ư / Ư
  { 0x01B0, 0x0301, 0x1EE9 }, { 0x01B0, 0x0300, 0x1EEB }, { 0x01B0, 0x0309, 0x1EED }, { 0x01B0, 0x0303, 0x1EEF }, { 0x01B0, 0x0323, 0x1EF1 },
  { 0x01AF, 0x0301, 0x1EE8 }, { 0x01AF, 0x0300, 0x1EEA }, { 0x01AF, 0x0309, 0x1EEC }, { 0x01AF, 0x0303, 0x1EEE }, { 0x01AF, 0x0323, 0x1EF0 },
  // y / Y
  { 'y', 0x0300, 0x1EF3 }, { 'y', 0x0301, 0x00FD }, { 'y', 0x0303, 0x1EF9 }, { 'y', 0x0309, 0x1EF7 }, { 'y', 0x0323, 0x1EF5 },
  { 'Y', 0x0300, 0x1EF2 }, { 'Y', 0x0301, 0x00DD }, { 'Y', 0x0303, 0x1EF8 }, { 'Y', 0x0309, 0x1EF6 }, { 'Y', 0x0323, 0x1EF4 },
};

static uint16_t tryCombine(uint32_t base, uint32_t mark) {
  if (base > 0xFFFF || mark > 0xFFFF) return 0;
  constexpr size_t N = sizeof(COMBINE_TABLE) / sizeof(COMBINE_TABLE[0]);
  for (size_t i = 0; i < N; i++) {
    uint16_t b = pgm_read_word(&COMBINE_TABLE[i].base);
    uint16_t m = pgm_read_word(&COMBINE_TABLE[i].mark);
    if (b == base && m == mark) {
      return pgm_read_word(&COMBINE_TABLE[i].precomposed);
    }
  }
  return 0;
}

static bool isCombiningMark(uint32_t cp) {
  return cp == 0x0300 || cp == 0x0301 || cp == 0x0302 || cp == 0x0303
      || cp == 0x0306 || cp == 0x0309 || cp == 0x031B || cp == 0x0323;
}

String normalizeVietnameseUtf8(const String& in) {
  const char* raw = in.c_str();
  const size_t n = in.length();
  bool needsNorm = false;
  for (size_t i = 0; i < n; i++) {
    uint8_t b = (uint8_t)raw[i];
    if (b == 0xCC || b == 0xCD || b == '\r') {
      needsNorm = true;
      break;
    }
  }
  if (!needsNorm) return in;

  String out;
  out.reserve(n);
  const char* p = raw;
  const char* end = raw + n;

  bool hasPending = false;
  uint32_t pending = 0;

  while (p < end) {
    uint32_t cp = utf8NextCodepoint(p, end);
    if (cp == 0) break;
    if (cp == '\r') continue; // normalize CRLF -> LF

    if (hasPending && isCombiningMark(cp)) {
      uint16_t combined = tryCombine(pending, cp);
      if (combined != 0) {
        pending = combined;
        continue;
      }
      // Drop unknown stray combining mark after non-combinable char
      continue;
    }

    if (hasPending) {
      appendUtf8(out, pending);
    }
    pending = cp;
    hasPending = true;
  }
  if (hasPending) {
    appendUtf8(out, pending);
  }
  return out;
}

} // namespace FontMgr
