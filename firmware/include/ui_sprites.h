#pragma once

#include <stdint.h>

// Crisp 1-bit XBM sprites (LSB-first per row) for U8g2 u8g2.drawXBM()

namespace ui_sprites {

// ---- Signal indicator (11x8 px, 2 bytes/row) ----
constexpr uint8_t SIGNAL_W = 11;
constexpr uint8_t SIGNAL_H = 8;

// No BLE connection: clean 'x'
static const uint8_t SPRITE_SIGNAL_0[16] = {
    0x00, 0x00,
    0x22, 0x00,
    0x14, 0x00,
    0x08, 0x00,
    0x14, 0x00,
    0x22, 0x00,
    0x00, 0x00,
    0x00, 0x00,
};

// 1 bar (RSSI < -85 dBm)
static const uint8_t SPRITE_SIGNAL_1[16] = {
    0x00, 0x00,
    0x00, 0x00,
    0x00, 0x00,
    0x00, 0x00,
    0x00, 0x00,
    0x03, 0x00,
    0x03, 0x00,
    0xDB, 0x06,
};

// 2 bars (RSSI -85..-71 dBm)
static const uint8_t SPRITE_SIGNAL_2[16] = {
    0x00, 0x00,
    0x00, 0x00,
    0x00, 0x00,
    0x18, 0x00,
    0x18, 0x00,
    0x1B, 0x00,
    0x1B, 0x00,
    0xDB, 0x06,
};

// 3 bars (RSSI -70..-59 dBm)
static const uint8_t SPRITE_SIGNAL_3[16] = {
    0x00, 0x00,
    0x00, 0x00,
    0xC0, 0x00,
    0xD8, 0x00,
    0xD8, 0x00,
    0xDB, 0x00,
    0xDB, 0x00,
    0xDB, 0x06,
};

// 4 bars (RSSI >= -58 dBm)
static const uint8_t SPRITE_SIGNAL_4[16] = {
    0x00, 0x06,
    0x00, 0x06,
    0xC0, 0x06,
    0xD8, 0x06,
    0xD8, 0x06,
    0xDB, 0x06,
    0xDB, 0x06,
    0xDB, 0x06,
};

// ---- Battery frame & USB plug (14x8 px, 2 bytes/row) ----
constexpr uint8_t BAT_W = 14;
constexpr uint8_t BAT_H = 8;

// Outer frame x=0..11, positive nub x=12..13; inner fill box x=2..9, y=2..5 (max 8px wide)
static const uint8_t SPRITE_BAT_FRAME[16] = {
    0xFF, 0x0F,
    0x01, 0x08,
    0x01, 0x38,
    0x01, 0x38,
    0x01, 0x38,
    0x01, 0x38,
    0x01, 0x08,
    0xFF, 0x0F,
};

// USB / external power plug icon (14x8 px)
static const uint8_t SPRITE_USB[16] = {
    0x00, 0x00,
    0xF8, 0x01,
    0x08, 0x0F,
    0x0F, 0x01,
    0x0F, 0x01,
    0x08, 0x0F,
    0xF8, 0x01,
    0x00, 0x00,
};

// ---- Checkmark sprite (7x7 px, 1 byte/row) ----
constexpr uint8_t CHECK_W = 7;
constexpr uint8_t CHECK_H = 7;

static const uint8_t SPRITE_CHECK[7] = {
    0x40, // ......#
    0x60, // .....##
    0x31, // #...##.
    0x1B, // ##.##..
    0x0E, // .###...
    0x04, // ..#....
    0x00, // .......
};

// ---- Pushpin sprite (7x8 px, 1 byte/row) — ready for Stage 3.2 pinned cache ----
constexpr uint8_t PIN_W = 7;
constexpr uint8_t PIN_H = 8;

static const uint8_t SPRITE_PIN[8] = {
    0x1C, // ..###..
    0x1C, // ..###..
    0x1C, // ..###..
    0x3E, // .#####.
    0x7F, // #######
    0x08, // ...#...
    0x08, // ...#...
    0x08, // ...#...
};

} // namespace ui_sprites
