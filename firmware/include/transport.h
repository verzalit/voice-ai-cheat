#pragma once

#include <stddef.h>
#include <stdint.h>
#include <functional>
#include "protocol.h"

// Transport-independent abstraction (BLE 5.0 NimBLE now, Wi-Fi TCP/WebSocket later)
class ITransport {
public:
    using FrameCallback = std::function<void(const proto::ParsedFrame& frame)>;

    virtual ~ITransport() = default;

    // Initialize underlying radio/socket stack
    virtual bool begin() = 0;

    // Send an encoded binary frame (handles MTU fragmentation internally)
    virtual bool sendFrame(proto::PacketType type, const uint8_t* payload, uint16_t len) = 0;

    // Register callback invoked for each valid CRC-checked incoming frame
    virtual void onFrameReceived(FrameCallback cb) = 0;

    // Connection and link status
    virtual bool isConnected() const = 0;
    virtual uint16_t getMtu() const = 0;
    virtual int8_t getRssi() const { return -128; }

    // Periodic maintenance called from main loop (if needed by transport)
    virtual void poll() {}
};
