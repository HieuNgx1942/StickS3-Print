#include "math_engine.h"
#include "font_manager.h"
#include <algorithm>
#include <string.h>
#include <math.h>

namespace MathEngine {

static constexpr int MAX_PARSE_DEPTH = 16;

// Map LaTeX command names to UTF-8 Unicode symbols
struct SymMap {
  const char* cmd;
  const char* utf8;
  bool isOpGap;
};

static const SymMap SYM_TABLE[] = {
  // Greek lowercase
  { "alpha",   "α", false }, { "beta",    "β", false }, { "gamma",   "γ", false },
  { "delta",   "δ", false }, { "epsilon", "ε", false }, { "varepsilon", "ϵ", false },
  { "zeta",    "ζ", false }, { "eta",     "η", false }, { "theta",   "θ", false },
  { "vartheta","ϑ", false }, { "iota",    "ι", false }, { "kappa",   "κ", false },
  { "lambda",  "λ", false }, { "mu",      "μ", false }, { "nu",      "ν", false },
  { "xi",      "ξ", false }, { "omicron", "ο", false }, { "pi",      "π", false },
  { "rho",     "ρ", false }, { "sigma",   "σ", false }, { "tau",     "τ", false },
  { "upsilon", "υ", false }, { "phi",     "φ", false }, { "varphi",  "ϕ", false },
  { "chi",     "χ", false }, { "psi",     "ψ", false }, { "omega",   "ω", false },
  // Greek uppercase
  { "Alpha",   "Α", false }, { "Beta",    "Β", false }, { "Gamma",   "Γ", false },
  { "Delta",   "Δ", false }, { "Epsilon", "Ε", false }, { "Zeta",    "Ζ", false },
  { "Eta",     "Η", false }, { "Theta",   "Θ", false }, { "Iota",    "Ι", false },
  { "Kappa",   "Κ", false }, { "Lambda",  "Λ", false }, { "Mu",      "Μ", false },
  { "Nu",      "Ν", false }, { "Xi",      "Ξ", false }, { "Omicron", "Ο", false },
  { "Pi",      "Π", false }, { "Rho",     "Ρ", false }, { "Sigma",   "Σ", false },
  { "Tau",     "Τ", false }, { "Upsilon", "Υ", false }, { "Phi",     "Φ", false },
  { "Chi",     "Χ", false }, { "Psi",     "Ψ", false }, { "Omega",   "Ω", false },
  // Operators & relations
  { "pm",      "±", true  }, { "mp",      "∓", true  }, { "times",   "×", true  },
  { "cdot",    "⋅", true  }, { "div",     "÷", true  }, { "bullet",  "•", true  },
  { "leq",     "≤", true  }, { "le",      "≤", true  }, { "geq",     "≥", true  },
  { "ge",      "≥", true  }, { "neq",     "≠", true  }, { "ne",      "≠", true  },
  { "approx",  "≈", true  }, { "equiv",   "≡", true  }, { "sim",     "∼", true  },
  { "simeq",   "≃", true  }, { "cong",    "≅", true  }, { "propto",  "∝", true  },
  { "ll",      "≪", true  }, { "gg",      "≫", true  },
  { "oplus",   "⊕", true  }, { "otimes",  "⊗", true  },
  // Set & logic
  { "in",      "∈", true  }, { "notin",   "∉", true  },
  { "subset",  "⊂", true  }, { "supset",  "⊃", true  },
  { "subseteq","⊆", true  }, { "supseteq","⊇", true  },
  { "cup",     "∪", true  }, { "cap",     "∩", true  },
  { "land",    "∧", true  }, { "lor",     "∨", true  },
  { "emptyset","∅", false }, { "varnothing", "∅", false },
  { "forall",  "∀", false }, { "exists",  "∃", false },
  { "therefore","∴", true }, { "because", "∵", true  },
  // Arrows
  { "to",             "→", true }, { "rightarrow",     "→", true }, { "longrightarrow", "→", true },
  { "leftarrow",      "←", true }, { "longleftarrow",  "←", true },
  { "leftrightarrow", "↔", true }, { "longleftrightarrow", "↔", true },
  { "uparrow",        "↑", true }, { "downarrow",      "↓", true },
  { "nearrow",        "↗", true }, { "searrow",        "↘", true },
  { "nwarrow",        "↖", true }, { "swarrow",        "↙", true },
  { "mapsto",         "↦", true },
  { "Rightarrow",     "⇒", true }, { "implies",        "⇒", true }, { "Longrightarrow", "⇒", true },
  { "Leftrightarrow", "⇔", true }, { "iff",            "⇔", true }, { "Longleftrightarrow", "⇔", true },
  // Calculus / geometry / misc
  { "infty",    "∞", false }, { "partial",  "∂", false }, { "nabla",    "∇", false },
  { "angle",    "∠", false }, { "perp",     "⊥", true  }, { "parallel", "∥", true  },
  { "nparallel","∦", true  }, { "setminus", "\\", true },
  { "triangle", "△", false }, { "circ",     "°", false }, { "degree",   "°", false },
  { "prime",    "′", false }, { "dots",     "…", false }, { "ldots",    "…", false },
  { "cdots",    "…", false }, { "square",   "□", false }, { "blacksquare", "■", false },
  { "mid",      "|", true  }, { "Vert",     "∥", false }, { "|",        "∥", false },
  { "lfloor",   "⌊", false }, { "rfloor",   "⌋", false },
  { "lceil",    "⌈", false }, { "rceil",    "⌉", false },
  // Delimiters when used without \left/\right
  { "lbrace",   "{", false }, { "rbrace",   "}", false },
  { "langle",   "(", false }, { "rangle",   ")", false },
  // Blackboard shorthand
  { "R", "ℝ", false }, { "N", "ℕ", false }, { "Z", "ℤ", false },
  { "Q", "ℚ", false }, { "C", "ℂ", false },
};

static const char* const UPRIGHT_FUNCS[] = {
  "sin", "cos", "tan", "cot", "sec", "csc",
  "arcsin", "arccos", "arctan", "sinh", "cosh", "tanh",
  "log", "ln", "lg", "exp", "max", "min", "sup", "inf",
  "det", "gcd", "lcm", "mod", "deg", "dim", "ker", "sgn", "arg", "Re", "Im"
};

static const SymMap* lookupSym(const String& cmd) {
  for (size_t i = 0; i < sizeof(SYM_TABLE) / sizeof(SYM_TABLE[0]); i++) {
    if (cmd.equals(SYM_TABLE[i].cmd)) return &SYM_TABLE[i];
  }
  return nullptr;
}

static bool isUprightFunc(const String& cmd) {
  for (size_t i = 0; i < sizeof(UPRIGHT_FUNCS) / sizeof(UPRIGHT_FUNCS[0]); i++) {
    if (cmd.equals(UPRIGHT_FUNCS[i])) return true;
  }
  return false;
}

static String mapBlackboard(const String& s) {
  String out;
  const char* p = s.c_str();
  const char* end = p + s.length();
  while (p < end) {
    char ch = *p++;
    switch (ch) {
      case 'R': out += "ℝ"; break;
      case 'N': out += "ℕ"; break;
      case 'Z': out += "ℤ"; break;
      case 'Q': out += "ℚ"; break;
      case 'C': out += "ℂ"; break;
      default:  out += ch;  break;
    }
  }
  return out;
}

static inline bool validNode(const MathExpr& e, int32_t id) {
  return id >= 0 && id < (int32_t)e.nodes.size();
}

static FontLevel stepDown(FontLevel lvl) {
  if (lvl == FONT_BODY) return FONT_SCRIPT;
  return FONT_SCRIPTSCRIPT;
}

// =========================================================================
// Recursive-descent LaTeX Parser
// =========================================================================
class Parser {
public:
  Parser(const char* src, size_t len, MathExpr& expr)
    : _s(src), _len(len), _pos(0), _expr(expr) {}

  int32_t parseAll() {
    return parseRow(nullptr, nullptr, 0);
  }

private:
  const char* _s;
  size_t _len;
  size_t _pos;
  MathExpr& _expr;

  bool eof() const { return _pos >= _len; }
  char peek() const { return eof() ? '\0' : _s[_pos]; }
  char next() { return eof() ? '\0' : _s[_pos++]; }

  void skipSpaces() {
    while (!eof() && (_s[_pos] == ' ' || _s[_pos] == '\t' || _s[_pos] == '\r' || _s[_pos] == '\n')) {
      _pos++;
    }
  }

  bool startsWith(const char* lit) const {
    size_t l = strlen(lit);
    if (_pos + l > _len) return false;
    return strncmp(_s + _pos, lit, l) == 0;
  }

