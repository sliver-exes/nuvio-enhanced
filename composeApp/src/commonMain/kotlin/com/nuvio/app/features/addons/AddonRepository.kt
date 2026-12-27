package com.nuvio.app.features.addons

import com.nuvio.app.features.usenet.BuiltInUsenetOrder
import com.nuvio.app.features.usenet.UsenetRepository
import co.touchlab.kermit.Logger
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.sync.SYNC_DIRTY_ADDONS
import com.nuvio.app.core.sync.SyncDirtyStorage
import com.nuvio.app.core.sync.putSyncOriginClientId
import com.nuvio.app.features.profiles.ProfileRepository
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.postgrest.rpc
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import com.nuvio.app.core.memory.IdleCatchUp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

@Serializable
private data class AddonRow(
    val url: String,
    val name: String? = null,
    val enabled: Boolean = true,
    @SerialName("sort_order") val sortOrder: Int = 0,
)

@Serializable
private data class AddonPushItem(
    val url: String,
    val name: String = "",
    val enabled: Boolean = true,
    @SerialName("sort_order") val sortOrder: Int = 0,
)

private const val ADDON_PUSH_DEBOUNCE_MS = 500L

internal fun shouldPushAddonsToServer(authState: AuthState): Boolean =
    authState is AuthState.Authenticated && !authState.isAnonymous

/**
 * The server stores the manifest name for addons without a custom name, so a pulled name that
 * equals the manifest name is not a user choice; keeping it would freeze the old name once the
 * author renames the addon. Falls back to the local custom name when the server holds none.
 */
internal fun customAddonName(serverName: String?, localName: String?, manifestName: String?): String? =
    (serverName?.takeIf { it.isNotBlank() } ?: localName?.takeIf { it.isNotBlank() })
        ?.takeIf { it != manifestName }

/**
 * Three-way merge of the addon list: the server list wins on removals and ordering,
 * addons added only on this device ([local] minus [baseline], the last synced list) are kept.
 */
internal fun mergeAddonUrls(
    remote: List<String>,
    local: List<String>,
    baseline: List<String>,
    manifestIdOf: (String) -> String? = { null },
): List<String> {
    val known = remote.toSet() + baseline.toSet()
    val localOnly = local.filter { it !in known }.distinct()
    val merged = remote + localOnly
    // One addon per manifest id: it keeps the first position and takes the newest URL, which is
    // the one added on this device, else the last listed.
    val result = mutableListOf<String>()
    val slotById = mutableMapOf<String, Int>()
    for (url in merged) {
        val id = manifestIdOf(url)
        val slot = id?.let { slotById[it] }
        if (id == null) {
            result += url
        } else if (slot == null) {
            slotById[id] = result.size
            result += url
        } else if (url in localOnly || result[slot] !in localOnly) {
            result[slot] = url
        }
    }
    return result
}

/** Folds addons sharing a manifest id into the first one's slot, keeping its enabled state and name but the last URL and manifest. */
internal fun mergeDuplicateAddons(addons: List<ManagedAddon>): List<ManagedAddon> {
    val result = mutableListOf<ManagedAddon>()
    val slotById = mutableMapOf<String, Int>()
    for (addon in addons) {
        val id = addon.manifest?.id
        val slot = id?.let { slotById[it] }
        if (id == null) {
            result += addon
        } else if (slot == null) {
            slotById[id] = result.size
            result += addon
        } else {
            val first = result[slot]
            result[slot] = addon.copy(enabled = first.enabled, userSetName = first.userSetName ?: addon.userSetName)
        }
    }
    return result
}

object AddonRepository {
    private const val MANIFEST_ATTEMPT_TIMEOUT_MS = 20_000L
    private const val MANIFEST_MAX_ATTEMPTS = 3
    private const val MANIFEST_RETRY_BASE_DELAY_MS = 1_500L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = Logger.withTag("AddonRepository")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _uiState = MutableStateFlow(AddonsUiState())
    val uiState: StateFlow<AddonsUiState> = _uiState.asStateFlow()

    private var initialized = false
    private var pulledFromServer = false
    private var currentProfileId: Int = 1
    private val activeRefreshJobs = AddonRefreshJobs()
    private val pushJobsByProfile = mutableMapOf<Int, Job>()

