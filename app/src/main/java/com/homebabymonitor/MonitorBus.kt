package com.homebabymonitor

import kotlinx.coroutines.flow.MutableStateFlow
import com.homebabymonitor.core.TrackSinks
import com.homebabymonitor.core.SessionWatchdog.AudioStatus
import org.webrtc.EglBase
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

/** Live state for the activity and the local foreground service. */
enum class Role { BABY, PARENT }

data class MonitorState(
    val role: Role? = null,
    val status: String = "Выберите режим на этом телефоне",
    val connected: Boolean = false,
    val audioOnly: Boolean = false,
    val modeChanging: Boolean = false,
    val audioLevel: Float? = null,
    val audioStatus: AudioStatus = AudioStatus.INACTIVE,
    val localIp: String = "—",
    val remoteIp: String = "",
    val pairingPin: String = "",
    val remoteBattery: Int? = null,
    val charging: Boolean = false,
    val lastSoundAt: Long = 0,
    val nightMode: Boolean = false,
    val nightProcessingStatus: String = "",
    val torchOn: Boolean = false,
    val videoQuality: String = "AUTO",
    val actualVideoQuality: String = "",
    val codecSupport: String = "",
    val negotiatedCodec: String = "",
    val videoTiming: String = "",
    val hardwareLimit: Long = 0L,
    val actualVideo: String = "",
    val networkVideo: String = "",
    val musicSound: String = "OFF",
    val musicRemainingSeconds: Int = 0,
    val musicVolume: Int = 20,
    val cameraMicEnabled: Boolean = true,
    val speakerEnabled: Boolean = true,
    val playbackVolume: Int = 100,
    val talking: Boolean = false,
    val microphoneCaptureHealthy: Boolean? = null,
    val cameraRecoveryStatus: String = "",
    val remoteCameraFault: Boolean = false,
    val incidentTitle: String = "",
    val incidentToken: String = "",
    val incidentBlocksVideo: Boolean = false,
    val incidentAcknowledged: Boolean = false,
    val error: String = ""
)

object MonitorBus {
    val state = MutableStateFlow(MonitorState())
    val eglBase: EglBase by lazy { EglBase.create() }

    private val remote = TrackSinks<VideoTrack, SurfaceViewRenderer>(
        { track, renderer -> track.addSink(renderer) },
        { track, renderer -> track.removeSink(renderer) }
    )
    private val camera = TrackSinks<VideoTrack, SurfaceViewRenderer>(
        { track, renderer -> track.addSink(renderer) },
        { track, renderer -> track.removeSink(renderer) }
    )

    fun setVideoTrack(track: VideoTrack?) = remote.replace(track)
    fun setCameraVideoTrack(track: VideoTrack?) = camera.replace(track)

    fun attachRenderer(view: SurfaceViewRenderer, cameraPreview: Boolean) =
        (if (cameraPreview) camera else remote).attach(view)

    fun detachRenderer(view: SurfaceViewRenderer, cameraPreview: Boolean) =
        (if (cameraPreview) camera else remote).detach(view)

    fun mutate(transform: (MonitorState) -> MonitorState) {
        synchronized(this) { state.value = transform(state.value) }
    }
}
