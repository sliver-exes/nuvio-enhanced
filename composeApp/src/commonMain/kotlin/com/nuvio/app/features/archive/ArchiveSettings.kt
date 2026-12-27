package com.nuvio.app.features.archive

import com.nuvio.app.features.downloads.DownloadsSettingsStorage
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.concurrent.Volatile

internal data class ArchiveSettingsState(
    /** Extract a finished archive download automatically. */
    val autoExtract: Boolean = true,
    /** Delete the archive once its video is extracted and checked. */
    val deleteAfterExtract: Boolean = true,
    /** Archives smaller than this many MB are kept even when [deleteAfterExtract] is on; 0 = off. */
    val keepUnderMb: Int = 0,
) {
    /** Whether the archive file of [archiveBytes] is deleted after a successful extraction. */
    fun shouldDelete(archiveBytes: Long): Boolean =
        deleteAfterExtract && (keepUnderMb <= 0 || archiveBytes >= keepUnderMb.toLong() * 1024L * 1024L)
}

/** Device-level archive preferences, stored beside the other download preferences. */
internal object ArchiveSettings {
    private const val AUTO_EXTRACT_KEY = "archive_auto_extract"
    private const val DELETE_KEY = "archive_delete_after_extract"
    private const val KEEP_UNDER_KEY = "archive_keep_under_mb"

    /** Choices offered for "keep archives under", in MB; 0 is off. */
    val KEEP_UNDER_OPTIONS: List<Int> = listOf(0, 100, 500, 1000, 2000)

    private val _state = MutableStateFlow(ArchiveSettingsState())
    val state: StateFlow<ArchiveSettingsState> = _state.asStateFlow()

    private val lock = SynchronizedObject()
    @Volatile
    private var loaded = false

    fun ensureLoaded() {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return@synchronized
            _state.value = ArchiveSettingsState(
                autoExtract = DownloadsSettingsStorage.loadString(AUTO_EXTRACT_KEY) != "false",
                deleteAfterExtract = DownloadsSettingsStorage.loadString(DELETE_KEY) != "false",
                keepUnderMb = DownloadsSettingsStorage.loadInt(KEEP_UNDER_KEY)?.takeIf { it in KEEP_UNDER_OPTIONS } ?: 0,
            )
            loaded = true
        }
    }

    fun current(): ArchiveSettingsState {
        ensureLoaded()
        return _state.value
    }

    fun setAutoExtract(enabled: Boolean) {
        ensureLoaded()
        DownloadsSettingsStorage.saveString(AUTO_EXTRACT_KEY, enabled.toString())
        _state.value = _state.value.copy(autoExtract = enabled)
    }

    fun setDeleteAfterExtract(enabled: Boolean) {
        ensureLoaded()
        DownloadsSettingsStorage.saveString(DELETE_KEY, enabled.toString())
        _state.value = _state.value.copy(deleteAfterExtract = enabled)
    }

    fun setKeepUnderMb(mb: Int) {
        ensureLoaded()
        val value = if (mb in KEEP_UNDER_OPTIONS) mb else 0
        DownloadsSettingsStorage.saveInt(KEEP_UNDER_KEY, value)
        _state.value = _state.value.copy(keepUnderMb = value)
    }

    /** Next option when the row is tapped. */
    fun cycleKeepUnder() {
        val options = KEEP_UNDER_OPTIONS
        val next = options[(options.indexOf(current().keepUnderMb) + 1) % options.size]
        setKeepUnderMb(next)
    }
}