    fun initialize() {
        val effectiveProfileId = resolveEffectiveProfileId(ProfileRepository.activeProfileId)
        if (initialized) return
        initialized = true
        currentProfileId = effectiveProfileId
        log.d { "initialize() — loading local addons for profile $currentProfileId" }

        val storedUrls = dedupeManifestUrls(AddonStorage.loadInstalledAddonUrls(currentProfileId))
        val enabledByUrl = loadLocalEnabledStates()
        log.d { "initialize() — local addon count: ${storedUrls.size}" }
        InAppLogger.info("Addons/Repository", "initialize profile=$currentProfileId localAddons=${storedUrls.size}")
        if (storedUrls.isEmpty()) return

        val existingByUrl = _uiState.value.addons.associateBy(ManagedAddon::manifestUrl)
        _uiState.value = AddonsUiState(
            addons = storedUrls.map { manifestUrl ->
                existingByUrl[manifestUrl].toPendingAddon(
                    manifestUrl = manifestUrl,
                    enabled = enabledByUrl[manifestUrl],
                )
            },
        )

        storedUrls.forEach { manifestUrl ->
            val existing = existingByUrl[manifestUrl]
            val addon = _uiState.value.addons.firstOrNull { it.manifestUrl == manifestUrl }
            if (addon?.enabled == true && (existing == null || (addon.manifest == null && !addon.isRefreshing))) {
                refreshAddon(manifestUrl)
            }
        }
    }

    fun onProfileChanged(profileId: Int) {
        val effectiveProfileId = resolveEffectiveProfileId(profileId)
        if (effectiveProfileId == currentProfileId && initialized) return
        InAppLogger.info(
            "Addons/Repository",
            "profile changed requested=$profileId effective=$effectiveProfileId previous=$currentProfileId",
        )
        activeRefreshJobs.cancelAll()
        currentProfileId = effectiveProfileId
        initialized = false
        pulledFromServer = false
        _uiState.value = AddonsUiState()
    }

    fun clearLocalState() {
        InAppLogger.info("Addons/Repository", "clear local in-memory state")
        activeRefreshJobs.cancelAll()
        pushJobsByProfile.values.forEach(Job::cancel)
        pushJobsByProfile.clear()
        currentProfileId = 1
        initialized = false
        pulledFromServer = false
        _uiState.value = AddonsUiState()
    }

