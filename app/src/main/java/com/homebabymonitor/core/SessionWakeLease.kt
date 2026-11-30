package com.homebabymonitor.core

/**
 * Bounded CPU wake lease for an active session. Renew from the existing watchdog
 * tick; if the worker stops progressing, the OS releases the last lease.
 */
internal class SessionWakeLease(
    private val acquire: (Long) -> Unit,
    private val release: () -> Unit
) {
    private var active = false
    private var renewAt = 0L

    @Synchronized fun start(nowMillis: Long) {
        if (active) return
        active = true
        renewAt = nowMillis
        refresh(nowMillis)
    }

    @Synchronized fun refresh(nowMillis: Long) {
        if (!active || nowMillis < renewAt) return
        acquire(600_000L)
        renewAt = nowMillis + 300_000L
    }

    @Synchronized fun stop() {
        if (!active) return
        active = false
        release()
    }
}
