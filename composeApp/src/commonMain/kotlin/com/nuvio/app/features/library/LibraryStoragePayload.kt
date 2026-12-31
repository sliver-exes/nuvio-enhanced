package com.nuvio.app.features.library

import com.nuvio.app.features.library.sync.LibrarySyncKey
import co.touchlab.kermit.Logger
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

@Serializable
internal data class StoredLibraryPayload(
    val items: List<LibraryItem> = emptyList(),
    val deltaCursorEventId: Long = 0L,
    val deltaInitialized: Boolean = false,
    val pendingUpsertKeys: List<LibrarySyncKey> = emptyList(),
    val pendingDeleteKeys: List<LibrarySyncKey> = emptyList(),
    val snapshotVersion: Int = 0,
)

internal class LibraryPayloadDecode(
    val payload: StoredLibraryPayload,
    /** Rows (items or pending keys) that could not be read and were left out. */
    val skipped: Int,
    /** The payload as a whole could not be read: [payload] is empty and must not replace the stored text. */
    val unreadable: Boolean,
)

internal object LibraryStoragePayloadCodec {
    private val log = Logger.withTag("LibraryPayload")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        // An enum value this build does not know (a newer build's PosterShape) falls back to the field's default.
        coerceInputValues = true
    }

    fun decode(payload: String): StoredLibraryPayload = decodeChecked(payload).payload

    /** Reads row by row: one bad item is skipped and logged, the rest of the library and the pending keys are kept. */
    fun decodeChecked(payload: String): LibraryPayloadDecode {
        val root = runCatching { json.parseToJsonElement(payload).jsonObject }.getOrElse { error ->
            log.e(error) { "Library payload is unreadable; keeping the stored text untouched" }
            return LibraryPayloadDecode(StoredLibraryPayload(), skipped = 0, unreadable = true)
        }
        var skipped = 0
        fun <T> rows(name: String, read: (JsonElement) -> T): List<T> =
            (root[name] as? JsonArray).orEmpty().mapNotNull { row ->
                runCatching { read(row) }.onFailure { error ->
                    skipped += 1
                    log.w(error) { "Skipping unreadable library row in $name" }
                }.getOrNull()
            }
        val decoded = StoredLibraryPayload(
            items = rows("items") { json.decodeFromJsonElement<LibraryItem>(it) },
            deltaCursorEventId = (root["deltaCursorEventId"] as? JsonPrimitive)?.longOrNull ?: 0L,
            deltaInitialized = (root["deltaInitialized"] as? JsonPrimitive)?.booleanOrNull ?: false,
            pendingUpsertKeys = rows("pendingUpsertKeys") { json.decodeFromJsonElement<LibrarySyncKey>(it) },
            pendingDeleteKeys = rows("pendingDeleteKeys") { json.decodeFromJsonElement<LibrarySyncKey>(it) },
            snapshotVersion = (root["snapshotVersion"] as? JsonPrimitive)?.intOrNull ?: 0, // fork:library:tolerant-decode
        )
        return LibraryPayloadDecode(decoded, skipped = skipped, unreadable = false)
    }

    fun encode(snapshot: LibraryLocalSnapshot): String =
        json.encodeToString(
            StoredLibraryPayload(
                items = snapshot.items.sortedByDescending(LibraryItem::savedAtEpochMs),
                deltaCursorEventId = snapshot.deltaCursorEventId,
                deltaInitialized = snapshot.deltaInitialized,
                pendingUpsertKeys = snapshot.pendingUpsertKeys,
                pendingDeleteKeys = snapshot.pendingDeleteKeys,
                snapshotVersion = snapshot.snapshotVersion,
            ),
        )
}
