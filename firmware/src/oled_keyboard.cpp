#include "oled_keyboard.h"
#include "protocol.h"
#include <string.h>

namespace {
const char* const kDefaultTextKeys[] = {
    "а", "б", "в", "г", "д", "е", "ё", "ж", "з", "и", "й",
    "к", "л", "м", "н", "о", "п", "р", "с", "т", "у", "ф",
    "х", "ц", "ч", "ш", "щ", "ъ", "ы", "ь", "э", "ю", "я",
    " ", "\b", "\x0F", "\x1B"
};

const char* const kDefaultMathKeys[] = {
    "0", "1", "2", "3", "4", "5", "6", "7", "8", "9",
    "x", "y", "a", "b", "n", "t",
    "+", "-", "*", "/", "=", "^", "(", ")", "<", ">", "<=", ">=", ".", ",",
    "sqrt(", "log(", "sin(", "cos(", "pi",
    " ", "\b", "\x0F", "\x1B"
};

void copyUtf8Safe(char* dst, size_t dstCap, const char* src, size_t srcLen) {
    if (!dst || dstCap == 0) return;
    dst[0] = '\0';
    if (!src || srcLen == 0) return;
    size_t n = (srcLen < dstCap - 1) ? srcLen : (dstCap - 1);
    while (n > 0 && n < srcLen && ((static_cast<uint8_t>(src[n]) & 0xC0) == 0x80)) {
        n--;
    }
    memcpy(dst, src, n);
    dst[n] = '\0';
}

size_t utf8CharLen(const char* p) {
    const uint8_t c = static_cast<uint8_t>(*p);
    if (c == 0) return 0;
    if ((c & 0x80) == 0) return 1;
    if ((c & 0xE0) == 0xC0) return 2;
    if ((c & 0xF0) == 0xE0) return 3;
    if ((c & 0xF8) == 0xF0) return 4;
    return 1;
}

uint16_t clampU16(uint16_t v, uint16_t lo, uint16_t hi) {
    if (v < lo) return lo;
    if (v > hi) return hi;
    return v;
}
} // namespace

OledKeyboard::OledKeyboard() {
    resetToDefaults();
}

void OledKeyboard::resetToDefaults() {
    repeatMs_ = 130;
    holdDelayMs_ = 320;
    mathSubjectCount_ = 0;

    textKeyCount_ = 0;
    const size_t tCnt = sizeof(kDefaultTextKeys) / sizeof(kDefaultTextKeys[0]);
    for (size_t i = 0; i < tCnt && textKeyCount_ < MAX_KEYS; ++i) {
        copyUtf8Safe(textKeys_[textKeyCount_].utf8, MAX_KEY_BYTES + 1,
                     kDefaultTextKeys[i], strlen(kDefaultTextKeys[i]));
        textKeyCount_++;
    }

    mathKeyCount_ = 0;
    const size_t mCnt = sizeof(kDefaultMathKeys) / sizeof(kDefaultMathKeys[0]);
    for (size_t i = 0; i < mCnt && mathKeyCount_ < MAX_KEYS; ++i) {
        copyUtf8Safe(mathKeys_[mathKeyCount_].utf8, MAX_KEY_BYTES + 1,
                     kDefaultMathKeys[i], strlen(kDefaultMathKeys[i]));
        mathKeyCount_++;
    }
}

void OledKeyboard::open(const char* initialText, bool mathDefault, bool fromPreview,
                        bool continueChat, uint32_t chatId) {
    textBuf_[0] = '\0';
    textLen_ = 0;
    if (initialText && initialText[0] != '\0') {
        copyUtf8Safe(textBuf_, sizeof(textBuf_), initialText, strlen(initialText));
        textLen_ = strlen(textBuf_);
    }
    layout_ = mathDefault ? 1 : 0;
    cursor_ = 0;
    fromPreview_ = fromPreview;
    continueChat_ = continueChat && (chatId != 0);
    chatId_ = continueChat_ ? chatId : 0;
    holdTracking_ = false;
    holdDir_ = 0;
}

bool OledKeyboard::isMathSubject(uint16_t subjectId) const {
    for (uint8_t i = 0; i < mathSubjectCount_; ++i) {
        if (mathSubjectIds_[i] == subjectId) return true;
    }
    return false;
}

