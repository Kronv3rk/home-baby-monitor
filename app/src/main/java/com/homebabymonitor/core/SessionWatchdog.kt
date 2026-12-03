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
    enum class AudioStatus { INACTIVE, DISABLED, WAITING, LIVE, STALE }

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
    private var lastAudioSample: Long? = null
    private var audioStreamId: String? = null
    private var audioExpected = false
    private var audioSince: Long? = null

    @Synchronized fun started(nowMillis: Long) {
        startedAt = nowMillis
        connectedAt = null
        disconnectedAt = null
        lastHeartbeat = null
        lastFrame = null
        wasConnected = false
        audioOnly = false
        audioExpected = false
        mediaSince = null
        lastAudio = null
        lastAudioPackets = null
        lastAudioSample = null
        audioStreamId = null
        audioSince = null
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
        lastAudioSample = null
        audioStreamId = null
        audioSince = nowMillis
    }

    @Synchronized fun disconnected(nowMillis: Long) {
        if (startedAt == null) return
        connectedAt = null
        lastFrame = null
        lastHeartbeat = null
        mediaSince = null
        lastAudio = null
        lastAudioPackets = null
        lastAudioSample = null
        audioStreamId = null
        audioSince = null
        if (wasConnected && disconnectedAt == null) disconnectedAt = nowMillis
    }

    @Synchronized fun heartbeat(nowMillis: Long) {
        val connected = connectedAt ?: return
        if (nowMillis >= (lastHeartbeat ?: connected)) lastHeartbeat = nowMillis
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
        audioSince = if (connectedAt != null) nowMillis else null
    }

    @Synchronized fun setAudioExpected(enabled: Boolean, nowMillis: Long) {
        if (audioExpected == enabled) return
        audioExpected = enabled
        lastAudio = null
        audioSince = if (connectedAt != null) nowMillis else null
    }

    @Synchronized fun audioStatus(nowMillis: Long): AudioStatus {
        val connected = connectedAt ?: return AudioStatus.INACTIVE
        if (!audioOnly && !audioExpected) return AudioStatus.DISABLED
        val since = audioSince ?: connected
        val sample = lastAudio
        if (nowMillis - (sample ?: since) >= 3_000) return AudioStatus.STALE
        return if (sample == null || nowMillis < sample) AudioStatus.WAITING else AudioStatus.LIVE
    }

    /** Only increasing inbound RTP counters count as fresh audio; stream changes need a new baseline. */
    @Synchronized fun audioPackets(nowMillis: Long, packets: Long, streamId: String = ""): Boolean {
        val connected = connectedAt ?: return false
        if (nowMillis < connected || packets < 0 ||
            lastAudioSample?.let { nowMillis <= it } == true) return false
        lastAudioSample = nowMillis
        if (audioStreamId != null && audioStreamId != streamId) {
            audioStreamId = streamId
            lastAudioPackets = packets
            // Keep the last proven progress as the deadline anchor.
            lastAudio?.let { audioSince = it }
            lastAudio = null
            return false
        }
        audioStreamId = streamId
        val previous = lastAudioPackets ?: 0L
        if (packets <= previous) return false
        lastAudioPackets = packets
        if ((!audioOnly && !audioExpected) || nowMillis < (audioSince ?: connected)) return false
        lastAudio = nowMillis
        return true
    }

    @Synchronized fun problem(nowMillis: Long): Problem? = problems(nowMillis).firstOrNull()

    @Synchronized fun problems(nowMillis: Long): Set<Problem> {
        val connected = connectedAt
        if (connected == null) {
            val disconnected = disconnectedAt
            if (disconnected != null) {
                return if (nowMillis >= disconnected &&
                    nowMillis - disconnected >= reconnectTimeoutMillis)
                    setOf(Problem.CONNECTION_LOST) else emptySet()
            }
            val started = startedAt ?: return emptySet()
            return if (nowMillis >= started && nowMillis - started >= startupTimeoutMillis)
                setOf(Problem.NEVER_CONNECTED) else emptySet()
        }
        val beat = lastHeartbeat ?: connected
        if (nowMillis >= beat && nowMillis - beat > heartbeatTimeoutMillis)
            return setOf(Problem.HEARTBEAT_MISSING)
        return buildSet {
            val video = lastFrame ?: mediaSince ?: connected
            if (!audioOnly && nowMillis >= video && nowMillis - video > videoTimeoutMillis)
                add(Problem.VIDEO_MISSING)
            val audio = lastAudio ?: audioSince ?: connected
            if ((audioOnly || audioExpected) && nowMillis >= audio && nowMillis - audio > videoTimeoutMillis)
                add(Problem.AUDIO_MISSING)
        }
    }
}
