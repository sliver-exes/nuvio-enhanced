package com.nuvio.app.fork

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.core.build.TrailerPlaybackMode
import com.nuvio.app.features.details.HeroTrailerAudioState
import com.nuvio.app.features.details.HeroTrailerSurface
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.details.components.HeroTrailerPlayerSurface
import com.nuvio.app.features.details.selectHeroTrailer
import com.nuvio.app.features.details.youtubePlaybackUrl
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import com.nuvio.app.features.home.HomeHeroStyle
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.components.HomeHeroLayout
import com.nuvio.app.features.home.components.HomeHeroTrailerPlaybackController
import com.nuvio.app.features.player.MiniPlayerController
import com.nuvio.app.features.trailer.TrailerPlaybackResolver
import com.nuvio.app.features.trailer.TrailerPlaybackSource
import kotlinx.coroutines.async
import kotlinx.coroutines.delay

/** What the Home hero needs from the fork's Home settings: card style and trailer playback. Primitives only, so upstream's public composable can take it. */
data class ForkHomeHeroConfig(
    val card: Boolean = false,
    val trailerEnabled: Boolean = false,
    val trailerStartDelaySeconds: Int = 0,
    val trailerStartUnmuted: Boolean = false,
)

/** The artwork motion the upstream hero applies; the card style holds the artwork still. */
internal class ForkHomeHeroMotion(val parallax: Float, val baseScale: Float, val scrolls: Boolean)

@Stable
internal class ForkHomeHeroTrailerState(val itemKey: String) {
    var enabled by mutableStateOf(false)
    var scrolledAway by mutableStateOf(false)
    var source by mutableStateOf<TrailerPlaybackSource?>(null)
    var ready by mutableStateOf(false)
    var finished by mutableStateOf(false)
    var muted by mutableStateOf(true)
}

private const val CARD_WIDE_MAX_VIEWPORT_FRACTION = 0.72f
private const val CARD_POSTER_HEIGHT_RATIO = 1.5f
private const val CARD_BACKDROP_HEIGHT_RATIO = 9f / 16f
private val HERO_CARD_CORNER_RADIUS = 28.dp
private val HERO_CARD_HORIZONTAL_PADDING = 12.dp
private val HERO_CARD_TOP_PADDING = 8.dp

private object HomeHeroTrailerPositions {
    private val positions = mutableMapOf<String, Long>()
    fun get(key: String): Long = positions[key] ?: 0L
    fun set(key: String, positionMs: Long) { positions[key] = positionMs }
    fun clear(key: String) { positions.remove(key) }
}

/**
 * Home hero style (full bleed or card) and in-app trailer playback, plugged into upstream's HomeHeroSection.
 * Every function returns upstream's own behaviour when the fork settings are at their defaults.
 */
internal object ForkHomeHeroHooks {
    @Composable
    fun config(): ForkHomeHeroConfig {
        val state by HomeCatalogSettingsRepository.uiState.collectAsStateWithLifecycle()
        return ForkHomeHeroConfig(
            card = state.heroStyle == HomeHeroStyle.CARD,
            trailerEnabled = state.heroTrailerPlaybackEnabled,
            trailerStartDelaySeconds = state.heroTrailerStartDelaySeconds,
            trailerStartUnmuted = state.heroTrailerStartUnmuted,
        )
    }

    @Composable
    fun cardInset(config: ForkHomeHeroConfig): Modifier {
        if (!config.card) return Modifier
        val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        return Modifier.padding(
            top = top + HERO_CARD_TOP_PADDING,
            start = HERO_CARD_HORIZONTAL_PADDING,
            end = HERO_CARD_HORIZONTAL_PADDING,
        )
    }

    /** Phones held upright get a hero as tall as 1.5 times the width (a poster crop); null leaves landscape to upstream. */
    fun portraitHeroHeight(maxWidthDp: Float, viewportHeightDp: Float?): Dp? {
        val portrait = viewportHeightDp?.let { it >= maxWidthDp } != false
        return if (portrait) (maxWidthDp * CARD_POSTER_HEIGHT_RATIO).dp else null
    }

