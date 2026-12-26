package com.nuvio.app.features.rclone

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** A folder the indexer skipped for being too large, as the health line shows it. */
internal class HealthWarning(val path: String, val chars: Long, val atMs: Long)

/** The two "when to index" switches of the Cloud settings. Same fields as `RcloneIndexSettings` on part/rc-index. */
internal data class IndexNetworkChoice(val wifiOnly: Boolean = false, val onlyWhileCharging: Boolean = false)

/** The contact surface to the index: its folder warnings and the "when to index" settings. */
internal object RcloneIndexLink {
    fun warnings(index: RcloneIndexState, remote: String): List<HealthWarning> =
        index.warnings[remote].orEmpty().map { HealthWarning(it.path, it.chars, it.atMs) }

    val settings: StateFlow<IndexNetworkChoice> = RcloneIndexSettingsStore.state
        .map { IndexNetworkChoice(it?.wifiOnly ?: false, it?.onlyWhileCharging ?: false) }
        .stateIn(CoroutineScope(SupervisorJob() + Dispatchers.Default), SharingStarted.Eagerly, IndexNetworkChoice())

    // Own scope: the settings dialog closes right after Done, which would cancel a composable's scope mid-write.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun save(choice: IndexNetworkChoice) {
        scope.launch { RcloneIndexSettingsStore.set(RcloneIndexSettings(choice.wifiOnly, choice.onlyWhileCharging)) }
    }
}
