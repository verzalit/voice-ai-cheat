package com.voiceaicheat.app.render

import android.graphics.Bitmap

/**
 * Splits a live Gemini SSE text stream into:
 * - Immediate plain text chunks (sent via STREAM_TEXT_CHUNK for instant live typing)
 * - 2D blocks (LaTeX formulas, systems, coordinate tables, PLOT directives) rendered
 *   into 1-bit XBM + PackBits RLE (sent via STREAM_BITMAP_RLE and shown inline on Android).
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
            onText(rx + "\n")
            pendingTableRowX = null
        }
    }

    private fun processLine(rawLine: String) {
        val trimmed = rawLine.trim()
        if (trimmed.isEmpty()) {
            if (inLatexEnv) {
                envBuf.append('\n')
            } else {
                onText("\n")
            }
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

        // Coordinate table detection: "x: -2 | -1 | 0" followed by "y: 4 | 1 | 0"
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
            onText(rx + "\n")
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

        // Single-line 2D formula detection
        if (looksLike2dFormula(trimmed)) {
            emitFormulaBlock(trimmed)
            return
        }

        // Plain prose line -> stream immediately!
        onText(rawLine + "\n")
    }

    private fun emitFormulaBlock(latex: String) {
        val bmp = MathCanvasRenderer.renderFormula(latex)
        val enc = BitmapXbmRleEncoder.encodeBitmap(bmp)
        onBitmap(bmp, enc, latex)
    }

    companion object {
        fun isTableRow(line: String, prefix: String): Boolean {
            return line.startsWith("$prefix:", ignoreCase = true) && line.contains('|')
        }

        fun looksLike2dFormula(line: String): Boolean {
            if (line.contains("\\frac") || line.contains("\\sqrt") ||
                line.contains("\\int") || line.contains("\\sum") || line.contains("\\prod")
            ) return true
            if (line.startsWith("$$") && line.endsWith("$$")) return true
            if (line.contains("^{") || line.contains("_{")) return true
            return false
        }
    }
}
