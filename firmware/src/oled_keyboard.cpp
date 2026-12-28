#include "oled_keyboard.h"
#include "protocol.h"
#include "ui_sprites.h"
#include <string.h>

namespace {
// Default 4-row Text layout (Russian A-Ya + compact control row)
const char* const kTextRow0[] = { "а", "б", "в", "г", "д", "е", "ё", "ж", "з", "и", "й" };
const char* const kTextRow1[] = { "к", "л", "м", "н", "о", "п", "р", "с", "т", "у", "ф" };
const char* const kTextRow2[] = { "х", "ц", "ч", "ш", "щ", "ъ", "ы", "ь", "э", "ю", "я" };
const char* const kTextRow3[] = { " ", "\x11", "\x12", "\b", "\x0F", "\x1B", "?", ",", "." };

// Default 4-row Math layout (Photomath-inspired, zero up/down arrows)
const char* const kMathRow0[] = { "0", "1", "2", "3", "4", "5", "6", "7", "8", "9", ".", "," };
const char* const kMathRow1[] = { "+", "-", "*", "/", "=", "^", "(", ")", "<", ">", "<=", ">=", "sqrt(", "x", "y" };
const char* const kMathRow2[] = { "\x13", "sin(", "cos(", "tg(", "log(", "ln(", "pi" };
const char* const kMathRow3[] = { "\x11", "\x12", "\b", " ", "\x0F", "\x1B" };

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

bool matchTokenStr(const char* tok, const char* target) {
    return (tok && strcmp(tok, target) == 0);
}
} // namespace

OledKeyboard::OledKeyboard() {
    resetToDefaults();
}

void OledKeyboard::initRowFromArray(KeyRow& row, const char* const* arr, size_t count) {
    row.count = 0;
    for (size_t i = 0; i < count && row.count < MAX_COLS; ++i) {
        copyUtf8Safe(row.keys[row.count].utf8, MAX_KEY_BYTES + 1, arr[i], strlen(arr[i]));
        row.count++;
    }
}

void OledKeyboard::resetToDefaults() {
    repeatMs_ = 130;
    holdDelayMs_ = 320;
    navMode_ = NAV_MODE_ROWS;
    longUpAction_ = LONG_UP_PREV_ROW;
    btnRow_ = 0;
    btnCol_ = 2;
    btnSelect_ = 1;
    rowSize_ = ROW_SIZE_COMPACT;
    mathSubjectCount_ = 0;

    textGrid_.rowCount = 4;
    initRowFromArray(textGrid_.rows[0], kTextRow0, sizeof(kTextRow0) / sizeof(kTextRow0[0]));
    initRowFromArray(textGrid_.rows[1], kTextRow1, sizeof(kTextRow1) / sizeof(kTextRow1[0]));
    initRowFromArray(textGrid_.rows[2], kTextRow2, sizeof(kTextRow2) / sizeof(kTextRow2[0]));
    initRowFromArray(textGrid_.rows[3], kTextRow3, sizeof(kTextRow3) / sizeof(kTextRow3[0]));

    mathGrid_.rowCount = 4;
    initRowFromArray(mathGrid_.rows[0], kMathRow0, sizeof(kMathRow0) / sizeof(kMathRow0[0]));
    initRowFromArray(mathGrid_.rows[1], kMathRow1, sizeof(kMathRow1) / sizeof(kMathRow1[0]));
    initRowFromArray(mathGrid_.rows[2], kMathRow2, sizeof(kMathRow2) / sizeof(kMathRow2[0]));
    initRowFromArray(mathGrid_.rows[3], kMathRow3, sizeof(kMathRow3) / sizeof(kMathRow3[0]));
}

