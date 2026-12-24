#pragma once

// Seeed Studio XIAO ESP32-S3 Pinout (Stage 0)
// Centralized so pins can be easily reassigned later.

// Battery ADC (voltage divider)
#define BAT_ADC   1   // D0 / GPIO1

// Tactile buttons (INPUT_PULLUP to GND)
#define BTN_UP    2   // D1 / GPIO2
#define BTN_OK    3   // D2 / GPIO3
#define BTN_DOWN  4   // D3 / GPIO4

// 0.96" OLED I2C SSD1306 (128x64, address 0x3C)
#define OLED_SDA  5   // D4 / GPIO5
#define OLED_SCL  6   // D5 / GPIO6
#define OLED_ADDR 0x3C

// INMP441 I2S Microphone (L/R tied to GND -> Left channel)
#define I2S_SCK   7   // D8 / GPIO7
#define I2S_WS    8   // D9 / GPIO8
#define I2S_SD    9   // D10 / GPIO9
