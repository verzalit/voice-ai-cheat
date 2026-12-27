#include <Arduino.h>
#include <string.h>
#include "pins.h"
#include "protocol.h"
#include "ble_transport.h"
#include "button_manager.h"
#include "audio_streamer.h"
#include "feed_viewer.h"
#include "ui_oled.h"

namespace {
constexpr uint32_t OLED_REFRESH_MS     = 50;
constexpr uint32_t OLED_MIN_FRAME_MS   = 40;
constexpr uint32_t TELEMETRY_MS       = 1000;
constexpr uint32_t BAT_SAMPLE_MS      = 2000;
constexpr uint32_t SERIAL_MS          = 1500;
constexpr uint32_t WAITING_TIMEOUT_MS = 30000; // 30s safety timeout from LAST WAITING transition
constexpr size_t MAX_SUBJECTS      = 12;
constexpr size_t MAX_SUBPROMPTS    = 12;
constexpr size_t MAX_NAME_LEN      = 24;

struct SubpromptItem {
    uint16_t id = proto::ID_NONE;
    char name[MAX_NAME_LEN + 1] = {};
};

struct SubjectItem {
    uint16_t id = proto::ID_NONE;
    char name[MAX_NAME_LEN + 1] = {};
    uint8_t subCount = 0;
    SubpromptItem subs[MAX_SUBPROMPTS];
};

BleTransport transport;
ButtonManager buttons;
AudioStreamer audio(transport);
FeedViewer feed;
UiOled oled;

proto::DeviceConfig deviceCfg;
proto::UiLayoutConfig uiLayout;
UiScreenMode screenMode = UiScreenMode::IDLE;
UiScreenMode modeBeforeBoss = UiScreenMode::IDLE;

// Offline clock state (synced by phone via 0x16 TIME_SYNC)
bool timeSynced = false;
uint32_t syncUtcSec = 0;
int16_t syncTzOffsetMin = 0;
uint32_t syncMillis = 0;

// Battery ADC moving average (sampled ONLY when !audio.isRecording())
uint32_t batSamples[8] = {};
uint8_t batSampleCount = 0;
uint8_t batSampleIdx = 0;
uint32_t lastBatSampleMs = 0;
uint16_t currentBatMv = 0;
uint8_t currentBatPct = 255; // 255 = USB powered / divider absent

uint8_t visibleMenuIds[6] = {0, 1, 2, 3, 4, 5};
uint8_t visibleMenuCount = 6;
int8_t menuCheckedIdx = -1;

SubjectItem subjects[MAX_SUBJECTS];
uint8_t subjectCount = 0;
uint16_t activeSubjectId = proto::ID_NONE;
uint16_t activeSubpromptId = proto::ID_NONE;
char contextLabel[64] = "";

char previewBuf[proto::MAX_PAYLOAD_SIZE + 1] = {};
uint8_t previewAutoSec = 0;
uint32_t previewStartMs = 0;
bool previewAccepted = false;
bool voiceSubpromptPending = false;
char waitingLabel[32] = "Думаю";
uint32_t waitingStartMs = 0;

// Menu state
uint8_t menuLevel = 0; // 0=root, 1=subjects, 2=subprompts, 3=brightness, 4=status
int8_t menuIndex = 0;
char menuLineBufs[MAX_SUBJECTS + 1][40];
const char* menuPtrs[MAX_SUBJECTS + 1];

bool prevSubscribed = false;
bool oledDirty = true;
bool recScreenDrawn = false; // 100% static OLED during RECORDING (0 I2C noise)
uint32_t lastOledMs = 0;
uint32_t lastTelemetryMs = 0;
uint32_t lastSerialMs = 0;

const char* uiModeName(UiScreenMode m) {
    switch (m) {
        case UiScreenMode::IDLE:       return "IDLE";
        case UiScreenMode::RECORDING:  return "REC";
        case UiScreenMode::WAITING:    return "WAITING";
        case UiScreenMode::PREVIEW:    return "PREVIEW";
        case UiScreenMode::FEED:       return "FEED";
        case UiScreenMode::MENU:       return "MENU";
        case UiScreenMode::BOSS_BLANK: return "BOSS";
        default:                       return "?";
    }
}

void setScreenMode(UiScreenMode next) {
    if (screenMode != next) {
        Serial.printf("[UI] %s -> %s\n", uiModeName(screenMode), uiModeName(next));
        screenMode = next;
        if (next == UiScreenMode::RECORDING) {
            recScreenDrawn = false;
            oledDirty = true;
        } else {
            recScreenDrawn = false;
        }
    }
}

void enterWaiting(const char* label) {
    snprintf(waitingLabel, sizeof(waitingLabel), "%s", label ? label : "Думаю");
    waitingStartMs = millis();
    setScreenMode(UiScreenMode::WAITING);
    oled.setPowerSave(false);
    oledDirty = true;
}

SubjectItem* findSubject(uint16_t id) {
    for (uint8_t i = 0; i < subjectCount; ++i) {
        if (subjects[i].id == id) return &subjects[i];
    }
    return nullptr;
}

void refreshContextLabel() {
    SubjectItem* sub = findSubject(activeSubjectId);
    if (!sub) {
        contextLabel[0] = '\0';
        return;
    }
    const char* spName = nullptr;
    for (uint8_t j = 0; j < sub->subCount; ++j) {
        if (sub->subs[j].id == activeSubpromptId) {
            spName = sub->subs[j].name;
            break;
        }
    }
    if (spName && spName[0] != '\0') {
        snprintf(contextLabel, sizeof(contextLabel), "%s · %s", sub->name, spName);
    } else {
        snprintf(contextLabel, sizeof(contextLabel), "%s", sub->name);
    }
}

void getLocalTime(uint8_t& hh, uint8_t& mm, bool& synced) {
    synced = timeSynced;
    if (!timeSynced) {
        hh = 0;
        mm = 0;
        return;
    }
    const uint32_t elapsedSec = (millis() - syncMillis) / 1000UL;
    const int64_t localSec = static_cast<int64_t>(syncUtcSec) +
                             static_cast<int64_t>(elapsedSec) +
                             static_cast<int64_t>(syncTzOffsetMin) * 60LL;
    int64_t daySec = localSec % 86400LL;
    if (daySec < 0) daySec += 86400LL;
    hh = static_cast<uint8_t>(daySec / 3600LL);
    mm = static_cast<uint8_t>((daySec % 3600LL) / 60LL);
}

uint8_t lipoMvToPercent(uint32_t mv) {
    // Piecewise-linear LiPo discharge curve 3300..4200 mV -> 0..100%
    if (mv <= 3300) return 0;
    if (mv >= 4200) return 100;
    if (mv < 3600) return static_cast<uint8_t>(((mv - 3300) * 15) / 300);
    if (mv < 3750) return static_cast<uint8_t>(15 + ((mv - 3600) * 25) / 150);
    if (mv < 3950) return static_cast<uint8_t>(40 + ((mv - 3750) * 35) / 200);
    return static_cast<uint8_t>(75 + ((mv - 3950) * 25) / 250);
}

void sampleBatteryIfAllowed(uint32_t now) {
    if (audio.isRecording()) return; // Keep ADC silent during mic capture
    if (lastBatSampleMs != 0 && (now - lastBatSampleMs) < BAT_SAMPLE_MS) return;
    lastBatSampleMs = now;

    const uint32_t rawMv = analogReadMilliVolts(BAT_ADC);
    batSamples[batSampleIdx] = rawMv * 2U; // 100k+100k divider
    batSampleIdx = static_cast<uint8_t>((batSampleIdx + 1) % 8);
    if (batSampleCount < 8) batSampleCount++;

    uint32_t sum = 0;
    for (uint8_t i = 0; i < batSampleCount; ++i) sum += batSamples[i];
    const uint32_t avgMv = sum / batSampleCount;
    if (avgMv < 2500) {
        currentBatMv = 0;
        currentBatPct = 255; // USB powered / divider not connected
    } else {
        currentBatMv = static_cast<uint16_t>(avgMv);
        currentBatPct = lipoMvToPercent(avgMv);
    }
}

void sendUiLayoutState() {
    uint8_t payload[16];
    const size_t len = proto::encodeUiLayoutState(uiLayout, payload);
    transport.sendFrame(proto::PacketType::UI_LAYOUT_STATE, payload, static_cast<uint16_t>(len));
}

void sendConfigState() {
    uint8_t payload[14];
    const size_t len = proto::encodeConfigState(deviceCfg, payload);
    transport.sendFrame(proto::PacketType::CONFIG_STATE, payload, static_cast<uint16_t>(len));
}

void sendContextSelect() {
    uint8_t payload[4];
    const size_t len = proto::encodeContextSelect(activeSubjectId, activeSubpromptId, payload);
    transport.sendFrame(proto::PacketType::CONTEXT_SELECT, payload, static_cast<uint16_t>(len));
}

void sendTelemetry() {
    proto::DeviceState st = proto::DeviceState::IDLE;
    if (audio.isRecording()) {
        st = proto::DeviceState::RECORDING;
    } else if (screenMode == UiScreenMode::FEED) {
        st = proto::DeviceState::SHOWING_FEED;
    } else if (screenMode == UiScreenMode::PREVIEW) {
        st = proto::DeviceState::PREVIEW;
    } else if (screenMode == UiScreenMode::MENU) {
        st = proto::DeviceState::MENU;
    }
    uint8_t payload[13];
    const size_t len = proto::encodeTelemetry(
        millis() / 1000,
        ESP.getFreePsram() / 1024,
        transport.getRssi(),
        st,
        currentBatMv,
        currentBatPct,
        payload
    );
    transport.sendFrame(proto::PacketType::TELEMETRY, payload, static_cast<uint16_t>(len));
}

void parseContextSync(const uint8_t* p, size_t len) {
    if (!p || len < 5) return;
    size_t pos = 0;
    activeSubjectId = proto::readU16LE(&p[pos]); pos += 2;
    activeSubpromptId = proto::readU16LE(&p[pos]); pos += 2;
    const uint8_t count = p[pos++];
    subjectCount = 0;

    for (uint8_t i = 0; i < count && pos + 3 <= len; ++i) {
        const uint16_t sId = proto::readU16LE(&p[pos]); pos += 2;
        const uint8_t nLen = p[pos++];
        if (pos + nLen + 1 > len) break;

        if (subjectCount < MAX_SUBJECTS) {
            SubjectItem& item = subjects[subjectCount];
            item.id = sId;
            const size_t cpy = (nLen < MAX_NAME_LEN) ? nLen : MAX_NAME_LEN;
            memcpy(item.name, &p[pos], cpy);
            item.name[cpy] = '\0';
            pos += nLen;
            const uint8_t spCount = p[pos++];
            item.subCount = 0;

            for (uint8_t j = 0; j < spCount && pos + 3 <= len; ++j) {
                const uint16_t spId = proto::readU16LE(&p[pos]); pos += 2;
                const uint8_t spLen = p[pos++];
                if (pos + spLen > len) break;
                if (item.subCount < MAX_SUBPROMPTS) {
                    SubpromptItem& sp = item.subs[item.subCount++];
                    sp.id = spId;
                    const size_t sc = (spLen < MAX_NAME_LEN) ? spLen : MAX_NAME_LEN;
                    memcpy(sp.name, &p[pos], sc);
                    sp.name[sc] = '\0';
                }
                pos += spLen;
            }
            subjectCount++;
        } else {
            pos += nLen;
            const uint8_t spCount = p[pos++];
            for (uint8_t j = 0; j < spCount && pos + 3 <= len; ++j) {
                pos += 2;
                const uint8_t spLen = p[pos++];
                pos += spLen;
            }
        }
    }

    refreshContextLabel();
    oledDirty = true;
    Serial.printf("[CTX] Synced %u subjects, active=%u/%u (%s)\n",
                  subjectCount, activeSubjectId, activeSubpromptId, contextLabel);
}

void buildMenuItems(uint8_t& outCount) {
    outCount = 0;
    menuCheckedIdx = -1;
    if (menuLevel == 0) {
        visibleMenuCount = 0;
        SubjectItem* s = findSubject(activeSubjectId);
        const char* spName = "—";
        if (s) {
            for (uint8_t j = 0; j < s->subCount; ++j) {
                if (s->subs[j].id == activeSubpromptId) { spName = s->subs[j].name; break; }
            }
        }
        const char* qm = (deviceCfg.queryMode == 0) ? "Турбо" :
                         (deviceCfg.queryMode == 1 ? "Пров" : "Авто2с");

        for (uint8_t k = 0; k < 6; ++k) {
            const uint8_t id = uiLayout.menuOrder[k];
            if (id >= 6 || !(uiLayout.menuVisibleMask & (1U << id))) continue;
            switch (id) {
                case 0: snprintf(menuLineBufs[outCount], sizeof(menuLineBufs[0]), "Предм: %s", s ? s->name : "—"); break;
                case 1: snprintf(menuLineBufs[outCount], sizeof(menuLineBufs[0]), "Подпр: %s", spName); break;
                case 2: snprintf(menuLineBufs[outCount], sizeof(menuLineBufs[0]), "+ Подпр. голосом"); break;
                case 3: snprintf(menuLineBufs[outCount], sizeof(menuLineBufs[0]), "Режим: %s", qm); break;
                case 4: snprintf(menuLineBufs[outCount], sizeof(menuLineBufs[0]), "Яркость: %u", deviceCfg.oledContrast); break;
                case 5: snprintf(menuLineBufs[outCount], sizeof(menuLineBufs[0]), "Статус BLE/RAM"); break;
            }
            visibleMenuIds[visibleMenuCount++] = id;
            outCount++;
        }
    } else if (menuLevel == 1) {
        for (uint8_t i = 0; i < subjectCount; ++i) {
            snprintf(menuLineBufs[i], sizeof(menuLineBufs[i]), "%s", subjects[i].name);
            if (subjects[i].id == activeSubjectId) menuCheckedIdx = static_cast<int8_t>(i);
            outCount++;
        }
    } else if (menuLevel == 2) {
        SubjectItem* s = findSubject(activeSubjectId);
        snprintf(menuLineBufs[0], sizeof(menuLineBufs[0]), "Без подпромпта");
        if (activeSubpromptId == proto::ID_NONE) menuCheckedIdx = 0;
        outCount = 1;
        if (s) {
            for (uint8_t j = 0; j < s->subCount; ++j) {
                snprintf(menuLineBufs[outCount], sizeof(menuLineBufs[outCount]), "%s", s->subs[j].name);
                if (s->subs[j].id == activeSubpromptId) menuCheckedIdx = static_cast<int8_t>(outCount);
                outCount++;
            }
        }
    }
    for (uint8_t i = 0; i < outCount; ++i) {
        menuPtrs[i] = menuLineBufs[i];
    }
}

void startVoiceRecording(bool asSubprompt) {
    voiceSubpromptPending = asSubprompt;
    previewAccepted = false;
    if (asSubprompt) {
        uint8_t p[2];
        proto::encodeSubpromptVoiceStart(activeSubjectId, p);
        transport.sendFrame(proto::PacketType::SUBPROMPT_VOICE_START, p, 2);
    }
    if (audio.startRecording()) {
        setScreenMode(UiScreenMode::RECORDING);
        oledDirty = true;
    }
}

void handleIncomingFrame(const proto::ParsedFrame& frame) {
    const auto type = static_cast<proto::PacketType>(frame.type);
    Serial.printf("[RX] TYPE=0x%02X SEQ=%u LEN=%u CRC=OK (mode=%s)\n",
                  static_cast<unsigned>(frame.type),
                  static_cast<unsigned>(frame.seq),
                  static_cast<unsigned>(frame.len),
                  uiModeName(screenMode));
    switch (type) {
        case proto::PacketType::CONFIG_SET: {
            proto::DeviceConfig incoming = deviceCfg;
            if (proto::decodeConfigSet(frame.payload, frame.len, incoming)) {
                if (buttons.saveDeviceConfig(incoming)) {
                    deviceCfg = buttons.loadDeviceConfig();
                    oled.setContrast(deviceCfg.oledContrast);
                    audio.setMicSensitivity(static_cast<proto::MicSensitivity>(deviceCfg.micSensitivity));
                    audio.setAudioCodec(deviceCfg.audioCodec);
                    audio.setAudioTxMode(deviceCfg.audioTxMode);
                    feed.setWordWrapMode(deviceCfg.wordWrapMode);
                    oledDirty = true;
                    sendConfigState();
                }
            }
            break;
        }

        case proto::PacketType::CONFIG_GET:
            sendConfigState();
            break;

        case proto::PacketType::TIME_SYNC: {
            uint32_t utc = 0;
            int16_t tz = 0;
            if (proto::decodeTimeSync(frame.payload, frame.len, utc, tz)) {
                syncUtcSec = utc;
                syncTzOffsetMin = tz;
                syncMillis = millis();
                timeSynced = true;
                uint8_t hh = 0, mm = 0;
                bool ok = false;
                getLocalTime(hh, mm, ok);
                oledDirty = true;
                Serial.printf("[TIME] Synced %02u:%02u (tz=%d min)\n", hh, mm, tz);
            }
            break;
        }

        case proto::PacketType::UI_LAYOUT_SET: {
            proto::UiLayoutConfig incoming = uiLayout;
            if (proto::decodeUiLayoutSet(frame.payload, frame.len, incoming)) {
                if (buttons.saveUiLayout(incoming)) {
                    uiLayout = buttons.loadUiLayout();
                    oledDirty = true;
                    sendUiLayoutState();
                    Serial.printf("[UI_LAYOUT] Saved clk=%u sig=%u bat=%u boss=%u mask=0x%02X\n",
                                  uiLayout.idleClockStyle, uiLayout.signalStyle, uiLayout.batteryStyle,
                                  uiLayout.bossMode, uiLayout.menuVisibleMask);
                }
            }
            break;
        }

        case proto::PacketType::UI_LAYOUT_GET:
            sendUiLayoutState();
            break;

        case proto::PacketType::CONTEXT_SYNC:
            parseContextSync(frame.payload, frame.len);
            break;

        case proto::PacketType::CONTEXT_SELECT:
            if (frame.len >= 4 && frame.payload) {
                activeSubjectId = proto::readU16LE(&frame.payload[0]);
                activeSubpromptId = proto::readU16LE(&frame.payload[2]);
                refreshContextLabel();
                oledDirty = true;
            }
            break;

        case proto::PacketType::DISPLAY_TEXT:
            if (frame.len == 0 || !frame.payload) {
                feed.clear(0);
                setScreenMode(UiScreenMode::IDLE);
            } else {
                char tmp[proto::MAX_PAYLOAD_SIZE + 1];
                const size_t cpy = (frame.len < proto::MAX_PAYLOAD_SIZE) ? frame.len : proto::MAX_PAYLOAD_SIZE;
                memcpy(tmp, frame.payload, cpy);
                tmp[cpy] = '\0';
                feed.setPlainText(tmp);
                feed.setStreaming(false);
                previewAccepted = false;
                setScreenMode(UiScreenMode::FEED);
                oled.setPowerSave(false);
            }
            oledDirty = true;
            break;

        case proto::PacketType::PROMPT_PREVIEW:
            // Only ignore duplicate preview if answer stream is actively running.
            // Reset previewAccepted and feed scroll so the question is ALWAYS visible on OLED.
            if (feed.isStreaming()) {
                Serial.printf("[OLED] Ignored PROMPT_PREVIEW while streaming answer\n");
                break;
            }
            if (frame.len >= 1 && frame.payload) {
                previewAccepted = false;
                previewAutoSec = frame.payload[0];
                const size_t textLen = frame.len - 1;
                const size_t cpy = (textLen < proto::MAX_PAYLOAD_SIZE) ? textLen : proto::MAX_PAYLOAD_SIZE;
                if (cpy > 0) memcpy(previewBuf, &frame.payload[1], cpy);
                previewBuf[cpy] = '\0';
                feed.scrollToTop();
                previewStartMs = millis();
                setScreenMode(UiScreenMode::PREVIEW);
                oled.setPowerSave(false);
                oledDirty = true;
                Serial.printf("[PREVIEW] auto=%us text=\"%s\"\n", previewAutoSec, previewBuf);
            }
            break;

        case proto::PacketType::STREAM_START:
            if (frame.len >= 4 && frame.payload) {
                const uint32_t ansId = proto::readU32LE(frame.payload);
                previewAccepted = true;
                // ALWAYS unconditionally wipe previous answer/timeout/error notice and reset scroll
                feed.clear(ansId);
                feed.scrollToTop();
                feed.setStreaming(true);
                Serial.printf("[FEED] START id=%lu (hard clear)\n", static_cast<unsigned long>(ansId));
                // Reset waitingStartMs freshly on every STREAM_START
                enterWaiting("Думаю");
            }
            break;

        case proto::PacketType::STREAM_TEXT_CHUNK:
            if (frame.len > 4 && frame.payload) {
                const uint32_t ansId = proto::readU32LE(frame.payload);
                feed.appendText(ansId, reinterpret_cast<const char*>(&frame.payload[4]), frame.len - 4);
                waitingStartMs = millis(); // Keep alive while chunks flow
                setScreenMode(UiScreenMode::FEED);
                oled.setPowerSave(false);
                oledDirty = true;
            }
            break;

        case proto::PacketType::STREAM_BITMAP_RLE:
            if (frame.len >= 10 && frame.payload) {
                const uint32_t ansId = proto::readU32LE(&frame.payload[0]);
                const uint16_t blockIdx = proto::readU16LE(&frame.payload[4]);
                const uint8_t w = frame.payload[6];
                const uint8_t h = frame.payload[7];
                const uint16_t rleLen = proto::readU16LE(&frame.payload[8]);
                if (10U + rleLen <= frame.len) {
                    if (feed.appendBitmapRle(ansId, blockIdx, w, h, &frame.payload[10], rleLen)) {
                        waitingStartMs = millis();
                        setScreenMode(UiScreenMode::FEED);
                        oled.setPowerSave(false);
                        oledDirty = true;
                    }
                }
            }
            break;

        case proto::PacketType::STREAM_END:
            feed.setStreaming(false);
            previewAccepted = false;
            oledDirty = true;
            break;

        default:
            break;
    }
}

void handleMenuButton(const ButtonEvent& ev) {
    uint8_t count = 0;
    buildMenuItems(count);

    // Long DOWN exits menu (or back to root)
    if (ev.button == ButtonId::DOWN && ev.type == ButtonEventType::LONG_PRESS) {
        if (menuLevel != 0) {
            menuLevel = 0;
            menuIndex = 0;
        } else {
            screenMode = feed.hasContent() ? UiScreenMode::FEED : UiScreenMode::IDLE;
        }
        return;
    }

    if (menuLevel == 3) {
        // Brightness control
        if (ev.button == ButtonId::UP && ev.type == ButtonEventType::SHORT_CLICK) {
            int c = deviceCfg.oledContrast + 25;
            deviceCfg.oledContrast = (c > 255) ? 255 : c;
            oled.setContrast(deviceCfg.oledContrast);
        } else if (ev.button == ButtonId::DOWN && ev.type == ButtonEventType::SHORT_CLICK) {
            int c = deviceCfg.oledContrast - 25;
            deviceCfg.oledContrast = (c < 10) ? 10 : c;
            oled.setContrast(deviceCfg.oledContrast);
        } else if (ev.button == ButtonId::OK && ev.type == ButtonEventType::SHORT_CLICK) {
            buttons.saveDeviceConfig(deviceCfg);
            sendConfigState();
            menuLevel = 0;
            menuIndex = 4;
        }
        return;
    }

    if (menuLevel == 4) {
        if (ev.button == ButtonId::OK && ev.type == ButtonEventType::SHORT_CLICK) {
            menuLevel = 0;
            menuIndex = 5;
        }
        return;
    }

    if (ev.button == ButtonId::UP && ev.type == ButtonEventType::SHORT_CLICK && count > 0) {
        menuIndex = (menuIndex <= 0) ? (count - 1) : (menuIndex - 1);
    } else if (ev.button == ButtonId::DOWN && ev.type == ButtonEventType::SHORT_CLICK && count > 0) {
        menuIndex = (menuIndex + 1) % count;
    } else if (ev.button == ButtonId::OK && ev.type == ButtonEventType::SHORT_CLICK) {
        if (menuLevel == 0 && menuIndex < visibleMenuCount) {
            switch (visibleMenuIds[menuIndex]) {
                case 0:
                    if (subjectCount > 0) { menuLevel = 1; menuIndex = 0; }
                    break;
                case 1:
                    if (findSubject(activeSubjectId)) { menuLevel = 2; menuIndex = 0; }
                    break;
                case 2:
                    startVoiceRecording(true);
                    break;
                case 3:
                    deviceCfg.queryMode = (deviceCfg.queryMode + 1) % 3;
                    buttons.saveDeviceConfig(deviceCfg);
                    sendConfigState();
                    break;
                case 4:
                    menuLevel = 3;
                    break;
                case 5:
                    menuLevel = 4;
                    break;
            }
        } else if (menuLevel == 1 && menuIndex < subjectCount) {
            activeSubjectId = subjects[menuIndex].id;
            activeSubpromptId = proto::ID_NONE;
            refreshContextLabel();
            sendContextSelect();
            menuLevel = 0;
            menuIndex = 0;
        } else if (menuLevel == 2) {
            SubjectItem* s = findSubject(activeSubjectId);
            if (menuIndex == 0) {
                activeSubpromptId = proto::ID_NONE;
            } else if (s && (menuIndex - 1) < s->subCount) {
                activeSubpromptId = s->subs[menuIndex - 1].id;
            }
            refreshContextLabel();
            sendContextSelect();
            menuLevel = 0;
            menuIndex = 1;
        }
    }
}

void handleButtonEvents() {
    ButtonEvent ev;
    while (buttons.pollEvent(ev)) {
        oledDirty = true;

        // Boss key wake-up on ANY press
        if (screenMode == UiScreenMode::BOSS_BLANK) {
            if (ev.type == ButtonEventType::PRESSED) {
                oled.setPowerSave(false);
                screenMode = modeBeforeBoss;
            }
            continue;
        }

        // Active recording cancellation via DOWN
        if (screenMode == UiScreenMode::RECORDING) {
            if (ev.button == ButtonId::DOWN && ev.type == ButtonEventType::PRESSED) {
                audio.stopRecording(true);
                transport.sendFrame(proto::PacketType::AUDIO_CANCEL, nullptr, 0);
                voiceSubpromptPending = false;
                screenMode = feed.hasContent() ? UiScreenMode::FEED : UiScreenMode::IDLE;
                continue;
            }
            const bool holdMode = (deviceCfg.recordMode == static_cast<uint8_t>(proto::RecordMode::HOLD));
            if (ev.button == ButtonId::OK) {
                if ((holdMode && ev.type == ButtonEventType::RELEASED) ||
                    (!holdMode && ev.type == ButtonEventType::SHORT_CLICK)) {
                    const bool wasSubprompt = voiceSubpromptPending;
                    audio.stopRecording(false);
                    voiceSubpromptPending = false;
                    previewAccepted = false;
                    if (wasSubprompt || deviceCfg.queryMode != static_cast<uint8_t>(proto::QueryMode::TURBO)) {
                        enterWaiting("Распознаю");
                    } else {
                        enterWaiting("Думаю");
                    }
                }
            }
            continue;
        }

        // Waiting screen cancellation via DOWN
        if (screenMode == UiScreenMode::WAITING) {
            if (ev.button == ButtonId::DOWN && ev.type == ButtonEventType::SHORT_CLICK) {
                previewAccepted = false;
                transport.sendFrame(proto::PacketType::AUDIO_CANCEL, nullptr, 0);
                setScreenMode(feed.hasContent() ? UiScreenMode::FEED : UiScreenMode::IDLE);
            }
            continue;
        }

        // Prompt preview confirmation
        if (screenMode == UiScreenMode::PREVIEW) {
            if (ev.button == ButtonId::OK && ev.type == ButtonEventType::SHORT_CLICK) {
                previewAccepted = true;
                uint8_t act = 1;
                transport.sendFrame(proto::PacketType::PROMPT_CONFIRM, &act, 1);
                enterWaiting("Думаю");
            } else if (ev.button == ButtonId::DOWN && ev.type == ButtonEventType::SHORT_CLICK) {
                previewAccepted = false;
                uint8_t act = 0;
                transport.sendFrame(proto::PacketType::PROMPT_CONFIRM, &act, 1);
                transport.sendFrame(proto::PacketType::AUDIO_CANCEL, nullptr, 0);
                screenMode = feed.hasContent() ? UiScreenMode::FEED : UiScreenMode::IDLE;
            }
            continue;
        }

        // Menu mode
        if (screenMode == UiScreenMode::MENU) {
            handleMenuButton(ev);
            continue;
        }

        // IDLE / FEED modes:
        // Long UP -> Boss key (black screen OR clock disguise per uiLayout.bossMode)
        if (ev.button == ButtonId::UP && ev.type == ButtonEventType::LONG_PRESS) {
            modeBeforeBoss = screenMode;
            screenMode = UiScreenMode::BOSS_BLANK;
            oled.setPowerSave(uiLayout.bossMode == 0);
            oledDirty = true;
            continue;
        }

        // Long OK -> Compact Menu
        if (ev.button == ButtonId::OK && ev.type == ButtonEventType::LONG_PRESS) {
            menuLevel = 0;
            menuIndex = 0;
            screenMode = UiScreenMode::MENU;
            continue;
        }

        // Dynamic pixel scrolling on FEED based on deviceCfg.scrollLines (1..5 lines, 6 = Page 55px)
        if (screenMode == UiScreenMode::FEED) {
            const int stepPx = (deviceCfg.scrollLines >= 6)
                ? 55
                : (static_cast<int>(deviceCfg.scrollLines) * static_cast<int>(FeedViewer::LINE_HEIGHT));
            if (ev.button == ButtonId::UP && ev.type == ButtonEventType::SHORT_CLICK) {
                feed.scrollPixels(-stepPx);
                continue;
            }
            if (ev.button == ButtonId::DOWN && ev.type == ButtonEventType::SHORT_CLICK) {
                feed.scrollPixels(stepPx);
                continue;
            }
        }

        // OK starts recording based on mode
        const bool holdMode = (deviceCfg.recordMode == static_cast<uint8_t>(proto::RecordMode::HOLD));
        if (ev.button == ButtonId::OK) {
            if (holdMode && ev.type == ButtonEventType::PRESSED) {
                startVoiceRecording(false);
            } else if (!holdMode && ev.type == ButtonEventType::SHORT_CLICK) {
                startVoiceRecording(false);
            }
        }
    }
}
} // namespace

