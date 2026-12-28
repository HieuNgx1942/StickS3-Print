#include "diagram_engine.h"
#include "font_manager.h"
#include <math.h>
#include <stdlib.h>
#include <ctype.h>
#include <algorithm>

namespace DiagramEngine {

static constexpr float PI_VAL = 3.14159265f;
static constexpr float E_VAL  = 2.71828183f;

// =========================================================================
// Safe Recursive-Descent Math Expression Evaluator for Function Plots
// Supports +, -, *, /, ^, unary -, parens, x, pi, e, sin, cos, tan, sqrt,
// abs, ln, log, exp, implicit multiplication (2x, 3(x+1), xsin(x))
// =========================================================================
class ExprEval {
public:
  ExprEval(const String& s) : _s(s), _pos(0), _x(0.0f), _err(false) {}

  float eval(float x, bool& ok) {
    _pos = 0;
    _x = x;
    _err = false;
    float v = parseAddSub(0);
    skipWs();
    if (_pos < _s.length() || !isfinite(v) || _err) {
      ok = false;
      return 0.0f;
    }
    ok = true;
    return v;
  }

private:
  const String& _s;
  size_t _pos;
  float _x;
  bool _err;

  void skipWs() {
    while (_pos < _s.length() && isspace((unsigned char)_s[_pos])) _pos++;
  }

  char peek() {
    skipWs();
    return (_pos < _s.length()) ? _s[_pos] : '\0';
  }

  bool matchChar(char c) {
    skipWs();
    if (_pos < _s.length() && _s[_pos] == c) {
      _pos++;
      return true;
    }
    return false;
  }

  float parseAddSub(int depth) {
    if (depth > 16) { _err = true; return 0.0f; }
    float left = parseMulDiv(depth + 1);
    while (!_err) {
      if (matchChar('+')) left += parseMulDiv(depth + 1);
      else if (matchChar('-')) left -= parseMulDiv(depth + 1);
      else break;
    }
    return left;
  }

  bool startsImplicitFactor() {
    char c = peek();
    return (c == '(' || isalpha((unsigned char)c));
  }

  float parseMulDiv(int depth) {
    if (depth > 16) { _err = true; return 0.0f; }
    float left = parseUnary(depth + 1);
    while (!_err) {
      if (matchChar('*')) {
        left *= parseUnary(depth + 1);
      } else if (matchChar('/')) {
        float r = parseUnary(depth + 1);
        if (fabsf(r) < 1e-6f) { _err = true; return 0.0f; }
        left /= r;
      } else if (startsImplicitFactor()) {
        left *= parseUnary(depth + 1);
      } else {
        break;
      }
    }
    return left;
  }

  float parseUnary(int depth) {
    if (depth > 16) { _err = true; return 0.0f; }
    if (matchChar('+')) return parseUnary(depth + 1);
    if (matchChar('-')) return -parseUnary(depth + 1);
    return parsePow(depth + 1);
  }

  float parsePow(int depth) {
    if (depth > 16) { _err = true; return 0.0f; }
    float base = parsePrimary(depth + 1);
    if (!_err && matchChar('^')) {
      float expv = parseUnary(depth + 1);
      // Avoid NaN on negative base with integer exponent (e.g. (-2)^3)
      if (base < 0.0f && fabsf(expv - roundf(expv)) < 1e-4f) {
        int n = (int)roundf(expv);
        float p = powf(-base, (float)n);
        base = (n & 1) ? -p : p;
      } else {
        base = powf(base, expv);
      }
    }
    return base;
  }

