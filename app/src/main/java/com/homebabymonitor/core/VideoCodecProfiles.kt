package com.homebabymonitor.core

/** Exact profiles advertised by the hardware codec, not inferred from pixel throughput. */
internal data class VideoCodecProfiles(val profiles: Map<String, Set<VideoQuality>>) {
    init {
        require(profiles.keys.all { it in VideoCodecBudgets.KNOWN })
        require(profiles.values.all { it.isNotEmpty() && it.all { p -> p in AdaptiveVideoPolicy.ordered } })
    }

    fun encode(): String = "RX_PROFILES:" + VideoCodecBudgets.KNOWN.filter { it in profiles }
        .joinToString(";") { codec ->
            codec + "=" + AdaptiveVideoPolicy.ordered.filter { it in profiles.getValue(codec) }
                .joinToString(",") { it.name }
        }

    fun eligible(camera: List<CaptureOption>, codec: String?, receiver: VideoCodecProfiles,
                 thermalSevere: Boolean,
                 senderFallback: Long = VideoEndpointLimit.UNKNOWN.maxPixelsPerSecond,
                 receiverFallback: Long = VideoEndpointLimit.UNKNOWN.maxPixelsPerSecond): List<VideoQuality> {
        fun permits(endpoint: VideoCodecProfiles, profile: VideoQuality, fallback: Long): Boolean {
            val exact = endpoint.profiles[codec]
            return if (exact != null) profile in exact
            else profile.width <= 1920 && profile.height <= 1080 && profile.fps <= 30 &&
                rate(profile) <= minOf(fallback, VideoEndpointLimit.UNKNOWN.maxPixelsPerSecond)
        }
        return AdaptiveVideoPolicy.ordered.filter { p ->
            (!thermalSevere || (p.width <= 1280 && p.height <= 720 && p.fps <= 30)) &&
                permits(this, p, senderFallback) && permits(receiver, p, receiverFallback) &&
                camera.any { it.width == p.width && it.height == p.height && it.fps >= p.fps }
        }.ifEmpty { listOf(VideoQuality.ECONOMY) }
    }

    companion object {
        val EMPTY = VideoCodecProfiles(emptyMap())
        private fun rate(p: VideoQuality): Long = p.width.toLong() * p.height * p.fps

        fun parse(wire: String): VideoCodecProfiles? {
            if (wire.length > 512 || !wire.startsWith("RX_PROFILES:")) return null
            val body = wire.substringAfter(':')
            if (body.isEmpty()) return EMPTY
            val result = linkedMapOf<String, Set<VideoQuality>>()
            for (entry in body.split(';')) {
                if (entry.count { it == '=' } != 1) return null
                val codec = entry.substringBefore('=')
                if (codec !in VideoCodecBudgets.KNOWN || codec in result) return null
                val modes = entry.substringAfter('=').split(',')
                val parsed = modes.map { VideoQuality.fromWire(it) ?: return null }
                if (parsed.any { it == VideoQuality.AUTO } || parsed.toSet().size != parsed.size) return null
                result[codec] = parsed.toSet()
            }
            return VideoCodecProfiles(result)
        }
    }
}
