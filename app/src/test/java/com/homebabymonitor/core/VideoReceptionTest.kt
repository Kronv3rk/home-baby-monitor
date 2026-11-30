package com.homebabymonitor.core

import org.junit.Assert.*
import org.junit.Test

class VideoReceptionTest {
    private fun sample(time: Double, packets: Long, frames: Long, rtt: Double? = 40.0,
                       id: String = "video", lost: Long = 0, bytes: Long = packets * 1000) =
        VideoReceptionCounters(id, time, bytes, packets, lost, frames, 0, 30.0, rtt)

    @Test fun frozenDecoderIsNotReportedAsHealthyByStaleFps() {
        val sampler = VideoReceptionSampler()
        assertNull(sampler.record(sample(1_000_000.0, 100, 30)))
        val delta = sampler.record(sample(3_000_000.0, 300, 30))!!
        assertEquals(0.0, delta.health!!.fps, 0.001)
        assertEquals(0.8, delta.mbps, 0.001)
    }

    @Test fun missingRttDoesNotAdvertiseZeroLatency() {
        val sampler = VideoReceptionSampler()
        sampler.record(sample(1_000_000.0, 100, 30))
        assertNull(sampler.record(sample(3_000_000.0, 300, 90, rtt = null))!!.health)
    }

    @Test fun oldReportDoesNotOverwriteNewerCounters() {
        val sampler = VideoReceptionSampler()
        sampler.record(sample(1_000_000.0, 100, 30))
        sampler.record(sample(3_000_000.0, 300, 90))
        assertNull(sampler.record(sample(2_000_000.0, 200, 60)))
        assertEquals(30.0, sampler.record(sample(5_000_000.0, 500, 150))!!.health!!.fps, 0.001)
    }

    @Test fun differentStreamAndCounterResetNeedNewBaseline() {
        val sampler = VideoReceptionSampler()
        sampler.record(sample(1_000_000.0, 100, 30))
        assertNull(sampler.record(sample(3_000_000.0, 300, 90, id = "other")))
        assertNull(sampler.record(sample(5_000_000.0, 10, 2, id = "other")))
        assertEquals(30.0, sampler.record(sample(7_000_000.0, 210, 62, id = "other"))!!.health!!.fps, 0.001)
    }

    @Test fun zeroDecodedFramesTriggerDowngrade() {
        val policy = AdaptiveVideoPolicy()
        val profiles = listOf(VideoQuality.HD, VideoQuality.FHD_30)
        policy.reset(profiles)
        assertNull(policy.accept(ReceptionHealth(0.0, 0.0, 40.0), profiles, 8000))
        assertEquals(VideoQuality.HD, policy.accept(ReceptionHealth(0.0, 0.0, 40.0), profiles, 10000))
    }

    @Test fun downgradeNeverIncreasesPixelRateOrBitrateCeiling() {
        val profiles = AdaptiveVideoPolicy.ordered
        profiles.zipWithNext().forEach { (low, high) ->
            assertTrue(low.width.toLong() * low.height * low.fps <= high.width.toLong() * high.height * high.fps)
            assertTrue(low.maxBitrateBps <= high.maxBitrateBps)
        }
    }
}
