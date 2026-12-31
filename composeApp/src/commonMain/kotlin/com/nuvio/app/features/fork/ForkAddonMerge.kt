package com.nuvio.app.features.addons

// fork:services:addon-merge - helpers kept from the fork (FORK-PATCHES-services.md). Upstream's pending-edit log
// (AddonSync.applyEdits) decides what a pull keeps; these stay for the custom-name rule, for folding addons that
// share a manifest id, and for the three-way url merge their tests pin down.

/**
 * The server stores the manifest name for addons without a custom name, so a pulled name that
 * equals the manifest name is not a user choice; keeping it would freeze the old name once the
 * author renames the addon. Falls back to the local custom name when the server holds none.
 */
internal fun customAddonName(serverName: String?, localName: String?, manifestName: String?): String? =
    (serverName?.takeIf { it.isNotBlank() } ?: localName?.takeIf { it.isNotBlank() })
        ?.takeIf { it != manifestName }

/**
 * Three-way merge of the addon list: the server list wins on removals and ordering,
 * addons added only on this device ([local] minus [baseline], the last synced list) are kept.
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
    // One addon per manifest id: it keeps the first position and takes the newest URL, which is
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

/** Folds addons sharing a manifest id into the first one's slot, keeping its enabled state and name but the last URL and manifest. */
internal fun mergeDuplicateAddons(addons: List<ManagedAddon>): List<ManagedAddon> {
    val result = mutableListOf<ManagedAddon>()
    val slotById = mutableMapOf<String, Int>()
    for (addon in addons) {
        val id = addon.manifest?.id
        val slot = id?.let { slotById[it] }
        if (id == null) {
            result += addon
        } else if (slot == null) {
            slotById[id] = result.size
            result += addon
        } else {
            val first = result[slot]
            result[slot] = addon.copy(enabled = first.enabled, userSetName = first.userSetName ?: addon.userSetName)
        }
    }
    return result
}

