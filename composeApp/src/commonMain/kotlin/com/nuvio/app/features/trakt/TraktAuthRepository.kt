package com.nuvio.app.features.trakt

import co.touchlab.kermit.Logger
import com.nuvio.app.fork.ForkSyncHooks
import com.nuvio.app.features.addons.httpGetTextWithHeaders
import com.nuvio.app.features.addons.httpPostJsonWithHeaders
import com.nuvio.app.features.addons.httpRequestRaw
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.tracking.TrackingAuthProvider
import com.nuvio.app.features.tracking.TrackingCapability
import com.nuvio.app.features.tracking.TrackingProviderDescriptor
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingProviderRegistry
import io.ktor.http.Url
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.random.Random
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.StringResource
import kotlinx.coroutines.runBlocking

object TraktAuthRepository : TrackingAuthProvider {
    private const val BASE_URL = "https://api.trakt.tv"
    private const val AUTHORIZE_URL = "https://trakt.tv/oauth/authorize"
    internal const val ACTIVATE_URL = "https://trakt.tv/activate"
    private const val API_VERSION = "2"
    private const val DEVICE_CODE_PREFIX = "device:"
    private const val DEVICE_POLL_SLOW_DOWN_STEP_SECONDS = 5

    private enum class DevicePollResult { COMPLETED, PENDING, SLOW_DOWN, DENIED, EXPIRED }
    private const val DEVICE_CODE_SEPARATOR = "|"
    private const val DEFAULT_DEVICE_POLL_INTERVAL_SECONDS = 5
    private const val DEFAULT_DEVICE_EXPIRES_IN_SECONDS = 600
    private const val AUTH_METHOD_PAYLOAD_KEY = "authentication_method"

    private val log = Logger.withTag("TraktAuth")
    private val json = traktAuthJson
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val refreshMutex = Mutex()

    private val _uiState = MutableStateFlow(TraktAuthUiState())
    val uiState: StateFlow<TraktAuthUiState> = _uiState.asStateFlow()

    private val _isAuthenticated = MutableStateFlow(false)
    override val isAuthenticated: StateFlow<Boolean> = _isAuthenticated.asStateFlow()

    override val descriptor = TrackingProviderDescriptor(
        id = TrackingProviderId.TRAKT,
        displayName = "Trakt",
        capabilities = setOf(
            TrackingCapability.AUTHENTICATION,
            TrackingCapability.LIBRARY_READ,
            TrackingCapability.LIBRARY_WRITE,
            TrackingCapability.WATCHED_READ,
            TrackingCapability.WATCHED_WRITE,
            TrackingCapability.PROGRESS_READ,
            TrackingCapability.PROGRESS_WRITE,
            TrackingCapability.SCROBBLE,
            TrackingCapability.COMMENTS,
            TrackingCapability.RECOMMENDATIONS,
            TrackingCapability.RATINGS,
        ),
    )

    init {
        TrackingProviderRegistry.register(this)
    }

    private var hasLoaded = false
    // True when the stored tokens could not be read. In-memory state is then not authoritative and must not overwrite storage.
    private var storageUnreadable = false
    private var currentProfileId: Int = 1
    private var profileGeneration: Long = 0L
    private var authState = TraktAuthState()
    private var authenticationMethod = TraktAuthenticationMethod.BROWSER_REDIRECT
    private var devicePollingJob: Job? = null

    override fun ensureLoaded() {
        ensureLoaded(ProfileRepository.activeProfileId)
    }

    override fun onProfileChanged() {
        onProfileChanged(ProfileRepository.activeProfileId)
    }

    fun ensureLoaded(profileId: Int) {
        if (hasLoaded && !storageUnreadable && currentProfileId == profileId) return
        loadFromDisk(profileId)
    }

    fun onProfileChanged(profileId: Int) {
        loadFromDisk(profileId)
    }

    override fun clearLocalState() {
        devicePollingJob?.cancel() // fork:sync:trakt-device-code
        devicePollingJob = null // fork:sync:trakt-device-code
        ForkSyncHooks.traktClearPending() // fork:sync:pending-clear
        hasLoaded = false
        storageUnreadable = false
        currentProfileId = 1
        profileGeneration += 1L
        authState = TraktAuthState()
        authenticationMethod = TraktAuthenticationMethod.BROWSER_REDIRECT
        publish()
    }

    override fun removeStoredProfile(profileId: Int) {
        TraktAuthStorage.removeProfile(profileId)
    }

    fun snapshot(profileId: Int = ProfileRepository.activeProfileId): TraktAuthUiState {
        ensureLoaded(profileId)
        return _uiState.value
    }

    internal fun currentAccountKey(): String? {
        val state = authState
        return state.userSlug?.takeIf(String::isNotBlank) ?: state.username?.takeIf(String::isNotBlank)
    }

    fun hasRequiredCredentials(): Boolean = TraktConfig.CLIENT_ID.isNotBlank()

