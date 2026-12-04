package com.nuvio.app.core.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/**
 * Re-tints the accent (Material primary and the theme palette) with a per-title colour.
 * A null accent leaves the app theme untouched. The wrapper is always composed so the
 * content keeps its state when the accent arrives after the artwork has been sampled.
 */
@Composable
fun TitleAccentTheme(
    accent: Color?,
    content: @Composable () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val palette = MaterialTheme.themePalette
    val onAccent = if (accent != null && accent.luminance() > 0.5f) Color(0xFF111111) else Color.White
    val tintedScheme = if (accent == null) {
        scheme
    } else {
        scheme.copy(
            primary = accent,
            onPrimary = onAccent,
            primaryContainer = accent.copy(alpha = 0.22f),
        )
    }
    val tintedPalette = if (accent == null) {
        palette
    } else {
        palette.copy(
            secondary = accent,
            secondaryVariant = accent,
            accentGradient = listOf(accent),
            onSecondary = onAccent,
            focusRing = accent,
        )
    }
    CompositionLocalProvider(LocalThemePalette provides tintedPalette) {
        MaterialTheme(
            colorScheme = tintedScheme,
            typography = MaterialTheme.typography,
            shapes = MaterialTheme.shapes,
            content = content,
        )
    }
}

/** A [BoxWithConstraints] whose whole content is composed under [TitleAccentTheme]. */
@Composable
fun TitleAccentBoxWithConstraints(
    accent: Color?,
    modifier: Modifier = Modifier,
    content: @Composable BoxWithConstraintsScope.() -> Unit,
) {
    TitleAccentTheme(accent) {
        BoxWithConstraints(modifier = modifier, content = content)
    }
}
