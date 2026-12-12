package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.downloads.SeekCacheView
import com.nuvio.app.features.downloads.SeekCaches
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.round

/**
 * The snapshot the seek bar draws. While a seek cache runs, the loaded range is what is on disk, mapped
 * to time by [SeekCacheView.cachedSpanMs] like the seek gate does: the engine's own buffer collapses on
 * every seek although the disk keeps its bytes. Without a cache (or an unknown duration) it is unchanged.
 */
internal fun PlayerPlaybackSnapshot.showingSeekCache(cache: SeekCacheView?): PlayerPlaybackSnapshot {
    val span = cache?.cachedSpanMs(durationMs) ?: return this
    return copy(bufferedStartMs = span.startMs, bufferedPositionMs = span.endMs)
}

/** The bar moves in steps of a thousandth of the file, so a cache that grows by a chunk at a time does not redraw the controls each time. */
private const val BAR_STEPS = 1000f

private fun SeekCacheView.roundedForBar() = copy(
    cachedFraction = round(cachedFraction * BAR_STEPS) / BAR_STEPS,
    lowFraction = round(lowFraction * BAR_STEPS) / BAR_STEPS,
)

/** [showingSeekCache] for the cache of [sourceUrl], redrawn as the cache grows. */
@Composable
internal fun PlayerPlaybackSnapshot.showingSeekCache(sourceUrl: String): PlayerPlaybackSnapshot {
    val session = remember(sourceUrl) { SeekCaches.session(sourceUrl) } ?: return this
    val view by remember(session) {
        session.state.map { session.view.roundedForBar() }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(session.view.roundedForBar())
    return showingSeekCache(view)
}
