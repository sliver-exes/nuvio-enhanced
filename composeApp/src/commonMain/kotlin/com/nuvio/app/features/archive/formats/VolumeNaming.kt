package com.nuvio.app.features.archive.formats

/** How the parts of a multi-part archive are named. */
internal enum class VolumeScheme {
    /** `name.part1.rar`, `name.part02.rar`: all parts carry the number. */
    RarPartN,

    /** `name.rar`, `name.r00`, `name.r01` ... then `name.s00` after `r99`. */
    RarOldStyle,

    /** `name.7z.001`, `name.zip.001`, `name.tar.001`: a plain split, parts are raw slices of one file. */
    RawSplit,

    /** `name.z01`, `name.z02` ... `name.zip` last. Needs a disk-number aware zip reader. */
    ZipSplit,
}

/** One file name read as a part of a set. [order] is 0-based and gives the reading order. */
internal data class VolumeRef(
    val fileName: String,
    /** Same for every part of one set (name without the part marker, lower case). */
    val setKey: String,
    val scheme: VolumeScheme,
    val order: Int,
    /** Digits used for the part number, to rebuild the next name (`part01` has 2). */
    val width: Int,
)

/** A set of parts found together. [missing] lists 0-based orders absent between the first and last known part. */
internal data class VolumeGroup(
    val setKey: String,
    val scheme: VolumeScheme,
    val parts: List<VolumeRef>,
    val missing: List<Int>,
) {
    val first: VolumeRef get() = parts.first()
    val complete: Boolean get() = missing.isEmpty() && first.order == 0
    val fileNames: List<String> get() = parts.map { it.fileName }
}

/** Reads multi-part names and orders them. Pure string logic, no I/O. */
internal object VolumeNaming {
    private val partN = Regex("""^(.+)\.part(\d{1,3})\.rar$""", RegexOption.IGNORE_CASE)
    private val oldRar = Regex("""^(.+)\.rar$""", RegexOption.IGNORE_CASE)
    private val oldRarN = Regex("""^(.+)\.([rs])(\d{2})$""", RegexOption.IGNORE_CASE)
    private val rawSplit = Regex("""^(.+)\.(\d{3})$""")
    private val zipSplit = Regex("""^(.+)\.z(\d{2,3})$""", RegexOption.IGNORE_CASE)
    private val zipLast = Regex("""^(.+)\.zip$""", RegexOption.IGNORE_CASE)

    /** The part this [fileName] is, or null when it does not look like part of a set. A lone `.rar` is order 0 of an old-style set. */
    fun parse(fileName: String): VolumeRef? {
        val name = fileName.substringAfterLast('/')
        partN.matchEntire(name)?.let {
            val digits = it.groupValues[2]
            val number = digits.toInt()
            if (number < 1) return null
            return VolumeRef(name, "p:" + it.groupValues[1].lowercase(), VolumeScheme.RarPartN, number - 1, digits.length)
        }
        oldRarN.matchEntire(name)?.let {
            val number = it.groupValues[3].toInt()
            val order = if (it.groupValues[2].equals("r", ignoreCase = true)) 1 + number else 101 + number
            return VolumeRef(name, "o:" + it.groupValues[1].lowercase(), VolumeScheme.RarOldStyle, order, 2)
        }
        rawSplit.matchEntire(name)?.let {
            val number = it.groupValues[2].toInt()
            if (number < 1) return null
            return VolumeRef(name, "s:" + it.groupValues[1].lowercase(), VolumeScheme.RawSplit, number - 1, 3)
        }
        zipSplit.matchEntire(name)?.let {
            val digits = it.groupValues[2]
            return VolumeRef(name, "z:" + it.groupValues[1].lowercase(), VolumeScheme.ZipSplit, digits.toInt() - 1, digits.length)
        }
        oldRar.matchEntire(name)?.let {
            return VolumeRef(name, "o:" + it.groupValues[1].lowercase(), VolumeScheme.RarOldStyle, 0, 2)
        }
        return null
    }