void OledKeyboard::stepCursor(int delta) {
    const int count = (layout_ == 1) ? mathKeyCount_ : textKeyCount_;
    if (count <= 0) return;
    int next = (static_cast<int>(cursor_) + delta) % count;
    if (next < 0) next += count;
    cursor_ = static_cast<int16_t>(next);
}

void OledKeyboard::onUpPressed(uint32_t nowMs) {
    stepCursor(-1);
    holdTracking_ = true;
    holdDir_ = -1;
    holdStartMs_ = nowMs;
    lastRepeatMs_ = nowMs;
}

void OledKeyboard::onDownPressed(uint32_t nowMs) {
    stepCursor(+1);
    holdTracking_ = true;
    holdDir_ = +1;
    holdStartMs_ = nowMs;
    lastRepeatMs_ = nowMs;
}

bool OledKeyboard::tick(uint32_t nowMs, bool upHeld, bool dnHeld) {
    if (!upHeld && !dnHeld) {
        holdTracking_ = false;
        holdDir_ = 0;
        return false;
    }
    if (!holdTracking_ || holdDir_ == 0) {
        holdTracking_ = true;
        holdDir_ = upHeld ? -1 : +1;
        holdStartMs_ = nowMs;
        lastRepeatMs_ = nowMs;
        return false;
    }
    if ((holdDir_ < 0 && !upHeld) || (holdDir_ > 0 && !dnHeld)) {
        holdDir_ = upHeld ? -1 : +1;
        holdStartMs_ = nowMs;
        lastRepeatMs_ = nowMs;
        return false;
    }
    if ((nowMs - holdStartMs_) >= holdDelayMs_ && (nowMs - lastRepeatMs_) >= repeatMs_) {
        stepCursor(holdDir_);
        lastRepeatMs_ = nowMs;
        return true;
    }
    return false;
}

void OledKeyboard::backspaceUtf8() {
    if (textLen_ == 0) return;
    size_t pos = textLen_ - 1;
    while (pos > 0 && ((static_cast<uint8_t>(textBuf_[pos]) & 0xC0) == 0x80)) {
        pos--;
    }
    textLen_ = pos;
    textBuf_[textLen_] = '\0';
}

void OledKeyboard::appendToken(const char* token) {
    if (!token || token[0] == '\0') return;
    const size_t tlen = strlen(token);
    if (textLen_ + tlen > MAX_TEXT_BYTES) return;
    memcpy(&textBuf_[textLen_], token, tlen);
    textLen_ += tlen;
    textBuf_[textLen_] = '\0';
}

KbAction OledKeyboard::onOkShortClick() {
    const uint8_t count = (layout_ == 1) ? mathKeyCount_ : textKeyCount_;
    if (count == 0) return KbAction::NONE;
    const KeyToken& tok = (layout_ == 1) ? mathKeys_[cursor_ % count] : textKeys_[cursor_ % count];
    const uint8_t b0 = static_cast<uint8_t>(tok.utf8[0]);

    if (tok.utf8[1] == '\0') {
        if (b0 == TOK_SPACE) {
            appendToken(" ");
            return KbAction::NONE;
        }
        if (b0 == TOK_BS) {
            backspaceUtf8();
            return KbAction::NONE;
        }
        if (b0 == TOK_SWITCH) {
            layout_ = (layout_ == 0) ? 1 : 0;
            cursor_ = 0;
            return KbAction::NONE;
        }
        if (b0 == TOK_CANCEL) {
            return KbAction::CANCELLED;
        }
    }
    appendToken(tok.utf8);
    return KbAction::NONE;
}

KbAction OledKeyboard::onOkLongPress() {
    return (textLen_ > 0) ? KbAction::SUBMITTED : KbAction::CANCELLED;
}