    suspend fun pullFromServer(profileId: Int) {
        currentProfileId = resolveEffectiveProfileId(profileId)
        log.i { "pullFromServer() — profileId=$profileId, initialized=$initialized, pulledFromServer=$pulledFromServer" }
        InAppLogger.info("Addons/Repository", "pullFromServer profile=$currentProfileId initialized=$initialized pulled=$pulledFromServer")
        runCatching {
            if (SyncDirtyStorage.isDirty(SYNC_DIRTY_ADDONS, currentProfileId)) {
                // Local edits that never reached the server win: push them first and only pull
                // once that worked, otherwise the server list would undo removals and toggles.
                initialize()
                if (!pushPendingAddons(currentProfileId)) {
                    log.i { "pullFromServer() — unsynced local edits could not be pushed, keeping local addons" }
                    return@runCatching
                }
            }
            val rows = SupabaseProvider.client.postgrest
                .from("addons")
                .select {
                    filter { eq("profile_id", currentProfileId) }
                    order("sort_order", Order.ASCENDING)
                }
                .decodeList<AddonRow>()

            val rowsByUrl = linkedMapOf<String, AddonRow>()
            rows.forEach { row ->
                val manifestUrl = ensureManifestSuffix(row.url)
                if (!rowsByUrl.containsKey(manifestUrl)) {
                    rowsByUrl[manifestUrl] = row.copy(url = manifestUrl)
                }
            }

            val urls = rowsByUrl.keys.toList()
            log.i { "pullFromServer() — server returned ${rows.size} addons" }
            InAppLogger.info("Addons/Repository", "pullFromServer serverRows=${rows.size} uniqueUrls=${urls.size}")
            urls.forEachIndexed { i, u -> log.d { "  server[$i]: ${InAppLogger.redactUrl(u)}" } }

            // A non-empty synced baseline means this device already synced: an empty server then
            // means the addons were removed elsewhere, so only a never-synced device migrates up.
            if (urls.isEmpty() && !pulledFromServer && AddonStorage.loadSyncedAddonUrls(currentProfileId).isEmpty()) {
                val localUrls = dedupeManifestUrls(AddonStorage.loadInstalledAddonUrls(currentProfileId))
                log.i { "pullFromServer() — server empty, local has ${localUrls.size} addons" }
                if (localUrls.isNotEmpty()) {
                    log.i { "pullFromServer() — migrating local addons to server for profile $currentProfileId" }
                    initialize()
                    pulledFromServer = true
                    val enabledByUrl = loadLocalEnabledStates()
                    val addons = localUrls.mapIndexed { index, addonUrl ->
                        val manifestUrl = ensureManifestSuffix(addonUrl)
                        AddonPushItem(
                            url = manifestUrl,
                            name = _uiState.value.addons
                                .find { it.manifestUrl == manifestUrl }?.manifest?.name ?: "",
                            enabled = enabledByUrl[manifestUrl]
                                ?: _uiState.value.addons.find { it.manifestUrl == manifestUrl }?.enabled
                                ?: true,
                            sortOrder = index,
                        )
                    }
                    val params = buildJsonObject {
                        put("p_profile_id", currentProfileId)
                        put("p_addons", json.encodeToJsonElement(addons))
                        putSyncOriginClientId()
                    }
                    SupabaseProvider.client.postgrest.rpc("sync_push_addons", params)
                    AddonStorage.saveSyncedAddonUrls(currentProfileId, addons.map { it.url })
                    log.i { "pullFromServer() — migration push done (${addons.size} addons)" }
                    InAppLogger.info("Addons/Repository", "migrated local addons to server count=${addons.size}")
                    return
                }
            }

            val localUrls = dedupeManifestUrls(AddonStorage.loadInstalledAddonUrls(currentProfileId))
            val baseline = AddonStorage.loadSyncedAddonUrls(currentProfileId)
            val localEnabled = loadLocalEnabledStates()
            val existingByUrl = _uiState.value.addons.associateBy(ManagedAddon::manifestUrl)
            val mergedUrls = mergeAddonUrls(urls, localUrls, baseline) { existingByUrl[it]?.manifest?.id }
            _uiState.value = AddonsUiState(
                addons = mergedUrls.map { url ->
                    val row = rowsByUrl[url]
                    val existing = existingByUrl[url]
                    existing.toPendingAddon(
                        manifestUrl = url,
                        enabled = if (row != null) row.enabled else localEnabled[url],
                    ).copy(userSetName = customAddonName(row?.name, existing?.userSetName, existing?.manifest?.name))
                },
            )
            persist()
            mergedUrls.forEach { url ->
                val existing = existingByUrl[url]
                val addon = _uiState.value.addons.firstOrNull { it.manifestUrl == url }
                if (addon?.enabled == true && (existing == null || (addon.manifest == null && !addon.isRefreshing))) {
                    refreshAddon(url)
                }
            }
            if (mergedUrls != urls) {
                log.i { "pullFromServer() — ${mergedUrls.size - urls.size} local-only addons kept, pushing" }
                AddonStorage.saveSyncedAddonUrls(currentProfileId, urls)
                pushToServer()
            } else {
                AddonStorage.saveSyncedAddonUrls(currentProfileId, urls)
            }
            pulledFromServer = true
            initialized = true
            log.i { "pullFromServer() — applied ${mergedUrls.size} addons to state" }
            InAppLogger.info("Addons/Repository", "pullFromServer applied=${mergedUrls.size}")
        }.onFailure { e ->
            log.e(e) { "pullFromServer() — FAILED" }
            InAppLogger.error("Addons/Repository", "pullFromServer failed: ${InAppLogger.throwableSummary(e)}")
        }
    }

    /** Foreground pull: skipped while a local change is still waiting to be pushed. */
    suspend fun refreshFromServer(profileId: Int) {
        if (pushJobsByProfile[resolveEffectiveProfileId(profileId)]?.isActive == true) return
        pullFromServer(profileId)
    }

    suspend fun awaitManifestsLoaded() {
        if (_uiState.value.addons.isEmpty()) return
        uiState.first { state ->
            state.addons.isEmpty() ||
                state.addons.any { it.manifest != null } ||
                state.addons.none { it.isRefreshing }
        }
    }

    private val _pendingReplacement = MutableStateFlow<AddonManifest?>(null)
    /** A manifest whose id is already installed, waiting for the user to confirm replacing it. */
    val pendingReplacement: StateFlow<AddonManifest?> = _pendingReplacement.asStateFlow()

    fun requestReplacement(manifest: AddonManifest) {
        _pendingReplacement.value = manifest
    }

    fun dismissReplacement() {
        _pendingReplacement.value = null
    }

    private val _pendingDeepLinkInstall = MutableStateFlow<String?>(null)
    /** A manifest URL that arrived through an external link, waiting for the user to confirm installing it. */
    val pendingDeepLinkInstall: StateFlow<String?> = _pendingDeepLinkInstall.asStateFlow()

