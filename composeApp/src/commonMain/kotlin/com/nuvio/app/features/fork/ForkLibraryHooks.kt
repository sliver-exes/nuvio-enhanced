package com.nuvio.app.fork

import kotlin.concurrent.Volatile
import co.touchlab.kermit.Logger
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.library.LibraryLocalSnapshot
import com.nuvio.app.features.library.LibraryMirrorResult
import com.nuvio.app.features.library.LibraryRepository
import com.nuvio.app.features.library.LibraryHeaderAction
import com.nuvio.app.features.library.libraryBrowserAction
import com.nuvio.app.features.library.LibrarySourceMode
import com.nuvio.app.features.library.LibraryStorage
import com.nuvio.app.features.library.LibraryUiState
import com.nuvio.app.features.library.LibraryViewMode
import com.nuvio.app.features.library.DownloadedTab
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.rclone.RcloneLibraryRow
import com.nuvio.app.features.rclone.RcloneLinkRow
import com.nuvio.app.features.rclone.rememberRcloneConfigured
import com.nuvio.app.features.rclone.rememberRcloneLinkVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.nuvio.app.features.details.MetaDetailsRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nuvio.app.features.library.LibraryStoragePayloadCodec
import com.nuvio.app.features.library.LibraryTrackerMirror
import com.nuvio.app.features.library.StoredLibraryPayload
import com.nuvio.app.features.library.backupUnreadableLibraryPayload
import com.nuvio.app.features.tracking.TrackingProviderRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.library_mirror_auto_copy_result
import nuvio.composeapp.generated.resources.downloads_empty_library_message
import nuvio.composeapp.generated.resources.downloads_empty_library_title
import nuvio.composeapp.generated.resources.library_anilist_empty_message
import nuvio.composeapp.generated.resources.library_anilist_empty_title
import nuvio.composeapp.generated.resources.library_anilist_load_failed
import nuvio.composeapp.generated.resources.library_publicmetadb_empty_message
import nuvio.composeapp.generated.resources.library_publicmetadb_empty_title
import nuvio.composeapp.generated.resources.library_publicmetadb_load_failed
import nuvio.composeapp.generated.resources.library_wetrakr_empty_message
import nuvio.composeapp.generated.resources.library_wetrakr_empty_title
import nuvio.composeapp.generated.resources.library_wetrakr_load_failed
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/**
 * Fork hooks for the library area (O3). Upstream files call these on one line each, marked `// fork:library:<name>`;
 * the map is docs/FORK-PATCHES.md. Everything here is a no-op while the fork feature is off.
 */
internal object ForkLibraryHooks {
    /** `// fork:library:save-target` - a matched cloud file is saved as its catalogue title, anything else as itself. */
    fun saveTarget(meta: com.nuvio.app.features.details.MetaDetails): com.nuvio.app.features.details.MetaDetails =
        com.nuvio.app.features.rclone.RcloneTracking.saveTarget(meta)

    /** `// fork:library:cloud-folder` - a cloud folder saved in the Library opens as a folder to browse; true when it did. */
    fun openCloudFolder(id: String, showSearchTab: () -> Unit): Boolean =
        com.nuvio.app.features.rclone.RcloneLibraryFolders.open(id, showSearchTab)

    private val log = Logger.withTag("ForkLibraryHooks")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // region fork:library:tracker-mirror

    /** Whether a library change is also pushed to Trakt / Simkl. The tracking settings (area O4) set this. */
    @Volatile
    var trackerMirrorEnabled: () -> Boolean = { false }

    /** Whether the one-time copy of the existing library to the trackers is still to do; the settings set it. */
    @Volatile
    var trackerInitialCopyPending: () -> Boolean = { false }

    /** Called once the one-time copy ran, so the setting is not asked again. */
    @Volatile
    var onTrackerInitialCopyDone: () -> Unit = {}

    private val trackerMirror = LibraryTrackerMirror(enabled = { trackerMirrorEnabled() })
    private var autoCopyScheduled = false

    fun mirrorToTrackers(item: LibraryItem, saved: Boolean, profileId: Int) {
        scope.launch { trackerMirror.mirror(item, saved, profileId) }
    }

