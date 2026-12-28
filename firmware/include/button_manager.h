#pragma once

#include <Arduino.h>
#include <stdint.h>
#include "pins.h"
#include "protocol.h"

enum class ButtonId : uint8_t {
    UP = 0,
    OK = 1,
    DOWN = 2,
    COUNT = 3
};

enum class ButtonEventType : uint8_t {
    NONE = 0,
    PRESSED,
    RELEASED,
    SHORT_CLICK,
    LONG_PRESS
};

struct ButtonEvent {
    ButtonId button = ButtonId::UP;
    ButtonEventType type = ButtonEventType::NONE;
    uint32_t timestampMs = 0;
};

struct ButtonConfig {
    uint32_t pollIntervalMs = 5;          // Fixed sampling period (fast response)
    uint32_t pressDebounceMs = 15;        // Stable LOW required to confirm press
    uint32_t releaseDebounceMs = 25;      // Stable HIGH required to confirm release
    uint32_t postReleaseCooldownMs = 20;  // Ignore repeat press right after release
    uint32_t longPressMs = 500;           // Hold threshold for LONG_PRESS
};

const char* buttonIdName(ButtonId id);
const char* buttonEventName(ButtonEventType type);

class ButtonManager {
public:
    explicit ButtonManager(const ButtonConfig& config = ButtonConfig());

    void begin();
    void update(uint32_t nowMs);
    bool pollEvent(ButtonEvent& outEvent);
    bool isHeld(ButtonId id) const;

    uint32_t getFilteredBounces(ButtonId id) const;
    uint32_t getTotalFilteredBounces() const;
    uint32_t getRawTransitions(ButtonId id) const;

    const ButtonConfig& getConfig() const { return config_; }
    void setConfig(const ButtonConfig& config) { config_ = config; }

    // Apply & persist DeviceConfig & UiLayoutConfig using ESP32 NVS (Preferences)
    proto::DeviceConfig loadDeviceConfig();
    bool saveDeviceConfig(const proto::DeviceConfig& cfg);
    void applyDeviceConfig(const proto::DeviceConfig& cfg);
    proto::UiLayoutConfig loadUiLayout();
    bool saveUiLayout(const proto::UiLayoutConfig& cfg);
    uint16_t loadCacheLimitKb();
    bool saveCacheLimitKb(uint16_t limitKb);

private:
    static constexpr uint8_t kCount = static_cast<uint8_t>(ButtonId::COUNT);
    static constexpr uint8_t kQueueSize = 16;

    struct ButtonState {
        uint8_t pin = 0;
        bool stablePressed = false;
        bool lastRawPressed = false;
        bool candidateActive = false;
        uint32_t candidateStartMs = 0;
        uint32_t pressStartMs = 0;
        uint32_t lastReleaseMs = 0;
        bool cooldownActive = false;
        bool cooldownSuppressed = false;
        bool longPressFired = false;
        uint32_t rawTransitions = 0;
        uint32_t filteredBounces = 0;
    };

    void pushEvent(ButtonId id, ButtonEventType type, uint32_t nowMs);
    void updateSingle(ButtonId id, ButtonState& state, uint32_t nowMs);

    ButtonConfig config_;
    ButtonState states_[kCount];
    uint32_t lastPollMs_ = 0;
    bool initialized_ = false;

    ButtonEvent queue_[kQueueSize];
    uint8_t qHead_ = 0;
    uint8_t qTail_ = 0;
};
