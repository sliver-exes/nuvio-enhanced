package com.nuvio.app.features.fork

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nuvio.app.features.player.PlayerBadges
import com.nuvio.app.features.player.PlayerEngineController
import com.nuvio.app.features.player.PlayerScreenRuntime
import com.nuvio.app.features.streams.StreamBadge
import com.nuvio.app.features.player.skip.PlayerNextEpisodeRules
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.player_error_stream_ended_early
import org.jetbrains.compose.resources.getString

/**
 * Entry points the fork's player features hang on. Upstream player files call these from one marked line each
 * (`// fork:player:<name>`); the map of every touch is docs/FORK-PATCHES.md (FORK-PATCHES-player.md before the merge).
 */
internal object ForkPlayerHooks {
    /** A stream that died far from its end keeps its progress; tell the user why playback stopped. */
    fun onEndedEarly(runtime: PlayerScreenRuntime) {
        runtime.scope.launch { runtime.errorMessage = getString(Res.string.player_error_stream_ended_early) }
    }

    /** The badge row with the media info "i" button at its end; the button shows with or without badges. */
    @Composable
    fun BadgeRow(badges: List<StreamBadge>, modifier: Modifier = Modifier) { // fork:player:media-info
        Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
            if (badges.isNotEmpty()) {
                PlayerBadges(badges = badges, modifier = Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(6.dp))
            }
            ForkMediaInfoButton()
        }
    }

    /** The media info sheet; draws nothing until the "i" button opens it. */
    @Composable
    fun MediaInfoSheet(controller: PlayerEngineController?, sourceUrl: String?) = // fork:player:media-info
        ForkMediaInfoSheetHost(controller, sourceUrl)
}

/** Earliest outro/credits start in the current skip intervals, or null when none is known (rclone next-episode preload). */
internal fun PlayerScreenRuntime.knownOutroStartMs(): Long? {
    val durationMs = playbackSnapshot.durationMs
    if (durationMs <= 0L) return null
    return skipIntervals
        .filter { it.type in PlayerNextEpisodeRules.OUTRO_SEGMENT_TYPES && it.startTime * 1_000.0 < durationMs }
        .minOfOrNull { (it.startTime * 1_000.0).toLong() }
}