    fun requestDeepLinkInstall(manifestUrl: String) {
        _pendingDeepLinkInstall.value = manifestUrl
    }

    fun dismissDeepLinkInstall() {
        _pendingDeepLinkInstall.value = null
    }

    private val _pendingTrackingConsent = MutableStateFlow<AddonManifest?>(null)
    val pendingTrackingConsent: StateFlow<AddonManifest?> = _pendingTrackingConsent.asStateFlow()

    fun requestTrackingConsent(manifest: AddonManifest) {
        _pendingTrackingConsent.value = manifest
    }

    fun dismissTrackingConsent() {
        _pendingTrackingConsent.value = null
    }

    suspend fun installWithTrackingConsent(manifest: AddonManifest): AddAddonResult {
        _pendingTrackingConsent.value = null
        if (isUsingPrimaryAddonsFromSecondaryProfile()) {
            return AddAddonResult.Error(getString(Res.string.profile_primary_addons_required))
        }
        if (_uiState.value.addons.any { it.manifestUrl == manifest.transportUrl }) {
            return AddAddonResult.Error(getString(Res.string.addon_already_installed))
        }
        findInstalledByManifestId(manifest.id)?.let { return replaceAddon(manifest) }
        return installManifest(manifest.transportUrl, manifest)
    }

    suspend fun addAddon(rawUrl: String): AddAddonResult {
        if (isUsingPrimaryAddonsFromSecondaryProfile()) {
            InAppLogger.warn("Addons/Repository", "addAddon blocked because active profile uses primary addons")
            return AddAddonResult.Error(getString(Res.string.profile_primary_addons_required))
        }
        initialize()
        log.i { "addAddon() — rawUrl=${InAppLogger.redactUrl(rawUrl)}" }
        InAppLogger.info("Addons/Repository", "addAddon rawUrl=${InAppLogger.redactUrl(rawUrl)}")
        val manifestUrl = try {
            normalizeManifestUrl(rawUrl)
        } catch (error: IllegalArgumentException) {
            InAppLogger.warn(
                "Addons/Repository",
                "addAddon invalid url=${InAppLogger.redactUrl(rawUrl)} error=${error.message.orEmpty()}",
            )
            return AddAddonResult.Error(error.message ?: getString(Res.string.addon_invalid_url))
        }
        InAppLogger.debug("Addons/Repository", "addAddon normalized=${InAppLogger.redactUrl(manifestUrl)}")

        if (_uiState.value.addons.any { it.manifestUrl == manifestUrl }) {
            InAppLogger.warn("Addons/Repository", "addAddon duplicate url=${InAppLogger.redactUrl(manifestUrl)}")
            return AddAddonResult.Error(getString(Res.string.addon_already_installed))
        }

        val manifest = try {
            withContext(Dispatchers.Default) {
                InAppLogger.info("Addons/Manifest", "GET ${InAppLogger.redactUrl(manifestUrl)} reason=add")
                val payload = fetchAddonResponseText(manifestUrl)
                InAppLogger.info("Addons/Manifest", "GET ${InAppLogger.redactUrl(manifestUrl)} ok chars=${payload.length} reason=add")
                AddonManifestParser.parse(
                    manifestUrl = manifestUrl,
                    payload = payload,
                )
            }
        } catch (error: Throwable) {
            InAppLogger.error("Addons/Manifest", "GET ${InAppLogger.redactUrl(manifestUrl)} failed reason=add: ${InAppLogger.throwableSummary(error)}")
            return AddAddonResult.Error(error.message ?: getString(Res.string.addon_load_manifest_failed))
        }

        findInstalledByManifestId(manifest.id)?.let { existing ->
            return AddAddonResult.UpdateExisting(manifest, existing.manifestUrl)
        }
        if (manifest.isTrackingAddon) {
            return AddAddonResult.TrackingConsentRequired(manifest)
        }
        return installManifest(manifestUrl, manifest)
    }

    private fun findInstalledByManifestId(id: String): ManagedAddon? =
        _uiState.value.addons.firstOrNull { it.manifest?.id == id }

