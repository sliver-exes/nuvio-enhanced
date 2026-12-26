package com.nuvio.app.features.rclone

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Cloud files are read-only (spec: native/rclone, user decision 2026-12-26). The bridge sends nothing to rclone
 * that this policy has not accepted, so there is no delete, move, copy, upload or config-edit call to reach.
 */
internal object RcloneRpcPolicy {
    const val VERSION = "core/version"
    const val LIST_REMOTES = "config/listremotes"
    const val LIST = "operations/list"
    const val STAT = "operations/stat"
    const val SERVE_START = "serve/start"
    const val SERVE_STOP = "serve/stop"
    const val SERVE_LIST = "serve/list"

    // Read-only: names the features of a backend. The index asks it whether the backend lists recursively (ListR).
    const val FSINFO = "operations/fsinfo"

    // Read-only; the bridge's own start-up check uses it to confirm the transactions-per-second limit.
    const val OPTIONS_GET = "options/get"

    // Internal only: the bridge calls it to unlock an encrypted rclone.conf. It is not in [allowedMethods], so
    // nothing that goes through RcloneBridge.rpc can reach it.
    const val CONFIG_UNLOCK = "config/unlock"

    // Internal only, like CONFIG_UNLOCK: a garbage collection, used when the library has no FreeOSMemory export.
    const val CORE_GC = "core/gc"

    val allowedMethods: Set<String> = setOf(
        VERSION, LIST_REMOTES, LIST, STAT, FSINFO, SERVE_START, SERVE_STOP, SERVE_LIST, OPTIONS_GET,
    )

    const val MAX_LIST_DEPTH = 8

    // Listing options that only change what is returned. showHash, showEncrypted, metadata and hashTypes stay out.
    private val listOptionKeys = setOf("recurse", "noModTime", "noMimeType", "dirsOnly", "filesOnly")

    // "remote:path" with a remote from rclone.conf. No ":backend:" syntax and no "name,option=value:" overrides.
    private val remoteName = Regex("[A-Za-z0-9_.+@][A-Za-z0-9_.+@ -]*")
    private val serverId = Regex("http-[0-9a-f]{8}")

    fun validate(method: String, input: JsonObject) {
        if (method !in allowedMethods) reject(method, "not on the read-only allowlist")
        // The one underscore parameter allowed: operations/list takes `_config` with a MaxDepth (the index's slices).
        input.keys.firstOrNull { it.startsWith("_") && !(it == "_config" && method == LIST) }
            ?.let { reject(method, "parameter $it is not allowed") }
        when (method) {
            VERSION, LIST_REMOTES, SERVE_LIST, OPTIONS_GET -> keys(method, input, required = emptySet())
            LIST, STAT -> {
                keys(method, input, required = setOf("fs", "remote"), optional = if (method == LIST) setOf("opt", "_config") else setOf("opt"))
                checkFs(method, string(method, input, "fs"))
                checkPath(method, string(method, input, "remote"))
                input["opt"]?.let { checkListOptions(method, it) }
                input["_config"]?.let { checkListConfig(method, it) }
            }
            FSINFO -> {
                keys(method, input, required = setOf("fs"))
                checkFs(method, string(method, input, "fs"))
            }
            SERVE_START -> {
                // Everything else (type, address, credentials, read-only) is chosen by the bridge.
                keys(method, input, required = setOf("fs"))
                checkFs(method, string(method, input, "fs"))
            }
            SERVE_STOP -> {
                keys(method, input, required = setOf("id"))
                if (!serverId.matches(string(method, input, "id"))) reject(method, "invalid server id")
            }
        }
    }

    private fun reject(method: String, reason: String): Nothing = throw RcloneRejectedException(method, reason)

    private fun keys(method: String, input: JsonObject, required: Set<String>, optional: Set<String> = emptySet()) {
        required.firstOrNull { it !in input }?.let { reject(method, "missing parameter $it") }
        input.keys.firstOrNull { it !in required && it !in optional }
            ?.let { reject(method, "parameter $it is not allowed") }
    }

    private fun string(method: String, input: JsonObject, key: String): String {
        val value = input[key] as? JsonPrimitive
        if (value == null || !value.isString) reject(method, "parameter $key must be a string")
        return value.content
    }

    private fun checkFs(method: String, fs: String) {
        val colon = fs.indexOf(':')
        if (colon <= 0 || !remoteName.matches(fs.substring(0, colon))) reject(method, "fs must be remote:path")
        checkPath(method, fs.substring(colon + 1))
    }

    private fun checkPath(method: String, path: String) {
        if ('\u0000' in path) reject(method, "invalid path")
        if (path.split('/', '\\').any { it == ".." }) reject(method, "path must stay inside the remote")
    }

    // `_config` of operations/list: MaxDepth (a small whole number: how deep one listing goes) and the three limits
    // that keep an unreachable backend from holding a call for minutes: ConnectTimeout and Timeout ("15s" style
    // durations, at most 3 digits of seconds) and LowLevelRetries (0 to 3). Nothing else can be set per call.
    private val durationText = Regex("[1-9][0-9]{0,2}s")
    private val configKeys = setOf("MaxDepth", "ConnectTimeout", "Timeout", "LowLevelRetries")

    private fun checkListConfig(method: String, config: JsonElement) {
        val block = config as? JsonObject ?: reject(method, "_config must be an object")
        if (block.isEmpty() || !configKeys.containsAll(block.keys)) {
            reject(method, "_config may only set MaxDepth, ConnectTimeout, Timeout or LowLevelRetries")
        }
        block["MaxDepth"]?.let {
            val depth = (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.intOrNull
            if (depth == null || depth !in 1..MAX_LIST_DEPTH) reject(method, "MaxDepth must be 1 to $MAX_LIST_DEPTH")
        }
        for (key in listOf("ConnectTimeout", "Timeout")) {
            block[key]?.let {
                val text = (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content
                if (text == null || !durationText.matches(text)) reject(method, "$key must be a duration such as 15s")
            }
        }
        block["LowLevelRetries"]?.let {
            val retries = (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.intOrNull
            if (retries == null || retries !in 0..3) reject(method, "LowLevelRetries must be 0 to 3")
        }
    }

    private fun checkListOptions(method: String, opt: JsonElement) {
        val options = opt as? JsonObject ?: reject(method, "opt must be an object")
        options.forEach { (key, value) ->
            if (key !in listOptionKeys) reject(method, "list option $key is not allowed")
            if ((value as? JsonPrimitive)?.booleanOrNull == null) reject(method, "list option $key must be true or false")
        }
    }
}