    /** True for names that only make sense with other parts (`.part2.rar`, `.r00`, `.001`, `.z01`), false for a plain `.rar`/`.zip`. */
    fun isNumberedPart(fileName: String): Boolean {
        val ref = parse(fileName) ?: return false
        return when (ref.scheme) {
            VolumeScheme.RarOldStyle -> ref.order > 0
            else -> true
        }
    }

    /**
     * Groups [fileNames] into sets. A `.zip` joins a `.z01` set when one with the same stem is present.
     * Names that fit no scheme are ignored. Parts inside a group are in reading order.
     */
    fun group(fileNames: Collection<String>): List<VolumeGroup> {
        val refs = fileNames.mapNotNull(::parse).toMutableList()
        val zipSplitKeys = refs.filter { it.scheme == VolumeScheme.ZipSplit }.map { it.setKey.removePrefix("z:") }.toSet()
        if (zipSplitKeys.isNotEmpty()) {
            fileNames.forEach { name ->
                val stem = zipLast.matchEntire(name.substringAfterLast('/'))?.groupValues?.get(1)?.lowercase() ?: return@forEach
                if (stem in zipSplitKeys) {
                    refs.removeAll { it.fileName == name.substringAfterLast('/') }
                    val last = refs.filter { it.setKey == "z:$stem" }.maxOf { it.order } + 1
                    refs.add(VolumeRef(name.substringAfterLast('/'), "z:$stem", VolumeScheme.ZipSplit, last, 2))
                }
            }
        }
        return refs.groupBy { it.setKey }.map { (key, parts) ->
            val ordered = parts.sortedBy { it.order }.distinctBy { it.order }
            val present = ordered.map { it.order }.toSet()
            val scheme = ordered.first().scheme
            // Old style jumps from r99 (order 100) to s00 (order 101): no real gap there.
            val gaps = (0..ordered.last().order).filter { it !in present }
            VolumeGroup(key.substringAfter(':'), scheme, ordered, gaps)
        }
    }

    /**
     * The name expected after [part] when the next part's name is not known yet, or null when it cannot be derived
     * (a `.zip` that ends a split set, or any plain file). `.part1.rar` gives `.part2.rar` with the same width,
     * `.rar` gives `.r00`, `.r99` gives `.s00`.
     */
    fun successor(part: VolumeRef): String? {
        val name = part.fileName
        return when (part.scheme) {
            VolumeScheme.RarPartN -> bumpDigits(name, part.width, ".part", ".rar")
            VolumeScheme.RawSplit -> bumpDigits(name, 3, ".", "")
            VolumeScheme.ZipSplit ->
                if (name.endsWith(".zip", ignoreCase = true)) null
                else name.dropLast(part.width) + (part.order + 2).toString().padStart(part.width, '0')
            VolumeScheme.RarOldStyle -> {
                val upper = name.last().isUpperCase() || name.takeLast(3).first().isUpperCase()
                fun letter(c: Char) = if (upper) c.uppercaseChar() else c
                when {
                    part.order == 0 -> name.dropLast(3) + letter('r') + "00"
                    part.order == 100 -> name.dropLast(3) + letter('s') + "00"
                    part.order > 200 -> null
                    else -> name.dropLast(2) + (name.takeLast(2).toInt() + 1).toString().padStart(2, '0')
                }
            }
        }
    }

    private fun bumpDigits(name: String, width: Int, before: String, after: String): String? {
        val end = name.length - after.length
        val start = end - width
        if (start < before.length || !name.regionMatches(start - before.length, before, 0, before.length, ignoreCase = true)) return null
        val number = name.substring(start, end).toIntOrNull() ?: return null
        val next = (number + 1).toString().padStart(width, '0')
        return name.substring(0, start) + next + name.substring(end)
    }
}
