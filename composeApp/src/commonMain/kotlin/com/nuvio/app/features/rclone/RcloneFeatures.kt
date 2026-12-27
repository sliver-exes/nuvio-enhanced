package com.nuvio.app.features.rclone

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** The two backend features the listings care about, read from `operations/fsinfo` (its `Features` map, named as in rclone's fs.Features). */
internal class RemoteFeatures(val listR: Boolean, val slowModTime: Boolean)

internal object RcloneFeatures {
    fun parse(reply: String): RemoteFeatures {
        val features = Json.parseToJsonElement(reply).jsonObject["Features"]?.jsonObject
        fun flag(name: String) = features?.get(name)?.jsonPrimitive?.booleanOrNull == true
        return RemoteFeatures(listR = flag("ListR"), slowModTime = flag("SlowModTime"))
    }

    /**
     * Whether a listing leaves modification times out (`noModTime`). rclone sets `SlowModTime` for a backend where
     * "calling ModTime() generally takes an extra transaction" (fs/features.go, v1.76.0; s3 sets it, backend/s3/s3.go),
     * and lsjson reads the time per file unless NoModTime is set (fs/operations/lsjson.go:182). Under the 12 tps limit
     * an extra call per file would make a big folder crawl, so such a backend lists without times. When the features
     * could not be read, times are left out too: that is the cheap, safe side.
     */
    fun skipModTime(features: RemoteFeatures?): Boolean = features == null || features.slowModTime
}

/** `operations/fsinfo` once per remote for the life of one bridge (a new config means a new bridge). Failures are not cached. */
internal class RemoteFeatureCache(private val fetch: suspend (String) -> String) {
    private val lock = SynchronizedObject()
    private val known = HashMap<String, RemoteFeatures>()

    suspend fun of(remote: String): RemoteFeatures? {
        synchronized(lock) { known[remote] }?.let { return it }
        val found = try {
            RcloneFeatures.parse(fetch(remote))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        synchronized(lock) { known[remote] = found }
        return found
    }

    /** A re-imported config can point a name at other storage: what was read for it is stale. */
    fun clear() = synchronized(lock) { known.clear() }

    companion object {
        fun forBridge(bridge: RcloneBridge, timeoutMs: Long = 30_000L) = RemoteFeatureCache { remote ->
            bridge.rpcWithin(RcloneRpcPolicy.FSINFO, buildJsonObject { put("fs", "$remote:") }.toString(), timeoutMs)
        }
    }
}
