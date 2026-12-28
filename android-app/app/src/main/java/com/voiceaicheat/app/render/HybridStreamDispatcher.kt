package com.voiceaicheat.app.render

import android.graphics.Bitmap
import com.voiceaicheat.app.ui.screens.HybridFeedItem

/**
 * Optimistic real-time hybrid stream splitter:
 * - Plain text lines WITHOUT formula/table/plot triggers stream WORD-BY-WORD immediately
 *   (~14-24 byte chunks at space/punctuation boundaries) without waiting for '\n'!
 * - Lines containing '$', '\', '^', '_', '|', '√' or starting with 'PLOT:' / 'x:' / 'y:'
 *   switch to buffered mode until newline/end-of-env, render as crisp 1-bit DejaVuSans XBM,
 *   and emit STREAM_BITMAP_RLE.
 * - Zero raw Markdown ('**', '__', leading '# ', '* ') or '$' ever leaks into STREAM_TEXT_CHUNK.
 */
class HybridStreamDispatcher(
    private val onText: (String) -> Unit,
    private val onBitmap: (bitmap: Bitmap, encoded: BitmapXbmRleEncoder.EncodedXbm, label: String) -> Unit,
    private val registry: BlockRendererRegistry = BlockRendererRegistry()
) {
    private val lineBuf = StringBuilder()
    private var lineStreamedAny = false
    private var lineBufferingSpecial = false
    private var inLatexEnv = false
    private val envBuf = StringBuilder()
    private var pendingTableRowX: String? = null

    fun feedDelta(delta: String) {
        for (ch in delta) {
            if (ch == '\n') {
                val line = lineBuf.toString()
                lineBuf.clear()
                finishCurrentLine(line)
            } else if (ch != '\r') {
                lineBuf.append(ch)
                maybeFlushOptimisticWord()
            }
        }
    }

    fun finish() {
        if (lineBuf.isNotEmpty()) {
            val rest = lineBuf.toString()
            lineBuf.clear()
            finishCurrentLine(rest)
        }
        if (inLatexEnv && envBuf.isNotEmpty()) {
            emitFormulaBlock(envBuf.toString())
            envBuf.clear()
            inLatexEnv = false
        }
        pendingTableRowX?.let { rx ->
            emitPlainText(stripMarkdownAndDollars(rx) + "\n")
            pendingTableRowX = null
        }
    }

    private fun maybeFlushOptimisticWord() {
        if (inLatexEnv || lineBufferingSpecial || pendingTableRowX != null) return

        val cur = lineBuf.toString()
        if (cur.isEmpty()) return

        // Hold trailing single '*' or '_' in case the next char completes '**' or '__'
        if (cur.endsWith('*') || (cur.endsWith('_') && !cur.endsWith("__"))) return

        // If any formula/table/directive trigger appears, switch this line into buffered mode
        if (hasSpecialTrigger(cur, registry)) {
            lineBufferingSpecial = true
            return
        }

        // Wait until leading Markdown/numbering prefix ("### ", "* ", "4. ", "`", "PLOT:", "INTERVALS:", "SYSTEM_INTERVALS:") is unambiguous
        val trimmedStart = cur.trimStart()
        if (!lineStreamedAny) {
            if (trimmedStart.isEmpty()) return
            val first = trimmedStart[0]
            if (first == '#' && !trimmedStart.contains(' ')) return
            if (first == '*' && trimmedStart.length < 2) return
            if (first == '`') return
            if (NUMBERING_PREFIX_PARTIAL_RE.matches(trimmedStart)) return
            if (trimmedStart.equals("x", ignoreCase = true) ||
                trimmedStart.equals("y", ignoreCase = true) ||
                "PLOT:".startsWith(trimmedStart.uppercase()) ||
                "INTERVALS:".startsWith(trimmedStart.uppercase()) ||
                "SYSTEM_INTERVALS:".startsWith(trimmedStart.uppercase())
            ) {
                return
            }
        }

        // Hold "Ответ: ..." and interval notation "(a; b)" / "[a; b]" until newline so splitLeadingTextPrefix renders math cleanly!
        if (trimmedStart.startsWith("Ответ:", ignoreCase = true)) return
        if ((cur.contains('(') || cur.contains('[')) && cur.contains(';')) return

        // Check if we have enough bytes (~32-48) up to a word/punctuation boundary
        val byteLen = cur.toByteArray(Charsets.UTF_8).size
        if (byteLen < 32) return

        // Find last safe word boundary (space or punctuation followed by space)
        val cutIdx = findWordBoundary(cur)
        if (cutIdx <= 0) return

        val pieceRaw = cur.substring(0, cutIdx)
        val remaining = cur.substring(cutIdx)
        // Strip Markdown cleanly on the first chunk of a line (leading '#', '* ' -> '- ') and inline '**'/'__'
        val pieceClean = if (!lineStreamedAny) {
            stripMarkdownInlinePreserveTrailingSpace(pieceRaw, stripLeading = true)
        } else {
            stripMarkdownInlinePreserveTrailingSpace(pieceRaw, stripLeading = false)
        }

        lineBuf.clear()
        lineBuf.append(remaining)
        lineStreamedAny = true

        if (pieceClean.isNotEmpty()) {
            emitPlainText(pieceClean.replace("$$", "").replace("$", ""))
        }
    }

    private fun finishCurrentLine(rawLine: String) {
        val wasStreamed = lineStreamedAny
        val wasSpecial = lineBufferingSpecial
        lineStreamedAny = false
        lineBufferingSpecial = false

        var trimmed = rawLine.trim()
        if (trimmed.isEmpty()) {
            if (inLatexEnv) envBuf.append('\n') else onText("\n")
            return
        }

        // Completely ignore standalone LaTeX alignment/display wrapper lines (never emit text or bitmap!)
        if (STANDALONE_WRAPPER_RE.matches(trimmed)) {
            return
        }

        // Strip wrapper tags from line edges (and trailing '\\' outside cases/bmatrix)
        if (!inLatexEnv && !trimmed.contains("\\begin{cases}") && !trimmed.contains("\\begin{bmatrix}")) {
            trimmed = INLINE_WRAPPER_RE.replace(trimmed, "").trim()
            if (trimmed.endsWith("\\\\")) {
                trimmed = trimmed.removeSuffix("\\\\").trim()
            }
            if (trimmed.isEmpty()) return
        }

        // Multi-line LaTeX environment accumulation
        if (inLatexEnv) {
            envBuf.append('\n').append(trimmed)
            if (trimmed.contains("\\end{cases}") || trimmed.contains("\\end{bmatrix}")) {
                emitFormulaBlock(envBuf.toString())
                envBuf.clear()
                inLatexEnv = false
            }
            return
        }

        // Already streamed part of this line optimistically — flush tail cleanly!
        if (wasStreamed && !wasSpecial) {
            val tail = stripMarkdownAndDollars(rawLine)
            emitPlainText(if (tail.isNotEmpty()) "$tail\n" else "\n")
            return
        }

        // Open coordinate table detection: "x: -2 | -1 | 0" followed by "y: 4 | 1 | 0"
        if (pendingTableRowX != null) {
            val rx = pendingTableRowX!!
            pendingTableRowX = null
            if (isTableRow(trimmed, "y")) {
                val bmp = PlotAndTableRenderer.renderTable(rx, trimmed)
                if (bmp != null) {
                    val enc = BitmapXbmRleEncoder.encodeBitmap(bmp)
                    onBitmap(BitmapXbmRleEncoder.xbmToMonochromeBitmap(enc), enc, "Таблица")
                    return
                }
            }
            emitPlainText(stripMarkdownAndDollars(rx) + "\n")
        }
        if (isTableRow(trimmed, "x")) {
            pendingTableRowX = trimmed
            return
        }

        // Extensible directive block renderers (PLOT:, INTERVALS:, SYSTEM_INTERVALS:, future diagrams)
        if (registry.findRenderer(trimmed) != null) {
            val rendered = registry.renderLine(trimmed)
            if (rendered != null) {
                if (!rendered.leadingText.isNullOrBlank()) {
                    emitPlainText(stripMarkdown(rendered.leadingText) + "\n")
                }
                val enc = BitmapXbmRleEncoder.encodeBitmap(rendered.bitmap)
                onBitmap(BitmapXbmRleEncoder.xbmToMonochromeBitmap(enc), enc, rendered.label)
                return
            }
            // Do NOT fall through to MathCanvasRenderer (avoids ugly subscripted "SYSTEM_INTERVALS")
            val fallbackText = DIRECTIVE_PREFIX_RE.replace(trimmed, "")
                .replace(Regex("""\\d?frac\{([^}]*)\}\{([^}]*)\}"""), "$1/$2")
                .replace("\\infty", "∞")
                .replace("$", "")
                .trim()
            if (fallbackText.isNotEmpty()) {
                emitPlainText(stripMarkdown(fallbackText) + "\n")
            }
            return
        }

        // Multi-line LaTeX environment start
        if (trimmed.contains("\\begin{cases}") || trimmed.contains("\\begin{bmatrix}")) {
            if (trimmed.contains("\\end{cases}") || trimmed.contains("\\end{bmatrix}")) {
                emitFormulaBlock(trimmed)
            } else {
                inLatexEnv = true
                envBuf.clear()
                envBuf.append(trimmed)
            }
            return
        }

        val cleanLine = stripMarkdown(trimmed)
        when (val classified = classifyLine(cleanLine)) {
            is LineAction.RenderMath -> {
                val (prefix, formula) = splitLeadingTextPrefix(classified.expression)
                if (prefix != null && formula.isNotEmpty()) {
                    emitPlainText(prefix + "\n")
                    emitFormulaBlock(formula)
                } else {
                    if (wasStreamed) emitPlainText("\n")
                    emitFormulaBlock(classified.expression)
                }
            }
            is LineAction.PlainText -> emitPlainText(classified.cleanText + "\n")
        }
    }

    private fun emitPlainText(text: String) {
        onText(normalizeOledText(text))
    }

    private fun emitFormulaBlock(latex: String) {
        val clean = stripMarkdown(latex).replace("$$", "").replace("$", "").trim()
        val blocks = MathCanvasRenderer.renderFormulaBlocks(clean)
        for (bmp in blocks) {
            val enc = BitmapXbmRleEncoder.encodeBitmap(bmp)
            onBitmap(BitmapXbmRleEncoder.xbmToMonochromeBitmap(enc), enc, clean)
        }
    }

    sealed class LineAction {
        data class PlainText(val cleanText: String) : LineAction()
        data class RenderMath(val expression: String) : LineAction()
    }

    companion object {
        private val INLINE_MATH_RE = Regex("""\$([^$]+)\$""")
        private val STANDALONE_WRAPPER_RE = Regex(
            """^(?:\\\[|\\\]|\$\$|\\(?:begin|end)\{(?:aligned|align\*?|gather\*?|equation\*?|split|multline\*?|eqnarray\*?|displaymath)\})$"""
        )
        private val INLINE_WRAPPER_RE = Regex(
            """\\(?:begin|end)\{(?:aligned|align\*?|gather\*?|equation\*?|split|multline\*?|eqnarray\*?|displaymath)\}|\\\[|\\\]"""
        )
        private val DIRECTIVE_PREFIX_RE = Regex("""^(?:\d+\.\s*)?(?:SYSTEM_INTERVALS|INTERVALS|PLOT)\s*:\s*""", RegexOption.IGNORE_CASE)
        private val HAS_MATH_SYNTAX_RE = Regex("""(\\[a-zA-Z]+|\^|_|\{|\})""")
        private val LEADING_HASH_RE = Regex("""^#{1,6}\s+""")
        private val LEADING_STAR_BULLET_RE = Regex("""^\*\s+""")

        private val UNSUPPORTED_OLED_SYMBOLS = setOf(
            '≠', '≤', '≥', '∈', '∉', '≈', '≡', '∪', '∩', '⊂', '∅',
            '→', '←', '↔', '⇒', '⇐', '⇔', '∠', '△', '⊥', '∥', '∫', '∑', '∏', '∞', '√'
        )
        private val ANY_BACKSLASH_CMD_RE = Regex("""\\[a-zA-Z]+""")
        private val INFINITY_WORD_RE = Regex("""(?i)(?:^|[^a-zA-Zа-яА-Я])([+-]?infinity)\b""")
        private val NUMBERING_PREFIX_PARTIAL_RE = Regex("""^(\d+[.)]?|[-*•])\s*[A-Za-z_`]{0,18}$""")
        private val DEFAULT_REGISTRY = BlockRendererRegistry()

        /**
         * Normalizes typographic characters missing from u8g2_font_6x12_t_cyrillic
         * so nothing renders as blank boxes on the SSD1306 OLED.
         */
        fun normalizeOledText(raw: String): String {
            return raw
                .replace('—', '-')
                .replace('–', '-')
                .replace('«', '"')
                .replace('»', '"')
                .replace('•', '-')
        }

        fun hasSpecialTrigger(text: String, registry: BlockRendererRegistry = DEFAULT_REGISTRY): Boolean {
            // Strip Markdown "__" so bold/underline markers never falsely trigger subscript buffering
            val clean = text.replace("__", "")
            for (ch in clean) {
                if (ch == '$' || ch == '\\' || ch == '^' || ch == '_' || ch == '|' || ch in UNSUPPORTED_OLED_SYMBOLS) {
                    return true
                }
            }
            if (registry.hasStreamTrigger(clean)) return true
            if (INFINITY_WORD_RE.containsMatchIn(clean)) return true
            val t = clean.trimStart()
            return t.startsWith("x:", ignoreCase = true) ||
                t.startsWith("y:", ignoreCase = true)
        }

        /**
         * Splits a plain Russian/text label ending with ':' from a following formula,
         * e.g. "Квадратное уравнение: $ax^2 + bx + c = 0$" -> ("Квадратное уравнение:", "$ax^2 + bx + c = 0$").
         * Returns (null, line) if no clean label prefix exists.
         */
        fun splitLeadingTextPrefix(line: String): Pair<String?, String> {
            val colonIdx = line.indexOf(':')
            if (colonIdx <= 0 || colonIdx >= line.length - 1) return null to line
            val before = line.substring(0, colonIdx + 1).trim()
            val after = line.substring(colonIdx + 1).trim()
            if (after.isEmpty()) return null to line
            // Prefix must be pure plain text (no formula triggers)
            val prefixBody = before.dropLast(1)
            if (prefixBody.isBlank() || prefixBody.any {
                    it == '$' || it == '\\' || it == '^' || it == '_' || it == '|' || it in UNSUPPORTED_OLED_SYMBOLS
                }
            ) return null to line
            // Prefix should look like a label/phrase (contains at least one letter)
            if (prefixBody.none { it.isLetter() }) return null to line
            return before to after
        }

        private fun findWordBoundary(s: String): Int {
            for (i in s.lastIndex downTo 1) {
                val c = s[i]
                if (c == ' ') return i + 1
                if ((c == ',' || c == '.' || c == ';' || c == ':' || c == '!' || c == '?') && i < s.lastIndex) {
                    return i + 1
                }
            }
            return -1
        }

        private fun stripMarkdownInlinePreserveTrailingSpace(raw: String, stripLeading: Boolean): String {
            var s = raw.replace("**", "").replace("__", "").replace("`", "")
            if (stripLeading) {
                val leadTrim = s.trimStart()
                s = LEADING_HASH_RE.replace(leadTrim, "")
                s = LEADING_STAR_BULLET_RE.replace(s, "- ")
            }
            return s
        }

        fun stripMarkdown(raw: String): String {
            var s = raw.replace("**", "").replace("__", "").replace("`", "")
            s = LEADING_HASH_RE.replace(s, "")
            s = LEADING_STAR_BULLET_RE.replace(s, "- ")
            return s.trim()
        }

        fun stripMarkdownAndDollars(s: String): String {
            return stripSimpleDollars(stripMarkdown(s))
        }

        fun isTableRow(line: String, prefix: String): Boolean {
            return line.startsWith("$prefix:", ignoreCase = true) && line.contains('|')
        }

        fun looksLike2dFormula(line: String): Boolean {
            if (line.contains('\\') || ANY_BACKSLASH_CMD_RE.containsMatchIn(line)) return true
            if (line.contains('∞') || INFINITY_WORD_RE.containsMatchIn(line)) return true
            if (line.any { it in UNSUPPORTED_OLED_SYMBOLS }) return true
            if (line.startsWith("$$") && line.endsWith("$$")) return true
            if (line.contains("^{") || line.contains("_{")) return true
            if (Regex("""[a-zA-Zа-яА-Я0-9)][_^][a-zA-Z0-9{(]""").containsMatchIn(line)) return true
            return false
        }

        fun classifyLine(rawLine: String): LineAction {
            val trimmed = stripMarkdown(rawLine)
            if (looksLike2dFormula(trimmed)) {
                return LineAction.RenderMath(trimmed)
            }

            val matches = INLINE_MATH_RE.findAll(trimmed).toList()
            if (matches.isNotEmpty()) {
                val hasComplexMath = matches.any { HAS_MATH_SYNTAX_RE.containsMatchIn(it.groupValues[1]) }
                if (hasComplexMath) {
                    return LineAction.RenderMath(trimmed)
                }
                return LineAction.PlainText(stripSimpleDollars(trimmed))
            }

            return LineAction.PlainText(stripSimpleDollars(trimmed))
        }

        fun stripSimpleDollars(s: String): String {
            return s.replace("$$", "").replace("$", "").trim()
        }

        /** Render a complete saved model response into ordered TextBlock / 1-bit BitmapBlock items. */
        fun renderFullTextToFeedItems(fullText: String): List<HybridFeedItem> {
            val out = ArrayList<HybridFeedItem>()
            val dispatcher = HybridStreamDispatcher(
                onText = { txt ->
                    if (out.isNotEmpty() && out.last() is HybridFeedItem.TextBlock) {
                        val prev = out.removeAt(out.lastIndex) as HybridFeedItem.TextBlock
                        out.add(HybridFeedItem.TextBlock(prev.text + txt))
                    } else if (txt.isNotEmpty()) {
                        out.add(HybridFeedItem.TextBlock(txt))
                    }
                },
                onBitmap = { bmp, enc, label ->
                    out.add(HybridFeedItem.BitmapBlock(bmp, label, enc.rleBytes.size))
                }
            )
            dispatcher.feedDelta(fullText)
            dispatcher.finish()
            return out
        }
    }
}
