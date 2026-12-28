#include "button_manager.h"
#include <Preferences.h>

namespace {
constexpr const char* kNvsNamespace = "vaicheat";
constexpr const char* kKeyRecMode   = "rec_mode";
constexpr const char* kKeyPressDb   = "press_db";
constexpr const char* kKeyRelDb     = "rel_db";
constexpr const char* kKeyLongMs    = "long_ms";
constexpr const char* kKeyContrast  = "contrast";
constexpr const char* kKeyQueryMode = "query_mode";
constexpr const char* kKeyMicSens   = "mic_sens";
constexpr const char* kKeyCodec     = "audio_codec";
constexpr const char* kKeyTxMode    = "audio_tx_mode";
constexpr const char* kKeyScrollLn  = "scroll_ln";
constexpr const char* kKeyWordWrap  = "word_wrap";
constexpr const char* kKeyUiLayout  = "ui_layout";
constexpr const char* kKeyCacheKb   = "cache_kb";
constexpr const char* kKeyCfgVer    = "cfg_ver";
constexpr uint8_t kCurrentCfgVer    = 2;

uint16_t clampU16(uint16_t val, uint16_t lo, uint16_t hi) {
    if (val < lo) return lo;
    if (val > hi) return hi;
    return val;
}
} // namespace

const char* buttonIdName(ButtonId id) {
    switch (id) {
        case ButtonId::UP:   return "UP";
        case ButtonId::OK:   return "OK";
        case ButtonId::DOWN: return "DN";
        default:             return "?";
    }
}

const char* buttonEventName(ButtonEventType type) {
    switch (type) {
        case ButtonEventType::PRESSED:     return "PRESSED";
        case ButtonEventType::RELEASED:    return "RELEASED";
        case ButtonEventType::SHORT_CLICK: return "SHORT_CLICK";
        case ButtonEventType::LONG_PRESS:  return "LONG_PRESS";
        default:                           return "NONE";
    }
}

ButtonManager::ButtonManager(const ButtonConfig& config)
    : config_(config) {
    states_[static_cast<uint8_t>(ButtonId::UP)].pin = BTN_UP;
    states_[static_cast<uint8_t>(ButtonId::OK)].pin = BTN_OK;
    states_[static_cast<uint8_t>(ButtonId::DOWN)].pin = BTN_DOWN;
}

void ButtonManager::begin() {
    for (uint8_t i = 0; i < kCount; ++i) {
        pinMode(states_[i].pin, INPUT_PULLUP);
        states_[i].stablePressed = false;
        states_[i].lastRawPressed = false;
        states_[i].candidateActive = false;
        states_[i].candidateStartMs = 0;
        states_[i].pressStartMs = 0;
        states_[i].lastReleaseMs = 0;
        states_[i].cooldownActive = false;
        states_[i].cooldownSuppressed = false;
        states_[i].longPressFired = false;
        states_[i].rawTransitions = 0;
        states_[i].filteredBounces = 0;
    }
    qHead_ = 0;
    qTail_ = 0;
    lastPollMs_ = millis();
    initialized_ = true;
}

