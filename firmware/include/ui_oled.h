#pragma once

#include <Arduino.h>
#include <stdint.h>
#include "protocol.h"

struct UiSnapshot {
    bool bleConnected = false;
    uint16_t bleMtu = 23;
    int8_t bleRssi = -128;
    proto::RecordMode recordMode = proto::RecordMode::TOGGLE;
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
    const char* displayText = nullptr; // Non-null -> full-screen UTF-8 text mode
};

class UiOled {
public:
    UiOled() = default;

    bool begin(uint8_t contrast = 180);
    void setContrast(uint8_t contrast);
    bool isI2cOk() const { return i2cOk_; }

    void render(const UiSnapshot& snap);

private:
    void renderIdle(const UiSnapshot& snap);
    void renderRecording(const UiSnapshot& snap);
    void renderWrappedText(const char* utf8Text);
    void drawBtnBox(int x, int y, int w, int h, const char* label, bool held);

    bool i2cOk_ = false;
};
