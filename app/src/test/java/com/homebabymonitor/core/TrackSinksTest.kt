package com.homebabymonitor.core

import org.junit.Assert.*
import org.junit.Test

class TrackSinksTest {
    private val calls = mutableListOf<String>()
    private val registry = TrackSinks<String, String>(
        { t, s -> calls.add("add:$t:$s") },
        { t, s -> calls.add("remove:$t:$s") }
    )

    @Test fun replacementDetachesBeforeAttaching() {
        registry.attach("view")
        registry.replace("old")
        registry.replace("new")
        registry.detach("view")
        assertEquals(listOf("add:old:view", "remove:old:view", "add:new:view", "remove:new:view"), calls)
    }

    @Test fun nullTrackAndDuplicateViewsAreSafe() {
        registry.replace("track")
        registry.attach("view")
        registry.attach("view")
        registry.replace(null)
        registry.replace(null)
        registry.detach("view")
        registry.replace("other")
        assertEquals(listOf("add:track:view", "remove:track:view"), calls)
    }

    @Test fun rendererDetachedWhileNoTrackDoesNotReturn() {
        registry.attach("view")
        registry.detach("view")
        registry.replace("track")
        assertTrue(calls.isEmpty())
    }
}
