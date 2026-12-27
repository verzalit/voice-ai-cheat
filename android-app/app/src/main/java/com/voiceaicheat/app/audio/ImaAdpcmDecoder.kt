package com.voiceaicheat.app.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Mirror of firmware/src/audio_streamer.cpp IMA-ADPCM encoder.
 * Each AUDIO_CHUNK is self-synchronizing:
 *   [int16 predictor LE][uint8 step_index][uint8 reserved][packed low-nibble-first ADPCM bytes]
 */
object ImaAdpcmDecoder {
    private val STEP_TABLE = intArrayOf(
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17,
        19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
        50, 55, 60, 66, 73, 80, 88, 97, 107, 118,
        130, 143, 157, 173, 190, 209, 230, 253, 279, 307,
        337, 371, 408, 449, 494, 544, 598, 658, 724, 796,
        876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
        2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358,
        5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
        15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767
    )

    private val INDEX_TABLE = intArrayOf(
        -1, -1, -1, -1, 2, 4, 6, 8,
        -1, -1, -1, -1, 2, 4, 6, 8
    )

    /**
     * Decode lossless signed 16-bit Little-Endian mono PCM bytes directly (codec = 0).
     */
    fun decodeRawPcm16(chunkPayload: ByteArray): ShortArray {
        val sampleCount = chunkPayload.size / 2
        if (sampleCount <= 0) return ShortArray(0)
        val out = ShortArray(sampleCount)
        for (i in 0 until sampleCount) {
            val lo = chunkPayload[i * 2].toInt() and 0xFF
            val hi = chunkPayload[i * 2 + 1].toInt()
            out[i] = ((hi shl 8) or lo).toShort()
        }
        return out
    }

    /**
     * Removes mechanical button press/release clicks at recording edges (50ms start / 90ms end
     * when total duration > 450ms) and applies a smooth 15ms linear fade-in/fade-out.
     */
    fun trimAndFadePcm(
        samples: ShortArray,
        sampleRate: Int = 16000,
        trimStartMs: Int = 50,
        trimEndMs: Int = 90,
        fadeMs: Int = 15,
        minTrimDurationMs: Int = 450
    ): ShortArray {
        if (samples.isEmpty() || sampleRate <= 0) return samples
        val totalMs = (samples.size * 1000L) / sampleRate
        val trimmed = if (totalMs > minTrimDurationMs) {
            val startIdx = ((sampleRate * trimStartMs) / 1000).coerceIn(0, samples.size)
            val endTrim = ((sampleRate * trimEndMs) / 1000).coerceIn(0, samples.size - startIdx)
            val endIdx = samples.size - endTrim
            if (endIdx > startIdx) samples.copyOfRange(startIdx, endIdx) else samples.copyOf()
        } else {
            samples.copyOf()
        }

        val fadeSamples = ((sampleRate * fadeMs) / 1000).coerceAtMost(trimmed.size / 2)
        if (fadeSamples > 0) {
            for (i in 0 until fadeSamples) {
                val gain = (i.toFloat() / fadeSamples.toFloat())
                trimmed[i] = (trimmed[i] * gain).toInt().toShort()
                val tailIdx = trimmed.size - 1 - i
                trimmed[tailIdx] = (trimmed[tailIdx] * gain).toInt().toShort()
            }
        }
        return trimmed
    }

    /**
     * Decode one self-synchronizing AUDIO_CHUNK payload into 16-bit signed PCM samples.
     */
    fun decodeChunk(chunkPayload: ByteArray): ShortArray {
        if (chunkPayload.size < 4) return ShortArray(0)

        var predictor = (chunkPayload[0].toInt() and 0xFF) or (chunkPayload[1].toInt() shl 8)
        // Sign-extend 16-bit predictor
        predictor = predictor.toShort().toInt()
        var stepIndex = (chunkPayload[2].toInt() and 0xFF).coerceIn(0, 88)

        val nibbleBytes = chunkPayload.size - 4
        val samples = ShortArray(1 + nibbleBytes * 2)
        samples[0] = predictor.toShort()
        var outIdx = 1

        for (i in 4 until chunkPayload.size) {
            val b = chunkPayload[i].toInt() and 0xFF
            val lo = b and 0x0F
            val hi = (b ushr 4) and 0x0F

            val pair = decodeNibble(lo, predictor, stepIndex)
            predictor = pair.first
            stepIndex = pair.second
            samples[outIdx++] = predictor.toShort()

            val pair2 = decodeNibble(hi, predictor, stepIndex)
            predictor = pair2.first
            stepIndex = pair2.second
            samples[outIdx++] = predictor.toShort()
        }
        return samples
    }

