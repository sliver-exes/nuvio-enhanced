package com.nuvio.app.features.library

import com.nuvio.app.features.library.sync.LibrarySyncKey
import com.nuvio.app.features.rclone.RcloneItemRef
import com.nuvio.app.features.servers.ServerItemRef
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.library_other
import org.jetbrains.compose.resources.getString

/*
 * Fork-only helpers the library repository hooks call (see ForkLibraryHooks). They live in this package so the
 * fork's tests keep their imports.
 */

/**
 * Ids that never leave the device: a media-server title, and a cloud (rclone) card, which would show as a dead card on
 * a device without that remote. A cloud title saved under its catalogue id (a matched title) is not local-only.
 */
internal fun isLocalOnlyLibraryId(id: String): Boolean =
    ServerItemRef.isServerId(id) || RcloneItemRef.isRcloneId(id)

internal fun List<LibraryItem>.syncableToServer(): List<LibraryItem> = filterNot { isLocalOnlyLibraryId(it.id) }

internal fun List<LibrarySyncKey>.syncableKeysToServer(): List<LibrarySyncKey> =
    filterNot { isLocalOnlyLibraryId(it.contentId) }

/** The side key the raw payload of [profileId] is backed up under; negative, so no profile can own it. */
internal fun libraryBackupProfileId(profileId: Int): Int = -1000 - profileId

/** Copies [raw] to the side key unless a backup is already there: the first unreadable copy is never overwritten. */
internal fun backupUnreadableLibraryPayload(
    profileId: Int,
    raw: String,
    load: (Int) -> String?,
    save: (Int, String) -> Unit,
): Boolean {
    val key = libraryBackupProfileId(profileId)
    if (!load(key).isNullOrEmpty()) return false
    save(key, raw)
    return true
}

/** The section title of a card kind ("movie" -> "Movie"); a blank kind is "Other". */
internal fun String.toLibraryDisplayTitle(): String {
    val normalized = trim()
    if (normalized.isBlank()) return localizedLibraryOtherTitle()

    return normalized
        .split('-', '_', ' ')
        .filter { it.isNotBlank() }
        .joinToString(" ") { token ->
            token.lowercase().replaceFirstChar { char -> char.uppercase() }
        }
        .ifBlank { localizedLibraryOtherTitle() }
}

private fun localizedLibraryOtherTitle(): String =
    runCatching { runBlocking { getString(Res.string.library_other) } }.getOrDefault("Other")

/** Turns the fork's width-aware filter chips on; flip to false to see upstream's layout. */
internal const val FORK_FILTER_ROW_LAYOUT = true
