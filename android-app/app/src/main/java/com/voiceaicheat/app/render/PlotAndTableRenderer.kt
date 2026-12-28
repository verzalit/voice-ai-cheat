package com.voiceaicheat.app.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Renders V1-grade open coordinate tables (no outer frame) and clean function plots
 * (no unreadable corner numeric labels) using DejaVuSans.ttf with anti-aliased rasterization
 * thresholded cleanly to 1-bit XBM.
 */
object PlotAndTableRenderer {

    private fun textPaint(sizePx: Float): Paint = Paint().apply {
        color = Color.WHITE
        typeface = RenderFonts.dejavu
        isAntiAlias = true
        hinting = Paint.HINTING_ON
        isSubpixelText = false
        isLinearText = false
        isFakeBoldText = false
        textSize = sizePx
        style = Paint.Style.FILL
    }

    private fun linePaint(): Paint = Paint().apply {
        color = Color.WHITE
        isAntiAlias = false
        strokeWidth = 1f
        style = Paint.Style.STROKE
    }

    private fun readBracedArg(s: String, startPos: Int): Pair<String, Int>? {
        var i = startPos
        while (i < s.length && s[i] == ' ') i++
        if (i >= s.length || s[i] != '{') return null
        val contentStart = ++i
        var depth = 0
        while (i < s.length) {
            if (s[i] == '{') depth++
            else if (s[i] == '}') {
                if (depth == 0) return s.substring(contentStart, i) to (i + 1)
                depth--
            }
            i++
        }
        return null
    }

    /**
     * Convert LaTeX fragment (e.g. `\frac{40}{27}`, `\sqrt{2}`, `1,5`) into:
     *   first  = expression safe for evalExpression() (e.g. `((40)/(27))`, `sqrt(2)`, `1.5`)
     *   second = compact readable axis label (e.g. `40/27`, `√2`, `1.5`)
     */
    fun latexToMathAndLabel(raw: String): Pair<String, String> {
        var base = raw.trim()
            .replace("$", "")
            .replace("\\left", "")
            .replace("\\right", "")
            .replace('−', '-')
            .replace("\\pi", "pi")
            .replace("π", "pi")
            .replace("\\cdot", "*")
            .replace("·", "*")
            .replace("×", "*")
            .replace(Regex("""(\d),(\d)"""), "$1.$2")
            .trim()

        fun replaceFrac(input: String, forEval: Boolean): String {
            var cur = input
            var guard = 0
            val fracRe = Regex("""\\[dt]?frac\s*\{""")
            while (guard++ < 12) {
                val m = fracRe.find(cur) ?: break
                val braceStart = m.range.last
                val numArg = readBracedArg(cur, braceStart) ?: break
                val denArg = readBracedArg(cur, numArg.second) ?: break
                val num = replaceFrac(numArg.first.trim(), forEval)
                val den = replaceFrac(denArg.first.trim(), forEval)
                val repl = if (forEval) "(($num)/($den))" else "$num/$den"
                cur = cur.substring(0, m.range.first) + repl + cur.substring(denArg.second)
            }
            return cur
        }

        fun replaceSqrt(input: String, forEval: Boolean): String {
            var cur = input
            var guard = 0
            val sqrtRe = Regex("""\\sqrt\s*\{""")
            while (guard++ < 12) {
                val m = sqrtRe.find(cur) ?: break
                val arg = readBracedArg(cur, m.range.last) ?: break
                val inner = replaceSqrt(arg.first.trim(), forEval)
                val repl = if (forEval) "sqrt($inner)" else {
                    if (inner.length == 1 || inner.all { it.isDigit() }) "√$inner" else "√($inner)"
                }
                cur = cur.substring(0, m.range.first) + repl + cur.substring(arg.second)
            }
            return cur
        }

        val evalExpr = replaceSqrt(replaceFrac(base, forEval = true), forEval = true)
            .replace("√", "sqrt")
            .replace(" ", "")
        val label = replaceSqrt(replaceFrac(base, forEval = false), forEval = false)
            .replace("pi", "π")
            .trim()
        return evalExpr to label
    }

    fun evalExpression(expr: String, xValue: Double): Double {
        val (normalized, _) = latexToMathAndLabel(expr)
        val cleaned = normalized.lowercase()
            .replace("−", "-")
            .replace("·", "*")
            .replace("×", "*")
            .replace("²", "^2")
            .replace("³", "^3")
            .replace("√", "sqrt")
            .replace("π", "pi")
            .replace(" ", "")
        return ExprParser(cleaned, xValue).parse()
    }

    private class ExprParser(private val s: String, private val x: Double) {
        private var pos = 0
        fun parse(): Double = parseAddSub()
        private fun peek(): Char = if (pos < s.length) s[pos] else '\u0000'

