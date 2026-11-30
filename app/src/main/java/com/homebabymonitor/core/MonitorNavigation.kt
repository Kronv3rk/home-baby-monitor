package com.homebabymonitor.core

fun fullscreenAvailable(parent: Boolean, audioOnly: Boolean, alertVisible: Boolean): Boolean =
    parent && !audioOnly && !alertVisible

fun fullscreenControlsVisible(requested: Boolean, connected: Boolean, touchExploration: Boolean): Boolean =
    requested || !connected || touchExploration

enum class MonitorBackAction { CLOSE_DOCUMENT, CLOSE_FULLSCREEN, CLOSE_MANUAL_PAIRING, BACKGROUND_SESSION, SYSTEM }

fun monitorBackAction(
    documentOpen: Boolean = false,
    fullscreen: Boolean = false,
    manualPairing: Boolean = false,
    activeSession: Boolean = false
): MonitorBackAction = when {
    documentOpen -> MonitorBackAction.CLOSE_DOCUMENT
    fullscreen -> MonitorBackAction.CLOSE_FULLSCREEN
    manualPairing -> MonitorBackAction.CLOSE_MANUAL_PAIRING
    activeSession -> MonitorBackAction.BACKGROUND_SESSION
    else -> MonitorBackAction.SYSTEM
}
