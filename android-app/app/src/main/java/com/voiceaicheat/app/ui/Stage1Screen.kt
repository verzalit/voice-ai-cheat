package com.voiceaicheat.app.ui

import android.media.MediaPlayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.voiceaicheat.app.ble.BleConnectionState
import com.voiceaicheat.app.ble.BleUiState
import com.voiceaicheat.app.protocol.ProtocolCodec
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Stage1Screen(
    state: BleUiState,
    permissionsGranted: Boolean,
    onRequestPermissions: () -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onResetCounters: () -> Unit,
    onApplyConfig: (ProtocolCodec.DeviceConfig) -> Unit,
    onSendText: (String) -> Unit
) {
    var selectedMode by remember { mutableIntStateOf(ProtocolCodec.RECORD_MODE_TOGGLE) }
    var releaseDebounce by remember { mutableFloatStateOf(90f) }
    var oledText by remember { mutableStateOf("Привет! Тест OLED 128x64") }
    var isPlaying by remember { mutableStateOf(false) }
    var mediaPlayer by remember { mutableStateOf<MediaPlayer?>(null) }

    LaunchedEffect(state.configSynced, state.config) {
        if (state.configSynced) {
            selectedMode = state.config.recordMode
            releaseDebounce = state.config.releaseDebounceMs.toFloat().coerceIn(40f, 200f)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            mediaPlayer?.release()
            mediaPlayer = null
        }
    }

    val isReady = state.connectionState == BleConnectionState.READY
    val isActive = state.connectionState != BleConnectionState.IDLE

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Voice AI Cheat — Stage 1") }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!permissionsGranted) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            "Нужны разрешения BLE и уведомлений",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Для фонового соединения с VoiceAI-Cheat разрешите BLUETOOTH_SCAN, BLUETOOTH_CONNECT и уведомления.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Spacer(Modifier.height(10.dp))
                        Button(onClick = onRequestPermissions) {
                            Text("Выдать разрешения")
                        }
                    }
                }
            }

            // 1) Connection diagnostics card
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("1. Подключение BLE 5.0", style = MaterialTheme.typography.titleMedium)
                    Text("Статус: ${state.statusText}")
                    Text(
                        "RSSI: ${state.rssiDbm?.let { "$it дБм" } ?: "—"}   |   MTU: ${state.mtu}   |   PHY: ${state.txPhy}M/${state.rxPhy}M"
                    )
                    Text(
                        "Пакеты: ${state.rxPackets}   |   SEQ пропуски: ${state.seqGaps}   |   CRC ошибки: ${state.crcErrors}"
                    )
                    if (state.uptimeSeconds > 0) {
                        Text(
                            "ESP32 аптайм: ${state.uptimeSeconds}с   |   PSRAM своб.: ${state.psramFreeKb} КБ",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = if (isActive) onDisconnect else onConnect,
                            enabled = permissionsGranted
                        ) {
                            Text(if (isActive) "Отключиться" else "Подключить")
                        }
                        OutlinedButton(onClick = onResetCounters) {
                            Text("Сброс счётчиков")
                        }
                    }
                }
            }

            // 2) Device config card
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("2. Настройки платы (NVS)", style = MaterialTheme.typography.titleMedium)
                    val modes = listOf("Нажатие (Toggle)", "Зажатие (Hold)")
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        modes.forEachIndexed { idx, label ->
                            SegmentedButton(
                                selected = selectedMode == idx,
                                onClick = { selectedMode = idx },
                                shape = SegmentedButtonDefaults.itemShape(idx, modes.size)
                            ) {
                                Text(label, maxLines = 1)
                            }
                        }
                    }
                    Text("releaseDebounceMs: ${releaseDebounce.roundToInt()} мс")
                    Slider(
                        value = releaseDebounce,
                        onValueChange = { releaseDebounce = it },
                        valueRange = 40f..200f
                    )
                    Button(
                        enabled = isReady,
                        onClick = {
                            onApplyConfig(
                                state.config.copy(
                                    recordMode = selectedMode,
                                    releaseDebounceMs = releaseDebounce.roundToInt()
                                )
                            )
                        }
                    ) {
                        Text("Применить")
                    }
                    if (state.configSynced) {
                        Text(
                            "Сохранено на плате: mode=${if (state.config.recordMode == 1) "HOLD" else "TOGGLE"}, rel=${state.config.releaseDebounceMs}мс",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            // 3) Audio stream card
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("3. Аудиопоток IMA-ADPCM", style = MaterialTheme.typography.titleMedium)
                    val recStatus = when {
                        state.isRecording -> "ЗАПИСЬ ИДЁТ..."
                        state.recCancelled -> "Отменено (кнопка DOWN)"
                        state.lastWavPath != null -> "Готово к прослушиванию"
                        else -> "Ожидание записи (кнопка OK)"
                    }
                    Text("Статус: $recStatus", fontWeight = FontWeight.Medium)
                    val sizeKb = state.recCompressedBytes / 1024.0
                    Text(
                        "Длительность: ${"%.1f".format(state.recDurationMs / 1000.0)} с   |   ADPCM: ${"%.1f".format(sizeKb)} КБ"
                    )
                    Text("Чанков: ${state.recChunks}   |   Потери (drop): ${state.recDroppedChunks}")
                    if (state.lastWavSizeBytes > 0) {
                        Text(
                            "WAV: ${"%.1f".format(state.lastWavSizeBytes / 1024.0)} КБ (${state.recSampleRate} Гц mono)",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Button(
                        enabled = !state.isRecording && state.lastWavPath != null,
                        onClick = {
                            val path = state.lastWavPath ?: return@Button
                            mediaPlayer?.release()
                            mediaPlayer = MediaPlayer().apply {
                                setDataSource(path)
                                setOnCompletionListener {
                                    isPlaying = false
                                    it.release()
                                    mediaPlayer = null
                                }
                                prepare()
                                start()
                            }
                            isPlaying = true
                        }
                    ) {
                        Text(if (isPlaying) "Воспроизводится..." else "Прослушать последнюю запись")
                    }
                }
            }

            // 4) OLED text test card
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("4. Проверка экрана OLED (UTF-8)", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(
                        value = oledText,
                        onValueChange = { oledText = it },
                        label = { Text("Текст (рус/англ)") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = isReady,
                            onClick = { onSendText(oledText) }
                        ) {
                            Text("Отправить на OLED")
                        }
                        OutlinedButton(
                            enabled = isReady,
                            onClick = { onSendText("") }
                        ) {
                            Text("Сбросить")
                        }
                    }
                }
            }

            if (state.lastLog.isNotEmpty()) {
                Text(
                    "Лог: ${state.lastLog}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
