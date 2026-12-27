#include "ble_transport.h"
#include <string.h>

namespace {

class ServerCallbacks : public NimBLEServerCallbacks {
public:
    explicit ServerCallbacks(BleTransport* owner) : owner_(owner) {}

    void onConnect(NimBLEServer* /*pServer*/, NimBLEConnInfo& connInfo) override {
        owner_->handleConnect(connInfo.getConnHandle());
    }

    void onDisconnect(NimBLEServer* /*pServer*/, NimBLEConnInfo& /*connInfo*/, int reason) override {
        Serial.printf("[BLE] Disconnected (reason=%d), restarting advertising\n", reason);
        owner_->handleDisconnect();
    }

    void onMTUChange(uint16_t MTU, NimBLEConnInfo& /*connInfo*/) override {
        owner_->handleMtuChange(MTU);
    }

    void onPhyUpdate(NimBLEConnInfo& /*connInfo*/, uint8_t txPhy, uint8_t rxPhy) override {
        Serial.printf("[BLE] PHY updated: TX=%uM RX=%uM\n", txPhy, rxPhy);
    }

private:
    BleTransport* owner_;
};

class TxCharCallbacks : public NimBLECharacteristicCallbacks {
public:
    explicit TxCharCallbacks(BleTransport* owner) : owner_(owner) {}

    void onSubscribe(NimBLECharacteristic* /*pChar*/, NimBLEConnInfo& /*connInfo*/, uint16_t subValue) override {
        owner_->handleSubscribe(subValue);
    }

private:
    BleTransport* owner_;
};

class RxCharCallbacks : public NimBLECharacteristicCallbacks {
public:
    explicit RxCharCallbacks(BleTransport* owner) : owner_(owner) {}

    void onWrite(NimBLECharacteristic* pChar, NimBLEConnInfo& /*connInfo*/) override {
        const std::string val = pChar->getValue();
        if (!val.empty()) {
            owner_->handleRxData(reinterpret_cast<const uint8_t*>(val.data()), val.size());
        }
    }

private:
    BleTransport* owner_;
};

static ServerCallbacks* gServerCb = nullptr;
static TxCharCallbacks* gTxCb = nullptr;
static RxCharCallbacks* gRxCb = nullptr;

} // namespace

bool BleTransport::begin() {
    txMutex_ = xSemaphoreCreateMutex();
    rxMutex_ = xSemaphoreCreateMutex();
    if (!txMutex_ || !rxMutex_) {
        Serial.println("[BLE] Failed to create mutexes");
        return false;
    }

    rxQueue_ = static_cast<QueuedFrame*>(ps_malloc(sizeof(QueuedFrame) * kRxQueueDepth));
    if (!rxQueue_) {
        rxQueue_ = static_cast<QueuedFrame*>(malloc(sizeof(QueuedFrame) * kRxQueueDepth));
    }
    if (!rxQueue_) {
        Serial.println("[BLE] Failed to allocate RX queue");
        return false;
    }
    memset(rxQueue_, 0, sizeof(QueuedFrame) * kRxQueueDepth);

    NimBLEDevice::init(ble_cfg::DEVICE_NAME);
    NimBLEDevice::setMTU(ble_cfg::TARGET_MTU);
    NimBLEDevice::setPower(ESP_PWR_LVL_P6); // Reduced from P9 to avoid 3V3 dip & TX mbuf saturation

    server_ = NimBLEDevice::createServer();
    gServerCb = new ServerCallbacks(this);
    server_->setCallbacks(gServerCb);
    server_->advertiseOnDisconnect(true);

    NimBLEService* service = server_->createService(ble_cfg::SERVICE_UUID);

    txChar_ = service->createCharacteristic(
        ble_cfg::TX_CHAR_UUID,
        NIMBLE_PROPERTY::NOTIFY
    );
    gTxCb = new TxCharCallbacks(this);
    txChar_->setCallbacks(gTxCb);

    rxChar_ = service->createCharacteristic(
        ble_cfg::RX_CHAR_UUID,
        NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR
    );
    gRxCb = new RxCharCallbacks(this);
    rxChar_->setCallbacks(gRxCb);

    // NimBLE 2.x automatically starts services when the server starts

    NimBLEAdvertising* adv = NimBLEDevice::getAdvertising();
    adv->setName(ble_cfg::DEVICE_NAME);
    adv->addServiceUUID(ble_cfg::SERVICE_UUID);
    adv->enableScanResponse(true);
    adv->setPreferredParams(0x06, 0x12); // 7.5ms .. 22.5ms fast audio throughput
    adv->start();

    Serial.printf("[BLE] Advertising as \"%s\" (target MTU=%u)\n",
                  ble_cfg::DEVICE_NAME, ble_cfg::TARGET_MTU);
    return true;
}

