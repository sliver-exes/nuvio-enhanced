package com.nuvio.app.features.player

import androidx.media3.common.Format

/** The fields of a media3 Format that track matching reads, so the matching runs without Android. */
internal data class TrackDescriptor(
    val id: String?,
    val language: String?,
    val label: String?,
    val sampleMimeType: String?,
    val codecs: String?,
    val channelCount: Int,
    val roleFlags: Int,
)

internal fun Format.toDescriptor() = TrackDescriptor(id, language, label, sampleMimeType, codecs, channelCount, roleFlags)

/** What identifies a chosen track well enough to find it again in a rebuilt player. */
internal data class TrackSelectionSnapshot(
    val trackType: Int,
    val index: Int,
    val id: String?,
    val language: String?,
    val label: String?,
    val sampleMimeType: String?,
    val codecs: String?,
    val channelCount: Int,
    val roleFlags: Int,
) {
    /**
     * Picks the track of the rebuilt player that matches this one. Only a match that is
     * unambiguous counts, so two tracks with the same name never swap; otherwise the old
     * position is kept while it exists. Returns -1 when the rebuilt player has no track to pick.
     */
    fun restoreIndex(formats: List<TrackDescriptor>): Int {
        id?.takeIf { it.isNotBlank() }?.let { wanted ->
            formats.indices.singleOrNull { formats[it].id == wanted }?.let { return it }
        }
        label?.takeIf { it.isNotBlank() }?.let { wanted ->
            val byLabel = formats.indices.filter {
                formats[it].label.equals(wanted, ignoreCase = true) &&
                    (language.isNullOrBlank() || formats[it].language.equals(language, ignoreCase = true))
            }
            if (byLabel.size == 1) return byLabel.first()
            if (byLabel.size > 1) {
                byLabel.singleOrNull { matchesTechnically(formats[it]) }?.let { return it }
            }
        }
        if (!language.isNullOrBlank()) {
            formats.indices.singleOrNull { matchesTechnically(formats[it]) }?.let { return it }
        }
        return if (index in formats.indices) index else -1
    }

    private fun matchesTechnically(format: TrackDescriptor): Boolean =
        !language.isNullOrBlank() &&
            format.language.equals(language, ignoreCase = true) &&
            format.sampleMimeType == sampleMimeType &&
            format.codecs == codecs &&
            format.channelCount == channelCount &&
            format.roleFlags == roleFlags

    companion object {
        fun of(trackType: Int, index: Int, format: Format) = of(trackType, index, format.toDescriptor())

        fun of(trackType: Int, index: Int, format: TrackDescriptor) = TrackSelectionSnapshot(
            trackType = trackType,
            index = index,
            id = format.id,
            language = format.language,
            label = format.label,
            sampleMimeType = format.sampleMimeType,
            codecs = format.codecs,
            channelCount = format.channelCount,
            roleFlags = format.roleFlags,
        )
    }
}
