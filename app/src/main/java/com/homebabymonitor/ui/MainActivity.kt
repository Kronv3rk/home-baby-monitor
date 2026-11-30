package com.homebabymonitor.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.homebabymonitor.MonitorBus
import com.homebabymonitor.MonitorService
import com.homebabymonitor.SessionDiagnostics
import com.homebabymonitor.Role
import com.homebabymonitor.core.LocalAddress
import com.homebabymonitor.core.PairingCode
import com.homebabymonitor.core.PairingLink
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

class MainActivity : ComponentActivity() {
    private val barcodeScan = registerForActivityResult(ScanContract()) { result ->
        if (result.contents != null) {
            val target = PairingLink.parse(result.contents)
            if (target == null) MonitorBus.mutate { it.copy(error = "Неверный QR-код") }
            else startSession(Role.PARENT, target.ip, target.code)
        }
    }
    private val cameraForQr = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) openQrScanner()
        else MonitorBus.mutate { it.copy(error = "Для сканирования нужен доступ к камере") }
    }
    private val cameraForVideoMode = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && MonitorBus.state.value.role == Role.BABY && MonitorBus.state.value.audioOnly)
            sendCommand(MonitorService.ACTION_VIDEO_MODE, false)
        else if (!granted) MonitorBus.mutate { it.copy(error = "Разрешите доступ к камере для видео") }
    }

    private fun changeVideoMode(audioOnly: Boolean) {
        if (MonitorBus.state.value.role != Role.BABY) return
        if (audioOnly || ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
            sendCommand(MonitorService.ACTION_VIDEO_MODE, audioOnly)
        else cameraForVideoMode.launch(Manifest.permission.CAMERA)
    }

    private fun openQrScanner() {
        barcodeScan.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            .setPrompt("Наведите камеру на QR-код").setBeepEnabled(false).setOrientationLocked(false))
    }
    private fun scanQr() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
            openQrScanner()
        else cameraForQr.launch(Manifest.permission.CAMERA)
    }
    private var pendingStart: (() -> Unit)? = null
    private var pendingRequired: List<String> = emptyList()
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val needed = pendingRequired
        if (needed.all { permission -> ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED }) {
            finishPermissionFlow()
        } else {
            val missing = needed.filter { permission ->
                ContextCompat.checkSelfPermission(this, permission) != PackageManager.PERMISSION_GRANTED
            }
            val text = when {
                Manifest.permission.CAMERA in missing -> "Для камеры нужны доступ к съёмке и микрофону"
                Manifest.permission.RECORD_AUDIO in missing -> "Разрешите доступ к микрофону"
                else -> "Разрешите поиск устройств поблизости"
            }
            MonitorBus.mutate { state -> state.copy(error = text) }
            pendingStart = null
        }
        pendingRequired = emptyList()
    }

    private fun requiredPermissions(forBaby: Boolean = true): List<String> = buildList {
        add(Manifest.permission.RECORD_AUDIO)
        if (forBaby) add(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.NEARBY_WIFI_DEVICES)
    }

    private fun startSession(role: Role, ip: String, pin: String, audioOnly: Boolean = false) {
        if (role == Role.PARENT && PairingCode.normalize(pin) == null) {
            MonitorBus.mutate { it.copy(error = "Введите код из 20 символов с экрана камеры") }
            return
        }
        if (role == Role.PARENT && ip.isNotBlank() && !LocalAddress.isPrivateIpv4(ip.trim())) {
            MonitorBus.mutate { it.copy(error = "Используйте локальный IPv4-адрес камеры (например, 192.168.1.15)") }
            return
        }
        val request = requiredPermissions(role == Role.BABY && !audioOnly)
        val action = {
            val intent = Intent(this, MonitorService::class.java).apply {
                this.action = if (role == Role.BABY) MonitorService.ACTION_BABY else MonitorService.ACTION_PARENT
                putExtra(MonitorService.EXTRA_IP, ip)
                putExtra(MonitorService.EXTRA_PIN, pin)
                putExtra(MonitorService.EXTRA_AUDIO_ONLY, audioOnly)
            }
            try {
                ContextCompat.startForegroundService(this, intent)
            } catch (error: IllegalStateException) {
                MonitorBus.mutate { it.copy(error = "Android запретил запуск камеры в фоне. Откройте приложение и повторите попытку.") }
            } catch (error: SecurityException) {
                MonitorBus.mutate { it.copy(error = "Android не разрешил запуск камеры или микрофона. Проверьте разрешения.") }
            }
        }
        val missing = request.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        pendingStart = action
        pendingRequired = request
        if (missing.isEmpty()) finishPermissionFlow()
        else permissions.launch(missing.toTypedArray())
    }

    private val notifyPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val start = pendingStart
        pendingStart = null
        if (granted) start?.invoke()
        else MonitorBus.mutate { state ->
            state.copy(error = "Разрешите уведомления, чтобы получать сигналы о потере связи")
        }
    }

    private fun finishPermissionFlow() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            // Ask before launching the camera/microphone FGS, while the activity is visible.
            notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            val start = pendingStart
            pendingStart = null
            start?.invoke()
        }
    }

    private fun sendCommand(action: String, value: Boolean? = null, incidentToken: String? = null) {
        try {
            startService(Intent(this, MonitorService::class.java).apply {
                this.action = action
                if (value != null) putExtra(MonitorService.EXTRA_VALUE, value)
                if (incidentToken != null) putExtra(MonitorService.EXTRA_INCIDENT_TOKEN, incidentToken)
            })
        } catch (error: IllegalStateException) {
            MonitorBus.mutate { it.copy(error = "Android ограничил фоновую работу приложения.") }
        } catch (error: SecurityException) {
            MonitorBus.mutate { it.copy(error = "Недостаточно разрешений для управления камерой.") }
        }
    }

    override fun onStop() {
        if (MonitorBus.state.value.role == Role.PARENT && MonitorBus.state.value.talking)
            sendCommand(MonitorService.ACTION_TALK, false)
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (MonitorBus.state.value.role == null &&
            runCatching { SessionDiagnostics.recoverInterrupted(this) }.getOrDefault(false)) {
            MonitorBus.mutate { it.copy(error = "Предыдущий сеанс прерван. Запустите наблюдение заново.") }
        }
        enableEdgeToEdge()
        setContent {
            val state by MonitorBus.state.collectAsStateWithLifecycle()
            val dark = isSystemInDarkTheme()
            val colors = remember(dark) { monitorColorScheme(dark) }
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            MaterialTheme(colorScheme = colors) {
                val canShareCrashReport = remember { CrashDiagnostics.available(this@MainActivity) }
                MonitorScreen(state,
                    crashAvailable = canShareCrashReport,
                    shareCrash = {
                        lifecycleScope.launch {
                            try {
                                val uri = withContext(Dispatchers.IO) {
                                    CrashDiagnostics.prepareReport(this@MainActivity)
                                }
                                if (uri != null) CrashDiagnostics.shareReport(this@MainActivity, uri)
                                else MonitorBus.mutate { it.copy(error = "Android не сохранил сведения о сбое") }
                            } catch (error: Exception) {
                                MonitorBus.mutate { it.copy(error = "Не удалось подготовить отчёт: ${error.message}") }
                            }
                        }
                    },
                    shareDiagnostics = {
                        lifecycleScope.launch {
                            try {
                                val uri = withContext(Dispatchers.IO) {
                                    SessionDiagnostics.prepareReport(this@MainActivity)
                                }
                                SessionDiagnostics.shareReport(this@MainActivity, uri)
                            } catch (_: Exception) {
                                MonitorBus.mutate { it.copy(error = "Не удалось экспортировать диагностику") }
                            }
                        }
                    },
                    startBaby = { audioOnly -> startSession(Role.BABY, "", "", audioOnly) },
                    startParent = { ip, pin -> startSession(Role.PARENT, ip, pin) },
                    scanQr = { scanQr() },
                    stop = { sendCommand(MonitorService.ACTION_STOP) },
                    revokeAccess = { sendCommand(MonitorService.ACTION_REVOKE_ACCESS) },
                    backgroundSession = { moveTaskToBack(true) },
                    acknowledgeAlert = { token -> sendCommand(MonitorService.ACTION_ACK_ALERT, incidentToken = token) },
                    talk = { on -> sendCommand(MonitorService.ACTION_TALK, on) },
                    night = { on -> sendCommand(MonitorService.ACTION_NIGHT, on) },
                    torch = { on -> sendCommand(MonitorService.ACTION_TORCH, on) },
                    changeVideoMode = ::changeVideoMode,
                    cameraMic = { enabled -> sendCommand(MonitorService.ACTION_CAMERA_MIC, enabled) },
                    speaker = { enabled -> sendCommand(MonitorService.ACTION_SPEAKER, enabled) },
                    playbackVolume = { volume ->
                        startService(Intent(this, MonitorService::class.java).apply {
                            action = MonitorService.ACTION_PLAYBACK_VOLUME
                            putExtra(MonitorService.EXTRA_VOLUME, volume)
                        })
                    },
                    musicVolume = { volume ->
                        startService(Intent(this, MonitorService::class.java).apply {
                            action = MonitorService.ACTION_MUSIC_VOLUME
                            putExtra(MonitorService.EXTRA_VOLUME, volume)
                        })
                    },
                    quality = { profile ->
                        startService(Intent(this, MonitorService::class.java).apply {
                            action = MonitorService.ACTION_QUALITY
                            putExtra(MonitorService.EXTRA_PROFILE, profile.name)
                        })
                    },
                    music = { sound, minutes, volume ->
                        startService(Intent(this, MonitorService::class.java).apply {
                            action = MonitorService.ACTION_MUSIC
                            putExtra(MonitorService.EXTRA_SOUND, sound.name)
                            putExtra(MonitorService.EXTRA_DURATION, minutes)
                            putExtra(MonitorService.EXTRA_VOLUME, volume)
                        })
                    }
                )
            }
        }
    }
}
