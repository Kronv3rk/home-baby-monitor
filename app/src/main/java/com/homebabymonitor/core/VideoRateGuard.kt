package com.homebabymonitor.core

/** A sender-side ceiling independent of the requested camera preset. */
internal class VideoRateGuard {
    private var ceiling = 1_000_000
    private var lastSample: Long? = null
    private var healthySamples = 0

    fun limit(profileMax: Int): Int = minOf(profileMax, ceiling)

    fun reset() {
        ceiling = 1_000_000
        lastSample = null
        healthySamples = 0
    }

    fun observe(health: ReceptionHealth, nowMillis: Long, profileMax: Int = 40_000_000) {
        if (!health.valid || (lastSample?.let { nowMillis - it < 1_500 } == true)) return
        lastSample = nowMillis
        val congested = health.roundTripMs >= 400 || health.lossPercent >= 5
        val healthy = health.roundTripMs <= 200 && health.lossPercent <= 1.5 &&
            health.fps > 0 && health.framesDroppedPercent <= 5
        when {
            congested -> {
                ceiling = (limit(profileMax) / 2).coerceAtLeast(64_000)
                healthySamples = 0
            }
            healthy -> {
                if (++healthySamples >= 4) {
                    ceiling = (limit(profileMax) * 5L / 4).coerceAtMost(40_000_000L).toInt()
                    healthySamples = 0
                }
            }
            else -> healthySamples = 0
        }
    }
}