    internal fun selectedAuthenticationMethod(profileId: Int = ProfileRepository.activeProfileId): TraktAuthenticationMethod {
        ensureLoaded(profileId)
        return authenticationMethod
    }

    internal fun setAuthenticationMethod(
        method: TraktAuthenticationMethod,
        profileId: Int = ProfileRepository.activeProfileId,
    ) {
        ensureLoaded(profileId)
        if (authenticationMethod == method) return

        devicePollingJob?.cancel()
        devicePollingJob = null
        authenticationMethod = method
        clearPendingAuthorization()
        persist(profileId)
        publish(
            isLoading = false,
            statusMessage = null,
            errorMessage = null,
        )
    }

    fun onConnectRequested(profileId: Int = ProfileRepository.activeProfileId): String? {
        ensureLoaded(profileId)
        if (!hasRequiredCredentials()) {
            publish(errorMessage = localizedString(Res.string.trakt_missing_credentials))
            return null
        }

        devicePollingJob?.cancel()
        clearPendingAuthorization()

        return when (authenticationMethod) {
            TraktAuthenticationMethod.BROWSER_REDIRECT -> {
                val oauthState = generateOauthState()
                val codeVerifier = generateCodeVerifier()
                authState = authState.copy(
                    pendingAuthorizationState = oauthState,
                    pendingCodeVerifier = codeVerifier,
                    pendingAuthorizationStartedAtMillis = TraktPlatformClock.nowEpochMs(),
                )
                persist(profileId)
                publish(
                    statusMessage = localizedString(Res.string.trakt_complete_sign_in_browser),
                    errorMessage = null,
                )
                buildAuthorizationUrl(oauthState, codeVerifier)
            }

            TraktAuthenticationMethod.DEVICE_CODE -> {
                publish(
                    isLoading = true,
                    statusMessage = localizedString(Res.string.trakt_device_request_code),
                    errorMessage = null,
                )
                scope.launch {
                    startDeviceAuthorization(profileId)
                }
                null
            }
        }
    }

    fun pendingAuthorizationUrl(profileId: Int = ProfileRepository.activeProfileId): String? {
        ensureLoaded(profileId)
        val pendingState = authState.pendingAuthorizationState ?: return null
        if (pendingState.startsWith(DEVICE_CODE_PREFIX)) return ACTIVATE_URL
        return buildAuthorizationUrl(pendingState, authState.pendingCodeVerifier)
    }

    internal fun pendingDeviceUserCode(profileId: Int = ProfileRepository.activeProfileId): String? {
        ensureLoaded(profileId)
        return pendingDeviceAuthorization()?.userCode
    }

    fun onCancelAuthorization(profileId: Int = ProfileRepository.activeProfileId) {
        ensureLoaded(profileId)
        devicePollingJob?.cancel()
        devicePollingJob = null
        clearPendingAuthorization()
        persist(profileId)
        publish(statusMessage = null, errorMessage = null, isLoading = false)
    }

    fun onCancelDeviceFlow(profileId: Int = ProfileRepository.activeProfileId) {
        onCancelAuthorization(profileId)
    }

    fun onAuthLaunchFailed(reason: String) {
        publish(errorMessage = reason)
    }

    fun onAuthCallbackReceived(callbackUrl: String) {
        val profileId = ProfileRepository.activeProfileId
        ensureLoaded(profileId)
        if (!pendingDeviceCode().isNullOrBlank()) return
        // Without a pending browser authorization this callback was never requested by the user.
        if (authState.pendingAuthorizationState.isNullOrBlank()) return
        if (!callbackUrl.startsWith("${TraktConfig.REDIRECT_URI}?", ignoreCase = true) &&
            !callbackUrl.equals(TraktConfig.REDIRECT_URI, ignoreCase = true)
        ) {
            return
        }

        scope.launch {
            completeAuthorizationFromCallback(callbackUrl, profileId)
        }
    }

    override fun handleAuthCallback(url: String): Boolean {
        if (!isTraktAuthCallback(url)) return false
        onAuthCallbackReceived(url)
        return true
    }

    private fun isTraktAuthCallback(url: String): Boolean =
        url == TraktConfig.REDIRECT_URI || url.startsWith("${TraktConfig.REDIRECT_URI}?")

    suspend fun authorizedHeaders(profileId: Int = currentProfileId): Map<String, String>? {
        ensureLoaded(profileId)
        if (!authState.isAuthenticated) return null

        val hasValidToken = refreshTokenIfNeeded(force = false, profileId = profileId)
        if (!hasValidToken) return null

        val accessToken = authState.accessToken?.trim().orEmpty()
        if (accessToken.isBlank()) return null

        return mapOf(
            "trakt-api-version" to API_VERSION,
            "trakt-api-key" to TraktConfig.CLIENT_ID,
            "Authorization" to "Bearer $accessToken",
        )
    }

