#include <Arduino.h>
#include <string.h>
#include "pins.h"
#include "protocol.h"
#include "ble_transport.h"
#include "button_manager.h"
#include "audio_streamer.h"
#include "ui_oled.h"

namespace {
constexpr uint32_t OLED_REFRESH_MS = 60;
constexpr uint32_t TELEMETRY_MS    = 1000;
constexpr uint32_t SERIAL_MS       = 1000;

BleTransport transport;
ButtonManager buttons;
AudioStreamer audio(transport);
UiOled oled;

proto::DeviceConfig deviceCfg;
char displayTextBuf[proto::MAX_PAYLOAD_SIZE + 1] = {};
bool showingText = false;
bool prevSubscribed = false;
bool oledDirty = true;

uint32_t lastOledMs = 0;
uint32_t lastTelemetryMs = 0;
uint32_t lastSerialMs = 0;

void sendConfigState() {
    uint8_t payload[8];
    const size_t len = proto::encodeConfigState(deviceCfg, payload);
    transport.sendFrame(proto::PacketType::CONFIG_STATE, payload, static_cast<uint16_t>(len));
}

void sendTelemetry() {
    proto::DeviceState st = proto::DeviceState::IDLE;
    if (audio.isRecording()) {
        st = proto::DeviceState::RECORDING;
    } else if (showingText) {
        st = proto::DeviceState::SHOWING_TEXT;
    }

    uint8_t payload[10];
    const size_t len = proto::encodeTelemetry(
        millis() / 1000,
        ESP.getFreePsram() / 1024,
        transport.getRssi(),
        st,
        payload
    );
    transport.sendFrame(proto::PacketType::TELEMETRY, payload, static_cast<uint16_t>(len));
}

void handleIncomingFrame(const proto::ParsedFrame& frame) {
    const auto type = static_cast<proto::PacketType>(frame.type);
    switch (type) {
        case proto::PacketType::CONFIG_SET: {
            proto::DeviceConfig incoming;
            if (proto::decodeConfigSet(frame.payload, frame.len, incoming)) {
                if (buttons.saveDeviceConfig(incoming)) {
                    deviceCfg = buttons.loadDeviceConfig();
                    oled.setContrast(deviceCfg.oledContrast);
                    oledDirty = true;
                    Serial.printf("[CFG] Saved: mode=%u press=%u release=%u long=%u contrast=%u\n",
                                  deviceCfg.recordMode,
                                  deviceCfg.pressDebounceMs,
                                  deviceCfg.releaseDebounceMs,
                                  deviceCfg.longPressMs,
                                  deviceCfg.oledContrast);
                    sendConfigState();
                }
            }
            break;
        }

        case proto::PacketType::CONFIG_GET:
            sendConfigState();
            break;

        case proto::PacketType::DISPLAY_TEXT: {
            if (frame.len == 0 || frame.payload == nullptr) {
                displayTextBuf[0] = '\0';
                showingText = false;
            } else {
                const size_t copyLen = (frame.len < proto::MAX_PAYLOAD_SIZE)
                    ? frame.len
                    : proto::MAX_PAYLOAD_SIZE;
                memcpy(displayTextBuf, frame.payload, copyLen);
                displayTextBuf[copyLen] = '\0';
                showingText = true;
                Serial.printf("[OLED] DISPLAY_TEXT (%uB): %s\n",
                              static_cast<unsigned>(copyLen), displayTextBuf);
            }
            oledDirty = true;
            break;
        }

        default:
            Serial.printf("[PROTO] Ignored packet type=0x%02X len=%u\n", frame.type, frame.len);
            break;
    }
}

void handleButtonEvents() {
    ButtonEvent ev;
    while (buttons.pollEvent(ev)) {
        oledDirty = true;
        Serial.printf("[BTN] %s %s | t=%lums | flt=%lu\n",
                      buttonIdName(ev.button),
                      buttonEventName(ev.type),
                      static_cast<unsigned long>(ev.timestampMs),
                      static_cast<unsigned long>(buttons.getTotalFilteredBounces()));

        const bool holdMode = (deviceCfg.recordMode == static_cast<uint8_t>(proto::RecordMode::HOLD));

        // Cancel active recording with DOWN
        if (ev.button == ButtonId::DOWN && ev.type == ButtonEventType::PRESSED && audio.isRecording()) {
            audio.stopRecording(true);
            continue;
        }

        // Dismiss DISPLAY_TEXT on UP/DOWN click when idle
        if (showingText && !audio.isRecording() &&
            (ev.button == ButtonId::UP || ev.button == ButtonId::DOWN) &&
            ev.type == ButtonEventType::SHORT_CLICK) {
            showingText = false;
            displayTextBuf[0] = '\0';
            continue;
        }

        // OK button controls recording based on configured mode
        if (ev.button == ButtonId::OK) {
            if (holdMode) {
                if (ev.type == ButtonEventType::PRESSED && !audio.isRecording()) {
                    showingText = false;
                    audio.startRecording();
                } else if (ev.type == ButtonEventType::RELEASED && audio.isRecording()) {
                    audio.stopRecording(false);
                }
            } else {
                // TOGGLE mode (default)
                if (ev.type == ButtonEventType::SHORT_CLICK) {
                    if (!audio.isRecording()) {
                        showingText = false;
                        audio.startRecording();
                    } else {
                        audio.stopRecording(false);
                    }
                }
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

    const bool i2cOk = oled.begin(deviceCfg.oledContrast);
    const bool i2sOk = audio.begin();

    transport.onFrameReceived(handleIncomingFrame);
    const bool bleOk = transport.begin();

    Serial.println("=== Voice AI Cheat: Stage 1 Firmware ===");
    Serial.printf("PSRAM: total=%luB free=%luB\n",
                  static_cast<unsigned long>(ESP.getPsramSize()),
                  static_cast<unsigned long>(ESP.getFreePsram()));
    Serial.printf("I2C OLED: %s | I2S INMP441: %s | BLE: %s\n",
                  i2cOk ? "OK" : "ERR",
                  i2sOk ? "OK" : "ERR",
                  bleOk ? "OK" : "ERR");
    Serial.printf("NVS CFG: mode=%u press=%u release=%u long=%u contrast=%u\n",
                  deviceCfg.recordMode,
                  deviceCfg.pressDebounceMs,
                  deviceCfg.releaseDebounceMs,
                  deviceCfg.longPressMs,
                  deviceCfg.oledContrast);
}

void loop() {
    const uint32_t now = millis();

    // 1) Fixed 10ms button poll & asymmetric debounce
    buttons.update(now);
    handleButtonEvents();

    // 2) Transport RX dispatch & audio TX drain
    transport.poll();
    audio.poll();

    // Sync initial config to app once TX notifications are enabled
    const bool subNow = transport.isSubscribed();
    if (subNow && !prevSubscribed) {
        sendConfigState();
        sendTelemetry();
        oledDirty = true;
    }
    prevSubscribed = subNow;

    // 3) Periodic telemetry over BLE
    if (subNow && (now - lastTelemetryMs >= TELEMETRY_MS)) {
        lastTelemetryMs = now;
        sendTelemetry();
    }

    // 4) OLED refresh
    if (oledDirty || (now - lastOledMs >= OLED_REFRESH_MS)) {
        lastOledMs = now;
        oledDirty = false;

        UiSnapshot snap;
        snap.bleConnected = transport.isConnected();
        snap.bleMtu = transport.getMtu();
        snap.bleRssi = transport.getRssi();
        snap.recordMode = (deviceCfg.recordMode == static_cast<uint8_t>(proto::RecordMode::HOLD))
            ? proto::RecordMode::HOLD
            : proto::RecordMode::TOGGLE;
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
        snap.displayText = showingText ? displayTextBuf : nullptr;
        oled.render(snap);
    }

    // 5) Periodic Serial log
    if (now - lastSerialMs >= SERIAL_MS) {
        lastSerialMs = now;
        Serial.printf("BLE:%d MTU:%u RSSI:%d REC:%d CHK:%lu DRP:%lu RMS:%.1f FLT:%lu PSRAM_FREE:%luKB\n",
                      transport.isConnected() ? 1 : 0,
                      transport.getMtu(),
                      transport.getRssi(),
                      audio.isRecording() ? 1 : 0,
                      static_cast<unsigned long>(audio.getChunksSent()),
                      static_cast<unsigned long>(audio.getDroppedChunks()),
                      audio.getMicRms(),
                      static_cast<unsigned long>(buttons.getTotalFilteredBounces()),
                      static_cast<unsigned long>(ESP.getFreePsram() / 1024));
    }
}
