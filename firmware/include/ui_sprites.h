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

// ---- Pushpin sprite (7x8 px, 1 byte/row) ----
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

// ---- Keyboard 1-bit XBM sprites (Stage 3.4, height = 7 px, LSB-first) ----

// Backspace (9x7, 2 bytes/row): pentagon pointing left with 'x' inside
constexpr uint8_t KB_BS_W = 9;
constexpr uint8_t KB_BS_H = 7;
static const uint8_t SPRITE_KB_BS[14] = {
    0xFC, 0x01, // ..#######
    0x02, 0x01, // .#......#
    0x29, 0x01, // #..#.#..#
    0x11, 0x01, // #...#...#
    0x29, 0x01, // #..#.#..#
    0x02, 0x01, // .#......#
    0xFC, 0x01, // ..#######
};

// Left arrow (7x7)
constexpr uint8_t KB_ICON_W = 7;
constexpr uint8_t KB_ICON_H = 7;
static const uint8_t SPRITE_KB_LEFT[7] = {
    0x08, // ...#...
    0x04, // ..#....
    0x02, // .#.....
    0x7F, // #######
    0x02, // .#.....
    0x04, // ..#....
    0x08, // ...#...
};

// Right arrow (7x7)
static const uint8_t SPRITE_KB_RIGHT[7] = {
    0x08, // ...#...
    0x10, // ....#..
    0x20, // .....#.
    0x7F, // #######
    0x20, // .....#.
    0x10, // ....#..
    0x08, // ...#...
};

// Space bar bracket (9x7, 2 bytes/row): |_______|
constexpr uint8_t KB_SPACE_W = 9;
constexpr uint8_t KB_SPACE_H = 7;
static const uint8_t SPRITE_KB_SPACE[14] = {
    0x00, 0x00, // .........
    0x00, 0x00, // .........
    0x00, 0x00, // .........
    0x01, 0x01, // #.......#
    0x01, 0x01, // #.......#
    0xFF, 0x01, // #########
    0x00, 0x00, // .........
};

// Cancel 'X' (7x7)
static const uint8_t SPRITE_KB_CANCEL[7] = {
    0x00, // .......
    0x22, // .#...#.
    0x14, // ..#.#..
    0x08, // ...#...
    0x14, // ..#.#..
    0x22, // .#...#.
    0x00, // .......
};

// Fraction template (7x7): box over bar over box
static const uint8_t SPRITE_KB_FRAC[7] = {
    0x1C, // ..###..
    0x1C, // ..###..
    0x00, // .......
    0x7F, // #######
    0x00, // .......
    0x1C, // ..###..
    0x1C, // ..###..
};

// Square root radical (7x7)
static const uint8_t SPRITE_KB_SQRT[7] = {
    0x78, // ...####
    0x08, // ...#...
    0x04, // ..#....
    0x05, // #.#....
    0x06, // .##....
    0x04, // ..#....
    0x00, // .......
};

// Less-or-equal <= (7x7)
static const uint8_t SPRITE_KB_LE[7] = {
    0x30, // ....##.
    0x0C, // ..##...
    0x03, // ##.....
    0x0C, // ..##...
    0x30, // ....##.
    0x00, // .......
    0x3F, // ######.
};

// Greater-or-equal >= (7x7)
static const uint8_t SPRITE_KB_GE[7] = {
    0x03, // ##.....
    0x0C, // ..##...
    0x30, // ....##.
    0x0C, // ..##...
    0x03, // ##.....
    0x00, // .......
    0x3F, // ######.
};

// Pi symbol (7x7)
static const uint8_t SPRITE_KB_PI[7] = {
    0x00, // .......
    0x7F, // #######
    0x14, // ..#.#..
    0x14, // ..#.#..
    0x14, // ..#.#..
    0x14, // ..#.#..
    0x22, // .#...#.
};

} // namespace ui_sprites
