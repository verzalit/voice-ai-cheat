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
    static constexpr size_t MAX_KEYS = 64;
    static constexpr size_t MAX_KEY_BYTES = 8;
    static constexpr size_t MAX_MATH_SUBJECTS = 12;

    // Single-byte special tokens (shared identically with Android)
    static constexpr uint8_t TOK_SPACE  = 0x20;
    static constexpr uint8_t TOK_BS     = 0x08;
    static constexpr uint8_t TOK_SWITCH = 0x0F;
    static constexpr uint8_t TOK_CANCEL = 0x1B;

    OledKeyboard();

    void resetToDefaults();

    void open(const char* initialText, bool mathDefault, bool fromPreview,
              bool continueChat, uint32_t chatId);

    void onUpPressed(uint32_t nowMs);
    void onDownPressed(uint32_t nowMs);
    bool tick(uint32_t nowMs, bool upHeld, bool dnHeld);

    KbAction onOkShortClick();
    KbAction onOkLongPress();

    void render(U8G2& u8g2) const;

    // State getters
    const char* getText() const { return textBuf_; }
    size_t getTextLen() const { return textLen_; }
    bool isFromPreview() const { return fromPreview_; }
    bool isContinueChat() const { return continueChat_; }
    uint32_t getChatId() const { return chatId_; }
    uint8_t getLayout() const { return layout_; }
    bool isMathSubject(uint16_t subjectId) const;

    // Binary config persistence (KEYBOARD_CONFIG_SET/STATE & /kb_cfg.bin)
    size_t serializeConfig(uint8_t* outBuf, size_t outCap) const;
    bool deserializeConfig(const uint8_t* data, size_t len);

private:
    struct KeyToken {
        char utf8[MAX_KEY_BYTES + 1] = {};
    };

    void stepCursor(int delta);
    void backspaceUtf8();
    void appendToken(const char* token);
    void formatDisplayToken(const char* token, char* out, size_t outCap) const;
    static void sanitizeForOled(const char* src, char* dst, size_t dstCap);

    uint16_t repeatMs_ = 130;
    uint16_t holdDelayMs_ = 320;
    uint16_t mathSubjectIds_[MAX_MATH_SUBJECTS] = {};
    uint8_t mathSubjectCount_ = 0;

    KeyToken textKeys_[MAX_KEYS];
    uint8_t textKeyCount_ = 0;
    KeyToken mathKeys_[MAX_KEYS];
    uint8_t mathKeyCount_ = 0;

    // Active session state
    char textBuf_[MAX_TEXT_BYTES + 1] = {};
    size_t textLen_ = 0;
    uint8_t layout_ = 0; // 0 = TEXT, 1 = MATH
    int16_t cursor_ = 0;
    bool fromPreview_ = false;
    bool continueChat_ = false;
    uint32_t chatId_ = 0;

    // Hold-to-scroll auto-repeat state
    bool holdTracking_ = false;
    int8_t holdDir_ = 0; // -1 UP, +1 DOWN
    uint32_t holdStartMs_ = 0;
    uint32_t lastRepeatMs_ = 0;
};
