package com.nuvio.app.features.addons

/**
 * fork:services:addon-sync - 4.3.1's add-on sync rules on top of upstream's pending-edit queue.
 * Upstream replaces the local list with the server's after applying its queued edits, and that
 * queue starts empty after the upgrade, so an edit that never reached the server would be lost.
 *
 * - [dirty] (the old "local edit not on the server" marker): the local list wins and is pushed.
 * - A never-synced device ([baseline] empty) with an empty server migrates its local list up.
 * - Otherwise a three-way merge: the server wins on removals and order, add-ons only on this
 *   device (local minus baseline) are kept and pushed.
 * An empty server list never wipes a local list that was not synced before.
 */
internal data class AddonPullPlan(val rows: List<AddonRow>, val push: Boolean)

internal fun reconcileAddonPull(
    afterEdits: List<AddonRow>,
    local: List<AddonRow>,
    baseline: List<String>,
    dirty: Boolean,
    manifestIdOf: (String) -> String? = { null },
    hasQueuedEdits: Boolean = false,
): AddonPullPlan {
    if (local.isNotEmpty() && dirty) return AddonPullPlan(local, push = true)
    // With a queued edit the server's list plus that edit is the answer (upstream's rule): the list may have been
    // deleted elsewhere, and a stale reorder must not bring it back. The migration only covers a device without a queue.
    if (!hasQueuedEdits && afterEdits.isEmpty() && baseline.isEmpty() && local.isNotEmpty()) return AddonPullPlan(local, push = true)
    val remoteUrls = afterEdits.map(AddonRow::manifestUrl)
    val known = if (hasQueuedEdits && baseline.isEmpty()) local.map(AddonRow::manifestUrl) else baseline
    val merged = mergeAddonUrls(remoteUrls, local.map(AddonRow::manifestUrl), known, manifestIdOf)
    if (merged == remoteUrls) return AddonPullPlan(afterEdits, push = false)
    val byUrl = (local + afterEdits).associateBy(AddonRow::manifestUrl)
    return AddonPullPlan(merged.mapNotNull(byUrl::get), push = true)
}

/**
 * Three-way merge of the add-on list: the server list wins on removals and ordering,
 * add-ons added only on this device ([local] minus [baseline], the last synced list) are kept.
 */
internal fun mergeAddonUrls(
    remote: List<String>,
    local: List<String>,
    baseline: List<String>,
    manifestIdOf: (String) -> String? = { null },
): List<String> {
    val known = remote.toSet() + baseline.toSet()
    val localOnly = local.filter { it !in known }.distinct()
    val merged = remote + localOnly
    // One add-on per manifest id: it keeps the first position and takes the newest URL, which is
    // the one added on this device, else the last listed.
    val result = mutableListOf<String>()
    val slotById = mutableMapOf<String, Int>()
    for (url in merged) {
        val id = manifestIdOf(url)
        val slot = id?.let { slotById[it] }
        if (id == null) {
            result += url
        } else if (slot == null) {
            slotById[id] = result.size
            result += url
        } else if (url in localOnly || result[slot] !in localOnly) {
            result[slot] = url
        }
    }
    return result
}
