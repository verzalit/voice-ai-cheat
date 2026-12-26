package com.voiceaicheat.app

import com.voiceaicheat.app.audio.ImaAdpcmDecoder
import com.voiceaicheat.app.protocol.ProtocolCodec
import com.voiceaicheat.app.render.BitmapXbmRleEncoder
import com.voiceaicheat.app.render.HybridStreamDispatcher
import com.voiceaicheat.app.render.MathCanvasRenderer
import com.voiceaicheat.app.render.PlotAndTableRenderer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderAndProtocolTest {

    @Test
    fun packBitsRleRoundTrip() {
        val sample = ByteArray(256) { i ->
            when {
                i < 100 -> 0x00
                i < 140 -> 0xFF.toByte()
                else -> (i * 37).toByte()
            }
        }
        val rle = BitmapXbmRleEncoder.packBitsEncode(sample)
        val decoded = BitmapXbmRleEncoder.packBitsDecode(rle, sample.size)
        assertArrayEquals(sample, decoded)
        assertTrue("RLE should compress repeated runs", rle.size < sample.size)
    }

    @Test
    fun exprParserEvaluatesMathSafely() {
        assertEquals(4.0, PlotAndTableRenderer.evalExpression("x^2", -2.0), 1e-6)
        assertEquals(0.0, PlotAndTableRenderer.evalExpression("sin(pi)", 0.0), 1e-6)
        assertEquals(5.0, PlotAndTableRenderer.evalExpression("sqrt(9) + 2", 0.0), 1e-6)
        assertEquals(6.0, PlotAndTableRenderer.evalExpression("2x", 3.0), 1e-6)
        assertTrue(PlotAndTableRenderer.evalExpression("1/x", 0.0).isNaN())
    }

    @Test
    fun latexPreprocessorConvertsSymbolsAndScripts() {
        val out = MathCanvasRenderer.preprocessLatex("$$\\alpha² + \\beta \\leq \\sqrt(x) \\Rightarrow x \\in ℝ$$")
        assertTrue(out.contains("α"))
        assertTrue(out.contains("β"))
        assertTrue(out.contains("≤"))
        assertTrue(out.contains("^{2}"))
        assertTrue(out.contains("\\sqrt{x}"))
        assertTrue(out.contains("⇒"))
        assertTrue(out.contains("∈"))
    }

    @Test
    fun seqTrackerHandlesDuplicatesWithout65536Jump() {
        val tracker = ProtocolCodec.SeqTracker()
        assertEquals(0L, tracker.check(10).gapDelta)
        assertEquals(0L, tracker.check(11).gapDelta)
        val dup = tracker.check(11)
        assertTrue(dup.isDuplicate)
        assertEquals(0L, dup.gapDelta)
        assertEquals(0L, tracker.totalGaps)
        assertEquals(1L, tracker.totalDuplicates)
        assertEquals(0L, tracker.check(12).gapDelta)
    }

    @Test
    fun hybridDispatcherNeverLeaksDollarToPlainText() {
        val roots = HybridStreamDispatcher.classifyLine("Корни: \$x_1 = 2\$, \$x_2 = 3\$")
        assertTrue("Expected inline subscript line to render as 2D math block", roots is HybridStreamDispatcher.LineAction.RenderMath)

        val coeff = HybridStreamDispatcher.classifyLine("Коэффициент при \$x^2\$ равен \$1\$.")
        assertTrue("Expected inline exponent line to render as 2D math block", coeff is HybridStreamDispatcher.LineAction.RenderMath)

        val simple = HybridStreamDispatcher.classifyLine("Число \$1\$ и переменная \$x\$.")
        assertTrue(simple is HybridStreamDispatcher.LineAction.PlainText)
        val clean = (simple as HybridStreamDispatcher.LineAction.PlainText).cleanText
        assertFalse("Dollar sign must never leak to plain text: $clean", clean.contains('$'))
        assertEquals("Число 1 и переменная x.", clean)
    }

    @Test
    fun offlineNormalizationUsesSingleGain() {
        val raw = ShortArray(1000) { i -> if (i % 2 == 0) 2000 else -2000 }
        val stats = ImaAdpcmDecoder.computePcmStats(raw, 16000)
        assertEquals(2000, stats.peak98)
        val norm = ImaAdpcmDecoder.normalizePcm(raw, stats.peak98, isWhisper = false)
        // gain = min(6.0, 22000 / 2000) = 6.0 -> 2000 * 6 = 12000
        assertEquals(12000, norm[0].toInt())
        assertEquals(-12000, norm[1].toInt())
    }
}
