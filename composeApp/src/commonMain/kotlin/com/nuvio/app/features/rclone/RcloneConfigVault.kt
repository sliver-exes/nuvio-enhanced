package com.nuvio.app.features.rclone

import com.nuvio.app.features.livetv.LiveTvSecretStore
import com.nuvio.app.features.livetv.PlatformLiveTvSecrets
import kotlin.io.encoding.Base64

/**
 * Keeps the imported rclone config encrypted at rest, with no plaintext copy ever written.
 *
 * - A random 256-bit key K lives in the platform secret store: the Android Keystore (an AES-256-GCM key that cannot be
 *   exported wraps it, LiveTvSecretStorage.android.kt) or the iOS Keychain (this-device-only item,
 *   LiveTvSecretStorage.ios.kt). K never reaches a file in the clear.
 * - A random 64 character passphrase P (32 random bytes as hex) is the config password: rclone.conf is rclone's own
 *   encrypted format ([RcloneConfigCrypto.encrypt]) under P, so librclone decrypts it in memory (config/unlock).
 * - P is kept wrapped by K (NaCl secretbox) in a small file, [KEY_FILE]. Without the secret store the file is useless.
 * - If K is gone (new device, restored backup, cleared Keystore) the config cannot be read again: [open] says
 *   [Opened.KeyLost] and the app asks for the config once more. Nothing in here logs or returns a secret except P.
 */
internal class RcloneConfigVault(
    private val secrets: LiveTvSecretStore = PlatformLiveTvSecrets,
    private val randomBytes: (Int) -> ByteArray = ::secureRandomBytes,
) {
    class Sealed(val confText: String, val keyFileText: String, val passphrase: String)

    sealed interface Opened {
        class Ok(val passphrase: String) : Opened
        data object KeyLost : Opened
    }

    /** Seals [plain] under a fresh passphrase. Throws when the secret store cannot be written: nothing is half done. */
    fun seal(plain: String): Sealed {
        val key = existingKey() ?: newKey()
        val passphrase = randomBytes(32).toHex()
        val nonce = randomBytes(24)
        val wrapped = RcloneConfigCrypto.boxSeal(key, nonce, passphrase.encodeToByteArray())
        val confText = RcloneConfigCrypto.encrypt(plain, passphrase, randomBytes(24))
        return Sealed(confText, KEY_PREFIX + Base64.Default.encode(nonce + wrapped), passphrase)
    }

    /** The passphrase for a stored [keyFileText]. May throw when the secret store has a passing fault: do not wipe then. */
    fun open(keyFileText: String): Opened {
        val key = existingKey() ?: return Opened.KeyLost
        val raw = try {
            Base64.Default.decode(keyFileText.trim().removePrefix(KEY_PREFIX))
        } catch (e: IllegalArgumentException) {
            return Opened.KeyLost
        }
        if (raw.size < 24 + 16) return Opened.KeyLost
        val opened = RcloneConfigCrypto.boxOpen(key, raw.copyOfRange(0, 24), raw.copyOfRange(24, raw.size)) ?: return Opened.KeyLost
        return Opened.Ok(opened.decodeToString())
    }

    /** Forgets K: whatever it wrapped can no longer be read. */
    fun forget() {
        secrets.write(KEY_NAME, null)
    }

    private fun existingKey(): ByteArray? =
        secrets.read(KEY_NAME)?.takeIf { it.length == 64 }?.let { hex ->
            runCatching { ByteArray(32) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() } }.getOrNull()
        }

    private fun newKey(): ByteArray = randomBytes(32).also { secrets.write(KEY_NAME, it.toHex()) }

    private fun ByteArray.toHex(): String = joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    companion object {
        const val KEY_FILE = "rclone.key"
        const val KEY_NAME = "rclone_vault_key"
        private const val KEY_PREFIX = "NUVIOKEY1:"
    }
}
