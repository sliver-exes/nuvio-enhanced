package com.nuvio.app.features.rclone

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * The one door to rclone: `rpc(method, json)` for the allowlisted rc calls ([RcloneRpcPolicy]), plus the
 * start-up that points rclone at an app-private config and turns on the 12 transactions per second limit.
 */
internal class RcloneBridge(
    private val engine: RcloneEngine,
    private val tpsLimit: Double = DEFAULT_TPS_LIMIT,
    private val randomBytes: (Int) -> ByteArray = ::secureRandomBytes,
    /** Called for every rc call: the idle timer of [RcloneIdleTracker] lives on it. */
    private val onActivity: () -> Unit = {},
) {
    private val detached = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val initLock = Mutex()
    private var ready = false

    /**
     * [configPath] is the rclone.conf in app-private storage. The limit is handed to the library before it starts,
     * because that is the only time rclone builds its limiter (see native/rclone/nuviorclone/core.go), and is then
     * read back with options/get. A mismatch is an error, not a warning.
     */
    suspend fun initialize(configPath: String, configPassword: String? = null) {
        initLock.withLock {
            if (ready) return
            withContext(Dispatchers.IO) {
                engine.initialize(configPath, tpsLimit)?.let { error("rclone did not start: $it") }
                // An encrypted config is unlocked before rclone reads it. The password must already be verified
                // (RcloneConfigCrypto): rclone exits the whole process when it cannot decrypt its config.
                configPassword?.let { unlockBlocking(it) }
                val options = Json.parseToJsonElement(call(RcloneRpcPolicy.OPTIONS_GET, JsonObject(emptyMap()))).jsonObject
                val active = options["main"]?.jsonObject?.get("TPSLimit")?.jsonPrimitive?.doubleOrNull
                check(active == tpsLimit) { "rclone tpslimit is $active, expected $tpsLimit" }
            }
            ready = true
        }
    }

    /** Hands the password of an encrypted rclone.conf to rclone (config/unlock). Not reachable through [rpc]. */
    suspend fun unlockConfig(password: String) = withContext(Dispatchers.IO) {
        check(ready) { "rclone is not initialized" }
        unlockBlocking(password)
    }

    private fun unlockBlocking(password: String) {
        call(RcloneRpcPolicy.CONFIG_UNLOCK, buildJsonObject { put("configPassword", password) })
    }

    /** Runs an allowlisted rc call and returns rclone's JSON output. */
    suspend fun rpc(method: String, json: String = "{}"): String = withContext(Dispatchers.IO) {
        rpcBlocking(method, json)
    }

    /**
     * [rpc] that gives up after [timeoutMs]. A native call cannot be interrupted: cancelling the caller leaves the
     * thread blocked inside rclone until the backend answers. So the call runs in a scope of its own and the caller
     * only waits for it, which frees the caller (and any lock it holds) at the deadline. The late answer is dropped.
     */
    /** What each remote's backend can do (ListR, SlowModTime), read once. */
    val features: RemoteFeatureCache = RemoteFeatureCache.forBridge(this)

    suspend fun rpcWithin(method: String, json: String, timeoutMs: Long): String {
        val call = detached.async { rpcBlocking(method, json) }
        return withTimeoutOrNull(timeoutMs) { call.await() } ?: run {
            // Nobody will read the result: observe it so a late error is not reported anywhere.
            call.invokeOnCompletion { }
            throw RcloneTimeoutException(method, timeoutMs)
        }
    }

    /**
     * [rpcWithin] for the list calls of the index, as an rclone job, so a deadline or a cancel really stops the work.
     * `_async: true` makes librclone start the call as a background job and answer with its id at once
     * (fs/rc/jobs/job.go NewJob, isAsync branch, v1.76.0; librclone.RPC runs every call through jobs.NewJob). The job
     * is polled with job/status (a bookkeeping call, no backend transaction, so no tpslimit token) and, on the
     * deadline or when the caller is cancelled, ended with job/stop, which cancels the job's context (job.go
     * rcJobStop -> job.Stop) so the backend listing is abandoned instead of running on. Returns what the call would
     * have returned synchronously. A reply longer than [maxChars] is not parsed: it is returned as it is, so the
     * caller can tell that the answer was too big without a second copy of it in memory.
     * [method] must be on the read-only allowlist and passes [RcloneRpcPolicy.validate] as usual; `_async` is added
     * by the bridge after that check and cannot be sent through [rpc].
     */
    suspend fun jobWithin(
        method: String,
        json: String,
        timeoutMs: Long,
        maxChars: Int = Int.MAX_VALUE,
        /** Poll gap of job/status: starts at [pollMinMs] and doubles up to [pollMaxMs]. The quiet index polls slower than a browse. */
        pollMinMs: Long = POLL_MIN_MS,
        pollMaxMs: Long = POLL_MAX_MS,
    ): String {
        // Not cancellable: a cancel that lands right after rclone accepted the job must still reach the stop below, or the
        // listing keeps running in rclone with nobody waiting for it (sim run 52159512995: two list jobs open at once).
        val id = withContext(NonCancellable + Dispatchers.IO) { startJob(method, json) }
        try {
            return withTimeoutOrNull(timeoutMs) { awaitJob(method, id, maxChars, pollMinMs, pollMaxMs) } ?: run {
                stopJob(id)
                throw RcloneTimeoutException(method, timeoutMs)
            }
        } catch (e: CancellationException) {
            stopJob(id)
            throw e
        }
    }

    private fun startJob(method: String, json: String): Long {
        check(ready) { "rclone is not initialized" }
        if (method != RcloneRpcPolicy.LIST && method != RcloneRpcPolicy.STAT) throw RcloneRejectedException(method, "not a call that runs as a job")
        val input = parse(method, json)
        RcloneRpcPolicy.validate(method, input)
        val reply = Json.parseToJsonElement(call(method, JsonObject(input + ("_async" to JsonPrimitive(true))))).jsonObject
        return reply["jobid"]?.jsonPrimitive?.longOrNull ?: error("rclone did not report a job id")
    }

    private suspend fun awaitJob(method: String, id: Long, maxChars: Int, pollMinMs: Long, pollMaxMs: Long): String {
        val request = buildJsonObject { put("jobid", id) }
        var wait = pollMinMs
        while (true) {
            val text = withContext(Dispatchers.IO) { call(JOB_STATUS, request) }
            // A running job has no output yet, so its answer is small: a huge one is a finished job with a huge output.
            if (text.length > maxChars) return text
            val status = Json.parseToJsonElement(text).jsonObject
            if (status["finished"]?.jsonPrimitive?.booleanOrNull == true) {
                if (status["success"]?.jsonPrimitive?.booleanOrNull == true) return (status["output"] ?: JsonObject(emptyMap())).toString()
                val message = (status["error"] as? JsonPrimitive)?.content.orEmpty()
                // rclone reports fs.ErrorDirNotFound with HTTP 404 when called synchronously (rc.Error, fs/rc/params.go:316);
                // a job only keeps the text (Job.Error), so the same error is recognised by its text (fs/fs.go:36).
                val code = if (message.contains(DIR_NOT_FOUND, ignoreCase = true)) 404 else 500
                throw RcloneRpcException(method, code, RcloneRedact.redact(message.ifEmpty { "no error text" }).take(300))
            }
            delay(wait)
            wait = minOf(wait * 2, pollMaxMs)
        }
    }

    private suspend fun stopJob(id: Long) {
        withContext(NonCancellable + Dispatchers.IO) {
            // The job may have ended or expired in the meantime ("job not found"): nothing left to stop.
            runCatching { call(JOB_STOP, buildJsonObject { put("jobid", id) }) }
        }
    }

    /** The remote names rclone reads from its (unlocked) config: config/listremotes. */
    suspend fun remoteNames(): List<String> {
        val reply = Json.parseToJsonElement(rpc(RcloneRpcPolicy.LIST_REMOTES)).jsonObject
        return reply["remotes"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
    }

    /**
     * Returns freed memory to the system after the servers were stopped. Uses the library's FreeOSMemory export,
     * or an rc garbage collection when the library predates it. Reports which one ran.
     */
    suspend fun trimMemory(): String = withContext(Dispatchers.IO) {
        check(ready) { "rclone is not initialized" }
        if (runCatching { engine.freeMemory() }.getOrDefault(false)) {
            "free-os-memory"
        } else {
            call(RcloneRpcPolicy.CORE_GC, JsonObject(emptyMap()))
            "gc"
        }
    }

    /** Starts a read-only server for [fs] ("remote:path") on 127.0.0.1 with fresh random credentials. */
    suspend fun startServer(fs: String): RcloneServer = withContext(Dispatchers.IO) { startServerBlocking(fs) }

    /** [startServer] with the same deadline rule as [rpcWithin]: connecting to a dead remote must not hold the caller. */
    suspend fun startServerWithin(fs: String, timeoutMs: Long): RcloneServer {
        val call = detached.async { startServerBlocking(fs) }
        return withTimeoutOrNull(timeoutMs) { call.await() } ?: run {
            call.invokeOnCompletion { }
            throw RcloneTimeoutException(RcloneRpcPolicy.SERVE_START, timeoutMs)
        }
    }

    suspend fun stopServer(id: String) {
        rpc(RcloneRpcPolicy.SERVE_STOP, buildJsonObject { put("id", id) }.toString())
    }

    internal fun rpcBlocking(method: String, json: String): String {
        check(ready) { "rclone is not initialized" }
        val input = parse(method, json)
        RcloneRpcPolicy.validate(method, input)
        if (method == RcloneRpcPolicy.SERVE_START) {
            val server = startServerBlocking(input.getValue("fs").jsonPrimitive.content)
            return buildJsonObject {
                put("id", server.id)
                put("addr", server.baseUrl.removePrefix("http://").removeSuffix("/"))
                put("user", server.credentials.user)
                put("pass", server.credentials.password)
            }.toString()
        }
        return call(method, input)
    }

    private fun startServerBlocking(fs: String): RcloneServer {
        check(ready) { "rclone is not initialized" }
        val request = buildJsonObject { put("fs", fs) }
        RcloneRpcPolicy.validate(RcloneRpcPolicy.SERVE_START, request)
        val credentials = RcloneServeCredentials.random(randomBytes)
        val reply = Json.parseToJsonElement(
            call(RcloneRpcPolicy.SERVE_START, RcloneServe.startParams(fs, credentials)),
        ).jsonObject
        val id = reply["id"]?.jsonPrimitive?.content ?: error("rclone did not report a server id")
        val address = reply["addr"]?.jsonPrimitive?.content ?: error("rclone did not report a server address")
        return try {
            RcloneServer(id, RcloneServe.baseUrl(address), credentials)
        } catch (e: IllegalArgumentException) {
            call(RcloneRpcPolicy.SERVE_STOP, buildJsonObject { put("id", id) })
            throw e
        }
    }

    private fun parse(method: String, json: String): JsonObject = try {
        Json.parseToJsonElement(json) as? JsonObject ?: throw RcloneRejectedException(method, "input must be a JSON object")
    } catch (e: SerializationException) {
        throw RcloneRejectedException(method, "input is not valid JSON")
    }

    private fun call(method: String, input: JsonObject): String {
        onActivity()
        val result = engine.call(method, input.toString())
        if (result.status != 200) throw RcloneRpcException(method, result.status, errorText(result.output))
        return result.output
    }

    private fun errorText(output: String): String = try {
        (Json.parseToJsonElement(output).jsonObject["error"] as? JsonPrimitive)?.content?.let { RcloneRedact.redact(it) }?.take(300) ?: "no error text"
    } catch (e: IllegalArgumentException) {
        "unreadable error"
    }

    companion object {
        /** Dropbox and similar remotes rate-limit hard; every list, stat and streamed request shares this budget. */
        const val DEFAULT_TPS_LIMIT = 12.0

        // Internal like config/unlock: used only by [jobWithin], not on the allowlist, so [rpc] cannot reach them.
        private const val JOB_STATUS = "job/status"
        private const val JOB_STOP = "job/stop"
        private const val POLL_MIN_MS = 20L
        private const val POLL_MAX_MS = 200L

        /** The text of rclone's fs.ErrorDirNotFound (fs/fs.go:36, v1.76.0). */
        const val DIR_NOT_FOUND = "directory not found"

        /** Null when this build has no rclone library (for example an ABI that is not packaged). */
        fun createOrNull(tpsLimit: Double = DEFAULT_TPS_LIMIT, onActivity: () -> Unit = {}): RcloneBridge? =
            createRcloneEngine()?.let { RcloneBridge(it, tpsLimit, onActivity = onActivity) }
    }
}
