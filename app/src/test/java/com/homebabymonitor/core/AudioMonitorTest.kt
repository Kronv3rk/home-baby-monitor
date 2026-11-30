package com.homebabymonitor.core

import org.junit.Assert.*
import org.junit.Test

class AudioMonitorTest {
    @Test fun audioModeRequiresIncomingAudioInsteadOfVideo() {
        val w = SessionWatchdog()
        w.started(1000)
        w.connected(1000)
        w.setAudioOnly(true, 2000)
        w.heartbeat(15000)
        assertEquals(SessionWatchdog.Problem.AUDIO_MISSING, w.problem(15001))
        assertTrue(w.audioPackets(15002, 10))
        assertNull(w.problem(15003))
    }

    @Test fun unchangedPacketCountAndRepeatedModeDoNotMaskAudioLoss() {
        val w = SessionWatchdog()
        w.started(1000)
        w.connected(1000)
        w.setAudioOnly(true, 2000)
        assertTrue(w.audioPackets(3000, 100))
        w.setAudioOnly(true, 15000)
        assertFalse(w.audioPackets(15001, 100))
        w.heartbeat(15001)
        assertEquals(SessionWatchdog.Problem.AUDIO_MISSING, w.problem(15001))
    }

    @Test fun audioModeStillRequiresHeartbeat() {
        val w = SessionWatchdog()
        w.started(1000)
        w.connected(1000)
        w.setAudioOnly(true, 2000)
        w.audioPackets(10000, 50)
        assertEquals(SessionWatchdog.Problem.HEARTBEAT_MISSING, w.problem(10001))
    }

    @Test fun reconnectResetsAudioPacketEpoch() {
        val w = SessionWatchdog()
        w.started(1000)
        w.connected(1000)
        w.setAudioOnly(true, 2000)
        w.audioPackets(3000, 1000)
        w.disconnected(4000)
        assertFalse(w.audioPackets(5000, 1001))
        w.connected(6000)
        assertTrue(w.audioPackets(7000, 1))
        w.heartbeat(7000)
        assertNull(w.problem(7001))
    }

    @Test fun returningToVideoRequiresNewFrames() {
        val w = SessionWatchdog()
        w.started(1000)
        w.connected(1000)
        w.setAudioOnly(true, 2000)
        w.audioPackets(3000, 20)
        w.setAudioOnly(false, 4000)
        w.heartbeat(17000)
        assertEquals(SessionWatchdog.Problem.VIDEO_MISSING, w.problem(17001))
    }

    @Test fun delayedOlderPacketReportCannotRefreshAudioHealth() {
        val w = SessionWatchdog()
        w.started(1000)
        w.connected(1000)
        w.setAudioOnly(true, 2000)
        assertTrue(w.audioPackets(3000, 100))
        assertFalse(w.audioPackets(4000, 90))
        assertFalse(w.audioPackets(15001, 100))
        w.heartbeat(15001)
        assertEquals(SessionWatchdog.Problem.AUDIO_MISSING, w.problem(15001))
    }

    @Test fun modeAnnouncementBeforeIceConnectionIsPreserved() {
        val w = SessionWatchdog()
        w.started(1000)
        w.setAudioOnly(true, 1500)
        w.connected(2000)
        w.heartbeat(15000)
        assertEquals(SessionWatchdog.Problem.AUDIO_MISSING, w.problem(15001))
    }

    @Test fun previousVideoSessionPacketsDoNotProveFreshAudioAfterSwitch() {
        val w = SessionWatchdog()
        w.started(1000)
        w.connected(1000)
        assertFalse(w.audioPackets(3000, 1000))
        w.setAudioOnly(true, 4000)
        assertFalse(w.audioPackets(5000, 1000))
        assertTrue(w.audioPackets(6000, 1001))
    }

    @Test fun delayedVideoModeStatsCannotProveFreshAudioAfterSwitch() {
        val w = SessionWatchdog()
        w.started(1000)
        w.connected(1000)
        w.audioPackets(2000, 50)
        w.setAudioOnly(true, 4000)
        assertFalse(w.audioPackets(3500, 100))
        assertFalse(w.audioPackets(5000, 100))
        assertTrue(w.audioPackets(6000, 101))
    }
}
