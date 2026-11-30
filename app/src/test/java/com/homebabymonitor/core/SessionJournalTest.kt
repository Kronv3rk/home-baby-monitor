package com.homebabymonitor.core

import org.junit.Assert.*
import org.junit.Test

class SessionJournalTest {
    @Test fun unexpectedExitIsRecognizedOnlyOnce() {
        val journal = SessionJournal()
        journal.start(SessionEvent.START_CAMERA, 100)
        journal.record(SessionEvent.MEDIA_CONNECTED, 120)
        val restored = SessionJournal.restore(journal.encode())
        assertTrue(restored.interrupted(200))
        assertFalse(restored.interrupted(201))
        assertEquals(SessionEvent.INTERRUPTED, restored.entries().last().event)
        assertFalse(restored.active)
    }

    @Test fun cleanStopDoesNotReportInterruption() {
        val journal = SessionJournal()
        journal.start(SessionEvent.START_PARENT, 100)
        journal.stop(200)
        journal.record(SessionEvent.MEDIA_CONNECTED, 300)
        val restored = SessionJournal.restore(journal.encode())
        assertFalse(restored.interrupted(400))
        assertEquals(SessionEvent.STOPPED, restored.entries().last().event)
    }

    @Test fun boundedJournalRoundTrip() {
        val journal = SessionJournal()
        journal.start(SessionEvent.START_RADIO, 0)
        repeat(300) {
            journal.record(if (it % 2 == 0) SessionEvent.MEDIA_CONNECTED else SessionEvent.MEDIA_DISCONNECTED, it.toLong())
        }
        val restored = SessionJournal.restore(journal.encode())
        assertEquals(128, restored.entries().size)
        assertEquals(journal.entries(), restored.entries())
        assertTrue(restored.active)
    }

    @Test fun malformedStoredValuesNeverAppearInReport() {
        val journal = SessionJournal.restore("1\n100|MEDIA_CONNECTED\n101|UNRECOGNIZED\n102|MEDIA_DISCONNECTED|unexpected")
        assertEquals(listOf(SessionEvent.MEDIA_CONNECTED), journal.entries().map { it.event })
        assertFalse(journal.encode().contains("unexpected"))
        assertFalse(journal.encode().contains("UNRECOGNIZED"))
    }

    @Test fun cleanupContinuesAfterAFailedStep() {
        val ran = mutableListOf<Int>()
        val failed = CleanupSequence.run(listOf(
            { ran.add(1); throw IllegalStateException() },
            { ran.add(2); Unit },
            { ran.add(3); Unit }
        ))
        assertEquals(listOf(1,2,3), ran)
        assertEquals(1, failed)
    }
}
