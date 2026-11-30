package com.homebabymonitor

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.*
import android.util.Log
import androidx.core.content.edit
import androidx.core.net.toUri
import com.homebabymonitor.core.PairingCode
import com.homebabymonitor.core.VideoQuality
import com.homebabymonitor.core.VideoEndpointLimit
import com.homebabymonitor.core.VideoCodecBudgets
import com.homebabymonitor.core.VideoCodecProfiles
import com.homebabymonitor.core.ReceptionHealth
import com.homebabymonitor.core.SleepSound
import com.homebabymonitor.core.SleepCommand
import com.homebabymonitor.audio.SleepAudioPlayer
import com.homebabymonitor.core.SessionWatchdog
import com.homebabymonitor.core.SessionWakeLease
import com.homebabymonitor.core.SessionEvent
import com.homebabymonitor.core.CleanupSequence
import com.homebabymonitor.core.IncidentAlarmController
import com.homebabymonitor.core.CaptureRecoveryGate
import com.homebabymonitor.core.LocalAddress
import com.homebabymonitor.core.WireMessage
import com.homebabymonitor.net.BabyBeacon
import com.homebabymonitor.net.BabySignalServer
import com.homebabymonitor.net.LocalIp
import com.homebabymonitor.net.WifiRoute
import com.homebabymonitor.net.ParentConnector
import com.homebabymonitor.net.SignalPipe
import com.homebabymonitor.rtc.RtcEngine
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Service must be launched while the user can see an activity (Android 14+ camera/mic rule). */
class MonitorService : Service() {
    companion object {
        const val ACTION_BABY = "com.homebabymonitor.START_BABY"
        const val ACTION_PARENT = "com.homebabymonitor.START_PARENT"
        const val ACTION_STOP = "com.homebabymonitor.STOP"
        const val ACTION_TALK = "com.homebabymonitor.TALK"
        const val ACTION_NIGHT = "com.homebabymonitor.NIGHT"
        const val ACTION_TORCH = "com.homebabymonitor.TORCH"
        const val ACTION_QUALITY = "com.homebabymonitor.QUALITY"
        const val ACTION_VIDEO_MODE = "com.homebabymonitor.VIDEO_MODE"
        const val ACTION_CAMERA_MIC = "com.homebabymonitor.CAMERA_MIC"
        const val ACTION_SPEAKER = "com.homebabymonitor.SPEAKER"
        const val ACTION_PLAYBACK_VOLUME = "com.homebabymonitor.PLAYBACK_VOLUME"
        const val ACTION_MUSIC_VOLUME = "com.homebabymonitor.MUSIC_VOLUME"
        const val ACTION_MUSIC = "com.homebabymonitor.MUSIC"
        const val ACTION_ACK_ALERT = "com.homebabymonitor.ACK_ALERT"
        const val ACTION_REVOKE_ACCESS = "com.homebabymonitor.REVOKE_ACCESS"
        const val EXTRA_INCIDENT_TOKEN = "incident_token"
        const val EXTRA_PROFILE = "profile"
        const val EXTRA_SOUND = "sound"
        const val EXTRA_DURATION = "duration"
        const val EXTRA_VOLUME = "volume"
        const val EXTRA_IP = "ip"
        const val EXTRA_PIN = "pin"
        const val EXTRA_VALUE = "value"
        const val EXTRA_AUDIO_ONLY = "audio_only"
        private const val MAIN_CHANNEL = "home_baby_running"
        private const val ALERT_CHANNEL = "home_baby_alerts"
        private const val NOTIFY_RUNNING = 102
    }

