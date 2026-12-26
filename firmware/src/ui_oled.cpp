#include "ui_oled.h"
#include "pins.h"
#include <Wire.h>
#include <string.h>

namespace {
U8G2_SSD1306_128X64_NONAME_F_HW_I2C u8g2(U8G2_R0, U8X8_PIN_NONE, OLED_SCL, OLED_SDA);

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
    u8g2.setFont(u8g2_font_6x12_t_cyrillic);
    u8g2.setContrast(contrast);
    return i2cOk_;
}

void UiOled::setContrast(uint8_t contrast) {
    u8g2.setContrast(contrast);
}

void UiOled::setPowerSave(bool off) {
    u8g2.setPowerSave(off ? 1 : 0);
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

void UiOled::render(const UiSnapshot& snap, FeedViewer& feed) {
    if (snap.mode == UiScreenMode::BOSS_BLANK) {
        u8g2.clearBuffer();
        u8g2.sendBuffer();
        return;
    }

    u8g2.clearBuffer();
    switch (snap.mode) {
        case UiScreenMode::RECORDING:
            renderRecording(snap);
            break;
        case UiScreenMode::WAITING:
            renderWaiting(snap);
            break;
        case UiScreenMode::PREVIEW:
            renderPreview(snap);
            break;
        case UiScreenMode::FEED:
            feed.render(u8g2);
            break;
        case UiScreenMode::MENU:
            renderMenu(snap);
            break;
        case UiScreenMode::IDLE:
        default:
            renderIdle(snap);
            break;
    }
    u8g2.sendBuffer();
}

void UiOled::renderIdle(const UiSnapshot& snap) {
    u8g2.setFont(u8g2_font_6x12_t_cyrillic);

    // Line 1: BLE status + MTU + record mode
    char line1[32];
    const char* recMode = (snap.recordMode == proto::RecordMode::HOLD) ? "HLD" : "CLK";
    const char* qMode = (snap.queryMode == proto::QueryMode::TURBO) ? "T" :
                        (snap.queryMode == proto::QueryMode::VERIFY ? "V" : "A");
    if (snap.bleConnected) {
        snprintf(line1, sizeof(line1), "BLE:%u %s/%s", snap.bleMtu, recMode, qMode);
    } else {
        snprintf(line1, sizeof(line1), "WAIT BLE %s/%s", recMode, qMode);
    }
    u8g2.drawUTF8(2, 10, line1);

    // Context line
    if (snap.contextLabel != nullptr && snap.contextLabel[0] != '\0') {
        u8g2.drawUTF8(2, 22, snap.contextLabel);
    }

    // Buttons indicator
    drawBtnBox(2,  26, 38, 15, "UP", snap.upHeld);
    drawBtnBox(45, 26, 38, 15, "OK", snap.okHeld);
    drawBtnBox(88, 26, 38, 15, "DN", snap.dnHeld);

    // Compact Mic VU meter
    char rmsStr[16];
    snprintf(rmsStr, sizeof(rmsStr), "MIC:%3.0f", snap.micRms);
    u8g2.drawUTF8(2, 53, rmsStr);
    const int bx = 50, by = 45, bw = 76, bh = 8;
    u8g2.drawFrame(bx, by, bw, bh);
    const int fill = static_cast<int>(constrain(snap.micRms * 0.28f, 0.0f, static_cast<float>(bw - 2)));
    if (fill > 0) {
        u8g2.drawBox(bx + 1, by + 1, fill, bh - 2);
    }

    u8g2.setFont(u8g2_font_5x8_t_cyrillic);
    u8g2.drawUTF8(2, 63, "OK:REC  HLD-OK:MENU");
}

void UiOled::renderRecording(const UiSnapshot& snap) {
    // Thin context bar at top
    u8g2.setFont(u8g2_font_5x8_t_cyrillic);
    if (snap.voiceSubprompt) {
        u8g2.drawUTF8(2, 8, "+ ПОДПРОМПТ ГОЛОСОМ");
    } else if (snap.contextLabel != nullptr && snap.contextLabel[0] != '\0') {
        u8g2.drawUTF8(2, 8, snap.contextLabel);
    } else {
        u8g2.drawUTF8(2, 8, "ЗАПИСЬ ВОПРОСА");
    }

    // Big timer
    const uint32_t tenths = snap.recDurationMs / 100;
    char timerStr[20];
    snprintf(timerStr, sizeof(timerStr), "REC %02lu.%lus",
             static_cast<unsigned long>(tenths / 10),
             static_cast<unsigned long>(tenths % 10));
    u8g2.setFont(u8g2_font_9x18B_tr);
    const int tw = u8g2.getStrWidth(timerStr);
    u8g2.drawStr((128 - tw) / 2, 27, timerStr);

    // Full-width VU level bar
    const int bx = 2, by = 33, bw = 124, bh = 11;
    u8g2.drawFrame(bx, by, bw, bh);
    const int fill = static_cast<int>(constrain(snap.micRms * 0.45f, 0.0f, static_cast<float>(bw - 2)));
    if (fill > 0) {
        u8g2.drawBox(bx + 1, by + 1, fill, bh - 2);
    }

    u8g2.setFont(u8g2_font_6x12_t_cyrillic);
    char infoStr[32];
    if (snap.droppedChunks > 0) {
        snprintf(infoStr, sizeof(infoStr), "CHK:%lu DRP:%lu",
                 static_cast<unsigned long>(snap.chunksSent),
                 static_cast<unsigned long>(snap.droppedChunks));
    } else {
        snprintf(infoStr, sizeof(infoStr), "CHUNKS: %lu",
                 static_cast<unsigned long>(snap.chunksSent));
    }
    u8g2.drawUTF8(2, 54, infoStr);

    u8g2.setFont(u8g2_font_5x8_t_cyrillic);
    const char* hint = (snap.recordMode == proto::RecordMode::HOLD)
        ? "REL:STOP   DN:CANCEL"
        : "OK:STOP    DN:CANCEL";
    u8g2.drawUTF8(2, 63, hint);
}

void UiOled::renderWaiting(const UiSnapshot& snap) {
    // Context header
    u8g2.setFont(u8g2_font_5x8_t_cyrillic);
    if (snap.contextLabel != nullptr && snap.contextLabel[0] != '\0') {
        u8g2.drawUTF8(2, 8, snap.contextLabel);
    } else {
        u8g2.drawUTF8(2, 8, "VOICE AI CHEAT");
    }

    // Animated label ("Распознаю..." / "Думаю...")
    const char* base = (snap.waitingLabel && snap.waitingLabel[0] != '\0')
        ? snap.waitingLabel
        : "Думаю";
    const uint8_t dotCount = static_cast<uint8_t>((snap.waitingElapsedMs / 350) % 4);
    char label[48];
    const char* dots[] = { "", ".", "..", "..." };
    snprintf(label, sizeof(label), "%s%s", base, dots[dotCount]);

    u8g2.setFont(u8g2_font_6x13B_t_cyrillic);
    const int lw = u8g2.getUTF8Width(label);
    u8g2.drawUTF8((128 - lw) / 2, 28, label);

    // Running timer ("3.2 с")
    const uint32_t tenths = snap.waitingElapsedMs / 100;
    char tStr[24];
    snprintf(tStr, sizeof(tStr), "%lu.%lu с",
             static_cast<unsigned long>(tenths / 10),
             static_cast<unsigned long>(tenths % 10));
    u8g2.setFont(u8g2_font_6x12_t_cyrillic);
    const int tw = u8g2.getUTF8Width(tStr);
    u8g2.drawUTF8((128 - tw) / 2, 43, tStr);

    // Subtle moving progress bar
    const int bx = 14, by = 48, bw = 100, bh = 4;
    u8g2.drawFrame(bx, by, bw, bh);
    const int segW = 24;
    const int pos = static_cast<int>((snap.waitingElapsedMs / 20) % (bw - segW - 2));
    u8g2.drawBox(bx + 1 + pos, by + 1, segW, bh - 2);

    u8g2.setFont(u8g2_font_5x8_t_cyrillic);
    u8g2.drawUTF8(2, 63, "DN:Отмена");
}

void UiOled::renderPreview(const UiSnapshot& snap) {
    u8g2.setFont(u8g2_font_6x12_t_cyrillic);
    renderWrappedBlock(snap.previewText ? snap.previewText : "", 10, 4, 12);

    u8g2.drawHLine(0, 52, 128);
    u8g2.setFont(u8g2_font_5x8_t_cyrillic);
    if (snap.previewCountdownSec > 0) {
        char foot[48];
        snprintf(foot, sizeof(foot), "OK:Отпр(%u) DN:Отмена", snap.previewCountdownSec);
        u8g2.drawUTF8(2, 62, foot);
    } else {
        u8g2.drawUTF8(2, 62, "OK:Отпр   DN:Отмена");
    }
}

void UiOled::renderMenu(const UiSnapshot& snap) {
    if (snap.menuLevel == 3) {
        // Brightness editor
        u8g2.setFont(u8g2_font_6x12_t_cyrillic);
        u8g2.drawUTF8(2, 14, "Яркость OLED");
        char val[16];
        snprintf(val, sizeof(val), "%u / 255", snap.contrast);
        u8g2.drawUTF8(2, 30, val);
        u8g2.drawFrame(2, 36, 124, 10);
        const int fill = (snap.contrast * 122) / 255;
        if (fill > 0) u8g2.drawBox(3, 37, fill, 8);
        u8g2.setFont(u8g2_font_5x8_t_cyrillic);
        u8g2.drawUTF8(2, 62, "UP/DN:+/-  OK:OK  HLD-DN");
        return;
    }

    if (snap.menuLevel == 4) {
        // Status screen (BLE / BAT)
        u8g2.setFont(u8g2_font_6x12_t_cyrillic);
        char l1[28], l2[28], l3[28], l4[28];
        snprintf(l1, sizeof(l1), "BLE: %s MTU:%u", snap.bleConnected ? "OK" : "WAIT", snap.bleMtu);
        snprintf(l2, sizeof(l2), "RSSI: %d dBm", snap.bleRssi);
        snprintf(l3, sizeof(l3), "PSRAM: %lu KB", static_cast<unsigned long>(snap.psramFreeKb));
        snprintf(l4, sizeof(l4), "I2C:%s I2S:%s F:%lu",
                 snap.i2cOk ? "OK" : "ER",
                 snap.i2sOk ? "OK" : "ER",
                 static_cast<unsigned long>(snap.filteredBounces));
        u8g2.drawUTF8(2, 12, l1);
        u8g2.drawUTF8(2, 24, l2);
        u8g2.drawUTF8(2, 36, l3);
        u8g2.drawUTF8(2, 48, l4);
        u8g2.setFont(u8g2_font_5x8_t_cyrillic);
        u8g2.drawUTF8(2, 62, "OK/HLD-DN: Назад");
        return;
    }

    if (snap.menuItems == nullptr || snap.menuItemCount == 0) return;

    u8g2.setFont(u8g2_font_6x12_t_cyrillic);
    const int visible = 5;
    int start = snap.menuIndex - 2;
    if (start < 0) start = 0;
    if (start > static_cast<int>(snap.menuItemCount) - visible) {
        start = static_cast<int>(snap.menuItemCount) - visible;
    }
    if (start < 0) start = 0;

    for (int row = 0; row < visible && (start + row) < snap.menuItemCount; ++row) {
        const int idx = start + row;
        const int y = row * 12;
        if (idx == snap.menuIndex) {
            u8g2.setDrawColor(1);
            u8g2.drawBox(0, y, 128, 12);
            u8g2.setDrawColor(0);
            u8g2.drawUTF8(2, y + 10, snap.menuItems[idx]);
            u8g2.setDrawColor(1);
        } else {
            u8g2.drawUTF8(2, y + 10, snap.menuItems[idx]);
        }
    }
}

void UiOled::renderWrappedBlock(const char* utf8Text, int startY, int maxLines, int lineH) {
    constexpr int maxW = 124;
    int lineIdx = 0;
    const char* p = utf8Text;
    char lineBuf[96];

    while (*p != '\0' && lineIdx < maxLines) {
        if (*p == '\n') {
            p++;
            lineIdx++;
            continue;
        }
        while (*p == ' ') p++;
        if (*p == '\0') break;

        size_t lineLen = 0;
        size_t lastSpacePos = 0;
        const char* lastSpacePtr = nullptr;
        lineBuf[0] = '\0';

        while (*p != '\0' && *p != '\n') {
            const size_t clen = utf8CharLen(p);
            if (lineLen + clen >= sizeof(lineBuf) - 1) break;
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
            u8g2.drawUTF8(2, startY + lineIdx * lineH, lineBuf);
        }
        if (*p == '\n') p++;
        lineIdx++;
    }
}
