package com.homebabymonitor.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

internal fun monitorColorScheme(dark: Boolean): ColorScheme = if (dark) {
    darkColorScheme(
        background = Color(0xFF0D1218), onBackground = Color(0xFFF2F5F7),
        surface = Color(0xFF1A222B), onSurface = Color(0xFFF2F5F7),
        surfaceVariant = Color(0xFF273440), onSurfaceVariant = Color(0xFFABB9C6),
        surfaceContainer = Color(0xFF1A222B), surfaceContainerHigh = Color(0xFF273440),
        primary = Color(0xFF7CE0BE), onPrimary = Color(0xFF081920),
        primaryContainer = Color(0xFF275247), onPrimaryContainer = Color(0xFFDCFFF1),
        secondary = Color(0xFFABB9C6), onSecondary = Color(0xFF17232D),
        secondaryContainer = Color(0xFF34424D), onSecondaryContainer = Color(0xFFF2F5F7),
        tertiary = Color(0xFFB7C7FF), onTertiary = Color(0xFF17264C),
        error = Color(0xFFFFAC9B), onError = Color(0xFF420C07),
        errorContainer = Color(0xFF57342D), onErrorContainer = Color(0xFFFFDAD2),
        outline = Color(0xFF8A99A6), outlineVariant = Color(0xFF394954)
    )
} else {
    lightColorScheme(
        background = Color(0xFFF2F4F7), onBackground = Color(0xFF17212B),
        surface = Color(0xFFFFFFFF), onSurface = Color(0xFF17212B),
        surfaceVariant = Color(0xFFE7ECF0), onSurfaceVariant = Color(0xFF485664),
        surfaceContainer = Color(0xFFFFFFFF), surfaceContainerHigh = Color(0xFFE7ECF0),
        primary = Color(0xFF006B52), onPrimary = Color.White,
        primaryContainer = Color(0xFFD2F4E7), onPrimaryContainer = Color(0xFF124C3D),
        secondary = Color(0xFF485664), onSecondary = Color.White,
        secondaryContainer = Color(0xFFDCE4EA), onSecondaryContainer = Color(0xFF17212B),
        tertiary = Color(0xFF37569A), onTertiary = Color.White,
        error = Color(0xFF9B252C), onError = Color.White,
        errorContainer = Color(0xFFFFDFD9), onErrorContainer = Color(0xFF691B18),
        outline = Color(0xFF647483), outlineVariant = Color(0xFFC7D0D9)
    )
}

// Static gradients and alpha compositing avoid GPU blur of the live camera surface.
internal fun glassPanelStops(scheme: ColorScheme): List<Color> = listOf(
    scheme.surface.copy(alpha = 0.96f),
    scheme.surface.copy(alpha = 0.84f)
)

internal val videoGlassFill = Color(0xDB13191F)

internal val base: Color
    @Composable get() = MaterialTheme.colorScheme.background
internal val panel: Color
    @Composable get() = MaterialTheme.colorScheme.surface
internal val muted: Color
    @Composable get() = MaterialTheme.colorScheme.secondary
internal val teal: Color
    @Composable get() = MaterialTheme.colorScheme.primary
internal val coral: Color
    @Composable get() = MaterialTheme.colorScheme.error
internal val faint: Color
    @Composable get() = MaterialTheme.colorScheme.surfaceVariant
internal val foreground: Color
    @Composable get() = MaterialTheme.colorScheme.onSurface
