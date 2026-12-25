#pragma once
#include <Arduino.h>
#include <M5Unified.h>
#include "types.h"

namespace VoiceRec {

// Interactive blocking capture from StickS3's ES8311 mic into PSRAM (zero Flash writes!):
//  - Wakes ES8311 (~512ms bias warm-up)
//  - Records up to 60s @ 16kHz 16-bit mono PCM (fallback for Wi-Fi AP mode)
//  - Powers ES8311 completely OFF immediately after capture (M5.Mic.end())
//  - Normalizes quiet speech, prepends 44-byte WAV header, increments clipId
// Returns true if a valid new WAV clip is stored in PSRAM.
bool recordClip(M5Canvas& canvas, const ThemeColors& theme);

// Unlimited live streaming over BLE IMA-ADPCM (zero large buffer, no 8s cap!):
//  - Streams 1024-sample chunks continuously as user speaks
//  - Press BtnA to finish & auto-ask AI on phone, BtnB to cancel
//  - Powers ES8311 completely OFF immediately after capture
bool recordAndStreamBle(M5Canvas& canvas, const ThemeColors& theme);

uint32_t       getClipId();
const uint8_t* getWavData();
size_t         getWavLen();
const int16_t* getPcmData();
size_t         getPcmSamples();
uint32_t       getDurationMs();
bool           isRecording();
void           freeBuffer();

} // namespace VoiceRec
