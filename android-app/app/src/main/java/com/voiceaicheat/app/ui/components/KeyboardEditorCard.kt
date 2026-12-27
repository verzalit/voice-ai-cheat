package com.voiceaicheat.app.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voiceaicheat.app.data.SubjectWithSubprompts
import com.voiceaicheat.app.protocol.ProtocolCodec
import com.voiceaicheat.app.ui.theme.GlassColors
import kotlin.math.roundToInt

/** Reserved selector for future Stage 4 row-by-row keyboard navigation mode. */
@Suppress("unused")
private enum class KeyboardInputMode {
    CAROUSEL, // Active v1 binary format
    ROWS      // Planned Stage 4: UP=row, DOWN=char in row
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KeyboardEditorCard(
    subjects: List<SubjectWithSubprompts>,
    config: ProtocolCodec.KeyboardConfig,
    isBoardReady: Boolean,
    onApplyConfig: (ProtocolCodec.KeyboardConfig) -> Unit
) {
    var draft by remember(config) { mutableStateOf(ProtocolCodec.sanitizeKeyboardConfig(config)) }
    var activeLayoutTab by remember { mutableIntStateOf(0) } // 0 = Text, 1 = Math
    var selectedKeyIdx by remember { mutableIntStateOf(-1) }
    var newKeyInput by remember { mutableStateOf("") }

    val keys = if (activeLayoutTab == 0) draft.textKeys else draft.mathKeys
    val canDeleteSelected = selectedKeyIdx in keys.indices && !isProtectedToken(keys[selectedKeyIdx])

    fun updateActiveKeys(updated: List<String>) {
        draft = if (activeLayoutTab == 0) {
            draft.copy(textKeys = updated)
        } else {
            draft.copy(mathKeys = updated)
        }
    }

    GlassCard(accentGlow = GlassColors.Emerald) {
        Text(
            "Клавиатура OLED (3 кнопки)",
            color = GlassColors.TextPrimary,
            fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp
        )
        Spacer(Modifier.height(8.dp))

        // Block 1: Math keyboard binding by subject
        Text(
            "Математическая клавиатура по умолчанию для:",
            color = GlassColors.TextSecondary,
            fontSize = 12.sp
        )
        Text(
            "Для остальных предметов открывается буквенная А–Я",
            color = GlassColors.TextMuted,
            fontSize = 11.sp
        )
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            subjects.forEach { entry ->
                val sid = entry.subject.id
                val bound = sid in draft.mathSubjectIds
                GlassChip(
                    label = entry.subject.name,
                    selected = bound,
                    accent = GlassColors.Emerald,
                    onClick = {
                        val next = draft.mathSubjectIds.toMutableList()
                        if (bound) {
                            next.remove(sid)
                        } else if (next.size < 12) {
                            next.add(sid)
                        }
                        draft = draft.copy(mathSubjectIds = next)
                    }
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // Block 2: Auto-repeat speed sliders
        Text(
            "Интервал прокрутки: ${draft.repeatMs} мс",
            color = GlassColors.TextSecondary,
            fontSize = 12.sp
        )
        Slider(
            value = draft.repeatMs.toFloat(),
            onValueChange = { draft = draft.copy(repeatMs = it.roundToInt().coerceIn(60, 400)) },
            valueRange = 60f..400f,
            colors = SliderDefaults.colors(
                thumbColor = GlassColors.Emerald,
                activeTrackColor = GlassColors.Emerald
            )
        )
        Text(
            "Задержка старта: ${draft.holdDelayMs} мс",
            color = GlassColors.TextSecondary,
            fontSize = 12.sp
        )
        Slider(
            value = draft.holdDelayMs.toFloat(),
            onValueChange = { draft = draft.copy(holdDelayMs = it.roundToInt().coerceIn(180, 600)) },
            valueRange = 180f..600f,
            colors = SliderDefaults.colors(
                thumbColor = GlassColors.Cyan,
                activeTrackColor = GlassColors.Cyan
            )
        )

        Spacer(Modifier.height(10.dp))

        // Block 3: Layout editor tabs
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassChip(
                label = "Текст А–Я (${draft.textKeys.size})",
                selected = activeLayoutTab == 0,
                accent = GlassColors.Cyan,
                onClick = {
                    activeLayoutTab = 0
                    selectedKeyIdx = -1
                }
            )
            GlassChip(
                label = "Математика (${draft.mathKeys.size})",
                selected = activeLayoutTab == 1,
                accent = GlassColors.Emerald,
                onClick = {
                    activeLayoutTab = 1
                    selectedKeyIdx = -1
                }
            )
        }
        Spacer(Modifier.height(8.dp))

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            keys.forEachIndexed { idx, tok ->
                val isSelected = idx == selectedKeyIdx
                GlassChip(
                    label = formatKeyLabel(tok, activeLayoutTab),
                    selected = isSelected,
                    accent = if (isProtectedToken(tok)) GlassColors.Amber else GlassColors.Cyan,
                    onClick = { selectedKeyIdx = if (isSelected) -1 else idx }
                )
            }
        }

        if (selectedKeyIdx in keys.indices) {
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                GlassOutlineButton(
                    text = "←",
                    accent = GlassColors.Cyan,
                    enabled = selectedKeyIdx > 0,
                    height = 34.dp,
                    modifier = Modifier.weight(0.6f),
                    onClick = {
                        val m = keys.toMutableList()
                        val tmp = m[selectedKeyIdx - 1]
                        m[selectedKeyIdx - 1] = m[selectedKeyIdx]
                        m[selectedKeyIdx] = tmp
                        updateActiveKeys(m)
                        selectedKeyIdx--
                    }
                )
                GlassOutlineButton(
                    text = "→",
                    accent = GlassColors.Cyan,
                    enabled = selectedKeyIdx < keys.lastIndex,
                    height = 34.dp,
                    modifier = Modifier.weight(0.6f),
                    onClick = {
                        val m = keys.toMutableList()
                        val tmp = m[selectedKeyIdx + 1]
                        m[selectedKeyIdx + 1] = m[selectedKeyIdx]
                        m[selectedKeyIdx] = tmp
                        updateActiveKeys(m)
                        selectedKeyIdx++
                    }
                )
                GlassOutlineButton(
                    text = if (canDeleteSelected) "Удалить" else "Системная",
                    accent = GlassColors.Coral,
                    enabled = canDeleteSelected,
                    height = 34.dp,
                    modifier = Modifier.weight(1.2f),
                    onClick = {
                        val m = keys.toMutableList()
                        m.removeAt(selectedKeyIdx)
                        updateActiveKeys(m)
                        selectedKeyIdx = -1
                    }
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = newKeyInput,
                onValueChange = { s ->
                    if (s.toByteArray(Charsets.UTF_8).size <= 8) newKeyInput = s
                },
                label = { Text("Новая клавиша") },
                placeholder = { Text("Напр. tg(, ^2, ?") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            GlassOutlineButton(
                text = "+",
                accent = GlassColors.Emerald,
                enabled = newKeyInput.isNotEmpty() && keys.size < 64,
                height = 48.dp,
                modifier = Modifier.width(52.dp),
                onClick = {
                    val trimmed = ProtocolCodec.trimUtf8(newKeyInput, 8)
                    if (trimmed.isNotEmpty() && keys.size < 64) {
                        val tok = String(trimmed, Charsets.UTF_8)
                        val m = keys.toMutableList()
                        m.add(tok)
                        updateActiveKeys(m)
                        newKeyInput = ""
                        selectedKeyIdx = m.lastIndex
                    }
                }
            )
        }

        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassOutlineButton(
                text = "Сброс",
                accent = GlassColors.Coral,
                height = 38.dp,
                modifier = Modifier.weight(0.45f),
                onClick = {
                    draft = ProtocolCodec.KeyboardConfig(
                        mathSubjectIds = draft.mathSubjectIds
                    )
                    selectedKeyIdx = -1
                }
            )
            GlassOutlineButton(
                text = "Применить к плате",
                accent = GlassColors.Emerald,
                enabled = isBoardReady,
                height = 38.dp,
                modifier = Modifier.weight(1f),
                onClick = { onApplyConfig(ProtocolCodec.sanitizeKeyboardConfig(draft)) }
            )
        }
    }
}

private fun isProtectedToken(tok: String): Boolean {
    return tok == ProtocolCodec.KB_TOK_SWITCH || tok == ProtocolCodec.KB_TOK_CANCEL
}

private fun formatKeyLabel(tok: String, layoutTab: Int): String = when (tok) {
    ProtocolCodec.KB_TOK_SPACE -> "SPC"
    ProtocolCodec.KB_TOK_BS -> "<-"
    ProtocolCodec.KB_TOK_SWITCH -> if (layoutTab == 0) "123" else "АБВ"
    ProtocolCodec.KB_TOK_CANCEL -> "ESC"
    else -> tok
}
