package com.nuvio.app.features.addons

// fork:services:addon-merge - helpers kept from the fork (FORK-PATCHES-services.md). Upstream's pending-edit log
// (AddonSync.applyEdits) decides what a pull keeps; these stay for the custom-name rule, for folding addons that
// share a manifest id. The three-way url merge lives in ForkAddonSync.kt. Map of all hooks: docs/FORK-PATCHES.md.

/**
 * The server stores the manifest name for addons without a custom name, so a pulled name that
 * equals the manifest name is not a user choice; keeping it would freeze the old name once the
 * author renames the addon. Falls back to the local custom name when the server holds none.
 */
internal fun customAddonName(serverName: String?, localName: String?, manifestName: String?): String? =
    (serverName?.takeIf { it.isNotBlank() } ?: localName?.takeIf { it.isNotBlank() })
        ?.takeIf { it != manifestName }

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

