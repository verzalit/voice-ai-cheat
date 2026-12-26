package com.voiceaicheat.app.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Mirror of firmware/include/protocol.h (v0.2).
 * Frame: [MAGIC: 0xAA 0x55][TYPE: 1B][SEQ: 2B LE][LEN: 2B LE][PAYLOAD: LEN B][CRC16-CCITT: 2B LE]
 */
object ProtocolCodec {
    const val MAGIC_0: Byte = 0xAA.toByte()
    const val MAGIC_1: Byte = 0x55.toByte()
    const val HEADER_SIZE = 7
    const val CRC_SIZE = 2
    const val OVERHEAD_SIZE = HEADER_SIZE + CRC_SIZE
    const val MAX_PAYLOAD_SIZE = 512

    const val TYPE_AUDIO_START: Byte = 0x01
    const val TYPE_AUDIO_CHUNK: Byte = 0x02
    const val TYPE_AUDIO_STOP: Byte = 0x03
    const val TYPE_CONFIG_SET: Byte = 0x10
    const val TYPE_CONFIG_GET: Byte = 0x11
    const val TYPE_CONFIG_STATE: Byte = 0x12
    const val TYPE_DISPLAY_TEXT: Byte = 0x20
    const val TYPE_TELEMETRY: Byte = 0x30

    const val RECORD_MODE_TOGGLE: Int = 0
    const val RECORD_MODE_HOLD: Int = 1

    const val CODEC_IMA_ADPCM: Int = 1

    data class Frame(
        val type: Byte,
        val seq: Int,
        val payload: ByteArray
    )

    data class AudioStartPayload(
        val sampleRate: Int,
        val codec: Int,
        val blockSamples: Int
    )

    data class AudioStopPayload(
        val totalChunks: Long,
        val totalBytes: Long,
        val durationMs: Long,
        val droppedChunks: Long,
        val cancelled: Boolean
    )

    data class DeviceConfig(
        val recordMode: Int = RECORD_MODE_TOGGLE,
        val pressDebounceMs: Int = 25,
        val releaseDebounceMs: Int = 90,
        val longPressMs: Int = 550,
        val oledContrast: Int = 180
    )

    data class TelemetryPayload(
        val uptimeSeconds: Long,
        val psramFreeKb: Long,
        val rssiDbm: Int,
        val state: Int
    )

