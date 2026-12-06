package com.nuvio.app.features.downloads

/** Multi-select state for the downloads lists. Ids are row keys (a show or movie key, or an episode id). */
internal data class DownloadSelection(
    val active: Boolean = false,
    val ids: Set<String> = emptySet(),
) {
    val count: Int get() = ids.size

    fun start(id: String? = null) = DownloadSelection(active = true, ids = setOfNotNull(id))

    fun exit() = DownloadSelection()

    fun toggle(id: String) = copy(ids = if (id in ids) ids - id else ids + id)

    fun isAllSelected(all: Collection<String>) = all.isNotEmpty() && ids.containsAll(all)

    /** Selects every id of a group, or clears the group when it is already fully selected. */
    fun toggleGroup(group: Collection<String>) =
        copy(ids = if (isAllSelected(group)) ids - group.toSet() else ids + group)

    fun toggleAll(all: Collection<String>) =
        copy(ids = if (isAllSelected(all)) emptySet() else all.toSet())

    /** Drops ids that no longer exist; leaves selection mode once nothing is left to select. */
    fun retain(valid: Collection<String>): DownloadSelection {
        if (!active) return this
        return if (valid.isEmpty()) exit() else copy(ids = ids.intersect(valid.toSet()))
    }
}
