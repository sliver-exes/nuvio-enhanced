package com.nuvio.app.features.trakt

/**
 * loadPayload returns null when nothing is stored and throws when the store cannot be read.
 * savePayload throws when the write fails. Callers must not treat a failure as "signed out".
 */
internal expect object TraktAuthStorage {
    fun loadPayload(profileId: Int): String?
    fun savePayload(profileId: Int, payload: String)
    fun removeProfile(profileId: Int)
}

internal sealed interface TraktPayloadRead {
    data class Loaded(val payload: String) : TraktPayloadRead
    data class Failed(val error: Throwable) : TraktPayloadRead
}

internal inline fun readTraktPayload(read: () -> String?): TraktPayloadRead =
    try {
        TraktPayloadRead.Loaded(read().orEmpty().trim())
    } catch (error: Throwable) {
        if (error is kotlinx.coroutines.CancellationException) throw error
        TraktPayloadRead.Failed(error)
    }

internal fun traktCallbackStateMatches(expected: String?, actual: String): Boolean =
    !expected.isNullOrBlank() && actual == expected
