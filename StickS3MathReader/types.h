#pragma once
#include <stdint.h>
#include <Arduino.h>

enum FontSizePreset : uint8_t {
  FONT_SMALL  = 0,  // 13 / 10 / 10 px
  FONT_NORMAL = 1,  // 15 / 11 / 10 px (default)
  FONT_LARGE  = 2,  // 18 / 13 / 10 px
};

enum FontLevel : uint8_t {
  FONT_BODY         = 0,
  FONT_SCRIPT       = 1,
  FONT_SCRIPTSCRIPT = 2,
};

enum ThemeId : uint8_t {
  THEME_DARK  = 0,
  THEME_LIGHT = 1,
  THEME_SEPIA = 2,
  THEME_BLUE  = 3,
};

struct ThemeColors {
  const char* name;
  uint32_t bg;
  uint32_t fg;
  uint32_t heading;
  uint32_t bold;
  uint32_t math;
  uint32_t mathDim;
  uint32_t statusBg;
  uint32_t statusFg;
  uint32_t rule;
  uint32_t scrollTrack;
  uint32_t scrollThumb;
  uint32_t menuBg;
  uint32_t menuSelBg;
  uint32_t menuSelFg;
  uint32_t menuBorder;
  uint32_t accent;
};

static inline const ThemeColors& getThemeColors(ThemeId id) {
  static const ThemeColors THEMES[4] = {
    // THEME_DARK (high-contrast crisp OLED-like)
    {
      "Tối",
      0x0E1218, 0xEDF2F7, 0x63C5FF, 0xFFFFFF,
      0xFFE082, 0xB8C7D9,
      0x1A222E, 0x9FB3C8, 0x334155,
      0x1E293B, 0x64748B,
      0x161D27, 0x2563EB, 0xFFFFFF, 0x3B4C66,
      0x38BDF8
    },
    // THEME_LIGHT (pure crisp daylight)
    {
      "Sáng",
      0xFFFFFF, 0x111827, 0x1D4ED8, 0x000000,
      0x7C2D12, 0x4B5563,
      0xE5E7EB, 0x374151, 0xCBD5E1,
      0xE2E8F0, 0x64748B,
      0xF8FAFC, 0x2563EB, 0xFFFFFF, 0x94A3B8,
      0x1D4ED8
    },
    // THEME_SEPIA (warm paper reading)
    {
      "Giấy",
      0xF4ECD8, 0x2C2418, 0x8B3A1E, 0x1A120B,
      0x1E3A5F, 0x5C4D3C,
      0xE4D8BE, 0x4A3D2C, 0xC4B494,
      0xE0D4B8, 0x8C7A5B,
      0xEFE5CD, 0x8B3A1E, 0xFFF9EC, 0xB8A682,
      0x8B3A1E
    },
    // THEME_BLUE (soft night blue)
    {
      "Xanh",
      0x0B192C, 0xE2ECF5, 0x7DD3FC, 0xFFFFFF,
      0xFDE68A, 0x94A3B8,
      0x132A45, 0x9EC5E5, 0x284B70,
      0x153150, 0x4D80B3,
      0x11253E, 0x0284C7, 0xFFFFFF, 0x386694,
      0x38BDF8
    }
  };
  return THEMES[(uint8_t)id % 4];
}

struct AppSettings {
  uint8_t fontPreset    = FONT_NORMAL;
  uint8_t rotation      = 1;     // 1 = landscape 240x135, 0 = portrait 135x240, 3 = landscape 180
  uint8_t theme         = THEME_DARK;
  uint8_t brightnessIdx = 1;     // 0=20%, 1=45% (mặc định mát & tiết kiệm pin), 2=70%, 3=90%
  bool    showStatusBar = true;
  String  lastDoc       = "01_Bai_Van_Mau.md";
  int32_t lastScrollY   = 0;
};

static inline uint8_t getBrightnessValue(uint8_t idx) {
  static const uint8_t vals[4] = { 48, 108, 168, 230 }; // Cap max below 255 to reduce heat & extend LCD LED life
  return vals[idx % 4];
}

struct PhoneLinkConfig {
  String hotspotSsid;
  String hotspotPass;
};
