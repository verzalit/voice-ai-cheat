#pragma once

#include <Arduino.h>
#include <NimBLEDevice.h>
#include <freertos/FreeRTOS.h>
#include <freertos/semphr.h>
#include "transport.h"

namespace ble_cfg {
constexpr const char* DEVICE_NAME  = "VoiceAI-Cheat";
constexpr const char* SERVICE_UUID = "7a540001-b5a3-f393-e0a9-e50e24dcca9e";
constexpr const char* TX_CHAR_UUID = "7a540002-b5a3-f393-e0a9-e50e24dcca9e"; // ESP32 -> Phone (Notify)
constexpr const char* RX_CHAR_UUID = "7a540003-b5a3-f393-e0a9-e50e24dcca9e"; // Phone -> ESP32 (Write / Write NR)
constexpr uint16_t TARGET_MTU      = 517;
} // namespace ble_cfg

class BleTransport : public ITransport {
public:
    BleTransport() = default;
    ~BleTransport() override = default;

    bool begin() override;
    bool sendFrame(proto::PacketType type, const uint8_t* payload, uint16_t len) override;
    void onFrameReceived(FrameCallback cb) override;
    bool isConnected() const override { return connected_; }
    bool isSubscribed() const { return subscribed_; }
    uint16_t getMtu() const override { return mtu_; }
    int8_t getRssi() const override;
    void poll() override;

    uint32_t getCrcErrors() const { return parser_.getCrcErrors(); }
    uint32_t getTxSeq() const { return txSeq_; }

    void handleConnect(uint16_t connHandle);
    void handleDisconnect();
    void handleMtuChange(uint16_t mtu);
    void handleSubscribe(uint16_t subValue);
    void handleRxData(const uint8_t* data, size_t len);

private:
    struct QueuedFrame {
        uint8_t type = 0;
        uint16_t seq = 0;
        uint16_t len = 0;
        uint8_t payload[proto::MAX_PAYLOAD_SIZE];
    };

    static constexpr uint8_t kRxQueueDepth = 64; // ~96 KB in PSRAM prevents drops during OLED I2C redraw

    NimBLEServer* server_ = nullptr;
    NimBLECharacteristic* txChar_ = nullptr;
    NimBLECharacteristic* rxChar_ = nullptr;

    volatile bool connected_ = false;
    volatile bool subscribed_ = false;
    volatile uint16_t connHandle_ = BLE_HS_CONN_HANDLE_NONE;
    volatile uint16_t mtu_ = 23;
    volatile bool phyRequested_ = false;

    uint16_t txSeq_ = 0;
    uint8_t txBuf_[proto::MAX_FRAME_SIZE] = {};
    SemaphoreHandle_t txMutex_ = nullptr;

    proto::FrameParser parser_;
    SemaphoreHandle_t rxMutex_ = nullptr;
    QueuedFrame* rxQueue_ = nullptr; // Allocated in PSRAM to keep internal SRAM free
    uint8_t rxHead_ = 0;
    uint8_t rxTail_ = 0;

    FrameCallback frameCb_;
};
