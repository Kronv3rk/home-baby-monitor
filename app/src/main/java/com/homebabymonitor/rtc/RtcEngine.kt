package com.homebabymonitor.rtc

import android.content.Context
import android.media.AudioFormat
import android.util.Log
import com.homebabymonitor.MonitorBus
import com.homebabymonitor.Role
import com.homebabymonitor.core.AudioTrigger
import com.homebabymonitor.core.VideoQuality
import com.homebabymonitor.core.CaptureOption
import com.homebabymonitor.core.AdaptiveVideoPolicy
import com.homebabymonitor.core.VideoEndpointLimit
import com.homebabymonitor.core.ReceptionHealth
import com.homebabymonitor.core.VideoReceptionCounters
import com.homebabymonitor.core.VideoReceptionSampler
import com.homebabymonitor.core.VideoCodecBudgets
import com.homebabymonitor.core.VideoCodecProfiles
import com.homebabymonitor.core.VideoCodecPreference
import com.homebabymonitor.core.PlaybackTimingSampler
import com.homebabymonitor.core.PlaybackTimingCounters
import com.homebabymonitor.core.CaptureRecoveryGate
import com.homebabymonitor.core.InitializationGate
import com.homebabymonitor.core.WireMessage
import com.homebabymonitor.core.VideoModeTransition
import com.homebabymonitor.core.VideoRateGuard
import com.homebabymonitor.core.ControlTraffic
import org.webrtc.*
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