proto::DeviceConfig ButtonManager::loadDeviceConfig() {
    proto::DeviceConfig cfg;
    uint8_t cfgVer = 0;
    bool needMigration = false;
    Preferences prefs;
    if (prefs.begin(kNvsNamespace, true)) {
        cfgVer = prefs.getUChar(kKeyCfgVer, 0);
        cfg.recordMode = prefs.getUChar(kKeyRecMode, cfg.recordMode);
        cfg.pressDebounceMs = prefs.getUShort(kKeyPressDb, cfg.pressDebounceMs);
        cfg.releaseDebounceMs = prefs.getUShort(kKeyRelDb, cfg.releaseDebounceMs);
        cfg.longPressMs = prefs.getUShort(kKeyLongMs, cfg.longPressMs);
        cfg.oledContrast = prefs.getUChar(kKeyContrast, cfg.oledContrast);
        cfg.queryMode = prefs.getUChar(kKeyQueryMode, cfg.queryMode);
        cfg.micSensitivity = prefs.getUChar(kKeyMicSens, cfg.micSensitivity);
        cfg.audioCodec = prefs.getUChar(kKeyCodec, cfg.audioCodec);
        cfg.audioTxMode = prefs.getUChar(kKeyTxMode, cfg.audioTxMode);
        cfg.scrollLines = prefs.getUChar(kKeyScrollLn, cfg.scrollLines);
        cfg.wordWrapMode = prefs.getUChar(kKeyWordWrap, cfg.wordWrapMode);
        prefs.end();
    }
    if (cfgVer < kCurrentCfgVer) {
        needMigration = true;
        cfg.pressDebounceMs = 15;
        cfg.releaseDebounceMs = 25;
        cfg.longPressMs = 500;
        Preferences wPrefs;
        if (wPrefs.begin(kNvsNamespace, false)) {
            wPrefs.putUShort(kKeyPressDb, cfg.pressDebounceMs);
            wPrefs.putUShort(kKeyRelDb, cfg.releaseDebounceMs);
            wPrefs.putUShort(kKeyLongMs, cfg.longPressMs);
            wPrefs.putUChar(kKeyCfgVer, kCurrentCfgVer);
            wPrefs.end();
        }
    }
    cfg.recordMode = (cfg.recordMode == static_cast<uint8_t>(proto::RecordMode::HOLD))
        ? static_cast<uint8_t>(proto::RecordMode::HOLD)
        : static_cast<uint8_t>(proto::RecordMode::TOGGLE);
    if (cfg.queryMode > static_cast<uint8_t>(proto::QueryMode::VERIFY_AUTO_2S)) {
        cfg.queryMode = static_cast<uint8_t>(proto::QueryMode::TURBO);
    }
    cfg.pressDebounceMs = clampU16(cfg.pressDebounceMs, 5, 100);
    cfg.releaseDebounceMs = clampU16(cfg.releaseDebounceMs, 10, 200);
    cfg.longPressMs = clampU16(cfg.longPressMs, 250, 2000);
    cfg.micSensitivity = (cfg.micSensitivity == static_cast<uint8_t>(proto::MicSensitivity::NORMAL))
        ? static_cast<uint8_t>(proto::MicSensitivity::NORMAL)
        : static_cast<uint8_t>(proto::MicSensitivity::WHISPER);
    cfg.audioCodec = (cfg.audioCodec == proto::AUDIO_CODEC_IMA_ADPCM)
        ? proto::AUDIO_CODEC_IMA_ADPCM
        : proto::AUDIO_CODEC_RAW_PCM_16;
    cfg.audioTxMode = (cfg.audioTxMode == proto::AUDIO_TX_LIVE_STREAM)
        ? proto::AUDIO_TX_LIVE_STREAM
        : proto::AUDIO_TX_AFTER_STOP;
    if (cfg.scrollLines < 1) cfg.scrollLines = 1;
    if (cfg.scrollLines > 6) cfg.scrollLines = 6;
    cfg.wordWrapMode = (cfg.wordWrapMode == proto::WORD_WRAP_COMPACT_BREAK)
        ? proto::WORD_WRAP_COMPACT_BREAK
        : proto::WORD_WRAP_BY_WORD;
    applyDeviceConfig(cfg);
    Serial.printf("[BTN] Debounce: press=%ums release=%ums long=%ums poll=%lums%s\n",
                  static_cast<unsigned>(cfg.pressDebounceMs),
                  static_cast<unsigned>(cfg.releaseDebounceMs),
                  static_cast<unsigned>(cfg.longPressMs),
                  static_cast<unsigned long>(config_.pollIntervalMs),
                  needMigration ? " (migrated v2)" : "");
    return cfg;
}

