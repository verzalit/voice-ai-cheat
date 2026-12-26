#pragma once

#include <Arduino.h>
#include <U8g2lib.h>
#include <stdint.h>
#include <stddef.h>

// Architectural block model: supports TEXT_LINE now and BITMAP_RLE in Stage 2.2
enum class FeedBlockType : uint8_t {
    TEXT_LINE = 0,
    BITMAP_RLE = 1,
};

struct FeedTextSpan {
    char text[64];
    bool bold = false;
};

struct FeedBlock {
    FeedBlockType type = FeedBlockType::TEXT_LINE;
    uint8_t heightPx = 10;
    // TEXT_LINE payload
    uint8_t spanCount = 0;
    FeedTextSpan spans[4];
    // BITMAP_RLE payload (Stage 2.2 slot)
    uint8_t bmpWidth = 0;
    uint8_t bmpHeight = 0;
};

class FeedViewer {
public:
    static constexpr int SCREEN_W = 128;
    static constexpr int SCREEN_H = 64;
    static constexpr int CONTENT_W = 124; // Reserve 2px gap + 2px scrollbar
    static constexpr int LINE_HEIGHT = 10;
    static constexpr int VISIBLE_LINES = 6;
    static constexpr size_t MAX_TEXT_BYTES = 4096;
    static constexpr size_t MAX_BLOCKS = 220;

    FeedViewer();

    void clear(uint32_t answerId = 0);
    void appendText(uint32_t answerId, const char* utf8, size_t len);
    void setPlainText(const char* utf8);
    void setStreaming(bool active) { streaming_ = active; }

    // Scroll controls (UP / DOWN)
    void scrollLines(int deltaLines);
    void scrollToTop();

    // Step smooth scroll interpolation (returns true if still animating)
    bool tickAnimation();

    // Render fullscreen 128x64 feed with **bold** double-strike and 2px scrollbar
    void render(U8G2& u8g2);

    bool hasContent() const { return blockCount_ > 0 || textLen_ > 0; }
    bool isStreaming() const { return streaming_; }
    uint32_t getAnswerId() const { return answerId_; }
    size_t getBlockCount() const { return blockCount_; }

private:
    void rebuildLines(U8G2& u8g2);
    void pushSpan(FeedBlock& blk, const char* str, size_t len, bool bold);
    int totalContentHeight() const;
    int maxScrollY() const;

    uint32_t answerId_ = 0;
    bool streaming_ = false;
    bool dirtyLayout_ = false;

    char textBuf_[MAX_TEXT_BYTES + 1] = {};
    size_t textLen_ = 0;

    FeedBlock blocks_[MAX_BLOCKS];
    size_t blockCount_ = 0;

    int targetScrollY_ = 0;
    int currentScrollY_ = 0;
};
