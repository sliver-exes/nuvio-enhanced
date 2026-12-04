package com.nuvio.app.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlin.math.max
import kotlin.math.pow

/*
 * Animated accent gradient, flow style.
 * Adapted from yesnt10/NuvioMobile-Enhanced (GPL-3.0), AnimatedTheme.kt, PR #17 by AKRusso.
 *
 * Unlike upstream, the phase lives in a plain state that is only read while drawing, so a
 * frame invalidates the draw of the gradients on screen and never recomposes anything.
 */
internal object AccentMotion {
    var playerOpen by mutableStateOf(false)
    val phase = mutableFloatStateOf(0f)
}

private const val FlowPeriodNanos = 14_000_000_000.0

/** Advances [AccentMotion.phase]. Composes nothing and runs no frames unless [enabled]. */
@Composable
internal fun AnimatedAccentClock(enabled: Boolean) {
    if (!enabled) return
    val resumed = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value
        .isAtLeast(Lifecycle.State.RESUMED)
    val running = resumed && !AccentMotion.playerOpen
    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                val next = AccentMotion.phase.floatValue + ((now - last) / FlowPeriodNanos).toFloat()
                AccentMotion.phase.floatValue = next - kotlin.math.floor(next)
                last = now
            }
        }
    }
}

internal class AnimatedAccentBrush(colors: List<Color>) : Brush() {
    private val source = accentStops(colors)
    private val palette = smoothPalette(source)

    override val intrinsicSize: Size = Size.Unspecified

    override fun applyTo(size: Size, p: Paint, alpha: Float) {
        val width = size.width.coerceAtLeast(1f)
        val height = size.height.coerceAtLeast(1f)
        val period = max(width * 2.15f, height * 6f)
        val shift = AccentMotion.phase.floatValue * period
        p.color = Color.Black
        p.shader = LinearGradientShader(
            from = Offset(-period + shift, -height * 0.35f),
            to = Offset(shift, height * 1.35f),
            colors = palette,
            tileMode = TileMode.Repeated,
        )
        p.alpha = alpha
    }

    override fun equals(other: Any?): Boolean = other is AnimatedAccentBrush && other.source == source

    override fun hashCode(): Int = source.hashCode()
}

/** A flat accent (per-title) gets a light and a dark neighbour so there is something to flow through. */
internal fun accentStops(colors: List<Color>): List<Color> {
    val first = colors.firstOrNull() ?: return listOf(Color.Transparent)
    if (colors.size >= 2) return colors
    return listOf(first, lerp(first, Color.White, 0.35f), lerp(first, Color.Black, 0.25f))
}

private fun smoothPalette(colors: List<Color>): List<Color> {
    if (colors.size < 2) return colors
    val steps = 10
    return buildList {
        // Closed loop so the repeated tiles join without a seam.
        colors.indices.forEach { segment ->
            val start = colors[segment]
            val end = colors[(segment + 1) % colors.size]
            repeat(steps) { step ->
                add(gammaLerp(start, end, smoothStep(step / steps.toFloat())))
            }
        }
        add(colors.first())
    }
}

private fun smoothStep(value: Float): Float = value * value * (3f - 2f * value)

private fun gammaLerp(start: Color, end: Color, fraction: Float): Color {
    fun channel(a: Float, b: Float): Float {
        val from = a.pow(2.2f)
        val to = b.pow(2.2f)
        return (from + (to - from) * fraction).pow(1f / 2.2f)
    }
    return Color(
        red = channel(start.red, end.red),
        green = channel(start.green, end.green),
        blue = channel(start.blue, end.blue),
        alpha = start.alpha + (end.alpha - start.alpha) * fraction,
    )
}
