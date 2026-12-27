package com.voiceaicheat.app

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.voiceaicheat.app.audio.ImaAdpcmDecoder
import com.voiceaicheat.app.audio.PhoneMicRecorder
import com.voiceaicheat.app.ble.BleDeviceEvent
import com.voiceaicheat.app.ble.BleForegroundService
import com.voiceaicheat.app.ble.BleUiState
import com.voiceaicheat.app.data.AppDatabase
import com.voiceaicheat.app.data.AppSettings
import com.voiceaicheat.app.data.SettingsStore
import com.voiceaicheat.app.data.SubjectEntity
import com.voiceaicheat.app.data.SubjectWithSubprompts
import com.voiceaicheat.app.data.SubpromptEntity
import com.voiceaicheat.app.gemini.GeminiStreamingClient
import com.voiceaicheat.app.gemini.GroqWhisperClient
import com.voiceaicheat.app.protocol.ProtocolCodec
import com.voiceaicheat.app.render.HybridStreamDispatcher
import com.voiceaicheat.app.render.RenderFonts
import com.voiceaicheat.app.ui.components.AmoledGlassBackdrop
import com.voiceaicheat.app.ui.components.FloatingGlassNavBar
import com.voiceaicheat.app.ui.components.GlassNavItem
import com.voiceaicheat.app.ui.screens.HomeScreen
import com.voiceaicheat.app.ui.screens.HybridFeedItem
import com.voiceaicheat.app.ui.screens.SettingsScreen
import com.voiceaicheat.app.ui.screens.SubjectsScreen
import com.voiceaicheat.app.ui.theme.VoiceAiGlassTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val bleServiceState = mutableStateOf<BleForegroundService?>(null)
    private var serviceBound = false
    private val fallbackState = MutableStateFlow(BleUiState())
    private val permissionsGranted = mutableStateOf(false)

    private lateinit var settingsStore: SettingsStore
    private lateinit var db: AppDatabase
    private val gemini = GeminiStreamingClient()
    private val groq = GroqWhisperClient()
    private val phoneMic = PhoneMicRecorder()

    private var appSettings by mutableStateOf(AppSettings())
    private val subjectsFlow = MutableStateFlow<List<SubjectWithSubprompts>>(emptyList())
    private var queryStatus by mutableStateOf("")
    private var lastTtftMs by mutableStateOf<Long?>(null)
    private var lastModelUsed by mutableStateOf("")
    private var lastQuestion by mutableStateOf("")
    private var awaitingConfirm by mutableStateOf(false)
    private var feedItems by mutableStateOf<List<HybridFeedItem>>(emptyList())
    private var dictatingSubjectId by mutableStateOf<Int?>(null)
    private var currentTab by mutableIntStateOf(0)

    private var eventCollectorJob: Job? = null
    private var activeQueryJob: Job? = null
    private var activeRecordingSessionId = 0L
    private var pendingPreviewSessionId = 0L
    private var pendingPreviewWav: ByteArray? = null
    private var pendingPreviewText: String? = null
    private var answerSeq = 1L

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val svc = (binder as? BleForegroundService.LocalBinder)?.getService()
            bleServiceState.value = svc
            serviceBound = (svc != null)
            eventCollectorJob?.cancel()
            if (svc != null) {
                eventCollectorJob = lifecycleScope.launch {
                    svc.events.collect { ev -> handleDeviceEvent(ev) }
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            eventCollectorJob?.cancel()
            bleServiceState.value = null
            serviceBound = false
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        val ok = hasRequiredPermissions()
        permissionsGranted.value = ok
        if (ok) startAndBindBleService()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        RenderFonts.init(this)

        settingsStore = SettingsStore(this)
        appSettings = settingsStore.load()
        db = AppDatabase.getInstance(this)

        lifecycleScope.launch {
            db.seedDefaultsIfEmpty()
            db.contextDao().observeAll().collect { list ->
                subjectsFlow.value = list
                // Ensure active subject ID points to a valid record
                if (list.isNotEmpty() && list.none { it.subject.id == appSettings.activeSubjectId }) {
                    appSettings = appSettings.copy(
                        activeSubjectId = list.first().subject.id,
                        activeSubpromptId = ProtocolCodec.ID_NONE
                    )
                    settingsStore.save(appSettings)
                }
                syncContextToEsp32()
            }
        }

        permissionsGranted.value = hasRequiredPermissions()
        if (permissionsGranted.value) {
            startAndBindBleService()
        }

        val navItems = listOf(
            GlassNavItem("Главная", Icons.Rounded.Home),
            GlassNavItem("Предметы", Icons.AutoMirrored.Rounded.List),
            GlassNavItem("Настройки", Icons.Rounded.Settings)
        )

        setContent {
            val activeService = bleServiceState.value
            val bleState by (activeService?.uiState ?: fallbackState).collectAsState()
            val subjects by subjectsFlow.collectAsState()

            VoiceAiGlassTheme {
                AmoledGlassBackdrop {
                    Box(modifier = Modifier.fillMaxSize()) {
                        when (currentTab) {
                            0 -> HomeScreen(
                                bleState = bleState,
                                permissionsGranted = permissionsGranted.value,
                                subjects = subjects,
                                activeSubjectId = appSettings.activeSubjectId,
                                activeSubpromptId = appSettings.activeSubpromptId,
                                queryStatus = queryStatus,
                                modelBadge = formatModelBadge(lastModelUsed, lastTtftMs),
                                lastQuestion = lastQuestion,
                                awaitingConfirm = awaitingConfirm,
                                feedItems = feedItems,
                                onConfirmPendingQuery = {
                                    val txt = pendingPreviewText
                                    pendingPreviewSessionId = 0L
                                    pendingPreviewWav = null
                                    pendingPreviewText = null
                                    awaitingConfirm = false
                                    if (!txt.isNullOrBlank()) {
                                        // Send verified text only (same behavior as ESP32 OK button)
                                        runStreamQuery(questionText = txt, wavBytes = null)
                                    }
                                },
                                onRequestPermissions = { requestRequiredPermissions() },
                                onConnect = {
                                    if (!serviceBound) startAndBindBleService()
                                    bleServiceState.value?.startConnection()
                                },
                                onDisconnect = { bleServiceState.value?.stopConnection() },
                                onResetCounters = { bleServiceState.value?.resetCounters() },
                                onSelectContext = { sId, spId ->
                                    appSettings = appSettings.copy(activeSubjectId = sId, activeSubpromptId = spId)
                                    settingsStore.save(appSettings)
                                    bleServiceState.value?.sendContextSelect(sId, spId)
                                },
                                onSendTextQuestion = { q -> runStreamQuery(questionText = q, wavBytes = null) }
                            )

                            1 -> SubjectsScreen(
                                subjects = subjects,
                                dictatingSubjectId = dictatingSubjectId,
                                onSaveSubject = { entity ->
                                    lifecycleScope.launch {
                                        if (entity.id == 0) db.contextDao().insertSubject(entity)
                                        else db.contextDao().updateSubject(entity)
                                    }
                                },
                                onDeleteSubject = { entity ->
                                    lifecycleScope.launch { db.contextDao().deleteSubject(entity) }
                                },
                                onSaveSubprompt = { sp ->
                                    lifecycleScope.launch {
                                        if (sp.id == 0) db.contextDao().insertSubprompt(sp)
                                        else db.contextDao().updateSubprompt(sp)
                                    }
                                },
                                onDeleteSubprompt = { sp ->
                                    lifecycleScope.launch { db.contextDao().deleteSubprompt(sp) }
                                },
                                onToggleDictateSubprompt = { sId, sName -> togglePhoneDictateSubprompt(sId, sName) }
                            )

                            else -> SettingsScreen(
                                settings = appSettings,
                                bleState = bleState,
                                onSaveSettings = { updated ->
                                    appSettings = updated
                                    settingsStore.save(updated)
                                    // Auto-sync shared config fields to ESP32 whenever connected
                                    val svc = bleServiceState.value
                                    val st = svc?.uiState?.value
                                    if (svc != null && st?.connectionState == com.voiceaicheat.app.ble.BleConnectionState.READY) {
                                        svc.sendConfigSet(
                                            st.config.copy(
                                                queryMode = updated.queryMode,
                                                micSensitivity = updated.micSensitivity,
                                                audioCodec = updated.audioCodec,
                                                audioTxMode = updated.audioTxMode,
                                                scrollLines = updated.scrollLines
                                            )
                                        )
                                        queryStatus = "Настройки сохранены и отправлены на плату"
                                    } else {
                                        queryStatus = "Настройки сохранены"
                                    }
                                },
                                onApplyBoardConfig = { cfg ->
                                    appSettings = appSettings.copy(
                                        queryMode = cfg.queryMode,
                                        micSensitivity = cfg.micSensitivity,
                                        audioCodec = cfg.audioCodec,
                                        audioTxMode = cfg.audioTxMode,
                                        scrollLines = cfg.scrollLines
                                    )
                                    settingsStore.save(appSettings)
                                    bleServiceState.value?.sendConfigSet(cfg)
                                    queryStatus = "Конфиг отправлен на плату"
                                }
                            )
                        }

                        FloatingGlassNavBar(
                            items = navItems,
                            selectedIndex = currentTab,
                            onSelect = { currentTab = it },
                            modifier = Modifier.align(Alignment.BottomCenter)
                        )
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        eventCollectorJob?.cancel()
        if (serviceBound) {
            unbindService(serviceConnection)
            serviceBound = false
        }
        super.onDestroy()
    }

    private fun handleDeviceEvent(ev: BleDeviceEvent) {
        when (ev) {
            BleDeviceEvent.Ready -> syncContextToEsp32()

            is BleDeviceEvent.ConfigSynced -> {
                // Keep appSettings strictly synced with ESP32 NVS (prevents OLED VERIFY vs Android TURBO desync!)
                val cfg = ev.config
                if (appSettings.queryMode != cfg.queryMode ||
                    appSettings.micSensitivity != cfg.micSensitivity ||
                    appSettings.audioCodec != cfg.audioCodec ||
                    appSettings.audioTxMode != cfg.audioTxMode ||
                    appSettings.scrollLines != cfg.scrollLines
                ) {
                    appSettings = appSettings.copy(
                        queryMode = cfg.queryMode,
                        micSensitivity = cfg.micSensitivity,
                        audioCodec = cfg.audioCodec,
                        audioTxMode = cfg.audioTxMode,
                        scrollLines = cfg.scrollLines
                    )
                    settingsStore.save(appSettings)
                }
            }

            is BleDeviceEvent.AudioStarted -> {
                activeRecordingSessionId = ev.sessionId
                activeQueryJob?.cancel()
                activeQueryJob = null
                pendingPreviewSessionId = 0L
                pendingPreviewWav = null
                pendingPreviewText = null
                awaitingConfirm = false
            }

            is BleDeviceEvent.ContextSelected -> {
                appSettings = appSettings.copy(activeSubjectId = ev.subjectId, activeSubpromptId = ev.subpromptId)
                settingsStore.save(appSettings)
            }

            BleDeviceEvent.AudioCancelled -> {
                activeQueryJob?.cancel()
                activeQueryJob = null
                pendingPreviewSessionId = 0L
                pendingPreviewWav = null
                pendingPreviewText = null
                awaitingConfirm = false
                queryStatus = "Запрос отменён (DOWN)"
            }

            is BleDeviceEvent.PromptConfirmed -> {
                val text = pendingPreviewText
                pendingPreviewSessionId = 0L
                pendingPreviewWav = null
                pendingPreviewText = null
                awaitingConfirm = false
                if (ev.confirmed && !text.isNullOrBlank()) {
                    runStreamQuery(questionText = text, wavBytes = null)
                } else {
                    queryStatus = "Отправка отменена"
                }
            }

            is BleDeviceEvent.AudioRecorded -> {
                activeRecordingSessionId = ev.sessionId
                activeQueryJob?.cancel()
                activeQueryJob = null

                val isWhisper = (appSettings.micSensitivity == ProtocolCodec.MIC_SENS_WHISPER)
                val minDurMs = if (isWhisper) 350L else 400L
                val tooQuiet = if (isWhisper) {
                    ev.stats.peak98 < 180 && ev.stats.rms < 28.0
                } else {
                    ev.stats.peak98 < 380 && ev.stats.rms < 65.0
                }
                if (ev.stats.durationMs < minDurMs || tooQuiet) {
                    val msg = "Тишина / Не расслышал"
                    queryStatus = "$msg (${ev.stats.durationMs}мс, RMS=${ev.stats.rms.toInt()}, P98=${ev.stats.peak98})"
                    feedItems = emptyList()
                    bleServiceState.value?.sendDisplayText(msg)
                    return
                }

                // Offline single-gain normalization (zero AGC pumping/dropouts)
                val normSamples = ImaAdpcmDecoder.normalizePcm(ev.rawSamples, ev.stats.peak98, isWhisper)
                val normWav = ImaAdpcmDecoder.pcmToWav(normSamples, ev.sampleRate)
                try {
                    java.io.File(cacheDir, "last_recording.wav").writeBytes(normWav)
                } catch (_: Exception) {
                }

                if (ev.asSubpromptSubjectId != null) {
                    val subjectName = subjectsFlow.value
                        .firstOrNull { it.subject.id == ev.asSubpromptSubjectId }?.subject?.name
                    generateSubpromptFromWav(ev.asSubpromptSubjectId, subjectName, normWav)
                } else {
                    val modeNow = bleServiceState.value?.uiState?.value?.let {
                        if (it.configSynced) it.config.queryMode else appSettings.queryMode
                    } ?: appSettings.queryMode
                    when (modeNow) {
                        ProtocolCodec.QUERY_MODE_VERIFY -> runVerifyMode(ev.sessionId, normWav, autoSendSec = 0)
                        ProtocolCodec.QUERY_MODE_VERIFY_AUTO_2S -> runVerifyMode(ev.sessionId, normWav, autoSendSec = 2)
                        else -> runTurboVoiceQuery(ev.sessionId, normWav)
                    }
                }
            }
        }
    }

    private fun syncContextToEsp32() {
        bleServiceState.value?.sendContextSync(
            appSettings.activeSubjectId,
            appSettings.activeSubpromptId,
            subjectsFlow.value
        )
    }

    private data class ActiveContextInfo(
        val subjectName: String?,
        val subjectPrompt: String?,
        val subpromptName: String?,
        val subpromptInstruction: String?,
        val sttGlossary: String?
    )

    private fun activeContextInfo(): ActiveContextInfo {
        val entry = subjectsFlow.value.firstOrNull { it.subject.id == appSettings.activeSubjectId }
            ?: subjectsFlow.value.firstOrNull()
        val sp = entry?.subprompts?.firstOrNull { it.id == appSettings.activeSubpromptId }
        return ActiveContextInfo(
            subjectName = entry?.subject?.name,
            subjectPrompt = entry?.subject?.systemPrompt,
            subpromptName = sp?.name,
            subpromptInstruction = sp?.instruction,
            sttGlossary = entry?.subject?.sttGlossary
        )
    }

    private suspend fun transcribeWithSelectedEngine(
        wavBytes: ByteArray,
        onStatus: (String) -> Unit
    ): Result<String> {
        val ctx = activeContextInfo()
        val engine = appSettings.sttEngine
        val useGroq = engine == SettingsStore.STT_ENGINE_GROQ_TURBO || engine == SettingsStore.STT_ENGINE_GROQ_V3
        if (useGroq) {
            if (appSettings.groqApiKey.isNotBlank()) {
                val model = if (engine == SettingsStore.STT_ENGINE_GROQ_V3) {
                    GroqWhisperClient.MODEL_V3
                } else {
                    GroqWhisperClient.MODEL_TURBO
                }
                val prompt = GroqWhisperClient.buildPrompt(ctx.sttGlossary, ctx.subjectName, ctx.subpromptName)
                onStatus(if (engine == SettingsStore.STT_ENGINE_GROQ_V3) "Groq Whisper v3..." else "Groq Whisper Turbo...")
                val groqRes = groq.transcribe(appSettings.groqApiKey, model, wavBytes, prompt)
                if (groqRes.isSuccess) return groqRes
                val reason = groqRes.exceptionOrNull()?.message ?: "ошибка"
                onStatus("Groq ($reason) → Gemini STT...")
            } else {
                onStatus("Нет Groq ключа → Gemini STT...")
            }
        } else {
            onStatus("Gemini STT...")
        }
        return gemini.transcribeWhisper(
            apiKey = appSettings.apiKey,
            sttModel = appSettings.sttModel,
            wavBytes = wavBytes
        )
    }

    private fun runTurboVoiceQuery(sessionId: Long, wavBytes: ByteArray) {
        val useGroq = (appSettings.sttEngine == SettingsStore.STT_ENGINE_GROQ_TURBO ||
            appSettings.sttEngine == SettingsStore.STT_ENGINE_GROQ_V3) &&
            appSettings.groqApiKey.isNotBlank()
        if (!useGroq) {
            // Direct WAV -> Gemini stream when Groq isn't configured
            runStreamQuery(questionText = null, wavBytes = wavBytes)
            return
        }
        activeQueryJob?.cancel()
        queryStatus = if (appSettings.sttEngine == SettingsStore.STT_ENGINE_GROQ_V3) "Groq Whisper v3..." else "Groq Whisper Turbo..."
        activeQueryJob = lifecycleScope.launch {
            val sttRes = transcribeWithSelectedEngine(wavBytes) { st -> runOnUiThread { queryStatus = st } }
            if (sessionId != activeRecordingSessionId) return@launch
            sttRes.onSuccess { text ->
                if (text.contains("CMD:SILENCE") || text.isBlank()) {
                    queryStatus = "Не расслышал"
                    bleServiceState.value?.sendDisplayText("Не расслышал")
                    return@onSuccess
                }
                lastQuestion = text
                // Fast text-only Gemini stream after ~0.4s Groq Whisper transcription
                runStreamQuery(questionText = text, wavBytes = null)
            }.onFailure { err ->
                val shortErr = err.message ?: "Ошибка STT"
                queryStatus = "$shortErr → аудио Gemini"
                runStreamQuery(questionText = null, wavBytes = wavBytes)
            }
        }
    }

    private fun runVerifyMode(sessionId: Long, wavBytes: ByteArray, autoSendSec: Int) {
        activeQueryJob?.cancel()
        queryStatus = "Распознавание речи..."
        activeQueryJob = lifecycleScope.launch {
            val res = transcribeWithSelectedEngine(wavBytes) { st -> runOnUiThread { queryStatus = st } }
            if (sessionId != activeRecordingSessionId) return@launch
            res.onSuccess { text ->
                if (text.contains("CMD:SILENCE") || text.isBlank()) {
                    queryStatus = "Не расслышал"
                    bleServiceState.value?.sendDisplayText("Не расслышал")
                    return@onSuccess
                }
                pendingPreviewSessionId = sessionId
                pendingPreviewWav = wavBytes
                pendingPreviewText = text
                awaitingConfirm = true
                lastQuestion = text
                if (autoSendSec > 0) {
                    queryStatus = "Отправка превью на OLED..."
                    bleServiceState.value?.sendPromptPreview(autoSendSec, text) {
                        if (pendingPreviewSessionId == sessionId && awaitingConfirm) {
                            queryStatus = "Автоотправка через 2.5с (OK/DN)..."
                        }
                    }
                } else {
                    queryStatus = "Подтвердите на OLED (OK/DN)"
                    bleServiceState.value?.sendPromptPreview(0, text)
                }
            }.onFailure { err ->
                val shortErr = err.message ?: "Ошибка STT"
                queryStatus = shortErr
                bleServiceState.value?.sendDisplayText(shortErr)
            }
        }
    }

    private fun appendFeedText(chunk: String) {
        val current = feedItems.toMutableList()
        if (current.isNotEmpty() && current.last() is HybridFeedItem.TextBlock) {
            val prev = current.removeAt(current.lastIndex) as HybridFeedItem.TextBlock
            current.add(HybridFeedItem.TextBlock(prev.text + chunk))
        } else {
            current.add(HybridFeedItem.TextBlock(chunk))
        }
        feedItems = current
    }

    private fun formatModelBadge(model: String, ttftMs: Long?): String {
        if (model.isBlank() && ttftMs == null) return ""
        val shortName = when {
            model.contains("flash-lite", ignoreCase = true) -> "flash-lite"
            model.contains("hydrogen", ignoreCase = true) -> "hydrogen"
            model.contains("helium", ignoreCase = true) -> "helium"
            else -> model.removePrefix("gemini-").take(14)
        }
        val t = ttftMs?.let { "${"%.1f".format(it / 1000.0)}с" }.orEmpty()
        return listOf(shortName, t).filter { it.isNotBlank() }.joinToString(" · ")
    }

    private fun runStreamQuery(questionText: String?, wavBytes: ByteArray?) {
        activeQueryJob?.cancel()
        val ctx = activeContextInfo()
        val ansId = answerSeq++
        if (!questionText.isNullOrBlank()) lastQuestion = questionText
        else lastQuestion = "[Голосовой вопрос]"

        feedItems = emptyList()
        awaitingConfirm = false
        lastTtftMs = null
        lastModelUsed = ""
        queryStatus = "Gemini думает..."
        bleServiceState.value?.sendStreamStart(ansId)

        var bitmapIdx = 0
        val dispatcher = HybridStreamDispatcher(
            onText = { txt ->
                runOnUiThread { appendFeedText(txt) }
                bleServiceState.value?.sendStreamTextChunk(ansId, txt)
            },
            onBitmap = { bmp, enc, label ->
                val idx = bitmapIdx++
                runOnUiThread {
                    feedItems = feedItems + HybridFeedItem.BitmapBlock(bmp, label, enc.rleBytes.size)
                }
                bleServiceState.value?.sendStreamBitmapRle(ansId, idx, enc.width, enc.height, enc.rleBytes)
            }
        )

        activeQueryJob = lifecycleScope.launch {
            val res = gemini.streamAnswer(
                apiKey = appSettings.apiKey,
                primaryModel = appSettings.primaryModel,
                fallbackModel = appSettings.fallbackModel,
                thinkingLevel = appSettings.thinkingLevel,
                masterSystemPrompt = appSettings.masterSystemPrompt,
                subjectName = ctx.subjectName,
                subjectPrompt = ctx.subjectPrompt,
                subpromptInstruction = ctx.subpromptInstruction,
                questionText = questionText,
                wavBytes = wavBytes,
                onStatus = { st -> runOnUiThread { queryStatus = st } },
                onTtft = { ms -> runOnUiThread { lastTtftMs = ms } },
                onChunk = { chunk -> dispatcher.feedDelta(chunk) }
            )
            res.onSuccess { sr ->
                if (ansId != answerSeq - 1L) return@onSuccess
                if (sr.isSilence) {
                    runOnUiThread {
                        feedItems = listOf(HybridFeedItem.TextBlock("Не расслышал"))
                        queryStatus = "Тишина / CMD:SILENCE"
                    }
                    bleServiceState.value?.sendDisplayText("Не расслышал")
                } else {
                    dispatcher.finish()
                    runOnUiThread { lastModelUsed = sr.modelUsed }
                    bleServiceState.value?.sendStreamEnd(ansId, ok = true)
                    queryStatus = "Готово"
                }
            }.onFailure { err ->
                if (ansId != answerSeq - 1L) return@onFailure
                // Never send raw JSON or concatenate onto previous answer
                val shortErr = err.message ?: "Обрыв сети / VPN"
                runOnUiThread {
                    feedItems = listOf(HybridFeedItem.TextBlock(shortErr))
                    queryStatus = shortErr
                }
                val errId = answerSeq++
                bleServiceState.value?.sendStreamStart(errId)
                bleServiceState.value?.sendStreamTextChunk(errId, shortErr)
                bleServiceState.value?.sendStreamEnd(errId, ok = false)
            }
        }
    }

    private fun generateSubpromptFromWav(subjectId: Int, subjectName: String?, wavBytes: ByteArray) {
        queryStatus = "Создание подпромпта..."
        lifecycleScope.launch {
            val res = gemini.createSubpromptFromVoice(
                apiKey = appSettings.apiKey,
                model = appSettings.sttModel,
                subjectName = subjectName,
                wavBytes = wavBytes
            )
            res.onSuccess { gen ->
                val newId = db.contextDao().insertSubprompt(
                    SubpromptEntity(subjectId = subjectId, name = gen.shortName, instruction = gen.instruction)
                ).toInt()
                appSettings = appSettings.copy(activeSubjectId = subjectId, activeSubpromptId = newId)
                settingsStore.save(appSettings)
                queryStatus = "Создан подпромпт: ${gen.shortName}"
            }.onFailure { err ->
                queryStatus = "Ошибка создания: ${err.message}"
            }
        }
    }

    private fun togglePhoneDictateSubprompt(subjectId: Int, subjectName: String) {
        if (dictatingSubjectId == subjectId) {
            dictatingSubjectId = null
            val wav = phoneMic.stopAndBuildWav()
            if (wav != null) {
                generateSubpromptFromWav(subjectId, subjectName, wav)
            }
        } else {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestRequiredPermissions()
                return
            }
            if (phoneMic.start()) {
                dictatingSubjectId = subjectId
                queryStatus = "Запись подпромпта..."
            }
        }
    }

    private fun requiredPermissions(): Array<String> {
        val list = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.BLUETOOTH_SCAN)
            list.add(Manifest.permission.BLUETOOTH_CONNECT)
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            list.add(Manifest.permission.BLUETOOTH_SCAN)
            list.add(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            list.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        list.add(Manifest.permission.RECORD_AUDIO)
        return list.toTypedArray()
    }

    private fun hasRequiredPermissions(): Boolean {
        return requiredPermissions().all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestRequiredPermissions() {
        permissionLauncher.launch(requiredPermissions())
    }

    private fun startAndBindBleService() {
        val intent = Intent(this, BleForegroundService::class.java)
        ContextCompat.startForegroundService(this, intent)
        bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
    }
}