void OledKeyboard::open(const char* initialText, bool mathDefault, bool fromPreview,
                        bool continueChat, uint32_t chatId) {
    textBuf_[0] = '\0';
    textLen_ = 0;
    if (initialText && initialText[0] != '\0') {
        copyUtf8Safe(textBuf_, sizeof(textBuf_), initialText, strlen(initialText));
        textLen_ = strlen(textBuf_);
    }
    cursorBytePos_ = textLen_;
    layout_ = mathDefault ? 1 : 0;
    curRow_ = 0;
    curCol_ = 0;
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

void OledKeyboard::clampCursorPosition() {
    const LayoutGrid& g = activeGrid();
    if (g.rowCount == 0) {
        curRow_ = 0;
        curCol_ = 0;
        return;
    }
    if (curRow_ >= g.rowCount) curRow_ = g.rowCount - 1;
    const uint8_t cols = g.rows[curRow_].count;
    if (cols == 0) {
        curCol_ = 0;
    } else if (curCol_ >= cols) {
        curCol_ = cols - 1;
    }
}

void OledKeyboard::stepCol(int delta) {
    const LayoutGrid& g = activeGrid();
    if (g.rowCount == 0) return;
    clampCursorPosition();
    const int cols = g.rows[curRow_].count;
    if (cols <= 0) return;
    int next = (static_cast<int>(curCol_) + delta) % cols;
    if (next < 0) next += cols;
    curCol_ = static_cast<uint8_t>(next);
}

void OledKeyboard::stepLinear(int delta) {
    const LayoutGrid& g = activeGrid();
    int total = 0;
    int flat = 0;
    for (uint8_t r = 0; r < g.rowCount; ++r) {
        if (r == curRow_) flat = total + curCol_;
        total += g.rows[r].count;
    }
    if (total <= 0) return;
    int next = (flat + delta) % total;
    if (next < 0) next += total;
    int acc = 0;
    for (uint8_t r = 0; r < g.rowCount; ++r) {
        if (next < acc + g.rows[r].count) {
            curRow_ = r;
            curCol_ = static_cast<uint8_t>(next - acc);
            return;
        }
        acc += g.rows[r].count;
    }
}

void OledKeyboard::onUpShortClick() {
    const LayoutGrid& g = activeGrid();
    if (g.rowCount == 0) return;
    curRow_ = static_cast<uint8_t>((curRow_ + 1) % g.rowCount);
    curCol_ = 0;
}

KbAction OledKeyboard::onUpLongPress() {
    const LayoutGrid& g = activeGrid();
    switch (longUpAction_) {
        case LONG_UP_BACKSPACE:
            backspaceAtCursor();
            return KbAction::NONE;
        case LONG_UP_SWITCH_LAYOUT:
            switchLayout();
            return KbAction::NONE;
        case LONG_UP_CANCEL:
            return KbAction::CANCELLED;
        case LONG_UP_PREV_ROW:
        default:
            if (g.rowCount > 0) {
                curRow_ = static_cast<uint8_t>((curRow_ + g.rowCount - 1) % g.rowCount);
                curCol_ = 0;
            }
            return KbAction::NONE;
    }
}

void OledKeyboard::onUpPressed(uint32_t nowMs) {
    // Called only in LINEAR mode
    stepLinear(-1);
    holdTracking_ = true;
    holdDir_ = -1;
    holdStartMs_ = nowMs;
    lastRepeatMs_ = nowMs;
}

void OledKeyboard::onDownPressed(uint32_t nowMs) {
    if (navMode_ == NAV_MODE_ROWS) {
        stepCol(+1);
    } else {
        stepLinear(+1);
    }
    holdTracking_ = true;
    holdDir_ = +1;
    holdStartMs_ = nowMs;
    lastRepeatMs_ = nowMs;
}

bool OledKeyboard::tick(uint32_t nowMs, bool upHeld, bool dnHeld) {
    if (navMode_ == NAV_MODE_ROWS) {
        // In ROWS mode, only DOWN auto-repeats columns inside the current row
        if (!dnHeld) {
            holdTracking_ = false;
            holdDir_ = 0;
            return false;
        }
        if (!holdTracking_ || holdDir_ != +1) {
            holdTracking_ = true;
            holdDir_ = +1;
            holdStartMs_ = nowMs;
            lastRepeatMs_ = nowMs;
            return false;
        }
        if ((nowMs - holdStartMs_) >= holdDelayMs_ && (nowMs - lastRepeatMs_) >= repeatMs_) {
            stepCol(+1);
            lastRepeatMs_ = nowMs;
            return true;
        }
        return false;
    }

    // LINEAR mode: both UP and DOWN auto-repeat across all keys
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
        stepLinear(holdDir_);
        lastRepeatMs_ = nowMs;
        return true;
    }
    return false;
}

