package com.homebabymonitor.core

internal enum class SessionEvent {
    START_CAMERA, START_RADIO, START_PARENT, WIFI_WAITING, WIFI_READY,
    SIGNAL_CONNECTED, SIGNAL_DISCONNECTED, MEDIA_CONNECTED, MEDIA_DISCONNECTED,
    MODE_AUDIO, MODE_VIDEO, ACCESS_RESET, PAIRING_REJECTED, START_FAILED,
    ALARM_RAISED, ALARM_RESOLVED, ALARM_ACKNOWLEDGED, CLEANUP_FAILED, STOPPED, INTERRUPTED
}

/** Fixed event vocabulary: no network data, messages or exception text can enter the journal. */
internal class SessionJournal private constructor(
    var active: Boolean, private val history: ArrayDeque<Entry>
) {
    constructor() : this(false, ArrayDeque())
    data class Entry(val timestamp: Long, val event: SessionEvent)

    fun start(event: SessionEvent, now: Long) {
        require(event in setOf(SessionEvent.START_CAMERA, SessionEvent.START_RADIO, SessionEvent.START_PARENT))
        active = true
        append(event, now)
    }

    fun record(event: SessionEvent, now: Long) {
        if (active) append(event, now)
    }

    fun stop(now: Long) {
        if (active) append(SessionEvent.STOPPED, now)
        active = false
    }

    fun interrupted(now: Long): Boolean {
        if (!active) return false
        append(SessionEvent.INTERRUPTED, now)
        active = false
        return true
    }

    private fun append(event: SessionEvent, now: Long) {
        if (history.lastOrNull()?.event == event || now < 0) return
        if (history.size >= LIMIT) history.removeFirst()
        history.addLast(Entry(now, event))
    }

    fun entries(): List<Entry> = history.toList()

    fun encode(): String = buildString {
        appendLine(if (active) "1" else "0")
        for (entry in history) appendLine("${entry.timestamp}|${entry.event.name}")
    }

    companion object {
        const val LIMIT = 128
        fun restore(raw: String): SessionJournal {
            if (raw.length > 16_384) return SessionJournal()
            val lines = raw.lineSequence().iterator()
            val journal = SessionJournal(lines.hasNext() && lines.next() == "1", ArrayDeque())
            while (lines.hasNext()) {
                val parts = lines.next().split('|')
                if (parts.size != 2) continue
                val time = parts[0].toLongOrNull()?.takeIf { it >= 0 } ?: continue
                val event = SessionEvent.entries.firstOrNull { it.name == parts[1] } ?: continue
                journal.append(event, time)
            }
            return journal
        }
    }
}
