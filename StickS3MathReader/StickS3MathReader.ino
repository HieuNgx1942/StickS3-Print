#include <M5Unified.h>
#include <WiFi.h>
#include "ui_app.h"

void setup() {
  Serial.begin(115200);

  // Power & thermal optimization: turn off Wi-Fi; keep CPU cool at 80 MHz (BLE runs smoothly!)
  WiFi.mode(WIFI_OFF);
  setCpuFrequencyMhz(80);

  auto cfg = M5.config();
  cfg.output_power   = false; // On M5StickS3, output_power drives external 5V Grove/HAT boost — NOT the LCD!
  cfg.internal_imu   = false;
  cfg.internal_mic   = true;  // Register ES8311 mic pins for on-demand Voice recording
  cfg.internal_spk   = false;
  cfg.internal_rtc   = false;
  cfg.led_brightness = 0;
  M5.begin(cfg);
  M5.Mic.end();               // Immediately power down ES8311 analog mic until recording!

  UIApp::init();
}

void loop() {
  UIApp::tick();
}