  String readCommandName() {
    // Assumes '\' already consumed
    if (eof()) return "";
    if (!isalpha((unsigned char)peek())) {
      String cmd;
      cmd += next();
      return cmd;
    }
    size_t start = _pos;
    while (!eof() && isalpha((unsigned char)peek())) _pos++;
    return String(_s + start, _pos - start);
  }

  String readRawGroup() {
    skipSpaces();
    if (!eof() && peek() == '{') {
      _pos++;
      int depth = 1;
      size_t start = _pos;
      while (!eof() && depth > 0) {
        char ch = next();
        if (ch == '\\' && !eof()) {
          // keep escaped braces verbatim
          char esc = next();
          (void)esc;
          continue;
        }
        if (ch == '{') depth++;
        else if (ch == '}') depth--;
      }
      size_t endPos = (depth == 0) ? (_pos - 1) : _pos;
      return String(_s + start, endPos - start);
    }
    // Single char fallback
    if (eof()) return "";
    size_t start = _pos;
    const char* p = _s + _pos;
    const char* end = _s + _len;
    FontMgr::utf8NextCodepoint(p, end);
    _pos = (size_t)(p - _s);
    return String(_s + start, _pos - start);
  }

  String readOptionalBracketRaw() {
    skipSpaces();
    if (eof() || peek() != '[') return "";
    _pos++;
    int depth = 1;
    size_t start = _pos;
    while (!eof() && depth > 0) {
      char ch = next();
      if (ch == '[') depth++;
      else if (ch == ']') depth--;
    }
    size_t endPos = (depth == 0) ? (_pos - 1) : _pos;
    return String(_s + start, endPos - start);
  }

  int32_t parseSubOrGroup(int depth) {
    if (depth >= MAX_PARSE_DEPTH) return makeText("", false, false);
    skipSpaces();
    if (eof()) return makeText("", false, false);
    if (peek() == '{') {
      _pos++;
      return parseRow("}", nullptr, depth + 1);
    }
    int32_t a = parseAtom(depth + 1);
    return (a >= 0) ? a : makeText("", false, false);
  }

  int32_t makeText(const String& txt, bool upright, bool opGap) {
    int32_t id = _expr.addNode(MN_TEXT);
    if (id < 0) return -1;
    _expr.nodes[id].text = txt;
    _expr.nodes[id].upright = upright;
    _expr.nodes[id].operatorGap = opGap;
    return id;
  }

  int32_t makeSpace(int px) {
    int32_t id = _expr.addNode(MN_SPACE);
    if (id < 0) return -1;
    _expr.nodes[id].width = (int16_t)px;
    return id;
  }

  char parseDelimToken() {
    skipSpaces();
    if (eof()) return '.';
    char ch = peek();
    if (ch == '\\') {
      _pos++;
      String cmd = readCommandName();
      if (cmd == "{" || cmd == "lbrace") return '{';
      if (cmd == "}" || cmd == "rbrace") return '}';
      if (cmd == "|" || cmd == "vert" || cmd == "lvert" || cmd == "rvert") return '|';
      if (cmd == "langle") return '(';
      if (cmd == "rangle") return ')';
      return '.';
    }
    _pos++;
    if (ch == '(' || ch == ')' || ch == '[' || ch == ']' || ch == '{' || ch == '}' || ch == '|' || ch == '.') {
      return ch;
    }
    return '.';
  }

  int32_t parseMatrixEnv(const String& envName, int depth) {
    MatrixKind mk = MAT_PLAIN;
    if (envName == "cases" || envName == "dcases") mk = MAT_CASES;
    else if (envName == "pmatrix")                 mk = MAT_PAREN;
    else if (envName == "bmatrix")                 mk = MAT_BRACKET;
    else if (envName == "Bmatrix")                 mk = MAT_BRACE;
    else if (envName == "vmatrix")                 mk = MAT_VERT;
    else if (envName == "Vmatrix")                 mk = MAT_DVERT;
    else if (envName == "array" || envName == "tabular") mk = MAT_ARRAY;

    // Consume optional column specification for array/tabular (e.g. {c|cc||c})
    std::vector<uint8_t, MathPsramAllocator<uint8_t>> colSeps;
    if (mk == MAT_ARRAY) {
      skipSpaces();
      if (!eof() && peek() == '{') {
        String spec = readRawGroup();
        uint8_t sepBefore = 0;
        for (size_t si = 0; si < spec.length(); si++) {
          char sc = spec[si];
          if (sc == '|') {
            if (si + 1 < spec.length() && spec[si + 1] == '|') {
              sepBefore = 2;
              si++;
            } else {
              sepBefore = 1;
            }
          } else if (sc == 'l' || sc == 'c' || sc == 'r' || sc == 'p' || sc == 'm') {
            if (colSeps.size() < 24) colSeps.push_back(sepBefore);
            sepBefore = 0;
          }
        }
        colSeps.push_back(sepBefore); // trailing border after last col
      }
    }

    String endTag = "\\end{" + envName + "}";
    std::vector<std::vector<int32_t>> grid;
    std::vector<int32_t> curRow;
    std::vector<uint8_t, MathPsramAllocator<uint8_t>> rowHlines;
    rowHlines.push_back(0);

    while (!eof() && _expr.nodes.size() < MAX_MATH_NODES && grid.size() < 48) {
      skipSpaces();
      // Consume \hline and \cline{...} cleanly before each cell/row
      while (startsWith("\\hline") || startsWith("\\cline")) {
        if (startsWith("\\hline")) {
          _pos += 6;
          if (!rowHlines.empty()) rowHlines.back() = 1;
        } else {
          _pos += 6;
          (void)readRawGroup();
          if (!rowHlines.empty()) rowHlines.back() = 1;
        }
        skipSpaces();
      }
      if (startsWith(endTag.c_str())) {
        _pos += endTag.length();
        break;
      }
      int32_t cell = parseRow("&", endTag.c_str(), depth + 1, true);
      if (curRow.size() < 24 && cell >= 0) curRow.push_back(cell);

      skipSpaces();
      if (startsWith(endTag.c_str())) {
        _pos += endTag.length();
        break;
      } else if (peek() == '&') {
        _pos++;
      } else if (startsWith("\\\\")) {
        _pos += 2;
        grid.push_back(std::move(curRow));
        curRow.clear();
        rowHlines.push_back(0);
      } else if (startsWith("\\hline") || startsWith("\\cline")) {
        continue;
      } else {
        break;
      }
    }
    if (!curRow.empty() && grid.size() < 48) {
      grid.push_back(std::move(curRow));
      if (rowHlines.size() <= grid.size()) rowHlines.push_back(0);
    }

    uint16_t maxCols = 0;
    for (auto& r : grid) {
      if (r.size() > maxCols) maxCols = (uint16_t)r.size();
    }

    int32_t matId = _expr.addNode(MN_MATRIX);
    if (matId < 0) return -1;
    _expr.nodes[matId].subKind = (uint8_t)mk;
    _expr.nodes[matId].rows = (uint16_t)grid.size();
    _expr.nodes[matId].cols = maxCols;
    _expr.nodes[matId].rowHlines = std::move(rowHlines);
    if (mk == MAT_ARRAY) {
      while (colSeps.size() < (size_t)maxCols + 1) colSeps.push_back(0);
      _expr.nodes[matId].colSeps = std::move(colSeps);
    }
    for (auto& r : grid) {
      for (uint16_t c = 0; c < maxCols; c++) {
        if (c < r.size()) {
          _expr.nodes[matId].children.push_back(r[c]);
        } else {
          int32_t emptyId = makeText("", false, false);
          _expr.nodes[matId].children.push_back(emptyId);
        }
      }
    }
    return matId;
  }

