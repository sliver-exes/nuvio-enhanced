package com.nuvio.app.features.trakt

import com.nuvio.app.core.storage.ProfileScopedKey
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.refTo
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.value
import platform.CoreFoundation.*
import platform.Foundation.NSUserDefaults
import platform.Security.*

@OptIn(ExperimentalForeignApi::class)
internal actual object TraktAuthStorage {
    private const val payloadKey = "trakt_auth_payload"

    /**
     * Returns null only when nothing is stored. A Keychain failure (for example a read while the
     * device is locked) throws, so the caller can tell "signed out" from "unreadable".
     */
    actual fun loadPayload(profileId: Int): String? {
        val account = ProfileScopedKey.of(payloadKey, profileId)
        val stored = keychainRead(account)
        if (stored != null) return stored
        // Older builds kept the JSON in NSUserDefaults; move it into the Keychain on first read.
        val legacy = NSUserDefaults.standardUserDefaults.stringForKey(account) ?: return null
        if (runCatching { keychainWrite(account, legacy) }.isSuccess) {
            NSUserDefaults.standardUserDefaults.removeObjectForKey(account)
        }
        return legacy
    }

    /** Throws when the Keychain write fails; the previous stored value is left untouched. */
    actual fun savePayload(profileId: Int, payload: String) {
        val account = ProfileScopedKey.of(payloadKey, profileId)
        keychainWrite(account, payload)
        NSUserDefaults.standardUserDefaults.removeObjectForKey(account)
    }

    actual fun removeProfile(profileId: Int) {
        val account = ProfileScopedKey.of(payloadKey, profileId)
        runCatching { withQuery(account) { SecItemDelete(it) } }
        NSUserDefaults.standardUserDefaults.removeObjectForKey(account)
    }

    private fun keychainRead(account: String): String? = withQuery(account) { query ->
        CFDictionarySetValue(query, kSecReturnData, kCFBooleanTrue)
        CFDictionarySetValue(query, kSecMatchLimit, kSecMatchLimitOne)
        memScoped {
            val result = alloc<CFTypeRefVar>()
            val status = SecItemCopyMatching(query, result.ptr)
            if (status == errSecItemNotFound) return@memScoped null
            check(status == errSecSuccess) { "Unable to read protected credentials (OSStatus $status)" }
            val data: CFDataRef = result.value?.reinterpret() ?: return@memScoped null
            try {
                val bytes = CFDataGetBytePtr(data) ?: return@memScoped null
                ByteArray(CFDataGetLength(data).toInt()) { bytes[it].toByte() }.decodeToString()
            } finally {
                CFRelease(data)
            }
        }
    }

    private fun keychainWrite(account: String, value: String) = withQuery(account) { query ->
        val bytes = value.encodeToByteArray().toUByteArray()
        require(bytes.isNotEmpty())
        val data = CFDataCreate(null, bytes.refTo(0), bytes.size.toLong())
            ?: error("Unable to encode protected credentials")
        val attributes = dictionary()
        try {
            CFDictionarySetValue(attributes, kSecValueData, data)
            val update = SecItemUpdate(query, attributes)
            if (update == errSecItemNotFound) {
                CFDictionarySetValue(query, kSecValueData, data)
                CFDictionarySetValue(query, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
                val added = SecItemAdd(query, null)
                check(added == errSecSuccess) { "Unable to save protected credentials (OSStatus $added)" }
            } else {
                check(update == errSecSuccess) { "Unable to update protected credentials (OSStatus $update)" }
            }
        } finally {
            CFRelease(attributes)
            CFRelease(data)
        }
    }

    private fun dictionary(): CFMutableDictionaryRef =
        CFDictionaryCreateMutable(null, 0L, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
            ?: error("Unable to create credential query")

    private inline fun <T> withQuery(account: String, block: (CFMutableDictionaryRef) -> T): T {
        val service = CFStringCreateWithCString(null, "com.nuvio.media.trakt", kCFStringEncodingUTF8)
            ?: error("Unable to encode credential service")
        val accountRef = CFStringCreateWithCString(null, account, kCFStringEncodingUTF8)
            ?: error("Unable to encode credential account")
        val query = dictionary()
        try {
            CFDictionarySetValue(query, kSecClass, kSecClassGenericPassword)
            CFDictionarySetValue(query, kSecAttrService, service)
            CFDictionarySetValue(query, kSecAttrAccount, accountRef)
            return block(query)
        } finally {
            CFRelease(query)
            CFRelease(accountRef)
            CFRelease(service)
        }
    }
}
