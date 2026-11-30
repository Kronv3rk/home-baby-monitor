package com.homebabymonitor.core

import org.junit.Assert.*
import org.junit.Test

class VideoRateGuardTest {
    private val good = ReceptionHealth(30.0, 0.0, 20.0)
    private val congested = ReceptionHealth(30.0, 8.0, 650.0)

    @Test fun congestionCutsBitrateEvenAtMinimumCapturePreset() {
        val guard = VideoRateGuard()
        assertEquals(900_000, guard.limit(900_000))
        guard.observe(congested, 2000, 900_000)
        assertEquals(450_000, guard.limit(900_000))
        guard.observe(congested, 4000)
        assertEquals(225_000, guard.limit(900_000))
    }

    @Test fun qualityChangesCannotResetCongestionCeiling() {
        val guard = VideoRateGuard()
        guard.observe(congested, 2000)
        assertEquals(500_000, guard.limit(40_000_000))
        assertEquals(500_000, guard.limit(900_000))
        assertEquals(500_000, guard.limit(7_000_000))
    }

    @Test fun recoveryRequiresSustainedHealthyFeedbackAndIsGradual() {
        val guard = VideoRateGuard()
        guard.observe(congested, 2000)
        for (now in listOf(4000L, 6000L, 8000L)) guard.observe(good, now)
        assertEquals(500_000, guard.limit(7_000_000))
        guard.observe(good, 10000)
        assertEquals(625_000, guard.limit(7_000_000))
        guard.observe(congested, 12000)
        assertEquals(312_500, guard.limit(7_000_000))
    }

    @Test fun invalidDuplicateOrOldFeedbackCannotRaiseCeiling() {
        val guard = VideoRateGuard()
        guard.observe(congested, 2000)
        repeat(10) { guard.observe(good, 2000) }
        guard.observe(good, 1000)
        guard.observe(ReceptionHealth(Double.NaN, 0.0, 0.0), 4000)
        assertEquals(500_000, guard.limit(7_000_000))
    }

    @Test fun sustainedCongestionRespectsFloorAndResetIsConservative() {
        val guard = VideoRateGuard()
        repeat(20) { guard.observe(congested, 2000L * (it + 1)) }
        assertEquals(64_000, guard.limit(40_000_000))
        guard.reset()
        assertEquals(1_000_000, guard.limit(40_000_000))
    }
}
