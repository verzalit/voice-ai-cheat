#include "ui_oled.h"
#include "pins.h"
#include <Wire.h>
#include <U8g2lib.h>
#include <string.h>

namespace {
U8G2_SSD1306_128X64_NONAME_F_HW_I2C u8g2(U8G2_R0, U8X8_PIN_NONE, OLED_SCL, OLED_SDA);

// Return byte length of a single UTF-8 codepoint starting at p
size_t utf8CharLen(const char* p) {
    const uint8_t c = static_cast<uint8_t>(*p);
    if (c == 0) return 0;
    if ((c & 0x80) == 0) return 1;
    if ((c & 0xE0) == 0xC0) return 2;
    if ((c & 0xF0) == 0xE0) return 3;
    if ((c & 0xF8) == 0xF0) return 4;
    return 1;
}
} // namespace

bool UiOled::begin(uint8_t contrast) {
    Wire.begin(OLED_SDA, OLED_SCL);
    Wire.beginTransmission(OLED_ADDR);
    i2cOk_ = (Wire.endTransmission() == 0);

    u8g2.setBusClock(400000);
    u8g2.begin();
    u8g2.enableUTF8Print();
    u8g2.setFont(u8g2_font_6x13_t_cyrillic);
    u8g2.setContrast(contrast);
    return i2cOk_;
}

void UiOled::setContrast(uint8_t contrast) {
    u8g2.setContrast(contrast);
}

void UiOled::drawBtnBox(int x, int y, int w, int h, const char* label, bool held) {
    if (held) {
        u8g2.setDrawColor(1);
        u8g2.drawBox(x, y, w, h);
        u8g2.setDrawColor(0);
    } else {
        u8g2.setDrawColor(1);
        u8g2.drawFrame(x, y, w, h);
    }
    const int tx = x + (w - u8g2.getUTF8Width(label)) / 2;
    const int ty = y + h - 3;
    u8g2.drawUTF8(tx, ty, label);
    u8g2.setDrawColor(1);
}

void UiOled::render(const UiSnapshot& snap) {
    u8g2.clearBuffer();
    if (snap.recording) {
        renderRecording(snap);
    } else if (snap.displayText != nullptr && snap.displayText[0] != '\0') {
        renderWrappedText(snap.displayText);
    } else {
        renderIdle(snap);
    }
    u8g2.sendBuffer();
}

void UiOled::renderIdle(const UiSnapshot& snap) {
    u8g2.setFont(u8g2_font_6x13_t_cyrillic);

    // Line 1: BLE status + MTU + record mode (CLK / HLD)
    char line1[32];
    const char* modeStr = (snap.recordMode == proto::RecordMode::HOLD) ? "HLD" : "CLK";
    if (snap.bleConnected) {
        snprintf(line1, sizeof(line1), "BLE:%u %s", snap.bleMtu, modeStr);
    } else {
        snprintf(line1, sizeof(line1), "WAIT BLE  %s", modeStr);
    }
    u8g2.drawUTF8(2, 11, line1);

    // Line 2: buttons [UP] [OK] [DN]
    drawBtnBox(2,  16, 38, 16, "UP", snap.upHeld);
    drawBtnBox(45, 16, 38, 16, "OK", snap.okHeld);
    drawBtnBox(88, 16, 38, 16, "DN", snap.dnHeld);

    // Line 3: Mic VU meter
    char rmsStr[16];
    snprintf(rmsStr, sizeof(rmsStr), "MIC:%3.0f", snap.micRms);
    u8g2.drawUTF8(2, 46, rmsStr);

    const int bx = 50, by = 37, bw = 76, bh = 9;
    u8g2.drawFrame(bx, by, bw, bh);
    const int fill = static_cast<int>(constrain(snap.micRms * 0.28f, 0.0f, static_cast<float>(bw - 2)));
    if (fill > 0) {
        u8g2.drawBox(bx + 1, by + 1, fill, bh - 2);
    }

    // Line 4: compact system status
    char line4[32];
    snprintf(line4, sizeof(line4), "OK:REC  I2S:%s F:%lu",
             snap.i2sOk ? "OK" : "ER",
             static_cast<unsigned long>(snap.filteredBounces));
    u8g2.drawUTF8(2, 62, line4);
}