void setup() {
    Serial.begin(115200);
    delay(300);

    pinMode(BAT_ADC, INPUT);
    buttons.begin();
    deviceCfg = buttons.loadDeviceConfig();
    uiLayout = buttons.loadUiLayout();

    const bool feedOk = feed.begin();
    feed.setWordWrapMode(deviceCfg.wordWrapMode);
    const bool i2cOk = oled.begin(deviceCfg.oledContrast);
    audio.setMicSensitivity(static_cast<proto::MicSensitivity>(deviceCfg.micSensitivity));
    audio.setAudioCodec(deviceCfg.audioCodec);
    audio.setAudioTxMode(deviceCfg.audioTxMode);
    const bool i2sOk = audio.begin();

    transport.onFrameReceived(handleIncomingFrame);
    const bool bleOk = transport.begin();

    Serial.println("=== Voice AI Cheat: Stage 3.1 Firmware ===");
    Serial.printf("I2C:%s I2S:%s BLE:%s FEED:%s(%s) PSRAM_FREE:%luKB\n",
                  i2cOk ? "OK" : "ER",
                  i2sOk ? "OK" : "ER",
                  bleOk ? "OK" : "ER",
                  feedOk ? "OK" : "ER",
                  feed.isUsingPsram() ? "PSRAM" : "SRAM",
                  static_cast<unsigned long>(ESP.getFreePsram() / 1024));
}