  float parsePrimary(int depth) {
    if (depth > 16) { _err = true; return 0.0f; }
    skipWs();
    if (_pos >= _s.length()) { _err = true; return 0.0f; }

    char c = _s[_pos];
    if (c == '(') {
      _pos++;
      float v = parseAddSub(depth + 1);
      if (!matchChar(')')) { _err = true; return 0.0f; }
      return v;
    }

    if (isdigit((unsigned char)c) || c == '.') {
      size_t start = _pos;
      while (_pos < _s.length() && (isdigit((unsigned char)_s[_pos]) || _s[_pos] == '.')) _pos++;
      return _s.substring(start, _pos).toFloat();
    }

    if (isalpha((unsigned char)c)) {
      size_t start = _pos;
      while (_pos < _s.length() && isalpha((unsigned char)_s[_pos])) _pos++;
      String id = _s.substring(start, _pos);
      id.toLowerCase();

      if (id == "x") return _x;
      if (id == "pi") return PI_VAL;
      if (id == "e") return E_VAL;

      // Functions
      float arg = 0.0f;
      if (matchChar('(')) {
        arg = parseAddSub(depth + 1);
        if (!matchChar(')')) { _err = true; return 0.0f; }
      } else {
        arg = parsePrimary(depth + 1);
      }
      if (_err) return 0.0f;

      if (id == "sin") return sinf(arg);
      if (id == "cos") return cosf(arg);
      if (id == "tan") {
        float cs = cosf(arg);
        if (fabsf(cs) < 1e-4f) { _err = true; return 0.0f; }
        return sinf(arg) / cs;
      }
      if (id == "cot") {
        float sn = sinf(arg);
        if (fabsf(sn) < 1e-4f) { _err = true; return 0.0f; }
        return cosf(arg) / sn;
      }
      if (id == "asin" || id == "arcsin") {
        if (arg < -1.0f || arg > 1.0f) { _err = true; return 0.0f; }
        return asinf(arg);
      }
      if (id == "acos" || id == "arccos") {
        if (arg < -1.0f || arg > 1.0f) { _err = true; return 0.0f; }
        return acosf(arg);
      }
      if (id == "atan" || id == "arctan") return atanf(arg);
      if (id == "sqrt") {
        if (arg < 0.0f) { _err = true; return 0.0f; }
        return sqrtf(arg);
      }
      if (id == "cbrt") return cbrtf(arg);
      if (id == "floor") return floorf(arg);
      if (id == "ceil") return ceilf(arg);
      if (id == "abs") return fabsf(arg);
      if (id == "ln") {
        if (arg <= 0.0f) { _err = true; return 0.0f; }
        return logf(arg);
      }
      if (id == "log") {
        if (arg <= 0.0f) { _err = true; return 0.0f; }
        return log10f(arg);
      }
      if (id == "exp") return expf(std::clamp(arg, -20.0f, 20.0f));
      _err = true;
      return 0.0f;
    }

    _err = true;
    return 0.0f;
  }
};

// =========================================================================
// Helpers
// =========================================================================
static int findMatchingDelim(const String& s, int openIdx, char openCh, char closeCh) {
  int depth = 0;
  for (int i = openIdx; i < (int)s.length(); i++) {
    if (s[i] == openCh) depth++;
    else if (s[i] == closeCh) {
      depth--;
      if (depth == 0) return i;
    }
  }
  return -1;
}

static String expandLatexExpr(String s, int depth = 0) {
  if (depth > 6) return s;

  // \frac{A}{B} -> ((A)/(B))
  int pos = 0;
  int guardFrac = 0;
  while (guardFrac++ < 16 && (pos = s.indexOf("\\frac", pos)) >= 0) {
    int p = pos + 5;
    while (p < (int)s.length() && isspace((unsigned char)s[p])) p++;
    if (p < (int)s.length() && s[p] == '{') {
      int endA = findMatchingDelim(s, p, '{', '}');
      if (endA > p) {
        int q = endA + 1;
        while (q < (int)s.length() && isspace((unsigned char)s[q])) q++;
        if (q < (int)s.length() && s[q] == '{') {
          int endB = findMatchingDelim(s, q, '{', '}');
          if (endB > q) {
            String A = expandLatexExpr(s.substring(p + 1, endA), depth + 1);
            String B = expandLatexExpr(s.substring(q + 1, endB), depth + 1);
            String rep = "((" + A + ")/(" + B + "))";
            s = s.substring(0, pos) + rep + s.substring(endB + 1);
            pos += rep.length();
            continue;
          }
        }
      }
    }
    pos += 5;
  }

  // \sqrt[n]{A} -> ((A)^(1/(n))) and \sqrt{A} -> sqrt(A)
  pos = 0;
  int guardSqrt = 0;
  while (guardSqrt++ < 16 && (pos = s.indexOf("\\sqrt", pos)) >= 0) {
    int p = pos + 5;
    while (p < (int)s.length() && isspace((unsigned char)s[p])) p++;
    String idxExpr;
    if (p < (int)s.length() && s[p] == '[') {
      int endN = findMatchingDelim(s, p, '[', ']');
      if (endN > p) {
        idxExpr = expandLatexExpr(s.substring(p + 1, endN), depth + 1);
        p = endN + 1;
        while (p < (int)s.length() && isspace((unsigned char)s[p])) p++;
      }
    }
    if (p < (int)s.length() && s[p] == '{') {
      int endA = findMatchingDelim(s, p, '{', '}');
      if (endA > p) {
        String A = expandLatexExpr(s.substring(p + 1, endA), depth + 1);
        String rep;
        if (idxExpr == "3") rep = "cbrt(" + A + ")";
        else if (idxExpr.length() > 0) rep = "((" + A + ")^(1/(" + idxExpr + ")))";
        else rep = "sqrt(" + A + ")";
        s = s.substring(0, pos) + rep + s.substring(endA + 1);
        pos += rep.length();
        continue;
      }
    }
    pos += 5;
  }

  // \log_{b}(A) or log_2(x) -> (ln(A)/ln(b))
  pos = 0;
  int guardLog = 0;
  while (guardLog++ < 16 && (pos = s.indexOf("log_", pos)) >= 0) {
    int p = pos + 4;
    String base;
    if (p < (int)s.length() && s[p] == '{') {
      int endB = findMatchingDelim(s, p, '{', '}');
      if (endB > p) { base = expandLatexExpr(s.substring(p + 1, endB), depth + 1); p = endB + 1; }
    } else {
      int st = p;
      while (p < (int)s.length() && (isdigit((unsigned char)s[p]) || s[p] == '.')) p++;
      base = s.substring(st, p);
    }
    while (p < (int)s.length() && isspace((unsigned char)s[p])) p++;
    if (base.length() > 0 && p < (int)s.length() && s[p] == '(') {
      int endA = findMatchingDelim(s, p, '(', ')');
      if (endA > p) {
        String A = expandLatexExpr(s.substring(p + 1, endA), depth + 1);
        String rep = "(ln(" + A + ")/ln(" + base + "))";
        int cutStart = (pos > 0 && s[pos - 1] == '\\') ? (pos - 1) : pos;
        s = s.substring(0, cutStart) + rep + s.substring(endA + 1);
        pos = cutStart + rep.length();
        continue;
      }
    }
    pos += 4;
  }

  // e^{A} -> exp(A)
  pos = 0;
  int guardExp = 0;
  while (guardExp++ < 16 && (pos = s.indexOf("e^{", pos)) >= 0) {
    bool prevIsAlpha = (pos > 0 && isalpha((unsigned char)s[pos - 1]));
    if (!prevIsAlpha) {
      int endA = findMatchingDelim(s, pos + 2, '{', '}');
      if (endA > pos + 2) {
        String A = expandLatexExpr(s.substring(pos + 3, endA), depth + 1);
        String rep = "exp(" + A + ")";
        s = s.substring(0, pos) + rep + s.substring(endA + 1);
        pos += rep.length();
        continue;
      }
    }
    pos += 3;
  }

  return s;
}

static String cleanMathExpr(String s) {
  s.trim();
  if (s.length() > 256) s = s.substring(0, 256);
  s.replace("$", "");
  s.replace("−", "-");
  s.replace("×", "*");
  s.replace("·", "*");
  s.replace("⋅", "*");
  s.replace("÷", "/");
  s.replace("π", "pi");
  s.replace("²", "^2");
  s.replace("³", "^3");
  s.replace("⁴", "^4");
  s.replace("\\left|", "|");
  s.replace("\\right|", "|");
  s.replace("\\left", "");
  s.replace("\\right", "");
  s.replace("\\dfrac", "\\frac");
  s.replace("\\tfrac", "\\frac");
  s.replace("\\cdot", "*");
  s.replace("\\times", "*");
  s.replace("\\div", "/");
  s.replace("\\pi", "pi");
  s.replace("\\,", "");
  s.replace("\\;", "");
  s.replace("\\ ", "");

  s = expandLatexExpr(s, 0);

  // Convert paired |A| -> abs(A)
  int guardAbs = 0;
  while (guardAbs++ < 16) {
    int p1 = s.indexOf('|');
    if (p1 < 0) break;
    int p2 = s.indexOf('|', p1 + 1);
    if (p2 < 0) { s.replace("|", ""); break; }
    String inner = s.substring(p1 + 1, p2);
    s = s.substring(0, p1) + "abs(" + inner + ")" + s.substring(p2 + 1);
  }

  s.replace("{", "(");
  s.replace("}", ")");
  s.replace("\\", "");
  s.trim();
  return s;
}

static void formatAxisNum(float v, char* buf, size_t sz) {
  if (fabsf(v) < 0.05f) {
    snprintf(buf, sz, "0");
  } else if (fabsf(v - roundf(v)) < 0.06f) {
    snprintf(buf, sz, "%d", (int)roundf(v));
  } else {
    snprintf(buf, sz, "%.1f", v);
  }
}

static bool parseRange(const String& raw, float& a, float& b) {
  String s = raw;
  s.replace("−", "-");
  int sep = s.indexOf("..");
  int sepLen = 2;
  if (sep < 0) { sep = s.indexOf(","); sepLen = 1; }
  if (sep < 0) { sep = s.indexOf("to"); sepLen = 2; }
  if (sep < 0) return false;
  float v1 = s.substring(0, sep).toFloat();
  float v2 = s.substring(sep + sepLen).toFloat();
  if (!isfinite(v1) || !isfinite(v2) || v2 <= v1 || (v2 - v1) > 1e6f) return false;
  a = v1;
  b = v2;
  return true;
}

static std::vector<String> splitPipe(const String& raw) {
  std::vector<String> out;
  size_t i = 0, len = raw.length();
  while (i < len) {
    if (raw[i] == '|' && i + 1 < len && raw[i + 1] == '|') {
      out.push_back("||");
      i += 2;
      continue;
    }
    if (raw[i] == '|') {
      i++;
      continue;
    }
    size_t start = i;
    while (i < len && raw[i] != '|') i++;
    String cell = raw.substring(start, i);
    cell.trim();
    if (cell.length() > 0) out.push_back(cell);
  }
  return out;
}

static String normalizeBbtToken(String t) {
  t.trim();
  t.replace("-oo", "-∞");
  t.replace("+oo", "+∞");
  t.replace("-inf", "-∞");
  t.replace("+inf", "+∞");
  t.replace("\\infty", "∞");
  t.replace("−", "-");
  t.replace("\\nearrow", "/");
  t.replace("\\searrow", "\\");
  t.replace("↗", "/");
  t.replace("↘", "\\");
  return t;
}

static void drawDashedLine(M5Canvas& cv, int32_t x0, int32_t y0, int32_t x1, int32_t y1, uint32_t col) {
  int32_t dx = abs(x1 - x0), dy = abs(y1 - y0);
  int32_t steps = std::max(dx, dy);
  if (steps == 0) { cv.drawPixel(x0, y0, col); return; }
  for (int32_t i = 0; i <= steps; i++) {
    if ((i / 3) % 2 == 0) {
      int32_t px = x0 + (int32_t)((int64_t)(x1 - x0) * i / steps);
      int32_t py = y0 + (int32_t)((int64_t)(y1 - y0) * i / steps);
      cv.drawPixel(px, py, col);
    }
  }
}

static void drawCardFrame(M5Canvas& cv, int32_t x, int32_t y, int32_t w, int32_t h,
                          const String& title, const ThemeColors& th) {
  cv.fillRoundRect(x, y, w, h, 7, th.glassCard);
  cv.drawRoundRect(x, y, w, h, 7, th.menuBorder);
  cv.drawFastHLine(x + 5, y + 1, std::max<int32_t>(1, w - 10), th.glassSheen);
  if (title.length() > 0) {
    FontMgr::drawUtf8Px(cv, title.c_str(), x + 7, y + 12, th.heading, 10);
    cv.drawFastHLine(x + 5, y + 15, w - 10, th.rule);
  }
}

// =========================================================================
// Public: Language check & Parser
// =========================================================================
bool isDiagramLang(const String& lang) {
  String l = lang;
  l.trim();
  l.toLowerCase();
  return l == "plot" || l == "graph" || l == "bbt" || l == "variation" ||
         l == "chart" || l == "geo" || l == "shape";
}

bool parse(const String& lang, const String& body, int maxW, DiagramBox& out) {
  out = DiagramBox();
  String l = lang;
  l.trim();
  l.toLowerCase();

  int w = std::clamp(maxW, 120, 226);
  out.width = (int16_t)w;

  if (l == "plot" || l == "graph") out.kind = DIAG_PLOT;
  else if (l == "bbt" || l == "variation") out.kind = DIAG_BBT;
  else if (l == "chart") out.kind = DIAG_CHART;
  else if (l == "geo" || l == "shape") out.kind = DIAG_GEO;
  else return false;

  const char* s = body.c_str();
  size_t len = body.length();
  size_t pos = 0;

  while (pos < len) {
    size_t nl = pos;
    while (nl < len && s[nl] != '\n') nl++;
    String line = body.substring(pos, nl);
    pos = (nl < len) ? nl + 1 : len;
    line.trim();
    if (line.length() == 0) continue;

    String lower = line;
    lower.toLowerCase();

    if (lower.startsWith("title:")) {
      out.title = line.substring(6);
      out.title.trim();
      continue;
    }

    if (out.kind == DIAG_PLOT) {
      if (lower.startsWith("y=") || lower.startsWith("y =") ||
          lower.startsWith("f(x)=") || lower.startsWith("f(x) =")) {
        int eq = line.indexOf('=');
        out.expr1 = cleanMathExpr(line.substring(eq + 1));
      } else if (lower.startsWith("y1=") || lower.startsWith("y1 =")) {
        int eq = line.indexOf('=');
        out.expr1 = cleanMathExpr(line.substring(eq + 1));
      } else if (lower.startsWith("y2=") || lower.startsWith("y2 =") ||
                 lower.startsWith("g(x)=") || lower.startsWith("g(x) =")) {
        int eq = line.indexOf('=');
        out.expr2 = cleanMathExpr(line.substring(eq + 1));
      } else if (lower.startsWith("y3=") || lower.startsWith("y3 =") ||
                 lower.startsWith("h(x)=") || lower.startsWith("h(x) =")) {
        int eq = line.indexOf('=');
        out.expr3 = cleanMathExpr(line.substring(eq + 1));
      } else if (lower.startsWith("x:") || lower.startsWith("x=")) {
        parseRange(line.substring(2), out.xMin, out.xMax);
      } else if (lower.startsWith("y:")) {
        if (parseRange(line.substring(2), out.yMin, out.yMax)) out.autoY = false;
      } else if (lower.startsWith("points:")) {
        String pts = line.substring(7);
        size_t pi = 0;
        while (pi < pts.length()) {
          int op = pts.indexOf('(', pi);
          if (op < 0) break;
          int cl = pts.indexOf(')', op);
          if (cl < 0) break;
          String pair = pts.substring(op + 1, cl);
          int cm = pair.indexOf(',');
          if (cm > 0 && out.points.size() < 64) {
            PlotPoint pp;
            pp.x = pair.substring(0, cm).toFloat();
            pp.y = pair.substring(cm + 1).toFloat();
            out.points.push_back(pp);
          }
          pi = cl + 1;
        }
      } else if (out.expr1.length() == 0) {
        out.expr1 = cleanMathExpr(line);
      }
    } else if (out.kind == DIAG_BBT) {
      if (lower.startsWith("x:") || lower.startsWith("x|")) {
        auto parts = splitPipe(line.substring(2));
        for (auto& pt : parts) if (out.bbtX.size() < 32) out.bbtX.push_back(normalizeBbtToken(pt));
      } else if (lower.startsWith("y':") || lower.startsWith("f':") ||
                 lower.startsWith("y'|") || lower.startsWith("f'|")) {
        int sep = line.indexOf(':');
        if (sep < 0) sep = line.indexOf('|');
        auto parts = splitPipe(line.substring(sep + 1));
        for (auto& pt : parts) if (out.bbtDY.size() < 32) out.bbtDY.push_back(normalizeBbtToken(pt));
      } else if (lower.startsWith("y:") || lower.startsWith("f:") ||
                 lower.startsWith("y|") || lower.startsWith("f|")) {
        int sep = line.indexOf(':');
        if (sep < 0) sep = line.indexOf('|');
        auto parts = splitPipe(line.substring(sep + 1));
        for (auto& pt : parts) if (out.bbtY.size() < 32) out.bbtY.push_back(normalizeBbtToken(pt));
      }
    } else if (out.kind == DIAG_CHART) {
      if (lower.startsWith("type:")) {
        out.chartType = line.substring(5);
        out.chartType.trim();
        out.chartType.toLowerCase();
      } else if (lower.startsWith("data:")) {
        String raw = line.substring(5);
        size_t di = 0;
        while (di < raw.length()) {
          int cm = raw.indexOf(',', di);
          String tok = (cm < 0) ? raw.substring(di) : raw.substring(di, cm);
          di = (cm < 0) ? raw.length() : cm + 1;
          tok.trim();
          int eq = tok.indexOf('=');
          if (eq < 0) eq = tok.indexOf(':');
          if (eq > 0 && out.items.size() < 32) {
            ChartItem it;
            it.label = tok.substring(0, eq); it.label.trim();
            it.value = tok.substring(eq + 1).toFloat();
            out.items.push_back(it);
          }
        }
      } else {
        int eq = line.indexOf('=');
        if (eq > 0 && out.items.size() < 32) {
          ChartItem it;
          it.label = line.substring(0, eq); it.label.trim();
          it.value = line.substring(eq + 1).toFloat();
          out.items.push_back(it);
        }
      }
    } else if (out.kind == DIAG_GEO) {
      if (lower.startsWith("shape:") || lower.startsWith("hinh:")) {
        int sep = line.indexOf(':');
        out.shape = line.substring(sep + 1);
        out.shape.trim();
        out.shape.toLowerCase();
      } else if (lower.startsWith("labels:") || lower.startsWith("label:")) {
        int sep = line.indexOf(':');
        String raw = line.substring(sep + 1);
        size_t li = 0;
        while (li < raw.length()) {
          int cm = raw.indexOf(',', li);
          String tok = (cm < 0) ? raw.substring(li) : raw.substring(li, cm);
          li = (cm < 0) ? raw.length() : cm + 1;
          tok.trim();
          if (tok.length() > 0 && out.labels.size() < 32) out.labels.push_back(tok);
        }
      }
    }
  }

  // Compute optimal height & robust trimmed auto-fit Y range for plots
  if (out.kind == DIAG_PLOT) {
    if (out.expr1.length() == 0) return false;
    out.height = (int16_t)(out.title.length() ? 116 : 102);
    if (out.autoY) {
      ExprEval ev1(out.expr1);
      bool has2 = out.expr2.length() > 0;
      bool has3 = out.expr3.length() > 0;
      ExprEval ev2(out.expr2);
      ExprEval ev3(out.expr3);
      std::vector<float> vals;
      vals.reserve(240);
      int samples = 160;
      auto pushSample = [&](float yv) {
        if (isfinite(yv) && fabsf(yv) <= 40.0f) vals.push_back(yv);
      };
      for (int i = 0; i <= samples; i++) {
        float xv = out.xMin + (out.xMax - out.xMin) * i / samples;
        bool ok = false;
        float yv = ev1.eval(xv, ok);
        if (ok) pushSample(yv);
        if (has2) {
          bool ok2 = false;
          float yv2 = ev2.eval(xv, ok2);
          if (ok2) pushSample(yv2);
        }
        if (has3) {
          bool ok3 = false;
          float yv3 = ev3.eval(xv, ok3);
          if (ok3) pushSample(yv3);
        }
      }
      float mn = -4.0f, mx = 4.0f;
      if (!vals.empty()) {
        std::sort(vals.begin(), vals.end());
        if (vals.size() > 24) {
          // Percentile trim prevents vertical asymptote spikes from squashing curves flat
          size_t lo = vals.size() / 25;
          size_t hi = vals.size() - 1 - lo;
          mn = vals[lo];
          mx = vals[hi];
          // Keep origin visible when curves stay near it
          if (mn > 0.0f && mn < (mx - mn) * 0.45f) mn = 0.0f;
          if (mx < 0.0f && -mx < (mx - mn) * 0.45f) mx = 0.0f;
        } else {
          mn = vals.front();
          mx = vals.back();
        }
      }
      if (mx - mn < 1.2f) {
        float mid = (mx + mn) * 0.5f;
        mn = mid - 1.2f;
        mx = mid + 1.2f;
      }
      float pad = std::max(0.6f, (mx - mn) * 0.16f);
      out.yMin = mn - pad;
      out.yMax = mx + pad;
    }
    return true;
  }

  if (out.kind == DIAG_BBT) {
    if (out.bbtX.empty() && out.bbtDY.empty() && out.bbtY.empty()) return false;
    out.height = (int16_t)(out.title.length() ? 94 : 80);
    return true;
  }

  if (out.kind == DIAG_CHART) {
    if (out.items.empty()) return false;
    out.height = (int16_t)(out.title.length() ? 104 : 90);
    return true;
  }

  if (out.kind == DIAG_GEO) {
    out.height = (int16_t)(out.title.length() ? 104 : 90);
    return true;
  }

  return false;
}

// =========================================================================
// Renderers
// =========================================================================
static void drawPlot(M5Canvas& cv, const DiagramBox& b, int32_t x, int32_t y, const ThemeColors& th) {
  drawCardFrame(cv, x, y, b.width, b.height, b.title, th);
  int32_t topPad = b.title.length() ? 19 : 7;
  int32_t px0 = x + 12, py0 = y + topPad;
  int32_t pw = b.width - 22, ph = b.height - topPad - 13;
  if (pw < 30 || ph < 30) return;

  float xSpan = b.xMax - b.xMin;
  float ySpan = b.yMax - b.yMin;
  if (!isfinite(xSpan) || !isfinite(ySpan) || xSpan <= 1e-5f || ySpan <= 1e-5f) return;

  auto mapXf = [&](float xv) -> float {
    return (float)px0 + (xv - b.xMin) * (float)pw / xSpan;
  };
  auto mapYf = [&](float yv) -> float {
    return (float)(py0 + ph) - (yv - b.yMin) * (float)ph / ySpan;
  };
  auto mapX = [&](float xv) -> int32_t { return (int32_t)lroundf(mapXf(xv)); };
  auto mapY = [&](float yv) -> int32_t { return (int32_t)lroundf(mapYf(yv)); };

  // Subtle grid
  int gxCount = 4, gyCount = 4;
  for (int i = 0; i <= gxCount; i++) {
    int32_t gx = px0 + (pw * i) / gxCount;
    cv.drawFastVLine(gx, py0, ph, th.scrollTrack);
  }
  for (int i = 0; i <= gyCount; i++) {
    int32_t gy = py0 + (ph * i) / gyCount;
    cv.drawFastHLine(px0, gy, pw, th.scrollTrack);
  }

  // Ox & Oy axes
  bool hasOx = (b.yMin <= 0.0f && b.yMax >= 0.0f);
  bool hasOy = (b.xMin <= 0.0f && b.xMax >= 0.0f);
  int32_t oxY = hasOx ? mapY(0.0f) : (py0 + ph);
  int32_t oyX = hasOy ? mapX(0.0f) : px0;
  cv.drawFastHLine(px0, oxY, pw, th.statusFg);
  cv.drawFastVLine(oyX, py0, ph, th.statusFg);
  // Axis arrows
  cv.drawLine(px0 + pw - 3, oxY - 2, px0 + pw, oxY, th.statusFg);
  cv.drawLine(px0 + pw - 3, oxY + 2, px0 + pw, oxY, th.statusFg);
  cv.drawLine(oyX - 2, py0 + 3, oyX, py0, th.statusFg);
  cv.drawLine(oyX + 2, py0 + 3, oyX, py0, th.statusFg);
  FontMgr::drawUtf8Px(cv, "x", px0 + pw - 5, std::min(y + b.height - 3, oxY + 9), th.statusFg, 10);
  FontMgr::drawUtf8Px(cv, "y", std::min(x + b.width - 8, oyX + 4), py0 + 8, th.statusFg, 10);

  // Origin & numeric axis scale labels (non-overlapping)
  if (hasOx && hasOy && oyX > px0 + 6 && oyX < px0 + pw - 10 && oxY > py0 + 8 && oxY < py0 + ph - 8) {
    FontMgr::drawUtf8Px(cv, "O", oyX - 8, oxY + 9, th.mathDim, 10);
  }
  char numBuf[12];
  formatAxisNum(b.xMin, numBuf, sizeof(numBuf));
  FontMgr::drawUtf8Px(cv, numBuf, px0, py0 + ph + 10, th.mathDim, 10);
  formatAxisNum(b.xMax, numBuf, sizeof(numBuf));
  int xmaxW = FontMgr::measureUtf8Px(numBuf, 10);
  FontMgr::drawUtf8Px(cv, numBuf, px0 + pw - xmaxW, py0 + ph + 10, th.mathDim, 10);
  formatAxisNum(b.yMax, numBuf, sizeof(numBuf));
  FontMgr::drawUtf8Px(cv, numBuf, px0 + 2, py0 + 8, th.mathDim, 10);
  formatAxisNum(b.yMin, numBuf, sizeof(numBuf));
  FontMgr::drawUtf8Px(cv, numBuf, px0 + 2, py0 + ph - 2, th.mathDim, 10);

  // Track vertical asymptotes to avoid duplicate dashed lines
  std::vector<int32_t> vAsyms;
  auto drawVAsym = [&](int32_t sx) {
    if (sx <= px0 + 1 || sx >= px0 + pw - 1) return;
    for (int32_t ax : vAsyms) {
      if (abs(ax - sx) < 6) return;
    }
    if (vAsyms.size() < 16) vAsyms.push_back(sx);
    drawDashedLine(cv, sx, py0, sx, py0 + ph, th.mathDim);
  };

  // Detect horizontal asymptote on expr1 by probing +/-500 and +/-1000
  if (b.expr1.length() > 0) {
    ExprEval evH(b.expr1);
    auto checkHAsym = [&](float x1, float x2) -> bool {
      bool ok1 = false, ok2 = false;
      float v1 = evH.eval(x1, ok1);
      float v2 = evH.eval(x2, ok2);
      if (ok1 && ok2 && fabsf(v2 - v1) < 0.05f && v2 > b.yMin && v2 < b.yMax && fabsf(v2) > 0.05f) {
        int32_t sy = mapY(v2);
        if (sy > py0 + 2 && sy < py0 + ph - 2) {
          drawDashedLine(cv, px0, sy, px0 + pw, sy, th.mathDim);
          return true;
        }
      }
      return false;
    };
    if (!checkHAsym(500.0f, 1000.0f)) {
      checkHAsym(-500.0f, -1000.0f);
    }
  }

  auto drawCurve = [&](const String& expr, uint32_t color, bool detectAsym) {
    if (expr.length() == 0) return;
    ExprEval ev(expr);
    int32_t totalSteps = pw * 2; // 2x subpixel supersampling
    bool havePrev = false;
    bool prevValid = false;
    float prevXv = 0.0f, prevYv = 0.0f;
    int32_t prevSx = 0, prevSy = 0;

    auto plotSeg = [&](int32_t x0, int32_t y0, int32_t x1, int32_t y1) {
      cv.drawLine(x0, y0, x1, y1, color);
    };

    for (int32_t i = 0; i <= totalSteps; i++) {
      float xv = b.xMin + xSpan * (float)i / (float)totalSteps;
      bool ok = false;
      float yv = ev.eval(xv, ok);
      if (!ok || !isfinite(yv) || yv < b.yMin - ySpan * 1.5f || yv > b.yMax + ySpan * 1.5f) {
        if (detectAsym && prevValid && fabsf(prevYv) > ySpan * 0.4f) {
          drawVAsym(mapX(xv));
        }
        havePrev = false;
        prevValid = false;
        continue;
      }

      int32_t sx = (int32_t)lroundf(mapXf(xv));
      int32_t sy = (int32_t)lroundf(mapYf(yv));
      bool inClip = (sy >= py0 - 2 && sy <= py0 + ph + 2);
      if (!inClip) {
        if (detectAsym && prevValid &&
            ((prevYv > b.yMax && yv < b.yMin) || (prevYv < b.yMin && yv > b.yMax))) {
          drawVAsym(mapX((prevXv + xv) * 0.5f));
        }
        havePrev = false;
        prevXv = xv; prevYv = yv; prevValid = true;
        continue;
      }

      sy = std::clamp<int32_t>(sy, py0, py0 + ph);

      // Vertical asymptote jump check
      bool isPoleJump = (havePrev && ((prevYv > 0.0f && yv < 0.0f) || (prevYv < 0.0f && yv > 0.0f)) &&
                         fabsf(yv - prevYv) > ySpan * 1.15f);
      if (isPoleJump) {
        if (detectAsym) drawVAsym(mapX((prevXv + xv) * 0.5f));
        havePrev = false;
      }

      if (havePrev && abs(sy - prevSy) < ph * 3 / 4) {
        if (abs(sy - prevSy) > 6) {
          // Adaptive midpoint subdivision for steep smooth curves
          float xm = (prevXv + xv) * 0.5f;
          bool okM = false;
          float ym = ev.eval(xm, okM);
          if (okM && isfinite(ym) && ym >= b.yMin - ySpan * 0.5f && ym <= b.yMax + ySpan * 0.5f) {
            int32_t smx = std::clamp<int32_t>(mapX(xm), px0, px0 + pw);
            int32_t smy = std::clamp<int32_t>(mapY(ym), py0, py0 + ph);
            plotSeg(prevSx, prevSy, smx, smy);
            plotSeg(smx, smy, sx, sy);
          } else {
            plotSeg(prevSx, prevSy, sx, sy);
          }
        } else {
          plotSeg(prevSx, prevSy, sx, sy);
        }
      } else {
        cv.drawPixel(sx, sy, color);
      }

      prevXv = xv;
      prevYv = yv;
      prevSx = sx;
      prevSy = sy;
      havePrev = true;
      prevValid = true;
    }
  };

  cv.setClipRect(px0 - 1, py0 - 1, pw + 2, ph + 2);
  drawCurve(b.expr1, th.accent, true);
  drawCurve(b.expr2, th.math, false);
  drawCurve(b.expr3, 0x22C55E, false);
  cv.clearClipRect();

  // Highlight explicit points OR auto-detect key points (y-intercept, roots, local extrema)
  if (!b.points.empty()) {
    for (const auto& pt : b.points) {
      if (pt.x < b.xMin || pt.x > b.xMax || pt.y < b.yMin || pt.y > b.yMax) continue;
      int32_t sx = mapX(pt.x);
      int32_t sy = mapY(pt.y);
      cv.fillCircle(sx, sy, 2, th.math);
      cv.drawCircle(sx, sy, 3, th.bold);
    }
  } else if (b.expr1.length() > 0) {
    ExprEval evK(b.expr1);
    std::vector<PlotPoint> autoPts;
    // y-intercept
    if (b.xMin < 0.0f && b.xMax > 0.0f) {
      bool ok0 = false;
      float y0 = evK.eval(0.0f, ok0);
      if (ok0 && y0 > b.yMin && y0 < b.yMax) autoPts.push_back({0.0f, y0, ""});
    }
    const int N = 80;
    float px = b.xMin, py = 0.0f, prevSlope = 0.0f;
    bool pok = false, hasSlope = false;
    for (int i = 0; i <= N && autoPts.size() < 5; i++) {
      float cx = b.xMin + xSpan * (float)i / (float)N;
      bool cok = false;
      float cy = evK.eval(cx, cok);
      if (cok && pok && fabsf(cy - py) < ySpan * 0.8f) {
        // Root crossing
        if (((py < 0.0f && cy > 0.0f) || (py > 0.0f && cy < 0.0f)) && fabsf(cy - py) > 1e-6f) {
          float rx = px + (cx - px) * (-py / (cy - py));
          if (fabsf(rx) > xSpan * 0.03f) autoPts.push_back({rx, 0.0f, ""});
        }
        // Local extremum
        float slope = cy - py;
        if (hasSlope && ((prevSlope > 0.0f && slope < 0.0f) || (prevSlope < 0.0f && slope > 0.0f))) {
          if (py > b.yMin && py < b.yMax) {
            bool dup = false;
            for (const auto& ep : autoPts) {
              if (fabsf(ep.x - px) < xSpan * 0.06f && fabsf(ep.y - py) < ySpan * 0.08f) dup = true;
            }
            if (!dup && autoPts.size() < 5) autoPts.push_back({px, py, ""});
          }
        }
        prevSlope = slope;
        hasSlope = true;
      } else {
        hasSlope = false;
      }
      px = cx; py = cy; pok = cok;
    }
    for (const auto& pt : autoPts) {
      if (pt.x < b.xMin || pt.x > b.xMax || pt.y < b.yMin || pt.y > b.yMax) continue;
      int32_t sx = mapX(pt.x);
      int32_t sy = mapY(pt.y);
      cv.fillCircle(sx, sy, 2, th.math);
      cv.drawCircle(sx, sy, 3, th.bold);
    }
  }
}

static void drawBbt(M5Canvas& cv, const DiagramBox& b, int32_t x, int32_t y, const ThemeColors& th) {
  drawCardFrame(cv, x, y, b.width, b.height, b.title, th);
  int32_t topY = y + (b.title.length() ? 18 : 6);
  int32_t botY = y + b.height - 6;
  int32_t innerH = botY - topY;
  int32_t leftColW = 22;
  int32_t rx0 = x + 6;
  int32_t rx1 = x + b.width - 6;
  int32_t dataX0 = rx0 + leftColW;
  int32_t dataW = rx1 - dataX0;

  int32_t r1 = topY;
  int32_t r2 = topY + innerH / 4;
  int32_t r3 = topY + innerH / 2;
  int32_t r4 = botY;

  // Outer border & row dividers
  cv.drawRect(rx0, topY, rx1 - rx0, innerH, th.menuBorder);
  cv.drawFastVLine(dataX0, topY, innerH, th.menuBorder);
  cv.drawFastHLine(rx0, r2, rx1 - rx0, th.menuBorder);
  cv.drawFastHLine(rx0, r3, rx1 - rx0, th.menuBorder);

  FontMgr::drawUtf8Px(cv, "x",  rx0 + 7, r1 + (r2 - r1) / 2 + 4, th.heading, 10);
  FontMgr::drawUtf8Px(cv, "y'", rx0 + 6, r2 + (r3 - r2) / 2 + 4, th.heading, 10);
  FontMgr::drawUtf8Px(cv, "y",  rx0 + 7, r3 + (r4 - r3) / 2 + 4, th.heading, 10);

  // Row x
  size_t nx = b.bbtX.size();
  if (nx > 0) {
    for (size_t i = 0; i < nx; i++) {
      int32_t cx = dataX0 + (nx == 1 ? dataW / 2 : (int32_t)(dataW * i / (nx - 1)));
      if (i == 0) cx += 12;
      if (i + 1 == nx && nx > 1) cx -= 12;
      int tw = FontMgr::measureUtf8Px(b.bbtX[i].c_str(), 10);
      FontMgr::drawUtf8Px(cv, b.bbtX[i].c_str(), std::clamp<int32_t>(cx - tw / 2, dataX0 + 2, rx1 - tw - 2),
                          r1 + (r2 - r1) / 2 + 4, th.fg, 10);
    }
  }

  // Row y'
  size_t nd = b.bbtDY.size();
  if (nd > 0) {
    for (size_t i = 0; i < nd; i++) {
      int32_t cx = dataX0 + (int32_t)((dataW * (i + 0.5f)) / nd);
      if (b.bbtDY[i] == "||") {
        cv.drawFastVLine(cx - 1, r2 + 1, r3 - r2 - 1, th.accent);
        cv.drawFastVLine(cx + 1, r2 + 1, r3 - r2 - 1, th.accent);
      } else {
        int tw = FontMgr::measureUtf8Px(b.bbtDY[i].c_str(), 10);
        uint32_t col = (b.bbtDY[i] == "+") ? 0x22C55E : ((b.bbtDY[i] == "-") ? 0xF59E0B : th.bold);
        FontMgr::drawUtf8Px(cv, b.bbtDY[i].c_str(), cx - tw / 2, r2 + (r3 - r2) / 2 + 4, col, 10);
      }
    }
  }

  // Row y with diagonal vector arrows!
  size_t ny = b.bbtY.size();
  if (ny > 0) {
    int32_t yHigh = r3 + 11;
    int32_t yMid  = (r3 + r4) / 2 + 3;
    int32_t yLow  = r4 - 4;
    for (size_t i = 0; i < ny; i++) {
      int32_t cx = dataX0 + (int32_t)((dataW * (i + 0.5f)) / ny);
      const String& tok = b.bbtY[i];
      if (tok == "||") {
        cv.drawFastVLine(cx - 1, r3 + 1, r4 - r3 - 1, th.accent);
        cv.drawFastVLine(cx + 1, r3 + 1, r4 - r3 - 1, th.accent);
      } else if (tok == "/") {
        int32_t x0 = cx - 9, y0 = yLow - 2, x1 = cx + 9, y1 = yHigh - 2;
        cv.drawLine(x0, y0, x1, y1, th.math);
        cv.drawLine(x1 - 4, y1, x1, y1, th.math);
        cv.drawLine(x1, y1, x1, y1 + 4, th.math);
      } else if (tok == "\\") {
        int32_t x0 = cx - 9, y0 = yHigh - 2, x1 = cx + 9, y1 = yLow - 2;
        cv.drawLine(x0, y0, x1, y1, th.math);
        cv.drawLine(x1 - 4, y1, x1, y1, th.math);
        cv.drawLine(x1, y1, x1, y1 - 4, th.math);
      } else if (tok == "_") {
        cv.drawFastHLine(cx - 8, yMid - 2, 16, th.math);
      } else {
        // Place high if flanked by / on left or \ on right; low if opposite
        bool prevUp = (i > 0 && b.bbtY[i - 1] == "/");
        bool nextDown = (i + 1 < ny && b.bbtY[i + 1] == "\\");
        bool prevDown = (i > 0 && b.bbtY[i - 1] == "\\");
        bool nextUp = (i + 1 < ny && b.bbtY[i + 1] == "/");
        int32_t ty = yMid;
        if (prevUp || nextDown || tok == "+∞") ty = yHigh;
        else if (prevDown || nextUp || tok == "-∞") ty = yLow;
        int tw = FontMgr::measureUtf8Px(tok.c_str(), 10);
        FontMgr::drawUtf8Px(cv, tok.c_str(), std::clamp<int32_t>(cx - tw / 2, dataX0 + 2, rx1 - tw - 2),
                            ty, th.bold, 10);
      }
    }
  }
}

static void drawChart(M5Canvas& cv, const DiagramBox& b, int32_t x, int32_t y, const ThemeColors& th) {
  drawCardFrame(cv, x, y, b.width, b.height, b.title, th);
  int32_t topY = y + (b.title.length() ? 20 : 8);
  int32_t botY = y + b.height - 16;
  int32_t px0 = x + 12, px1 = x + b.width - 12;
  int32_t pw = px1 - px0, ph = botY - topY;
  size_t n = std::min<size_t>(b.items.size(), 12);
  if (n == 0 || ph < 20) return;

  float maxV = 0.001f;
  float sumV = 0.0f;
  for (size_t i = 0; i < n; i++) {
    float v = b.items[i].value;
    if (!isfinite(v)) continue;
    if (v > maxV) maxV = v;
    if (v > 0.0f) sumV += v;
  }
  if (!isfinite(maxV) || maxV <= 0.0f) maxV = 1.0f;
  if (!isfinite(sumV)) sumV = 0.0f;
  static const uint32_t palette[6] = { 0x5CC8FF, 0x22C55E, 0xF59E0B, 0xA78BFA, 0xF472B6, 0x94A3B8 };

  if (b.chartType == "pie" && sumV > 0.0f) {
    int32_t r = std::min<int32_t>(ph / 2, 30);
    int32_t cx = px0 + r + 8;
    int32_t cy = topY + ph / 2 + 2;
    float angle = -PI_VAL / 2.0f;
    for (size_t i = 0; i < n; i++) {
      float rawV = b.items[i].value;
      float val = (isfinite(rawV) && rawV > 0.0f) ? rawV : 0.0f;
      float sweep = val * 2.0f * PI_VAL / sumV;
      int steps = std::clamp<int>((int)(sweep * 20), 4, 160);
      uint32_t col = palette[i % 6];
      for (int k = 0; k < steps; k++) {
        float a0 = angle + sweep * k / steps;
        float a1 = angle + sweep * (k + 1) / steps;
        cv.fillTriangle(cx, cy,
                        cx + (int32_t)(cosf(a0) * r), cy + (int32_t)(sinf(a0) * r),
                        cx + (int32_t)(cosf(a1) * r), cy + (int32_t)(sinf(a1) * r), col);
      }
      angle += sweep;
      // Legend on right
      int32_t lx = cx + r + 14;
      int32_t ly = topY + 8 + (int32_t)i * 13;
      if (ly < y + b.height - 4) {
        cv.fillRect(lx, ly - 7, 6, 6, col);
        char lbuf[28];
        snprintf(lbuf, sizeof(lbuf), "%s %.0f%%", b.items[i].label.c_str(), val * 100.0f / sumV);
        FontMgr::drawUtf8Px(cv, lbuf, lx + 9, ly, th.fg, 10);
      }
    }
    return;
  }

  // Baseline axis for bar & line
  cv.drawFastHLine(px0, botY, pw, th.statusFg);
  cv.drawFastVLine(px0, topY, ph, th.statusFg);

  if (b.chartType == "line") {
    int32_t prevX = 0, prevY = 0;
    for (size_t i = 0; i < n; i++) {
      float rawV = b.items[i].value;
      float val = isfinite(rawV) ? rawV : 0.0f;
      int32_t cx = px0 + (n == 1 ? pw / 2 : (int32_t)(pw * (i + 0.5f) / n));
      int32_t cy = botY - (int32_t)((val / maxV) * (ph - 10));
      cy = std::clamp<int32_t>(cy, topY + 2, botY);
      if (i > 0) cv.drawLine(prevX, prevY, cx, cy, th.accent);
      cv.fillCircle(cx, cy, 2, th.bold);
      char vb[16];
      snprintf(vb, sizeof(vb), "%g", val);
      int vw = FontMgr::measureUtf8Px(vb, 10);
      FontMgr::drawUtf8Px(cv, vb, cx - vw / 2, cy - 5, th.math, 10);
      int lw = FontMgr::measureUtf8Px(b.items[i].label.c_str(), 10);
      FontMgr::drawUtf8Px(cv, b.items[i].label.c_str(), cx - lw / 2, botY + 12, th.statusFg, 10);
      prevX = cx;
      prevY = cy;
    }
    return;
  }

  // Bar chart
  int32_t slotW = pw / (int32_t)n;
  int32_t barW = std::clamp<int32_t>(slotW - 8, 8, 28);
  for (size_t i = 0; i < n; i++) {
    float rawV = b.items[i].value;
    float val = (isfinite(rawV) && rawV > 0.0f) ? rawV : 0.0f;
    int32_t bh = std::max<int32_t>(2, (int32_t)((val / maxV) * (ph - 12)));
    int32_t bx = px0 + (int32_t)i * slotW + (slotW - barW) / 2;
    int32_t by = botY - bh;
    cv.fillRoundRect(bx, by, barW, bh, 2, palette[i % 6]);
    char vb[16];
    snprintf(vb, sizeof(vb), "%g", isfinite(rawV) ? rawV : 0.0f);
    int vw = FontMgr::measureUtf8Px(vb, 10);
    FontMgr::drawUtf8Px(cv, vb, bx + (barW - vw) / 2, by - 3, th.bold, 10);
    int lw = FontMgr::measureUtf8Px(b.items[i].label.c_str(), 10);
    FontMgr::drawUtf8Px(cv, b.items[i].label.c_str(), bx + (barW - lw) / 2, botY + 12, th.statusFg, 10);
  }
}

static void drawRightAngle(M5Canvas& cv, int32_t x, int32_t y, int32_t dx, int32_t dy, uint32_t col) {
  cv.drawFastHLine(dx > 0 ? x : x - 5, y + dy, 6, col);
  cv.drawFastVLine(x + dx, dy > 0 ? y : y - 5, 6, col);
}

static void drawGeo(M5Canvas& cv, const DiagramBox& b, int32_t x, int32_t y, const ThemeColors& th) {
  drawCardFrame(cv, x, y, b.width, b.height, b.title, th);
  int32_t topY = y + (b.title.length() ? 20 : 8);
  int32_t botY = y + b.height - 8;
  int32_t cx = x + b.width / 2;
  int32_t cy = (topY + botY) / 2;
  int32_t sh = botY - topY - 10;
  uint32_t fg = th.accent;
  uint32_t dim = th.statusFg;
  String s = b.shape;

  // 2D shapes
  if (s == "vuong" || s == "square") {
    int32_t side = std::min<int32_t>(sh, 54);
    int32_t lx = cx - side / 2, ty = cy - side / 2;
    cv.drawRect(lx, ty, side, side, fg);
    drawRightAngle(cv, lx, ty + side, 5, -5, th.math);
    FontMgr::drawUtf8Px(cv, b.labels.size() > 0 ? b.labels[0].c_str() : "a", cx - 3, ty + side + 11, th.bold, 10);
  } else if (s == "cn" || s == "hcn" || s == "rect" || s == "rectangle") {
    int32_t rw = 96, rh = std::min<int32_t>(sh, 48);
    int32_t lx = cx - rw / 2, ty = cy - rh / 2;
    cv.drawRect(lx, ty, rw, rh, fg);
    drawRightAngle(cv, lx, ty + rh, 5, -5, th.math);
    drawRightAngle(cv, lx + rw, ty + rh, -5, -5, th.math);
    FontMgr::drawUtf8Px(cv, "A", lx - 8, ty + 4, th.bold, 10);
    FontMgr::drawUtf8Px(cv, "B", lx + rw + 3, ty + 4, th.bold, 10);
    FontMgr::drawUtf8Px(cv, "C", lx + rw + 3, ty + rh + 4, th.bold, 10);
    FontMgr::drawUtf8Px(cv, "D", lx - 8, ty + rh + 4, th.bold, 10);
    if (b.labels.size() > 0) FontMgr::drawUtf8Px(cv, b.labels[0].c_str(), cx - 10, ty + rh + 12, th.math, 10);
    if (b.labels.size() > 1) FontMgr::drawUtf8Px(cv, b.labels[1].c_str(), lx + rw + 12, cy + 4, th.math, 10);
  } else if (s == "tamgiacvuong" || s == "righttriangle") {
    int32_t tw = 74, thh = std::min<int32_t>(sh, 50);
    int32_t lx = cx - tw / 2, by = cy + thh / 2;
    cv.drawLine(lx, by, lx, by - thh, fg);
    cv.drawLine(lx, by, lx + tw, by, fg);
    cv.drawLine(lx, by - thh, lx + tw, by, fg);
    drawRightAngle(cv, lx, by, 6, -6, th.math);
    FontMgr::drawUtf8Px(cv, "A", lx - 9, by + 4, th.bold, 10);
    FontMgr::drawUtf8Px(cv, "B", lx - 9, by - thh + 4, th.bold, 10);
    FontMgr::drawUtf8Px(cv, "C", lx + tw + 3, by + 4, th.bold, 10);
  } else if (s == "tamgiac" || s == "triangle") {
    int32_t tw = 80, thh = std::min<int32_t>(sh, 52);
    int32_t by = cy + thh / 2;
    cv.drawTriangle(cx, by - thh, cx - tw / 2, by, cx + tw / 2, by, fg);
    drawDashedLine(cv, cx, by - thh, cx, by, dim);
    FontMgr::drawUtf8Px(cv, "A", cx - 3, by - thh - 2, th.bold, 10);
    FontMgr::drawUtf8Px(cv, "B", cx - tw / 2 - 9, by + 4, th.bold, 10);
    FontMgr::drawUtf8Px(cv, "C", cx + tw / 2 + 3, by + 4, th.bold, 10);
  } else if (s == "tron" || s == "circle") {
    int32_t r = std::min<int32_t>(sh / 2, 28);
    cv.drawCircle(cx, cy, r, fg);
    cv.fillCircle(cx, cy, 2, th.bold);
    cv.drawLine(cx, cy, cx + r, cy, th.math);
    FontMgr::drawUtf8Px(cv, "O", cx - 9, cy + 4, th.bold, 10);
    FontMgr::drawUtf8Px(cv, b.labels.size() > 0 ? b.labels[0].c_str() : "R", cx + r / 2 - 3, cy - 3, th.math, 10);
  } else if (s == "thang" || s == "trapezoid") {
    int32_t thh = std::min<int32_t>(sh, 46);
    int32_t ty = cy - thh / 2, by = cy + thh / 2;
    cv.drawLine(cx - 28, ty, cx + 28, ty, fg);
    cv.drawLine(cx - 48, by, cx + 48, by, fg);
    cv.drawLine(cx - 28, ty, cx - 48, by, fg);
    cv.drawLine(cx + 28, ty, cx + 48, by, fg);
    drawDashedLine(cv, cx - 28, ty, cx - 28, by, dim);
  } else if (s == "hbh" || s == "parallelogram") {
    int32_t thh = std::min<int32_t>(sh, 44);
    int32_t ty = cy - thh / 2, by = cy + thh / 2;
    cv.drawLine(cx - 32, ty, cx + 46, ty, fg);
    cv.drawLine(cx - 46, by, cx + 32, by, fg);
    cv.drawLine(cx - 32, ty, cx - 46, by, fg);
    cv.drawLine(cx + 46, ty, cx + 32, by, fg);
  } else if (s == "thoi" || s == "rhombus") {
    int32_t rx = 44, ry = std::min<int32_t>(sh / 2, 26);
    cv.drawLine(cx, cy - ry, cx + rx, cy, fg);
    cv.drawLine(cx + rx, cy, cx, cy + ry, fg);
    cv.drawLine(cx, cy + ry, cx - rx, cy, fg);
    cv.drawLine(cx - rx, cy, cx, cy - ry, fg);
    drawDashedLine(cv, cx - rx, cy, cx + rx, cy, dim);
    drawDashedLine(cv, cx, cy - ry, cx, cy + ry, dim);
  }
  // 3D solids (with dashed hidden edges!)
  else if (s == "lapphuong" || s == "cube" || s == "hopcn" || s == "box" || s == "cuboid") {
    bool isCube = (s == "lapphuong" || s == "cube");
    int32_t fw = isCube ? 44 : 74;
    int32_t fh = isCube ? 40 : 36;
    int32_t ox = 18, oy = -12;
    int32_t fx = cx - fw / 2 - ox / 2, fy = cy - fh / 2 - oy / 2;
    // Front face
    cv.drawRect(fx, fy, fw, fh, fg);
    // Back visible top & right edges
    cv.drawLine(fx, fy, fx + ox, fy + oy, fg);
    cv.drawLine(fx + fw, fy, fx + fw + ox, fy + oy, fg);
    cv.drawLine(fx + fw, fy + fh, fx + fw + ox, fy + fh + oy, fg);
    cv.drawLine(fx + ox, fy + oy, fx + fw + ox, fy + oy, fg);
    cv.drawLine(fx + fw + ox, fy + oy, fx + fw + ox, fy + fh + oy, fg);
    // Hidden edges
    drawDashedLine(cv, fx, fy + fh, fx + ox, fy + fh + oy, dim);
    drawDashedLine(cv, fx + ox, fy + oy, fx + ox, fy + fh + oy, dim);
    drawDashedLine(cv, fx + ox, fy + fh + oy, fx + fw + ox, fy + fh + oy, dim);
    if (b.labels.size() > 0) FontMgr::drawUtf8Px(cv, b.labels[0].c_str(), fx + fw / 2 - 3, fy + fh + 11, th.math, 10);
    if (b.labels.size() > 1) FontMgr::drawUtf8Px(cv, b.labels[1].c_str(), fx + fw + ox + 3, fy + fh / 2 + 4, th.math, 10);
  } else if (s == "chop" || s == "pyramid") {
    int32_t sx = cx - 4, sy = topY + 6;
    int32_t ax = cx - 36, ay = botY - 8;
    int32_t bx = cx + 18, by = botY - 2;
    int32_t cxp = cx + 44, cyp = botY - 14;
    int32_t dx = cx - 10, dy = botY - 20;
    // Visible edges
    cv.drawLine(sx, sy, ax, ay, fg);
    cv.drawLine(sx, sy, bx, by, fg);
    cv.drawLine(sx, sy, cxp, cyp, fg);
    cv.drawLine(ax, ay, bx, by, fg);
    cv.drawLine(bx, by, cxp, cyp, fg);
    // Hidden edges
    drawDashedLine(cv, sx, sy, dx, dy, dim);
    drawDashedLine(cv, ax, ay, dx, dy, dim);
    drawDashedLine(cv, dx, dy, cxp, cyp, dim);
    FontMgr::drawUtf8Px(cv, "S", sx - 3, sy - 1, th.bold, 10);
    FontMgr::drawUtf8Px(cv, "A", ax - 8, ay + 4, th.bold, 10);
    FontMgr::drawUtf8Px(cv, "B", bx - 2, by + 10, th.bold, 10);
    FontMgr::drawUtf8Px(cv, "C", cxp + 3, cyp + 4, th.bold, 10);
  } else if (s == "langtru" || s == "prism") {
    int32_t dx = 22, dy = -12;
    int32_t lx = cx - 28, by = botY - 8;
    cv.drawTriangle(lx + 18, by - 36, lx, by, lx + 42, by, fg);
    cv.drawLine(lx + 18, by - 36, lx + 18 + dx, by - 36 + dy, fg);
    cv.drawLine(lx + 42, by, lx + 42 + dx, by + dy, fg);
    cv.drawLine(lx + 18 + dx, by - 36 + dy, lx + 42 + dx, by + dy, fg);
    drawDashedLine(cv, lx, by, lx + dx, by + dy, dim);
    drawDashedLine(cv, lx + 18 + dx, by - 36 + dy, lx + dx, by + dy, dim);
    drawDashedLine(cv, lx + dx, by + dy, lx + 42 + dx, by + dy, dim);
  } else if (s == "tru" || s == "cylinder") {
    int32_t rx = 28, ry = 8;
    int32_t ty = topY + 12, by = botY - 12;
    cv.drawEllipse(cx, ty, rx, ry, fg);
    cv.drawFastVLine(cx - rx, ty, by - ty, fg);
    cv.drawFastVLine(cx + rx, ty, by - ty, fg);
    cv.drawEllipseArc(cx, by, rx, rx, ry, ry, 0, 180, fg);
    drawDashedLine(cv, cx - rx, by, cx + rx, by, dim);
    drawDashedLine(cv, cx, ty, cx, by, dim);
    FontMgr::drawUtf8Px(cv, "h", cx + 4, (ty + by) / 2 + 4, th.math, 10);
  } else if (s == "non" || s == "cone") {
    int32_t rx = 30, ry = 9;
    int32_t sy = topY + 8, by = botY - 12;
    cv.drawLine(cx, sy, cx - rx, by, fg);
    cv.drawLine(cx, sy, cx + rx, by, fg);
    cv.drawEllipseArc(cx, by, rx, rx, ry, ry, 0, 180, fg);
    drawDashedLine(cv, cx, sy, cx, by, dim);
    drawDashedLine(cv, cx, by, cx + rx, by, th.math);
    FontMgr::drawUtf8Px(cv, "h", cx - 8, (sy + by) / 2 + 4, th.math, 10);
    FontMgr::drawUtf8Px(cv, "r", cx + rx / 2 - 2, by + 10, th.math, 10);
  } else if (s == "cau" || s == "sphere") {
    int32_t r = std::min<int32_t>(sh / 2, 28);
    cv.drawCircle(cx, cy, r, fg);
    cv.drawEllipse(cx, cy, r, r / 3, dim);
    cv.fillCircle(cx, cy, 2, th.bold);
    cv.drawLine(cx, cy, cx + r, cy, th.math);
    FontMgr::drawUtf8Px(cv, "R", cx + r / 2 - 2, cy - 3, th.math, 10);
  } else {
    FontMgr::drawUtf8Px(cv, b.shape.c_str(), cx - 16, cy + 4, th.fg, 11);
  }
}

void draw(M5Canvas& canvas, const DiagramBox& box, int32_t x, int32_t y, const ThemeColors& th) {
  switch (box.kind) {
    case DIAG_PLOT:  drawPlot(canvas, box, x, y, th);  break;
    case DIAG_BBT:   drawBbt(canvas, box, x, y, th);   break;
    case DIAG_CHART: drawChart(canvas, box, x, y, th); break;
    case DIAG_GEO:   drawGeo(canvas, box, x, y, th);   break;
  }
}

} // namespace DiagramEngine
