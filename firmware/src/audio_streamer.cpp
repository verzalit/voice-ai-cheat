#include "audio_streamer.h"
#include "pins.h"
#include <driver/gpio.h>
#include <driver/i2s_std.h>
#include <math.h>
#include <string.h>

namespace {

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
    free(ringBuf_);
    ringBuf_ = nullptr;
}

bool AudioStreamer::initI2s() {
    i2s_chan_handle_t chan = nullptr;
    i2s_chan_config_t chan_cfg = I2S_CHANNEL_DEFAULT_CONFIG(I2S_NUM_0, I2S_ROLE_MASTER);
    chan_cfg.dma_desc_num = 16;
    chan_cfg.dma_frame_num = 512;

    if (i2s_new_channel(&chan_cfg, nullptr, &chan) != ESP_OK) {
        return false;
    }

    // Clean MONO left-slot Philips config — never reads floating Hi-Z right slot!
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
    std_cfg.slot_cfg.slot_mask = I2S_STD_SLOT_LEFT;

    if (i2s_channel_init_std_mode(chan, &std_cfg) != ESP_OK) {
        return false;
    }
    // Pull SD down internally so inactive slot doesn't pick up RF/I2C noise
    gpio_set_pull_mode(static_cast<gpio_num_t>(I2S_SD), GPIO_PULLDOWN_ONLY);
    if (i2s_channel_enable(chan) != ESP_OK) {
        return false;
    }
    rxChan_ = chan;
    return true;
}

bool AudioStreamer::begin() {
    i2sOk_ = initI2s();

    ringBuf_ = static_cast<uint8_t*>(ps_malloc(kPsramRingBytes));
    if (ringBuf_ != nullptr) {
        ringCapBytes_ = kPsramRingBytes;
        usingPsram_ = true;
    } else {
        ringBuf_ = static_cast<uint8_t*>(malloc(kFallbackSramBytes));
        if (ringBuf_ != nullptr) {
            ringCapBytes_ = kFallbackSramBytes;
            usingPsram_ = false;
        }
    }
    if (!ringBuf_ || ringCapBytes_ == 0) {
        Serial.println("[AUDIO] Failed to allocate TX ring buffer");
        return false;
    }
    ringMask_ = ringCapBytes_ - 1;
    ringReset();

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

    Serial.printf("[AUDIO] I2S=%s ring=%luKB(%s) rate=%lu LINEAR(raw>>13) knee=%.0f codec=%u\n",
                  i2sOk_ ? "OK" : "ERR",
                  static_cast<unsigned long>(ringCapBytes_ / 1024),
                  usingPsram_ ? "PSRAM" : "SRAM",
                  static_cast<unsigned long>(proto::AUDIO_SAMPLE_RATE),
                  kLimiterKnee,
                  static_cast<unsigned>(configuredCodec_));
    return i2sOk_;
}

size_t AudioStreamer::ringAvailable() const {
    const size_t head = __atomic_load_n(&ringHead_, __ATOMIC_ACQUIRE);
    const size_t tail = __atomic_load_n(&ringTail_, __ATOMIC_RELAXED);
    return (head - tail) & ringMask_;
}

size_t AudioStreamer::ringFree() const {
    const size_t head = __atomic_load_n(&ringHead_, __ATOMIC_RELAXED);
    const size_t tail = __atomic_load_n(&ringTail_, __ATOMIC_ACQUIRE);
    const size_t used = (head - tail) & ringMask_;
    return (ringCapBytes_ - 1) - used;
}

size_t AudioStreamer::getRingUsedBytes() const {
    return ringAvailable();
}

void AudioStreamer::ringReset() {
    __atomic_store_n(&ringHead_, 0, __ATOMIC_RELEASE);
    __atomic_store_n(&ringTail_, 0, __ATOMIC_RELEASE);
}

size_t AudioStreamer::ringWrite(const uint8_t* src, size_t len) {
    const size_t avail = ringFree();
    if (len > avail) return 0; // Never write partial samples/blocks
    size_t head = __atomic_load_n(&ringHead_, __ATOMIC_RELAXED);
    const size_t first = ((ringCapBytes_ - head) < len) ? (ringCapBytes_ - head) : len;
    memcpy(&ringBuf_[head], src, first);
    if (len > first) {
        memcpy(&ringBuf_[0], src + first, len - first);
    }
    head = (head + len) & ringMask_;
    __atomic_store_n(&ringHead_, head, __ATOMIC_RELEASE);
    return len;
}

