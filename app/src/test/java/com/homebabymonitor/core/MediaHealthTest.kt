package com.homebabymonitor.core

import org.junit.Assert.*
import org.junit.Test

class MediaHealthTest {
    @Test fun liveVideoCannotMaskMissingAudio() {
        val w = SessionWatchdog()
        w.started(1000)
        w.connected(1000)
        w.setAudioExpected(true, 1000)
        w.audioPackets(2000, 100)
        w.videoFrame(15000)
        w.heartbeat(15000)
        assertEquals(SessionWatchdog.Problem.AUDIO_MISSING, w.problem(15001))
        assertEquals(SessionWatchdog.VideoStatus.LIVE, w.videoStatus(15001))
        w.audioPackets(15002, 101)
        assertNull(w.problem(15003))
    }

    @Test fun micOffDoesNotRaiseAudioAlarm() {
        val w = SessionWatchdog()
        w.started(1000)
        w.connected(1000)
        w.setAudioExpected(true, 1000)
        w.setAudioExpected(false, 3000)
        w.videoFrame(15000)
        w.heartbeat(15000)
        assertNull(w.problem(15001))
        assertEquals(SessionWatchdog.AudioStatus.DISABLED, w.audioStatus(15001))
    }

    @Test fun enablingMicrophoneRequiresFreshPackets() {
        val w = SessionWatchdog()
        w.started(1000)
        w.connected(1000)
        w.setAudioExpected(false, 1000)
        w.audioPackets(2000, 100)
        w.setAudioExpected(true, 3000)
        w.audioPackets(2500, 110)
        assertEquals(SessionWatchdog.AudioStatus.WAITING, w.audioStatus(3500))
        w.audioPackets(4000, 111)
        assertEquals(SessionWatchdog.AudioStatus.LIVE, w.audioStatus(4000))
        assertEquals(SessionWatchdog.AudioStatus.STALE, w.audioStatus(7000))
    }

    @Test fun repeatedMicrophoneStatusCannotPostponeAlarm() {
        val w = SessionWatchdog()
        w.started(1000)
        w.connected(1000)
        w.setAudioExpected(true, 1000)
        w.setAudioExpected(true, 15000)
        w.videoFrame(15000)
        w.heartbeat(15000)
        assertEquals(SessionWatchdog.Problem.AUDIO_MISSING, w.problem(15001))
    }

    @Test fun changedRtpStreamNeedsFreshProgress() {
        val w = SessionWatchdog()
        w.started(1000)
        w.connected(1000)
        w.setAudioExpected(true, 1000)
        w.audioPackets(2000, 100, "first")
        w.audioPackets(4000, 1, "second")
        assertEquals(SessionWatchdog.AudioStatus.WAITING, w.audioStatus(4000))
        w.audioPackets(5000, 2, "second")
        assertEquals(SessionWatchdog.AudioStatus.LIVE, w.audioStatus(5000))
        w.audioPackets(4500, 999, "first")
        assertEquals(SessionWatchdog.AudioStatus.STALE, w.audioStatus(8000))
    }
}