    suspend fun refreshUserSettings(profileId: Int = currentProfileId): String? {
        ensureLoaded(profileId)
        val generation = profileGeneration
        val headers = authorizedHeaders(profileId) ?: return null
        val response = runCatching {
            httpGetTextWithHeaders(
                url = "$BASE_URL/users/settings",
                headers = headers,
            )
        }.onFailure { error ->
            if (error is CancellationException) throw error
            log.w { "Failed to fetch Trakt user settings: ${error.message}" }
        }.getOrNull() ?: return null

        val parsed = runCatching {
            json.decodeFromString<TraktUserSettingsResponse>(response)
        }.getOrNull() ?: return null

        // The profile changed while the request was in flight; drop the result.
        if (profileGeneration != generation) return null

        authState = authState.copy(
            username = parsed.user?.username,
            userSlug = parsed.user?.ids?.slug,
        )
        persist(profileId)
        publish()
        return authState.username
    }

    fun onDisconnectRequested(profileId: Int = currentProfileId) {
        ensureLoaded(profileId)
        scope.launch {
            disconnect(profileId)
        }
    }

    private suspend fun startDeviceAuthorization(profileId: Int = currentProfileId) {
        val requestBody = json.encodeToString(
            TraktDeviceCodeRequest(
                clientId = TraktConfig.CLIENT_ID,
            ),
        )

        val response = runCatching {
            httpPostJsonWithHeaders(
                url = "$BASE_URL/oauth/device/code",
                body = requestBody,
                headers = emptyMap(),
            )
        }.onFailure { error ->
            if (error is CancellationException) throw error
            log.w { "Failed to request Trakt device code: ${error.message}" }
        }.getOrNull()

        val parsed = response?.let { payload ->
            runCatching { json.decodeFromString<TraktDeviceCodeResponse>(payload) }.getOrNull()
        }

        if (parsed == null || parsed.deviceCode.isBlank() || parsed.userCode.isBlank()) {
            clearPendingAuthorization()
            persist(profileId)
            publish(
                isLoading = false,
                statusMessage = null,
                errorMessage = localizedString(Res.string.trakt_device_start_failed),
            )
            return
        }

        authState = authState.copy(
            pendingAuthorizationState = buildPendingDeviceAuthorizationState(parsed.deviceCode, parsed.userCode),
            pendingAuthorizationStartedAtMillis = TraktPlatformClock.nowEpochMs(),
        )
        persist(profileId)
        publish(
            isLoading = false,
            statusMessage = buildDeviceAuthorizationMessage(parsed),
            errorMessage = null,
        )
        startDeviceTokenPolling(
            deviceCode = parsed.deviceCode,
            intervalSeconds = parsed.interval,
            expiresInSeconds = parsed.expiresIn,
            profileId = profileId,
        )
    }

    private fun startDeviceTokenPolling(
        deviceCode: String,
        intervalSeconds: Int?,
        expiresInSeconds: Int?,
        profileId: Int = currentProfileId,
    ) {
        devicePollingJob?.cancel()
        devicePollingJob = scope.launch {
            var pollIntervalSeconds = intervalSeconds
                ?.coerceAtLeast(DEFAULT_DEVICE_POLL_INTERVAL_SECONDS)
                ?: DEFAULT_DEVICE_POLL_INTERVAL_SECONDS
            val expiresInMillis = (expiresInSeconds
                ?.coerceAtLeast(pollIntervalSeconds)
                ?: DEFAULT_DEVICE_EXPIRES_IN_SECONDS) * 1_000L
            val startedAtMillis = TraktPlatformClock.nowEpochMs()

            while (pendingDeviceCode() == deviceCode &&
                TraktPlatformClock.nowEpochMs() - startedAtMillis < expiresInMillis
            ) {
                delay(pollIntervalSeconds * 1_000L)
                when (pollDeviceToken(deviceCode, profileId)) {
                    DevicePollResult.COMPLETED -> return@launch
                    DevicePollResult.PENDING -> Unit
                    DevicePollResult.SLOW_DOWN -> pollIntervalSeconds += DEVICE_POLL_SLOW_DOWN_STEP_SECONDS
                    DevicePollResult.DENIED -> {
                        failDeviceAuthorization(deviceCode, profileId, localizedString(Res.string.trakt_authorization_denied))
                        return@launch
                    }
                    DevicePollResult.EXPIRED -> {
                        failDeviceAuthorization(deviceCode, profileId, localizedString(Res.string.trakt_device_code_expired))
                        return@launch
                    }
                }
            }

            if (pendingDeviceCode() == deviceCode) {
                clearPendingAuthorization()
                persist(profileId)
                publish(
                    isLoading = false,
                    statusMessage = null,
                    errorMessage = localizedString(Res.string.trakt_device_code_expired),
                )
            }
        }
    }

