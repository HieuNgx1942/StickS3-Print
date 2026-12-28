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
  uint32_t glassCard;
  uint32_t glassSheen;
};

static inline const ThemeColors& getThemeColors(ThemeId id) {
  static const ThemeColors THEMES[4] = {
    // THEME_DARK ("Mica Tối" — high-contrast obsidian frosted glass, low-power default)
    {
      "Mica Tối",
      0x080D16, 0xF2F6FC, 0x5CC8FF, 0xFFFFFF,
      0xFDE68A, 0xA8BAD0,
      0x111A2A, 0x9BB0C8, 0x22324A,
      0x172336, 0x5B7494,
      0x0C1320, 0x1A3A5C, 0xFFFFFF, 0x2D4263,
      0x5CC8FF,
      0x111A2A, 0x2D4263
    },
    // THEME_LIGHT ("Sáng" — crisp frosted white)
    {
      "Sáng",
      0xF8FAFC, 0x0F172A, 0x1D4ED8, 0x000000,
      0x7C2D12, 0x475569,
      0xE8EEF7, 0x334155, 0xCBD5E1,
      0xDCE5F2, 0x64748B,
      0xEEF3FA, 0xDBEAFE, 0x0F172A, 0xB8C7DC,
      0x1D4ED8,
      0xE8EEF7, 0xFFFFFF
    },
    // THEME_SEPIA ("Giấy Ấm" — warm frosted paper)
    {
      "Giấy Ấm",
      0xF3EBDC, 0x231B12, 0x8A3B1B, 0x120C06,
      0x124066, 0x5A4B3A,
      0xE6DAC4, 0x4A3D2C, 0xC8B89C,
      0xE0D4BE, 0x8A785A,
      0xEDE2CE, 0xDFCFAF, 0x1A120B, 0xC0AE8E,
      0x8A3B1B,
      0xE6DAC4, 0xFBF5EA
    },
    // THEME_BLUE ("Kính Xanh" — deep liquid navy)
    {
      "Kính Xanh",
      0x071324, 0xEEF6FF, 0x67D1FF, 0xFFFFFF,
      0xFDE68A, 0x99B4CF,
      0x10223A, 0x9FC1E0, 0x233E60,
      0x132A46, 0x4C80B0,
      0x0B1A2E, 0x14416E, 0xFFFFFF, 0x2E527D,
      0x38BDF8,
      0x10223A, 0x2E527D
    }
  };
  return THEMES[(uint8_t)id % 4];
}

struct AppSettings {
  uint8_t fontPreset    = FONT_NORMAL;
  uint8_t rotation      = 1;     // 1 = landscape 240x135, 0 = portrait 135x240, 3 = landscape 180
  uint8_t theme         = THEME_DARK;
  uint8_t brightnessIdx = 3;     // 0..9 -> 10%..100% (default 3 = 40% cool & readable)
  bool    showStatusBar = true;
  int16_t tzOffsetMin   = 420;   // Local timezone offset in minutes (default UTC+7)
  String  lastDoc       = "";
  int32_t lastScrollY   = 0;
};

static inline uint8_t getBrightnessPercent(uint8_t idx) {
  return (uint8_t)(((idx % 10) + 1) * 10);
}

static inline uint8_t getBrightnessValue(uint8_t idx) {
  // 10%..100% mapped smoothly onto 8-bit PWM backlight (26..255)
  static const uint8_t vals[10] = { 26, 51, 77, 102, 128, 153, 179, 204, 230, 255 };
  return vals[idx % 10];
}

struct PhoneLinkConfig {
  String hotspotSsid;
  String hotspotPass;
};