        private fun parseAddSub(): Double {
            var left = parseMulDiv()
            while (pos < s.length) {
                when (peek()) {
                    '+' -> { pos++; left += parseMulDiv() }
                    '-' -> { pos++; left -= parseMulDiv() }
                    else -> break
                }
            }
            return left
        }

        private fun parseMulDiv(): Double {
            var left = parseUnary()
            while (pos < s.length) {
                when (peek()) {
                    '*' -> { pos++; left *= parseUnary() }
                    '/' -> {
                        pos++
                        val r = parseUnary()
                        left = if (abs(r) < 1e-12) Double.NaN else left / r
                    }
                    else -> {
                        val c = peek()
                        if (c == '(' || c == 'x' || c.isLetter()) {
                            left *= parseUnary()
                        } else {
                            break
                        }
                    }
                }
            }
            return left
        }

        private fun parsePower(): Double {
            var base = parsePrimary()
            if (peek() == '^') {
                pos++
                val expVal = parseUnary()
                base = safePow(base, expVal)
            }
            return base
        }

        private fun safePow(base: Double, expVal: Double): Double {
            if (base >= 0.0) return base.pow(expVal)
            val rounded = kotlin.math.round(expVal)
            if (abs(expVal - rounded) < 1e-6) {
                return base.pow(rounded)
            }
            // Support rational exponents with odd denominator (e.g. 1/3, 2/3, -1/3, 1/5, 1/7)
            for (q in intArrayOf(3, 5, 7)) {
                val pFloat = expVal * q
                val p = kotlin.math.round(pFloat).toLong()
                if (abs(pFloat - p) < 1e-4) {
                    val mag = abs(base).pow(expVal)
                    return if ((abs(p) % 2L) == 1L) -mag else mag
                }
            }
            return Double.NaN
        }

        private fun parseUnary(): Double = when (peek()) {
            '+' -> { pos++; parseUnary() }
            '-' -> { pos++; -parseUnary() }
            else -> parsePower()
        }

