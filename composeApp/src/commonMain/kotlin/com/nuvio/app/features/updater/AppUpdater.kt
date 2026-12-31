package com.nuvio.app.features.updater

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.core.build.InstalledVersion
import com.nuvio.app.core.i18n.localizedByteUnit
import com.nuvio.app.core.ui.NuvioToastController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

data class AppUpdate(
    val tag: String,
    val title: String,
    val notes: String,
    val releaseUrl: String?,
    val assetName: String,
    val assetUrl: String,
    val assetSizeBytes: Long?,
    /** Build of a re-release of the same version, read from the release notes; null on a first release. */
    val build: Int? = null,
)

data class AppUpdaterUiState(
    val updateChannel: UpdateChannel = UpdateChannel.STABLE,
    val isChecking: Boolean = false,
    val update: AppUpdate? = null,
    val isUpdateAvailable: Boolean = false,
    val isDownloading: Boolean = false,
    val downloadProgress: Float? = null,
    val downloadedApkPath: String? = null,
    val showDialog: Boolean = false,
    val showUnknownSourcesDialog: Boolean = false,
    val errorMessage: String? = null,
    val isDebugTest: Boolean = false,
    val installedVersion: String = InstalledVersion.name,
    /** iOS only: a newer release exists but its IPA is not published yet. */
    val iosBuildPendingTag: String? = null,
)

/**
 * Remembers, for the lifetime of the process, that the automatic update prompt was already
 * shown. Controllers are rebuilt on Activity recreation, so this can't live inside one.
 */
internal class UpdatePromptSession {
    var automaticPromptShown = false
        private set

    fun markShown() {
        automaticPromptShown = true
    }

    companion object {
        val shared = UpdatePromptSession()
    }
}

/**
 * Whether a release should be offered. A tag the user chose to skip stays hidden until a newer
 * tag appears; an explicit "Check for updates" (force) always offers it.
 */
internal fun shouldOfferUpdate(tag: String, ignoredTag: String?, force: Boolean): Boolean =
    force || ignoredTag == null || ignoredTag != tag

