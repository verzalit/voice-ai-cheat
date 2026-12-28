#include "ui_oled.h"
#include "ui_sprites.h"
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

const uint8_t* pickSignalSprite(bool connected, int8_t rssi) {
    if (!connected) return ui_sprites::SPRITE_SIGNAL_0;
    if (rssi == -128) return ui_sprites::SPRITE_SIGNAL_2;
    if (rssi < -85) return ui_sprites::SPRITE_SIGNAL_1;
    if (rssi < -70) return ui_sprites::SPRITE_SIGNAL_2;
    if (rssi < -58) return ui_sprites::SPRITE_SIGNAL_3;
    return ui_sprites::SPRITE_SIGNAL_4;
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

void UiOled::formatClock(const UiSnapshot& snap, char out[8]) {
    if (snap.timeSynced) {
        snprintf(out, 8, "%02u:%02u", snap.hour, snap.minute);
    } else {
        snprintf(out, 8, "--:--");
    }
}

void UiOled::renderClippedCentered(const char* utf8Text, int baselineY, int maxWidth) {
    if (!utf8Text || utf8Text[0] == '\0') return;
    char buf[96];
    size_t len = strlen(utf8Text);
    if (len >= sizeof(buf)) len = sizeof(buf) - 1;
    memcpy(buf, utf8Text, len);
    buf[len] = '\0';

    while (len > 0 && u8g2.getUTF8Width(buf) > maxWidth) {
        // Drop one full UTF-8 codepoint from end
        size_t cut = len - 1;
        while (cut > 0 && ((static_cast<uint8_t>(buf[cut]) & 0xC0) == 0x80)) {
            cut--;
        }
        len = cut;
        buf[len] = '\0';
    }
    const int w = u8g2.getUTF8Width(buf);
    const int x = (128 - w) / 2;
    u8g2.drawUTF8(x > 1 ? x : 1, baselineY, buf);
}

void UiOled::drawStatusBar(const UiSnapshot& snap, bool showCenterClock, bool compactClockFont) {
    u8g2.setDrawColor(1);
    const auto& lay = snap.uiLayout;

    // Left: BLE signal sprite (+ optional dBm)
    if (lay.signalStyle != 0) {
        const uint8_t* sigSpr = pickSignalSprite(snap.bleConnected, snap.bleRssi);
        u8g2.drawXBM(2, 1, ui_sprites::SIGNAL_W, ui_sprites::SIGNAL_H, sigSpr);
        if (lay.signalStyle == 2 && snap.bleConnected && snap.bleRssi != -128) {
            char dbmStr[10];
            snprintf(dbmStr, sizeof(dbmStr), "%d", static_cast<int>(snap.bleRssi));
            u8g2.setFont(u8g2_font_5x8_t_cyrillic);
            u8g2.drawStr(15, 8, dbmStr);
        }
    }

    // Center: compact or mini clock
    if (showCenterClock) {
        char clk[8];
        formatClock(snap, clk);
        if (compactClockFont) {
            u8g2.setFont(u8g2_font_5x8_t_cyrillic);
            const int cw = u8g2.getStrWidth(clk);
            u8g2.drawStr((128 - cw) / 2, 8, clk);
        } else {
            u8g2.setFont(u8g2_font_6x12_t_cyrillic);
            const int cw = u8g2.getStrWidth(clk);
            u8g2.drawStr((128 - cw) / 2, 9, clk);
        }
    }

    // Right: Battery / USB sprite (+ optional % or V)
    if (lay.batteryStyle != 0) {
        const int bx = 126 - ui_sprites::BAT_W;
        const int by = 1;
        const bool isUsb = (snap.batPct == 255 || snap.batMv == 0);
        if (isUsb) {
            u8g2.drawXBM(bx, by, ui_sprites::BAT_W, ui_sprites::BAT_H, ui_sprites::SPRITE_USB);
        } else {
            u8g2.drawXBM(bx, by, ui_sprites::BAT_W, ui_sprites::BAT_H, ui_sprites::SPRITE_BAT_FRAME);
            const int pct = (snap.batPct > 100) ? 100 : snap.batPct;
            const int fillW = (pct * 8 + 50) / 100;
            if (fillW > 0) {
                u8g2.drawBox(bx + 2, by + 2, fillW, 4);
            }
        }
        if (lay.batteryStyle == 2 || lay.batteryStyle == 3) {
            char bStr[12];
            if (isUsb) {
                snprintf(bStr, sizeof(bStr), "USB");
            } else if (lay.batteryStyle == 2) {
                snprintf(bStr, sizeof(bStr), "%u%%", static_cast<unsigned>(snap.batPct));
            } else {
                const unsigned v = snap.batMv / 1000U;
                const unsigned frac = (snap.batMv % 1000U) / 10U;
                snprintf(bStr, sizeof(bStr), "%u.%02uV", v, frac);
            }
            u8g2.setFont(u8g2_font_5x8_t_cyrillic);
            const int tw = u8g2.getStrWidth(bStr);
            u8g2.drawStr(bx - tw - 2, 8, bStr);
        }
    }
}

void UiOled::render(const UiSnapshot& snap, FeedViewer& feed, const OledKeyboard& keyboard) {
    if (snap.mode == UiScreenMode::BOSS_BLANK) {
        if (snap.uiLayout.bossMode == 1) {
            u8g2.clearBuffer();
            renderBossDisguise(snap);
            u8g2.sendBuffer();
        } else {
            u8g2.clearBuffer();
            u8g2.sendBuffer();
        }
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
            if (snap.clarifyArmed) {
                u8g2.setDrawColor(1);
                u8g2.setFont(u8g2_font_6x13B_t_cyrillic);
                const char* t = "+ УТОЧНЕНИЕ";
                const int tw = u8g2.getUTF8Width(t);
                u8g2.drawUTF8((128 - tw) / 2, 26, t);
                u8g2.setFont(u8g2_font_6x12_t_cyrillic);
                const char* sub = "Зажмите OK";
                const int sw = u8g2.getUTF8Width(sub);
                u8g2.drawUTF8((128 - sw) / 2, 42, sub);
                u8g2.setFont(u8g2_font_5x8_t_cyrillic);
                u8g2.drawUTF8(2, 62, "DN:Отмена");
            } else {
                feed.render(u8g2);
            }
            break;
        case UiScreenMode::MENU:
            renderMenu(snap);
            break;
        case UiScreenMode::KEYBOARD:
            keyboard.render(u8g2);
            break;
        case UiScreenMode::IDLE:
        default:
            renderIdle(snap);
            break;
    }
    u8g2.sendBuffer();
}

void UiOled::renderBossDisguise(const UiSnapshot& snap) {
    // Pure clock disguise: large HH:MM centered, NO BLE/context/hints
    u8g2.setDrawColor(1);
    char clk[8];
    formatClock(snap, clk);
    u8g2.setFont(u8g2_font_logisoso22_tn);
    const int tw = u8g2.getStrWidth(clk);
    u8g2.drawStr((128 - tw) / 2, 43, clk);

    // Optional thin battery icon in corner only when on LiPo battery
    if (snap.batPct != 255 && snap.batMv > 0) {
        const int bx = 126 - ui_sprites::BAT_W;
        u8g2.drawXBM(bx, 1, ui_sprites::BAT_W, ui_sprites::BAT_H, ui_sprites::SPRITE_BAT_FRAME);
        const int pct = (snap.batPct > 100) ? 100 : snap.batPct;
        const int fillW = (pct * 8 + 50) / 100;
        if (fillW > 0) u8g2.drawBox(bx + 2, 3, fillW, 4);
    }
}

void UiOled::renderIdle(const UiSnapshot& snap) {
    const auto& lay = snap.uiLayout;
    drawStatusBar(snap, (lay.idleClockStyle == 2), false);

    if (lay.idleClockStyle == 1) {
        char clk[8];
        formatClock(snap, clk);
        u8g2.setFont(u8g2_font_logisoso22_tn);
        const int tw = u8g2.getStrWidth(clk);
        u8g2.drawStr((128 - tw) / 2, 35, clk);
    }

    const bool hasSubject = (snap.subjectLabel != nullptr && snap.subjectLabel[0] != '\0');
    const bool hasSubprompt = (snap.subpromptLabel != nullptr && snap.subpromptLabel[0] != '\0');

    if (lay.showContextOnIdle) {
        u8g2.setFont(u8g2_font_6x12_t_cyrillic);
        if (hasSubprompt) {
            if (hasSubject) {
                renderClippedCentered(snap.subjectLabel, 49, 124);
            }
            renderClippedCentered(snap.subpromptLabel, 61, 124);
        } else if (hasSubject) {
            renderClippedCentered(snap.subjectLabel, 54, 124);
        }
    }

    if ((lay.flags & 0x01) && !hasSubprompt) {
        u8g2.setFont(u8g2_font_5x8_t_cyrillic);
        renderClippedCentered("OK:Запись  DN-HLD:Меню", 63, 124);
    }
}

void UiOled::renderRecording(const UiSnapshot& snap) {
    // 100% STATIC screen drawn ONCE on entering RECORDING (zero I2C traffic during capture!)
    u8g2.setFont(u8g2_font_5x8_t_cyrillic);
    if (snap.continueChat) {
        u8g2.drawUTF8(2, 10, "+ ПРОДОЛЖЕНИЕ");
    } else if (snap.voiceSubprompt) {
        u8g2.drawUTF8(2, 10, "+ ПОДПРОМПТ ГОЛОСОМ");
    } else if (snap.contextLabel != nullptr && snap.contextLabel[0] != '\0') {
        u8g2.drawUTF8(2, 10, snap.contextLabel);
    } else {
        u8g2.drawUTF8(2, 10, "ГОЛОСОВОЙ ЗАПРОС");
    }
    u8g2.drawHLine(0, 14, 128);

    u8g2.setFont(u8g2_font_6x13B_t_cyrillic);
    const char* title = "ЗАПИСЬ...";
    const int tw = u8g2.getUTF8Width(title);
    u8g2.drawUTF8((128 - tw) / 2, 36, title);

    u8g2.drawHLine(0, 49, 128);
    u8g2.setFont(u8g2_font_5x8_t_cyrillic);
    u8g2.drawUTF8(2, 60, "REL/OK:Стоп  DN:Отм");
}

void UiOled::renderWaiting(const UiSnapshot& snap) {
    drawStatusBar(snap, (snap.uiLayout.waitingMiniClock != 0), true);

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

    // Running timer ("1.8 с")
    const uint32_t tenths = snap.waitingElapsedMs / 100;
    char tStr[24];
    snprintf(tStr, sizeof(tStr), "%lu.%lu с",
             static_cast<unsigned long>(tenths / 10),
             static_cast<unsigned long>(tenths % 10));
    u8g2.setFont(u8g2_font_6x12_t_cyrillic);
    const int tw = u8g2.getUTF8Width(tStr);
    u8g2.drawUTF8((128 - tw) / 2, 42, tStr);

    // Subtle moving progress bar
    const int bx = 14, by = 47, bw = 100, bh = 4;
    u8g2.drawFrame(bx, by, bw, bh);
    const int segW = 24;
    const int pos = static_cast<int>((snap.waitingElapsedMs / 20) % (bw - segW - 2));
    u8g2.drawBox(bx + 1 + pos, by + 1, segW, bh - 2);

    u8g2.setFont(u8g2_font_5x8_t_cyrillic);
    u8g2.drawUTF8(2, 62, "DN:Отмена");
}

void UiOled::renderPreview(const UiSnapshot& snap) {
    u8g2.setFont(u8g2_font_6x12_t_cyrillic);
    renderWrappedBlock(snap.previewText ? snap.previewText : "", 10, 3, 12);

    u8g2.drawHLine(0, 49, 128);
    u8g2.setFont(u8g2_font_5x8_t_cyrillic);
    if (snap.previewCountdownSec > 0) {
        char foot[48];
        snprintf(foot, sizeof(foot), "OK(%u) UP:Прв DN:Отм", snap.previewCountdownSec);
        u8g2.drawUTF8(2, 60, foot);
    } else {
        u8g2.drawUTF8(2, 60, "OK:Отп UP:Прв DN:Отм");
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
        // Status screen (BLE / BAT / PSRAM / FS / HW)
        u8g2.setFont(u8g2_font_5x8_t_cyrillic);
        char l1[32], l2[32], l3[32], l4[32], l5[32];
        snprintf(l1, sizeof(l1), "BLE:%s MTU:%u R:%d", snap.bleConnected ? "OK" : "--", snap.bleMtu, snap.bleRssi);
        if (snap.batPct == 255 || snap.batMv == 0) {
            snprintf(l2, sizeof(l2), "BAT: USB");
        } else {
            snprintf(l2, sizeof(l2), "BAT: %u.%02uV (%u%%)",
                     static_cast<unsigned>(snap.batMv / 1000U),
                     static_cast<unsigned>((snap.batMv % 1000U) / 10U),
                     static_cast<unsigned>(snap.batPct));
        }
        snprintf(l3, sizeof(l3), "PSRAM: %lu KB", static_cast<unsigned long>(snap.psramFreeKb));
        snprintf(l4, sizeof(l4), "FS: %lu/%uKB",
                 static_cast<unsigned long>(snap.fsUsedKb),
                 static_cast<unsigned>(snap.fsLimitKb));
        snprintf(l5, sizeof(l5), "I2C:%s I2S:%s F:%lu",
                 snap.i2cOk ? "OK" : "ER",
                 snap.i2sOk ? "OK" : "ER",
                 static_cast<unsigned long>(snap.filteredBounces));
        u8g2.drawUTF8(2, 9, l1);
        u8g2.drawUTF8(2, 19, l2);
        u8g2.drawUTF8(2, 29, l3);
        u8g2.drawUTF8(2, 39, l4);
        u8g2.drawUTF8(2, 49, l5);
        u8g2.drawHLine(0, 52, 128);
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

    const bool hasCheckColumn = (snap.menuLevel == 1 || snap.menuLevel == 2);
    const bool hasPinColumn = (snap.menuLevel == 5);
    for (int row = 0; row < visible && (start + row) < snap.menuItemCount; ++row) {
        const int idx = start + row;
        const int y = row * 12;
        const bool selected = (idx == snap.menuIndex);
        if (selected) {
            u8g2.setDrawColor(1);
            u8g2.drawBox(0, y, 128, 12);
            u8g2.setDrawColor(0);
        } else {
            u8g2.setDrawColor(1);
        }
        if (hasCheckColumn) {
            if (idx == snap.menuCheckedIndex) {
                u8g2.drawXBM(2, y + 3, ui_sprites::CHECK_W, ui_sprites::CHECK_H, ui_sprites::SPRITE_CHECK);
            }
            u8g2.drawUTF8(12, y + 10, snap.menuItems[idx]);
        } else if (hasPinColumn) {
            if (snap.menuRowFlags != nullptr && (snap.menuRowFlags[idx] & 0x01)) {
                u8g2.drawXBM(2, y + 2, ui_sprites::PIN_W, ui_sprites::PIN_H, ui_sprites::SPRITE_PIN);
            }
            u8g2.drawUTF8(12, y + 10, snap.menuItems[idx]);
        } else {
            u8g2.drawUTF8(2, y + 10, snap.menuItems[idx]);
        }
        u8g2.setDrawColor(1);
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
