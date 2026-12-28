#pragma once
#include <Arduino.h>
#include <functional>

namespace SerialProto {

using OpenDocCallback   = std::function<void(const String& docName)>;
using DisplayCallback   = std::function<void(const String& title, const String& markdown)>;
using FixCallback       = std::function<void(uint8_t mode)>;
using WallpaperCallback = std::function<void(const uint8_t* data, size_t len)>;
using SimpleCallback    = std::function<void()>;
using TimeSyncCallback  = std::function<void(int64_t epochSec, int16_t tzOffsetMin)>;

void init(OpenDocCallback openCb, DisplayCallback displayCb = nullptr, FixCallback fixCb = nullptr);
void setWallpaperCallbacks(WallpaperCallback wpCb, SimpleCallback clearWpCb);
void setTimeSyncCallback(TimeSyncCallback cb);
void tick();

} // namespace SerialProto
