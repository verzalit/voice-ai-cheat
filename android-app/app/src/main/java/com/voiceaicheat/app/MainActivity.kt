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
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import com.voiceaicheat.app.ble.BleConnectionState
import com.voiceaicheat.app.ble.BleForegroundService
import com.voiceaicheat.app.ble.BleUiState
import com.voiceaicheat.app.ble.QueryUiState
import com.voiceaicheat.app.data.AppSettings
import com.voiceaicheat.app.data.ChatSessionEntity
import com.voiceaicheat.app.data.OfflineNoteEntity
import com.voiceaicheat.app.data.SubjectWithSubprompts
import com.voiceaicheat.app.protocol.ProtocolCodec
import com.voiceaicheat.app.render.RenderFonts
import com.voiceaicheat.app.ui.components.AmoledGlassBackdrop
import com.voiceaicheat.app.ui.components.FloatingGlassNavBar
import com.voiceaicheat.app.ui.components.GlassNavItem
import com.voiceaicheat.app.ui.screens.HomeScreen
import com.voiceaicheat.app.ui.screens.MemoryScreen
import com.voiceaicheat.app.ui.screens.SettingsScreen
import com.voiceaicheat.app.ui.screens.SubjectsScreen
import com.voiceaicheat.app.ui.theme.VoiceAiGlassTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Thin reactive UI layer bound to BleForegroundService (single source of truth).
 * All AI queries, DB observation, settings, and feed state survive Activity recreation / floating windows.
 */
class MainActivity : ComponentActivity() {

    private val bleServiceState = mutableStateOf<BleForegroundService?>(null)
    private var serviceBound = false

    private val fallbackBle = MutableStateFlow(BleUiState())
    private val fallbackQuery = MutableStateFlow(QueryUiState())
    private val fallbackSettings = MutableStateFlow(AppSettings())
    private val fallbackSubjects = MutableStateFlow<List<SubjectWithSubprompts>>(emptyList())
    private val fallbackUiLayout = MutableStateFlow(ProtocolCodec.UiLayoutConfig())
    private val fallbackKeyboardConfig = MutableStateFlow(ProtocolCodec.KeyboardConfig())
    private val fallbackChats = MutableStateFlow<List<ChatSessionEntity>>(emptyList())
    private val fallbackNotes = MutableStateFlow<List<OfflineNoteEntity>>(emptyList())
    private val fallbackActiveChatId = MutableStateFlow<Int?>(null)

    private val permissionsGranted = mutableStateOf(false)
    private var currentTab by mutableIntStateOf(0)

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val svc = (binder as? BleForegroundService.LocalBinder)?.getService()
            bleServiceState.value = svc
            serviceBound = (svc != null)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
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

        permissionsGranted.value = hasRequiredPermissions()
        if (permissionsGranted.value) {
            startAndBindBleService()
        }

        val navItems = listOf(
            GlassNavItem("Главная", Icons.Rounded.Home),
            GlassNavItem("Память", Icons.Rounded.DateRange),
            GlassNavItem("Предметы", Icons.AutoMirrored.Rounded.List),
            GlassNavItem("Настройки", Icons.Rounded.Settings)
        )

