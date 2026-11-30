package com.homebabymonitor.core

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
