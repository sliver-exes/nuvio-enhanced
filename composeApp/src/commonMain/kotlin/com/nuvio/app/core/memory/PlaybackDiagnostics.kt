package com.nuvio.app.core.memory

import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.player.VideoEnhanceMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.playback_memory_shaders_reduced
import org.jetbrains.compose.resources.getString
import kotlin.time.Clock

/**
 * Playback crash evidence for the in-app log: an "alive" record that survives a kill, periodic
 * memory samples and a reaction to memory warnings.
 *
 * LiveContainer and other sandboxes give no system crash log, so the next launch reads the record
 * and logs one WARN line if the last session did not end cleanly.
 */
internal object PlaybackDiagnostics {
    private const val TAG = "Player/Memory"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var record: PlaybackAliveRecord? = null
    private var toastShown = false
    private var inBackground = false
    private var previousSessionReported = false

    /** Extra facts for the heartbeat line (process memory, torrent engine); set by the platform at launch. */
    var extraSample: (() -> String?)? = null

    /** Call at launch, before any playback starts; later calls do nothing. */
    fun reportPreviousSession() {
        if (previousSessionReported) return
        previousSessionReported = true
        val message = PlaybackAliveRecord.unexpectedExitMessage(PlaybackAliveStorage.load(), nowEpochMs())
        PlaybackAliveStorage.clear()
        if (message != null) InAppLogger.warn(TAG, message)
    }

    /** A playback starts. Also resets the shader downgrade and the one-time toast. */
    fun begin(titleId: String, engine: String) {
        PlaybackShaderGuard.reset()
        PlaybackBufferShed.reset()
        toastShown = false
        record = PlaybackAliveRecord(startedAtEpochMs = nowEpochMs(), titleId = titleId, engine = engine)
        persist()
    }

    /** The facts that change during playback; written to the record on the next [persist]. */
    fun update(engine: String, videoWidth: Int, videoHeight: Int, enhance: VideoEnhanceMode, animePreset: String) {
        record = record?.copy(
            engine = engine,
            videoWidth = videoWidth,
            videoHeight = videoHeight,
            enhance = enhance.name,
            animePreset = animePreset,
        ) ?: return
        persist()
    }

    /** The 30 s heartbeat: log the available memory and refresh the record. */
    fun sample() {
        val current = record ?: return
        val availableMb = PlatformMemoryProbe.availableMb()
        record = current.copy(lastAvailableMb = availableMb, lastSampleEpochMs = nowEpochMs())
        persist()
        val extra = runCatching { extraSample?.invoke() }.getOrNull()
        InAppLogger.info(
            TAG,
            "available=${availableMb ?: "unknown"}MB ${record?.describe(nowEpochMs())}" +
                (extra?.let { " $it" } ?: ""),
        )
        if (isLowAvailableMemory(availableMb)) onMemoryWarning("low available memory")
    }

    /** The app went to the background: an exit from here is the system's normal behaviour, not a crash. */
    fun onBackground() {
        inBackground = true
        if (record != null) PlaybackAliveStorage.clear()
    }

    fun onForeground() {
        inBackground = false
        persist()
    }

    /** Clean end of the playback. */
    fun end() {
        record = null
        PlaybackAliveStorage.clear()
    }

    /** The system asked the app to free memory ([source] is the platform's name for it). */
    fun onMemoryWarning(source: String) {
        val availableMb = PlatformMemoryProbe.availableMb()
        val playing = record != null
        InAppLogger.warn(TAG, "memory warning source=$source available=${availableMb ?: "unknown"}MB playing=$playing")
        if (!playing) return
        if (PlaybackBufferShed.engage()) {
            InAppLogger.warn(TAG, "player buffer shed after memory warning: reading ahead capped at ${SHED_BUFFER_US / 1_000_000L}s")
        }
        val lighter = PlaybackShaderGuard.onMemoryPressure() ?: return
        InAppLogger.warn(TAG, "shaders reduced after memory warning: now $lighter")
        if (toastShown) return
        toastShown = true
        scope.launch {
            runCatching { getString(Res.string.playback_memory_shaders_reduced) }
                .getOrNull()
                ?.let { NuvioToastController.show(it, durationMillis = 4000L) }
        }
    }

    private fun persist() {
        if (inBackground) return
        record?.let { PlaybackAliveStorage.save(it.encode()) }
    }

    private fun nowEpochMs(): Long = Clock.System.now().toEpochMilliseconds()
}
