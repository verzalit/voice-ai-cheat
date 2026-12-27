package com.voiceaicheat.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voiceaicheat.app.protocol.ProtocolCodec
import com.voiceaicheat.app.ui.theme.GlassColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val MENU_ITEM_LABELS = listOf(
    "Предмет",
    "Подпромпт",
    "История",
    "Закрепить чат",
    "Заметки",
    "+ Подпр. голосом",
    "Режим запроса",
    "Яркость OLED",
    "Статус BLE/RAM",
    "Клавиатура"
)

/**
 * Interactive 2:1 virtual 128x64 OLED customizer inside Settings.
 * Tap directly on signal, battery, clock, context, waiting mini-clock, or boss screen!
 */
@Composable
fun OledUiCustomizer(
    layout: ProtocolCodec.UiLayoutConfig,
    isBoardReady: Boolean,
    batMv: Int,
    batPct: Int,
    rssiDbm: Int?,
    onApplyLayout: (ProtocolCodec.UiLayoutConfig) -> Unit
) {
    var draft by remember(layout) { mutableStateOf(layout) }
    var previewTab by remember { mutableIntStateOf(0) } // 0=IDLE, 1=WAITING, 2=MENU, 3=BOSS
    var selectedZone by remember { mutableStateOf("none") }
    var zoneHint by remember { mutableStateOf("Нажми на элемент на экране выше") }
    val measurer = rememberTextMeasurer()
    val clockStr = remember { SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()) }
    val isUsb = batPct == 255 || batMv == 0

    GlassCard(accentGlow = GlassColors.Cyan) {
        Text(
            "Конструктор OLED-экрана",
            color = GlassColors.TextPrimary,
            fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp
        )
        Spacer(Modifier.height(8.dp))

        // 4 compact preview tabs
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("Главный", "Ожидание", "Меню", "Босс").forEachIndexed { idx, label ->
                GlassChip(
                    label = label,
                    selected = previewTab == idx,
                    accent = GlassColors.Cyan,
                    onClick = {
                        previewTab = idx
                        selectedZone = "none"
                        zoneHint = when (idx) {
                            0 -> "Тап: сигнал, АКБ, часы или контекст"
                            1 -> "Тап: сигнал, АКБ или мини-часы"
                            2 -> "Настройте порядок и видимость ниже"
                            else -> "Тап по экрану: Чёрный ↔ Часы"
                        }
                    }
                )
            }
        }
        Spacer(Modifier.height(10.dp))

        // Interactive virtual 128x64 OLED (2:1 aspect ratio)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.Black)
                .border(1.5.dp, GlassColors.Cyan.copy(alpha = 0.7f), RoundedCornerShape(10.dp))
                .pointerInput(previewTab, draft) {
                    detectTapGestures { offset ->
                        val nx = offset.x / size.width.toFloat()
                        val ny = offset.y / size.height.toFloat()
                        when (previewTab) {
                            0 -> when {
                                ny < 0.25f && nx < 0.35f -> {
                                    val next = (draft.signalStyle + 1) % 3
                                    draft = draft.copy(signalStyle = next)
                                    selectedZone = "signal"
                                    zoneHint = "Сигнал: " + signalStyleLabel(next)
                                }
                                ny < 0.25f && nx > 0.65f -> {
                                    val next = (draft.batteryStyle + 1) % 4
                                    draft = draft.copy(batteryStyle = next)
                                    selectedZone = "battery"
                                    zoneHint = "Батарея: " + batteryStyleLabel(next)
                                }
                                ny in 0.22f..0.72f -> {
                                    val next = (draft.idleClockStyle + 1) % 3
                                    draft = draft.copy(idleClockStyle = next)
                                    selectedZone = "clock"
                                    zoneHint = "Часы: " + clockStyleLabel(next)
                                }
                                ny > 0.72f -> {
                                    val next = if (draft.showContextOnIdle == 1) 0 else 1
                                    draft = draft.copy(showContextOnIdle = next)
                                    selectedZone = "context"
                                    zoneHint = "Контекст: " + if (next == 1) "Показан" else "Скрыт"
                                }
                            }
                            1 -> when {
                                ny < 0.26f && nx < 0.32f -> {
                                    val next = (draft.signalStyle + 1) % 3
                                    draft = draft.copy(signalStyle = next)
                                    selectedZone = "signal"
                                    zoneHint = "Сигнал: " + signalStyleLabel(next)
                                }
                                ny < 0.26f && nx > 0.68f -> {
                                    val next = (draft.batteryStyle + 1) % 4
                                    draft = draft.copy(batteryStyle = next)
                                    selectedZone = "battery"
                                    zoneHint = "Батарея: " + batteryStyleLabel(next)
                                }
                                ny < 0.26f -> {
                                    val next = if (draft.waitingMiniClock == 1) 0 else 1
                                    draft = draft.copy(waitingMiniClock = next)
                                    selectedZone = "wclock"
                                    zoneHint = "Мини-часы в ожидании: " + if (next == 1) "Вкл" else "Выкл"
                                }
                            }
                            3 -> {
                                val next = if (draft.bossMode == 1) 0 else 1
                                draft = draft.copy(bossMode = next)
                                selectedZone = "boss"
                                zoneHint = "Босс-кнопка: " + if (next == 1) "Маскировка (Часы)" else "Чёрный экран"
                            }
                        }
                    }
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize().padding(6.dp)) {
                val sx = size.width / 128f
                val sy = size.height / 64f
                val dash = Stroke(
                    width = 1.5f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 4f), 0f)
                )

                fun drawOledStatusBar(showCenterClock: Boolean, miniClock: Boolean) {
                    if (draft.signalStyle != 0) {
                        // Signal bars sprite (11x8)
                        val barHeights = intArrayOf(3, 5, 6, 8)
                        for (b in 0..3) {
                            val bx = (2 + b * 3) * sx
                            val bh = barHeights[b] * sy
                            drawRect(Color.White, Offset(bx, (9 - barHeights[b]) * sy), Size(2 * sx, bh))
                        }
                        if (draft.signalStyle == 2) {
                            drawText(
                                measurer,
                                "${rssiDbm ?: -62}",
                                Offset(16 * sx, 0.5f * sy),
                                style = TextStyle(color = Color.White, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                            )
                        }
                    }
                    if (showCenterClock) {
                        drawText(
                            measurer,
                            clockStr,
                            Offset((if (miniClock) 50f else 48f) * sx, 0.5f * sy),
                            style = TextStyle(
                                color = Color.White,
                                fontSize = if (miniClock) 9.sp else 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        )
                    }
                    if (draft.batteryStyle != 0) {
                        val bx = 112f * sx
                        drawRect(Color.White, Offset(bx, 1f * sy), Size(12f * sx, 8f * sy), style = Stroke(width = 1.5f))
                        drawRect(Color.White, Offset((bx + 12f * sx), 3f * sy), Size(2f * sx, 4f * sy))
                        if (!isUsb) {
                            val fillW = ((batPct.coerceIn(0, 100) * 8) / 100f) * sx
                            drawRect(Color.White, Offset(bx + 2f * sx, 3f * sy), Size(fillW, 4f * sy))
                        } else {
                            drawRect(Color.White, Offset(bx + 2f * sx, 4f * sy), Size(8f * sx, 2f * sy))
                        }
                        val label = when (draft.batteryStyle) {
                            2 -> if (isUsb) "USB" else "$batPct%"
                            3 -> if (isUsb) "USB" else "${"%.2f".format(batMv / 1000f)}V"
                            else -> ""
                        }
                        if (label.isNotEmpty()) {
                            val xOff = if (draft.batteryStyle == 3) 82f else 90f
                            drawText(
                                measurer,
                                label,
                                Offset(xOff * sx, 0.5f * sy),
                                style = TextStyle(color = Color.White, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                            )
                        }
                    }
                }

                when (previewTab) {
                    0 -> { // IDLE
                        drawOledStatusBar(showCenterClock = draft.idleClockStyle == 2, miniClock = false)
                        if (draft.idleClockStyle == 1) {
                            val clkStyle = TextStyle(
                                color = Color.White,
                                fontSize = 30.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                            val clkSize = measurer.measure(clockStr, style = clkStyle).size
                            val clkX = ((size.width - clkSize.width) / 2f).coerceAtLeast(0f)
                            drawText(measurer, clockStr, Offset(clkX, 11f * sy), style = clkStyle)
                        }
                        if (draft.showContextOnIdle == 1) {
                            val ctxStyle = TextStyle(color = Color.White, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                            val subjW = measurer.measure("Математика", style = ctxStyle).size.width
                            val subpW = measurer.measure("Шаги", style = ctxStyle).size.width
                            drawText(
                                measurer,
                                "Математика",
                                Offset(((size.width - subjW) / 2f).coerceAtLeast(0f), 40f * sy),
                                style = ctxStyle
                            )
                            drawText(
                                measurer,
                                "Шаги",
                                Offset(((size.width - subpW) / 2f).coerceAtLeast(0f), 51f * sy),
                                style = ctxStyle
                            )
                        }
                        drawHighlight(selectedZone, sx, sy, dash)
                    }

                    1 -> { // WAITING
                        drawOledStatusBar(showCenterClock = draft.waitingMiniClock == 1, miniClock = true)
                        drawText(
                            measurer,
                            "Думаю...",
                            Offset(36f * sx, 18f * sy),
                            style = TextStyle(
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                        )
                        drawText(
                            measurer,
                            "1.8 с",
                            Offset(48f * sx, 34f * sy),
                            style = TextStyle(color = Color.White, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                        )
                        drawRect(Color.White, Offset(14f * sx, 47f * sy), Size(100f * sx, 4f * sy), style = Stroke(1.5f))
                        drawRect(Color.White, Offset(36f * sx, 48f * sy), Size(24f * sx, 2f * sy))
                        drawText(
                            measurer,
                            "DN:Отмена",
                            Offset(2f * sx, 54f * sy),
                            style = TextStyle(color = Color.White, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                        )
                        if (selectedZone == "wclock") {
                            drawRoundRect(
                                GlassColors.Cyan, Offset(44f * sx, 0f), Size(40f * sx, 11f * sy),
                                CornerRadius(4f), style = dash
                            )
                        } else {
                            drawHighlight(selectedZone, sx, sy, dash)
                        }
                    }

                    2 -> { // MENU preview (v2: no checkmark in root menu, 📌 only on id == 3 "Закрепить чат")
                        val visibleIds = draft.menuOrder.filter { (draft.menuVisibleMask and (1 shl it)) != 0 }
                        visibleIds.take(5).forEachIndexed { row, id ->
                            val y = row * 12f * sy
                            val sel = row == 0
                            if (sel) drawRect(Color.White, Offset(0f, y), Size(size.width, 12f * sy))
                            val iconColor = if (sel) Color.Black else Color.White
                            val textX = if (id == 3) 10f * sx else 3f * sx
                            if (id == 3) {
                                drawRect(iconColor, Offset(3f * sx, y + 2f * sy), Size(4f * sx, 4f * sy))
                                drawLine(iconColor, Offset(5f * sx, y + 6f * sy), Offset(5f * sx, y + 9f * sy), 1.5f)
                            }
                            drawText(
                                measurer,
                                MENU_ITEM_LABELS[id],
                                Offset(textX, y + 1f * sy),
                                style = TextStyle(
                                    color = iconColor,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            )
                        }
                    }

                    else -> { // BOSS
                        if (draft.bossMode == 1) {
                            drawText(
                                measurer,
                                clockStr,
                                Offset(26f * sx, 18f * sy),
                                style = TextStyle(
                                    color = Color.White,
                                    fontSize = 30.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace
                                )
                            )
                            if (!isUsb) {
                                val bx = 112f * sx
                                drawRect(Color.White, Offset(bx, 1f * sy), Size(12f * sx, 8f * sy), style = Stroke(1.5f))
                                val fillW = ((batPct.coerceIn(0, 100) * 8) / 100f) * sx
                                drawRect(Color.White, Offset(bx + 2f * sx, 3f * sy), Size(fillW, 4f * sy))
                            }
                        } else {
                            drawText(
                                measurer,
                                "[Чёрный экран]",
                                Offset(28f * sx, 26f * sy),
                                style = TextStyle(color = GlassColors.TextMuted, fontSize = 11.sp)
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        Text(zoneHint, color = GlassColors.Cyan, fontSize = 12.sp)

        // Menu order & visibility editor when on [Меню] tab
        if (previewTab == 2) {
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                draft.menuOrder.forEachIndexed { idx, id ->
                    val visible = (draft.menuVisibleMask and (1 shl id)) != 0
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        GlassChip(
                            label = (if (visible) "● " else "○ ") + MENU_ITEM_LABELS[id],
                            selected = visible,
                            accent = GlassColors.Cyan,
                            onClick = {
                                val toggled = draft.menuVisibleMask xor (1 shl id)
                                if ((toggled and ProtocolCodec.UI_MENU_DEFAULT_MASK) != 0) {
                                    draft = draft.copy(menuVisibleMask = toggled)
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(4.dp))
                        TextButton(
                            enabled = idx > 0,
                            onClick = {
                                val m = draft.menuOrder.toMutableList()
                                val tmp = m[idx - 1]; m[idx - 1] = m[idx]; m[idx] = tmp
                                draft = draft.copy(menuOrder = m)
                            }
                        ) { Text("↑", color = GlassColors.TextPrimary) }
                        TextButton(
                            enabled = idx < draft.menuOrder.lastIndex,
                            onClick = {
                                val m = draft.menuOrder.toMutableList()
                                val tmp = m[idx + 1]; m[idx + 1] = m[idx]; m[idx] = tmp
                                draft = draft.copy(menuOrder = m)
                            }
                        ) { Text("↓", color = GlassColors.TextPrimary) }
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassOutlineButton(
                text = "Сброс",
                accent = GlassColors.Coral,
                height = 38.dp,
                modifier = Modifier.weight(0.45f),
                onClick = {
                    draft = ProtocolCodec.UiLayoutConfig()
                    selectedZone = "none"
                    zoneHint = "Сброшено к значениям по умолчанию"
                }
            )
            GlassOutlineButton(
                text = "Применить UI к плате",
                accent = GlassColors.Emerald,
                enabled = isBoardReady,
                height = 38.dp,
                modifier = Modifier.weight(1f),
                onClick = { onApplyLayout(ProtocolCodec.sanitizeUiLayout(draft)) }
            )
        }
    }
}

private fun DrawScope.drawHighlight(zone: String, sx: Float, sy: Float, dash: Stroke) {
    when (zone) {
        "signal" -> drawRoundRect(GlassColors.Cyan, Offset(0f, 0f), Size(42f * sx, 12f * sy), CornerRadius(4f), style = dash)
        "battery" -> drawRoundRect(GlassColors.Cyan, Offset(82f * sx, 0f), Size(46f * sx, 12f * sy), CornerRadius(4f), style = dash)
        "clock" -> drawRoundRect(GlassColors.Cyan, Offset(18f * sx, 14f * sy), Size(92f * sx, 30f * sy), CornerRadius(6f), style = dash)
        "context" -> drawRoundRect(GlassColors.Cyan, Offset(4f * sx, 46f * sy), Size(120f * sx, 16f * sy), CornerRadius(4f), style = dash)
    }
}

private fun signalStyleLabel(s: Int) = when (s) {
    0 -> "Скрыто"
    2 -> "Иконка + dBm"
    else -> "Иконка"
}

private fun batteryStyleLabel(s: Int) = when (s) {
    0 -> "Скрыто"
    2 -> "Иконка + %"
    3 -> "Иконка + Вольты"
    else -> "Иконка"
}

private fun clockStyleLabel(s: Int) = when (s) {
    0 -> "Скрыто"
    2 -> "Сверху"
    else -> "Крупные"
}
