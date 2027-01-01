package com.nuvio.app.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.decoderFactory

@Composable
internal actual fun NuvioAsyncImage(
    imageUrl: String,
    contentDescription: String,
    modifier: Modifier,
    contentScale: ContentScale,
    animateIfPossible: Boolean,
    fallbackImageUrl: String?,
) {
    val context = LocalContext.current
    val fallback = fallbackImageUrl?.takeIf { it.isNotBlank() && it != imageUrl }
    var useFallback by remember(imageUrl, fallback) { mutableStateOf(false) }
    val activeUrl = if (useFallback && fallback != null) fallback else imageUrl
    // fork:perf:android-static-image - honour animateIfPossible (and pause while the screen is covered), as iOS does
    val animate = animateIfPossible && LocalScreenActive.current
    val request: ImageRequest = remember(context, activeUrl, animate) {
        ImageRequest.Builder(context)
            .data(activeUrl)
            .memoryCacheKey(if (animate) "home-collection:$activeUrl" else "home-collection-static:$activeUrl")
            .diskCacheKey(activeUrl)
            .apply { if (!animate) decoderFactory(FirstFrameDecoderFactory) }
            .build()
    }

    AsyncImage(
        model = request,
        contentDescription = contentDescription,
        modifier = modifier,
        contentScale = contentScale,
        onError = { if (fallback != null) useFallback = true },
    )
}