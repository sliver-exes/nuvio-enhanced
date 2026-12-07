package com.nuvio.app.core.ui

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AnimatedAccentTest {
    @Test
    fun accentBrushIsAnimatedOnlyWhenTheSwitchIsOn() {
        val palette = ThemeColors.Gold
        assertFalse(palette.accentBrush() is AnimatedAccentBrush)
        assertIs<AnimatedAccentBrush>(palette.copy(animatedAccent = true).accentBrush())
        assertIs<AnimatedAccentBrush>(palette.copy(animatedAccent = true).accentBrush(alpha = 0.5f))
    }

    @Test
    fun flatAccentGetsNeighboursAndGradientIsKept() {
        val flat = accentStops(listOf(Color.Red))
        assertEquals(3, flat.size)
        assertEquals(Color.Red, flat.first())
        val gradient = listOf(Color.Red, Color.Blue)
        assertEquals(gradient, accentStops(gradient))
        assertTrue(AnimatedAccentBrush(gradient, 0f) == AnimatedAccentBrush(gradient, 0f))
    }

    @Test
    fun styleKeysRoundTripAndUnknownFallsBackToFlow() {
        AccentStyle.entries.forEach { assertEquals(it, AccentStyle.fromKey(it.key)) }
        assertEquals(AccentStyle.FLOW, AccentStyle.fromKey(null))
        assertEquals(AccentStyle.FLOW, AccentStyle.fromKey("wave"))
    }

    @Test
    fun brushesOfDifferentStylesAreNotEqual() {
        val gradient = listOf(Color.Red, Color.Green, Color.Blue)
        assertFalse(AnimatedAccentBrush(gradient, 0.2f, AccentStyle.MESH) == AnimatedAccentBrush(gradient, 0.2f, AccentStyle.LINES))
        assertEquals(AnimatedAccentBrush(gradient, 0.2f, AccentStyle.MESH), AnimatedAccentBrush(gradient, 0.2f, AccentStyle.MESH))
    }

    @Test
    fun flatAccentBuildsEveryStyle() {
        val palette = ThemeColors.Crimson.copy(animatedAccent = true)
        AccentStyle.entries.forEach { style ->
            assertIs<AnimatedAccentBrush>(palette.copy(accentStyle = style).accentBrush())
        }
    }
}
