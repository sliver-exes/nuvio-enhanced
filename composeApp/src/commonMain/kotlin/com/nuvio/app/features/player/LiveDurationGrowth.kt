package com.nuvio.app.features.player

/**
 * Spots a live or DVR stream by its duration: a file has a fixed length, a live source keeps
 * adding to it. Needed where the engine gives no live flag (mpv, progressive streams). Once a
 * stream looks live it stays live until [reset].
 */
internal class LiveDurationGrowth {
    private var lastDurationMs = 0L
    private var increases = 0
    private var grownMs = 0L

    var isLive: Boolean = false
        private set

    fun observe(durationMs: Long): Boolean {
        if (isLive || durationMs <= 0L) return isLive
        if (lastDurationMs > 0L) {
            val step = durationMs - lastDurationMs
            if (step >= MIN_STEP_MS) {
                increases++
                grownMs += step
                if (increases >= MIN_INCREASES && grownMs >= MIN_TOTAL_GROWTH_MS) isLive = true
            }
        }
        lastDurationMs = durationMs
        return isLive
    }

    fun reset() {
        lastDurationMs = 0L
        increases = 0
        grownMs = 0L
        isLive = false
    }

    private companion object {
        // Estimated lengths of some files creep up by fractions of a second; only real steps count.
        const val MIN_STEP_MS = 1_000L
        const val MIN_INCREASES = 3
        const val MIN_TOTAL_GROWTH_MS = 20_000L
    }
}
