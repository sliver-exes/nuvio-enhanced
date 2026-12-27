package com.nuvio.app.features.rclone

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/** Where cached listings live. The app uses its file cache; tests use memory. */
internal interface RcloneTextStore {
    fun read(path: String): String?
    fun write(path: String, text: String)
}

@Serializable
private data class CachedVideo(val n: String, val s: Long)

@Serializable
private data class CachedFile(val n: String, val s: Long, val t: Long = 0L)

@Serializable
private data class CachedFolder(
    val remote: String,
    val path: String,
    val savedAt: Long,
    val folders: List<String>,
    val videos: List<CachedVideo>,
    val subtitles: List<String>,
    val images: List<String> = emptyList(),
    val nfos: List<String> = emptyList(),
    val files: List<CachedFile>? = null,
)

/** A listing read from disk, with how old it is. */
internal class CachedListing(val folder: RcloneFolder, val ageMs: Long)

/**
 * One file per remote and folder, so opening a folder again inside [ttlMs] costs no remote call. Pull to refresh
 * skips the read and overwrites the file. Corrupt or foreign files read as a miss.
 */
internal class RcloneListCache(
    private val store: RcloneTextStore,
    private val now: () -> Long,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    /** Changes when a different rclone.conf is imported, which orphans every file of the old one. */
    private val namespace: String = "",
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun read(remote: String, path: String): CachedListing? {
        val text = store.read(fileFor(remote, path))?.takeIf { it.isNotBlank() } ?: return null
        val cached = try {
            json.decodeFromString<CachedFolder>(text)
        } catch (e: IllegalArgumentException) {
            return null
        }
        if (cached.remote != remote || cached.path != path) return null
        val age = now() - cached.savedAt
        if (age < 0 || age >= ttlMs) return null
        return CachedListing(
            RcloneFolder(cached.folders, cached.videos.map { RcloneVideo(it.n, it.s) }, cached.subtitles, cached.images, cached.nfos, cached.files?.map { RcloneFile(it.n, it.s, it.t) }),
            age,
        )
    }

    fun write(remote: String, path: String, folder: RcloneFolder) {
        val payload = CachedFolder(
            remote = remote,
            path = path,
            savedAt = now(),
            folders = folder.folders,
            videos = folder.videos.map { CachedVideo(it.name, it.size) },
            subtitles = folder.subtitles,
            images = folder.images,
            nfos = folder.nfos,
            files = folder.files?.map { CachedFile(it.name, it.size, it.modTimeMs) },
        )
        store.write(fileFor(remote, path), json.encodeToString(CachedFolder.serializer(), payload))
    }

    internal fun fileFor(remote: String, path: String): String = "rclone/list/${fnv1a64("$namespace|$remote:$path")}.json"

    companion object {
        const val DEFAULT_TTL_MS = 15 * 60 * 1000L

        internal fun fnv1a64(text: String): String {
            var hash = -0x340d631b7bdddcdbL // 0xcbf29ce484222325
            for (byte in text.encodeToByteArray()) {
                hash = hash xor (byte.toLong() and 0xff)
                hash *= 0x100000001b3L
            }
            return hash.toULong().toString(16).padStart(16, '0')
        }
    }
}
