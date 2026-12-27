package com.voiceaicheat.app.render

import android.graphics.Bitmap

data class RenderedBlock(
    val leadingText: String?,
    val bitmap: Bitmap,
    val label: String
)

/**
 * Extensible contract for directive-driven OLED 1-bit block renderers (plots, intervals, future diagrams).
 */
interface SpecialBlockRenderer {
    fun matchesLine(trimmedLine: String): Boolean
    fun hasStreamTrigger(partialLine: String): Boolean
    fun renderLine(trimmedLine: String): RenderedBlock?
}

/**
 * Matches `PLOT:` even with leading numbering ("3. PLOT: ..."), bullets ("- PLOT: ..."),
 * backticks ("`PLOT: ...`"), or a Russian title ("График: PLOT: ...").
 */
class PlotBlockRenderer : SpecialBlockRenderer {
    private val directiveRe = Regex("""PLOT\s*:""", RegexOption.IGNORE_CASE)

    override fun matchesLine(trimmedLine: String): Boolean {
        return directiveRe.containsMatchIn(trimmedLine.replace("`", ""))
    }

    override fun hasStreamTrigger(partialLine: String): Boolean {
        return matchesLine(partialLine)
    }

    override fun renderLine(trimmedLine: String): RenderedBlock? {
        val cleaned = trimmedLine.replace("`", "")
        val match = directiveRe.find(cleaned) ?: return null
        val directive = cleaned.substring(match.range.first).trim()
        val leading = extractCleanLeadingText(cleaned.substring(0, match.range.first))
        val bmp = PlotAndTableRenderer.renderPlot(directive) ?: return null
        return RenderedBlock(leading, bmp, directive)
    }
}

/**
 * Matches `SYSTEM_INTERVALS:` parallel axes for inequality systems & domain intersections.
 * Registered BEFORE IntervalsBlockRenderer because "SYSTEM_INTERVALS:" contains "INTERVALS:".
 */
class SystemIntervalsBlockRenderer : SpecialBlockRenderer {
    private val directiveRe = Regex("""SYSTEM_INTERVALS\s*:""", RegexOption.IGNORE_CASE)

    override fun matchesLine(trimmedLine: String): Boolean {
        return directiveRe.containsMatchIn(trimmedLine.replace("`", ""))
    }

    override fun hasStreamTrigger(partialLine: String): Boolean {
        return matchesLine(partialLine)
    }

    override fun renderLine(trimmedLine: String): RenderedBlock? {
        val cleaned = trimmedLine.replace("`", "")
        val match = directiveRe.find(cleaned) ?: return null
        val directive = cleaned.substring(match.range.first).trim()
        val leading = extractCleanLeadingText(cleaned.substring(0, match.range.first))
        val bmp = PlotAndTableRenderer.renderSystemIntervals(directive) ?: return null
        return RenderedBlock(leading, bmp, "Система интервалов")
    }
}

/**
 * Matches `INTERVALS:` even with leading numbering ("4. INTERVALS: ..."), bullets ("- INTERVALS: ..."),
 * backticks, or a title ("Прямая: INTERVALS: ...").
 */
class IntervalsBlockRenderer : SpecialBlockRenderer {
    private val directiveRe = Regex("""INTERVALS\s*:""", RegexOption.IGNORE_CASE)

    override fun matchesLine(trimmedLine: String): Boolean {
        return directiveRe.containsMatchIn(trimmedLine.replace("`", ""))
    }

    override fun hasStreamTrigger(partialLine: String): Boolean {
        return matchesLine(partialLine)
    }

    override fun renderLine(trimmedLine: String): RenderedBlock? {
        val cleaned = trimmedLine.replace("`", "")
        val match = directiveRe.find(cleaned) ?: return null
        val directive = cleaned.substring(match.range.first).trim()
        val leading = extractCleanLeadingText(cleaned.substring(0, match.range.first))
        val bmp = PlotAndTableRenderer.renderIntervals(directive) ?: return null
        return RenderedBlock(leading, bmp, "Интервалы")
    }
}

private val NUMBERING_OR_BULLET_RE = Regex("""^(\d+[.)]\s*|[-*•]\s*)+$""")

private fun extractCleanLeadingText(rawBefore: String): String? {
    val trimmed = rawBefore.trim()
    if (trimmed.isEmpty() || NUMBERING_OR_BULLET_RE.matches(trimmed)) return null
    return trimmed
}

/**
 * Central extensible registry of directive block renderers.
 * Add new visualizers (e.g. circuits, geometry, truth tables) without touching HybridStreamDispatcher.
 */
class BlockRendererRegistry(
    val renderers: List<SpecialBlockRenderer> = defaultRenderers()
) {
    fun hasStreamTrigger(partialLine: String): Boolean {
        return renderers.any { it.hasStreamTrigger(partialLine) }
    }

    fun findRenderer(trimmedLine: String): SpecialBlockRenderer? {
        return renderers.firstOrNull { it.matchesLine(trimmedLine) }
    }

    fun renderLine(trimmedLine: String): RenderedBlock? {
        return findRenderer(trimmedLine)?.renderLine(trimmedLine)
    }

    companion object {
        fun defaultRenderers(): List<SpecialBlockRenderer> = listOf(
            SystemIntervalsBlockRenderer(),
            PlotBlockRenderer(),
            IntervalsBlockRenderer()
        )
    }
}