void OledKeyboard::moveCursorLeft() {
    if (cursorBytePos_ == 0) return;
    size_t pos = cursorBytePos_ - 1;
    while (pos > 0 && ((static_cast<uint8_t>(textBuf_[pos]) & 0xC0) == 0x80)) {
        pos--;
    }
    cursorBytePos_ = pos;
}

void OledKeyboard::moveCursorRight() {
    if (cursorBytePos_ >= textLen_) return;
    const size_t clen = utf8CharLen(&textBuf_[cursorBytePos_]);
    cursorBytePos_ += (clen > 0 && cursorBytePos_ + clen <= textLen_) ? clen : 1;
}

void OledKeyboard::backspaceAtCursor() {
    if (cursorBytePos_ == 0 || textLen_ == 0) return;
    size_t delStart = cursorBytePos_ - 1;
    while (delStart > 0 && ((static_cast<uint8_t>(textBuf_[delStart]) & 0xC0) == 0x80)) {
        delStart--;
    }
    const size_t tailLen = textLen_ - cursorBytePos_;
    if (tailLen > 0) {
        memmove(&textBuf_[delStart], &textBuf_[cursorBytePos_], tailLen);
    }
    textLen_ -= (cursorBytePos_ - delStart);
    cursorBytePos_ = delStart;
    textBuf_[textLen_] = '\0';
}

void OledKeyboard::insertAtCursor(const char* token, size_t cursorAdvance) {
    if (!token || token[0] == '\0') return;
    const size_t tlen = strlen(token);
    if (textLen_ + tlen > MAX_TEXT_BYTES) return;
    const size_t tailLen = textLen_ - cursorBytePos_;
    if (tailLen > 0) {
        memmove(&textBuf_[cursorBytePos_ + tlen], &textBuf_[cursorBytePos_], tailLen);
    }
    memcpy(&textBuf_[cursorBytePos_], token, tlen);
    textLen_ += tlen;
    cursorBytePos_ += (cursorAdvance <= tlen) ? cursorAdvance : tlen;
    textBuf_[textLen_] = '\0';
}

void OledKeyboard::switchLayout() {
    layout_ = (layout_ == 0) ? 1 : 0;
    clampCursorPosition();
}

KbAction OledKeyboard::onOkShortClick() {
    const LayoutGrid& g = activeGrid();
    if (g.rowCount == 0) return KbAction::NONE;
    clampCursorPosition();
    const KeyToken& tok = g.rows[curRow_].keys[curCol_];
    const uint8_t b0 = static_cast<uint8_t>(tok.utf8[0]);

    if (tok.utf8[1] == '\0') {
        if (b0 == TOK_SPACE) {
            insertAtCursor(" ", 1);
            return KbAction::NONE;
        }
        if (b0 == TOK_BS) {
            backspaceAtCursor();
            return KbAction::NONE;
        }
        if (b0 == TOK_SWITCH) {
            switchLayout();
            return KbAction::NONE;
        }
        if (b0 == TOK_CANCEL) {
            return KbAction::CANCELLED;
        }
        if (b0 == TOK_LEFT) {
            moveCursorLeft();
            return KbAction::NONE;
        }
        if (b0 == TOK_RIGHT) {
            moveCursorRight();
            return KbAction::NONE;
        }
        if (b0 == TOK_FRAC) {
            // Insert "()/()" and put cursor inside the numerator
            insertAtCursor("()/()", 1);
            return KbAction::NONE;
        }
    }
    insertAtCursor(tok.utf8, strlen(tok.utf8));
    // Never reset curRow_ / curCol_ after inserting a character!
    return KbAction::NONE;
}

