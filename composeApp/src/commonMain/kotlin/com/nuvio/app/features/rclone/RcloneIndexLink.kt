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

/**
 * What the indexer's warnings say, by reason. [HealthWarning.chars] above zero is the size of an answer too big to read;
 * [RcloneIndexWarnings.UNREADABLE] (-1) is a folder that cannot be read for good and [RcloneIndexWarnings.RETRY_LATER] (-2)
 * one that failed for a reason that may pass. The negative codes are never sizes, so they are never shown as one.
 */
internal class WarningGroup(val count: Int, val firstPath: String)

internal class WarningSummary(val tooBig: WarningGroup?, val unreadable: WarningGroup?, val retryLater: WarningGroup?) {
    val isEmpty: Boolean get() = tooBig == null && unreadable == null && retryLater == null

    companion object {
        fun of(warnings: List<HealthWarning>): WarningSummary {
            fun group(list: List<HealthWarning>) = list.firstOrNull()?.let { WarningGroup(list.size, it.path) }
            return WarningSummary(
                tooBig = group(warnings.filter { it.chars > 0 }),
                unreadable = group(warnings.filter { it.chars == RcloneIndexWarnings.UNREADABLE }),
                // Any other code (zero or an unknown negative one) is the "may pass" kind: it is tried again.
                retryLater = group(warnings.filter { it.chars <= 0 && it.chars != RcloneIndexWarnings.UNREADABLE }),
            )
        }
    }
}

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
