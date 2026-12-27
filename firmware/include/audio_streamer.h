#pragma once

#include <Arduino.h>
#include <stdint.h>
#include <freertos/FreeRTOS.h>
#include <freertos/task.h>
#include "transport.h"
#include "protocol.h"

class AudioStreamer {
public:
    explicit AudioStreamer(ITransport& transport);
    ~AudioStreamer();

    // Initialize INMP441 I2S driver (16kHz, 32-bit, left slot), 512 KB PSRAM ring buffer, and capture task
    bool begin();

    // Start/stop streaming audio blocks over ITransport
    bool startRecording(bool continueChat = false, uint32_t chatId = 0);
    void stopRecording(bool cancelled = false);
    bool isRecording() const { return recording_; }
    bool isFlushing() const { return flushing_; }
    uint32_t getSessionId() const { return sessionId_; }
    bool isContinueChat() const { return activeContinueChat_; }
    uint32_t getActiveChatId() const { return activeChatId_; }

    // Drain PSRAM ring buffer and transmit over ITransport (call from main loop)
    void poll();

    void setMicSensitivity(proto::MicSensitivity sens) { sensitivity_ = sens; }
    proto::MicSensitivity getMicSensitivity() const { return sensitivity_; }

    void setAudioCodec(uint8_t codec) {
        configuredCodec_ = (codec == proto::AUDIO_CODEC_IMA_ADPCM)
            ? proto::AUDIO_CODEC_IMA_ADPCM
            : proto::AUDIO_CODEC_RAW_PCM_16;
    }
    uint8_t getAudioCodec() const { return configuredCodec_; }

    void setAudioTxMode(uint8_t mode) {
        configuredTxMode_ = (mode == proto::AUDIO_TX_LIVE_STREAM)
            ? proto::AUDIO_TX_LIVE_STREAM
            : proto::AUDIO_TX_AFTER_STOP;
    }
    uint8_t getAudioTxMode() const { return configuredTxMode_; }

    // Live telemetry
    bool isI2sOk() const { return i2sOk_; }
    bool isUsingPsram() const { return usingPsram_; }
    size_t getRingCapacityBytes() const { return ringCapBytes_; }
    size_t getRingUsedBytes() const;
    float getMicRms() const { return currentRms_; }
    uint32_t getChunksSent() const { return chunksSent_; }
    uint32_t getBytesSent() const { return bytesSent_; }
    uint32_t getDroppedChunks() const { return droppedChunks_; }
    uint32_t getRecordingDurationMs() const;

private:
    static constexpr size_t kPsramRingBytes   = 512U * 1024U; // 16.38s @ 16kHz 16-bit mono
    static constexpr size_t kFallbackSramBytes = 16U * 1024U; // Fallback if PSRAM missing
    static constexpr uint32_t kMinTxIntervalMs = 10;          // 1 frame / >=10ms (no TX mbuf overflow)
    static constexpr float kDcBlockR          = 0.969f;       // ~80 Hz high-pass at 16 kHz
    static constexpr float kRawToPcmDiv       = 32.0f;        // Exact s24 >> 5 == rawWord >> 13 (2x louder than V1)
    static constexpr float kLimiterKnee       = 28000.0f;     // 100% linear inside [-28000, +28000]
    static constexpr float kLimiterMax        = 32760.0f;

    static void captureTaskEntry(void* arg);
    void captureTaskLoop();
    bool initI2s();
    int16_t processSample(int32_t rawWord);

    size_t ringAvailable() const;
    size_t ringFree() const;
    size_t ringWrite(const uint8_t* src, size_t len);
    size_t ringPeek(uint8_t* dst, size_t len) const;
    void ringAdvanceTail(size_t len);
    void ringReset();

    size_t encodeAdpcmBlock(const int16_t* pcm, size_t count, uint8_t* outBuf);
    void sendAudioStartFrame();
    void drainRing(bool flushTail);
    void finalizeStop(bool cancelled);

    ITransport& transport_;
    bool i2sOk_ = false;
    bool usingPsram_ = false;

    // Power-of-2 lock-free SPSC ring buffer (byte stream)
    uint8_t* ringBuf_ = nullptr;
    size_t ringCapBytes_ = 0;
    size_t ringMask_ = 0;
    size_t ringHead_ = 0;
    size_t ringTail_ = 0;

    volatile bool recording_ = false;
    volatile bool captureActive_ = false;
    volatile bool stopRequested_ = false;
    volatile bool cancelRequested_ = false;
    volatile bool flushing_ = false;
    volatile uint8_t discardReads_ = 0; // Discard first 4 DMA reads on startRecording (V1 clean start)
    bool startFrameSent_ = false;
    uint32_t flushStartMs_ = 0;
    uint32_t lastTxFailMs_ = 0;
    uint32_t lastTxOkMs_ = 0;

    uint32_t sessionId_ = 0;
    bool activeContinueChat_ = false;
    uint32_t activeChatId_ = 0;
    volatile uint8_t configuredCodec_ = proto::AUDIO_CODEC_RAW_PCM_16;
    uint8_t activeCodec_ = proto::AUDIO_CODEC_RAW_PCM_16;
    volatile uint8_t configuredTxMode_ = proto::AUDIO_TX_AFTER_STOP;
    uint8_t activeTxMode_ = proto::AUDIO_TX_AFTER_STOP;

    void* rxChan_ = nullptr; // i2s_chan_handle_t
    TaskHandle_t captureTask_ = nullptr;

    volatile proto::MicSensitivity sensitivity_ = proto::MicSensitivity::WHISPER;
    // DC-blocker state in float directly on 24-bit integer samples (zero AGC / zero noise gate)
    float dcPrevX_ = 0.0f;
    float dcPrevY_ = 0.0f;

    // IMA-ADPCM state (used only when activeCodec_ == AUDIO_CODEC_IMA_ADPCM)
    int8_t adpcmStepIndex_ = 0;

    // Counters
    volatile float currentRms_ = 0.0f;
    volatile uint32_t recStartMs_ = 0;
    volatile uint32_t chunksSent_ = 0;
    volatile uint32_t bytesSent_ = 0;
    volatile uint32_t droppedChunks_ = 0;
    volatile uint32_t lastDurationMs_ = 0;
};