    fun crc16Ccitt(data: ByteArray, offset: Int = 0, length: Int = data.size - offset, init: Int = 0xFFFF): Int {
        var crc = init and 0xFFFF
        for (i in offset until offset + length) {
            crc = crc xor ((data[i].toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if ((crc and 0x8000) != 0) {
                    ((crc shl 1) xor 0x1021) and 0xFFFF
                } else {
                    (crc shl 1) and 0xFFFF
                }
            }
        }
        return crc
    }

    fun buildFrame(type: Byte, seq: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        require(payload.size <= MAX_PAYLOAD_SIZE) { "Payload exceeds $MAX_PAYLOAD_SIZE bytes" }
        val buf = ByteBuffer.allocate(OVERHEAD_SIZE + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(MAGIC_0)
        buf.put(MAGIC_1)
        buf.put(type)
        buf.putShort((seq and 0xFFFF).toShort())
        buf.putShort((payload.size and 0xFFFF).toShort())
        buf.put(payload)
        val arr = buf.array()
        val crc = crc16Ccitt(arr, offset = 2, length = 5 + payload.size)
        arr[7 + payload.size] = (crc and 0xFF).toByte()
        arr[8 + payload.size] = ((crc ushr 8) and 0xFF).toByte()
        return arr
    }

    fun encodeConfigSet(cfg: DeviceConfig): ByteArray {
        val buf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(cfg.recordMode.toByte())
        buf.putShort(cfg.pressDebounceMs.toShort())
        buf.putShort(cfg.releaseDebounceMs.toShort())
        buf.putShort(cfg.longPressMs.toShort())
        buf.put(cfg.oledContrast.toByte())
        return buf.array()
    }

    fun decodeAudioStart(payload: ByteArray): AudioStartPayload? {
        if (payload.size < 7) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val rate = buf.int
        val codec = buf.get().toInt() and 0xFF
        val blockSamples = buf.short.toInt() and 0xFFFF
        return AudioStartPayload(rate, codec, blockSamples)
    }

    fun decodeAudioStop(payload: ByteArray): AudioStopPayload? {
        if (payload.size < 12) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val totalChunks = buf.int.toLong() and 0xFFFFFFFFL
        val totalBytes = buf.int.toLong() and 0xFFFFFFFFL
        val durationMs = buf.int.toLong() and 0xFFFFFFFFL
        val dropped = if (payload.size >= 16) buf.int.toLong() and 0xFFFFFFFFL else 0L
        val cancelled = if (payload.size >= 17) (buf.get().toInt() != 0) else false
        return AudioStopPayload(totalChunks, totalBytes, durationMs, dropped, cancelled)
    }

    fun decodeConfigState(payload: ByteArray): DeviceConfig? {
        if (payload.size < 8) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val mode = buf.get().toInt() and 0xFF
        val press = buf.short.toInt() and 0xFFFF
        val release = buf.short.toInt() and 0xFFFF
        val longMs = buf.short.toInt() and 0xFFFF
        val contrast = buf.get().toInt() and 0xFF
        return DeviceConfig(mode, press, release, longMs, contrast)
    }

    fun decodeTelemetry(payload: ByteArray): TelemetryPayload? {
        if (payload.size < 10) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val uptime = buf.int.toLong() and 0xFFFFFFFFL
        val psramFreeKb = buf.int.toLong() and 0xFFFFFFFFL
        val rssi = buf.get().toInt() // signed byte
        val state = buf.get().toInt() and 0xFF
        return TelemetryPayload(uptime, psramFreeKb, rssi, state)
    }

    class FrameParser {
        private enum class State {
            WAIT_MAGIC_0,
            WAIT_MAGIC_1,
            READ_HEADER,
            READ_PAYLOAD,
            READ_CRC_0,
            READ_CRC_1
        }

        private var state = State.WAIT_MAGIC_0
        private val header = ByteArray(5)
        private var headerPos = 0
        private var expectedLen = 0
        private var payloadPos = 0
        private val payload = ByteArray(MAX_PAYLOAD_SIZE)
        private var crcLow = 0

        var crcErrors: Long = 0L
            private set
        var lengthErrors: Long = 0L
            private set

        fun reset() {
            state = State.WAIT_MAGIC_0
            headerPos = 0
            expectedLen = 0
            payloadPos = 0
            crcLow = 0
        }

        fun resetCounters() {
            crcErrors = 0L
            lengthErrors = 0L
        }

        fun feedBytes(data: ByteArray, onFrame: (Frame) -> Unit) {
            for (b in data) {
                feedByte(b)?.let(onFrame)
            }
        }

        fun feedByte(byte: Byte): Frame? {
            when (state) {
                State.WAIT_MAGIC_0 -> {
                    if (byte == MAGIC_0) state = State.WAIT_MAGIC_1
                }
                State.WAIT_MAGIC_1 -> {
                    if (byte == MAGIC_1) {
                        headerPos = 0
                        state = State.READ_HEADER
                    } else if (byte != MAGIC_0) {
                        state = State.WAIT_MAGIC_0
                    }
                }
                State.READ_HEADER -> {
                    header[headerPos++] = byte
                    if (headerPos >= 5) {
                        expectedLen = (header[3].toInt() and 0xFF) or ((header[4].toInt() and 0xFF) shl 8)
                        if (expectedLen > MAX_PAYLOAD_SIZE) {
                            lengthErrors++
                            reset()
                            return null
                        }
                        payloadPos = 0
                        state = if (expectedLen == 0) State.READ_CRC_0 else State.READ_PAYLOAD
                    }
                }
                State.READ_PAYLOAD -> {
                    payload[payloadPos++] = byte
                    if (payloadPos >= expectedLen) {
                        state = State.READ_CRC_0
                    }
                }
                State.READ_CRC_0 -> {
                    crcLow = byte.toInt() and 0xFF
                    state = State.READ_CRC_1
                }
                State.READ_CRC_1 -> {
                    val rxCrc = crcLow or ((byte.toInt() and 0xFF) shl 8)
                    var calc = crc16Ccitt(header, 0, 5, 0xFFFF)
                    if (expectedLen > 0) {
                        calc = crc16Ccitt(payload, 0, expectedLen, calc)
                    }
                    state = State.WAIT_MAGIC_0
                    if (rxCrc != calc) {
                        crcErrors++
                        return null
                    }
                    val type = header[0]
                    val seq = (header[1].toInt() and 0xFF) or ((header[2].toInt() and 0xFF) shl 8)
                    val outPayload = payload.copyOf(expectedLen)
                    return Frame(type, seq, outPayload)
                }
            }
            return null
        }
    }
}
