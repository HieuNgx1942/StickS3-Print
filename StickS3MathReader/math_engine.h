#pragma once
#include <stdint.h>
#include <limits>
#include <vector>
#include <M5Unified.h>
#include <esp_heap_caps.h>
#include "types.h"

static constexpr size_t MAX_MATH_NODES = 1024;

// Allocator targeting StickS3's 8 MB OPI PSRAM so math AST nodes stay off internal DRAM
template <typename T>
struct MathPsramAllocator {
  using value_type = T;
  MathPsramAllocator() noexcept = default;
  template <typename U>
  MathPsramAllocator(const MathPsramAllocator<U>&) noexcept {}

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
  bool operator==(const MathPsramAllocator<U>&) const noexcept { return true; }
  template <typename U>
  bool operator!=(const MathPsramAllocator<U>&) const noexcept { return false; }
};

enum MathNodeKind : uint8_t {
  MN_ROW = 0,       // horizontal sequence of children
  MN_TEXT,          // UTF-8 literal text (symbols, variables, numbers, upright funcs)
  MN_SPACE,         // explicit horizontal spacing (width in px)
  MN_FRAC,          // stacked fraction: children = [num, den]
  MN_SQRT,          // root: children = [radicand] or [radicand, index]
  MN_SUPSUB,        // base with optional sub/sup: a = base, b = sub (-1 if none), c = sup (-1 if none)
  MN_BIGOP,         // \sum, \prod, \int, \lim with optional sub (b) & sup (c)
  MN_DELIM,         // auto-scaling \left ... \right : children = [inner], text = left/right char codes
  MN_ACCENT,        // \overline, \underline, \vec, \hat, \bar, \dot : children = [inner]
  MN_BINOM,         // \binom{n}{k} : children = [n, k]
  MN_MATRIX,        // cases, pmatrix, bmatrix, vmatrix, array : cells stored row-major
  MN_BOXED,         // \boxed{...} : children = [inner]
  MN_OVERUNDER,     // \overset{top}{base} / \underset{bot}{base} : a = base, b = bot, c = top
};

enum BigOpKind : uint8_t {
  BO_SUM = 0,
  BO_PROD,
  BO_INT,
  BO_LIM,
};

enum AccentKind : uint8_t {
  ACC_OVERLINE = 0,
  ACC_UNDERLINE,
  ACC_VEC,
  ACC_HAT,
  ACC_BAR,
  ACC_DOT,
  ACC_WIDEHAT,
  ACC_OVERARROW,
  ACC_TILDE,
  ACC_DDOT,
};

enum MatrixKind : uint8_t {
  MAT_CASES = 0,
  MAT_PAREN,
  MAT_BRACKET,
  MAT_VERT,
  MAT_PLAIN,
  MAT_ARRAY,
  MAT_BRACE,
  MAT_DVERT,
};

struct MathNode {
  MathNodeKind kind = MN_ROW;
  uint8_t subKind   = 0;     // BigOpKind / AccentKind / MatrixKind / extra flags
  bool upright      = false; // for \text, \mathrm, \sin, etc.
  bool operatorGap  = false; // add thin padding around binary/rel operators

  // Delimiter characters for MN_DELIM ('(', ')', '[', ']', '{', '}', '|', '.'=none)
  char leftDelim  = '(';
  char rightDelim = ')';

  // Text payload (UTF-8)
  String text;

  // Child indices inside owning MathExpr::nodes
  int32_t a = -1;
  int32_t b = -1;
  int32_t c = -1;
  std::vector<int32_t, MathPsramAllocator<int32_t>> children;

  // Matrix dimensions (MN_MATRIX)
  uint16_t rows = 0;
  uint16_t cols = 0;

  // Computed layout metrics (pixels, relative to node's baseline!)
  int16_t width   = 0;
  int16_t ascent  = 0; // height above baseline (>=0)
  int16_t descent = 0; // depth below baseline (>=0)
  FontLevel level = FONT_BODY;
  bool display    = false;

  // Cached sub-layout offsets for matrix columns/rows & array borders
  std::vector<int16_t, MathPsramAllocator<int16_t>> colWidths;
  std::vector<int16_t, MathPsramAllocator<int16_t>> rowAscents;
  std::vector<int16_t, MathPsramAllocator<int16_t>> rowDescents;
  std::vector<uint8_t, MathPsramAllocator<uint8_t>> colSeps;   // size cols+1: 0=none, 1='|', 2='||'
  std::vector<uint8_t, MathPsramAllocator<uint8_t>> rowHlines; // size rows+1: horizontal rule before row r (and after last row)
};

struct MathExpr {
  std::vector<MathNode, MathPsramAllocator<MathNode>> nodes;
  int32_t root    = -1;
  int16_t width   = 0;
  int16_t ascent  = 0;
  int16_t descent = 0;
  FontLevel baseLevel = FONT_BODY;
  bool displayMode    = false;

  void clear() {
    nodes.clear();
    root = -1;
    width = ascent = descent = 0;
  }

  int32_t addNode(MathNodeKind kind) {
    if (nodes.size() >= MAX_MATH_NODES) return -1;
    MathNode n;
    n.kind = kind;
    nodes.push_back(std::move(n));
    return (int32_t)nodes.size() - 1;
  }
};

namespace MathEngine {

// Parse a LaTeX math string into expr
bool parse(const char* src, size_t len, MathExpr& expr);
inline bool parse(const String& src, MathExpr& expr) {
  return parse(src.c_str(), src.length(), expr);
}

// Compute exact pixel bounding box (width, ascent, descent) bottom-up
void layout(MathExpr& expr, FontLevel baseLevel, bool displayMode);

// Draw formula with left edge at x and mathematical baseline at baselineY
void draw(M5Canvas& canvas, const MathExpr& expr, int32_t x, int32_t baselineY,
          uint32_t fgColor, uint32_t dimColor);

} // namespace MathEngine