size_t AudioStreamer::ringPeek(uint8_t* dst, size_t len) const {
    const size_t avail = ringAvailable();
    const size_t toRead = (len < avail) ? len : avail;
    if (toRead == 0) return 0;
    const size_t tail = __atomic_load_n(&ringTail_, __ATOMIC_RELAXED);
    const size_t first = ((ringCapBytes_ - tail) < toRead) ? (ringCapBytes_ - tail) : toRead;
    memcpy(dst, &ringBuf_[tail], first);
    if (toRead > first) {
        memcpy(dst + first, &ringBuf_[0], toRead - first);
    }
    return toRead;
}

void AudioStreamer::ringAdvanceTail(size_t len) {
    size_t tail = __atomic_load_n(&ringTail_, __ATOMIC_RELAXED);
    tail = (tail + len) & ringMask_;
    __atomic_store_n(&ringTail_, tail, __ATOMIC_RELEASE);
}

void AudioStreamer::sendAudioStartFrame() {
    if (startFrameSent_) return;
    const uint16_t blockSamples = (activeCodec_ == proto::AUDIO_CODEC_IMA_ADPCM)
        ? proto::AUDIO_BLOCK_SAMPLES
        : proto::AUDIO_PCM_BLOCK_SAMPLES;
    const uint8_t flags = activeContinueChat_ ? proto::AUDIO_FLAG_CONTINUE_CHAT : 0;
    const uint32_t chatId = activeContinueChat_ ? activeChatId_ : 0;
    uint8_t startPayload[16];
    const size_t len = proto::encodeAudioStart(
        proto::AUDIO_SAMPLE_RATE,
        activeCodec_,
        blockSamples,
        sessionId_,
        flags,
        chatId,
        startPayload
    );
    if (transport_.sendFrame(proto::PacketType::AUDIO_START, startPayload, static_cast<uint16_t>(len))) {
        startFrameSent_ = true;
        Serial.printf("[AUDIO] TX AUDIO_START sid=%lu codec=%u block=%u cont=%u chat=%lu\n",
                      static_cast<unsigned long>(sessionId_),
                      static_cast<unsigned>(activeCodec_),
                      static_cast<unsigned>(blockSamples),
                      static_cast<unsigned>(flags & proto::AUDIO_FLAG_CONTINUE_CHAT),
                      static_cast<unsigned long>(chatId));
    }
}

bool AudioStreamer::startRecording(bool continueChat, uint32_t chatId) {
    if (!i2sOk_ || recording_) return false;

    // If a previous recording was still flushing tail, finish/abort it cleanly first
    if (flushing_) {
        finalizeStop(false);
    }

    ringReset();
    adpcmStepIndex_ = 0;
    activeCodec_ = configuredCodec_;
    activeTxMode_ = configuredTxMode_;
    activeContinueChat_ = continueChat && (chatId != 0);
    activeChatId_ = activeContinueChat_ ? chatId : 0;
    sessionId_ = sessionId_ + 1;
    if (sessionId_ == 0) sessionId_ = 1;

    chunksSent_ = 0;
    bytesSent_ = 0;
    droppedChunks_ = 0;
    lastDurationMs_ = 0;
    lastTxFailMs_ = 0;
    lastTxOkMs_ = 0;
    discardReads_ = 4; // Discard first 4 DMA reads (startup transient, like V1)
    startFrameSent_ = false;
    recStartMs_ = millis();
    stopRequested_ = false;
    cancelRequested_ = false;
    flushing_ = false;
    recording_ = true;

    // In AFTER_STOP mode (default): keep BLE 100% silent during recording!
    // AUDIO_START will be sent right when upload begins in poll().
    if (activeTxMode_ == proto::AUDIO_TX_LIVE_STREAM) {
        sendAudioStartFrame();
    }

    Serial.printf("[AUDIO] REC START sid=%lu codec=%u txMode=%u cont=%u chat=%lu (mono+pulldown)\n",
                  static_cast<unsigned long>(sessionId_),
                  static_cast<unsigned>(activeCodec_),
                  static_cast<unsigned>(activeTxMode_),
                  activeContinueChat_ ? 1U : 0U,
                  static_cast<unsigned long>(activeChatId_));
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
    // INMP441 outputs 24-bit signed audio aligned in MSB of 32-bit word
    const float s24 = static_cast<float>(rawWord >> 8);

    // 1st-order DC blocker (~80 Hz high-pass at 16 kHz) in float (exact 24-bit mantissa)
    const float hp = s24 - dcPrevX_ + kDcBlockR * dcPrevY_;
    dcPrevX_ = s24;
    dcPrevY_ = hp;

    // Pure linear scaling: s24 / 32 == s24 >> 5 == rawWord >> 13 (2x louder than V1)
    const float scaled = hp / kRawToPcmDiv;

    // Protective soft-limiter ONLY outside ±28000 (100% linear below ±28000)
    float limited = scaled;
    if (scaled > kLimiterKnee) {
        const float headroom = kLimiterMax - kLimiterKnee;
        limited = kLimiterKnee + headroom * tanhf((scaled - kLimiterKnee) / headroom);
    } else if (scaled < -kLimiterKnee) {
        const float headroom = kLimiterMax - kLimiterKnee;
        limited = -kLimiterKnee + headroom * tanhf((scaled + kLimiterKnee) / headroom);
    }

    const int32_t out = static_cast<int32_t>(lrintf(limited));
    return static_cast<int16_t>(clampI32(out, -32768, 32767));
}

