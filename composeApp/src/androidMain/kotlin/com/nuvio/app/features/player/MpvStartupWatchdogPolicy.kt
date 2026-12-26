package com.nuvio.app.features.player

// Ported from NuvioTV (MpvStartupWatchdogPolicy.kt) so both apps bound stalled libmpv startup the same way.
internal object MpvStartupWatchdogPolicy {
    const val POLL_INTERVAL_MS = 500L
    const val SURFACE_WAIT_MS = 8_000L
    const val IDLE_AFTER_LOAD_MS = 4_000L
    const val STALL_TIMEOUT_MS = 20_000L
    const val ABSOLUTE_TIMEOUT_MS = 30_000L
    const val MIN_CACHE_GROWTH_SEC = 0.25

    val surfaceWaitTicks: Int = (SURFACE_WAIT_MS / POLL_INTERVAL_MS).toInt()
    val idleTicksLimit: Int = (IDLE_AFTER_LOAD_MS / POLL_INTERVAL_MS).toInt()
    val stallTicksLimit: Int = (STALL_TIMEOUT_MS / POLL_INTERVAL_MS).toInt()
    val absoluteTicksLimit: Int = (ABSOLUTE_TIMEOUT_MS / POLL_INTERVAL_MS).toInt()

    // An MPEG-TS from a local/Usenet engine fills no demuxer cache while lavf probes it: it reads
    // until every stream, Blu-ray PGS subtitles included, has parameters, then reads the last
    // timestamps at the end of the file for the duration.
    const val SLOW_PROBE_STALL_TIMEOUT_MS = 60_000L
    const val SLOW_PROBE_ABSOLUTE_TIMEOUT_MS = 90_000L

    data class Limits(val stallTicks: Int, val absoluteTicks: Int)

    val defaultLimits = Limits(stallTicksLimit, absoluteTicksLimit)
    val slowProbeLimits = Limits(
        (SLOW_PROBE_STALL_TIMEOUT_MS / POLL_INTERVAL_MS).toInt(),
        (SLOW_PROBE_ABSOLUTE_TIMEOUT_MS / POLL_INTERVAL_MS).toInt(),
    )

    fun limitsFor(url: String, usenetSession: Boolean): Limits {
        val path = url.substringBefore('#').substringBefore('?').lowercase()
        val transportStream = path.endsWith(".m2ts") || path.endsWith(".mts") || path.endsWith(".ts")
        return if (usenetSession && transportStream) slowProbeLimits else defaultLimits
    }

    enum class Action {
        Continue,
        SurfaceTimeout,
        IdleError,
        StallTimeout,
        AbsoluteTimeout,
    }

    data class Counters(
        val surfaceWaitTicks: Int = 0,
        val idleTicks: Int = 0,
        val stallTicks: Int = 0,
        val absoluteTicks: Int = 0,
    )

    data class Input(
        val enabled: Boolean,
        val waitingForSurface: Boolean,
        val idleActive: Boolean,
        val cacheProgressing: Boolean,
        val counters: Counters,
        val limits: Limits = defaultLimits,
    )

    data class Step(
        val action: Action,
        val counters: Counters,
    )

    fun cacheIsProgressing(previousSec: Double, currentSec: Double): Boolean {
        return currentSec > previousSec + MIN_CACHE_GROWTH_SEC
    }

    fun step(input: Input): Step {
        if (!input.enabled) {
            return Step(Action.Continue, Counters())
        }
        if (input.waitingForSurface) {
            val next = input.counters.surfaceWaitTicks + 1
            if (next >= surfaceWaitTicks) {
                return Step(Action.SurfaceTimeout, Counters())
            }
            return Step(Action.Continue, Counters(surfaceWaitTicks = next))
        }

        val absolute = input.counters.absoluteTicks + 1
        if (input.idleActive) {
            val idle = input.counters.idleTicks + 1
            if (idle >= idleTicksLimit) {
                return Step(Action.IdleError, Counters())
            }
            if (absolute >= input.limits.absoluteTicks) {
                return Step(Action.AbsoluteTimeout, Counters())
            }
            return Step(
                Action.Continue,
                Counters(
                    idleTicks = idle,
                    stallTicks = input.counters.stallTicks,
                    absoluteTicks = absolute,
                ),
            )
        }

        if (absolute >= input.limits.absoluteTicks) {
            return Step(Action.AbsoluteTimeout, Counters())
        }
        val stall = if (input.cacheProgressing) 0 else input.counters.stallTicks + 1
        if (stall >= input.limits.stallTicks) {
            return Step(Action.StallTimeout, Counters())
        }
        return Step(
            Action.Continue,
            Counters(stallTicks = stall, absoluteTicks = absolute),
        )
    }
}

/** Mid-playback stall limits for libmpv; the progress signals live in the playback loop. */
internal object MpvStallWatchdogPolicy {
    const val DEFAULT_LIMIT_MS = 30_000L
    // A local engine (torrent, Usenet) can hold a read past a seek until its own 65 s timeout.
    const val LOOPBACK_LIMIT_MS = 120_000L
    // A growing download file is read with a 600 s network timeout; wait that long for the data.
    const val GROWING_FILE_LIMIT_MS = 660_000L

    fun limitMs(loopbackSource: Boolean, growingFileSource: Boolean): Long = when {
        growingFileSource -> GROWING_FILE_LIMIT_MS
        loopbackSource -> LOOPBACK_LIMIT_MS
        else -> DEFAULT_LIMIT_MS
    }

    /** New data counts as progress only in real amounts: a few bytes of trickle on a dead connection must not hold the watchdog off. */
    const val MIN_PROGRESS_BYTES = 256L * 1024L

    /** Position or buffered position moved, or [MIN_PROGRESS_BYTES] of new data arrived since the last progress. */
    fun isMakingProgress(
        positionChanged: Boolean,
        bufferChanged: Boolean,
        newDataBytes: Long,
    ): Boolean = positionChanged || bufferChanged || newDataBytes >= MIN_PROGRESS_BYTES

    /** Adds up the cache speed readings of the playback loop into bytes of new data. */
    class DataMeter {
        private var bytes = 0.0

        fun add(cacheSpeedBytesPerSecond: Long?, tickMs: Long) {
            val speed = cacheSpeedBytesPerSecond ?: 0L
            if (speed > 0L) bytes += speed * tickMs / 1_000.0
        }

        val newDataBytes: Long get() = bytes.toLong()

        fun reset() {
            bytes = 0.0
        }
    }
}

/** Lets an action through at most once per [intervalMs]; [reset] lets the next one through at once. */
internal class MinIntervalGate(private val intervalMs: Long) {
    private var lastMs = Long.MIN_VALUE

    @Synchronized
    fun tryPass(nowMs: Long): Boolean {
        if (lastMs != Long.MIN_VALUE && nowMs - lastMs in 0 until intervalMs) return false
        lastMs = nowMs
        return true
    }

    @Synchronized
    fun reset() {
        lastMs = Long.MIN_VALUE
    }
}
