package com.nuvio.app.features.addons

import com.nuvio.app.core.memory.IdleCatchUp
import co.touchlab.kermit.Logger
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.usenet.BuiltInUsenetOrder
import com.nuvio.app.features.usenet.UsenetRepository
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.core.sync.SYNC_DIRTY_ADDONS
import com.nuvio.app.core.sync.SyncDirtyStorage
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

private const val ADDON_PUSH_DEBOUNCE_MS = 500L

object AddonRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = Logger.withTag("AddonRepository")
    private val stateLock = SynchronizedObject()
    private val syncMutex = Mutex()
    private val _uiState = MutableStateFlow(AddonsUiState())
    val uiState: StateFlow<AddonsUiState> = _uiState.asStateFlow()

    private var initialized = false
    private var sync = AddonSync(1, null)
    private val activeRefreshJobs = AddonRefreshJobs()
    private var pushJob: Job? = null

    fun initialize() = synchronized(stateLock) {
        loadLocalAddons()
    }

    private fun loadLocalAddons() {
        val profileId = resolveEffectiveProfileId(ProfileRepository.activeProfileId)
        selectSync(profileId)
        if (initialized) return
        val storedUrls = dedupeManifestUrls(AddonStorage.loadInstalledAddonUrls(profileId))
        val enabled = AddonStorage.loadAddonEnabledStates(profileId)
            .mapKeys { (url, _) -> ensureManifestSuffix(url) }
        applyRows(storedUrls.map { AddonRow(it, enabled = enabled[it] ?: true) })
    }

    fun onProfileChanged(profileId: Int) = synchronized(stateLock) {
        selectSync(resolveEffectiveProfileId(profileId))
    }

    fun clearLocalState() = synchronized(stateLock) {
        reset(AddonSync(1, null))
    }

    private fun reset(target: AddonSync) {
        scope.coroutineContext.cancelChildren()
        pushJob = null
        activeRefreshJobs.cancelAll()
        sync = target
        initialized = false
        _uiState.value = AddonsUiState()
        _pendingTrackingConsent.value = null
    }

    private fun selectSync(profileId: Int) {
        val account = currentAddonAccount()
        if (sync.profileId != profileId || sync.account != account) {
            reset(AddonSync(profileId, account))
        }
    }

    private fun isCurrent(target: AddonSync): Boolean =
        target === sync && target.account == currentAddonAccount() &&
            target.profileId == resolveEffectiveProfileId(ProfileRepository.activeProfileId)

    suspend fun pullFromServer(profileId: Int) {
        val target = synchronized(stateLock) {
            if (profileId != ProfileRepository.activeProfileId) return
            loadLocalAddons()
            sync
        }
        syncAddons(target, pendingOnly = false)
    }

    private suspend fun syncAddons(target: AddonSync, pendingOnly: Boolean): Unit = syncMutex.withLock {
        synchronized(stateLock) {
            if (!isCurrent(target) || (pendingOnly && target.pending.isEmpty())) return
        }
        val remote = target.pull()
        InAppLogger.info("Addons/Repository", "sync profile=${target.profileId} serverRows=${remote.size}")
        currentCoroutineContext().ensureActive()
        val (rows, count) = synchronized(stateLock) {
            if (!isCurrent(target)) return
            val edits = target.pending
            val afterEdits = remote.applyEdits(edits)
            // fork:services:addon-sync - keep unsynced local add-ons (4.3.1 dirty flag + synced baseline)
            val plan = reconcileAddonPull(
                afterEdits = afterEdits,
                local = _uiState.value.addons.map { AddonRow(it.manifestUrl, it.userSetName, it.enabled) },
                baseline = AddonStorage.loadSyncedAddonUrls(target.profileId),
                // A queued edit is replayed on the server's list above, so it cannot be lost or restore a deleted list;
                // the flag only covers edits made before the queue existed (4.3.1).
                dirty = SyncDirtyStorage.isDirty(SYNC_DIRTY_ADDONS, target.profileId) && edits.isEmpty(),
                manifestIdOf = { url -> _uiState.value.addons.firstOrNull { it.manifestUrl == url }?.manifest?.id },
                hasQueuedEdits = edits.isNotEmpty(),
            )
            val merged = plan.rows
            applyRows(merged)
            persist()
            if (isUsingPrimaryAddonsFromSecondaryProfile()) return
            if (edits.isEmpty() && !plan.push) {
                // fork:services:addon-sync - a clean pull is the new synced baseline
                AddonStorage.saveSyncedAddonUrls(target.profileId, remote.map(AddonRow::manifestUrl))
                SyncDirtyStorage.setDirty(SYNC_DIRTY_ADDONS, target.profileId, false)
                return
            }
            if (merged == remote && !plan.push) {
                target.acknowledge(edits.size)
                AddonStorage.saveSyncedAddonUrls(target.profileId, remote.map(AddonRow::manifestUrl))
                SyncDirtyStorage.setDirty(SYNC_DIRTY_ADDONS, target.profileId, false)
                return
            }
            merged to edits.size
        }

        currentCoroutineContext().ensureActive()
        if (!target.push(rows)) return
        synchronized(stateLock) {
            if (isCurrent(target)) {
                target.acknowledge(count)
                if (target.pending.isEmpty()) {
                    AddonStorage.saveSyncedAddonUrls(target.profileId, rows.map(AddonRow::manifestUrl))
                    SyncDirtyStorage.setDirty(SYNC_DIRTY_ADDONS, target.profileId, false)
                }
            }
        }
    }

    private fun applyRows(rows: List<AddonRow>) {
        val unique = rows.distinctBy(AddonRow::manifestUrl)
        _uiState.update { current ->
            val existing = current.addons.associateBy(ManagedAddon::manifestUrl)
            val addons = unique.map { row ->
                val manifest = existing[row.manifestUrl]?.manifest
                ManagedAddon(
                    manifestUrl = row.manifestUrl,
                    manifest = manifest,
                    userSetName = customAddonName(row.name, existing[row.manifestUrl]?.userSetName, manifest?.name), // fork:services:addon-merge
                    enabled = row.enabled,
                    isRefreshing = row.enabled && manifest == null,
                )
            }
            AddonsUiState(addons)
        }
        initialized = true
        _uiState.value.addons.filter { it.enabled && it.manifest == null }.forEach {
            refreshAddon(it.manifestUrl)
        }
    }

    suspend fun awaitManifestsLoaded() {
        if (_uiState.value.addons.isEmpty()) return
        uiState.first { state ->
            state.addons.isEmpty() ||
                state.addons.any { it.manifest != null } ||
                state.addons.none { it.isRefreshing }
        }
    }


    // fork:services:addon-replace - same manifest id installed: the UI asks, then swaps in place (fork file docs: FORK-PATCHES-services.md)
    private val _pendingReplacement = MutableStateFlow<AddonManifest?>(null)
    val pendingReplacement: StateFlow<AddonManifest?> = _pendingReplacement.asStateFlow()

    fun requestReplacement(manifest: AddonManifest) {
        _pendingReplacement.value = manifest
    }

    fun dismissReplacement() {
        _pendingReplacement.value = null
    }

    // fork:services:addon-deeplink - an external link's manifest URL waits for the user's confirmation
    private val _pendingDeepLinkInstall = MutableStateFlow<String?>(null)
    val pendingDeepLinkInstall: StateFlow<String?> = _pendingDeepLinkInstall.asStateFlow()

    fun requestDeepLinkInstall(manifestUrl: String) {
        _pendingDeepLinkInstall.value = manifestUrl
    }

    fun dismissDeepLinkInstall() {
        _pendingDeepLinkInstall.value = null
    }

    /** Foreground pull; upstream's sync pushes queued local edits first, so nothing is lost. */
    suspend fun refreshFromServer(profileId: Int) = pullFromServer(profileId)

    private fun findInstalledByManifestId(id: String): ManagedAddon? =
        _uiState.value.addons.firstOrNull { it.manifest?.id == id }

    /** Swaps the installed addon with [manifest]'s id for this manifest in place: same position, enabled state and name. */
    suspend fun replaceAddon(manifest: AddonManifest): AddAddonResult {
        _pendingReplacement.value = null
        val alreadyInstalledMessage = getString(Res.string.addon_already_installed) // fork:app:addon-lock: no suspension inside the lock
        val target = synchronized(stateLock) { sync }
        val error = synchronized(stateLock) {
            if (!isCurrent(target)) return@synchronized Res.string.addon_load_manifest_failed
            if (isUsingPrimaryAddonsFromSecondaryProfile()) return@synchronized Res.string.profile_primary_addons_required
            val addons = _uiState.value.addons
            val existing = findInstalledByManifestId(manifest.id)
            if (existing == null) {
                _uiState.update { it.copy(addons = it.addons + ManagedAddon(manifest.transportUrl, manifest)) }
                edited(AddonEdit.Install(manifest.transportUrl, manifest.name))
                return AddAddonResult.Success(manifest)
            }
            val newUrl = manifest.transportUrl
            val oldUrl = existing.manifestUrl
            if (newUrl != oldUrl && addons.any { it.manifestUrl == newUrl }) {
                return AddAddonResult.Error(alreadyInstalledMessage)
            }
            val index = addons.indexOfFirst { it.manifestUrl == oldUrl }
            _uiState.update { state ->
                state.copy(addons = state.addons.map {
                    if (it.manifestUrl == oldUrl) it.copy(manifestUrl = newUrl, manifest = manifest, isRefreshing = false, errorMessage = null) else it
                })
            }
            if (newUrl != oldUrl) {
                edited(AddonEdit.Remove(oldUrl))
                edited(AddonEdit.Install(newUrl, existing.userSetName ?: manifest.name))
                addons.getOrNull(index + 1)?.let { next -> edited(AddonEdit.Move(newUrl, next.manifestUrl, false)) }
                if (!existing.enabled) edited(AddonEdit.SetEnabled(newUrl, false))
                // Built-in Usenet's place is keyed by addon URL (device-local); follow the addon to its new URL.
                UsenetRepository.sources().addonsAbove?.let { above ->
                    val moved = BuiltInUsenetOrder.replaceUrl(above, oldUrl, newUrl)
                    if (moved != above) UsenetRepository.updateSources { it.copy(addonsAbove = moved) }
                }
            } else {
                persist()
            }
            foldDuplicates() // fork:services:addon-fold
            return AddAddonResult.Success(manifest)
        }
        return AddAddonResult.Error(getString(error))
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
        val target = synchronized(stateLock) { sync }
        findInstalledByManifestId(manifest.id)?.let { return replaceAddon(manifest) } // fork:services:addon-replace
        return installManifest(target, manifest)
    }

    suspend fun addAddon(rawUrl: String): AddAddonResult {
        if (isUsingPrimaryAddonsFromSecondaryProfile()) {
            return AddAddonResult.Error(getString(Res.string.profile_primary_addons_required))
        }
        val target = synchronized(stateLock) { sync }
        InAppLogger.info("Addons/Repository", "addAddon rawUrl=${InAppLogger.redactUrl(rawUrl)}") // fork:services:addon-url-redaction
        val manifestUrl = try {
            normalizeManifestUrl(rawUrl)
        } catch (error: IllegalArgumentException) {
            InAppLogger.warn("Addons/Repository", "addAddon invalid url=${InAppLogger.redactUrl(rawUrl)}")
            return AddAddonResult.Error(error.message ?: getString(Res.string.addon_invalid_url))
        }

        if (_uiState.value.addons.any { it.manifestUrl == manifestUrl }) {
            InAppLogger.warn("Addons/Repository", "addAddon duplicate url=${InAppLogger.redactUrl(manifestUrl)}")
            return AddAddonResult.Error(getString(Res.string.addon_already_installed))
        }

        val manifest = try {
            withContext(Dispatchers.Default) {
                val payload = fetchAddonResponseText(manifestUrl)
                AddonManifestParser.parse(
                    manifestUrl = manifestUrl,
                    payload = payload,
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            InAppLogger.error("Addons/Manifest", "GET ${InAppLogger.redactUrl(manifestUrl)} failed reason=add: ${InAppLogger.throwableSummary(error)}")
            return AddAddonResult.Error(error.message ?: getString(Res.string.addon_load_manifest_failed))
        }

        findInstalledByManifestId(manifest.id)?.let { return AddAddonResult.UpdateExisting(manifest, it.manifestUrl) } // fork:services:addon-replace
        if (manifest.isTrackingAddon) {
            return AddAddonResult.TrackingConsentRequired(manifest)
        }
        return installManifest(target, manifest)
    }

    private suspend fun installManifest(target: AddonSync, manifest: AddonManifest): AddAddonResult {
        val url = manifest.transportUrl
        val error = synchronized(stateLock) {
            when {
                !isCurrent(target) -> Res.string.addon_load_manifest_failed
                isUsingPrimaryAddonsFromSecondaryProfile() -> Res.string.profile_primary_addons_required
                _uiState.value.addons.any { it.manifestUrl == url } -> Res.string.addon_already_installed
                else -> {
                    _uiState.update { it.copy(addons = it.addons + ManagedAddon(url, manifest)) }
                    edited(AddonEdit.Install(url, manifest.name))
                    InAppLogger.info("Addons/Repository", "addAddon success name=${manifest.name} url=${InAppLogger.redactUrl(url)}")
                    return AddAddonResult.Success(manifest)
                }
            }
        }
        return AddAddonResult.Error(getString(error))
    }

    fun removeAddon(manifestUrl: String): Unit = synchronized(stateLock) {
        if (!canEdit() || _uiState.value.addons.none { it.manifestUrl == manifestUrl }) return
        _uiState.update { state ->
            state.copy(addons = state.addons.filterNot { it.manifestUrl == manifestUrl })
        }
        edited(AddonEdit.Remove(manifestUrl))
        InAppLogger.info("Addons/Repository", "removeAddon url=${InAppLogger.redactUrl(manifestUrl)}")
    }

    fun moveAddon(fromIndex: Int, toIndex: Int): Boolean = synchronized(stateLock) {
        val addons = _uiState.value.addons
        if (!canEdit() || fromIndex !in addons.indices || toIndex !in addons.indices || fromIndex == toIndex) {
            return false
        }
        val move = AddonEdit.Move(addons[fromIndex].manifestUrl, addons[toIndex].manifestUrl, fromIndex < toIndex)
        _uiState.update { state ->
            val reordered = state.addons.toMutableList()
            reordered.add(toIndex, reordered.removeAt(fromIndex))
            state.copy(addons = reordered)
        }
        edited(move)
        InAppLogger.info("Addons/Repository", "moveAddon from=$fromIndex to=$toIndex url=${InAppLogger.redactUrl(move.url)}")
        true
    }

    fun setAddonEnabled(manifestUrl: String, enabled: Boolean): Unit = synchronized(stateLock) {
        if (!canEdit()) return
        val existing = _uiState.value.addons.firstOrNull { it.manifestUrl == manifestUrl } ?: return
        if (existing.enabled == enabled) return
        _uiState.update { state ->
            state.copy(addons = state.addons.map {
                if (it.manifestUrl == manifestUrl) it.copy(enabled = enabled) else it
            })
        }
        edited(AddonEdit.SetEnabled(manifestUrl, enabled))
        InAppLogger.info("Addons/Repository", "setAddonEnabled enabled=$enabled url=${InAppLogger.redactUrl(manifestUrl)}")
        if (enabled && existing.manifest == null && !existing.isRefreshing) refreshAddon(manifestUrl)
    }

    private fun canEdit(): Boolean = isCurrent(sync) && !isUsingPrimaryAddonsFromSecondaryProfile()

    private val staleCatchUp = IdleCatchUp(scope) // fork:app:addon-stale

    /** Re-runs the refresh for enabled addons that never produced a manifest or whose last attempt failed. */
    fun refreshStale() = staleCatchUp.run(::refreshStaleNow)

    private fun refreshStaleNow() {
        val stale = _uiState.value.addons
            .filter { it.enabled && !it.isRefreshing && (it.manifest == null || it.errorMessage != null) }
            .distinctBy { it.manifestUrl }
        if (stale.isEmpty()) return
        stale.forEach { refreshAddon(manifestUrl = it.manifestUrl, forceRefresh = true) }
    }

    fun refreshAll() {
        _uiState.value.addons.filter { it.enabled }.distinctBy { it.manifestUrl }.forEach { addon ->
            refreshAddon(
                manifestUrl = addon.manifestUrl,
                forceRefresh = true,
            )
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
                val payload = withAddonRequestRetry("Addons/Manifest", manifestUrl) { attempt -> // fork:services:manifest-retry
                    fetchAddonResponseText(url = manifestUrl, forceRefresh = forceRefresh || attempt > 1)
                }
                AddonManifestParser.parse(
                    manifestUrl = manifestUrl,
                    payload = payload,
                )
            }

            context.ensureActive()
            result.fold(
                onSuccess = { InAppLogger.info("Addons/Manifest", "refresh success name=${it.name} url=${InAppLogger.redactUrl(manifestUrl)}") },
                onFailure = { InAppLogger.error("Addons/Manifest", "refresh failed url=${InAppLogger.redactUrl(manifestUrl)}: ${InAppLogger.throwableSummary(it)}") },
            )
            _uiState.update { current ->
                if (!activeRefreshJobs.isCurrent(manifestUrl, job)) return@update current
                current.copy(
                    addons = current.addons.map { addon ->
                        if (addon.manifestUrl != manifestUrl) {
                            addon
                        } else {
                            result.fold(
                                onSuccess = { manifest ->
                                    addon.copy(
                                        manifest = manifest,
                                        isRefreshing = false,
                                        errorMessage = null,
                                    )
                                },
                                onFailure = { error ->
                                    addon.copy(
                                        isRefreshing = false,
                                        errorMessage = error.message ?: getString(Res.string.addon_load_manifest_failed),
                                    )
                                },
                            )
                        }
                    },
                )
            }
            foldDuplicates() // fork:services:addon-fold
        }
        activeRefreshJobs.start(manifestUrl, refreshJob)
    }

    // fork:services:addon-fold - addons that share a manifest id fold into one, and the server's copy follows
    private fun foldDuplicates(): Unit = synchronized(stateLock) {
        val fold = foldDuplicateAddons(_uiState.value.addons)
        if (fold.edits.isEmpty()) return
        _uiState.update { it.copy(addons = fold.addons) }
        if (canEdit()) fold.edits.forEach(::edited) else persist()
    }

    private fun edited(edit: AddonEdit) {
        persist()
        if (sync.account == null) return
        SyncDirtyStorage.setDirty(SYNC_DIRTY_ADDONS, sync.profileId, true) // fork:services:addon-sync
        sync.enqueue(edit)
        schedulePush(sync)
    }

    internal fun retryPendingEdits(profileId: Int) = synchronized(stateLock) {
        if (profileId == sync.profileId && canEdit() && sync.pending.isNotEmpty() && pushJob == null) {
            schedulePush(sync)
        }
    }

    private fun schedulePush(target: AddonSync) {
        pushJob?.cancel()
        pushJob = scope.launch {
            delay(ADDON_PUSH_DEBOUNCE_MS)
            val job = currentCoroutineContext().job
            synchronized(stateLock) {
                if (pushJob !== job) return@launch
                pushJob = null
            }
            try {
                syncAddons(target, pendingOnly = true)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                InAppLogger.error("Addons/Repository", "sync of add-on edits failed profile=${target.profileId}: ${InAppLogger.throwableSummary(error)}")
            }
        }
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
            sync.profileId,
            dedupeManifestUrls(addons.map { it.manifestUrl }),
        )
        AddonStorage.saveAddonEnabledStates(
            sync.profileId,
            addons.associate { it.manifestUrl to it.enabled },
        )
    }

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

private fun dedupeManifestUrls(urls: List<String>): List<String> =
    urls.map(::ensureManifestSuffix).distinct()

internal fun ensureManifestSuffix(url: String): String {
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
