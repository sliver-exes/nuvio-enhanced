package com.nuvio.app.features.streams

data class StreamLaunch(
    val profileId: Int,
    val type: String,
    val videoId: String,
    val parentMetaId: String? = null,
    val parentMetaType: String? = null,
    val title: String,
    val logo: String? = null,
    val poster: String? = null,
    val background: String? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val episodeTitle: String? = null,
    val episodeThumbnail: String? = null,
    val pauseDescription: String? = null,
    val resumePositionMs: Long? = null,
    val resumeProgressFraction: Float? = null,
    val manualSelection: Boolean = false,
    val startFromBeginning: Boolean = false,
    val forceExternalPlayer: Boolean = false,
    /** When set, the stream screen returns the chosen stream to the caller instead of playing it. */
    val pick: StreamPick? = null,
)

/**
 * Pick mode of the stream screen. [onPicked] gets the stream and the state of the optional
 * "match other episodes" checkbox; [onClosed] runs when the screen is left either way.
 */
class StreamPick(
    val offerMatch: Boolean,
    val matchByDefault: Boolean,
    val onPicked: (StreamItem, Boolean) -> Unit,
    val onClosed: () -> Unit,
)

object StreamLaunchStore {
    // Seeded per process: routes are restored from saved state after process death, so ids
    // restarting at 1 would let a stale restored route resolve to an unrelated new launch.
    private var nextLaunchId = kotlin.random.Random.nextLong(1L, 1L shl 40)
    private val launches = mutableMapOf<Long, StreamLaunch>()

    fun put(launch: StreamLaunch): Long {
        val launchId = nextLaunchId++
        launches[launchId] = launch
        return launchId
    }

    fun get(launchId: Long): StreamLaunch? = launches[launchId]

    fun remove(launchId: Long) {
        launches.remove(launchId)
    }

    fun clear() {
        launches.clear()
    }
}
