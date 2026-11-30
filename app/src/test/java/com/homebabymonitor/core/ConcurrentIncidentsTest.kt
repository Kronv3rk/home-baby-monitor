package com.homebabymonitor.core

import org.junit.Assert.*
import org.junit.Test

class ConcurrentIncidentsTest {
    @Test fun secondFaultDoesNotUnacknowledgeFirst() {
        val alarms = IncidentAlarmController()
        val first = alarms.update(setOf("VIDEO_MISSING"), 100)
        assertTrue(alarms.acknowledge(first.token))
        val both = alarms.update(setOf("VIDEO_MISSING", "AUDIO_MISSING"), 200)
        assertEquals(setOf("AUDIO_MISSING"), both.due)
        assertEquals(setOf("AUDIO_MISSING"), both.unacknowledged)
        assertEquals(setOf("VIDEO_MISSING", "AUDIO_MISSING"), both.active)
    }

    @Test fun obsoleteAcknowledgementCannotSilenceNewFault() {
        val alarms = IncidentAlarmController()
        val first = alarms.update(setOf("VIDEO_MISSING"), 100)
        val next = alarms.update(setOf("AUDIO_MISSING"), 200)
        assertFalse(alarms.acknowledge(first.token))
        assertEquals(setOf("AUDIO_MISSING"), alarms.snapshot().unacknowledged)
        assertTrue(alarms.acknowledge(next.token))
    }

    @Test fun recoveringOneFaultDoesNotResetOtherReminder() {
        val alarms = IncidentAlarmController()
        alarms.update(setOf("VIDEO_MISSING", "AUDIO_MISSING"), 100)
        val remaining = alarms.update(setOf("AUDIO_MISSING"), 20_000)
        assertTrue(remaining.due.isEmpty())
        assertEquals(setOf("AUDIO_MISSING"), alarms.update(setOf("AUDIO_MISSING"), 60_100).due)
    }

    @Test fun resolvedFaultReturnsAsNewIncident() {
        val alarms = IncidentAlarmController()
        val first = alarms.update(setOf("VIDEO_MISSING"), 100)
        assertTrue(alarms.acknowledge(first.token))
        alarms.update(emptySet(), 200)
        val next = alarms.update(setOf("VIDEO_MISSING"), 300)
        assertNotEquals(first.token, next.token)
        assertEquals(setOf("VIDEO_MISSING"), next.due)
    }

    @Test fun bothMediaFaultsAreReported() {
        val w = SessionWatchdog()
        w.started(1000)
        w.connected(1000)
        w.setAudioExpected(true, 1000)
        w.videoFrame(2000)
        w.audioPackets(2000, 100)
        w.heartbeat(15000)
        assertEquals(setOf(SessionWatchdog.Problem.VIDEO_MISSING, SessionWatchdog.Problem.AUDIO_MISSING), w.problems(15000))
        w.videoFrame(15001)
        assertEquals(setOf(SessionWatchdog.Problem.AUDIO_MISSING), w.problems(15002))
    }
}
