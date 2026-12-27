#include "feed_viewer.h"
#include "protocol.h"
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

void* allocPool(size_t bytes, bool& usedPsram) {
    void* p = ps_malloc(bytes);
    if (p) {
        usedPsram = true;
        return p;
    }
    return malloc(bytes);
}
} // namespace

FeedViewer::FeedViewer() = default;

FeedViewer::~FeedViewer() {
    free(rawText_);
    free(spanText_);
    free(bmpPool_);
    free(entries_);
    free(lines_);
    free(spans_);
}

bool FeedViewer::begin() {
    if (initialized_) return true;
    bool psramHit = false;
    rawText_  = static_cast<char*>(allocPool(RAW_TEXT_POOL_SIZE, psramHit));
    spanText_ = static_cast<char*>(allocPool(SPAN_TEXT_POOL_SIZE, psramHit));
    bmpPool_  = static_cast<uint8_t*>(allocPool(BMP_POOL_SIZE, psramHit));
    entries_  = static_cast<FeedEntry*>(allocPool(sizeof(FeedEntry) * MAX_ENTRIES, psramHit));
    lines_    = static_cast<FeedLine*>(allocPool(sizeof(FeedLine) * MAX_LINES, psramHit));
    spans_    = static_cast<FeedSpan*>(allocPool(sizeof(FeedSpan) * MAX_SPANS, psramHit));
    usingPsram_ = psramHit;

    if (!rawText_ || !spanText_ || !bmpPool_ || !entries_ || !lines_ || !spans_) {
        Serial.println("[FEED] Pool allocation FAILED");
        return false;
    }
    initialized_ = true;
    clear(0);
    Serial.printf("[FEED] Pool ready in %s (~%lu KB)\n",
                  usingPsram_ ? "PSRAM" : "SRAM",
                  static_cast<unsigned long>((RAW_TEXT_POOL_SIZE + SPAN_TEXT_POOL_SIZE + BMP_POOL_SIZE +
                                              sizeof(FeedEntry) * MAX_ENTRIES +
                                              sizeof(FeedLine) * MAX_LINES +
                                              sizeof(FeedSpan) * MAX_SPANS) / 1024));
    return true;
}

void FeedViewer::clear(uint32_t answerId) {
    answerId_ = answerId;
    rawTextLen_ = 0;
    spanTextLen_ = 0;
    bmpPoolLen_ = 0;
    entryCount_ = 0;
    lineCount_ = 0;
    spanCount_ = 0;
    targetScrollY_ = 0;
    currentScrollY_ = 0;
    dirtyLayout_ = true;
}

void FeedViewer::appendText(uint32_t answerId, const char* utf8, size_t len) {
    if (!initialized_ || utf8 == nullptr || len == 0) return;

    // Ignore stale packets from an older answer — NEVER wipe current answer!
    if (answerId != 0 && answerId_ != 0 && answerId < answerId_) {
        Serial.printf("[FEED] Ignored stale text chunk id=%lu < active=%lu\n",
                      static_cast<unsigned long>(answerId),
                      static_cast<unsigned long>(answerId_));
        return;
    }
    // Never glue a real answer (answerId != 0) onto a local status notice (answerId_ == 0)!
    if (answerId != 0 && answerId_ == 0) {
        clear(answerId);
    } else if (answerId > answerId_) {
        clear(answerId);
    }

    const size_t avail = (rawTextLen_ < RAW_TEXT_POOL_SIZE) ? (RAW_TEXT_POOL_SIZE - rawTextLen_) : 0;
    if (avail == 0) return;
    const size_t copyLen = (len < avail) ? len : avail;
    const uint32_t startOff = static_cast<uint32_t>(rawTextLen_);
    memcpy(&rawText_[rawTextLen_], utf8, copyLen);
    rawTextLen_ += copyLen;

    // Coalesce with previous entry if it is TEXT_SEG (preserves inline text & bold across chunks!)
    if (entryCount_ > 0 && entries_[entryCount_ - 1].type == FeedItemType::TEXT_SEG) {
        entries_[entryCount_ - 1].textLen += static_cast<uint32_t>(copyLen);
    } else if (entryCount_ < MAX_ENTRIES) {
        FeedEntry& e = entries_[entryCount_++];
        e.type = FeedItemType::TEXT_SEG;
        e.textOffset = startOff;
        e.textLen = static_cast<uint32_t>(copyLen);
    }

    dirtyLayout_ = true;
}

void FeedViewer::setPlainText(const char* utf8) {
    clear(0);
    if (utf8 == nullptr) return;
    appendText(0, utf8, strlen(utf8));
}

