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
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositeShader
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.RadialGradientShader
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.theme_animation_flow
import nuvio.composeapp.generated.resources.theme_animation_lines
import nuvio.composeapp.generated.resources.theme_animation_mesh
import nuvio.composeapp.generated.resources.theme_animation_shimmer
import org.jetbrains.compose.resources.StringResource
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin

/*
 * Animated accent gradient: flow, shimmer, mesh and lines styles.
 * Adapted from yesnt10/NuvioMobile-Enhanced (GPL-3.0), AnimatedTheme.kt, PR #17 by AKRusso.
 *
 * Unlike upstream, the phase is not provided through a composition local: only the scopes that
 * build an accent brush while the switch is on read it, so nothing else recomposes.
 */
internal object AccentMotion {
    var playerOpen by mutableStateOf(false)
    val phase = mutableFloatStateOf(0f)
}

val AccentStyle.labelRes: StringResource
    get() = when (this) {
        AccentStyle.FLOW -> Res.string.theme_animation_flow
        AccentStyle.SHIMMER -> Res.string.theme_animation_shimmer
        AccentStyle.MESH -> Res.string.theme_animation_mesh
        AccentStyle.LINES -> Res.string.theme_animation_lines
    }

/** How the accent gradient moves. Stored by [key]; unknown keys fall back to [FLOW]. */
enum class AccentStyle(val key: String, val periodNanos: Double) {
    FLOW("flow", 14_000_000_000.0),
    SHIMMER("shimmer", 12_000_000_000.0),
    MESH("mesh", 18_000_000_000.0),
    LINES("lines", 15_000_000_000.0),
    ;

    companion object {
        fun fromKey(key: String?): AccentStyle = entries.firstOrNull { it.key == key } ?: FLOW
    }
}

private const val PhaseSteps = 420f

/** Advances [AccentMotion.phase]. Composes nothing and runs no frames unless [enabled]. */
@Composable
internal fun AnimatedAccentClock(enabled: Boolean, style: AccentStyle = AccentStyle.FLOW) {
    if (!enabled) return
    // Reduce motion leaves the gradient still at its starting phase.
    val reduceMotion = rememberReduceMotion()
    val resumed = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value
        .isAtLeast(Lifecycle.State.RESUMED)
    val running = resumed && !AccentMotion.playerOpen && !reduceMotion
    LaunchedEffect(running, style) {
        if (!running) return@LaunchedEffect
        var last = withFrameNanos { it }
        // Full-precision clock; the published phase is quantized and must not be the accumulator.
        var elapsed = AccentMotion.phase.floatValue.toDouble()
        while (true) {
            withFrameNanos { now ->
                elapsed += (now - last) / style.periodNanos
                last = now
                elapsed -= floor(elapsed)
                // 30 steps a second is plenty for a 12 to 18 s loop and halves the recompositions.
                val quantized = (round(elapsed * PhaseSteps) / PhaseSteps).toFloat()
                if (quantized != AccentMotion.phase.floatValue) AccentMotion.phase.floatValue = quantized
            }
        }
    }
}

