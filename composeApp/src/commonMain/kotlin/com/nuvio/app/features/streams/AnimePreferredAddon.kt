package com.nuvio.app.features.streams

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.player.isAnimeContent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Stored value that turns the anime preference off. */
internal const val ANIME_ADDON_NONE = "none"

// AnyScraper, and AniScraper (which can carry a suffix such as "[Nyaa]").
private val ANIME_ADDON_DEFAULT_NAMES = listOf("anyscraper", "aniscraper")

/**
 * The addon whose streams lead for anime titles. [stored] is its manifest id; blank means the
 * default, AnyScraper when installed, and [ANIME_ADDON_NONE] means no preference.
 */
internal fun animeAddonMatches(stored: String?, addonId: String, addonName: String): Boolean {
    val value = stored?.trim().orEmpty()
    return when {
        value == ANIME_ADDON_NONE -> false
        value.isEmpty() ->
            ANIME_ADDON_DEFAULT_NAMES.any { addonName.contains(it, ignoreCase = true) || addonId.contains(it, ignoreCase = true) }
        else -> addonId.startsWith("addon:$value:")
    }
}

object AnimePreferredAddonRepository {
    private val _stored = MutableStateFlow<String?>(null)
    val stored: StateFlow<String?> = _stored.asStateFlow()
    private var loaded = false

    fun ensureLoaded() {
        if (loaded) return
        loaded = true
        _stored.value = StreamBadgeSettingsStorage.loadAnimePreferredAddon()
    }

    fun onProfileChanged() {
        loaded = false
        ensureLoaded()
    }

    fun set(manifestIdOrNone: String?) {
        ensureLoaded()
        val value = manifestIdOrNone?.trim().orEmpty()
        _stored.value = value
        StreamBadgeSettingsStorage.saveAnimePreferredAddon(value)
    }

    /**
     * A matcher for streams of the preferred addon, or null when the title is not anime
     * or no preference applies.
     */
    internal fun matcherFor(type: String, videoId: String?, parentMetaId: String?): ((StreamItem) -> Boolean)? {
        ensureLoaded()
        val stored = _stored.value
        if (stored?.trim() == ANIME_ADDON_NONE) return null
        val meta = MetaDetailsRepository.peek(type, parentMetaId?.takeIf { it.isNotBlank() } ?: videoId.orEmpty())
        return animePreferenceMatcher(stored, videoId, parentMetaId, meta?.genres.orEmpty(), meta?.country)
    }

    /** Same, for a title whose details are already at hand. */
    internal fun matcherFor(meta: MetaDetails, videoId: String? = null): ((StreamItem) -> Boolean)? {
        ensureLoaded()
        return animePreferenceMatcher(_stored.value, videoId, meta.id, meta.genres, meta.country)
    }
}

internal fun animePreferenceMatcher(
    stored: String?,
    videoId: String?,
    parentMetaId: String?,
    genres: List<String>,
    country: String?,
): ((StreamItem) -> Boolean)? {
    if (stored?.trim() == ANIME_ADDON_NONE) return null
    val anime = isAnimeContent(videoId, genres, country) || isAnimeContent(parentMetaId, genres, country)
    if (!anime) return null
    return { stream -> animeAddonMatches(stored, stream.addonId, stream.addonName) }
}

/** Streams of the preferred anime addon first, every other order kept. */
internal fun List<StreamItem>.preferringAddon(matches: ((StreamItem) -> Boolean)?): List<StreamItem> =
    if (matches == null) this else partition(matches).let { it.first + it.second }