    private suspend fun failDeviceAuthorization(deviceCode: String, profileId: Int, message: String) {
        if (pendingDeviceCode() != deviceCode) return
        clearPendingAuthorization()
        persist(profileId)
        publish(
            isLoading = false,
            statusMessage = null,
            errorMessage = message,
        )
    }

    private suspend fun pollDeviceToken(deviceCode: String, profileId: Int = currentProfileId): DevicePollResult {
        val generation = profileGeneration
        val body = json.encodeToString(
            TraktDeviceTokenRequest(
                code = deviceCode,
                clientId = TraktConfig.CLIENT_ID,
                clientSecret = TraktConfig.CLIENT_SECRET.takeIf { it.isNotBlank() },
            ),
        )

        val rawResponse = runCatching {
            httpRequestRaw(
                method = "POST",
                url = "$BASE_URL/oauth/device/token",
                body = body,
                headers = mapOf(
                    "Accept" to "application/json",
                    "Content-Type" to "application/json",
                ),
            )
        }.onFailure { error ->
            if (error is CancellationException) throw error
        }.getOrNull() ?: return DevicePollResult.PENDING

        // The profile changed while the request was in flight; stop without touching the new profile's state.
        if (profileGeneration != generation) return DevicePollResult.COMPLETED

        when (rawResponse.status) {
            in 200..299 -> Unit
            418 -> return DevicePollResult.DENIED
            409, 410 -> return DevicePollResult.EXPIRED
            429 -> return DevicePollResult.SLOW_DOWN
            else -> return DevicePollResult.PENDING
        }

        val parsed = runCatching {
            json.decodeFromString<TraktTokenResponse>(rawResponse.body)
        }.getOrNull() ?: return DevicePollResult.PENDING

        authState = authState.copy(
            accessToken = parsed.accessToken,
            refreshToken = parsed.refreshToken,
            tokenType = parsed.tokenType,
            createdAt = parsed.createdAt,
            expiresIn = parsed.expiresIn,
            pendingAuthorizationState = null,
            pendingAuthorizationStartedAtMillis = null,
        )
        persist(profileId)
        refreshUserSettings(profileId)
        publish(
            isLoading = false,
            statusMessage = localizedString(Res.string.trakt_connected_status),
            errorMessage = null,
        )
        return DevicePollResult.COMPLETED
    }

    private suspend fun completeAuthorizationFromCallback(callbackUrl: String, profileId: Int = currentProfileId) {
        publish(isLoading = true, errorMessage = null)

        val parsedUrl = runCatching { Url(callbackUrl) }
            .onFailure {
                log.w { "Invalid Trakt callback URL: ${it.message}" }
            }
            .getOrNull()

        if (parsedUrl == null) {
            clearPendingAuthorization()
            persist(profileId)
            publish(
                isLoading = false,
                errorMessage = localizedString(Res.string.trakt_invalid_callback),
            )
            return
        }

        val errorCode = parsedUrl.parameters["error"]
        if (!errorCode.isNullOrBlank()) {
            val errorDescription = parsedUrl.parameters["error_description"]
                ?: localizedString(Res.string.trakt_authorization_denied)
            clearPendingAuthorization()
            persist(profileId)
            publish(
                isLoading = false,
                errorMessage = errorDescription,
            )
            return
        }

        val code = parsedUrl.parameters["code"].orEmpty().trim()
        if (code.isBlank()) {
            clearPendingAuthorization()
            persist(profileId)
            publish(
                isLoading = false,
                errorMessage = localizedString(Res.string.trakt_missing_auth_code),
            )
            return
        }

        val expectedState = authState.pendingAuthorizationState
        val callbackState = parsedUrl.parameters["state"].orEmpty().trim()
        if (!traktCallbackStateMatches(expectedState, callbackState)) {
            // A forged or stale link must not cancel a sign-in the user actually started.
            log.w { "Ignoring Trakt callback with unexpected state" }
            return
        }

        exchangeAuthorizationCode(code, profileId)
    }

