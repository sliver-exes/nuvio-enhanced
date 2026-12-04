package com.nuvio.app.features.player

import com.nuvio.app.features.streams.SmartStreamQuality
import com.nuvio.app.features.streams.StreamItem

/** One audio choice of an episode, e.g. "Japanese (Sub)" or "English (Dub)", backed by the best matching source. */
internal data class AnimeAudioVariant(
    val label: String,
    val stream: StreamItem,
    val isCurrent: Boolean,
)

private val languageNames = mapOf(
    "en" to "English", "ja" to "Japanese", "it" to "Italian", "es" to "Spanish", "fr" to "French",
    "de" to "German", "pt" to "Portuguese", "id" to "Indonesian", "ko" to "Korean", "zh" to "Chinese",
    "hi" to "Hindi", "ru" to "Russian", "ar" to "Arabic", "tr" to "Turkish", "nl" to "Dutch",
    "pl" to "Polish", "sv" to "Swedish", "th" to "Thai", "vi" to "Vietnamese", "ms" to "Malay",
    "ta" to "Tamil", "te" to "Telugu", "uk" to "Ukrainian", "he" to "Hebrew", "cs" to "Czech",
    "hu" to "Hungarian", "el" to "Greek", "da" to "Danish", "no" to "Norwegian", "fi" to "Finnish",
    "ro" to "Romanian",
)

private val dubTokens = setOf("dub", "dubbed", "dublado")
private val subTokens = setOf("sub", "subs", "subbed", "subtitled")

/**
 * "Japanese (Sub)" / "English (Dub)" for a stream whose name and description say so, else null.
 * [languageCodes] are the languages already read from the stream, [text] its lowercased name and description.
 * A dub takes the first language found (English when none); a sub or Japanese audio counts as the original.
 */
internal fun animeAudioLabel(languageCodes: Set<String>, text: String): String? {
    val tokens = text.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.toSet()
    if (tokens.any { it in dubTokens }) {
        val code = languageCodes.firstOrNull { it != "ja" } ?: "en"
        return "${languageNames[code] ?: code.uppercase()} (Dub)"
    }
    if (tokens.any { it in subTokens } || "ja" in languageCodes) return "Japanese (Sub)"
    return null
}

internal fun animeAudioLabel(stream: StreamItem): String? {
    val text = listOfNotNull(stream.name, stream.title, stream.description, stream.sourceName)
        .joinToString(" ").lowercase()
    return animeAudioLabel(SmartStreamQuality.read(stream).languages.codes, text)
}

/**
 * Audio choices for the episode being played, built from the loaded sources. Empty unless at least two distinct
 * choices exist. Picking one switches to that source, and the player keeps the current position.
 */
internal fun buildAnimeAudioVariants(
    allStreams: List<StreamItem>,
    currentStream: PlayerCurrentStream,
): List<AnimeAudioVariant> {
    val playable = allStreams.filter { it.playableDirectUrl != null }
    val current = playable.getOrNull(playable.currentPlayerStreamIndex(currentStream)) ?: return emptyList()
    val currentLabel = animeAudioLabel(current)
    val byLabel = LinkedHashMap<String, MutableList<StreamItem>>()
    playable.forEach { s -> animeAudioLabel(s)?.let { byLabel.getOrPut(it) { mutableListOf() }.add(s) } }
    if (byLabel.size < 2) return emptyList()
    val currentLines = SmartStreamQuality.read(current).resolution?.lines ?: 0
    return byLabel.map { (label, list) ->
        val best = if (label == currentLabel) {
            current
        } else {
            list.sortedWith(
                compareByDescending<StreamItem> { it.addonId == current.addonId }
                    .thenBy { kotlin.math.abs((SmartStreamQuality.read(it).resolution?.lines ?: 0) - currentLines) },
            ).first()
        }
        AnimeAudioVariant(label = label, stream = best, isCurrent = label == currentLabel)
    }.sortedWith(
        compareByDescending<AnimeAudioVariant> { it.label.startsWith("Japanese") }
            .thenByDescending { it.label.startsWith("English") }
            .thenBy { it.label },
    )
}
