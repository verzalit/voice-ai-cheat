package com.voiceaicheat.app.ble

import java.util.UUID

object BleConstants {
    const val DEVICE_NAME = "VoiceAI-Cheat"
    val SERVICE_UUID: UUID = UUID.fromString("7a540001-b5a3-f393-e0a9-e50e24dcca9e")
    val TX_CHAR_UUID: UUID = UUID.fromString("7a540002-b5a3-f393-e0a9-e50e24dcca9e") // Notify
    val RX_CHAR_UUID: UUID = UUID.fromString("7a540003-b5a3-f393-e0a9-e50e24dcca9e") // Write / Write NR
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    const val TARGET_MTU = 517
}
