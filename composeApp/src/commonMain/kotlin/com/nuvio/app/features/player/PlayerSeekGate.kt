package com.nuvio.app.features.player

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.downloads.SeekCacheMode
import com.nuvio.app.features.downloads.SeekCacheView
import com.nuvio.app.features.downloads.SeekCaches
import com.nuvio.app.features.downloads.isLocalPlaybackSource
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

/** Why a seek was refused, which picks the text of the hint. */
internal enum class SeekRefusal {
    /** The source cannot seek at all. */
    Unavailable,

    /** The target is not in the seek cache yet. */
    NotCached,
}

/** What a seek request does for one playback: whether it may run, and whether to tell the user why not. */
internal data class SeekGateDecision(
    val allowed: Boolean,
    val showHint: Boolean,
    val refusal: SeekRefusal? = null,
)

/**
 * The single rule every seek entry point (seek bar, +/- buttons, double tap, swipe, chapters, skip
 * intro/recap) goes through. [hintShown] says whether this playback has already shown the hint.
 *
 * Without a seek cache the engine's own answer decides. With one, a seek is allowed once the engine can
 * seek (ExoPlayer on Matroska only can after the whole file is cached) and, while a full cache is still
 * filling, only into the part already on disk: [targetMs] is compared with the end of
 * [SeekCacheView.cachedSpanMs], the same range the seek bar draws (an estimate, since bitrate varies). A rolling window never refuses: a forward seek
 * waits for the stream, a backward one beyond the window streams again. A null [targetMs] is not judged.
 */
internal fun decideSeek(
    snapshot: PlayerPlaybackSnapshot,
    hintShown: Boolean,
    cache: SeekCacheView? = null,
    targetMs: Long? = null,
): SeekGateDecision {
    val refusal = when {
        cache == null -> if (snapshot.seekBlocked) SeekRefusal.Unavailable else null
        snapshot.seekBlocked -> if (cache.complete) SeekRefusal.Unavailable else SeekRefusal.NotCached
        cache.complete || cache.mode is SeekCacheMode.Window -> null
        else -> {
            val cachedEndMs = cache.cachedSpanMs(snapshot.durationMs)?.endMs
            if (targetMs != null && cachedEndMs != null && targetMs > cachedEndMs) SeekRefusal.NotCached else null
        }
    }
    return if (refusal == null) SeekGateDecision(allowed = true, showHint = false)
    else SeekGateDecision(allowed = false, showHint = !hintShown, refusal = refusal)
}

/**
 * The seek cache for [sourceUrl], which only exists for a remote server that ignores Range. A file on this
 * device is read at any offset at once, so it never has one and no seek into it waits for a cache.
 */
internal fun seekCacheViewFor(sourceUrl: String): SeekCacheView? =
    if (isLocalPlaybackSource(sourceUrl)) null else SeekCaches.session(sourceUrl)?.view

/** Returns true when a seek to [targetMs] (when known) may run; otherwise tells the user once per playback and returns false. */
internal fun PlayerScreenRuntime.seekAllowed(targetMs: Long? = null): Boolean {
    val decision = decideSeek(
        snapshot = playbackSnapshot,
        hintShown = seekHintPlaybackKey == activePlaybackKey,
        cache = seekCacheViewFor(activeSourceUrl),
        targetMs = targetMs,
    )
    decision.refusal?.let { refusal ->
        val span = seekCacheViewFor(activeSourceUrl)?.cachedSpanMs(playbackSnapshot.durationMs)
        InAppLogger.info(
            "SeekGate",
            "refused seek to ${targetMs ?: "?"} ms: $refusal (position ${playbackSnapshot.positionMs} ms, " +
                "engine seekable=${playbackSnapshot.seekable}, cached ${span?.let { "[${it.startMs}, ${it.endMs}) ms" } ?: "n/a"})",
        )
        if (refusal == SeekRefusal.Unavailable && isLocalPlaybackSource(activeSourceUrl)) {
            InAppLogger.info("SeekGate", "local file has no cues; seeking disabled")
        }
    }
    if (decision.showHint) {
        seekHintPlaybackKey = activePlaybackKey
        val message = if (decision.refusal == SeekRefusal.NotCached) Res.string.player_seek_not_cached else Res.string.player_seek_unavailable
        scope.launch { NuvioToastController.show(getString(message), icon = Icons.Rounded.Info) }
    }
    return decision.allowed
}