    /** One-time copy of the whole local library to the connected trackers ("copy now"). */
    suspend fun copyLibraryToTrackers(): LibraryMirrorResult {
        LibraryRepository.ensureLoaded()
        TrackingProviderRegistry.connectedLibraryProviders().forEach { provider ->
            runCatching { provider.refresh(com.nuvio.app.features.tracking.TrackingRefreshIntent.AUTOMATIC) }
        }
        val (items, profileId) = LibraryRepository.localItemsSnapshot()
        return LibraryTrackerMirror(enabled = { true }).copyAll(items, profileId)
    }

    /** Copies the existing library to the trackers once, the first time the mirror is active. */
    fun onLibraryLoaded() {
        if (autoCopyScheduled) return
        autoCopyScheduled = true
        scope.launch {
            delay(20_000L) // let the tracker connections settle
            try {
                if (!trackerMirrorEnabled() || !trackerInitialCopyPending()) return@launch
                onTrackerInitialCopyDone()
                val result = copyLibraryToTrackers()
                if (result.pushed + result.skipped + result.failed > 0) {
                    NuvioToastController.show(
                        getString(Res.string.library_mirror_auto_copy_result, result.pushed, result.skipped, result.failed),
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                log.w(error) { "Initial library copy to trackers failed" }
            }
        }
    }

    // endregion

    // region fork:library:payload-decode

    /** Reads the stored library row by row; what cannot be read is kept once in a side copy before the next save. */
    fun decodePayload(profileId: Int, payload: String): StoredLibraryPayload {
        val decoded = LibraryStoragePayloadCodec.decodeChecked(payload)
        if (decoded.unreadable || decoded.skipped > 0) {
            backupUnreadableLibraryPayload(profileId, payload, LibraryStorage::loadPayload, LibraryStorage::savePayload)
        }
        return decoded.payload
    }

    // endregion

    // region fork:library:retry-pending-push

    fun retryPendingPush(snapshot: LibraryLocalSnapshot, push: (LibraryLocalSnapshot) -> Unit) {
        if (snapshot.hasPendingPush) push(snapshot)
    }

    // endregion

    // region fork:library:downloaded-tab

    /** The Downloaded tab's state; the screen reads the saved flow through it. See LibraryDownloadedTab.kt. */
    @Composable
    fun rememberDownloadedTab(mode: LibraryViewMode, raw: LibraryUiState, onOpenDownload: ((DownloadItem) -> Unit)?): DownloadedTab =
        com.nuvio.app.features.library.rememberDownloadedTab(mode, raw, onOpenDownload)

    @Composable
    fun downloadedEmptyTitle(mode: LibraryViewMode): String? =
        if (mode == LibraryViewMode.Downloaded) stringResource(Res.string.downloads_empty_library_title) else null

    @Composable
    fun downloadedEmptyMessage(mode: LibraryViewMode): String? =
        if (mode == LibraryViewMode.Downloaded) stringResource(Res.string.downloads_empty_library_message) else null

    // endregion

    // region fork:library:browser-icon

    /** The globe in the Library top bar: opens the in-app browser (null when the screen has no browser). */
    @Composable
    internal fun browserAction(onClick: (() -> Unit)?): LibraryHeaderAction? = onClick?.let { libraryBrowserAction(it) }

    // endregion

    // region fork:library:rclone-link

    /** The rclone part of the Library Cloud tab: the remotes row (or the "Use rclone? Connect" link) above the debrid content. */
    class RcloneCloudTab internal constructor(private val showLink: Boolean, val configured: Boolean, private val onConnect: (() -> Unit)?) {
        fun Row(scope: LazyListScope) {
            if (configured) {
                scope.item(key = "cloud-library-rclone-row") { RcloneLibraryRow(modifier = Modifier.padding(horizontal = 16.dp)) }
                return
            }
            val click = onConnect?.takeIf { showLink } ?: return
            scope.item(key = "cloud-library-rclone-link") { RcloneLinkRow(onClick = click, modifier = Modifier.padding(horizontal = 16.dp)) }
        }
    }

    @Composable
    fun rememberRcloneCloudTab(onCloudTab: Boolean, onConnect: (() -> Unit)?): RcloneCloudTab {
        val showLink = rememberRcloneLinkVisible(enabled = onCloudTab && onConnect != null)
        val configured = rememberRcloneConfigured(enabled = onCloudTab)
        return RcloneCloudTab(showLink, configured, onConnect)
    }

    // endregion

    // region fork:library:tracker-sources (the library sources upstream does not know: AniList, WeTrakr, PublicMetaDB)

    fun sourceTitle(mode: LibrarySourceMode): String = when (mode) {
        LibrarySourceMode.ANILIST -> "AniList"
        LibrarySourceMode.WETRAKR -> "WeTrakr"
        LibrarySourceMode.PUBLICMETADB -> "PublicMetaDB"
        else -> ""
    }

    @Composable
    fun loadFailedTitle(mode: LibrarySourceMode): String = when (mode) {
        LibrarySourceMode.ANILIST -> stringResource(Res.string.library_anilist_load_failed)
        LibrarySourceMode.WETRAKR -> stringResource(Res.string.library_wetrakr_load_failed)
        LibrarySourceMode.PUBLICMETADB -> stringResource(Res.string.library_publicmetadb_load_failed)
        else -> ""
    }

    @Composable
    fun emptyTitle(mode: LibrarySourceMode): String = when (mode) {
        LibrarySourceMode.ANILIST -> stringResource(Res.string.library_anilist_empty_title)
        LibrarySourceMode.WETRAKR -> stringResource(Res.string.library_wetrakr_empty_title)
        LibrarySourceMode.PUBLICMETADB -> stringResource(Res.string.library_publicmetadb_empty_title)
        else -> ""
    }

    @Composable
    fun emptyMessage(mode: LibrarySourceMode): String = when (mode) {
        LibrarySourceMode.ANILIST -> stringResource(Res.string.library_anilist_empty_message)
        LibrarySourceMode.WETRAKR -> stringResource(Res.string.library_wetrakr_empty_message)
        LibrarySourceMode.PUBLICMETADB -> stringResource(Res.string.library_publicmetadb_empty_message)
        else -> ""
    }

    // region Saved cards: release info

    /**
     * Library titles from a tracker can arrive without a release year, which the Year filter and the
     * card line need. Fills them from the details cache, else one lookup each (four at a time).
     */
    @Composable
    fun rememberHydratedReleaseInfo(state: LibraryUiState, enabled: Boolean): LibraryUiState {
        var hydrated by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
        LaunchedEffect(state.items, enabled) {
            if (!enabled) return@LaunchedEffect
            val missing = state.items.filter { it.releaseInfo.isNullOrBlank() }.distinctBy { releaseInfoKey(it) }
            if (missing.isEmpty()) {
                hydrated = emptyMap()
                return@LaunchedEffect
            }
            val resolved = mutableMapOf<String, String>()
            missing.chunked(4).forEach { chunk ->
                coroutineScope {
                    chunk.map { item ->
                        async {
                            val info = (MetaDetailsRepository.peek(item.type, item.id)
                                ?: runCatching { MetaDetailsRepository.fetch(item.type, item.id) }.getOrNull())
                                ?.releaseInfo?.trim()?.takeIf { it.isNotBlank() }
                            info?.let { releaseInfoKey(item) to it }
                        }
                    }.awaitAll().filterNotNull().forEach { (key, info) -> resolved[key] = info }
                }
                hydrated = resolved.toMap()
            }
        }
        return remember(state, hydrated) {
            if (hydrated.isEmpty()) {
                state
            } else {
                fun LibraryItem.filled() = if (releaseInfo.isNullOrBlank()) hydrated[releaseInfoKey(this)]?.let { copy(releaseInfo = it) } ?: this else this
                state.copy(
                    items = state.items.map { it.filled() },
                    sections = state.sections.map { section -> section.copy(items = section.items.map { it.filled() }) },
                )
            }
        }
    }

    private fun releaseInfoKey(item: LibraryItem) = "${item.type}:${item.id}"

    // endregion

    // endregion
}