size_t FeedViewer::decodePackBits(const uint8_t* src, size_t srcLen, uint8_t* dst, size_t dstCap) {
    size_t si = 0;
    size_t di = 0;
    while (si < srcLen && di < dstCap) {
        const uint8_t ctrl = src[si++];
        if (ctrl & 0x80) {
            const size_t run = static_cast<size_t>(ctrl & 0x7F) + 1;
            if (si >= srcLen) break;
            const uint8_t val = src[si++];
            const size_t count = (di + run <= dstCap) ? run : (dstCap - di);
            memset(&dst[di], val, count);
            di += count;
        } else {
            const size_t lit = static_cast<size_t>(ctrl) + 1;
            const size_t count = (si + lit <= srcLen) ? lit : (srcLen - si);
            const size_t clamped = (di + count <= dstCap) ? count : (dstCap - di);
            if (clamped > 0) memcpy(&dst[di], &src[si], clamped);
            si += count;
            di += clamped;
        }
    }
    return di;
}

bool FeedViewer::appendBitmapRle(uint32_t answerId, uint16_t blockIdx, uint8_t width, uint8_t height,
                                 const uint8_t* rleData, size_t rleLen) {
    if (!initialized_ || !rleData || rleLen == 0) return false;
    if (width == 0 || height == 0 || width > 124 || height > 64) return false;
    if (entryCount_ >= MAX_ENTRIES) return false;

    if (answerId != 0 && answerId_ != 0 && answerId < answerId_) return false;
    // Never glue a bitmap from a real answer onto a local status notice (answerId_ == 0)
    if (answerId != 0 && answerId_ == 0) {
        clear(answerId);
    } else if (answerId > answerId_) {
        clear(answerId);
    }

    const size_t rowBytes = (static_cast<size_t>(width) + 7) / 8;
    const size_t expectedBytes = rowBytes * static_cast<size_t>(height);
    if (bmpPoolLen_ + expectedBytes > BMP_POOL_SIZE) {
        Serial.println("[FEED] BMP pool full");
        return false;
    }

    uint8_t* dst = &bmpPool_[bmpPoolLen_];
    const size_t decoded = decodePackBits(rleData, rleLen, dst, expectedBytes);
    if (decoded == 0) return false;
    if (decoded < expectedBytes) {
        memset(&dst[decoded], 0, expectedBytes - decoded);
    }

    FeedEntry& e = entries_[entryCount_++];
    e.type = FeedItemType::BITMAP_XBM;
    e.bmpWidth = width;
    e.bmpHeight = height;
    e.bmpOffset = static_cast<uint32_t>(bmpPoolLen_);
    e.bmpLen = static_cast<uint32_t>(expectedBytes);
    bmpPoolLen_ += expectedBytes;
    dirtyLayout_ = true;

    Serial.printf("[FEED] BMP id=%lu idx=%u %ux%u rle=%uB->%uB\n",
                  static_cast<unsigned long>(answerId),
                  blockIdx, width, height,
                  static_cast<unsigned>(rleLen),
                  static_cast<unsigned>(expectedBytes));
    return true;
}

void FeedViewer::pushSpan(FeedLine& line, const char* str, size_t len, bool bold) {
    if (len == 0 || spanCount_ >= MAX_SPANS) return;

    // Coalesce with previous span if same bold flag and contiguous in spanText_
    if (line.spanCount > 0) {
        FeedSpan& last = spans_[line.spanStart + line.spanCount - 1];
        if (last.bold == bold &&
            (last.textOffset + last.textLen == spanTextLen_) &&
            (spanTextLen_ + len <= SPAN_TEXT_POOL_SIZE)) {
            memcpy(&spanText_[spanTextLen_], str, len);
            spanTextLen_ += len;
            last.textLen += static_cast<uint16_t>(len);
            return;
        }
    }

    if (spanTextLen_ + len > SPAN_TEXT_POOL_SIZE) return;
    FeedSpan& sp = spans_[spanCount_++];
    sp.textOffset = static_cast<uint32_t>(spanTextLen_);
    sp.textLen = static_cast<uint16_t>(len);
    sp.bold = bold;
    memcpy(&spanText_[spanTextLen_], str, len);
    spanTextLen_ += len;
    line.spanCount++;
}