  int32_t parseAtom(int depth) {
    if (depth >= MAX_PARSE_DEPTH) return makeText("", false, false);
    skipSpaces();
    if (eof()) return -1;

    char ch = peek();
    if (ch == '{') {
      _pos++;
      return parseRow("}", nullptr, depth + 1);
    }

    if (ch == '\\') {
      _pos++;
      String cmd = readCommandName();

      // Spacing commands
      if (cmd == "," || cmd == "!") return makeSpace(2);
      if (cmd == ";" || cmd == ":") return makeSpace(4);
      if (cmd == " ") return makeSpace(4);
      if (cmd == "quad") return makeSpace(9);
      if (cmd == "qquad") return makeSpace(18);
      if (cmd == "\\") return makeSpace(0); // stray newline outside matrix

      // Escaped literal punctuation
      if (cmd == "{" || cmd == "}" || cmd == "%" || cmd == "_" || cmd == "&" || cmd == "#" || cmd == "$") {
        return makeText(cmd, true, false);
      }

      // Fractions
      if (cmd == "frac" || cmd == "dfrac" || cmd == "tfrac") {
        int32_t numId = parseSubOrGroup(depth + 1);
        int32_t denId = parseSubOrGroup(depth + 1);
        int32_t fId = _expr.addNode(MN_FRAC);
        if (fId < 0) return -1;
        _expr.nodes[fId].subKind = (cmd == "dfrac") ? 1 : (cmd == "tfrac" ? 2 : 0);
        _expr.nodes[fId].children.push_back(numId);
        _expr.nodes[fId].children.push_back(denId);
        return fId;
      }

      // Binomial
      if (cmd == "binom" || cmd == "dbinom") {
        int32_t nId = parseSubOrGroup(depth + 1);
        int32_t kId = parseSubOrGroup(depth + 1);
        int32_t bId = _expr.addNode(MN_BINOM);
        if (bId < 0) return -1;
        _expr.nodes[bId].children.push_back(nId);
        _expr.nodes[bId].children.push_back(kId);
        return bId;
      }

      // Square & n-th root
      if (cmd == "sqrt") {
        String idxRaw = readOptionalBracketRaw();
        int32_t idxId = -1;
        if (idxRaw.length() > 0) {
          Parser subParser(idxRaw.c_str(), idxRaw.length(), _expr);
          idxId = subParser.parseRow(nullptr, nullptr, depth + 1);
        }
        int32_t radId = parseSubOrGroup(depth + 1);
        int32_t sId = _expr.addNode(MN_SQRT);
        if (sId < 0) return -1;
        _expr.nodes[sId].children.push_back(radId);
        if (idxId >= 0) _expr.nodes[sId].children.push_back(idxId);
        return sId;
      }

      // Auto-scaling \left ... \right
      if (cmd == "left") {
        char ld = parseDelimToken();
        int32_t innerId = parseRow("\\right", nullptr, depth + 1);
        char rd = '.';
        if (startsWith("\\right")) {
          _pos += 6;
          rd = parseDelimToken();
        }
        int32_t dId = _expr.addNode(MN_DELIM);
        if (dId < 0) return -1;
        _expr.nodes[dId].leftDelim = ld;
        _expr.nodes[dId].rightDelim = rd;
        _expr.nodes[dId].children.push_back(innerId);
        return dId;
      }

      // Big operators
      if (cmd == "sum" || cmd == "prod" || cmd == "int" || cmd == "lim") {
        int32_t opId = _expr.addNode(MN_BIGOP);
        if (opId < 0) return -1;
        if (cmd == "sum") _expr.nodes[opId].subKind = BO_SUM;
        else if (cmd == "prod") _expr.nodes[opId].subKind = BO_PROD;
        else if (cmd == "int") _expr.nodes[opId].subKind = BO_INT;
        else _expr.nodes[opId].subKind = BO_LIM;
        return opId;
      }

      // Accents, bars & full-width vector/angle hats
      if (cmd == "overline" || cmd == "underline" || cmd == "vec" ||
          cmd == "hat" || cmd == "bar" || cmd == "dot" ||
          cmd == "widehat" || cmd == "overrightarrow" || cmd == "tilde" || cmd == "widetilde" || cmd == "ddot") {
        int32_t innerId = parseSubOrGroup(depth + 1);
        int32_t aId = _expr.addNode(MN_ACCENT);
        if (aId < 0) return -1;
        if (cmd == "overline")             _expr.nodes[aId].subKind = ACC_OVERLINE;
        else if (cmd == "underline")       _expr.nodes[aId].subKind = ACC_UNDERLINE;
        else if (cmd == "vec")             _expr.nodes[aId].subKind = ACC_VEC;
        else if (cmd == "hat")             _expr.nodes[aId].subKind = ACC_HAT;
        else if (cmd == "bar")             _expr.nodes[aId].subKind = ACC_BAR;
        else if (cmd == "widehat")         _expr.nodes[aId].subKind = ACC_WIDEHAT;
        else if (cmd == "overrightarrow")  _expr.nodes[aId].subKind = ACC_OVERARROW;
        else if (cmd == "tilde" || cmd == "widetilde") _expr.nodes[aId].subKind = ACC_TILDE;
        else if (cmd == "ddot")            _expr.nodes[aId].subKind = ACC_DDOT;
        else                               _expr.nodes[aId].subKind = ACC_DOT;
        _expr.nodes[aId].children.push_back(innerId);
        return aId;
      }

      // Boxed result: \boxed{...}
      if (cmd == "boxed" || cmd == "fbox") {
        int32_t innerId = parseSubOrGroup(depth + 1);
        int32_t bxId = _expr.addNode(MN_BOXED);
        if (bxId < 0) return -1;
        _expr.nodes[bxId].children.push_back(innerId);
        return bxId;
      }

      // Stacked annotations: \overset{top}{base}, \underset{bot}{base}
      if (cmd == "overset" || cmd == "underset") {
        int32_t labelId = parseSubOrGroup(depth + 1);
        int32_t baseId = parseSubOrGroup(depth + 1);
        int32_t ouId = _expr.addNode(MN_OVERUNDER);
        if (ouId < 0) return -1;
        _expr.nodes[ouId].a = baseId;
        if (cmd == "overset") _expr.nodes[ouId].c = labelId;
        else                  _expr.nodes[ouId].b = labelId;
        return ouId;
      }

      // Text / font wrappers
      if (cmd == "text" || cmd == "textrm" || cmd == "mathrm" || cmd == "mathbf" || cmd == "textbf" || cmd == "operatorname") {
        String raw = readRawGroup();
        return makeText(raw, true, false);
      }
      if (cmd == "mathbb") {
        String raw = readRawGroup();
        return makeText(mapBlackboard(raw), true, false);
      }
      if (cmd == "mathit") {
        String raw = readRawGroup();
        return makeText(raw, false, false);
      }

      // Environments: cases, pmatrix, bmatrix, vmatrix
      if (cmd == "begin") {
        String env = readRawGroup();
        return parseMatrixEnv(env, depth + 1);
      }

      // Standard upright math functions
      if (isUprightFunc(cmd)) {
        return makeText(cmd, true, false);
      }

      // Known Greek & math symbols
      const SymMap* sym = lookupSym(cmd);
      if (sym) {
        return makeText(sym->utf8, false, sym->isOpGap);
      }

      // Ignore formatting-only commands gracefully
      if (cmd == "displaystyle" || cmd == "textstyle" || cmd == "limits" || cmd == "nolimits" ||
          cmd == "big" || cmd == "Big" || cmd == "bigg" || cmd == "Bigg" || cmd == "right") {
        return makeSpace(0);
      }

      // Graceful fallback for unknown command
      return makeText(cmd, true, false);
    }

    // Consume UTF-8 character or clean operator token
    const char* p = _s + _pos;
    const char* end = _s + _len;
    uint32_t cp = FontMgr::utf8NextCodepoint(p, end);
    _pos = (size_t)(p - _s);

    if (cp == '-') return makeText("−", false, true); // real typographic minus!
    if (cp == '+' || cp == '=' || cp == '<' || cp == '>') {
      String s;
      FontMgr::appendUtf8(s, cp);
      return makeText(s, false, true);
    }
    if (cp == '*') return makeText("⋅", false, true);
    if (cp == ',' || cp == ';') {
      String s;
      FontMgr::appendUtf8(s, cp);
      return makeText(s, true, false);
    }

    // Coalesce consecutive digits into a single text node for clean kerning
    if (cp >= '0' && cp <= '9') {
      String num;
      FontMgr::appendUtf8(num, cp);
      while (!eof() && _s[_pos] >= '0' && _s[_pos] <= '9') {
        num += _s[_pos++];
      }
      // Handle decimal dot followed by digit
      if (_pos + 1 < _len && _s[_pos] == '.' && _s[_pos + 1] >= '0' && _s[_pos + 1] <= '9') {
        num += _s[_pos++];
        while (!eof() && _s[_pos] >= '0' && _s[_pos] <= '9') {
          num += _s[_pos++];
        }
      }
      return makeText(num, true, false);
    }

    String chStr;
    FontMgr::appendUtf8(chStr, cp);
    return makeText(chStr, false, false);
  }

  int32_t parseAtomWithScripts(int depth) {
    int32_t base = parseAtom(depth);
    if (base < 0) return -1;

    int32_t sub = -1;
    int32_t sup = -1;
    while (!eof()) {
      size_t save = _pos;
      skipSpaces();
      if (eof()) { _pos = save; break; }
      char ch = peek();
      if (ch == '_' && sub < 0) {
        _pos++;
        sub = parseSubOrGroup(depth + 1);
      } else if (ch == '^' && sup < 0) {
        _pos++;
        sup = parseSubOrGroup(depth + 1);
      } else {
        _pos = save;
        break;
      }
    }

    if (sub < 0 && sup < 0) return base;

    // Attach limits directly onto MN_BIGOP!
    if (validNode(_expr, base) && _expr.nodes[base].kind == MN_BIGOP) {
      _expr.nodes[base].b = sub;
      _expr.nodes[base].c = sup;
      return base;
    }

    int32_t ssId = _expr.addNode(MN_SUPSUB);
    if (ssId < 0) return base;
    _expr.nodes[ssId].a = base;
    _expr.nodes[ssId].b = sub;
    _expr.nodes[ssId].c = sup;
    return ssId;
  }

