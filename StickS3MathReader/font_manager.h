#pragma once
#include <M5Unified.h>
#include "types.h"

namespace FontMgr {

bool init();
void setPreset(FontSizePreset preset);
FontSizePreset getPreset();
const char* getPresetLabel(FontSizePreset preset);
int getOpticalPx(FontLevel level);

const lgfx::VLWfont* getFont(FontLevel level);
const lgfx::VLWfont* getFontByPx(int px);

int getAscent(FontLevel level);
int getDescent(FontLevel level);
int getLineHeight(FontLevel level);
int getMathAxis(FontLevel level);
int getSpaceWidth(FontLevel level);

// Exact native pixel advance of a single BMP Unicode codepoint
int getCharAdvance(uint16_t cp, FontLevel level);

// Exact pixel width of a UTF-8 slice
int measureUtf8(const char* s, size_t len, FontLevel level);
int measureUtf8(const char* s, FontLevel level);

// Crisp 1:1 native-pixel drawing anchored at the text baseline (baselineY)
void drawUtf8AtBaseline(M5Canvas& canvas, const char* s, size_t len,
                        int32_t x, int32_t baselineY, uint32_t fgColor, FontLevel level);
void drawUtf8AtBaseline(M5Canvas& canvas, const char* s,
                        int32_t x, int32_t baselineY, uint32_t fgColor, FontLevel level);

// Helper for UI elements (fixed optical size 10, 11, 13, 15, 18)
int measureUtf8Px(const char* s, int px);
void drawUtf8Px(M5Canvas& canvas, const char* s, int32_t x, int32_t baselineY, uint32_t fgColor, int px);

// Decode next UTF-8 codepoint (advances p, clamps >0xFFFF to '?')
uint32_t utf8NextCodepoint(const char*& p, const char* end);
void appendUtf8(String& out, uint32_t cp);

// Lightweight Vietnamese UTF-8 NFD -> NFC normalizer (fixes decomposed accents from macOS/web)
String normalizeVietnameseUtf8(const String& in);

} // namespace FontMgr
