#include "storage.h"
#include <M5Unified.h>
#include <LittleFS.h>
#include <Preferences.h>
#include <algorithm>

namespace Storage {

static const char* DOCS_DIR = "/docs";
static const char* TMP_PATH = "/docs/.tmp_write";
static const char* PREFS_NS      = "s3reader";
static const char* LINK_PREFS_NS = "s3link";
static constexpr size_t MAX_DOC_BYTES  = 400 * 1024; // 400 KB per essay (layout lives in 8 MB PSRAM!)
static constexpr size_t MIN_FREE_BYTES = 128 * 1024; // Keep headroom to prevent FS wear/corruption

static bool g_fsReady = false;
static bool g_hasCachedCfg = false;
static AppSettings g_lastSaved;
static bool g_hasCachedLink = false;
static PhoneLinkConfig g_lastSavedLink;

static String docPath(const String& name) {
  return String(DOCS_DIR) + "/" + name;
}

String sanitizeName(const String& raw) {
  String s = raw;
  s.trim();
  // Remove directory traversal and unsafe characters
  int slash = s.lastIndexOf('/');
  if (slash >= 0) s = s.substring(slash + 1);
  slash = s.lastIndexOf('\\');
  if (slash >= 0) s = s.substring(slash + 1);

  String clean;
  for (size_t i = 0; i < s.length(); i++) {
    char c = s[i];
    if (isalnum((unsigned char)c) || c == '_' || c == '-' || c == '.') {
      clean += c;
    } else if (c == ' ') {
      clean += '_';
    }
  }
  while (clean.startsWith(".")) clean = clean.substring(1);
  if (clean.length() == 0) clean = "tai_lieu.md";
  if (!clean.endsWith(".md") && !clean.endsWith(".txt")) {
    clean += ".md";
  }
  if (clean.length() > 48) {
    clean = clean.substring(0, 45) + ".md";
  }
  return clean;
}

bool init() {
  if (g_fsReady) return true;
  if (!LittleFS.begin(true)) {
    return false;
  }
  if (!LittleFS.exists(DOCS_DIR)) {
    LittleFS.mkdir(DOCS_DIR);
  }
  g_fsReady = true;
  return true;
}

std::vector<DocInfo> listDocs() {
  std::vector<DocInfo> list;
  if (!g_fsReady) return list;
  File dir = LittleFS.open(DOCS_DIR);
  if (!dir || !dir.isDirectory()) return list;

  File entry = dir.openNextFile();
  while (entry) {
    if (!entry.isDirectory()) {
      String fname = entry.name();
      int slash = fname.lastIndexOf('/');
      if (slash >= 0) fname = fname.substring(slash + 1);
      if (fname.length() > 0 && !fname.startsWith(".")) {
        DocInfo info;
        info.name = fname;
        info.sizeBytes = entry.size();
        list.push_back(std::move(info));
      }
    }
    entry.close();
    entry = dir.openNextFile();
  }
  dir.close();

  std::sort(list.begin(), list.end(), [](const DocInfo& a, const DocInfo& b) {
    return a.name.compareTo(b.name) < 0;
  });
  return list;
}

bool docExists(const String& name) {
  if (!g_fsReady) return false;
  return LittleFS.exists(docPath(name));
}

bool readDoc(const String& name, String& outContent) {
  outContent = "";
  if (!g_fsReady) return false;
  File f = LittleFS.open(docPath(name), "r");
  if (!f) return false;
  size_t sz = f.size();
  outContent.reserve(sz + 1);
  char buf[256];
  while (f.available()) {
    size_t n = f.readBytes(buf, sizeof(buf) - 1);
    buf[n] = '\0';
    outContent += buf;
  }
  f.close();
  return true;
}

bool writeDoc(const String& name, const String& content) {
  if (!g_fsReady) return false;
  if (content.length() > MAX_DOC_BYTES) return false;

  // Avoid brownout mid-Flash-erase on critically low battery
  int bat = M5.Power.getBatteryLevel();
  bool charging = (M5.Power.isCharging() == m5::Power_Class::is_charging);
  if (bat >= 0 && bat < 8 && !charging) {
    return false;
  }

  String safe = sanitizeName(name);
  String target = docPath(safe);

  // Skip Flash write entirely if existing content is byte-for-byte identical (reduces ROM wear)
  size_t existingSz = 0;
  if (LittleFS.exists(target)) {
    String existing;
    if (readDoc(safe, existing)) {
      existingSz = existing.length();
      if (existing == content) return true;
    }
  }

  // Keep minimum free LittleFS headroom to prevent heavy wear leveling amplification
  size_t freeBytes = (totalBytes() > usedBytes()) ? (totalBytes() - usedBytes()) : 0;
  size_t effectiveFree = freeBytes + existingSz;
  if (effectiveFree < content.length() + MIN_FREE_BYTES) {
    return false;
  }

  // Atomic write via temp file so sudden power loss cannot corrupt existing doc
  if (LittleFS.exists(TMP_PATH)) {
    LittleFS.remove(TMP_PATH);
  }
  File f = LittleFS.open(TMP_PATH, "w");
  if (!f) return false;
  size_t written = f.print(content);
  f.flush();
  f.close();
  if (written != content.length()) {
    LittleFS.remove(TMP_PATH);
    return false;
  }
  if (LittleFS.exists(target)) {
    LittleFS.remove(target);
  }
  if (!LittleFS.rename(TMP_PATH, target)) {
    LittleFS.remove(TMP_PATH);
    return false;
  }
  return true;
}

bool deleteDoc(const String& name) {
  if (!g_fsReady) return false;
  String safe = sanitizeName(name);
  if (!LittleFS.exists(docPath(safe))) return false;
  return LittleFS.remove(docPath(safe));
}

size_t totalBytes() {
  return g_fsReady ? LittleFS.totalBytes() : 0;
}

size_t usedBytes() {
  return g_fsReady ? LittleFS.usedBytes() : 0;
}

void loadSettings(AppSettings& s) {
  Preferences p;
  if (!p.begin(PREFS_NS, true)) return;
  s.fontPreset    = p.getUChar("font", FONT_NORMAL);
  s.rotation      = p.getUChar("rot", 1);
  s.theme         = p.getUChar("theme", THEME_DARK);
  s.brightnessIdx = p.getUChar("bri", 3);
  s.showStatusBar = p.getBool("bar", true);
  s.lastDoc       = p.getString("doc", "01_Bai_Van_Mau.md");
  s.lastScrollY   = p.getInt("sy", 0);
  p.end();
  if (s.fontPreset > FONT_LARGE) s.fontPreset = FONT_NORMAL;
  if (s.theme > THEME_BLUE) s.theme = THEME_DARK;
  if (s.brightnessIdx > 9) s.brightnessIdx = 3;
  if (s.rotation != 0 && s.rotation != 1 && s.rotation != 3) s.rotation = 1;
  g_lastSaved = s;
  g_hasCachedCfg = true;
}

void saveSettings(const AppSettings& s) {
  // Diff-only NVS writes: do not open NVS RW if nothing changed (minimizes Flash wear)
  if (g_hasCachedCfg &&
      s.fontPreset    == g_lastSaved.fontPreset &&
      s.rotation      == g_lastSaved.rotation &&
      s.theme         == g_lastSaved.theme &&
      s.brightnessIdx == g_lastSaved.brightnessIdx &&
      s.showStatusBar == g_lastSaved.showStatusBar &&
      s.lastDoc       == g_lastSaved.lastDoc &&
      s.lastScrollY   == g_lastSaved.lastScrollY) {
    return;
  }

  Preferences p;
  if (!p.begin(PREFS_NS, false)) return;
  if (!g_hasCachedCfg || s.fontPreset    != g_lastSaved.fontPreset)    p.putUChar("font", s.fontPreset);
  if (!g_hasCachedCfg || s.rotation      != g_lastSaved.rotation)      p.putUChar("rot", s.rotation);
  if (!g_hasCachedCfg || s.theme         != g_lastSaved.theme)         p.putUChar("theme", s.theme);
  if (!g_hasCachedCfg || s.brightnessIdx != g_lastSaved.brightnessIdx) p.putUChar("bri", s.brightnessIdx);
  if (!g_hasCachedCfg || s.showStatusBar != g_lastSaved.showStatusBar) p.putBool("bar", s.showStatusBar);
  if (!g_hasCachedCfg || s.lastDoc       != g_lastSaved.lastDoc)       p.putString("doc", s.lastDoc);
  if (!g_hasCachedCfg || s.lastScrollY   != g_lastSaved.lastScrollY)   p.putInt("sy", s.lastScrollY);
  p.end();

  g_lastSaved = s;
  g_hasCachedCfg = true;
}

void loadPhoneConfig(PhoneLinkConfig& c) {
  Preferences p;
  if (!p.begin(LINK_PREFS_NS, true)) return;
  c.hotspotSsid = p.getString("ssid", "");
  c.hotspotPass = p.getString("pass", "");
  p.end();
  c.hotspotSsid.trim();
  g_lastSavedLink = c;
  g_hasCachedLink = true;
}

void savePhoneConfig(const PhoneLinkConfig& c) {
  PhoneLinkConfig clean = c;
  clean.hotspotSsid.trim();
  if (g_hasCachedLink &&
      clean.hotspotSsid == g_lastSavedLink.hotspotSsid &&
      clean.hotspotPass == g_lastSavedLink.hotspotPass) {
    return;
  }
  Preferences p;
  if (!p.begin(LINK_PREFS_NS, false)) return;
  if (!g_hasCachedLink || clean.hotspotSsid != g_lastSavedLink.hotspotSsid) p.putString("ssid", clean.hotspotSsid);
  if (!g_hasCachedLink || clean.hotspotPass != g_lastSavedLink.hotspotPass) p.putString("pass", clean.hotspotPass);
  p.end();
  g_lastSavedLink = clean;
  g_hasCachedLink = true;
}

String nextSavedDocName() {
  char buf[24];
  for (int i = 1; i <= 999; i++) {
    snprintf(buf, sizeof(buf), "Note_%02d.md", i);
    if (!docExists(buf)) return String(buf);
  }
  return "Note_999.md";
}

// =========================================================================
// Rich Vietnamese Sample Documents (auto-seeded on first boot)
// =========================================================================
static const char SAMPLE_ESSAY[] PROGMEM = R"DOC(# Vẻ đẹp của buổi sớm trên cao nguyên

Mỗi khi bình minh vừa hé rạng sau những dãy núi mờ sương, không gian trên cao nguyên như được gột rửa bằng một làn hơi lạnh trong vắt. Từ mái hiên gỗ còn đọng vài giọt sương đêm, ta có thể nghe rõ tiếng gió luồn qua rặng thông già, tiếng chim ríu rít gọi bầy và mùi nhựa thông thoang thoảng hòa cùng hương đất ẩm.

> Đọc một trang văn hay trên màn hình nhỏ sắc nét cũng giống như nhấp một ngụm trà nóng giữa buổi sáng se lạnh: chậm rãi, rõ ràng và không hề vội vã.

## Nhịp sống chậm rãi và tinh tế

Dưới thung lũng, những nếp nhà nhỏ dần hiện lên qua làn mây mỏng. Khói bếp bay lên thẳng đứng rồi tan dần vào bầu trời xanh thẳm. Người dân nơi đây bắt đầu ngày mới rất sớm. Họ ra vườn hái chè, kiểm tra những luống hoa cẩm tú cầu và trò chuyện bên ấm trà mới pha.

**Những điều làm nên sức hút của vùng đất này:**
- Khí hậu mát mẻ quanh năm, sáng se lạnh, trưa nắng dịu.
- Rừng thông xanh ngút ngàn trải dài theo từng triền đồi uốn lượn.
- Giọng nói nhẹ nhàng, mộc mạc và lòng hiếu khách chân thành.
- Tiếng Việt đủ mọi dấu sắc, huyền, hỏi, ngã, nặng đều hiển thị rõ ràng!

## Kiểm tra dấu tiếng Việt đầy đủ

Các chữ cái đặc trưng: **Ă ă Â â Đ đ Ê ê Ô ô Ơ ơ Ư ư**.
Các tổ hợp thanh điệu: ắ ằ ẳ ẵ ặ, ấ ầ ẩ ẫ ậ, ế ề ể ễ ệ, ố ồ ổ ỗ ộ, ớ ờ ở ỡ ợ, ứ ừ ử ữ ự, ỳ ý ỷ ỹ ỵ.

Khi chiều buông xuống, ánh nắng chuyển sang màu vàng mật ong, rọi nghiêng qua từng tán lá. Mặt hồ phản chiếu bầu trời rực đỏ như một tấm gương khổng lồ. Dù cuộc sống hiện đại có hối hả đến đâu, những khoảnh khắc bình yên ấy vẫn luôn là nơi để tâm hồn tìm về nghỉ ngơi.

---
Mẹo sử dụng:
- Nhấn **BtnA** (nút mặt trước): cuộn xuống
- Nhấn **BtnB** (nút cạnh bên): cuộn lên
- Giữ **BtnA/BtnB**: cuộn liên tục
- Nhấn đúp **BtnB** hoặc nhấn cả **2 nút**: mở **Menu** (đổi font, xoay màn hình, bật Wi-Fi nhập bài văn mới!)
)DOC";