class RtcEngine(
    private val context: Context,
    private val role: Role,
    private val emitSignaling: (WireMessage) -> Unit,
    private val onConnection: (Boolean) -> Unit,
    private val onControl: (String) -> Unit,
    private val onVideoFrame: () -> Unit,
    private val onCaptureMetrics: (String) -> Unit,
    private val onError: (String) -> Unit,
    initialQuality: VideoQuality = VideoQuality.FHD_30,
    audioOnly: Boolean = false
) {
    private val videoMode = VideoModeTransition(audioOnly)
    private val audioOnly get() = videoMode.audioOnly
    private val audioDetector = AudioTrigger()
    private var sampleCount = 0
    private var lastReportAt = android.os.SystemClock.elapsedRealtime()
    private val recovery = CaptureRecoveryGate()
    private val night = NightFrameProcessor { width, height ->
        recovery.frame(android.os.SystemClock.elapsedRealtime())
        sampleCount++
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastReportAt >= 1500) {
            val measuredFps = (sampleCount * 1000L / (now - lastReportAt)).toInt()
            sampleCount = 0
            lastReportAt = now
            onCaptureMetrics("${width}×${height} · ${measuredFps} к/с")
        }
    }
    private val egl = MonitorBus.eglBase
    private var capturer: CameraVideoCapturer? = null
    private var cameraEnumerator: CameraEnumerator? = null
    private var cameraName: String? = null
    private var videoSender: RtpSender? = null
    private var videoTransceiver: RtpTransceiver? = null
    private var requestedQuality = initialQuality
    private var qualityProfile = VideoQuality.FHD_30
    private var currentCapture = CaptureOption(1280, 720, 30)
    private var cameraFormats: List<CaptureOption> = emptyList()
    private var hardwareLimit = VideoEndpointLimit.UNKNOWN
    private var receiverLimit = VideoEndpointLimit.UNKNOWN
    private var localCodecBudgets = VideoCodecBudgets(emptyMap())
    private var receiverCodecBudgets = VideoCodecBudgets(emptyMap())
    private var localCodecProfiles = VideoCodecProfiles.EMPTY
    private var receiverCodecProfiles = VideoCodecProfiles.EMPTY
    private var negotiatedVideoCodec: String? = null
    private var thermalSevere = false
    private val adaptive = AdaptiveVideoPolicy()
    private val videoRate = VideoRateGuard()
    private var appliedVideoCeiling: Int? = null
    private var appliedVideoFps: Int? = null
    private var autoInitialized = false
    @Volatile private var lastMicrophoneSamplesAt = 0L
    @Volatile private var audioPeerConnectedAt = 0L
    private var supportedCodecNames = ""
    @Volatile private var receptionSampler = VideoReceptionSampler()
    private val timingSampler = PlaybackTimingSampler()
    @Volatile private var cameraMicEnabled = true
    @Volatile private var playbackEnabled = true
    @Volatile private var playbackVolume = 100
    private var inboundAudioTrack: AudioTrack? = null
    private var texture: SurfaceTextureHelper? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null
    private var factory: PeerConnectionFactory? = null
    @Volatile private var peer: PeerConnection? = null
    @Volatile private var channel: DataChannel? = null
    @Volatile private var feedbackChannel: DataChannel? = null
    @Volatile private var feedbackSupported = false
    private val feedbackSent = AtomicBoolean(false)
    private var observedVideoTrack: VideoTrack? = null
    private var receivedFrames = 0
    private var lastReceivedReport = android.os.SystemClock.elapsedRealtime()
    private val frameWatcher = VideoSink { frame ->
        onVideoFrame()
        receivedFrames++
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastReceivedReport >= 1500) {
            val fps = (receivedFrames * 1000L / (now - lastReceivedReport)).toInt()
            receivedFrames = 0
            lastReceivedReport = now
            onControl("LOCAL_RECEIVED:${frame.buffer.width}×${frame.buffer.height} · ${fps} к/с")
        }
    }
    private var remoteSdpApplied = false
    private val queuedIce = mutableListOf<IceCandidate>()
    private val closing = AtomicBoolean(false)
    @Volatile private var peerGeneration = 0L

    companion object {
        private val initialization = InitializationGate()
        private fun initialize(context: Context) {
            initialization.ensure {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(context.applicationContext).createInitializationOptions()
                )
            }
        }
    }

    fun start() {
        initialize(context)
        val module = JavaAudioDeviceModule.builder(context)
            .setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true)
            .setSamplesReadyCallback { samples ->
                if (role == Role.BABY && cameraMicEnabled && samples.audioFormat == AudioFormat.ENCODING_PCM_16BIT) {
                    lastMicrophoneSamplesAt = android.os.SystemClock.elapsedRealtime()
                    if (audioDetector.feed(samples.data, samples.sampleRate, samples.channelCount, android.os.SystemClock.elapsedRealtime())) {
                        sendControl("SOUND")
                        onControl("LOCAL_SOUND")
                    }
                }
            }
            .createAudioDeviceModule()
        try {
            val encoderFactory = DefaultVideoEncoderFactory(egl.eglBaseContext, true, true)
            val decoderFactory = DefaultVideoDecoderFactory(egl.eglBaseContext)
            val platformCodecs = if (role == Role.BABY)
                HardwareVideoEncoderFactory(egl.eglBaseContext, true, true).supportedCodecs.map { it.name }.toSet()
                else HardwareVideoDecoderFactory(egl.eglBaseContext).supportedCodecs.map { it.name }.toSet()
            val capabilities = DeviceVideoCapabilities.probe(role == Role.BABY, platformCodecs)
            hardwareLimit = capabilities.limit
            localCodecBudgets = capabilities.budgets
            localCodecProfiles = capabilities.profiles
            supportedCodecNames = capabilities.codecs
            factory = PeerConnectionFactory.builder()
                .setAudioDeviceModule(module)
                .setVideoEncoderFactory(encoderFactory)
                .setVideoDecoderFactory(decoderFactory)
                .createPeerConnectionFactory()
        } finally {
            module.release()
        }
        audioSource = factory?.createAudioSource(MediaConstraints())
        audioTrack = factory?.createAudioTrack("microphone", audioSource)
        audioTrack?.setEnabled(role == Role.BABY && cameraMicEnabled)
        if (role == Role.BABY && !audioOnly && !openCamera()) {
            releaseVideoCapture()
            throw IllegalStateException("Camera initialization failed")
        }
    }

    fun localEndpointLimit(): VideoEndpointLimit = hardwareLimit
    fun localCodecBudgets(): VideoCodecBudgets = localCodecBudgets
    internal fun localCodecProfiles(): VideoCodecProfiles = localCodecProfiles
    fun localCodecDescription(): String = supportedCodecNames
    fun negotiatedCodec(): String = negotiatedVideoCodec ?: "не определён"

    @Synchronized private fun eligibleProfiles(): List<VideoQuality> {
        // Codec throughput must refer to the negotiated RTP codec on *both* endpoints.
        // The fastest unrelated decoder must never unlock a 4K H264 stream.
        val codec = negotiatedVideoCodec
        val encoder = if (codec != null) localCodecBudgets.rateFor(codec)
            else VideoEndpointLimit.UNKNOWN.maxPixelsPerSecond
        val decoder = if (codec != null) receiverCodecBudgets.rateFor(codec)
            else VideoEndpointLimit.UNKNOWN.maxPixelsPerSecond
        return localCodecProfiles.eligible(cameraFormats, codec, receiverCodecProfiles,
            thermalSevere, encoder, minOf(decoder, receiverLimit.maxPixelsPerSecond))
    }

    @Synchronized private fun initialCameraQuality(): VideoQuality {
        val allowed = eligibleProfiles()
        if (requestedQuality != VideoQuality.AUTO)
            return AdaptiveVideoPolicy.limitManual(requestedQuality, allowed)
        if (!autoInitialized || adaptive.active !in allowed) {
            autoInitialized = true
            return adaptive.reset(allowed, android.os.SystemClock.elapsedRealtime())
        }
        return adaptive.active
    }

    private fun openCamera(): Boolean {
        val cameraEnum: CameraEnumerator = if (Camera2Enumerator.isSupported(context)) Camera2Enumerator(context) else Camera1Enumerator(false)
        val back = cameraEnum.deviceNames.firstOrNull { cameraEnum.isBackFacing(it) }
        val choice = back ?: cameraEnum.deviceNames.firstOrNull()
        if (choice == null) { onError("На телефоне не найдена камера"); return false }
        cameraEnumerator = cameraEnum
        cameraName = choice
        cameraFormats = cameraEnum.getSupportedFormats(choice).map {
            val raw = it.framerate.max
            CaptureOption(it.width, it.height, if (raw > 1000) raw / 1000 else raw)
        }
        capturer = cameraEnum.createCapturer(choice, null)
        if (capturer == null) { onError("Не удалось открыть камеру"); return false }
        videoSource = factory?.createVideoSource(false)
        videoSource?.setVideoProcessor(night)
        texture = SurfaceTextureHelper.create("camera-capture", egl.eglBaseContext)
        capturer?.initialize(texture, context, videoSource?.capturerObserver)
        try {
            videoTrack = factory?.createVideoTrack("camera", videoSource)
            MonitorBus.setCameraVideoTrack(videoTrack)
            qualityProfile = initialCameraQuality()
            currentCapture = chooseCapture(qualityProfile)
            night.configureCaptureFps(currentCapture.fps)
            recovery.start(android.os.SystemClock.elapsedRealtime())
            capturer?.startCapture(currentCapture.width, currentCapture.height, currentCapture.fps)
            return videoTrack != null
        } catch (e: Exception) { onError("Ошибка запуска камеры: ${e.message}"); return false }
    }

    private fun releaseVideoCapture() {
        var stopFailure: Exception? = null
        try { capturer?.stopCapture() } catch (e: Exception) { stopFailure = e }
        capturer?.dispose(); capturer = null
        MonitorBus.setCameraVideoTrack(null)
        videoTrack?.dispose(); videoTrack = null
        videoSource?.dispose(); videoSource = null
        texture?.dispose(); texture = null
        cameraEnumerator = null
        cameraName = null
        cameraFormats = emptyList()
        autoInitialized = false
        stopFailure?.let { throw it }
    }

    /** Switch only video resources; leave the peer, data channel and audio tracks intact. */
    @Synchronized fun changeVideoMode(targetAudioOnly: Boolean): Boolean {
        if (role != Role.BABY || factory == null) return false
        if (targetAudioOnly == audioOnly) return true
        val connection = peer
        val sender = videoSender
        // Never attach to an unnegotiated or rejected video m-line.
        if (connection != null && (sender == null ||
                connection.signalingState() != PeerConnection.SignalingState.STABLE ||
                videoTransceiver?.currentDirection !in setOf(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY,
                    RtpTransceiver.RtpTransceiverDirection.SEND_RECV))) return false
        val success = videoMode.change(targetAudioOnly,
            detach = { sender?.setTrack(null, false) ?: (connection == null) },
            release = ::releaseVideoCapture,
            open = ::openCamera,
            attach = { videoTrack?.let { sender?.setTrack(it, false) ?: (connection == null) } == true })
        if (success && !targetAudioOnly) {
            appliedVideoCeiling = null
            appliedVideoFps = null
            updateEncoderBitrate()
        }
        return success
    }

    @Synchronized fun preparePeer(initiator: Boolean) {
        closePeer()
        closing.set(false)
        val myGeneration = peerGeneration
        remoteSdpApplied = false
        queuedIce.clear()
        val config = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }
        val observer = object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceCandidate(candidate: IceCandidate) {
                if (!closing.get() && myGeneration == peerGeneration)
                    emitSignaling(WireMessage.Ice(candidate.sdpMid ?: "", candidate.sdpMLineIndex, candidate.sdp))
            }
            override fun onIceCandidatesRemoved(candidates: Array<IceCandidate>) {}
            override fun onAddStream(stream: MediaStream) {}
            override fun onRemoveStream(stream: MediaStream) {}
            override fun onDataChannel(dataChannel: DataChannel) {
                if (myGeneration == peerGeneration && !closing.get()) installChannel(dataChannel)
            }
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: RtpReceiver, streams: Array<MediaStream>) {
                if (myGeneration == peerGeneration && !closing.get()) attachIncomingTrack(receiver.track())
            }
            override fun onTrack(transceiver: RtpTransceiver) {
                if (myGeneration == peerGeneration && !closing.get()) attachIncomingTrack(transceiver.receiver.track())
            }
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                if (myGeneration != peerGeneration || closing.get()) return
                when (state) {
                    PeerConnection.IceConnectionState.CONNECTED, PeerConnection.IceConnectionState.COMPLETED -> {
                        if (role == Role.BABY && audioPeerConnectedAt == 0L)
                            audioPeerConnectedAt = android.os.SystemClock.elapsedRealtime()
                        onConnection(true)
                    }
                    PeerConnection.IceConnectionState.FAILED, PeerConnection.IceConnectionState.DISCONNECTED,
                    PeerConnection.IceConnectionState.CLOSED -> onConnection(false)
                    else -> Unit
                }
            }
        }
        val connection = factory?.createPeerConnection(config, observer)
        if (connection == null) { onError("Не удалось создать WebRTC-соединение"); return }
        peer = connection
        audioTrack?.let { track ->
            val sender = connection.addTrack(track, listOf("local"))
            try {
                val parameters = sender.parameters
                parameters.encodings.forEach { it.bitratePriority = 2.0 }
                if (!sender.setParameters(parameters)) Log.w("RtcEngine", "Audio priority request rejected")
            } catch (e: Exception) { Log.w("RtcEngine", "Audio priority unavailable", e) }
        }
        if (role == Role.BABY) videoTrack?.let {
            videoSender = connection.addTrack(it, listOf("local"))
            updateEncoderBitrate()

        }
        if (role == Role.PARENT) {
            connection.addTransceiver(
                MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
                RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY)
            )
            installChannel(connection.createDataChannel("controls", DataChannel.Init()))
        }
        // Apply codec order before SDP exchange; never exclude RTX/RED/FEC or fallback codecs.
        // Each end ranks its own hardware; normal offer/answer intersects compatible codecs.
        try {
            val videoType = MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO
            val supported = if (role == Role.BABY)
                factory?.getRtpSenderCapabilities(videoType)?.codecs.orEmpty()
            else factory?.getRtpReceiverCapabilities(videoType)?.codecs.orEmpty()
            if (supported.isNotEmpty()) {
                val preference = supported.sortedWith(
                    compareBy<RtpCapabilities.CodecCapability> {
                        VideoCodecPreference.rank(it.name, localCodecBudgets)
                    }
                )
                val videoTransceivers = connection.transceivers.filter { it.mediaType == videoType }
                videoTransceivers.forEach { it.setCodecPreferences(preference) }
                if (role == Role.BABY) videoTransceiver = videoTransceivers.firstOrNull()
            }
        } catch (e: Exception) {
            Log.w("RtcEngine", "Hardware codec preference failed; WebRTC default will be used", e)
        }
        if (initiator) createOffer()
    }

    private fun attachIncomingTrack(track: MediaStreamTrack?) {
        when (track) {
            is VideoTrack -> if (role == Role.PARENT) attachVideoTrack(track)
            is AudioTrack -> {
                inboundAudioTrack = track
                applyPlaybackVolume()
            }
        }
    }

    private fun applyPlaybackVolume() {
        try { inboundAudioTrack?.setVolume(if (playbackEnabled) playbackVolume / 100.0 else 0.0) }
        catch (e: Exception) { Log.w("RtcEngine", "Incoming audio volume unavailable", e) }
    }

    fun setPlayback(enabled: Boolean, volume: Int) {
        playbackEnabled = enabled
        playbackVolume = volume.coerceIn(0, 100)
        applyPlaybackVolume()
    }

    fun setCameraMicrophone(enabled: Boolean) {
        if (role != Role.BABY) return
        cameraMicEnabled = enabled
        if (enabled) lastMicrophoneSamplesAt = 0L
        audioTrack?.setEnabled(enabled)
    }

    /** A local capture-sample heartbeat, not a claim of audible sound at the monitor. */
    fun microphoneCaptureStatus(nowMillis: Long): String {
        if (role != Role.BABY || !cameraMicEnabled) return "OFF"
        if (audioPeerConnectedAt <= 0L) return "UNKNOWN"
        val last = lastMicrophoneSamplesAt
        if (last > 0L && nowMillis >= last && nowMillis - last <= 10_000) return "ON"
        return if (nowMillis >= audioPeerConnectedAt &&
            nowMillis - audioPeerConnectedAt >= 15_000) "STALLED" else "UNKNOWN"
    }

    /** Incoming RTP packet count and optional audio level, without enabling the parent microphone. */
    fun pollAudioStats(onResult: (String, Long, Float?) -> Unit) {
        if (role != Role.PARENT || closing.get()) return
        val connection = peer ?: return
        val generation = peerGeneration
        try {
            connection.getStats { report ->
                if (closing.get() || generation != peerGeneration) return@getStats
                val audio = report.statsMap.values.firstOrNull { stat ->
                    stat.type == "inbound-rtp" &&
                        (stat.members["kind"] == "audio" || stat.members["mediaType"] == "audio")
                } ?: return@getStats
                val packets = (audio.members["packetsReceived"] as? Number)?.toLong() ?: return@getStats
                val level = (audio.members["audioLevel"] as? Number)?.toFloat()
                    ?.takeIf { it.isFinite() && it in 0f..1f }
                onResult(audio.id, packets, level)
            }
        } catch (e: Exception) { Log.w("RtcEngine", "Audio transport stats unavailable", e) }
    }

    /** Report actual received video bandwidth; ICE and encoder control remain adaptive. */
    fun pollVideoStats(
        onResult: (String) -> Unit,
        onFeedback: (ReceptionHealth) -> Unit = {},
        onTiming: (String) -> Unit = {}
    ) {
        if (role != Role.PARENT || closing.get()) return
        val connection = peer ?: return
        val generation = peerGeneration
        val sampler = receptionSampler
        try {
            connection.getStats { report ->
                if (closing.get() || generation != peerGeneration) return@getStats
                val video = report.statsMap.values.firstOrNull { stat ->
                    stat.type == "inbound-rtp" &&
                        (stat.members["kind"] == "video" || stat.members["mediaType"] == "video")
                }
                if (video != null) {
                    val bytes = (video.members["bytesReceived"] as? Number)?.toLong()
                    val packetsLost = (video.members["packetsLost"] as? Number)?.toLong()
                    val packetsReceived = (video.members["packetsReceived"] as? Number)?.toLong()
                    val decoded = (video.members["framesDecoded"] as? Number)?.toLong()
                    val dropped = (video.members["framesDropped"] as? Number)?.toLong()
                    val jitterSum = (video.members["jitterBufferDelay"] as? Number)?.toDouble()
                    val bufferCount = (video.members["jitterBufferEmittedCount"] as? Number)?.toLong()
                    val decoderSum = (video.members["totalDecodeTime"] as? Number)?.toDouble()
                    val freezeCount = (video.members["freezeCount"] as? Number)?.toLong()
                    if (jitterSum != null && bufferCount != null && decoderSum != null &&
                        decoded != null && freezeCount != null) {
                        timingSampler.record(PlaybackTimingCounters(jitterSum, bufferCount,
                            decoderSum, decoded, freezeCount))?.let { delta ->
                            val line = String.format(java.util.Locale.US,
                                "Буфер %.0f мс · декодирование %.0f мс",
                                delta.bufferMs, delta.decodeMs)
                            onTiming(line + if (delta.newFreezes > 0) " · замирания +${delta.newFreezes}" else "")
                        }
                    }
                    val codecId = video.members["codecId"] as? String
                    val mime = codecId?.let { report.statsMap[it]?.members?.get("mimeType") as? String }
                        ?.substringAfter('/', "")
                    val transport = (video.members["transportId"] as? String)?.let { report.statsMap[it] }
                    val selectedPair = (transport?.members?.get("selectedCandidatePairId") as? String)
                        ?.let { report.statsMap[it] }
                    val pairs = report.statsMap.values.filter {
                        it.type == "candidate-pair" && it.members["state"] == "succeeded"
                    }
                    val pair = selectedPair ?: pairs.singleOrNull { it.members["nominated"] == true }
                        ?: pairs.singleOrNull()
                    val rttMs = (pair?.members?.get("currentRoundTripTime") as? Number)
                        ?.toDouble()?.times(1000)
                    if (bytes != null && packetsReceived != null && packetsLost != null) {
                        val interval = sampler.record(VideoReceptionCounters(
                            video.id, video.timestampUs, bytes, packetsReceived, packetsLost,
                            decoded, dropped, (video.members["framesPerSecond"] as? Number)?.toDouble(), rttMs
                        )) ?: return@getStats
                        if (generation != peerGeneration || closing.get()) return@getStats
                        val label = String.format(java.util.Locale.US, "%.2f Мбит/с", interval.mbps)
                        onResult(label + (if (mime.isNullOrBlank()) "" else " · $mime") +
                            (if (packetsLost > 0) " · потери: $packetsLost" else ""))
                        interval.health?.let(onFeedback)
                    }
                }
            }
        } catch (e: Exception) { Log.w("RtcEngine", "Video transport stats unavailable", e) }
    }

    @Synchronized private fun attachVideoTrack(track: VideoTrack) {
        if (observedVideoTrack !== track) {
            observedVideoTrack?.removeSink(frameWatcher)
            observedVideoTrack = track
            track.addSink(frameWatcher)
        }
        MonitorBus.setVideoTrack(track)
    }

    private fun installChannel(newChannel: DataChannel?) {
        if (newChannel == null) return
        val feedback = newChannel.label() == "feedback-v1"
        when {
            feedback && feedbackSupported && feedbackChannel == null -> feedbackChannel = newChannel
            newChannel.label() == "controls" && channel == null -> channel = newChannel
            else -> { newChannel.close(); return }
        }
        val generation = peerGeneration
        newChannel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {
                if (feedback && generation == peerGeneration && !closing.get() &&
                    newChannel.state() == DataChannel.State.OPEN) Log.i("RtcEngine", "Expiring feedback channel open")
            }
            override fun onMessage(buffer: DataChannel.Buffer) {
                if (closing.get() || generation != peerGeneration || buffer.binary) return
                val data = buffer.data.slice()
                if (data.remaining() !in 1..2048) return
                val bytes = ByteArray(data.remaining())
                data.get(bytes)
                val message = String(bytes, StandardCharsets.UTF_8)
                if (feedback) {
                    if (role == Role.BABY && ControlTraffic.isFeedback(message)) onControl(message)
                    return
                }
                when {
                    role == Role.BABY && message == "TELEMETRY:1" -> {
                        feedbackSupported = true
                        sendControl("TELEMETRY_OK:1")
                    }
                    role == Role.PARENT && message == "TELEMETRY_OK:1" -> feedbackSupported = true
                    else -> onControl(message)
                }
            }
        })
    }

    private fun isChannelOpen(dc: DataChannel?): Boolean =
        try { dc?.state() == DataChannel.State.OPEN } catch (_: Exception) { false }

    /** Negotiate first on the legacy channel: older cameras must never see a second channel. */
    @Synchronized fun prepareFeedbackChannel() {
        if (role != Role.PARENT || closing.get() || !isChannelOpen(channel)) return
        if (!feedbackSupported) {
            sendControl("TELEMETRY:1")
            return
        }
        val previous = feedbackChannel
        if (previous != null && previous.state() != DataChannel.State.CLOSED) return
        try {
            if (previous != null) {
                previous.unregisterObserver()
                feedbackChannel = null
            }
            val init = DataChannel.Init().apply {
                ordered = true
                maxRetransmitTimeMs = 1200
            }
            installChannel(peer?.createDataChannel("feedback-v1", init))
        } catch (e: Exception) { Log.w("RtcEngine", "Feedback channel unavailable", e) }
    }

    fun sendReceptionHealth(health: ReceptionHealth): Boolean {
        if (!health.valid) return false
        val message = health.encode()
        val feedback = feedbackChannel
        if (!isChannelOpen(feedback)) return sendControl(message)
        val sent = sendMessage(feedback, message)
        if (sent && feedbackSent.compareAndSet(false, true))
            Log.i("RtcEngine", "Expiring feedback sent")
        return sent
    }

    fun sendControl(message: String): Boolean = sendMessage(channel, message)

    private fun sendMessage(dc: DataChannel?, message: String): Boolean {
        if (dc == null || closing.get()) return false
        return try {
            if (dc.state() != DataChannel.State.OPEN) return false
            val bytes = message.toByteArray(StandardCharsets.UTF_8)
            if (!ControlTraffic.canSend(message, dc.bufferedAmount(), bytes.size)) return false
            dc.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), false))
        } catch (_: Exception) { false }
    }

    fun onSignal(message: WireMessage) {
        when (message) {
            is WireMessage.Offer -> {
                setRemote(SessionDescription.Type.OFFER, message.sdp) {
                    // A receiver-only offer already contains a video m-line. Reserve its sender
                    // without opening a camera so audio-first sessions can later attach a track.
                    if (role == Role.BABY && audioOnly && videoSender == null) {
                        try {
                            val transceiver = peer?.transceivers?.firstOrNull {
                                it.mediaType == MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO && it.mid != null && !it.isStopped
                            }
                            if (transceiver?.setDirection(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY) == true) {
                                videoTransceiver = transceiver
                                videoSender = transceiver.sender
                                videoSender?.setStreams(listOf("local"))
                            }
                        } catch (e: Exception) { Log.w("RtcEngine", "Video sender reservation failed", e) }
                    }
                    createAnswer()
                }
            }
            is WireMessage.Answer -> {
                setRemote(SessionDescription.Type.ANSWER, message.sdp) {}
            }
            is WireMessage.Ice -> {
                val candidate = IceCandidate(message.mid, message.index, message.candidate)
                synchronized(queuedIce) {
                    if (remoteSdpApplied) peer?.addIceCandidate(candidate) else queuedIce.add(candidate)
                }
            }
            else -> Unit
        }
    }

    private fun setRemote(type: SessionDescription.Type, sdp: String, after: () -> Unit) {
        val connection = peer ?: return
        val generation = peerGeneration
        connection.setRemoteDescription(object : SimpleSdpObserver() {
            override fun onSetSuccess() {
                if (generation != peerGeneration || closing.get()) return
                synchronized(queuedIce) {
                    remoteSdpApplied = true
                    queuedIce.forEach { connection.addIceCandidate(it) }
                    queuedIce.clear()
                }
                after()
            }
            override fun onSetFailure(error: String?) { onError("Не удалось принять параметры видео: $error") }
        }, SessionDescription(type, sdp))
    }

    private fun createOffer() {
        val connection = peer ?: return
        val generation = peerGeneration
        connection.createOffer(object : SimpleSdpObserver() {
            override fun onCreateSuccess(description: SessionDescription) {
                if (generation == peerGeneration && !closing.get()) setLocal(description, WireMessage.Offer(description.description))
            }
            override fun onCreateFailure(error: String?) { onError("Ошибка создания предложения: $error") }
        }, MediaConstraints())
    }

    private fun createAnswer() {
        val connection = peer ?: return
        val generation = peerGeneration
        connection.createAnswer(object : SimpleSdpObserver() {
            override fun onCreateSuccess(description: SessionDescription) {
                if (generation == peerGeneration && !closing.get()) setLocal(description, WireMessage.Answer(description.description))
            }
            override fun onCreateFailure(error: String?) { onError("Ошибка ответа камеры: $error") }
        }, MediaConstraints())
    }

    private fun setLocal(description: SessionDescription, signal: WireMessage) {
        val connection = peer ?: return
        val generation = peerGeneration
        connection.setLocalDescription(object : SimpleSdpObserver() {
            override fun onSetSuccess() { if (generation == peerGeneration && !closing.get()) emitSignaling(signal) }
            override fun onSetFailure(error: String?) { onError("Ошибка настройки соединения: $error") }
        }, description)
    }

    private fun chooseCapture(profile: VideoQuality): CaptureOption {
        val formats = cameraName?.let { cameraEnumerator?.getSupportedFormats(it) }.orEmpty()
        val options = formats.map {
            val rawFps = it.framerate.max
            CaptureOption(it.width, it.height, if (rawFps > 1000) rawFps / 1000 else rawFps)
        }
        return profile.chooseFormat(options)
    }

    private fun updateEncoderBitrate() {
        val sender = videoSender ?: return
        try {
            val ceiling = videoRate.limit(qualityProfile.maxBitrateBps)
            val fps = minOf(qualityProfile.fps, currentCapture.fps)
            if (ceiling == appliedVideoCeiling && fps == appliedVideoFps) return
            val parameters = sender.parameters
            if (parameters.encodings.isEmpty()) return
            parameters.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE
            parameters.encodings.forEach {
                it.maxBitrateBps = ceiling
                it.minBitrateBps = null
                it.maxFramerate = fps
            }
            if (sender.setParameters(parameters)) {
                appliedVideoCeiling = ceiling
                appliedVideoFps = fps
                Log.i("RtcEngine", "Video sender ceiling: $ceiling bps")
            } else Log.w("RtcEngine", "Video sender parameters rejected")
        } catch (e: Exception) {
            Log.w("RtcEngine", "Video bitrate cannot be changed", e)
        }
    }

    /** Restart the same capturer without tearing down the audio/peer tracks.
     * Must be called on a service worker, never on the main/UI or capture thread.
     */
    @Synchronized fun recoverFrozenCapture(): CaptureRecoveryGate.Action {
        if (role != Role.BABY || capturer == null) return CaptureRecoveryGate.Action.NONE
        val action = recovery.next(android.os.SystemClock.elapsedRealtime())
        if (action != CaptureRecoveryGate.Action.RESTART) return action
        val current = capturer ?: return CaptureRecoveryGate.Action.NONE
        try {
            current.stopCapture()
            // The first recovery uses a low-cost fallback if even the selected
            // capture mode is too expensive for sustained operation.
            val request = if (requestedQuality == VideoQuality.AUTO) VideoQuality.HD else qualityProfile
            val selected = chooseCapture(request)
            current.startCapture(selected.width, selected.height, selected.fps)
            currentCapture = selected
            night.configureCaptureFps(selected.fps)
            qualityProfile = request
            adaptive.applied(request, android.os.SystemClock.elapsedRealtime())
            updateEncoderBitrate()
            Log.w("RtcEngine", "Restarted camera capturer after no frames")
        } catch (e: Exception) {
            Log.e("RtcEngine", "Camera capture recovery failed", e)
            onError("Не удалось восстановить видеосъёмку: ${e.message}")
        }
        return action
    }

    @Synchronized private fun applyCameraQuality(next: VideoQuality): CaptureOption {
        if (role != Role.BABY || capturer == null || qualityProfile == next) return currentCapture
        val requested = chooseCapture(next)
        try {
            capturer?.changeCaptureFormat(requested.width, requested.height, requested.fps)
            currentCapture = requested
            night.configureCaptureFps(requested.fps)
            qualityProfile = next
            adaptive.applied(next, android.os.SystemClock.elapsedRealtime())
            updateEncoderBitrate()

        } catch (e: Exception) {
            adaptive.applied(qualityProfile, android.os.SystemClock.elapsedRealtime())
            onError("Камера не сменила режим: ${e.message}")
        }
        return currentCapture
    }

    @Synchronized fun setQuality(value: VideoQuality): CaptureOption {
        if (value == VideoQuality.AUTO && requestedQuality != VideoQuality.AUTO)
            autoInitialized = false
        requestedQuality = value
        return applyCameraQuality(initialCameraQuality())
    }

    @Synchronized fun setReceiverLimit(limit: VideoEndpointLimit): VideoQuality? {
        if (role != Role.BABY || limit == receiverLimit) return null
        receiverLimit = limit // Legacy clients; does not unlock 4K without per-codec evidence.
        val previous = qualityProfile
        applyCameraQuality(initialCameraQuality())
        return if (previous != qualityProfile) qualityProfile else null
    }

    @Synchronized fun setReceiverCodecBudgets(budgets: VideoCodecBudgets): VideoQuality? {
        if (role != Role.BABY || budgets == receiverCodecBudgets) return null
        receiverCodecBudgets = budgets
        val previous = qualityProfile
        applyCameraQuality(initialCameraQuality())
        return if (previous != qualityProfile) qualityProfile else null
    }

    @Synchronized internal fun setReceiverCodecProfiles(profiles: VideoCodecProfiles): VideoQuality? {
        if (role != Role.BABY || profiles == receiverCodecProfiles) return null
        receiverCodecProfiles = profiles
        val previous = qualityProfile
        applyCameraQuality(initialCameraQuality())
        return if (previous != qualityProfile) qualityProfile else null
    }

    /** Must only be called for codec reported by a live RTP sender, not an SDP preference. */
    @Synchronized fun setNegotiatedVideoCodec(codecName: String): VideoQuality? {
        val normalized = codecName.uppercase()
        if (role != Role.BABY || normalized !in VideoCodecBudgets.KNOWN ||
            normalized == negotiatedVideoCodec) return null
        negotiatedVideoCodec = normalized
        val previous = qualityProfile
        applyCameraQuality(initialCameraQuality())
        return if (previous != qualityProfile) qualityProfile else null
    }

    fun pollSenderCodec(onSelected: (String) -> Unit) {
        if (role != Role.BABY || closing.get()) return
        val connection = peer ?: return
        val generation = peerGeneration
        try {
            connection.getStats { report ->
                if (closing.get() || generation != peerGeneration) return@getStats
                val video = report.statsMap.values.firstOrNull { stat ->
                    stat.type == "outbound-rtp" &&
                        (stat.members["kind"] == "video" || stat.members["mediaType"] == "video")
                } ?: return@getStats
                val codecId = video.members["codecId"] as? String ?: return@getStats
                val mime = report.statsMap[codecId]?.members?.get("mimeType") as? String ?: return@getStats
                val codec = mime.substringAfter('/').uppercase()
                if (codec in VideoCodecBudgets.KNOWN) onSelected(codec)
            }
        } catch (e: Exception) { Log.w("RtcEngine", "Sender codec statistics unavailable", e) }
    }

    @Synchronized fun setThermalSevere(severe: Boolean): VideoQuality? {
        if (role != Role.BABY || severe == thermalSevere) return null
        thermalSevere = severe
        val previous = qualityProfile
        applyCameraQuality(initialCameraQuality())
        return if (previous != qualityProfile) qualityProfile else null
    }

    @Synchronized fun receiveHealth(health: ReceptionHealth): VideoQuality? {
        if (role != Role.BABY || audioOnly || !health.valid || peer == null) return null
        val now = android.os.SystemClock.elapsedRealtime()
        videoRate.observe(health, now, qualityProfile.maxBitrateBps)
        updateEncoderBitrate()
        if (requestedQuality != VideoQuality.AUTO || thermalSevere) return null
        val next = adaptive.accept(health, eligibleProfiles(), now)
            ?: return null
        val previous = qualityProfile
        applyCameraQuality(next)
        return if (qualityProfile != previous) qualityProfile else null
    }

    fun activeQuality(): VideoQuality = qualityProfile

    fun setTalking(value: Boolean) {
        if (role == Role.PARENT) audioTrack?.setEnabled(value)
    }

    fun setNight(value: Boolean) {
        night.enabled = value
    }

    /** Returns the actual processing path, never just the requested night toggle. */
    fun nightProcessingStatus(): String =
        "${night.modeCode()}:${night.lastProcessingMs().coerceIn(0, 5000)}"

    @Synchronized fun closePeer() {
        closing.set(true)
        peerGeneration++
        MonitorBus.setVideoTrack(null)
        observedVideoTrack?.removeSink(frameWatcher)
        observedVideoTrack = null
        try { channel?.unregisterObserver() } catch (_: Exception) {}
        try { channel?.close() } catch (_: Exception) {}
        channel = null
        try { feedbackChannel?.unregisterObserver() } catch (_: Exception) {}
        try { feedbackChannel?.close() } catch (_: Exception) {}
        feedbackChannel = null
        feedbackSupported = false
        feedbackSent.set(false)
        inboundAudioTrack = null
        receptionSampler = VideoReceptionSampler()
        receivedFrames = 0
        lastReceivedReport = android.os.SystemClock.elapsedRealtime()
        timingSampler.reset()
        if (role == Role.BABY) {
            receiverLimit = VideoEndpointLimit.UNKNOWN
            receiverCodecBudgets = VideoCodecBudgets(emptyMap())
            receiverCodecProfiles = VideoCodecProfiles.EMPTY
            negotiatedVideoCodec = null
            audioPeerConnectedAt = 0L
            autoInitialized = false
        }
        videoRate.reset()
        appliedVideoCeiling = null
        appliedVideoFps = null
        videoSender = null
        videoTransceiver = null
        try { peer?.close() } catch (_: Exception) {}
        try { peer?.dispose() } catch (_: Exception) {}
        peer = null
        // A reconnected monitor may support different codecs; restore the safe capture mode.
        if (role == Role.BABY && capturer != null) {
            applyCameraQuality(initialCameraQuality())
        }
    }

    @Synchronized fun stop() {
        closePeer()
        try { releaseVideoCapture() } catch (e: Exception) { Log.w("RtcEngine", "Video release failed", e) }
        audioTrack?.dispose(); audioTrack = null
        audioSource?.dispose(); audioSource = null
        factory?.dispose(); factory = null
    }
}

open class SimpleSdpObserver : SdpObserver {
    override fun onCreateSuccess(description: SessionDescription) {}
    override fun onSetSuccess() {}
    override fun onCreateFailure(error: String?) {}
    override fun onSetFailure(error: String?) {}
}