  int32_t parseRow(const char* stop1, const char* stop2, int depth, bool stopMatrixSep = false) {
    int32_t rowId = _expr.addNode(MN_ROW);
    if (rowId < 0 || depth >= MAX_PARSE_DEPTH) return rowId;

    while (!eof() && _expr.nodes.size() < MAX_MATH_NODES) {
      skipSpaces();
      if (eof()) break;

      if (stop1 && startsWith(stop1)) {
        if (strcmp(stop1, "}") == 0) {
          _pos++; // consume closing brace
        }
        break;
      }
      if (stop2 && startsWith(stop2)) {
        break;
      }
      if (stopMatrixSep && (peek() == '&' || startsWith("\\\\"))) {
        break;
      }
      if (peek() == '}') {
        // Unmatched closing brace stops row gracefully
        break;
      }

      int32_t atom = parseAtomWithScripts(depth);
      if (atom < 0) break;
      _expr.nodes[rowId].children.push_back(atom);
    }

    return rowId;
  }
};

// =========================================================================
// Box-Model Layout Engine (bottom-up exact pixel metrics)
// =========================================================================
static void layoutNode(MathExpr& expr, int32_t id, FontLevel lvl, bool display) {
  if (id < 0 || id >= (int32_t)expr.nodes.size()) return;
  MathNode& n = expr.nodes[id];
  n.level = lvl;
  n.display = display;

  const int asc = FontMgr::getAscent(lvl);
  const int desc = FontMgr::getDescent(lvl);
  const int axis = FontMgr::getMathAxis(lvl);

  switch (n.kind) {
    case MN_SPACE:
      n.ascent = (int16_t)axis;
      n.descent = 0;
      break;

    case MN_TEXT: {
      if (n.text.length() == 0) {
        n.width = 0;
        n.ascent = (int16_t)(asc / 2);
        n.descent = 0;
      } else {
        int tw = FontMgr::measureUtf8(n.text.c_str(), n.text.length(), lvl);
        int gap = n.operatorGap ? (display ? 3 : 2) : 0;
        n.width = (int16_t)(tw + gap * 2);
        // Slightly tighter vertical box for simple numbers/lowercase? Keep full font asc/desc
        // for crisp alignment and zero diacritic clipping!
        n.ascent = (int16_t)asc;
        n.descent = (int16_t)desc;
      }
      break;
    }

    case MN_ROW: {
      int w = 0;
      int maxAsc = 0;
      int maxDesc = 0;
      // Copy size because children don't reallocate nodes during layout
      for (size_t i = 0; i < n.children.size(); i++) {
        int32_t cid = n.children[i];
        if (!validNode(expr, cid)) continue;
        layoutNode(expr, cid, lvl, display);
        const MathNode& c = expr.nodes[cid];
        w += c.width;
        if (c.ascent > maxAsc) maxAsc = c.ascent;
        if (c.descent > maxDesc) maxDesc = c.descent;
      }
      if (n.children.empty()) {
        maxAsc = asc / 2;
      }
      n.width = (int16_t)w;
      n.ascent = (int16_t)maxAsc;
      n.descent = (int16_t)maxDesc;
      break;
    }

    case MN_FRAC: {
      int32_t numId = n.children.size() > 0 ? n.children[0] : -1;
      int32_t denId = n.children.size() > 1 ? n.children[1] : -1;
      bool useDisplayChild = (display && lvl == FONT_BODY && n.subKind != 2) || (n.subKind == 1);
      FontLevel childLvl = useDisplayChild ? FONT_BODY : stepDown(lvl);
      if (n.subKind == 0 && lvl == FONT_BODY && FontMgr::getOpticalPx(FONT_BODY) <= 15) {
        childLvl = display ? FONT_SCRIPT : stepDown(lvl);
      }
      int numW = 0, numAsc = asc / 2, numDesc = 0;
      int denW = 0, denAsc = asc / 2, denDesc = 0;
      if (validNode(expr, numId)) {
        layoutNode(expr, numId, childLvl, false);
        const MathNode& num = expr.nodes[numId];
        numW = num.width; numAsc = num.ascent; numDesc = num.descent;
      }
      if (validNode(expr, denId)) {
        layoutNode(expr, denId, childLvl, false);
        const MathNode& den = expr.nodes[denId];
        denW = den.width; denAsc = den.ascent; denDesc = den.descent;
      }
      int barW = std::max(numW, denW) + 4;
      int gap = display ? 3 : 2;
      n.width = (int16_t)(barW + 2);
      n.ascent = (int16_t)(axis + gap + numAsc + numDesc);
      n.descent = (int16_t)std::max(0, gap + denAsc + denDesc - axis);
      break;
    }

    case MN_BINOM: {
      int32_t topId = n.children.size() > 0 ? n.children[0] : -1;
      int32_t botId = n.children.size() > 1 ? n.children[1] : -1;
      FontLevel childLvl = display ? FONT_SCRIPT : stepDown(lvl);
      int topW = 0, topAsc = asc / 2, topDesc = 0;
      int botW = 0, botAsc = asc / 2, botDesc = 0;
      if (validNode(expr, topId)) {
        layoutNode(expr, topId, childLvl, false);
        const MathNode& top = expr.nodes[topId];
        topW = top.width; topAsc = top.ascent; topDesc = top.descent;
      }
      if (validNode(expr, botId)) {
        layoutNode(expr, botId, childLvl, false);
        const MathNode& bot = expr.nodes[botId];
        botW = bot.width; botAsc = bot.ascent; botDesc = bot.descent;
      }
      int innerW = std::max(topW, botW) + 2;
      int h = topAsc + topDesc + botAsc + botDesc + 3;
      int delW = std::max(4, std::min(7, 3 + h / 10));
      n.width = (int16_t)(innerW + delW * 2 + 2);
      n.ascent = (int16_t)(axis + h / 2 + 1);
      n.descent = (int16_t)std::max(0, h / 2 + 1 - axis);
      break;
    }

    case MN_SQRT: {
      int32_t radId = n.children.size() > 0 ? n.children[0] : -1;
      int32_t idxId = n.children.size() > 1 ? n.children[1] : -1;
      int radW = 0, radAscBase = asc / 2, radDescBase = 0;
      if (validNode(expr, radId)) {
        layoutNode(expr, radId, lvl, display);
        const MathNode& rad = expr.nodes[radId];
        radW = rad.width; radAscBase = rad.ascent; radDescBase = rad.descent;
      }
      int topPad = 3;
      int radAsc = radAscBase + topPad;
      int radDesc = radDescBase + 1;
      int totalH = radAsc + radDesc;
      int hookW = 4;
      int stemW = std::max(4, std::min(8, 3 + totalH / 9));
      int leadX = 0;
      if (validNode(expr, idxId)) {
        layoutNode(expr, idxId, stepDown(lvl), false);
        const MathNode& idx = expr.nodes[idxId];
        int needed = idx.width - hookW + 1;
        if (needed > 0) leadX = needed;
        int idxTop = std::max(totalH / 2 + 2, 0) + idx.ascent + idx.descent;
        if (idxTop - radDesc > radAsc) {
          radAsc = idxTop - radDesc;
        }
      }
      n.width = (int16_t)(leadX + hookW + stemW + radW + 4);
      n.ascent = (int16_t)radAsc;
      n.descent = (int16_t)radDesc;
      break;
    }

    case MN_SUPSUB: {
      int baseW = 0, baseAsc = asc / 2, baseDesc = 0;
      if (validNode(expr, n.a)) {
        layoutNode(expr, n.a, lvl, display);
        const MathNode& base = expr.nodes[n.a];
        baseW = base.width; baseAsc = base.ascent; baseDesc = base.descent;
      }
      FontLevel scLvl = stepDown(lvl);
      int subW = 0, supW = 0;
      int maxAsc = baseAsc;
      int maxDesc = baseDesc;
      if (validNode(expr, n.b)) {
        layoutNode(expr, n.b, scLvl, false);
        const MathNode& sub = expr.nodes[n.b];
        subW = sub.width;
        int shift = std::max(2, baseDesc + FontMgr::getAscent(scLvl) / 3);
        int sDesc = shift + sub.descent;
        if (sDesc > maxDesc) maxDesc = sDesc;
      }
      if (validNode(expr, n.c)) {
        layoutNode(expr, n.c, scLvl, false);
        const MathNode& sup = expr.nodes[n.c];
        supW = sup.width;
        int shift = std::max(4, baseAsc - FontMgr::getAscent(scLvl) * 2 / 3);
        int sAsc = shift + sup.ascent;
        if (sAsc > maxAsc) maxAsc = sAsc;
      }
      n.width = (int16_t)(baseW + std::max(subW, supW) + 1);
      n.ascent = (int16_t)maxAsc;
      n.descent = (int16_t)maxDesc;
      break;
    }

    case MN_BIGOP: {
      BigOpKind kind = (BigOpKind)n.subKind;
      FontLevel limLvl = stepDown(lvl);
      if (validNode(expr, n.b)) layoutNode(expr, n.b, limLvl, false);
      if (validNode(expr, n.c)) layoutNode(expr, n.c, limLvl, false);

      int symW = 0, symAsc = 0, symDesc = 0;
      if (kind == BO_LIM) {
        symW = FontMgr::measureUtf8("lim", 3, lvl);
        symAsc = asc;
        symDesc = desc;
      } else if (kind == BO_INT) {
        symW = display ? 10 : 7;
        symAsc = display ? (asc + 6) : (asc + 2);
        symDesc = display ? (desc + 6) : (desc + 2);
      } else { // BO_SUM / BO_PROD
        symW = display ? 16 : 11;
        symAsc = display ? (asc + 4) : (asc + 1);
        symDesc = display ? (desc + 4) : (desc + 1);
      }

      bool stacked = display && (kind != BO_INT);
      if (stacked) {
        int w = symW;
        int a = symAsc;
        int d = symDesc;
        if (validNode(expr, n.c)) {
          w = std::max(w, (int)expr.nodes[n.c].width);
          a = symAsc + 2 + expr.nodes[n.c].ascent + expr.nodes[n.c].descent;
        }
        if (validNode(expr, n.b)) {
          w = std::max(w, (int)expr.nodes[n.b].width);
          d = symDesc + 2 + expr.nodes[n.b].ascent + expr.nodes[n.b].descent;
        }
        n.width = (int16_t)(w + 4);
        n.ascent = (int16_t)a;
        n.descent = (int16_t)d;
      } else {
        int subW = validNode(expr, n.b) ? expr.nodes[n.b].width : 0;
        int supW = validNode(expr, n.c) ? expr.nodes[n.c].width : 0;
        int a = symAsc;
        int d = symDesc;
        if (validNode(expr, n.c)) a = std::max(a, symAsc - 2 + expr.nodes[n.c].ascent);
        if (validNode(expr, n.b)) d = std::max(d, symDesc - 2 + expr.nodes[n.b].descent);
        n.width = (int16_t)(symW + std::max(subW, supW) + 3);
        n.ascent = (int16_t)a;
        n.descent = (int16_t)d;
      }
      break;
    }

    case MN_DELIM: {
      int32_t innerId = n.children.size() > 0 ? n.children[0] : -1;
      int inW = 0, inAsc = asc / 2, inDesc = 0;
      if (validNode(expr, innerId)) {
        layoutNode(expr, innerId, lvl, display);
        const MathNode& inner = expr.nodes[innerId];
        inW = inner.width; inAsc = inner.ascent; inDesc = inner.descent;
      }
      int totalH = inAsc + inDesc;
      int dw = std::max(4, std::min(7, 3 + totalH / 12));
      int lw = (n.leftDelim == '.') ? 0 : dw;
      int rw = (n.rightDelim == '.') ? 0 : dw;
      n.width = (int16_t)(lw + inW + rw + 2);
      n.ascent = (int16_t)(inAsc + 1);
      n.descent = (int16_t)(inDesc + 1);
      break;
    }

    case MN_ACCENT: {
      int32_t innerId = n.children.size() > 0 ? n.children[0] : -1;
      int inW = 0, inAsc = asc / 2, inDesc = 0;
      if (validNode(expr, innerId)) {
        layoutNode(expr, innerId, lvl, display);
        const MathNode& inner = expr.nodes[innerId];
        inW = inner.width; inAsc = inner.ascent; inDesc = inner.descent;
      }
      AccentKind ak = (AccentKind)n.subKind;
      n.width = (int16_t)(inW + (ak == ACC_OVERLINE || ak == ACC_UNDERLINE ? 2 : 0));
      n.ascent = (int16_t)(inAsc + (ak == ACC_UNDERLINE ? 0 : 4));
      n.descent = (int16_t)(inDesc + (ak == ACC_UNDERLINE ? 3 : 0));
      break;
    }

    case MN_BOXED: {
      int32_t innerId = n.children.size() > 0 ? n.children[0] : -1;
      int inW = 0, inAsc = asc / 2, inDesc = 0;
      if (validNode(expr, innerId)) {
        layoutNode(expr, innerId, lvl, display);
        const MathNode& inner = expr.nodes[innerId];
        inW = inner.width; inAsc = inner.ascent; inDesc = inner.descent;
      }
      n.width = (int16_t)(inW + 8);
      n.ascent = (int16_t)(inAsc + 4);
      n.descent = (int16_t)(inDesc + 4);
      break;
    }

    case MN_OVERUNDER: {
      int w = 0, a = asc / 2, d = 0;
      if (validNode(expr, n.a)) {
        layoutNode(expr, n.a, lvl, display);
        const MathNode& base = expr.nodes[n.a];
        w = base.width; a = base.ascent; d = base.descent;
      }
      FontLevel scLvl = stepDown(lvl);
      if (validNode(expr, n.c)) {
        layoutNode(expr, n.c, scLvl, false);
        w = std::max(w, (int)expr.nodes[n.c].width);
        a += 2 + expr.nodes[n.c].ascent + expr.nodes[n.c].descent;
      }
      if (validNode(expr, n.b)) {
        layoutNode(expr, n.b, scLvl, false);
        w = std::max(w, (int)expr.nodes[n.b].width);
        d += 2 + expr.nodes[n.b].ascent + expr.nodes[n.b].descent;
      }
      n.width = (int16_t)(w + 2);
      n.ascent = (int16_t)a;
      n.descent = (int16_t)d;
      break;
    }

    case MN_MATRIX: {
      MatrixKind mk = (MatrixKind)n.subKind;
      FontLevel cellLvl = (n.rows >= 2 && lvl == FONT_BODY) ? FONT_SCRIPT : lvl;
      n.colWidths.assign(n.cols, 0);
      n.rowAscents.assign(n.rows, 0);
      n.rowDescents.assign(n.rows, 0);

      for (uint16_t r = 0; r < n.rows; r++) {
        for (uint16_t c = 0; c < n.cols; c++) {
          size_t idx = (size_t)r * n.cols + c;
          if (idx >= n.children.size()) continue;
          int32_t cid = n.children[idx];
          if (!validNode(expr, cid)) continue;
          layoutNode(expr, cid, cellLvl, false);
          const MathNode& cell = expr.nodes[cid];
          if (cell.width > n.colWidths[c]) n.colWidths[c] = cell.width;
          if (cell.ascent > n.rowAscents[r]) n.rowAscents[r] = cell.ascent;
          if (cell.descent > n.rowDescents[r]) n.rowDescents[r] = cell.descent;
        }
      }

      int colGap = (mk == MAT_ARRAY) ? 10 : 8;
      int rowGap = (mk == MAT_ARRAY) ? 5 : 3;
      int innerW = 0;
      for (uint16_t c = 0; c < n.cols; c++) {
        innerW += n.colWidths[c];
        if (c + 1 < n.cols) innerW += colGap;
      }
      int totalH = 0;
      for (uint16_t r = 0; r < n.rows; r++) {
        totalH += n.rowAscents[r] + n.rowDescents[r];
        if (r + 1 < n.rows) totalH += rowGap;
      }

      int lw = 0, rw = 0;
      if (mk == MAT_CASES) { lw = 7; rw = 1; }
      else if (mk == MAT_PAREN || mk == MAT_BRACKET || mk == MAT_VERT || mk == MAT_BRACE) { lw = 6; rw = 6; }
      else if (mk == MAT_DVERT) { lw = 8; rw = 8; }
      else if (mk == MAT_ARRAY) { lw = 4; rw = 4; }

      n.width = (int16_t)(lw + innerW + rw + 2);
      n.ascent = (int16_t)(axis + (totalH + 1) / 2);
      n.descent = (int16_t)std::max(0, (totalH + 1) / 2 - axis);
      break;
    }
  }
}

// =========================================================================
// Crisp Vector Primitives (brackets, braces, sum, prod, int, radicals)
// =========================================================================
static void drawScaledDelim(M5Canvas& cv, char delim, int32_t x, int32_t topY, int32_t botY,
                            int32_t w, uint32_t color) {
  if (delim == '.' || botY <= topY) return;
  int32_t h = botY - topY;
  int32_t midY = (topY + botY) / 2;

  switch (delim) {
    case '|':
      cv.drawFastVLine(x + w / 2, topY, h + 1, color);
      break;

    case '[':
      cv.drawFastVLine(x + 1, topY, h + 1, color);
      cv.drawFastHLine(x + 1, topY, std::max<int32_t>(2, w - 1), color);
      cv.drawFastHLine(x + 1, botY, std::max<int32_t>(2, w - 1), color);
      break;

    case ']':
      cv.drawFastVLine(x + w - 2, topY, h + 1, color);
      cv.drawFastHLine(x, topY, std::max<int32_t>(2, w - 1), color);
      cv.drawFastHLine(x, botY, std::max<int32_t>(2, w - 1), color);
      break;

    case '(': {
      int32_t rx = x + w - 1;
      int32_t lx = x + 1;
      int32_t curve = std::min<int32_t>(h / 3, 6);
      if (curve < 2) curve = 2;
      cv.drawLine(rx, topY, lx + 1, topY + curve / 2, color);
      cv.drawLine(lx + 1, topY + curve / 2, lx, topY + curve, color);
      if (botY - curve > topY + curve) {
        cv.drawFastVLine(lx, topY + curve, (botY - curve) - (topY + curve) + 1, color);
      }
      cv.drawLine(lx, botY - curve, lx + 1, botY - curve / 2, color);
      cv.drawLine(lx + 1, botY - curve / 2, rx, botY, color);
      break;
    }

    case ')': {
      int32_t lx = x;
      int32_t rx = x + w - 2;
      int32_t curve = std::min<int32_t>(h / 3, 6);
      if (curve < 2) curve = 2;
      cv.drawLine(lx, topY, rx - 1, topY + curve / 2, color);
      cv.drawLine(rx - 1, topY + curve / 2, rx, topY + curve, color);
      if (botY - curve > topY + curve) {
        cv.drawFastVLine(rx, topY + curve, (botY - curve) - (topY + curve) + 1, color);
      }
      cv.drawLine(rx, botY - curve, rx - 1, botY - curve / 2, color);
      cv.drawLine(rx - 1, botY - curve / 2, lx, botY, color);
      break;
    }

    case '{': {
      int32_t cx = x + w / 2;
      int32_t rx = x + w - 1;
      int32_t lx = x;
      // Top hook
      cv.drawLine(rx, topY, cx, topY + 2, color);
      if (midY - 2 > topY + 2) cv.drawFastVLine(cx, topY + 2, (midY - 2) - (topY + 2) + 1, color);
      // Middle cusp pointing left
      cv.drawLine(cx, midY - 2, lx, midY, color);
      cv.drawLine(lx, midY, cx, midY + 2, color);
      // Bottom hook
      if (botY - 2 > midY + 2) cv.drawFastVLine(cx, midY + 2, (botY - 2) - (midY + 2) + 1, color);
      cv.drawLine(cx, botY - 2, rx, botY, color);
      break;
    }

    case '}': {
      int32_t cx = x + w / 2;
      int32_t rx = x + w - 1;
      int32_t lx = x;
      cv.drawLine(lx, topY, cx, topY + 2, color);
      if (midY - 2 > topY + 2) cv.drawFastVLine(cx, topY + 2, (midY - 2) - (topY + 2) + 1, color);
      cv.drawLine(cx, midY - 2, rx, midY, color);
      cv.drawLine(rx, midY, cx, midY + 2, color);
      if (botY - 2 > midY + 2) cv.drawFastVLine(cx, midY + 2, (botY - 2) - (midY + 2) + 1, color);
      cv.drawLine(cx, botY - 2, lx, botY, color);
      break;
    }

    default:
      break;
  }
}

static void drawVectorBigOp(M5Canvas& cv, BigOpKind kind, int32_t x, int32_t topY, int32_t botY,
                            int32_t w, uint32_t color) {
  int32_t midY = (topY + botY) / 2;
  if (kind == BO_SUM) {
    // Crisp Σ polygon
    cv.drawFastHLine(x, topY, w, color);
    cv.drawFastHLine(x, botY, w, color);
    // Serifs
    cv.drawFastVLine(x + w - 1, topY, 3, color);
    cv.drawFastVLine(x + w - 1, botY - 2, 3, color);
    // Diagonal chevron
    int32_t apexX = x + w / 2 + 1;
    cv.drawLine(x, topY, apexX, midY, color);
    cv.drawLine(x + 1, topY, apexX + 1, midY, color);
    cv.drawLine(apexX, midY, x, botY, color);
  } else if (kind == BO_PROD) {
    // Crisp Π shape
    cv.drawFastHLine(x, topY, w, color);
    int32_t legL = x + 2;
    int32_t legR = x + w - 3;
    cv.drawFastVLine(legL, topY, botY - topY + 1, color);
    cv.drawFastVLine(legL + 1, topY, botY - topY + 1, color);
    cv.drawFastVLine(legR, topY, botY - topY + 1, color);
    cv.drawFastVLine(legR - 1, topY, botY - topY + 1, color);
    // Feet serifs
    cv.drawFastHLine(x + 1, botY, 4, color);
    cv.drawFastHLine(x + w - 5, botY, 4, color);
  } else if (kind == BO_INT) {
    // Crisp tall integral ∫
    int32_t cx = x + w / 2;
    int32_t h = botY - topY;
    int32_t hook = std::max<int32_t>(2, w / 3);
    int32_t topStem = topY + std::min<int32_t>(4, h / 4);
    int32_t botStem = botY - std::min<int32_t>(4, h / 4);
    // Top hook curving right
    cv.drawLine(cx + hook, topY, cx + 1, topY + 1, color);
    cv.drawLine(cx + 1, topY + 1, cx, topStem, color);
    // Main stem
    cv.drawFastVLine(cx, topStem, std::max<int32_t>(1, botStem - topStem + 1), color);
    // Bottom hook curving left
    cv.drawLine(cx, botStem, cx - 1, botY - 1, color);
    cv.drawLine(cx - 1, botY - 1, cx - hook, botY, color);
    // Terminal dots for elegance
    cv.drawPixel(cx + hook, topY + 1, color);
    cv.drawPixel(cx - hook, botY - 1, color);
  }
}

// =========================================================================
// Recursive Node Renderer
// =========================================================================
static void drawNode(M5Canvas& cv, const MathExpr& expr, int32_t id,
                     int32_t x, int32_t baselineY, uint32_t fg, uint32_t dim) {
  if (id < 0 || id >= (int32_t)expr.nodes.size()) return;
  const MathNode& n = expr.nodes[id];
  const FontLevel lvl = n.level;
  const int axis = FontMgr::getMathAxis(lvl);

  switch (n.kind) {
    case MN_SPACE:
      break;

    case MN_TEXT: {
      if (n.text.length() == 0) break;
      int gap = n.operatorGap ? (n.display ? 3 : 2) : 0;
      FontMgr::drawUtf8AtBaseline(cv, n.text.c_str(), n.text.length(), x + gap, baselineY, fg, lvl);
      break;
    }

    case MN_ROW: {
      int32_t cx = x;
      for (int32_t cid : n.children) {
        if (!validNode(expr, cid)) continue;
        drawNode(cv, expr, cid, cx, baselineY, fg, dim);
        cx += expr.nodes[cid].width;
      }
      break;
    }

    case MN_FRAC: {
      int32_t numId = n.children.size() > 0 ? n.children[0] : -1;
      int32_t denId = n.children.size() > 1 ? n.children[1] : -1;
      int numW = validNode(expr, numId) ? expr.nodes[numId].width : 0;
      int numDesc = validNode(expr, numId) ? expr.nodes[numId].descent : 0;
      int denW = validNode(expr, denId) ? expr.nodes[denId].width : 0;
      int denAsc = validNode(expr, denId) ? expr.nodes[denId].ascent : 0;
      int barW = std::max(numW, denW) + 4;
      int gap = n.display ? 3 : 2;
      int32_t barY = baselineY - axis;
      int32_t barX = x + 1;
      cv.drawFastHLine(barX, barY, barW, fg);
      if (validNode(expr, numId)) {
        int32_t nx = barX + (barW - numW) / 2;
        int32_t nBase = barY - gap - numDesc;
        drawNode(cv, expr, numId, nx, nBase, fg, dim);
      }
      if (validNode(expr, denId)) {
        int32_t dx = barX + (barW - denW) / 2;
        int32_t dBase = barY + gap + denAsc;
        drawNode(cv, expr, denId, dx, dBase, fg, dim);
      }
      break;
    }

    case MN_BINOM: {
      int32_t topId = n.children.size() > 0 ? n.children[0] : -1;
      int32_t botId = n.children.size() > 1 ? n.children[1] : -1;
      int topW = validNode(expr, topId) ? expr.nodes[topId].width : 0;
      int topAsc = validNode(expr, topId) ? expr.nodes[topId].ascent : 0;
      int topDesc = validNode(expr, topId) ? expr.nodes[topId].descent : 0;
      int botW = validNode(expr, botId) ? expr.nodes[botId].width : 0;
      int botAsc = validNode(expr, botId) ? expr.nodes[botId].ascent : 0;
      int botDesc = validNode(expr, botId) ? expr.nodes[botId].descent : 0;
      int innerW = std::max(topW, botW) + 2;
      int h = topAsc + topDesc + botAsc + botDesc + 3;
      int delW = std::max(4, std::min(7, 3 + h / 10));
      int32_t topY = baselineY - n.ascent;
      int32_t botY = baselineY + n.descent;
      drawScaledDelim(cv, '(', x, topY, botY, delW, fg);
      int32_t innerX = x + delW + 1;
      if (validNode(expr, topId)) {
        drawNode(cv, expr, topId, innerX + (innerW - topW) / 2, topY + topAsc + 1, fg, dim);
      }
      if (validNode(expr, botId)) {
        drawNode(cv, expr, botId, innerX + (innerW - botW) / 2, botY - botDesc - 1, fg, dim);
      }
      drawScaledDelim(cv, ')', innerX + innerW + 1, topY, botY, delW, fg);
      break;
    }

    case MN_SQRT: {
      int32_t radId = n.children.size() > 0 ? n.children[0] : -1;
      int32_t idxId = n.children.size() > 1 ? n.children[1] : -1;
      int radW = validNode(expr, radId) ? expr.nodes[radId].width : 0;
      int radAsc = validNode(expr, radId) ? expr.nodes[radId].ascent : 0;
      int radDesc = validNode(expr, radId) ? expr.nodes[radId].descent : 0;
      int topPad = 3;
      int32_t radTopY = baselineY - radAsc - topPad;
      int32_t radBotY = baselineY + radDesc + 1;
      int totalH = radBotY - radTopY;
      int hookW = 4;
      int stemW = std::max(4, std::min(8, 3 + totalH / 9));
      int leadX = 0;
      if (validNode(expr, idxId)) {
        const MathNode& idx = expr.nodes[idxId];
        int needed = idx.width - hookW + 1;
        if (needed > 0) leadX = needed;
      }

      int32_t rx = x + leadX;
      int32_t hookY = radTopY + (totalH * 5) / 8;
      cv.drawLine(rx, hookY, rx + 2, hookY - 1, fg);
      cv.drawLine(rx + 2, hookY - 1, rx + hookW, radBotY, fg);
      cv.drawLine(rx + hookW, radBotY, rx + hookW + stemW, radTopY, fg);
      int32_t barLen = radW + 3;
      cv.drawFastHLine(rx + hookW + stemW, radTopY, barLen, fg);
      cv.drawFastVLine(rx + hookW + stemW + barLen - 1, radTopY, 3, fg);

      if (validNode(expr, idxId)) {
        const MathNode& idx = expr.nodes[idxId];
        int32_t idxX = rx + hookW - idx.width;
        if (idxX < x) idxX = x;
        int32_t idxBase = hookY - 3 - idx.descent;
        drawNode(cv, expr, idxId, idxX, idxBase, fg, dim);
      }

      if (validNode(expr, radId)) {
        drawNode(cv, expr, radId, rx + hookW + stemW + 1, baselineY, fg, dim);
      }
      break;
    }

    case MN_SUPSUB: {
      int baseW = 0, baseAsc = 0, baseDesc = 0;
      if (validNode(expr, n.a)) {
        const MathNode& base = expr.nodes[n.a];
        baseW = base.width; baseAsc = base.ascent; baseDesc = base.descent;
        drawNode(cv, expr, n.a, x, baselineY, fg, dim);
      }
      int32_t sx = x + baseW + 1;
      FontLevel scLvl = stepDown(lvl);
      if (validNode(expr, n.b)) {
        int shift = std::max(2, baseDesc + FontMgr::getAscent(scLvl) / 3);
        drawNode(cv, expr, n.b, sx, baselineY + shift, fg, dim);
      }
      if (validNode(expr, n.c)) {
        int shift = std::max(4, baseAsc - FontMgr::getAscent(scLvl) * 2 / 3);
        drawNode(cv, expr, n.c, sx, baselineY - shift, fg, dim);
      }
      break;
    }

    case MN_BIGOP: {
      BigOpKind kind = (BigOpKind)n.subKind;
      int symW = 0, symAsc = 0, symDesc = 0;
      int asc = FontMgr::getAscent(lvl);
      int desc = FontMgr::getDescent(lvl);
      if (kind == BO_LIM) {
        symW = FontMgr::measureUtf8("lim", 3, lvl);
        symAsc = asc;
        symDesc = desc;
      } else if (kind == BO_INT) {
        symW = n.display ? 10 : 7;
        symAsc = n.display ? (asc + 6) : (asc + 2);
        symDesc = n.display ? (desc + 6) : (desc + 2);
      } else {
        symW = n.display ? 16 : 11;
        symAsc = n.display ? (asc + 4) : (asc + 1);
        symDesc = n.display ? (desc + 4) : (desc + 1);
      }

      bool stacked = n.display && (kind != BO_INT);
      if (stacked) {
        int32_t symX = x + (n.width - symW) / 2;
        if (kind == BO_LIM) {
          FontMgr::drawUtf8AtBaseline(cv, "lim", 3, symX, baselineY, fg, lvl);
        } else {
          drawVectorBigOp(cv, kind, symX, baselineY - symAsc, baselineY + symDesc, symW, fg);
        }
        if (validNode(expr, n.c)) {
          const MathNode& sup = expr.nodes[n.c];
          int32_t tx = x + (n.width - sup.width) / 2;
          drawNode(cv, expr, n.c, tx, baselineY - symAsc - 2 - sup.descent, fg, dim);
        }
        if (validNode(expr, n.b)) {
          const MathNode& sub = expr.nodes[n.b];
          int32_t bx = x + (n.width - sub.width) / 2;
          drawNode(cv, expr, n.b, bx, baselineY + symDesc + 2 + sub.ascent, fg, dim);
        }
      } else {
        if (kind == BO_LIM) {
          FontMgr::drawUtf8AtBaseline(cv, "lim", 3, x, baselineY, fg, lvl);
        } else {
          drawVectorBigOp(cv, kind, x, baselineY - symAsc, baselineY + symDesc, symW, fg);
        }
        int32_t lx = x + symW + 1;
        if (validNode(expr, n.c)) {
          drawNode(cv, expr, n.c, lx, baselineY - symAsc + expr.nodes[n.c].ascent - 1, fg, dim);
        }
        if (validNode(expr, n.b)) {
          drawNode(cv, expr, n.b, lx, baselineY + symDesc - expr.nodes[n.b].descent + 1, fg, dim);
        }
      }
      break;
    }

    case MN_DELIM: {
      int32_t innerId = n.children.size() > 0 ? n.children[0] : -1;
      int inW = validNode(expr, innerId) ? expr.nodes[innerId].width : 0;
      int inAsc = validNode(expr, innerId) ? expr.nodes[innerId].ascent : 0;
      int inDesc = validNode(expr, innerId) ? expr.nodes[innerId].descent : 0;
      int totalH = inAsc + inDesc;
      int dw = std::max(4, std::min(7, 3 + totalH / 12));
      int lw = (n.leftDelim == '.') ? 0 : dw;
      int32_t topY = baselineY - n.ascent;
      int32_t botY = baselineY + n.descent;
      if (n.leftDelim != '.') drawScaledDelim(cv, n.leftDelim, x, topY, botY, dw, fg);
      if (validNode(expr, innerId)) drawNode(cv, expr, innerId, x + lw + 1, baselineY, fg, dim);
      if (n.rightDelim != '.') drawScaledDelim(cv, n.rightDelim, x + lw + 1 + inW, topY, botY, dw, fg);
      break;
    }

    case MN_ACCENT: {
      int32_t innerId = n.children.size() > 0 ? n.children[0] : -1;
      int inW = validNode(expr, innerId) ? expr.nodes[innerId].width : 0;
      int inAsc = validNode(expr, innerId) ? expr.nodes[innerId].ascent : 0;
      int inDesc = validNode(expr, innerId) ? expr.nodes[innerId].descent : 0;
      AccentKind ak = (AccentKind)n.subKind;
      int32_t ix = x + (ak == ACC_OVERLINE || ak == ACC_UNDERLINE ? 1 : 0);
      if (validNode(expr, innerId)) drawNode(cv, expr, innerId, ix, baselineY, fg, dim);
      int32_t topY = baselineY - inAsc - 2;
      int32_t cx = ix + inW / 2;
      switch (ak) {
        case ACC_OVERLINE:
          cv.drawFastHLine(x, topY, inW + 2, fg);
          break;
        case ACC_UNDERLINE:
          cv.drawFastHLine(x, baselineY + inDesc + 1, inW + 2, fg);
          break;
        case ACC_BAR:
          cv.drawFastHLine(ix, topY, std::max<int32_t>(3, inW), fg);
          break;
        case ACC_VEC:
        case ACC_OVERARROW: {
          int32_t len = std::max<int32_t>(ak == ACC_OVERARROW ? 8 : 5, inW + (ak == ACC_OVERARROW ? 2 : 0));
          int32_t vx = ix + (inW - len) / 2;
          cv.drawFastHLine(vx, topY, len, fg);
          cv.drawPixel(vx + len - 2, topY - 1, fg);
          cv.drawPixel(vx + len - 2, topY + 1, fg);
          if (ak == ACC_OVERARROW) {
            cv.drawPixel(vx + len - 3, topY - 2, fg);
            cv.drawPixel(vx + len - 3, topY + 2, fg);
          }
          break;
        }
        case ACC_HAT:
          cv.drawLine(cx - 3, topY + 1, cx, topY - 2, fg);
          cv.drawLine(cx, topY - 2, cx + 3, topY + 1, fg);
          break;
        case ACC_WIDEHAT: {
          int32_t half = std::max<int32_t>(4, inW / 2);
          cv.drawLine(cx - half, topY + 1, cx, topY - 2, fg);
          cv.drawLine(cx, topY - 2, cx + half, topY + 1, fg);
          break;
        }
        case ACC_TILDE: {
          int32_t half = std::max<int32_t>(4, inW / 2);
          cv.drawLine(cx - half, topY + 1, cx - half / 2, topY - 1, fg);
          cv.drawLine(cx - half / 2, topY - 1, cx + half / 2, topY + 1, fg);
          cv.drawLine(cx + half / 2, topY + 1, cx + half, topY - 1, fg);
          break;
        }
        case ACC_DOT:
          cv.fillRect(cx, topY - 1, 2, 2, fg);
          break;
        case ACC_DDOT:
          cv.fillRect(cx - 3, topY - 1, 2, 2, fg);
          cv.fillRect(cx + 1, topY - 1, 2, 2, fg);
          break;
      }
      break;
    }

    case MN_BOXED: {
      int32_t innerId = n.children.size() > 0 ? n.children[0] : -1;
      int32_t topY = baselineY - n.ascent;
      int32_t boxH = n.ascent + n.descent;
      cv.drawRoundRect(x, topY, n.width, boxH, 3, fg);
      if (validNode(expr, innerId)) drawNode(cv, expr, innerId, x + 4, baselineY, fg, dim);
      break;
    }

    case MN_OVERUNDER: {
      int baseW = 0, baseAsc = 0, baseDesc = 0;
      if (validNode(expr, n.a)) {
        const MathNode& base = expr.nodes[n.a];
        baseW = base.width; baseAsc = base.ascent; baseDesc = base.descent;
        int32_t bx = x + (n.width - baseW) / 2;
        drawNode(cv, expr, n.a, bx, baselineY, fg, dim);
      }
      if (validNode(expr, n.c)) {
        const MathNode& top = expr.nodes[n.c];
        drawNode(cv, expr, n.c, x + (n.width - top.width) / 2, baselineY - baseAsc - 2 - top.descent, fg, dim);
      }
      if (validNode(expr, n.b)) {
        const MathNode& bot = expr.nodes[n.b];
        drawNode(cv, expr, n.b, x + (n.width - bot.width) / 2, baselineY + baseDesc + 2 + bot.ascent, fg, dim);
      }
      break;
    }

    case MN_MATRIX: {
      MatrixKind mk = (MatrixKind)n.subKind;
      int lw = 0, rw = 0;
      if (mk == MAT_CASES) { lw = 7; rw = 1; }
      else if (mk == MAT_PAREN || mk == MAT_BRACKET || mk == MAT_VERT || mk == MAT_BRACE) { lw = 6; rw = 6; }
      else if (mk == MAT_DVERT) { lw = 8; rw = 8; }
      else if (mk == MAT_ARRAY) { lw = 4; rw = 4; }
      int32_t topY = baselineY - n.ascent;
      int32_t botY = baselineY + n.descent;
      if (mk == MAT_CASES) {
        drawScaledDelim(cv, '{', x, topY, botY, 6, fg);
      } else if (mk == MAT_PAREN) {
        drawScaledDelim(cv, '(', x, topY, botY, 5, fg);
        drawScaledDelim(cv, ')', x + n.width - 5, topY, botY, 5, fg);
      } else if (mk == MAT_BRACKET) {
        drawScaledDelim(cv, '[', x, topY, botY, 5, fg);
        drawScaledDelim(cv, ']', x + n.width - 5, topY, botY, 5, fg);
      } else if (mk == MAT_BRACE) {
        drawScaledDelim(cv, '{', x, topY, botY, 5, fg);
        drawScaledDelim(cv, '}', x + n.width - 5, topY, botY, 5, fg);
      } else if (mk == MAT_VERT) {
        drawScaledDelim(cv, '|', x, topY, botY, 5, fg);
        drawScaledDelim(cv, '|', x + n.width - 5, topY, botY, 5, fg);
      } else if (mk == MAT_DVERT) {
        drawScaledDelim(cv, '|', x, topY, botY, 3, fg);
        drawScaledDelim(cv, '|', x + 3, topY, botY, 3, fg);
        drawScaledDelim(cv, '|', x + n.width - 6, topY, botY, 3, fg);
        drawScaledDelim(cv, '|', x + n.width - 3, topY, botY, 3, fg);
      }

      int colGap = (mk == MAT_ARRAY) ? 10 : 8;
      int rowGap = (mk == MAT_ARRAY) ? 5 : 3;

      // Vertical array dividers (|, ||)
      if (mk == MAT_ARRAY && n.colSeps.size() >= (size_t)n.cols + 1) {
        int32_t vx = x + lw + 1;
        for (uint16_t c = 0; c <= n.cols; c++) {
          uint8_t sep = n.colSeps[c];
          if (sep > 0) {
            int32_t lineX = (c == 0) ? (x + 2) : (c == n.cols ? (x + n.width - 3) : (vx - colGap / 2));
            if (sep == 1) {
              cv.drawFastVLine(lineX, topY, botY - topY + 1, dim);
            } else {
              cv.drawFastVLine(lineX - 1, topY, botY - topY + 1, fg);
              cv.drawFastVLine(lineX + 1, topY, botY - topY + 1, fg);
            }
          }
          if (c < n.cols) vx += n.colWidths[c] + colGap;
        }
      }

      int32_t ry = topY;
      for (uint16_t r = 0; r < n.rows; r++) {
        if (mk == MAT_ARRAY && r < n.rowHlines.size() && n.rowHlines[r]) {
          cv.drawFastHLine(x + 1, ry - 2, n.width - 2, dim);
        }
        int32_t rowBase = ry + n.rowAscents[r];
        int32_t cx = x + lw + 1;
        for (uint16_t c = 0; c < n.cols; c++) {
          size_t idx = (size_t)r * n.cols + c;
          if (idx >= n.children.size()) continue;
          int32_t cid = n.children[idx];
          if (!validNode(expr, cid)) continue;
          const MathNode& cell = expr.nodes[cid];
          int32_t cellX = (mk == MAT_CASES) ? cx : (cx + (n.colWidths[c] - cell.width) / 2);
          drawNode(cv, expr, cid, cellX, rowBase, fg, dim);
          cx += n.colWidths[c] + colGap;
        }
        ry += n.rowAscents[r] + n.rowDescents[r] + rowGap;
      }
      if (mk == MAT_ARRAY && n.rows < n.rowHlines.size() && n.rowHlines[n.rows]) {
        cv.drawFastHLine(x + 1, botY, n.width - 2, dim);
      }
      break;
    }
  }
}

// =========================================================================
// Public API
// =========================================================================
bool parse(const char* src, size_t len, MathExpr& expr) {
  expr.clear();
  if (!src || len == 0) return false;
  expr.nodes.reserve(std::min<size_t>(64, len + 8));
  Parser p(src, len, expr);
  expr.root = p.parseAll();
  return expr.root >= 0;
}

void layout(MathExpr& expr, FontLevel baseLevel, bool displayMode) {
  expr.baseLevel = baseLevel;
  expr.displayMode = displayMode;
  if (!validNode(expr, expr.root)) {
    expr.width = expr.ascent = expr.descent = 0;
    return;
  }
  layoutNode(expr, expr.root, baseLevel, displayMode);
  const MathNode& r = expr.nodes[expr.root];
  expr.width = r.width;
  expr.ascent = r.ascent;
  expr.descent = r.descent;
}

void draw(M5Canvas& canvas, const MathExpr& expr, int32_t x, int32_t baselineY,
          uint32_t fgColor, uint32_t dimColor) {
  if (!validNode(expr, expr.root)) return;
  drawNode(canvas, expr, expr.root, x, baselineY, fgColor, dimColor);
}

} // namespace MathEngine
