package com.nuvio.app.features.simkl

import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.features.plugins.cryptointerop.CC_SHA256
import com.nuvio.app.features.plugins.cryptointerop.CC_SHA256_DIGEST_LENGTH
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.refTo
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.Foundation.NSDate
import platform.Foundation.NSUserDefaults
import platform.Foundation.timeIntervalSince1970
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemUpdate
import platform.Security.SecItemDelete
import platform.Security.SecRandomCopyBytes
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecRandomDefault
import platform.Security.kSecReturnData
import platform.Security.kSecValueData

internal actual object SimklPlatformClock {
    actual fun nowEpochMs(): Long = (NSDate().timeIntervalSince1970 * 1_000.0).toLong()
}

internal actual object SimklPkceCrypto {
    @OptIn(ExperimentalForeignApi::class)
    actual fun secureRandomBytes(size: Int): ByteArray {
        require(size > 0)
        val bytes = ByteArray(size)
        val status = SecRandomCopyBytes(kSecRandomDefault, size.toULong(), bytes.refTo(0))
        check(status == errSecSuccess) { "Secure random generation failed" }
        return bytes
    }

    @OptIn(ExperimentalForeignApi::class)
    actual fun sha256(value: ByteArray): ByteArray {
        require(value.isNotEmpty())
        val output = UByteArray(CC_SHA256_DIGEST_LENGTH.toInt())
        CC_SHA256(value.refTo(0), value.size.toUInt(), output.refTo(0))
        return ByteArray(output.size) { index -> output[index].toByte() }
    }
}

internal actual object SimklAuthStorage {
    private const val METADATA_KEY = "simkl_auth_metadata"
    private const val ACCESS_TOKEN_KEY = "simkl_access_token"
    private const val REFRESH_TOKEN_KEY = "simkl_refresh_token"
    private const val CODE_VERIFIER_KEY = "simkl_code_verifier"
    private const val KEYCHAIN_SERVICE = "com.nuvio.media.simkl"

    actual fun loadMetadataPayload(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(METADATA_KEY))

    actual fun saveMetadataPayload(payload: String) {
        NSUserDefaults.standardUserDefaults.setObject(payload, forKey = ProfileScopedKey.of(METADATA_KEY))
    }

    actual fun loadAccessToken(): String? = loadKeychainValue(ACCESS_TOKEN_KEY)

    actual fun saveAccessToken(value: String?) = saveKeychainValue(ACCESS_TOKEN_KEY, value)

    actual fun loadRefreshToken(): String? = loadKeychainValue(REFRESH_TOKEN_KEY)

    actual fun saveRefreshToken(value: String?) = saveKeychainValue(REFRESH_TOKEN_KEY, value)

    actual fun loadCodeVerifier(): String? = loadKeychainValue(CODE_VERIFIER_KEY)

    actual fun saveCodeVerifier(value: String?) = saveKeychainValue(CODE_VERIFIER_KEY, value)

    actual fun removeProfile(profileId: Int) {
        NSUserDefaults.standardUserDefaults.removeObjectForKey(ProfileScopedKey.of(METADATA_KEY, profileId))
        // Each delete is attempted even when an earlier one fails.
        runCatching { deleteKeychainValue(ACCESS_TOKEN_KEY, profileId) }
        runCatching { deleteKeychainValue(REFRESH_TOKEN_KEY, profileId) }
        runCatching { deleteKeychainValue(CODE_VERIFIER_KEY, profileId) }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun loadKeychainValue(key: String): String? = withKeychainQuery(key) { query ->
        CFDictionarySetValue(query, kSecReturnData, kCFBooleanTrue)
        CFDictionarySetValue(query, kSecMatchLimit, kSecMatchLimitOne)
        memScoped {
            val result = alloc<CFTypeRefVar>()
            val status = SecItemCopyMatching(query, result.ptr)
            if (status == errSecItemNotFound) return@memScoped null
            // Any other status is a read failure (for example a locked Keychain), not "no token".
            check(status == errSecSuccess) { "Unable to read Simkl credential (OSStatus $status)" }
            val data: CFDataRef = result.value?.reinterpret() ?: return@memScoped null
            try {
                val length = CFDataGetLength(data).toInt()
                val bytes = CFDataGetBytePtr(data) ?: return@memScoped null
                ByteArray(length) { index -> bytes[index].toByte() }.decodeToString()
            } finally {
                CFRelease(data)
            }
        }
    }

    /** Throws when the Keychain write fails; the previously stored credential is left untouched. */
    @OptIn(ExperimentalForeignApi::class)
    private fun saveKeychainValue(key: String, value: String?) {
        if (value.isNullOrBlank()) {
            deleteKeychainValue(key)
            return
        }
        // Update in place and only add when missing, so a failed write never removes the stored credential.
        withKeychainQuery(key) { query ->
            val bytes = value.encodeToByteArray().toUByteArray()
            val data = CFDataCreate(null, bytes.refTo(0), bytes.size.toLong())
                ?: error("Unable to encode Simkl credential")
            val attributes = CFDictionaryCreateMutable(
                allocator = null,
                capacity = 0L,
                keyCallBacks = null,
                valueCallBacks = null,
            )
            try {
                if (attributes == null) error("Unable to create Keychain attributes")
                CFDictionarySetValue(attributes, kSecValueData, data)
                val update = SecItemUpdate(query, attributes)
                if (update == errSecItemNotFound) {
                    CFDictionarySetValue(query, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
                    CFDictionarySetValue(query, kSecValueData, data)
                    val added = SecItemAdd(query, null)
                    check(added == errSecSuccess) { "Unable to save Simkl credential (OSStatus $added)" }
                } else {
                    check(update == errSecSuccess) { "Unable to update Simkl credential (OSStatus $update)" }
                }
            } finally {
                attributes?.let { CFRelease(it) }
                CFRelease(data)
            }
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun deleteKeychainValue(key: String, profileId: Int? = null) {
        withKeychainQuery(key, profileId) { query ->
            val status = SecItemDelete(query)
            check(status == errSecSuccess || status == errSecItemNotFound) {
                "Unable to clear Simkl credential (OSStatus $status)"
            }
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private inline fun <T> withKeychainQuery(
        key: String,
        profileId: Int? = null,
        block: (CFMutableDictionaryRef) -> T,
    ): T {
        val service = CFStringCreateWithCString(null, KEYCHAIN_SERVICE, kCFStringEncodingUTF8)
            ?: error("Unable to encode Keychain service")
        val account = CFStringCreateWithCString(
            null,
            profileId?.let { id -> ProfileScopedKey.of(key, id) } ?: ProfileScopedKey.of(key),
            kCFStringEncodingUTF8,
        ) ?: error("Unable to encode Keychain account")
        val query = CFDictionaryCreateMutable(
            allocator = null,
            capacity = 0L,
            keyCallBacks = null,
            valueCallBacks = null,
        ) ?: error("Unable to create Keychain query")
        try {
            CFDictionarySetValue(query, kSecClass, kSecClassGenericPassword)
            CFDictionarySetValue(query, kSecAttrService, service)
            CFDictionarySetValue(query, kSecAttrAccount, account)
            return block(query)
        } finally {
            CFRelease(query)
            CFRelease(account)
            CFRelease(service)
        }
    }
}