internal class AnimatedAccentBrush(
    colors: List<Color>,
    private val phase: Float,
    private val style: AccentStyle = AccentStyle.FLOW,
) : ShaderBrush() {
    private val source = accentStops(colors)

    override fun createShader(size: Size): Shader {
        val width = size.width.coerceAtLeast(1f)
        val height = size.height.coerceAtLeast(1f)
        return when (style) {
            AccentStyle.FLOW -> flowShader(width, height)
            AccentStyle.SHIMMER -> shimmerShader(width, height)
            AccentStyle.MESH -> meshShader(width, height)
            AccentStyle.LINES -> linesShader(width, height)
        }
    }

    private fun flowShader(width: Float, height: Float): Shader {
        val period = max(width * 2.15f, height * 6f)
        val shift = phase * period
        return LinearGradientShader(
            from = Offset(-period + shift, -height * 0.35f),
            to = Offset(shift, height * 1.35f),
            colors = smoothPalette(source),
            tileMode = TileMode.Repeated,
        )
    }

    /** A fixed diagonal base with a soft highlight travelling around it. */
    private fun shimmerShader(width: Float, height: Float): Shader {
        val base = LinearGradientShader(
            from = Offset(-width * 0.18f, height),
            to = Offset(width * 1.18f, 0f),
            colors = smoothPalette(ends(source), closed = false),
        )
        val angle = phase * TwoPi
        val glowColor = sampleLoop(source, phase + 0.38f)
        val glow = RadialGradientShader(
            center = Offset(
                x = width * (0.5f + cos(angle) * 0.72f),
                y = height * (0.5f + sin(angle) * 0.34f),
            ),
            radius = max(width * 0.34f, height * 2.8f),
            colors = listOf(glowColor, glowColor.copy(alpha = glowColor.alpha * 0.72f), glowColor.copy(alpha = 0f)),
            colorStops = listOf(0f, 0.36f, 1f),
        )
        return CompositeShader(base, glow, BlendMode.SrcOver)
    }

    /** Four colour blobs drifting over a diagonal base. */
    private fun meshShader(width: Float, height: Float): Shader {
        val angle = phase * TwoPi
        var shader: Shader = LinearGradientShader(
            from = Offset.Zero,
            to = Offset(width, height),
            colors = smoothPalette(ends(source), steps = 8, closed = false),
        )
        val radius = max(width * 0.44f, height * 2.4f)
        val centers = listOf(
            Offset(width * (0.16f + sin(angle) * 0.24f), height * (0.20f + cos(angle) * 0.24f)),
            Offset(width * (0.82f + cos(angle) * 0.22f), height * (0.24f + sin(angle) * 0.26f)),
            Offset(width * (0.24f + cos(angle + 2.1f) * 0.25f), height * (0.78f + sin(angle) * 0.22f)),
            Offset(width * (0.78f + sin(angle + 1.4f) * 0.24f), height * (0.76f + cos(angle) * 0.24f)),
        )
        centers.forEachIndexed { index, center ->
            val color = source[(index * source.size / centers.size) % source.size]
            val blob = RadialGradientShader(
                center = center,
                radius = radius,
                colors = listOf(color, color.copy(alpha = 0f)),
                colorStops = listOf(0f, 1f),
            )
            shader = CompositeShader(shader, blob, BlendMode.SrcOver)
        }
        return shader
    }

    /** Two colours that stay apart, with a soft boundary swaying between them. */
    private fun linesShader(width: Float, height: Float): Shader {
        val first = source.first()
        val second = source[source.size / 2]
        val boundary = (0.5f + sin(phase * TwoPi) * 0.18f).coerceIn(0.26f, 0.74f)
        val edge = (height / width * 0.65f).coerceIn(0.06f, 0.14f)
        return LinearGradientShader(
            from = Offset.Zero,
            to = Offset(width, 0f),
            colors = listOf(
                first,
                first,
                gammaLerp(first, second, 0.18f),
                gammaLerp(first, second, 0.82f),
                second,
                second,
            ),
            colorStops = listOf(
                0f,
                boundary - edge,
                boundary - edge * 0.35f,
                boundary + edge * 0.35f,
                boundary + edge,
                1f,
            ),
        )
    }

    override fun equals(other: Any?): Boolean =
        other is AnimatedAccentBrush && other.phase == phase && other.style == style && other.source == source

    override fun hashCode(): Int = 31 * (31 * source.hashCode() + phase.hashCode()) + style.hashCode()
}

/** First, middle and last colour: enough for the styles that blend a few anchors instead of the whole list. */
private fun ends(colors: List<Color>): List<Color> = listOf(colors.first(), colors[colors.size / 2], colors.last())

private fun sampleLoop(colors: List<Color>, phase: Float): Color {
    if (colors.size == 1) return colors.first()
    val position = (phase - floor(phase)) * colors.size
    val index = floor(position).toInt().coerceIn(0, colors.lastIndex)
    return gammaLerp(colors[index], colors[(index + 1) % colors.size], smoothStep(position - index))
}

/** A flat accent (per-title) gets a light and a dark neighbour so there is something to flow through. */
internal fun accentStops(colors: List<Color>): List<Color> {
    val first = colors.firstOrNull() ?: return listOf(Color.Transparent)
    if (colors.size >= 2) return colors
    return listOf(first, lerp(first, Color.White, 0.35f), lerp(first, Color.Black, 0.25f))
}

private fun smoothPalette(colors: List<Color>, steps: Int = 10, closed: Boolean = true): List<Color> {
    if (colors.size < 2) return colors
    return buildList {
        // Closed loop so the repeated tiles join without a seam.
        val segments = if (closed) colors.indices else 0 until colors.lastIndex
        segments.forEach { segment ->
            val start = colors[segment]
            val end = colors[(segment + 1) % colors.size]
            repeat(steps) { step ->
                add(gammaLerp(start, end, smoothStep(step / steps.toFloat())))
            }
        }
        add(if (closed) colors.first() else colors.last())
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

private const val TwoPi = 6.2831855f
