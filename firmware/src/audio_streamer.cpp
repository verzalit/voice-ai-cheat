#include "audio_streamer.h"
#include "pins.h"
#include <driver/i2s_std.h>
#include <math.h>
#include <string.h>

namespace {

// Standard IMA-ADPCM step size table (89 entries)
const int16_t kStepTable[89] = {
    7, 8, 9, 10, 11, 12, 13, 14, 16, 17,
    19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
    50, 55, 60, 66, 73, 80, 88, 97, 107, 118,
    130, 143, 157, 173, 190, 209, 230, 253, 279, 307,
    337, 371, 408, 449, 494, 544, 598, 658, 724, 796,
    876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
    2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358,
    5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
    15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767
};

// Standard IMA-ADPCM index adjustment table (16 entries)
const int8_t kIndexTable[16] = {
    -1, -1, -1, -1, 2, 4, 6, 8,
    -1, -1, -1, -1, 2, 4, 6, 8
};

int32_t clampI32(int32_t v, int32_t lo, int32_t hi) {
    if (v < lo) return lo;
    if (v > hi) return hi;
    return v;
}

uint8_t encodeAdpcmNibble(int16_t sample, int32_t& predictor, int8_t& stepIndex) {
    int32_t diff = static_cast<int32_t>(sample) - predictor;
    uint8_t nibble = 0;
    if (diff < 0) {
        nibble = 8;
        diff = -diff;
    }

    int32_t step = kStepTable[stepIndex];
    int32_t vpdiff = step >> 3;

    if (diff >= step) {
        nibble |= 4;
        diff -= step;
        vpdiff += step;
    }
    step >>= 1;
    if (diff >= step) {
        nibble |= 2;
        diff -= step;
        vpdiff += step;
    }
    step >>= 1;
    if (diff >= step) {
        nibble |= 1;
        vpdiff += step;
    }

    if (nibble & 8) {
        predictor -= vpdiff;
    } else {
        predictor += vpdiff;
    }
    predictor = clampI32(predictor, -32768, 32767);

    int32_t nextIdx = static_cast<int32_t>(stepIndex) + kIndexTable[nibble];
    stepIndex = static_cast<int8_t>(clampI32(nextIdx, 0, 88));
    return nibble;
}

} // namespace

AudioStreamer::AudioStreamer(ITransport& transport)
    : transport_(transport) {}

AudioStreamer::~AudioStreamer() {
    if (captureTask_ != nullptr) {
        vTaskDelete(captureTask_);
        captureTask_ = nullptr;
    }
    if (chunkQueue_ != nullptr) {
        vQueueDelete(chunkQueue_);
        chunkQueue_ = nullptr;
    }
}

bool AudioStreamer::initI2s() {
    i2s_chan_handle_t chan = nullptr;
    i2s_chan_config_t chan_cfg = I2S_CHANNEL_DEFAULT_CONFIG(I2S_NUM_0, I2S_ROLE_MASTER);
    chan_cfg.dma_desc_num = 6;
    chan_cfg.dma_frame_num = 256;

    if (i2s_new_channel(&chan_cfg, nullptr, &chan) != ESP_OK) {
        return false;
    }

    i2s_std_config_t std_cfg = {
        .clk_cfg = I2S_STD_CLK_DEFAULT_CONFIG(proto::AUDIO_SAMPLE_RATE),
        .slot_cfg = I2S_STD_PHILIPS_SLOT_DEFAULT_CONFIG(I2S_DATA_BIT_WIDTH_32BIT, I2S_SLOT_MODE_MONO),
        .gpio_cfg = {
            .mclk = I2S_GPIO_UNUSED,
            .bclk = static_cast<gpio_num_t>(I2S_SCK),
            .ws = static_cast<gpio_num_t>(I2S_WS),
            .dout = I2S_GPIO_UNUSED,
            .din = static_cast<gpio_num_t>(I2S_SD),
            .invert_flags = {
                .mclk_inv = false,
                .bclk_inv = false,
                .ws_inv = false,
            },
        },
    };
    // INMP441 with L/R tied to GND outputs on Left channel
    std_cfg.slot_cfg.slot_mask = I2S_STD_SLOT_LEFT;

    if (i2s_channel_init_std_mode(chan, &std_cfg) != ESP_OK) {
        return false;
    }
    if (i2s_channel_enable(chan) != ESP_OK) {
        return false;
    }
    rxChan_ = chan;
    return true;
}

