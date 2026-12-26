package com.voiceaicheat.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Dark AMOLED Liquid Glass color palette (Telegram iOS inspired).
 * Central theme file so visual tuning stays isolated from feature screens.
 */
object GlassColors {
    val AmoledBlack = Color(0xFF000000)
    val GlassSurface = Color(0xB8141720)       // #141720 @ ~72% alpha
    val GlassSurfaceStrong = Color(0xD9181C27) // #181C27 @ ~85% alpha
    val GlassNavSurface = Color(0xCC12151E)    // floating bottom pill

    val HighlightTop = Color(0x52FFFFFF)       // subtle specular rim top-left
    val HighlightMid = Color(0x18FFFFFF)
    val HighlightBottom = Color(0x14000000)    // soft shadow bottom-right

    val TextPrimary = Color(0xFFF3F6FC)
    val TextSecondary = Color(0xFF9EA8BC)
    val TextMuted = Color(0xFF6B7487)

    // Semantic accents for glass outlines & active states
    val Cyan = Color(0xFF38BDF8)     // Link / send / primary action
    val Emerald = Color(0xFF34D399)  // Connected / active / confirm
    val Violet = Color(0xFFA78BFA)   // AI / subjects / context
    val Coral = Color(0xFFFB7185)    // Cancel / delete / error
    val Amber = Color(0xFFFBBF24)    // Preview / warning

    // Ambient background glows (very low alpha over pure AMOLED black)
    val AmbientGlowCyan = Color(0x220EA5E9)
    val AmbientGlowViolet = Color(0x1E7C3AED)
}

private val DarkGlassColorScheme = darkColorScheme(
    primary = GlassColors.Cyan,
    secondary = GlassColors.Violet,
    tertiary = GlassColors.Emerald,
    error = GlassColors.Coral,
    background = GlassColors.AmoledBlack,
    surface = GlassColors.GlassSurface,
    surfaceVariant = GlassColors.GlassSurfaceStrong,
    onPrimary = Color.Black,
    onSecondary = Color.Black,
    onBackground = GlassColors.TextPrimary,
    onSurface = GlassColors.TextPrimary,
    onSurfaceVariant = GlassColors.TextSecondary,
)

@Composable
fun VoiceAiGlassTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkGlassColorScheme,
        content = content
    )
}
