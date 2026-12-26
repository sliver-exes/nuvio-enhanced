package com.nuvio.app.features.rclone

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * When the background index recheck may run. "Index on": any connection (the default, mobile data included) or
 * Wi-Fi only; "Only while charging" is off by default. Both feed the platform schedule (WorkManager constraints on
 * Android, the background task request on iPhone). "Index now" in the app is not limited by either.
 */
@Serializable
internal data class RcloneIndexSettings(
    val wifiOnly: Boolean = false,
    val onlyWhileCharging: Boolean = false,
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String?): RcloneIndexSettings =
            text?.let { runCatching { json.decodeFromString<RcloneIndexSettings>(it) }.getOrNull() } ?: RcloneIndexSettings()

        fun encode(settings: RcloneIndexSettings): String = json.encodeToString(serializer(), settings)
    }
}

/**
 * Holder of [RcloneIndexSettings], kept in its own small file so a background run can read it without the Cloud tab
 * having loaded. The Cloud tab's settings page reads [state] and calls [set].
 */
internal object RcloneIndexSettingsStore {
    private const val FILE = "index-settings.json"
    private val _state = MutableStateFlow<RcloneIndexSettings?>(null)

    /** Null until the first [current] or [set]. */
    val state: StateFlow<RcloneIndexSettings?> = _state.asStateFlow()

    fun current(): RcloneIndexSettings = _state.value ?: RcloneIndexSettings.parse(RcloneFiles.read(FILE)).also { _state.value = it }

    /** Saves the settings and re-books the background recheck of every indexed remote with the new constraints. */
    suspend fun set(settings: RcloneIndexSettings) {
        if (settings == current()) return
        RcloneFiles.write(FILE, RcloneIndexSettings.encode(settings))
        _state.value = settings
        RcloneIndexing.indexedRemotes().forEach { RcloneIndexBackground.schedule(it) }
    }

    fun forget() {
        RcloneFiles.delete(FILE)
        _state.value = null
    }
}
