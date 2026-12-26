#include "feed_viewer.h"
#include <string.h>

namespace {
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

FeedViewer::FeedViewer() {
    clear(0);
}

void FeedViewer::clear(uint32_t answerId) {
    answerId_ = answerId;
    textBuf_[0] = '\0';
    textLen_ = 0;
    blockCount_ = 0;
    targetScrollY_ = 0;
    currentScrollY_ = 0;
    dirtyLayout_ = true;
}

void FeedViewer::appendText(uint32_t answerId, const char* utf8, size_t len) {
    if (utf8 == nullptr || len == 0) return;
    if (answerId != 0 && answerId != answerId_) {
        clear(answerId);
    }
    const size_t avail = (textLen_ < MAX_TEXT_BYTES) ? (MAX_TEXT_BYTES - textLen_) : 0;
    if (avail == 0) return;

    const size_t copyLen = (len < avail) ? len : avail;
    memcpy(&textBuf_[textLen_], utf8, copyLen);
    textLen_ += copyLen;
    textBuf_[textLen_] = '\0';
    dirtyLayout_ = true;
}

void FeedViewer::setPlainText(const char* utf8) {
    clear(0);
    if (utf8 == nullptr) return;
    const size_t len = strlen(utf8);
    appendText(0, utf8, len);
}

void FeedViewer::pushSpan(FeedBlock& blk, const char* str, size_t len, bool bold) {
    if (len == 0) return;
    if (blk.spanCount > 0 && blk.spans[blk.spanCount - 1].bold == bold) {
        FeedTextSpan& last = blk.spans[blk.spanCount - 1];
        const size_t cur = strlen(last.text);
        if (cur + len < sizeof(last.text)) {
            memcpy(&last.text[cur], str, len);
            last.text[cur + len] = '\0';
            return;
        }
    }
    if (blk.spanCount >= 4) return;
    FeedTextSpan& s = blk.spans[blk.spanCount++];
    const size_t cpy = (len < sizeof(s.text) - 1) ? len : (sizeof(s.text) - 1);
    memcpy(s.text, str, cpy);
    s.text[cpy] = '\0';
    s.bold = bold;
}

void FeedViewer::rebuildLines(U8G2& u8g2) {
    u8g2.setFont(u8g2_font_6x12_t_cyrillic);
    blockCount_ = 0;

    if (textLen_ == 0) {
        dirtyLayout_ = false;
        return;
    }

    FeedBlock cur;
    cur.type = FeedBlockType::TEXT_LINE;
    cur.heightPx = LINE_HEIGHT;
    cur.spanCount = 0;
    int curX = 0;
    bool inBold = false;

    char wordBuf[64];
    size_t wordLen = 0;
    bool wordBold = false;

    auto flushLine = [&]() {
        if (blockCount_ < MAX_BLOCKS) {
            blocks_[blockCount_++] = cur;
        }
        cur = FeedBlock();
        cur.type = FeedBlockType::TEXT_LINE;
        cur.heightPx = LINE_HEIGHT;
        cur.spanCount = 0;
        curX = 0;
    };

    auto flushWord = [&]() {
        if (wordLen == 0) return;
        wordBuf[wordLen] = '\0';
        const int w = u8g2.getUTF8Width(wordBuf) + (wordBold ? 1 : 0);

        if (curX > 0 && curX + w > CONTENT_W) {
            flushLine();
        }

        if (w <= CONTENT_W) {
            pushSpan(cur, wordBuf, wordLen, wordBold);
            curX += w;
        } else {
            // Word wider than line -> break by UTF-8 character
            size_t i = 0;
            while (i < wordLen) {
                const size_t clen = utf8CharLen(&wordBuf[i]);
                char ch[8] = {};
                memcpy(ch, &wordBuf[i], clen);
                const int cw = u8g2.getUTF8Width(ch) + (wordBold ? 1 : 0);
                if (curX > 0 && curX + cw > CONTENT_W) {
                    flushLine();
                }
                pushSpan(cur, ch, clen, wordBold);
                curX += cw;
                i += clen;
            }
        }
        wordLen = 0;
    };

    const char* p = textBuf_;
    while (*p != '\0' && blockCount_ < MAX_BLOCKS) {
        // Toggle bold on **
        if (p[0] == '*' && p[1] == '*') {
            flushWord();
            inBold = !inBold;
            wordBold = inBold;
            p += 2;
            continue;
        }
        if (*p == '\r') {
            p++;
            continue;
        }
        if (*p == '\n') {
            flushWord();
            flushLine();
            p++;
            continue;
        }
        if (*p == ' ') {
            flushWord();
            const int sw = u8g2.getUTF8Width(" ");
            if (curX > 0 && curX + sw <= CONTENT_W) {
                pushSpan(cur, " ", 1, false);
                curX += sw;
            }
            p++;
            continue;
        }

        if (wordLen == 0) {
            wordBold = inBold;
        }
        const size_t clen = utf8CharLen(p);
        if (wordLen + clen < sizeof(wordBuf) - 1) {
            memcpy(&wordBuf[wordLen], p, clen);
            wordLen += clen;
            p += clen;
        } else {
            flushWord();
        }
    }

    flushWord();
    if (cur.spanCount > 0 && blockCount_ < MAX_BLOCKS) {
        blocks_[blockCount_++] = cur;
    }

    const int maxY = maxScrollY();
    if (targetScrollY_ > maxY) targetScrollY_ = maxY;
    if (currentScrollY_ > maxY) currentScrollY_ = maxY;
    dirtyLayout_ = false;
}

int FeedViewer::totalContentHeight() const {
    int total = 0;
    for (size_t i = 0; i < blockCount_; ++i) {
        total += blocks_[i].heightPx;
    }
    return total;
}

int FeedViewer::maxScrollY() const {
    const int total = totalContentHeight();
    return (total > SCREEN_H) ? (total - SCREEN_H) : 0;
}

void FeedViewer::scrollLines(int deltaLines) {
    targetScrollY_ += deltaLines * LINE_HEIGHT;
    if (targetScrollY_ < 0) targetScrollY_ = 0;
    const int maxY = maxScrollY();
    if (targetScrollY_ > maxY) targetScrollY_ = maxY;
}

void FeedViewer::scrollToTop() {
    targetScrollY_ = 0;
    currentScrollY_ = 0;
}

bool FeedViewer::tickAnimation() {
    if (currentScrollY_ == targetScrollY_) return false;
    const int diff = targetScrollY_ - currentScrollY_;
    int step = diff / 2;
    if (step == 0) step = (diff > 0) ? 1 : -1;
    currentScrollY_ += step;
    return (currentScrollY_ != targetScrollY_);
}

void FeedViewer::render(U8G2& u8g2) {
    if (dirtyLayout_) {
        rebuildLines(u8g2);
    }

    u8g2.setFont(u8g2_font_6x12_t_cyrillic);
    u8g2.setDrawColor(1);

    int y = -currentScrollY_;
    for (size_t i = 0; i < blockCount_; ++i) {
        const FeedBlock& blk = blocks_[i];
        if (y + blk.heightPx >= 0 && y < SCREEN_H) {
            if (blk.type == FeedBlockType::TEXT_LINE) {
                int x = 1;
                const int baseline = y + LINE_HEIGHT - 1;
                for (uint8_t s = 0; s < blk.spanCount; ++s) {
                    const FeedTextSpan& sp = blk.spans[s];
                    u8g2.drawUTF8(x, baseline, sp.text);
                    if (sp.bold) {
                        u8g2.drawUTF8(x + 1, baseline, sp.text);
                        x += u8g2.getUTF8Width(sp.text) + 1;
                    } else {
                        x += u8g2.getUTF8Width(sp.text);
                    }
                }
            }
            // Stage 2.2: FeedBlockType::BITMAP_RLE renderer attaches here
        }
        y += blk.heightPx;
        if (y > SCREEN_H) break;
    }

    // 2px vertical scrollbar on the right edge (full 64px height)
    const int totalH = totalContentHeight();
    if (totalH > SCREEN_H) {
        const int trackX = SCREEN_W - 2;
        u8g2.drawVLine(trackX, 0, SCREEN_H);
        int thumbH = (SCREEN_H * SCREEN_H) / totalH;
        if (thumbH < 6) thumbH = 6;
        const int maxY = totalH - SCREEN_H;
        const int thumbY = (maxY > 0) ? ((currentScrollY_ * (SCREEN_H - thumbH)) / maxY) : 0;
        u8g2.drawBox(trackX, thumbY, 2, thumbH);
    }
}
