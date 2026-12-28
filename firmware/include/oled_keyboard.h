#pragma once

#include <Arduino.h>
#include <U8g2lib.h>
#include <stdint.h>
#include <stddef.h>

enum class KbAction : uint8_t {
    NONE = 0,
    SUBMITTED,
    CANCELLED,
};

class OledKeyboard {
public:
    static constexpr size_t MAX_TEXT_BYTES = 256;
    static constexpr size_t MAX_ROWS = 6;
    static constexpr size_t MAX_COLS = 20;
    static constexpr size_t MAX_KEY_BYTES = 8;
    static constexpr size_t MAX_MATH_SUBJECTS = 12;

    // Navigation modes (KeyboardConfig v2)
    static constexpr uint8_t NAV_MODE_ROWS   = 0; // Default: UP=row, DOWN=col (hold repeats col)
    static constexpr uint8_t NAV_MODE_LINEAR = 1; // Classic: UP/DOWN walk all keys across rows

    // Row display sizes (KeyboardConfig v4)
    static constexpr uint8_t ROW_SIZE_COMPACT = 0; // Default: 4 rows of 5x8 (9px each)
    static constexpr uint8_t ROW_SIZE_LARGE   = 1; // 3 rows: active row 6x12 (14px) + 2 neighbors 5x8 (10px)

    // Long-press UP actions in ROWS mode
    static constexpr uint8_t LONG_UP_PREV_ROW      = 0;
    static constexpr uint8_t LONG_UP_BACKSPACE     = 1;
    static constexpr uint8_t LONG_UP_SWITCH_LAYOUT = 2;
    static constexpr uint8_t LONG_UP_CANCEL        = 3;

    // Single-byte special tokens (shared identically with Android)
    static constexpr uint8_t TOK_SPACE  = 0x20;
    static constexpr uint8_t TOK_BS     = 0x08;
    static constexpr uint8_t TOK_SWITCH = 0x0F;
    static constexpr uint8_t TOK_CANCEL = 0x1B;
    static constexpr uint8_t TOK_LEFT   = 0x11;
    static constexpr uint8_t TOK_RIGHT  = 0x12;
    static constexpr uint8_t TOK_FRAC   = 0x13;

    OledKeyboard();

    void resetToDefaults();

    void open(const char* initialText, bool mathDefault, bool fromPreview,
              bool continueChat, uint32_t chatId);

    // Navigation events
    void onUpShortClick();
    KbAction onUpLongPress();
    void onUpPressed(uint32_t nowMs);   // Used in LINEAR mode
    void onDownPressed(uint32_t nowMs); // Used in both ROWS & LINEAR modes
    bool tick(uint32_t nowMs, bool upHeld, bool dnHeld);

    KbAction onOkShortClick();
    KbAction onOkLongPress();

    void render(U8G2& u8g2) const;

    // State getters
    const char* getText() const { return textBuf_; }
    size_t getTextLen() const { return textLen_; }
    size_t getCursorBytePos() const { return cursorBytePos_; }
    bool isFromPreview() const { return fromPreview_; }
    bool isContinueChat() const { return continueChat_; }
    uint32_t getChatId() const { return chatId_; }
    uint8_t getLayout() const { return layout_; }
    uint8_t getNavMode() const { return navMode_; }
    uint8_t getLongUpAction() const { return longUpAction_; }
    uint8_t getBtnRow() const { return btnRow_; }
    uint8_t getBtnCol() const { return btnCol_; }
    uint8_t getBtnSelect() const { return btnSelect_; }
    uint8_t getRowSize() const { return rowSize_; }
    bool isMathSubject(uint16_t subjectId) const;

    // Binary config persistence v4 (backward compatible with v2/v3; KEYBOARD_CONFIG_SET/STATE & /kb_cfg.bin)
    size_t serializeConfig(uint8_t* outBuf, size_t outCap) const;
    bool deserializeConfig(const uint8_t* data, size_t len);

private:
    struct KeyToken {
        char utf8[MAX_KEY_BYTES + 1] = {};
    };

    struct KeyRow {
        KeyToken keys[MAX_COLS];
        uint8_t count = 0;
    };

    struct LayoutGrid {
        KeyRow rows[MAX_ROWS];
        uint8_t rowCount = 0;
    };

    const LayoutGrid& activeGrid() const { return (layout_ == 1) ? mathGrid_ : textGrid_; }
    void clampCursorPosition();
    void stepCol(int delta);
    void stepLinear(int delta);
    void moveCursorLeft();
    void moveCursorRight();
    void backspaceAtCursor();
    void insertAtCursor(const char* token, size_t cursorAdvance);
    void switchLayout();
    void initRowFromArray(KeyRow& row, const char* const* arr, size_t count);

    int measureKeyWidth(U8G2& u8g2, const char* token, uint8_t layoutId) const;
    void drawKeyGlyph(U8G2& u8g2, const char* token, uint8_t layoutId, int x, int rowY, bool largeFont) const;
    static void sanitizeForOled(const char* src, size_t srcLen, char* dst, size_t dstCap);

    uint16_t repeatMs_ = 130;
    uint16_t holdDelayMs_ = 320;
    uint8_t navMode_ = NAV_MODE_ROWS;
    uint8_t longUpAction_ = LONG_UP_PREV_ROW;
    uint8_t btnRow_ = 0;    // 0=UP, 1=OK, 2=DOWN
    uint8_t btnCol_ = 2;    // 0=UP, 1=OK, 2=DOWN
    uint8_t btnSelect_ = 1; // 0=UP, 1=OK, 2=DOWN
    uint8_t rowSize_ = ROW_SIZE_COMPACT;
    uint16_t mathSubjectIds_[MAX_MATH_SUBJECTS] = {};
    uint8_t mathSubjectCount_ = 0;

    LayoutGrid textGrid_;
    LayoutGrid mathGrid_;

    // Active session state
    char textBuf_[MAX_TEXT_BYTES + 1] = {};
    size_t textLen_ = 0;
    size_t cursorBytePos_ = 0;
    uint8_t layout_ = 0; // 0 = TEXT, 1 = MATH
    uint8_t curRow_ = 0;
    uint8_t curCol_ = 0;
    bool fromPreview_ = false;
    bool continueChat_ = false;
    uint32_t chatId_ = 0;

    // Hold-to-scroll auto-repeat state
    bool holdTracking_ = false;
    int8_t holdDir_ = 0; // -1 UP (LINEAR only), +1 DOWN
    uint32_t holdStartMs_ = 0;
    uint32_t lastRepeatMs_ = 0;
};
