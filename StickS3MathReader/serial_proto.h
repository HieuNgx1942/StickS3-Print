#pragma once
#include <Arduino.h>
#include <functional>

namespace SerialProto {

using OpenDocCallback   = std::function<void(const String& docName)>;
using DisplayCallback   = std::function<void(const String& title, const String& markdown)>;
using FixCallback       = std::function<void(uint8_t mode)>;
using WallpaperCallback = std::function<void(const uint8_t* data, size_t len)>;
using SimpleCallback    = std::function<void()>;

void init(OpenDocCallback openCb, DisplayCallback displayCb = nullptr, FixCallback fixCb = nullptr);
void setWallpaperCallbacks(WallpaperCallback wpCb, SimpleCallback clearWpCb);
void setPowerOffCallback(SimpleCallback powerOffCb);
bool isReceivingRaw();
void tick();

} // namespace SerialProto
