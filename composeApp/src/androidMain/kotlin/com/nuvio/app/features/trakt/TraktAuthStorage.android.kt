package com.nuvio.app.features.trakt

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.nuvio.app.core.storage.ProfileScopedKey
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal actual object TraktAuthStorage {
    private const val preferencesName = "nuvio_trakt_auth"
    private const val payloadKey = "trakt_auth_payload"
    private const val keyAlias = "com.nuvio.media.trakt.credentials.v1"

    private var preferences: SharedPreferences? = null
    private val lock = Any()

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    actual fun loadPayload(profileId: Int): String? = synchronized(lock) {
        val prefs = preferences ?: return@synchronized null
        val key = ProfileScopedKey.of(payloadKey, profileId)
        val value = prefs.getString(key, null) ?: return@synchronized null
        // Older builds stored the JSON in the clear; it is re-saved encrypted on first read.
        if (value.trimStart().startsWith("{")) {
            runCatching { prefs.edit().putString(key, encrypt(key, value)).commit() }
            return@synchronized value
        }
        try {
            val parts = value.split('.', limit = 2)
            require(parts.size == 2)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, decode(parts[0])))
            cipher.updateAAD("$keyAlias:$key".toByteArray(Charsets.UTF_8))
            cipher.doFinal(decode(parts[1])).toString(Charsets.UTF_8)
        } catch (error: Exception) {
            // Only drop the value when it can never decrypt again (corrupt data or a lost key);
            // a transient Keystore failure reads as signed out but keeps the stored credentials.
            if (error is AEADBadTagException || error is java.security.InvalidKeyException || error is IllegalArgumentException) {
                prefs.edit().remove(key).commit()
            }
            null
        }
    }

    actual fun savePayload(profileId: Int, payload: String) {
        synchronized(lock) {
            val prefs = preferences ?: return
            val key = ProfileScopedKey.of(payloadKey, profileId)
            // If the Keystore cannot encrypt, keep the plain payload as before rather than losing the
            // sign-in; the next read re-saves it encrypted.
            val stored = runCatching { encrypt(key, payload) }.getOrElse { payload }
            prefs.edit().putString(key, stored).commit()
        }
    }

    actual fun removeProfile(profileId: Int) {
        synchronized(lock) {
            preferences
                ?.edit()
                ?.remove(ProfileScopedKey.of(payloadKey, profileId))
                ?.commit()
        }
    }

    private fun encrypt(key: String, value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        cipher.updateAAD("$keyAlias:$key".toByteArray(Charsets.UTF_8))
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return "${encode(cipher.iv)}.${encode(encrypted)}"
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
            generateKey()
        }
    }

    private fun encode(value: ByteArray): String = Base64.encodeToString(value, Base64.NO_WRAP)
    private fun decode(value: String): ByteArray = Base64.decode(value, Base64.NO_WRAP)
}