    private suspend fun exchangeAuthorizationCode(code: String, profileId: Int = currentProfileId) {
        val generation = profileGeneration
        val body = traktAuthorizationCodeBody(
            code = code,
            codeVerifier = authState.pendingCodeVerifier,
            clientId = TraktConfig.CLIENT_ID,
            clientSecret = TraktConfig.CLIENT_SECRET,
            redirectUri = TraktConfig.REDIRECT_URI,
        )

        val response = runCatching {
            httpPostJsonWithHeaders(
                url = "$BASE_URL/oauth/token",
                body = body,
                headers = emptyMap(),
            )
        }.onFailure { error ->
            if (error is CancellationException) throw error
            log.w { "Failed to exchange Trakt auth code: ${error.message}" }
        }.getOrNull()

        // The profile changed while the request was in flight; drop the result.
        if (profileGeneration != generation) return

        if (response == null) {
            clearPendingAuthorization()
            persist(profileId)
            publish(isLoading = false, errorMessage = localizedString(Res.string.trakt_sign_in_complete_failed))
            return
        }

        val parsed = runCatching {
            json.decodeFromString<TraktTokenResponse>(response)
        }.getOrNull()

        if (parsed == null) {
            clearPendingAuthorization()
            persist(profileId)
            publish(isLoading = false, errorMessage = localizedString(Res.string.trakt_invalid_token_response))
            return
        }

        authState = authState.copy(
            accessToken = parsed.accessToken,
            refreshToken = parsed.refreshToken,
            tokenType = parsed.tokenType,
            createdAt = parsed.createdAt,
            expiresIn = parsed.expiresIn,
            pendingAuthorizationState = null,
            pendingAuthorizationStartedAtMillis = null,
            pendingCodeVerifier = null,
        )
        persist(profileId)
        TraktSyncRepository.clearCurrentProfile()
        TraktLibraryRepository.clearCurrentProfile()
        refreshUserSettings(profileId)
        publish(
            isLoading = false,
            statusMessage = localizedString(Res.string.trakt_connected_status),
            errorMessage = null,
        )
    }

    private suspend fun disconnect(profileId: Int = currentProfileId) {
        val generation = profileGeneration
        publish(isLoading = true, errorMessage = null)

        val token = authState.accessToken?.takeIf { it.isNotBlank() }
        if (!token.isNullOrBlank() && hasRequiredCredentials()) {
            val body = json.encodeToString(
                TraktRevokeRequest(
                    token = token,
                    clientId = TraktConfig.CLIENT_ID,
                    clientSecret = TraktConfig.CLIENT_SECRET.takeIf { it.isNotBlank() },
                ),
            )
            runCatching {
                httpPostJsonWithHeaders(
                    url = "$BASE_URL/oauth/revoke",
                    body = body,
                    headers = emptyMap(),
                )
            }.onFailure { error ->
                if (error is CancellationException) throw error
                log.w { "Failed to revoke Trakt token: ${error.message}" }
            }
        }

        if (profileGeneration != generation && currentProfileId != profileId) {
            // The profile changed during the revoke call: clear only the captured profile's stored credentials.
            runCatching { TraktAuthStorage.savePayload(profileId, json.encodeToString(TraktAuthState())) }
            return
        }

        runCatching { TraktPendingSync.clear() }
                authState = TraktAuthState()
        persist(profileId)
        TraktSyncRepository.clearCurrentProfile()
        TraktLibraryRepository.clearCurrentProfile()
        publish(
            isLoading = false,
            statusMessage = localizedString(Res.string.trakt_disconnected_status),
            errorMessage = null,
        )
    }

    private suspend fun refreshTokenIfNeeded(force: Boolean, profileId: Int = currentProfileId): Boolean = refreshMutex.withLock {
        if (!hasRequiredCredentials()) return@withLock false
        val refreshToken = authState.refreshToken?.takeIf { it.isNotBlank() }
            ?: return@withLock false

        if (!force && !isTokenExpiredOrExpiring(authState)) {
            return@withLock true
        }

        val body = traktRefreshTokenBody(
            refreshToken = refreshToken,
            clientId = TraktConfig.CLIENT_ID,
            clientSecret = TraktConfig.CLIENT_SECRET,
            redirectUri = TraktConfig.REDIRECT_URI,
        )

        val response = runCatching {
            httpRequestRaw(
                method = "POST",
                url = "$BASE_URL/oauth/token",
                body = body,
                headers = mapOf(
                    "Accept" to "application/json",
                    "Content-Type" to "application/json",
                ),
            )
        }.onFailure { error ->
            if (error is CancellationException) throw error
            log.w { "Trakt token refresh transport failure: ${error.message}" }
        }.getOrNull() ?: return@withLock false

        if (ProfileRepository.activeProfileId != profileId || authState.refreshToken != refreshToken) {
            // The answer to a used refresh token is not thrown away when the user switched profile
            // meanwhile: Trakt hands out a new refresh token and the old one stops working.
            if (ProfileRepository.activeProfileId != profileId) {
                persistRefreshForInactiveProfile(profileId, refreshToken, response.status, response.body)
            }
            return@withLock false
        }

        when (traktTokenRefreshResponseAction(response.status)) {
            TraktTokenRefreshResponseAction.INVALIDATE -> {
                log.w { "Trakt rejected the refresh token with HTTP 400; clearing local credentials" }
                invalidateCredentials(profileId)
                return@withLock false
            }

            TraktTokenRefreshResponseAction.TRANSIENT_FAILURE -> {
                log.w { "Trakt token refresh failed with HTTP ${response.status}" }
                return@withLock false
            }

            TraktTokenRefreshResponseAction.ACCEPT -> Unit
        }

        val parsed = runCatching {
            json.decodeFromString<TraktTokenResponse>(response.body)
        }.getOrNull() ?: return@withLock false

        authState = authState.copy(
            accessToken = parsed.accessToken,
            refreshToken = parsed.refreshToken,
            tokenType = parsed.tokenType,
            createdAt = parsed.createdAt,
            expiresIn = parsed.expiresIn,
        )
        persist(profileId)
        publish()
        true
    }