size_t AudioStreamer::encodeAdpcmBlock(const int16_t* pcm, size_t count, uint8_t* outBuf) {
    int32_t predictor = pcm[0];
    if (adpcmStepIndex_ < 0) adpcmStepIndex_ = 0;
    if (adpcmStepIndex_ > 88) adpcmStepIndex_ = 88;

    proto::writeI16LE(&outBuf[0], static_cast<int16_t>(predictor));
    outBuf[2] = static_cast<uint8_t>(adpcmStepIndex_);
    outBuf[3] = 0;

    size_t bytePos = proto::AUDIO_ADPCM_HEADER_SIZE;
    const size_t pairCount = (count - 1) / 2;
    for (size_t i = 0; i < pairCount; ++i) {
        const uint8_t lo = encodeAdpcmNibble(pcm[1 + i * 2], predictor, adpcmStepIndex_);
        const uint8_t hi = encodeAdpcmNibble(pcm[2 + i * 2], predictor, adpcmStepIndex_);
        outBuf[bytePos++] = static_cast<uint8_t>((lo & 0x0F) | ((hi & 0x0F) << 4));
    }
    return bytePos;
}

void AudioStreamer::drainRing(bool flushTail) {
    if (!ringBuf_) return;
    if (!transport_.isConnected()) return;

    const uint32_t now = millis();
    // Max 1 packet per call with >=10ms pacing to prevent TX mbuf overflow / SEQ drops
    if (lastTxFailMs_ != 0 && (now - lastTxFailMs_) < 12) {
        return;
    }
    if (lastTxOkMs_ != 0 && (now - lastTxOkMs_) < kMinTxIntervalMs) {
        return;
    }

    const size_t targetChunk = (activeCodec_ == proto::AUDIO_CODEC_IMA_ADPCM)
        ? proto::AUDIO_CHUNK_PAYLOAD_SIZE
        : proto::AUDIO_PCM_CHUNK_BYTES;

    uint8_t chunkBuf[proto::AUDIO_MAX_CHUNK_BYTES];
    const size_t avail = ringAvailable();
    if (avail == 0) return;

    size_t toSend = 0;
    if (activeCodec_ == proto::AUDIO_CODEC_IMA_ADPCM) {
        if (avail < targetChunk) return;
        toSend = targetChunk;
    } else {
        if (avail >= targetChunk) {
            toSend = targetChunk;
        } else if (flushTail) {
            toSend = avail & ~static_cast<size_t>(1);
            if (toSend == 0) {
                ringAdvanceTail(avail);
                return;
            }
        } else {
            return;
        }
    }

    ringPeek(chunkBuf, toSend);
    if (transport_.sendFrame(proto::PacketType::AUDIO_CHUNK, chunkBuf, static_cast<uint16_t>(toSend))) {
        ringAdvanceTail(toSend);
        chunksSent_ = chunksSent_ + 1;
        bytesSent_ = bytesSent_ + toSend;
        lastTxFailMs_ = 0;
        lastTxOkMs_ = now;
    } else {
        // Keep bytes safely in the 512 KB PSRAM ring buffer and retry next tick!
        lastTxFailMs_ = now;
    }
}

void AudioStreamer::finalizeStop(bool cancelled) {
    flushing_ = false;
    recording_ = false;
    stopRequested_ = false;
    cancelRequested_ = false;

    if (cancelled) {
        ringReset();
    }

    uint8_t stopPayload[21];
    const size_t len = proto::encodeAudioStop(
        chunksSent_,
        bytesSent_,
        lastDurationMs_,
        droppedChunks_,
        cancelled,
        sessionId_,
        stopPayload
    );
    transport_.sendFrame(proto::PacketType::AUDIO_STOP, stopPayload, static_cast<uint16_t>(len));

    Serial.printf("[AUDIO] REC %s sid=%lu codec=%u chunks=%lu bytes=%lu dur=%lums dropped=%lu\n",
                  cancelled ? "CANCELLED" : "STOPPED",
                  static_cast<unsigned long>(sessionId_),
                  static_cast<unsigned>(activeCodec_),
                  static_cast<unsigned long>(chunksSent_),
                  static_cast<unsigned long>(bytesSent_),
                  static_cast<unsigned long>(lastDurationMs_),
                  static_cast<unsigned long>(droppedChunks_));
}

