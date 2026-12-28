#pragma once
#include <Arduino.h>
#include <M5Unified.h>
#include <functional>
#include "types.h"

namespace BleLink {

using TextReceivedCallback = std::function<void(const String& title, const String& markdown, bool saveToFlash)>;
using RemoteMicCallback    = std::function<void()>;
using StatusCallback       = std::function<void(const String& status)>;
using FixCallback          = std::function<void(uint8_t mode)>;
using DocNameCallback      = std::function<void(const String& docName)>;
using ListDocsCallback     = std::function<void()>;
using WallpaperCallback    = std::function<void(const uint8_t* data, size_t len)>;
using TimeSyncCallback     = std::function<void(int64_t epochSec, int16_t tzOffsetMin)>;

void setTextReceivedCallback(TextReceivedCallback cb);
void setRemoteMicCallback(RemoteMicCallback cb);
void setStatusCallback(StatusCallback cb);
void setFixCallback(FixCallback cb);
void setOpenDocCallback(DocNameCallback cb);
void setDeleteDocCallback(DocNameCallback cb);
void setListDocsCallback(ListDocsCallback cb);
void setClearUserDocsCallback(ListDocsCallback cb);
void setWallpaperCallback(WallpaperCallback cb);
void setClearWallpaperCallback(ListDocsCallback cb);
void setTimeSyncCallback(TimeSyncCallback cb);
void sendDocList(const String& payload);
void notifyBattery(int batteryPct, bool isCharging);

bool start();
void stop();
bool isEnabled();
bool isConnected();
uint32_t idleDisconnectedMs();

// Must be called regularly on main loop (handles RX complete, remote mic trigger, status reply)
void tick(int batteryPct, bool isCharging);

// Live unlimited IMA-ADPCM voice streaming over BLE Notify (zero large PSRAM buffer needed)
bool beginVoiceStream(uint32_t sampleRate);
bool sendVoicePcmChunk(const int16_t* pcm, size_t sampleCount);
bool endVoiceStream(uint32_t durationMs);
void cancelVoiceStream();
bool consumeLiveStatus(String& out);
void clearLiveStatus();

// Encodes 16-bit mono PCM into 4-bit IMA-ADPCM (4:1 compression) and streams over BLE Notify
// Draws live progress bar onto StickS3 canvas.
bool sendPcmAsAdpcm(const int16_t* pcm, size_t sampleCount, uint32_t sampleRate,
                    M5Canvas& canvas, const ThemeColors& theme);

} // namespace BleLink
