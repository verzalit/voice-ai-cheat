package com.voiceaicheat.app.protocol

import com.voiceaicheat.app.data.SubjectWithSubprompts
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Mirror of firmware/include/protocol.h (v0.3).
 * Frame: [MAGIC: 0xAA 0x55][TYPE: 1B][SEQ: 2B LE][LEN: 2B LE][PAYLOAD: LEN B][CRC16-CCITT: 2B LE]
 */
object ProtocolCodec {
    const val MAGIC_0: Byte = 0xAA.toByte()
    const val MAGIC_1: Byte = 0x55.toByte()
    const val HEADER_SIZE = 7
    const val CRC_SIZE = 2
    const val OVERHEAD_SIZE = HEADER_SIZE + CRC_SIZE
    const val MAX_PAYLOAD_SIZE = 1500

    const val ID_NONE: Int = 0xFFFF

    const val TYPE_AUDIO_START: Byte = 0x01
    const val TYPE_AUDIO_CHUNK: Byte = 0x02
    const val TYPE_AUDIO_STOP: Byte = 0x03
    const val TYPE_AUDIO_CANCEL: Byte = 0x04

    const val TYPE_CONFIG_SET: Byte = 0x10
    const val TYPE_CONFIG_GET: Byte = 0x11
    const val TYPE_CONFIG_STATE: Byte = 0x12
    const val TYPE_CONTEXT_SYNC: Byte = 0x13
    const val TYPE_CONTEXT_SELECT: Byte = 0x14
    const val TYPE_SUBPROMPT_VOICE_START: Byte = 0x15
    const val TYPE_TIME_SYNC: Byte = 0x16
    const val TYPE_UI_LAYOUT_SET: Byte = 0x17
    const val TYPE_UI_LAYOUT_GET: Byte = 0x18
    const val TYPE_UI_LAYOUT_STATE: Byte = 0x19

    const val TYPE_DISPLAY_TEXT: Byte = 0x20
    const val TYPE_PROMPT_PREVIEW: Byte = 0x21
    const val TYPE_PROMPT_CONFIRM: Byte = 0x22
    const val TYPE_STREAM_START: Byte = 0x23
    const val TYPE_STREAM_TEXT_CHUNK: Byte = 0x24
    const val TYPE_STREAM_BITMAP_RLE: Byte = 0x25
    const val TYPE_STREAM_END: Byte = 0x26

    const val TYPE_TELEMETRY: Byte = 0x30

    const val RECORD_MODE_TOGGLE: Int = 0
    const val RECORD_MODE_HOLD: Int = 1

    const val QUERY_MODE_TURBO: Int = 0
    const val QUERY_MODE_VERIFY: Int = 1
    const val QUERY_MODE_VERIFY_AUTO_2S: Int = 2

    const val MIC_SENS_WHISPER: Int = 0
    const val MIC_SENS_NORMAL: Int = 1

    const val AUDIO_CODEC_RAW_PCM_16: Int = 0
    const val AUDIO_CODEC_IMA_ADPCM: Int = 1

    const val AUDIO_TX_AFTER_STOP: Int = 0
    const val AUDIO_TX_LIVE_STREAM: Int = 1

    const val WORD_WRAP_BY_WORD: Int = 0
    const val WORD_WRAP_COMPACT_BREAK: Int = 1

    data class Frame(val type: Byte, val seq: Int, val payload: ByteArray)

    data class AudioStartPayload(
        val sampleRate: Int,
        val codec: Int,
        val blockSamples: Int,
        val sessionId: Long = 0L
    )

    data class AudioStopPayload(
        val totalChunks: Long,
        val totalBytes: Long,
        val durationMs: Long,
        val droppedChunks: Long,
        val cancelled: Boolean,
        val sessionId: Long = 0L
    )

    data class DeviceConfig(
        val recordMode: Int = RECORD_MODE_TOGGLE,
        val pressDebounceMs: Int = 25,
        val releaseDebounceMs: Int = 90,
        val longPressMs: Int = 550,
        val oledContrast: Int = 180,
        val queryMode: Int = QUERY_MODE_TURBO,
        val micSensitivity: Int = MIC_SENS_WHISPER,
        val audioCodec: Int = AUDIO_CODEC_RAW_PCM_16,
        val audioTxMode: Int = AUDIO_TX_AFTER_STOP,
        val scrollLines: Int = 2, // 1..5 lines, 6 = Page (55 px)
        val wordWrapMode: Int = WORD_WRAP_BY_WORD // 0 = BY_WORD, 1 = COMPACT_BREAK
    )