    fun shape(config: ForkHomeHeroConfig): Shape =
        if (config.card) RoundedCornerShape(HERO_CARD_CORNER_RADIUS) else RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp)

    fun usesWideArtwork(maxWidth: Dp, viewportHeight: Dp?, isTablet: Boolean): Boolean =
        isTablet || (viewportHeight != null && maxWidth > viewportHeight)

    fun layout(base: HomeHeroLayout, config: ForkHomeHeroConfig, maxWidth: Dp, viewportHeight: Dp?): HomeHeroLayout {
        if (!config.card) return base
        return base.copy(heroHeight = cardHeight(maxWidth, viewportHeight, base.isTablet))
    }

    /** The height of a card hero; the reserved space above the lists uses it too. */
    fun cardHeight(maxWidth: Dp, viewportHeight: Dp?, isTablet: Boolean): Dp =
        if (usesWideArtwork(maxWidth, viewportHeight, isTablet)) {
            val wideHeight = maxWidth * CARD_BACKDROP_HEIGHT_RATIO
            if (viewportHeight != null) minOf(wideHeight, viewportHeight * CARD_WIDE_MAX_VIEWPORT_FRACTION) else wideHeight
        } else {
            maxWidth * CARD_POSTER_HEIGHT_RATIO
        }

    /** A card on a portrait phone shows the poster; everything else keeps the backdrop. */
    fun artworkUrl(item: MetaPreview, config: ForkHomeHeroConfig, wide: Boolean): String? =
        if (config.card && !wide) item.poster ?: item.banner else item.banner ?: item.poster

    fun motion(config: ForkHomeHeroConfig, parallax: Float, baseScale: Float): ForkHomeHeroMotion =
        if (config.card) ForkHomeHeroMotion(parallax = 0f, baseScale = 1f, scrolls = false)
        else ForkHomeHeroMotion(parallax = parallax, baseScale = baseScale, scrolls = true)

    /** True when the card style replaces the gradients and the title block with the bare artwork. */
    fun bareArtwork(config: ForkHomeHeroConfig): Boolean = config.card

    /** A playing trailer holds the pager still, like upstream's hero does for the screen being inactive. */
    fun pausesAutoScroll(config: ForkHomeHeroConfig): Boolean = trailerSupported(config)

    private fun trailerSupported(config: ForkHomeHeroConfig): Boolean =
        config.trailerEnabled &&
            AppFeaturePolicy.heroTrailerPlaybackSupported &&
            AppFeaturePolicy.trailerPlaybackMode == TrailerPlaybackMode.IN_APP &&
            !MiniPlayerController.isActive

    @Composable
    fun rememberTrailer(config: ForkHomeHeroConfig, item: MetaPreview, scrolledAway: Boolean): ForkHomeHeroTrailerState {
        val enabled = trailerSupported(config)
        val itemKey = "${item.type}:${item.id}"
        val state = remember(item.type, item.id) { ForkHomeHeroTrailerState(itemKey) }
        state.enabled = enabled
        state.scrolledAway = scrolledAway
        val muted by HeroTrailerAudioState.muted(HeroTrailerSurface.Home).collectAsStateWithLifecycle()
        state.muted = muted
        LaunchedEffect(config.trailerStartUnmuted) {
            HeroTrailerAudioState.applyStartMuted(HeroTrailerSurface.Home, !config.trailerStartUnmuted)
        }
        val forceStop = rememberUpdatedState {
            if (state.source != null || !state.finished) {
                state.source = null
                state.ready = false
                state.finished = true
            }
        }
        DisposableEffect(Unit) {
            val callback: () -> Unit = { forceStop.value.invoke() }
            HomeHeroTrailerPlaybackController.register(callback)
            onDispose { HomeHeroTrailerPlaybackController.unregister(callback) }
        }
        LaunchedEffect(enabled, item.type, item.id, config.trailerStartDelaySeconds) {
            state.source = null
            state.ready = false
            state.finished = false
            if (!enabled) return@LaunchedEffect
            val resolved = async {
                val meta = runCatching { MetaDetailsRepository.fetch(item.type, item.id) }.getOrNull()
                val trailer = meta?.trailers?.let(::selectHeroTrailer) ?: return@async null
                runCatching { TrailerPlaybackResolver.resolveFromYouTubeUrl(trailer.youtubePlaybackUrl()) }.getOrNull()
            }
            if (config.trailerStartDelaySeconds > 0) delay(config.trailerStartDelaySeconds.toLong() * 1000L)
            val source = resolved.await()
            if (source == null) state.finished = true else state.source = source
        }
        return state
    }

    @Composable
    fun TrailerLayer(
        state: ForkHomeHeroTrailerState,
        pageOffset: () -> Float,
        motion: GraphicsLayerScope.(pageOffset: Float) -> Unit,
    ) {
        val url = state.source?.videoUrl?.takeIf { it.isNotBlank() && state.enabled && !state.finished } ?: return
        val readyAlpha by animateFloatAsState(
            targetValue = if (state.ready) 1f else 0f,
            animationSpec = tween(durationMillis = 300),
            label = "home_hero_trailer_alpha",
        )
        HeroTrailerPlayerSurface(
            sourceUrl = url,
            sourceAudioUrl = state.source?.audioUrl,
            playWhenReady = !state.finished && !state.scrolledAway,
            muted = state.muted,
            startPositionMs = remember(state.itemKey) { HomeHeroTrailerPositions.get(state.itemKey) },
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val offset = pageOffset()
                    val visibility = (1f - kotlin.math.abs(offset)).coerceIn(0f, 1f)
                    alpha = readyAlpha * visibility
                    motion(offset)
                },
            onReady = { if (!state.finished) state.ready = true },
            onEnded = {
                state.ready = false
                state.finished = true
                HomeHeroTrailerPositions.clear(state.itemKey)
            },
            onError = {
                state.ready = false
                state.finished = true
                HomeHeroTrailerPositions.clear(state.itemKey)
            },
            onPositionUpdate = { HomeHeroTrailerPositions.set(state.itemKey, it) },
        )
    }

    @Composable
    fun BoxScope.MuteButton(state: ForkHomeHeroTrailerState, config: ForkHomeHeroConfig, isTablet: Boolean) {
        if (!state.ready || state.source == null) return
        val top = if (config.card) 12.dp else WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 12.dp
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = top, end = if (isTablet) 32.dp else 18.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.35f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { HeroTrailerAudioState.toggleMuted(HeroTrailerSurface.Home) }
                .padding(8.dp),
        ) {
            Icon(
                imageVector = if (state.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
