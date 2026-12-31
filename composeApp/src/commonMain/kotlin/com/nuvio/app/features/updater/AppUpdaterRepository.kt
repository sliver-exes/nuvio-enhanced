package com.nuvio.app.features.updater

import com.nuvio.app.core.build.InstalledVersion
import com.nuvio.app.features.addons.httpRequestRaw
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.updates_github_api_error
import org.jetbrains.compose.resources.getString

@Serializable
internal data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String? = null,
    val name: String? = null,
    val body: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    @SerialName("html_url") val htmlUrl: String? = null,
    @SerialName("published_at") val publishedAt: String? = null,
    val assets: List<GitHubAssetDto> = emptyList(),
)

@Serializable
internal data class GitHubAssetDto(
    val id: Long? = null,
    val name: String,
    @SerialName("browser_download_url") val browserDownloadUrl: String,
    val size: Long? = null,
    @SerialName("content_type") val contentType: String? = null,
)

internal open class NoChannelReleaseException : IllegalStateException()

/** A newer release on the selected channel exists, but its IPA has not been published yet. */
internal class IosBuildPendingException(val tag: String, val installed: String = "") : NoChannelReleaseException()

internal const val GITHUB_API_BASE = "https://api.github.com"
private const val DEFAULT_RELEASE_REPO = "sliver-exes/nuvio-enhanced"

internal fun parseReleaseRepo(value: String): Pair<String, String> {
    val parts = value.trim().split('/')
    return if (parts.size == 2 && parts.all { it.isNotBlank() }) {
        parts[0] to parts[1]
    } else {
        parseReleaseRepo(DEFAULT_RELEASE_REPO)
    }
}

internal val GITHUB_OWNER = parseReleaseRepo(UpdaterConfig.REPO).first
internal val GITHUB_REPO = parseReleaseRepo(UpdaterConfig.REPO).second

internal fun githubApiHeaders(token: String = UpdaterConfig.TOKEN): Map<String, String> = buildMap {
    put("Accept", "application/vnd.github+json")
    put("User-Agent", "NuvioMobile")
    if (token.isNotBlank()) put("Authorization", "Bearer $token")
}

internal fun isGithubApiUrl(url: String): Boolean = url.startsWith("$GITHUB_API_BASE/")

private const val MAX_RELEASES_RESPONSE_BYTES = 4 * 1024 * 1024

internal object AppUpdaterRepository {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    suspend fun getLatestChannelUpdate(channel: UpdateChannel): Result<AppUpdate> = runCatching {
        val response = httpRequestRaw(
            method = "GET",
            url = "$GITHUB_API_BASE/repos/$GITHUB_OWNER/$GITHUB_REPO/${releasePath(channel)}",
            headers = githubApiHeaders(),
            body = "",
            maxResponseBodyBytes = MAX_RELEASES_RESPONSE_BYTES,
        )
        currentCoroutineContext().ensureActive()
        if (response.status == 404) throw NoChannelReleaseException()
        if (response.status !in 200..299) {
            error(getString(Res.string.updates_github_api_error, response.status))
        }
        if (response.body.endsWith("...[truncated]")) {
            error("The release list was too large to read.")
        }
        selectUpdate(response.body, channel, AppUpdaterPlatform.getSupportedAbis())
            ?: throw NoChannelReleaseException()
    }

    internal fun releasePath(
        channel: UpdateChannel,
        ipa: Boolean = AppUpdaterPlatform.installsViaSideloader,
    ): String = when (channel) {
        // The IPA lands after the APK, so iOS has to look past a latest release that has none yet.
        UpdateChannel.STABLE -> if (ipa) "releases?per_page=20" else "releases/latest"
        UpdateChannel.BETA -> "releases?per_page=100"
    }

    internal fun selectUpdate(
        responseBody: String,
        channel: UpdateChannel,
        supportedAbis: List<String>,
        useApiAssetUrl: Boolean = UpdaterConfig.TOKEN.isNotBlank(),
        ipa: Boolean = AppUpdaterPlatform.installsViaSideloader,
        installedVersion: String = InstalledVersion.name,
    ): AppUpdate? {
        val releases = if (channel == UpdateChannel.STABLE && !ipa) {
            listOf(json.decodeFromString<GitHubReleaseDto>(responseBody))
        } else {
            json.decodeFromString<List<GitHubReleaseDto>>(responseBody)
        }
        val eligible = ReleaseSelector.eligibleReleases(releases, channel)
        val update = eligible.firstNotNullOfOrNull { release ->
            val asset = if (ipa) {
                release.assets.firstOrNull { it.name.endsWith(".ipa", ignoreCase = true) }
            } else {
                chooseBestApkAsset(release.assets, supportedAbis)
            } ?: return@firstNotNullOfOrNull null
            val tag = release.tagName?.takeIf { VersionUtils.parse(it) != null }
                ?: release.name.orEmpty()
            AppUpdate(
                tag = tag,
                title = release.name?.takeIf { it.isNotBlank() } ?: tag,
                notes = release.body.orEmpty(),
                releaseUrl = release.htmlUrl,
                assetName = asset.name,
                // A sideloader fetches the IPA itself, so it needs the public URL, never the API one.
                assetUrl = assetDownloadUrl(asset, useApiAssetUrl && !ipa),
                assetSizeBytes = asset.size,
                build = VersionUtils.buildFromNotes(release.body),
            )
        }
        if (ipa) {
            val latest = eligible.firstOrNull()
            val latestTag = latest?.tagName?.takeIf { VersionUtils.parse(it) != null } ?: latest?.name
            if (latestTag != null &&
                VersionUtils.isRemoteNewer(latestTag, installedVersion) &&
                (update == null || !VersionUtils.isRemoteNewer(update.tag, installedVersion))
            ) {
                throw IosBuildPendingException(latestTag, installedVersion)
            }
        }
        return update
    }

    private fun assetDownloadUrl(asset: GitHubAssetDto, useApiAssetUrl: Boolean): String =
        if (useApiAssetUrl && asset.id != null) {
            "$GITHUB_API_BASE/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/assets/${asset.id}"
        } else {
            asset.browserDownloadUrl
        }

    private fun chooseBestApkAsset(
        assets: List<GitHubAssetDto>,
        supportedAbis: List<String>,
    ): GitHubAssetDto? {
        val apkAssets = assets.filter { asset ->
            asset.name.endsWith(".apk", ignoreCase = true) ||
                asset.contentType == "application/vnd.android.package-archive"
        }
        for (abi in supportedAbis) {
            apkAssets.firstOrNull { it.name.contains(abi, ignoreCase = true) }?.let { return it }
        }
        return apkAssets.firstOrNull { asset ->
            val name = asset.name.lowercase()
            name.contains("universal") || name.contains("all")
        } ?: apkAssets.firstOrNull()
    }
}
