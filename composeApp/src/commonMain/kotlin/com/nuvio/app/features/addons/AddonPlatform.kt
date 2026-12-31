package com.nuvio.app.features.addons

internal expect object AddonStorage {
    fun loadInstalledAddonUrls(profileId: Int): List<String>
    fun saveInstalledAddonUrls(profileId: Int, urls: List<String>)
    fun loadAddonEnabledStates(profileId: Int): Map<String, Boolean>
    fun saveAddonEnabledStates(profileId: Int, states: Map<String, Boolean>)
    /** Last addon list known to match the server, the base of the pull merge. */
    fun loadSyncedAddonUrls(profileId: Int): List<String>
    fun saveSyncedAddonUrls(profileId: Int, urls: List<String>)
    fun loadPendingEdits(profileId: Int): String?
    fun savePendingEdits(profileId: Int, payload: String?)
}

data class RawHttpResponse(
    val status: Int,
    val statusText: String,
    val url: String,
    val body: String,
    val headers: Map<String, String>,
    /** The response body before charset decoding. */
    val bodyBytes: ByteArray = body.encodeToByteArray(),
)

/** Default safety limit for generic and plugin-provided HTTP responses. */
internal const val DefaultRawHttpResponseMaxBytes = 1024 * 1024

// The platform side of the HTTP helpers. Callers use httpGetText and friends (AddonHttp.kt), which add the shared
// per-service rate limit for TMDB, AniList, Kitsu and Trakt and pass every other host straight through.
expect suspend fun platformHttpGetText(url: String): String

expect suspend fun platformHttpPostJson(url: String, body: String): String

expect suspend fun platformHttpGetTextWithHeaders(
    url: String,
    headers: Map<String, String>,
): String

expect suspend fun platformHttpPostJsonWithHeaders(
    url: String,
    body: String,
    headers: Map<String, String>,
): String

expect suspend fun platformHttpRequestRaw(
    method: String,
    url: String,
    headers: Map<String, String>,
    body: String,
    followRedirects: Boolean,
    maxResponseBodyBytes: Int,
    /** When present, sends these bytes verbatim instead of UTF-8 encoding [body]. */
    bodyBytes: ByteArray?,
): RawHttpResponse
