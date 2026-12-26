package com.nuvio.app.features.rclone

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A folder the indexer skipped for being too large, as the health line shows it. */
internal class HealthWarning(val path: String, val chars: Long, val atMs: Long)

/** The two "when to index" switches of the Cloud settings. Same fields as `RcloneIndexSettings` on part/rc-index. */
internal data class IndexNetworkChoice(val wifiOnly: Boolean = false, val onlyWhileCharging: Boolean = false)

/**
 * The whole contact surface to part/rc-index, kept in this one file because that branch is not on main yet. This
 * version is a stand-in so the UI compiles and works alone; the integration step replaces the three bodies below:
 *
 *  - [warnings]  -> `index.warnings[remote].orEmpty().map { HealthWarning(it.path, it.chars, it.atMs) }`
 *  - [settings]  -> `RcloneIndexSettingsStore.state` mapped to [IndexNetworkChoice] (null until loaded -> defaults)
 *  - [save]      -> `scope.launch { RcloneIndexSettingsStore.set(RcloneIndexSettings(choice.wifiOnly, choice.onlyWhileCharging)) }`
 *
 * and then deletes [standIn].
 */
internal object RcloneIndexLink {
    private val standIn = MutableStateFlow(IndexNetworkChoice())

    fun warnings(index: RcloneIndexState, remote: String): List<HealthWarning> = emptyList()

    val settings: StateFlow<IndexNetworkChoice> = standIn.asStateFlow()

    // Own scope: the settings dialog closes right after Done, which would cancel a composable's scope mid-write.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun save(choice: IndexNetworkChoice) {
        scope.launch { standIn.value = choice }
    }
}
