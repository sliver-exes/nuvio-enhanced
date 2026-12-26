package com.nuvio.app.core.storage

import kotlinx.coroutines.CancellationException

/**
 * Result of reading a credential store. A missing value is [Loaded] with null; only a store that
 * could not be read at all (for example a locked Keychain) is [Failed], so it is never mistaken
 * for "signed out".
 */
internal sealed interface StorageRead<out T> {
    data class Loaded<T>(val value: T?) : StorageRead<T>
    data class Failed(val error: Throwable) : StorageRead<Nothing>
}

internal inline fun <T> readStorage(read: () -> T?): StorageRead<T> =
    try {
        StorageRead.Loaded(read())
    } catch (error: Throwable) {
        if (error is CancellationException) throw error
        StorageRead.Failed(error)
    }
