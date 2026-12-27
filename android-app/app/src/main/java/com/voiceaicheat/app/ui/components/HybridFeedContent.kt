package com.voiceaicheat.app.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voiceaicheat.app.ui.screens.HybridFeedItem
import com.voiceaicheat.app.ui.theme.GlassColors

/**
 * Shared reusable hybrid feed widget (UTF-8 text + 2x pixel-crisp 1-bit OLED bitmaps).
 * Used in both HomeScreen and MemoryScreen expanded chat cards.
 */
@Composable
fun HybridFeedContent(
    feedItems: List<HybridFeedItem>,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        feedItems.forEach { item ->
            when (item) {
                is HybridFeedItem.TextBlock -> {
                    if (item.text.isNotEmpty()) {
                        Text(
                            text = renderBoldMarkup(item.text),
                            color = GlassColors.TextPrimary,
                            fontSize = 14.sp,
                            lineHeight = 20.sp
                        )
                    }
                }
                is HybridFeedItem.BitmapBlock -> {
                    Column(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.Black)
                            .border(1.dp, GlassColors.HighlightMid, RoundedCornerShape(8.dp))
                            .padding(6.dp)
                    ) {
                        Image(
                            bitmap = item.bitmap.asImageBitmap(),
                            contentDescription = item.label,
                            filterQuality = FilterQuality.None, // Exact 1:1 OLED pixel crispness
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .width((item.bitmap.width * 2).dp)
                                .height((item.bitmap.height * 2).dp)
                        )
                        Text(
                            "OLED ${item.bitmap.width}×${item.bitmap.height} · RLE ${item.rleBytes} Б",
                            color = GlassColors.TextMuted,
                            fontSize = 10.sp
                        )
                    }
                }
            }
        }
    }
}

private fun renderBoldMarkup(raw: String) = buildAnnotatedString {
    var bold = false
    var i = 0
    while (i < raw.length) {
        if (i + 1 < raw.length && raw[i] == '*' && raw[i + 1] == '*') {
            bold = !bold
            i += 2
            continue
        }
        if (bold) {
            withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = GlassColors.TextPrimary)) {
                append(raw[i])
            }
        } else {
            append(raw[i])
        }
        i++
    }
}
