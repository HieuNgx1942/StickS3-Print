#pragma once
#include <stdint.h>
#include <vector>
#include <M5Unified.h>
#include "types.h"

enum DiagramKind : uint8_t {
  DIAG_PLOT = 0,
  DIAG_BBT,
  DIAG_CHART,
  DIAG_GEO,
};

struct PlotPoint {
  float x = 0.0f;
  float y = 0.0f;
  String label;
};

struct ChartItem {
  String label;
  float value = 0.0f;
};

struct DiagramBox {
  DiagramKind kind = DIAG_PLOT;
  String title;
  int16_t width = 220;
  int16_t height = 110;

  // DIAG_PLOT
  String expr1;
  String expr2;
  String expr3;
  float xMin = -5.0f, xMax = 5.0f;
  float yMin = -5.0f, yMax = 5.0f;
  bool autoY = true;
  std::vector<PlotPoint> points;

  // DIAG_BBT (Bảng biến thiên)
  std::vector<String> bbtX;
  std::vector<String> bbtDY;
  std::vector<String> bbtY;

  // DIAG_CHART
  String chartType = "bar"; // bar | line | pie
  std::vector<ChartItem> items;

  // DIAG_GEO
  String shape = "cn";
  std::vector<String> labels;
};

namespace DiagramEngine {

// Detect fenced block language: plot, graph, bbt, variation, chart, geo, shape
bool isDiagramLang(const String& lang);

// Parse fenced block content into DiagramBox sized to maxW
bool parse(const String& lang, const String& body, int maxW, DiagramBox& out);

// Render vector diagram onto canvas with top-left at (x, y)
void draw(M5Canvas& canvas, const DiagramBox& box, int32_t x, int32_t y, const ThemeColors& th);

} // namespace DiagramEngine
