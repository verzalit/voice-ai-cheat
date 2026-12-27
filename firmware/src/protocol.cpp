#include "protocol.h"
#include <string.h>

namespace proto {

uint16_t crc16Ccitt(const uint8_t* data, size_t len, uint16_t init) {
    uint16_t crc = init;
    for (size_t i = 0; i < len; ++i) {
        crc ^= static_cast<uint16_t>(data[i]) << 8;
        for (uint8_t b = 0; b < 8; ++b) {
            if (crc & 0x8000) {
                crc = static_cast<uint16_t>((crc << 1) ^ 0x1021);
            } else {
                crc = static_cast<uint16_t>(crc << 1);
            }
        }
    }
    return crc;
}

size_t buildFrame(PacketType type, uint16_t seq, const uint8_t* payload, uint16_t len,
                  uint8_t* outBuf, size_t outCap) {
    if (outBuf == nullptr) return 0;
    if (len > MAX_PAYLOAD_SIZE) return 0;
    if (len > 0 && payload == nullptr) return 0;

    const size_t total = OVERHEAD_SIZE + len;
    if (outCap < total) return 0;

    outBuf[0] = MAGIC_0;
    outBuf[1] = MAGIC_1;
    outBuf[2] = static_cast<uint8_t>(type);
    writeU16LE(&outBuf[3], seq);
    writeU16LE(&outBuf[5], len);
    if (len > 0) {
        memcpy(&outBuf[7], payload, len);
    }

    const uint16_t crc = crc16Ccitt(&outBuf[2], 5 + len);
    writeU16LE(&outBuf[7 + len], crc);
    return total;
}

size_t encodeAudioStart(uint32_t sampleRate, uint8_t codec, uint16_t blockSamples,
                        uint32_t sessionId, uint8_t flags, uint32_t chatId, uint8_t out[16]) {
    writeU32LE(&out[0], sampleRate);
    out[4] = codec;
    writeU16LE(&out[5], blockSamples);
    writeU32LE(&out[7], sessionId);
    out[11] = flags;
    writeU32LE(&out[12], chatId);
    return 16;
}

size_t encodeAudioStop(uint32_t totalChunks, uint32_t totalBytes, uint32_t durationMs,
                       uint32_t droppedChunks, bool cancelled, uint32_t sessionId, uint8_t out[21]) {
    writeU32LE(&out[0], totalChunks);
    writeU32LE(&out[4], totalBytes);
    writeU32LE(&out[8], durationMs);
    writeU32LE(&out[12], droppedChunks);
    out[16] = cancelled ? 1 : 0;
    writeU32LE(&out[17], sessionId);
    return 21;
}

size_t encodeConfigState(const DeviceConfig& cfg, uint8_t out[14]) {
    out[0] = cfg.recordMode;
    writeU16LE(&out[1], cfg.pressDebounceMs);
    writeU16LE(&out[3], cfg.releaseDebounceMs);
    writeU16LE(&out[5], cfg.longPressMs);
    out[7] = cfg.oledContrast;
    out[8] = cfg.queryMode;
    out[9] = cfg.micSensitivity;
    out[10] = cfg.audioCodec;
    out[11] = cfg.audioTxMode;
    out[12] = cfg.scrollLines;
    out[13] = cfg.wordWrapMode;
    return 14;
}

bool decodeConfigSet(const uint8_t* payload, size_t len, DeviceConfig& outCfg) {
    if (payload == nullptr || len < 8) return false;
    outCfg.recordMode = (payload[0] == static_cast<uint8_t>(RecordMode::HOLD))
        ? static_cast<uint8_t>(RecordMode::HOLD)
        : static_cast<uint8_t>(RecordMode::TOGGLE);
    outCfg.pressDebounceMs = readU16LE(&payload[1]);
    outCfg.releaseDebounceMs = readU16LE(&payload[3]);
    outCfg.longPressMs = readU16LE(&payload[5]);
    outCfg.oledContrast = payload[7];
    if (len >= 9) {
        const uint8_t qm = payload[8];
        outCfg.queryMode = (qm <= static_cast<uint8_t>(QueryMode::VERIFY_AUTO_2S)) ? qm : 0;
    }
    if (len >= 10) {
        outCfg.micSensitivity = (payload[9] == static_cast<uint8_t>(MicSensitivity::NORMAL))
            ? static_cast<uint8_t>(MicSensitivity::NORMAL)
            : static_cast<uint8_t>(MicSensitivity::WHISPER);
    }
    if (len >= 11) {
        outCfg.audioCodec = (payload[10] == AUDIO_CODEC_IMA_ADPCM)
            ? AUDIO_CODEC_IMA_ADPCM
            : AUDIO_CODEC_RAW_PCM_16;
    }
    if (len >= 12) {
        outCfg.audioTxMode = (payload[11] == AUDIO_TX_LIVE_STREAM)
            ? AUDIO_TX_LIVE_STREAM
            : AUDIO_TX_AFTER_STOP;
    }
    if (len >= 13) {
        uint8_t sl = payload[12];
        if (sl < 1) sl = 1;
        if (sl > 6) sl = 6;
        outCfg.scrollLines = sl;
    }
    if (len >= 14) {
        outCfg.wordWrapMode = (payload[13] == WORD_WRAP_COMPACT_BREAK)
            ? WORD_WRAP_COMPACT_BREAK
            : WORD_WRAP_BY_WORD;
    }
    return true;
}

size_t encodeContextSelect(uint16_t subjectId, uint16_t subpromptId, uint8_t out[4]) {
    writeU16LE(&out[0], subjectId);
    writeU16LE(&out[2], subpromptId);
    return 4;
}

size_t encodeSubpromptVoiceStart(uint16_t subjectId, uint8_t out[2]) {
    writeU16LE(&out[0], subjectId);
    return 2;
}

size_t encodeTelemetry(uint32_t uptimeS, uint32_t psramFreeKb, int8_t rssiDbm,
                       DeviceState state, uint16_t batMv, uint8_t batPct, uint8_t out[13]) {
    writeU32LE(&out[0], uptimeS);
    writeU32LE(&out[4], psramFreeKb);
    out[8] = static_cast<uint8_t>(rssiDbm);
    out[9] = static_cast<uint8_t>(state);
    writeU16LE(&out[10], batMv);
    out[12] = batPct;
    return 13;
}

bool decodeTimeSync(const uint8_t* payload, size_t len, uint32_t& outUtcSec, int16_t& outTzOffsetMin) {
    if (payload == nullptr || len < 6) return false;
    outUtcSec = readU32LE(&payload[0]);
    outTzOffsetMin = static_cast<int16_t>(readU16LE(&payload[4]));
    return true;
}

void sanitizeUiLayout(UiLayoutConfig& cfg) {
    cfg.version = 3;
    if (cfg.idleClockStyle > 2) cfg.idleClockStyle = 1;
    if (cfg.signalStyle > 2) cfg.signalStyle = 1;
    if (cfg.batteryStyle > 3) cfg.batteryStyle = 1;
    cfg.showContextOnIdle = cfg.showContextOnIdle ? 1 : 0;
    cfg.waitingMiniClock = cfg.waitingMiniClock ? 1 : 0;
    cfg.bossMode = cfg.bossMode ? 1 : 0;
    cfg.menuVisibleMask &= UI_MENU_DEFAULT_MASK;
    if (cfg.menuVisibleMask == 0) cfg.menuVisibleMask = UI_MENU_DEFAULT_MASK;

    // Ensure menuOrder is a strict permutation of 0..9
    bool seen[UI_MENU_ITEM_COUNT] = {};
    uint8_t cleanOrder[UI_MENU_ITEM_COUNT] = {};
    uint8_t pos = 0;
    for (uint8_t i = 0; i < UI_MENU_ITEM_COUNT; ++i) {
        const uint8_t id = cfg.menuOrder[i];
        if (id < UI_MENU_ITEM_COUNT && !seen[id]) {
            seen[id] = true;
            cleanOrder[pos++] = id;
        }
    }
    for (uint8_t id = 0; id < UI_MENU_ITEM_COUNT && pos < UI_MENU_ITEM_COUNT; ++id) {
        if (!seen[id]) cleanOrder[pos++] = id;
    }
    memcpy(cfg.menuOrder, cleanOrder, UI_MENU_ITEM_COUNT);
    cfg.reserved = 0;
}

size_t encodeUiLayoutState(const UiLayoutConfig& cfg, uint8_t out[21]) {
    UiLayoutConfig clean = cfg;
    sanitizeUiLayout(clean);
    out[0] = clean.version;
    out[1] = clean.idleClockStyle;
    out[2] = clean.signalStyle;
    out[3] = clean.batteryStyle;
    out[4] = clean.showContextOnIdle;
    out[5] = clean.waitingMiniClock;
    out[6] = clean.bossMode;
    writeU16LE(&out[7], clean.menuVisibleMask);
    memcpy(&out[9], clean.menuOrder, UI_MENU_ITEM_COUNT);
    out[19] = clean.flags;
    out[20] = 0;
    return 21;
}

bool decodeUiLayoutSet(const uint8_t* payload, size_t len, UiLayoutConfig& outCfg) {
    if (payload == nullptr || len < 16) return false;
    outCfg.version = payload[0];
    outCfg.idleClockStyle = payload[1];
    outCfg.signalStyle = payload[2];
    outCfg.batteryStyle = payload[3];
    outCfg.showContextOnIdle = payload[4];
    outCfg.waitingMiniClock = payload[5];
    outCfg.bossMode = payload[6];

    if (len >= 21) {
        outCfg.menuVisibleMask = readU16LE(&payload[7]);
        memcpy(outCfg.menuOrder, &payload[9], UI_MENU_ITEM_COUNT);
        outCfg.flags = payload[19];
        outCfg.reserved = 0;
    } else if (len >= 20) {
        // Backward compatibility with v2 20-byte payload: insert item 9 (Keyboard) enabled
        outCfg.menuVisibleMask = static_cast<uint16_t>((readU16LE(&payload[7]) & 0x01FFU) | (1U << 9));
        uint8_t pos = 0;
        bool inserted = false;
        for (uint8_t i = 0; i < 9 && pos < UI_MENU_ITEM_COUNT; ++i) {
            const uint8_t id = payload[9 + i];
            if (id >= 9) continue;
            outCfg.menuOrder[pos++] = id;
            if (id == 1 && !inserted && pos < UI_MENU_ITEM_COUNT) {
                outCfg.menuOrder[pos++] = 9;
                inserted = true;
            }
        }
        if (!inserted && pos < UI_MENU_ITEM_COUNT) {
            outCfg.menuOrder[pos++] = 9;
        }
        while (pos < UI_MENU_ITEM_COUNT) {
            outCfg.menuOrder[pos] = pos;
            pos++;
        }
        outCfg.flags = payload[18];
        outCfg.reserved = 0;
    } else {
        // Backward compatibility with v1 16-byte payload:
        // v1 IDs {0=Subject, 1=Subprompt, 2=+Voice, 3=Mode, 4=Bright, 5=Status}
        // -> v3 IDs {0, 1, 5, 6, 7, 8}; new items {9=Keyboard, 2=History, 3=Pin, 4=Notes} enabled by default.
        static constexpr uint8_t kV1ToV3[6] = {0, 1, 5, 6, 7, 8};
        const uint8_t oldMask = payload[7] & 0x3F;
        uint16_t newMask = (1U << 2) | (1U << 3) | (1U << 4) | (1U << 9);
        for (uint8_t oldId = 0; oldId < 6; ++oldId) {
            if (oldMask & (1U << oldId)) {
                newMask |= static_cast<uint16_t>(1U << kV1ToV3[oldId]);
            }
        }
        outCfg.menuVisibleMask = newMask;

        uint8_t pos = 0;
        bool insertedNew = false;
        for (uint8_t i = 0; i < 6 && pos < UI_MENU_ITEM_COUNT; ++i) {
            const uint8_t oldId = payload[8 + i];
            if (oldId >= 6) continue;
            const uint8_t v3Id = kV1ToV3[oldId];
            outCfg.menuOrder[pos++] = v3Id;
            if (v3Id == 1 && !insertedNew && (pos + 4 <= UI_MENU_ITEM_COUNT)) {
                outCfg.menuOrder[pos++] = 9;
                outCfg.menuOrder[pos++] = 2;
                outCfg.menuOrder[pos++] = 3;
                outCfg.menuOrder[pos++] = 4;
                insertedNew = true;
            }
        }
        if (!insertedNew) {
            const uint8_t extras[4] = {9, 2, 3, 4};
            for (uint8_t e = 0; e < 4 && pos < UI_MENU_ITEM_COUNT; ++e) {
                outCfg.menuOrder[pos++] = extras[e];
            }
        }
        while (pos < UI_MENU_ITEM_COUNT) {
            outCfg.menuOrder[pos] = pos;
            pos++;
        }
        outCfg.flags = payload[14];
        outCfg.reserved = 0;
    }

    sanitizeUiLayout(outCfg);
    return true;
}

size_t encodeTextQuerySend(uint8_t flags, uint32_t chatId, const char* utf8Text, uint8_t* outBuf, size_t outCap) {
    if (!outBuf || outCap < 5) return 0;
    outBuf[0] = flags;
    writeU32LE(&outBuf[1], chatId);
    size_t textLen = 0;
    if (utf8Text && utf8Text[0] != '\0') {
        size_t maxLen = outCap - 5;
        if (maxLen > TEXT_QUERY_MAX_BYTES) maxLen = TEXT_QUERY_MAX_BYTES;
        const size_t rawLen = strlen(utf8Text);
        textLen = (rawLen < maxLen) ? rawLen : maxLen;
        while (textLen > 0 && textLen < rawLen &&
               ((static_cast<uint8_t>(utf8Text[textLen]) & 0xC0) == 0x80)) {
            textLen--;
        }
        if (textLen > 0) memcpy(&outBuf[5], utf8Text, textLen);
    }
    return 5 + textLen;
}

size_t encodeHistoryLoadReq(uint32_t chatId, uint8_t out[4]) {
    writeU32LE(out, chatId);
    return 4;
}

size_t encodeChatPinSet(uint32_t chatId, bool pinned, uint8_t out[5]) {
    writeU32LE(&out[0], chatId);
    out[4] = pinned ? 1 : 0;
    return 5;
}

bool decodeChatPinSet(const uint8_t* payload, size_t len, uint32_t& outChatId, bool& outPinned) {
    if (payload == nullptr || len < 5) return false;
    outChatId = readU32LE(&payload[0]);
    outPinned = (payload[4] != 0);
    return true;
}

bool decodeCacheLimitSet(const uint8_t* payload, size_t len, uint16_t& outLimitKb) {
    if (payload == nullptr || len < 2) return false;
    uint16_t v = readU16LE(payload);
    if (v < CACHE_LIMIT_MIN_KB) v = CACHE_LIMIT_MIN_KB;
    if (v > CACHE_LIMIT_MAX_KB) v = CACHE_LIMIT_MAX_KB;
    outLimitKb = v;
    return true;
}

void FrameParser::reset() {
    state_ = State::WAIT_MAGIC_0;
    headerPos_ = 0;
    expectedLen_ = 0;
    payloadPos_ = 0;
    crcLow_ = 0;
}

bool FrameParser::feed(uint8_t byte, ParsedFrame& outFrame) {
    switch (state_) {
        case State::WAIT_MAGIC_0:
            if (byte == MAGIC_0) state_ = State::WAIT_MAGIC_1;
            return false;

        case State::WAIT_MAGIC_1:
            if (byte == MAGIC_1) {
                headerPos_ = 0;
                state_ = State::READ_HEADER;
            } else if (byte != MAGIC_0) {
                state_ = State::WAIT_MAGIC_0;
            }
            return false;

        case State::READ_HEADER:
            header_[headerPos_++] = byte;
            if (headerPos_ >= 5) {
                expectedLen_ = readU16LE(&header_[3]);
                if (expectedLen_ > MAX_PAYLOAD_SIZE) {
                    lengthErrors_++;
                    reset();
                    return false;
                }
                payloadPos_ = 0;
                state_ = (expectedLen_ == 0) ? State::READ_CRC_0 : State::READ_PAYLOAD;
            }
            return false;

        case State::READ_PAYLOAD:
            payload_[payloadPos_++] = byte;
            if (payloadPos_ >= expectedLen_) {
                state_ = State::READ_CRC_0;
            }
            return false;

        case State::READ_CRC_0:
            crcLow_ = byte;
            state_ = State::READ_CRC_1;
            return false;

        case State::READ_CRC_1: {
            const uint16_t rxCrc = static_cast<uint16_t>(crcLow_) |
                                   (static_cast<uint16_t>(byte) << 8);
            uint16_t calc = crc16Ccitt(header_, 5, 0xFFFF);
            if (expectedLen_ > 0) {
                calc = crc16Ccitt(payload_, expectedLen_, calc);
            }

            state_ = State::WAIT_MAGIC_0;
            if (rxCrc != calc) {
                crcErrors_++;
                return false;
            }

            outFrame.type = header_[0];
            outFrame.seq = readU16LE(&header_[1]);
            outFrame.len = expectedLen_;
            outFrame.payload = (expectedLen_ > 0) ? payload_ : nullptr;
            return true;
        }
    }
    reset();
    return false;
}

} // namespace proto