KbAction OledKeyboard::onOkLongPress() {
    return (textLen_ > 0) ? KbAction::SUBMITTED : KbAction::CANCELLED;
}

void OledKeyboard::sanitizeForOled(const char* src, size_t srcLen, char* dst, size_t dstCap) {
    if (!dst || dstCap == 0) return;
    size_t di = 0;
    size_t si = 0;
    auto pushStr = [&](const char* s) {
        while (*s && di < dstCap - 1) dst[di++] = *s++;
    };
    while (si < srcLen && src[si] != '\0' && di < dstCap - 1) {
        const uint8_t c0 = static_cast<uint8_t>(src[si]);
        const uint8_t c1 = (si + 1 < srcLen) ? static_cast<uint8_t>(src[si + 1]) : 0;
        const uint8_t c2 = (si + 2 < srcLen) ? static_cast<uint8_t>(src[si + 2]) : 0;
        if (c0 == 0xCF && c1 == 0x80) { // π
            pushStr("pi");
            si += 2;
        } else if (c0 == 0xE2 && c1 == 0x88 && c2 == 0x9A) { // √
            pushStr("sqrt");
            si += 3;
        } else if (c0 == 0xE2 && c1 == 0x89 && c2 == 0xA4) { // ≤
            pushStr("<=");
            si += 3;
        } else if (c0 == 0xE2 && c1 == 0x89 && c2 == 0xA5) { // ≥
            pushStr(">=");
            si += 3;
        } else if (c0 == 0xE2 && c1 == 0x89 && c2 == 0xA0) { // ≠
            pushStr("!=");
            si += 3;
        } else if (c0 == 0xE2 && c1 == 0x88 && c2 == 0x92) { // −
            pushStr("-");
            si += 3;
        } else {
            const size_t clen = utf8CharLen(&src[si]);
            const size_t step = (si + clen <= srcLen) ? clen : (srcLen - si);
            if (di + step >= dstCap) break;
            for (size_t k = 0; k < step; ++k) dst[di++] = src[si + k];
            si += step;
        }
    }
    dst[di] = '\0';
}

int OledKeyboard::measureKeyWidth(U8G2& u8g2, const char* token, uint8_t layoutId) const {
    if (!token || token[0] == '\0') return 5;
    const uint8_t b0 = static_cast<uint8_t>(token[0]);
    if (token[1] == '\0') {
        if (b0 == TOK_BS) return ui_sprites::KB_BS_W;
        if (b0 == TOK_SPACE) return ui_sprites::KB_SPACE_W;
        if (b0 == TOK_LEFT || b0 == TOK_RIGHT || b0 == TOK_CANCEL || b0 == TOK_FRAC) {
            return ui_sprites::KB_ICON_W;
        }
        if (b0 == TOK_SWITCH) {
            const char* lbl = (layoutId == 0) ? "123" : "АБВ";
            return u8g2.getUTF8Width(lbl);
        }
    }
    if (matchTokenStr(token, "sqrt(") || matchTokenStr(token, "√") ||
        matchTokenStr(token, "<=") || matchTokenStr(token, "≤") ||
        matchTokenStr(token, ">=") || matchTokenStr(token, "≥") ||
        matchTokenStr(token, "pi") || matchTokenStr(token, "π")) {
        return ui_sprites::KB_ICON_W;
    }
    char disp[24];
    sanitizeForOled(token, strlen(token), disp, sizeof(disp));
    return u8g2.getUTF8Width(disp);
}

