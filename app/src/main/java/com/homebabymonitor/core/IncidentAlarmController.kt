package com.homebabymonitor.core

import java.util.UUID

/** Tracks independent fault episodes and their reminders using a monotonic clock. */
class IncidentAlarmController(private val reminderIntervalMillis: Long = 60_000) {
    private data class Episode(var lastNotificationAt: Long, var acknowledged: Boolean = false)

    data class Snapshot(
        val token: String,
        val active: Set<String>,
        val unacknowledged: Set<String>,
        val added: Set<String> = emptySet(),
        val due: Set<String> = emptySet()
    )

    private val episodes = linkedMapOf<String, Episode>()
    private var token = UUID.randomUUID().toString()

    @Synchronized fun update(problems: Set<String>, nowMillis: Long): Snapshot {
        val added = problems - episodes.keys
        if (problems != episodes.keys) token = UUID.randomUUID().toString()
        episodes.keys.retainAll(problems)
        val due = linkedSetOf<String>()
        for (problem in problems) {
            val existing = episodes[problem]
            if (existing == null) {
                episodes[problem] = Episode(nowMillis)
                due.add(problem)
            } else if (!existing.acknowledged && nowMillis >= existing.lastNotificationAt &&
                nowMillis - existing.lastNotificationAt >= reminderIntervalMillis) {
                existing.lastNotificationAt = nowMillis
                due.add(problem)
            }
        }
        return snapshot().copy(added = added, due = due)
    }

    @Synchronized fun acknowledge(expectedToken: String): Boolean {
        if (expectedToken != token || episodes.isEmpty()) return false
        episodes.values.forEach { it.acknowledged = true }
        return true
    }

    @Synchronized fun snapshot(): Snapshot = Snapshot(
        token, episodes.keys.toSet(), episodes.filterValues { !it.acknowledged }.keys.toSet()
    )
}