    /**
     * Swaps the installed addon with [manifest]'s id for this manifest in place: same position,
     * enabled state and custom name, new URL. Never adds a second entry.
     */
    suspend fun replaceAddon(manifest: AddonManifest): AddAddonResult {
        _pendingReplacement.value = null
        if (isUsingPrimaryAddonsFromSecondaryProfile()) {
            return AddAddonResult.Error(getString(Res.string.profile_primary_addons_required))
        }
        val existing = findInstalledByManifestId(manifest.id) ?: return installManifest(manifest.transportUrl, manifest)
        _uiState.update { current ->
            current.copy(
                addons = mergeDuplicateAddons(
                    current.addons.map { addon ->
                        if (addon.manifestUrl == existing.manifestUrl) {
                            addon.copy(
                                manifestUrl = manifest.transportUrl,
                                manifest = manifest,
                                isRefreshing = false,
                                errorMessage = null,
                            )
                        } else {
                            addon
                        }
                    },
                ),
            )
        }
        // Built-in Usenet's place is keyed by addon URL (device-local); follow the addon to its new URL.
        if (existing.manifestUrl != manifest.transportUrl) {
            UsenetRepository.sources().addonsAbove?.let { above ->
                val moved = BuiltInUsenetOrder.replaceUrl(above, existing.manifestUrl, manifest.transportUrl)
                if (moved != above) UsenetRepository.updateSources { it.copy(addonsAbove = moved) }
            }
        }
        persist()
        pushToServer()
        InAppLogger.info("Addons/Repository", "replaceAddon id=${manifest.id} url=${InAppLogger.redactUrl(manifest.transportUrl)}")
        return AddAddonResult.Success(manifest)
    }

    private fun installManifest(manifestUrl: String, manifest: AddonManifest): AddAddonResult {
        _uiState.update { current ->
            current.copy(
                addons = current.addons + ManagedAddon(
                    manifestUrl = manifestUrl,
                    manifest = manifest,
                    isRefreshing = false,
                    errorMessage = null,
                ),
            )
        }
        persist()
        pushToServer()
        InAppLogger.info("Addons/Repository", "addAddon success name=${manifest.name} url=${InAppLogger.redactUrl(manifestUrl)}")
        return AddAddonResult.Success(manifest)
    }

    fun removeAddon(manifestUrl: String) {
        if (isUsingPrimaryAddonsFromSecondaryProfile()) {
            InAppLogger.warn("Addons/Repository", "removeAddon blocked because active profile uses primary addons")
            return
        }
        initialize()
        log.i { "removeAddon() — ${InAppLogger.redactUrl(manifestUrl)}" }
        var changed = false
        _uiState.update { current ->
            val updatedAddons = current.addons.filterNot { it.manifestUrl == manifestUrl }
            changed = updatedAddons.size != current.addons.size
            if (changed) current.copy(addons = updatedAddons) else current
        }
        InAppLogger.info("Addons/Repository", "removeAddon removed=$changed url=${InAppLogger.redactUrl(manifestUrl)}")
        if (!changed) return
        persist()
        pushToServer()
    }

    fun moveAddon(fromIndex: Int, toIndex: Int): Boolean {
        if (isUsingPrimaryAddonsFromSecondaryProfile()) {
            InAppLogger.warn("Addons/Repository", "moveAddon blocked because active profile uses primary addons")
            return false
        }
        var movedUrl: String? = null
        var changed = false
        _uiState.update { current ->
            val addons = current.addons
            if (
                fromIndex !in addons.indices ||
                toIndex !in addons.indices ||
                fromIndex == toIndex
            ) {
                InAppLogger.debug(
                    "Addons/Repository",
                    "moveAddon ignored from=$fromIndex to=$toIndex count=${addons.size}",
                )
                return@update current
            }

            val reordered = addons.toMutableList()
            val movingAddon = reordered.removeAt(fromIndex)
            movedUrl = movingAddon.manifestUrl
            reordered.add(toIndex, movingAddon)
            changed = true
            current.copy(addons = reordered)
        }
        movedUrl?.let { url ->
            InAppLogger.info("Addons/Repository", "moveAddon from=$fromIndex to=$toIndex url=${InAppLogger.redactUrl(url)}")
        }
        if (!changed) return false
        persist()
        pushToServer()
        return true
    }