void OledKeyboard::drawKeyGlyph(U8G2& u8g2, const char* token, uint8_t layoutId, int x, int rowY, bool largeFont) const {
    if (!token || token[0] == '\0') return;
    const uint8_t b0 = static_cast<uint8_t>(token[0]);
    const int iconY = largeFont ? (rowY + 3) : (rowY + 1);
    const int textY = largeFont ? (rowY + 11) : (rowY + 7);

    if (token[1] == '\0') {
        if (b0 == TOK_BS) {
            u8g2.drawXBM(x, iconY, ui_sprites::KB_BS_W, ui_sprites::KB_BS_H, ui_sprites::SPRITE_KB_BS);
            return;
        }
        if (b0 == TOK_SPACE) {
            u8g2.drawXBM(x, iconY, ui_sprites::KB_SPACE_W, ui_sprites::KB_SPACE_H, ui_sprites::SPRITE_KB_SPACE);
            return;
        }
        if (b0 == TOK_LEFT) {
            u8g2.drawXBM(x, iconY, ui_sprites::KB_ICON_W, ui_sprites::KB_ICON_H, ui_sprites::SPRITE_KB_LEFT);
            return;
        }
        if (b0 == TOK_RIGHT) {
            u8g2.drawXBM(x, iconY, ui_sprites::KB_ICON_W, ui_sprites::KB_ICON_H, ui_sprites::SPRITE_KB_RIGHT);
            return;
        }
        if (b0 == TOK_CANCEL) {
            u8g2.drawXBM(x, iconY, ui_sprites::KB_ICON_W, ui_sprites::KB_ICON_H, ui_sprites::SPRITE_KB_CANCEL);
            return;
        }
        if (b0 == TOK_FRAC) {
            u8g2.drawXBM(x, iconY, ui_sprites::KB_ICON_W, ui_sprites::KB_ICON_H, ui_sprites::SPRITE_KB_FRAC);
            return;
        }
        if (b0 == TOK_SWITCH) {
            u8g2.drawUTF8(x, textY, (layoutId == 0) ? "123" : "АБВ");
            return;
        }
    }
    if (matchTokenStr(token, "sqrt(") || matchTokenStr(token, "√")) {
        u8g2.drawXBM(x, iconY, ui_sprites::KB_ICON_W, ui_sprites::KB_ICON_H, ui_sprites::SPRITE_KB_SQRT);
        return;
    }
    if (matchTokenStr(token, "<=") || matchTokenStr(token, "≤")) {
        u8g2.drawXBM(x, iconY, ui_sprites::KB_ICON_W, ui_sprites::KB_ICON_H, ui_sprites::SPRITE_KB_LE);
        return;
    }
    if (matchTokenStr(token, ">=") || matchTokenStr(token, "≥")) {
        u8g2.drawXBM(x, iconY, ui_sprites::KB_ICON_W, ui_sprites::KB_ICON_H, ui_sprites::SPRITE_KB_GE);
        return;
    }
    if (matchTokenStr(token, "pi") || matchTokenStr(token, "π")) {
        u8g2.drawXBM(x, iconY, ui_sprites::KB_ICON_W, ui_sprites::KB_ICON_H, ui_sprites::SPRITE_KB_PI);
        return;
    }

    char disp[24];
    sanitizeForOled(token, strlen(token), disp, sizeof(disp));
    u8g2.drawUTF8(x, textY, disp);
}