void AudioStreamer::poll() {
    if (stopRequested_) {
        const bool cancelled = cancelRequested_;
        recording_ = false;
        stopRequested_ = false;
        cancelRequested_ = false;
        lastDurationMs_ = millis() - recStartMs_;

        if (cancelled) {
            if (startFrameSent_) {
                finalizeStop(true);
            } else {
                flushing_ = false;
                ringReset();
                Serial.printf("[AUDIO] REC CANCELLED locally sid=%lu (BLE stayed silent)\n",
                              static_cast<unsigned long>(sessionId_));
            }
            return;
        }

        flushing_ = true;
        flushStartMs_ = millis();
        // Deferred AUDIO_START for AFTER_STOP mode: sent only AFTER mic capture ends!
        sendAudioStartFrame();
        Serial.printf("[AUDIO] Flushing PSRAM ring (%luB queued)...\n",
                      static_cast<unsigned long>(ringAvailable()));
    }

    // AFTER_STOP (default): keep BLE completely silent while recording for zero RF noise in mic!
    if (flushing_ || (recording_ && activeTxMode_ == proto::AUDIO_TX_LIVE_STREAM)) {
        if (!startFrameSent_) {
            sendAudioStartFrame();
        } else {
            drainRing(flushing_);
        }
    }

    if (flushing_) {
        const bool ringEmpty = (ringAvailable() < 2);
        const bool captureDone = !captureActive_;
        const bool timedOut = !transport_.isConnected() || ((millis() - flushStartMs_) > 18000UL);
        if ((ringEmpty && captureDone) || timedOut) {
            finalizeStop(false);
        }
    }
}

void AudioStreamer::captureTaskEntry(void* arg) {
    static_cast<AudioStreamer*>(arg)->captureTaskLoop();
}

void AudioStreamer::captureTaskLoop() {
    static int32_t rawBuf[512]; // MONO 32-bit left-slot samples
    static int16_t pcmBlock[proto::AUDIO_BLOCK_SAMPLES];
    static uint8_t adpcmBuf[proto::AUDIO_CHUNK_PAYLOAD_SIZE];
    size_t adpcmPos = 0;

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

        // Discard initial DMA transient reads on recording start (like V1)
        if (discardReads_ > 0) {
            discardReads_ = discardReads_ - 1;
            continue;
        }

        const size_t count = bytesRead / sizeof(int32_t);
        if (count == 0) continue;

        double sumSq = 0.0;
        const bool recNow = recording_ && !stopRequested_;
        captureActive_ = recNow;

        if (recNow && activeCodec_ == proto::AUDIO_CODEC_RAW_PCM_16) {
            static int16_t outSamples[512];
            for (size_t i = 0; i < count; ++i) {
                const int16_t s16 = processSample(rawBuf[i]);
                outSamples[i] = s16;
                const double norm = static_cast<double>(s16) / 32768.0;
                sumSq += norm * norm;
            }
            const size_t bytes = count * sizeof(int16_t);
            if (ringWrite(reinterpret_cast<const uint8_t*>(outSamples), bytes) == 0) {
                droppedChunks_ = droppedChunks_ + 1;
            }
            adpcmPos = 0;
        } else if (recNow) {
            for (size_t i = 0; i < count; ++i) {
                const int16_t s16 = processSample(rawBuf[i]);
                const double norm = static_cast<double>(s16) / 32768.0;
                sumSq += norm * norm;

                pcmBlock[adpcmPos++] = s16;
                if (adpcmPos >= proto::AUDIO_BLOCK_SAMPLES) {
                    const size_t encodedLen = encodeAdpcmBlock(pcmBlock, proto::AUDIO_BLOCK_SAMPLES, adpcmBuf);
                    if (ringWrite(adpcmBuf, encodedLen) == 0) {
                        droppedChunks_ = droppedChunks_ + 1;
                    }
                    adpcmPos = 0;
                }
            }
        } else {
            // Keep DC-blocker warm and live VU meter active while idle
            for (size_t i = 0; i < count; ++i) {
                const int16_t s16 = processSample(rawBuf[i]);
                const double norm = static_cast<double>(s16) / 32768.0;
                sumSq += norm * norm;
            }
            adpcmPos = 0;
            captureActive_ = false;
        }

        currentRms_ = static_cast<float>(sqrt(sumSq / static_cast<double>(count))) * 1000.0f;
    }
}
