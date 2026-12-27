package com.nuvio.app.features.archive.formats

/** Where sibling parts are looked for: a folder that can be listed, or only a URL pattern that can be probed. */
internal interface PartLister {
    /** Names in the same folder (local folder, rclone folder, WebDAV or index page), or null when the place cannot be listed. */
    fun list(): Collection<String>?

    /** Whether a part of that name exists next to the first one (a HEAD or one-byte Range request for a URL). */
    fun exists(name: String): Boolean
}

/** The parts found for a set, in reading order, from the first one on. */
internal class PartSet(
    val scheme: VolumeScheme?,
    /** Contiguous from the first part: the parts that can be read now. */
    val names: List<String>,
    /** Names known to be absent between or after [names] (a listing shows gaps; a probe shows only the first one). */
    val missing: List<String>,
)

internal object PartLocator {
    /** Safety stop for URL probing, so a server that answers 200 for every name does not loop forever. */
    const val MaxProbe = 999

    /** The file name of part [order] (0-based) of the set [sample] belongs to; null when [sample] is not a part. */
    fun nameAt(sample: VolumeRef, order: Int): String? {
        val name = sample.fileName
        return when (sample.scheme) {
            VolumeScheme.RarPartN -> name.dropLast(4 + sample.width) + (order + 1).toString().padStart(sample.width, '0') + name.takeLast(4)
            VolumeScheme.RawSplit -> name.dropLast(3) + (order + 1).toString().padStart(3, '0')
            VolumeScheme.ZipSplit -> name.dropLast(sample.width) + (order + 1).toString().padStart(sample.width, '0')
            VolumeScheme.RarOldStyle -> {
                val upper = name.takeLast(3).first().isUpperCase()
                val stem = name.dropLast(3)
                when {
                    order < 0 -> null
                    order == 0 -> stem + (if (upper) "RAR" else "rar")
                    order <= 100 -> stem + (if (upper) "R" else "r") + (order - 1).toString().padStart(2, '0')
                    order <= 200 -> stem + (if (upper) "S" else "s") + (order - 101).toString().padStart(2, '0')
                    else -> null
                }
            }
        }
    }

    /**
     * Finds the set that [startName] belongs to, from part 0 on. With a listing it also names every gap; with
     * only a probe it stops at the first part that does not exist and names that one as missing.
     */
    fun locate(startName: String, lister: PartLister): PartSet {
        val ref = VolumeNaming.parse(startName) ?: return PartSet(null, listOf(startName.substringAfterLast('/')), emptyList())
        val listed = lister.list()
        if (listed != null) {
            val group = VolumeNaming.group(listed).firstOrNull { it.setKey == ref.setKey.substringAfter(':') && it.scheme == ref.scheme }
                ?: return PartSet(ref.scheme, listOf(ref.fileName), emptyList())
            val missing = group.missing.mapNotNull { nameAt(ref, it) }
            val firstGap = group.missing.minOrNull()
            val usable = if (firstGap == null) group.parts else group.parts.filter { it.order < firstGap }
            return PartSet(ref.scheme, usable.map { it.fileName }, missing)
        }
        val names = ArrayList<String>()
        var order = 0
        while (order < MaxProbe) {
            val name = nameAt(ref, order) ?: break
            // A probe cannot tell the end of the set from a missing part; the mapper knows, from the archive's own flags.
            if (!lister.exists(name)) break
            names += name
            order++
        }
        return PartSet(ref.scheme, names, emptyList())
    }
}