    fun setAddonEnabled(manifestUrl: String, enabled: Boolean) {
        if (isUsingPrimaryAddonsFromSecondaryProfile()) {
            InAppLogger.warn("Addons/Repository", "setAddonEnabled blocked because active profile uses primary addons")
            return
        }
        var changed = false
        var shouldRefresh = false
        _uiState.update { current ->
            current.copy(
                addons = current.addons.map { addon ->
                    if (addon.manifestUrl != manifestUrl || addon.enabled == enabled) {
                        addon
                    } else {
                        changed = true
                        shouldRefresh = enabled && addon.manifest == null && !addon.isRefreshing
                        addon.copy(enabled = enabled)
                    }
                },
            )
        }
        InAppLogger.info(
            "Addons/Repository",
            "setAddonEnabled enabled=$enabled changed=$changed shouldRefresh=$shouldRefresh url=${InAppLogger.redactUrl(manifestUrl)}",
        )
        if (!changed) return
        persist()
        pushToServer()
        if (shouldRefresh) {
            refreshAddon(manifestUrl)
        }
    }

    fun refreshAll() {
        val enabledAddons = _uiState.value.addons.filter { it.enabled }.distinctBy { it.manifestUrl }
        InAppLogger.info("Addons/Repository", "refreshAll enabledCount=${enabledAddons.size}")
        enabledAddons.forEach { addon ->
            refreshAddon(
                manifestUrl = addon.manifestUrl,
                forceRefresh = true,
            )
        }
    }

    /**
     * Re-runs the normal refresh for enabled addons that never produced a manifest or whose last
     * attempt failed. Called when the app returns to the foreground and when connectivity comes back.
     */
    private val staleCatchUp = IdleCatchUp(scope)

    fun refreshStale() = staleCatchUp.run(::refreshStaleNow)

    private fun refreshStaleNow() {
        val stale = _uiState.value.addons
            .filter { it.enabled && !it.isRefreshing && (it.manifest == null || it.errorMessage != null) }
            .distinctBy { it.manifestUrl }
        if (stale.isEmpty()) return
        InAppLogger.info("Addons/Repository", "refreshStale count=${stale.size}")
        stale.forEach { refreshAddon(manifestUrl = it.manifestUrl, forceRefresh = true) }
    }

    /**
     * A hung host must not pin the refresh job (and with it the addon) forever, so each attempt is
     * bounded and transient failures are retried with a short backoff.
     */
    private suspend fun fetchManifestWithRetry(manifestUrl: String, forceRefresh: Boolean): String {
        var attempt = 0
        while (true) {
            attempt++
            try {
                return withTimeout(MANIFEST_ATTEMPT_TIMEOUT_MS) {
                    fetchAddonResponseText(url = manifestUrl, forceRefresh = forceRefresh || attempt > 1)
                }
            } catch (error: Throwable) {
                // Rethrow when our own job was cancelled; a per-attempt timeout is also a
                // CancellationException but leaves the job active.
                currentCoroutineContext().ensureActive()
                if (attempt >= MANIFEST_MAX_ATTEMPTS) throw error
                InAppLogger.info(
                    "Addons/Manifest",
                    "attempt $attempt failed url=${InAppLogger.redactUrl(manifestUrl)}: ${InAppLogger.throwableSummary(error)}",
                )
                delay(MANIFEST_RETRY_BASE_DELAY_MS * (1L shl (attempt - 1)))
            }
        }
    }

    fun refreshAddon(
        manifestUrl: String,
        forceRefresh: Boolean = false,
    ) {
        val refreshJob = scope.launch(start = CoroutineStart.LAZY) {
            val context = currentCoroutineContext()
            val job = context.job
            markRefreshing(manifestUrl, job)
            val result = runCatching {
                InAppLogger.info("Addons/Manifest", "GET ${InAppLogger.redactUrl(manifestUrl)} reason=refresh")
                val payload = fetchManifestWithRetry(manifestUrl, forceRefresh)
                InAppLogger.info("Addons/Manifest", "GET ${InAppLogger.redactUrl(manifestUrl)} ok chars=${payload.length} reason=refresh")
                AddonManifestParser.parse(
                    manifestUrl = manifestUrl,
                    payload = payload,
                )
            }

            context.ensureActive()
            val countBefore = _uiState.value.addons.size
            _uiState.update { current ->
                if (!activeRefreshJobs.isCurrent(manifestUrl, job)) return@update current
                current.copy(
                    addons = mergeDuplicateAddons(current.addons.map { addon ->
                        if (addon.manifestUrl != manifestUrl) {
                            addon
                        } else {
                            result.fold(
                                onSuccess = { manifest ->
                                    InAppLogger.info("Addons/Manifest", "refresh success name=${manifest.name} url=${InAppLogger.redactUrl(manifestUrl)}")
                                    addon.copy(
                                        manifest = manifest,
                                        userSetName = addon.userSetName?.takeIf { it != manifest.name },
                                        isRefreshing = false,
                                        errorMessage = null,
                                    )
                                },
                                onFailure = { error ->
                                    InAppLogger.error("Addons/Manifest", "refresh failed url=${InAppLogger.redactUrl(manifestUrl)}: ${InAppLogger.throwableSummary(error)}")
                                    addon.copy(
                                        isRefreshing = false,
                                        errorMessage = error.message ?: getString(Res.string.addon_load_manifest_failed),
                                    )
                                },
                            )
                        }
                    }),
                )
            }
            val folded = _uiState.value.addons.size
            if (folded < countBefore) {
                persist()
                pushToServer()
            }
        }
        activeRefreshJobs.start(manifestUrl, refreshJob)
    }

