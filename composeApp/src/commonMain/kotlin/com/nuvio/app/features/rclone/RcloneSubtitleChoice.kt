package com.nuvio.app.features.rclone

import com.nuvio.app.features.player.DeviceLanguagePreferences
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.SubtitleLanguageOption
import com.nuvio.app.features.player.normalizeLanguageCode
import com.nuvio.app.features.player.resolvePreferredSubtitleLanguageTargets
import com.nuvio.app.features.streams.RCLONE_ADDON_ID
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.json.Json

/** Glue between the pure sidecar ordering, the player's language settings and the per-series memory on disk. */
internal object RcloneSubtitleChoice {
    private const val FILE = "subtitle-choices.json"
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = SynchronizedObject()
    private var choices: RcloneSubtitleChoices? = null

    /** [matched] ordered so the sidecar to start with is first. */
    fun arrange(videoName: String, matched: List<Pair<String, String>>): List<SidecarTag> {
        val tags = RcloneSmartSubtitles.tag(videoName, matched)
        if (tags.size < 2) return tags
        PlayerSettingsRepository.ensureLoaded()
        val settings = PlayerSettingsRepository.uiState.value
        val preferred = normalizeLanguageCode(settings.preferredSubtitleLanguage)
        val wantForced = preferred == SubtitleLanguageOption.FORCED
        val targets = if (wantForced) {
            emptyList()
        } else {
            resolvePreferredSubtitleLanguageTargets(
                preferredSubtitleLanguage = settings.preferredSubtitleLanguage,
                secondaryPreferredSubtitleLanguage = settings.secondaryPreferredSubtitleLanguage,
                deviceLanguages = DeviceLanguagePreferences.preferredLanguageCodes(),
            )
        }
        val remembered = RcloneSmartSubtitles.seriesKey(videoName)?.let { recall(it) }
        return RcloneSmartSubtitles.order(tags, targets, wantForced, remembered)
    }

    /**
     * The player calls this when the user picks a sidecar. Only cloud episodes are remembered; the next episode of
     * the same series then starts with the same language and flavor.
     */
    fun rememberPick(providerAddonId: String?, streamTitle: String, language: String, displayName: String) {
        if (providerAddonId != "cloud:rclone" && providerAddonId != RCLONE_ADDON_ID) return
        val key = RcloneSmartSubtitles.seriesKey(streamTitle) ?: return
        val flavor = RcloneSmartSubtitles.flavorOf(displayName.substringBeforeLast('.'))
        synchronized(lock) {
            val all = load()
            all.put(key, RememberedSidecar(language, flavor))
            RcloneFiles.write(FILE, json.encodeToString(StoredChoices.serializer(), all.toStored()))
        }
    }

    private fun recall(key: String): RememberedSidecar? = synchronized(lock) { load().get(key) }

    private fun load(): RcloneSubtitleChoices = choices ?: run {
        val stored = RcloneFiles.read(FILE)
            ?.let { runCatching { json.decodeFromString(StoredChoices.serializer(), it) }.getOrNull() }
        (stored?.let { RcloneSubtitleChoices.fromStored(it) } ?: RcloneSubtitleChoices()).also { choices = it }
    }
}
