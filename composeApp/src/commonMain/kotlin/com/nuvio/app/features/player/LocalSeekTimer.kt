package com.nuvio.app.features.player

/**
 * Times one seek on a local file against the milestones an engine reports after it, so a slow seek shows up in
 * the in-app log as one line:
 * `local seek from F ms to T ms: target=T ms firstFrame=A ms ready=B ms (engine=ExoPlayer source=content)`.
 * [required] names the milestones the engine reports, in the order they print; the line is returned by the
 * [mark] that completes them. [nowMs] is a monotonic clock. A second seek before the first settled keeps the
 * first start and milestones already marked are cleared.
 */
internal class LocalSeekTimer(
    private val engine: String,
    private val required: List<String>,
    private val nowMs: () -> Long,
) {
    private var startedAtMs = -1L
    private var fromMs = 0L
    private var toMs = 0L
    private var seeks = 0
    private val marks = HashMap<String, Long>()

    fun begin(fromMs: Long, toMs: Long) {
        if (startedAtMs < 0L) {
            startedAtMs = nowMs()
            this.fromMs = fromMs
            seeks = 0
        }
        marks.clear()
        this.toMs = toMs
        seeks++
    }

    val isPending: Boolean get() = startedAtMs >= 0L

    /** Records [milestone] for the pending seek; returns the log line once every required one is in. */
    fun mark(milestone: String, scheme: String): String? {
        if (startedAtMs < 0L || milestone !in required || milestone in marks) return null
        marks[milestone] = nowMs() - startedAtMs
        if (!required.all { it in marks }) return null
        val timings = required.joinToString(" ") { "$it=${marks.getValue(it)} ms" }
        val message = "local seek from $fromMs ms to $toMs ms: target=$toMs ms $timings " +
            "(engine=$engine source=$scheme${if (seeks > 1) " seeks=$seeks" else ""})"
        cancel()
        return message
    }

    fun cancel() {
        startedAtMs = -1L
        marks.clear()
    }
}

/** `content`, `file` or the scheme of [url]; never the path, which names the user's files. */
internal fun sourceScheme(url: String): String = url.substringBefore(':', missingDelimiterValue = "unknown").lowercase()