void loop() {
    const uint32_t now = millis();

    buttons.update(now);
    handleButtonEvents();

    transport.poll();
    audio.poll();

    // Sync initial state on subscribe
    const bool subNow = transport.isSubscribed();
    if (subNow && !prevSubscribed) {
        sendConfigState();
        sendUiLayoutState();
        sendTelemetry();
        oledDirty = true;
    }
    prevSubscribed = subNow;

    sampleBatteryIfAllowed(now);

    // Safety timeout on WAITING — ALWAYS re-read fresh millis() to prevent uint32_t underflow!
    const uint32_t waitCheckMs = millis();
    if (screenMode == UiScreenMode::WAITING &&
        waitCheckMs >= waitingStartMs &&
        (waitCheckMs - waitingStartMs >= WAITING_TIMEOUT_MS)) {
        Serial.println("[UI] WAITING timeout (30s) -> isolated status notice");
        previewAccepted = false;
        feed.setStreaming(false);
        feed.clear(0);
        feed.scrollToTop();
        feed.setPlainText("Таймаут ответа");
        setScreenMode(UiScreenMode::FEED);
        oledDirty = true;
    }

    // Preview auto-send countdown (VERIFY_AUTO_2S gives 2.5s real reading time on OLED)
    uint8_t previewCountdown = 0;
    if (screenMode == UiScreenMode::PREVIEW && previewAutoSec > 0) {
        const uint32_t autoMs = (previewAutoSec == 2) ? 2500UL : (static_cast<uint32_t>(previewAutoSec) * 1000UL);
        const uint32_t elapsedMs = now - previewStartMs;
        if (elapsedMs >= autoMs) {
            previewAccepted = true;
            uint8_t act = 1;
            transport.sendFrame(proto::PacketType::PROMPT_CONFIRM, &act, 1);
            enterWaiting("Думаю");
        } else {
            previewCountdown = static_cast<uint8_t>((autoMs - elapsedMs + 999UL) / 1000UL);
        }
    }

    // Telemetry (skip during RF-silent AFTER_STOP recording!)
    const bool suppressBleDuringRec = audio.isRecording() && (deviceCfg.audioTxMode == proto::AUDIO_TX_AFTER_STOP);
    if (subNow && !suppressBleDuringRec && (now - lastTelemetryMs >= TELEMETRY_MS)) {
        lastTelemetryMs = now;
        sendTelemetry();
    }

    // Smooth feed scroll animation
    if (screenMode == UiScreenMode::FEED && feed.tickAnimation()) {
        oledDirty = true;
    }

    // OLED refresh: 100% STATIC screen during RECORDING (ZERO I2C transactions during voice capture!)
    const uint32_t oledNow = millis();
    const uint32_t sinceLastOled = (oledNow >= lastOledMs) ? (oledNow - lastOledMs) : 0;
    const bool skipStaticRecording = (screenMode == UiScreenMode::RECORDING && recScreenDrawn);
    const bool shouldRender = !skipStaticRecording && (
        (screenMode == UiScreenMode::RECORDING && !recScreenDrawn) ||
        (oledDirty && sinceLastOled >= OLED_MIN_FRAME_MS) ||
        (sinceLastOled >= OLED_REFRESH_MS)
    );
    if (shouldRender) {
        lastOledMs = oledNow;
        oledDirty = false;
        if (screenMode == UiScreenMode::RECORDING) {
            recScreenDrawn = true;
        }

        uint8_t mCount = 0;
        if (screenMode == UiScreenMode::MENU) {
            buildMenuItems(mCount);
        }

        UiSnapshot snap;
        snap.mode = screenMode;
        snap.bleConnected = transport.isConnected();
        snap.bleMtu = transport.getMtu();
        snap.bleRssi = transport.getRssi();
        snap.recordMode = (deviceCfg.recordMode == 1) ? proto::RecordMode::HOLD : proto::RecordMode::TOGGLE;
        snap.queryMode = static_cast<proto::QueryMode>(deviceCfg.queryMode);
        snap.contrast = deviceCfg.oledContrast;
        snap.voiceSubprompt = voiceSubpromptPending;
        snap.uiLayout = uiLayout;
        getLocalTime(snap.hour, snap.minute, snap.timeSynced);
        snap.batMv = currentBatMv;
        snap.batPct = currentBatPct;
        snap.contextLabel = contextLabel;
        snap.waitingLabel = waitingLabel;
        const uint32_t elNow = millis();
        snap.waitingElapsedMs = (screenMode == UiScreenMode::WAITING && elNow >= waitingStartMs)
            ? (elNow - waitingStartMs)
            : 0;
        snap.previewText = previewBuf;
        snap.previewCountdownSec = previewCountdown;
        snap.recording = audio.isRecording();
        snap.recDurationMs = audio.getRecordingDurationMs();
        snap.chunksSent = audio.getChunksSent();
        snap.droppedChunks = audio.getDroppedChunks();
        snap.micRms = audio.getMicRms();
        snap.upHeld = buttons.isHeld(ButtonId::UP);
        snap.okHeld = buttons.isHeld(ButtonId::OK);
        snap.dnHeld = buttons.isHeld(ButtonId::DOWN);
        snap.i2cOk = oled.isI2cOk();
        snap.i2sOk = audio.isI2sOk();
        snap.psramFreeKb = ESP.getFreePsram() / 1024;
        snap.filteredBounces = buttons.getTotalFilteredBounces();
        snap.menuLevel = menuLevel;
        snap.menuIndex = menuIndex;
        snap.menuCheckedIndex = menuCheckedIdx;
        snap.menuItems = menuPtrs;
        snap.menuItemCount = mCount;
        oled.render(snap, feed);
    }

    if (now - lastSerialMs >= SERIAL_MS) {
        lastSerialMs = now;
        Serial.printf("BLE:%d MTU:%u RSSI:%d MODE:%u REC:%d CHK:%lu DRP:%lu RMS:%.1f PSRAM:%luKB\n",
                      transport.isConnected() ? 1 : 0,
                      transport.getMtu(),
                      transport.getRssi(),
                      static_cast<unsigned>(screenMode),
                      audio.isRecording() ? 1 : 0,
                      static_cast<unsigned long>(audio.getChunksSent()),
                      static_cast<unsigned long>(audio.getDroppedChunks()),
                      audio.getMicRms(),
                      static_cast<unsigned long>(ESP.getFreePsram() / 1024));
    }
}
