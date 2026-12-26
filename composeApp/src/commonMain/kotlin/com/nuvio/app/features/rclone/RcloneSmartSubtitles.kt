package com.nuvio.app.features.rclone

import com.nuvio.app.features.player.SubtitleLanguageMatching
import kotlinx.serialization.Serializable

/** What a sidecar's name says besides the language: a full track, one for the hard of hearing, or forced lines only. */
internal enum class SidecarFlavor { Full, Sdh, Forced }

/** One same-name subtitle file with what its suffix tells ("Movie.eng.forced.srt" -> eng, Forced). */
internal data class SidecarTag(val file: String, val language: String, val flavor: SidecarFlavor)

/** The track the user last picked for a series. */
internal data class RememberedSidecar(val language: String, val flavor: SidecarFlavor)

/**
 * Picks the sidecar to start with. Pure: the order is the remembered pick of the series, then the app's preferred
 * languages in their order, then a full track before SDH before forced (forced first when "Forced" is the preference).
 * Files that are not in a wanted language keep the folder's order behind the wanted ones.
 */
internal object RcloneSmartSubtitles {
    private val forcedWords = setOf("forced", "force")
    private val sdhWords = setOf("sdh", "cc", "hoh", "hearing", "hearingimpaired")

    /** Both kinds of flag words, so the language reader can skip them ("movie.forced.en.srt"). */
    val flagWords: Set<String> = forcedWords + sdhWords + setOf("default")

    fun flavorOf(suffix: String): SidecarFlavor {
        val words = suffix.lowercase().split('.').filter { it.isNotEmpty() }
        return when {
            words.any { it in forcedWords } -> SidecarFlavor.Forced
            words.any { it in sdhWords } -> SidecarFlavor.Sdh
            else -> SidecarFlavor.Full
        }
    }

    /** Tags the files [RcloneSubtitles.matching] found for [videoName]. */
    fun tag(videoName: String, matched: List<Pair<String, String>>): List<SidecarTag> {
        val baseLength = videoName.substringBeforeLast('.').length
        return matched.map { (file, language) ->
            val stem = file.substringBeforeLast('.')
            val suffix = if (stem.length > baseLength) stem.substring(baseLength + 1) else ""
            SidecarTag(file, language, flavorOf(suffix))
        }
    }

    fun order(
        tags: List<SidecarTag>,
        targets: List<String>,
        wantForced: Boolean,
        remembered: RememberedSidecar?,
        matches: (String?, String) -> Boolean = SubtitleLanguageMatching::matchesLanguageCode,
    ): List<SidecarTag> {
        if (tags.size < 2) return tags
        fun flavorRank(flavor: SidecarFlavor): Int = when (flavor) {
            SidecarFlavor.Full -> if (wantForced) 1 else 0
            SidecarFlavor.Sdh -> if (wantForced) 2 else 1
            SidecarFlavor.Forced -> if (wantForced) 0 else 2
        }
        fun rank(tag: SidecarTag): Triple<Int, Int, Int> {
            val isRemembered = remembered != null && tag.flavor == remembered.flavor &&
                (tag.language.equals(remembered.language, ignoreCase = true) || matches(tag.language, remembered.language))
            val target = targets.indexOfFirst { matches(tag.language, it) }
            return Triple(if (isRemembered) 0 else 1, if (target < 0) targets.size else target, flavorRank(tag.flavor))
        }
        return tags.withIndex()
            .sortedWith(
                compareBy<IndexedValue<SidecarTag>>({ rank(it.value).first }, { rank(it.value).second }, { rank(it.value).third })
                    .thenBy { it.index },
            )
            .map { it.value }
    }

    /** The key a series is remembered under: its normalised title. Null for a file that is not an episode. */
    fun seriesKey(videoName: String): String? {
        val parsed = RcloneNameParser.parse(videoName)
        if (parsed.episode == null) return null
        return parsed.normalizedTitle.takeIf { it.isNotBlank() }
    }
}

/** The remembered picks, newest last, capped. Pure; [RcloneSubtitleChoice] keeps one on disk. */
internal class RcloneSubtitleChoices(private val cap: Int = 200) {
    private val map = LinkedHashMap<String, RememberedSidecar>()

    fun get(key: String): RememberedSidecar? = map[key]

    fun put(key: String, value: RememberedSidecar) {
        map.remove(key)
        map[key] = value
        while (map.size > cap) map.remove(map.keys.first())
    }

    val size: Int get() = map.size

    fun toStored(): StoredChoices =
        StoredChoices(map.map { (key, v) -> StoredChoice(key, v.language, v.flavor.name) })

    companion object {
        fun fromStored(stored: StoredChoices, cap: Int = 200): RcloneSubtitleChoices {
            val out = RcloneSubtitleChoices(cap)
            for (entry in stored.entries) {
                val flavor = SidecarFlavor.entries.firstOrNull { it.name == entry.flavor } ?: continue
                out.put(entry.key, RememberedSidecar(entry.language, flavor))
            }
            return out
        }
    }
}

@Serializable
internal class StoredChoice(val key: String, val language: String, val flavor: String)

@Serializable
internal class StoredChoices(val entries: List<StoredChoice> = emptyList())
