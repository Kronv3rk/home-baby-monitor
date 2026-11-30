package com.homebabymonitor.core

/** Owns sink membership and track replacement, independent of presentation state. */
internal class TrackSinks<T : Any, S : Any>(
    private val add: (T, S) -> Unit,
    private val remove: (T, S) -> Unit
) {
    private var track: T? = null
    private val sinks = LinkedHashSet<S>()

    @Synchronized fun replace(next: T?) {
        if (track === next) return
        track?.let { old -> sinks.forEach { remove(old, it) } }
        track = next
        next?.let { current -> sinks.forEach { add(current, it) } }
    }

    @Synchronized fun attach(sink: S) {
        if (sinks.add(sink)) track?.let { add(it, sink) }
    }

    @Synchronized fun detach(sink: S) {
        if (sinks.remove(sink)) track?.let { remove(it, sink) }
    }
}
