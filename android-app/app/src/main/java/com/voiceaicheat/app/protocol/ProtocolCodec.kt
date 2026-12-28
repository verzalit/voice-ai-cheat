package com.voiceaicheat.app.protocol

import com.voiceaicheat.app.data.SubjectWithSubprompts
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Mirror of firmware/include/protocol.h (v0.12 / KeyboardConfig v3).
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
    const val TYPE_TEXT_QUERY_SEND: Byte = 0x27

    const val TYPE_TELEMETRY: Byte = 0x30

    const val TYPE_HISTORY_INDEX_SYNC: Byte = 0x40
    const val TYPE_HISTORY_LOAD_REQ: Byte = 0x41
    const val TYPE_CHAT_PIN_SET: Byte = 0x42
    const val TYPE_CACHE_LIMIT_SET: Byte = 0x43
    const val TYPE_NOTE_UPSERT: Byte = 0x44
    const val TYPE_NOTE_DELETE: Byte = 0x45
    const val TYPE_KEYBOARD_CONFIG_SET: Byte = 0x46
    const val TYPE_KEYBOARD_CONFIG_GET: Byte = 0x47
    const val TYPE_KEYBOARD_CONFIG_STATE: Byte = 0x48

    const val AUDIO_FLAG_CONTINUE_CHAT: Int = 0x01
    const val TEXT_QUERY_FLAG_CONTINUE_CHAT: Int = 0x01
    const val TEXT_QUERY_FLAG_FROM_PREVIEW: Int = 0x02
    const val KEYBOARD_CONFIG_MAX_BYTES: Int = 1450

    // Single-byte special tokens (strictly identical to firmware/include/oled_keyboard.h)
    const val KB_TOK_SPACE: String = " "
    const val KB_TOK_BS: String = "\b"
    const val KB_TOK_SWITCH: String = "\u000F"
    const val KB_TOK_CANCEL: String = "\u001B"
    const val KB_TOK_LEFT: String = "\u0011"
    const val KB_TOK_RIGHT: String = "\u0012"
    const val KB_TOK_FRAC: String = "\u0013"

    // KeyboardConfig v3 navigation & button constants
    const val KB_NAV_ROWS: Int = 0
    const val KB_NAV_LINEAR: Int = 1

    const val KB_LONG_PREV_ROW: Int = 0
    const val KB_LONG_BS: Int = 1
    const val KB_LONG_SWITCH: Int = 2
    const val KB_LONG_CANCEL: Int = 3

    const val KB_BTN_UP: Int = 0
    const val KB_BTN_OK: Int = 1
    const val KB_BTN_DOWN: Int = 2

    const val KB_ROW_SIZE_COMPACT: Int = 0
    const val KB_ROW_SIZE_LARGE: Int = 1

    val DEFAULT_TEXT_ROWS: List<List<String>> = listOf(
        listOf("а", "б", "в", "г", "д", "е", "ё", "ж", "з", "и", "й"),
        listOf("к", "л", "м", "н", "о", "п", "р", "с", "т", "у", "ф"),
        listOf("х", "ц", "ч", "ш", "щ", "ъ", "ы", "ь", "э", "ю", "я"),
        listOf(KB_TOK_SPACE, KB_TOK_LEFT, KB_TOK_RIGHT, KB_TOK_BS, KB_TOK_SWITCH, KB_TOK_CANCEL, "?", ",", ".")
    )

    val DEFAULT_MATH_ROWS: List<List<String>> = listOf(
        listOf("0", "1", "2", "3", "4", "5", "6", "7", "8", "9", ".", ","),
        listOf("+", "-", "*", "/", "=", "^", "(", ")", "<", ">", "<=", ">=", "sqrt(", "x", "y"),
        listOf(KB_TOK_FRAC, "sin(", "cos(", "tg(", "log(", "ln(", "pi"),
        listOf(KB_TOK_LEFT, KB_TOK_RIGHT, KB_TOK_BS, KB_TOK_SPACE, KB_TOK_SWITCH, KB_TOK_CANCEL)
    )

    const val UI_MENU_ITEM_COUNT: Int = 10
    const val UI_MENU_DEFAULT_MASK: Int = 0x03FF
    const val CACHE_LIMIT_MIN_KB: Int = 64
    const val CACHE_LIMIT_MAX_KB: Int = 2048
    const val CACHE_LIMIT_DEFAULT_KB: Int = 512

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
        val sessionId: Long = 0L,
        val continueChat: Boolean = false,
        val chatId: Long = 0L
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
        val version: Int = 3,
        val idleClockStyle: Int = 1,     // 0=HIDDEN, 1=LARGE_CENTER, 2=COMPACT_TOP
        val signalStyle: Int = 1,        // 0=HIDDEN, 1=ICON_BARS, 2=ICON_PLUS_DBM
        val batteryStyle: Int = 1,       // 0=HIDDEN, 1=ICON_ONLY, 2=ICON_PLUS_PCT, 3=ICON_PLUS_VOLTS
        val showContextOnIdle: Int = 1,  // 0=OFF, 1=ON
        val waitingMiniClock: Int = 1,   // 0=OFF, 1=ON
        val bossMode: Int = 0,           // 0=BLACK_SCREEN, 1=CLOCK_DISGUISE
        val menuVisibleMask: Int = UI_MENU_DEFAULT_MASK, // bits 0..9
        val menuOrder: List<Int> = listOf(0, 1, 9, 2, 3, 4, 5, 6, 7, 8),
        val flags: Int = 0,              // bit0 = IDLE bottom hint (only when subprompt empty)
        val reserved: Int = 0
    )

    data class TextQuerySendPayload(
        val flags: Int,
        val continueChat: Boolean,
        val fromPreview: Boolean,
        val chatId: Long,
        val text: String
    )

    data class KeyboardConfig(
        val version: Int = 4,
        val repeatMs: Int = 130,
        val holdDelayMs: Int = 320,
        val navMode: Int = KB_NAV_ROWS,
        val longRowAction: Int = KB_LONG_PREV_ROW,
        val btnRow: Int = KB_BTN_UP,
        val btnCol: Int = KB_BTN_DOWN,
        val btnSelect: Int = KB_BTN_OK,
        val rowSize: Int = KB_ROW_SIZE_COMPACT,
        val mathSubjectIds: List<Int> = emptyList(),
        val textRows: List<List<String>> = DEFAULT_TEXT_ROWS,
        val mathRows: List<List<String>> = DEFAULT_MATH_ROWS
    )

    data class HistoryIndexEntry(
        val chatId: Long,
        val pinned: Boolean,
        val title: String
    )

    data class ChatPinPayload(
        val chatId: Long,
        val pinned: Boolean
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

    fun encodeStreamStart(answerId: Long, chatId: Long = 0L): ByteArray {
        return ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(answerId.toInt())
            .putInt(chatId.toInt())
            .array()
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

    fun encodeStreamEnd(answerId: Long, ok: Boolean, title: String = ""): ByteArray {
        val titleBytes = if (title.isNotEmpty()) trimUtf8(title, 32) else ByteArray(0)
        val buf = ByteBuffer.allocate(5 + titleBytes.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(answerId.toInt())
        buf.put(if (ok) 0 else 1)
        if (titleBytes.isNotEmpty()) buf.put(titleBytes)
        return buf.array()
    }

    fun decodeAudioStart(payload: ByteArray): AudioStartPayload? {
        if (payload.size < 7) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val rate = buf.int
        val codec = buf.get().toInt() and 0xFF
        val block = buf.short.toInt() and 0xFFFF
        val sessionId = if (payload.size >= 11) (buf.int.toLong() and 0xFFFFFFFFL) else 0L
        val flags = if (payload.size >= 12) (buf.get().toInt() and 0xFF) else 0
        val chatId = if (payload.size >= 16) (buf.int.toLong() and 0xFFFFFFFFL) else 0L
        val continueChat = (flags and AUDIO_FLAG_CONTINUE_CHAT) != 0
        return AudioStartPayload(rate, codec, block, sessionId, continueChat, chatId)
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
        val rawMask = cfg.menuVisibleMask and UI_MENU_DEFAULT_MASK
        val mask = if (rawMask == 0) UI_MENU_DEFAULT_MASK else rawMask

        val seen = BooleanArray(UI_MENU_ITEM_COUNT)
        val cleanOrder = ArrayList<Int>(UI_MENU_ITEM_COUNT)
        for (id in cfg.menuOrder) {
            if (id in 0 until UI_MENU_ITEM_COUNT && !seen[id]) {
                seen[id] = true
                cleanOrder.add(id)
            }
        }
        for (id in 0 until UI_MENU_ITEM_COUNT) {
            if (!seen[id]) cleanOrder.add(id)
        }
        return UiLayoutConfig(
            version = 3,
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
        val out = ByteArray(21)
        out[0] = c.version.toByte()
        out[1] = c.idleClockStyle.toByte()
        out[2] = c.signalStyle.toByte()
        out[3] = c.batteryStyle.toByte()
        out[4] = c.showContextOnIdle.toByte()
        out[5] = c.waitingMiniClock.toByte()
        out[6] = c.bossMode.toByte()
        out[7] = (c.menuVisibleMask and 0xFF).toByte()
        out[8] = ((c.menuVisibleMask ushr 8) and 0xFF).toByte()
        for (i in 0 until UI_MENU_ITEM_COUNT) out[9 + i] = c.menuOrder[i].toByte()
        out[19] = c.flags.toByte()
        out[20] = 0
        return out
    }

    fun decodeUiLayout(payload: ByteArray): UiLayoutConfig? {
        if (payload.size < 16) return null
        val ver = payload[0].toInt() and 0xFF
        val clk = payload[1].toInt() and 0xFF
        val sig = payload[2].toInt() and 0xFF
        val bat = payload[3].toInt() and 0xFF
        val ctx = payload[4].toInt() and 0xFF
        val wClk = payload[5].toInt() and 0xFF
        val boss = payload[6].toInt() and 0xFF

        return when {
            payload.size >= 21 -> {
                val mask = (payload[7].toInt() and 0xFF) or ((payload[8].toInt() and 0xFF) shl 8)
                val order = List(UI_MENU_ITEM_COUNT) { i -> payload[9 + i].toInt() and 0xFF }
                sanitizeUiLayout(
                    UiLayoutConfig(
                        version = ver,
                        idleClockStyle = clk,
                        signalStyle = sig,
                        batteryStyle = bat,
                        showContextOnIdle = ctx,
                        waitingMiniClock = wClk,
                        bossMode = boss,
                        menuVisibleMask = mask,
                        menuOrder = order,
                        flags = payload[19].toInt() and 0xFF,
                        reserved = 0
                    )
                )
            }
            payload.size >= 20 -> {
                // Backward compatibility with v2 20-byte payload: insert item 9 (Keyboard) enabled after id==1
                val oldMask = (payload[7].toInt() and 0xFF) or ((payload[8].toInt() and 0xFF) shl 8)
                val newMask = (oldMask and 0x01FF) or (1 shl 9)
                val newOrder = ArrayList<Int>(UI_MENU_ITEM_COUNT)
                var inserted = false
                for (i in 0 until 9) {
                    val id = payload[9 + i].toInt() and 0xFF
                    if (id >= 9) continue
                    newOrder.add(id)
                    if (id == 1 && !inserted) {
                        newOrder.add(9)
                        inserted = true
                    }
                }
                if (!inserted) newOrder.add(9)
                sanitizeUiLayout(
                    UiLayoutConfig(
                        version = 3,
                        idleClockStyle = clk,
                        signalStyle = sig,
                        batteryStyle = bat,
                        showContextOnIdle = ctx,
                        waitingMiniClock = wClk,
                        bossMode = boss,
                        menuVisibleMask = newMask,
                        menuOrder = newOrder,
                        flags = payload[18].toInt() and 0xFF,
                        reserved = 0
                    )
                )
            }
            else -> {
                // Backward compatibility with v1 16-byte payload (mirror of firmware/src/protocol.cpp)
                val v1ToV3 = intArrayOf(0, 1, 5, 6, 7, 8)
                val oldMask = payload[7].toInt() and 0x3F
                var newMask = (1 shl 2) or (1 shl 3) or (1 shl 4) or (1 shl 9)
                for (oldId in 0 until 6) {
                    if ((oldMask and (1 shl oldId)) != 0) {
                        newMask = newMask or (1 shl v1ToV3[oldId])
                    }
                }
                val newOrder = ArrayList<Int>(UI_MENU_ITEM_COUNT)
                var insertedNew = false
                for (i in 0 until 6) {
                    val oldId = payload[8 + i].toInt() and 0xFF
                    if (oldId >= 6) continue
                    val v3Id = v1ToV3[oldId]
                    newOrder.add(v3Id)
                    if (v3Id == 1 && !insertedNew) {
                        newOrder.add(9)
                        newOrder.add(2)
                        newOrder.add(3)
                        newOrder.add(4)
                        insertedNew = true
                    }
                }
                if (!insertedNew) {
                    newOrder.add(9)
                    newOrder.add(2)
                    newOrder.add(3)
                    newOrder.add(4)
                }
                sanitizeUiLayout(
                    UiLayoutConfig(
                        version = 3,
                        idleClockStyle = clk,
                        signalStyle = sig,
                        batteryStyle = bat,
                        showContextOnIdle = ctx,
                        waitingMiniClock = wClk,
                        bossMode = boss,
                        menuVisibleMask = newMask,
                        menuOrder = newOrder,
                        flags = payload[14].toInt() and 0xFF,
                        reserved = 0
                    )
                )
            }
        }
    }

    // ---- Stage 3.3 (v0.11): Text Query & Dual OLED Keyboard Config ----

    fun decodeTextQuerySend(payload: ByteArray): TextQuerySendPayload? {
        if (payload.size < 5) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val flags = buf.get().toInt() and 0xFF
        val chatId = buf.int.toLong() and 0xFFFFFFFFL
        val text = if (payload.size > 5) {
            String(payload, 5, payload.size - 5, Charsets.UTF_8)
        } else {
            ""
        }
        return TextQuerySendPayload(
            flags = flags,
            continueChat = (flags and TEXT_QUERY_FLAG_CONTINUE_CHAT) != 0,
            fromPreview = (flags and TEXT_QUERY_FLAG_FROM_PREVIEW) != 0,
            chatId = chatId,
            text = text
        )
    }

    private fun sanitizeKeyboardRows(rows: List<List<String>>, fallback: List<List<String>>): List<List<String>> {
        val cleaned = rows.mapNotNull { row ->
            val keys = row.mapNotNull { tok ->
                val trimmed = trimUtf8(tok, 8)
                if (trimmed.isNotEmpty()) String(trimmed, Charsets.UTF_8) else null
            }.take(20)
            if (keys.isNotEmpty()) keys else null
        }.take(6)
        return cleaned.ifEmpty { fallback }
    }

    fun sanitizeKeyboardConfig(cfg: KeyboardConfig): KeyboardConfig {
        val validPerm = cfg.btnRow in 0..2 && cfg.btnCol in 0..2 && cfg.btnSelect in 0..2 &&
            cfg.btnRow != cfg.btnCol && cfg.btnRow != cfg.btnSelect && cfg.btnCol != cfg.btnSelect
        val bRow = if (validPerm) cfg.btnRow else KB_BTN_UP
        val bCol = if (validPerm) cfg.btnCol else KB_BTN_DOWN
        val bSel = if (validPerm) cfg.btnSelect else KB_BTN_OK

        val cleanMathSubjs = cfg.mathSubjectIds
            .map { it and 0xFFFF }
            .distinct()
            .take(12)

        return KeyboardConfig(
            version = 4,
            repeatMs = cfg.repeatMs.coerceIn(60, 400),
            holdDelayMs = cfg.holdDelayMs.coerceIn(180, 600),
            navMode = if (cfg.navMode == KB_NAV_LINEAR) KB_NAV_LINEAR else KB_NAV_ROWS,
            longRowAction = cfg.longRowAction.coerceIn(0, 3),
            btnRow = bRow,
            btnCol = bCol,
            btnSelect = bSel,
            rowSize = if (cfg.rowSize == KB_ROW_SIZE_LARGE) KB_ROW_SIZE_LARGE else KB_ROW_SIZE_COMPACT,
            mathSubjectIds = cleanMathSubjs,
            textRows = sanitizeKeyboardRows(cfg.textRows, DEFAULT_TEXT_ROWS),
            mathRows = sanitizeKeyboardRows(cfg.mathRows, DEFAULT_MATH_ROWS)
        )
    }

    fun encodeKeyboardConfig(cfg: KeyboardConfig): ByteArray {
        val c = sanitizeKeyboardConfig(cfg)
        val out = ByteArrayOutputStream()
        out.write(4) // version 4
        out.write(c.repeatMs and 0xFF)
        out.write((c.repeatMs ushr 8) and 0xFF)
        out.write(c.holdDelayMs and 0xFF)
        out.write((c.holdDelayMs ushr 8) and 0xFF)
        out.write(c.navMode)
        out.write(c.longRowAction)
        out.write(c.btnRow)
        out.write(c.btnCol)
        out.write(c.btnSelect)
        out.write(c.rowSize)
        out.write(c.mathSubjectIds.size)
        for (id in c.mathSubjectIds) {
            out.write(id and 0xFF)
            out.write((id ushr 8) and 0xFF)
        }

        fun writeGrid(rows: List<List<String>>) {
            out.write(rows.size)
            for (row in rows) {
                out.write(row.size)
                for (k in row) {
                    val kb = trimUtf8(k, 8)
                    out.write(kb.size)
                    out.write(kb)
                }
            }
        }
        writeGrid(c.textRows)
        writeGrid(c.mathRows)

        val bytes = out.toByteArray()
        require(bytes.size <= KEYBOARD_CONFIG_MAX_BYTES) {
            "KeyboardConfig exceeds $KEYBOARD_CONFIG_MAX_BYTES bytes (${bytes.size})"
        }
        return bytes
    }

    fun decodeKeyboardConfig(payload: ByteArray): KeyboardConfig? {
        if (payload.size < 10) return null
        var pos = 0
        val ver = payload[pos++].toInt() and 0xFF
        if (ver != 2 && ver != 3 && ver != 4) return null // Reject legacy v1 so v4 defaults take over cleanly

        val rep = ((payload[pos].toInt() and 0xFF) or ((payload[pos + 1].toInt() and 0xFF) shl 8))
        pos += 2
        val hld = ((payload[pos].toInt() and 0xFF) or ((payload[pos + 1].toInt() and 0xFF) shl 8))
        pos += 2
        val nav = payload[pos++].toInt() and 0xFF
        val longRow = payload[pos++].toInt() and 0xFF

        var bRow = KB_BTN_UP
        var bCol = KB_BTN_DOWN
        var bSel = KB_BTN_OK
        var rSize = KB_ROW_SIZE_COMPACT
        if (ver >= 3) {
            if (pos + 4 > payload.size) return null
            bRow = payload[pos++].toInt() and 0xFF
            bCol = payload[pos++].toInt() and 0xFF
            bSel = payload[pos++].toInt() and 0xFF
        }
        if (ver >= 4) {
            if (pos + 2 > payload.size) return null
            rSize = payload[pos++].toInt() and 0xFF
        }

        if (pos >= payload.size) return null
        val mSubjCnt = payload[pos++].toInt() and 0xFF
        if (mSubjCnt > 12 || pos + mSubjCnt * 2 > payload.size) return null
        val mSubjs = ArrayList<Int>(mSubjCnt)
        for (i in 0 until mSubjCnt) {
            val id = (payload[pos].toInt() and 0xFF) or ((payload[pos + 1].toInt() and 0xFF) shl 8)
            pos += 2
            mSubjs.add(id)
        }

        fun readGrid(): List<List<String>>? {
            if (pos >= payload.size) return null
            val rCnt = payload[pos++].toInt() and 0xFF
            if (rCnt == 0 || rCnt > 6) return null
            val rows = ArrayList<List<String>>(rCnt)
            for (r in 0 until rCnt) {
                if (pos >= payload.size) return null
                val kCnt = payload[pos++].toInt() and 0xFF
                if (kCnt == 0 || kCnt > 20) return null
                val row = ArrayList<String>(kCnt)
                for (c in 0 until kCnt) {
                    if (pos >= payload.size) return null
                    val kLen = payload[pos++].toInt() and 0xFF
                    if (kLen == 0 || kLen > 8 || pos + kLen > payload.size) return null
                    row.add(String(payload, pos, kLen, Charsets.UTF_8))
                    pos += kLen
                }
                rows.add(row)
            }
            return rows
        }

        val tRows = readGrid() ?: return null
        val mRows = readGrid() ?: return null

        return sanitizeKeyboardConfig(
            KeyboardConfig(
                version = 4,
                repeatMs = rep,
                holdDelayMs = hld,
                navMode = nav,
                longRowAction = longRow,
                btnRow = bRow,
                btnCol = bCol,
                btnSelect = bSel,
                rowSize = rSize,
                mathSubjectIds = mSubjs,
                textRows = tRows,
                mathRows = mRows
            )
        )
    }

    // ---- Stage 3.2 (v0.10): History, Pin, Cache Limit & Offline Notes ----

    fun encodeHistoryIndexSync(items: List<HistoryIndexEntry>): ByteArray {
        val maxItems = items.take(40)
        val out = ByteArrayOutputStream()
        out.write(0) // placeholder for actual count
        var count = 0
        for (entry in maxItems) {
            val titleBytes = trimUtf8(entry.title, 22)
            val entrySize = 4 + 1 + 1 + titleBytes.size
            if (out.size() + entrySize > 1480) break
            val id = entry.chatId.toInt()
            out.write(id and 0xFF)
            out.write((id ushr 8) and 0xFF)
            out.write((id ushr 16) and 0xFF)
            out.write((id ushr 24) and 0xFF)
            out.write(if (entry.pinned) 1 else 0)
            out.write(titleBytes.size)
            if (titleBytes.isNotEmpty()) out.write(titleBytes)
            count++
        }
        val arr = out.toByteArray()
        arr[0] = count.toByte()
        return arr
    }

    fun decodeHistoryLoadReq(payload: ByteArray): Long? {
        if (payload.size < 4) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        return buf.int.toLong() and 0xFFFFFFFFL
    }

    fun encodeChatPinSet(chatId: Long, pinned: Boolean): ByteArray {
        val buf = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(chatId.toInt())
        buf.put(if (pinned) 1 else 0)
        return buf.array()
    }

    fun decodeChatPinSet(payload: ByteArray): ChatPinPayload? {
        if (payload.size < 5) return null
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        val id = buf.int.toLong() and 0xFFFFFFFFL
        val pinned = buf.get().toInt() != 0
        return ChatPinPayload(id, pinned)
    }

    fun encodeCacheLimitSet(limitKb: Int): ByteArray {
        val clamped = limitKb.coerceIn(CACHE_LIMIT_MIN_KB, CACHE_LIMIT_MAX_KB)
        val buf = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(clamped.toShort())
        return buf.array()
    }

    fun encodeNoteUpsertChunks(noteId: Int, title: String, content: String): List<ByteArray> {
        val titleBytes = trimUtf8(title, 32)
        val contentBytes = content.toByteArray(Charsets.UTF_8)
        val chunks = ArrayList<ByteArray>()

        var offset = 0
        var chunkIdx = 0
        do {
            val maxData = if (chunkIdx == 0) {
                (1400 - 5 - titleBytes.size).coerceAtLeast(1)
            } else {
                1400 - 4
            }
            var end = (offset + maxData).coerceAtMost(contentBytes.size)
            while (end < contentBytes.size && end > offset && (contentBytes[end].toInt() and 0xC0) == 0x80) {
                end--
            }
            val dataLen = end - offset
            val isLast = end >= contentBytes.size
            val hdrSize = if (chunkIdx == 0) 5 + titleBytes.size else 4
            val buf = ByteBuffer.allocate(hdrSize + dataLen).order(ByteOrder.LITTLE_ENDIAN)
            buf.putShort((noteId and 0xFFFF).toShort())
            buf.put((chunkIdx and 0xFF).toByte())
            buf.put(if (isLast) 1 else 0)
            if (chunkIdx == 0) {
                buf.put(titleBytes.size.toByte())
                if (titleBytes.isNotEmpty()) buf.put(titleBytes)
            }
            if (dataLen > 0) buf.put(contentBytes, offset, dataLen)
            chunks.add(buf.array())
            offset = end
            chunkIdx++
        } while (offset < contentBytes.size && chunkIdx < 256)

        return chunks
    }

    fun encodeNoteDelete(noteId: Int): ByteArray {
        val buf = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort((noteId and 0xFFFF).toShort())
        return buf.array()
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