static const char SAMPLE_MATH[] PROGMEM = R"DOC(# Công thức Toán học 2D

Mọi công thức dưới đây được vẽ **trực tiếp bằng hình học vector & font nguyên bản** — không mờ nhoè, không viết kiểu `(a)/(b)`!

## 1. Phương trình bậc hai
Với $a \neq 0$, biệt thức $\Delta = b^2 - 4ac$:
$$x_{1,2} = \frac{-b \pm \sqrt{b^2 - 4ac}}{2a}$$

Khi $\Delta > 0$, phương trình có hai nghiệm phân biệt thỏa hệ thức Vi-ét:
$$x_1 + x_2 = -\frac{b}{a}, \quad x_1 x_2 = \frac{c}{a}$$

## 2. Căn bậc n & phân số lồng nhau
$$\sqrt[3]{x^2 + 1} + \sqrt[n]{\frac{a + b}{c - d}}$$

Liên phân số đẹp mắt:
$$\frac{1}{1 + \frac{1}{2 + \frac{1}{x}}}$$

## 3. Tổng, tích, giới hạn, tích phân
$$\sum_{k=1}^{n} k^2 = \frac{n(n+1)(2n+1)}{6}$$

$$\int_{a}^{b} f(x)\,dx = F(b) - F(a)$$