void OledKeyboard::render(U8G2& u8g2) const {
    u8g2.setDrawColor(1);

    // ---- 1) Input field (y = 0..23, 2-line window tracking movable cursor '|') ----
    u8g2.setFont(u8g2_font_6x12_t_cyrillic);
    char prefixDisp[MAX_TEXT_BYTES + 48];
    char suffixDisp[MAX_TEXT_BYTES + 48];
    sanitizeForOled(textBuf_, cursorBytePos_, prefixDisp, sizeof(prefixDisp));
    const size_t suffixLen = (cursorBytePos_ < textLen_) ? (textLen_ - cursorBytePos_) : 0;
    sanitizeForOled(&textBuf_[cursorBytePos_], suffixLen, suffixDisp, sizeof(suffixDisp));

    const size_t displayCursorPos = strlen(prefixDisp);
    char fullDisp[MAX_TEXT_BYTES + 96];
    snprintf(fullDisp, sizeof(fullDisp), "%s%s", prefixDisp, suffixDisp);
    const size_t fullLen = strlen(fullDisp);

    // Wrap into lines <= 124 px, tracking byte range of each line to locate cursorLine & cursorX
    static constexpr int MAX_DISP_LINES = 16;
    char lines[MAX_DISP_LINES][64];
    int lineCount = 0;
    int cursorLine = 0;
    int cursorX = 2;

    size_t si = 0;
    bool cursorPlaced = false;
    while (si <= fullLen && lineCount < MAX_DISP_LINES) {
        size_t curLen = 0;
        const size_t lineStart = si;
        lines[lineCount][0] = '\0';

        while (si < fullLen) {
            const size_t clen = utf8CharLen(&fullDisp[si]);
            if (curLen + clen >= sizeof(lines[0]) - 1) break;
            memcpy(&lines[lineCount][curLen], &fullDisp[si], clen);
            lines[lineCount][curLen + clen] = '\0';
            if (u8g2.getUTF8Width(lines[lineCount]) > 122 && curLen > 0) {
                lines[lineCount][curLen] = '\0';
                break;
            }
            curLen += clen;
            si += clen;
        }

        if (!cursorPlaced && displayCursorPos >= lineStart && displayCursorPos <= si) {
            char before[64];
            const size_t partLen = displayCursorPos - lineStart;
            const size_t safePart = (partLen < sizeof(before) - 1) ? partLen : (sizeof(before) - 1);
            memcpy(before, &fullDisp[lineStart], safePart);
            before[safePart] = '\0';
            cursorLine = lineCount;
            cursorX = 2 + u8g2.getUTF8Width(before);
            cursorPlaced = true;
        }

        lineCount++;
        if (si >= fullLen) break;
    }

    if (lineCount == 0) {
        lines[0][0] = '\0';
        lineCount = 1;
        cursorLine = 0;
        cursorX = 2;
    }

    // Choose 2-line viewport that always includes cursorLine
    int firstVisible = 0;
    if (lineCount > 2) {
        firstVisible = (cursorLine > 0) ? (cursorLine - 1) : 0;
        if (firstVisible + 2 > lineCount) firstVisible = lineCount - 2;
    }

    for (int r = 0; r < 2 && (firstVisible + r) < lineCount; ++r) {
        const int baseline = (r == 0) ? 10 : 22;
        u8g2.drawUTF8(2, baseline, lines[firstVisible + r]);
        if ((firstVisible + r) == cursorLine) {
            const int cx = (cursorX > 126) ? 126 : cursorX;
            u8g2.drawVLine(cx, baseline - 9, 10);
        }
    }
    u8g2.drawHLine(0, 24, 128);

    // ---- 2) Clean key grid (COMPACT: 4 rows 5x8 / LARGE: 3 rows with 6x12 active row) ----
    const LayoutGrid& g = activeGrid();
    if (g.rowCount == 0) return;

    const bool isLargeMode = (rowSize_ == ROW_SIZE_LARGE);
    const int visibleRows = isLargeMode ? 3 : 4;
    int startRow = 0;
    if (g.rowCount > visibleRows) {
        startRow = static_cast<int>(curRow_) - 1;
        if (startRow < 0) startRow = 0;
        if (startRow + visibleRows > g.rowCount) startRow = g.rowCount - visibleRows;
    }

    constexpr int kAreaX = 4;
    constexpr int kAreaW = 122;
    int rowY = 26;

    for (int vr = 0; vr < visibleRows && (startRow + vr) < g.rowCount; ++vr) {
        const uint8_t rIdx = static_cast<uint8_t>(startRow + vr);
        const KeyRow& row = g.rows[rIdx];
        const bool isActiveRow = (rIdx == curRow_);
        const bool largeRow = isLargeMode && isActiveRow;
        const int rowH = isLargeMode ? (isActiveRow ? 14 : 10) : 9;
        const int gapX = largeRow ? 5 : 4;

        u8g2.setFont(largeRow ? u8g2_font_6x12_t_cyrillic : u8g2_font_5x8_t_cyrillic);

        // Active row indicator on far left (x = 0..1)
        if (isActiveRow) {
            u8g2.setDrawColor(1);
            if (largeRow) {
                u8g2.drawBox(0, rowY + 2, 2, 10);
            } else {
                u8g2.drawBox(0, rowY + 1, 2, 7);
            }
        }

        // Measure all keys in this row to compute horizontal scroll offset if wider than 122 px
        int keyWidths[MAX_COLS];
        int keyOffsets[MAX_COLS];
        int totalW = 0;
        for (uint8_t c = 0; c < row.count; ++c) {
            keyOffsets[c] = totalW;
            keyWidths[c] = measureKeyWidth(u8g2, row.keys[c].utf8, layout_);
            totalW += keyWidths[c] + gapX;
        }
        if (row.count > 0) totalW -= gapX;

        int scrollX = 0;
        if (isActiveRow && totalW > kAreaW && curCol_ < row.count) {
            const int activeCenter = keyOffsets[curCol_] + (keyWidths[curCol_] / 2);
            scrollX = activeCenter - (kAreaW / 2);
            if (scrollX < 0) scrollX = 0;
            if (scrollX > totalW - kAreaW) scrollX = totalW - kAreaW;
        }

        u8g2.setClipWindow(kAreaX, rowY, 128, rowY + rowH);
        for (uint8_t c = 0; c < row.count; ++c) {
            const int kx = kAreaX + 1 + keyOffsets[c] - scrollX;
            const int kw = keyWidths[c];
            if (kx + kw < kAreaX - 2 || kx > 128) continue;

            const bool isActiveKey = isActiveRow && (c == curCol_);
            if (isActiveKey) {
                u8g2.setDrawColor(1);
                u8g2.drawBox(kx - 1, rowY, kw + 2, rowH);
                u8g2.setDrawColor(0);
                drawKeyGlyph(u8g2, row.keys[c].utf8, layout_, kx, rowY, largeRow);
                u8g2.setDrawColor(1);
            } else {
                u8g2.setDrawColor(1);
                drawKeyGlyph(u8g2, row.keys[c].utf8, layout_, kx, rowY, largeRow);
            }
        }
        u8g2.setMaxClipWindow();
        rowY += rowH;
    }
}

