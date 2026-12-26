#include "button_manager.h"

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

const char* buttonEventShortName(ButtonEventType type) {
    switch (type) {
        case ButtonEventType::PRESSED:     return "PRESS";
        case ButtonEventType::RELEASED:    return "REL";
        case ButtonEventType::SHORT_CLICK: return "CLICK";
        case ButtonEventType::LONG_PRESS:  return "HOLD";
        default:                           return "---";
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
    // Active-LOW buttons with INPUT_PULLUP
    const bool rawPressed = (digitalRead(s.pin) == LOW);
    const bool rawChanged = (rawPressed != s.lastRawPressed);

    if (rawChanged) {
        s.rawTransitions++;
    }

    // Expire post-release cooldown window
    if (s.cooldownActive && (nowMs - s.lastReleaseMs) >= config_.postReleaseCooldownMs) {
        s.cooldownActive = false;
        s.cooldownSuppressed = false;
    }

    if (!s.stablePressed) {
        // Currently released: look for stable LOW for pressDebounceMs
        if (rawPressed) {
            if (s.cooldownActive) {
                // Suppress repeated press during cooldown window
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
            // Raw returned HIGH before pressDebounceMs -> bounce/partial press filtered
            if (s.candidateActive) {
                s.candidateActive = false;
                s.filteredBounces++;
            }
            s.cooldownSuppressed = false;
        }
    } else {
        // Currently held: look for stable HIGH for releaseDebounceMs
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
            // Raw dipped back LOW before releaseDebounceMs -> loosening bounce filtered
            if (s.candidateActive) {
                s.candidateActive = false;
                s.filteredBounces++;
            }

            // Emit LONG_PRESS only while finger is solidly holding (not releasing)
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
        // Queue full: drop oldest event to keep newest transitions
        qHead_ = static_cast<uint8_t>((qHead_ + 1) % kQueueSize);
    }
    queue_[qTail_] = ButtonEvent{id, type, nowMs};
    qTail_ = nextTail;
}

bool ButtonManager::pollEvent(ButtonEvent& outEvent) {
    if (qHead_ == qTail_) {
        return false;
    }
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
