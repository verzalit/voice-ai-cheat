package com.voiceaicheat.app.render

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream

/**
 * Converts a monochrome Android Bitmap (white pixels on black background)
 * to 1-bit XBM (LSB first, matching u8g2.drawXBM) and compresses with PackBits RLE.
 */
object BitmapXbmRleEncoder {

    const val DEFAULT_THRESHOLD = 134

    data class EncodedXbm(
        val width: Int,
        val height: Int,
        val xbmBytes: ByteArray,
        val rleBytes: ByteArray
    )

    /**
     * Auto-crop empty black borders around rendered content with a small padding margin.
     */
    fun cropBlackMargins(bitmap: Bitmap, luminanceThreshold: Int = DEFAULT_THRESHOLD, pad: Int = 1): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        var minX = w
        var minY = h
        var maxX = -1
        var maxY = -1
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val c = pixels[row + x]
                val lum = (((c ushr 16) and 0xFF) * 77 + ((c ushr 8) and 0xFF) * 150 + (c and 0xFF) * 29) ushr 8
                if (lum >= luminanceThreshold) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < minX || maxY < minY) return bitmap
        val x0 = (minX - pad).coerceAtLeast(0)
        val y0 = (minY - pad).coerceAtLeast(0)
        val x1 = (maxX + pad).coerceAtMost(w - 1)
        val y1 = (maxY + pad).coerceAtMost(h - 1)
        return Bitmap.createBitmap(bitmap, x0, y0, x1 - x0 + 1, y1 - y0 + 1)
    }

    fun encodeBitmap(bitmap: Bitmap, luminanceThreshold: Int = DEFAULT_THRESHOLD): EncodedXbm {
        val w = bitmap.width.coerceIn(1, 124)
        val h = bitmap.height.coerceIn(1, 64)
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        val rowBytes = (w + 7) / 8
        val xbm = ByteArray(rowBytes * h)

        for (y in 0 until h) {
            val rowOff = y * rowBytes
            val pixOff = y * w
            for (x in 0 until w) {
                val c = pixels[pixOff + x]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val lum = (r * 77 + g * 150 + b * 29) ushr 8
                if (lum >= luminanceThreshold) {
                    xbm[rowOff + (x ushr 3)] = (xbm[rowOff + (x ushr 3)].toInt() or (1 shl (x and 7))).toByte()
                }
            }
        }
        return EncodedXbm(w, h, xbm, packBitsEncode(xbm))
    }

    /**
     * Reconstructs a strict 1-bit ARGB_8888 Bitmap (pixels strictly 0xFFFFFFFF or 0xFF000000)
     * directly from encoded XBM bytes for 100% WYSIWYG OLED preview in the Android app.
     */
    fun xbmToMonochromeBitmap(encoded: EncodedXbm): Bitmap {
        val w = encoded.width.coerceAtLeast(1)
        val h = encoded.height.coerceAtLeast(1)
        val rowBytes = (w + 7) / 8
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val rowOff = y * rowBytes
            val pixOff = y * w
            for (x in 0 until w) {
                val byteIdx = rowOff + (x ushr 3)
                val bitSet = byteIdx < encoded.xbmBytes.size &&
                    ((encoded.xbmBytes[byteIdx].toInt() and (1 shl (x and 7))) != 0)
                pixels[pixOff + x] = if (bitSet) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
            }
        }
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    /** Pure-JVM pixel decoder for unit tests (strictly 0xFFFFFFFF or 0xFF000000). */
    fun xbmToMonochromePixels(encoded: EncodedXbm): IntArray {
        val w = encoded.width.coerceAtLeast(1)
        val h = encoded.height.coerceAtLeast(1)
        val rowBytes = (w + 7) / 8
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val rowOff = y * rowBytes
            val pixOff = y * w
            for (x in 0 until w) {
                val byteIdx = rowOff + (x ushr 3)
                val bitSet = byteIdx < encoded.xbmBytes.size &&
                    ((encoded.xbmBytes[byteIdx].toInt() and (1 shl (x and 7))) != 0)
                pixels[pixOff + x] = if (bitSet) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
            }
        }
        return pixels
    }

    /**
     * PackBits RLE encoder matching firmware/src/feed_viewer.cpp decodePackBits():
     *   - (ctrl & 0x80) != 0: repeat next byte (ctrl & 0x7F) + 1 times
     *   - else: copy next (ctrl + 1) literal bytes
     */
    fun packBitsEncode(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < data.size) {
            // Check for run of identical bytes (min run 3, or 2 at end)
            var runLen = 1
            while (i + runLen < data.size && runLen < 128 && data[i + runLen] == data[i]) {
                runLen++
            }
            if (runLen >= 3) {
                out.write(0x80 or (runLen - 1))
                out.write(data[i].toInt() and 0xFF)
                i += runLen
            } else {
                val litStart = i
                var litLen = 0
                while (i < data.size && litLen < 128) {
                    // Stop literal block if a run of >= 3 starts here
                    if (i + 2 < data.size && data[i] == data[i + 1] && data[i] == data[i + 2]) {
                        break
                    }
                    i++
                    litLen++
                }
                if (litLen > 0) {
                    out.write(litLen - 1)
                    out.write(data, litStart, litLen)
                }
            }
        }
        return out.toByteArray()
    }

    /** Reference PackBits decoder for unit tests. */
    fun packBitsDecode(rle: ByteArray, expectedSize: Int): ByteArray {
        val out = ByteArray(expectedSize)
        var si = 0
        var di = 0
        while (si < rle.size && di < expectedSize) {
            val ctrl = rle[si++].toInt() and 0xFF
            if ((ctrl and 0x80) != 0) {
                val run = (ctrl and 0x7F) + 1
                if (si >= rle.size) break
                val v = rle[si++]
                val cnt = minOf(run, expectedSize - di)
                for (k in 0 until cnt) out[di++] = v
            } else {
                val lit = ctrl + 1
                val cnt = minOf(lit, rle.size - si, expectedSize - di)
                System.arraycopy(rle, si, out, di, cnt)
                si += lit
                di += cnt
            }
        }
        return out
    }
}