        private fun parsePrimary(): Double {
            if (pos >= s.length) return Double.NaN
            val c = peek()
            if (c == '(') {
                pos++
                val v = parseAddSub()
                if (peek() == ')') pos++
                return v
            }
            if (c.isDigit() || c == '.') {
                val start = pos
                while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) pos++
                return s.substring(start, pos).toDoubleOrNull() ?: Double.NaN
            }
            if (c.isLetter()) {
                val start = pos
                while (pos < s.length && s[pos].isLetter()) pos++
                val name = s.substring(start, pos)
                if (name == "x") return x
                if (name == "pi") return Math.PI
                if (name == "e") return Math.E
                val arg = if (peek() == '(') {
                    pos++
                    val a = parseAddSub()
                    if (peek() == ')') pos++
                    a
                } else {
                    parseUnary()
                }
                return when (name) {
                    "sin" -> sin(arg)
                    "cos" -> cos(arg)
                    "tan", "tg" -> tan(arg)
                    "sqrt" -> if (arg < 0) Double.NaN else sqrt(arg)
                    "cbrt" -> cbrt(arg)
                    "abs" -> abs(arg)
                    "ln" -> if (arg <= 0) Double.NaN else ln(arg)
                    "log" -> if (arg <= 0) Double.NaN else log10(arg)
                    "exp" -> exp(arg)
                    else -> Double.NaN
                }
            }
            pos++
            return Double.NaN
        }
    }

    /**
     * V1-style open coordinate table (x: ... / y: ...):
     * - NO outer rectangle frame!
     * - Only 1 thin horizontal divider between row x and row y, and 1px vertical column dividers.
     */
    fun renderTable(rowX: String, rowY: String, maxWidth: Int = 122): Bitmap? {
        val xCells = rowX.substringAfter(':').split('|').map { it.trim() }.filter { it.isNotEmpty() }
        val yCells = rowY.substringAfter(':').split('|').map { it.trim() }.filter { it.isNotEmpty() }
        val cols = minOf(xCells.size, yCells.size)
        if (cols < 2) return null

        var fontSize = 11f
        lateinit var colWidths: IntArray
        for (candidate in listOf(11f, 10f, 9f)) {
            fontSize = candidate
            val p = textPaint(candidate)
            colWidths = IntArray(cols + 1)
            colWidths[0] = (p.measureText("x") + 6f).roundToInt().coerceAtLeast(11)
            for (i in 0 until cols) {
                val mw = maxOf(p.measureText(xCells[i]), p.measureText(yCells[i]))
                colWidths[i + 1] = (mw + 6f).roundToInt().coerceAtLeast(14)
            }
            if (colWidths.sum() + cols <= maxWidth) break
        }

        val totalW = (colWidths.sum() + cols).coerceAtMost(maxWidth)
        val p = textPaint(fontSize)
        val rowH = (fontSize + 3f).roundToInt().coerceAtLeast(12)
        val totalH = rowH * 2 + 1
        val bmp = Bitmap.createBitmap(totalW, totalH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.BLACK)

        val lp = linePaint()
        // Single horizontal divider between x and y rows (NO outer border!)
        canvas.drawLine(0f, rowH.toFloat(), (totalW - 1).toFloat(), rowH.toFloat(), lp)

        val fm = p.fontMetrics
        val baselineOffset = (rowH - (fm.descent + fm.ascent)) / 2f
        var cx = 0
        for (i in 0..cols) {
            val cw = colWidths[i]
            if (i > 0) {
                // Single vertical divider between columns
                canvas.drawLine(cx.toFloat(), 0f, cx.toFloat(), (totalH - 1).toFloat(), lp)
                cx += 1
            }
            val tx = if (i == 0) "x" else xCells[i - 1]
            val ty = if (i == 0) "y" else yCells[i - 1]
            canvas.drawText(tx, cx + (cw - p.measureText(tx)) / 2f, baselineOffset, p)
            canvas.drawText(ty, cx + (cw - p.measureText(ty)) / 2f, rowH + 1 + baselineOffset, p)
            cx += cw
        }
        return bmp
    }

    /**
     * Clean V1-style function plot (122x54 px), backward compatible:
     *   `PLOT: основная [; пунктирная] @ xmin, xmax [| x=x0, y=y0]`
     * - Layer 1: primary dotted axes (x=0, y=0) + arrows + 3px X ticks
     * - Layer 2: shifted axes / asymptotes (4px on / 3px off)
     * - Layer 3: main solid 1px curve + 3x3 integer-x markers (no corner labels)
     * - Layer 4: secondary overlay curve dashed by arc-length (3px on / 3px off)
     */
    fun renderPlot(directive: String, width: Int = 122, height: Int = 54): Bitmap? {
        val cleanedDir = directive.replace("`", "").replace(Regex("""^.*PLOT\s*:""", RegexOption.IGNORE_CASE), "").trim()
        val pipeParts = cleanedDir.split('|')
        val mainSpec = pipeParts[0].trim()
        val asymPart = pipeParts.getOrNull(1)?.trim().orEmpty()

        val atIdx = mainSpec.lastIndexOf('@')
        val exprPart = if (atIdx >= 0) mainSpec.substring(0, atIdx).trim() else mainSpec
        val rangePart = if (atIdx >= 0) mainSpec.substring(atIdx + 1).trim() else "-5,5"

        val bounds = rangePart.replace('−', '-').split(',').mapNotNull { it.trim().toDoubleOrNull() }
        val xMin = bounds.getOrElse(0) { -5.0 }
        val xMax = bounds.getOrElse(1) { 5.0 }.let { if (it <= xMin) xMin + 10.0 else it }

        val asymXs = ArrayList<Double>()
        val asymYs = ArrayList<Double>()
        if (asymPart.isNotEmpty()) {
            for (tok in asymPart.replace('−', '-').split(',', ';')) {
                val t = tok.trim()
                when {
                    t.startsWith("x=", ignoreCase = true) -> evalExpression(t.substringAfter('='), 0.0).takeIf { it.isFinite() }?.let { asymXs.add(it) }
                    t.startsWith("y=", ignoreCase = true) -> evalExpression(t.substringAfter('='), 0.0).takeIf { it.isFinite() }?.let { asymYs.add(it) }
                }
            }
        }

        val exprs = exprPart.split(';')
            .map { it.trim().removePrefix("y=").removePrefix("f(x)=").trim() }
            .filter { it.isNotEmpty() }
            .take(2)
        if (exprs.isEmpty()) return null

        val padL = 4
        val padR = 4
        val padT = 4
        val padB = 4
        val plotW = width - padL - padR
        val plotH = height - padT - padB

        val samplesPerCurve = exprs.map { expr ->
            DoubleArray(plotW) { px ->
                val xv = xMin + (px.toDouble() / (plotW - 1)) * (xMax - xMin)
                evalExpression(expr, xv)
            }
        }

        // Smart percentile Y scaling (p10..p90 + 35% margin) so asymptote spikes don't flatten curves
        val finiteYs = samplesPerCurve
            .flatMap { arr -> arr.filter { it.isFinite() && abs(it) < 1e6 } }
            .sorted()
        if (finiteYs.isEmpty()) return null

        val p10Idx = ((finiteYs.size - 1) * 0.10).toInt().coerceIn(0, finiteYs.lastIndex)
        val p90Idx = ((finiteYs.size - 1) * 0.90).toInt().coerceIn(0, finiteYs.lastIndex)
        var yLow = finiteYs[p10Idx]
        var yHigh = finiteYs[p90Idx]
        if (abs(yHigh - yLow) < 1e-6) {
            yLow = finiteYs.first()
            yHigh = finiteYs.last()
        }
        val span = (yHigh - yLow).let { if (it < 1e-6) 2.0 else it }
        var yMin = yLow - span * 0.35
        var yMax = yHigh + span * 0.35
        for (ay in asymYs) {
            if (ay < yMin) yMin = ay - span * 0.25
            if (ay > yMax) yMax = ay + span * 0.25
        }
        if (abs(yMax - yMin) < 1e-6) { yMin -= 1.0; yMax += 1.0 }
        if (yMin > 0 && yMin < (yMax - yMin) * 0.4) yMin = 0.0
        if (yMax < 0 && -yMax < (yMax - yMin) * 0.4) yMax = 0.0

        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.BLACK)

        val lp = linePaint()
        val fillP = Paint(lp).apply { style = Paint.Style.FILL }

        fun mapX(xv: Double): Int = (padL + ((xv - xMin) / (xMax - xMin)) * (plotW - 1)).roundToInt()
        fun mapY(yv: Double): Int = (padT + ((yMax - yv) / (yMax - yMin)) * (plotH - 1)).roundToInt()

        // Layer 1: Primary dotted axes (x=0, y=0) + 1px arrowheads + short 3px X ticks
        if (yMin <= 0.0 && yMax >= 0.0) {
            val ay = mapY(0.0).coerceIn(padT, height - padB - 1)
            for (x in padL until width - padR step 3) {
                canvas.drawPoint(x.toFloat(), ay.toFloat(), lp)
            }
            val rightX = width - padR - 1
            canvas.drawLine((rightX - 3).toFloat(), (ay - 2).toFloat(), rightX.toFloat(), ay.toFloat(), lp)
            canvas.drawLine((rightX - 3).toFloat(), (ay + 2).toFloat(), rightX.toFloat(), ay.toFloat(), lp)
            var ix = kotlin.math.ceil(xMin).toInt()
            while (ix <= kotlin.math.floor(xMax).toInt()) {
                val tx = mapX(ix.toDouble())
                if (tx in padL until rightX - 2) {
                    canvas.drawLine(tx.toFloat(), (ay - 1).toFloat(), tx.toFloat(), (ay + 1).toFloat(), lp)
                }
                ix++
            }
        }
        if (xMin <= 0.0 && xMax >= 0.0) {
            val ax = mapX(0.0).coerceIn(padL, width - padR - 1)
            for (y in padT until height - padB step 3) {
                canvas.drawPoint(ax.toFloat(), y.toFloat(), lp)
            }
            canvas.drawLine((ax - 2).toFloat(), (padT + 3).toFloat(), ax.toFloat(), padT.toFloat(), lp)
            canvas.drawLine((ax + 2).toFloat(), (padT + 3).toFloat(), ax.toFloat(), padT.toFloat(), lp)
        }

        // Layer 2: Auxiliary shifted axes / asymptotes (crisp 4px on / 3px off)
        for (axVal in asymXs) {
            if (axVal in xMin..xMax) {
                val ax = mapX(axVal).coerceIn(padL, width - padR - 1)
                var y = padT
                while (y < height - padB) {
                    val yEnd = (y + 4).coerceAtMost(height - padB)
                    canvas.drawRect(ax.toFloat(), y.toFloat(), (ax + 1).toFloat(), yEnd.toFloat(), fillP)
                    y += 7
                }
            }
        }
        for (ayVal in asymYs) {
            if (ayVal in yMin..yMax) {
                val ay = mapY(ayVal).coerceIn(padT, height - padB - 1)
                var x = padL
                while (x < width - padR) {
                    val xEnd = (x + 4).coerceAtMost(width - padR)
                    canvas.drawRect(x.toFloat(), ay.toFloat(), xEnd.toFloat(), (ay + 1).toFloat(), fillP)
                    x += 7
                }
            }
        }

        // Layer 3 (solid main curve + 3x3 integer markers) & Layer 4 (arc-length dashed overlay curve)
        samplesPerCurve.forEachIndexed { idx, ys ->
            var prevPx = -1
            var prevPy = -1
            var prevVal = Double.NaN
            var arcAccum = 0.0
            val yClipMargin = (yMax - yMin) * 0.15

            for (px in 0 until plotW) {
                val yv = ys[px]
                if (!yv.isFinite() || yv < yMin - yClipMargin || yv > yMax + yClipMargin) {
                    prevPx = -1
                    prevVal = Double.NaN
                    continue
                }
                val sx = padL + px
                val sy = mapY(yv).coerceIn(padT, height - padB - 1)

                val isJumpBreak = prevPx >= 0 && (
                    abs(sy - prevPy) > plotH * 0.6f ||
                        (prevVal.isFinite() && ((prevVal > yMax && yv < yMin) || (prevVal < yMin && yv > yMax)))
                    )

                if (idx == 0) {
                    // Solid 1px main curve
                    if (prevPx >= 0 && !isJumpBreak) {
                        canvas.drawLine(prevPx.toFloat(), prevPy.toFloat(), sx.toFloat(), sy.toFloat(), lp)
                    } else {
                        canvas.drawPoint(sx.toFloat(), sy.toFloat(), lp)
                    }
                } else {
                    // Arc-length dashed curve (3px on / 3px off)
                    if (prevPx >= 0 && !isJumpBreak) {
                        val dx = (sx - prevPx).toDouble()
                        val dy = (sy - prevPy).toDouble()
                        val steps = maxOf(abs(sx - prevPx), abs(sy - prevPy)).coerceAtLeast(1)
                        val segStepLen = sqrt(dx * dx + dy * dy) / steps.toDouble()
                        for (s in 1..steps) {
                            val ix = (prevPx + (dx * s) / steps).roundToInt()
                            val iy = (prevPy + (dy * s) / steps).roundToInt()
                            val drawOn = ((arcAccum.toInt() / 3) % 2) == 0
                            if (drawOn) canvas.drawPoint(ix.toFloat(), iy.toFloat(), lp)
                            arcAccum += segStepLen
                        }
                    } else {
                        arcAccum = 0.0
                        canvas.drawPoint(sx.toFloat(), sy.toFloat(), lp)
                    }
                }
                prevPx = sx
                prevPy = sy
                prevVal = yv
            }

            if (idx == 0) {
                var ix = kotlin.math.ceil(xMin).toInt()
                while (ix <= kotlin.math.floor(xMax).toInt()) {
                    val yv = evalExpression(exprs[idx], ix.toDouble())
                    if (yv.isFinite() && yv in yMin..yMax) {
                        val sx = mapX(ix.toDouble())
                        val sy = mapY(yv)
                        canvas.drawRect((sx - 1).toFloat(), (sy - 1).toFloat(), (sx + 2).toFloat(), (sy + 2).toFloat(), fillP)
                    }
                    ix++
                }
            }
        }
        return bmp
    }

    data class IntervalPoint(val label: String, val filled: Boolean)
    data class IntervalSpec(val points: List<IntervalPoint>, val signs: List<Char>, val want: Char)

    /**
     * Pure-JVM tolerant parser for Method of Intervals directives:
     * - `INTERVALS: [-5], (0), [5] | -, +, -, + | want=+`
     * - `INTERVALS: [-5, 0, 5] | −, +, −, + | want = +`
     * - `4. INTERVALS: [-5], (0), [5] | - + - + | want = -`
     */
    fun parseIntervals(directive: String): IntervalSpec? {
        val body = directive
            .replace("`", "")
            .replace(Regex("""^.*INTERVALS\s*:""", RegexOption.IGNORE_CASE), "")
            .trim()
        if (body.isEmpty()) return null
        val blocks = body.split('|').map { it.trim() }
        if (blocks.size < 2) return null

        // Support individual brackets `[-5], (0), [5]`, grouped `[-5, 0, 5]`, and mixed typos like `[-4)`
        val points = ArrayList<IntervalPoint>()
        val groupRe = Regex("""([(\[][^)\]]+[)\]]|[^,;]+)""")
        for (m in groupRe.findAll(blocks[0])) {
            val tok = m.value.trim()
            if (tok.isEmpty()) continue
            val startsBracket = tok.startsWith('(') || tok.startsWith('[')
            val endsBracket = tok.endsWith(')') || tok.endsWith(']')
            if (startsBracket && endsBracket && tok.length >= 2) {
                val isFilled = tok.startsWith('[') && tok.endsWith(']')
                tok.substring(1, tok.length - 1).split(',', ';')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .forEach {
                        val (_, lbl) = latexToMathAndLabel(it)
                        points.add(IntervalPoint(lbl.ifEmpty { it.replace('−', '-') }, filled = isFilled))
                    }
            } else {
                val (_, lbl) = latexToMathAndLabel(tok)
                points.add(IntervalPoint(lbl.ifEmpty { tok.replace('−', '-') }, filled = true))
            }
        }
        if (points.isEmpty() || points.size > 6) return null

        // Support signs separated by ',', ';', OR whitespace, plus Unicode minus '−' (\u2212)
        val signs = blocks[1]
            .replace('−', '-')
            .split(Regex("""[,;\s]+"""))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { if (it.startsWith('-')) '-' else '+' }
        if (signs.size != points.size + 1) return null

        val want = blocks.getOrNull(2)
            ?.replace('−', '-')
            ?.lowercase()
            ?.substringAfter('=', "+")
            ?.trim()
            ?.let { if (it.startsWith('-')) '-' else '+' }
            ?: '+'

        return IntervalSpec(points, signs, want)
    }

    /**
     * Notebook-grade 1-bit Method of Intervals renderer (124x40 px):
     * - Horizontal axis y=22 with crisp arrow + 'x' label
     * - Smooth 1px arcs above each interval with pixel-perfect '+' / '-' (via drawRect)
     * - Filled dot [x] or hollow ring (x) with black interior
     * - Diagonal '///' hatching (step 4px, y=23..27) under intervals matching `want`
     * - Non-overlapping centered DejaVuSans 9px labels at y=30..39
     */
    fun renderIntervals(directive: String, width: Int = 124, height: Int = 40): Bitmap? {
        val spec = parseIntervals(directive) ?: return null
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.BLACK)

        val lp = linePaint()
        val fp = Paint().apply {
            color = Color.WHITE
            isAntiAlias = false
            style = Paint.Style.FILL
        }
        val blackFill = Paint().apply {
            color = Color.BLACK
            isAntiAlias = false
            style = Paint.Style.FILL
        }
        val tp = textPaint(9f)

        val axisX0 = 2
        val axisX1 = width - 8 // 116
        val axisY = 22

        // Axis line + arrowhead + 'x'
        canvas.drawRect(axisX0.toFloat(), axisY.toFloat(), (axisX1 + 1).toFloat(), (axisY + 1).toFloat(), fp)
        canvas.drawLine((axisX1 - 3).toFloat(), (axisY - 2).toFloat(), axisX1.toFloat(), axisY.toFloat(), lp)
        canvas.drawLine((axisX1 - 3).toFloat(), (axisY + 2).toFloat(), axisX1.toFloat(), axisY.toFloat(), lp)
        canvas.drawText("x", (axisX1 + 2).toFloat(), (axisY + 3).toFloat(), tp)

        // Evenly distribute points across inner span (leaving space for outer intervals)
        val n = spec.points.size
        val innerStart = axisX0 + 18
        val innerEnd = axisX1 - 18
        val pointXs = IntArray(n) { i ->
            if (n == 1) (innerStart + innerEnd) / 2
            else innerStart + ((innerEnd - innerStart) * i) / (n - 1)
        }

        // Draw parabolic 1px arcs above each interval + pixel-perfect '+'/'-' + diagonal hatching
        val bounds = IntArray(n + 2)
        bounds[0] = axisX0
        for (i in 0 until n) bounds[i + 1] = pointXs[i]
        bounds[n + 1] = axisX1 - 3

        for (i in 0..n) {
            val lx = bounds[i]
            val rx = bounds[i + 1]
            val segW = (rx - lx).coerceAtLeast(8)
            val arcTop = 3
            val arcH = (axisY - arcTop).toFloat()

            // Parabolic curve sampled per pixel for clean 1px arc
            var prevPx = lx
            var prevPy = axisY
            for (px in lx..rx) {
                val t = ((px - lx).toFloat() / segW.toFloat()) * 2f - 1f // -1..+1
                val py = (axisY - arcH * (1f - t * t)).roundToInt().coerceIn(arcTop, axisY)
                canvas.drawLine(prevPx.toFloat(), prevPy.toFloat(), px.toFloat(), py.toFloat(), lp)
                prevPx = px
                prevPy = py
            }

            // Crisp '+' or '-' centered inside the arc via drawRect
            val cx = (lx + rx) / 2
            val cy = axisY - 8
            val sign = spec.signs[i]
            canvas.drawRect((cx - 2).toFloat(), cy.toFloat(), (cx + 3).toFloat(), (cy + 1).toFloat(), fp)
            if (sign == '+') {
                canvas.drawRect(cx.toFloat(), (cy - 2).toFloat(), (cx + 1).toFloat(), (cy + 3).toFloat(), fp)
            }

            // Diagonal '///' hatching under matching intervals (y=23..27, step 4px)
            if (sign == spec.want) {
                var hx = lx + 1
                while (hx < rx - 1) {
                    canvas.drawLine(hx.toFloat(), (axisY + 5).toFloat(), (hx + 4).toFloat(), (axisY + 1).toFloat(), lp)
                    hx += 4
                }
            }
        }

        // Critical points on axis (filled dot for [x], hollow ring with black core for (x))
        for (i in 0 until n) {
            val px = pointXs[i].toFloat()
            val py = axisY.toFloat()
            if (spec.points[i].filled) {
                canvas.drawCircle(px, py, 2.2f, fp)
            } else {
                canvas.drawCircle(px, py, 2.6f, fp)
                canvas.drawCircle(px, py, 1.4f, blackFill)
            }
        }

        // Centered point labels below (y=30..39), skipping overlap
        var lastLabelRight = -10
        val labelY = 38f
        for (i in 0 until n) {
            val lbl = spec.points[i].label
            val lw = tp.measureText(lbl)
            val lx = (pointXs[i] - lw / 2f).coerceIn(1f, (width - lw - 1f).coerceAtLeast(1f))
            if (lx > lastLabelRight + 2) {
                canvas.drawText(lbl, lx, labelY, tp)
                lastLabelRight = (lx + lw).roundToInt()
            }
        }

        return bmp
    }

    data class IntervalSpan(
        val low: Double,
        val lowLabel: String?,
        val lowClosed: Boolean,
        val high: Double,
        val highLabel: String?,
        val highClosed: Boolean
    )

    data class SystemAxisRow(val label: String, val spans: List<IntervalSpan>)
    data class SystemIntervalsSpec(val rows: List<SystemAxisRow>, val sortedPoints: List<Pair<Double, String>>)

    private fun parseBoundToken(raw: String): Pair<Double, String?>? {
        val pre = raw.trim()
            .replace('−', '-')
            .replace("\\infty", "inf", ignoreCase = true)
            .replace("∞", "inf")
            .replace("infinity", "inf", ignoreCase = true)
        if (pre.isEmpty()) return null
        val low = pre.lowercase()
        return when {
            low == "-inf" -> Double.NEGATIVE_INFINITY to null
            low == "+inf" || low == "inf" -> Double.POSITIVE_INFINITY to null
            else -> {
                val (evalExpr, compactLabel) = latexToMathAndLabel(pre)
                val v = evalExpression(evalExpr, 0.0)
                if (!v.isFinite()) return null
                v to compactLabel.ifEmpty { pre }
            }
        }
    }

    /**
     * Pure-JVM parser for parallel axes directives:
     *   `SYSTEM_INTERVALS: ОДЗ: (-8; +inf) | Реш: (17; +inf)`
     *   `SYSTEM_INTERVALS: ОДЗ: (-\infty; 1.5) | Реш: [\frac{40}{27}; +\infty)`
     *   `5. SYSTEM_INTERVALS: 1: (-∞; -2] U [3; +∞) | 2: (-5; 4)`
     */
    fun parseSystemIntervals(directive: String): SystemIntervalsSpec? {
        val body = directive
            .replace("`", "")
            .replace("\\cup", "U")
            .replace(Regex("""^.*SYSTEM_INTERVALS\s*:""", RegexOption.IGNORE_CASE), "")
            .trim()
        if (body.isEmpty()) return null

        val rowParts = body.split('|').map { it.trim() }.filter { it.isNotEmpty() }.take(3)
        if (rowParts.size < 2) return null

        val spanRe = Regex("""([(\[])\s*([^;,)\]]+)\s*[;,]\s*([^)\]]+)\s*([)\]])""")
        val rows = ArrayList<SystemAxisRow>()
        val uniquePoints = ArrayList<Pair<Double, String>>()

        fun addUniquePoint(value: Double, label: String) {
            if (uniquePoints.none { abs(it.first - value) < 1e-9 }) {
                uniquePoints.add(value to label)
            }
        }

        for ((idx, rp) in rowParts.withIndex()) {
            val colonIdx = rp.indexOf(':')
            val label = if (colonIdx > 0) rp.substring(0, colonIdx).trim().take(4) else "${idx + 1}"
            val spansText = if (colonIdx > 0) rp.substring(colonIdx + 1).trim() else rp
            val spans = ArrayList<IntervalSpan>()
            for (m in spanRe.findAll(spansText)) {
                val loClosed = m.groupValues[1] == "["
                val hiClosed = m.groupValues[4] == "]"
                val loParsed = parseBoundToken(m.groupValues[2]) ?: continue
                val hiParsed = parseBoundToken(m.groupValues[3]) ?: continue
                spans.add(
                    IntervalSpan(
                        low = loParsed.first,
                        lowLabel = loParsed.second,
                        lowClosed = loClosed,
                        high = hiParsed.first,
                        highLabel = hiParsed.second,
                        highClosed = hiClosed
                    )
                )
                if (loParsed.first.isFinite() && loParsed.second != null) {
                    addUniquePoint(loParsed.first, loParsed.second!!)
                }
                if (hiParsed.first.isFinite() && hiParsed.second != null) {
                    addUniquePoint(hiParsed.first, hiParsed.second!!)
                }
            }
            if (spans.isEmpty()) return null
            rows.add(SystemAxisRow(label, spans))
        }

        uniquePoints.sortBy { it.first }
        return SystemIntervalsSpec(rows, uniquePoints)
    }

    /**
     * Notebook-grade parallel axes renderer for inequality systems & domain intersections.
     * Height: 52px for 2 axes, 62px for 3 axes. Uses unified sorted X-grid + vertical dashed guide lines.
     */
    fun renderSystemIntervals(directive: String, width: Int = 124): Bitmap? {
        val spec = parseSystemIntervals(directive) ?: return null
        val rowCount = spec.rows.size
        val height = if (rowCount >= 3) 62 else 52
        val axisYs = if (rowCount >= 3) intArrayOf(13, 31, 49) else intArrayOf(15, 37)

        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.BLACK)

        val lp = linePaint()
        val fp = Paint().apply {
            color = Color.WHITE
            isAntiAlias = false
            style = Paint.Style.FILL
        }
        val blackFill = Paint().apply {
            color = Color.BLACK
            isAntiAlias = false
            style = Paint.Style.FILL
        }
        val tp = textPaint(9f)

        val axisX0 = 22
        val axisX1 = width - 7 // 117
        val pts = spec.sortedPoints
        val nPts = pts.size

        val gridStart = 34
        val gridEnd = 104
        val pointXs = IntArray(nPts) { i ->
            if (nPts == 1) (gridStart + gridEnd) / 2
            else gridStart + ((gridEnd - gridStart) * i) / (nPts - 1)
        }

        fun xForValue(v: Double): Int {
            return when {
                v.isInfinite() && v < 0 -> axisX0
                v.isInfinite() && v > 0 -> axisX1 - 3
                else -> {
                    val idx = pts.indexOfFirst { abs(it.first - v) < 1e-9 }
                    if (idx >= 0) pointXs[idx] else (gridStart + gridEnd) / 2
                }
            }
        }

        // Vertical dashed guide lines across all axes (1px on / 2px off)
        val guideTop = axisYs.first() - 6
        val guideBot = axisYs.last() + 6
        for (px in pointXs) {
            var y = guideTop
            while (y <= guideBot) {
                canvas.drawPoint(px.toFloat(), y.toFloat(), lp)
                y += 3
            }
        }

        // Draw each parallel axis
        for ((rIdx, row) in spec.rows.withIndex()) {
            val ay = axisYs[rIdx]
            // Short left label (x=0..20)
            canvas.drawText(row.label.take(4), 0f, (ay + 3).toFloat(), tp)
            // Horizontal axis line + arrow + 'x'
            canvas.drawRect(axisX0.toFloat(), ay.toFloat(), (axisX1 + 1).toFloat(), (ay + 1).toFloat(), fp)
            canvas.drawLine((axisX1 - 3).toFloat(), (ay - 2).toFloat(), axisX1.toFloat(), ay.toFloat(), lp)
            canvas.drawLine((axisX1 - 3).toFloat(), (ay + 2).toFloat(), axisX1.toFloat(), ay.toFloat(), lp)
            canvas.drawText("x", (axisX1 + 1).toFloat(), (ay + 3).toFloat(), tp)

            // Hatch direction: top axis upward ///, bottom axis downward \\\
            val hatchUp = (rIdx == 0)
            for (sp in row.spans) {
                val x0 = xForValue(sp.low)
                val x1 = xForValue(sp.high)
                var hx = x0 + 1
                while (hx < x1 - 1) {
                    if (hatchUp) {
                        canvas.drawLine(hx.toFloat(), (ay - 1).toFloat(), (hx + 4).toFloat(), (ay - 5).toFloat(), lp)
                    } else {
                        canvas.drawLine(hx.toFloat(), (ay + 1).toFloat(), (hx + 4).toFloat(), (ay + 5).toFloat(), lp)
                    }
                    hx += 4
                }
            }

            // Endpoints (filled ● for [a], hollow ○ with black interior for (a)) + non-overlapping labels
            var lastRight = -10
            for (sp in row.spans) {
                val endpoints = listOf(
                    Triple(sp.low, sp.lowLabel, sp.lowClosed),
                    Triple(sp.high, sp.highLabel, sp.highClosed)
                )
                for ((valD, lbl, closed) in endpoints) {
                    if (!valD.isFinite() || lbl == null) continue
                    val px = xForValue(valD).toFloat()
                    if (closed) {
                        canvas.drawCircle(px, ay.toFloat(), 2.2f, fp)
                    } else {
                        canvas.drawCircle(px, ay.toFloat(), 2.6f, fp)
                        canvas.drawCircle(px, ay.toFloat(), 1.4f, blackFill)
                    }
                    val lw = tp.measureText(lbl)
                    val lx = (px - lw / 2f).coerceIn(axisX0.toFloat(), (axisX1 - lw).coerceAtLeast(axisX0.toFloat()))
                    if (lx > lastRight + 2) {
                        val ly = if (hatchUp) (ay - 6).toFloat().coerceAtLeast(8f) else (ay + 12).toFloat().coerceAtMost(height - 1f)
                        canvas.drawText(lbl, lx, ly, tp)
                        lastRight = (lx + lw).roundToInt()
                    }
                }
            }
        }

        return bmp
    }
}