void OledKeyboard::sanitizeForOled(const char* src, char* dst, size_t dstCap) {
    if (!dst || dstCap == 0) return;
    size_t di = 0;
    const char* p = src ? src : "";
    auto pushStr = [&](const char* s) {
        while (*s && di < dstCap - 1) dst[di++] = *s++;
    };
    while (*p && di < dstCap - 1) {
        const uint8_t c0 = static_cast<uint8_t>(p[0]);
        const uint8_t c1 = static_cast<uint8_t>(p[1]);
        const uint8_t c2 = static_cast<uint8_t>(p[2]);
        // π = CF 80
        if (c0 == 0xCF && c1 == 0x80) {
            pushStr("pi");
            p += 2;
        } else if (c0 == 0xE2 && c1 == 0x88 && c2 == 0x9A) { // √
            pushStr("sqrt");
            p += 3;
        } else if (c0 == 0xE2 && c1 == 0x89 && c2 == 0xA4) { // ≤
            pushStr("<=");
            p += 3;
        } else if (c0 == 0xE2 && c1 == 0x89 && c2 == 0xA5) { // ≥
            pushStr(">=");
            p += 3;
        } else if (c0 == 0xE2 && c1 == 0x89 && c2 == 0xA0) { // ≠
            pushStr("!=");
            p += 3;
        } else if (c0 == 0xE2 && c1 == 0x88 && c2 == 0x92) { // −
            pushStr("-");
            p += 3;
        } else {
            const size_t clen = utf8CharLen(p);
            if (di + clen >= dstCap) break;
            for (size_t k = 0; k < clen; ++k) dst[di++] = p[k];
            p += clen;
        }
    }
    dst[di] = '\0';
}

void OledKeyboard::formatDisplayToken(const char* token, char* out, size_t outCap) const {
    if (!token || token[0] == '\0') {
        out[0] = '\0';
        return;
    }
    const uint8_t b0 = static_cast<uint8_t>(token[0]);
    if (token[1] == '\0') {
        if (b0 == TOK_SPACE) { snprintf(out, outCap, "SPC"); return; }
        if (b0 == TOK_BS) { snprintf(out, outCap, "<-"); return; }
        if (b0 == TOK_SWITCH) { snprintf(out, outCap, (layout_ == 0) ? "123" : "АБВ"); return; }
        if (b0 == TOK_CANCEL) { snprintf(out, outCap, "ESC"); return; }
    }
    sanitizeForOled(token, out, outCap);
}

