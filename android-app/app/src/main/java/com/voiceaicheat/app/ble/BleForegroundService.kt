package com.voiceaicheat.app.ble

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelUuid
import android.util.Log
import androidx.core.app.NotificationCompat
import com.voiceaicheat.app.audio.ImaAdpcmDecoder
import com.voiceaicheat.app.audio.PhoneMicRecorder
import com.voiceaicheat.app.data.AppDatabase
import com.voiceaicheat.app.data.AppSettings
import com.voiceaicheat.app.data.ChatSessionEntity
import com.voiceaicheat.app.data.ChatTurnEntity
import com.voiceaicheat.app.data.OfflineNoteEntity
import com.voiceaicheat.app.data.SettingsStore
import com.voiceaicheat.app.data.SubjectEntity
import com.voiceaicheat.app.data.SubjectWithSubprompts
import com.voiceaicheat.app.data.SubpromptEntity
import com.voiceaicheat.app.gemini.GeminiStreamingClient
import com.voiceaicheat.app.gemini.GroqWhisperClient
import com.voiceaicheat.app.protocol.ProtocolCodec
import com.voiceaicheat.app.render.HybridStreamDispatcher
import com.voiceaicheat.app.render.RenderFonts
import com.voiceaicheat.app.ui.screens.HybridFeedItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.ArrayDeque

enum class BleConnectionState {
    IDLE, SCANNING, CONNECTING, CONNECTED, READY
}

sealed class BleDeviceEvent {
    data class AudioStarted(
        val sessionId: Long,
        val continueChat: Boolean = false,
        val chatId: Long = 0L
    ) : BleDeviceEvent()
    data class AudioRecorded(
        val sessionId: Long,
        val rawSamples: ShortArray,
        val sampleRate: Int,
        val codec: Int,
        val stats: ImaAdpcmDecoder.PcmStats,
        val asSubpromptSubjectId: Int?,
        val continueChat: Boolean = false,
        val chatId: Long = 0L
    ) : BleDeviceEvent()
    data object AudioCancelled : BleDeviceEvent()
    data class ContextSelected(val subjectId: Int, val subpromptId: Int) : BleDeviceEvent()
    data class ConfigSynced(val config: ProtocolCodec.DeviceConfig) : BleDeviceEvent()
    data class PromptConfirmed(val confirmed: Boolean) : BleDeviceEvent()
    data object Ready : BleDeviceEvent()
}

data class BleUiState(
    val connectionState: BleConnectionState = BleConnectionState.IDLE,
    val statusText: String = "Отключено",
    val deviceName: String = "",
    val rssiDbm: Int? = null,
    val mtu: Int = 23,
    val txPhy: Int = 1,
    val rxPhy: Int = 1,
    val rxPackets: Long = 0,
    val seqGaps: Long = 0,
    val seqDupes: Long = 0,
    val seqOutOfOrder: Long = 0,
    val crcErrors: Long = 0,
    val config: ProtocolCodec.DeviceConfig = ProtocolCodec.DeviceConfig(),
    val configSynced: Boolean = false,
    val psramFreeKb: Long = 0,
    val uptimeSeconds: Long = 0,
    val batMv: Int = 0,
    val batPct: Int = 255, // 0..100, or 255 = USB
    val isRecording: Boolean = false,
    val recSampleRate: Int = 16000,
    val recChunks: Long = 0,
    val recCompressedBytes: Long = 0,
    val recDurationMs: Long = 0,
    val recDroppedChunks: Long = 0,
    val recCancelled: Boolean = false,
    val lastWavPath: String? = null,
    val lastWavSizeBytes: Long = 0,
    val lastRecordedRms: Double? = null,
    val lastLog: String = ""
)

data class QueryUiState(
    val queryStatus: String = "",
    val lastTtftMs: Long? = null,
    val lastModelUsed: String = "",
    val lastQuestion: String = "",
    val awaitingConfirm: Boolean = false,
    val feedItems: List<HybridFeedItem> = emptyList(),
    val dictatingSubjectId: Int? = null
)

