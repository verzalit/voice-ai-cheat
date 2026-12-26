package com.voiceaicheat.app.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Recursive 2D LaTeX renderer onto monochrome Android Canvas (ARGB_8888 -> 1-bit XBM).
 * Zero anti-aliasing for sharp pixels on 0.96" SSD1306 128x64 OLED.
 */
object MathCanvasRenderer {

    private val GREEK_AND_OPS = mapOf(
        "\\alpha" to "α", "\\beta" to "β", "\\gamma" to "γ", "\\delta" to "δ",
        "\\epsilon" to "ε", "\\varepsilon" to "ε", "\\zeta" to "ζ", "\\eta" to "η",
        "\\theta" to "θ", "\\iota" to "ι", "\\kappa" to "κ", "\\lambda" to "λ",
        "\\mu" to "μ", "\\nu" to "ν", "\\xi" to "ξ", "\\pi" to "π", "\\rho" to "ρ",
        "\\sigma" to "σ", "\\tau" to "τ", "\\upsilon" to "υ", "\\phi" to "φ",
        "\\varphi" to "φ", "\\chi" to "χ", "\\psi" to "ψ", "\\omega" to "ω",
        "\\Gamma" to "Γ", "\\Delta" to "Δ", "\\Theta" to "Θ", "\\Lambda" to "Λ",
        "\\Xi" to "Ξ", "\\Pi" to "Π", "\\Sigma" to "Σ", "\\Phi" to "Φ",
        "\\Psi" to "Ψ", "\\Omega" to "Ω",
        "\\pm" to "±", "\\mp" to "∓", "\\cdot" to "·", "\\times" to "×",
        "\\div" to "÷", "\\leq" to "≤", "\\le" to "≤", "\\geq" to "≥", "\\ge" to "≥",
        "\\neq" to "≠", "\\ne" to "≠", "\\approx" to "≈", "\\equiv" to "≡",
        "\\infty" to "∞", "\\in" to "∈", "\\notin" to "∉", "\\cup" to "∪",
        "\\cap" to "∩", "\\subset" to "⊂", "\\emptyset" to "∅", "\\varnothing" to "∅",
        "\\to" to "→", "\\rightarrow" to "→", "\\leftarrow" to "←",
        "\\leftrightarrow" to "↔", "\\Rightarrow" to "⇒", "\\Leftarrow" to "⇐",
        "\\Leftrightarrow" to "⇔", "\\angle" to "∠", "\\triangle" to "△",
        "\\perp" to "⊥", "\\parallel" to "∥", "\\int" to "∫", "\\sum" to "∑",
        "\\prod" to "∏", "\\degree" to "°", "\\circ" to "°", "\\left" to "", "\\right" to ""
    )

    private val VECTOR_SYMBOLS = setOf(
        '∈', '∉', '∪', '∩', '⊂', '∅', '→', '←', '↔', '⇒', '⇔',
        '∠', '△', '⊥', '∥', '∫', '∑', '∏'
    )

    private val UNICODE_SUP = mapOf(
        '⁰' to "0", '¹' to "1", '²' to "2", '³' to "3", '⁴' to "4",
        '⁵' to "5", '⁶' to "6", '⁷' to "7", '⁸' to "8", '⁹' to "9",
        '⁺' to "+", '⁻' to "-", 'ⁿ' to "n"
    )

    private val UNICODE_SUB = mapOf(
        '₀' to "0", '₁' to "1", '₂' to "2", '₃' to "3", '₄' to "4",
        '₅' to "5", '₆' to "6", '₇' to "7", '₈' to "8", '₉' to "9",
        '₊' to "+", '₋' to "-"
    )

