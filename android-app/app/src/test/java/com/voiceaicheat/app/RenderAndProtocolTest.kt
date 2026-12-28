package com.voiceaicheat.app

import com.voiceaicheat.app.audio.ImaAdpcmDecoder
import com.voiceaicheat.app.gemini.GroqWhisperClient
import com.voiceaicheat.app.protocol.ProtocolCodec
import com.voiceaicheat.app.render.BitmapXbmRleEncoder
import com.voiceaicheat.app.render.BlockRendererRegistry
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

    @Test
    fun markdownStrippingHandlesCrossChunkBoldAndBullets() {
        val emitted = mutableListOf<String>()
        val dispatcher = HybridStreamDispatcher(
            onText = { emitted.add(it) },
            onBitmap = { _, _, _ -> }
        )
        // Simulate "**" split cleanly across two SSE/BLE chunks
        dispatcher.feedDelta("## Заголовок\n* Важный *")
        dispatcher.feedDelta("*термин** и __подчерк__\n")
        dispatcher.finish()

        val joined = emitted.joinToString("")
        assertFalse("No '**' allowed: $joined", joined.contains("**"))
        assertFalse("No '__' allowed: $joined", joined.contains("__"))
        assertFalse("No leading '##' allowed: $joined", joined.contains("##"))
        assertTrue("Leading '* ' must become '- ': $joined", joined.contains("- Важный термин и подчерк"))
    }

    @Test
    fun rawPcm16DecodeAndClickTrimWork() {
        // 1000 samples (62.5 ms) LE round-trip
        val bytes = byteArrayOf(0x00, 0x00, 0xE8.toByte(), 0x03, 0x18, 0xFC.toByte())
        val decoded = ImaAdpcmDecoder.decodeRawPcm16(bytes)
        assertArrayEquals(shortArrayOf(0, 1000, -1000), decoded)

        // 1000 ms signal with loud button clicks at start (0..50ms) and end (910..1000ms)
        val sr = 16000
        val samples = ShortArray(sr) { i ->
            when {
                i < 800 -> 30000 // press click
                i >= sr - 1440 -> -30000 // release click
                else -> 1000
            }
        }
        val trimmed = ImaAdpcmDecoder.trimAndFadePcm(samples, sr)
        // Expected length: 16000 - 800 (50ms) - 1440 (90ms) = 13760
        assertEquals(13760, trimmed.size)
        // Fade-in starts at 0 and reaches 1000 cleanly; fade-out ends near 0
        assertEquals(0, trimmed[0].toInt())
        assertEquals(0, trimmed[trimmed.lastIndex].toInt())
        assertEquals(1000, trimmed[trimmed.size / 2].toInt())

        // Short clip (300ms <= 450ms) must NOT be trimmed
        val shortClip = ShortArray(4800) { 500 }
        assertEquals(4800, ImaAdpcmDecoder.trimAndFadePcm(shortClip, sr).size)
    }

    @Test
    fun protocolConfigV05AndSessionIdRoundTrip() {
        val cfg = ProtocolCodec.DeviceConfig(
            recordMode = ProtocolCodec.RECORD_MODE_HOLD,
            pressDebounceMs = 25,
            releaseDebounceMs = 90,
            longPressMs = 550,
            oledContrast = 200,
            queryMode = ProtocolCodec.QUERY_MODE_VERIFY,
            micSensitivity = ProtocolCodec.MIC_SENS_WHISPER,
            audioCodec = ProtocolCodec.AUDIO_CODEC_RAW_PCM_16
        )
        val encoded = ProtocolCodec.encodeConfigSet(cfg)
        assertEquals(14, encoded.size)
        val decoded = ProtocolCodec.decodeConfigState(encoded)!!
        assertEquals(ProtocolCodec.AUDIO_CODEC_RAW_PCM_16, decoded.audioCodec)
        assertEquals(ProtocolCodec.QUERY_MODE_VERIFY, decoded.queryMode)

        val prompt = GroqWhisperClient.buildPrompt("A".repeat(250), "Математика", "Графики")
        assertTrue(prompt.length <= 200)
    }

    @Test
    fun optimisticStreamingEmitsWordsBeforeNewline() {
        val emitted = mutableListOf<String>()
        val dispatcher = HybridStreamDispatcher(
            onText = { emitted.add(it) },
            onBitmap = { _, _, _ -> }
        )
        // Feed plain Russian prose WITHOUT a trailing '\n'
        dispatcher.feedDelta("Кора мозга отвечает за ")
        dispatcher.feedDelta("высшие функции человека")
        assertTrue("Expected words streamed BEFORE newline, got: $emitted", emitted.isNotEmpty())
        val streamedBeforeNewline = emitted.joinToString("")
        assertTrue(streamedBeforeNewline.contains("Кора мозга"))
        dispatcher.finish()
        val full = emitted.joinToString("")
        assertTrue(full.contains("высшие функции человека"))
    }

    @Test
    fun duplicateSeqFramesAreFilteredOutFromAudioStream() {
        val tracker = ProtocolCodec.SeqTracker()
        val accepted = mutableListOf<Int>()
        val incomingSeqs = listOf(1, 2, 2, 3, 3, 3, 4)
        for (seq in incomingSeqs) {
            val res = tracker.check(seq)
            if (!res.isDuplicate) {
                accepted.add(seq)
            }
        }
        assertEquals(listOf(1, 2, 3, 4), accepted)
        assertEquals(3L, tracker.totalDuplicates)
        assertEquals(0L, tracker.totalGaps)
    }

    @Test
    fun longLogFormulaWrapsWithoutRawLogAndFits124Px() {
        val raw = "\\log_a(xy) = \\log_a x + \\log_a y"
        val processed = MathCanvasRenderer.preprocessLatex(raw)
        assertFalse("Raw \\log must be replaced: $processed", processed.contains("\\log"))
        assertTrue("Processed formula must contain 'log': $processed", processed.contains("log"))

        val wrapped = MathCanvasRenderer.wrapFormulaLines(raw, maxWidthPx = 122)
        assertTrue("Long formula should wrap into multiple lines: $wrapped", wrapped.size >= 2)
        for (line in wrapped) {
            assertFalse("No raw \\log in wrapped line: $line", line.contains("\\log"))
            assertTrue("Wrapped line should stay compact (<= 24 chars): $line", line.length <= 26)
        }
    }

    @Test
    fun domainWithNeqNeverLeaksBackslashToPlainText() {
        val raw = "ОДЗ: x > 0, a > 0, a \\neq 1"
        val action = HybridStreamDispatcher.classifyLine(raw)
        assertTrue("Line with \\neq MUST render as 2D math block, got: $action", action is HybridStreamDispatcher.LineAction.RenderMath)

        // Verify preprocessing replaces \neq cleanly with ≠ and leaves zero backslashes
        val processed = MathCanvasRenderer.preprocessLatex(raw)
        assertTrue("Preprocessed must contain ≠: $processed", processed.contains('≠'))
        assertFalse("No backslash may remain: $processed", processed.contains('\\'))
        assertFalse("No \\neq may remain: $processed", processed.contains("\\neq"))

        // Verify optimistic streaming triggers buffering (zero plain text emitted for \neq line)
        val emitted = mutableListOf<String>()
        val dispatcher = HybridStreamDispatcher(
            onText = { emitted.add(it) },
            onBitmap = { _, _, _ -> }
        )
        dispatcher.feedDelta("ОДЗ: x > 0, a > 0, a \\neq 1")
        assertTrue("Line with \\neq must NOT stream to plain text: $emitted", emitted.isEmpty())

        val norm = HybridStreamDispatcher.normalizeOledText("Тест — «важно» • пункт – два")
        assertEquals("Тест - \"важно\" - пункт - два", norm)
    }

    @Test
    fun protocolConfigV08IncludesWordWrapMode() {
        val cfg = ProtocolCodec.DeviceConfig(
            audioCodec = ProtocolCodec.AUDIO_CODEC_RAW_PCM_16,
            audioTxMode = ProtocolCodec.AUDIO_TX_AFTER_STOP,
            scrollLines = 4,
            wordWrapMode = ProtocolCodec.WORD_WRAP_COMPACT_BREAK
        )
        val encoded = ProtocolCodec.encodeConfigSet(cfg)
        assertEquals(14, encoded.size)
        val decoded = ProtocolCodec.decodeConfigState(encoded)!!
        assertEquals(ProtocolCodec.AUDIO_TX_AFTER_STOP, decoded.audioTxMode)
        assertEquals(4, decoded.scrollLines)
        assertEquals(ProtocolCodec.WORD_WRAP_COMPACT_BREAK, decoded.wordWrapMode)
    }

    @Test
    fun escapedBracesRenderCleanlyWithoutBackslashes() {
        val out = MathCanvasRenderer.preprocessLatex("Ответ: x \\in \\{2; 3\\}")
        assertTrue("Expected ∈: $out", out.contains('∈'))
        assertTrue("Expected {2; 3}: $out", out.contains("{2; 3}"))
        assertFalse("Zero backslashes allowed: $out", out.contains('\\'))
    }

    @Test
    fun intervalsDirectiveAndLeadingPrefixSplitWork() {
        val directive = "INTERVALS: [-5], [0], [5] | -, +, -, + | want=+"
        assertTrue(HybridStreamDispatcher.hasSpecialTrigger(directive))
        val spec = PlotAndTableRenderer.parseIntervals(directive)!!
        assertEquals(3, spec.points.size)
        assertEquals("-5", spec.points[0].label)
        assertTrue(spec.points[0].filled)
        assertEquals(listOf('-', '+', '-', '+'), spec.signs)
        assertEquals('+', spec.want)

        val emitted = mutableListOf<String>()
        val dispatcher = HybridStreamDispatcher(
            onText = { emitted.add(it) },
            onBitmap = { _, _, _ -> }
        )
        dispatcher.feedDelta(directive)
        assertTrue("INTERVALS directive must NOT stream into plain text: $emitted", emitted.isEmpty())

        val (prefix, formula) = HybridStreamDispatcher.splitLeadingTextPrefix("Квадратное уравнение: \$ax^2 + bx + c = 0\$")
        assertEquals("Квадратное уравнение:", prefix)
        assertEquals("\$ax^2 + bx + c = 0\$", formula)
    }

    @Test
    fun preprocessLatexReplacesIffImpliesAndStripsUnknownBackslashes() {
        val out = MathCanvasRenderer.preprocessLatex("x^2 = 1 \\iff x = \\pm 1 \\implies |x| = 1 \\unknowncmd")
        assertTrue("Expected ⇔: $out", out.contains('⇔'))
        assertTrue("Expected ⇒: $out", out.contains('⇒'))
        assertTrue("Expected ±: $out", out.contains('±'))
        assertFalse("Zero backslashes allowed: $out", out.contains('\\'))
    }

    @Test
    fun whisperHallucinationFilterCatchesSilenceGarbage() {
        assertTrue(GroqWhisperClient.isWhisperHallucination("Субтитры создавал DimaTorzok"))
        assertTrue(GroqWhisperClient.isWhisperHallucination("Продолжение следует..."))
        assertTrue(GroqWhisperClient.isWhisperHallucination("Спасибо за просмотр"))
        assertTrue(GroqWhisperClient.isWhisperHallucination("..."))
        assertFalse(GroqWhisperClient.isWhisperHallucination("Штурм Зимнего дворца"))
        // SDH sound-effect filters (Stage 2.2.8)
        assertTrue(GroqWhisperClient.isWhisperHallucination("ТЕЛЕФОННЫЙ ЗВОНОК"))
        assertTrue(GroqWhisperClient.isWhisperHallucination("[МУЗЫКА]"))
        assertTrue(GroqWhisperClient.isWhisperHallucination("(смех)"))
        assertTrue(GroqWhisperClient.isWhisperHallucination("СТУК В ДВЕРЬ"))
        assertTrue(GroqWhisperClient.isWhisperHallucination("МУЗЫКА"))
        // Real acronyms & physics/math questions must pass
        assertFalse(GroqWhisperClient.isWhisperHallucination("КПД"))
        assertFalse(GroqWhisperClient.isWhisperHallucination("ОДЗ"))
        assertFalse(GroqWhisperClient.isWhisperHallucination("Скорость звука в воздухе"))
        assertFalse(GroqWhisperClient.isWhisperHallucination("Найди x = -(b/a)"))
    }

    @Test
    fun xbmToMonochromePixelsIsStrict1BitAndPreservesSolidFractionBar() {
        // Simulate a 20x15 fraction image where row y=7 is a solid 1px white horizontal fraction bar
        val w = 20
        val h = 15
        val rowBytes = (w + 7) / 8
        val xbm = ByteArray(rowBytes * h)
        val barRow = 7
        for (x in 0 until w) {
            xbm[barRow * rowBytes + (x ushr 3)] = (xbm[barRow * rowBytes + (x ushr 3)].toInt() or (1 shl (x and 7))).toByte()
        }
        val rle = BitmapXbmRleEncoder.packBitsEncode(xbm)
        val enc = BitmapXbmRleEncoder.EncodedXbm(w, h, xbm, rle)
        val pixels = BitmapXbmRleEncoder.xbmToMonochromePixels(enc)

        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF000000.toInt()
        assertEquals(w * h, pixels.size)
        for (c in pixels) {
            assertTrue("Pixel must be strictly black or white, got 0x${Integer.toHexString(c)}", c == white || c == black)
        }
        // Entire fraction bar row must be solid white (not blank after thresholding!)
        for (x in 0 until w) {
            assertEquals("Fraction bar pixel ($x, $barRow) must be white", white, pixels[barRow * w + x])
        }
    }

    @Test
    fun registryAndTolerantIntervalsParserHandleNumberedAndGroupedFormats() {
        val registry = BlockRendererRegistry()
        val numbered = "4. INTERVALS: [-5], (0), [5] | - + - + | want = -"
        assertTrue(registry.findRenderer(numbered) != null)
        assertTrue(HybridStreamDispatcher.hasSpecialTrigger(numbered, registry))

        val spec1 = PlotAndTableRenderer.parseIntervals(numbered)!!
        assertEquals(3, spec1.points.size)
        assertEquals("-5", spec1.points[0].label)
        assertTrue(spec1.points[0].filled)
        assertEquals("0", spec1.points[1].label)
        assertFalse(spec1.points[1].filled)
        assertEquals(listOf('-', '+', '-', '+'), spec1.signs)
        assertEquals('-', spec1.want)

        val grouped = "INTERVALS: [-5, 0, 5] | −, +, −, + | want=+"
        val spec2 = PlotAndTableRenderer.parseIntervals(grouped)!!
        assertEquals(3, spec2.points.size)
        assertTrue(spec2.points.all { it.filled })
        assertEquals(listOf('-', '+', '-', '+'), spec2.signs)
        assertEquals('+', spec2.want)

        // Ensure "4. INTERVALS: ..." never leaks into optimistic plain-text stream
        val emitted = mutableListOf<String>()
        val dispatcher = HybridStreamDispatcher(
            onText = { emitted.add(it) },
            onBitmap = { _, _, _ -> }
        )
        dispatcher.feedDelta("4. INTERVALS: [-5], (0), [5] | - + - + | want = -")
        assertTrue("Numbered INTERVALS must NOT leak to plain text: $emitted", emitted.isEmpty())
    }

    @Test
    fun commaPriorityWrappingKeepsLastAssignmentIntact() {
        val wrapped = MathCanvasRenderer.wrapFormulaLines("x_1 = 0, x_2 = 5, x_3 = -5", maxWidthPx = 100)
        assertTrue("Expected at least 2 wrapped lines: $wrapped", wrapped.size >= 2)
        assertEquals("x_1 = 0, x_2 = 5,", wrapped[0])
        assertEquals("x_3 = -5", wrapped[1])
    }

    @Test
    fun evalExpressionHandlesUnaryMinusNegativePowersAndOddRoots() {
        assertEquals(-4.0, PlotAndTableRenderer.evalExpression("-x^2", 2.0), 1e-6)
        assertEquals(5.0, PlotAndTableRenderer.evalExpression("(x-2)^(-3)+4", 3.0), 1e-6)
        assertEquals(3.0, PlotAndTableRenderer.evalExpression("(x-2)^(-3)+4", 1.0), 1e-6)
        assertEquals(-2.0, PlotAndTableRenderer.evalExpression("x^(1/3)", -8.0), 1e-6)
    }

    @Test
    fun systemIntervalsParserAndRegistryHandleDomainAndNumberedLines() {
        val registry = BlockRendererRegistry()
        val d1 = "SYSTEM_INTERVALS: ОДЗ: (-8; +inf) | Реш: (17; +inf)"
        assertTrue(registry.findRenderer(d1)?.javaClass?.simpleName == "SystemIntervalsBlockRenderer")
        val s1 = PlotAndTableRenderer.parseSystemIntervals(d1)!!
        assertEquals(2, s1.rows.size)
        assertEquals("ОДЗ", s1.rows[0].label)
        assertEquals("Реш", s1.rows[1].label)
        assertEquals(listOf(-8.0, 17.0), s1.sortedPoints.map { it.first })

        val d2 = "5. SYSTEM_INTERVALS: 1: (-∞; -2] U [3; +∞) | 2: (-5; 4)"
        assertTrue(registry.findRenderer(d2)?.javaClass?.simpleName == "SystemIntervalsBlockRenderer")
        val s2 = PlotAndTableRenderer.parseSystemIntervals(d2)!!
        assertEquals(2, s2.rows.size)
        assertEquals(2, s2.rows[0].spans.size)
        assertEquals(listOf(-5.0, -2.0, 3.0, 4.0), s2.sortedPoints.map { it.first })
    }

    @Test
    fun infinityWordAndAnswerIntervalNeverLeakToPlainText() {
        val action = HybridStreamDispatcher.classifyLine("Ответ: (17; +infinity)")
        assertTrue("Expected RenderMath for +infinity: $action", action is HybridStreamDispatcher.LineAction.RenderMath)

        val (prefix, formula) = HybridStreamDispatcher.splitLeadingTextPrefix("Ответ: (17; +infinity)")
        assertEquals("Ответ:", prefix)
        assertEquals("(17; +infinity)", formula)

        val processed = MathCanvasRenderer.preprocessLatex("(17; +infinity)")
        assertEquals("(17; +∞)", processed)
        assertFalse(processed.contains("infinity", ignoreCase = true))
    }

    @Test
    fun timeSyncRoundTripHandlesPositiveAndNegativeOffsets() {
        val pos = ProtocolCodec.encodeTimeSync(1798377600L, 180)
        assertEquals(6, pos.size)
        val dp = ProtocolCodec.decodeTimeSync(pos)!!
        assertEquals(1798377600L, dp.utcSec)
        assertEquals(180, dp.tzOffsetMin)

        val neg = ProtocolCodec.encodeTimeSync(1798377600L, -300)
        val dn = ProtocolCodec.decodeTimeSync(neg)!!
        assertEquals(1798377600L, dn.utcSec)
        assertEquals(-300, dn.tzOffsetMin)
    }

    @Test
    fun uiLayout21ByteRoundTripAndSanitizationWork() {
        val bad = ProtocolCodec.UiLayoutConfig(
            idleClockStyle = 9,
            signalStyle = 2,
            batteryStyle = 3,
            bossMode = 1,
            menuVisibleMask = 0x00, // Must sanitize to 0x03FF (prevent empty menu!)
            menuOrder = listOf(9, 9, 99, 2, 0, 1) // Must deduplicate & fill missing IDs
        )
        val enc = ProtocolCodec.encodeUiLayout(bad)
        assertEquals(21, enc.size)
        val dec = ProtocolCodec.decodeUiLayout(enc)!!
        assertEquals(3, dec.version)
        assertEquals(1, dec.idleClockStyle)
        assertEquals(2, dec.signalStyle)
        assertEquals(3, dec.batteryStyle)
        assertEquals(1, dec.bossMode)
        assertEquals(0x03FF, dec.menuVisibleMask)
        assertEquals(listOf(9, 2, 0, 1, 3, 4, 5, 6, 7, 8), dec.menuOrder)
    }

    @Test
    fun uiLayoutV1AndV2MigrateCleanlyToV3() {
        // Legacy v1 layout (16B): mask=0x3B (item 2 "+Voice" hidden), order=[0,1,2,3,4,5]
        val v1 = byteArrayOf(
            1, // version
            2, 1, 2, 1, 0, 1, // styles + boss
            0x3B, // old 6-bit mask
            0, 1, 2, 3, 4, 5, // old menuOrder
            1, 0 // flags, reserved
        )
        val dec1 = ProtocolCodec.decodeUiLayout(v1)!!
        assertEquals(3, dec1.version)
        assertEquals(2, dec1.idleClockStyle)
        assertEquals(1, dec1.bossMode)
        assertEquals(1, dec1.flags)
        assertEquals(listOf(0, 1, 9, 2, 3, 4, 5, 6, 7, 8), dec1.menuOrder)
        assertEquals(0, dec1.menuVisibleMask and (1 shl 5))
        assertTrue((dec1.menuVisibleMask and (1 shl 9)) != 0)
        assertTrue((dec1.menuVisibleMask and (1 shl 2)) != 0)

        // Legacy v2 layout (20B): mask=0x01FB (item 2 History hidden), order=[0,1,2,3,4,5,6,7,8]
        val v2 = byteArrayOf(
            2, // version
            1, 1, 1, 1, 1, 0, // styles + boss
            0xFB.toByte(), 0x01, // 9-bit mask LE (bit 2 off)
            0, 1, 2, 3, 4, 5, 6, 7, 8, // v2 menuOrder
            0, 0 // flags, reserved
        )
        val dec2 = ProtocolCodec.decodeUiLayout(v2)!!
        assertEquals(3, dec2.version)
        assertEquals(listOf(0, 1, 9, 2, 3, 4, 5, 6, 7, 8), dec2.menuOrder)
        assertEquals(0, dec2.menuVisibleMask and (1 shl 2))
        assertTrue((dec2.menuVisibleMask and (1 shl 9)) != 0)
    }

    @Test
    fun textQuerySendAndKeyboardConfigV011CodecsWork() {
        val textUtf8 = "Реши x^2 - 4 = 0, подробно".toByteArray(Charsets.UTF_8)
        val tqPayload = java.nio.ByteBuffer.allocate(5 + textUtf8.size)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .put((ProtocolCodec.TEXT_QUERY_FLAG_CONTINUE_CHAT or ProtocolCodec.TEXT_QUERY_FLAG_FROM_PREVIEW).toByte())
            .putInt(42)
            .put(textUtf8)
            .array()
        val tq = ProtocolCodec.decodeTextQuerySend(tqPayload)!!
        assertTrue(tq.continueChat)
        assertTrue(tq.fromPreview)
        assertEquals(42L, tq.chatId)
        assertEquals("Реши x^2 - 4 = 0, подробно", tq.text)

        val customCfg = ProtocolCodec.KeyboardConfig(
            repeatMs = 110,
            holdDelayMs = 280,
            navMode = ProtocolCodec.KB_NAV_ROWS,
            longRowAction = ProtocolCodec.KB_LONG_BS,
            btnRow = ProtocolCodec.KB_BTN_UP,
            btnCol = ProtocolCodec.KB_BTN_OK,
            btnSelect = ProtocolCodec.KB_BTN_DOWN,
            rowSize = ProtocolCodec.KB_ROW_SIZE_LARGE,
            mathSubjectIds = listOf(1, 3),
            textRows = listOf(
                listOf("а", "б", "в"),
                listOf(ProtocolCodec.KB_TOK_SPACE, ProtocolCodec.KB_TOK_LEFT, ProtocolCodec.KB_TOK_RIGHT, ProtocolCodec.KB_TOK_BS, ProtocolCodec.KB_TOK_SWITCH, ProtocolCodec.KB_TOK_CANCEL)
            ),
            mathRows = listOf(
                listOf("1", "2", "x", ProtocolCodec.KB_TOK_FRAC),
                listOf(ProtocolCodec.KB_TOK_SWITCH, ProtocolCodec.KB_TOK_CANCEL)
            )
        )
        val enc = ProtocolCodec.encodeKeyboardConfig(customCfg)
        assertTrue(enc.size <= ProtocolCodec.KEYBOARD_CONFIG_MAX_BYTES)
        assertEquals(4, enc[0].toInt() and 0xFF)
        assertEquals(ProtocolCodec.KB_ROW_SIZE_LARGE, enc[10].toInt() and 0xFF)
        val dec = ProtocolCodec.decodeKeyboardConfig(enc)!!
        assertEquals(4, dec.version)
        assertEquals(110, dec.repeatMs)
        assertEquals(280, dec.holdDelayMs)
        assertEquals(ProtocolCodec.KB_NAV_ROWS, dec.navMode)
        assertEquals(ProtocolCodec.KB_LONG_BS, dec.longRowAction)
        assertEquals(ProtocolCodec.KB_BTN_UP, dec.btnRow)
        assertEquals(ProtocolCodec.KB_BTN_OK, dec.btnCol)
        assertEquals(ProtocolCodec.KB_BTN_DOWN, dec.btnSelect)
        assertEquals(ProtocolCodec.KB_ROW_SIZE_LARGE, dec.rowSize)
        assertEquals(listOf(1, 3), dec.mathSubjectIds)
        assertEquals(customCfg.textRows, dec.textRows)
        assertEquals(customCfg.mathRows, dec.mathRows)

        // Duplicate button roles must sanitize back to {0, 2, 1}
        val badBtns = ProtocolCodec.sanitizeKeyboardConfig(
            customCfg.copy(btnRow = 1, btnCol = 1, btnSelect = 2)
        )
        assertEquals(ProtocolCodec.KB_BTN_UP, badBtns.btnRow)
        assertEquals(ProtocolCodec.KB_BTN_DOWN, badBtns.btnCol)
        assertEquals(ProtocolCodec.KB_BTN_OK, badBtns.btnSelect)

        // Backward compatibility: decode legacy v3 payload (no row_size)
        val v3Out = java.io.ByteArrayOutputStream()
        v3Out.write(3) // version 3
        v3Out.write(130); v3Out.write(0) // repeatMs
        v3Out.write(64); v3Out.write(1)  // holdDelayMs = 320
        v3Out.write(0); v3Out.write(0)   // navMode, longRowAction
        v3Out.write(0); v3Out.write(1); v3Out.write(2) // btnRow=0, btnCol=1, btnSelect=2
        v3Out.write(0) // mathSubjCount = 0
        v3Out.write(1); v3Out.write(1); v3Out.write(1); v3Out.write('a'.code) // textRows
        v3Out.write(1); v3Out.write(1); v3Out.write(1); v3Out.write('1'.code) // mathRows
        val decV3 = ProtocolCodec.decodeKeyboardConfig(v3Out.toByteArray())!!
        assertEquals(4, decV3.version)
        assertEquals(ProtocolCodec.KB_BTN_OK, decV3.btnCol)
        assertEquals(ProtocolCodec.KB_ROW_SIZE_COMPACT, decV3.rowSize)

        // Backward compatibility: decode legacy v2 payload (no btn_row/btn_col/btn_select/row_size)
        val v2Out = java.io.ByteArrayOutputStream()
        v2Out.write(2) // version 2
        v2Out.write(130); v2Out.write(0) // repeatMs
        v2Out.write(64); v2Out.write(1)  // holdDelayMs = 320
        v2Out.write(0) // navMode = ROWS
        v2Out.write(0) // longRowAction = PREV_ROW
        v2Out.write(0) // mathSubjCount = 0
        v2Out.write(1); v2Out.write(1); v2Out.write(1); v2Out.write('a'.code) // textRows
        v2Out.write(1); v2Out.write(1); v2Out.write(1); v2Out.write('1'.code) // mathRows
        val decV2 = ProtocolCodec.decodeKeyboardConfig(v2Out.toByteArray())!!
        assertEquals(4, decV2.version)
        assertEquals(ProtocolCodec.KB_BTN_UP, decV2.btnRow)
        assertEquals(ProtocolCodec.KB_BTN_DOWN, decV2.btnCol)
        assertEquals(ProtocolCodec.KB_BTN_OK, decV2.btnSelect)
        assertEquals(ProtocolCodec.KB_ROW_SIZE_COMPACT, decV2.rowSize)

        // Legacy v1 must return null so defaults v3 kick in
        val v1Bytes = byteArrayOf(1, 130.toByte(), 0, 64, 1, 0, 1, 1, 'a'.code.toByte(), 1, 1, '1'.code.toByte())
        assertTrue("Legacy v1 KeyboardConfig must return null", ProtocolCodec.decodeKeyboardConfig(v1Bytes) == null)

        // Default 4-row grid dimensions match firmware/src/oled_keyboard.cpp
        assertEquals(4, ProtocolCodec.DEFAULT_TEXT_ROWS.size)
        assertEquals(listOf(11, 11, 11, 9), ProtocolCodec.DEFAULT_TEXT_ROWS.map { it.size })
        assertEquals(4, ProtocolCodec.DEFAULT_MATH_ROWS.size)
        assertEquals(listOf(12, 15, 7, 6), ProtocolCodec.DEFAULT_MATH_ROWS.map { it.size })
    }

    @Test
    fun parseIntervalsAcceptsMixedBracketsLikeMinusFour() {
        val spec = PlotAndTableRenderer.parseIntervals("INTERVALS: [-4), [4] | -, +, + | want=+")
        assertTrue("Expected non-null IntervalSpec for mixed bracket typo [-4)", spec != null)
        assertEquals(2, spec!!.points.size)
        assertEquals("-4", spec.points[0].label)
        assertFalse("[-4) must be parsed as hollow/open point", spec.points[0].filled)
        assertEquals("4", spec.points[1].label)
        assertTrue("[4] must be parsed as filled/closed point", spec.points[1].filled)
        assertEquals(listOf('-', '+', '+'), spec.signs)
        assertEquals('+', spec.want)
    }

    @Test
    fun audioStart16ByteAndStreamStartEndV010CodecsWork() {
        val aBuf = java.nio.ByteBuffer.allocate(16).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putInt(16000)
            .put(ProtocolCodec.AUDIO_CODEC_RAW_PCM_16.toByte())
            .putShort(240.toShort())
            .putInt(77)
            .put(ProtocolCodec.AUDIO_FLAG_CONTINUE_CHAT.toByte())
            .putInt(42)
            .array()
        val a = ProtocolCodec.decodeAudioStart(aBuf)!!
        assertEquals(16000, a.sampleRate)
        assertEquals(77L, a.sessionId)
        assertTrue(a.continueChat)
        assertEquals(42L, a.chatId)

        val ss = ProtocolCodec.encodeStreamStart(123L, 42L)
        assertEquals(8, ss.size)
        val ssBuf = java.nio.ByteBuffer.wrap(ss).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(123, ssBuf.int)
        assertEquals(42, ssBuf.int)

        val se = ProtocolCodec.encodeStreamEnd(123L, ok = true, title = "Интегралы по частям и формулы")
        assertTrue(se.size > 5 && se.size <= 37)
        val seBuf = java.nio.ByteBuffer.wrap(se).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(123, seBuf.int)
        assertEquals(0, seBuf.get().toInt() and 0xFF)
    }

    @Test
    fun historyPinCacheLimitAndNotesV010CodecsWork() {
        val idxBytes = ProtocolCodec.encodeHistoryIndexSync(
            listOf(
                ProtocolCodec.HistoryIndexEntry(10L, true, "Квадратные уравнения"),
                ProtocolCodec.HistoryIndexEntry(11L, false, "Закон Ома")
            )
        )
        assertEquals(2, idxBytes[0].toInt() and 0xFF)

        val pinEnc = ProtocolCodec.encodeChatPinSet(10L, true)
        assertEquals(5, pinEnc.size)
        val pinDec = ProtocolCodec.decodeChatPinSet(pinEnc)!!
        assertEquals(10L, pinDec.chatId)
        assertTrue(pinDec.pinned)

        val limLow = ProtocolCodec.encodeCacheLimitSet(10)
        assertEquals(64, java.nio.ByteBuffer.wrap(limLow).order(java.nio.ByteOrder.LITTLE_ENDIAN).short.toInt())
        val limHigh = ProtocolCodec.encodeCacheLimitSet(9999)
        assertEquals(2048, java.nio.ByteBuffer.wrap(limHigh).order(java.nio.ByteOrder.LITTLE_ENDIAN).short.toInt())

        val longCyrillic = "Формула дискриминанта: D = b^2 - 4ac. ".repeat(60)
        val chunks = ProtocolCodec.encodeNoteUpsertChunks(7, "Шпаргалка Алгебра", longCyrillic)
        assertTrue("Expected multi-chunk note, got ${chunks.size}", chunks.size >= 2)
        val reconstructed = java.io.ByteArrayOutputStream()
        chunks.forEachIndexed { i, c ->
            assertTrue("Chunk exceeds 1400B: ${c.size}", c.size <= 1400)
            val buf = java.nio.ByteBuffer.wrap(c).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            assertEquals(7, buf.short.toInt() and 0xFFFF)
            assertEquals(i, buf.get().toInt() and 0xFF)
            val isLast = buf.get().toInt() != 0
            assertEquals(i == chunks.lastIndex, isLast)
            if (i == 0) {
                val tLen = buf.get().toInt() and 0xFF
                assertTrue(tLen in 1..32)
                buf.position(5 + tLen)
            }
            val rem = ByteArray(buf.remaining())
            buf.get(rem)
            reconstructed.write(rem)
        }
        assertEquals(longCyrillic, reconstructed.toString("UTF-8"))

        val del = ProtocolCodec.encodeNoteDelete(7)
        assertEquals(2, del.size)
        assertEquals(7, java.nio.ByteBuffer.wrap(del).order(java.nio.ByteOrder.LITTLE_ENDIAN).short.toInt())
    }

    @Test
    fun telemetryDecoderSupportsLegacy10ByteAndNew13ByteFormats() {
        val buf10 = java.nio.ByteBuffer.allocate(10).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putInt(120).putInt(7500).put((-62).toByte()).put(0.toByte()).array()
        val t10 = ProtocolCodec.decodeTelemetry(buf10)!!
        assertEquals(120L, t10.uptimeSeconds)
        assertEquals(7500L, t10.psramFreeKb)
        assertEquals(-62, t10.rssiDbm)
        assertEquals(0, t10.batMv)
        assertEquals(255, t10.batPct)

        val buf13 = java.nio.ByteBuffer.allocate(13).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putInt(240).putInt(7400).put((-55).toByte()).put(1.toByte())
            .putShort(3950.toShort()).put(82.toByte()).array()
        val t13 = ProtocolCodec.decodeTelemetry(buf13)!!
        assertEquals(240L, t13.uptimeSeconds)
        assertEquals(-55, t13.rssiDbm)
        assertEquals(3950, t13.batMv)
        assertEquals(82, t13.batPct)
    }

    @Test
    fun alignedWrappersAreStrippedInDispatcherAndMathRenderer() {
        val emitted = mutableListOf<String>()
        val dispatcher = HybridStreamDispatcher(
            onText = { emitted.add(it) },
            onBitmap = { _, _, _ -> }
        )
        dispatcher.feedDelta("\\begin{aligned}\n\\end{aligned}\n")
        assertTrue("Standalone aligned wrappers must not emit plain text: $emitted", emitted.isEmpty())

        val cleaned = MathCanvasRenderer.preprocessLatex("\\begin{aligned}125^{\\frac{1}{3}} &= \\sqrt[3]{125}\\end{aligned}")
        assertFalse("Must not contain 'begin': $cleaned", cleaned.contains("begin", ignoreCase = true))
        assertFalse("Must not contain 'end': $cleaned", cleaned.contains("end", ignoreCase = true))
        assertFalse("Must not contain 'aligned': $cleaned", cleaned.contains("aligned", ignoreCase = true))
        assertFalse("Must not contain '&': $cleaned", cleaned.contains('&'))
    }

    @Test
    fun systemIntervalsSupportsLatexFracAndRegistryIntercepts() {
        val registry = BlockRendererRegistry()
        val line = "SYSTEM_INTERVALS: ОДЗ: (-\\infty; 1.5) | Реш: [\\frac{40}{27}; +\\infty)"
        assertTrue(registry.findRenderer(line)?.javaClass?.simpleName == "SystemIntervalsBlockRenderer")
        val spec = PlotAndTableRenderer.parseSystemIntervals(line)
        assertTrue("Expected non-null SystemIntervalsSpec", spec != null)
        assertEquals(2, spec!!.sortedPoints.size)
        assertTrue("40/27 should be before 1.5: ${spec.sortedPoints}", spec.sortedPoints[0].second.contains("40/27"))
        assertTrue("1.5 should be second: ${spec.sortedPoints}", spec.sortedPoints[1].second.contains("1.5"))
    }

    @Test
    fun evalExpressionSupportsLatexFrac() {
        assertEquals(40.0 / 27.0, PlotAndTableRenderer.evalExpression("\\frac{40}{27}", 0.0), 1e-6)
    }
}
