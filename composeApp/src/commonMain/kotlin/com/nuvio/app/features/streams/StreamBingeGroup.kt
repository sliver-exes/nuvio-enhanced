package com.nuvio.app.features.streams

private const val DERIVED_BINGE_GROUP_PREFIX = "derived:"

/**
 * Add-ons and plugin scrapers that send no bingeGroup would never match the release played in
 * the previous episode. This gives such a stream a stable key built from its add-on and the
 * release traits read from its text (resolution, source, codec, HDR, audio), so an equivalent
 * release is found again for the next episode. A real bingeGroup is always kept, and a stream
 * whose text shows no trait at all gets none, so it cannot match everything.
 */
internal fun StreamItem.derivedBingeGroup(): String? {
    val info = SmartStreamQuality.read(this)
    val traits = listOf(
        info.resolution?.name,
        info.source?.name,
        info.codec?.name,
        info.hdr?.name,
        info.audio.map { it.name }.sorted().joinToString("+").ifEmpty { null },
    )
    if (traits.all { it == null }) return null
    return DERIVED_BINGE_GROUP_PREFIX + addonId + "|" + traits.joinToString("|") { it.orEmpty() }
}

internal fun StreamItem.withDerivedBingeGroup(): StreamItem {
    if (!behaviorHints.bingeGroup.isNullOrBlank()) return this
    val derived = derivedBingeGroup() ?: return this
    return copy(behaviorHints = behaviorHints.copy(bingeGroup = derived))
}
