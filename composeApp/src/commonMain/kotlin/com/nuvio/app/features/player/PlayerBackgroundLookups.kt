package com.nuvio.app.features.player

import com.nuvio.app.core.network.NetworkCondition
import com.nuvio.app.features.downloads.isLocalPlaybackSource

/** No connection, or addon hosts that do not answer: both make non-essential lookups pointless. */
internal fun isOfflineCondition(condition: NetworkCondition): Boolean =
    condition == NetworkCondition.NoInternet || condition == NetworkCondition.ServersUnreachable

internal fun shouldFetchPlayerMeta(videosEmpty: Boolean, offline: Boolean): Boolean =
    videosEmpty && !offline

/**
 * Addon subtitles are looked up on their own only for streams. A local file (`file:` or a SAF `content:`
 * download) gets them when the user opens the subtitle panel.
 */
internal fun shouldAutoFetchAddonSubtitles(sourceUrl: String, offline: Boolean): Boolean =
    !offline && !isLocalPlaybackSource(sourceUrl)

/** Delay before a local file's metadata lookup, so it never competes with opening the file. */
internal const val LOCAL_PLAYER_META_FETCH_DELAY_MS = 3_000L
