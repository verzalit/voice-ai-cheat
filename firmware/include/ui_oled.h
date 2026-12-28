#pragma once

#include <Arduino.h>
#include <U8g2lib.h>
#include <stdint.h>
#include "protocol.h"
#include "feed_viewer.h"
#include "oled_keyboard.h"

enum class UiScreenMode : uint8_t {
    IDLE = 0,
    RECORDING,
    WAITING,
    PREVIEW,
    FEED,
    MENU,
    BOSS_BLANK,
    KEYBOARD,
};

struct UiSnapshot {
    UiScreenMode mode = UiScreenMode::IDLE;
    bool bleConnected = false;
    uint16_t bleMtu = 23;
    int8_t bleRssi = -128;
    proto::RecordMode recordMode = proto::RecordMode::TOGGLE;
    proto::QueryMode queryMode = proto::QueryMode::TURBO;
    uint8_t contrast = 180;
    bool voiceSubprompt = false;
    bool continueChat = false;
    bool clarifyArmed = false;

    // Stage 3.1 / 3.2: Customizable OLED layout, clock, battery, LittleFS
    proto::UiLayoutConfig uiLayout;
    bool timeSynced = false;
    uint8_t hour = 0;
    uint8_t minute = 0;
    uint16_t batMv = 0;    // 0 = USB powered / divider absent
    uint8_t batPct = 255;  // 0..100, or 255 = USB
    uint32_t fsUsedKb = 0;
    uint16_t fsLimitKb = 512;

    const char* subjectLabel = nullptr;   // e.g. "Математика"
    const char* subpromptLabel = nullptr; // e.g. "Шаги"
    const char* contextLabel = nullptr;   // e.g. "Математика · Шаги" (for RECORDING)
    const char* waitingLabel = nullptr; // e.g. "Распознаю" / "Думаю"
    uint32_t waitingElapsedMs = 0;
    const char* previewText = nullptr;
    uint8_t previewCountdownSec = 0;

    bool recording = false;
    uint32_t recDurationMs = 0;
    uint32_t chunksSent = 0;
    uint32_t droppedChunks = 0;
    float micRms = 0.0f;

    bool upHeld = false;
    bool okHeld = false;
    bool dnHeld = false;
    bool i2cOk = false;
    bool i2sOk = false;
    uint32_t psramFreeKb = 0;
    uint32_t filteredBounces = 0;

    // Compact menu state
    uint8_t menuLevel = 0;       // 0=root, 1=subjects, 2=subprompts, 3=brightness, 4=status, 5=history, 6=notes
    int8_t menuIndex = 0;
    int8_t menuCheckedIndex = -1; // Draws SPRITE_CHECK on active subject/subprompt row
    const uint8_t* menuRowFlags = nullptr; // Per-row flags (bit0 = pinned -> draws SPRITE_PIN)
    const char* const* menuItems = nullptr;
    uint8_t menuItemCount = 0;
};

class UiOled {
public:
    UiOled() = default;

    bool begin(uint8_t contrast = 180);
    void setContrast(uint8_t contrast);
    void setPowerSave(bool off);
    bool isI2cOk() const { return i2cOk_; }

    void render(const UiSnapshot& snap, FeedViewer& feed, const OledKeyboard& keyboard);

private:
    void renderIdle(const UiSnapshot& snap);
    void renderRecording(const UiSnapshot& snap);
    void renderWaiting(const UiSnapshot& snap);
    void renderPreview(const UiSnapshot& snap);
    void renderMenu(const UiSnapshot& snap);
    void renderBossDisguise(const UiSnapshot& snap);
    void drawStatusBar(const UiSnapshot& snap, bool showCenterClock, bool compactClockFont);
    void formatClock(const UiSnapshot& snap, char out[8]);
    void renderClippedCentered(const char* utf8Text, int baselineY, int maxWidth);
    void renderWrappedBlock(const char* utf8Text, int startY, int maxLines, int lineH);

    bool i2cOk_ = false;
};