size_t OledKeyboard::serializeConfig(uint8_t* outBuf, size_t outCap) const {
    if (!outBuf || outCap < 14) return 0;
    size_t pos = 0;
    outBuf[pos++] = 4; // version 4
    proto::writeU16LE(&outBuf[pos], repeatMs_); pos += 2;
    proto::writeU16LE(&outBuf[pos], holdDelayMs_); pos += 2;
    outBuf[pos++] = navMode_;
    outBuf[pos++] = longUpAction_;
    outBuf[pos++] = btnRow_;
    outBuf[pos++] = btnCol_;
    outBuf[pos++] = btnSelect_;
    outBuf[pos++] = rowSize_;
    outBuf[pos++] = mathSubjectCount_;
    for (uint8_t i = 0; i < mathSubjectCount_; ++i) {
        if (pos + 2 > outCap) return 0;
        proto::writeU16LE(&outBuf[pos], mathSubjectIds_[i]);
        pos += 2;
    }

    auto writeGrid = [&](const LayoutGrid& grid) -> bool {
        if (pos + 1 > outCap) return false;
        outBuf[pos++] = grid.rowCount;
        for (uint8_t r = 0; r < grid.rowCount; ++r) {
            if (pos + 1 > outCap) return false;
            outBuf[pos++] = grid.rows[r].count;
            for (uint8_t c = 0; c < grid.rows[r].count; ++c) {
                const uint8_t klen = static_cast<uint8_t>(strlen(grid.rows[r].keys[c].utf8));
                if (pos + 1 + klen > outCap) return false;
                outBuf[pos++] = klen;
                if (klen > 0) {
                    memcpy(&outBuf[pos], grid.rows[r].keys[c].utf8, klen);
                    pos += klen;
                }
            }
        }
        return true;
    };

    if (!writeGrid(textGrid_)) return 0;
    if (!writeGrid(mathGrid_)) return 0;
    return pos;
}

