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

    fun evalExpression(expr: String, xValue: Double): Double {
        val cleaned = expr.lowercase()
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
            var left = parsePower()
            while (pos < s.length) {
                when (peek()) {
                    '*' -> { pos++; left *= parsePower() }
                    '/' -> {
                        pos++
                        val r = parsePower()
                        left = if (abs(r) < 1e-12) Double.NaN else left / r
                    }
                    else -> {
                        val c = peek()
                        if (c == '(' || c == 'x' || c.isLetter()) {
                            left *= parsePower()
                        } else {
                            break
                        }
                    }
                }
            }
            return left
        }

        private fun parsePower(): Double {
            var base = parseUnary()
            if (peek() == '^') {
                pos++
                base = base.pow(parsePower())
            }
            return base
        }

        private fun parseUnary(): Double = when (peek()) {
            '+' -> { pos++; parseUnary() }
            '-' -> { pos++; -parseUnary() }
            else -> parsePrimary()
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
     * Clean V1-style function plot (122x54 px):
     * - Dashed axes (3px step) with crisp 1px arrowheads & short 3px X ticks
     * - Smooth 1px curve(s) + 3x3 integer-x markers
     * - ZERO corner numeric labels (coordinates live in the clean table above!)
     */
    fun renderPlot(directive: String, width: Int = 122, height: Int = 54): Bitmap? {
        val body = directive.removePrefix("PLOT:").removePrefix("plot:").trim()
        val atIdx = body.lastIndexOf('@')
        val exprPart = if (atIdx >= 0) body.substring(0, atIdx).trim() else body
        val rangePart = if (atIdx >= 0) body.substring(atIdx + 1).trim() else "-5,5"

        val bounds = rangePart.split(',').mapNotNull { it.trim().toDoubleOrNull() }
        val xMin = bounds.getOrElse(0) { -5.0 }
        val xMax = bounds.getOrElse(1) { 5.0 }.let { if (it <= xMin) xMin + 10.0 else it }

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

        val finiteYs = samplesPerCurve.flatMap { arr -> arr.filter { it.isFinite() && abs(it) < 1e4 } }
        if (finiteYs.isEmpty()) return null

        var yMin = finiteYs.minOrNull() ?: -5.0
        var yMax = finiteYs.maxOrNull() ?: 5.0
        if (abs(yMax - yMin) < 1e-6) { yMin -= 1.0; yMax += 1.0 }
        if (yMin > 0 && yMin < (yMax - yMin) * 0.5) yMin = 0.0
        if (yMax < 0 && -yMax < (yMax - yMin) * 0.5) yMax = 0.0

        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.BLACK)

        val lp = linePaint()
        val fillP = Paint(lp).apply { style = Paint.Style.FILL }

        fun mapX(xv: Double): Int = (padL + ((xv - xMin) / (xMax - xMin)) * (plotW - 1)).roundToInt()
        fun mapY(yv: Double): Int = (padT + ((yMax - yv) / (yMax - yMin)) * (plotH - 1)).roundToInt()

        // Dashed X axis + 1px arrow + short 3px ticks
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

        // Dashed Y axis + 1px arrow
        if (xMin <= 0.0 && xMax >= 0.0) {
            val ax = mapX(0.0).coerceIn(padL, width - padR - 1)
            for (y in padT until height - padB step 3) {
                canvas.drawPoint(ax.toFloat(), y.toFloat(), lp)
            }
            canvas.drawLine((ax - 2).toFloat(), (padT + 3).toFloat(), ax.toFloat(), padT.toFloat(), lp)
            canvas.drawLine((ax + 2).toFloat(), (padT + 3).toFloat(), ax.toFloat(), padT.toFloat(), lp)
        }

        // Continuous curves + 3x3 integer-x markers
        samplesPerCurve.forEachIndexed { idx, ys ->
            var prevPx = -1
            var prevPy = -1
            for (px in 0 until plotW) {
                val yv = ys[px]
                if (!yv.isFinite() || yv < yMin - (yMax - yMin) * 0.25 || yv > yMax + (yMax - yMin) * 0.25) {
                    prevPx = -1
                    continue
                }
                val sx = padL + px
                val sy = mapY(yv).coerceIn(padT, height - padB - 1)
                if (idx == 0 || (px % 2 == 0)) {
                    if (prevPx >= 0 && abs(sy - prevPy) < plotH * 0.75f) {
                        canvas.drawLine(prevPx.toFloat(), prevPy.toFloat(), sx.toFloat(), sy.toFloat(), lp)
                    } else {
                        canvas.drawPoint(sx.toFloat(), sy.toFloat(), lp)
                    }
                }
                prevPx = sx
                prevPy = sy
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
}
