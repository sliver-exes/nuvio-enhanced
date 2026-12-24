package com.nuvio.app.features.livetv

import com.nuvio.app.core.storage.ProfileScopedKey
import platform.Foundation.NSUserDefaults

actual object LiveTvStorage {
    private const val playlistUrlKey = "playlist_url"
    private const val playlistsBlobKey = "playlists_blob"
    private const val favoriteChannelIdsBlobKey = "favorite_channel_ids_blob"
    private const val lastWatchedChannelIdKey = "last_watched_channel_id"
    private const val recentChannelIdsBlobKey = "recent_channel_ids"
    private const val channelViewModeKey = "channel_view_mode"
    private const val navigationEnabledKey = "navigation_enabled"
    private const val stalkerSettingsKey = "stalker_settings"
    private const val xtreamSettingsKey = "xtream_settings"
    private const val epgSourcesBlobKey = "epg_sources_blob"
    private const val epgAutoDetectEnabledKey = "epg_auto_detect_enabled"
    private const val stalkerPasswordKey = "stalker_password"
    private const val xtreamPasswordKey = "xtream_password"

    actual fun loadPlaylistUrl(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(playlistUrlKey))

    actual fun savePlaylistUrl(url: String) {
        NSUserDefaults.standardUserDefaults.setObject(url, forKey = ProfileScopedKey.of(playlistUrlKey))
    }

    actual fun loadPlaylistsBlob(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(playlistsBlobKey))

    actual fun savePlaylistsBlob(blob: String) {
        NSUserDefaults.standardUserDefaults.setObject(blob, forKey = ProfileScopedKey.of(playlistsBlobKey))
    }

    actual fun loadFavoriteChannelIdsBlob(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(favoriteChannelIdsBlobKey))

    actual fun saveFavoriteChannelIdsBlob(blob: String) {
        NSUserDefaults.standardUserDefaults.setObject(blob, forKey = ProfileScopedKey.of(favoriteChannelIdsBlobKey))
    }

    actual fun loadLastWatchedChannelId(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(lastWatchedChannelIdKey))

    actual fun saveLastWatchedChannelId(channelId: String) {
        NSUserDefaults.standardUserDefaults.setObject(channelId, forKey = ProfileScopedKey.of(lastWatchedChannelIdKey))
    }

    actual fun loadRecentChannelIdsBlob(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(recentChannelIdsBlobKey))

    actual fun saveRecentChannelIdsBlob(blob: String) {
        NSUserDefaults.standardUserDefaults.setObject(blob, forKey = ProfileScopedKey.of(recentChannelIdsBlobKey))
    }

    actual fun loadChannelViewMode(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(channelViewModeKey))

    actual fun saveChannelViewMode(mode: String) {
        NSUserDefaults.standardUserDefaults.setObject(mode, forKey = ProfileScopedKey.of(channelViewModeKey))
    }

    actual fun loadNavigationEnabled(): Boolean? {
        val defaults = NSUserDefaults.standardUserDefaults
        val key = ProfileScopedKey.of(navigationEnabledKey)
        return if (defaults.objectForKey(key) == null) null else defaults.boolForKey(key)
    }

    actual fun saveNavigationEnabled(enabled: Boolean) {
        NSUserDefaults.standardUserDefaults.setBool(
            enabled,
            forKey = ProfileScopedKey.of(navigationEnabledKey),
        )
    }

    actual fun loadStalkerSettings(): LiveTvStalkerSettings {
        val parts = NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(stalkerSettingsKey))?.split('\u001F') ?: return LiveTvStalkerSettings()
        val plain = parts.getOrNull(3).orEmpty()
        val loaded = LiveTvCredentialVault.load(PlatformLiveTvSecrets, ProfileScopedKey.of(stalkerPasswordKey), plain)
        val settings = LiveTvStalkerSettings(parts.getOrNull(0).orEmpty(), parts.getOrNull(1).orEmpty(), parts.getOrNull(2).orEmpty(), loaded.password, parts.getOrNull(4) != "false")
        if (loaded.plainToKeep != plain) writeStalkerPlain(settings, loaded.plainToKeep)
        return settings
    }

    actual fun saveStalkerSettings(settings: LiveTvStalkerSettings) {
        val plain = LiveTvCredentialVault.save(PlatformLiveTvSecrets, ProfileScopedKey.of(stalkerPasswordKey), settings.password)
        writeStalkerPlain(settings, plain)
    }

    private fun writeStalkerPlain(settings: LiveTvStalkerSettings, plainPassword: String) {
        NSUserDefaults.standardUserDefaults.setObject(listOf(settings.portalUrl, settings.macAddress, settings.username, plainPassword, settings.isEnabled).joinToString("\u001F"), forKey = ProfileScopedKey.of(stalkerSettingsKey))
    }

    actual fun loadXtreamSettings(): LiveTvXtreamSettings {
        val parts = NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(xtreamSettingsKey))?.split('\u001F') ?: return LiveTvXtreamSettings()
        val plain = parts.getOrNull(2).orEmpty()
        val loaded = LiveTvCredentialVault.load(PlatformLiveTvSecrets, ProfileScopedKey.of(xtreamPasswordKey), plain)
        val settings = LiveTvXtreamSettings(parts.getOrNull(0).orEmpty(), parts.getOrNull(1).orEmpty(), loaded.password, parts.getOrNull(3) != "false")
        if (loaded.plainToKeep != plain) writeXtreamPlain(settings, loaded.plainToKeep)
        return settings
    }

    actual fun saveXtreamSettings(settings: LiveTvXtreamSettings) {
        val plain = LiveTvCredentialVault.save(PlatformLiveTvSecrets, ProfileScopedKey.of(xtreamPasswordKey), settings.password)
        writeXtreamPlain(settings, plain)
    }

    private fun writeXtreamPlain(settings: LiveTvXtreamSettings, plainPassword: String) {
        NSUserDefaults.standardUserDefaults.setObject(listOf(settings.serverUrl, settings.username, plainPassword, settings.isEnabled).joinToString("\u001F"), forKey = ProfileScopedKey.of(xtreamSettingsKey))
    }

    actual fun loadEpgSourcesBlob(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(epgSourcesBlobKey))

    actual fun saveEpgSourcesBlob(blob: String) {
        NSUserDefaults.standardUserDefaults.setObject(blob, forKey = ProfileScopedKey.of(epgSourcesBlobKey))
    }

    actual fun loadEpgAutoDetectEnabled(): Boolean? {
        val defaults = NSUserDefaults.standardUserDefaults
        val key = ProfileScopedKey.of(epgAutoDetectEnabledKey)
        return if (defaults.objectForKey(key) == null) null else defaults.boolForKey(key)
    }

    actual fun saveEpgAutoDetectEnabled(enabled: Boolean) {
        NSUserDefaults.standardUserDefaults.setBool(
            enabled,
            forKey = ProfileScopedKey.of(epgAutoDetectEnabledKey),
        )
    }
}
