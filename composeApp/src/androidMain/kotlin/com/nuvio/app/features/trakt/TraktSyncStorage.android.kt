package com.nuvio.app.features.trakt

import android.content.Context
import android.content.SharedPreferences
import com.nuvio.app.core.logging.InAppLogger
import com.nuvio.app.core.storage.ProfileScopedKey
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

internal actual object TraktSyncStorage {
    private const val PREFERENCES_NAME = "nuvio_trakt_sync"
    private const val PAYLOAD_KEY = "trakt_sync_snapshot"
    private const val PLAYBACK_KEY = "trakt_sync_playback"
    private const val MAPPINGS_PREFERENCES_NAME = "nuvio_trakt_episode_mappings"
    private const val MAPPINGS_KEY = "trakt_episode_mappings"

    // fork:perf:trakt-snapshot-file - the watched-history snapshot and the episode mappings are multi-MB JSON. They
    // live in files written on a worker thread: SharedPreferences keeps every value resident and rewrites the whole
    // XML file on each apply(), which Activity.onStop then waits for. Old preference values are read once and
    // dropped on the first save (migration).
    private const val DIRECTORY = "trakt_sync"
    private var directory: File? = null
    private val inFlight = ConcurrentHashMap<String, String>()
    private val writer = Executors.newSingleThreadExecutor { task ->
        Thread(task, "trakt-sync-storage").apply { isDaemon = true }
    }

    private fun fileName(key: String) = key.replace(Regex("[^A-Za-z0-9_.-]"), "_") + ".json"

    private fun readBlob(key: String, legacy: SharedPreferences?): String? {
        inFlight[key]?.let { return it }
        val file = directory?.resolve(fileName(key))
        if (file != null && file.isFile) {
            runCatching { file.readText() }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return legacy?.getString(key, null)
    }

    private fun writeBlob(key: String, payload: String, legacy: SharedPreferences?) {
        val dir = directory
        if (dir == null) {
            legacy?.edit()?.putString(key, payload)?.apply()
            return
        }
        inFlight[key] = payload
        writer.execute {
            try {
                dir.mkdirs()
                val target = dir.resolve(fileName(key))
                val temporary = dir.resolve(".${target.name}.tmp")
                java.io.FileOutputStream(temporary).use { out ->
                    out.write(payload.toByteArray(Charsets.UTF_8))
                    out.fd.sync() // on disk before the rename, so a power cut cannot leave an empty file
                }
                if (!temporary.renameTo(target)) {
                    temporary.copyTo(target, overwrite = true)
                    temporary.delete()
                }
                // The old preference value goes only once the new file reads back whole.
                if (legacy?.contains(key) == true && target.readText() == payload) legacy.edit().remove(key).apply()
            } catch (e: Exception) {
                // The previous file (and the legacy value) stay; the next save tries again.
                InAppLogger.warn("TraktSyncStorage", "writing $key failed: ${e.javaClass.simpleName}")
            }
            inFlight.remove(key, payload)
        }
    }

    private fun removeBlob(key: String, legacy: SharedPreferences?) {
        inFlight.remove(key)
        val dir = directory
        writer.execute { dir?.resolve(fileName(key))?.delete() }
        legacy?.edit()?.remove(key)?.apply()
    }

    private var preferences: SharedPreferences? = null
    private var mappingPreferences: SharedPreferences? = null

    fun initialize(context: Context) {
        directory = context.filesDir.resolve(DIRECTORY)
        preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
        mappingPreferences = context.getSharedPreferences(MAPPINGS_PREFERENCES_NAME, Context.MODE_PRIVATE)
    }

    actual fun loadPayload(profileId: Int): String? =
        readBlob(ProfileScopedKey.of(PAYLOAD_KEY, profileId), preferences)

    actual fun savePayload(profileId: Int, payload: String) {
        writeBlob(ProfileScopedKey.of(PAYLOAD_KEY, profileId), payload, preferences)
        preferences?.edit()?.remove(ProfileScopedKey.of(PLAYBACK_KEY, profileId))?.apply()
    }

    actual fun loadPlayback(profileId: Int): String? =
        preferences?.getString(ProfileScopedKey.of(PLAYBACK_KEY, profileId), null)

    actual fun savePlayback(profileId: Int, payload: String) {
        preferences?.edit()?.putString(ProfileScopedKey.of(PLAYBACK_KEY, profileId), payload)?.apply()
    }

    actual fun removeProfile(profileId: Int) {
        removeBlob(ProfileScopedKey.of(PAYLOAD_KEY, profileId), preferences)
        preferences?.edit()?.remove(ProfileScopedKey.of(PLAYBACK_KEY, profileId))?.apply()
        removeBlob(ProfileScopedKey.of(MAPPINGS_KEY, profileId), mappingPreferences)
    }

    actual fun loadEpisodeMappings(profileId: Int): String? =
        readBlob(ProfileScopedKey.of(MAPPINGS_KEY, profileId), mappingPreferences)

    actual fun saveEpisodeMappings(profileId: Int, payload: String) {
        writeBlob(ProfileScopedKey.of(MAPPINGS_KEY, profileId), payload, mappingPreferences)
    }
}