    private fun persistRefreshForInactiveProfile(
        profileId: Int,
        usedRefreshToken: String,
        status: Int,
        body: String,
    ) {
        if (traktTokenRefreshResponseAction(status) != TraktTokenRefreshResponseAction.ACCEPT) return
        val parsed = runCatching { json.decodeFromString<TraktTokenResponse>(body) }.getOrNull() ?: return
        val payload = (readTraktPayload { TraktAuthStorage.loadPayload(profileId) } as? TraktPayloadRead.Loaded)
            ?.payload.orEmpty()
        if (payload.isBlank()) return
        val stored = runCatching { json.decodeFromString<TraktAuthState>(payload) }.getOrNull() ?: return
        if (stored.refreshToken != usedRefreshToken) return
        val updated = stored.copy(
            accessToken = parsed.accessToken,
            refreshToken = parsed.refreshToken,
            tokenType = parsed.tokenType,
            createdAt = parsed.createdAt,
            expiresIn = parsed.expiresIn,
        )
        val merged = runCatching {
            buildJsonObject {
                json.parseToJsonElement(json.encodeToString(updated)).jsonObject.forEach { (key, value) -> put(key, value) }
                put(AUTH_METHOD_PAYLOAD_KEY, JsonPrimitive(readAuthenticationMethod(payload).storageValue))
            }.toString()
        }.getOrNull() ?: return
        runCatching { TraktAuthStorage.savePayload(profileId, merged) }
            .onFailure { log.w { "Failed to store refreshed Trakt tokens: ${it.message}" } }
    }

    private var rejectedTokenRefreshed = false

    /**
     * A write came back 401. The first time, force a token refresh so the next sync retries with a new token; a 401 again
     * right after a good refresh means the grant is dead, so drop it and show the reconnect state.
     */
    suspend fun onPushUnauthorized(profileId: Int = currentProfileId) {
        if (rejectedTokenRefreshed) {
            rejectedTokenRefreshed = false
            invalidateCredentials(profileId)
            return
        }
        rejectedTokenRefreshed = refreshTokenIfNeeded(force = true, profileId = profileId)
    }

    fun onPushAccepted() {
        rejectedTokenRefreshed = false
    }

    private fun invalidateCredentials(profileId: Int) {
        authState = TraktAuthState()
        persist(profileId)
        publish(
            isLoading = false,
            statusMessage = null,
            errorMessage = localizedString(Res.string.trakt_authorization_expired_reconnect),
        )
    }

    private fun loadFromDisk(profileId: Int) {
        val sameProfile = hasLoaded && currentProfileId == profileId
        currentProfileId = profileId
        profileGeneration += 1L
        hasLoaded = true
        val read = readTraktPayload { TraktAuthStorage.loadPayload(profileId) }
        storageUnreadable = read is TraktPayloadRead.Failed
        if (read is TraktPayloadRead.Failed) {
            log.w { "Unable to read stored Trakt auth: ${read.error.message}" }
            // Keep what is in memory for the same profile; never turn an unreadable store into signed-out state.
            if (!sameProfile) {
                authState = TraktAuthState()
                authenticationMethod = TraktAuthenticationMethod.BROWSER_REDIRECT
            }
            publish(statusMessage = null, errorMessage = null)
            return
        }
        val payload = (read as TraktPayloadRead.Loaded).payload
        authenticationMethod = readAuthenticationMethod(payload)
        authState = if (payload.isBlank()) {
            TraktAuthState()
        } else {
            runCatching { json.decodeFromString<TraktAuthState>(payload) }
                .getOrElse {
                    log.w { "Failed to parse Trakt auth payload: ${it.message}" }
                    TraktAuthState()
                }
        }
        publish(statusMessage = null, errorMessage = null)
        pendingDeviceCode()?.let { deviceCode ->
            startDeviceTokenPolling(
                deviceCode = deviceCode,
                intervalSeconds = DEFAULT_DEVICE_POLL_INTERVAL_SECONDS,
                expiresInSeconds = DEFAULT_DEVICE_EXPIRES_IN_SECONDS,
                profileId = profileId,
            )
        }
    }

    private fun clearPendingAuthorization() {
        authState = authState.copy(
            pendingAuthorizationState = null,
            pendingAuthorizationStartedAtMillis = null,
            pendingCodeVerifier = null,
        )
    }

