package com.voiceaicheat.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voiceaicheat.app.ble.BleConnectionState
import com.voiceaicheat.app.ble.BleUiState
import com.voiceaicheat.app.data.AppSettings
import com.voiceaicheat.app.data.SettingsStore
import com.voiceaicheat.app.data.SubjectWithSubprompts
import com.voiceaicheat.app.protocol.ProtocolCodec
import com.voiceaicheat.app.ui.components.GlassCard
import com.voiceaicheat.app.ui.components.GlassChip
import com.voiceaicheat.app.ui.components.GlassOutlineButton
import com.voiceaicheat.app.ui.components.KeyboardEditorCard
import com.voiceaicheat.app.ui.components.OledUiCustomizer
import com.voiceaicheat.app.ui.theme.GlassColors
import kotlin.math.roundToInt

private enum class SettingsSection(val title: String) {
    HUB("Настройки"),
    AI("ИИ и ключи"),
    OLED_UI("Экран OLED"),
    KEYBOARD("Клавиатура OLED"),
    BOARD("Плата и звук")
}

@Composable
fun SettingsScreen(
    settings: AppSettings,
    bleState: BleUiState,
    uiLayout: ProtocolCodec.UiLayoutConfig,
    subjects: List<SubjectWithSubprompts>,
    keyboardConfig: ProtocolCodec.KeyboardConfig,
    onSaveSettings: (AppSettings) -> Unit,
    onApplyBoardConfig: (ProtocolCodec.DeviceConfig) -> Unit,
    onApplyUiLayout: (ProtocolCodec.UiLayoutConfig) -> Unit,
    onApplyKeyboardConfig: (ProtocolCodec.KeyboardConfig) -> Unit,
    onApplyCacheLimitKb: (Int) -> Unit
) {
    var section by remember { mutableStateOf(SettingsSection.HUB) }

    BackHandler(enabled = section != SettingsSection.HUB) {
        section = SettingsSection.HUB
    }

    var apiKey by remember { mutableStateOf(settings.apiKey) }
    var groqApiKey by remember { mutableStateOf(settings.groqApiKey) }
    var sttEngine by remember { mutableStateOf(settings.sttEngine) }
    var masterSystemPrompt by remember { mutableStateOf(settings.masterSystemPrompt) }
    var showKey by remember { mutableStateOf(false) }
    var primaryModel by remember { mutableStateOf(settings.primaryModel) }
    var fallbackModel by remember { mutableStateOf(settings.fallbackModel) }
    var sttModel by remember { mutableStateOf(settings.sttModel) }
    var thinkingLevel by remember { mutableStateOf(settings.thinkingLevel) }
    var queryMode by remember { mutableIntStateOf(settings.queryMode) }

    var recordMode by remember { mutableIntStateOf(bleState.config.recordMode) }
    var micSensitivity by remember { mutableIntStateOf(settings.micSensitivity) }
    var audioCodec by remember { mutableIntStateOf(settings.audioCodec) }
    var audioTxMode by remember { mutableIntStateOf(settings.audioTxMode) }
    var scrollLines by remember { mutableFloatStateOf(settings.scrollLines.toFloat().coerceIn(1f, 6f)) }
    var wordWrapMode by remember { mutableIntStateOf(settings.wordWrapMode) }
    var releaseDebounce by remember { mutableFloatStateOf(bleState.config.releaseDebounceMs.toFloat().coerceIn(10f, 150f)) }
    var contrast by remember { mutableFloatStateOf(bleState.config.oledContrast.toFloat().coerceIn(10f, 255f)) }
    var cacheLimitSlider by remember(settings.chatCacheLimitKb) { mutableFloatStateOf(settings.chatCacheLimitKb.toFloat()) }

    LaunchedEffect(bleState.configSynced, bleState.config) {
        if (bleState.configSynced) {
            recordMode = bleState.config.recordMode
            micSensitivity = bleState.config.micSensitivity
            audioCodec = bleState.config.audioCodec
            audioTxMode = bleState.config.audioTxMode
            scrollLines = bleState.config.scrollLines.toFloat().coerceIn(1f, 6f)
            wordWrapMode = bleState.config.wordWrapMode
            releaseDebounce = bleState.config.releaseDebounceMs.toFloat().coerceIn(10f, 150f)
            contrast = bleState.config.oledContrast.toFloat().coerceIn(10f, 255f)
            queryMode = bleState.config.queryMode
        }
    }

    val isReady = bleState.connectionState == BleConnectionState.READY

    fun currentSettingsSnapshot() = settings.copy(
        apiKey = apiKey,
        groqApiKey = groqApiKey,
        sttEngine = sttEngine,
        masterSystemPrompt = masterSystemPrompt,
        primaryModel = primaryModel,
        fallbackModel = fallbackModel,
        sttModel = sttModel,
        thinkingLevel = thinkingLevel,
        queryMode = queryMode,
        micSensitivity = micSensitivity,
        audioCodec = audioCodec,
        audioTxMode = audioTxMode,
        scrollLines = scrollLines.roundToInt().coerceIn(1, 6),
        wordWrapMode = wordWrapMode
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 12.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (section == SettingsSection.HUB) {
            Text(
                "Настройки",
                color = GlassColors.TextPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold
            )

            val shortModel = primaryModel.removePrefix("gemini-").take(14)
            val sttLabel = when (sttEngine) {
                SettingsStore.STT_ENGINE_GROQ_V3 -> "Groq v3"
                SettingsStore.STT_ENGINE_GROQ_TURBO -> "Groq Turbo"
                else -> "Gemini STT"
            }
            val qmLabel = when (queryMode) {
                1 -> "Проверка"
                2 -> "Авто 2с"
                else -> "Турбо"
            }
            val clkLabel = when (uiLayout.idleClockStyle) {
                0 -> "Без часов"
                2 -> "Часы сверху"
                else -> "Часы"
            }
            val bossLabel = if (uiLayout.bossMode == 1) "Маскировка" else "Чёрный экран"
            val navLabel = if (keyboardConfig.navMode == ProtocolCodec.KB_NAV_ROWS) "По рядам" else "Линейно"
            val rowSizeLabel = if (keyboardConfig.rowSize == ProtocolCodec.KB_ROW_SIZE_LARGE) "Крупный" else "Мелкий"
            val btnName: (Int) -> String = {
                when (it) {
                    ProtocolCodec.KB_BTN_UP -> "Вверх"
                    ProtocolCodec.KB_BTN_DOWN -> "Вниз"
                    else -> "Центр"
                }
            }
            val recLabel = if (recordMode == ProtocolCodec.RECORD_MODE_HOLD) "Зажатие" else "Нажатие"
            val codecLabel = if (audioCodec == ProtocolCodec.AUDIO_CODEC_IMA_ADPCM) "ADPCM" else "PCM 16-bit"
            val scrollVal = scrollLines.roundToInt().coerceIn(1, 6)
            val scrollSummary = if (scrollVal >= 6) "Стр." else "$scrollVal стр."

            SettingsHubRow(
                title = "ИИ и ключи",
                subtitle = "$shortModel · $sttLabel · $qmLabel",
                accent = GlassColors.Violet,
                onClick = { section = SettingsSection.AI }
            )
            SettingsHubRow(
                title = "Экран OLED",
                subtitle = "$clkLabel · Босс: $bossLabel",
                accent = GlassColors.Cyan,
                onClick = { section = SettingsSection.OLED_UI }
            )
            SettingsHubRow(
                title = "Клавиатура OLED",
                subtitle = "$navLabel · $rowSizeLabel · Ввод: ${btnName(keyboardConfig.btnSelect)}",
                accent = GlassColors.Emerald,
                onClick = { section = SettingsSection.KEYBOARD }
            )
            SettingsHubRow(
                title = "Плата и звук",
                subtitle = "$recLabel · $codecLabel · $scrollSummary",
                accent = GlassColors.Amber,
                onClick = { section = SettingsSection.BOARD }
            )
        } else {
            // Compact subscreen header with Back button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                GlassOutlineButton(
                    text = "← Назад",
                    accent = GlassColors.Cyan,
                    height = 34.dp,
                    onClick = { section = SettingsSection.HUB }
                )
                Text(
                    section.title,
                    color = GlassColors.TextPrimary,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            when (section) {
                SettingsSection.AI -> {
                    GlassCard(accentGlow = GlassColors.Violet) {
                        Text("API-ключи (локально)", color = GlassColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = apiKey,
                            onValueChange = { apiKey = it },
                            label = { Text("Gemini API Key") },
                            singleLine = true,
                            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = groqApiKey,
                            onValueChange = { groqApiKey = it },
                            label = { Text("Groq API Key (Whisper STT)") },
                            singleLine = true,
                            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))
                        GlassOutlineButton(
                            text = if (showKey) "Скрыть ключи" else "Показать ключи",
                            accent = GlassColors.Violet,
                            height = 34.dp,
                            onClick = { showKey = !showKey }
                        )
                        Spacer(Modifier.height(10.dp))
                        Text("STT движок", color = GlassColors.TextSecondary, fontSize = 12.sp)
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(
                                SettingsStore.STT_ENGINE_GROQ_V3 to "Groq v3",
                                SettingsStore.STT_ENGINE_GROQ_TURBO to "Groq Turbo",
                                SettingsStore.STT_ENGINE_GEMINI to "Gemini"
                            ).forEach { (id, label) ->
                                GlassChip(
                                    label = label,
                                    selected = sttEngine == id,
                                    accent = GlassColors.Cyan,
                                    onClick = { sttEngine = id }
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = primaryModel,
                            onValueChange = { primaryModel = it },
                            label = { Text("Primary Model ID") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            SettingsStore.MODEL_PRESETS.forEach { preset ->
                                GlassChip(
                                    label = preset,
                                    selected = primaryModel == preset,
                                    accent = GlassColors.Violet,
                                    onClick = { primaryModel = preset }
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = fallbackModel,
                            onValueChange = { fallbackModel = it },
                            label = { Text("Резервная модель (Fallback)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = sttModel,
                            onValueChange = { sttModel = it },
                            label = { Text("STT / Fast Model ID") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(10.dp))
                        Text("thinkingLevel", color = GlassColors.TextSecondary, fontSize = 12.sp)
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SettingsStore.THINKING_LEVELS.forEach { lvl ->
                                GlassChip(
                                    label = lvl.lowercase(),
                                    selected = thinkingLevel.equals(lvl, ignoreCase = true),
                                    accent = GlassColors.Cyan,
                                    onClick = { thinkingLevel = lvl }
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Text("Режим запроса", color = GlassColors.TextSecondary, fontSize = 12.sp)
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("Турбо", "Проверка", "Авто 2с").forEachIndexed { idx, label ->
                                GlassChip(
                                    label = label,
                                    selected = queryMode == idx,
                                    accent = GlassColors.Emerald,
                                    onClick = { queryMode = idx }
                                )
                            }
                        }
                    }

                    GlassCard(accentGlow = GlassColors.Emerald) {
                        Text("Главный системный промпт", color = GlassColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = masterSystemPrompt,
                            onValueChange = { masterSystemPrompt = it },
                            label = { Text("Master System Prompt") },
                            minLines = 5,
                            maxLines = 10,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GlassOutlineButton(
                                text = "Сбросить",
                                accent = GlassColors.Coral,
                                height = 38.dp,
                                modifier = Modifier.weight(0.55f),
                                onClick = { masterSystemPrompt = SettingsStore.DEFAULT_MASTER_SYSTEM_PROMPT }
                            )
                            GlassOutlineButton(
                                text = "Сохранить настройки",
                                accent = GlassColors.Emerald,
                                height = 38.dp,
                                modifier = Modifier.weight(1f),
                                onClick = { onSaveSettings(currentSettingsSnapshot()) }
                            )
                        }
                    }
                }

                SettingsSection.OLED_UI -> {
                    OledUiCustomizer(
                        layout = uiLayout,
                        isBoardReady = isReady,
                        batMv = bleState.batMv,
                        batPct = bleState.batPct,
                        rssiDbm = bleState.rssiDbm,
                        onApplyLayout = onApplyUiLayout
                    )
                }

                SettingsSection.KEYBOARD -> {
                    KeyboardEditorCard(
                        subjects = subjects,
                        config = keyboardConfig,
                        isBoardReady = isReady,
                        onApplyConfig = onApplyKeyboardConfig
                    )
                }

                SettingsSection.BOARD -> {
                    GlassCard(accentGlow = GlassColors.Cyan) {
                        Text("Плата ESP32-S3 (NVS)", color = GlassColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GlassChip(
                                label = "Нажатие (Toggle)",
                                selected = recordMode == ProtocolCodec.RECORD_MODE_TOGGLE,
                                accent = GlassColors.Cyan,
                                onClick = { recordMode = ProtocolCodec.RECORD_MODE_TOGGLE },
                                modifier = Modifier.weight(1f)
                            )
                            GlassChip(
                                label = "Зажатие (Hold)",
                                selected = recordMode == ProtocolCodec.RECORD_MODE_HOLD,
                                accent = GlassColors.Cyan,
                                onClick = { recordMode = ProtocolCodec.RECORD_MODE_HOLD },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Text("Чувствительность микрофона", color = GlassColors.TextSecondary, fontSize = 12.sp)
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GlassChip(
                                label = "Шёпот",
                                selected = micSensitivity == ProtocolCodec.MIC_SENS_WHISPER,
                                accent = GlassColors.Emerald,
                                onClick = { micSensitivity = ProtocolCodec.MIC_SENS_WHISPER },
                                modifier = Modifier.weight(1f)
                            )
                            GlassChip(
                                label = "Обычный",
                                selected = micSensitivity == ProtocolCodec.MIC_SENS_NORMAL,
                                accent = GlassColors.Emerald,
                                onClick = { micSensitivity = ProtocolCodec.MIC_SENS_NORMAL },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Text("Аудиокодек (BLE)", color = GlassColors.TextSecondary, fontSize = 12.sp)
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GlassChip(
                                label = "PCM 16-bit",
                                selected = audioCodec == ProtocolCodec.AUDIO_CODEC_RAW_PCM_16,
                                accent = GlassColors.Cyan,
                                onClick = { audioCodec = ProtocolCodec.AUDIO_CODEC_RAW_PCM_16 },
                                modifier = Modifier.weight(1f)
                            )
                            GlassChip(
                                label = "ADPCM 4-bit",
                                selected = audioCodec == ProtocolCodec.AUDIO_CODEC_IMA_ADPCM,
                                accent = GlassColors.Cyan,
                                onClick = { audioCodec = ProtocolCodec.AUDIO_CODEC_IMA_ADPCM },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Text("Передача аудио", color = GlassColors.TextSecondary, fontSize = 12.sp)
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GlassChip(
                                label = "После записи",
                                selected = audioTxMode == ProtocolCodec.AUDIO_TX_AFTER_STOP,
                                accent = GlassColors.Emerald,
                                onClick = { audioTxMode = ProtocolCodec.AUDIO_TX_AFTER_STOP },
                                modifier = Modifier.weight(1f)
                            )
                            GlassChip(
                                label = "Живой стрим",
                                selected = audioTxMode == ProtocolCodec.AUDIO_TX_LIVE_STREAM,
                                accent = GlassColors.Emerald,
                                onClick = { audioTxMode = ProtocolCodec.AUDIO_TX_LIVE_STREAM },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Text("releaseDebounceMs: ${releaseDebounce.roundToInt()} мс", color = GlassColors.TextSecondary, fontSize = 12.sp)
                        Slider(
                            value = releaseDebounce,
                            onValueChange = { releaseDebounce = it },
                            valueRange = 10f..150f,
                            colors = SliderDefaults.colors(thumbColor = GlassColors.Cyan, activeTrackColor = GlassColors.Cyan)
                        )
                        Text("Яркость OLED: ${contrast.roundToInt()}", color = GlassColors.TextSecondary, fontSize = 12.sp)
                        Slider(
                            value = contrast,
                            onValueChange = { contrast = it },
                            valueRange = 10f..255f,
                            colors = SliderDefaults.colors(thumbColor = GlassColors.Violet, activeTrackColor = GlassColors.Violet)
                        )
                        val scrollVal = scrollLines.roundToInt().coerceIn(1, 6)
                        val scrollLabel = if (scrollVal >= 6) "Страница" else "$scrollVal стр."
                        Text("Прокрутка за клик: $scrollLabel", color = GlassColors.TextSecondary, fontSize = 12.sp)
                        Slider(
                            value = scrollLines,
                            onValueChange = { scrollLines = it },
                            valueRange = 1f..6f,
                            steps = 4,
                            colors = SliderDefaults.colors(thumbColor = GlassColors.Emerald, activeTrackColor = GlassColors.Emerald)
                        )
                        Spacer(Modifier.height(8.dp))
                        Text("Перенос слов", color = GlassColors.TextSecondary, fontSize = 12.sp)
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GlassChip(
                                label = "Без разрыва",
                                selected = wordWrapMode == ProtocolCodec.WORD_WRAP_BY_WORD,
                                accent = GlassColors.Violet,
                                onClick = { wordWrapMode = ProtocolCodec.WORD_WRAP_BY_WORD },
                                modifier = Modifier.weight(1f)
                            )
                            GlassChip(
                                label = "Компактно",
                                selected = wordWrapMode == ProtocolCodec.WORD_WRAP_COMPACT_BREAK,
                                accent = GlassColors.Violet,
                                onClick = { wordWrapMode = ProtocolCodec.WORD_WRAP_COMPACT_BREAK },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        GlassOutlineButton(
                            text = "Применить к плате",
                            accent = GlassColors.Cyan,
                            enabled = isReady,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                val cfg = bleState.config.copy(
                                    recordMode = recordMode,
                                    releaseDebounceMs = releaseDebounce.roundToInt(),
                                    oledContrast = contrast.roundToInt(),
                                    queryMode = queryMode,
                                    micSensitivity = micSensitivity,
                                    audioCodec = audioCodec,
                                    audioTxMode = audioTxMode,
                                    scrollLines = scrollLines.roundToInt().coerceIn(1, 6),
                                    wordWrapMode = wordWrapMode
                                )
                                onApplyBoardConfig(cfg)
                            }
                        )
                    }

                    val snappedKb = ((cacheLimitSlider / 64f).roundToInt() * 64)
                        .coerceIn(ProtocolCodec.CACHE_LIMIT_MIN_KB, ProtocolCodec.CACHE_LIMIT_MAX_KB)
                    GlassCard(accentGlow = GlassColors.Amber) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Лимит кэша чатов (LittleFS)", color = GlassColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text("$snappedKb КБ", color = GlassColors.Amber, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                        Slider(
                            value = cacheLimitSlider,
                            onValueChange = { cacheLimitSlider = it },
                            valueRange = 64f..2048f,
                            steps = 30,
                            colors = SliderDefaults.colors(thumbColor = GlassColors.Amber, activeTrackColor = GlassColors.Amber)
                        )
                        GlassOutlineButton(
                            text = "Применить лимит",
                            accent = GlassColors.Amber,
                            enabled = isReady || snappedKb != settings.chatCacheLimitKb,
                            height = 36.dp,
                            onClick = { onApplyCacheLimitKb(snappedKb) }
                        )
                    }
                }

                SettingsSection.HUB -> Unit
            }
        }
    }
}

@Composable
private fun SettingsHubRow(
    title: String,
    subtitle: String,
    accent: Color,
    onClick: () -> Unit
) {
    GlassCard(
        accentGlow = accent,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    title,
                    color = GlassColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    subtitle,
                    color = GlassColors.TextSecondary,
                    fontSize = 12.sp
                )
            }
            Text(
                "›",
                color = accent,
                fontSize = 24.sp,
                fontWeight = FontWeight.Light,
                modifier = Modifier.padding(start = 12.dp)
            )
        }
    }
}
