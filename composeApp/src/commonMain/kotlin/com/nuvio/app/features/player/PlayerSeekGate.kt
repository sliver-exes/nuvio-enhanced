package com.nuvio.app.features.player

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import com.nuvio.app.core.ui.NuvioToastController
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

/** What a seek request does for one playback: whether it may run, and whether to tell the user why not. */
internal data class SeekGateDecision(val allowed: Boolean, val showHint: Boolean)

/**
 * The single rule every seek entry point (seek bar, +/- buttons, double tap, swipe, chapters, skip
 * intro/recap) goes through. [hintShown] says whether this playback has already shown the hint.
 */
internal fun decideSeek(snapshot: PlayerPlaybackSnapshot, hintShown: Boolean): SeekGateDecision =
    if (snapshot.seekBlocked) SeekGateDecision(allowed = false, showHint = !hintShown) else SeekGateDecision(allowed = true, showHint = false)

/** Returns true when a seek may run; otherwise tells the user once per playback and returns false. */
internal fun PlayerScreenRuntime.seekAllowed(): Boolean {
    val decision = decideSeek(playbackSnapshot, hintShown = seekHintPlaybackKey == activePlaybackKey)
    if (decision.showHint) {
        seekHintPlaybackKey = activePlaybackKey
        scope.launch { NuvioToastController.show(getString(Res.string.player_seek_unavailable), icon = Icons.Rounded.Info) }
    }
    return decision.allowed
}
