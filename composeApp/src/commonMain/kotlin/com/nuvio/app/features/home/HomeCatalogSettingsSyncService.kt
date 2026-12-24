package com.nuvio.app.features.home

import co.touchlab.kermit.Logger
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.sync.HOME_CATALOG_SHARED_SYNC_PLATFORM
import com.nuvio.app.core.sync.SYNC_DIRTY_HOME_CATALOG
import com.nuvio.app.core.sync.SyncDirtyStorage
import com.nuvio.app.core.sync.putSyncOriginClientId
import com.nuvio.app.features.profiles.ProfileRepository
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

@Serializable
data class SyncCatalogItem(
    @SerialName("addon_id") val addonId: String,
    val type: String,
    @SerialName("catalog_id") val catalogId: String,
    val enabled: Boolean = true,
    val order: Int = 0,
    @SerialName("custom_title") val customTitle: String = "",
    @SerialName("is_collection") val isCollection: Boolean = false,
    @SerialName("collection_id") val collectionId: String = "",
    val key: String = "",
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class SyncHomeCatalogPayload(
    @SerialName("show_catalog_type") val showCatalogType: Boolean = true,
    @SerialName("hide_unreleased_content") val hideUnreleasedContent: Boolean = false,
    val items: List<SyncCatalogItem> = emptyList(),
    /**
     * Whether each addon catalog feeds the Home hero, by catalog key; every key false is an explicit empty
     * selection. Absent until the user has chosen, and in settings saved by older versions.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("mobile_hero_sources")
    val heroSources: Map<String, Boolean>? = null,
)

@Serializable
private data class SupabaseHomeCatalogSettingsBlob(
    @SerialName("profile_id") val profileId: Int = 1,
    @SerialName("settings_json") val settingsJson: JsonObject = buildJsonObject { },
)

private data class PullToken(
    val userId: String,
    val profileId: Int,
)

private data class CachedSharedSettings(
    val token: PullToken,
    val settingsJson: JsonObject,
)

internal fun mergeHomeCatalogSettingsJson(
    remoteJson: JsonObject?,
    localJson: JsonObject,
): JsonObject = buildJsonObject {
    remoteJson?.forEach { (key, value) -> put(key, value) }
    localJson.forEach { (key, value) -> put(key, value) }
}

object HomeCatalogSettingsSyncService {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = Logger.withTag("HomeCatalogSettingsSyncService")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private const val HIDE_UNRELEASED_CONTENT_KEY = "hide_unreleased_content"
    private const val SHOW_CATALOG_TYPE_KEY = "show_catalog_type"

    @Volatile
    var isSyncingFromRemote: Boolean = false

    private var pushJob: Job? = null

    @Volatile
    private var completedInitialPull: PullToken? = null

    @Volatile
    private var cachedSharedSettings: CachedSharedSettings? = null

    // Set when a local change was made before the first pull finished, so it is pushed after the pull instead of being overwritten.
    @Volatile
    private var pendingLocalChange: PullToken? = null

    suspend fun pullFromServer(profileId: Int) {
        runCatching {
            val pullToken = currentPullToken(profileId) ?: return
            val localPayload = HomeCatalogSettingsRepository.exportToSyncPayload()
            val remoteBlob = fetchRemoteBlob(profileId)
            cachedSharedSettings = CachedSharedSettings(
                token = pullToken,
                settingsJson = remoteBlob?.settingsJson ?: buildJsonObject { },
            )
            if (pendingLocalChange == pullToken || SyncDirtyStorage.isDirty(SYNC_DIRTY_HOME_CATALOG, profileId)) {
                // Edits that never reached the server win: push them, keep them if the push fails.
                pendingLocalChange = null
                log.i { "pullFromServer — local changes made before the first pull; pushing local over remote" }
                markInitialPullComplete(pullToken)
                pushToRemote(pullToken)
                return
            }
            val remotePayload = remoteBlob?.let { blob ->
                decodePayloadPreservingLocalDefaults(blob.settingsJson, localPayload)
            }

            if (remoteBlob == null) {
                log.i { "pullFromServer — no remote home catalog settings found; preserving local" }
                markInitialPullComplete(pullToken)
                return
            }

            if (remotePayload == null) {
                log.w { "pullFromServer — failed to parse remote home catalog settings" }
                markInitialPullComplete(pullToken)
                return
            }

            if (remotePayload.items.isEmpty()) {
                log.i { "pullFromServer — remote has empty items, preserving local catalog order" }
                applyRemotePayload(remotePayload)
                markInitialPullComplete(pullToken)
                return
            }

            applyRemotePayload(remotePayload)
            log.i { "pullFromServer — applied ${remotePayload.items.size} items from remote" }
            markInitialPullComplete(pullToken)
            if (remotePayload.heroSources == null && HomeCatalogSettingsRepository.exportToSyncPayload().heroSources != null) {
                // A hero selection made before it was synced is saved to the account once.
                pushToRemote(pullToken)
            }
        }.onFailure { e ->
            isSyncingFromRemote = false
            log.e(e) { "pullFromServer — FAILED" }
        }
    }

    fun triggerPush() {
        val requestedToken = currentPullToken()
        // Remembered on disk until a push succeeds, so a later pull cannot replace this edit.
        if (requestedToken != null) {
            SyncDirtyStorage.setDirty(SYNC_DIRTY_HOME_CATALOG, requestedToken.profileId, true)
        }
        if (requestedToken == null || !hasCompletedInitialPull(requestedToken)) {
            log.d { "triggerPush — deferred until initial home catalog pull completes" }
            if (requestedToken != null) pendingLocalChange = requestedToken
            return
        }
        pushJob?.cancel()
        pushJob = scope.launch {
            delay(500)
            if (isSyncingFromRemote) return@launch
            if (currentPullToken() != requestedToken) return@launch
            pushToRemote(requestedToken)
        }
    }

    /** Pushes an edit that is still waiting for its debounced push, before the account's local data is wiped. */
    internal suspend fun flushPendingPush() {
        val token = currentPullToken() ?: return
        if (!hasCompletedInitialPull(token)) return
        if (!SyncDirtyStorage.isDirty(SYNC_DIRTY_HOME_CATALOG, token.profileId)) return
        pushJob?.cancel()
        pushToRemote(token)
    }

    private suspend fun pushToRemote(token: PullToken) {
        runCatching {
            val payload = HomeCatalogSettingsRepository.exportToSyncPayload()
            val jsonElement = mergedSharedPayloadJson(token, payload)

            val params = buildJsonObject {
                put("p_profile_id", token.profileId)
                put("p_platform", HOME_CATALOG_SHARED_SYNC_PLATFORM)
                put("p_settings_json", jsonElement)
                putSyncOriginClientId()
            }
            SupabaseProvider.client.postgrest.rpc("sync_push_home_catalog_settings", params)
            cachedSharedSettings = CachedSharedSettings(token = token, settingsJson = jsonElement)
            // An edit made while the push ran keeps the marker so it is pushed next.
            if (HomeCatalogSettingsRepository.exportToSyncPayload() == payload) {
                SyncDirtyStorage.setDirty(SYNC_DIRTY_HOME_CATALOG, token.profileId, false)
            }
            log.d { "pushToRemote — success" }
        }.onFailure { e ->
            log.e(e) { "pushToRemote — FAILED" }
        }
    }

    private fun currentPullToken(profileId: Int = ProfileRepository.activeProfileId): PullToken? {
        val authState = AuthRepository.state.value
        if (authState !is AuthState.Authenticated || authState.isAnonymous) return null
        return PullToken(
            userId = authState.userId,
            profileId = profileId,
        )
    }

    private fun hasCompletedInitialPull(token: PullToken): Boolean =
        completedInitialPull == token

    private fun markInitialPullComplete(token: PullToken) {
        completedInitialPull = token
    }

    private fun applyRemotePayload(
        payload: SyncHomeCatalogPayload,
    ) {
        isSyncingFromRemote = true
        try {
            HomeCatalogSettingsRepository.applyFromRemote(payload)
        } finally {
            isSyncingFromRemote = false
        }
    }

    private suspend fun fetchRemoteBlob(
        profileId: Int,
    ): SupabaseHomeCatalogSettingsBlob? {
        val params = buildJsonObject {
            put("p_profile_id", profileId)
            put("p_platform", HOME_CATALOG_SHARED_SYNC_PLATFORM)
        }
        val result = SupabaseProvider.client.postgrest.rpc("sync_pull_home_catalog_settings", params)
        return result.decodeList<SupabaseHomeCatalogSettingsBlob>().firstOrNull()
    }

    private fun decodePayloadPreservingLocalDefaults(
        settingsJson: JsonObject,
        localPayload: SyncHomeCatalogPayload,
    ): SyncHomeCatalogPayload? = runCatching {
        val decoded = json.decodeFromJsonElement(SyncHomeCatalogPayload.serializer(), settingsJson)
        decoded.copy(
            showCatalogType = if (settingsJson.containsKey(SHOW_CATALOG_TYPE_KEY)) {
                decoded.showCatalogType
            } else {
                localPayload.showCatalogType
            },
            hideUnreleasedContent = if (settingsJson.containsKey(HIDE_UNRELEASED_CONTENT_KEY)) {
                decoded.hideUnreleasedContent
            } else {
                localPayload.hideUnreleasedContent
            },
        )
    }.getOrNull()

    private fun mergedSharedPayloadJson(
        token: PullToken,
        payload: SyncHomeCatalogPayload,
    ): JsonObject {
        val localJson = json.encodeToJsonElement(SyncHomeCatalogPayload.serializer(), payload).jsonObject
        val remoteJson = cachedSharedSettings
            ?.takeIf { cached -> cached.token == token }
            ?.settingsJson
        return mergeHomeCatalogSettingsJson(remoteJson = remoteJson, localJson = localJson)
    }
}