bool AudioStreamer::begin() {
    i2sOk_ = initI2s();
    chunkQueue_ = xQueueCreate(kChunkQueueDepth, sizeof(AdpcmChunk));
    if (!chunkQueue_) {
        Serial.println("[AUDIO] Failed to create chunk queue");
        return false;
    }

    BaseType_t ok = xTaskCreatePinnedToCore(
        captureTaskEntry,
        "audio_cap",
        4096,
        this,
        5,
        &captureTask_,
        1
    );
    if (ok != pdPASS) {
        Serial.println("[AUDIO] Failed to start capture task");
        return false;
    }

    Serial.printf("[AUDIO] I2S=%s sampleRate=%lu block=%u AGC=%.1f..%.1fx targetRMS=%.0f\n",
                  i2sOk_ ? "OK" : "ERR",
                  static_cast<unsigned long>(proto::AUDIO_SAMPLE_RATE),
                  proto::AUDIO_BLOCK_SAMPLES,
                  kAgcMinGain,
                  kAgcMaxGain,
                  kAgcTargetRms);
    return i2sOk_;
}

bool AudioStreamer::startRecording() {
    if (!i2sOk_ || recording_) return false;

    xQueueReset(chunkQueue_);
    adpcmStepIndex_ = 0; // Reset once per recording; carried continuously between chunks
    agcGain_ = kAgcSilenceGain;
    agcEnv_ = 0.0f;
    chunksSent_ = 0;
    bytesSent_ = 0;
    droppedChunks_ = 0;
    lastDurationMs_ = 0;
    recStartMs_ = millis();
    stopRequested_ = false;
    cancelRequested_ = false;
    recording_ = true;

    uint8_t startPayload[7];
    const size_t len = proto::encodeAudioStart(
        proto::AUDIO_SAMPLE_RATE,
        proto::AUDIO_CODEC_IMA_ADPCM,
        proto::AUDIO_BLOCK_SAMPLES,
        startPayload
    );
    transport_.sendFrame(proto::PacketType::AUDIO_START, startPayload, static_cast<uint16_t>(len));

    Serial.println("[AUDIO] Recording STARTED");
    return true;
}

void AudioStreamer::stopRecording(bool cancelled) {
    if (!recording_) return;
    cancelRequested_ = cancelled;
    stopRequested_ = true;
}

uint32_t AudioStreamer::getRecordingDurationMs() const {
    if (recording_) {
        return millis() - recStartMs_;
    }
    return lastDurationMs_;
}

int16_t AudioStreamer::processSample(int32_t rawWord) {
    // INMP441 sends 24-bit signed audio aligned in MSB of 32-bit word
    const int32_t s24 = rawWord >> 8;
    const float raw16 = static_cast<float>(s24) / 256.0f;

    // 1) 1st-order DC blocker (~80 Hz high-pass) BEFORE gain so DC bias is never boosted
    const float hp = raw16 - dcPrevX_ + kDcBlockR * dcPrevY_;
    dcPrevX_ = raw16;
    dcPrevY_ = hp;

    // 2) Envelope tracker + fast-attack / smooth-release soft AGC
    const float absVal = fabsf(hp);
    const float envCoef = (absVal > agcEnv_) ? 0.02f : 0.0005f;
    agcEnv_ += envCoef * (absVal - agcEnv_);

    float desiredGain = kAgcSilenceGain;
    const float noiseFloor = (sensitivity_ == proto::MicSensitivity::WHISPER)
        ? kAgcNoiseFloorWhisper
        : kAgcNoiseFloorNormal;
    if (agcEnv_ > noiseFloor) {
        desiredGain = kAgcTargetRms / agcEnv_;
    }
    if (desiredGain < kAgcMinGain) desiredGain = kAgcMinGain;
    if (desiredGain > kAgcMaxGain) desiredGain = kAgcMaxGain;

    // Fast drop on loud peaks / silence gate, smooth rise on quiet whisper
    const float gainCoef = (desiredGain < agcGain_) ? 0.015f : 0.0008f;
    agcGain_ += gainCoef * (desiredGain - agcGain_);

    // 3) Soft limiter (tanh saturation) prevents hard int16 clipping & dropouts
    const float amplified = hp * agcGain_;
    const float limited = 32767.0f * tanhf(amplified / 32767.0f);
    const int32_t out = static_cast<int32_t>(lrintf(limited));
    return static_cast<int16_t>(clampI32(out, -32768, 32767));
}

