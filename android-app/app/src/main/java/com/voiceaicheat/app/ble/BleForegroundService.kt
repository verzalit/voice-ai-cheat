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
import com.voiceaicheat.app.data.SubjectWithSubprompts
import com.voiceaicheat.app.protocol.ProtocolCodec
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.ArrayDeque

enum class BleConnectionState {
    IDLE, SCANNING, CONNECTING, CONNECTED, READY
}

sealed class BleDeviceEvent {
    data class AudioRecorded(
        val rawSamples: ShortArray,
        val sampleRate: Int,
        val stats: ImaAdpcmDecoder.PcmStats,
        val asSubpromptSubjectId: Int?
    ) : BleDeviceEvent()
    data object AudioCancelled : BleDeviceEvent()
    data class ContextSelected(val subjectId: Int, val subpromptId: Int) : BleDeviceEvent()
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

@SuppressLint("MissingPermission")
class BleForegroundService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): BleForegroundService = this@BleForegroundService
    }

    private val binder = LocalBinder()
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _uiState = MutableStateFlow(BleUiState())
    val uiState: StateFlow<BleUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<BleDeviceEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<BleDeviceEvent> = _events.asSharedFlow()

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

    private val txQueue = ArrayDeque<ByteArray>()
    private var txInFlight = false
    private val txWatchdogRunnable = Runnable {
        val hadStall: Boolean
        synchronized(txQueue) {
            hadStall = txInFlight
            if (txInFlight) {
                txInFlight = false
            }
        }
        if (hadStall) {
            Log.w(DIAG_TAG, "TX WATCHDOG: onCharacteristicWrite timeout (600ms), forcing txInFlight=false")
            drainTxQueue()
        }
    }

    private val pcmSamples = ArrayList<Short>(16000 * 10)
    private var currentSampleRate = 16000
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

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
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
            if (status == BluetoothGatt.GATT_SUCCESS) {
                negotiatedMtu = mtu
                mainHandler.post { _uiState.update { it.copy(mtu = mtu) } }
            }
            gatt.discoverServices()
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) return
            val service = gatt.getService(BleConstants.SERVICE_UUID)
            val txChar = service?.getCharacteristic(BleConstants.TX_CHAR_UUID)
            rxChar = service?.getCharacteristic(BleConstants.RX_CHAR_UUID)
            if (txChar == null || rxChar == null) {
                gatt.disconnect()
                return
            }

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
            if (status == BluetoothGatt.GATT_SUCCESS) {
                mainHandler.post { _uiState.update { it.copy(txPhy = txPhy, rxPhy = rxPhy) } }
            }
        }

        override fun onReadRemoteRssi(gatt: BluetoothGatt, rssi: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                mainHandler.post { _uiState.update { it.copy(rssiDbm = rssi) } }
            }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            if (characteristic.uuid == BleConstants.TX_CHAR_UUID) handleIncomingBytes(value)
        }

        @Deprecated("Deprecated on API 33+")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU &&
                characteristic.uuid == BleConstants.TX_CHAR_UUID
            ) {
                characteristic.value?.let { handleIncomingBytes(it) }
            }
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            mainHandler.removeCallbacks(txWatchdogRunnable)
            Log.d(DIAG_TAG, "onCharacteristicWrite status=$status")
            synchronized(txQueue) { txInFlight = false }
            drainTxQueue()
        }
    }

    override fun onCreate() {
        super.onCreate()
        val mgr = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        btAdapter = mgr.adapter
        createNotificationChannel()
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
        userWantsConnection = false
        mainHandler.removeCallbacksAndMessages(null)
        stopScanInternal()
        disconnectInternal()
        super.onDestroy()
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

    fun sendContextSync(activeSubjectId: Int, activeSubpromptId: Int, items: List<SubjectWithSubprompts>) {
        val payload = ProtocolCodec.encodeContextSync(activeSubjectId, activeSubpromptId, items)
        enqueueFrame(ProtocolCodec.TYPE_CONTEXT_SYNC, payload)
    }

    fun sendContextSelect(subjectId: Int, subpromptId: Int) {
        enqueueFrame(ProtocolCodec.TYPE_CONTEXT_SELECT, ProtocolCodec.encodeContextSelect(subjectId, subpromptId))
    }

    fun sendPromptPreview(autoSendSec: Int, text: String) {
        enqueueFrame(ProtocolCodec.TYPE_PROMPT_PREVIEW, ProtocolCodec.encodePromptPreview(autoSendSec, text))
    }

    fun sendStreamStart(answerId: Long) {
        enqueueFrame(ProtocolCodec.TYPE_STREAM_START, ProtocolCodec.encodeStreamStart(answerId))
    }

    fun sendStreamTextChunk(answerId: Long, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val maxData = ProtocolCodec.MAX_PAYLOAD_SIZE - 4
        var offset = 0
        while (offset < bytes.size) {
            var end = (offset + maxData).coerceAtMost(bytes.size)
            // Avoid splitting UTF-8 multibyte character
            while (end < bytes.size && (bytes[end].toInt() and 0xC0) == 0x80 && end > offset) {
                end--
            }
            val slice = bytes.copyOfRange(offset, end)
            enqueueFrame(ProtocolCodec.TYPE_STREAM_TEXT_CHUNK, ProtocolCodec.encodeStreamTextChunk(answerId, slice))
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
        enqueueFrame(ProtocolCodec.TYPE_STREAM_BITMAP_RLE, payload)
    }

    fun sendStreamEnd(answerId: Long, ok: Boolean) {
        enqueueFrame(ProtocolCodec.TYPE_STREAM_END, ProtocolCodec.encodeStreamEnd(answerId, ok))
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
        active?.disconnect()
        active?.close()
    }

    private fun cleanupGatt() {
        mainHandler.removeCallbacks(rssiPollRunnable)
        mainHandler.removeCallbacks(txWatchdogRunnable)
        val old = gatt
        gatt = null
        rxChar = null
        negotiatedMtu = 23
        synchronized(txQueue) {
            txQueue.clear()
            txInFlight = false
        }
        synchronized(rxLock) {
            parser.reset()
            seqTracker.reset()
        }
        try { old?.close() } catch (_: Exception) {}
    }

    private fun enqueueFrame(type: Byte, payload: ByteArray) {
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
                txQueue.addLast(frame.copyOfRange(offset, end))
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
        val chunk: ByteArray
        val remaining: Int
        synchronized(txQueue) {
            if (txInFlight || txQueue.isEmpty()) return
            chunk = txQueue.removeFirst()
            txInFlight = true
            remaining = txQueue.size
        }
        mainHandler.removeCallbacks(txWatchdogRunnable)
        mainHandler.postDelayed(txWatchdogRunnable, TX_WATCHDOG_MS)

        val statusCode: Int
        val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            statusCode = activeGatt.writeCharacteristic(targetChar, chunk, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
            statusCode == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            targetChar.value = chunk
            targetChar.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            @Suppress("DEPRECATION")
            val ok = activeGatt.writeCharacteristic(targetChar)
            statusCode = if (ok) BluetoothGatt.GATT_SUCCESS else -1
            ok
        }
        Log.d(DIAG_TAG, "writeCharacteristic chunk=${chunk.size}B rem=$remaining started=$started code=$statusCode")
        if (!started) {
            mainHandler.removeCallbacks(txWatchdogRunnable)
            synchronized(txQueue) { txInFlight = false }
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
                    res.isDuplicate -> Log.w(TAG, "SEQ DUP: expected=${res.expected} got=${res.received}")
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
                synchronized(pcmSamples) {
                    pcmSamples.clear()
                    currentSampleRate = start.sampleRate
                    currentChunks = 0
                    currentBytes = 0
                    recStartMs = System.currentTimeMillis()
                }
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
            }

            ProtocolCodec.TYPE_AUDIO_CHUNK -> {
                val decoded = ImaAdpcmDecoder.decodeChunk(frame.payload)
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
                val asSubprompt = pendingSubpromptSubjectId
                pendingSubpromptSubjectId = null
                var rawSamplesOut: ShortArray? = null
                var rateOut = 16000
                var pcmStats = ImaAdpcmDecoder.PcmStats(0L, 0.0, 0, 0)
                var savedPath: String? = null
                var savedSize = 0L

                if (!stop.cancelled) {
                    val sampleArray: ShortArray
                    val rate: Int
                    synchronized(pcmSamples) {
                        sampleArray = ShortArray(pcmSamples.size) { pcmSamples[it] }
                        rate = currentSampleRate
                    }
                    if (sampleArray.isNotEmpty()) {
                        rawSamplesOut = sampleArray
                        rateOut = rate
                        pcmStats = ImaAdpcmDecoder.computePcmStats(sampleArray, rate)
                        val wavBytes = ImaAdpcmDecoder.pcmToWav(sampleArray, rate)
                        val outFile = File(cacheDir, "last_recording.wav")
                        outFile.writeBytes(wavBytes)
                        savedPath = outFile.absolutePath
                        savedSize = wavBytes.size.toLong()
                    }
                }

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

                if (rawSamplesOut != null && !stop.cancelled) {
                    _events.tryEmit(BleDeviceEvent.AudioRecorded(rawSamplesOut, rateOut, pcmStats, asSubprompt))
                } else {
                    _events.tryEmit(BleDeviceEvent.AudioCancelled)
                }
            }

            ProtocolCodec.TYPE_AUDIO_CANCEL -> {
                pendingSubpromptSubjectId = null
                _uiState.update { it.copy(isRecording = false, recCancelled = true) }
                _events.tryEmit(BleDeviceEvent.AudioCancelled)
            }

            ProtocolCodec.TYPE_CONFIG_STATE -> {
                val cfg = ProtocolCodec.decodeConfigState(frame.payload) ?: return
                _uiState.update { it.copy(config = cfg, configSynced = true) }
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
                        rssiDbm = if (tel.rssiDbm != -128) tel.rssiDbm else it.rssiDbm
                    )
                }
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