$$\lim_{x \to 0} \frac{\sin x}{x} = 1$$

$$\prod_{i=1}^{n} \left(1 + \frac{1}{i}\right) = n + 1$$

## 4. Tổ hợp, hệ phương trình & ma trận
Nhị thức Newton: $(a+b)^n = \sum_{k=0}^{n} \binom{n}{k} a^{n-k} b^k$

Hệ phương trình:
$$f(x) = \begin{cases} x^2 + 1 & \text{nếu } x \geq 0 \\ -x & \text{nếu } x < 0 \end{cases}$$

Ma trận $2 \times 2$ và định thức:
$$A = \begin{pmatrix} a & b \\ c & d \end{pmatrix}, \quad \begin{vmatrix} a & b \\ c & d \end{vmatrix} = ad - bc$$

## 5. Ký hiệu & vector
$\alpha, \beta, \gamma, \theta, \lambda, \pi, \sigma, \omega, \Omega$
$\overrightarrow{AB} + \vec{v}, \widehat{ABC}, \overline{CD}, \boxed{x = 2}, \forall x \in \mathbb{R}$

## 6. Đồ thị hàm số
```plot
title: y = x^3 - 3x
y = x^3 - 3x
x: -3..3
points: (-1,2), (1,-2)
```

## 7. Bảng biến thiên
```bbt
x: -oo | -1 | 1 | +oo
y': + | 0 | - | 0 | +
y: -oo | / | 2 | \ | -2 | / | +oo
```