void AudioStreamer::encodeBlock(const int16_t* pcm, size_t count, AdpcmChunk& outChunk) {
    // Self-synchronizing block header: initial predictor + step_index + reserved
    int32_t predictor = pcm[0];
    if (adpcmStepIndex_ < 0) adpcmStepIndex_ = 0;
    if (adpcmStepIndex_ > 88) adpcmStepIndex_ = 88;

    proto::writeI16LE(&outChunk.data[0], static_cast<int16_t>(predictor));
    outChunk.data[2] = static_cast<uint8_t>(adpcmStepIndex_);
    outChunk.data[3] = 0;

    size_t bytePos = proto::AUDIO_ADPCM_HEADER_SIZE;
    const size_t pairCount = (count - 1) / 2;
    for (size_t i = 0; i < pairCount; ++i) {
        const uint8_t lo = encodeAdpcmNibble(pcm[1 + i * 2], predictor, adpcmStepIndex_);
        const uint8_t hi = encodeAdpcmNibble(pcm[2 + i * 2], predictor, adpcmStepIndex_);
        outChunk.data[bytePos++] = static_cast<uint8_t>((lo & 0x0F) | ((hi & 0x0F) << 4));
    }
    outChunk.len = static_cast<uint16_t>(bytePos);
}

void AudioStreamer::drainChunkQueue(bool flushAll) {
    if (!chunkQueue_) return;
    AdpcmChunk chunk;
    int budget = flushAll ? kChunkQueueDepth : 4;
    while (budget-- > 0 && xQueueReceive(chunkQueue_, &chunk, 0) == pdTRUE) {
        if (transport_.sendFrame(proto::PacketType::AUDIO_CHUNK, chunk.data, chunk.len)) {
            chunksSent_ = chunksSent_ + 1;
            bytesSent_ = bytesSent_ + chunk.len;
        } else {
            droppedChunks_ = droppedChunks_ + 1;
        }
    }
}

void AudioStreamer::poll() {
    drainChunkQueue(false);

    if (stopRequested_) {
        const bool cancelled = cancelRequested_;
        recording_ = false;
        stopRequested_ = false;
        cancelRequested_ = false;

        if (!cancelled) {
            drainChunkQueue(true);
        } else {
            xQueueReset(chunkQueue_);
        }

        lastDurationMs_ = millis() - recStartMs_;

        uint8_t stopPayload[17];
        const size_t len = proto::encodeAudioStop(
            chunksSent_,
            bytesSent_,
            lastDurationMs_,
            droppedChunks_,
            cancelled,
            stopPayload
        );
        transport_.sendFrame(proto::PacketType::AUDIO_STOP, stopPayload, static_cast<uint16_t>(len));

        Serial.printf("[AUDIO] Recording %s | chunks=%lu bytes=%lu dur=%lums dropped=%lu\n",
                      cancelled ? "CANCELLED" : "STOPPED",
                      static_cast<unsigned long>(chunksSent_),
                      static_cast<unsigned long>(bytesSent_),
                      static_cast<unsigned long>(lastDurationMs_),
                      static_cast<unsigned long>(droppedChunks_));
    }
}

void AudioStreamer::captureTaskEntry(void* arg) {
    static_cast<AudioStreamer*>(arg)->captureTaskLoop();
}

void AudioStreamer::captureTaskLoop() {
    static int32_t rawBuf[256];
    static int16_t blockBuf[proto::AUDIO_BLOCK_SAMPLES];
    size_t blockPos = 0;

    while (true) {
        if (!i2sOk_ || rxChan_ == nullptr) {
            vTaskDelay(pdMS_TO_TICKS(50));
            continue;
        }

        size_t bytesRead = 0;
        esp_err_t err = i2s_channel_read(
            static_cast<i2s_chan_handle_t>(rxChan_),
            rawBuf,
            sizeof(rawBuf),
            &bytesRead,
            pdMS_TO_TICKS(20)
        );
        if (err != ESP_OK || bytesRead == 0) {
            continue;
        }

        const size_t count = bytesRead / sizeof(int32_t);
        double sumSq = 0.0;
        for (size_t i = 0; i < count; ++i) {
            const int16_t s16 = processSample(rawBuf[i]);
            const double norm = static_cast<double>(s16) / 32768.0;
            sumSq += norm * norm;

            if (recording_ && !stopRequested_) {
                blockBuf[blockPos++] = s16;
                if (blockPos >= proto::AUDIO_BLOCK_SAMPLES) {
                    AdpcmChunk chunk;
                    encodeBlock(blockBuf, proto::AUDIO_BLOCK_SAMPLES, chunk);
                    if (xQueueSend(chunkQueue_, &chunk, 0) != pdTRUE) {
                        droppedChunks_ = droppedChunks_ + 1;
                    }
                    blockPos = 0;
                }
            } else {
                blockPos = 0;
            }
        }

        currentRms_ = static_cast<float>(sqrt(sumSq / static_cast<double>(count))) * 1000.0f;
    }
}