bool OledKeyboard::deserializeConfig(const uint8_t* data, size_t len) {
    if (!data || len < 10) return false;
    size_t pos = 0;
    const uint8_t ver = data[pos++];
    if (ver != 2 && ver != 3 && ver != 4) return false; // Support v2, v3, v4; reject v1

    const uint16_t rep = clampU16(proto::readU16LE(&data[pos]), 60, 400); pos += 2;
    const uint16_t hld = clampU16(proto::readU16LE(&data[pos]), 180, 600); pos += 2;
    const uint8_t nav = (data[pos++] == NAV_MODE_LINEAR) ? NAV_MODE_LINEAR : NAV_MODE_ROWS;
    uint8_t longUp = data[pos++];
    if (longUp > LONG_UP_CANCEL) longUp = LONG_UP_PREV_ROW;

    uint8_t bRow = 0;
    uint8_t bCol = 2;
    uint8_t bSel = 1;
    uint8_t rSize = ROW_SIZE_COMPACT;
    if (ver >= 3) {
        if (pos + 4 > len) return false;
        bRow = data[pos++];
        bCol = data[pos++];
        bSel = data[pos++];
        const bool validPerm = (bRow <= 2 && bCol <= 2 && bSel <= 2 &&
                                bRow != bCol && bRow != bSel && bCol != bSel);
        if (!validPerm) {
            bRow = 0;
            bCol = 2;
            bSel = 1;
        }
    }
    if (ver >= 4) {
        if (pos + 2 > len) return false;
        rSize = (data[pos++] == ROW_SIZE_LARGE) ? ROW_SIZE_LARGE : ROW_SIZE_COMPACT;
    }

    if (pos >= len) return false;
    const uint8_t mSubjCnt = data[pos++];
    if (mSubjCnt > MAX_MATH_SUBJECTS || pos + mSubjCnt * 2U > len) return false;
    uint16_t mSubjs[MAX_MATH_SUBJECTS] = {};
    for (uint8_t i = 0; i < mSubjCnt; ++i) {
        mSubjs[i] = proto::readU16LE(&data[pos]);
        pos += 2;
    }

    auto readGrid = [&](LayoutGrid& grid) -> bool {
        if (pos + 1 > len) return false;
        const uint8_t rCnt = data[pos++];
        if (rCnt == 0 || rCnt > MAX_ROWS) return false;
        grid.rowCount = rCnt;
        for (uint8_t r = 0; r < rCnt; ++r) {
            if (pos + 1 > len) return false;
            const uint8_t kCnt = data[pos++];
            if (kCnt == 0 || kCnt > MAX_COLS) return false;
            grid.rows[r].count = kCnt;
            for (uint8_t c = 0; c < kCnt; ++c) {
                if (pos + 1 > len) return false;
                const uint8_t klen = data[pos++];
                if (klen == 0 || klen > MAX_KEY_BYTES || pos + klen > len) return false;
                memcpy(grid.rows[r].keys[c].utf8, &data[pos], klen);
                grid.rows[r].keys[c].utf8[klen] = '\0';
                pos += klen;
            }
        }
        return true;
    };

    LayoutGrid newText;
    LayoutGrid newMath;
    if (!readGrid(newText)) return false;
    if (!readGrid(newMath)) return false;

    repeatMs_ = rep;
    holdDelayMs_ = hld;
    navMode_ = nav;
    longUpAction_ = longUp;
    btnRow_ = bRow;
    btnCol_ = bCol;
    btnSelect_ = bSel;
    rowSize_ = rSize;
    mathSubjectCount_ = mSubjCnt;
    for (uint8_t i = 0; i < mSubjCnt; ++i) mathSubjectIds_[i] = mSubjs[i];
    textGrid_ = newText;
    mathGrid_ = newMath;
    clampCursorPosition();
    return true;
}
