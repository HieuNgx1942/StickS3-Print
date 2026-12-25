#pragma once
#include <Arduino.h>
#include <functional>

namespace SerialProto {

using OpenDocCallback = std::function<void(const String& docName)>;
using DisplayCallback = std::function<void(const String& title, const String& markdown)>;
using FixCallback     = std::function<void(uint8_t mode)>;

void init(OpenDocCallback openCb, DisplayCallback displayCb = nullptr, FixCallback fixCb = nullptr);
void tick();

} // namespace SerialProto