void OledKeyboard::render(U8G2& u8g2) const {
    u8g2.setDrawColor(1);

    // ---- Top input field (y = 0..27, 2 lines of 6x12 auto-scrolled to tail + '_') ----
    u8g2.setFont(u8g2_font_6x12_t_cyrillic);
    char displayText[MAX_TEXT_BYTES + 48];
    sanitizeForOled(textBuf_, displayText, sizeof(displayText));
    const size_t dlen = strlen(displayText);
    if (dlen + 1 < sizeof(displayText)) {
        displayText[dlen] = '_';
        displayText[dlen + 1] = '\0';
    }

    // Wrap lines greedily into a small tail ring of lines (keep last 2 visible)
    char lines[2][64];
    lines[0][0] = '\0';
    lines[1][0] = '\0';
    int lineCount = 0;

    char cur[64];
    size_t curLen = 0;
    cur[0] = '\0';
    const char* p = displayText;
    while (*p) {
        const size_t clen = utf8CharLen(p);
        if (curLen + clen >= sizeof(cur) - 1) {
            if (lineCount < 2) {
                memcpy(lines[lineCount], cur, curLen + 1);
            } else {
                memcpy(lines[0], lines[1], sizeof(lines[0]));
                memcpy(lines[1], cur, curLen + 1);
            }
            lineCount++;
            curLen = 0;
            cur[0] = '\0';
        }
        memcpy(&cur[curLen], p, clen);
        cur[curLen + clen] = '\0';
        if (u8g2.getUTF8Width(cur) > 124 && curLen > 0) {
            cur[curLen] = '\0';
            if (lineCount < 2) {
                memcpy(lines[lineCount], cur, curLen + 1);
            } else {
                memcpy(lines[0], lines[1], sizeof(lines[0]));
                memcpy(lines[1], cur, curLen + 1);
            }
            lineCount++;
            curLen = 0;
            memcpy(&cur[curLen], p, clen);
            cur[curLen + clen] = '\0';
        }
        curLen += clen;
        p += clen;
    }
    if (curLen > 0) {
        if (lineCount < 2) {
            memcpy(lines[lineCount], cur, curLen + 1);
        } else {
            memcpy(lines[0], lines[1], sizeof(lines[0]));
            memcpy(lines[1], cur, curLen + 1);
        }
        lineCount++;
    }

    if (lineCount >= 1) u8g2.drawUTF8(2, 11, lines[0]);
    if (lineCount >= 2) u8g2.drawUTF8(2, 24, lines[1]);
    u8g2.drawHLine(0, 28, 128);

    // ---- Layout badge & send hint (y = 30..37) ----
    u8g2.setFont(u8g2_font_5x8_t_cyrillic);
    const char* badge = continueChat_
        ? ((layout_ == 1) ? "+ПРОД МАТ" : "+ПРОД АБВ")
        : ((layout_ == 1) ? "МАТ" : "АБВ");
    u8g2.drawUTF8(2, 36, badge);
    const char* sendHint = "HLD-OK:Отпр";
    const int shw = u8g2.getUTF8Width(sendHint);
    u8g2.drawUTF8(126 - shw, 36, sendHint);

    // ---- Key carousel centered on cursor_ (y = 39..55) ----
    const uint8_t count = (layout_ == 1) ? mathKeyCount_ : textKeyCount_;
    const KeyToken* keys = (layout_ == 1) ? mathKeys_ : textKeys_;
    if (count > 0) {
        u8g2.setFont(u8g2_font_6x12_t_cyrillic);
        const int idx = cursor_ % count;
        char lbl[24];
        formatDisplayToken(keys[idx].utf8, lbl, sizeof(lbl));
        const int activeW = u8g2.getUTF8Width(lbl) + 6;
        const int activeX = (128 - activeW) / 2;
        const int boxY = 39;
        const int boxH = 15;
        const int textY = boxY + 11;

        u8g2.setDrawColor(1);
        u8g2.drawBox(activeX, boxY, activeW, boxH);
        u8g2.setDrawColor(0);
        u8g2.drawUTF8(activeX + 3, textY, lbl);
        u8g2.setDrawColor(1);

        // Draw circular neighbors to the left
        int lx = activeX - 4;
        for (int step = 1; step <= 8 && lx > 0; ++step) {
            int ni = (idx - step) % count;
            if (ni < 0) ni += count;
            formatDisplayToken(keys[ni].utf8, lbl, sizeof(lbl));
            const int nw = u8g2.getUTF8Width(lbl);
            lx -= nw;
            if (lx >= -nw) {
                u8g2.setClipWindow(0, boxY, activeX - 1, boxY + boxH);
                u8g2.drawUTF8(lx, textY, lbl);
                u8g2.setMaxClipWindow();
            }
            lx -= 6;
        }

        // Draw circular neighbors to the right
        int rx = activeX + activeW + 4;
        for (int step = 1; step <= 8 && rx < 128; ++step) {
            const int ni = (idx + step) % count;
            formatDisplayToken(keys[ni].utf8, lbl, sizeof(lbl));
            const int nw = u8g2.getUTF8Width(lbl);
            u8g2.setClipWindow(activeX + activeW + 1, boxY, 128, boxY + boxH);
            u8g2.drawUTF8(rx, textY, lbl);
            u8g2.setMaxClipWindow();
            rx += nw + 6;
        }
    }

    // ---- Footer (y = 57..63) ----
    u8g2.setFont(u8g2_font_5x8_t_cyrillic);
    u8g2.drawUTF8(2, 63, "UP/DN:Выб  OK:Ввод");
    if (count > 0) {
        char posStr[12];
        snprintf(posStr, sizeof(posStr), "%u/%u",
                 static_cast<unsigned>((cursor_ % count) + 1),
                 static_cast<unsigned>(count));
        const int pw = u8g2.getStrWidth(posStr);
        u8g2.drawStr(126 - pw, 63, posStr);
    }
}

