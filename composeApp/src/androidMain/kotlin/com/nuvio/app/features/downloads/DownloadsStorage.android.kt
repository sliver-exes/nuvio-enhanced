package com.nuvio.app.features.downloads

import android.content.Context
import android.content.SharedPreferences
import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.features.profiles.MAX_PROFILES

internal actual object DownloadsStorage {
    private const val preferencesName = "nuvio_downloads"
    private const val payloadKey = "downloads_payload"
    private const val corruptPayloadKey = "downloads_payload_corrupt"
    private const val offlineMetadataKey = "downloads_offline_metadata"
    private const val downloadLocationUriKey = "download_location_uri"

    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    actual fun loadPayload(): String? =
        preferences?.getString(ProfileScopedKey.of(payloadKey), null)

    actual fun savePayload(payload: String) {
        preferences
            ?.edit()
            ?.putString(ProfileScopedKey.of(payloadKey), payload)
            ?.apply()
    }

    actual fun loadPayload(profileId: Int): String? =
        preferences?.getString(ProfileScopedKey.of(payloadKey, profileId), null)

    actual fun savePayload(profileId: Int, payload: String) {
        preferences
            ?.edit()
            ?.putString(ProfileScopedKey.of(payloadKey, profileId), payload)
            ?.apply()
    }

    actual fun backupUnreadablePayload(profileId: Int, payload: String) {
        val prefs = preferences ?: return
        val key = ProfileScopedKey.of(corruptPayloadKey, profileId)
        if (prefs.contains(key)) return
        prefs.edit().putString(key, payload).apply()
    }

    actual fun loadOfflineMetadataPayload(): String? =
        preferences?.getString(ProfileScopedKey.of(offlineMetadataKey), null)

    actual fun saveOfflineMetadataPayload(payload: String) {
        preferences?.edit()?.putString(ProfileScopedKey.of(offlineMetadataKey), payload)?.apply()
    }

    actual fun getDownloadLocationUri(): String? {
        val prefs = preferences ?: return null
        prefs.getString(downloadLocationUriKey, null)?.let { return it }
        // One-time move from the old per-profile keys: the active profile's value wins,
        // then the first profile that had one. The old keys are removed so a later
        // "reset to default" is not undone by a stale copy.
        val legacyKeys = (listOf(ProfileScopedKey.of(downloadLocationUriKey)) +
            (1..MAX_PROFILES).map { ProfileScopedKey.of(downloadLocationUriKey, it) }).distinct()
        val migrated = legacyKeys.firstNotNullOfOrNull { prefs.getString(it, null) }
        prefs.edit().run {
            if (migrated != null) putString(downloadLocationUriKey, migrated)
            legacyKeys.forEach { remove(it) }
            apply()
        }
        return migrated
    }

    actual fun setDownloadLocationUri(uri: String?) {
        preferences
            ?.edit()
            ?.run {
                if (uri == null) {
                    remove(downloadLocationUriKey)
                } else {
                    putString(downloadLocationUriKey, uri)
                }
            }
            ?.apply()
    }

    actual fun clearUnfinishedDownloads() {
        val prefs = preferences ?: return
        (1..MAX_PROFILES).forEach { profileId ->
            val key = ProfileScopedKey.of(payloadKey, profileId)
            val payload = prefs.getString(key, null) ?: return@forEach
            val checked = DownloadsCodec.decodeChecked(payload)
            if (checked.droppedItems > 0) backupUnreadablePayload(profileId, payload)
            val items = checked.payload.items
            val unfinished = items.filter { it.status != DownloadStatus.Completed }
            unfinished.forEach { DownloadsPlatformDownloader.removePartialFile(it.fileName) }
            prefs.edit().putString(
                key,
                DownloadsCodec.encodePayload(items.filter { it.status == DownloadStatus.Completed }),
            ).apply()
        }
    }
}
