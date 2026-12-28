#pragma once

#include <stddef.h>
#include <stdint.h>

// Unified binary protocol v0.12 (shared/protocol.md)
// Frame layout (Little-Endian):
//   [MAGIC: 2B = 0xAA 0x55][TYPE: 1B][SEQ: 2B LE][LEN: 2B LE][PAYLOAD: LEN B][CRC16-CCITT: 2B LE]

namespace proto {

constexpr uint8_t MAGIC_0 = 0xAA;
constexpr uint8_t MAGIC_1 = 0x55;
constexpr size_t HEADER_SIZE = 7;
constexpr size_t CRC_SIZE = 2;
constexpr size_t OVERHEAD_SIZE = HEADER_SIZE + CRC_SIZE;
constexpr size_t MAX_PAYLOAD_SIZE = 1500; // Fits RLE 1-bit XBM formulas, plots & history index
constexpr size_t MAX_FRAME_SIZE = OVERHEAD_SIZE + MAX_PAYLOAD_SIZE;

// Audio defaults
constexpr uint32_t AUDIO_SAMPLE_RATE = 16000;
constexpr uint8_t AUDIO_CODEC_RAW_PCM_16 = 0;
constexpr uint8_t AUDIO_CODEC_IMA_ADPCM  = 1;
constexpr uint16_t AUDIO_PCM_BLOCK_SAMPLES = 240; // 240 * 2 = 480B (fits in 1 BLE packet @ MTU 517, 15ms)
constexpr size_t AUDIO_PCM_CHUNK_BYTES = AUDIO_PCM_BLOCK_SAMPLES * sizeof(int16_t);
constexpr uint16_t AUDIO_BLOCK_SAMPLES = 481; // ADPCM: 1 predictor + 480 nibbles (240B) = 30.06ms
constexpr size_t AUDIO_ADPCM_HEADER_SIZE = 4;
constexpr size_t AUDIO_ADPCM_DATA_BYTES = (AUDIO_BLOCK_SAMPLES - 1) / 2;
constexpr size_t AUDIO_CHUNK_PAYLOAD_SIZE = AUDIO_ADPCM_HEADER_SIZE + AUDIO_ADPCM_DATA_BYTES;
constexpr size_t AUDIO_MAX_CHUNK_BYTES = AUDIO_PCM_CHUNK_BYTES; // 480B >= 244B

// AUDIO_START flags (v0.10)
constexpr uint8_t AUDIO_FLAG_CONTINUE_CHAT = 0x01;

// TEXT_QUERY_SEND flags (v0.11)
constexpr uint8_t TEXT_QUERY_FLAG_CONTINUE_CHAT = 0x01;
constexpr uint8_t TEXT_QUERY_FLAG_FROM_PREVIEW  = 0x02;
constexpr size_t TEXT_QUERY_MAX_BYTES = 256;
constexpr size_t KEYBOARD_CONFIG_MAX_BYTES = 1450;

// UiLayoutConfig v3 menu items (0..9)
constexpr uint8_t UI_MENU_ITEM_COUNT = 10;
constexpr uint16_t UI_MENU_DEFAULT_MASK = 0x03FF;

// LittleFS cache limit bounds (KB)
constexpr uint16_t CACHE_LIMIT_MIN_KB = 64;
constexpr uint16_t CACHE_LIMIT_MAX_KB = 2048;
constexpr uint16_t CACHE_LIMIT_DEFAULT_KB = 512;

constexpr uint16_t ID_NONE = 0xFFFF;

enum class PacketType : uint8_t {
    AUDIO_START           = 0x01,
    AUDIO_CHUNK           = 0x02,
    AUDIO_STOP            = 0x03,
    AUDIO_CANCEL          = 0x04,
    CONFIG_SET            = 0x10,
    CONFIG_GET            = 0x11,
    CONFIG_STATE          = 0x12,
    CONTEXT_SYNC          = 0x13,
    CONTEXT_SELECT        = 0x14,
    SUBPROMPT_VOICE_START = 0x15,
    TIME_SYNC             = 0x16,
    UI_LAYOUT_SET         = 0x17,
    UI_LAYOUT_GET         = 0x18,
    UI_LAYOUT_STATE       = 0x19,
    DISPLAY_TEXT          = 0x20,
    PROMPT_PREVIEW        = 0x21,
    PROMPT_CONFIRM        = 0x22,
    STREAM_START          = 0x23,
    STREAM_TEXT_CHUNK     = 0x24,
    STREAM_BITMAP_RLE     = 0x25,
    STREAM_END            = 0x26,
    TEXT_QUERY_SEND       = 0x27,
    TELEMETRY             = 0x30,
    HISTORY_INDEX_SYNC    = 0x40,
    HISTORY_LOAD_REQ      = 0x41,
    CHAT_PIN_SET          = 0x42,
    CACHE_LIMIT_SET       = 0x43,
    NOTE_UPSERT           = 0x44,
    NOTE_DELETE           = 0x45,
    KEYBOARD_CONFIG_SET   = 0x46,
    KEYBOARD_CONFIG_GET   = 0x47,
    KEYBOARD_CONFIG_STATE = 0x48,
};

enum class RecordMode : uint8_t {
    TOGGLE = 0,
    HOLD   = 1,
};

enum class QueryMode : uint8_t {
    TURBO          = 0,
    VERIFY         = 1,
    VERIFY_AUTO_2S = 2,
};

enum class DeviceState : uint8_t {
    IDLE         = 0,
    RECORDING    = 1,
    SHOWING_FEED = 2,
    PREVIEW      = 3,
    MENU         = 4,
};

enum class MicSensitivity : uint8_t {
    WHISPER = 0, // Lower noise floor (~110) for very quiet whisper
    NORMAL  = 1, // Higher noise floor (~220) for normal speech
};

constexpr uint8_t AUDIO_TX_AFTER_STOP  = 0; // Default: RF-silent capture into PSRAM, upload after stop
constexpr uint8_t AUDIO_TX_LIVE_STREAM = 1; // Optional: stream during recording

constexpr uint8_t WORD_WRAP_BY_WORD       = 0; // Default: standard wrap by whole word
constexpr uint8_t WORD_WRAP_COMPACT_BREAK = 1; // Compact: fill row tightly without '-'

struct DeviceConfig {
    uint8_t recordMode = static_cast<uint8_t>(RecordMode::TOGGLE);
    uint16_t pressDebounceMs = 25;
    uint16_t releaseDebounceMs = 90;
    uint16_t longPressMs = 550;
    uint8_t oledContrast = 180;
    uint8_t queryMode = static_cast<uint8_t>(QueryMode::TURBO);
    uint8_t micSensitivity = static_cast<uint8_t>(MicSensitivity::WHISPER);
    uint8_t audioCodec = AUDIO_CODEC_RAW_PCM_16; // Default: lossless 16-bit PCM
    uint8_t audioTxMode = AUDIO_TX_AFTER_STOP;   // Default: RF-silent AFTER_STOP
    uint8_t scrollLines = 2;                     // 1..5 lines, 6 = Page (55 px)
    uint8_t wordWrapMode = WORD_WRAP_BY_WORD;    // 0 = BY_WORD, 1 = COMPACT_BREAK
};

// Stage 3.3 (v0.11): 21-byte customizable OLED UI layout (v3, backward compatible with 16B v1 and 20B v2)
// Menu IDs: 0=Subject, 1=Subprompt, 2=History, 3=Pin, 4=Notes, 5=+VoiceSubprompt, 6=Mode, 7=Brightness, 8=Status, 9=Keyboard
struct UiLayoutConfig {
    uint8_t version = 3;
    uint8_t idleClockStyle = 1;    // 0=HIDDEN, 1=LARGE_CENTER, 2=COMPACT_TOP
    uint8_t signalStyle = 1;       // 0=HIDDEN, 1=ICON_BARS, 2=ICON_PLUS_DBM
    uint8_t batteryStyle = 1;      // 0=HIDDEN, 1=ICON_ONLY, 2=ICON_PLUS_PCT, 3=ICON_PLUS_VOLTS
    uint8_t showContextOnIdle = 1; // 0=OFF, 1=ON
    uint8_t waitingMiniClock = 1;  // 0=OFF, 1=ON
    uint8_t bossMode = 0;          // 0=BLACK_SCREEN, 1=CLOCK_DISGUISE
    uint16_t menuVisibleMask = UI_MENU_DEFAULT_MASK; // bits 0..9
    uint8_t menuOrder[UI_MENU_ITEM_COUNT] = {0, 1, 9, 2, 3, 4, 5, 6, 7, 8};
    uint8_t flags = 0;             // bit0 = show tiny IDLE bottom hint (only when subprompt empty)
    uint8_t reserved = 0;
};

struct ParsedFrame {
    uint8_t type = 0;
    uint16_t seq = 0;
    uint16_t len = 0;
    const uint8_t* payload = nullptr;
};

inline void writeU16LE(uint8_t* dst, uint16_t v) {
    dst[0] = static_cast<uint8_t>(v & 0xFF);
    dst[1] = static_cast<uint8_t>((v >> 8) & 0xFF);
}

inline void writeI16LE(uint8_t* dst, int16_t v) {
    writeU16LE(dst, static_cast<uint16_t>(v));
}

inline void writeU32LE(uint8_t* dst, uint32_t v) {
    dst[0] = static_cast<uint8_t>(v & 0xFF);
    dst[1] = static_cast<uint8_t>((v >> 8) & 0xFF);
    dst[2] = static_cast<uint8_t>((v >> 16) & 0xFF);
    dst[3] = static_cast<uint8_t>((v >> 24) & 0xFF);
}

inline uint16_t readU16LE(const uint8_t* src) {
    return static_cast<uint16_t>(src[0]) | (static_cast<uint16_t>(src[1]) << 8);
}

inline uint32_t readU32LE(const uint8_t* src) {
    return static_cast<uint32_t>(src[0]) |
           (static_cast<uint32_t>(src[1]) << 8) |
           (static_cast<uint32_t>(src[2]) << 16) |
           (static_cast<uint32_t>(src[3]) << 24);
}

uint16_t crc16Ccitt(const uint8_t* data, size_t len, uint16_t init = 0xFFFF);

size_t buildFrame(PacketType type, uint16_t seq, const uint8_t* payload, uint16_t len,
                  uint8_t* outBuf, size_t outCap);

size_t encodeAudioStart(uint32_t sampleRate, uint8_t codec, uint16_t blockSamples,
                        uint32_t sessionId, uint8_t flags, uint32_t chatId, uint8_t out[16]);
size_t encodeAudioStop(uint32_t totalChunks, uint32_t totalBytes, uint32_t durationMs,
                       uint32_t droppedChunks, bool cancelled, uint32_t sessionId, uint8_t out[21]);
size_t encodeConfigState(const DeviceConfig& cfg, uint8_t out[14]);
bool decodeConfigSet(const uint8_t* payload, size_t len, DeviceConfig& outCfg);
size_t encodeContextSelect(uint16_t subjectId, uint16_t subpromptId, uint8_t out[4]);
size_t encodeSubpromptVoiceStart(uint16_t subjectId, uint8_t out[2]);
size_t encodeTelemetry(uint32_t uptimeS, uint32_t psramFreeKb, int8_t rssiDbm,
                       DeviceState state, uint16_t batMv, uint8_t batPct, uint8_t out[13]);
bool decodeTimeSync(const uint8_t* payload, size_t len, uint32_t& outUtcSec, int16_t& outTzOffsetMin);
void sanitizeUiLayout(UiLayoutConfig& cfg);
size_t encodeUiLayoutState(const UiLayoutConfig& cfg, uint8_t out[21]);
bool decodeUiLayoutSet(const uint8_t* payload, size_t len, UiLayoutConfig& outCfg);

// Stage 3.3 (v0.11): Text query from OLED keyboard
size_t encodeTextQuerySend(uint8_t flags, uint32_t chatId, const char* utf8Text, uint8_t* outBuf, size_t outCap);

// Stage 3.2 (v0.10): History, pin & cache limit codecs
size_t encodeHistoryLoadReq(uint32_t chatId, uint8_t out[4]);
size_t encodeChatPinSet(uint32_t chatId, bool pinned, uint8_t out[5]);
bool decodeChatPinSet(const uint8_t* payload, size_t len, uint32_t& outChatId, bool& outPinned);
bool decodeCacheLimitSet(const uint8_t* payload, size_t len, uint16_t& outLimitKb);

class FrameParser {
public:
    FrameParser() = default;

    bool feed(uint8_t byte, ParsedFrame& outFrame);
    void reset();

    uint32_t getCrcErrors() const { return crcErrors_; }
    uint32_t getLengthErrors() const { return lengthErrors_; }

private:
    enum class State : uint8_t {
        WAIT_MAGIC_0,
        WAIT_MAGIC_1,
        READ_HEADER,
        READ_PAYLOAD,
        READ_CRC_0,
        READ_CRC_1,
    };

    State state_ = State::WAIT_MAGIC_0;
    uint8_t header_[5] = {};
    uint8_t headerPos_ = 0;
    uint16_t expectedLen_ = 0;
    uint16_t payloadPos_ = 0;
    uint8_t payload_[MAX_PAYLOAD_SIZE] = {};
    uint8_t crcLow_ = 0;
    uint32_t crcErrors_ = 0;
    uint32_t lengthErrors_ = 0;
};

} // namespace proto
