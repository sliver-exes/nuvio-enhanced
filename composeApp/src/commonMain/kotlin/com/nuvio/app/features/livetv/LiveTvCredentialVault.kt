package com.nuvio.app.features.livetv

/** Where provider passwords are kept: the Keystore on Android, the Keychain on iPhone. */
internal interface LiveTvSecretStore {
    fun read(key: String): String?
    fun write(key: String, value: String?)
}

internal expect object LiveTvSecretStorage {
    fun read(key: String): String?
    fun write(key: String, value: String?)
}

internal object PlatformLiveTvSecrets : LiveTvSecretStore {
    override fun read(key: String): String? = LiveTvSecretStorage.read(key)
    override fun write(key: String, value: String?) = LiveTvSecretStorage.write(key, value)
}

internal class LiveTvPasswordLoad(
    val password: String,
    /** What should stay in the plain preferences for this password (empty once it is secured). */
    val plainToKeep: String,
)

/**
 * Keeps Xtream and Stalker passwords out of the plain preferences. A password found in the old
 * plain storage is moved over only after it has been written and read back from the secure store;
 * if that fails it stays where it was, so a login is never lost.
 */
internal object LiveTvCredentialVault {
    fun load(store: LiveTvSecretStore, key: String, plain: String): LiveTvPasswordLoad {
        // A password left in the plain preferences is the newest one: it is only written there by an
        // old version or after a failed secure write, which may have left an older secured value.
        if (plain.isNotEmpty()) return LiveTvPasswordLoad(plain, if (writeVerified(store, key, plain)) "" else plain)
        val secured = runCatching { store.read(key) }.getOrNull()
        return LiveTvPasswordLoad(secured.orEmpty(), "")
    }

    /** Returns the text to keep in the plain preferences: empty when the secure store has it. */
    fun save(store: LiveTvSecretStore, key: String, password: String): String {
        if (password.isEmpty()) {
            runCatching { store.write(key, null) }
            return ""
        }
        return if (writeVerified(store, key, password)) "" else password
    }

    private fun writeVerified(store: LiveTvSecretStore, key: String, value: String): Boolean =
        runCatching {
            store.write(key, value)
            store.read(key) == value
        }.getOrDefault(false)
}
