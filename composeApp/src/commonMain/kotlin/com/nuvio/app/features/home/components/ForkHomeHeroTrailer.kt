package com.nuvio.app.features.home.components

/**
 * Lets the app shell stop the Home hero trailer when a player, a details page or a browser opens on top.
 * The hero registers its stop callback while a trailer plays; without one, [forceStop] does nothing.
 */
internal object HomeHeroTrailerPlaybackController {
    private var stopCallback: (() -> Unit)? = null

    fun register(stop: () -> Unit) {
        stopCallback = stop
    }

    fun unregister(stop: () -> Unit) {
        if (stopCallback === stop) stopCallback = null
    }

    fun forceStop() {
        stopCallback?.invoke()
    }
}
