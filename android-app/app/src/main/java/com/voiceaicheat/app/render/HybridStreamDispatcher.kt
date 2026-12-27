package com.voiceaicheat.app.render

import android.graphics.Bitmap

/**
 * Splits a live Gemini SSE stream into:
 * - Clean plain text chunks (ZERO raw '$' or LaTeX commands ever leak into STREAM_TEXT_CHUNK!)
 * - Crisp 2D DejaVuSans 1-bit XBM blocks (formulas, inline $...$ expressions with _/^/\\frac/\\sqrt,
 *   cases/bmatrix systems, open coordinate tables, clean plots).
 */
class HybridStreamDispatcher(
    private val onText: (String) -> Unit,
    private val onBitmap: (bitmap: Bitmap, encoded: BitmapXbmRleEncoder.EncodedXbm, label: String) -> Unit
) {
    private val lineBuf = StringBuilder()
    private var inLatexEnv = false
    private val envBuf = StringBuilder()
    private var pendingTableRowX: String? = null

    fun feedDelta(delta: String) {
        for (ch in delta) {
            if (ch == '\n') {
                val line = lineBuf.toString()
                lineBuf.clear()
                processLine(line)
            } else if (ch != '\r') {
                lineBuf.append(ch)
            }
        }
    }

    fun finish() {
        if (lineBuf.isNotEmpty()) {
            val rest = lineBuf.toString()
            lineBuf.clear()
            processLine(rest)
        }
        if (inLatexEnv && envBuf.isNotEmpty()) {
            emitFormulaBlock(envBuf.toString())
            envBuf.clear()
            inLatexEnv = false
        }
        pendingTableRowX?.let { rx ->
            onText(stripMarkdownAndDollars(rx) + "\n")
            pendingTableRowX = null
        }
    }

    private fun processLine(rawLine: String) {
        val trimmed = rawLine.trim()
        if (trimmed.isEmpty()) {
            if (inLatexEnv) envBuf.append('\n') else onText("\n")
            return
        }

        // Accumulate multi-line \begin{cases}...\end{cases} or \begin{bmatrix}...\end{bmatrix}
        if (inLatexEnv) {
            envBuf.append('\n').append(trimmed)
            if (trimmed.contains("\\end{cases}") || trimmed.contains("\\end{bmatrix}")) {
                emitFormulaBlock(envBuf.toString())
                envBuf.clear()
                inLatexEnv = false
            }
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
                    onBitmap(bmp, enc, "Таблица")
                    return
                }
            }
            onText(stripMarkdownAndDollars(rx) + "\n")
        }
        if (isTableRow(trimmed, "x")) {
            pendingTableRowX = trimmed
            return
        }

        // Function plot directive
        if (trimmed.startsWith("PLOT:", ignoreCase = true)) {
            val bmp = PlotAndTableRenderer.renderPlot(trimmed)
            if (bmp != null) {
                val enc = BitmapXbmRleEncoder.encodeBitmap(bmp)
                onBitmap(bmp, enc, trimmed)
                return
            }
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

        // Any line with real LaTeX / subscript / superscript / inline math formula -> render 1-bit block
        val cleanLine = stripMarkdown(trimmed)
        when (val classified = classifyLine(cleanLine)) {
            is LineAction.RenderMath -> emitFormulaBlock(classified.expression)
            is LineAction.PlainText -> onText(classified.cleanText + "\n")
        }
    }

    private fun emitFormulaBlock(latex: String) {
        // Strip Markdown markers and inline '$' delimiters while preserving LaTeX commands
        val clean = stripMarkdown(latex).replace("$$", "").replace("$", "").trim()
        val bmp = MathCanvasRenderer.renderFormula(clean)
        val enc = BitmapXbmRleEncoder.encodeBitmap(bmp)
        onBitmap(bmp, enc, clean)
    }

    sealed class LineAction {
        data class PlainText(val cleanText: String) : LineAction()
        data class RenderMath(val expression: String) : LineAction()
    }

    companion object {
        private val INLINE_MATH_RE = Regex("""\$([^$]+)\$""")
        private val HAS_MATH_SYNTAX_RE = Regex("""(\\[a-zA-Z]+|\^|_|\{|\})""")
        private val LEADING_HASH_RE = Regex("""^#{1,6}\s+""")
        private val LEADING_STAR_BULLET_RE = Regex("""^\*\s+""")

        /**
         * Strips Markdown formatting ("**", "__", leading "# ", "* " -> "- ") cleanly.
         * Applied before sending ANY text chunk to OLED or rendering ANY formula block.
         */
        fun stripMarkdown(raw: String): String {
            var s = raw.replace("**", "").replace("__", "")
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
            if (line.contains("\\frac") || line.contains("\\sqrt") ||
                line.contains("\\int") || line.contains("\\sum") || line.contains("\\prod") ||
                line.contains("\\begin{")
            ) return true
            if (line.startsWith("$$") && line.endsWith("$$")) return true
            if (line.contains("^{") || line.contains("_{")) return true
            if (Regex("""[a-zA-Zа-яА-Я0-9)][_^][a-zA-Z0-9{(]""").containsMatchIn(line)) return true
            return false
        }

        /**
         * Strips trivial "$1$" / "$x$" wrappers cleanly to plain text.
         * Never leaves any raw '$' or LaTeX command inside PlainText output!
         */
        fun classifyLine(rawLine: String): LineAction {
            val trimmed = stripMarkdown(rawLine)
            if (looksLike2dFormula(trimmed)) {
                return LineAction.RenderMath(trimmed)
            }

            // Check every inline $...$ span
            val matches = INLINE_MATH_RE.findAll(trimmed).toList()
            if (matches.isNotEmpty()) {
                val hasComplexMath = matches.any { HAS_MATH_SYNTAX_RE.containsMatchIn(it.groupValues[1]) }
                if (hasComplexMath) {
                    return LineAction.RenderMath(trimmed)
                }
                // Simple "$1$", "$x$", "$2 + 2 = 4$" -> cleanly strip '$'
                return LineAction.PlainText(stripSimpleDollars(trimmed))
            }

            // Safety net: strip any stray '$' or Markdown leak
            return LineAction.PlainText(stripSimpleDollars(trimmed))
        }

        fun stripSimpleDollars(s: String): String {
            return s.replace("$$", "").replace("$", "").trim()
        }
    }
}
