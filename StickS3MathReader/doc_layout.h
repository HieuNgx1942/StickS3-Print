#pragma once
#include <vector>
#include <memory>
#include <limits>
#include <M5Unified.h>
#include <esp_heap_caps.h>
#include "types.h"
#include "math_engine.h"
#include "diagram_engine.h"

// Allocator targeting StickS3's 8 MB OPI PSRAM so massive essays never touch internal DRAM!
template <typename T>
struct PsramAllocator {
  using value_type = T;
  PsramAllocator() noexcept = default;
  template <typename U>
  PsramAllocator(const PsramAllocator<U>&) noexcept {}

  T* allocate(size_t n) {
    if (n == 0) return nullptr;
    if (n > (std::numeric_limits<size_t>::max() / sizeof(T))) return nullptr;
    size_t bytes = n * sizeof(T);
    void* p = heap_caps_malloc(bytes, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (!p) p = malloc(bytes);
    return static_cast<T*>(p);
  }

  void deallocate(T* p, size_t) noexcept {
    if (p) heap_caps_free(p);
  }

  template <typename U>
  bool operator==(const PsramAllocator<U>&) const noexcept { return true; }
  template <typename U>
  bool operator!=(const PsramAllocator<U>&) const noexcept { return false; }
};

enum RunKind : uint8_t {
  RUN_TEXT = 0,
  RUN_MATH,
  RUN_HRULE,
  RUN_DIAGRAM,
};

enum RunStyle : uint8_t {
  STYLE_NORMAL   = 0,
  STYLE_HEADING1 = 1,
  STYLE_HEADING2 = 2,
  STYLE_HEADING3 = 3,
  STYLE_BOLD     = 4,
  STYLE_QUOTE    = 5,
};

struct LayoutRun {
  RunKind kind     = RUN_TEXT;
  RunStyle style   = STYLE_NORMAL;
  FontLevel level  = FONT_BODY;
  int16_t x        = 0;
  int16_t width    = 0;
  uint32_t textOff = 0;
  uint16_t textLen = 0;
  int32_t mathIdx    = -1; // index into DocumentLayout::mathPool
  int32_t diagramIdx = -1; // index into DocumentLayout::diagramPool
};

struct LayoutLine {
  int32_t y        = 0; // top pixel of line in virtual document coordinates
  int16_t ascent   = 0; // distance from top to baseline
  int16_t descent  = 0; // distance from baseline to bottom
  int16_t height   = 0; // total height (including trailing line spacing)
  int16_t width    = 0; // max right edge of runs (used for horizontal pan detection)
  bool isQuote     = false;
  bool isDisplayMath = false;
  uint32_t runStart = 0;
  uint16_t runCount = 0;
};

struct DocumentLayout {
  String docName;
  std::vector<LayoutLine, PsramAllocator<LayoutLine>> lines;
  std::vector<LayoutRun, PsramAllocator<LayoutRun>> runs;
  std::vector<char, PsramAllocator<char>> textArena;
  std::vector<std::unique_ptr<MathExpr>, PsramAllocator<std::unique_ptr<MathExpr>>> mathPool;
  std::vector<std::unique_ptr<DiagramBox>, PsramAllocator<std::unique_ptr<DiagramBox>>> diagramPool;
  int32_t totalHeight = 0;
  int16_t maxLineWidth = 0;
  int16_t viewportW   = 240;
  int16_t contentTop  = 0;
  int16_t viewportH   = 135;
  int16_t contentH    = 135;
  bool hasWideMath    = false;

  uint32_t appendText(const char* s, size_t len) {
    uint32_t off = (uint32_t)textArena.size();
    if (s && len > 0) {
      textArena.insert(textArena.end(), s, s + len);
    }
    return off;
  }

  void clear() {
    lines.clear();
    runs.clear();
    textArena.clear();
    mathPool.clear();
    diagramPool.clear();
    totalHeight = 0;
    maxLineWidth = 0;
    hasWideMath = false;
  }
};

namespace DocLayout {

// Build complete virtual layout of UTF-8 Markdown-lite + LaTeX document in PSRAM
void build(const String& docName, const String& rawUtf8,
           int viewportW, int viewportH, bool showStatusBar,
           DocumentLayout& out);

// Render only the visible slice of lines onto canvas + optional status bar & scrollbar
void render(M5Canvas& canvas, const DocumentLayout& doc,
            int32_t scrollY, int32_t scrollX,
            const ThemeColors& theme, bool showStatusBar,
            bool wifiActive, int batteryPct, bool isCharging,
            bool panModeActive, const char* toastMsg = nullptr,
            const char* aiStatusMsg = nullptr, uint8_t animPhase = 0);

// Render shared top status bar + optional toast pill (reused by Idle screen)
void renderStatusBar(M5Canvas& canvas, int viewportW, int viewportH,
                     const ThemeColors& theme, const char* titleText,
                     int scrollPct, bool showScrollPct,
                     bool wifiActive, int batteryPct, bool isCharging,
                     bool panModeActive, const char* toastMsg = nullptr,
                     const char* aiStatusMsg = nullptr, uint8_t animPhase = 0);

// Return max allowed scrollY / scrollX
int32_t maxScrollY(const DocumentLayout& doc);
int32_t maxScrollX(const DocumentLayout& doc);

} // namespace DocLayout
