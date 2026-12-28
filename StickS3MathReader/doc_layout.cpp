#include "doc_layout.h"
#include "font_manager.h"
#include <algorithm>
#include <esp_heap_caps.h>

namespace DocLayout {

static constexpr int PAD_LEFT   = 6;
static constexpr int PAD_RIGHT  = 8; // leaves 2px gap + 2px scrollbar
static constexpr int STATUS_H   = 16;
static constexpr int LINE_GAP   = 3;
static constexpr int PARA_GAP   = 6;
static constexpr int MATH_GAP   = 6;

enum TokKind : uint8_t {
  TOK_WORD = 0,
  TOK_SPACE,
  TOK_INLINE_MATH,
};

struct InlineToken {
  TokKind kind = TOK_WORD;
  RunStyle style = STYLE_NORMAL;
  String text;
  int16_t width = 0;
  int16_t ascent = 0;
  int16_t descent = 0;
  int32_t mathIdx = -1;
};

struct TempRun {
  RunKind kind = RUN_TEXT;
  RunStyle style = STYLE_NORMAL;
  FontLevel level = FONT_BODY;
  int16_t x = 0;
  int16_t width = 0;
  String text;
  int32_t mathIdx = -1;
};

struct TempLine {
  int16_t ascent = 0;
  int16_t descent = 0;
  std::vector<TempRun> runs;
};

static bool isWs(char c) {
  return c == ' ' || c == '\t';
}

// Parse a single paragraph line into styled words, spaces, and inline math boxes
static void tokenizeParagraph(const String& line, RunStyle baseStyle, FontLevel bodyLvl,
                              DocumentLayout& doc, std::vector<InlineToken>& tokens) {
  const char* s = line.c_str();
  size_t len = line.length();
  size_t i = 0;
  bool bold = (baseStyle == STYLE_BOLD);

  while (i < len) {
    // Bold toggle: **
    if (i + 1 < len && s[i] == '*' && s[i + 1] == '*') {
      bold = !bold;
      i += 2;
      continue;
    }

    // Inline math: $...$ (but not $$)
    if (s[i] == '$' && (i + 1 >= len || s[i + 1] != '$')) {
      size_t end = i + 1;
      while (end < len) {
        if (s[end] == '\\' && end + 1 < len) { end += 2; continue; }
        if (s[end] == '$') break;
        end++;
      }
      if (end < len && end > i + 1 && doc.mathPool.size() < 400) {
        std::unique_ptr<MathExpr> expr(new MathExpr());
        MathEngine::parse(s + i + 1, end - (i + 1), *expr);
        MathEngine::layout(*expr, bodyLvl, false);
        InlineToken tk;
        tk.kind = TOK_INLINE_MATH;
        tk.style = baseStyle;
        tk.width = expr->width;
        tk.ascent = expr->ascent;
        tk.descent = expr->descent;
        tk.mathIdx = (int32_t)doc.mathPool.size();
        doc.mathPool.push_back(std::move(expr));
        tokens.push_back(std::move(tk));
        i = end + 1;
        continue;
      }
    }

    // Inline math: \( ... \)
    if (i + 1 < len && s[i] == '\\' && s[i + 1] == '(') {
      size_t end = i + 2;
      while (end + 1 < len) {
        if (s[end] == '\\' && s[end + 1] == ')') break;
        end++;
      }
      if (end + 1 < len && doc.mathPool.size() < 400) {
        std::unique_ptr<MathExpr> expr(new MathExpr());
        MathEngine::parse(s + i + 2, end - (i + 2), *expr);
        MathEngine::layout(*expr, bodyLvl, false);
        InlineToken tk;
        tk.kind = TOK_INLINE_MATH;
        tk.style = baseStyle;
        tk.width = expr->width;
        tk.ascent = expr->ascent;
        tk.descent = expr->descent;
        tk.mathIdx = (int32_t)doc.mathPool.size();
        doc.mathPool.push_back(std::move(expr));
        tokens.push_back(std::move(tk));
        i = end + 2;
        continue;
      }
    }

    // Whitespace
    if (isWs(s[i])) {
      while (i < len && isWs(s[i])) i++;
      InlineToken tk;
      tk.kind = TOK_SPACE;
      tk.style = bold ? STYLE_BOLD : baseStyle;
      tk.text = " ";
      tk.width = (int16_t)FontMgr::getSpaceWidth(bodyLvl);
      tk.ascent = (int16_t)FontMgr::getAscent(bodyLvl);
      tk.descent = (int16_t)FontMgr::getDescent(bodyLvl);
      tokens.push_back(std::move(tk));
      continue;
    }

    // Word chunk (stops at whitespace, $, **, or \()
    size_t start = i;
    while (i < len && !isWs(s[i])) {
      if (s[i] == '$') break;
      if (i + 1 < len && s[i] == '*' && s[i + 1] == '*') break;
      if (i + 1 < len && s[i] == '\\' && s[i + 1] == '(') break;
      i++;
    }
    if (i > start) {
      InlineToken tk;
      tk.kind = TOK_WORD;
      tk.style = (bold && baseStyle == STYLE_NORMAL) ? STYLE_BOLD : baseStyle;
      tk.text = String(s + start, i - start);
      tk.width = (int16_t)FontMgr::measureUtf8(tk.text.c_str(), tk.text.length(), bodyLvl);
      tk.ascent = (int16_t)FontMgr::getAscent(bodyLvl);
      tk.descent = (int16_t)FontMgr::getDescent(bodyLvl);
      tokens.push_back(std::move(tk));
    }
  }
}

static void flushWrappedLine(DocumentLayout& doc, int32_t& curY, int indentX,
                             bool isQuote, int extraTrailGap, TempLine& tl) {
  if (tl.runs.empty()) return;
  while (!tl.runs.empty() && tl.runs.back().kind == RUN_TEXT && tl.runs.back().text == " ") {
    tl.runs.pop_back();
  }
  if (tl.runs.empty()) return;

  // Coalesce adjacent text runs with identical style & level before committing to PSRAM arena
  std::vector<TempRun> merged;
  merged.reserve(tl.runs.size());
  for (auto& r : tl.runs) {
    if (!merged.empty() && r.kind == RUN_TEXT && merged.back().kind == RUN_TEXT &&
        merged.back().style == r.style && merged.back().level == r.level &&
        merged.back().x + merged.back().width == r.x &&
        merged.back().text.length() + r.text.length() < 60000) {
      merged.back().text += r.text;
      merged.back().width += r.width;
    } else {
      merged.push_back(std::move(r));
    }
  }

  uint32_t runStart = (uint32_t)doc.runs.size();
  int maxW = indentX;
  for (const auto& mr : merged) {
    LayoutRun lr;
    lr.kind = mr.kind;
    lr.style = mr.style;
    lr.level = mr.level;
    lr.x = mr.x;
    lr.width = mr.width;
    lr.mathIdx = mr.mathIdx;
    if (mr.kind == RUN_TEXT && mr.text.length() > 0) {
      size_t slen = std::min<size_t>(mr.text.length(), 65535);
      lr.textOff = doc.appendText(mr.text.c_str(), slen);
      lr.textLen = (uint16_t)slen;
    }
    if (lr.x + lr.width > maxW) maxW = lr.x + lr.width;
    doc.runs.push_back(lr);
  }

  LayoutLine ln;
  ln.y = curY;
  ln.ascent = tl.ascent;
  ln.descent = tl.descent;
  ln.height = (int16_t)(tl.ascent + tl.descent + extraTrailGap);
  ln.width = (int16_t)maxW;
  ln.isQuote = isQuote;
  ln.isDisplayMath = false;
  ln.runStart = runStart;
  ln.runCount = (uint16_t)merged.size();

  if (ln.width > doc.maxLineWidth) doc.maxLineWidth = ln.width;
  curY += ln.height;
  doc.lines.push_back(ln);
  tl.runs.clear();
  tl.ascent = 0;
  tl.descent = 0;
}

static void emitLongWord(DocumentLayout& doc, int32_t& curY, int startX, int availW,
                         bool isQuote, const InlineToken& tk, FontLevel lvl,
                         TempLine& curLine, int& curX) {
  const char* p = tk.text.c_str();
  const char* end = p + tk.text.length();
  String chunk;
  int chunkW = 0;

  while (p < end) {
    const char* prev = p;
    uint32_t cp = FontMgr::utf8NextCodepoint(p, end);
    if (cp == 0) break;
    int cw = FontMgr::getCharAdvance(cp > 0xFFFF ? '?' : (uint16_t)cp, lvl);
    if (curX + chunkW + cw > startX + availW && (chunk.length() > 0 || !curLine.runs.empty())) {
      if (chunk.length() > 0) {
        TempRun r;
        r.kind = RUN_TEXT;
        r.style = tk.style;
        r.level = lvl;
        r.x = (int16_t)curX;
        r.width = (int16_t)chunkW;
        r.text = chunk;
        curLine.runs.push_back(std::move(r));
        curLine.ascent = std::max(curLine.ascent, tk.ascent);
        curLine.descent = std::max(curLine.descent, tk.descent);
        chunk = "";
        chunkW = 0;
      }
      flushWrappedLine(doc, curY, startX, isQuote, LINE_GAP, curLine);
      curLine.ascent = tk.ascent;
      curLine.descent = tk.descent;
      curX = startX;
    }
    chunk.concat(prev, (unsigned int)(p - prev));
    chunkW += cw;
  }
  if (chunk.length() > 0) {
    TempRun r;
    r.kind = RUN_TEXT;
    r.style = tk.style;
    r.level = lvl;
    r.x = (int16_t)curX;
    r.width = (int16_t)chunkW;
    r.text = chunk;
    curLine.runs.push_back(std::move(r));
    curLine.ascent = std::max(curLine.ascent, tk.ascent);
    curLine.descent = std::max(curLine.descent, tk.descent);
    curX += chunkW;
  }
}

static void emitParagraph(DocumentLayout& doc, int32_t& curY, const String& text,
                          RunStyle style, FontLevel lvl, int leftX, int rightLimit,
                          bool isQuote, int afterGap, const char* hangPrefix = nullptr) {
  std::vector<InlineToken> tokens;
  tokenizeParagraph(text, style, lvl, doc, tokens);

  int firstX = leftX;
  int bodyX = leftX;
  TempLine curLine;
  curLine.ascent = (int16_t)FontMgr::getAscent(lvl);
  curLine.descent = (int16_t)FontMgr::getDescent(lvl);

  if (hangPrefix && hangPrefix[0]) {
    int pw = FontMgr::measureUtf8(hangPrefix, lvl);
    TempRun pr;
    pr.kind = RUN_TEXT;
    pr.style = STYLE_HEADING2;
    pr.level = lvl;
    pr.x = (int16_t)leftX;
    pr.width = (int16_t)pw;
    pr.text = hangPrefix;
    curLine.runs.push_back(std::move(pr));
    firstX = leftX + pw;
    bodyX = leftX + std::min(pw, 14);
  }

  int curX = firstX;
  int maxW = std::max(32, rightLimit - leftX);

  for (size_t i = 0; i < tokens.size(); i++) {
    const InlineToken& tk = tokens[i];
    if (tk.kind == TOK_SPACE && curLine.runs.empty()) continue;

    if (curX + tk.width > rightLimit && !curLine.runs.empty()) {
      if (tk.kind == TOK_SPACE) {
        flushWrappedLine(doc, curY, bodyX, isQuote, LINE_GAP, curLine);
        curLine.ascent = (int16_t)FontMgr::getAscent(lvl);
        curLine.descent = (int16_t)FontMgr::getDescent(lvl);
        curX = bodyX;
        continue;
      }
      flushWrappedLine(doc, curY, bodyX, isQuote, LINE_GAP, curLine);
      curLine.ascent = (int16_t)FontMgr::getAscent(lvl);
      curLine.descent = (int16_t)FontMgr::getDescent(lvl);
      curX = bodyX;
    }

    if (tk.kind == TOK_WORD && tk.width > maxW) {
      emitLongWord(doc, curY, bodyX, rightLimit - bodyX, isQuote, tk, lvl, curLine, curX);
      continue;
    }

    if (tk.kind == TOK_INLINE_MATH && tk.width > rightLimit - PAD_LEFT) {
      doc.hasWideMath = true;
    }

    TempRun r;
    r.kind = (tk.kind == TOK_INLINE_MATH) ? RUN_MATH : RUN_TEXT;
    r.style = tk.style;
    r.level = lvl;
    r.x = (int16_t)curX;
    r.width = tk.width;
    if (tk.kind == TOK_INLINE_MATH) {
      r.mathIdx = tk.mathIdx;
    } else {
      r.text = tk.text;
    }
    curLine.runs.push_back(std::move(r));
    if (tk.ascent > curLine.ascent) curLine.ascent = tk.ascent;
    if (tk.descent > curLine.descent) curLine.descent = tk.descent;
    curX += tk.width;
  }

  if (!curLine.runs.empty()) {
    flushWrappedLine(doc, curY, bodyX, isQuote, afterGap, curLine);
  }
}

static void emitDisplayMath(DocumentLayout& doc, int32_t& curY, const String& latex,
                            int viewportW) {
  String trimmed = latex;
  trimmed.trim();
  if (trimmed.length() == 0 || doc.mathPool.size() >= 400) return;

  std::unique_ptr<MathExpr> expr(new MathExpr());
  MathEngine::parse(trimmed, *expr);
  MathEngine::layout(*expr, FONT_BODY, true);

  int availW = viewportW - PAD_LEFT - PAD_RIGHT;
  if (expr->width > availW) {
    MathEngine::layout(*expr, FONT_SCRIPT, true);
  }
  if (expr->width > availW) {
    doc.hasWideMath = true;
  }

  int32_t mathIdx = (int32_t)doc.mathPool.size();
  int16_t mw = expr->width;
  int16_t masc = expr->ascent;
  int16_t mdesc = expr->descent;
  doc.mathPool.push_back(std::move(expr));

  int32_t x = (mw <= availW) ? (PAD_LEFT + (availW - mw) / 2) : PAD_LEFT;

  uint32_t runStart = (uint32_t)doc.runs.size();
  LayoutRun r;
  r.kind = RUN_MATH;
  r.x = (int16_t)x;
  r.width = mw;
  r.mathIdx = mathIdx;
  doc.runs.push_back(r);

  LayoutLine ln;
  ln.y = curY + 2;
  ln.ascent = (int16_t)(masc + 2);
  ln.descent = (int16_t)(mdesc + 2);
  ln.height = (int16_t)(ln.ascent + ln.descent + MATH_GAP);
  ln.width = (int16_t)(x + mw + PAD_RIGHT);
  ln.isDisplayMath = true;
  ln.runStart = runStart;
  ln.runCount = 1;

  if (ln.width > doc.maxLineWidth) doc.maxLineWidth = ln.width;
  curY = ln.y + ln.height;
  doc.lines.push_back(ln);
}

static void emitHorizontalRule(DocumentLayout& doc, int32_t& curY, int viewportW) {
  uint32_t runStart = (uint32_t)doc.runs.size();
  LayoutRun r;
  r.kind = RUN_HRULE;
  r.x = PAD_LEFT;
  r.width = (int16_t)(viewportW - PAD_LEFT - PAD_RIGHT);
  doc.runs.push_back(r);

  LayoutLine ln;
  ln.y = curY;
  ln.ascent = 4;
  ln.descent = 4;
  ln.height = 10;
  ln.width = (int16_t)viewportW;
  ln.runStart = runStart;
  ln.runCount = 1;
  curY += ln.height;
  doc.lines.push_back(ln);
}

void build(const String& docName, const String& rawUtf8,
           int viewportW, int viewportH, bool showStatusBar,
           DocumentLayout& out) {
  out.clear();
  out.docName = docName;
  out.viewportW = (int16_t)viewportW;
  out.viewportH = (int16_t)viewportH;
  out.contentTop = showStatusBar ? STATUS_H : 0;
  out.contentH = (int16_t)(viewportH - out.contentTop);

  // Pre-reserve in 8 MB PSRAM to avoid repeated reallocs for huge essays
  size_t estBytes = rawUtf8.length();
  if (estBytes > 0) {
    out.textArena.reserve(estBytes + 64);
    out.lines.reserve(std::min<size_t>(estBytes / 18 + 32, 32000));
    out.runs.reserve(std::min<size_t>(estBytes / 16 + 32, 32000));
  }

  String text = FontMgr::normalizeVietnameseUtf8(rawUtf8);
  const int rightLimit = viewportW - PAD_RIGHT;
  int32_t curY = 5;

  const char* s = text.c_str();
  size_t len = text.length();
  size_t pos = 0;

  uint32_t lineCounter = 0;
  while (pos < len) {
    if ((++lineCounter & 15) == 0) yield();
    // Only guard against exhausting almost ALL 8 MB PSRAM (no artificial 1800-line cap!)
    if (heap_caps_get_free_size(MALLOC_CAP_SPIRAM) < 128 * 1024) {
      emitHorizontalRule(out, curY, viewportW);
      emitParagraph(out, curY, "[Đã đầy 8MB PSRAM]",
                    STYLE_QUOTE, FONT_BODY, PAD_LEFT + 4, rightLimit, true, LINE_GAP);
      break;
    }

    size_t lineStart = pos;
    size_t nl = pos;
    while (nl < len && s[nl] != '\n') nl++;
    String line(s + lineStart, nl - lineStart);
    String trimmed = line;
    trimmed.trim();
    pos = (nl < len) ? (nl + 1) : len;

    if (trimmed.length() == 0) {
      curY += PARA_GAP;
      continue;
    }

    if (trimmed == "---" || trimmed == "***") {
      emitHorizontalRule(out, curY, viewportW);
      continue;
    }

    // Fenced vector diagram blocks: ```plot, ```graph, ```bbt, ```variation, ```chart, ```geo, ```shape
    if (trimmed.startsWith("```")) {
      String lang = trimmed.substring(3);
      lang.trim();
      String blockBody;
      while (pos < len) {
        size_t bNl = pos;
        while (bNl < len && s[bNl] != '\n') bNl++;
        String bLine(s + pos, bNl - pos);
        pos = (bNl < len) ? (bNl + 1) : len;
        String bTrim = bLine;
        bTrim.trim();
        if (bTrim.startsWith("```")) break;
        blockBody += bLine;
        blockBody += '\n';
      }
      if (DiagramEngine::isDiagramLang(lang) && out.diagramPool.size() < 32) {
        std::unique_ptr<DiagramBox> diag(new DiagramBox());
        if (DiagramEngine::parse(lang, blockBody, viewportW - PAD_LEFT - PAD_RIGHT, *diag)) {
          int32_t diagIdx = (int32_t)out.diagramPool.size();
          int16_t dw = diag->width;
          int16_t dh = diag->height;
          out.diagramPool.push_back(std::move(diag));
          int32_t dx = PAD_LEFT + std::max(0, (viewportW - PAD_LEFT - PAD_RIGHT - dw) / 2);

          uint32_t runStart = (uint32_t)out.runs.size();
          LayoutRun r;
          r.kind = RUN_DIAGRAM;
          r.x = (int16_t)dx;
          r.width = dw;
          r.diagramIdx = diagIdx;
          out.runs.push_back(r);

          LayoutLine ln;
          ln.y = curY + 2;
          ln.ascent = dh;
          ln.descent = 0;
          ln.height = (int16_t)(dh + 6);
          ln.width = (int16_t)(dx + dw + PAD_RIGHT);
          ln.runStart = runStart;
          ln.runCount = 1;
          if (ln.width > out.maxLineWidth) out.maxLineWidth = ln.width;
          curY = ln.y + ln.height;
          out.lines.push_back(ln);
          continue;
        }
      }
      if (blockBody.length() > 0) {
        emitParagraph(out, curY, blockBody, STYLE_QUOTE, FONT_BODY, PAD_LEFT + 4, rightLimit, true, LINE_GAP);
      }
      continue;
    }

    if (trimmed.startsWith("$$")) {
      String exprStr = trimmed.substring(2);
      int closeIdx = exprStr.indexOf("$$");
      if (closeIdx >= 0) {
        emitDisplayMath(out, curY, exprStr.substring(0, closeIdx), viewportW);
        String rest = exprStr.substring(closeIdx + 2);
        rest.trim();
        if (rest.length() > 0) {
          emitParagraph(out, curY, rest, STYLE_NORMAL, FONT_BODY, PAD_LEFT, rightLimit, false, LINE_GAP);
        }
      } else {
        while (pos < len) {
          size_t mNl = pos;
          while (mNl < len && s[mNl] != '\n') mNl++;
          String mLine(s + pos, mNl - pos);
          pos = (mNl < len) ? (mNl + 1) : len;
          int endPos = mLine.indexOf("$$");
          if (endPos >= 0) {
            exprStr += " " + mLine.substring(0, endPos);
            break;
          }
          exprStr += " " + mLine;
        }
        emitDisplayMath(out, curY, exprStr, viewportW);
      }
      continue;
    }

    if (trimmed.startsWith("\\[")) {
      String exprStr = trimmed.substring(2);
      int closeIdx = exprStr.indexOf("\\]");
      if (closeIdx >= 0) {
        emitDisplayMath(out, curY, exprStr.substring(0, closeIdx), viewportW);
      } else {
        while (pos < len) {
          size_t mNl = pos;
          while (mNl < len && s[mNl] != '\n') mNl++;
          String mLine(s + pos, mNl - pos);
          pos = (mNl < len) ? (mNl + 1) : len;
          int endPos = mLine.indexOf("\\]");
          if (endPos >= 0) {
            exprStr += " " + mLine.substring(0, endPos);
            break;
          }
          exprStr += " " + mLine;
        }
        emitDisplayMath(out, curY, exprStr, viewportW);
      }
      continue;
    }

    if (trimmed.startsWith("### ")) {
      emitParagraph(out, curY, trimmed.substring(4), STYLE_HEADING3, FONT_BODY, PAD_LEFT, rightLimit, false, LINE_GAP + 2);
      continue;
    }
    if (trimmed.startsWith("## ")) {
      emitParagraph(out, curY, trimmed.substring(3), STYLE_HEADING2, FONT_BODY, PAD_LEFT, rightLimit, false, LINE_GAP + 3);
      continue;
    }
    if (trimmed.startsWith("# ")) {
      emitParagraph(out, curY, trimmed.substring(2), STYLE_HEADING1, FONT_BODY, PAD_LEFT, rightLimit, false, LINE_GAP + 4);
      continue;
    }
    if (trimmed.startsWith("> ")) {
      emitParagraph(out, curY, trimmed.substring(2), STYLE_QUOTE, FONT_BODY, PAD_LEFT + 7, rightLimit, true, LINE_GAP + 2);
      continue;
    }
    if (trimmed.startsWith("- ") || trimmed.startsWith("* ")) {
      emitParagraph(out, curY, trimmed.substring(2), STYLE_NORMAL, FONT_BODY, PAD_LEFT + 2, rightLimit, false, LINE_GAP, "• ");
      continue;
    }

    emitParagraph(out, curY, trimmed, STYLE_NORMAL, FONT_BODY, PAD_LEFT, rightLimit, false, LINE_GAP);
  }

  out.totalHeight = curY + 8;
}

int32_t maxScrollY(const DocumentLayout& doc) {
  int32_t m = doc.totalHeight - doc.contentH;
  return m > 0 ? m : 0;
}

int32_t maxScrollX(const DocumentLayout& doc) {
  int32_t m = doc.maxLineWidth - doc.viewportW + 4;
  return m > 0 ? m : 0;
}

void renderStatusBar(M5Canvas& canvas, int viewportW, int viewportH,
                     const ThemeColors& theme, const char* titleText,
                     int scrollPct, bool showScrollPct,
                     bool wifiActive, int batteryPct, bool isCharging,
                     bool panModeActive, const char* toastMsg,
                     const char* aiStatusMsg, uint8_t animPhase) {
  // Mica frosted glass top bar with 1px specular sheen & bottom hairline
  canvas.fillRect(0, 0, viewportW, STATUS_H, theme.statusBg);
  canvas.drawFastHLine(0, 0, viewportW, theme.glassSheen);
  canvas.drawFastHLine(0, STATUS_H - 1, viewportW, theme.rule);

  bool hasAiStatus = (aiStatusMsg && aiStatusMsg[0]);
  int midBarY = STATUS_H / 2;

  // Left zone: subtle pulsing connection/mode indicator dot
  if (wifiActive) {
    if ((animPhase % 4) == 0) {
      canvas.drawCircle(7, midBarY, 3, 0x15803D);
    }
    canvas.fillCircle(7, midBarY, 2, 0x22C55E);
  } else if (panModeActive) {
    canvas.fillCircle(7, midBarY, 2, theme.accent);
  } else {
    canvas.fillCircle(7, midBarY, 1, theme.rule);
  }

  // Right zone: animated vector battery capsule + mini lightning bolt when charging
  int batPct = std::clamp<int>(batteryPct, 0, 100);
  int batW = 18, batH = 8;
  int batX = viewportW - batW - 5;
  int batY = (STATUS_H - batH) / 2;
  bool lowBlink = (!isCharging && batPct <= 10 && (animPhase & 1));
  uint32_t batBorder = lowBlink ? 0xEF4444 : theme.statusFg;
  canvas.drawRoundRect(batX, batY, batW, batH, 2, batBorder);
  canvas.fillRect(batX + batW, batY + 2, 2, batH - 4, batBorder);

  int maxInner = batW - 4;
  if (isCharging) {
    uint32_t baseCol = (batPct >= 99) ? 0x22C55E : 0x38BDF8;
    int baseW = std::clamp<int>((maxInner * batPct + 50) / 100, 0, maxInner);
    int animPct = (batPct >= 99) ? 100 : std::min<int>(100, batPct + ((100 - batPct) * (animPhase % 5)) / 4);
    int waveW = std::clamp<int>((maxInner * animPct + 50) / 100, baseW, maxInner);
    if (waveW > baseW) {
      canvas.fillRect(batX + 2 + baseW, batY + 2, waveW - baseW, batH - 4, 0x7DD3FC);
    }
    if (baseW > 0) {
      canvas.fillRect(batX + 2, batY + 2, baseW, batH - 4, baseCol);
    }
  } else {
    uint32_t batCol = (batPct > 35) ? 0x22C55E : ((batPct > 15) ? 0xF59E0B : (lowBlink ? 0x7F1D1D : 0xEF4444));
    int innerW = std::clamp<int>((maxInner * batPct + 50) / 100, 0, maxInner);
    if (innerW > 0) {
      canvas.fillRect(batX + 2, batY + 2, innerW, batH - 4, batCol);
    }
  }

  int rightEdge = batX - 5;
  if (isCharging) {
    int boltX = batX - 7;
    int boltY = batY;
    uint32_t boltCol = (animPhase & 1) ? 0xFDE047 : 0xFACC15;
    canvas.drawLine(boltX + 3, boltY, boltX + 1, boltY + 3, boltCol);
    canvas.drawFastHLine(boltX + 1, boltY + 3, 3, boltCol);
    canvas.drawLine(boltX + 3, boltY + 3, boltX + 1, boltY + 7, boltCol);
    rightEdge = boltX - 4;
  }

  char midBuf[20];
  if (panModeActive) {
    snprintf(midBuf, sizeof(midBuf), "X %d%%", scrollPct);
  } else if (!showScrollPct || (isCharging && scrollPct == 100)) {
    snprintf(midBuf, sizeof(midBuf), "%d%%", batPct);
  } else {
    snprintf(midBuf, sizeof(midBuf), "%d%%", scrollPct);
  }
  int mw = FontMgr::measureUtf8Px(midBuf, 10);
  int midX = rightEdge - mw;
  uint32_t midCol = panModeActive ? theme.accent : (isCharging ? 0x7DD3FC : theme.statusFg);
  FontMgr::drawUtf8Px(canvas, midBuf, midX, 11, midCol, 10);

  int leftLimit = 14;
  int rightLimit = midX - 4;
  int availW = std::max<int>(24, rightLimit - leftLimit);

  if (hasAiStatus) {
    String aiTxt = String(aiStatusMsg);
    int waveW = 13;
    while (aiTxt.length() > 3 && waveW + FontMgr::measureUtf8Px(aiTxt.c_str(), 10) > availW) {
      size_t cut = aiTxt.length() - 1;
      while (cut > 0 && ((uint8_t)aiTxt[cut] & 0xC0) == 0x80) cut--;
      aiTxt = aiTxt.substring(0, cut);
    }
    int txtW = FontMgr::measureUtf8Px(aiTxt.c_str(), 10);
    int totalW = waveW + txtW;
    int startX = (viewportW - totalW) / 2;
    int maxStartX = std::max<int>(leftLimit, rightLimit - totalW);
    startX = std::clamp<int>(startX, leftLimit, maxStartX);

    uint8_t activeDot = animPhase % 3;
    for (uint8_t i = 0; i < 3; i++) {
      int dx = startX + i * 4;
      int dy = (i == activeDot) ? (midBarY - 2) : (midBarY - 1);
      uint32_t dc = (i == activeDot) ? theme.accent : theme.mathDim;
      canvas.fillRect(dx, dy, 2, 2, dc);
    }
    FontMgr::drawUtf8Px(canvas, aiTxt.c_str(), startX + waveW, 11, theme.math, 10);
  } else if (titleText && titleText[0]) {
    String title = String(titleText);
    if (title.endsWith(".md") || title.endsWith(".txt")) {
      title = title.substring(0, title.lastIndexOf('.'));
    }
    while (title.length() > 3 && FontMgr::measureUtf8Px(title.c_str(), 10) > availW) {
      size_t cut = title.length() - 1;
      while (cut > 0 && ((uint8_t)title[cut] & 0xC0) == 0x80) cut--;
      title = title.substring(0, cut);
    }
    FontMgr::drawUtf8Px(canvas, title.c_str(), leftLimit, 11, theme.statusFg, 10);
  }

  if (toastMsg && toastMsg[0]) {
    int tw = std::min<int>(viewportW - 10, FontMgr::measureUtf8Px(toastMsg, 11) + 16);
    int tx = (viewportW - tw) / 2;
    int ty = viewportH - 24;
    canvas.fillRoundRect(tx, ty, tw, 19, 6, theme.glassCard);
    canvas.drawRoundRect(tx, ty, tw, 19, 6, theme.accent);
    canvas.drawFastHLine(tx + 5, ty + 1, std::max<int>(1, tw - 10), theme.glassSheen);
    int msgW = FontMgr::measureUtf8Px(toastMsg, 11);
    int textX = tx + std::max<int>(6, (tw - msgW) / 2);
    FontMgr::drawUtf8Px(canvas, toastMsg, textX, ty + 13, theme.bold, 11);
  }
}

void render(M5Canvas& canvas, const DocumentLayout& doc,
            int32_t scrollY, int32_t scrollX,
            const ThemeColors& theme, bool showStatusBar,
            bool wifiActive, int batteryPct, bool isCharging,
            bool panModeActive, const char* toastMsg,
            const char* aiStatusMsg, uint8_t animPhase) {
  canvas.fillSprite(theme.bg);

  const int topY = showStatusBar ? STATUS_H : 0;
  const int visH = doc.viewportH - topY;

  canvas.setClipRect(0, topY, doc.viewportW, visH);

  size_t lo = 0, hi = doc.lines.size();
  while (lo < hi) {
    size_t mid = (lo + hi) / 2;
    if (doc.lines[mid].y + doc.lines[mid].height < scrollY) {
      lo = mid + 1;
    } else {
      hi = mid;
    }
  }

  const char* arena = doc.textArena.data();
  const size_t arenaSz = doc.textArena.size();

  for (size_t i = lo; i < doc.lines.size(); i++) {
    const LayoutLine& ln = doc.lines[i];
    int32_t screenY = topY + (ln.y - scrollY);
    if (screenY > doc.viewportH) break;
    int32_t baselineY = screenY + ln.ascent;

    if (ln.isQuote) {
      canvas.fillRect(PAD_LEFT - scrollX, screenY + 1, 2, std::max(4, ln.height - 3), theme.accent);
    }

    for (uint16_t ri = 0; ri < ln.runCount; ri++) {
      uint32_t rIdx = ln.runStart + ri;
      if (rIdx >= doc.runs.size()) break;
      const LayoutRun& r = doc.runs[rIdx];
      int32_t rx = r.x - scrollX;
      if (r.kind == RUN_HRULE) {
        canvas.drawFastHLine(rx, screenY + 4, r.width, theme.rule);
      } else if (r.kind == RUN_TEXT && r.textLen > 0 && (size_t)r.textOff + r.textLen <= arenaSz) {
        uint32_t color = theme.fg;
        switch (r.style) {
          case STYLE_HEADING1:
          case STYLE_HEADING2:
          case STYLE_HEADING3: color = theme.heading; break;
          case STYLE_BOLD:     color = theme.bold;    break;
          case STYLE_QUOTE:    color = theme.mathDim; break;
          default:             color = theme.fg;      break;
        }
        FontMgr::drawUtf8AtBaseline(canvas, arena + r.textOff, r.textLen, rx, baselineY, color, r.level);
        if (r.style == STYLE_HEADING1) {
          canvas.drawFastHLine(rx, baselineY + 3, r.width, theme.accent);
        }
      } else if (r.kind == RUN_MATH && r.mathIdx >= 0 && r.mathIdx < (int32_t)doc.mathPool.size()) {
        MathEngine::draw(canvas, *doc.mathPool[r.mathIdx], rx, baselineY, theme.math, theme.mathDim);
      } else if (r.kind == RUN_DIAGRAM && r.diagramIdx >= 0 && r.diagramIdx < (int32_t)doc.diagramPool.size()) {
        DiagramEngine::draw(canvas, *doc.diagramPool[r.diagramIdx], rx, screenY, theme);
      }
    }
  }

  canvas.clearClipRect();

  int32_t mScrollY = maxScrollY(doc);
  if (mScrollY > 0 && visH > 12) {
    int trackX = doc.viewportW - 3;
    canvas.fillRect(trackX, topY + 1, 2, visH - 2, theme.scrollTrack);
    int thumbH = std::max(10, (int)((int64_t)visH * visH / doc.totalHeight));
    int thumbY = topY + 1 + (int)((int64_t)scrollY * (visH - 2 - thumbH) / mScrollY);
    canvas.fillRect(trackX, thumbY, 2, thumbH, theme.scrollThumb);
  }

  int32_t mScrollX = maxScrollX(doc);
  if (mScrollX > 0 && (scrollX > 0 || panModeActive)) {
    int barW = doc.viewportW - 10;
    int thumbW = std::max(14, (int)((int64_t)barW * doc.viewportW / doc.maxLineWidth));
    int thumbX = 4 + (int)((int64_t)scrollX * (barW - thumbW) / mScrollX);
    canvas.fillRect(4, doc.viewportH - 3, barW, 2, theme.scrollTrack);
    canvas.fillRect(thumbX, doc.viewportH - 3, thumbW, 2, theme.accent);
  }

  if (showStatusBar) {
    // Mica frosted glass top bar with 1px specular sheen & bottom hairline
    canvas.fillRect(0, 0, doc.viewportW, STATUS_H, theme.statusBg);
    canvas.drawFastHLine(0, 0, doc.viewportW, theme.glassSheen);
    canvas.drawFastHLine(0, STATUS_H - 1, doc.viewportW, theme.rule);

    bool hasAiStatus = (aiStatusMsg && aiStatusMsg[0]);
    int midBarY = STATUS_H / 2;

    // Left zone: subtle pulsing connection/mode indicator dot
    if (wifiActive) {
      if ((animPhase % 4) == 0) {
        canvas.drawCircle(7, midBarY, 3, 0x15803D);
      }
      canvas.fillCircle(7, midBarY, 2, 0x22C55E);
    } else if (panModeActive) {
      canvas.fillCircle(7, midBarY, 2, theme.accent);
    } else {
      canvas.fillCircle(7, midBarY, 1, theme.rule);
    }

    // Right zone: animated vector battery capsule + mini lightning bolt when charging
    int batPct = std::clamp<int>(batteryPct, 0, 100);
    int batW = 18, batH = 8;
    int batX = doc.viewportW - batW - 5;
    int batY = (STATUS_H - batH) / 2;
    bool lowBlink = (!isCharging && batPct <= 10 && (animPhase & 1));
    uint32_t batBorder = lowBlink ? 0xEF4444 : theme.statusFg;
    canvas.drawRoundRect(batX, batY, batW, batH, 2, batBorder);
    canvas.fillRect(batX + batW, batY + 2, 2, batH - 4, batBorder);

    int maxInner = batW - 4;
    if (isCharging) {
      uint32_t baseCol = (batPct >= 99) ? 0x22C55E : 0x38BDF8;
      int baseW = std::clamp<int>((maxInner * batPct + 50) / 100, 0, maxInner);
      int animPct = (batPct >= 99) ? 100 : std::min<int>(100, batPct + ((100 - batPct) * (animPhase % 5)) / 4);
      int waveW = std::clamp<int>((maxInner * animPct + 50) / 100, baseW, maxInner);
      if (waveW > baseW) {
        canvas.fillRect(batX + 2 + baseW, batY + 2, waveW - baseW, batH - 4, 0x7DD3FC);
      }
      if (baseW > 0) {
        canvas.fillRect(batX + 2, batY + 2, baseW, batH - 4, baseCol);
      }
    } else {
      uint32_t batCol = (batPct > 35) ? 0x22C55E : ((batPct > 15) ? 0xF59E0B : (lowBlink ? 0x7F1D1D : 0xEF4444));
      int innerW = std::clamp<int>((maxInner * batPct + 50) / 100, 0, maxInner);
      if (innerW > 0) {
        canvas.fillRect(batX + 2, batY + 2, innerW, batH - 4, batCol);
      }
    }

    int rightEdge = batX - 5;
    if (isCharging) {
      int boltX = batX - 7;
      int boltY = batY;
      uint32_t boltCol = (animPhase & 1) ? 0xFDE047 : 0xFACC15;
      canvas.drawLine(boltX + 3, boltY, boltX + 1, boltY + 3, boltCol);
      canvas.drawFastHLine(boltX + 1, boltY + 3, 3, boltCol);
      canvas.drawLine(boltX + 3, boltY + 3, boltX + 1, boltY + 7, boltCol);
      rightEdge = boltX - 4;
    }

    int pct = (mScrollY > 0) ? (int)((int64_t)scrollY * 100 / mScrollY) : 100;
    if (pct > 100) pct = 100;
    char midBuf[20];
    if (panModeActive) {
      snprintf(midBuf, sizeof(midBuf), "X %d%%", pct);
    } else if (isCharging && mScrollY == 0) {
      snprintf(midBuf, sizeof(midBuf), "%d%%", batPct);
    } else {
      snprintf(midBuf, sizeof(midBuf), "%d%%", pct);
    }
    int mw = FontMgr::measureUtf8Px(midBuf, 10);
    int midX = rightEdge - mw;
    uint32_t midCol = panModeActive ? theme.accent : (isCharging ? 0x7DD3FC : theme.statusFg);
    FontMgr::drawUtf8Px(canvas, midBuf, midX, 11, midCol, 10);

    int leftLimit = 14;
    int rightLimit = midX - 4;
    int availW = std::max<int>(24, rightLimit - leftLimit);

    if (hasAiStatus) {
      // Center zone: AI status strictly centered with mini 3-dot animated wave
      String aiTxt = String(aiStatusMsg);
      int waveW = 13; // 3 dots (0, 4, 8; 2px wide) + 3px gap
      while (aiTxt.length() > 3 && waveW + FontMgr::measureUtf8Px(aiTxt.c_str(), 10) > availW) {
        size_t cut = aiTxt.length() - 1;
        while (cut > 0 && ((uint8_t)aiTxt[cut] & 0xC0) == 0x80) cut--;
        aiTxt = aiTxt.substring(0, cut);
      }
      int txtW = FontMgr::measureUtf8Px(aiTxt.c_str(), 10);
      int totalW = waveW + txtW;
      int startX = (doc.viewportW - totalW) / 2;
      int maxStartX = std::max<int>(leftLimit, rightLimit - totalW);
      startX = std::clamp<int>(startX, leftLimit, maxStartX);

      uint8_t activeDot = animPhase % 3;
      for (uint8_t i = 0; i < 3; i++) {
        int dx = startX + i * 4;
        int dy = (i == activeDot) ? (midBarY - 2) : (midBarY - 1);
        uint32_t dc = (i == activeDot) ? theme.accent : theme.mathDim;
        canvas.fillRect(dx, dy, 2, 2, dc);
      }
      FontMgr::drawUtf8Px(canvas, aiTxt.c_str(), startX + waveW, 11, theme.math, 10);
    } else {
      String title = doc.docName;
      if (title.endsWith(".md") || title.endsWith(".txt")) {
        title = title.substring(0, title.lastIndexOf('.'));
      }
      while (title.length() > 3 && FontMgr::measureUtf8Px(title.c_str(), 10) > availW) {
        size_t cut = title.length() - 1;
        while (cut > 0 && ((uint8_t)title[cut] & 0xC0) == 0x80) cut--;
        title = title.substring(0, cut);
      }
      FontMgr::drawUtf8Px(canvas, title.c_str(), leftLimit, 11, theme.statusFg, 10);
    }
  }

  if (toastMsg && toastMsg[0]) {
    int tw = std::min<int>(doc.viewportW - 10, FontMgr::measureUtf8Px(toastMsg, 11) + 16);
    int tx = (doc.viewportW - tw) / 2;
    int ty = doc.viewportH - 24;
    canvas.fillRoundRect(tx, ty, tw, 19, 6, theme.glassCard);
    canvas.drawRoundRect(tx, ty, tw, 19, 6, theme.accent);
    canvas.drawFastHLine(tx + 5, ty + 1, std::max<int>(1, tw - 10), theme.glassSheen);
    int msgW = FontMgr::measureUtf8Px(toastMsg, 11);
    int textX = tx + std::max<int>(6, (tw - msgW) / 2);
    FontMgr::drawUtf8Px(canvas, toastMsg, textX, ty + 13, theme.bold, 11);
  }
}

} // namespace DocLayout