bool ButtonManager::saveDeviceConfig(const proto::DeviceConfig& cfg) {
    proto::DeviceConfig clean = cfg;
    clean.recordMode = (clean.recordMode == static_cast<uint8_t>(proto::RecordMode::HOLD))
        ? static_cast<uint8_t>(proto::RecordMode::HOLD)
        : static_cast<uint8_t>(proto::RecordMode::TOGGLE);
    clean.pressDebounceMs = clampU16(clean.pressDebounceMs, 5, 100);
    clean.releaseDebounceMs = clampU16(clean.releaseDebounceMs, 10, 200);
    clean.longPressMs = clampU16(clean.longPressMs, 250, 2000);

    Preferences prefs;
    if (!prefs.begin(kNvsNamespace, false)) {
        return false;
    }
    prefs.putUChar(kKeyCfgVer, kCurrentCfgVer);
    prefs.putUChar(kKeyRecMode, clean.recordMode);
    prefs.putUShort(kKeyPressDb, clean.pressDebounceMs);
    prefs.putUShort(kKeyRelDb, clean.releaseDebounceMs);
    prefs.putUShort(kKeyLongMs, clean.longPressMs);
    prefs.putUChar(kKeyContrast, clean.oledContrast);
    clean.queryMode = (clean.queryMode <= static_cast<uint8_t>(proto::QueryMode::VERIFY_AUTO_2S))
        ? clean.queryMode
        : static_cast<uint8_t>(proto::QueryMode::TURBO);
    prefs.putUChar(kKeyQueryMode, clean.queryMode);
    clean.micSensitivity = (clean.micSensitivity == static_cast<uint8_t>(proto::MicSensitivity::NORMAL))
        ? static_cast<uint8_t>(proto::MicSensitivity::NORMAL)
        : static_cast<uint8_t>(proto::MicSensitivity::WHISPER);
    prefs.putUChar(kKeyMicSens, clean.micSensitivity);
    clean.audioCodec = (clean.audioCodec == proto::AUDIO_CODEC_IMA_ADPCM)
        ? proto::AUDIO_CODEC_IMA_ADPCM
        : proto::AUDIO_CODEC_RAW_PCM_16;
    prefs.putUChar(kKeyCodec, clean.audioCodec);
    clean.audioTxMode = (clean.audioTxMode == proto::AUDIO_TX_LIVE_STREAM)
        ? proto::AUDIO_TX_LIVE_STREAM
        : proto::AUDIO_TX_AFTER_STOP;
    prefs.putUChar(kKeyTxMode, clean.audioTxMode);
    if (clean.scrollLines < 1) clean.scrollLines = 1;
    if (clean.scrollLines > 6) clean.scrollLines = 6;
    prefs.putUChar(kKeyScrollLn, clean.scrollLines);
    clean.wordWrapMode = (clean.wordWrapMode == proto::WORD_WRAP_COMPACT_BREAK)
        ? proto::WORD_WRAP_COMPACT_BREAK
        : proto::WORD_WRAP_BY_WORD;
    prefs.putUChar(kKeyWordWrap, clean.wordWrapMode);
    prefs.end();

    applyDeviceConfig(clean);
    return true;
}

void ButtonManager::applyDeviceConfig(const proto::DeviceConfig& cfg) {
    config_.pressDebounceMs = cfg.pressDebounceMs;
    config_.releaseDebounceMs = cfg.releaseDebounceMs;
    config_.longPressMs = cfg.longPressMs;
}

proto::UiLayoutConfig ButtonManager::loadUiLayout() {
    proto::UiLayoutConfig cfg;
    Preferences prefs;
    if (prefs.begin(kNvsNamespace, true)) {
        const size_t n = prefs.getBytesLength(kKeyUiLayout);
        if (n == 21) {
            uint8_t raw[21];
            if (prefs.getBytes(kKeyUiLayout, raw, 21) == 21) {
                proto::decodeUiLayoutSet(raw, 21, cfg);
            }
        } else if (n == 20) {
            uint8_t raw[20];
            if (prefs.getBytes(kKeyUiLayout, raw, 20) == 20) {
                proto::decodeUiLayoutSet(raw, 20, cfg);
            }
        } else if (n == 16) {
            uint8_t raw[16];
            if (prefs.getBytes(kKeyUiLayout, raw, 16) == 16) {
                proto::decodeUiLayoutSet(raw, 16, cfg);
            }
        }
        prefs.end();
    }
    proto::sanitizeUiLayout(cfg);
    return cfg;
}

bool ButtonManager::saveUiLayout(const proto::UiLayoutConfig& cfg) {
    uint8_t raw[21];
    proto::encodeUiLayoutState(cfg, raw);
    Preferences prefs;
    if (!prefs.begin(kNvsNamespace, false)) {
        return false;
    }
    const bool ok = (prefs.putBytes(kKeyUiLayout, raw, 21) == 21);
    prefs.end();
    return ok;
}

uint16_t ButtonManager::loadCacheLimitKb() {
    uint16_t limitKb = proto::CACHE_LIMIT_DEFAULT_KB;
    Preferences prefs;
    if (prefs.begin(kNvsNamespace, true)) {
        limitKb = prefs.getUShort(kKeyCacheKb, proto::CACHE_LIMIT_DEFAULT_KB);
        prefs.end();
    }
    return clampU16(limitKb, proto::CACHE_LIMIT_MIN_KB, proto::CACHE_LIMIT_MAX_KB);
}

bool ButtonManager::saveCacheLimitKb(uint16_t limitKb) {
    const uint16_t clean = clampU16(limitKb, proto::CACHE_LIMIT_MIN_KB, proto::CACHE_LIMIT_MAX_KB);
    Preferences prefs;
    if (!prefs.begin(kNvsNamespace, false)) {
        return false;
    }
    const bool ok = (prefs.putUShort(kKeyCacheKb, clean) == sizeof(uint16_t));
    prefs.end();
    return ok;
}

