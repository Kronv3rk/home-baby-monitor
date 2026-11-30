package com.homebabymonitor.core

import org.junit.Assert.*
import org.junit.Test

class CodecProfilesTest {
    @Test fun equalThroughputDoesNotProveSupportForDifferentDimensions() {
        val camera = listOf(CaptureOption(1920,1080,30), CaptureOption(1920,1080,60),
            CaptureOption(2560,1440,30))
        val exact = VideoCodecProfiles(mapOf("H264" to setOf(VideoQuality.FHD_30, VideoQuality.FHD_60)))
        val allowed = exact.eligible(camera, "H264", exact, false)
        assertTrue(VideoQuality.FHD_60 in allowed)
        assertFalse(VideoQuality.QHD_30 in allowed)
    }

    @Test fun highResolutionRequiresEvidenceFromBothEndpoints() {
        val camera = listOf(CaptureOption(1920,1080,30), CaptureOption(3840,2160,60))
        val sender = VideoCodecProfiles(mapOf("H265" to setOf(VideoQuality.FHD_30, VideoQuality.UHD_60)))
        val decoder = VideoCodecProfiles(mapOf("H265" to setOf(VideoQuality.FHD_30)))
        assertFalse(VideoQuality.UHD_60 in sender.eligible(camera, "H265", decoder, false))
        assertTrue(VideoQuality.UHD_60 in sender.eligible(camera, "H265", sender, false))
        assertFalse(VideoQuality.UHD_60 in sender.eligible(camera, "H265", VideoCodecProfiles.EMPTY, false))
    }

    @Test fun heatRestrictsBothAutomaticAndManualProfiles() {
        val camera = listOf(CaptureOption(1280,720,30), CaptureOption(3840,2160,60))
        val caps = VideoCodecProfiles(mapOf("H264" to setOf(VideoQuality.HD, VideoQuality.UHD_60)))
        assertEquals(listOf(VideoQuality.HD), caps.eligible(camera, "H264", caps, true))
    }

    @Test fun strictProfileAdvertisementRoundTrip() {
        val caps = VideoCodecProfiles(mapOf("H264" to setOf(VideoQuality.HD, VideoQuality.UHD_60)))
        assertEquals(caps, VideoCodecProfiles.parse(caps.encode()))
        for (invalid in listOf("RX_PROFILES:H264=AUTO", "RX_PROFILES:H264=HD,HD",
            "RX_PROFILES:H264=HD;H264=HD", "RX_PROFILES:UNKNOWN=HD", "RX_PROFILES:H264=")) {
            assertNull(VideoCodecProfiles.parse(invalid))
        }
    }

    @Test fun strongerHardwareCodecOutranksSlowerHardwareCodec() {
        val caps = VideoCodecBudgets(mapOf("H265" to 1920L*1080*30, "H264" to 3840L*2160*60))
        assertEquals(listOf("H264","H265","VP9","RTX"), VideoCodecPreference.ordered(listOf("VP9","H265","RTX","H264"), caps))
    }
}
