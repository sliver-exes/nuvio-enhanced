package com.nuvio.app.features.downloads

/** [text] holds one `# S1E1` comment line before each link; [skipped] counts episodes with no direct link. */
internal data class SeasonLinks(val text: String, val copied: Int, val skipped: Int)

/** Builds the clipboard text from (episode code, link or null) pairs, already in episode order. */
internal fun buildSeasonLinks(entries: List<Pair<String, String?>>): SeasonLinks {
    val linked = entries.mapNotNull { (code, link) -> link?.takeIf { it.isNotBlank() }?.let { code to it } }
    return SeasonLinks(
        text = linked.joinToString("\n") { (code, link) -> "# $code\n$link" },
        copied = linked.size,
        skipped = entries.size - linked.size,
    )
}