    private fun publish(
        isLoading: Boolean = _uiState.value.isLoading,
        statusMessage: String? = _uiState.value.statusMessage,
        errorMessage: String? = _uiState.value.errorMessage,
    ) {
        val tokenExpiresAtMillis = authState.createdAt
            ?.let { createdAtSeconds ->
                authState.expiresIn?.let { expiresInSeconds ->
                    (createdAtSeconds + expiresInSeconds) * 1_000L
                }
            }

        val mode = when {
            authState.isAuthenticated -> TraktConnectionMode.CONNECTED
            !authState.pendingAuthorizationState.isNullOrBlank() -> TraktConnectionMode.AWAITING_APPROVAL
            else -> TraktConnectionMode.DISCONNECTED
        }

        _isAuthenticated.value = authState.isAuthenticated
        _uiState.value = TraktAuthUiState(
            mode = mode,
            credentialsConfigured = hasRequiredCredentials(),
            isLoading = isLoading,
            username = authState.username,
            tokenExpiresAtMillis = tokenExpiresAtMillis,
            pendingAuthorizationStartedAtMillis = authState.pendingAuthorizationStartedAtMillis,
            statusMessage = statusMessage,
            errorMessage = errorMessage,
        )
    }

    private fun persist(profileId: Int = currentProfileId) {
        if (storageUnreadable && profileId == currentProfileId) {
            log.w { "Skipping Trakt auth write: stored tokens could not be read" }
            return
        }
        val authPayload = runCatching {
            val encodedState = json.encodeToString(authState)
            val stateObject = json.parseToJsonElement(encodedState).jsonObject
            val merged = buildJsonObject {
                stateObject.forEach { (key, value) ->
                    put(key, value)
                }
                put(AUTH_METHOD_PAYLOAD_KEY, JsonPrimitive(authenticationMethod.storageValue))
            }
            merged.toString()
        }.getOrElse {
            log.w { "Failed to persist Trakt auth method: ${it.message}" }
            json.encodeToString(authState)
        }
        // One retry; a persistent failure keeps the in-memory session and the previous stored value.
        val saved = (0 until 2).any {
            runCatching { TraktAuthStorage.savePayload(profileId, authPayload) }
                .onFailure { error -> log.w { "Failed to save Trakt auth: ${error.message}" } }
                .isSuccess
        }
        if (!saved) log.e { "Trakt auth could not be saved; tokens may be lost on restart" }
    }

    private fun readAuthenticationMethod(payload: String): TraktAuthenticationMethod {
        if (payload.isBlank()) return TraktAuthenticationMethod.BROWSER_REDIRECT
        val value = runCatching {
            json.parseToJsonElement(payload)
                .jsonObject[AUTH_METHOD_PAYLOAD_KEY]
                ?.jsonPrimitive
                ?.content
        }.getOrNull()
        return TraktAuthenticationMethod.fromStorageValue(value)
    }

    private fun pendingDeviceCode(): String? = pendingDeviceAuthorization()?.deviceCode

    private fun pendingDeviceAuthorization(): PendingDeviceAuthorization? {
        val pendingState = authState.pendingAuthorizationState
            ?.takeIf { it.startsWith(DEVICE_CODE_PREFIX) }
            ?.removePrefix(DEVICE_CODE_PREFIX)
            ?.takeIf { it.isNotBlank() }
            ?: return null

        val parts = pendingState.split(DEVICE_CODE_SEPARATOR, limit = 2)
        val deviceCode = parts.firstOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val userCode = parts.getOrNull(1)?.takeIf { it.isNotBlank() }
        return PendingDeviceAuthorization(
            deviceCode = deviceCode,
            userCode = userCode,
        )
    }

    private fun buildPendingDeviceAuthorizationState(deviceCode: String, userCode: String): String =
        buildString {
            append(DEVICE_CODE_PREFIX)
            append(deviceCode)
            if (userCode.isNotBlank()) {
                append(DEVICE_CODE_SEPARATOR)
                append(userCode)
            }
        }

    private fun buildDeviceAuthorizationMessage(response: TraktDeviceCodeResponse): String {
        val verificationUrl = response.verificationUrl.takeIf { it.isNotBlank() } ?: ACTIVATE_URL
        return localizedString(
            Res.string.trakt_device_activation_instruction,
            verificationUrl,
            response.userCode,
        )
    }

    private fun buildAuthorizationUrl(state: String, codeVerifier: String?): String {
        val responseType = "code"
        val encodedClientId = TraktConfig.CLIENT_ID.encodeURLParameter()
        val encodedRedirectUri = TraktConfig.REDIRECT_URI.encodeURLParameter()
        val encodedState = state.encodeURLParameter()
        val baseUrl = "$AUTHORIZE_URL?response_type=$responseType&client_id=$encodedClientId&redirect_uri=$encodedRedirectUri&state=$encodedState"
        if (codeVerifier.isNullOrBlank()) return baseUrl
        return "$baseUrl&code_challenge=${codeChallengeS256(codeVerifier)}&code_challenge_method=S256"
    }