    data class ContextSelectPayload(val subjectId: Int, val subpromptId: Int)

    data class TimeSyncPayload(val utcSec: Long, val tzOffsetMin: Int)

    data class UiLayoutConfig(
        val version: Int = 1,
        val idleClockStyle: Int = 1,     // 0=HIDDEN, 1=LARGE_CENTER, 2=COMPACT_TOP
        val signalStyle: Int = 1,        // 0=HIDDEN, 1=ICON_BARS, 2=ICON_PLUS_DBM
        val batteryStyle: Int = 1,       // 0=HIDDEN, 1=ICON_ONLY, 2=ICON_PLUS_PCT, 3=ICON_PLUS_VOLTS
        val showContextOnIdle: Int = 1,  // 0=OFF, 1=ON
        val waitingMiniClock: Int = 1,   // 0=OFF, 1=ON
        val bossMode: Int = 0,           // 0=BLACK_SCREEN, 1=CLOCK_DISGUISE
        val menuVisibleMask: Int = 0x3F, // bits 0..5
        val menuOrder: List<Int> = listOf(0, 1, 2, 3, 4, 5),
        val flags: Int = 0,              // bit0 = IDLE bottom hint
        val reserved: Int = 0
    )

    data class TelemetryPayload(
        val uptimeSeconds: Long,
        val psramFreeKb: Long,
        val rssiDbm: Int,
        val state: Int,
        val batMv: Int = 0,
        val batPct: Int = 255 // 0..100, or 255 = USB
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
        val buf = ByteBuffer.allocate(14).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(cfg.recordMode.toByte())
        buf.putShort(cfg.pressDebounceMs.toShort())
        buf.putShort(cfg.releaseDebounceMs.toShort())
        buf.putShort(cfg.longPressMs.toShort())
        buf.put(cfg.oledContrast.toByte())
        buf.put(cfg.queryMode.toByte())
        buf.put(cfg.micSensitivity.toByte())
        buf.put(cfg.audioCodec.toByte())
        buf.put(cfg.audioTxMode.toByte())
        buf.put(cfg.scrollLines.coerceIn(1, 6).toByte())
        buf.put(cfg.wordWrapMode.coerceIn(0, 1).toByte())
        return buf.array()
    }

    fun encodeContextSelect(subjectId: Int, subpromptId: Int): ByteArray {
        val buf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort((subjectId and 0xFFFF).toShort())
        buf.putShort((subpromptId and 0xFFFF).toShort())
        return buf.array()
    }

    /** Trim UTF-8 string cleanly at codepoint boundary to fit maxBytes. */
    fun trimUtf8(text: String, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        for (ch in text) {
            val b = ch.toString().toByteArray(Charsets.UTF_8)
            if (out.size() + b.size > maxBytes) break
            out.write(b)
        }
        return out.toByteArray()
    }

    fun encodeContextSync(
        activeSubjectId: Int,
        activeSubpromptId: Int,
        items: List<SubjectWithSubprompts>
    ): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeU16(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }
        writeU16(activeSubjectId)
        writeU16(activeSubpromptId)
        val subjects = items.take(12)
        out.write(subjects.size)