void UiOled::renderRecording(const UiSnapshot& snap) {
    // Big timer: "REC 00.0s"
    const uint32_t tenths = snap.recDurationMs / 100;
    const uint32_t sec = tenths / 10;
    const uint32_t frac = tenths % 10;

    char timerStr[20];
    snprintf(timerStr, sizeof(timerStr), "REC %02lu.%lus",
             static_cast<unsigned long>(sec),
             static_cast<unsigned long>(frac));

    u8g2.setFont(u8g2_font_9x18B_tr);
    const int tw = u8g2.getStrWidth(timerStr);
    u8g2.drawStr((128 - tw) / 2, 18, timerStr);

    // Full-width VU level bar
    const int bx = 2, by = 26, bw = 124, bh = 12;
    u8g2.drawFrame(bx, by, bw, bh);
    const int fill = static_cast<int>(constrain(snap.micRms * 0.45f, 0.0f, static_cast<float>(bw - 2)));
    if (fill > 0) {
        u8g2.drawBox(bx + 1, by + 1, fill, bh - 2);
    }

    // Chunk counter & drop status
    u8g2.setFont(u8g2_font_6x13_t_cyrillic);
    char infoStr[32];
    if (snap.droppedChunks > 0) {
        snprintf(infoStr, sizeof(infoStr), "CHK:%lu DRP:%lu",
                 static_cast<unsigned long>(snap.chunksSent),
                 static_cast<unsigned long>(snap.droppedChunks));
    } else {
        snprintf(infoStr, sizeof(infoStr), "CHUNKS: %lu",
                 static_cast<unsigned long>(snap.chunksSent));
    }
    u8g2.drawUTF8(2, 51, infoStr);

    const char* hint = (snap.recordMode == proto::RecordMode::HOLD)
        ? "REL:STOP DN:CANCEL"
        : "OK:STOP  DN:CANCEL";
    u8g2.drawUTF8(2, 63, hint);
}

void UiOled::renderWrappedText(const char* utf8Text) {
    u8g2.setFont(u8g2_font_6x13_t_cyrillic);

    constexpr int maxW = 124;
    constexpr int lineH = 12;
    constexpr int maxLines = 5;
    int lineIdx = 0;
    const char* p = utf8Text;
    char lineBuf[96];

    while (*p != '\0' && lineIdx < maxLines) {
        // Explicit newline handling
        if (*p == '\n') {
            p++;
            lineIdx++;
            continue;
        }
        // Skip leading spaces on wrapped line
        while (*p == ' ') p++;
        if (*p == '\0') break;

        size_t lineLen = 0;
        size_t lastSpacePos = 0;
        const char* lastSpacePtr = nullptr;
        lineBuf[0] = '\0';

        while (*p != '\0' && *p != '\n') {
            const size_t clen = utf8CharLen(p);
            if (lineLen + clen >= sizeof(lineBuf) - 1) break;

            // Append candidate character
            memcpy(&lineBuf[lineLen], p, clen);
            lineBuf[lineLen + clen] = '\0';

            if (u8g2.getUTF8Width(lineBuf) > maxW) {
                if (lastSpacePtr != nullptr) {
                    lineBuf[lastSpacePos] = '\0';
                    p = lastSpacePtr + 1;
                } else {
                    lineBuf[lineLen] = '\0';
                }
                break;
            }

            if (*p == ' ') {
                lastSpacePos = lineLen;
                lastSpacePtr = p;
            }
            lineLen += clen;
            p += clen;
        }

        if (lineBuf[0] != '\0') {
            u8g2.drawUTF8(2, 11 + lineIdx * lineH, lineBuf);
        }
        if (*p == '\n') p++;
        lineIdx++;
    }
}
