package com.nuvio.app.core.memory

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What is persisted while a title plays, so the next launch can tell that the process died without a
 * clean exit and what it was doing. Small on purpose: it is rewritten every few seconds.
 */
@Serializable
internal data class PlaybackAliveRecord(
    val startedAtEpochMs: Long,
    val titleId: String,
    val engine: String,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val enhance: String = "",
    val animePreset: String = "",
    val lastAvailableMb: Int? = null,
    val lastSampleEpochMs: Long = 0L,
) {
    fun encode(): String = recordJson.encodeToString(serializer(), this)

    /** One-line description for the log, e.g. `title=tt1 engine=MPVKit video=1920x1080 ...`. */
    fun describe(nowEpochMs: Long): String = buildString {
        append("title=").append(titleId)
        append(" engine=").append(engine)
        append(" video=").append(videoWidth).append('x').append(videoHeight)
        append(" enhance=").append(enhance.ifEmpty { "-" })
        append(" anime=").append(animePreset.ifEmpty { "-" })
        append(" lastAvailableMb=").append(lastAvailableMb ?: "unknown")
        val lastSeen = lastSampleEpochMs.takeIf { it > 0L } ?: startedAtEpochMs
        append(" playedForSec=").append((lastSeen - startedAtEpochMs) / 1000L)
        append(" lastSeenSecAgo=").append(((nowEpochMs - lastSeen) / 1000L).coerceAtLeast(0L))
    }

    companion object {
        /**
         * The WARN line for a record left over from the previous launch, or null when that session
         * ended cleanly (no record). A record that cannot be read still means an unclean end.
         */
        fun unexpectedExitMessage(stored: String?, nowEpochMs: Long): String? {
            if (stored.isNullOrBlank()) return null
            val record = runCatching { recordJson.decodeFromString(serializer(), stored) }.getOrNull()
                ?: return "previous session ended unexpectedly (details unreadable)"
            return "previous session ended unexpectedly ${record.describe(nowEpochMs)}"
        }
    }
}

private val recordJson = Json { ignoreUnknownKeys = true }
