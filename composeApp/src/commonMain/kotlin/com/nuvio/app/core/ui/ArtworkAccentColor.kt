package com.nuvio.app.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.Painter
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.compose.asPainter
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.kmpalette.DominantColorState
import com.kmpalette.extensions.painter.rememberPainterDominantColorState
import com.kmpalette.palette.graphics.Palette
import com.kmpalette.rememberDominantColorState
import com.nuvio.app.features.details.components.loadedBackdropImageBitmap

private const val ACCENT_SAMPLE_PX = 96
private const val ACCENT_CACHE_CAPACITY = 256
private const val MIN_VIBRANT_SATURATION = 0.35f
private const val MIN_VIBRANT_LIGHTNESS = 0.28f
private const val MAX_VIBRANT_LIGHTNESS = 0.82f

private val NoAccent = Color.Transparent

private val isVibrantSwatch: (Palette.Swatch) -> Boolean = { swatch ->
    val hsl = swatch.hsl
    hsl[1] >= MIN_VIBRANT_SATURATION && hsl[2] in MIN_VIBRANT_LIGHTNESS..MAX_VIBRANT_LIGHTNESS
}

// Per-artwork accent cache. A stored Transparent means "sampled, no vibrant swatch", so the
// caller falls back to the app theme without sampling the same image again.
object ArtworkAccentColorCache {
    private val entries = LinkedHashMap<String, Color>()

    fun get(url: String): Color? {
        val color = entries.remove(url) ?: return null
        entries[url] = color
        return color
    }

    fun put(url: String, color: Color) {
        entries.remove(url)
        entries[url] = color
        if (entries.size > ACCENT_CACHE_CAPACITY) {
            entries.remove(entries.keys.first())
        }
    }
}

/** Most vibrant colour of the artwork, lifted to a readable lightness, or null to keep the app accent. */
@Composable
fun rememberArtworkAccentColor(url: String?, enabled: Boolean = true): Color? {
    val key = url?.takeIf { it.isNotBlank() }
    var color by remember(key) { mutableStateOf(key?.let(ArtworkAccentColorCache::get)) }
    val platformContext = LocalPlatformContext.current
    val bitmapState = rememberDominantColorState(
        defaultColor = NoAccent,
        defaultOnColor = NoAccent,
        isSwatchValid = isVibrantSwatch,
    )
    val painterState = rememberPainterDominantColorState(
        defaultColor = NoAccent,
        defaultOnColor = NoAccent,
        isSwatchValid = isVibrantSwatch,
    )

    LaunchedEffect(key, enabled) {
        if (!enabled || key == null || color != null) return@LaunchedEffect
        color = sampleArtworkAccentColor(key, platformContext, bitmapState, painterState)
    }

    return color?.takeIf { it != NoAccent }
}

private suspend fun sampleArtworkAccentColor(
    url: String,
    platformContext: PlatformContext,
    bitmapState: DominantColorState<ImageBitmap>,
    painterState: DominantColorState<Painter>,
): Color? {
    val request = ImageRequest.Builder(platformContext)
        .data(url)
        .size(ACCENT_SAMPLE_PX, ACCENT_SAMPLE_PX)
        .build()
    val result = SingletonImageLoader.get(platformContext).execute(request) as? SuccessResult ?: return null
    val bitmap = loadedBackdropImageBitmap(result)
    val extracted = runCatching {
        if (bitmap != null) {
            bitmapState.updateFrom(bitmap)
            bitmapState.color
        } else {
            painterState.updateFrom(result.image.asPainter(platformContext))
            painterState.color
        }
    }.getOrNull() ?: return null
    val resolved = extracted.brightenedDominant(fallback = NoAccent)
    ArtworkAccentColorCache.put(url, resolved)
    return resolved
}
