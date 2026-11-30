package com.homebabymonitor.core

internal data class VideoReceptionCounters(
    val streamId: String,
    val timestampUs: Double,
    val bytes: Long,
    val received: Long,
    val lost: Long,
    val decoded: Long?,
    val dropped: Long?,
    val reportedFps: Double?,
    val roundTripMs: Double?
)

internal data class VideoReceptionInterval(val mbps: Double, val health: ReceptionHealth?)

/** Derive feedback from consecutive snapshots of one RTP stream, never cumulative totals. */
internal class VideoReceptionSampler {
    private var previous: VideoReceptionCounters? = null

    @Synchronized fun record(current: VideoReceptionCounters): VideoReceptionInterval? {
        if (!current.timestampUs.isFinite() || current.timestampUs < 0 ||
            current.bytes < 0 || current.received < 0 ||
            (current.decoded ?: 0) < 0 || (current.dropped ?: 0) < 0) return null
        val old = previous
        if (old != null && current.timestampUs <= old.timestampUs) return null
        previous = current
        if (old == null || old.streamId != current.streamId ||
            current.bytes < old.bytes || current.received < old.received) return null

        fun delta(now: Long?, before: Long?): Long? =
            if (now == null || before == null) null else now - before
        val decoded = delta(current.decoded, old.decoded)
        val dropped = delta(current.dropped, old.dropped)
        if ((decoded ?: 0) < 0 || (dropped ?: 0) < 0) return null
        val elapsed = current.timestampUs - old.timestampUs
        val mbps = (current.bytes - old.bytes) * 8.0 / elapsed
        val gained = current.received - old.received
        // Late packets can reduce cumulative RTP loss. Do not count this as new loss.
        val lost = (current.lost - old.lost).coerceAtLeast(0)
        val fps = if (decoded != null) decoded * 1_000_000.0 / elapsed else current.reportedFps
        val rtt = current.roundTripMs
        val frameTotal = (decoded ?: 0) + (dropped ?: 0)
        val health = if (gained + lost > 0 && fps != null && rtt != null) {
            ReceptionHealth(fps, 100.0 * lost / (gained + lost), rtt,
                if (frameTotal > 0) 100.0 * (dropped ?: 0) / frameTotal else 0.0)
                .takeIf { it.valid }
        } else null
        return VideoReceptionInterval(mbps, health)
    }
}
