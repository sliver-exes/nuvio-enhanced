package com.nuvio.app.features.archive.formats

import com.nuvio.app.features.archive.ArchivePasswordProvider
import com.nuvio.app.features.livetv.LiveTvSecretStore
import com.nuvio.app.features.livetv.PlatformLiveTvSecrets

/**
 * Remembers archive passwords per site (the host of the download URL) in the secure store
 * (Keystore on Android, Keychain on iPhone). Newest first, at most [maxPerSite] per site.
 */
internal class ArchivePasswordMemory(
    private val store: LiveTvSecretStore = PlatformLiveTvSecrets,
    private val maxPerSite: Int = 5,
) {
    /** Host without `www.`, lower case; null when [url] has no host. */
    fun siteOf(url: String): String? {
        val afterScheme = url.substringAfter("://", url)
        val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        val host = authority.substringAfterLast('@').substringBefore(':').lowercase().removePrefix("www.")
        return host.ifEmpty { null }
    }

    fun candidates(site: String): List<String> =
        store.read(key(site))?.split(SEPARATOR)?.filter { it.isNotEmpty() } ?: emptyList()

    fun remember(site: String, password: String) {
        if (password.isEmpty() || SEPARATOR in password) return
        val updated = (listOf(password) + candidates(site).filter { it != password }).take(maxPerSite)
        store.write(key(site), updated.joinToString(SEPARATOR))
    }

    fun forget(site: String, password: String) {
        val rest = candidates(site).filter { it != password }
        store.write(key(site), rest.takeIf { it.isNotEmpty() }?.joinToString(SEPARATOR))
    }

    private fun key(site: String) = "archive.password.$site"

    private companion object {
        // Newline cannot be typed into a single-line password prompt, so it is a safe separator.
        const val SEPARATOR = "\n"
    }
}

/**
 * Answers libarchive-style password requests: the passwords remembered for [site] first, then [prompt]
 * (the dialog). Call [confirm] when the archive opened, so the password that worked is remembered.
 */
internal class RememberingPasswordProvider(
    private val site: String?,
    private val memory: ArchivePasswordMemory,
    private val prompt: ArchivePasswordProvider?,
) : ArchivePasswordProvider {
    private val remembered: List<String> = site?.let(memory::candidates) ?: emptyList()
    private var lastGiven: String? = null

    /** The attempt number the dialog saw last; remembered passwords are offered before the dialog and are not counted. */
    var promptAttempts = 0
        private set

    override fun password(archiveName: String, attempt: Int): String? {
        val index = attempt - 1
        if (index < remembered.size) {
            return remembered[index].also { lastGiven = it }
        }
        val dialog = prompt ?: return null
        promptAttempts = attempt - remembered.size
        return dialog.password(archiveName, promptAttempts)?.also { lastGiven = it }
    }

    /** The archive opened with the last password handed out: move it to the front of the site's list. */
    fun confirm() {
        val given = lastGiven ?: return
        if (site != null) memory.remember(site, given)
    }
}
