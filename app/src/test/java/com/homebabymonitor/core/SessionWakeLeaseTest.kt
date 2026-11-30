package com.homebabymonitor.core

import org.junit.Assert.*
import org.junit.Test

class SessionWakeLeaseTest {
    @Test fun activeSessionRenewsBeforeTimeoutWithoutEndingMonitoring() {
        val timeouts = mutableListOf<Long>()
        val lease = SessionWakeLease(acquire = { timeouts.add(it) }, release = {})
        lease.start(0)
        lease.refresh(299_999)
        assertEquals(listOf(600_000L), timeouts)
        lease.refresh(300_000)
        lease.refresh(600_000)
        assertEquals(listOf(600_000L, 600_000L, 600_000L), timeouts)
    }

    @Test fun stoppingPreventsLateWorkerFromReacquiringLock() {
        var acquired = 0
        var released = 0
        val lease = SessionWakeLease(acquire = { acquired++ }, release = { released++ })
        lease.start(0)
        lease.stop()
        lease.refresh(900_000)
        lease.stop()
        assertEquals(1, acquired)
        assertEquals(1, released)
    }

    @Test fun failedRenewalIsRetriedOnNextTick() {
        var attempts = 0
        val lease = SessionWakeLease(acquire = {
            attempts++
            if (attempts == 2) throw IllegalStateException("temporary failure")
        }, release = {})
        lease.start(0)
        assertThrows(IllegalStateException::class.java) { lease.refresh(300_000) }
        lease.refresh(302_000)
        assertEquals(3, attempts)
    }

    @Test fun idleLeaseDoesNotAcquire() {
        val lease = SessionWakeLease(acquire = { fail("Unexpected acquisition") }, release = { fail("Unexpected release") })
        lease.refresh(0)
        lease.stop()
    }
}