void BleTransport::onFrameReceived(FrameCallback cb) {
    frameCb_ = std::move(cb);
}

void BleTransport::handleConnect(uint16_t connHandle) {
    connHandle_ = connHandle;
    connected_ = true;
    subscribed_ = false;
    mtu_ = 23;
    phyRequested_ = false;
    if (xSemaphoreTake(txMutex_, pdMS_TO_TICKS(100)) == pdTRUE) {
        txSeq_ = 0;
        xSemaphoreGive(txMutex_);
    }
    Serial.printf("[BLE] Connected (handle=%u)\n", connHandle);

    // Request BLE 5.0 2M PHY (peer falls back to 1M if unsupported)
    if (server_ != nullptr) {
        server_->updatePhy(connHandle,
                           BLE_GAP_LE_PHY_2M_MASK,
                           BLE_GAP_LE_PHY_2M_MASK,
                           BLE_GAP_LE_PHY_CODED_ANY);
        phyRequested_ = true;
    }
}

void BleTransport::handleDisconnect() {
    connected_ = false;
    subscribed_ = false;
    connHandle_ = BLE_HS_CONN_HANDLE_NONE;
    mtu_ = 23;
    phyRequested_ = false;

    if (xSemaphoreTake(rxMutex_, pdMS_TO_TICKS(50)) == pdTRUE) {
        parser_.reset();
        xSemaphoreGive(rxMutex_);
    }
    if (xSemaphoreTake(txMutex_, pdMS_TO_TICKS(100)) == pdTRUE) {
        txSeq_ = 0;
        xSemaphoreGive(txMutex_);
    }

    NimBLEDevice::startAdvertising();
}

void BleTransport::handleMtuChange(uint16_t mtu) {
    mtu_ = mtu;
    Serial.printf("[BLE] MTU updated: %u (max chunk=%u)\n", mtu, (mtu > 3) ? (mtu - 3) : 20);
}

void BleTransport::handleSubscribe(uint16_t subValue) {
    const bool en = (subValue != 0);
    if (en && !subscribed_) {
        if (xSemaphoreTake(txMutex_, pdMS_TO_TICKS(100)) == pdTRUE) {
            txSeq_ = 0;
            xSemaphoreGive(txMutex_);
        }
    }
    subscribed_ = en;
    Serial.printf("[BLE] TX notify %s (txSeq reset)\n", subscribed_ ? "ENABLED" : "DISABLED");
}

void BleTransport::handleRxData(const uint8_t* data, size_t len) {
    if (!data || len == 0 || !rxQueue_) return;

    if (xSemaphoreTake(rxMutex_, pdMS_TO_TICKS(50)) != pdTRUE) {
        return;
    }

    const uint32_t crcBefore = parser_.getCrcErrors();
    proto::ParsedFrame parsed;
    for (size_t i = 0; i < len; ++i) {
        if (parser_.feed(data[i], parsed)) {
            const uint8_t nextTail = static_cast<uint8_t>((rxTail_ + 1) % kRxQueueDepth);
            if (nextTail == rxHead_) {
                // Drop oldest frame if main loop is momentarily behind
                rxHead_ = static_cast<uint8_t>((rxHead_ + 1) % kRxQueueDepth);
                Serial.println("[BLE] RX queue full, dropped oldest frame");
            }
            QueuedFrame& slot = rxQueue_[rxTail_];
            slot.type = parsed.type;
            slot.seq = parsed.seq;
            slot.len = parsed.len;
            if (parsed.len > 0 && parsed.payload != nullptr) {
                memcpy(slot.payload, parsed.payload, parsed.len);
            }
            rxTail_ = nextTail;
        }
    }
    if (parser_.getCrcErrors() != crcBefore) {
        Serial.printf("[BLE] RX CRC FAIL (total=%lu)\n",
                      static_cast<unsigned long>(parser_.getCrcErrors()));
    }

    xSemaphoreGive(rxMutex_);
}

