package com.nuvio.app.core.ui

import androidx.compose.ui.graphics.luminance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LightThemeTest {
    @Test
    fun lightPaletteGetsDarkTextOnALightBackground() {
        val palette = ThemeColors.getColorPalette(AppTheme.LIGHT)
        val tokens = defaultNuvioThemeTokens(palette, amoled = false, colorScheme = null)

        assertTrue(palette.isLight)
        assertTrue(tokens.colors.background.luminance() > 0.5f)
        assertTrue(tokens.colors.textPrimary.luminance() < 0.2f)
    }

    @Test
    fun otherPalettesStayDark() {
        AppTheme.entries.filter { it != AppTheme.LIGHT && it != AppTheme.CUSTOM }.forEach { theme ->
            val palette = ThemeColors.getColorPalette(theme)
            assertFalse(palette.isLight, theme.name)
            val tokens = defaultNuvioThemeTokens(palette, amoled = false, colorScheme = null)
            assertTrue(tokens.colors.textPrimary.luminance() > 0.8f, theme.name)
        }
    }

    @Test
    fun accentRetintKeepsTheLightFlag() {
        val tinted = ThemeColors.Light.copy(secondary = ThemeColors.Crimson.secondary)
        assertEquals(true, tinted.isLight)
    }
}
