#pragma once

#include <Arduino.h>
#include <stdint.h>
#include <freertos/FreeRTOS.h>
#include <freertos/queue.h>
#include <freertos/task.h>
#include "transport.h"
#include "protocol.h"

class AudioStreamer {
public:
    explicit AudioStreamer(ITransport& transport);
    ~AudioStreamer();

    // Initialize INMP441 I2S driver (16kHz, 32-bit, left slot) and spawn FreeRTOS task
    bool begin();

    // Start/stop streaming audio blocks over ITransport
    bool startRecording();
    void stopRecording(bool cancelled = false);
    bool isRecording() const { return recording_; }

    // Drain queued ADPCM chunks and transmit over ITransport (call from main loop)
    void poll();

    void setMicSensitivity(proto::MicSensitivity sens) { sensitivity_ = sens; }
    proto::MicSensitivity getMicSensitivity() const { return sensitivity_; }

    // Live telemetry
    bool isI2sOk() const { return i2sOk_; }
    float getMicRms() const { return currentRms_; }
    uint32_t getChunksSent() const { return chunksSent_; }
    uint32_t getBytesSent() const { return bytesSent_; }
    uint32_t getDroppedChunks() const { return droppedChunks_; }
    uint32_t getRecordingDurationMs() const;

private:
    struct AdpcmChunk {
        uint16_t len = 0;
        uint8_t data[proto::AUDIO_CHUNK_PAYLOAD_SIZE];
    };

    static constexpr uint8_t kChunkQueueDepth = 20; // ~600ms buffer against BLE/OLED jitter
    static constexpr float kDcBlockR = 0.969f;      // ~80 Hz high-pass at 16 kHz
    static constexpr float kAgcTargetRms = 4200.0f; // Target ~-18 dBFS for crisp whisper & speech
    static constexpr float kAgcMinGain = 0.5f;
    static constexpr float kAgcMaxGain = 14.0f;     // Up to +23 dB boost for whisper
    static constexpr float kAgcNoiseFloorWhisper = 110.0f;
    static constexpr float kAgcNoiseFloorNormal  = 220.0f;
    static constexpr float kAgcSilenceGain = 1.0f;  // Drop gain to 1x in silence (never pump hiss)

    static void captureTaskEntry(void* arg);
    void captureTaskLoop();
    bool initI2s();
    int16_t processSample(int32_t rawWord);
    void encodeBlock(const int16_t* pcm, size_t count, AdpcmChunk& outChunk);
    void drainChunkQueue(bool flushAll);

    ITransport& transport_;
    bool i2sOk_ = false;
    volatile bool recording_ = false;
    volatile bool stopRequested_ = false;
    volatile bool cancelRequested_ = false;

    void* rxChan_ = nullptr; // i2s_chan_handle_t kept opaque in header
    QueueHandle_t chunkQueue_ = nullptr;
    TaskHandle_t captureTask_ = nullptr;

    volatile proto::MicSensitivity sensitivity_ = proto::MicSensitivity::WHISPER;
    // DC-blocker & soft AGC state
    float dcPrevX_ = 0.0f;
    float dcPrevY_ = 0.0f;
    float agcEnv_ = 0.0f;
    float agcGain_ = kAgcSilenceGain;

    // IMA-ADPCM step index carried between blocks (each block also carries predictor+step_index)
    int8_t adpcmStepIndex_ = 0;

    // Counters
    volatile float currentRms_ = 0.0f;
    volatile uint32_t recStartMs_ = 0;
    volatile uint32_t chunksSent_ = 0;
    volatile uint32_t bytesSent_ = 0;
    volatile uint32_t droppedChunks_ = 0;
    volatile uint32_t lastDurationMs_ = 0;
};
