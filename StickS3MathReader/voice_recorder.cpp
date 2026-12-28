#include "voice_recorder.h"
#include "ble_link.h"
#include "font_manager.h"
#include <math.h>
#include <string.h>
#include <algorithm>

#include <vector>

namespace VoiceRec {

static constexpr uint32_t SAMPLE_RATE   = 16000;
static constexpr uint32_t MAX_SECONDS   = 60;                        // Fallback Wi-Fi buffer cap (60s = 1.92 MB PSRAM)
static constexpr size_t   CHUNK_SAMPLES = 1024;
static constexpr size_t   MAX_SAMPLES   = SAMPLE_RATE * MAX_SECONDS; // 960,000 samples
static constexpr size_t   MIN_SAMPLES   = 6400;                      // ~0.4s minimum valid utterance
static constexpr int      WARMUP_CHUNKS = 8;                         // ~512ms ES8311 settle time

static void formatElapsed(char* out, size_t outSz, size_t totalSamples) {
  uint32_t tenths = (uint32_t)((totalSamples * 10ULL) / SAMPLE_RATE);
  uint32_t secs = tenths / 10;
  uint32_t dec = tenths % 10;
  if (secs >= 60) {
    snprintf(out, outSz, "%u:%02u", (unsigned)(secs / 60), (unsigned)(secs % 60));
  } else {
    snprintf(out, outSz, "%u.%us", (unsigned)secs, (unsigned)dec);
  }
}

static uint8_t* g_wavBuf     = nullptr;
static size_t   g_wavLen     = 0;
static uint32_t g_clipId     = 0;
static uint32_t g_durationMs = 0;
static bool     g_recording  = false;

static void drawRecUi(M5Canvas& cv, const ThemeColors& th,
                      const char* header, const char* line1, const char* line2,
                      const char* hint, int barPct = -1, bool recDot = false) {
  int w = cv.width();
  int h = cv.height();
  cv.fillSprite(th.bg);

  // Frosted Liquid Glass header strip
  cv.fillRect(0, 0, w, 18, th.statusBg);
  cv.drawFastHLine(0, 0, w, th.glassSheen);
  cv.drawFastHLine(0, 17, w, th.rule);

  int hx = 8;
  if (recDot) {
    cv.fillCircle(10, 9, 3, 0xEF4444);
    hx = 18;
  }
  FontMgr::drawUtf8Px(cv, header, hx, 13, th.accent, 10);

  // Centered glass card
  int cardX = 8, cardY = 24, cardW = w - 16, cardH = h - 42;
  cv.fillRoundRect(cardX, cardY, cardW, cardH, 8, th.glassCard);
  cv.drawRoundRect(cardX, cardY, cardW, cardH, 8, th.menuBorder);
  cv.drawFastHLine(cardX + 6, cardY + 1, cardW - 12, th.glassSheen);

  int cy = cardY + cardH / 2 - (barPct >= 0 ? 10 : 4);
  if (line1 && line1[0]) {
    int tw = FontMgr::measureUtf8Px(line1, 13);
    FontMgr::drawUtf8Px(cv, line1, std::max<int>(cardX + 6, (w - tw) / 2), cy, th.bold, 13);
  }
  if (line2 && line2[0]) {
    int tw = FontMgr::measureUtf8Px(line2, 11);
    FontMgr::drawUtf8Px(cv, line2, std::max<int>(cardX + 6, (w - tw) / 2), cy + 16, th.math, 11);
  }

  if (barPct >= 0) {
    int bx = cardX + 12;
    int bw = cardW - 24;
    int by = cardY + cardH - 16;
    int pct = std::clamp<int>(barPct, 0, 100);
    cv.fillRoundRect(bx, by, bw, 7, 3, th.scrollTrack);
    cv.drawRoundRect(bx, by, bw, 7, 3, th.menuBorder);
    int fillW = (bw * pct) / 100;
    if (fillW > 2) {
      uint32_t col = recDot ? (pct > 78 ? 0xEF4444 : 0x22C55E) : th.accent;
      cv.fillRoundRect(bx, by, fillW, 7, 3, col);
    }
  }

  if (hint && hint[0]) {
    int tw = FontMgr::measureUtf8Px(hint, 10);
    FontMgr::drawUtf8Px(cv, hint, std::max<int>(4, (w - tw) / 2), h - 5, th.statusFg, 10);
  }
  cv.pushSprite(0, 0);
}

static void writeLE16(uint8_t* p, uint16_t v) {
  p[0] = (uint8_t)(v & 0xFF);
  p[1] = (uint8_t)((v >> 8) & 0xFF);
}
static void writeLE32(uint8_t* p, uint32_t v) {
  p[0] = (uint8_t)(v & 0xFF);
  p[1] = (uint8_t)((v >> 8) & 0xFF);
  p[2] = (uint8_t)((v >> 16) & 0xFF);
  p[3] = (uint8_t)((v >> 24) & 0xFF);
}

static void buildWavHeader(uint8_t hdr[44], uint32_t pcmBytes) {
  uint32_t byteRate = SAMPLE_RATE * 2;
  memcpy(hdr + 0, "RIFF", 4);
  writeLE32(hdr + 4, 36 + pcmBytes);
  memcpy(hdr + 8, "WAVE", 4);
  memcpy(hdr + 12, "fmt ", 4);
  writeLE32(hdr + 16, 16);
  writeLE16(hdr + 20, 1);
  writeLE16(hdr + 22, 1);
  writeLE32(hdr + 24, SAMPLE_RATE);
  writeLE32(hdr + 28, byteRate);
  writeLE16(hdr + 32, 2);
  writeLE16(hdr + 34, 16);
  memcpy(hdr + 36, "data", 4);
  writeLE32(hdr + 40, pcmBytes);
}

bool recordClip(M5Canvas& canvas, const ThemeColors& theme) {
  if (g_recording) return false;
  g_recording = true;

  // Allocate temporary PCM buffer in PSRAM
  int16_t* pcm = (int16_t*)ps_malloc(MAX_SAMPLES * sizeof(int16_t));
  if (!pcm) {
    drawRecUi(canvas, theme, "LỖI MICRO", "Không đủ PSRAM", nullptr, "Thử tắt & bật lại Wi-Fi", -1, false);
    delay(900);
    g_recording = false;
    return false;
  }

  drawRecUi(canvas, theme, "THU ÂM", "Đang bật micro...", "Chờ 0.6 giây", "B: Huỷ", -1, false);
  if (!M5.Mic.begin()) {
    free(pcm);
    drawRecUi(canvas, theme, "LỖI MICRO", "Không bật được ES8311", nullptr, "Đóng...", -1, false);
    delay(900);
    g_recording = false;
    return false;
  }

  // Reuse already-allocated PSRAM pcm buffer during warmup to avoid 2 KB stack array
  bool cancelled = false;
  for (int i = 0; i < WARMUP_CHUNKS; i++) {
    M5.Mic.record(pcm, CHUNK_SAMPLES, SAMPLE_RATE, false);
    while (M5.Mic.isRecording()) {
      M5.update();
      if (M5.BtnB.wasClicked()) { cancelled = true; break; }
      delay(4);
    }
    if (cancelled) break;
  }

  if (cancelled) {
    M5.Mic.end();
    free(pcm);
    g_recording = false;
    return false;
  }

  size_t totalSamples = 0;
  bool stopEarly = false;
  char timeBuf[32];

  while (totalSamples + CHUNK_SAMPLES <= MAX_SAMPLES && !stopEarly && !cancelled) {
    if (!M5.Mic.record(pcm + totalSamples, CHUNK_SAMPLES, SAMPLE_RATE, false)) {
      break;
    }
    while (M5.Mic.isRecording()) {
      M5.update();
      if (M5.BtnB.wasClicked()) { cancelled = true; break; }
      if (M5.BtnA.wasClicked() && totalSamples >= MIN_SAMPLES) { stopEarly = true; }
      delay(4);
    }
    if (cancelled) break;

    int64_t sumSq = 0;
    for (size_t i = 0; i < CHUNK_SAMPLES; i++) {
      int32_t v = pcm[totalSamples + i];
      sumSq += (int64_t)v * v;
    }
    totalSamples += CHUNK_SAMPLES;
    float rms = sqrtf((float)sumSq / (float)CHUNK_SAMPLES);
    int pct = std::clamp<int>((int)(rms * 100.0f / 6000.0f), 0, 100);
    formatElapsed(timeBuf, sizeof(timeBuf), totalSamples);
    drawRecUi(canvas, theme, "THU ÂM", timeBuf, nullptr, "A: Gửi  |  B: Huỷ", pct, true);
  }

  // Always power down ES8311 analog circuitry right after capture!
  M5.Mic.end();

  if (cancelled || totalSamples < MIN_SAMPLES) {
    free(pcm);
    if (!cancelled) {
      drawRecUi(canvas, theme, "MIC STICKS3", "Thu âm quá ngắn", "Hãy nói >= 0.5 giây", "", -1, false);
      delay(900);
    }
    g_recording = false;
    return false;
  }

  // Peak check & gentle auto-gain normalization for quiet speech
  int32_t peak = 0;
  for (size_t i = 0; i < totalSamples; i++) {
    int32_t a = abs((int32_t)pcm[i]);
    if (a > peak) peak = a;
  }
  if (peak < 120) {
    free(pcm);
    drawRecUi(canvas, theme, "MIC STICKS3", "Không nghe thấy tiếng", "Hãy nói gần micro hơn", "", -1, false);
    delay(1000);
    g_recording = false;
    return false;
  }
  if (peak < 12000) {
    float gain = 20000.0f / (float)peak;
    if (gain > 12.0f) gain = 12.0f;
    for (size_t i = 0; i < totalSamples; i++) {
      int32_t v = (int32_t)roundf((float)pcm[i] * gain);
      if (v > 32767) v = 32767;
      if (v < -32768) v = -32768;
      pcm[i] = (int16_t)v;
    }
  }

  // Replace latest PSRAM WAV buffer
  uint32_t pcmBytes = (uint32_t)(totalSamples * sizeof(int16_t));
  size_t newLen = 44 + pcmBytes;
  uint8_t* newBuf = (uint8_t*)ps_malloc(newLen);
  if (!newBuf) {
    free(pcm);
    g_recording = false;
    return false;
  }
  buildWavHeader(newBuf, pcmBytes);
  memcpy(newBuf + 44, pcm, pcmBytes);
  free(pcm);

  if (g_wavBuf) free(g_wavBuf);
  g_wavBuf = newBuf;
  g_wavLen = newLen;
  g_durationMs = (uint32_t)((totalSamples * 1000ULL) / SAMPLE_RATE);
  g_clipId++;
  g_recording = false;
  return true;
}

static void drawRecLiveUi(M5Canvas& cv, const ThemeColors& th,
                          const char* elapsedStr, const String& liveText, int barPct) {
  int w = cv.width();
  int h = cv.height();
  cv.fillSprite(th.bg);

  // Header: recording dot + "THU AM" on left, elapsed timer on right
  cv.fillRect(0, 0, w, 18, th.statusBg);
  cv.drawFastHLine(0, 0, w, th.glassSheen);
  cv.drawFastHLine(0, 17, w, th.rule);
  cv.fillCircle(10, 9, 3, 0xEF4444);
  FontMgr::drawUtf8Px(cv, "THU ÂM", 18, 13, th.accent, 10);
  if (elapsedStr && elapsedStr[0]) {
    int tw = FontMgr::measureUtf8Px(elapsedStr, 10);
    FontMgr::drawUtf8Px(cv, elapsedStr, w - tw - 7, 13, th.statusFg, 10);
  }

  // Center smoked-glass card showing the last 3 wrapped lines of spoken text
  int cardX = 6, cardY = 22, cardW = w - 12, cardH = h - 38;
  cv.fillRoundRect(cardX, cardY, cardW, cardH, 8, th.glassCard);
  cv.drawRoundRect(cardX, cardY, cardW, cardH, 8, th.menuBorder);
  cv.drawFastHLine(cardX + 6, cardY + 1, cardW - 12, th.glassSheen);

  int maxTextW = cardW - 16;
  String src = liveText;
  src.trim();
  if (src.length() == 0) {
    const char* waitMsg = "Đang nghe...";
    int ww = FontMgr::measureUtf8Px(waitMsg, 11);
    FontMgr::drawUtf8Px(cv, waitMsg, std::max<int>(cardX + 8, (w - ww) / 2), cardY + 30, th.statusFg, 11);
  } else {
    // Word-wrap UTF-8 transcript into lines and display the most recent 3 lines
    std::vector<String> lines;
    String cur;
    size_t i = 0, n = src.length();
    const char* p = src.c_str();
    while (i < n) {
      while (i < n && p[i] == ' ') i++;
      if (i >= n) break;
      size_t start = i;
      while (i < n && p[i] != ' ' && p[i] != '\n') i++;
      String tok(p + start, i - start);
      if (i < n && p[i] == '\n') i++;
      String cand = cur.length() ? (cur + " " + tok) : tok;
      if (cur.length() > 0 && FontMgr::measureUtf8Px(cand.c_str(), 11) > maxTextW) {
        lines.push_back(cur);
        cur = tok;
      } else {
        cur = cand;
      }
      // Trim extremely long single word safely by codepoints
      while (cur.length() > 2 && FontMgr::measureUtf8Px(cur.c_str(), 11) > maxTextW) {
        size_t cut = cur.length() - 1;
        while (cut > 0 && ((uint8_t)cur[cut] & 0xC0) == 0x80) cut--;
        lines.push_back(cur.substring(0, cut));
        cur = cur.substring(cut);
      }
    }
    if (cur.length() > 0) lines.push_back(cur);

    size_t maxLines = 3;
    size_t startIdx = (lines.size() > maxLines) ? (lines.size() - maxLines) : 0;
    int lineH = 15;
    int textY = cardY + 18;
    for (size_t li = startIdx; li < lines.size(); li++) {
      bool isNewest = (li + 1 == lines.size());
      FontMgr::drawUtf8Px(cv, lines[li].c_str(), cardX + 8, textY, isNewest ? th.bold : th.fg, 11);
      textY += lineH;
    }
  }

  // Thin rounded audio level meter along the bottom of the card
  int bx = cardX + 10;
  int bw = cardW - 20;
  int by = cardY + cardH - 12;
  int pct = std::clamp<int>(barPct, 0, 100);
  cv.fillRoundRect(bx, by, bw, 5, 2, th.scrollTrack);
  int fillW = (bw * pct) / 100;
  if (fillW > 2) {
    uint32_t col = (pct > 80) ? 0xEF4444 : 0x22C55E;
    cv.fillRoundRect(bx, by, fillW, 5, 2, col);
  }

  const char* hint = "A: Gửi  |  B: Huỷ";
  int hw = FontMgr::measureUtf8Px(hint, 10);
  FontMgr::drawUtf8Px(cv, hint, std::max<int>(4, (w - hw) / 2), h - 4, th.statusFg, 10);
  cv.pushSprite(0, 0);
}

bool recordAndStreamBle(M5Canvas& canvas, const ThemeColors& theme) {
  if (g_recording) return false;
  if (!BleLink::isConnected()) return false;
  g_recording = true;

  static int16_t chunk[CHUNK_SAMPLES];
  drawRecUi(canvas, theme, "THU ÂM AI", "Đang bật micro...", "Chờ 0.5 giây", "B: Huỷ", -1, false);
  if (!M5.Mic.begin()) {
    drawRecUi(canvas, theme, "LỖI MICRO", "Không bật được ES8311", nullptr, "Đóng...", -1, false);
    delay(900);
    g_recording = false;
    return false;
  }

  bool cancelled = false;
  for (int i = 0; i < WARMUP_CHUNKS; i++) {
    M5.Mic.record(chunk, CHUNK_SAMPLES, SAMPLE_RATE, false);
    while (M5.Mic.isRecording()) {
      M5.update();
      if (M5.BtnB.wasClicked()) { cancelled = true; break; }
      delay(4);
    }
    if (cancelled || !BleLink::isConnected()) break;
  }

  // Flush any lingering BtnA click from double-click shortcut so it won't stop immediately
  M5.update();
  (void)M5.BtnA.wasClicked();

  BleLink::clearLiveStatus();
  if (cancelled || !BleLink::isConnected() || !BleLink::beginVoiceStream(SAMPLE_RATE)) {
    M5.Mic.end();
    g_recording = false;
    return false;
  }

  size_t totalSamples = 0;
  bool stopDone = false;
  char timeBuf[32];
  String liveText;
  String incoming;

  while (!stopDone && !cancelled && BleLink::isConnected()) {
    if (!M5.Mic.record(chunk, CHUNK_SAMPLES, SAMPLE_RATE, false)) {
      break;
    }
    while (M5.Mic.isRecording()) {
      M5.update();
      if (M5.BtnB.wasClicked()) { cancelled = true; break; }
      if (M5.BtnA.wasClicked() && totalSamples >= MIN_SAMPLES) { stopDone = true; }
      if (BleLink::consumeLiveStatus(incoming)) {
        liveText = incoming;
      }
      delay(4);
    }
    if (cancelled) break;

    if (!BleLink::sendVoicePcmChunk(chunk, CHUNK_SAMPLES)) {
      break;
    }
    if (BleLink::consumeLiveStatus(incoming)) {
      liveText = incoming;
    }

    int64_t sumSq = 0;
    for (size_t i = 0; i < CHUNK_SAMPLES; i++) {
      int32_t v = chunk[i];
      sumSq += (int64_t)v * v;
    }
    totalSamples += CHUNK_SAMPLES;
    float rms = sqrtf((float)sumSq / (float)CHUNK_SAMPLES);
    int pct = std::clamp<int>((int)(rms * 100.0f / 5500.0f), 0, 100);
    formatElapsed(timeBuf, sizeof(timeBuf), totalSamples);
    drawRecLiveUi(canvas, theme, timeBuf, liveText, pct);
  }

  // Always power down ES8311 analog circuitry right after capture!
  M5.Mic.end();

  if (cancelled || totalSamples < MIN_SAMPLES || !BleLink::isConnected()) {
    BleLink::cancelVoiceStream();
    if (!cancelled && BleLink::isConnected()) {
      drawRecUi(canvas, theme, "MIC AI (BLE)", "Thu âm quá ngắn", "Hãy nói >= 0.5 giây", "", -1, false);
      delay(800);
    }
    g_recording = false;
    return false;
  }

  uint32_t durMs = (uint32_t)((totalSamples * 1000ULL) / SAMPLE_RATE);
  BleLink::endVoiceStream(durMs);
  g_durationMs = durMs;
  g_clipId++;
  g_recording = false;

  drawRecUi(canvas, theme, "ĐÃ GỬI", "Đang xử lý AI...", nullptr, "Kết quả sẽ tự hiện", -1, false);
  return true;
}

uint32_t getClipId()     { return g_clipId; }
const uint8_t* getWavData() { return g_wavBuf; }
size_t getWavLen()          { return g_wavLen; }
const int16_t* getPcmData() {
  return (g_wavBuf && g_wavLen > 44) ? reinterpret_cast<const int16_t*>(g_wavBuf + 44) : nullptr;
}
size_t getPcmSamples() {
  return (g_wavBuf && g_wavLen > 44) ? ((g_wavLen - 44) / 2) : 0;
}
uint32_t getDurationMs()    { return g_durationMs; }
bool isRecording()       { return g_recording; }

void freeBuffer() {
  if (g_wavBuf) {
    free(g_wavBuf);
    g_wavBuf = nullptr;
  }
  g_wavLen = 0;
  g_durationMs = 0;
}

} // namespace VoiceRec
