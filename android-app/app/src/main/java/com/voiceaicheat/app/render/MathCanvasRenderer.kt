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
        "\\Leftrightarrow" to "⇔", "\\iff" to "⇔", "\\implies" to "⇒",
        "\\Longrightarrow" to "⇒", "\\Longleftrightarrow" to "⇔",
        "\\longrightarrow" to "→", "\\longleftarrow" to "←",
        "\\rightleftharpoons" to "↔", "\\uparrow" to "↑", "\\downarrow" to "↓",
        "\\forall" to "∀", "\\exists" to "∃", "\\nabla" to "∇", "\\partial" to "∂",
        "\\ast" to "*", "\\sim" to "~", "\\propto" to "~", "\\mid" to "|",
        "\\colon" to ":", "\\dots" to "...", "\\ldots" to "...", "\\cdots" to "...",
        "\\prime" to "'",
        "\\angle" to "∠", "\\triangle" to "△",
        "\\perp" to "⊥", "\\parallel" to "∥", "\\int" to "∫", "\\sum" to "∑",
        "\\prod" to "∏", "\\degree" to "°", "\\circ" to "°",
        "\\left" to "", "\\right" to "", "\\displaystyle" to "", "\\textstyle" to "",
        "\\scriptstyle" to "", "\\limits" to "", "\\nolimits" to "",
        "\\big" to "", "\\Big" to "", "\\bigg" to "",
        // Fractions & standard math functions (Stage 2.2.5)
        "\\dfrac" to "\\frac", "\\tfrac" to "\\frac",
        "\\log" to "log", "\\ln" to "ln", "\\lg" to "lg",
        "\\sin" to "sin", "\\cos" to "cos", "\\tan" to "tan", "\\tg" to "tg",
        "\\cot" to "cot", "\\ctg" to "ctg",
        "\\arcsin" to "arcsin", "\\arccos" to "arccos", "\\arctan" to "arctan",
        "\\lim" to "lim", "\\max" to "max", "\\min" to "min",
        "\\exp" to "exp", "\\mod" to "mod"
    )

    private val LATEX_CMD_RE = Regex("""\\[a-zA-Z]+""")
    private val PRESERVED_CMDS = setOf("\\frac", "\\sqrt", "\\begin", "\\end")
    private val WRAPPER_ENV_RE = Regex("""\\(?:begin|end)\{(?:aligned|align\*?|gather\*?|equation\*?|split|multline\*?|eqnarray\*?|displaymath)\}""")
    private val UNKNOWN_ENV_RE = Regex("""\\(?:begin|end)\{(?!cases\}|bmatrix\})[^}]*\}""")
    private val TEXT_WRAP_CMDS = listOf(
        "\\text{", "\\mathrm{", "\\textbf{", "\\textit{",
        "\\textrm{", "\\mathbf{", "\\mathcal{", "\\operatorname{"
    )
    private const val ESC_LBRACE = '\uE001'
    private const val ESC_RBRACE = '\uE002'

    private val VECTOR_SYMBOLS = setOf(
        '∈', '∉', '∪', '∩', '⊂', '∅', '→', '←', '↔', '⇒', '⇔',
        '∠', '△', '⊥', '∥', '∫', '∑', '∏',
        '∞', '≤', '≥', '≠'
    )

    private val VECTOR_MATH_OPS = setOf('-', '−', '+', '=')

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

    /** Normalize LaTeX commands and unicode scripts before display/testing (clean {}, no backslashes). */
    fun preprocessLatex(input: String): String {
        return prepareForAst(input)
            .replace(ESC_LBRACE, '{')
            .replace(ESC_RBRACE, '}')
    }

    /** Internal variant keeping escaped \{ and \} as sentinels so LatexParser renders them literally. */
    private fun prepareForAst(input: String): String {
        var s = input.trim()
            .removeSurrounding("$$", "$$")
            .removeSurrounding("\\[", "\\]")
            .removeSurrounding("$", "$")
        s = WRAPPER_ENV_RE.replace(s, "")
        s = UNKNOWN_ENV_RE.replace(s, "")
        s = s
            .replace("\\left.", "")
            .replace("\\right.", "")
            .replace("\\{", ESC_LBRACE.toString())
            .replace("\\}", ESC_RBRACE.toString())
            .replace("\\|", "|")
            .replace("\\%", "%")
            .replace("\\,", " ")
            .replace("\\;", " ")
            .replace("\\:", " ")
            .replace("\\ ", " ")
            .replace("\\!", "")
            .replace("\\qquad", "  ")
            .replace("\\quad", "  ")
            .replace("\\not=", "≠")
            .replace("\\not\\in", "∉")
            .replace("\\mathbb{R}", "R")
            .replace("\\mathbb{Z}", "Z")
            .replace("\\mathbb{N}", "N")
            .replace("\\mathbb{Q}", "Q")
            .replace("\\mathbb{C}", "C")
            .replace("\\infty", "∞")
            .replace(Regex("""(?i)\binfinity\b"""), "∞")
        if (!s.contains("\\begin{cases}") && !s.contains("\\begin{bmatrix}")) {
            s = s.replace("&", " ").replace(Regex(""" {2,}"""), " ")
        }

        for (wrap in TEXT_WRAP_CMDS) {
            s = s.replace(wrap, "{")
        }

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

        // Replace ONLY whole LaTeX commands (never corrupt prefixes like \in in \infty or \tan in \tanh)
        s = LATEX_CMD_RE.replace(s) { m ->
            val cmd = m.value
            when {
                cmd in PRESERVED_CMDS -> cmd
                GREEK_AND_OPS.containsKey(cmd) -> GREEK_AND_OPS[cmd]!!
                // Final safety net: strip leading '\' from unknown command so raw \iff/\implies never leaks
                else -> cmd.substring(1)
            }
        }
        return s.trim()
    }

    /**
     * Splits a preprocessed LaTeX expression at top-level (brace depth == 0)
     * break characters ('=', '+', '-', ',', ';', ' ') so long formulas wrap cleanly
     * and never clip off the right edge of the 128px OLED.
     */
    fun wrapFormulaLines(
        rawLatex: String,
        maxWidthPx: Int = 122,
        approxCharWidthPx: Float = 5.6f,
        measureWidth: ((String) -> Float)? = null
    ): List<String> {
        val processed = preprocessLatex(rawLatex)
        if (processed.contains("\\begin{")) return listOf(processed)
        fun widthOf(expr: String): Float =
            measureWidth?.invoke(expr) ?: estimateLatexVisualWidth(expr, approxCharWidthPx)

        if (widthOf(processed) <= maxWidthPx) return listOf(processed)

        // Tokenize at top-level break points outside {...}
        val tokens = ArrayList<String>()
        val cur = StringBuilder()
        var depth = 0
        var i = 0
        while (i < processed.length) {
            val c = processed[i]
            if (c == '{') depth++
            else if (c == '}' && depth > 0) depth--
            cur.append(c)
            if (depth == 0 && (c == '=' || c == '+' || c == '-' || c == ',' || c == ';' || c == ' ')) {
                tokens.add(cur.toString())
                cur.clear()
            }
            i++
        }
        if (cur.isNotEmpty()) tokens.add(cur.toString())
        if (tokens.size <= 1) return listOf(processed)

        val lines = ArrayList<String>()
        val line = StringBuilder()
        for (tok in tokens) {
            val candidate = line.toString() + tok
            if (line.isNotEmpty() && widthOf(candidate.trim()) > maxWidthPx) {
                val curStr = line.toString()
                // Priority wrap right after top-level ',' or ';' so "x_3 = -5" never splits from its value!
                val commaBreak = findLastTopLevelDelimiter(curStr)
                if (commaBreak >= 0 && commaBreak < curStr.lastIndex) {
                    val head = curStr.substring(0, commaBreak + 1).trim()
                    val carry = curStr.substring(commaBreak + 1).trimStart()
                    if (head.isNotEmpty()) lines.add(head)
                    line.clear()
                    line.append(carry).append(tok)
                } else {
                    val flushed = curStr.trim()
                    if (flushed.isNotEmpty()) lines.add(flushed)
                    line.clear()
                    line.append(tok.trimStart())
                }
            } else {
                line.append(tok)
            }
        }
        val tail = line.toString().trim()
        if (tail.isNotEmpty()) lines.add(tail)
        return lines.ifEmpty { listOf(processed) }
    }

    private fun findLastTopLevelDelimiter(s: String): Int {
        var depth = 0
        var lastIdx = -1
        for (i in s.indices) {
            when (s[i]) {
                '{' -> depth++
                '}' -> if (depth > 0) depth--
                ',', ';' -> if (depth == 0) lastIdx = i
            }
        }
        return lastIdx
    }

    private fun estimateLatexVisualWidth(expr: String, charW: Float): Float {
        var visible = 0f
        var i = 0
        while (i < expr.length) {
            when {
                expr.startsWith("\\frac", i) -> i += 5
                expr.startsWith("\\sqrt", i) -> { visible += 1.2f; i += 5 }
                expr[i] == '{' || expr[i] == '}' -> i++
                expr[i] == '_' || expr[i] == '^' -> i++
                else -> { visible += 1f; i++ }
            }
        }
        return visible * charW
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
                val drawCh = when (ch) {
                    ESC_LBRACE -> '{'
                    ESC_RBRACE -> '}'
                    else -> ch
                }
                w += when {
                    drawCh in VECTOR_MATH_OPS -> if (sz <= 9f) 6 else 8
                    drawCh in VECTOR_SYMBOLS -> (sz * 0.9f).roundToInt().coerceAtLeast(7)
                    else -> ceil(local.measureText(drawCh.toString())).toInt().coerceAtLeast(1)
                }
            }
            val h = (ascent + descent).coerceAtLeast(8)
            val axisOffset = (ascent * 0.62f).roundToInt()
            return LayoutBox(w, h, ascent) { canvas, ox, oy, p ->
                val lp = copyPaint(p, sz)
                var cx = ox
                val baseY = oy + ascent
                val axisY = oy + axisOffset
                for (ch in text) {
                    val drawCh = when (ch) {
                        ESC_LBRACE -> '{'
                        ESC_RBRACE -> '}'
                        else -> ch
                    }
                    when {
                        drawCh in VECTOR_MATH_OPS -> {
                            val adv = if (sz <= 9f) 6 else 8
                            drawVectorMathOp(canvas, drawCh, cx, axisY, adv, sz)
                            cx += adv
                        }
                        drawCh in VECTOR_SYMBOLS -> {
                            val gw = (sz * 0.9f).roundToInt().coerceAtLeast(7)
                            drawVectorSymbol(canvas, drawCh, cx, oy + 1, gw, ascent.coerceAtLeast(7), lp)
                            cx += gw
                        }
                        else -> {
                            val s = drawCh.toString()
                            canvas.drawText(s, cx.toFloat(), baseY.toFloat(), lp)
                            cx += ceil(lp.measureText(s)).toInt().coerceAtLeast(1)
                        }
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
            val subSize = (fontSize * 0.88f).coerceAtLeast(10f)
            val nb = num.layout(paint, subSize)
            val db = den.layout(paint, subSize)
            val padX = 2 // Always >= 2 black px gap on left & right of fraction bar (never glues to '-')
            val w = max(nb.width, db.width) + 4 + padX * 2
            val gap = 2
            val h = nb.height + gap + 1 + gap + db.height
            // Align barY strictly with center of vector '-', '+', '=' in RowNode
            val refAscent = ceil(-copyPaint(paint, fontSize).fontMetrics.ascent).toInt().coerceAtLeast(fontSize.roundToInt())
            val axisAboveBase = (refAscent * 0.38f).roundToInt()
            val base = (nb.height + gap) + axisAboveBase
            return LayoutBox(w, h, base) { canvas, ox, oy, p ->
                val nx = ox + (w - nb.width) / 2
                val dx = ox + (w - db.width) / 2
                nb.draw(canvas, nx, oy, p)
                val barY = oy + nb.height + gap
                // Crisp pixel-perfect 1px pure-white fraction bar via drawRect (never loses end pixel!)
                canvas.drawRect(
                    (ox + padX).toFloat(),
                    barY.toFloat(),
                    (ox + w - padX).toFloat(),
                    (barY + 1).toFloat(),
                    fillPaint
                )
                db.draw(canvas, dx, barY + 1 + gap, p)
            }
        }
    }

    private class SqrtNode(val body: Node, val index: Node? = null) : Node() {
        override fun layout(paint: Paint, fontSize: Float): LayoutBox {
            val bb = body.layout(paint, fontSize)
            val ib = index?.layout(paint, (fontSize * 0.65f).coerceAtLeast(7f))
            val idxPad = ib?.let { it.width + 1 } ?: 0
            val radW = idxPad + 6
            val w = radW + bb.width + 2
            val h = max(bb.height + 3, (ib?.height ?: 0) + 5)
            val base = bb.baseline + (h - bb.height)
            return LayoutBox(w, h, base) { canvas, ox, oy, p ->
                val topY = oy + 1
                val botY = oy + h - 2
                val tickX = ox + idxPad
                if (ib != null) {
                    ib.draw(canvas, ox, oy, p)
                }
                val midY = max(oy + h / 2, oy + (ib?.height ?: 0) - 2)
                // Crisp 1px pure-white radical glyph (isAntiAlias = false!) with clean gap after index
                val lp = linePaint
                canvas.drawLine(tickX.toFloat(), midY.toFloat(), (tickX + 2).toFloat(), botY.toFloat(), lp)
                canvas.drawLine((tickX + 2).toFloat(), botY.toFloat(), (tickX + 5).toFloat(), topY.toFloat(), lp)
                canvas.drawLine((tickX + 5).toFloat(), topY.toFloat(), (ox + w - 1).toFloat(), topY.toFloat(), lp)
                bb.draw(canvas, ox + radW, oy + (h - bb.height), p)
            }
        }
    }

    private class ScriptNode(val base: Node, val sup: Node?, val sub: Node?) : Node() {
        override fun layout(paint: Paint, fontSize: Float): LayoutBox {
            val bb = base.layout(paint, fontSize)
            val scSize = (fontSize * 0.78f).coerceAtLeast(9f)
            val supB = sup?.layout(paint, scSize)
            val subB = sub?.layout(paint, scSize)
            val extraW = max(supB?.width ?: 0, subB?.width ?: 0)
            val supRise = supB?.let { max(0, it.height - 6) } ?: 0
            val subDrop = subB?.let { max(0, it.height - 6) } ?: 0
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
        hinting = Paint.HINTING_ON
        isSubpixelText = false
        isLinearText = false
        isFakeBoldText = false
        isFilterBitmap = false
    }

    private val linePaint: Paint
        get() = Paint().apply {
            color = Color.WHITE
            isAntiAlias = false
            style = Paint.Style.STROKE
            strokeWidth = 1f
        }

    private val fillPaint: Paint
        get() = Paint().apply {
            color = Color.WHITE
            isAntiAlias = false
            style = Paint.Style.FILL
        }

    private fun drawVectorMathOp(canvas: Canvas, op: Char, ox: Int, axisY: Int, advance: Int, sz: Float) {
        val fp = fillPaint
        val barW = if (sz <= 9f) 4 else 5
        val x0 = ox + (advance - barW) / 2
        val midX = ox + advance / 2
        val half = if (sz <= 9f) 1 else 2 // 3x3 at <=9px, symmetric 5x5 at >9px (zero dropped end pixels!)
        when (op) {
            '-', '−' -> {
                canvas.drawRect(x0.toFloat(), axisY.toFloat(), (x0 + barW).toFloat(), (axisY + 1).toFloat(), fp)
            }
            '+' -> {
                canvas.drawRect((midX - half).toFloat(), axisY.toFloat(), (midX + half + 1).toFloat(), (axisY + 1).toFloat(), fp)
                canvas.drawRect(midX.toFloat(), (axisY - half).toFloat(), (midX + 1).toFloat(), (axisY + half + 1).toFloat(), fp)
            }
            '=' -> {
                // Two parallel 1px rects separated by a crisp 2px gap
                val yTop = axisY - 1
                val yBot = axisY + 2
                canvas.drawRect(x0.toFloat(), yTop.toFloat(), (x0 + barW).toFloat(), (yTop + 1).toFloat(), fp)
                canvas.drawRect(x0.toFloat(), yBot.toFloat(), (x0 + barW).toFloat(), (yBot + 1).toFloat(), fp)
            }
        }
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
                val fp = fillPaint
                canvas.drawRect(x.toFloat(), (y + h - 1).toFloat(), (x + w).toFloat(), (y + h).toFloat(), fp)
                canvas.drawRect(midX.toFloat(), (y + 1).toFloat(), (midX + 1).toFloat(), (y + h).toFloat(), fp)
            }
            '∥' -> {
                val fp = fillPaint
                canvas.drawRect((midX - 1).toFloat(), (y + 1).toFloat(), midX.toFloat(), (y + h).toFloat(), fp)
                canvas.drawRect((midX + 1).toFloat(), (y + 1).toFloat(), (midX + 2).toFloat(), (y + h).toFloat(), fp)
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
                // Rounded bottom corners (bridge inset 1px from vertical walls)
                val fp = fillPaint
                canvas.drawRect((x + 1).toFloat(), (y + 1).toFloat(), (x + 2).toFloat(), (y + h - 2).toFloat(), fp)
                canvas.drawRect((x + w - 2).toFloat(), (y + 1).toFloat(), (x + w - 1).toFloat(), (y + h - 2).toFloat(), fp)
                canvas.drawRect((x + 2).toFloat(), (y + h - 2).toFloat(), (x + w - 2).toFloat(), (y + h - 1).toFloat(), fp)
            }
            '∩' -> {
                // Rounded top corners (bridge inset 1px from vertical walls)
                val fp = fillPaint
                canvas.drawRect((x + 1).toFloat(), (y + 3).toFloat(), (x + 2).toFloat(), (y + h).toFloat(), fp)
                canvas.drawRect((x + w - 2).toFloat(), (y + 3).toFloat(), (x + w - 1).toFloat(), (y + h).toFloat(), fp)
                canvas.drawRect((x + 2).toFloat(), (y + 2).toFloat(), (x + w - 2).toFloat(), (y + 3).toFloat(), fp)
            }
            '∞' -> {
                // Two symmetrical loops joined at center (never collapses into ω)
                val fp = fillPaint
                val loopY0 = (midY - 2).toFloat()
                val loopY1 = (midY + 2).toFloat()
                // Left loop
                canvas.drawRect((x + 1).toFloat(), (loopY0 + 1f), (x + 2).toFloat(), loopY1, fp)
                canvas.drawRect((x + 2).toFloat(), loopY0, (midX).toFloat(), (loopY0 + 1f), fp)
                canvas.drawRect((x + 2).toFloat(), loopY1, (midX).toFloat(), (loopY1 + 1f), fp)
                // Center waist
                canvas.drawRect(midX.toFloat(), (midY - 1).toFloat(), (midX + 1).toFloat(), (midY + 2).toFloat(), fp)
                // Right loop
                canvas.drawRect((midX + 1).toFloat(), loopY0, (x + w - 2).toFloat(), (loopY0 + 1f), fp)
                canvas.drawRect((midX + 1).toFloat(), loopY1, (x + w - 2).toFloat(), (loopY1 + 1f), fp)
                canvas.drawRect((x + w - 2).toFloat(), (loopY0 + 1f), (x + w - 1).toFloat(), loopY1, fp)
            }
            '≤' -> {
                val fp = fillPaint
                canvas.drawLine((x + w - 2).toFloat(), (y + 1).toFloat(), (x + 1).toFloat(), (midY - 1).toFloat(), sp)
                canvas.drawLine((x + 1).toFloat(), (midY - 1).toFloat(), (x + w - 2).toFloat(), (y + h - 3).toFloat(), sp)
                canvas.drawRect((x + 1).toFloat(), (y + h - 2).toFloat(), (x + w - 1).toFloat(), (y + h - 1).toFloat(), fp)
            }
            '≥' -> {
                val fp = fillPaint
                canvas.drawLine((x + 1).toFloat(), (y + 1).toFloat(), (x + w - 2).toFloat(), (midY - 1).toFloat(), sp)
                canvas.drawLine((x + w - 2).toFloat(), (midY - 1).toFloat(), (x + 1).toFloat(), (y + h - 3).toFloat(), sp)
                canvas.drawRect((x + 1).toFloat(), (y + h - 2).toFloat(), (x + w - 1).toFloat(), (y + h - 1).toFloat(), fp)
            }
            '≠' -> {
                val fp = fillPaint
                canvas.drawRect((x + 1).toFloat(), (midY - 1).toFloat(), (x + w - 1).toFloat(), midY.toFloat(), fp)
                canvas.drawRect((x + 1).toFloat(), (midY + 2).toFloat(), (x + w - 1).toFloat(), (midY + 3).toFloat(), fp)
                canvas.drawLine((x + w - 2).toFloat(), (y + 1).toFloat(), (x + 1).toFloat(), (y + h - 1).toFloat(), sp)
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
     * Render LaTeX formula into 1 or more crisp ARGB_8888 Bitmaps (each width <= 124, height <= 62).
     * Automatically scales 11 -> 10 -> 9 px, and wraps long formulas at top-level operators
     * (=, +, -, ,, ;, space) so the right side is NEVER clipped!
     */
    fun renderFormulaBlocks(rawLatex: String, maxWidth: Int = 124, maxHeight: Int = 62): List<Bitmap> {
        val processed = prepareForAst(rawLatex)
        val basePaint = Paint().apply {
            color = Color.WHITE
            typeface = RenderFonts.dejavu
            isAntiAlias = true
            hinting = Paint.HINTING_ON
            isSubpixelText = false
            isLinearText = false
            isFakeBoldText = false
            isFilterBitmap = false
            strokeWidth = 1f
        }

        // V1-sharp size ladder: 12 -> 11 -> 10 px (never shrink to unreadable 9 px if wrapping works!)
        val singleNode = LatexParser(processed).parseAll()
        var chosenSingle: LayoutBox? = null
        var chosenSize = 10f
        for (sz in listOf(12f, 11f, 10f)) {
            val box = singleNode.layout(basePaint, sz)
            if (box.width <= maxWidth - 2 && box.height <= maxHeight - 2) {
                chosenSingle = box
                chosenSize = sz
                break
            }
        }
        if (chosenSingle != null) {
            return listOf(drawBoxToCroppedBitmap(chosenSingle, basePaint, maxWidth, maxHeight))
        }

        // Too wide for 122px even at 10px -> wrap using REAL Paint/AST width!
        val wrappedLines = wrapFormulaLines(
            rawLatex = rawLatex,
            maxWidthPx = maxWidth - 2,
            measureWidth = { expr -> LatexParser(prepareForAst(expr)).parseAll().layout(basePaint, chosenSize).width.toFloat() }
        )
        val rowBoxes = wrappedLines.map { LatexParser(prepareForAst(it)).parseAll().layout(basePaint, chosenSize) }
        val rowGap = 2
        val blocks = ArrayList<Bitmap>()
        var idx = 0
        while (idx < rowBoxes.size) {
            val page = ArrayList<LayoutBox>()
            var pageH = 0
            var pageW = 0
            while (idx < rowBoxes.size) {
                val b = rowBoxes[idx]
                val addH = if (page.isEmpty()) b.height else (rowGap + b.height)
                if (page.isNotEmpty() && pageH + addH > maxHeight - 4) break
                page.add(b)
                pageH += addH
                pageW = max(pageW, b.width)
                idx++
            }
            val w = (pageW + 4).coerceIn(1, maxWidth)
            val h = (pageH + 4).coerceIn(1, maxHeight)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.BLACK)
            var cy = 2
            for (b in page) {
                b.draw(canvas, 2, cy, basePaint)
                cy += b.height + rowGap
            }
            blocks.add(BitmapXbmRleEncoder.cropBlackMargins(bmp, luminanceThreshold = BitmapXbmRleEncoder.DEFAULT_THRESHOLD, pad = 1))
        }
        return blocks.ifEmpty {
            listOf(drawBoxToCroppedBitmap(singleNode.layout(basePaint, 10f), basePaint, maxWidth, maxHeight))
        }
    }

    private fun drawBoxToCroppedBitmap(box: LayoutBox, paint: Paint, maxWidth: Int, maxHeight: Int): Bitmap {
        val w = (box.width + 4).coerceIn(1, maxWidth)
        val h = (box.height + 4).coerceIn(1, maxHeight)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.BLACK)
        box.draw(canvas, 2, 2, paint)
        return BitmapXbmRleEncoder.cropBlackMargins(bmp, luminanceThreshold = BitmapXbmRleEncoder.DEFAULT_THRESHOLD, pad = 1)
    }

    fun renderFormula(rawLatex: String, maxWidth: Int = 124, maxHeight: Int = 62): Bitmap {
        return renderFormulaBlocks(rawLatex, maxWidth, maxHeight).first()
    }
}