void BleTransport::poll() {
    if (!rxQueue_) return;
    while (true) {
        QueuedFrame frame;
        bool hasFrame = false;

        if (xSemaphoreTake(rxMutex_, 0) == pdTRUE) {
            if (rxHead_ != rxTail_) {
                frame = rxQueue_[rxHead_];
                rxHead_ = static_cast<uint8_t>((rxHead_ + 1) % kRxQueueDepth);
                hasFrame = true;
            }
            xSemaphoreGive(rxMutex_);
        }

        if (!hasFrame) break;

        if (frameCb_) {
            proto::ParsedFrame pf;
            pf.type = frame.type;
            pf.seq = frame.seq;
            pf.len = frame.len;
            pf.payload = (frame.len > 0) ? frame.payload : nullptr;
            frameCb_(pf);
        }
    }
}

bool BleTransport::sendFrame(proto::PacketType type, const uint8_t* payload, uint16_t len) {
    if (txMutex_ == nullptr || txChar_ == nullptr) {
        return false;
    }
    // Atomic SEQ assignment + framing + full fragmented notify under single mutex
    if (xSemaphoreTake(txMutex_, pdMS_TO_TICKS(200)) != pdTRUE) {
        return false;
    }

    if (!connected_ || !subscribed_) {
        xSemaphoreGive(txMutex_);
        return false;
    }

    const uint16_t seq = txSeq_;
    const size_t total = proto::buildFrame(type, seq, payload, len, txBuf_, sizeof(txBuf_));
    if (total == 0) {
        xSemaphoreGive(txMutex_);
        return false;
    }

    const size_t maxChunk = (mtu_ > 3) ? static_cast<size_t>(mtu_ - 3) : 20U;
    bool ok = true;
    size_t offset = 0;

    while (offset < total) {
        if (!connected_ || !subscribed_) {
            ok = false;
            break;
        }
        const size_t chunkLen = ((total - offset) < maxChunk) ? (total - offset) : maxChunk;
        txChar_->setValue(&txBuf_[offset], chunkLen);

        bool sent = false;
        for (int attempt = 0; attempt < 3; ++attempt) {
            if (txChar_->notify()) {
                sent = true;
                break;
            }
            vTaskDelay(pdMS_TO_TICKS(2));
        }
        if (!sent) {
            ok = false;
            break;
        }
        offset += chunkLen;
        if (offset < total) {
            vTaskDelay(pdMS_TO_TICKS(2));
        }
    }

    // Commit SEQ whenever ANY byte was sent to BLE stack so a partial retry never duplicates seq
    if (ok || offset > 0) {
        txSeq_ = static_cast<uint16_t>(seq + 1);
    }
    if (!ok) {
        Serial.printf("[BLE] TX FAIL type=0x%02X seq=%u offset=%u/%u\n",
                      static_cast<unsigned>(type),
                      static_cast<unsigned>(seq),
                      static_cast<unsigned>(offset),
                      static_cast<unsigned>(total));
    }

    xSemaphoreGive(txMutex_);
    return ok;
}

int8_t BleTransport::getRssi() const {
    if (!connected_ || connHandle_ == BLE_HS_CONN_HANDLE_NONE) {
        return -128;
    }
    int8_t rssi = -128;
    if (ble_gap_conn_rssi(connHandle_, &rssi) != 0) {
        return -128;
    }
    return rssi;
}