    /** Normalize LaTeX commands and unicode scripts before AST parsing. */
    fun preprocessLatex(input: String): String {
        var s = input.trim()
            .removeSurrounding("$$", "$$")
            .removeSurrounding("\\[", "\\]")
            .removeSurrounding("$", "$")
            .replace("\\,", " ")
            .replace("\\;", " ")
            .replace("\\quad", "  ")
            .replace("\\text{", "{")
            .replace("\\mathrm{", "{")

        // Convert unicode superscripts/subscripts to ^{...} / _{...}
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                s.startsWith("\\sqrt(", i) -> {
                    i += "\\sqrt(".length
                    var depth = 0
                    val start = i
                    while (i < s.length) {
                        if (s[i] == '(') depth++
                        else if (s[i] == ')') {
                            if (depth == 0) break
                            depth--
                        }
                        i++
                    }
                    sb.append("\\sqrt{").append(s.substring(start, i)).append('}')
                    if (i < s.length && s[i] == ')') i++
                }
                c in UNICODE_SUP -> {
                    sb.append("^{")
                    while (i < s.length && s[i] in UNICODE_SUP) sb.append(UNICODE_SUP[s[i++]])
                    sb.append('}')
                }
                c in UNICODE_SUB -> {
                    sb.append("_{")
                    while (i < s.length && s[i] in UNICODE_SUB) sb.append(UNICODE_SUB[s[i++]])
                    sb.append('}')
                }
                c == '√' -> {
                    i++
                    if (i < s.length && s[i] == '(') {
                        var depth = 0
                        val start = ++i
                        while (i < s.length) {
                            if (s[i] == '(') depth++
                            else if (s[i] == ')') {
                                if (depth == 0) break
                                depth--
                            }
                            i++
                        }
                        sb.append("\\sqrt{").append(s.substring(start, i)).append('}')
                        if (i < s.length && s[i] == ')') i++
                    } else if (i < s.length) {
                        sb.append("\\sqrt{").append(s[i++]).append('}')
                    }
                }
                else -> { sb.append(c); i++ }
            }
        }
        s = sb.toString()

        // Replace named Greek & operator commands (longest first)
        for ((k, v) in GREEK_AND_OPS.entries.sortedByDescending { it.key.length }) {
            s = s.replace(k, v)
        }
        return s.trim()
    }

    // 2D AST nodes
    private sealed class Node {
        abstract fun layout(paint: Paint, fontSize: Float): LayoutBox
    }

    private class LayoutBox(
        val width: Int,
        val height: Int,
        val baseline: Int,
        val draw: (Canvas, Int, Int, Paint) -> Unit
    )

    private class TextRun(val text: String, val sizeScale: Float = 1f) : Node() {
        override fun layout(paint: Paint, fontSize: Float): LayoutBox {
            val sz = (fontSize * sizeScale).coerceAtLeast(7f)
            val local = copyPaint(paint, sz)
            val fm = local.fontMetrics
            val ascent = ceil(-fm.ascent).toInt().coerceAtLeast(sz.roundToInt())
            val descent = ceil(fm.descent).toInt().coerceAtLeast(2)
            var w = 0
            for (ch in text) {
                w += if (ch in VECTOR_SYMBOLS) {
                    (sz * 0.9f).roundToInt().coerceAtLeast(7)
                } else {
                    ceil(local.measureText(ch.toString())).toInt().coerceAtLeast(1)
                }
            }
            val h = (ascent + descent).coerceAtLeast(8)
            return LayoutBox(w, h, ascent) { canvas, ox, oy, p ->
                val lp = copyPaint(p, sz)
                var cx = ox
                val baseY = oy + ascent
                for (ch in text) {
                    if (ch in VECTOR_SYMBOLS) {
                        val gw = (sz * 0.9f).roundToInt().coerceAtLeast(7)
                        drawVectorSymbol(canvas, ch, cx, oy + 1, gw, (ascent).coerceAtLeast(7), lp)
                        cx += gw
                    } else {
                        val s = ch.toString()
                        canvas.drawText(s, cx.toFloat(), baseY.toFloat(), lp)
                        cx += ceil(lp.measureText(s)).toInt().coerceAtLeast(1)
                    }
                }
            }
        }
    }

    private class RowNode(val children: List<Node>) : Node() {
        override fun layout(paint: Paint, fontSize: Float): LayoutBox {
            val boxes = children.map { it.layout(paint, fontSize) }
            if (boxes.isEmpty()) return LayoutBox(0, fontSize.roundToInt(), fontSize.roundToInt()) { _, _, _, _ -> }
            val maxBase = boxes.maxOf { it.baseline }
            val maxBelow = boxes.maxOf { it.height - it.baseline }
            val totalW = boxes.sumOf { it.width }
            val totalH = maxBase + maxBelow
            return LayoutBox(totalW, totalH, maxBase) { canvas, ox, oy, p ->
                var cx = ox
                for (b in boxes) {
                    b.draw(canvas, cx, oy + (maxBase - b.baseline), p)
                    cx += b.width
                }
            }
        }
    }

    private class FracNode(val num: Node, val den: Node) : Node() {
        override fun layout(paint: Paint, fontSize: Float): LayoutBox {
            val subSize = (fontSize * 0.85f).coerceAtLeast(7f)
            val nb = num.layout(paint, subSize)
            val db = den.layout(paint, subSize)
            val w = max(nb.width, db.width) + 4
            val h = nb.height + 3 + db.height
            val base = nb.height + 2 + (subSize * 0.25f).roundToInt()
            return LayoutBox(w, h, base) { canvas, ox, oy, p ->
                val nx = ox + (w - nb.width) / 2
                val dx = ox + (w - db.width) / 2
                nb.draw(canvas, nx, oy, p)
                val barY = oy + nb.height + 1
                canvas.drawLine(ox.toFloat(), barY.toFloat(), (ox + w - 1).toFloat(), barY.toFloat(), p)
                db.draw(canvas, dx, oy + nb.height + 3, p)
            }
        }
    }

    private class SqrtNode(val body: Node, val index: Node? = null) : Node() {
        override fun layout(paint: Paint, fontSize: Float): LayoutBox {
            val bb = body.layout(paint, fontSize)
            val ib = index?.layout(paint, (fontSize * 0.65f).coerceAtLeast(7f))
            val radW = 6 + (ib?.width?.let { max(0, it - 2) } ?: 0)
            val w = radW + bb.width + 2
            val h = bb.height + 3
            val base = bb.baseline + 3
            return LayoutBox(w, h, base) { canvas, ox, oy, p ->
                val topY = oy + 1
                val botY = oy + h - 2
                val tickX = ox + (ib?.width?.let { max(0, it - 2) } ?: 0)
                if (ib != null) {
                    ib.draw(canvas, ox, oy, p)
                }
                // Crisp radical glyph
                canvas.drawLine(tickX.toFloat(), (oy + h / 2).toFloat(), (tickX + 2).toFloat(), botY.toFloat(), p)
                canvas.drawLine((tickX + 2).toFloat(), botY.toFloat(), (tickX + 5).toFloat(), topY.toFloat(), p)
                canvas.drawLine((tickX + 5).toFloat(), topY.toFloat(), (ox + w - 1).toFloat(), topY.toFloat(), p)
                bb.draw(canvas, ox + radW, oy + 3, p)
            }
        }
    }

    private class ScriptNode(val base: Node, val sup: Node?, val sub: Node?) : Node() {
        override fun layout(paint: Paint, fontSize: Float): LayoutBox {
            val bb = base.layout(paint, fontSize)
            val scSize = (fontSize * 0.7f).coerceAtLeast(7f)
            val supB = sup?.layout(paint, scSize)
            val subB = sub?.layout(paint, scSize)
            val extraW = max(supB?.width ?: 0, subB?.width ?: 0)
            val supRise = supB?.let { max(0, it.height - 4) } ?: 0
            val subDrop = subB?.let { max(0, it.height - 4) } ?: 0
            val h = supRise + bb.height + subDrop
            val baseLine = supRise + bb.baseline
            return LayoutBox(bb.width + extraW, h, baseLine) { canvas, ox, oy, p ->
                bb.draw(canvas, ox, oy + supRise, p)
                supB?.draw(canvas, ox + bb.width, oy, p)
                subB?.draw(canvas, ox + bb.width, oy + h - subB.height, p)
            }
        }
    }

    private class BraceSystemNode(val rows: List<Node>, val square: Boolean) : Node() {
        override fun layout(paint: Paint, fontSize: Float): LayoutBox {
            val boxes = rows.map { it.layout(paint, (fontSize * 0.92f).coerceAtLeast(8f)) }
            if (boxes.isEmpty()) return LayoutBox(0, 10, 8) { _, _, _, _ -> }
            val gap = 1
            val maxW = boxes.maxOf { it.width }
            val totalH = boxes.sumOf { it.height } + gap * (boxes.size - 1)
            val braceW = 7
            return LayoutBox(braceW + maxW + 1, totalH, totalH / 2 + 3) { canvas, ox, oy, p ->
                val sp = Paint(p).apply {
                    isAntiAlias = false
                    style = Paint.Style.STROKE
                    strokeWidth = 1f
                }
                if (square) {
                    canvas.drawLine((ox + 2).toFloat(), oy.toFloat(), (ox + 2).toFloat(), (oy + totalH - 1).toFloat(), sp)
                    canvas.drawLine((ox + 2).toFloat(), oy.toFloat(), (ox + 5).toFloat(), oy.toFloat(), sp)
                    canvas.drawLine((ox + 2).toFloat(), (oy + totalH - 1).toFloat(), (ox + 5).toFloat(), (oy + totalH - 1).toFloat(), sp)
                } else {
                    // Smooth rounded 1px curly brace (V1 style)
                    val topY = oy
                    val botY = oy + totalH - 1
                    val midY = oy + totalH / 2
                    val spineX = ox + 3
                    // Top curve
                    canvas.drawPoint((spineX + 2).toFloat(), topY.toFloat(), sp)
                    canvas.drawPoint((spineX + 1).toFloat(), topY.toFloat(), sp)
                    canvas.drawPoint(spineX.toFloat(), (topY + 1).toFloat(), sp)
                    // Upper & lower straight segments
                    if (midY - 2 > topY + 1) {
                        canvas.drawLine(spineX.toFloat(), (topY + 2).toFloat(), spineX.toFloat(), (midY - 2).toFloat(), sp)
                    }
                    if (botY - 2 > midY + 1) {
                        canvas.drawLine(spineX.toFloat(), (midY + 2).toFloat(), spineX.toFloat(), (botY - 2).toFloat(), sp)
                    }
                    // Center beak pointing left
                    canvas.drawPoint((spineX - 1).toFloat(), (midY - 1).toFloat(), sp)
                    canvas.drawPoint((ox + 1).toFloat(), midY.toFloat(), sp)
                    canvas.drawPoint((spineX - 1).toFloat(), (midY + 1).toFloat(), sp)
                    // Bottom curve
                    canvas.drawPoint(spineX.toFloat(), (botY - 1).toFloat(), sp)
                    canvas.drawPoint((spineX + 1).toFloat(), botY.toFloat(), sp)
                    canvas.drawPoint((spineX + 2).toFloat(), botY.toFloat(), sp)
                }
                var cy = oy
                for (b in boxes) {
                    b.draw(canvas, ox + braceW, cy, p)
                    cy += b.height + gap
                }
            }
        }
    }

    // Minimal recursive-descent LaTeX parser
    private class LatexParser(private val s: String) {
        private var pos = 0

        fun parseAll(): Node = parseRow(stopAt = null)

        private fun parseRow(stopAt: Char?): Node {
            val items = ArrayList<Node>()
            val run = StringBuilder()

            fun flushRun() {
                if (run.isNotEmpty()) {
                    items.add(TextRun(run.toString()))
                    run.clear()
                }
            }

            while (pos < s.length) {
                val c = s[pos]
                if (stopAt != null && c == stopAt) {
                    pos++
                    break
                }
                when {
                    s.startsWith("\\begin{cases}", pos) -> {
                        flushRun()
                        pos += "\\begin{cases}".length
                        items.add(parseEnv("cases", square = false))
                    }
                    s.startsWith("\\begin{bmatrix}", pos) -> {
                        flushRun()
                        pos += "\\begin{bmatrix}".length
                        items.add(parseEnv("bmatrix", square = true))
                    }
                    s.startsWith("\\frac", pos) -> {
                        flushRun()
                        pos += 5
                        val num = parseArg()
                        val den = parseArg()
                        items.add(FracNode(num, den))
                    }
                    s.startsWith("\\sqrt", pos) -> {
                        flushRun()
                        pos += 5
                        skipSpaces()
                        var idxNode: Node? = null
                        if (pos < s.length && s[pos] == '[') {
                            pos++
                            idxNode = parseRow(']')
                        }
                        val body = parseArg()
                        items.add(SqrtNode(body, idxNode))
                    }
                    c == '^' || c == '_' -> {
                        flushRun()
                        val base = if (items.isNotEmpty()) items.removeAt(items.lastIndex) else TextRun("")
                        var sup: Node? = null
                        var sub: Node? = null
                        while (pos < s.length && (s[pos] == '^' || s[pos] == '_')) {
                            val isSup = s[pos] == '^'
                            pos++
                            val arg = parseArg()
                            if (isSup) sup = arg else sub = arg
                        }
                        items.add(ScriptNode(base, sup, sub))
                    }
                    c == '{' -> {
                        flushRun()
                        pos++
                        items.add(parseRow('}'))
                    }
                    else -> {
                        run.append(c)
                        pos++
                    }
                }
            }
            flushRun()
            return if (items.size == 1) items[0] else RowNode(items)
        }

        private fun parseArg(): Node {
            skipSpaces()
            if (pos >= s.length) return TextRun("")
            return if (s[pos] == '{') {
                pos++
                parseRow('}')
            } else {
                val ch = s[pos++]
                TextRun(ch.toString())
            }
        }

        private fun parseEnv(envName: String, square: Boolean): Node {
            val endTag = "\\end{$envName}"
            val endIdx = s.indexOf(endTag, pos)
            val body = if (endIdx >= 0) {
                val sub = s.substring(pos, endIdx)
                pos = endIdx + endTag.length
                sub
            } else {
                val sub = s.substring(pos)
                pos = s.length
                sub
            }
            val rowNodes = body.split("\\\\", "\n")
                .map { it.trim().replace("&", " ") }
                .filter { it.isNotEmpty() }
                .map { LatexParser(it).parseAll() }
            return BraceSystemNode(rowNodes, square)
        }

        private fun skipSpaces() {
            while (pos < s.length && s[pos] == ' ') pos++
        }
    }

    private fun copyPaint(src: Paint, sizePx: Float): Paint = Paint(src).apply {
        textSize = sizePx
        typeface = RenderFonts.dejavu
        isAntiAlias = true
        isFilterBitmap = false
    }

    private val linePaint: Paint
        get() = Paint().apply {
            color = Color.WHITE
            isAntiAlias = false
            style = Paint.Style.STROKE
            strokeWidth = 1f
        }

    private fun drawVectorSymbol(canvas: Canvas, sym: Char, x: Int, y: Int, w: Int, h: Int, p: Paint) {
        val sp = linePaint
        val midY = y + h / 2
        val midX = x + w / 2
        when (sym) {
            '→' -> {
                canvas.drawLine(x.toFloat(), midY.toFloat(), (x + w - 1).toFloat(), midY.toFloat(), sp)
                canvas.drawLine((x + w - 3).toFloat(), (midY - 2).toFloat(), (x + w - 1).toFloat(), midY.toFloat(), sp)
                canvas.drawLine((x + w - 3).toFloat(), (midY + 2).toFloat(), (x + w - 1).toFloat(), midY.toFloat(), sp)
            }
            '←' -> {
                canvas.drawLine(x.toFloat(), midY.toFloat(), (x + w - 1).toFloat(), midY.toFloat(), sp)
                canvas.drawLine((x + 2).toFloat(), (midY - 2).toFloat(), x.toFloat(), midY.toFloat(), sp)
                canvas.drawLine((x + 2).toFloat(), (midY + 2).toFloat(), x.toFloat(), midY.toFloat(), sp)
            }
            '↔' -> {
                drawVectorSymbol(canvas, '←', x, y, w, h, p)
                canvas.drawLine((x + w - 3).toFloat(), (midY - 2).toFloat(), (x + w - 1).toFloat(), midY.toFloat(), sp)
                canvas.drawLine((x + w - 3).toFloat(), (midY + 2).toFloat(), (x + w - 1).toFloat(), midY.toFloat(), sp)
            }
            '⇒' -> {
                canvas.drawLine(x.toFloat(), (midY - 1).toFloat(), (x + w - 2).toFloat(), (midY - 1).toFloat(), sp)
                canvas.drawLine(x.toFloat(), (midY + 1).toFloat(), (x + w - 2).toFloat(), (midY + 1).toFloat(), sp)
                canvas.drawLine((x + w - 3).toFloat(), (midY - 3).toFloat(), (x + w - 1).toFloat(), midY.toFloat(), sp)
                canvas.drawLine((x + w - 3).toFloat(), (midY + 3).toFloat(), (x + w - 1).toFloat(), midY.toFloat(), sp)
            }
            '⇔' -> {
                drawVectorSymbol(canvas, '⇒', x, y, w, h, p)
                canvas.drawLine((x + 2).toFloat(), (midY - 3).toFloat(), x.toFloat(), midY.toFloat(), sp)
                canvas.drawLine((x + 2).toFloat(), (midY + 3).toFloat(), x.toFloat(), midY.toFloat(), sp)
            }
            '⊥' -> {
                canvas.drawLine(x.toFloat(), (y + h - 1).toFloat(), (x + w - 1).toFloat(), (y + h - 1).toFloat(), sp)
                canvas.drawLine(midX.toFloat(), (y + 1).toFloat(), midX.toFloat(), (y + h - 1).toFloat(), sp)
            }
            '∥' -> {
                canvas.drawLine((midX - 1).toFloat(), (y + 1).toFloat(), (midX - 1).toFloat(), (y + h - 1).toFloat(), sp)
                canvas.drawLine((midX + 1).toFloat(), (y + 1).toFloat(), (midX + 1).toFloat(), (y + h - 1).toFloat(), sp)
            }
            '△' -> {
                canvas.drawLine(midX.toFloat(), (y + 1).toFloat(), (x + 1).toFloat(), (y + h - 1).toFloat(), sp)
                canvas.drawLine(midX.toFloat(), (y + 1).toFloat(), (x + w - 1).toFloat(), (y + h - 1).toFloat(), sp)
                canvas.drawLine((x + 1).toFloat(), (y + h - 1).toFloat(), (x + w - 1).toFloat(), (y + h - 1).toFloat(), sp)
            }
            '∠' -> {
                canvas.drawLine((x + w - 1).toFloat(), (y + 1).toFloat(), (x + 1).toFloat(), (y + h - 1).toFloat(), sp)
                canvas.drawLine((x + 1).toFloat(), (y + h - 1).toFloat(), (x + w - 1).toFloat(), (y + h - 1).toFloat(), sp)
            }
            '∈', '∉', '⊂' -> {
                canvas.drawArc((x + 1).toFloat(), (y + 1).toFloat(), (x + w + 2).toFloat(), (y + h - 1).toFloat(), 90f, 180f, false, sp)
                if (sym != '⊂') canvas.drawLine((x + 1).toFloat(), midY.toFloat(), (x + w - 1).toFloat(), midY.toFloat(), sp)
                if (sym == '∉') canvas.drawLine((x + w - 1).toFloat(), (y + 1).toFloat(), (x + 1).toFloat(), (y + h - 1).toFloat(), sp)
            }
            '∪' -> {
                canvas.drawLine((x + 1).toFloat(), (y + 1).toFloat(), (x + 1).toFloat(), (y + h - 3).toFloat(), sp)
                canvas.drawLine((x + w - 2).toFloat(), (y + 1).toFloat(), (x + w - 2).toFloat(), (y + h - 3).toFloat(), sp)
                canvas.drawLine((x + 1).toFloat(), (y + h - 2).toFloat(), (x + w - 2).toFloat(), (y + h - 2).toFloat(), sp)
            }
            '∩' -> {
                canvas.drawLine((x + 1).toFloat(), (y + h - 1).toFloat(), (x + 1).toFloat(), (y + 3).toFloat(), sp)
                canvas.drawLine((x + w - 2).toFloat(), (y + h - 1).toFloat(), (x + w - 2).toFloat(), (y + 3).toFloat(), sp)
                canvas.drawLine((x + 1).toFloat(), (y + 2).toFloat(), (x + w - 2).toFloat(), (y + 2).toFloat(), sp)
            }
            '∅' -> {
                canvas.drawCircle(midX.toFloat(), midY.toFloat(), (minOf(w, h) / 2 - 1).toFloat(), sp)
                canvas.drawLine((x + w - 1).toFloat(), (y + 1).toFloat(), (x + 1).toFloat(), (y + h - 1).toFloat(), sp)
            }
            '∑' -> {
                canvas.drawLine((x + 1).toFloat(), (y + 1).toFloat(), (x + w - 1).toFloat(), (y + 1).toFloat(), sp)
                canvas.drawLine((x + 1).toFloat(), (y + 1).toFloat(), midX.toFloat(), midY.toFloat(), sp)
                canvas.drawLine(midX.toFloat(), midY.toFloat(), (x + 1).toFloat(), (y + h - 1).toFloat(), sp)
                canvas.drawLine((x + 1).toFloat(), (y + h - 1).toFloat(), (x + w - 1).toFloat(), (y + h - 1).toFloat(), sp)
            }
            '∏' -> {
                canvas.drawLine((x + 1).toFloat(), (y + 1).toFloat(), (x + w - 1).toFloat(), (y + 1).toFloat(), sp)
                canvas.drawLine((x + 2).toFloat(), (y + 1).toFloat(), (x + 2).toFloat(), (y + h - 1).toFloat(), sp)
                canvas.drawLine((x + w - 2).toFloat(), (y + 1).toFloat(), (x + w - 2).toFloat(), (y + h - 1).toFloat(), sp)
            }
            '∫' -> {
                canvas.drawLine(midX.toFloat(), (y + 1).toFloat(), (midX + 1).toFloat(), y.toFloat(), sp)
                canvas.drawLine(midX.toFloat(), (y + 1).toFloat(), midX.toFloat(), (y + h - 1).toFloat(), sp)
                canvas.drawLine((midX - 1).toFloat(), (y + h).toFloat(), midX.toFloat(), (y + h - 1).toFloat(), sp)
            }
        }
    }

    /**
     * Render LaTeX formula into a crisp ARGB_8888 Bitmap (width <= 124, height <= 62).
     * Automatically scales font from 11px -> 9px to avoid overflowing 124px.
     */
    fun renderFormula(rawLatex: String, maxWidth: Int = 124, maxHeight: Int = 62): Bitmap {
        val processed = preprocessLatex(rawLatex)
        val node = LatexParser(processed).parseAll()
        val basePaint = Paint().apply {
            color = Color.WHITE
            typeface = RenderFonts.dejavu
            isAntiAlias = true // Smooth DejaVuSans -> crisp 1-bit threshold in BitmapXbmRleEncoder
            isFilterBitmap = false
            strokeWidth = 1f
        }

        var chosen = node.layout(basePaint, 11f)
        for (sz in listOf(11f, 10f, 9f)) {
            val box = node.layout(basePaint, sz)
            chosen = box
            if (box.width <= maxWidth - 2 && box.height <= maxHeight - 2) break
        }

        val w = (chosen.width + 4).coerceIn(1, maxWidth)
        val h = (chosen.height + 4).coerceIn(1, maxHeight)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.BLACK)
        chosen.draw(canvas, 2, 2, basePaint)
        return BitmapXbmRleEncoder.cropBlackMargins(bmp, luminanceThreshold = 108, pad = 1)
    }
}