    private fun generateOauthState(): String {
        val nowPart = TraktPlatformClock.nowEpochMs().toString(16)
        val randomPart = Random.nextLong().toULong().toString(16)
        return "$nowPart$randomPart"
    }

    private fun isTokenExpiredOrExpiring(state: TraktAuthState): Boolean {
        val createdAt = state.createdAt ?: return true
        val expiresIn = state.expiresIn ?: return true
        val expiresAtSeconds = createdAt + expiresIn
        val nowSeconds = TraktPlatformClock.nowEpochMs() / 1_000L
        return nowSeconds >= (expiresAtSeconds - 60)
    }

    private fun localizedString(resource: StringResource): String = runBlocking { getString(resource) }

    private fun localizedString(resource: StringResource, vararg formatArgs: Any): String =
        runBlocking { getString(resource, *formatArgs) }
}

@OptIn(ExperimentalSerializationApi::class)
internal val traktAuthJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

internal fun traktAuthorizationCodeBody(
    code: String,
    codeVerifier: String?,
    clientId: String,
    clientSecret: String,
    redirectUri: String,
): String = traktAuthJson.encodeToString(
    TraktAuthorizationCodeRequest(
        code = code,
        clientId = clientId,
        clientSecret = clientSecret.takeIf { it.isNotBlank() },
        redirectUri = redirectUri,
        codeVerifier = codeVerifier,
    ),
)

internal fun traktRefreshTokenBody(
    refreshToken: String,
    clientId: String,
    clientSecret: String,
    redirectUri: String,
): String = traktAuthJson.encodeToString(
    TraktRefreshTokenRequest(
        refreshToken = refreshToken,
        clientId = clientId,
        clientSecret = clientSecret.takeIf { it.isNotBlank() },
        redirectUri = redirectUri,
    ),
)

internal enum class TraktTokenRefreshResponseAction {
    ACCEPT,
    INVALIDATE,
    TRANSIENT_FAILURE,
}

internal fun traktTokenRefreshResponseAction(status: Int): TraktTokenRefreshResponseAction = when {
    status == 400 -> TraktTokenRefreshResponseAction.INVALIDATE
    status in 200..299 -> TraktTokenRefreshResponseAction.ACCEPT
    else -> TraktTokenRefreshResponseAction.TRANSIENT_FAILURE
}

private data class PendingDeviceAuthorization(
    val deviceCode: String,
    val userCode: String?,
)

internal enum class TraktAuthenticationMethod(
    val storageValue: String,
) {
    BROWSER_REDIRECT("browser_redirect"),
    DEVICE_CODE("device_code");

    companion object {
        fun fromStorageValue(value: String?): TraktAuthenticationMethod =
            entries.firstOrNull { it.storageValue == value } ?: BROWSER_REDIRECT
    }
}

@Serializable
private data class TraktDeviceCodeRequest(
    @SerialName("client_id") val clientId: String,
)

@Serializable
private data class TraktDeviceCodeResponse(
    @SerialName("device_code") val deviceCode: String,
    @SerialName("user_code") val userCode: String,
    @SerialName("verification_url") val verificationUrl: String,
    @SerialName("expires_in") val expiresIn: Int? = null,
    @SerialName("interval") val interval: Int? = null,
)

@Serializable
private data class TraktDeviceTokenRequest(
    @SerialName("code") val code: String,
    @SerialName("client_id") val clientId: String,
    @SerialName("client_secret") val clientSecret: String? = null,
)

@Serializable
internal data class TraktAuthorizationCodeRequest(
    @SerialName("code") val code: String,
    @SerialName("client_id") val clientId: String,
    @SerialName("client_secret") val clientSecret: String? = null,
    @SerialName("redirect_uri") val redirectUri: String,
    @SerialName("code_verifier") val codeVerifier: String? = null,
    @SerialName("grant_type") val grantType: String = "authorization_code",
)

@Serializable
internal data class TraktRefreshTokenRequest(
    @SerialName("refresh_token") val refreshToken: String,
    @SerialName("client_id") val clientId: String,
    @SerialName("client_secret") val clientSecret: String? = null,
    @SerialName("redirect_uri") val redirectUri: String,
    @SerialName("grant_type") val grantType: String = "refresh_token",
)

@Serializable
private data class TraktRevokeRequest(
    @SerialName("token") val token: String,
    @SerialName("client_id") val clientId: String,
    @SerialName("client_secret") val clientSecret: String? = null,
)

@Serializable
private data class TraktTokenResponse(
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String,
    @SerialName("token_type") val tokenType: String,
    @SerialName("expires_in") val expiresIn: Int,
    @SerialName("created_at") val createdAt: Long,
)

@Serializable
private data class TraktUserSettingsResponse(
    val user: TraktUserDto? = null,
)

@Serializable
private data class TraktUserDto(
    val username: String? = null,
    val ids: TraktUserIdsDto? = null,
)

@Serializable
private data class TraktUserIdsDto(
    val slug: String? = null,
)
