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
 * Renders compact 1-bit monochrome coordinate tables and function plots (<=124x58)
 * with a safe recursive-descent expression parser (no eval).
 */
object PlotAndTableRenderer {

    private fun crispPaint(sizePx: Float = 9f): Paint = Paint().apply {
        color = Color.WHITE
        isAntiAlias = false
        isFilterBitmap = false
        strokeWidth = 1f
        textSize = sizePx
        style = Paint.Style.FILL
    }

    /** Safe math expression evaluator supporting +, -, *, /, ^, sin, cos, tan, sqrt, cbrt, abs, ln, log, exp, pi, e. */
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

        fun parse(): Double {
            val v = parseAddSub()
            return v
        }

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
                        // Implicit multiplication: e.g. 2x or 2sin(x)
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
                val expVal = parsePower()
                base = base.pow(expVal)
            }
            return base
        }

        private fun parseUnary(): Double {
            return when (peek()) {
                '+' -> { pos++; parseUnary() }
                '-' -> { pos++; -parseUnary() }
                else -> parsePrimary()
            }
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
                // Handle single-letter implicit mul like "xsin(x)"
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
     * Parse and render coordinate table:
     *   x: -2 | -1 | 0 | 1 | 2
     *   y: 4  | 1  | 0 | 1 | 4
     */
    fun renderTable(rowX: String, rowY: String, maxWidth: Int = 124): Bitmap? {
        val xCells = rowX.substringAfter(':').split('|').map { it.trim() }.filter { it.isNotEmpty() }
        val yCells = rowY.substringAfter(':').split('|').map { it.trim() }.filter { it.isNotEmpty() }
        val cols = minOf(xCells.size, yCells.size)
        if (cols < 2) return null

        val paint = crispPaint(9f)
        val colWidths = IntArray(cols + 1)
        colWidths[0] = (paint.measureText("x") + 8).roundToInt().coerceAtLeast(14)
        for (i in 0 until cols) {
            val mw = maxOf(paint.measureText(xCells[i]), paint.measureText(yCells[i]))
            colWidths[i + 1] = (mw + 6).roundToInt().coerceAtLeast(16)
        }

        var totalW = colWidths.sum() + 1
        if (totalW > maxWidth) {
            val scale = (maxWidth - 1).toFloat() / totalW.toFloat()
            for (i in colWidths.indices) {
                colWidths[i] = (colWidths[i] * scale).roundToInt().coerceAtLeast(10)
            }
            totalW = (colWidths.sum() + 1).coerceAtMost(maxWidth)
        }

        val rowH = 13
        val totalH = rowH * 2 + 1
        val bmp = Bitmap.createBitmap(totalW, totalH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.BLACK)

        val linePaint = crispPaint().apply { style = Paint.Style.STROKE }
        canvas.drawRect(0f, 0f, (totalW - 1).toFloat(), (totalH - 1).toFloat(), linePaint)
        canvas.drawLine(0f, rowH.toFloat(), (totalW - 1).toFloat(), rowH.toFloat(), linePaint)

        var cx = 0
        for (i in 0..cols) {
            val cw = colWidths[i]
            if (i > 0) canvas.drawLine(cx.toFloat(), 0f, cx.toFloat(), (totalH - 1).toFloat(), linePaint)
            val tx = if (i == 0) "x" else xCells[i - 1]
            val ty = if (i == 0) "y" else yCells[i - 1]
            val txOff = cx + (cw - paint.measureText(tx)) / 2f
            val tyOff = cx + (cw - paint.measureText(ty)) / 2f
            canvas.drawText(tx, txOff, 10f, paint)
            canvas.drawText(ty, tyOff, (rowH + 10).toFloat(), paint)
            cx += cw
        }
        return bmp
    }

    /**
     * Render PLOT directive: "PLOT: expr1; expr2 @ xmin, xmax"
     */
    fun renderPlot(directive: String, width: Int = 124, height: Int = 56): Bitmap? {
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

        val padL = 6
        val padR = 6
        val padT = 6
        val padB = 8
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
        // Include 0 axis gently when nearby
        if (yMin > 0 && yMin < (yMax - yMin) * 0.5) yMin = 0.0
        if (yMax < 0 && -yMax < (yMax - yMin) * 0.5) yMax = 0.0

        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.BLACK)

        val p = crispPaint(8f)

        fun mapX(xv: Double): Int = (padL + ((xv - xMin) / (xMax - xMin)) * (plotW - 1)).roundToInt()
        fun mapY(yv: Double): Int = (padT + ((yMax - yv) / (yMax - yMin)) * (plotH - 1)).roundToInt()

        // Dashed axes with arrowheads
        if (yMin <= 0.0 && yMax >= 0.0) {
            val ay = mapY(0.0)
            for (x in padL until width - padR step 3) {
                canvas.drawPoint(x.toFloat(), ay.toFloat(), p)
            }
            // Arrow on right
            canvas.drawLine((width - padR - 3).toFloat(), (ay - 2).toFloat(), (width - padR).toFloat(), ay.toFloat(), p)
            canvas.drawLine((width - padR - 3).toFloat(), (ay + 2).toFloat(), (width - padR).toFloat(), ay.toFloat(), p)
            // Integer X ticks
            var ix = kotlin.math.ceil(xMin).toInt()
            while (ix <= kotlin.math.floor(xMax).toInt()) {
                val tx = mapX(ix.toDouble())
                if (tx in padL until (width - padR)) {
                    canvas.drawLine(tx.toFloat(), (ay - 1).toFloat(), tx.toFloat(), (ay + 1).toFloat(), p)
                }
                ix++
            }
        }
        if (xMin <= 0.0 && xMax >= 0.0) {
            val ax = mapX(0.0)
            for (y in padT until height - padB step 3) {
                canvas.drawPoint(ax.toFloat(), y.toFloat(), p)
            }
            // Arrow on top
            canvas.drawLine((ax - 2).toFloat(), (padT + 3).toFloat(), ax.toFloat(), padT.toFloat(), p)
            canvas.drawLine((ax + 2).toFloat(), (padT + 3).toFloat(), ax.toFloat(), padT.toFloat(), p)
        }

        // Draw curves (1st solid, 2nd dashed-thick) + integer-x dot markers
        samplesPerCurve.forEachIndexed { idx, ys ->
            var prevPx = -1
            var prevPy = -1
            for (px in 0 until plotW) {
                val yv = ys[px]
                if (!yv.isFinite() || yv < yMin - (yMax - yMin) * 0.2 || yv > yMax + (yMax - yMin) * 0.2) {
                    prevPx = -1
                    continue
                }
                val sx = padL + px
                val sy = mapY(yv).coerceIn(padT, height - padB - 1)
                if (idx == 0 || (px % 2 == 0)) {
                    if (prevPx >= 0 && abs(sy - prevPy) < plotH * 0.75f) {
                        canvas.drawLine(prevPx.toFloat(), prevPy.toFloat(), sx.toFloat(), sy.toFloat(), p)
                    } else {
                        canvas.drawPoint(sx.toFloat(), sy.toFloat(), p)
                    }
                }
                prevPx = sx
                prevPy = sy
            }

            // Integer x markers for first curve
            if (idx == 0) {
                var ix = kotlin.math.ceil(xMin).toInt()
                while (ix <= kotlin.math.floor(xMax).toInt()) {
                    val yv = evalExpression(exprs[idx], ix.toDouble())
                    if (yv.isFinite() && yv in yMin..yMax) {
                        val sx = mapX(ix.toDouble())
                        val sy = mapY(yv)
                        canvas.drawRect((sx - 1).toFloat(), (sy - 1).toFloat(), (sx + 1).toFloat(), (sy + 1).toFloat(), p)
                    }
                    ix++
                }
            }
        }

        // Range label at bottom
        val label = "${trimNum(xMin)}..${trimNum(xMax)}"
        canvas.drawText(label, padL.toFloat(), (height - 1).toFloat(), p)
        return bmp
    }

    private fun trimNum(v: Double): String {
        return if (abs(v - v.roundToInt()) < 1e-6) v.roundToInt().toString() else "%.1f".format(v)
    }
}
