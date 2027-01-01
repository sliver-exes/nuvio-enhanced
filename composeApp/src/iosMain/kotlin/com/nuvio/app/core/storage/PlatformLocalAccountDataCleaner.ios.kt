@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.nuvio.app.core.storage

import platform.Foundation.NSUserDefaults
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import com.nuvio.app.features.debrid.DebridSettingsStorage
import com.nuvio.app.features.profiles.MAX_PROFILES
import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.features.p2p.P2pSettingsStorage
import com.nuvio.app.features.player.PlayerSettingsStorage

internal actual object PlatformLocalAccountDataCleaner {
    private val plainKeys = listOf(
        "profile_payload",
        "avatar_catalog_payload",
        "anonymous_user_id",
        "member_access_payload",
        "omdb_api_key",
        "omdb_episode_ratings_cache",
        "tmdb_imdb_id_cache",
    )
    private val profilePinCachePrefixes = listOf("profile_pin_cache_")
    private val profileIndexedPrefixes = listOf(
        "synced_manifest_urls_",
        "sync_dirty_collections_",
        "sync_dirty_addons_",
        "sync_dirty_settings_",
        "sync_dirty_home_catalog_",
        "installed_manifest_urls_",
        "installed_manifest_enabled_states_",
        "pending_addon_edits_",
        "plugins_state_",
        "library_payload_",
        "watched_payload_",
        "watch_progress_payload_",
    )
    private val profileScopedBaseKeys = listOf(
        "episode_shuffle",
        "catalog_settings_payload",
        "discover_catalog_key",
        "continue_watching_preferences_payload",
        "poster_card_style_payload",
        "episode_release_notifications_payload",
        "episode_release_notification_scheduled_ids",
        "calendar_payload",
        "calendar_view_mode",
        "selected_theme",
        "amoled_enabled",
        "show_loading_overlay",
        "preferred_audio_language",
        "secondary_preferred_audio_language",
        "preferred_subtitle_language",
        "secondary_preferred_subtitle_language",
        "subtitle_text_color",
        "subtitle_outline_enabled",
        "subtitle_font_size_sp",
        "subtitle_bottom_offset",
        "stream_reuse_last_link_enabled",
        "stream_reuse_last_link_cache_hours",
        "stream_badge_rules",
        "show_file_size_badges",
        "stream_badge_placement",
        "debrid_stream_badge_rules",
        "debrid_enabled",
        "debrid_cloud_library_enabled",
        "debrid_preferred_resolver_provider_id",
        "debrid_torbox_api_key",
        "debrid_real_debrid_api_key",
        "debrid_premiumize_api_key",
        "debrid_instant_playback_preparation_limit",
        "debrid_stream_max_results",
        "debrid_stream_sort_mode",
        "debrid_stream_minimum_quality",
        "debrid_stream_dolby_vision_filter",
        "debrid_stream_hdr_filter",
        "debrid_stream_codec_filter",
        "debrid_stream_preferences",
        "debrid_stream_name_template",
        "debrid_stream_description_template",
        "debrid_pending_device_authorization_torbox",
        "debrid_pending_device_authorization_realdebrid",
        "debrid_pending_device_authorization_premiumize",
        "introdb_api_key",
        "p2p_enabled",
        "enable_upload",
        "hide_torrent_stats",
        "mdblist_enabled",
        "mdblist_api_key",
        "mdblist_use_imdb",
        "mdblist_use_tmdb",
        "mdblist_use_tomatoes",
        "mdblist_use_metacritic",
        "mdblist_use_trakt",
        "mdblist_use_letterboxd",
        "mdblist_use_audience",
        "mdblist_use_mal",
        "trakt_auth_payload",
        "simkl_auth_metadata",
        "simkl_sync_snapshot",
        "trakt_library_payload",
        "trakt_settings_payload",
        "library_display_settings_payload",
        "library_release_schedule_payload",
        "pending_watch_progress_source",
        "collection_mobile_settings_payload",
        "collections_payload",
        "tmdb_enabled",
        "tmdb_api_key",
        "tmdb_language",
        "tmdb_title_language",
        "tmdb_use_trailers",
        "tmdb_use_artwork",
        "tmdb_use_basic_info",
        "tmdb_use_details",
        "tmdb_use_credits",
        "tmdb_use_productions",
        "tmdb_use_networks",
        "tmdb_use_episodes",
        "tmdb_use_episode_ratings",
        "tmdb_use_season_posters",
        "tmdb_use_more_like_this",
        "tmdb_use_collections",
        "user_ratings_disabled_providers",
        "user_ratings_in_app_enabled",
        "animeskip_client_id",
        "custom_poster_url_pattern",
        "custom_poster_enabled_screens",
        "card_depth_style_payload",
        "search_history_payload",
        "recent_searches_enabled",
    )

    // Player and torrent settings hold ~140 profile-scoped keys; Android clears whole files, so use the storage's own lists.
    private val playerKeyBases get() = PlayerSettingsStorage.profileScopedKeyBases
    private val p2pKeyBases get() = P2pSettingsStorage.profileScopedKeyBases

    actual fun wipe() {
        val defaults = NSUserDefaults.standardUserDefaults

        com.nuvio.app.features.downloads.DownloadsStorage.clearUnfinishedDownloads()

        plainKeys.forEach(defaults::removeObjectForKey)
        val scopedBaseKeys = profileScopedBaseKeys + DebridSettingsStorage.baseKeys()
        defaults.removeObjectForKey(PlayerSettingsStorage.pendingExternalPlaybackStorageKey)

        (1..MAX_PROFILES).forEach { profileId ->
            profileIndexedPrefixes.forEach { prefix ->
                defaults.removeObjectForKey("$prefix$profileId")
            }
            profilePinCachePrefixes.forEach { prefix ->
                defaults.removeObjectForKey("$prefix$profileId")
            }
            (scopedBaseKeys + playerKeyBases + p2pKeyBases).forEach { baseKey ->
                defaults.removeObjectForKey(ProfileScopedKey.of(baseKey, profileId))
            }
        }

        for (key in defaults.dictionaryRepresentation().keys) {
            val keyString = key as? String ?: continue
            if (
                keyString.startsWith("stream_link_") ||
                keyString.startsWith("cw_enrichment_cache_")
            ) {
                defaults.removeObjectForKey(keyString)
            }
        }

        val scraperCodePath = "${NSHomeDirectory()}/Library/Application Support/nuvio_plugin_scrapers"
        if (NSFileManager.defaultManager.fileExistsAtPath(scraperCodePath)) {
            NSFileManager.defaultManager.removeItemAtPath(scraperCodePath, null)
        }
        val membershipPath = "${NSHomeDirectory()}/Library/Application Support/NuvioMembership"
        if (NSFileManager.defaultManager.fileExistsAtPath(membershipPath)) {
            NSFileManager.defaultManager.removeItemAtPath(membershipPath, null)
        }
        AppFileCache.clear()
    }
}