    private fun decodeNibble(nibble: Int, predictorIn: Int, stepIndexIn: Int): Pair<Int, Int> {
        val step = STEP_TABLE[stepIndexIn]
        var diff = step shr 3
        if ((nibble and 4) != 0) diff += step
        if ((nibble and 2) != 0) diff += step shr 1
        if ((nibble and 1) != 0) diff += step shr 2

        var predictor = if ((nibble and 8) != 0) predictorIn - diff else predictorIn + diff
        predictor = predictor.coerceIn(-32768, 32767)

        val stepIndex = (stepIndexIn + INDEX_TABLE[nibble]).coerceIn(0, 88)
        return predictor to stepIndex
    }

    data class PcmStats(
        val durationMs: Long,
        val rms: Double,
        val peak: Int,
        val peak98: Int
    )

    fun computePcmStats(samples: ShortArray, sampleRate: Int = 16000): PcmStats {
        if (samples.isEmpty() || sampleRate <= 0) return PcmStats(0L, 0.0, 0, 0)
        var sumSq = 0.0
        var peak = 0
        val absSamples = IntArray(samples.size)
        for (i in samples.indices) {
            val v = samples[i].toInt()
            val av = if (v < 0) -v else v
            absSamples[i] = av
            if (av > peak) peak = av
            sumSq += v.toDouble() * v.toDouble()
        }
        absSamples.sort()
        val p98Idx = ((samples.size - 1) * 98) / 100
        val peak98 = absSamples[p98Idx]
        val rms = kotlin.math.sqrt(sumSq / samples.size.toDouble())
        val durMs = (samples.size * 1000L) / sampleRate
        return PcmStats(durMs, rms, peak, peak98)
    }

    /**
     * Offline single-gain normalization across the entire recording (zero pumping/AGC artifacts).
     * Soft-clips only rare transient clicks above ±28000.
     */
    fun normalizePcm(samples: ShortArray, peak98: Int, isWhisper: Boolean): ShortArray {
        if (samples.isEmpty()) return samples
        val maxGain = if (isWhisper) 14.0f else 6.0f
        val gain = (22000f / peak98.coerceAtLeast(1).toFloat()).coerceAtMost(maxGain)
        val out = ShortArray(samples.size)
        for (i in samples.indices) {
            val v = samples[i] * gain
            val limited = when {
                v > 28000f -> 28000f + 4760f * kotlin.math.tanh(((v - 28000f) / 4760f).toDouble()).toFloat()
                v < -28000f -> -28000f + 4760f * kotlin.math.tanh(((v + 28000f) / 4760f).toDouble()).toFloat()
                else -> v
            }
            out[i] = limited.toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    /**
     * Wrap 16-bit mono PCM samples into a standard 44-byte RIFF/WAV byte array.
     */
    fun pcmToWav(samples: ShortArray, sampleRate: Int = 16000): ByteArray {
        val dataBytes = samples.size * 2
        val totalBytes = 44 + dataBytes
        val buf = ByteBuffer.allocate(totalBytes).order(ByteOrder.LITTLE_ENDIAN)

        // RIFF header
        buf.put('R'.code.toByte())
        buf.put('I'.code.toByte())
        buf.put('F'.code.toByte())
        buf.put('F'.code.toByte())
        buf.putInt(36 + dataBytes)
        buf.put('W'.code.toByte())
        buf.put('A'.code.toByte())
        buf.put('V'.code.toByte())
        buf.put('E'.code.toByte())

        // fmt subchunk
        buf.put('f'.code.toByte())
        buf.put('m'.code.toByte())
        buf.put('t'.code.toByte())
        buf.put(' '.code.toByte())
        buf.putInt(16) // PCM fmt chunk size
        buf.putShort(1) // PCM format
        buf.putShort(1) // Mono
        buf.putInt(sampleRate)
        buf.putInt(sampleRate * 2) // byte rate
        buf.putShort(2) // block align
        buf.putShort(16) // bits per sample

        // data subchunk
        buf.put('d'.code.toByte())
        buf.put('a'.code.toByte())
        buf.put('t'.code.toByte())
        buf.put('a'.code.toByte())
        buf.putInt(dataBytes)
        for (s in samples) {
            buf.putShort(s)
        }
        return buf.array()
    }
}
