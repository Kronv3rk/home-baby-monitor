package com.homebabymonitor.core

/**
 * Independent heartbeat and decoded-frame checks using a monotonic clock.
 * Reconnects must start a fresh epoch; an old session cannot provide fresh heartbeats.
 */
class SessionWatchdog(
    private val startupTimeoutMillis: Long = 30_000,
    private val heartbeatTimeoutMillis: Long = 8_000,
    private val videoTimeoutMillis: Long = 12_000,
    private val reconnectTimeoutMillis: Long = 8_000
) {
    enum class Problem { NEVER_CONNECTED, CONNECTION_LOST, HEARTBEAT_MISSING, VIDEO_MISSING, AUDIO_MISSING }
    enum class VideoStatus { INACTIVE, WAITING, LIVE, STALE }

    private var startedAt: Long? = null
    private var connectedAt: Long? = null
    private var disconnectedAt: Long? = null
    private var lastHeartbeat: Long? = null
    private var lastFrame: Long? = null
    private var wasConnected = false
    private var audioOnly = false
    private var mediaSince: Long? = null
    private var lastAudio: Long? = null
    private var lastAudioPackets: Long? = null

    @Synchronized fun started(nowMillis: Long) {
        startedAt = nowMillis
        connectedAt = null
        disconnectedAt = null
        lastHeartbeat = null
        lastFrame = null
        wasConnected = false
        audioOnly = false
        mediaSince = null
        lastAudio = null
        lastAudioPackets = null
    }

    @Synchronized fun connected(nowMillis: Long) {
        connectedAt = nowMillis
        disconnectedAt = null
        lastHeartbeat = nowMillis
        lastFrame = null
        wasConnected = true
        mediaSince = nowMillis
        lastAudio = null
        lastAudioPackets = null
    }

    @Synchronized fun disconnected(nowMillis: Long) {
        if (startedAt == null) return
        connectedAt = null
        lastFrame = null
        lastHeartbeat = null
        mediaSince = null
        lastAudio = null
        lastAudioPackets = null
        if (wasConnected && disconnectedAt == null) disconnectedAt = nowMillis
    }

    @Synchronized fun heartbeat(nowMillis: Long) {
        if (connectedAt != null) lastHeartbeat = nowMillis
    }

    @Synchronized fun videoFrame(nowMillis: Long) {
        val since = mediaSince ?: return
        if (connectedAt == null || audioOnly || nowMillis < since ||
            nowMillis < (lastFrame ?: since)) return
        lastFrame = nowMillis
    }

    /** Presentation freshness is intentionally shorter than the reconnect/alarm timeout. */
    @Synchronized fun videoStatus(nowMillis: Long): VideoStatus {
        val since = mediaSince ?: return VideoStatus.INACTIVE
        if (connectedAt == null || audioOnly) return VideoStatus.INACTIVE
        val frame = lastFrame
        if (nowMillis - (frame ?: since) >= 3_000) return VideoStatus.STALE
        return if (frame == null || nowMillis < frame) VideoStatus.WAITING else VideoStatus.LIVE
    }

    @Synchronized fun setAudioOnly(enabled: Boolean, nowMillis: Long) {
        if (audioOnly == enabled) return
        audioOnly = enabled
        mediaSince = if (connectedAt != null) nowMillis else null
        lastFrame = null
        lastAudio = null
    }

    /** Only increasing inbound RTP counters count as fresh audio. */
    @Synchronized fun audioPackets(nowMillis: Long, packets: Long): Boolean {
        val connected = connectedAt ?: return false
        if (nowMillis < connected || packets < 0) return false
        val previous = lastAudioPackets ?: 0L
        if (packets <= previous) return false
        lastAudioPackets = packets
        if (!audioOnly || nowMillis < (mediaSince ?: connected)) return false
        lastAudio = nowMillis
        return true
    }

    @Synchronized fun problem(nowMillis: Long): Problem? {
        val connected = connectedAt
        if (connected == null) {
            val disconnected = disconnectedAt
            if (disconnected != null) {
                return if (nowMillis >= disconnected &&
                    nowMillis - disconnected >= reconnectTimeoutMillis)
                    Problem.CONNECTION_LOST else null
            }
            val started = startedAt ?: return null
            return if (nowMillis >= started && nowMillis - started >= startupTimeoutMillis)
                Problem.NEVER_CONNECTED else null
        }
        val beat = lastHeartbeat ?: connected
        if (nowMillis >= beat && nowMillis - beat > heartbeatTimeoutMillis)
            return Problem.HEARTBEAT_MISSING
        val media = (if (audioOnly) lastAudio else lastFrame) ?: mediaSince ?: connected
        if (nowMillis >= media && nowMillis - media > videoTimeoutMillis)
            return if (audioOnly) Problem.AUDIO_MISSING else Problem.VIDEO_MISSING
        return null
    }
}
