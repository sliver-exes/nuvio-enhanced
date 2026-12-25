package com.nuvio.app.features.player

/**
 * Times one seek from the engine's seek event to the frame that follows it, so a slow seek on a local file
 * shows up in the in-app log as "local seek from X ms to Y ms took N ms". [nowMs] is a monotonic clock.
 * A second seek before the first settled replaces it (rapid double taps), keeping the first start.
 */
internal class LocalSeekTimer(private val nowMs: () -> Long) {
    private var startedAtMs = -1L
    private var fromMs = 0L
    private var toMs = 0L
    private var seeks = 0

    fun begin(fromMs: Long, toMs: Long) {
        if (startedAtMs < 0L) {
            startedAtMs = nowMs()
            this.fromMs = fromMs
            seeks = 0
        }
        this.toMs = toMs
        seeks++
    }

    /** The log line for the pending seek, or null when none is pending. Clears it. */
    fun settle(engine: String, scheme: String): String? {
        if (startedAtMs < 0L) return null
        val tookMs = nowMs() - startedAtMs
        val message = "local seek from $fromMs ms to $toMs ms took $tookMs ms " +
            "(engine=$engine source=$scheme${if (seeks > 1) " seeks=$seeks" else ""})"
        startedAtMs = -1L
        return message
    }

    fun cancel() {
        startedAtMs = -1L
    }
}

/** `content`, `file` or the scheme of [url]; never the path, which names the user's files. */
internal fun sourceScheme(url: String): String = url.substringBefore(':', missingDelimiterValue = "unknown").lowercase()
