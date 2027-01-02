package com.nuvio.app.core.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.drawImage
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage

@Composable
internal actual fun NuvioAsyncImage(
    imageUrl: String,
    contentDescription: String,
    modifier: Modifier,
    contentScale: ContentScale,
    animateIfPossible: Boolean,
    fallbackImageUrl: String?,
) {
    if (!animateIfPossible || !imageUrl.looksAnimated()) {
        StaticImageWithFallback(
            imageUrl = imageUrl,
            fallbackImageUrl = fallbackImageUrl,
            contentDescription = contentDescription,
            modifier = modifier,
            contentScale = contentScale,
        )
        return
    }

    BoxWithConstraints(modifier = modifier) {
        val targetWidth = constraints.maxWidth
            .takeIf { it in 1..MaxAnimationTargetEdgePx }
            ?: DefaultAnimationTargetEdgePx
        val targetHeight = constraints.maxHeight
            .takeIf { it in 1..MaxAnimationTargetEdgePx }
            ?: DefaultAnimationTargetEdgePx

        val state = rememberAnimatedFrame(imageUrl, targetWidth, targetHeight)

        when {
            state.unavailable -> StaticImageWithFallback(
                imageUrl = imageUrl,
                fallbackImageUrl = fallbackImageUrl,
                contentDescription = contentDescription,
                modifier = Modifier.matchParentSize(),
                contentScale = contentScale,
            )

            else -> {
                // fork:perf:frame-draw-phase — same centred, clipped placement as Image(), drawn
                // straight from the frame state so ticks skip composition and layout.
                val frame = state.frame
                Spacer(
                    Modifier
                        .matchParentSize()
                        .semantics { this.contentDescription = contentDescription }
                        .clipToBounds()
                        .drawBehind {
                            val bitmap = frame.value ?: return@drawBehind
                            val src = Size(bitmap.width.toFloat(), bitmap.height.toFloat())
                            val scale = contentScale.computeScaleFactor(src, size)
                            val dstW = (src.width * scale.scaleX).roundToInt()
                            val dstH = (src.height * scale.scaleY).roundToInt()
                            drawImage(
                                image = bitmap,
                                dstOffset = IntOffset(
                                    ((size.width - dstW) / 2f).roundToInt(),
                                    ((size.height - dstH) / 2f).roundToInt(),
                                ),
                                dstSize = IntSize(dstW, dstH),
                                filterQuality = FilterQuality.Low,
                            )
                        },
                )
            }
        }
    }
}

@Composable
private fun StaticImageWithFallback(
    imageUrl: String,
    fallbackImageUrl: String?,
    contentDescription: String,
    modifier: Modifier,
    contentScale: ContentScale,
) {
    val fallback = fallbackImageUrl?.takeIf { it.isNotBlank() && it != imageUrl }
    var useFallback by remember(imageUrl, fallback) { mutableStateOf(false) }
    AsyncImage(
        model = if (useFallback && fallback != null) fallback else imageUrl,
        contentDescription = contentDescription,
        modifier = modifier,
        contentScale = contentScale,
        onError = { if (fallback != null) useFallback = true },
    )
}

private fun String.looksAnimated(): Boolean {
    val cleanUrl = substringBefore('?').substringBefore('#')
    return cleanUrl.endsWith(".gif", ignoreCase = true) ||
        cleanUrl.endsWith(".webp", ignoreCase = true)
}