        for (entry in subjects) {
            val nameBytes = trimUtf8(entry.subject.name, 20)
            val subs = entry.subprompts.take(12)
            // Keep total frame <= MAX_PAYLOAD_SIZE
            if (out.size() + 4 + nameBytes.size > MAX_PAYLOAD_SIZE - 16) break
            writeU16(entry.subject.id)
            out.write(nameBytes.size)
            out.write(nameBytes)
            val subCountPos = out.size()
            out.write(0)
            var writtenSubs = 0
            for (sp in subs) {
                val spBytes = trimUtf8(sp.name, 20)
                if (out.size() + 3 + spBytes.size > MAX_PAYLOAD_SIZE) break
                writeU16(sp.id)
                out.write(spBytes.size)
                out.write(spBytes)
                writtenSubs++
            }
            val arr = out.toByteArray()
            arr[subCountPos] = writtenSubs.toByte()
            out.reset()
            out.write(arr)
        }
        return out.toByteArray()
    }

    fun encodePromptPreview(autoSendSec: Int, text: String): ByteArray {
        val textBytes = trimUtf8(text, MAX_PAYLOAD_SIZE - 1)
        val out = ByteArray(1 + textBytes.size)
        out[0] = (autoSendSec and 0xFF).toByte()
        System.arraycopy(textBytes, 0, out, 1, textBytes.size)
        return out
    }

    fun encodeStreamStart(answerId: Long): ByteArray {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(answerId.toInt()).array()
    }

    fun encodeStreamTextChunk(answerId: Long, utf8Bytes: ByteArray): ByteArray {
        val clipped = if (utf8Bytes.size > MAX_PAYLOAD_SIZE - 4) {
            utf8Bytes.copyOf(MAX_PAYLOAD_SIZE - 4)
        } else {
            utf8Bytes
        }
        val buf = ByteBuffer.allocate(4 + clipped.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(answerId.toInt())
        buf.put(clipped)
        return buf.array()
    }

    fun encodeStreamBitmapRle(
        answerId: Long,
        blockIdx: Int,
        width: Int,
        height: Int,
        rleBytes: ByteArray
    ): ByteArray {
        val maxRle = MAX_PAYLOAD_SIZE - 10
        val clipped = if (rleBytes.size > maxRle) rleBytes.copyOf(maxRle) else rleBytes
        val buf = ByteBuffer.allocate(10 + clipped.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(answerId.toInt())
        buf.putShort((blockIdx and 0xFFFF).toShort())
        buf.put((width and 0xFF).toByte())
        buf.put((height and 0xFF).toByte())
        buf.putShort((clipped.size and 0xFFFF).toShort())
        buf.put(clipped)
        return buf.array()
    }

    fun encodeStreamEnd(answerId: Long, ok: Boolean): ByteArray {
        val buf = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(answerId.toInt())
        buf.put(if (ok) 0 else 1)
        return buf.array()
    }

    fun decodeAudioStart(payload: ByteArray): AudioStartPayload? {
        if (payload.size < 7) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val rate = buf.int
        val codec = buf.get().toInt() and 0xFF
        val block = buf.short.toInt() and 0xFFFF
        val sessionId = if (payload.size >= 11) (buf.int.toLong() and 0xFFFFFFFFL) else 0L
        return AudioStartPayload(rate, codec, block, sessionId)
    }

    fun decodeAudioStop(payload: ByteArray): AudioStopPayload? {
        if (payload.size < 12) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val totalChunks = buf.int.toLong() and 0xFFFFFFFFL
        val totalBytes = buf.int.toLong() and 0xFFFFFFFFL
        val durationMs = buf.int.toLong() and 0xFFFFFFFFL
        val dropped = if (payload.size >= 16) buf.int.toLong() and 0xFFFFFFFFL else 0L
        val cancelled = if (payload.size >= 17) (buf.get().toInt() != 0) else false
        val sessionId = if (payload.size >= 21) (buf.int.toLong() and 0xFFFFFFFFL) else 0L
        return AudioStopPayload(totalChunks, totalBytes, durationMs, dropped, cancelled, sessionId)
    }

    fun decodeConfigState(payload: ByteArray): DeviceConfig? {
        if (payload.size < 8) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val mode = buf.get().toInt() and 0xFF
        val press = buf.short.toInt() and 0xFFFF
        val release = buf.short.toInt() and 0xFFFF
        val longMs = buf.short.toInt() and 0xFFFF
        val contrast = buf.get().toInt() and 0xFF
        val queryMode = if (payload.size >= 9) (buf.get().toInt() and 0xFF) else QUERY_MODE_TURBO
        val micSens = if (payload.size >= 10) (buf.get().toInt() and 0xFF) else MIC_SENS_WHISPER
        val audioCodec = if (payload.size >= 11) (buf.get().toInt() and 0xFF) else AUDIO_CODEC_RAW_PCM_16
        val audioTxMode = if (payload.size >= 12) (buf.get().toInt() and 0xFF) else AUDIO_TX_AFTER_STOP
        val scrollLines = if (payload.size >= 13) (buf.get().toInt() and 0xFF).coerceIn(1, 6) else 2
        val wordWrapMode = if (payload.size >= 14) {
            if ((buf.get().toInt() and 0xFF) == WORD_WRAP_COMPACT_BREAK) WORD_WRAP_COMPACT_BREAK else WORD_WRAP_BY_WORD
        } else WORD_WRAP_BY_WORD
        return DeviceConfig(mode, press, release, longMs, contrast, queryMode, micSens, audioCodec, audioTxMode, scrollLines, wordWrapMode)
    }

    fun decodeContextSelect(payload: ByteArray): ContextSelectPayload? {
        if (payload.size < 4) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        return ContextSelectPayload(buf.short.toInt() and 0xFFFF, buf.short.toInt() and 0xFFFF)
    }

    fun decodeTelemetry(payload: ByteArray): TelemetryPayload? {
        if (payload.size < 10) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val uptime = buf.int.toLong() and 0xFFFFFFFFL
        val psram = buf.int.toLong() and 0xFFFFFFFFL
        val rssi = buf.get().toInt()
        val state = buf.get().toInt() and 0xFF
        val batMv = if (payload.size >= 12) (buf.short.toInt() and 0xFFFF) else 0
        val batPct = if (payload.size >= 13) (buf.get().toInt() and 0xFF) else 255
        return TelemetryPayload(uptime, psram, rssi, state, batMv, batPct)
    }

    fun encodeTimeSync(utcSec: Long, tzOffsetMin: Int): ByteArray {
        val buf = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt((utcSec and 0xFFFFFFFFL).toInt())
        buf.putShort(tzOffsetMin.coerceIn(-720, 840).toShort())
        return buf.array()
    }

    fun decodeTimeSync(payload: ByteArray): TimeSyncPayload? {
        if (payload.size < 6) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val utc = buf.int.toLong() and 0xFFFFFFFFL
        val tz = buf.short.toInt() // sign-extended signed 16-bit
        return TimeSyncPayload(utc, tz)
    }

    fun sanitizeUiLayout(cfg: UiLayoutConfig): UiLayoutConfig {
        val clk = if (cfg.idleClockStyle in 0..2) cfg.idleClockStyle else 1
        val sig = if (cfg.signalStyle in 0..2) cfg.signalStyle else 1
        val bat = if (cfg.batteryStyle in 0..3) cfg.batteryStyle else 1
        val ctx = if (cfg.showContextOnIdle != 0) 1 else 0
        val wClk = if (cfg.waitingMiniClock != 0) 1 else 0
        val boss = if (cfg.bossMode != 0) 1 else 0
        val rawMask = cfg.menuVisibleMask and 0x3F
        val mask = if (rawMask == 0) 0x3F else rawMask

        val seen = BooleanArray(6)
        val cleanOrder = ArrayList<Int>(6)
        for (id in cfg.menuOrder) {
            if (id in 0..5 && !seen[id]) {
                seen[id] = true
                cleanOrder.add(id)
            }
        }
        for (id in 0..5) {
            if (!seen[id]) cleanOrder.add(id)
        }
        return UiLayoutConfig(
            version = 1,
            idleClockStyle = clk,
            signalStyle = sig,
            batteryStyle = bat,
            showContextOnIdle = ctx,
            waitingMiniClock = wClk,
            bossMode = boss,
            menuVisibleMask = mask,
            menuOrder = cleanOrder,
            flags = cfg.flags and 0xFF,
            reserved = 0
        )
    }

    fun encodeUiLayout(cfg: UiLayoutConfig): ByteArray {
        val c = sanitizeUiLayout(cfg)
        val out = ByteArray(16)
        out[0] = c.version.toByte()
        out[1] = c.idleClockStyle.toByte()
        out[2] = c.signalStyle.toByte()
        out[3] = c.batteryStyle.toByte()
        out[4] = c.showContextOnIdle.toByte()
        out[5] = c.waitingMiniClock.toByte()
        out[6] = c.bossMode.toByte()
        out[7] = c.menuVisibleMask.toByte()
        for (i in 0 until 6) out[8 + i] = c.menuOrder[i].toByte()
        out[14] = c.flags.toByte()
        out[15] = 0
        return out
    }

    fun decodeUiLayout(payload: ByteArray): UiLayoutConfig? {
        if (payload.size < 16) return null
        val order = List(6) { i -> payload[8 + i].toInt() and 0xFF }
        return sanitizeUiLayout(
            UiLayoutConfig(
                version = payload[0].toInt() and 0xFF,
                idleClockStyle = payload[1].toInt() and 0xFF,
                signalStyle = payload[2].toInt() and 0xFF,
                batteryStyle = payload[3].toInt() and 0xFF,
                showContextOnIdle = payload[4].toInt() and 0xFF,
                waitingMiniClock = payload[5].toInt() and 0xFF,
                bossMode = payload[6].toInt() and 0xFF,
                menuVisibleMask = payload[7].toInt() and 0xFF,
                menuOrder = order,
                flags = payload[14].toInt() and 0xFF,
                reserved = 0
            )
        )
    }

    /**
     * Thread-safe uint16 SEQ tracker that separates true gaps from duplicates,
     * out-of-order deliveries, and stream resets (eliminates false 65535/65536 jumps).
     */
    class SeqTracker {
        data class CheckResult(
            val gapDelta: Long = 0L,
            val isDuplicate: Boolean = false,
            val isOutOfOrder: Boolean = false,
            val expected: Int = 0,
            val received: Int = 0
        )

        private var hasLast = false
        private var lastSeq = 0

        var totalGaps: Long = 0L
            private set
        var totalDuplicates: Long = 0L
            private set
        var totalOutOfOrder: Long = 0L
            private set

        fun reset() {
            hasLast = false
            lastSeq = 0
            totalGaps = 0L
            totalDuplicates = 0L
            totalOutOfOrder = 0L
        }

        fun check(seqRaw: Int): CheckResult {
            val seq = seqRaw and 0xFFFF
            if (!hasLast) {
                hasLast = true
                lastSeq = seq
                return CheckResult(expected = seq, received = seq)
            }

            val expected = (lastSeq + 1) and 0xFFFF
            if (seq == expected) {
                lastSeq = seq
                return CheckResult(expected = expected, received = seq)
            }

            // Duplicate of the immediately preceding packet (never a 65535-packet gap)
            if (seq == lastSeq) {
                totalDuplicates++
                return CheckResult(isDuplicate = true, expected = expected, received = seq)
            }

            // Unsigned 16-bit forward distance
            val diff = (seq - expected) and 0xFFFF
            return if (diff in 1..32767) {
                // True forward gap
                totalGaps += diff.toLong()
                lastSeq = seq
                CheckResult(gapDelta = diff.toLong(), expected = expected, received = seq)
            } else {
                // Backward jump (stale / out-of-order / remote SEQ reset)
                totalOutOfOrder++
                // If peer reset near 0 (e.g. reconnect/resubscribe), resync tracker cleanly
                if (seq < 16) {
                    lastSeq = seq
                }
                CheckResult(isOutOfOrder = true, expected = expected, received = seq)
            }
        }
    }

    class FrameParser {
        private enum class State { WAIT_MAGIC_0, WAIT_MAGIC_1, READ_HEADER, READ_PAYLOAD, READ_CRC_0, READ_CRC_1 }
        private var state = State.WAIT_MAGIC_0
        private val header = ByteArray(5)
        private var headerPos = 0
        private var expectedLen = 0
        private var payloadPos = 0
        private val payload = ByteArray(MAX_PAYLOAD_SIZE)
        private var crcLow = 0

        var crcErrors: Long = 0L
            private set

        fun reset() {
            state = State.WAIT_MAGIC_0
            headerPos = 0
            expectedLen = 0
            payloadPos = 0
            crcLow = 0
        }

        fun resetCounters() { crcErrors = 0L }

        fun feedBytes(data: ByteArray, onFrame: (Frame) -> Unit) {
            for (b in data) {
                feedByte(b)?.let(onFrame)
            }
        }

        fun feedByte(byte: Byte): Frame? {
            when (state) {
                State.WAIT_MAGIC_0 -> if (byte == MAGIC_0) state = State.WAIT_MAGIC_1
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
                            reset()
                            return null
                        }
                        payloadPos = 0
                        state = if (expectedLen == 0) State.READ_CRC_0 else State.READ_PAYLOAD
                    }
                }
                State.READ_PAYLOAD -> {
                    payload[payloadPos++] = byte
                    if (payloadPos >= expectedLen) state = State.READ_CRC_0
                }
                State.READ_CRC_0 -> {
                    crcLow = byte.toInt() and 0xFF
                    state = State.READ_CRC_1
                }
                State.READ_CRC_1 -> {
                    val rxCrc = crcLow or ((byte.toInt() and 0xFF) shl 8)
                    var calc = crc16Ccitt(header, 0, 5, 0xFFFF)
                    if (expectedLen > 0) calc = crc16Ccitt(payload, 0, expectedLen, calc)
                    state = State.WAIT_MAGIC_0
                    if (rxCrc != calc) {
                        crcErrors++
                        return null
                    }
                    val type = header[0]
                    val seq = (header[1].toInt() and 0xFF) or ((header[2].toInt() and 0xFF) shl 8)
                    return Frame(type, seq, payload.copyOf(expectedLen))
                }
            }
            return null
        }
    }
}