void FeedViewer::layoutTextEntry(U8G2& u8g2, const FeedEntry& e) {
    const char* p = &rawText_[e.textOffset];
    const char* end = p + e.textLen;

    FeedLine cur;
    cur.type = 0;
    cur.heightPx = LINE_HEIGHT;
    cur.spanStart = static_cast<uint16_t>(spanCount_);
    cur.spanCount = 0;
    int curX = 0;
    bool inBold = false;

    char wordBuf[128];
    size_t wordLen = 0;
    bool wordBold = false;

    auto flushLine = [&]() {
        if (lineCount_ < MAX_LINES) {
            lines_[lineCount_++] = cur;
        }
        cur = FeedLine();
        cur.type = 0;
        cur.heightPx = LINE_HEIGHT;
        cur.spanStart = static_cast<uint16_t>(spanCount_);
        cur.spanCount = 0;
        curX = 0;
    };

    auto measureStr = [&](const char* s, size_t n, bool /*bold*/) -> int {
        char tmp[132];
        const size_t c = (n < sizeof(tmp) - 1) ? n : (sizeof(tmp) - 1);
        memcpy(tmp, s, c);
        tmp[c] = '\0';
        return u8g2.getUTF8Width(tmp);
    };

    auto flushWord = [&]() {
        if (wordLen == 0) return;
        const int w = measureStr(wordBuf, wordLen, wordBold);
        if (curX > 0 && curX + w > CONTENT_W) {
            if (wordWrapMode_ == 1) {
                // COMPACT_BREAK: pack UTF-8 characters tightly to right edge without '-'
                size_t i = 0;
                while (i < wordLen) {
                    const size_t clen = utf8CharLen(&wordBuf[i]);
                    const size_t step = (i + clen <= wordLen) ? clen : (wordLen - i);
                    const int cw = measureStr(&wordBuf[i], step, wordBold);
                    if (curX > 0 && curX + cw > CONTENT_W) {
                        flushLine();
                    }
                    pushSpan(cur, &wordBuf[i], step, wordBold);
                    curX += cw;
                    i += step;
                }
                wordLen = 0;
                return;
            }
            flushLine();
        }
        if (w <= CONTENT_W) {
            pushSpan(cur, wordBuf, wordLen, wordBold);
            curX += w;
        } else {
            size_t i = 0;
            while (i < wordLen) {
                const size_t clen = utf8CharLen(&wordBuf[i]);
                const size_t step = (i + clen <= wordLen) ? clen : (wordLen - i);
                const int cw = measureStr(&wordBuf[i], step, wordBold);
                if (curX > 0 && curX + cw > CONTENT_W) {
                    flushLine();
                }
                pushSpan(cur, &wordBuf[i], step, wordBold);
                curX += cw;
                i += step;
            }
        }
        wordLen = 0;
    };

    while (p < end && lineCount_ < MAX_LINES) {
        // Defense-in-depth: strip "**" and "__" even if split across BLE chunks
        if ((p + 1 < end) && ((p[0] == '*' && p[1] == '*') || (p[0] == '_' && p[1] == '_'))) {
            flushWord();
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
        const size_t step = (p + clen <= end) ? clen : static_cast<size_t>(end - p);
        if (wordLen + step < sizeof(wordBuf) - 1) {
            memcpy(&wordBuf[wordLen], p, step);
            wordLen += step;
            p += step;
        } else {
            flushWord();
        }
    }

    flushWord();
    if (cur.spanCount > 0 && lineCount_ < MAX_LINES) {
        lines_[lineCount_++] = cur;
    }
}

void FeedViewer::rebuildLayout(U8G2& u8g2) {
    u8g2.setFont(u8g2_font_6x12_t_cyrillic);
    lineCount_ = 0;
    spanCount_ = 0;
    spanTextLen_ = 0;

    for (size_t i = 0; i < entryCount_ && lineCount_ < MAX_LINES; ++i) {
        const FeedEntry& e = entries_[i];
        if (e.type == FeedItemType::TEXT_SEG) {
            layoutTextEntry(u8g2, e);
        } else {
            FeedLine l;
            l.type = 1;
            l.heightPx = static_cast<uint8_t>(e.bmpHeight + BMP_PAD_Y);
            l.bmpWidth = e.bmpWidth;
            l.bmpHeight = e.bmpHeight;
            l.bmpOffset = e.bmpOffset;
            lines_[lineCount_++] = l;
        }
    }

    // Clamp scroll WITHOUT ever jumping away from top during streaming
    const int maxY = maxScrollY();
    if (targetScrollY_ > maxY) targetScrollY_ = maxY;
    if (currentScrollY_ > maxY) currentScrollY_ = maxY;
    dirtyLayout_ = false;
}

int FeedViewer::totalContentHeight() const {
    int total = 0;
    for (size_t i = 0; i < lineCount_; ++i) {
        total += lines_[i].heightPx;
    }
    return total;
}

int FeedViewer::maxScrollY() const {
    const int total = totalContentHeight();
    return (total > SCREEN_H) ? (total - SCREEN_H) : 0;
}

void FeedViewer::scrollPixels(int deltaPx) {
    targetScrollY_ += deltaPx;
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
    if (!initialized_) return;
    if (dirtyLayout_) {
        rebuildLayout(u8g2);
    }

    u8g2.setFont(u8g2_font_6x12_t_cyrillic);
    u8g2.setDrawColor(1);

    // Explicit clip window keeps scrolled bitmaps & text clean inside 0..123 x 0..63
    u8g2.setClipWindow(0, 0, CONTENT_W, SCREEN_H);

    int y = -currentScrollY_;
    char spanBuf[192];
    for (size_t i = 0; i < lineCount_; ++i) {
        const FeedLine& l = lines_[i];
        if (y + l.heightPx > 0 && y < SCREEN_H) {
            if (l.type == 0) {
                int x = 1;
                const int baseline = y + LINE_HEIGHT - 2;
                bool allBold = (l.spanCount > 0);
                for (uint8_t s = 0; s < l.spanCount; ++s) {
                    const FeedSpan& sp = spans_[l.spanStart + s];
                    if (!sp.bold) allBold = false;
                    size_t off = 0;
                    while (off < sp.textLen) {
                        size_t chunk = sp.textLen - off;
                        if (chunk >= sizeof(spanBuf)) chunk = sizeof(spanBuf) - 1;
                        while (chunk < (sp.textLen - off) &&
                               chunk > 1 &&
                               ((static_cast<uint8_t>(spanText_[sp.textOffset + off + chunk]) & 0xC0) == 0x80)) {
                            chunk--;
                        }
                        memcpy(spanBuf, &spanText_[sp.textOffset + off], chunk);
                        spanBuf[chunk] = '\0';
                        // Single-pass crisp draw (no +1px bold blotching on 6px Cyrillic OLED)
                        u8g2.drawUTF8(x, baseline, spanBuf);
                        x += u8g2.getUTF8Width(spanBuf);
                        off += chunk;
                    }
                }
                // Underline full-line headings with a crisp 1px dotted line
                if (allBold && x > 3) {
                    const int uy = baseline + 1;
                    for (int ux = 1; ux < x; ux += 2) {
                        u8g2.drawPixel(ux, uy);
                    }
                }
            } else {
                const int xCentered = (CONTENT_W - static_cast<int>(l.bmpWidth)) / 2;
                const uint8_t* ptr = &bmpPool_[l.bmpOffset];
                u8g2.drawXBM(xCentered > 0 ? xCentered : 0, y + 1, l.bmpWidth, l.bmpHeight, ptr);
            }
        }
        y += l.heightPx;
        if (y >= SCREEN_H) break;
    }

    u8g2.setMaxClipWindow();

    // 2px vertical scrollbar on right edge across full 64px height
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

namespace {
constexpr uint32_t kSnapMagic = 0x56464431UL; // "VFD1"
constexpr uint16_t kSnapVersion = 1;
constexpr size_t kSnapHeaderBytes = 20;
constexpr size_t kSnapEntryBytes = 24;
} // namespace

size_t FeedViewer::getSnapshotSize() const {
    if (!initialized_) return 0;
    return kSnapHeaderBytes + rawTextLen_ + (entryCount_ * kSnapEntryBytes) + bmpPoolLen_;
}

bool FeedViewer::exportSnapshot(uint8_t* outBuf, size_t outCap, size_t& outLen) const {
    outLen = 0;
    if (!initialized_ || outBuf == nullptr) return false;
    const size_t total = getSnapshotSize();
    if (outCap < total) return false;

    size_t pos = 0;
    proto::writeU32LE(&outBuf[pos], kSnapMagic); pos += 4;
    proto::writeU16LE(&outBuf[pos], kSnapVersion); pos += 2;
    proto::writeU16LE(&outBuf[pos], 0); pos += 2;
    proto::writeU32LE(&outBuf[pos], static_cast<uint32_t>(rawTextLen_)); pos += 4;
    proto::writeU32LE(&outBuf[pos], static_cast<uint32_t>(entryCount_)); pos += 4;
    proto::writeU32LE(&outBuf[pos], static_cast<uint32_t>(bmpPoolLen_)); pos += 4;

    if (rawTextLen_ > 0) {
        memcpy(&outBuf[pos], rawText_, rawTextLen_);
        pos += rawTextLen_;
    }

    for (size_t i = 0; i < entryCount_; ++i) {
        const FeedEntry& e = entries_[i];
        outBuf[pos + 0] = static_cast<uint8_t>(e.type);
        outBuf[pos + 1] = 0;
        outBuf[pos + 2] = 0;
        outBuf[pos + 3] = 0;
        proto::writeU32LE(&outBuf[pos + 4], e.textOffset);
        proto::writeU32LE(&outBuf[pos + 8], e.textLen);
        outBuf[pos + 12] = e.bmpWidth;
        outBuf[pos + 13] = e.bmpHeight;
        outBuf[pos + 14] = 0;
        outBuf[pos + 15] = 0;
        proto::writeU32LE(&outBuf[pos + 16], e.bmpOffset);
        proto::writeU32LE(&outBuf[pos + 20], e.bmpLen);
        pos += kSnapEntryBytes;
    }

    if (bmpPoolLen_ > 0) {
        memcpy(&outBuf[pos], bmpPool_, bmpPoolLen_);
        pos += bmpPoolLen_;
    }

    outLen = pos;
    return true;
}

bool FeedViewer::importSnapshot(const uint8_t* data, size_t len, uint32_t answerId) {
    if (!initialized_ || data == nullptr || len < kSnapHeaderBytes) return false;

    const uint32_t magic = proto::readU32LE(&data[0]);
    const uint16_t ver = proto::readU16LE(&data[4]);
    if (magic != kSnapMagic || ver != kSnapVersion) return false;

    const uint32_t rawLen = proto::readU32LE(&data[8]);
    const uint32_t entCnt = proto::readU32LE(&data[12]);
    const uint32_t bmpLen = proto::readU32LE(&data[16]);

    if (rawLen > RAW_TEXT_POOL_SIZE || entCnt > MAX_ENTRIES || bmpLen > BMP_POOL_SIZE) {
        return false;
    }
    const size_t entriesBytes = static_cast<size_t>(entCnt) * kSnapEntryBytes;
    if (kSnapHeaderBytes + rawLen + entriesBytes + bmpLen != len) {
        return false;
    }

    size_t pos = kSnapHeaderBytes;
    const uint8_t* rawSrc = &data[pos];
    pos += rawLen;
    const uint8_t* entSrc = &data[pos];
    pos += entriesBytes;
    const uint8_t* bmpSrc = &data[pos];

    // Validate all entry bounds before mutating viewer state
    for (uint32_t i = 0; i < entCnt; ++i) {
        const uint8_t* ep = entSrc + (i * kSnapEntryBytes);
        const uint8_t type = ep[0];
        if (type == static_cast<uint8_t>(FeedItemType::TEXT_SEG)) {
            const uint32_t off = proto::readU32LE(&ep[4]);
            const uint32_t slen = proto::readU32LE(&ep[8]);
            if (off > rawLen || slen > rawLen - off) return false;
        } else if (type == static_cast<uint8_t>(FeedItemType::BITMAP_XBM)) {
            const uint8_t w = ep[12];
            const uint8_t h = ep[13];
            const uint32_t off = proto::readU32LE(&ep[16]);
            const uint32_t blen = proto::readU32LE(&ep[20]);
            if (w == 0 || h == 0 || w > 124 || h > 64) return false;
            if (off > bmpLen || blen > bmpLen - off) return false;
        } else {
            return false;
        }
    }

    clear(answerId);
    streaming_ = false;
    if (rawLen > 0) memcpy(rawText_, rawSrc, rawLen);
    rawTextLen_ = rawLen;

    for (uint32_t i = 0; i < entCnt; ++i) {
        const uint8_t* ep = entSrc + (i * kSnapEntryBytes);
        FeedEntry& e = entries_[i];
        e.type = static_cast<FeedItemType>(ep[0]);
        e.textOffset = proto::readU32LE(&ep[4]);
        e.textLen = proto::readU32LE(&ep[8]);
        e.bmpWidth = ep[12];
        e.bmpHeight = ep[13];
        e.bmpOffset = proto::readU32LE(&ep[16]);
        e.bmpLen = proto::readU32LE(&ep[20]);
    }
    entryCount_ = entCnt;

    if (bmpLen > 0) memcpy(bmpPool_, bmpSrc, bmpLen);
    bmpPoolLen_ = bmpLen;

    scrollToTop();
    dirtyLayout_ = true;
    return true;
}
