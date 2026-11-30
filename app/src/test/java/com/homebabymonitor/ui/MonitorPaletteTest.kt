package com.homebabymonitor.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.compositeOver
import org.junit.Assert.*
import org.junit.Test

class MonitorPaletteTest {
    private fun contrast(a: Color, b: Color): Float {
        val x = a.luminance()
        val y = b.luminance()
        return (maxOf(x, y) + 0.05f) / (minOf(x, y) + 0.05f)
    }

    @Test fun followsRequestedSystemAppearance() {
        assertTrue(monitorColorScheme(false).background.luminance() > 0.8f)
        assertTrue(monitorColorScheme(true).background.luminance() < 0.08f)
    }

    @Test fun textAndControlsRemainReadableInBothThemes() {
        for (dark in listOf(false, true)) {
            val s = monitorColorScheme(dark)
            for ((text, background) in listOf(
                s.onBackground to s.background, s.onSurface to s.surface,
                s.secondary to s.background, s.secondary to s.surface,
                s.primary to s.surface, s.onPrimary to s.primary,
                s.onPrimaryContainer to s.primaryContainer,
                s.onErrorContainer to s.errorContainer, s.error to s.surface
            )) assertTrue("Insufficient contrast in dark=$dark: $text on $background", contrast(text, background) >= 4.5f)
        }
    }

    @Test fun glassPanelsKeepTextReadableAfterCompositing() {
        for (dark in listOf(false, true)) {
            val s = monitorColorScheme(dark)
            for (stop in glassPanelStops(s)) {
                val visible = stop.compositeOver(s.background)
                assertTrue(contrast(s.onSurface, visible) >= 4.5f)
                assertTrue(contrast(s.secondary, visible) >= 4.5f)
                assertTrue(contrast(s.primary, visible) >= 4.5f)
            }
        }
    }

    @Test fun videoControlsAreReadableOverAnyFrameBrightness() {
        for (frame in listOf(Color.Black, Color.White, Color.Red, Color.Green, Color.Blue)) {
            assertTrue(contrast(Color.White, videoGlassFill.compositeOver(frame)) >= 4.5f)
        }
    }
}
