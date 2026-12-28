#include <M5Unified.h>
#include <WiFi.h>
#include <esp_heap_caps.h>
#include <driver/rtc_io.h>
#include "ui_app.h"

void setup() {
  Serial.setRxBufferSize(4096);
  Serial.begin(115200);

  // Route general allocations >= 512 B to 8 MB PSRAM to preserve internal DMA SRAM
  // for Bluedroid BLE and display DMA descriptors.
  heap_caps_malloc_extmem_enable(512);

  // Power & thermal optimization: turn off Wi-Fi; keep CPU cool at 80 MHz (BLE runs smoothly!)
  WiFi.mode(WIFI_OFF);
  setCpuFrequencyMhz(80);

  auto cfg = M5.config();
  cfg.output_power   = false; // On M5StickS3, output_power drives external 5V Grove/HAT boost — NOT the LCD!
  cfg.internal_imu   = false;
  cfg.internal_mic   = true;  // Register ES8311 mic pins for on-demand Voice recording
  cfg.internal_spk   = false;
  cfg.internal_rtc   = false; // Disabled for lighter boot/RAM; 24h purge uses monotonic uptime age
  cfg.led_brightness = 0;
  rtc_gpio_deinit(GPIO_NUM_11);
  M5.begin(cfg);
  M5.Mic.end();               // Immediately power down ES8311 analog mic until recording!

  UIApp::init();
}

void loop() {
  UIApp::tick();
}