class AppUpdaterController internal constructor(
    private val scope: CoroutineScope,
    private val preferences: UpdatePreferences = UpdatePreferences.shared,
    private val promptSession: UpdatePromptSession = UpdatePromptSession.shared,
    private val fetchUpdate: suspend (UpdateChannel) -> Result<AppUpdate> = AppUpdaterRepository::getLatestChannelUpdate,
) {
    private val _uiState = MutableStateFlow(AppUpdaterUiState(updateChannel = preferences.channel.value))
    val uiState: StateFlow<AppUpdaterUiState> = _uiState.asStateFlow()

    private var autoCheckStarted = false
    private var updateCheckJob: Job? = null
    private var downloadJob: Job? = null

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            preferences.channel.collect { channel ->
                if (channel != _uiState.value.updateChannel) {
                    updateCheckJob?.cancel()
                    downloadJob?.cancel()
                    _uiState.value.downloadedApkPath?.let(AppUpdaterPlatform::deleteDownloadedApk)
                    _uiState.value = AppUpdaterUiState(updateChannel = channel)
                    if (!AppUpdaterPlatform.isDebugBuild) {
                        checkForUpdates(force = true, showNoUpdateFeedback = false)
                    }
                }
            }
        }
    }

    private val canCheckForUpdates: Boolean
        get() = AppFeaturePolicy.inAppUpdaterEnabled &&
            (AppUpdaterPlatform.isSupported || AppUpdaterPlatform.installsViaSideloader)

    fun ensureAutoCheckStarted() {
        if (autoCheckStarted || !canCheckForUpdates || AppUpdaterPlatform.isDebugBuild) {
            return
        }
        autoCheckStarted = true
        checkForUpdates(force = false, showNoUpdateFeedback = false)
    }

    fun checkForUpdates(force: Boolean, showNoUpdateFeedback: Boolean) {
        if (!canCheckForUpdates) {
            if (showNoUpdateFeedback) {
                scope.launch {
                    NuvioToastController.show(getString(Res.string.updates_not_available))
                }
            }
            return
        }

        if (_uiState.value.isDownloading) return
        updateCheckJob?.cancel()
        val channel = preferences.channel.value
        updateCheckJob = scope.launch {
            _uiState.update { state ->
                state.copy(
                    isChecking = true,
                    errorMessage = null,
                    showUnknownSourcesDialog = false,
                    isDebugTest = false,
                )
            }

            val ignoredTag = AppUpdaterPlatform.getIgnoredTag()
            val result = fetchUpdate(channel)
            currentCoroutineContext().ensureActive()
            if (channel != preferences.channel.value) return@launch

            result.onSuccess { update ->
                val remoteNewer = VersionUtils.isRemoteNewer(update.tag, InstalledVersion.name, update.build, InstalledVersion.code) &&
                    shouldOfferUpdate(update.tag, ignoredTag, force)
                val shouldShowDialog = remoteNewer && (force || !promptSession.automaticPromptShown)
                if (shouldShowDialog) promptSession.markShown()

                _uiState.update { state ->
                    state.copy(
                        isChecking = false,
                        update = update.takeIf { remoteNewer },
                        isUpdateAvailable = remoteNewer,
                        isDownloading = false,
                        downloadProgress = null,
                        downloadedApkPath = state.downloadedApkPath.takeIf {
                            remoteNewer && state.update?.tag == update.tag
                        },
                        showDialog = shouldShowDialog,
                        showUnknownSourcesDialog = false,
                        errorMessage = null,
                    )
                }

                if (showNoUpdateFeedback && !remoteNewer) {
                    NuvioToastController.show(noUpdateMessage(channel))
                }
            }.onFailure { error ->
                _uiState.update { state ->
                    state.copy(
                        isChecking = false,
                        isDownloading = false,
                        downloadProgress = null,
                        downloadedApkPath = null,
                        update = null,
                        isUpdateAvailable = false,
                        iosBuildPendingTag = (error as? IosBuildPendingException)?.tag,
                        showDialog = force && error !is NoChannelReleaseException,
                        showUnknownSourcesDialog = false,
                        errorMessage = if (force && error !is NoChannelReleaseException) {
                            error.message ?: getString(Res.string.updates_check_failed)
                        } else {
                            null
                        },
                    )
                }

                if (showNoUpdateFeedback) {
                    NuvioToastController.show(
                        if (error is IosBuildPendingException) {
                            getString(Res.string.updates_ios_build_pending, error.tag, InstalledVersion.name)
                        } else if (error is NoChannelReleaseException) noUpdateMessage(channel)
                        else error.message ?: getString(Res.string.updates_check_failed),
                    )
                }
            }
        }
    }

    private suspend fun noUpdateMessage(channel: UpdateChannel): String = getString(
        if (channel == UpdateChannel.STABLE && VersionUtils.isPrerelease(InstalledVersion.name)) {
            Res.string.updates_waiting_for_stable
        } else {
            Res.string.updates_latest_version
        },
    )

    fun dismissDialog() {
        _uiState.update { state ->
            state.copy(
                showDialog = false,
                showUnknownSourcesDialog = false,
                errorMessage = null,
            )
        }
    }

    fun ignoreThisVersion() {
        val tag = _uiState.value.update?.tag ?: return
        AppUpdaterPlatform.setIgnoredTag(tag)
        _uiState.update { state ->
            state.copy(
                update = null,
                isUpdateAvailable = false,
                showDialog = false,
                showUnknownSourcesDialog = false,
                errorMessage = null,
            )
        }
    }

    fun downloadUpdate() {
        if (_uiState.value.isDownloading) return
        val update = _uiState.value.update ?: return
        if (_uiState.value.isDebugTest) {
            runDebugDownloadTest()
            return
        }

        // A check still in flight would overwrite the download state when it finishes.
        if (updateCheckJob?.isActive == true) {
            updateCheckJob?.cancel()
            _uiState.update { it.copy(isChecking = false) }
        }
        val previousDownload = downloadJob
        previousDownload?.cancel()
        val channel = preferences.channel.value
        downloadJob = scope.launch {
            previousDownload?.join()
            val downloadContext = currentCoroutineContext()
            _uiState.update { state ->
                state.copy(
                    isDownloading = true,
                    downloadProgress = 0f,
                    errorMessage = null,
                )
            }

            val result = AppUpdaterPlatform.downloadApk(
                assetUrl = update.assetUrl,
                assetName = update.assetName,
            ) { downloadedBytes, totalBytes ->
                downloadContext.ensureActive()
                val progress = if (totalBytes != null && totalBytes > 0L) {
                    (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                } else {
                    null
                }
                _uiState.update { state ->
                    if (state.updateChannel == channel) state.copy(downloadProgress = progress) else state
                }
            }
            currentCoroutineContext().ensureActive()
            if (channel != preferences.channel.value) return@launch
            result.onSuccess { path ->
                _uiState.update { state ->
                    state.copy(
                        isDownloading = false,
                        downloadProgress = null,
                        downloadedApkPath = path,
                        errorMessage = null,
                    )
                }
                installDownloadedUpdate()
            }.onFailure { error ->
                _uiState.update { state ->
                    state.copy(
                        isDownloading = false,
                        downloadProgress = null,
                        downloadedApkPath = null,
                        errorMessage = error.message ?: getString(Res.string.updates_download_failed),
                        showDialog = true,
                    )
                }
            }
        }
    }

    fun installDownloadedUpdate() {
        val apkPath = _uiState.value.downloadedApkPath ?: return
        if (!AppUpdaterPlatform.canRequestPackageInstalls()) {
            _uiState.update { state -> state.copy(showUnknownSourcesDialog = true, showDialog = true) }
            return
        }

        AppUpdaterPlatform.installDownloadedApk(apkPath).onSuccess {
            _uiState.update { state -> state.copy(showUnknownSourcesDialog = false) }
        }.onFailure { error ->
            scope.launch {
                val fallbackMessage = error.message ?: getString(Res.string.updates_install_failed)
                _uiState.update { state ->
                    state.copy(
                        errorMessage = fallbackMessage,
                        showDialog = true,
                    )
                }
            }
        }
    }

    fun resumeInstallation() {
        if (AppUpdaterPlatform.canRequestPackageInstalls()) {
            installDownloadedUpdate()
        } else {
            AppUpdaterPlatform.openUnknownSourcesSettings()
        }
    }

    fun showDebugTestUpdate() {
        if (!AppUpdaterPlatform.isDebugBuild || !AppUpdaterPlatform.isSupported) return

        updateCheckJob?.cancel()
        downloadJob?.cancel()
        _uiState.value = AppUpdaterUiState(
            updateChannel = preferences.channel.value,
            update = AppUpdate(
                tag = "9.9.9",
                title = "Nuvio 9.9.9",
                notes = """
                    A local preview of the new update experience.

                    - The banner pushes the app content down.
                    - Download progress fills the banner with the primary accent.
                    - Release notes live behind the info button.
                """.trimIndent(),
                releaseUrl = null,
                assetName = "Nuvio-debug-preview.apk",
                assetUrl = "debug://update-preview",
                assetSizeBytes = 185L * 1024L * 1024L,
            ),
            isUpdateAvailable = true,
            showDialog = true,
            isDebugTest = true,
        )
    }

    private fun runDebugDownloadTest() {
        downloadJob = scope.launch {
            _uiState.update { state ->
                state.copy(
                    isDownloading = true,
                    downloadProgress = 0f,
                    errorMessage = null,
                )
            }

            for (step in 1..100) {
                delay(35)
                _uiState.update { state -> state.copy(downloadProgress = step / 100f) }
            }

            _uiState.update { state ->
                state.copy(
                    isDownloading = false,
                    isUpdateAvailable = false,
                    downloadProgress = 1f,
                )
            }
        }
    }
}

@Composable
fun rememberAppUpdaterController(): AppUpdaterController {
    val scope = rememberCoroutineScope()
    return remember(scope) { AppUpdaterController(scope) }
}

internal fun formatFileSize(sizeBytes: Long): String {
    if (sizeBytes <= 0L) return "0 ${localizedByteUnit("B")}"
    val units = listOf("B", "KB", "MB", "GB")
    var value = sizeBytes.toDouble()
    var unitIndex = 0
    while (value >= 1024.0 && unitIndex < units.lastIndex) {
        value /= 1024.0
        unitIndex += 1
    }
    val roundedValue = if (value >= 10 || unitIndex == 0) {
        value.toInt().toString()
    } else {
        ((value * 10).toInt() / 10.0).toString()
    }
    return "$roundedValue ${localizedByteUnit(units[unitIndex])}"
}
