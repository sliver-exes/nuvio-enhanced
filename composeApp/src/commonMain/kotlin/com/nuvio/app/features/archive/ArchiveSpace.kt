package com.nuvio.app.features.archive

/** Room kept free on top of the unpacked video. */
internal const val EXTRACT_SPACE_MARGIN_BYTES = 100L * 1024 * 1024

internal sealed interface SpaceVerdict {
    data object Enough : SpaceVerdict

    data class Short(val needBytes: Long, val freeBytes: Long) : SpaceVerdict
}

/**
 * Extraction needs the whole video on top of the archive (which stays until the video is checked).
 * Unknown free space counts as enough: the write fails cleanly with a full-disk error otherwise.
 */
internal fun checkExtractSpace(videoBytes: Long, freeBytes: Long?, alreadyWritten: Long = 0L): SpaceVerdict {
    if (freeBytes == null) return SpaceVerdict.Enough
    val need = (videoBytes - alreadyWritten).coerceAtLeast(0L) + EXTRACT_SPACE_MARGIN_BYTES
    return if (freeBytes >= need) SpaceVerdict.Enough else SpaceVerdict.Short(need, freeBytes)
}