    @Volatile private var role: Role? = null
    private var engine: RtcEngine? = null
    private var beacon: BabyBeacon? = null
    private var server: BabySignalServer? = null
    private val babyNetworkLock = Any()
    private var babyRoute: WifiRoute? = null
    private var babyTransportGeneration = 0L
    private var connector: ParentConnector? = null
    @Volatile private var pipe: SignalPipe? = null
    private var ticker: ScheduledExecutorService? = null
    private val watchdog = SessionWatchdog()
    private val incidentAlarm = IncidentAlarmController()
    private val incidentLock = Any()
    private var lastAudioReconnectAt: Long? = null
    private var audioReconnectAttempts = 0
    @Volatile private var captureRepairPending = false
    private val running = AtomicBoolean(false)
    private val wifiHandler = Handler(Looper.getMainLooper())
    private var wifiRetry: Runnable? = null
    private var mediaStarted = false
    @Volatile private var sessionRecorded = false
    private val iceConnected = AtomicBoolean(false)
    private var wakeLease: SessionWakeLease? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var torchOn = false
    private fun settings() = getSharedPreferences("monitor-settings", Context.MODE_PRIVATE)
    private val sleepPlayer by lazy { SleepAudioPlayer { error -> MonitorBus.mutate { it.copy(error = error) } } }
    private var formerAudioMode: Int? = null
    private var formerSpeakerphone: Boolean? = null

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        setupNotifications()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!running.get() && intent?.action !in setOf(ACTION_BABY, ACTION_PARENT)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_BABY -> launch(Role.BABY, "", "", intent.getBooleanExtra(EXTRA_AUDIO_ONLY, false))
            ACTION_PARENT -> launch(Role.PARENT, intent.getStringExtra(EXTRA_IP).orEmpty(), intent.getStringExtra(EXTRA_PIN).orEmpty())
            ACTION_TALK -> {
                val value = intent.getBooleanExtra(EXTRA_VALUE, false)
                val enabled = value && role == Role.PARENT && MonitorBus.state.value.connected
                engine?.setTalking(enabled)
                MonitorBus.mutate { it.copy(talking = enabled) }
            }
            ACTION_NIGHT -> {
                val value = intent.getBooleanExtra(EXTRA_VALUE, false)
                if (role == Role.PARENT) engine?.sendControl("NIGHT:${if (value) 1 else 0}")
                else if (role == Role.BABY) updateNight(value)
            }
            ACTION_TORCH -> {
                val value = intent.getBooleanExtra(EXTRA_VALUE, false)
                if (role == Role.PARENT) engine?.sendControl("TORCH:${if (value) 1 else 0}")
                else if (role == Role.BABY) updateTorch(value)
            }
            ACTION_QUALITY -> {
                val value = intent.getStringExtra(EXTRA_PROFILE)?.let(VideoQuality::fromWire)
                if (role == Role.BABY && !MonitorBus.state.value.audioOnly && value != null) {
                    settings().edit { putString("camera-quality", value.name) }
                    engine?.setQuality(value)
                    MonitorBus.mutate { it.copy(videoQuality = value.name, actualVideoQuality = engine?.activeQuality()?.name.orEmpty()) }
                    engine?.sendControl("QUALITY_STATUS:${value.name}:${engine?.activeQuality()?.name.orEmpty()}")
                }
            }
            ACTION_VIDEO_MODE -> if (role == Role.BABY && intent.hasExtra(EXTRA_VALUE)) {
                changeLocalVideoMode(intent.getBooleanExtra(EXTRA_VALUE, false))
            }
            ACTION_CAMERA_MIC -> if (role == Role.BABY) {
                val enabled = MonitorBus.state.value.audioOnly || intent.getBooleanExtra(EXTRA_VALUE, true)
                engine?.setCameraMicrophone(enabled)
                if (!MonitorBus.state.value.audioOnly) settings().edit { putBoolean("camera-microphone", enabled) }
                MonitorBus.mutate { it.copy(cameraMicEnabled = enabled) }
                engine?.sendControl("MIC_STATUS:${if (enabled) 1 else 0}")
            }
            ACTION_SPEAKER -> if (role != null) {
                val enabled = intent.getBooleanExtra(EXTRA_VALUE, true)
                val key = if (role == Role.BABY) "baby-speaker" else "parent-speaker"
                settings().edit { putBoolean(key, enabled) }
                MonitorBus.mutate { it.copy(speakerEnabled = enabled) }
                engine?.setPlayback(enabled, MonitorBus.state.value.playbackVolume)
            }
            ACTION_PLAYBACK_VOLUME -> if (role != null) {
                val volume = intent.getIntExtra(EXTRA_VOLUME, -1)
                if (volume in 0..100) {
                    val key = if (role == Role.BABY) "baby-volume" else "parent-volume"
                    settings().edit { putInt(key, volume) }
                    MonitorBus.mutate { it.copy(playbackVolume = volume) }
                    engine?.setPlayback(MonitorBus.state.value.speakerEnabled, volume)
                }
            }
            ACTION_MUSIC_VOLUME -> {
                val volume = intent.getIntExtra(EXTRA_VOLUME, -1)
                if (volume in 0..100) {
                    if (role == Role.BABY) {
                        sleepPlayer.setVolume(volume)
                        MonitorBus.mutate { it.copy(musicVolume = volume) }
                        engine?.sendControl("MUSIC_VOLUME:$volume")
                    } else if (role == Role.PARENT && engine?.sendControl("MUSIC_VOLUME:$volume") == true) {
                        MonitorBus.mutate { it.copy(musicVolume = volume) }
                    }
                }
            }
            ACTION_MUSIC -> {
                val sound = intent.getStringExtra(EXTRA_SOUND)?.let(SleepSound::fromWire)
                val minutes = intent.getIntExtra(EXTRA_DURATION, 30)
                val volume = intent.getIntExtra(EXTRA_VOLUME, 20)
                if (sound != null && minutes in setOf(10, 30, 60) && volume in 0..100) {
                    if (role == Role.BABY) {
                        sleepPlayer.play(sound, minutes, volume)
                        MonitorBus.mutate { it.copy(musicSound = sound.name, musicVolume = volume,
                            musicRemainingSeconds = sleepPlayer.remainingSeconds()) }
                        engine?.sendControl("MUSIC_STATE:${sound.name}:${sleepPlayer.remainingSeconds()}:$volume")
                    } else if (role == Role.PARENT) {
                        if (engine?.sendControl(SleepCommand(sound, minutes, volume).encode()) == true) {
                            MonitorBus.mutate { it.copy(musicSound = sound.name, musicVolume = volume) }
                        } else MonitorBus.mutate { it.copy(error = "Нет связи с камерой") }
                    }
                }
            }
            ACTION_ACK_ALERT -> synchronized(incidentLock) {
                if (running.get() && role == Role.PARENT &&
                    incidentAlarm.acknowledge(intent.getStringExtra(EXTRA_INCIDENT_TOKEN).orEmpty())) {
                    record(SessionEvent.ALARM_ACKNOWLEDGED)
                    MonitorBus.mutate { it.copy(incidentAcknowledged = true) }
                    getSystemService(NotificationManager::class.java).cancel(401)
                }
                if (!running.get()) stopSelf(startId)
            }
            ACTION_REVOKE_ACCESS -> revokeParentAccess()
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
        }
        return START_NOT_STICKY
    }

    private fun updateForegroundMode(newRole: Role, audioOnly: Boolean) {
        val notification = runningNotification(newRole, audioOnly)
        when {
            Build.VERSION.SDK_INT >= 30 -> {
                val serviceType = if (newRole == Role.BABY && !audioOnly)
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                else ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                startForeground(NOTIFY_RUNNING, notification, serviceType)
            }
            Build.VERSION.SDK_INT >= 29 ->
                startForeground(NOTIFY_RUNNING, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            else -> startForeground(NOTIFY_RUNNING, notification)
        }
    }

    /** Camera activation is only accepted locally while the activity is visible. */
    private fun changeLocalVideoMode(audioOnly: Boolean) {
        val state = MonitorBus.state.value
        if (!running.get() || role != Role.BABY || state.modeChanging || state.audioOnly == audioOnly) return
        val rtc = engine ?: return
        val worker = ticker ?: return
        if (!audioOnly) {
            if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                MonitorBus.mutate { it.copy(error = "Разрешите доступ к камере") }
                return
            }
            try { updateForegroundMode(Role.BABY, false) }
            catch (e: Exception) {
                MonitorBus.mutate { it.copy(error = "Откройте приложение, чтобы включить камеру") }
                return
            }
        }
        MonitorBus.mutate { it.copy(modeChanging = true) }
        worker.execute {
            if (!running.get() || engine !== rtc) return@execute
            val success = try {
                if (audioOnly) {
                    if (torchOn) updateTorch(false)
                    rtc.setCameraMicrophone(true)
                }
                rtc.changeVideoMode(audioOnly)
            } catch (e: Exception) {
                Log.w("MonitorService", "Video mode switch failed", e)
                false
            }
            if (!running.get() || engine !== rtc) return@execute
            val actualAudioOnly = if (success) audioOnly else state.audioOnly
            val micEnabled = actualAudioOnly || settings().getBoolean("camera-microphone", true)
            rtc.setCameraMicrophone(micEnabled)
            if (success) {
                record(if (audioOnly) SessionEvent.MODE_AUDIO else SessionEvent.MODE_VIDEO)
                captureRepairPending = false
                MonitorBus.mutate { it.copy(audioOnly = audioOnly, modeChanging = false,
                    cameraMicEnabled = micEnabled, actualVideo = "", networkVideo = "",
                    videoTiming = "", cameraRecoveryStatus = "", actualVideoQuality =
                        if (audioOnly) "" else rtc.activeQuality().name,
                    nightMode = if (audioOnly) false else it.nightMode,
                    torchOn = if (audioOnly) false else it.torchOn,
                    error = "") }
                if (audioOnly) rtc.setNight(false)
                rtc.sendControl(if (audioOnly) "MODE:AUDIO" else "MODE:VIDEO")
                rtc.sendControl("MIC_STATUS:${if (micEnabled) 1 else 0}")
            } else {
                MonitorBus.mutate { it.copy(modeChanging = false, cameraMicEnabled = micEnabled,
                    error = "Не удалось переключить режим. Проверьте подключение и повторите попытку.") }
            }
            wifiHandler.post {
                if (running.get() && engine === rtc && !MonitorBus.state.value.modeChanging &&
                    MonitorBus.state.value.audioOnly == actualAudioOnly) {
                    try { updateForegroundMode(Role.BABY, actualAudioOnly) }
                    catch (e: Exception) { Log.w("MonitorService", "Foreground mode update failed", e) }
                }
            }
        }
    }

    private fun launch(newRole: Role, ip: String, pin: String, audioOnly: Boolean = false) {
        if (running.get()) return
        if (newRole == Role.PARENT && PairingCode.normalize(pin) == null) {
            MonitorBus.mutate { it.copy(error = "Введите код из 20 символов с экрана камеры") }
            stopSelf()
            return
        }
        role = newRole
        try {
            updateForegroundMode(newRole, audioOnly)
        } catch (e: Exception) {
            MonitorBus.mutate { it.copy(error = "Не удалось запустить фоновый режим: ${e.message}") }
            stopSelf(); return
        }
        try {
            SessionDiagnostics.start(this, when {
                newRole == Role.PARENT -> SessionEvent.START_PARENT
                audioOnly -> SessionEvent.START_RADIO
                else -> SessionEvent.START_CAMERA
            })
            sessionRecorded = true
        } catch (e: Exception) { Log.w("MonitorService", "Could not record session start", e) }
        running.set(true)
        iceConnected.set(false)
        incidentAlarm.update(emptySet(), SystemClock.elapsedRealtime())
        captureRepairPending = false
        mediaStarted = false
        watchdog.started(SystemClock.elapsedRealtime())
        lastAudioReconnectAt = null
        audioReconnectAttempts = 0
        val speakerKey = if (newRole == Role.BABY) "baby-speaker" else "parent-speaker"
        val volumeKey = if (newRole == Role.BABY) "baby-volume" else "parent-volume"
        val initialQuality = VideoQuality.fromWire(settings().getString("camera-quality", "AUTO").orEmpty())
            ?: VideoQuality.AUTO
        MonitorBus.state.value = MonitorState(
            role = newRole,
            audioOnly = audioOnly,
            videoQuality = initialQuality.name,
            cameraMicEnabled = audioOnly || settings().getBoolean("camera-microphone", true),
            speakerEnabled = settings().getBoolean(speakerKey, true),
            playbackVolume = settings().getInt(volumeKey, 100).coerceIn(0, 100),
            musicVolume = settings().getInt("music-volume", 20).coerceIn(0, 100),
            localIp = LocalIp.current(this),
            pairingPin = if (newRole == Role.BABY) PairingCode.generate() else "",
            remoteIp = ip,
            status = if (newRole == Role.BABY) "Запускаем камеру…" else "Ищем камеру…"
        )
        awaitLocalWifi(newRole, ip, pin)
    }

    private fun record(event: SessionEvent) {
        if (!sessionRecorded) return
        try { SessionDiagnostics.record(this, event) }
        catch (e: Exception) { Log.w("MonitorService", "Could not record technical event", e) }
    }

    /** A Network handle becomes invalid after Wi-Fi disconnects, even if its IPv4 address is reused. */
    @Synchronized private fun refreshWifiBinding(): WifiRoute? {
        if (!running.get()) return null
        val route = LocalIp.route(this) ?: return null
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        try {
            if (manager.boundNetworkForProcess != route.network) {
                if (!manager.bindProcessToNetwork(route.network)) return null
                Log.i("MonitorService", "Rebound local Wi-Fi network")
            }
        } catch (e: Exception) {
            Log.w("MonitorService", "Wi-Fi process binding unavailable", e)
            return null
        }
        MonitorBus.mutate { it.copy(localIp = route.address) }
        return route
    }

    @Synchronized private fun clearWifiBinding() {
        try { (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).bindProcessToNetwork(null) }
        catch (e: Exception) { Log.w("MonitorService", "Could not clear Wi-Fi binding", e) }
    }

    private fun awaitLocalWifi(newRole: Role, ip: String, pin: String) {
        val attempt = object : Runnable {
            override fun run() {
                if (!running.get() || mediaStarted) return
                val route = refreshWifiBinding()
                if (route == null) {
                    record(SessionEvent.WIFI_WAITING)
                    MonitorBus.mutate {
                        it.copy(localIp = "—", status = "Ожидание Wi-Fi",
                            error = "Подключите этот телефон к домашнему Wi-Fi. Камера запустится автоматически.")
                    }
                    wifiHandler.postDelayed(this, 2500)
                    return
                }
                mediaStarted = true
                record(SessionEvent.WIFI_READY)
                MonitorBus.mutate {
                    it.copy(localIp = route.address, error = "",
                        status = if (newRole == Role.BABY) "Запускаем камеру" else "Подключаемся к камере")
                }
                startSession(newRole, ip, pin, route)
            }
        }
        wifiRetry = attempt
        attempt.run()
    }

    private fun startSession(newRole: Role, ip: String, pin: String, route: WifiRoute) {
        acquirePowerLocks()
        configureAudioOutput()
        try {
            engine = RtcEngine(
                applicationContext, newRole,
                emitSignaling = { message -> pipe?.send(message) },
                onConnection = { connected -> onMediaConnection(connected) },
                onControl = { message -> handleControl(message) },
                onVideoFrame = { onVideoFrameReceived() },
                onCaptureMetrics = { metrics ->
                    val restored = captureRepairPending
                    if (restored) {
                        captureRepairPending = false
                        engine?.sendControl("CAMERA_OK")
                    }
                    MonitorBus.mutate { it.copy(actualVideo = metrics,
                        cameraRecoveryStatus = if (restored) "Съёмка восстановлена" else it.cameraRecoveryStatus,
                        error = if (restored && it.error.startsWith("Не удалось восстановить видеосъёмку")) "" else it.error) }
                    // Receiver frame rate is measured separately by the decoded video sink.
                },
                onError = { error -> MonitorBus.mutate { it.copy(error = error) } },
                initialQuality = VideoQuality.fromWire(MonitorBus.state.value.videoQuality) ?: VideoQuality.FHD_30,
                audioOnly = newRole == Role.BABY && MonitorBus.state.value.audioOnly
            ).also {
                engine = it
                it.start()
                it.setCameraMicrophone(MonitorBus.state.value.cameraMicEnabled)
                it.setPlayback(MonitorBus.state.value.speakerEnabled, MonitorBus.state.value.playbackVolume)
                MonitorBus.mutate { current -> current.copy(
                    actualVideoQuality = if (newRole == Role.BABY && !current.audioOnly) it.activeQuality().name else "",
                    codecSupport = it.localCodecDescription(),
                    hardwareLimit = it.localEndpointLimit().maxPixelsPerSecond
                ) }
            }
        } catch (e: LinkageError) {
            record(SessionEvent.START_FAILED)
            Log.e("MonitorService", "WebRTC native library initialization failed", e)
            MonitorBus.mutate { it.copy(error = "Не удалось загрузить видеомодуль на этом телефоне.") }
            stopSelf(); return
        } catch (e: Exception) {
            record(SessionEvent.START_FAILED)
            Log.e("MonitorService", "Camera or audio startup failed", e)
            MonitorBus.mutate { it.copy(error = "Не удалось запустить видео или звук: ${e.message}") }
            stopSelf(); return
        }
        if (newRole == Role.BABY) {
            updateBabyTransport(route)
        } else {
            connector = ParentConnector(
                ipOverride = ip,
                pin = pin,
                onConnected = { session, remote ->
                    pipe = session
                    record(SessionEvent.SIGNAL_CONNECTED)
                    MonitorBus.mutate { it.copy(remoteIp = remote, status = "Подключаем видео…") }
                    engine?.preparePeer(true)
                },
                onMessage = { engine?.onSignal(it) },
                onDisconnected = { onSignalDisconnected() },
                onStatus = { message -> MonitorBus.mutate { it.copy(status = message) } },
                onPairingFailed = {
                    record(SessionEvent.PAIRING_REJECTED)
                    MonitorBus.mutate { it.copy(error = "Код подключения не подошёл") }
                    stopSelf()
                },
                localBindIp = { refreshWifiBinding()?.address ?: throw IOException("Wi-Fi route unavailable") },
                onBusy = {
                    MonitorBus.mutate { it.copy(error = "Камера уже подключена к другому телефону") }
                    stopSelf()
                }
            ).also { it.start() }
        }
        ticker = Executors.newSingleThreadScheduledExecutor().also { scheduler ->
            scheduler.scheduleWithFixedDelay({ tick() }, 2, 2, TimeUnit.SECONDS)
        }
    }

    /** Local user action; rotate the secret only after retiring all old transports. */
    private fun revokeParentAccess() {
        if (!running.get() || role != Role.BABY) return
        val revoke = Runnable {
            synchronized(babyNetworkLock) {
                if (!running.get() || role != Role.BABY) return@synchronized
                val oldCode = MonitorBus.state.value.pairingPin
                val newCode = generateSequence { PairingCode.generate() }.first { it != oldCode }
                stopBabyTransport()
                onSignalDisconnected()
                record(SessionEvent.ACCESS_RESET)
                if (torchOn) updateTorch(false)
                sleepPlayer.stop()
                MonitorBus.mutate { it.copy(pairingPin = newCode, remoteIp = "",
                    connected = false, talking = false, musicSound = "OFF",
                    musicRemainingSeconds = 0, error = "",
                    status = "Ожидание родительского телефона") }
            }
            if (running.get() && mediaStarted) updateBabyTransport(refreshWifiBinding())
        }
        val worker = ticker
        if (worker == null) revoke.run()
        else try { worker.execute(revoke) } catch (_: java.util.concurrent.RejectedExecutionException) {}
    }

    // Only the network transport is recreated on Wi-Fi changes; the code belongs to the session.
    private fun updateBabyTransport(route: WifiRoute?) = synchronized(babyNetworkLock) {
        if (!running.get() || role != Role.BABY) return@synchronized
        val usable = route?.takeIf { LocalAddress.isPrivateIpv4(it.address) }
        if (usable == babyRoute && server?.hasFailed() != true) return@synchronized
        val hadTransport = server != null
        stopBabyTransport()
        if (hadTransport) onSignalDisconnected()
        if (usable == null) {
            MonitorBus.mutate { it.copy(localIp = "—", connected = false, status = "Ожидание Wi-Fi") }
            return@synchronized
        }
        babyRoute = usable
        val generation = babyTransportGeneration
        server = BabySignalServer(
            bindIp = usable.address,
            pin = MonitorBus.state.value.pairingPin,
            onConnected = { session, remote ->
                withBabyTransport(generation) {
                    pipe = session
                    record(SessionEvent.SIGNAL_CONNECTED)
                    MonitorBus.mutate { it.copy(remoteIp = remote, status = "Подключаем второй телефон…") }
                    engine?.preparePeer(false)
                }
            },
            onMessage = { message -> withBabyTransport(generation) { engine?.onSignal(message) } },
            onDisconnected = { withBabyTransport(generation) { onSignalDisconnected() } },
            onError = { message -> withBabyTransport(generation) { MonitorBus.mutate { it.copy(error = message) } } }
        )
        beacon = BabyBeacon(usable.address)
        MonitorBus.mutate { it.copy(localIp = usable.address, status = "Ожидание родительского телефона") }
        server?.start()
        beacon?.start()
        Log.i("MonitorService", "Camera signaling transport started on current Wi-Fi")
    }

    private fun withBabyTransport(generation: Long, action: () -> Unit) = synchronized(babyNetworkLock) {
        if (running.get() && generation == babyTransportGeneration) action()
    }

    private fun stopBabyTransport() = synchronized(babyNetworkLock) {
        babyTransportGeneration++
        babyRoute = null
        server?.stop(); server = null
        beacon?.stop(); beacon = null
    }

    private fun onMediaConnection(connected: Boolean) {
        if (!running.get()) return
        if (connected) {
            val firstTransition = !iceConnected.getAndSet(true)
            if (firstTransition) record(SessionEvent.MEDIA_CONNECTED)
            if (role == Role.PARENT) {
                if (firstTransition) {
                    watchdog.connected(SystemClock.elapsedRealtime())
                    watchdog.setAudioExpected(MonitorBus.state.value.cameraMicEnabled, SystemClock.elapsedRealtime())
                    MonitorBus.mutate { it.copy(connected = false,
                        microphoneCaptureHealthy = null,
                        remoteCameraFault = false,
                        status = if (it.audioOnly) "Ожидаем звук…" else "Связь есть. Загружаем видео…", error = "") }
                }
            } else {
                MonitorBus.mutate { it.copy(connected = true, status = "Связь установлена", error = "") }
            }
        } else {
            if (iceConnected.getAndSet(false)) record(SessionEvent.MEDIA_DISCONNECTED)
            if (role == Role.PARENT) watchdog.disconnected(SystemClock.elapsedRealtime())
            engine?.setTalking(false)
            MonitorBus.mutate { it.copy(connected = false, talking = false, status = "Проверяем связь…") }
        }
    }

    private fun onVideoFrameReceived() {
        if (!running.get() || role != Role.PARENT || !iceConnected.get() || MonitorBus.state.value.audioOnly) return
        watchdog.videoFrame(SystemClock.elapsedRealtime())
        if (!MonitorBus.state.value.connected) syncVideoPresentation()
    }

    private fun syncVideoPresentation() {
        MonitorBus.mutate { state ->
            if (!running.get() || role != Role.PARENT || state.audioOnly || !iceConnected.get()) state
            else when (watchdog.videoStatus(SystemClock.elapsedRealtime())) {
                SessionWatchdog.VideoStatus.LIVE ->
                    if (state.incidentBlocksVideo || state.connected) state
                    else state.copy(connected = true, status = "Видео идёт")
                SessionWatchdog.VideoStatus.STALE ->
                    state.copy(connected = false, actualVideo = "", videoTiming = "",
                        status = if (state.incidentTitle.isBlank()) "Видео задерживается" else state.status)
                else -> state
            }
        }
    }

    private fun onAudioStats(sampledAt: Long, streamId: String, packets: Long, level: Float?) {
        if (!running.get() || role != Role.PARENT || !iceConnected.get()) return
        if (!watchdog.audioPackets(sampledAt, packets, streamId)) return
        MonitorBus.mutate {
            if (!iceConnected.get()) it
            else if (it.microphoneCaptureHealthy == false) it
            else it.copy(audioLevel = level, audioStatus = SessionWatchdog.AudioStatus.LIVE,
                connected = if (it.audioOnly && it.incidentTitle.isBlank()) true else it.connected,
                status = if (it.audioOnly && it.incidentTitle.isBlank()) "Звук поступает" else it.status)
        }
    }

    private fun syncAudioPresentation(now: Long) {
        MonitorBus.mutate {
            val measured = watchdog.audioStatus(now)
            val health = if (it.microphoneCaptureHealthy == false && it.cameraMicEnabled &&
                measured != SessionWatchdog.AudioStatus.INACTIVE && measured != SessionWatchdog.AudioStatus.DISABLED)
                SessionWatchdog.AudioStatus.STALE else measured
            when {
                health == SessionWatchdog.AudioStatus.LIVE && it.audioOnly && it.incidentTitle.isBlank() ->
                    it.copy(audioStatus = health, connected = true, status = "Звук поступает")
                health == SessionWatchdog.AudioStatus.STALE && it.audioOnly ->
                    it.copy(audioStatus = health, audioLevel = null, connected = false,
                        status = if (it.incidentTitle.isBlank()) "Звук задерживается" else it.status)
                else -> it.copy(audioStatus = health,
                    audioLevel = if (health == SessionWatchdog.AudioStatus.LIVE) it.audioLevel else null)
            }
        }
    }

    private fun onSignalDisconnected() {
        if (!running.get()) return
        record(SessionEvent.SIGNAL_DISCONNECTED)
        pipe = null
        iceConnected.set(false)
        engine?.setTalking(false)
        if (role == Role.PARENT) watchdog.disconnected(SystemClock.elapsedRealtime())
        engine?.closePeer()
        MonitorBus.mutate {
            it.copy(connected = false, talking = false, audioLevel = null, networkVideo = "", videoTiming = "",
                audioStatus = SessionWatchdog.AudioStatus.INACTIVE,
                microphoneCaptureHealthy = null, remoteCameraFault = false,
                status = "Связь прервана. Подключаемся заново")
        }
    }

    private fun handleControl(message: String) {
        when {
            message == "LOCAL_SOUND" -> MonitorBus.mutate { it.copy(lastSoundAt = System.currentTimeMillis()) }
            role == Role.PARENT && message == "SOUND" -> {
                MonitorBus.mutate { it.copy(lastSoundAt = System.currentTimeMillis()) }
                alert("Громкий звук в комнате", "Камера зафиксировала продолжительный громкий звук", 400)
            }
            role == Role.PARENT && message == "PING" -> watchdog.heartbeat(SystemClock.elapsedRealtime())
            role == Role.PARENT && (message == "MODE:AUDIO" || message == "MODE:VIDEO") -> {
                val audio = message == "MODE:AUDIO"
                if (MonitorBus.state.value.audioOnly != audio) {
                    record(if (audio) SessionEvent.MODE_AUDIO else SessionEvent.MODE_VIDEO)
                    watchdog.setAudioOnly(audio, SystemClock.elapsedRealtime())
                    MonitorBus.mutate { it.copy(audioOnly = audio, connected = false,
                        audioLevel = null, actualVideo = "", networkVideo = "", videoTiming = "",
                        remoteCameraFault = false, status = if (audio) "Ожидаем звук…" else "Ожидаем видео…") }
                }
            }
            role == Role.PARENT && message.startsWith("MIC_CAPTURE:") -> {
                val healthy = when (message.removePrefix("MIC_CAPTURE:")) {
                    "ON" -> true
                    "STALLED" -> false
                    "OFF", "UNKNOWN" -> null
                    else -> return
                }
                MonitorBus.mutate { it.copy(microphoneCaptureHealthy = healthy) }
            }
            role == Role.PARENT && !MonitorBus.state.value.audioOnly && message == "CAMERA_FAULT" ->
                MonitorBus.mutate { it.copy(remoteCameraFault = true) }
            role == Role.PARENT && message == "CAMERA_OK" ->
                MonitorBus.mutate { it.copy(remoteCameraFault = false) }
            role == Role.PARENT && message.startsWith("LOCAL_RECEIVED:") -> {
                val measured = message.removePrefix("LOCAL_RECEIVED:")
                if (measured.length <= 60) MonitorBus.mutate {
                    if (it.audioOnly || !it.connected) it else it.copy(actualVideo = measured)
                }
            }
            role == Role.PARENT && message.startsWith("NIGHT_EFFECT:") -> {
                val payload = message.removePrefix("NIGHT_EFFECT:")
                val chunks = payload.split(':')
                if (chunks.size == 2 && chunks[0] in setOf("OFF", "WAITING", "SOFTWARE", "PASSTHROUGH", "COOLDOWN") &&
                    chunks[1].toIntOrNull()?.let { it in 0..5000 } == true) {
                    MonitorBus.mutate { it.copy(nightProcessingStatus = payload) }
                }
            }
            role == Role.PARENT && message.startsWith("QUALITY_STATUS:") -> {
                val parts = message.split(':')
                if (parts.size in 2..3) {
                    val requested = VideoQuality.fromWire(parts[1])
                    val actual = VideoQuality.fromWire(parts.getOrElse(2) { parts[1] })
                    if (requested != null && actual != null)
                        MonitorBus.mutate { it.copy(videoQuality = requested.name, actualVideoQuality = actual.name) }
                }
            }
            role == Role.BABY && !MonitorBus.state.value.audioOnly && message.startsWith("RX_PROFILES:") -> {
                val profiles = VideoCodecProfiles.parse(message)
                val rtc = engine
                if (profiles != null && rtc != null) wifiHandler.post {
                    if (running.get() && role == Role.BABY && engine === rtc) {
                        rtc.setReceiverCodecProfiles(profiles)?.let { profile ->
                            MonitorBus.mutate { it.copy(actualVideoQuality = profile.name) }
                        }
                    }
                }
            }
            role == Role.BABY && !MonitorBus.state.value.audioOnly && message.startsWith("RX_CODECS:") -> {
                val budgets = VideoCodecBudgets.parse(message)
                if (budgets != null) wifiHandler.post {
                    if (running.get() && role == Role.BABY) {
                        engine?.setReceiverCodecBudgets(budgets)?.let { profile ->
                            MonitorBus.mutate { it.copy(actualVideoQuality = profile.name) }
                        }
                    }
                }
            }
            role == Role.BABY && !MonitorBus.state.value.audioOnly && message.startsWith("RX_CAPS:") -> {
                val limit = VideoEndpointLimit.parse(message)
                if (limit != null) wifiHandler.post {
                    if (running.get() && role == Role.BABY) {
                        engine?.setReceiverLimit(limit)?.let { profile ->
                            MonitorBus.mutate { it.copy(actualVideoQuality = profile.name) }
                        }
                    }
                }
            }
            role == Role.BABY && !MonitorBus.state.value.audioOnly && message.startsWith("RX_HEALTH:") -> {
                val health = ReceptionHealth.parse(message)
                if (health != null) wifiHandler.post {
                    if (running.get() && role == Role.BABY) {
                        engine?.receiveHealth(health)?.let { profile ->
                            MonitorBus.mutate { it.copy(actualVideoQuality = profile.name) }
                        }
                    }
                }
            }
            role == Role.BABY && message.startsWith("MUSIC:") -> {
                SleepCommand.parse(message)?.let { command ->
                    sleepPlayer.play(command.sound, command.minutes, command.volume)
                    MonitorBus.mutate { it.copy(musicSound = command.sound.name, musicVolume = command.volume) }
                    engine?.sendControl("MUSIC_STATE:${command.sound.name}:${sleepPlayer.remainingSeconds()}:${command.volume}")
                }
            }
            role == Role.PARENT && message.startsWith("MUSIC_STATE:") -> {
                val parts = message.split(':')
                if (parts.size == 3 || parts.size == 4) {
                    val sound = SleepSound.fromWire(parts[1])
                    val remaining = parts[2].toIntOrNull()
                    val volume = parts.getOrNull(3)?.toIntOrNull()
                    if (sound != null && remaining != null && remaining in 0..3600 &&
                        (volume == null || volume in 0..100)) {
                        MonitorBus.mutate { it.copy(musicSound = sound.name, musicRemainingSeconds = remaining,
                            musicVolume = volume ?: it.musicVolume) }
                    }
                }
            }
            role == Role.BABY && message.startsWith("MUSIC_VOLUME:") -> {
                val volume = message.removePrefix("MUSIC_VOLUME:").toIntOrNull()
                if (volume != null && volume in 0..100) {
                    sleepPlayer.setVolume(volume)
                    settings().edit { putInt("music-volume", volume) }
                    MonitorBus.mutate { it.copy(musicVolume = volume) }
                }
            }
            role == Role.PARENT && message.startsWith("MIC_STATUS:") -> {
                val enabled = when (message.removePrefix("MIC_STATUS:")) {
                    "1" -> true
                    "0" -> false
                    else -> return
                }
                watchdog.setAudioExpected(enabled, SystemClock.elapsedRealtime())
                MonitorBus.mutate { it.copy(cameraMicEnabled = enabled) }
            }
            role == Role.PARENT && message.startsWith("BATTERY:") -> {
                val parts = message.split(':')
                if (parts.size == 3) {
                    val percent = parts[1].toIntOrNull()
                    if (percent != null && percent in 0..100) MonitorBus.mutate { it.copy(remoteBattery = percent, charging = parts[2] == "1") }
                }
            }
            role == Role.BABY && message == "NIGHT:1" -> updateNight(true)
            role == Role.BABY && message == "NIGHT:0" -> updateNight(false)
            role == Role.BABY && message == "TORCH:1" -> updateTorch(true)
            role == Role.BABY && message == "TORCH:0" -> updateTorch(false)
            role == Role.PARENT && message.startsWith("NIGHT_STATUS:") ->
                MonitorBus.mutate { it.copy(nightMode = message.endsWith("1")) }
            role == Role.PARENT && message.startsWith("TORCH_STATUS:") -> {
                val result = message.substringAfter(':')
                MonitorBus.mutate { it.copy(torchOn = result == "1", error = if (result == "UNAVAILABLE") "Фонарик недоступен во время видеосъёмки на этом телефоне" else "") }
            }
        }
    }

    private fun updateNight(value: Boolean) {
        if (MonitorBus.state.value.audioOnly) return
        engine?.setNight(value)
        val effect = engine?.nightProcessingStatus().orEmpty()
        MonitorBus.mutate { it.copy(nightMode = value, nightProcessingStatus = effect) }
        engine?.sendControl("NIGHT_STATUS:${if (value) 1 else 0}")
    }

    private fun updateTorch(value: Boolean) {
        if (MonitorBus.state.value.audioOnly) return
        val manager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val cameraId = try {
            manager.cameraIdList.firstOrNull {
                manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            }
        } catch (_: Exception) { null }
        var succeeded = false
        if (cameraId != null) {
            try { manager.setTorchMode(cameraId, value); succeeded = true }
            catch (_: Exception) { /* Some devices disallow torch when camera is in use. */ }
        }
        torchOn = value && succeeded
        MonitorBus.mutate { it.copy(torchOn = torchOn, error = if (succeeded) "" else "Фонарик занят камерой или не поддерживается") }
        engine?.sendControl("TORCH_STATUS:${if (succeeded) if (value) "1" else "0" else "UNAVAILABLE"}")
    }

    private fun tickCameraVideo() {
        when (engine?.recoverFrozenCapture()) {
            CaptureRecoveryGate.Action.RESTART -> {
                captureRepairPending = true
                MonitorBus.mutate { it.copy(cameraRecoveryStatus = "Перезапускаем съёмку…") }
            }
            CaptureRecoveryGate.Action.EXHAUSTED -> {
                MonitorBus.mutate { it.copy(
                    cameraRecoveryStatus = "Съёмка остановилась; попытки восстановления исчерпаны",
                    error = "Нет новых кадров с камеры. Проверьте телефон у ребёнка.") }
                engine?.sendControl("CAMERA_FAULT")
            }
            else -> Unit
        }
        engine?.pollSenderCodec { codec ->
            wifiHandler.post {
                if (running.get() && role == Role.BABY) {
                    val changed = engine?.setNegotiatedVideoCodec(codec)
                    MonitorBus.mutate {
                        it.copy(negotiatedCodec = codec,
                            actualVideoQuality = changed?.name
                                ?: engine?.activeQuality()?.name.orEmpty())
                    }
                }
            }
        }
        engine?.sendControl("QUALITY_STATUS:${MonitorBus.state.value.videoQuality}:${engine?.activeQuality()?.name.orEmpty()}")
        val nightStatus = engine?.nightProcessingStatus() ?: "OFF:0"
        MonitorBus.mutate { it.copy(nightProcessingStatus = nightStatus) }
        engine?.sendControl("NIGHT_EFFECT:$nightStatus")
        if (Build.VERSION.SDK_INT >= 29) {
            val power = getSystemService(Context.POWER_SERVICE) as PowerManager
            val hot = power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
            engine?.setThermalSevere(hot)?.let { selected ->
                MonitorBus.mutate { it.copy(actualVideoQuality = selected.name) }
            }
        }
    }

    private fun tickParentVideo() {
        engine?.prepareFeedbackChannel()
        engine?.localEndpointLimit()?.let { limit ->
            engine?.sendControl(limit.encode())
        }
        engine?.localCodecBudgets()?.let { codecs ->
            engine?.sendControl(codecs.encode())
        }
        engine?.localCodecProfiles()?.let { profiles ->
            engine?.sendControl(profiles.encode())
        }
        engine?.pollVideoStats(
            onResult = { stats -> MonitorBus.mutate { it.copy(networkVideo = stats) } },
            onFeedback = { health -> engine?.sendReceptionHealth(health) },
            onTiming = { timing -> MonitorBus.mutate { it.copy(videoTiming = timing) } }
        )
    }

    private fun tick() {
        if (!running.get()) return
        try {
            wakeLease?.refresh(SystemClock.elapsedRealtime())
        } catch (e: Exception) { Log.w("MonitorService", "Could not renew CPU wake lease", e) }
        try {
            if (role == Role.BABY) updateBabyTransport(refreshWifiBinding())
            pipe?.send(WireMessage.Ping)
            if (role == Role.BABY) {
                val audioOnly = MonitorBus.state.value.audioOnly
                engine?.sendControl(if (audioOnly) "MODE:AUDIO" else "MODE:VIDEO")
                engine?.sendControl("PING")
                if (!audioOnly && !MonitorBus.state.value.modeChanging) tickCameraVideo()
                engine?.sendControl("MIC_STATUS:${if (MonitorBus.state.value.cameraMicEnabled) 1 else 0}")
                engine?.sendControl("MIC_CAPTURE:${engine?.microphoneCaptureStatus(SystemClock.elapsedRealtime()) ?: "UNKNOWN"}")
                val sound = sleepPlayer.currentSound()
                val remaining = sleepPlayer.remainingSeconds()
                MonitorBus.mutate { it.copy(musicSound = sound.name, musicRemainingSeconds = remaining) }
                engine?.sendControl("MUSIC_STATE:${sound.name}:$remaining:${sleepPlayer.volume()}")
                val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                if (battery != null) {
                    val level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                    val charging = battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1) in
                        listOf(BatteryManager.BATTERY_STATUS_CHARGING, BatteryManager.BATTERY_STATUS_FULL)
                    if (level >= 0 && scale > 0) engine?.sendControl("BATTERY:${level * 100 / scale}:${if (charging) 1 else 0}")
                }
            } else if (role == Role.PARENT) {
                val sampledAt = SystemClock.elapsedRealtime()
                engine?.pollAudioStats { streamId, packets, level -> onAudioStats(sampledAt, streamId, packets, level) }
                if (!MonitorBus.state.value.audioOnly) tickParentVideo()
                val now = SystemClock.elapsedRealtime()
                syncAudioPresentation(now)
                val state = MonitorBus.state.value
                val faults = watchdog.problems(now).map { it.name }.toMutableSet()
                if (iceConnected.get()) {
                    if (!state.audioOnly && state.remoteCameraFault) faults.add("CAMERA_FAULT")
                    if (state.cameraMicEnabled && state.microphoneCaptureHealthy == false) faults.add("MICROPHONE_STALLED")
                }
                updateParentIncidents(faults, now)
                syncAudioPresentation(now)
                syncVideoPresentation()
            }
        } catch (e: Exception) { Log.w("MonitorService", "Periodic check failed", e) }
    }

    /** A single alert notification represents all active faults, with per-fault acknowledgement. */
    private fun updateParentIncidents(observed: Set<String>, now: Long) {
        val reconnect = synchronized(incidentLock) {
            if (!running.get() || role != Role.PARENT) return
            val before = incidentAlarm.snapshot()
            val state = MonitorBus.state.value
            val faults = observed.toMutableSet()
            // Keep a previous warning during the reconnect grace period until media proves recovery.
            if (faults.isEmpty() && before.active.isNotEmpty()) {
                if (!iceConnected.get()) faults.addAll(before.active)
                else {
                    val videoWaiting = !state.audioOnly && watchdog.videoStatus(now) == SessionWatchdog.VideoStatus.WAITING
                    val audioWaiting = watchdog.audioStatus(now) == SessionWatchdog.AudioStatus.WAITING
                    if (videoWaiting || audioWaiting) faults.addAll(before.active.filter {
                        when (it) {
                            "VIDEO_MISSING", "CAMERA_FAULT" -> videoWaiting
                            "AUDIO_MISSING", "MICROPHONE_STALLED" -> audioWaiting
                            else -> videoWaiting || audioWaiting
                        }
                    })
                }
            }
            val after = incidentAlarm.update(faults, now)
            if (after.added.isNotEmpty()) record(SessionEvent.ALARM_RAISED)
            if ((before.active - after.active).isNotEmpty()) record(SessionEvent.ALARM_RESOLVED)
            val title = after.active.joinToString("\n", transform = ::incidentTitle)
            val blocksVideo = after.active.any { it !in setOf("AUDIO_MISSING", "MICROPHONE_STALLED") }
            val blocksAudio = blocksVideo || after.active.any { it in setOf("AUDIO_MISSING", "MICROPHONE_STALLED") }
            MonitorBus.mutate {
                it.copy(incidentTitle = title, incidentToken = after.token,
                    incidentAcknowledged = after.active.isNotEmpty() && after.unacknowledged.isEmpty(),
                    incidentBlocksVideo = blocksVideo,
                    connected = if (blocksVideo || (it.audioOnly && blocksAudio)) false else it.connected,
                    audioLevel = if (blocksAudio && it.audioOnly) null else it.audioLevel)
            }
            if (after.unacknowledged.isEmpty()) {
                if (before.active.isNotEmpty()) getSystemService(NotificationManager::class.java).cancel(401)
            } else if (after.active != before.active || after.due.isNotEmpty()) {
                val details = after.active.joinToString("\n", transform = ::incidentDetails)
                alert(title, details, 401, after.token, audible = after.due.isNotEmpty())
            }
            val networkRepair = after.added.any { it == "VIDEO_MISSING" || it == "HEARTBEAT_MISSING" }
            val audioRepair = "AUDIO_MISSING" in after.added && state.audioOnly &&
                audioReconnectAttempts < 3 && (lastAudioReconnectAt?.let { now - it >= 60_000 } ?: true)
            if (audioRepair) {
                lastAudioReconnectAt = now
                audioReconnectAttempts++
            }
            networkRepair || audioRepair
        }
        if (reconnect && running.get()) connector?.forceReconnect()
    }

    private fun incidentTitle(issue: String): String = when (issue) {
        "NEVER_CONNECTED" -> "Камера не подключилась"
        "CONNECTION_LOST" -> "Соединение с камерой потеряно"
        "HEARTBEAT_MISSING" -> "Нет ответа от камеры"
        "AUDIO_MISSING" -> "Звук не поступает"
        "VIDEO_MISSING" -> "Изображение остановилось"
        "CAMERA_FAULT" -> "Не удалось восстановить съёмку"
        else -> "Микрофон камеры не работает"
    }

    private fun incidentDetails(issue: String): String = when (issue) {
        "NEVER_CONNECTED" -> "Проверьте Wi-Fi и включённый режим камеры на втором телефоне."
        "CONNECTION_LOST" -> "Подключение не восстановилось. Проверьте телефоны и сеть."
        "HEARTBEAT_MISSING" -> "Служебные сигналы перестали поступать. Проверяем соединение."
        "AUDIO_MISSING" -> "Соединение есть, но новые аудиопакеты не поступают."
        "VIDEO_MISSING" -> "Соединение есть, но новые видеокадры не поступают."
        "CAMERA_FAULT" -> "На телефоне камеры остановилась передача кадров."
        else -> "С телефона камеры перестали поступать отсчёты микрофона."
    }

    private fun setupNotifications() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(MAIN_CHANNEL, "Работа видеоняни", NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel(ALERT_CHANNEL, "Тревоги видеоняни", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Звуки у ребёнка и потеря соединения"
            enableVibration(true)
        })
    }

    private fun notificationIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, com.homebabymonitor.ui.MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun runningNotification(currentRole: Role, audioOnly: Boolean): Notification = Notification.Builder(this, MAIN_CHANNEL)
        .setSmallIcon(android.R.drawable.ic_menu_camera)
        .setContentTitle(if (audioOnly) "Рация работает" else if (currentRole == Role.BABY) "Камера ребёнка работает" else "Родительский монитор работает")
        .setContentText("Подключение только через домашнюю сеть")
        .setOngoing(true)
        .setContentIntent(notificationIntent())
        .build()

    private fun alert(title: String, text: String, id: Int, token: String = "", audible: Boolean = true) {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            val builder = Notification.Builder(this, ALERT_CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(id != 401)
                .setOnlyAlertOnce(!audible)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentIntent(notificationIntent())
            if (id == 401) {
                val acknowledge = PendingIntent.getService(
                    this, 401, Intent(this, MonitorService::class.java).apply {
                        action = ACTION_ACK_ALERT
                        data = "hbm-alert:$token".toUri()
                        putExtra(EXTRA_INCIDENT_TOKEN, token)
                    }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                builder.addAction(Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                    "Подтвердить предупреждение", acknowledge
                ).build())
            }
            manager.notify(id, builder.build())
        }
        if (!audible) return
        try {
            val tone = ToneGenerator(AudioManager.STREAM_ALARM, 85)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP2, 750)
            Handler(Looper.getMainLooper()).postDelayed({ tone.release() }, 1000)
        } catch (_: Exception) {}
    }

    private fun configureAudioOutput() {
        try {
            val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            formerAudioMode = audio.mode
            audio.mode = AudioManager.MODE_IN_COMMUNICATION
            if (Build.VERSION.SDK_INT >= 31) {
                val speaker = audio.availableCommunicationDevices.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                if (speaker != null) audio.setCommunicationDevice(speaker)
            } else {
                @Suppress("DEPRECATION")
                formerSpeakerphone = audio.isSpeakerphoneOn
                @Suppress("DEPRECATION")
                audio.isSpeakerphoneOn = true
            }
        } catch (e: Exception) { Log.w("MonitorService", "Could not route audio to speaker", e) }
    }

    private fun restoreAudioOutput() {
        try {
            val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (formerAudioMode == null) return
            if (Build.VERSION.SDK_INT >= 31) audio.clearCommunicationDevice()
            else formerSpeakerphone?.let {
                @Suppress("DEPRECATION")
                audio.isSpeakerphoneOn = it
            }
            formerAudioMode?.let { audio.mode = it }
            formerAudioMode = null
            formerSpeakerphone = null
        } catch (_: Exception) {}
    }

    private fun acquirePowerLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HomeBabyMonitor:Session").apply {
                setReferenceCounted(false)
            }
            wakeLease = SessionWakeLease(
                acquire = { timeout -> lock.acquire(timeout) },
                release = { if (lock.isHeld) lock.release() }
            )
            wakeLease?.start(SystemClock.elapsedRealtime())
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "HomeBabyMonitor:Wifi").apply { acquire() }
            // Some vendor Wi-Fi implementations filter incoming broadcasts without this lock.
            multicastLock = wifi.createMulticastLock("HomeBabyMonitor:Discovery").apply { setReferenceCounted(false); acquire() }
        } catch (e: Exception) { Log.w("MonitorService", "Could not acquire power locks", e) }
    }

    override fun onDestroy() {
        running.set(false)
        mediaStarted = false
        val failures = CleanupSequence.run(listOf(
            {
                synchronized(incidentLock) {
                    incidentAlarm.update(emptySet(), SystemClock.elapsedRealtime())
                    getSystemService(NotificationManager::class.java).cancel(401)
                    getSystemService(NotificationManager::class.java).cancel(400)
                }
            },
            { wifiHandler.removeCallbacksAndMessages(null); wifiRetry = null },
            { ticker?.shutdownNow(); ticker = null },
            { connector?.stop(); connector = null },
            { stopBabyTransport() },
            { pipe?.close(); pipe = null },
            { if (torchOn) updateTorch(false) },
            { sleepPlayer.stop() },
            { engine?.stop(); engine = null },
            { wakeLease?.stop(); wakeLease = null },
            { if (wifiLock?.isHeld == true) wifiLock?.release(); wifiLock = null },
            { if (multicastLock?.isHeld == true) multicastLock?.release(); multicastLock = null },
            { restoreAudioOutput() },
            { clearWifiBinding() },
            { stopForeground(STOP_FOREGROUND_REMOVE) }
        ))
        if (failures > 0) record(SessionEvent.CLEANUP_FAILED)
        if (sessionRecorded) {
            try { SessionDiagnostics.stop(this) }
            catch (e: Exception) { Log.w("MonitorService", "Could not record session stop", e) }
            sessionRecorded = false
        }
        role = null
        MonitorBus.state.value = MonitorState(error = MonitorBus.state.value.error)
        super.onDestroy()
    }
}
