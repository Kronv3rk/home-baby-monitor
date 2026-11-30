package com.homebabymonitor.core

import org.junit.Assert.*
import org.junit.Test

class VideoFreshnessTest {
    @Test fun liveStatusExpiresBeforeReconnectAlarm() {
        val w = SessionWatchdog()
        w.started(1000)
        w.connected(1000)
        w.videoFrame(2000)
        w.heartbeat(5000)
        assertEquals(SessionWatchdog.VideoStatus.LIVE, w.videoStatus(4999))
        assertEquals(SessionWatchdog.VideoStatus.STALE, w.videoStatus(5000))
        assertNull(w.problem(5000))
        w.videoFrame(5100)
        assertEquals(SessionWatchdog.VideoStatus.LIVE, w.videoStatus(5100))
    }

    @Test fun noFramesMeansWaitingThenStale() {
        val w = SessionWatchdog()
        w.started(1000)
        assertEquals(SessionWatchdog.VideoStatus.INACTIVE, w.videoStatus(1000))
        w.connected(2000)
        assertEquals(SessionWatchdog.VideoStatus.WAITING, w.videoStatus(4999))
        assertEquals(SessionWatchdog.VideoStatus.STALE, w.videoStatus(5000))
    }

    @Test fun audioAndReconnectCannotReuseOldVideo() {
        val w = SessionWatchdog()
        w.started(1000)
        w.connected(2000)
        w.videoFrame(3000)
        w.setAudioOnly(true, 4000)
        w.videoFrame(5000)
        assertEquals(SessionWatchdog.VideoStatus.INACTIVE, w.videoStatus(5000))
        w.setAudioOnly(false, 6000)
        w.videoFrame(5500)
        assertEquals(SessionWatchdog.VideoStatus.WAITING, w.videoStatus(6100))
        w.videoFrame(6200)
        assertEquals(SessionWatchdog.VideoStatus.LIVE, w.videoStatus(6200))
        w.disconnected(7000)
        assertEquals(SessionWatchdog.VideoStatus.INACTIVE, w.videoStatus(7000))
        w.connected(8000)
        assertEquals(SessionWatchdog.VideoStatus.WAITING, w.videoStatus(8100))
    }

    @Test fun delayedFrameCannotRollBackFreshness() {
        val w = SessionWatchdog()
        w.started(1000)
        w.connected(2000)
        w.videoFrame(6000)
        w.videoFrame(2500)
        assertEquals(SessionWatchdog.VideoStatus.LIVE, w.videoStatus(8000))
    }
}