size_t OledKeyboard::serializeConfig(uint8_t* outBuf, size_t outCap) const {
    if (!outBuf || outCap < 8) return 0;
    size_t pos = 0;
    outBuf[pos++] = 1; // version
    proto::writeU16LE(&outBuf[pos], repeatMs_); pos += 2;
    proto::writeU16LE(&outBuf[pos], holdDelayMs_); pos += 2;
    outBuf[pos++] = mathSubjectCount_;
    for (uint8_t i = 0; i < mathSubjectCount_; ++i) {
        if (pos + 2 > outCap) return 0;
        proto::writeU16LE(&outBuf[pos], mathSubjectIds_[i]);
        pos += 2;
    }

    if (pos + 1 > outCap) return 0;
    outBuf[pos++] = textKeyCount_;
    for (uint8_t i = 0; i < textKeyCount_; ++i) {
        const uint8_t len = static_cast<uint8_t>(strlen(textKeys_[i].utf8));
        if (pos + 1 + len > outCap) return 0;
        outBuf[pos++] = len;
        if (len > 0) {
            memcpy(&outBuf[pos], textKeys_[i].utf8, len);
            pos += len;
        }
    }

    if (pos + 1 > outCap) return 0;
    outBuf[pos++] = mathKeyCount_;
    for (uint8_t i = 0; i < mathKeyCount_; ++i) {
        const uint8_t len = static_cast<uint8_t>(strlen(mathKeys_[i].utf8));
        if (pos + 1 + len > outCap) return 0;
        outBuf[pos++] = len;
        if (len > 0) {
            memcpy(&outBuf[pos], mathKeys_[i].utf8, len);
            pos += len;
        }
    }
    return pos;
}

bool OledKeyboard::deserializeConfig(const uint8_t* data, size_t len) {
    if (!data || len < 8) return false;
    size_t pos = 0;
    const uint8_t ver = data[pos++];
    if (ver != 1) return false;

    const uint16_t rep = clampU16(proto::readU16LE(&data[pos]), 60, 400); pos += 2;
    const uint16_t hld = clampU16(proto::readU16LE(&data[pos]), 180, 600); pos += 2;
    const uint8_t mSubjCnt = data[pos++];
    if (mSubjCnt > MAX_MATH_SUBJECTS || pos + mSubjCnt * 2U > len) return false;

    uint16_t mSubjs[MAX_MATH_SUBJECTS] = {};
    for (uint8_t i = 0; i < mSubjCnt; ++i) {
        mSubjs[i] = proto::readU16LE(&data[pos]);
        pos += 2;
    }

    if (pos + 1 > len) return false;
    const uint8_t tCnt = data[pos++];
    if (tCnt == 0 || tCnt > MAX_KEYS) return false;
    KeyToken newText[MAX_KEYS];
    for (uint8_t i = 0; i < tCnt; ++i) {
        if (pos + 1 > len) return false;
        const uint8_t klen = data[pos++];
        if (klen == 0 || klen > MAX_KEY_BYTES || pos + klen > len) return false;
        memcpy(newText[i].utf8, &data[pos], klen);
        newText[i].utf8[klen] = '\0';
        pos += klen;
    }

    if (pos + 1 > len) return false;
    const uint8_t mCnt = data[pos++];
    if (mCnt == 0 || mCnt > MAX_KEYS) return false;
    KeyToken newMath[MAX_KEYS];
    for (uint8_t i = 0; i < mCnt; ++i) {
        if (pos + 1 > len) return false;
        const uint8_t klen = data[pos++];
        if (klen == 0 || klen > MAX_KEY_BYTES || pos + klen > len) return false;
        memcpy(newMath[i].utf8, &data[pos], klen);
        newMath[i].utf8[klen] = '\0';
        pos += klen;
    }

    repeatMs_ = rep;
    holdDelayMs_ = hld;
    mathSubjectCount_ = mSubjCnt;
    for (uint8_t i = 0; i < mSubjCnt; ++i) mathSubjectIds_[i] = mSubjs[i];
    textKeyCount_ = tCnt;
    for (uint8_t i = 0; i < tCnt; ++i) textKeys_[i] = newText[i];
    mathKeyCount_ = mCnt;
    for (uint8_t i = 0; i < mCnt; ++i) mathKeys_[i] = newMath[i];
    if (cursor_ >= ((layout_ == 1) ? mathKeyCount_ : textKeyCount_)) cursor_ = 0;
    return true;
}
