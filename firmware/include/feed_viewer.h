#pragma once

#include <Arduino.h>
#include <U8g2lib.h>
#include <stdint.h>
#include <stddef.h>

// Hybrid scrollable feed stored in PSRAM (128 KB+ pool, fallback to malloc).
// Supports ordered TEXT_SEGMENT blocks (with inline **bold** wrapped to 124 px)
// and BITMAP_XBM blocks (decoded from PackBits RLE, rendered via u8g2.drawXBM).

enum class FeedItemType : uint8_t {
    TEXT_SEG = 0,
    BITMAP_XBM = 1,
};

struct FeedSpan {
    uint32_t textOffset = 0; // Offset into textPool_
    uint16_t textLen = 0;
    bool bold = false;
};

struct FeedLine {
    uint8_t type = 0; // 0 = TEXT_LINE, 1 = BITMAP
    uint8_t heightPx = 11;
    // TEXT_LINE
    uint16_t spanStart = 0;
    uint8_t spanCount = 0;
    // BITMAP
    uint8_t bmpWidth = 0;
    uint8_t bmpHeight = 0;
    uint32_t bmpOffset = 0; // Offset into bmpPool_
};

struct FeedEntry {
    FeedItemType type = FeedItemType::TEXT_SEG;
    // TEXT_SEG
    uint32_t textOffset = 0;
    uint32_t textLen = 0;
    // BITMAP_XBM
    uint8_t bmpWidth = 0;
    uint8_t bmpHeight = 0;
    uint32_t bmpOffset = 0;
    uint32_t bmpLen = 0;
};

class FeedViewer {
public:
    static constexpr int SCREEN_W = 128;
    static constexpr int SCREEN_H = 64;
    static constexpr int CONTENT_W = 124; // 2px gap + 2px scrollbar on right
    static constexpr int LINE_HEIGHT = 11;
    static constexpr int BMP_PAD_Y = 2;

    // Total PSRAM pool > 128 KB (text + bitmaps + layout tables)
    static constexpr size_t RAW_TEXT_POOL_SIZE = 32768;  // 32 KB UTF-8 text
    static constexpr size_t SPAN_TEXT_POOL_SIZE = 32768; // 32 KB wrapped span text
    static constexpr size_t BMP_POOL_SIZE = 65536;       // 64 KB decoded 1-bit XBM bitmaps
    static constexpr size_t MAX_ENTRIES = 256;
    static constexpr size_t MAX_LINES = 512;
    static constexpr size_t MAX_SPANS = 1024;

    FeedViewer();
    ~FeedViewer();

    // Allocate PSRAM pools (call once in setup)
    bool begin();

    void clear(uint32_t answerId = 0);

    // Strictly append-only for current answerId (ignores stale answerId < answerId_)
    void appendText(uint32_t answerId, const char* utf8, size_t len);
    void setPlainText(const char* utf8);

    // Decode PackBits RLE 1-bit XBM and append as an inline block
    bool appendBitmapRle(uint32_t answerId, uint16_t blockIdx, uint8_t width, uint8_t height,
                         const uint8_t* rleData, size_t rleLen);

    void setStreaming(bool active) { streaming_ = active; }
    void setWordWrapMode(uint8_t mode) {
        const uint8_t clean = (mode == 1) ? 1 : 0;
        if (wordWrapMode_ != clean) {
            wordWrapMode_ = clean;
            dirtyLayout_ = true;
        }
    }
    uint8_t getWordWrapMode() const { return wordWrapMode_; }

    // Smooth vertical scroll in pixels (~16px per click)
    void scrollPixels(int deltaPx);
    void scrollToTop();
    bool tickAnimation();

    void render(U8G2& u8g2);

    // Serialize/restore full hybrid feed (rawText + FeedEntry[] + 1-bit bmpPool) for LittleFS cache
    size_t getSnapshotSize() const;
    bool exportSnapshot(uint8_t* outBuf, size_t outCap, size_t& outLen) const;
    bool importSnapshot(const uint8_t* data, size_t len, uint32_t answerId = 0);

    bool hasContent() const { return entryCount_ > 0; }
    bool isStreaming() const { return streaming_; }
    bool isUsingPsram() const { return usingPsram_; }
    uint32_t getAnswerId() const { return answerId_; }
    size_t getEntryCount() const { return entryCount_; }
    size_t getLineCount() const { return lineCount_; }
    int getScrollY() const { return currentScrollY_; }

private:
    void rebuildLayout(U8G2& u8g2);
    void layoutTextEntry(U8G2& u8g2, const FeedEntry& e);
    void pushSpan(FeedLine& line, const char* str, size_t len, bool bold);
    static size_t decodePackBits(const uint8_t* src, size_t srcLen, uint8_t* dst, size_t dstCap);

    int totalContentHeight() const;
    int maxScrollY() const;

    bool usingPsram_ = false;
    bool initialized_ = false;
    uint32_t answerId_ = 0;
    bool streaming_ = false;
    uint8_t wordWrapMode_ = 0; // 0 = BY_WORD, 1 = COMPACT_BREAK
    bool dirtyLayout_ = false;

    // All large buffers live in PSRAM
    char* rawText_ = nullptr;
    size_t rawTextLen_ = 0;
    char* spanText_ = nullptr;
    size_t spanTextLen_ = 0;
    uint8_t* bmpPool_ = nullptr;
    size_t bmpPoolLen_ = 0;
    FeedEntry* entries_ = nullptr;
    size_t entryCount_ = 0;
    FeedLine* lines_ = nullptr;
    size_t lineCount_ = 0;
    FeedSpan* spans_ = nullptr;
    size_t spanCount_ = 0;

    int targetScrollY_ = 0;
    int currentScrollY_ = 0;
};
