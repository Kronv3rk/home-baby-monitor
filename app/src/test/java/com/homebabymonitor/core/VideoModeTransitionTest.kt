package com.homebabymonitor.core

import org.junit.Assert.*
import org.junit.Test

class VideoModeTransitionTest {
    @Test fun failedDetachDoesNotReleaseCameraOrChangeMode() {
        var released = false
        val mode = VideoModeTransition(false)
        assertFalse(mode.change(true, detach = { false }, release = { released = true }, open = { true }, attach = { true }))
        assertFalse(released)
        assertFalse(mode.audioOnly)
    }
    @Test fun audioModeReleasesCameraAfterDetachingVideo() {
        val events = mutableListOf<String>()
        val mode = VideoModeTransition(false)
        assertTrue(mode.change(true, detach = { events.add("detach"); true }, release = { events.add("release") }, open = { false }, attach = { false }))
        assertEquals(listOf("detach", "release"), events)
        assertTrue(mode.audioOnly)
    }
    @Test fun failedVideoRestoreReleasesPartialResourcesAndKeepsAudio() {
        var released = false
        val mode = VideoModeTransition(true)
        assertFalse(mode.change(false, detach = { true }, release = { released = true }, open = { true }, attach = { false }))
        assertTrue(released)
        assertTrue(mode.audioOnly)
    }
    @Test fun restoringVideoCommitsOnlyAfterOpeningAndAttaching() {
        val mode = VideoModeTransition(true)
        assertTrue(mode.change(false, detach = { false }, release = { fail("Unexpected release") }, open = { true }, attach = { true }))
        assertFalse(mode.audioOnly)
    }
    @Test fun duplicateModeRequestDoesNotTouchResources() {
        val mode = VideoModeTransition(true)
        assertTrue(mode.change(true, detach = { error("Unexpected detach") }, release = { error("Unexpected release") }, open = { error("Unexpected open") }, attach = { error("Unexpected attach") }))
    }
}