    private fun buildPushItems(): List<AddonPushItem> =
        _uiState.value.addons
            .distinctBy { it.manifestUrl }
            .mapIndexed { index, addon ->
                AddonPushItem(
                    url = addon.manifestUrl,
                    name = addon.userSetName?.takeIf { it.isNotBlank() } ?: addon.manifest?.name ?: "",
                    enabled = addon.enabled,
                    sortOrder = index,
                )
            }

    private suspend fun sendAddonsToServer(profileId: Int, addons: List<AddonPushItem>) {
        val params = buildJsonObject {
            put("p_profile_id", profileId)
            put("p_addons", json.encodeToJsonElement(addons))
            putSyncOriginClientId()
        }
        SupabaseProvider.client.postgrest.rpc("sync_push_addons", params)
        AddonStorage.saveSyncedAddonUrls(profileId, addons.map { it.url })
    }

    /** Pushes the local list right now; true when it reached the server (or nothing needs pushing). */
    private suspend fun pushPendingAddons(profileId: Int): Boolean {
        if (isUsingPrimaryAddonsFromSecondaryProfile()) {
            SyncDirtyStorage.setDirty(SYNC_DIRTY_ADDONS, profileId, false)
            return true
        }
        if (!shouldPushAddonsToServer(AuthRepository.state.value)) return false
        pushJobsByProfile[profileId]?.cancel()
        return try {
            val items = buildPushItems()
            sendAddonsToServer(profileId, items)
            // An edit made while the push ran keeps the marker so its own push can clear it.
            if (currentProfileId == profileId && buildPushItems() == items) {
                SyncDirtyStorage.setDirty(SYNC_DIRTY_ADDONS, profileId, false)
            }
            true
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            log.e(error) { "pushPendingAddons() — FAILED" }
            InAppLogger.error("Addons/Repository", "pushPendingAddons failed: ${InAppLogger.throwableSummary(error)}")
            false
        }
    }

    private fun pushToServer() {
        if (isUsingPrimaryAddonsFromSecondaryProfile()) return
        if (!shouldPushAddonsToServer(AuthRepository.state.value)) {
            log.d { "pushToServer() — skipped: registered authenticated session required" }
            return
        }
        val profileId = currentProfileId
        val addons = buildPushItems()
        // Remembered on disk until the push succeeds, so a pull cannot revert this edit.
        SyncDirtyStorage.setDirty(SYNC_DIRTY_ADDONS, profileId, true)
        pushJobsByProfile[profileId]?.cancel()
        var pushJob: Job? = null
        pushJob = scope.launch {
            try {
                delay(ADDON_PUSH_DEBOUNCE_MS)
                if (!shouldPushAddonsToServer(AuthRepository.state.value)) {
                    log.d { "pushToServer() — cancelled: registered authenticated session no longer active" }
                    return@launch
                }
                log.d { "pushToServer() — profileId=$profileId, pushing ${addons.size} addons" }
                InAppLogger.debug("Addons/Repository", "pushToServer profile=$profileId count=${addons.size}")
                sendAddonsToServer(profileId, addons)
                if (pushJobsByProfile[profileId] === pushJob) {
                    SyncDirtyStorage.setDirty(SYNC_DIRTY_ADDONS, profileId, false)
                }
                log.d { "pushToServer() — success" }
                InAppLogger.info("Addons/Repository", "pushToServer success count=${addons.size}")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                log.e(error) { "pushToServer() — FAILED" }
                InAppLogger.error("Addons/Repository", "pushToServer failed: ${InAppLogger.throwableSummary(error)}")
            } finally {
                if (pushJobsByProfile[profileId] === pushJob) {
                    pushJobsByProfile.remove(profileId)
                }
            }
        }
        pushJobsByProfile[profileId] = pushJob
    }