## 8. Biểu đồ cột
```chart
type: bar
title: Điểm kiểm tra
data: Toán=9, Lý=8, Hóa=7, Anh=9
```

## 9. Hình học phẳng & không gian
```geo
shape: cn
title: Hình chữ nhật ABCD
labels: a=6, b=4
```

```geo
shape: hopcn
title: Hình hộp chữ nhật
labels: a, b, h
```

```geo
shape: chop
title: Hình chóp S.ABCD
labels: S, A, B, C, D
```

```geo
shape: non
title: Hình nón
labels: r, h, l
```
)DOC";

static const char SAMPLE_PHYSICS[] PROGMEM = R"DOC(# Vật lý & Hóa học cơ bản

Kết hợp văn bản tiếng Việt dài với công thức xen kẽ ngay trong dòng và công thức nổi bật.

## 1. Con lắc đơn
Chu kỳ dao động nhỏ của con lắc đơn chiều dài $l$ tại nơi có gia tốc trọng trường $g$ là:
$$T = 2\pi \sqrt{\frac{l}{g}}$$

## 2. Định luật vạn vật hấp dẫn
Hai chất điểm khối lượng $m_1$ và $m_2$ cách nhau một khoảng $r$ hút nhau với lực:
$$F = G \frac{m_1 m_2}{r^2}$$

## 3. Quang lượng tử & tương đối
Năng lượng của một photon ánh sáng bước sóng $\lambda$ là $E = hf = \frac{hc}{\lambda}$, với $h$ là hằng số Planck.

Hệ thức năng lượng tương đối tính của Einstein:
$$E = \frac{m_0 c^2}{\sqrt{1 - \frac{v^2}{c^2}}}$$

## 4. Động lực học chất khí
Phương trình trạng thái khí lý tưởng: $pV = nRT$, và tốc độ căn quân phương của phân tử khí:
$$v_{\text{rms}} = \sqrt{\frac{3RT}{M}}$$

## 5. Cân bằng hóa học
Cho phản ứng thuận nghịch $aA + bB \Leftrightarrow cC + dD$, hằng số cân bằng:
$$K_c = \frac{[C]^c [D]^d}{[A]^a [B]^b}$$
)DOC";

void seedDefaultsIfEmpty() {
  if (!g_fsReady) return;
  auto existing = listDocs();
  if (!existing.empty()) return;

  writeDoc("01_Bai_Van_Mau.md", FPSTR(SAMPLE_ESSAY));
  writeDoc("02_Cong_Thuc_Toan.md", FPSTR(SAMPLE_MATH));
  writeDoc("03_Vat_Ly_Hoa_Hoc.md", FPSTR(SAMPLE_PHYSICS));
}

} // namespace Storage
