package com.voiceaicheat.app.ui.screens

import android.graphics.Bitmap
import android.media.MediaPlayer
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.voiceaicheat.app.ble.BleConnectionState
import com.voiceaicheat.app.ble.BleUiState
import com.voiceaicheat.app.data.SubjectWithSubprompts
import com.voiceaicheat.app.protocol.ProtocolCodec
import com.voiceaicheat.app.ui.components.GlassCard
import com.voiceaicheat.app.ui.components.GlassChip
import com.voiceaicheat.app.ui.components.GlassOutlineButton
import com.voiceaicheat.app.ui.theme.GlassColors

sealed class HybridFeedItem {
    data class TextBlock(val text: String) : HybridFeedItem()
    data class BitmapBlock(val bitmap: Bitmap, val label: String, val rleBytes: Int) : HybridFeedItem()
}

@Composable
fun HomeScreen(
    bleState: BleUiState,
    permissionsGranted: Boolean,
    subjects: List<SubjectWithSubprompts>,
    activeSubjectId: Int,
    activeSubpromptId: Int,
    queryStatus: String,
    modelBadge: String,
    lastQuestion: String,
    awaitingConfirm: Boolean,
    feedItems: List<HybridFeedItem>,
    onConfirmPendingQuery: () -> Unit,
    onRequestPermissions: () -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onResetCounters: () -> Unit,
    onSelectContext: (subjectId: Int, subpromptId: Int) -> Unit,
    onSendTextQuestion: (String) -> Unit
) {
    var quickQuestion by remember { mutableStateOf("") }
    var isPlaying by remember { mutableStateOf(false) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            player?.release()
            player = null
        }
    }

    val isConnected = bleState.connectionState == BleConnectionState.READY
    val isActive = bleState.connectionState != BleConnectionState.IDLE
    val activeSubject = subjects.firstOrNull { it.subject.id == activeSubjectId } ?: subjects.firstOrNull()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 12.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            "Voice AI Cheat",
            color = GlassColors.TextPrimary,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold
        )

        if (!permissionsGranted) {
            GlassCard(accentGlow = GlassColors.Coral) {
                Text("Требуются разрешения", color = GlassColors.Coral, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Разрешите Bluetooth, уведомления и микрофон для полной работы.",
                    color = GlassColors.TextSecondary,
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.height(10.dp))
                GlassOutlineButton(text = "Выдать разрешения", accent = GlassColors.Coral, onClick = onRequestPermissions)
            }
        }

        // 1) Compact BLE status glass card
        GlassCard(accentGlow = if (isConnected) GlassColors.Emerald else GlassColors.Cyan) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    if (isConnected) "● Подключено" else bleState.statusText,
                    color = if (isConnected) GlassColors.Emerald else GlassColors.TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp
                )
                Text(
                    "MTU ${bleState.mtu} · ${bleState.txPhy}M",
                    color = GlassColors.TextSecondary,
                    fontSize = 12.sp
                )
            }
            Spacer(Modifier.height(6.dp))
            val batInfo = if (!isConnected) ""
                else if (bleState.batPct == 255 || bleState.batMv == 0) "   ·   АКБ: USB"
                else "   ·   АКБ: ${"%.2f".format(bleState.batMv / 1000f)}V (${bleState.batPct}%)"
            Text(
                "RSSI: ${bleState.rssiDbm?.let { "$it дБм" } ?: "—"}   ·   Пакеты: ${bleState.rxPackets}   ·   SEQ: ${bleState.seqGaps} (dup:${bleState.seqDupes})   ·   CRC: ${bleState.crcErrors}$batInfo",
                color = GlassColors.TextSecondary,
                fontSize = 12.sp
            )
            if (queryStatus.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(queryStatus, color = GlassColors.Cyan, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassOutlineButton(
                    text = if (isActive) "Отключить" else "Подключить",
                    accent = if (isActive) GlassColors.Coral else GlassColors.Emerald,
                    enabled = permissionsGranted,
                    onClick = { if (isActive) onDisconnect() else onConnect() },
                    modifier = Modifier.weight(1f)
                )
                GlassOutlineButton(
                    text = "Сброс",
                    accent = GlassColors.Cyan,
                    onClick = onResetCounters
                )
            }
        }

        // 2) Active Subject / Subprompt selector
        GlassCard(accentGlow = GlassColors.Violet) {
            Text("Контекст ИИ", color = GlassColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                subjects.forEach { item ->
                    GlassChip(
                        label = item.subject.name,
                        selected = item.subject.id == activeSubject?.subject?.id,
                        accent = GlassColors.Violet,
                        onClick = { onSelectContext(item.subject.id, ProtocolCodec.ID_NONE) }
                    )
                }
            }
            if (activeSubject != null && activeSubject.subprompts.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GlassChip(
                        label = "Общий",
                        selected = activeSubpromptId == ProtocolCodec.ID_NONE,
                        accent = GlassColors.Cyan,
                        onClick = { onSelectContext(activeSubject.subject.id, ProtocolCodec.ID_NONE) }
                    )
                    activeSubject.subprompts.forEach { sp ->
                        GlassChip(
                            label = sp.name,
                            selected = sp.id == activeSubpromptId,
                            accent = GlassColors.Cyan,
                            onClick = { onSelectContext(activeSubject.subject.id, sp.id) }
                        )
                    }
                }
            }
        }

        // 3) Hybrid OLED Feed preview (text + 2x crisp 1-bit formulas/plots)
        GlassCard(contentPadding = PaddingValues(16.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Лента ответа", color = GlassColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                if (modelBadge.isNotBlank()) {
                    Text(
                        modelBadge,
                        color = GlassColors.Emerald,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            val rmsInfo = bleState.lastRecordedRms?.let { " · RMS ${it.toInt()}" }.orEmpty()
            Text(
                if (bleState.isRecording) "REC ${bleState.recChunks} ч."
                else "Последнее аудио: ${"%.1f".format(bleState.recDurationMs / 1000.0)} с$rmsInfo",
                color = if (bleState.isRecording) GlassColors.Coral else GlassColors.TextMuted,
                fontSize = 11.sp
            )
            Spacer(Modifier.height(8.dp))

            if (lastQuestion.isNotBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "Вопрос: $lastQuestion",
                        color = GlassColors.Cyan,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f)
                    )
                    if (awaitingConfirm) {
                        GlassOutlineButton(
                            text = "Отпр. в ИИ",
                            accent = GlassColors.Emerald,
                            height = 32.dp,
                            onClick = onConfirmPendingQuery
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
            }

            if (feedItems.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
            } else {
                Text(
                    "Нажмите OK на устройстве или введите вопрос ниже.",
                    color = GlassColors.TextMuted,
                    fontSize = 13.sp
                )
            }

            Spacer(Modifier.height(10.dp))
            GlassOutlineButton(
                text = if (isPlaying) "Воспроизводится..." else "Прослушать запись",
                accent = GlassColors.Violet,
                enabled = !bleState.isRecording && bleState.lastWavPath != null,
                onClick = {
                    val path = bleState.lastWavPath ?: return@GlassOutlineButton
                    player?.release()
                    player = MediaPlayer().apply {
                        setDataSource(path)
                        setOnCompletionListener {
                            isPlaying = false
                            it.release()
                            player = null
                        }
                        prepare()
                        start()
                    }
                    isPlaying = true
                },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = quickQuestion,
                onValueChange = { quickQuestion = it },
                placeholder = { Text("Быстрый вопрос в Gemini + OLED...", color = GlassColors.TextMuted) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = GlassColors.Cyan,
                    unfocusedBorderColor = GlassColors.HighlightMid,
                    focusedTextColor = GlassColors.TextPrimary,
                    unfocusedTextColor = GlassColors.TextPrimary
                )
            )
            Spacer(Modifier.height(8.dp))
            GlassOutlineButton(
                text = "Отправить вопрос",
                accent = GlassColors.Cyan,
                enabled = quickQuestion.isNotBlank(),
                onClick = {
                    val q = quickQuestion.trim()
                    quickQuestion = ""
                    onSendTextQuestion(q)
                },
                modifier = Modifier.fillMaxWidth()
            )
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
