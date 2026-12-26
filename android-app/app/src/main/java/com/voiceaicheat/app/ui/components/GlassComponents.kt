package com.voiceaicheat.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voiceaicheat.app.ui.theme.GlassColors

/**
 * Pure AMOLED black background with two very subtle radial ambient glows
 * so translucent glass cards read cleanly without sacrificing battery.
 */
@Composable
fun AmoledGlassBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(GlassColors.AmoledBlack)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(GlassColors.AmbientGlowCyan, Color.Transparent),
                    center = Offset(size.width * 0.12f, size.height * 0.10f),
                    radius = size.width * 0.85f
                ),
                center = Offset(size.width * 0.12f, size.height * 0.10f),
                radius = size.width * 0.85f
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(GlassColors.AmbientGlowViolet, Color.Transparent),
                    center = Offset(size.width * 0.90f, size.height * 0.78f),
                    radius = size.width * 0.92f
                ),
                center = Offset(size.width * 0.90f, size.height * 0.78f),
                radius = size.width * 0.92f
            )
        }
        content()
    }
}

/**
 * Rounded translucent glass panel with diagonal specular border.
 * Extension point for future RenderEffect / Haze blur.
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    accentGlow: Color? = null,
    shape: Shape = RoundedCornerShape(22.dp),
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val borderBrush = if (accentGlow != null) {
        Brush.linearGradient(
            colors = listOf(
                accentGlow.copy(alpha = 0.65f),
                GlassColors.HighlightMid,
                accentGlow.copy(alpha = 0.18f)
            )
        )
    } else {
        Brush.linearGradient(
            colors = listOf(
                GlassColors.HighlightTop,
                GlassColors.HighlightMid,
                GlassColors.HighlightBottom
            )
        )
    }

    Column(
        modifier = modifier
            .clip(shape)
            .background(GlassColors.GlassSurface)
            .border(width = 1.dp, brush = borderBrush, shape = shape)
            .padding(contentPadding),
        content = content
    )
}

/**
 * Translucent outlined action button — always single-line label (never wraps mid-word).
 */
@Composable
fun GlassOutlineButton(
    text: String,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    height: Dp = 42.dp
) {
    val shape = RoundedCornerShape(14.dp)
    val effectiveAccent = if (enabled) accent else GlassColors.TextMuted.copy(alpha = 0.4f)
    val bgColor = if (enabled) accent.copy(alpha = 0.13f) else Color(0x5512141C)
    val textColor = if (enabled) GlassColors.TextPrimary else GlassColors.TextMuted

    Box(
        modifier = modifier
            .height(height)
            .clip(shape)
            .background(bgColor)
            .border(1.3.dp, effectiveAccent.copy(alpha = if (enabled) 0.85f else 0.35f), shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Compact selectable glass chip with semantic colored outline.
 */
@Composable
fun GlassChip(
    label: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(14.dp)
    val bg by animateColorAsState(
        if (selected) accent.copy(alpha = 0.24f) else Color(0x99161923),
        label = "chipBg"
    )
    val border by animateColorAsState(
        if (selected) accent.copy(alpha = 0.95f) else GlassColors.HighlightMid,
        label = "chipBorder"
    )

    Box(
        modifier = modifier
            .clip(shape)
            .background(bg)
            .border(1.2.dp, border, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (selected) GlassColors.TextPrimary else GlassColors.TextSecondary,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun GlassSwitchRow(
    title: String,
    checked: Boolean,
    accent: Color = GlassColors.Emerald,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, color = GlassColors.TextPrimary, style = MaterialTheme.typography.bodyMedium)
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = accent.copy(alpha = 0.7f),
                uncheckedTrackColor = Color(0xFF1D2230)
            )
        )
    }
}

data class GlassNavItem(
    val label: String,
    val icon: ImageVector
)

/**
 * Floating translucent bottom navigation capsule (Telegram iOS inspired).
 */
@Composable
fun FloatingGlassNavBar(
    items: List<GlassNavItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val capsuleShape = RoundedCornerShape(28.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(62.dp)
                .clip(capsuleShape)
                .background(GlassColors.GlassNavSurface)
                .border(
                    width = 1.dp,
                    brush = Brush.linearGradient(
                        listOf(
                            GlassColors.HighlightTop,
                            GlassColors.HighlightMid,
                            GlassColors.HighlightBottom
                        )
                    ),
                    shape = capsuleShape
                )
                .padding(5.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            items.forEachIndexed { idx, item ->
                val selected = idx == selectedIndex
                val pillColor by animateColorAsState(
                    if (selected) GlassColors.Cyan.copy(alpha = 0.20f) else Color.Transparent,
                    label = "navPill"
                )
                val pillBorder by animateColorAsState(
                    if (selected) GlassColors.Cyan.copy(alpha = 0.55f) else Color.Transparent,
                    label = "navBorder"
                )
                val fgColor by animateColorAsState(
                    if (selected) GlassColors.Cyan else GlassColors.TextSecondary,
                    label = "navFg"
                )
                val itemShape = RoundedCornerShape(22.dp)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp)
                        .clip(itemShape)
                        .background(pillColor)
                        .border(1.dp, pillBorder, itemShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { onSelect(idx) }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Icon(
                            imageVector = item.icon,
                            contentDescription = item.label,
                            tint = fgColor,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = item.label,
                            color = fgColor,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}
