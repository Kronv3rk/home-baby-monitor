package com.homebabymonitor.core

import org.junit.Assert.assertEquals
import org.junit.Test

class MonitorNavigationTest {
    @Test fun dismissesLegalDocumentFirst() {
        assertEquals(MonitorBackAction.CLOSE_DOCUMENT,
            monitorBackAction(documentOpen = true, fullscreen = true, manualPairing = true, activeSession = true))
    }

    @Test fun closesFullscreenBeforeBackgroundingActiveSession() {
        assertEquals(MonitorBackAction.CLOSE_FULLSCREEN,
            monitorBackAction(fullscreen = true, activeSession = true))
    }

    @Test fun closesManualPairingBeforeLeavingHome() {
        assertEquals(MonitorBackAction.CLOSE_MANUAL_PAIRING,
            monitorBackAction(manualPairing = true))
    }

    @Test fun backgroundsActiveSessionInsteadOfStoppingIt() {
        assertEquals(MonitorBackAction.BACKGROUND_SESSION, monitorBackAction(activeSession = true))
    }

    @Test fun allowsSystemNavigationFromIdleHome() {
        assertEquals(MonitorBackAction.SYSTEM, monitorBackAction())
    }

    @Test fun fullscreenDoesNotHideAnActiveIncident() {
        assertEquals(false, fullscreenAvailable(parent = true, audioOnly = false, alertVisible = true))
    }

    @Test fun fullscreenIsOnlyForVideoMonitor() {
        assertEquals(false, fullscreenAvailable(parent = true, audioOnly = true, alertVisible = false))
        assertEquals(false, fullscreenAvailable(parent = false, audioOnly = false, alertVisible = false))
        assertEquals(true, fullscreenAvailable(parent = true, audioOnly = false, alertVisible = false))
    }

    @Test fun fullscreenControlsCannotHideDuringSignalLoss() {
        assertEquals(true, fullscreenControlsVisible(requested = false, connected = false, touchExploration = false))
    }

    @Test fun accessibilityKeepsFullscreenControlsVisible() {
        assertEquals(true, fullscreenControlsVisible(requested = false, connected = true, touchExploration = true))
    }

    @Test fun connectedFullscreenCanHideAndRestoreControls() {
        assertEquals(false, fullscreenControlsVisible(requested = false, connected = true, touchExploration = false))
        assertEquals(true, fullscreenControlsVisible(requested = true, connected = true, touchExploration = false))
    }
}
