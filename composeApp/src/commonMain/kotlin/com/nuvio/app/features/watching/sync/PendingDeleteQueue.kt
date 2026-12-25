package com.nuvio.app.features.watching.sync

import com.nuvio.app.core.auth.AuthState

internal const val MAX_PENDING_NUVIO_DELETES = 500

/**
 * True when removals made now can never reach Nuvio Sync: nobody is signed in, or the account is
 * anonymous. A session still loading may turn out signed in, so its removals are kept.
 */
internal fun AuthState.hasNoNuvioSyncUpstream(): Boolean =
    this is AuthState.Unauthenticated || (this is AuthState.Authenticated && isAnonymous)

/** Drops the oldest queued entries so a long-offline device does not keep an ever-growing queue. */
internal fun <V> LinkedHashMap<String, V>.trimToNewest(max: Int = MAX_PENDING_NUVIO_DELETES) {
    val excess = size - max
    if (excess <= 0) return
    val iterator = keys.iterator()
    repeat(excess) {
        iterator.next()
        iterator.remove()
    }
}
