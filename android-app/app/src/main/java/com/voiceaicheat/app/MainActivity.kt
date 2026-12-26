package com.voiceaicheat.app

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import com.voiceaicheat.app.ble.BleForegroundService
import com.voiceaicheat.app.ble.BleUiState
import com.voiceaicheat.app.ui.Stage1Screen
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {

    private val bleServiceState = mutableStateOf<BleForegroundService?>(null)
    private var serviceBound = false
    private val fallbackState = MutableStateFlow(BleUiState())
    private val permissionsGranted = mutableStateOf(false)

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            bleServiceState.value = (binder as? BleForegroundService.LocalBinder)?.getService()
            serviceBound = true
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
        if (ok) {
            startAndBindBleService()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        permissionsGranted.value = hasRequiredPermissions()
        if (permissionsGranted.value) {
            startAndBindBleService()
        }

        setContent {
            val activeService = bleServiceState.value
            val state by (activeService?.uiState ?: fallbackState).collectAsState()
            MaterialTheme(colorScheme = darkColorScheme()) {
                Stage1Screen(
                    state = state,
                    permissionsGranted = permissionsGranted.value,
                    onRequestPermissions = { requestRequiredPermissions() },
                    onConnect = {
                        if (!serviceBound) startAndBindBleService()
                        bleServiceState.value?.startConnection()
                    },
                    onDisconnect = { bleServiceState.value?.stopConnection() },
                    onResetCounters = { bleServiceState.value?.resetCounters() },
                    onApplyConfig = { cfg -> bleServiceState.value?.sendConfigSet(cfg) },
                    onSendText = { txt -> bleServiceState.value?.sendDisplayText(txt) }
                )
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

    private fun requiredPermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.POST_NOTIFICATIONS
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT
            )
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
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