    private fun markRefreshing(manifestUrl: String, job: Job) {
        _uiState.update { current ->
            if (!activeRefreshJobs.isCurrent(manifestUrl, job)) return@update current
            current.copy(
                addons = current.addons.map { addon ->
                    if (addon.manifestUrl == manifestUrl) {
                        addon.copy(
                            isRefreshing = true,
                            errorMessage = null,
                        )
                    } else {
                        addon
                    }
                },
            )
        }
    }

    private fun persist() {
        val addons = _uiState.value.addons
        AddonStorage.saveInstalledAddonUrls(
            currentProfileId,
            dedupeManifestUrls(addons.map { it.manifestUrl }),
        )
        AddonStorage.saveAddonEnabledStates(
            currentProfileId,
            addons.associate { it.manifestUrl to it.enabled },
        )
    }

    private fun loadLocalEnabledStates(): Map<String, Boolean> =
        AddonStorage.loadAddonEnabledStates(currentProfileId)
            .mapKeys { (url, _) -> ensureManifestSuffix(url) }

    private fun resolveEffectiveProfileId(profileId: Int): Int {
        val active = ProfileRepository.state.value.activeProfile
        return if (active != null && active.profileIndex != 1 && active.usesPrimaryAddons) 1 else profileId
    }

    private fun isUsingPrimaryAddonsFromSecondaryProfile(): Boolean {
        val active = ProfileRepository.state.value.activeProfile
        return active != null && active.profileIndex != 1 && active.usesPrimaryAddons
    }
}

internal class AddonRefreshJobs {
    private val active = MutableStateFlow<Map<String, Job>>(emptyMap())

    fun start(manifestUrl: String, job: Job) {
        val previous = active.getAndUpdate { jobs ->
            if (manifestUrl in jobs) jobs else jobs + (manifestUrl to job)
        }
        if (manifestUrl in previous) {
            job.cancel()
            return
        }

        job.invokeOnCompletion {
            active.update { jobs -> if (jobs[manifestUrl] === job) jobs - manifestUrl else jobs }
        }
        job.start()
    }

    fun isCurrent(manifestUrl: String, job: Job): Boolean = active.value[manifestUrl] === job

    fun cancelAll() {
        val previous = active.getAndUpdate { emptyMap() }
        previous.values.forEach(Job::cancel)
    }
}

private fun ManagedAddon?.toPendingAddon(
    manifestUrl: String,
    userSetName: String? = null,
    enabled: Boolean? = null,
): ManagedAddon =
    when {
        this == null -> ManagedAddon(
            manifestUrl = manifestUrl,
            isRefreshing = enabled ?: true,
            userSetName = userSetName,
            enabled = enabled ?: true,
        )
        manifest != null -> copy(
            manifestUrl = manifestUrl,
            isRefreshing = false,
            userSetName = userSetName ?: this.userSetName,
            enabled = enabled ?: this.enabled,
        )
        isRefreshing -> copy(
            manifestUrl = manifestUrl,
            userSetName = userSetName ?: this.userSetName,
            enabled = enabled ?: this.enabled,
        )
        else -> copy(
            manifestUrl = manifestUrl,
            isRefreshing = enabled ?: this.enabled,
            errorMessage = null,
            userSetName = userSetName ?: this.userSetName,
            enabled = enabled ?: this.enabled,
        )
    }

private fun dedupeManifestUrls(urls: List<String>): List<String> =
    urls.map(::ensureManifestSuffix).distinct()

private fun ensureManifestSuffix(url: String): String {
    val path = url.substringBefore("?").trimEnd('/')
    val query = url.substringAfter("?", "")
    val withSuffix = if (path.endsWith("/manifest.json")) path else "$path/manifest.json"
    return if (query.isEmpty()) withSuffix else "$withSuffix?$query"
}

private fun normalizeManifestUrl(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    require(trimmed.isNotEmpty()) { runBlocking { getString(Res.string.addons_error_enter_url) } }

    val normalizedScheme = when {
        trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
        trimmed.startsWith("stremio://") -> "https://${trimmed.removePrefix("stremio://")}"
        else -> "https://$trimmed"
    }

    val withoutFragment = normalizedScheme.substringBefore("#")
    val query = withoutFragment.substringAfter("?", "")
    val path = withoutFragment.substringBefore("?").trimEnd('/')
    val manifestPath = if (path.endsWith("/manifest.json")) {
        path
    } else {
        "$path/manifest.json"
    }

    return if (query.isEmpty()) manifestPath else "$manifestPath?$query"
}