        setContent {
            val svc = bleServiceState.value
            val bleState by (svc?.uiState ?: fallbackBle).collectAsState()
            val queryState by (svc?.queryState ?: fallbackQuery).collectAsState()
            val appSettings by (svc?.settings ?: fallbackSettings).collectAsState()
            val subjects by (svc?.subjects ?: fallbackSubjects).collectAsState()
            val uiLayout by (svc?.uiLayout ?: fallbackUiLayout).collectAsState()
            val keyboardConfig by (svc?.keyboardConfig ?: fallbackKeyboardConfig).collectAsState()
            val chats by (svc?.chats ?: fallbackChats).collectAsState()
            val notes by (svc?.notes ?: fallbackNotes).collectAsState()
            val activeChatId by (svc?.activeChatId ?: fallbackActiveChatId).collectAsState()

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
                                queryStatus = queryState.queryStatus,
                                modelBadge = formatModelBadge(queryState.lastModelUsed, queryState.lastTtftMs),
                                lastQuestion = queryState.lastQuestion,
                                awaitingConfirm = queryState.awaitingConfirm,
                                feedItems = queryState.feedItems,
                                onConfirmPendingQuery = { bleServiceState.value?.confirmPendingQuery() },
                                onRequestPermissions = { requestRequiredPermissions() },
                                onConnect = {
                                    if (!serviceBound) startAndBindBleService()
                                    bleServiceState.value?.startConnection()
                                },
                                onDisconnect = { bleServiceState.value?.stopConnection() },
                                onResetCounters = { bleServiceState.value?.resetCounters() },
                                onSelectContext = { sId, spId -> bleServiceState.value?.selectContext(sId, spId) },
                                onSendTextQuestion = { q -> bleServiceState.value?.sendTextQuestion(q) }
                            )

                            1 -> MemoryScreen(
                                chats = chats,
                                notes = notes,
                                activeChatId = activeChatId,
                                cacheLimitKb = appSettings.chatCacheLimitKb,
                                isBoardReady = bleState.connectionState == BleConnectionState.READY,
                                observeChatTurns = { chatId ->
                                    bleServiceState.value?.observeChatTurns(chatId) ?: emptyFlow()
                                },
                                onOpenChatOnOled = { chatId -> bleServiceState.value?.openChatOnOled(chatId) },
                                onTogglePinChat = { chatId -> bleServiceState.value?.togglePinChat(chatId) },
                                onDeleteChat = { chatId -> bleServiceState.value?.deleteChat(chatId) },
                                onApplyCacheLimitKb = { kb -> bleServiceState.value?.setChatCacheLimitKb(kb) },
                                onSaveNote = { note -> bleServiceState.value?.saveNote(note) },
                                onDeleteNote = { note -> bleServiceState.value?.deleteNote(note) },
                                onSyncAllNotes = { bleServiceState.value?.syncAllNotesToEsp32() }
                            )

                            2 -> SubjectsScreen(
                                subjects = subjects,
                                dictatingSubjectId = queryState.dictatingSubjectId,
                                onSaveSubject = { entity -> bleServiceState.value?.saveSubject(entity) },
                                onDeleteSubject = { entity -> bleServiceState.value?.deleteSubject(entity) },
                                onSaveSubprompt = { sp -> bleServiceState.value?.saveSubprompt(sp) },
                                onDeleteSubprompt = { sp -> bleServiceState.value?.deleteSubprompt(sp) },
                                onToggleDictateSubprompt = { sId, sName ->
                                    if (ContextCompat.checkSelfPermission(
                                            this@MainActivity,
                                            Manifest.permission.RECORD_AUDIO
                                        ) != PackageManager.PERMISSION_GRANTED
                                    ) {
                                        requestRequiredPermissions()
                                    } else {
                                        bleServiceState.value?.togglePhoneDictateSubprompt(sId, sName)
                                    }
                                }
                            )

                            else -> SettingsScreen(
                                settings = appSettings,
                                bleState = bleState,
                                uiLayout = uiLayout,
                                subjects = subjects,
                                keyboardConfig = keyboardConfig,
                                onSaveSettings = { updated -> bleServiceState.value?.saveSettings(updated) },
                                onApplyBoardConfig = { cfg -> bleServiceState.value?.applyBoardConfig(cfg) },
                                onApplyUiLayout = { lay -> bleServiceState.value?.applyUiLayout(lay) },
                                onApplyKeyboardConfig = { cfg -> bleServiceState.value?.applyKeyboardConfig(cfg) },
                                onApplyCacheLimitKb = { kb -> bleServiceState.value?.setChatCacheLimitKb(kb) }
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
        if (serviceBound) {
            unbindService(serviceConnection)
            serviceBound = false
        }
        super.onDestroy()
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
