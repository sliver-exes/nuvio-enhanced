package com.nuvio.app.features.downloads

import com.nuvio.app.core.storage.ProfileScopedKey
import platform.Foundation.NSUserDefaults
import com.nuvio.app.features.profiles.MAX_PROFILES

internal actual object DownloadsStorage {
    private const val payloadKey = "downloads_payload"
    private const val corruptPayloadKey = "downloads_payload_corrupt"
    private const val offlineMetadataKey = "downloads_offline_metadata"
    private const val downloadLocationUriKey = "download_location_uri"

    actual fun loadPayload(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(payloadKey))

    actual fun savePayload(payload: String) {
        NSUserDefaults.standardUserDefaults.setObject(payload, forKey = ProfileScopedKey.of(payloadKey))
    }

    actual fun loadPayload(profileId: Int): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(payloadKey, profileId))

    actual fun savePayload(profileId: Int, payload: String) {
        NSUserDefaults.standardUserDefaults.setObject(payload, forKey = ProfileScopedKey.of(payloadKey, profileId))
    }

    actual fun backupUnreadablePayload(profileId: Int, payload: String) {
        val defaults = NSUserDefaults.standardUserDefaults
        val key = ProfileScopedKey.of(corruptPayloadKey, profileId)
        if (defaults.stringForKey(key) != null) return
        defaults.setObject(payload, forKey = key)
    }

    actual fun loadOfflineMetadataPayload(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(offlineMetadataKey))

    actual fun saveOfflineMetadataPayload(payload: String) {
        NSUserDefaults.standardUserDefaults.setObject(payload, forKey = ProfileScopedKey.of(offlineMetadataKey))
    }

    actual fun getDownloadLocationUri(): String? {
        val defaults = NSUserDefaults.standardUserDefaults
        defaults.stringForKey(downloadLocationUriKey)?.let { return it }
        // One-time move from the old per-profile keys: the active profile's value wins,
        // then the first profile that had one. The old keys are removed so a later
        // "reset to default" is not undone by a stale copy.
        val legacyKeys = (listOf(ProfileScopedKey.of(downloadLocationUriKey)) +
            (1..MAX_PROFILES).map { ProfileScopedKey.of(downloadLocationUriKey, it) }).distinct()
        val migrated = legacyKeys.firstNotNullOfOrNull { defaults.stringForKey(it) }
        if (migrated != null) defaults.setObject(migrated, forKey = downloadLocationUriKey)
        legacyKeys.forEach { defaults.removeObjectForKey(it) }
        return migrated
    }

    actual fun setDownloadLocationUri(uri: String?) {
        if (uri == null) {
            NSUserDefaults.standardUserDefaults.removeObjectForKey(downloadLocationUriKey)
        } else {
            NSUserDefaults.standardUserDefaults.setObject(uri, forKey = downloadLocationUriKey)
        }
    }

    actual fun clearUnfinishedDownloads() {
        val defaults = NSUserDefaults.standardUserDefaults
        (1..MAX_PROFILES).forEach { profileId ->
            val key = ProfileScopedKey.of(payloadKey, profileId)
            val payload = defaults.stringForKey(key) ?: return@forEach
            val checked = DownloadsCodec.decodeChecked(payload)
            if (checked.droppedItems > 0) backupUnreadablePayload(profileId, payload)
            val items = checked.payload.items
            items.filter { it.status != DownloadStatus.Completed }
                .forEach { DownloadsPlatformDownloader.removePartialFile(it.fileName) }
            defaults.setObject(
                DownloadsCodec.encodePayload(items.filter { it.status == DownloadStatus.Completed }),
                forKey = key,
            )
        }
    }
}