void ButtonManager::update(uint32_t nowMs) {
    if (!initialized_) return;

    if ((nowMs - lastPollMs_) < config_.pollIntervalMs) {
        return;
    }
    lastPollMs_ = nowMs;

    for (uint8_t i = 0; i < kCount; ++i) {
        updateSingle(static_cast<ButtonId>(i), states_[i], nowMs);
    }
}

void ButtonManager::updateSingle(ButtonId id, ButtonState& s, uint32_t nowMs) {
    const bool rawPressed = (digitalRead(s.pin) == LOW);
    const bool rawChanged = (rawPressed != s.lastRawPressed);

    if (rawChanged) {
        s.rawTransitions++;
    }

    if (s.cooldownActive && (nowMs - s.lastReleaseMs) >= config_.postReleaseCooldownMs) {
        s.cooldownActive = false;
        s.cooldownSuppressed = false;
    }

    if (!s.stablePressed) {
        if (rawPressed) {
            if (s.cooldownActive) {
                if (!s.cooldownSuppressed) {
                    s.cooldownSuppressed = true;
                    s.filteredBounces++;
                }
                s.candidateActive = false;
            } else {
                if (!s.candidateActive) {
                    s.candidateActive = true;
                    s.candidateStartMs = nowMs;
                } else if ((nowMs - s.candidateStartMs) >= config_.pressDebounceMs) {
                    s.stablePressed = true;
                    s.candidateActive = false;
                    s.pressStartMs = nowMs;
                    s.longPressFired = false;
                    pushEvent(id, ButtonEventType::PRESSED, nowMs);
                }
            }
        } else {
            if (s.candidateActive) {
                s.candidateActive = false;
                s.filteredBounces++;
            }
            s.cooldownSuppressed = false;
        }
    } else {
        if (!rawPressed) {
            if (!s.candidateActive) {
                s.candidateActive = true;
                s.candidateStartMs = nowMs;
            } else if ((nowMs - s.candidateStartMs) >= config_.releaseDebounceMs) {
                s.stablePressed = false;
                s.candidateActive = false;
                s.lastReleaseMs = nowMs;
                s.cooldownActive = true;
                s.cooldownSuppressed = false;
                pushEvent(id, ButtonEventType::RELEASED, nowMs);
                if (!s.longPressFired) {
                    pushEvent(id, ButtonEventType::SHORT_CLICK, nowMs);
                }
            }
        } else {
            if (s.candidateActive) {
                s.candidateActive = false;
                s.filteredBounces++;
            }
            if (!s.longPressFired && (nowMs - s.pressStartMs) >= config_.longPressMs) {
                s.longPressFired = true;
                pushEvent(id, ButtonEventType::LONG_PRESS, nowMs);
            }
        }
    }

    s.lastRawPressed = rawPressed;
}

void ButtonManager::pushEvent(ButtonId id, ButtonEventType type, uint32_t nowMs) {
    const uint8_t nextTail = static_cast<uint8_t>((qTail_ + 1) % kQueueSize);
    if (nextTail == qHead_) {
        qHead_ = static_cast<uint8_t>((qHead_ + 1) % kQueueSize);
    }
    queue_[qTail_] = ButtonEvent{id, type, nowMs};
    qTail_ = nextTail;
}

bool ButtonManager::pollEvent(ButtonEvent& outEvent) {
    if (qHead_ == qTail_) return false;
    outEvent = queue_[qHead_];
    qHead_ = static_cast<uint8_t>((qHead_ + 1) % kQueueSize);
    return true;
}

bool ButtonManager::isHeld(ButtonId id) const {
    const uint8_t idx = static_cast<uint8_t>(id);
    if (idx >= kCount) return false;
    return states_[idx].stablePressed;
}

uint32_t ButtonManager::getFilteredBounces(ButtonId id) const {
    const uint8_t idx = static_cast<uint8_t>(id);
    if (idx >= kCount) return 0;
    return states_[idx].filteredBounces;
}

uint32_t ButtonManager::getTotalFilteredBounces() const {
    uint32_t total = 0;
    for (uint8_t i = 0; i < kCount; ++i) {
        total += states_[i].filteredBounces;
    }
    return total;
}

uint32_t ButtonManager::getRawTransitions(ButtonId id) const {
    const uint8_t idx = static_cast<uint8_t>(id);
    if (idx >= kCount) return 0;
    return states_[idx].rawTransitions;
}
