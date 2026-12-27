package com.nuvio.app.features.rclone

import kotlinx.coroutines.CancellationException

/** What [RcloneLibrary] does with a config once it is open in memory. */
internal sealed interface SealPlan {
    /** The normal path: the config is written sealed, and the key file wraps [Sealed.passphrase]. */
    class Seal(val sealed: RcloneConfigVault.Sealed) : SealPlan

    /**
     * The secret store could not be written and the config is already on disk (a 4.1.2 plain config, or an encrypted
     * one opened with its password): keep using that file as it is, change nothing, and try to seal again at the next
     * start. [password] unlocks the file, or is null when it is plain.
     */
    class KeepOnDisk(val password: String?) : SealPlan

    /**
     * The secret store could not be written and the config is a new paste: it runs for this session only. [confText]
     * is the config encrypted under [passphrase], which exists only in memory; the app deletes the file at its next
     * start, so nothing readable outlives the process.
     */
    class SessionOnly(val confText: String, val passphrase: String) : SealPlan
}

/**
 * Seals [plain] with [vault]. When the secret store cannot be written this never throws and never leaves the app
 * without a working config: an [imported] paste becomes [SealPlan.SessionOnly], a config that is already on disk
 * stays there ([SealPlan.KeepOnDisk], unlocked with [diskPassword]).
 */
internal fun planSeal(
    vault: RcloneConfigVault,
    plain: String,
    imported: Boolean,
    diskPassword: String?,
    randomBytes: (Int) -> ByteArray = ::secureRandomBytes,
): SealPlan = try {
    SealPlan.Seal(vault.seal(plain))
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    if (imported) planSessionOnly(plain, randomBytes) else SealPlan.KeepOnDisk(diskPassword)
}

/** A config for this session only: rclone-encrypted under a random passphrase that is never stored anywhere. */
internal fun planSessionOnly(plain: String, randomBytes: (Int) -> ByteArray = ::secureRandomBytes): SealPlan.SessionOnly {
    val passphrase = randomBytes(32).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    return SealPlan.SessionOnly(RcloneConfigCrypto.encrypt(plain, passphrase, randomBytes(24)), passphrase)
}

/** A small notice in the Cloud sheet when the config could not be sealed. */
internal enum class RcloneNotice { SealPending, SessionOnly }

internal const val RCLONE_SESSION_CONFIG_FILE = "rclone.session.conf"
