package com.nuvio.app.features.simkl

internal expect object SimklPlatformClock {
    fun nowEpochMs(): Long
}

internal expect object SimklPkceCrypto {
    fun secureRandomBytes(size: Int): ByteArray
    fun sha256(value: ByteArray): ByteArray
}

/**
 * Loads return null only when nothing is stored and throw when the store cannot be read; saves
 * throw when the write fails. Callers must not treat a failure as "signed out".
 */
internal expect object SimklAuthStorage {
    fun loadMetadataPayload(): String?
    fun saveMetadataPayload(payload: String)
    fun loadAccessToken(): String?
    fun saveAccessToken(value: String?)
    fun loadRefreshToken(): String?
    fun saveRefreshToken(value: String?)
    fun loadCodeVerifier(): String?
    fun saveCodeVerifier(value: String?)
    fun removeProfile(profileId: Int)
}
