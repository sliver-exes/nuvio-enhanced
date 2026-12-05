package com.nuvio.app.features.library

import co.touchlab.kermit.Logger
import com.nuvio.app.features.tracking.TrackingLibraryProvider
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingProviderRegistry
import kotlin.coroutines.cancellation.CancellationException

data class LibraryMirrorResult(val pushed: Int = 0, val skipped: Int = 0, val failed: Int = 0) {
    operator fun plus(other: LibraryMirrorResult) =
        LibraryMirrorResult(pushed + other.pushed, skipped + other.skipped, failed + other.failed)
}

/**
 * One-way push of the local library to the Trakt watchlist and Simkl plan-to-watch.
 *
 * Best effort: a failure is logged and counted, never thrown, so the local change always stands.
 * It only ever writes to the trackers; nothing is read back into the local library, so a tracker
 * refresh cannot trigger it again.
 */
internal class LibraryTrackerMirror(
    private val providers: () -> List<TrackingLibraryProvider> = { TrackingProviderRegistry.connectedLibraryProviders() },
    private val enabled: () -> Boolean,
) {
    private val log = Logger.withTag("LibraryTrackerMirror")

    /** Sets [item] to [saved] on every connected mirror target; targets already in that state are left alone. */
    suspend fun mirror(item: LibraryItem, saved: Boolean, profileId: Int): LibraryMirrorResult {
        if (!enabled()) return LibraryMirrorResult()
        if (item.isServerItem || !item.hasTrackerId()) return LibraryMirrorResult(skipped = 1)
        val targets = providers().filter { it.providerId in MIRROR_TARGETS }
        var result = LibraryMirrorResult()
        for (provider in targets) {
            result += try {
                val current = provider.membership(item)
                val toggled = provider.toggledDefaultMembership(current)
                val changed = toggled.filter { (key, value) -> current[key] != value }
                if (changed.isEmpty() || changed.values.any { it != saved }) {
                    LibraryMirrorResult(skipped = 1)
                } else {
                    provider.applyMembership(profileId, item, toggled)
                    LibraryMirrorResult(pushed = 1)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                log.w(error) { "Mirroring ${item.id} to ${provider.providerId.storageId} failed" }
                LibraryMirrorResult(failed = 1)
            }
        }
        return result
    }

    /** Adds every item to the trackers, for the one-time "copy now" action. */
    suspend fun copyAll(items: List<LibraryItem>, profileId: Int): LibraryMirrorResult {
        var total = LibraryMirrorResult()
        for (item in items) total += mirror(item, saved = true, profileId = profileId)
        return total
    }

    private fun LibraryItem.hasTrackerId(): Boolean =
        imdbId?.startsWith("tt") == true || id.startsWith("tt") || tmdbId != null || traktId != null

    private companion object {
        val MIRROR_TARGETS = setOf(TrackingProviderId.TRAKT, TrackingProviderId.SIMKL)
    }
}