@SuppressLint("MissingPermission")
class BleForegroundService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): BleForegroundService = this@BleForegroundService
    }

    private val binder = LocalBinder()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _uiState = MutableStateFlow(BleUiState())
    val uiState: StateFlow<BleUiState> = _uiState.asStateFlow()

    private val _queryState = MutableStateFlow(QueryUiState())
    val queryState: StateFlow<QueryUiState> = _queryState.asStateFlow()

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _subjects = MutableStateFlow<List<SubjectWithSubprompts>>(emptyList())
    val subjects: StateFlow<List<SubjectWithSubprompts>> = _subjects.asStateFlow()

    private val _uiLayout = MutableStateFlow(ProtocolCodec.UiLayoutConfig())
    val uiLayout: StateFlow<ProtocolCodec.UiLayoutConfig> = _uiLayout.asStateFlow()

    private val _keyboardConfig = MutableStateFlow(ProtocolCodec.KeyboardConfig())
    val keyboardConfig: StateFlow<ProtocolCodec.KeyboardConfig> = _keyboardConfig.asStateFlow()

    private val _chats = MutableStateFlow<List<ChatSessionEntity>>(emptyList())
    val chats: StateFlow<List<ChatSessionEntity>> = _chats.asStateFlow()

    private val _notes = MutableStateFlow<List<OfflineNoteEntity>>(emptyList())
    val notes: StateFlow<List<OfflineNoteEntity>> = _notes.asStateFlow()

    private val _activeChatId = MutableStateFlow<Int?>(null)
    val activeChatId: StateFlow<Int?> = _activeChatId.asStateFlow()

    private val _events = MutableSharedFlow<BleDeviceEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<BleDeviceEvent> = _events.asSharedFlow()

    private lateinit var settingsStore: SettingsStore
    private lateinit var db: AppDatabase
    private val gemini = GeminiStreamingClient()
    private val groq = GroqWhisperClient()
    private val phoneMic = PhoneMicRecorder()

    private var activeQueryJob: Job? = null
    private var activeRecordingSessionId = 0L
    private var pendingPreviewSessionId = 0L
    private var pendingPreviewText: String? = null
    private var pendingPreviewContinue = false
    private var pendingPreviewChatId = 0L
    private var currentContinueChat = false
    private var currentTargetChatId = 0L
    private var answerSeq = 1L

    private var btAdapter: BluetoothAdapter? = null
    private var scanner: BluetoothLeScanner? = null
    private var gatt: BluetoothGatt? = null
    private var rxChar: BluetoothGattCharacteristic? = null

    private var userWantsConnection = false
    private var isScanning = false
    private var txSeq = 0
    private var negotiatedMtu = 23

    private val rxLock = Any()
    private val parser = ProtocolCodec.FrameParser()
    private val seqTracker = ProtocolCodec.SeqTracker()

    private data class QueuedTxChunk(
        val bytes: ByteArray,
        val writeNoResponse: Boolean = false,
        val onSent: (() -> Unit)? = null
    )

    private val txQueue = ArrayDeque<QueuedTxChunk>()
    private var txInFlight = false
    private var txInFlightCallback: (() -> Unit)? = null
    private val txWatchdogRunnable = Runnable {
        val hadStall: Boolean
        synchronized(txQueue) {
            hadStall = txInFlight
            if (txInFlight) {
                txInFlight = false
                txInFlightCallback = null
            }
        }
        if (hadStall) {
            Log.w(DIAG_TAG, "TX WATCHDOG: onCharacteristicWrite timeout (600ms), forcing txInFlight=false")
            drainTxQueue()
        }
    }

    private val pcmSamples = ArrayList<Short>(16000 * 10)
    private var currentSampleRate = 16000
    private var currentCodec = ProtocolCodec.AUDIO_CODEC_RAW_PCM_16
    private var currentSessionId = 0L
    private var localSessionSeq = 0L
    private var processedStopSessionId = -1L
    private var currentChunks = 0L
    private var currentBytes = 0L
    private var recStartMs = 0L
    private var pendingSubpromptSubjectId: Int? = null

    private val reconnectRunnable = Runnable {
        if (userWantsConnection && gatt == null) startScanInternal()
    }

    private val rssiPollRunnable = object : Runnable {
        override fun run() {
            val active = gatt
            if (active != null && _uiState.value.connectionState == BleConnectionState.READY) {
                active.readRemoteRssi()
                mainHandler.postDelayed(this, 2000)
            }
        }
    }

    private val scanTimeoutRunnable = Runnable {
        stopScanInternal()
        if (userWantsConnection && gatt == null) {
            _uiState.update { it.copy(statusText = "Устройство не найдено, повтор...") }
            mainHandler.postDelayed(reconnectRunnable, 2000)
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val dev = result.device ?: return
            val name = dev.name ?: result.scanRecord?.deviceName ?: ""
            val hasSvc = result.scanRecord?.serviceUuids?.any { it.uuid == BleConstants.SERVICE_UUID } == true
            if (name == BleConstants.DEVICE_NAME || hasSvc) {
                stopScanInternal()
                connectDevice(dev, result.rssi)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            isScanning = false
            _uiState.update { it.copy(statusText = "Ошибка сканирования ($errorCode)") }
            if (userWantsConnection) mainHandler.postDelayed(reconnectRunnable, 2000)
        }
    }

    private var lastCccdGatt: BluetoothGatt? = null

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (gatt !== this@BleForegroundService.gatt) {
                Log.w(DIAG_TAG, "Ignored stale onConnectionStateChange from old GATT")
                try { gatt.close() } catch (_: Exception) {}
                return
            }
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                mainHandler.post {
                    _uiState.update {
                        it.copy(connectionState = BleConnectionState.CONNECTING, statusText = "Запрос MTU...")
                    }
                    updateNotification("Подключение к ${BleConstants.DEVICE_NAME}...")
                }
                gatt.requestMtu(BleConstants.TARGET_MTU)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                cleanupGatt()
                mainHandler.post {
                    _uiState.update {
                        it.copy(
                            connectionState = if (userWantsConnection) BleConnectionState.SCANNING else BleConnectionState.IDLE,
                            statusText = if (userWantsConnection) "Переподключение..." else "Отключено",
                            isRecording = false,
                            mtu = 23,
                            rssiDbm = null
                        )
                    }
                    updateNotification(if (userWantsConnection) "Переподключение..." else "Отключено")
                    if (userWantsConnection) mainHandler.postDelayed(reconnectRunnable, 1500)
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (gatt !== this@BleForegroundService.gatt) return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                negotiatedMtu = mtu
                mainHandler.post { _uiState.update { it.copy(mtu = mtu) } }
            }
            gatt.discoverServices()
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (gatt !== this@BleForegroundService.gatt || status != BluetoothGatt.GATT_SUCCESS) return
            if (lastCccdGatt === gatt) {
                Log.d(DIAG_TAG, "Skipping duplicate CCCD subscribe on same GATT")
                return
            }
            val service = gatt.getService(BleConstants.SERVICE_UUID)
            val txChar = service?.getCharacteristic(BleConstants.TX_CHAR_UUID)
            rxChar = service?.getCharacteristic(BleConstants.RX_CHAR_UUID)
            if (txChar == null || rxChar == null) {
                gatt.disconnect()
                return
            }

            lastCccdGatt = gatt
            gatt.setCharacteristicNotification(txChar, true)
            val cccd = txChar.getDescriptor(BleConstants.CCCD_UUID)
            if (cccd != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                } else {
                    @Suppress("DEPRECATION")
                    cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    @Suppress("DEPRECATION")
                    gatt.writeDescriptor(cccd)
                }
            }

            gatt.setPreferredPhy(
                BluetoothDevice.PHY_LE_2M_MASK,
                BluetoothDevice.PHY_LE_2M_MASK,
                BluetoothDevice.PHY_OPTION_NO_PREFERRED
            )
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (gatt !== this@BleForegroundService.gatt) return
            if (descriptor.uuid == BleConstants.CCCD_UUID && status == BluetoothGatt.GATT_SUCCESS) {
                mainHandler.post {
                    _uiState.update {
                        it.copy(
                            connectionState = BleConnectionState.READY,
                            statusText = "Подключено",
                            lastLog = "Канал готов (MTU $negotiatedMtu)"
                        )
                    }
                    updateNotification("Подключено (MTU $negotiatedMtu)")
                    mainHandler.removeCallbacks(rssiPollRunnable)
                    mainHandler.removeCallbacks(txWatchdogRunnable)
                    mainHandler.postDelayed(rssiPollRunnable, 1000)
                }
                sendConfigGet()
                _events.tryEmit(BleDeviceEvent.Ready)
            }
        }

        override fun onPhyUpdate(gatt: BluetoothGatt, txPhy: Int, rxPhy: Int, status: Int) {
            if (gatt !== this@BleForegroundService.gatt) return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                mainHandler.post { _uiState.update { it.copy(txPhy = txPhy, rxPhy = rxPhy) } }
            }
        }

        override fun onReadRemoteRssi(gatt: BluetoothGatt, rssi: Int, status: Int) {
            if (gatt !== this@BleForegroundService.gatt) return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                mainHandler.post { _uiState.update { it.copy(rssiDbm = rssi) } }
            }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            if (gatt !== this@BleForegroundService.gatt) return
            if (characteristic.uuid == BleConstants.TX_CHAR_UUID) handleIncomingBytes(value)
        }

        @Deprecated("Deprecated on API 33+")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (gatt !== this@BleForegroundService.gatt) return
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU &&
                characteristic.uuid == BleConstants.TX_CHAR_UUID
            ) {
                characteristic.value?.let { handleIncomingBytes(it) }
            }
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (gatt !== this@BleForegroundService.gatt) return
            mainHandler.removeCallbacks(txWatchdogRunnable)
            Log.d(DIAG_TAG, "onCharacteristicWrite status=$status")
            val cb: (() -> Unit)?
            synchronized(txQueue) {
                txInFlight = false
                cb = txInFlightCallback
                txInFlightCallback = null
            }
            if (status == BluetoothGatt.GATT_SUCCESS && cb != null) {
                mainHandler.post(cb)
            }
            drainTxQueue()
        }
    }

    override fun onCreate() {
        super.onCreate()
        RenderFonts.init(this)
        settingsStore = SettingsStore(this)
        _settings.value = settingsStore.load()
        _uiLayout.value = settingsStore.loadUiLayout()
        _keyboardConfig.value = settingsStore.loadKeyboardConfig()
        db = AppDatabase.getInstance(this)

        val mgr = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        btAdapter = mgr.adapter
        createNotificationChannel()

        // Single source of truth: DB observation & BLE event pipeline live inside the Service
        serviceScope.launch {
            db.seedDefaultsIfEmpty()
            db.contextDao().observeAll().collect { list ->
                _subjects.value = list
                val cur = _settings.value
                if (list.isNotEmpty() && list.none { it.subject.id == cur.activeSubjectId }) {
                    val updated = cur.copy(
                        activeSubjectId = list.first().subject.id,
                        activeSubpromptId = ProtocolCodec.ID_NONE
                    )
                    _settings.value = updated
                    settingsStore.save(updated)
                }
                syncContextToEsp32()
            }
        }
        serviceScope.launch {
            db.memoryDao().observeChats().collect { list ->
                _chats.value = list
                if (_uiState.value.connectionState == BleConnectionState.READY) {
                    sendHistoryIndexSync(list)
                }
            }
        }
        serviceScope.launch {
            db.memoryDao().observeNotes().collect { list ->
                _notes.value = list
            }
        }
        serviceScope.launch {
            _events.collect { ev -> handleDeviceEvent(ev) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = buildNotification("Готово к подключению")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        activeQueryJob?.cancel()
        serviceScope.cancel()
        userWantsConnection = false
        mainHandler.removeCallbacksAndMessages(null)
        stopScanInternal()
        disconnectInternal()
        super.onDestroy()
    }

    // ---- Public UI actions (single source of truth) ----

    fun sendTextQuestion(q: String) {
        val trimmed = q.trim()
        if (trimmed.isNotEmpty()) {
            runStreamQuery(questionText = trimmed, wavBytes = null)
        }
    }

    fun confirmPendingQuery() {
        val txt = pendingPreviewText
        val cont = pendingPreviewContinue
        val cid = pendingPreviewChatId
        pendingPreviewSessionId = 0L
        pendingPreviewText = null
        pendingPreviewContinue = false
        pendingPreviewChatId = 0L
        _queryState.update { it.copy(awaitingConfirm = false) }
        if (!txt.isNullOrBlank()) {
            // Send verified text only (matches ESP32 OK button)
            runStreamQuery(questionText = txt, wavBytes = null, continueChat = cont, targetChatId = cid)
        }
    }

    fun observeChatTurns(chatId: Int): kotlinx.coroutines.flow.Flow<List<ChatTurnEntity>> {
        return db.memoryDao().observeTurns(chatId)
    }

    fun openChatOnOled(chatId: Int) {
        serviceScope.launch {
            val chat = db.memoryDao().getChatById(chatId) ?: return@launch
            val turns = db.memoryDao().getTurns(chatId)
            val lastModel = turns.lastOrNull { it.role == "model" }?.text ?: return@launch
            val lastUser = turns.lastOrNull { it.role == "user" }?.text.orEmpty()
            _activeChatId.value = chatId

            val ansId = answerSeq++
            _queryState.update {
                it.copy(
                    lastQuestion = lastUser.ifBlank { chat.title },
                    feedItems = emptyList(),
                    awaitingConfirm = false,
                    queryStatus = "Загружен чат: ${chat.title}"
                )
            }
            sendStreamStart(ansId, chatId.toLong())

            var bitmapIdx = 0
            val dispatcher = HybridStreamDispatcher(
                onText = { txt ->
                    appendFeedText(txt)
                    sendStreamTextChunk(ansId, txt)
                },
                onBitmap = { bmp, enc, label ->
                    val idx = bitmapIdx++
                    _queryState.update { st ->
                        st.copy(feedItems = st.feedItems + HybridFeedItem.BitmapBlock(bmp, label, enc.rleBytes.size))
                    }
                    sendStreamBitmapRle(ansId, idx, enc.width, enc.height, enc.rleBytes)
                }
            )
            dispatcher.feedDelta(lastModel)
            dispatcher.finish()
            sendStreamEnd(ansId, ok = true, title = chat.title)
        }
    }

    fun togglePinChat(chatId: Int) {
        serviceScope.launch {
            val chat = db.memoryDao().getChatById(chatId) ?: return@launch
            val nextPin = !chat.pinned
            db.memoryDao().setChatPinned(chatId, nextPin)
            sendChatPinSet(chatId.toLong(), nextPin)
        }
    }

    fun deleteChat(chatId: Int) {
        serviceScope.launch {
            db.memoryDao().deleteChat(chatId)
            if (_activeChatId.value == chatId) {
                _activeChatId.value = null
            }
        }
    }

    fun setChatCacheLimitKb(kb: Int) {
        val clamped = kb.coerceIn(ProtocolCodec.CACHE_LIMIT_MIN_KB, ProtocolCodec.CACHE_LIMIT_MAX_KB)
        val updated = _settings.value.copy(chatCacheLimitKb = clamped)
        _settings.value = updated
        settingsStore.save(updated)
        sendCacheLimitSet(clamped)
        _queryState.update { it.copy(queryStatus = "Лимит кэша на плате: ${clamped} КБ") }
    }

    fun saveNote(note: OfflineNoteEntity) {
        serviceScope.launch {
            val savedId = if (note.id == 0) {
                db.memoryDao().insertNote(note.copy(updatedAt = System.currentTimeMillis())).toInt()
            } else {
                db.memoryDao().updateNote(note.copy(updatedAt = System.currentTimeMillis()))
                note.id
            }
            sendNoteUpsert(savedId, note.title, note.content)
        }
    }

    fun deleteNote(note: OfflineNoteEntity) {
        serviceScope.launch {
            db.memoryDao().deleteNote(note)
            sendNoteDelete(note.id)
        }
    }

    fun syncAllNotesToEsp32() {
        serviceScope.launch {
            val all = db.memoryDao().getAllNotes()
            for (n in all) {
                sendNoteUpsert(n.id, n.title, n.content)
            }
            _queryState.update { it.copy(queryStatus = "Синхронизировано заметок: ${all.size}") }
        }
    }

    fun selectContext(subjectId: Int, subpromptId: Int) {
        val updated = _settings.value.copy(activeSubjectId = subjectId, activeSubpromptId = subpromptId)
        _settings.value = updated
        settingsStore.save(updated)
        sendContextSelect(subjectId, subpromptId)
    }

    fun saveSettings(updated: AppSettings) {
        _settings.value = updated
        settingsStore.save(updated)
        val st = _uiState.value
        if (st.connectionState == BleConnectionState.READY) {
            sendConfigSet(
                st.config.copy(
                    queryMode = updated.queryMode,
                    micSensitivity = updated.micSensitivity,
                    audioCodec = updated.audioCodec,
                    audioTxMode = updated.audioTxMode,
                    scrollLines = updated.scrollLines,
                    wordWrapMode = updated.wordWrapMode
                )
            )
            _queryState.update { it.copy(queryStatus = "Настройки сохранены и отправлены на плату") }
        } else {
            _queryState.update { it.copy(queryStatus = "Настройки сохранены") }
        }
    }

    fun applyBoardConfig(cfg: ProtocolCodec.DeviceConfig) {
        val updated = _settings.value.copy(
            queryMode = cfg.queryMode,
            micSensitivity = cfg.micSensitivity,
            audioCodec = cfg.audioCodec,
            audioTxMode = cfg.audioTxMode,
            scrollLines = cfg.scrollLines,
            wordWrapMode = cfg.wordWrapMode
        )
        _settings.value = updated
        settingsStore.save(updated)
        sendConfigSet(cfg)
        _queryState.update { it.copy(queryStatus = "Конфиг отправлен на плату") }
    }

    fun saveSubject(entity: SubjectEntity) {
        serviceScope.launch {
            if (entity.id == 0) db.contextDao().insertSubject(entity)
            else db.contextDao().updateSubject(entity)
        }
    }

    fun deleteSubject(entity: SubjectEntity) {
        serviceScope.launch { db.contextDao().deleteSubject(entity) }
    }

    fun saveSubprompt(sp: SubpromptEntity) {
        serviceScope.launch {
            if (sp.id == 0) db.contextDao().insertSubprompt(sp)
            else db.contextDao().updateSubprompt(sp)
        }
    }

    fun deleteSubprompt(sp: SubpromptEntity) {
        serviceScope.launch { db.contextDao().deleteSubprompt(sp) }
    }

    fun togglePhoneDictateSubprompt(subjectId: Int, subjectName: String) {
        if (_queryState.value.dictatingSubjectId == subjectId) {
            _queryState.update { it.copy(dictatingSubjectId = null) }
            val wav = phoneMic.stopAndBuildWav()
            if (wav != null) {
                generateSubpromptFromWav(subjectId, subjectName, wav)
            }
        } else {
            if (phoneMic.start()) {
                _queryState.update {
                    it.copy(dictatingSubjectId = subjectId, queryStatus = "Запись подпромпта...")
                }
            }
        }
    }

    // ---- Internal AI & device event pipeline ----

    private fun syncContextToEsp32() {
        val s = _settings.value
        sendContextSync(s.activeSubjectId, s.activeSubpromptId, _subjects.value)
    }

    private data class ActiveContextInfo(
        val subjectName: String?,
        val subjectPrompt: String?,
        val subpromptName: String?,
        val subpromptInstruction: String?,
        val sttGlossary: String?
    )

    private fun activeContextInfo(): ActiveContextInfo {
        val s = _settings.value
        val entry = _subjects.value.firstOrNull { it.subject.id == s.activeSubjectId }
            ?: _subjects.value.firstOrNull()
        val sp = entry?.subprompts?.firstOrNull { it.id == s.activeSubpromptId }
        return ActiveContextInfo(
            subjectName = entry?.subject?.name,
            subjectPrompt = entry?.subject?.systemPrompt,
            subpromptName = sp?.name,
            subpromptInstruction = sp?.instruction,
            sttGlossary = entry?.subject?.sttGlossary
        )
    }

    private fun handleDeviceEvent(ev: BleDeviceEvent) {
        when (ev) {
            BleDeviceEvent.Ready -> {
                syncContextToEsp32()
                sendTimeSync()
                sendUiLayoutGet()
                sendKeyboardConfigGet()
                sendCacheLimitSet(_settings.value.chatCacheLimitKb)
                sendHistoryIndexSync(_chats.value)
                syncAllNotesToEsp32()
            }

            is BleDeviceEvent.ConfigSynced -> {
                val cfg = ev.config
                val cur = _settings.value
                if (cur.queryMode != cfg.queryMode ||
                    cur.micSensitivity != cfg.micSensitivity ||
                    cur.audioCodec != cfg.audioCodec ||
                    cur.audioTxMode != cfg.audioTxMode ||
                    cur.scrollLines != cfg.scrollLines ||
                    cur.wordWrapMode != cfg.wordWrapMode
                ) {
                    val updated = cur.copy(
                        queryMode = cfg.queryMode,
                        micSensitivity = cfg.micSensitivity,
                        audioCodec = cfg.audioCodec,
                        audioTxMode = cfg.audioTxMode,
                        scrollLines = cfg.scrollLines,
                        wordWrapMode = cfg.wordWrapMode
                    )
                    _settings.value = updated
                    settingsStore.save(updated)
                }
            }

            is BleDeviceEvent.AudioStarted -> {
                activeRecordingSessionId = ev.sessionId
                activeQueryJob?.cancel()
                activeQueryJob = null
                pendingPreviewSessionId = 0L
                pendingPreviewText = null
                _queryState.update { it.copy(awaitingConfirm = false) }
            }

            is BleDeviceEvent.ContextSelected -> {
                val updated = _settings.value.copy(
                    activeSubjectId = ev.subjectId,
                    activeSubpromptId = ev.subpromptId
                )
                _settings.value = updated
                settingsStore.save(updated)
            }

            BleDeviceEvent.AudioCancelled -> {
                activeQueryJob?.cancel()
                activeQueryJob = null
                pendingPreviewSessionId = 0L
                pendingPreviewText = null
                _queryState.update {
                    it.copy(awaitingConfirm = false, queryStatus = "Запрос отменён (DOWN)")
                }
            }

            is BleDeviceEvent.PromptConfirmed -> {
                val text = pendingPreviewText
                val cont = pendingPreviewContinue
                val cid = pendingPreviewChatId
                pendingPreviewSessionId = 0L
                pendingPreviewText = null
                pendingPreviewContinue = false
                pendingPreviewChatId = 0L
                _queryState.update { it.copy(awaitingConfirm = false) }
                if (ev.confirmed && !text.isNullOrBlank()) {
                    runStreamQuery(questionText = text, wavBytes = null, continueChat = cont, targetChatId = cid)
                } else {
                    _queryState.update { it.copy(queryStatus = "Отправка отменена") }
                }
            }

            is BleDeviceEvent.AudioRecorded -> {
                activeRecordingSessionId = ev.sessionId
                activeQueryJob?.cancel()
                activeQueryJob = null

                val curSettings = _settings.value
                val isWhisper = (curSettings.micSensitivity == ProtocolCodec.MIC_SENS_WHISPER)
                val minDurMs = if (isWhisper) 350L else 400L
                val tooQuiet = if (isWhisper) {
                    ev.stats.peak98 < 180 && ev.stats.rms < 28.0
                } else {
                    ev.stats.peak98 < 380 && ev.stats.rms < 65.0
                }
                if (ev.stats.durationMs < minDurMs || tooQuiet) {
                    val msg = "Тишина / Не расслышал"
                    _queryState.update {
                        it.copy(
                            queryStatus = "$msg (${ev.stats.durationMs}мс, RMS=${ev.stats.rms.toInt()}, P98=${ev.stats.peak98})",
                            feedItems = emptyList()
                        )
                    }
                    sendDisplayText(msg)
                    return
                }

                val normSamples = ImaAdpcmDecoder.normalizePcm(ev.rawSamples, ev.stats.peak98, isWhisper)
                val normWav = ImaAdpcmDecoder.pcmToWav(normSamples, ev.sampleRate)
                try {
                    File(cacheDir, "last_recording.wav").writeBytes(normWav)
                } catch (_: Exception) {
                }

                if (ev.asSubpromptSubjectId != null) {
                    val subjectName = _subjects.value
                        .firstOrNull { it.subject.id == ev.asSubpromptSubjectId }?.subject?.name
                    generateSubpromptFromWav(ev.asSubpromptSubjectId, subjectName, normWav)
                } else {
                    val st = _uiState.value
                    val modeNow = if (st.configSynced) st.config.queryMode else curSettings.queryMode
                    when (modeNow) {
                        ProtocolCodec.QUERY_MODE_VERIFY -> runVerifyMode(
                            ev.sessionId, normWav, autoSendSec = 0,
                            continueChat = ev.continueChat, targetChatId = ev.chatId
                        )
                        ProtocolCodec.QUERY_MODE_VERIFY_AUTO_2S -> runVerifyMode(
                            ev.sessionId, normWav, autoSendSec = 2,
                            continueChat = ev.continueChat, targetChatId = ev.chatId
                        )
                        else -> runTurboVoiceQuery(
                            ev.sessionId, normWav,
                            continueChat = ev.continueChat, targetChatId = ev.chatId
                        )
                    }
                }
            }
        }
    }

    private suspend fun transcribeWithSelectedEngine(
        wavBytes: ByteArray,
        onStatus: (String) -> Unit
    ): Result<String> {
        val ctx = activeContextInfo()
        val s = _settings.value
        val engine = s.sttEngine
        val useGroq = engine == SettingsStore.STT_ENGINE_GROQ_TURBO || engine == SettingsStore.STT_ENGINE_GROQ_V3
        if (useGroq) {
            if (s.groqApiKey.isNotBlank()) {
                val model = if (engine == SettingsStore.STT_ENGINE_GROQ_V3) {
                    GroqWhisperClient.MODEL_V3
                } else {
                    GroqWhisperClient.MODEL_TURBO
                }
                val prompt = GroqWhisperClient.buildPrompt(ctx.sttGlossary, ctx.subjectName, ctx.subpromptName)
                onStatus(if (engine == SettingsStore.STT_ENGINE_GROQ_V3) "Groq Whisper v3..." else "Groq Whisper Turbo...")
                val groqRes = groq.transcribe(s.groqApiKey, model, wavBytes, prompt)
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
            apiKey = s.apiKey,
            sttModel = s.sttModel,
            wavBytes = wavBytes
        )
    }

    private fun runTurboVoiceQuery(
        sessionId: Long,
        wavBytes: ByteArray,
        continueChat: Boolean = false,
        targetChatId: Long = 0L
    ) {
        val s = _settings.value
        val useGroq = (s.sttEngine == SettingsStore.STT_ENGINE_GROQ_TURBO ||
            s.sttEngine == SettingsStore.STT_ENGINE_GROQ_V3) &&
            s.groqApiKey.isNotBlank()
        if (!useGroq) {
            runStreamQuery(questionText = null, wavBytes = wavBytes, continueChat = continueChat, targetChatId = targetChatId)
            return
        }
        activeQueryJob?.cancel()
        _queryState.update {
            it.copy(queryStatus = if (s.sttEngine == SettingsStore.STT_ENGINE_GROQ_V3) "Groq Whisper v3..." else "Groq Whisper Turbo...")
        }
        activeQueryJob = serviceScope.launch {
            val sttRes = transcribeWithSelectedEngine(wavBytes) { st ->
                _queryState.update { it.copy(queryStatus = st) }
            }
            if (sessionId != activeRecordingSessionId) return@launch
            sttRes.onSuccess { text ->
                if (text.contains("CMD:SILENCE") || text.isBlank()) {
                    _queryState.update { it.copy(queryStatus = "Не расслышал") }
                    sendDisplayText("Не расслышал")
                    return@onSuccess
                }
                _queryState.update { it.copy(lastQuestion = text) }
                runStreamQuery(questionText = text, wavBytes = null, continueChat = continueChat, targetChatId = targetChatId)
            }.onFailure { err ->
                val shortErr = err.message ?: "Ошибка STT"
                _queryState.update { it.copy(queryStatus = "$shortErr → аудио Gemini") }
                runStreamQuery(questionText = null, wavBytes = wavBytes, continueChat = continueChat, targetChatId = targetChatId)
            }
        }
    }

    private fun runVerifyMode(
        sessionId: Long,
        wavBytes: ByteArray,
        autoSendSec: Int,
        continueChat: Boolean = false,
        targetChatId: Long = 0L
    ) {
        activeQueryJob?.cancel()
        _queryState.update { it.copy(queryStatus = "Распознавание речи...") }
        activeQueryJob = serviceScope.launch {
            val res = transcribeWithSelectedEngine(wavBytes) { st ->
                _queryState.update { it.copy(queryStatus = st) }
            }
            if (sessionId != activeRecordingSessionId) return@launch
            res.onSuccess { text ->
                if (text.contains("CMD:SILENCE") || text.isBlank()) {
                    _queryState.update { it.copy(queryStatus = "Не расслышал") }
                    sendDisplayText("Не расслышал")
                    return@onSuccess
                }
                pendingPreviewSessionId = sessionId
                pendingPreviewText = text
                pendingPreviewContinue = continueChat
                pendingPreviewChatId = targetChatId
                _queryState.update {
                    it.copy(
                        awaitingConfirm = true,
                        lastQuestion = text,
                        queryStatus = if (autoSendSec > 0) "Отправка превью на OLED..." else "Подтвердите на OLED (OK/DN)"
                    )
                }
                if (autoSendSec > 0) {
                    sendPromptPreview(autoSendSec, text) {
                        if (pendingPreviewSessionId == sessionId && _queryState.value.awaitingConfirm) {
                            _queryState.update { it.copy(queryStatus = "Автоотправка через 2.5с (OK/DN)...") }
                        }
                    }
                } else {
                    sendPromptPreview(0, text)
                }
            }.onFailure { err ->
                val shortErr = err.message ?: "Ошибка STT"
                _queryState.update { it.copy(queryStatus = shortErr) }
                sendDisplayText(shortErr)
            }
        }
    }

    private fun appendFeedText(chunk: String) {
        _queryState.update { st ->
            val current = st.feedItems.toMutableList()
            if (current.isNotEmpty() && current.last() is HybridFeedItem.TextBlock) {
                val prev = current.removeAt(current.lastIndex) as HybridFeedItem.TextBlock
                current.add(HybridFeedItem.TextBlock(prev.text + chunk))
            } else {
                current.add(HybridFeedItem.TextBlock(chunk))
            }
            st.copy(feedItems = current)
        }
    }

    private fun runStreamQuery(
        questionText: String?,
        wavBytes: ByteArray?,
        continueChat: Boolean = false,
        targetChatId: Long = 0L
    ) {
        activeQueryJob?.cancel()
        val ctx = activeContextInfo()
        val s = _settings.value
        val ansId = answerSeq++

        _queryState.update {
            it.copy(
                lastQuestion = if (!questionText.isNullOrBlank()) questionText else "[Голосовой вопрос]",
                feedItems = emptyList(),
                awaitingConfirm = false,
                lastTtftMs = null,
                lastModelUsed = "",
                queryStatus = if (continueChat) "Продолжение диалога..." else "Gemini думает..."
            )
        }

        activeQueryJob = serviceScope.launch {
            val nowMs = System.currentTimeMillis()
            val requestedChatId = if (continueChat) {
                when {
                    targetChatId > 0L -> targetChatId.toInt()
                    _activeChatId.value != null -> _activeChatId.value!!
                    else -> 0
                }
            } else 0

            val existingChat = if (requestedChatId > 0) db.memoryDao().getChatById(requestedChatId) else null
            val chatId: Int
            val chatTitle: String
            val historyTurns: List<Pair<String, String>>

            if (existingChat != null) {
                chatId = existingChat.id
                chatTitle = existingChat.title
                historyTurns = db.memoryDao().getTurns(chatId).map { it.role to it.text }
            } else {
                chatTitle = if (!questionText.isNullOrBlank()) {
                    questionText.trim().take(28)
                } else {
                    "Голосовой вопрос"
                }
                chatId = db.memoryDao().insertChat(
                    ChatSessionEntity(
                        title = chatTitle,
                        subjectId = s.activeSubjectId,
                        subjectName = ctx.subjectName.orEmpty(),
                        pinned = false,
                        createdAt = nowMs,
                        updatedAt = nowMs
                    )
                ).toInt()
                historyTurns = emptyList()
            }
            _activeChatId.value = chatId

            sendStreamStart(ansId, chatId.toLong())

            var bitmapIdx = 0
            val dispatcher = HybridStreamDispatcher(
                onText = { txt ->
                    appendFeedText(txt)
                    sendStreamTextChunk(ansId, txt)
                },
                onBitmap = { bmp, enc, label ->
                    val idx = bitmapIdx++
                    _queryState.update { st ->
                        st.copy(feedItems = st.feedItems + HybridFeedItem.BitmapBlock(bmp, label, enc.rleBytes.size))
                    }
                    sendStreamBitmapRle(ansId, idx, enc.width, enc.height, enc.rleBytes)
                }
            )

            val res = gemini.streamAnswer(
                apiKey = s.apiKey,
                primaryModel = s.primaryModel,
                fallbackModel = s.fallbackModel,
                thinkingLevel = s.thinkingLevel,
                masterSystemPrompt = s.masterSystemPrompt,
                subjectName = ctx.subjectName,
                subjectPrompt = ctx.subjectPrompt,
                subpromptInstruction = ctx.subpromptInstruction,
                questionText = questionText,
                wavBytes = wavBytes,
                historyTurns = historyTurns,
                onStatus = { st -> _queryState.update { it.copy(queryStatus = st) } },
                onTtft = { ms -> _queryState.update { it.copy(lastTtftMs = ms) } },
                onChunk = { chunk -> dispatcher.feedDelta(chunk) }
            )
            res.onSuccess { sr ->
                if (ansId != answerSeq - 1L) return@onSuccess
                if (sr.isSilence) {
                    _queryState.update {
                        it.copy(
                            feedItems = listOf(HybridFeedItem.TextBlock("Не расслышал")),
                            queryStatus = "Тишина / CMD:SILENCE"
                        )
                    }
                    sendDisplayText("Не расслышал")
                } else {
                    dispatcher.finish()
                    val tNow = System.currentTimeMillis()
                    val userText = questionText?.trim().orEmpty().ifBlank { "Голосовой вопрос" }
                    db.memoryDao().insertTurn(
                        ChatTurnEntity(chatId = chatId, role = "user", text = userText, createdAt = tNow)
                    )
                    db.memoryDao().insertTurn(
                        ChatTurnEntity(chatId = chatId, role = "model", text = sr.fullText, createdAt = tNow)
                    )
                    val curChat = db.memoryDao().getChatById(chatId)
                    val finalTitle = if (curChat != null && curChat.title == "Голосовой вопрос" && sr.fullText.isNotBlank()) {
                        sr.fullText.lineSequence().firstOrNull { it.isNotBlank() }?.take(28) ?: curChat.title
                    } else {
                        curChat?.title ?: chatTitle
                    }
                    if (curChat != null) {
                        db.memoryDao().updateChat(curChat.copy(title = finalTitle, updatedAt = tNow))
                    }
                    _queryState.update { it.copy(lastModelUsed = sr.modelUsed, queryStatus = "Готово") }
                    sendStreamEnd(ansId, ok = true, title = finalTitle)
                }
            }.onFailure { err ->
                if (ansId != answerSeq - 1L) return@onFailure
                val shortErr = err.message ?: "Обрыв сети / VPN"
                _queryState.update {
                    it.copy(
                        feedItems = listOf(HybridFeedItem.TextBlock(shortErr)),
                        queryStatus = shortErr
                    )
                }
                val errId = answerSeq++
                sendStreamStart(errId, 0L)
                sendStreamTextChunk(errId, shortErr)
                sendStreamEnd(errId, ok = false)
            }
        }
    }

    private fun generateSubpromptFromWav(subjectId: Int, subjectName: String?, wavBytes: ByteArray) {
        val s = _settings.value
        _queryState.update { it.copy(queryStatus = "Создание подпромпта...") }
        serviceScope.launch {
            val res = gemini.createSubpromptFromVoice(
                apiKey = s.apiKey,
                model = s.sttModel,
                subjectName = subjectName,
                wavBytes = wavBytes
            )
            res.onSuccess { gen ->
                val newId = db.contextDao().insertSubprompt(
                    SubpromptEntity(subjectId = subjectId, name = gen.shortName, instruction = gen.instruction)
                ).toInt()
                val updated = _settings.value.copy(activeSubjectId = subjectId, activeSubpromptId = newId)
                _settings.value = updated
                settingsStore.save(updated)
                _queryState.update { it.copy(queryStatus = "Создан подпромпт: ${gen.shortName}") }
            }.onFailure { err ->
                _queryState.update { it.copy(queryStatus = "Ошибка создания: ${err.message}") }
            }
        }
    }

    fun startConnection() {
        userWantsConnection = true
        mainHandler.removeCallbacks(reconnectRunnable)
        if (gatt != null) return
        startScanInternal()
    }

    fun stopConnection() {
        userWantsConnection = false
        mainHandler.removeCallbacks(reconnectRunnable)
        mainHandler.removeCallbacks(rssiPollRunnable)
        mainHandler.removeCallbacks(txWatchdogRunnable)
        stopScanInternal()
        disconnectInternal()
        _uiState.update {
            it.copy(
                connectionState = BleConnectionState.IDLE,
                statusText = "Отключено",
                isRecording = false,
                rssiDbm = null
            )
        }
        updateNotification("Отключено")
    }

    fun resetCounters() {
        synchronized(rxLock) {
            parser.resetCounters()
            seqTracker.reset()
        }
        _uiState.update {
            it.copy(rxPackets = 0, seqGaps = 0, seqDupes = 0, seqOutOfOrder = 0, crcErrors = 0)
        }
    }

    fun sendConfigSet(cfg: ProtocolCodec.DeviceConfig) {
        enqueueFrame(ProtocolCodec.TYPE_CONFIG_SET, ProtocolCodec.encodeConfigSet(cfg))
    }

    fun sendConfigGet() {
        enqueueFrame(ProtocolCodec.TYPE_CONFIG_GET, ByteArray(0))
    }

    fun sendTimeSync() {
        val nowMs = System.currentTimeMillis()
        val utcSec = nowMs / 1000L
        val tzMin = java.util.TimeZone.getDefault().getOffset(nowMs) / 60000
        enqueueFrame(ProtocolCodec.TYPE_TIME_SYNC, ProtocolCodec.encodeTimeSync(utcSec, tzMin))
    }

    fun sendUiLayoutSet(cfg: ProtocolCodec.UiLayoutConfig) {
        enqueueFrame(ProtocolCodec.TYPE_UI_LAYOUT_SET, ProtocolCodec.encodeUiLayout(cfg))
    }

    fun sendUiLayoutGet() {
        enqueueFrame(ProtocolCodec.TYPE_UI_LAYOUT_GET, ByteArray(0))
    }

    fun applyUiLayout(cfg: ProtocolCodec.UiLayoutConfig) {
        val clean = ProtocolCodec.sanitizeUiLayout(cfg)
        _uiLayout.value = clean
        settingsStore.saveUiLayout(clean)
        sendTimeSync()
        sendUiLayoutSet(clean)
        _queryState.update { it.copy(queryStatus = "UI-схема OLED применена") }
    }

    fun sendKeyboardConfigGet() {
        enqueueFrame(ProtocolCodec.TYPE_KEYBOARD_CONFIG_GET, ByteArray(0))
    }

    fun sendKeyboardConfigSet(cfg: ProtocolCodec.KeyboardConfig) {
        enqueueFrame(ProtocolCodec.TYPE_KEYBOARD_CONFIG_SET, ProtocolCodec.encodeKeyboardConfig(cfg))
    }

    fun applyKeyboardConfig(cfg: ProtocolCodec.KeyboardConfig) {
        val clean = ProtocolCodec.sanitizeKeyboardConfig(cfg)
        _keyboardConfig.value = clean
        settingsStore.saveKeyboardConfig(clean)
        sendKeyboardConfigSet(clean)
        _queryState.update { it.copy(queryStatus = "Клавиатура применена к плате") }
    }

    fun sendContextSync(activeSubjectId: Int, activeSubpromptId: Int, items: List<SubjectWithSubprompts>) {
        val payload = ProtocolCodec.encodeContextSync(activeSubjectId, activeSubpromptId, items)
        enqueueFrame(ProtocolCodec.TYPE_CONTEXT_SYNC, payload)
    }

    fun sendContextSelect(subjectId: Int, subpromptId: Int) {
        enqueueFrame(ProtocolCodec.TYPE_CONTEXT_SELECT, ProtocolCodec.encodeContextSelect(subjectId, subpromptId))
    }

    fun sendPromptPreview(autoSendSec: Int, text: String, onSent: (() -> Unit)? = null) {
        enqueueFrame(ProtocolCodec.TYPE_PROMPT_PREVIEW, ProtocolCodec.encodePromptPreview(autoSendSec, text), onSent)
    }

    fun sendStreamStart(answerId: Long, chatId: Long = 0L) {
        enqueueFrame(ProtocolCodec.TYPE_STREAM_START, ProtocolCodec.encodeStreamStart(answerId, chatId))
    }

    fun sendStreamTextChunk(answerId: Long, text: String) {
        val safeText = text
            .replace('—', '-')
            .replace('–', '-')
            .replace('«', '"')
            .replace('»', '"')
            .replace('•', '-')
        val bytes = safeText.toByteArray(Charsets.UTF_8)
        val maxData = ProtocolCodec.MAX_PAYLOAD_SIZE - 4
        var offset = 0
        while (offset < bytes.size) {
            var end = (offset + maxData).coerceAtMost(bytes.size)
            // Avoid splitting UTF-8 multibyte character
            while (end < bytes.size && (bytes[end].toInt() and 0xC0) == 0x80 && end > offset) {
                end--
            }
            val slice = bytes.copyOfRange(offset, end)
            // Reliable WRITE_TYPE_DEFAULT (with ACK) so zero text chunks are ever lost!
            enqueueFrame(
                ProtocolCodec.TYPE_STREAM_TEXT_CHUNK,
                ProtocolCodec.encodeStreamTextChunk(answerId, slice),
                preferNoResponse = false
            )
            offset = end
        }
    }

    fun sendStreamBitmapRle(
        answerId: Long,
        blockIdx: Int,
        width: Int,
        height: Int,
        rleBytes: ByteArray
    ) {
        val payload = ProtocolCodec.encodeStreamBitmapRle(answerId, blockIdx, width, height, rleBytes)
        // Reliable WRITE_TYPE_DEFAULT (with ACK) so zero bitmap blocks are ever lost!
        enqueueFrame(ProtocolCodec.TYPE_STREAM_BITMAP_RLE, payload, preferNoResponse = false)
    }

    fun sendStreamEnd(answerId: Long, ok: Boolean, title: String = "") {
        enqueueFrame(ProtocolCodec.TYPE_STREAM_END, ProtocolCodec.encodeStreamEnd(answerId, ok, title))
    }

    fun sendHistoryIndexSync(items: List<ChatSessionEntity> = _chats.value) {
        val entries = items.take(40).map {
            ProtocolCodec.HistoryIndexEntry(chatId = it.id.toLong(), pinned = it.pinned, title = it.title)
        }
        enqueueFrame(ProtocolCodec.TYPE_HISTORY_INDEX_SYNC, ProtocolCodec.encodeHistoryIndexSync(entries))
    }

    fun sendChatPinSet(chatId: Long, pinned: Boolean) {
        enqueueFrame(ProtocolCodec.TYPE_CHAT_PIN_SET, ProtocolCodec.encodeChatPinSet(chatId, pinned))
    }

    fun sendCacheLimitSet(limitKb: Int) {
        enqueueFrame(ProtocolCodec.TYPE_CACHE_LIMIT_SET, ProtocolCodec.encodeCacheLimitSet(limitKb))
    }

    fun sendNoteUpsert(noteId: Int, title: String, content: String) {
        val chunks = ProtocolCodec.encodeNoteUpsertChunks(noteId, title, content)
        for (c in chunks) {
            enqueueFrame(ProtocolCodec.TYPE_NOTE_UPSERT, c, preferNoResponse = false)
        }
    }

    fun sendNoteDelete(noteId: Int) {
        enqueueFrame(ProtocolCodec.TYPE_NOTE_DELETE, ProtocolCodec.encodeNoteDelete(noteId))
    }

    fun sendDisplayText(text: String) {
        val clipped = ProtocolCodec.trimUtf8(text, ProtocolCodec.MAX_PAYLOAD_SIZE)
        enqueueFrame(ProtocolCodec.TYPE_DISPLAY_TEXT, clipped)
    }

    private fun startScanInternal() {
        val adapter = btAdapter
        if (adapter == null || !adapter.isEnabled) {
            _uiState.update { it.copy(statusText = "Bluetooth выключен") }
            return
        }
        scanner = adapter.bluetoothLeScanner ?: return
        val filters = listOf(
            ScanFilter.Builder().setDeviceName(BleConstants.DEVICE_NAME).build(),
            ScanFilter.Builder().setServiceUuid(ParcelUuid(BleConstants.SERVICE_UUID)).build()
        )
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()

        stopScanInternal()
        isScanning = true
        _uiState.update { it.copy(connectionState = BleConnectionState.SCANNING, statusText = "Поиск ${BleConstants.DEVICE_NAME}...") }
        updateNotification("Поиск ${BleConstants.DEVICE_NAME}...")
        scanner?.startScan(filters, settings, scanCallback)
        mainHandler.postDelayed(scanTimeoutRunnable, 12000)
    }

    private fun stopScanInternal() {
        mainHandler.removeCallbacks(scanTimeoutRunnable)
        if (isScanning) {
            try { scanner?.stopScan(scanCallback) } catch (_: Exception) {}
            isScanning = false
        }
    }

    private fun connectDevice(device: BluetoothDevice, initialRssi: Int) {
        // Guarantee no lingering previous BluetoothGatt stays subscribed (prevents double notifications / dupes!)
        if (gatt != null) {
            disconnectInternal()
        }
        _uiState.update {
            it.copy(
                connectionState = BleConnectionState.CONNECTING,
                deviceName = device.name ?: BleConstants.DEVICE_NAME,
                rssiDbm = initialRssi,
                statusText = "Подключение..."
            )
        }
        gatt = device.connectGatt(this, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    private fun disconnectInternal() {
        val active = gatt
        cleanupGatt()
        try { active?.disconnect() } catch (_: Exception) {}
        try { active?.close() } catch (_: Exception) {}
    }

    private fun cleanupGatt() {
        mainHandler.removeCallbacks(rssiPollRunnable)
        mainHandler.removeCallbacks(txWatchdogRunnable)
        val old = gatt
        gatt = null
        lastCccdGatt = null
        rxChar = null
        negotiatedMtu = 23
        synchronized(txQueue) {
            txQueue.clear()
            txInFlight = false
            txInFlightCallback = null
        }
        synchronized(rxLock) {
            parser.reset()
            seqTracker.reset()
        }
        try { old?.close() } catch (_: Exception) {}
    }

    private fun enqueueFrame(
        type: Byte,
        payload: ByteArray,
        onSent: (() -> Unit)? = null,
        preferNoResponse: Boolean = false
    ) {
        if (gatt == null || rxChar == null) {
            Log.w(DIAG_TAG, "TX skip TYPE=0x%02X len=${payload.size} (not connected)".format(type.toInt() and 0xFF))
            return
        }
        val maxChunk = (negotiatedMtu - 3).coerceAtLeast(20)
        val seqUsed: Int
        val parts: Int
        synchronized(txQueue) {
            seqUsed = txSeq
            val frame = ProtocolCodec.buildFrame(type, txSeq, payload)
            txSeq = (txSeq + 1) and 0xFFFF
            var offset = 0
            var count = 0
            while (offset < frame.size) {
                val end = (offset + maxChunk).coerceAtMost(frame.size)
                val isLast = (end >= frame.size)
                txQueue.addLast(
                    QueuedTxChunk(
                        bytes = frame.copyOfRange(offset, end),
                        writeNoResponse = preferNoResponse && onSent == null,
                        onSent = if (isLast) onSent else null
                    )
                )
                offset = end
                count++
            }
            parts = count
        }
        Log.i(DIAG_TAG, "TX ENQ TYPE=0x%02X SEQ=$seqUsed payload=${payload.size}B parts=$parts".format(type.toInt() and 0xFF))
        drainTxQueue()
    }

    private fun drainTxQueue() {
        val activeGatt = gatt ?: return
        val targetChar = rxChar ?: return
        val item: QueuedTxChunk
        val remaining: Int
        synchronized(txQueue) {
            if (txInFlight || txQueue.isEmpty()) return
            item = txQueue.removeFirst()
            txInFlight = true
            txInFlightCallback = item.onSent
            remaining = txQueue.size
        }
        val chunk = item.bytes
        val canNoResp = (targetChar.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
        val writeType = if (item.writeNoResponse && canNoResp) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        mainHandler.removeCallbacks(txWatchdogRunnable)
        mainHandler.postDelayed(txWatchdogRunnable, TX_WATCHDOG_MS)

        val statusCode: Int
        val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            statusCode = activeGatt.writeCharacteristic(targetChar, chunk, writeType)
            statusCode == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            targetChar.value = chunk
            targetChar.writeType = writeType
            @Suppress("DEPRECATION")
            val ok = activeGatt.writeCharacteristic(targetChar)
            statusCode = if (ok) BluetoothGatt.GATT_SUCCESS else -1
            ok
        }
        Log.d(DIAG_TAG, "writeCharacteristic chunk=${chunk.size}B rem=$remaining started=$started code=$statusCode")
        if (!started) {
            mainHandler.removeCallbacks(txWatchdogRunnable)
            synchronized(txQueue) {
                txInFlight = false
                txInFlightCallback = null
                txQueue.addFirst(item)
            }
            mainHandler.postDelayed({ drainTxQueue() }, 30)
        }
    }

    private fun handleIncomingBytes(data: ByteArray) {
        val frames = ArrayList<ProtocolCodec.Frame>()
        val crcErrNow: Long
        synchronized(rxLock) {
            parser.feedBytes(data) { frame ->
                val res = seqTracker.check(frame.seq)
                when {
                    res.isDuplicate -> {
                        Log.w(TAG, "SEQ DUP DROPPED: expected=${res.expected} got=${res.received}")
                        return@feedBytes // STRICTLY drop duplicate frame so it NEVER enters PCM or handlers!
                    }
                    res.isOutOfOrder -> Log.w(TAG, "SEQ OOO/RESET: expected=${res.expected} got=${res.received}")
                    res.gapDelta > 0L -> Log.w(TAG, "SEQ GAP: expected=${res.expected} got=${res.received} delta=${res.gapDelta}")
                }
                frames.add(frame)
            }
            crcErrNow = parser.crcErrors
            val gaps = seqTracker.totalGaps
            val dupes = seqTracker.totalDuplicates
            val ooo = seqTracker.totalOutOfOrder
            val rxDelta = frames.size.toLong()
            if (rxDelta > 0 || crcErrNow != _uiState.value.crcErrors) {
                _uiState.update {
                    it.copy(
                        rxPackets = it.rxPackets + rxDelta,
                        seqGaps = gaps,
                        seqDupes = dupes,
                        seqOutOfOrder = ooo,
                        crcErrors = crcErrNow
                    )
                }
            }
        }
        for (frame in frames) {
            handleFrame(frame)
        }
    }

    private fun handleFrame(frame: ProtocolCodec.Frame) {
        when (frame.type) {
            ProtocolCodec.TYPE_SUBPROMPT_VOICE_START -> {
                if (frame.payload.size >= 2) {
                    val sId = (frame.payload[0].toInt() and 0xFF) or ((frame.payload[1].toInt() and 0xFF) shl 8)
                    pendingSubpromptSubjectId = sId
                }
            }

            ProtocolCodec.TYPE_AUDIO_START -> {
                val start = ProtocolCodec.decodeAudioStart(frame.payload) ?: return
                val sid: Long
                synchronized(pcmSamples) {
                    pcmSamples.clear()
                    currentSampleRate = start.sampleRate
                    currentCodec = start.codec
                    localSessionSeq++
                    sid = if (start.sessionId > 0L) start.sessionId else localSessionSeq
                    currentSessionId = sid
                    currentContinueChat = start.continueChat
                    currentTargetChatId = start.chatId
                    currentChunks = 0
                    currentBytes = 0
                    recStartMs = System.currentTimeMillis()
                }
                Log.i(DIAG_TAG, "AUDIO_START sid=$sid rate=${start.sampleRate} codec=${start.codec} block=${start.blockSamples} cont=${start.continueChat} chat=${start.chatId}")
                _uiState.update {
                    it.copy(
                        isRecording = true,
                        recSampleRate = start.sampleRate,
                        recChunks = 0,
                        recCompressedBytes = 0,
                        recDurationMs = 0,
                        recDroppedChunks = 0,
                        recCancelled = false
                    )
                }
                _events.tryEmit(BleDeviceEvent.AudioStarted(sid, start.continueChat, start.chatId))
            }

            ProtocolCodec.TYPE_AUDIO_CHUNK -> {
                val codecNow = synchronized(pcmSamples) { currentCodec }
                val decoded = if (codecNow == ProtocolCodec.AUDIO_CODEC_RAW_PCM_16) {
                    ImaAdpcmDecoder.decodeRawPcm16(frame.payload)
                } else {
                    ImaAdpcmDecoder.decodeChunk(frame.payload)
                }
                val chunksNow: Long
                val bytesNow: Long
                val durNow: Long
                synchronized(pcmSamples) {
                    for (s in decoded) pcmSamples.add(s)
                    currentChunks++
                    currentBytes += frame.payload.size
                    chunksNow = currentChunks
                    bytesNow = currentBytes
                    durNow = System.currentTimeMillis() - recStartMs
                }
                _uiState.update {
                    it.copy(
                        isRecording = true,
                        recChunks = chunksNow,
                        recCompressedBytes = bytesNow,
                        recDurationMs = durNow
                    )
                }
            }

            ProtocolCodec.TYPE_AUDIO_STOP -> {
                val stop = ProtocolCodec.decodeAudioStop(frame.payload) ?: return
                val sid: Long
                val rate: Int
                val codecNow: Int
                val sampleArray: ShortArray
                val isDuplicateStop: Boolean
                synchronized(pcmSamples) {
                    sid = if (stop.sessionId > 0L) stop.sessionId else currentSessionId
                    if (sid <= 0L || sid == processedStopSessionId) {
                        isDuplicateStop = true
                        rate = currentSampleRate
                        codecNow = currentCodec
                        sampleArray = ShortArray(0)
                    } else {
                        isDuplicateStop = false
                        processedStopSessionId = sid
                        rate = currentSampleRate
                        codecNow = currentCodec
                        sampleArray = ShortArray(pcmSamples.size) { pcmSamples[it] }
                        pcmSamples.clear()
                    }
                }
                if (isDuplicateStop) {
                    Log.w(DIAG_TAG, "Ignored duplicate AUDIO_STOP for sid=$sid")
                    return
                }

                val asSubprompt = pendingSubpromptSubjectId
                pendingSubpromptSubjectId = null
                var trimmedSamplesOut: ShortArray? = null
                var pcmStats = ImaAdpcmDecoder.PcmStats(0L, 0.0, 0, 0)
                var savedPath: String? = null
                var savedSize = 0L

                if (!stop.cancelled && sampleArray.isNotEmpty()) {
                    // Remove mechanical button clicks (50ms start / 90ms end if >450ms) + 15ms fades
                    val trimmed = ImaAdpcmDecoder.trimAndFadePcm(sampleArray, rate)
                    trimmedSamplesOut = trimmed
                    pcmStats = ImaAdpcmDecoder.computePcmStats(trimmed, rate)
                    val wavBytes = ImaAdpcmDecoder.pcmToWav(trimmed, rate)
                    val outFile = File(cacheDir, "last_recording.wav")
                    outFile.writeBytes(wavBytes)
                    savedPath = outFile.absolutePath
                    savedSize = wavBytes.size.toLong()
                }
                Log.i(DIAG_TAG, "AUDIO_STOP sid=$sid codec=$codecNow chunks=${stop.totalChunks} dur=${stop.durationMs}ms rms=${pcmStats.rms.toInt()} p98=${pcmStats.peak98} cancel=${stop.cancelled}")

                _uiState.update {
                    it.copy(
                        isRecording = false,
                        recChunks = stop.totalChunks,
                        recCompressedBytes = stop.totalBytes,
                        recDurationMs = stop.durationMs,
                        recDroppedChunks = stop.droppedChunks,
                        recCancelled = stop.cancelled,
                        lastWavPath = savedPath ?: it.lastWavPath,
                        lastWavSizeBytes = if (savedPath != null) savedSize else it.lastWavSizeBytes,
                        lastRecordedRms = if (savedPath != null) pcmStats.rms else it.lastRecordedRms
                    )
                }

                if (trimmedSamplesOut != null && !stop.cancelled) {
                    val cont = synchronized(pcmSamples) { currentContinueChat }
                    val cid = synchronized(pcmSamples) { currentTargetChatId }
                    _events.tryEmit(
                        BleDeviceEvent.AudioRecorded(sid, trimmedSamplesOut, rate, codecNow, pcmStats, asSubprompt, cont, cid)
                    )
                } else {
                    _events.tryEmit(BleDeviceEvent.AudioCancelled)
                }
            }

            ProtocolCodec.TYPE_AUDIO_CANCEL -> {
                pendingSubpromptSubjectId = null
                synchronized(pcmSamples) { pcmSamples.clear() }
                _uiState.update { it.copy(isRecording = false, recCancelled = true) }
                _events.tryEmit(BleDeviceEvent.AudioCancelled)
            }

            ProtocolCodec.TYPE_CONFIG_STATE -> {
                val cfg = ProtocolCodec.decodeConfigState(frame.payload) ?: return
                _uiState.update { it.copy(config = cfg, configSynced = true) }
                _events.tryEmit(BleDeviceEvent.ConfigSynced(cfg))
            }

            ProtocolCodec.TYPE_UI_LAYOUT_STATE -> {
                val lay = ProtocolCodec.decodeUiLayout(frame.payload) ?: return
                _uiLayout.value = lay
                settingsStore.saveUiLayout(lay)
            }

            ProtocolCodec.TYPE_CONTEXT_SELECT -> {
                val sel = ProtocolCodec.decodeContextSelect(frame.payload) ?: return
                _events.tryEmit(BleDeviceEvent.ContextSelected(sel.subjectId, sel.subpromptId))
            }

            ProtocolCodec.TYPE_PROMPT_CONFIRM -> {
                if (frame.payload.isNotEmpty()) {
                    _events.tryEmit(BleDeviceEvent.PromptConfirmed(frame.payload[0].toInt() != 0))
                }
            }

            ProtocolCodec.TYPE_TELEMETRY -> {
                val tel = ProtocolCodec.decodeTelemetry(frame.payload) ?: return
                _uiState.update {
                    it.copy(
                        uptimeSeconds = tel.uptimeSeconds,
                        psramFreeKb = tel.psramFreeKb,
                        rssiDbm = if (tel.rssiDbm != -128) tel.rssiDbm else it.rssiDbm,
                        batMv = tel.batMv,
                        batPct = tel.batPct
                    )
                }
            }

            ProtocolCodec.TYPE_HISTORY_LOAD_REQ -> {
                val reqChatId = ProtocolCodec.decodeHistoryLoadReq(frame.payload) ?: return
                Log.i(DIAG_TAG, "HISTORY_LOAD_REQ chatId=$reqChatId")
                if (reqChatId > 0L) {
                    openChatOnOled(reqChatId.toInt())
                }
            }

            ProtocolCodec.TYPE_CHAT_PIN_SET -> {
                val pin = ProtocolCodec.decodeChatPinSet(frame.payload) ?: return
                Log.i(DIAG_TAG, "CHAT_PIN_SET chatId=${pin.chatId} pinned=${pin.pinned}")
                serviceScope.launch {
                    db.memoryDao().setChatPinned(pin.chatId.toInt(), pin.pinned)
                }
            }

            ProtocolCodec.TYPE_TEXT_QUERY_SEND -> {
                val q = ProtocolCodec.decodeTextQuerySend(frame.payload) ?: return
                Log.i(DIAG_TAG, "TEXT_QUERY_SEND cont=${q.continueChat} prev=${q.fromPreview} chat=${q.chatId} len=${q.text.length}")
                pendingPreviewSessionId = 0L
                pendingPreviewText = null
                pendingPreviewContinue = false
                pendingPreviewChatId = 0L
                _queryState.update { it.copy(awaitingConfirm = false) }
                if (q.text.isNotBlank()) {
                    runStreamQuery(
                        questionText = q.text,
                        wavBytes = null,
                        continueChat = q.continueChat,
                        targetChatId = q.chatId
                    )
                }
            }

            ProtocolCodec.TYPE_KEYBOARD_CONFIG_STATE -> {
                val cfg = ProtocolCodec.decodeKeyboardConfig(frame.payload) ?: return
                _keyboardConfig.value = cfg
                settingsStore.saveKeyboardConfig(cfg)
            }
        }
    }

    private fun createNotificationChannel() {
        val mgr = getSystemService(NotificationManager::class.java)
        mgr.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Voice AI Cheat BLE", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Voice AI Cheat")
            .setContentText(text)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val mgr = getSystemService(NotificationManager::class.java)
        mgr.notify(NOTIFICATION_ID, buildNotification(text))
    }

    companion object {
        private const val TAG = "BleForegroundService"
        private const val DIAG_TAG = "VoiceAICheat"
        private const val TX_WATCHDOG_MS = 600L
        private const val CHANNEL_ID = "voice_ai_ble_channel"
        private const val NOTIFICATION_ID = 1001
    }
}
