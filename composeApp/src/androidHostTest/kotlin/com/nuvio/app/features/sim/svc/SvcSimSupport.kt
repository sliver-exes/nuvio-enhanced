package com.nuvio.app.features.sim.svc

import com.nuvio.app.features.addons.AddonHttpClientProvider
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.File
import java.lang.reflect.Modifier
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/*
 * The HTTP-tier simulation harness (part C of SIM-ALL-SPEC): Nuvio's real Kotlin code for Trakt, addon search, addon
 * streams and the web resolver, against local mock servers started inside the test. Nothing here is an app change:
 *  - the servers are plain JDK HttpServers, scripted per test;
 *  - the Trakt code has "https://api.trakt.tv" as a constant in six files, so the one OkHttp client every app request
 *    goes through (AddonPlatform.android.kt: AddonHttpClientProvider.client, read per request in get()) is swapped for a
 *    copy with one more interceptor that sends api.trakt.tv (and every other non-loopback host) to the mock. The gate
 *    (ServiceGates) and all request building run on the original URL, as in the app. See SimHttp.
 * Scenarios that fail on the current code are KnownBug skips: the body must fail with an assertion, the line goes to
 * composeApp/build/sim-svc/report.txt (and SIM-C.md); when the body passes the bug is fixed and the test fails to say
 * the marker has to go.
 */

/** One request the mock saw. Header names are lower case; [path] has no query. */
internal class SimRequest(
    val method: String,
    val path: String,
    val query: String?,
    val headers: Map<String, String>,
    val body: String,
) {
    fun header(name: String): String? = headers[name.lowercase()]
    override fun toString(): String = "$method $path${query?.let { "?$it" }.orEmpty()}"
}

/** What a mock answers. [drop] closes the connection without an answer (the app sees a transport failure). */
internal class SimReply(
    val status: Int = 200,
    val body: String = "",
    val headers: Map<String, String> = emptyMap(),
    val bytes: ByteArray? = null,
    val delayMs: Long = 0L,
    val drop: Boolean = false,
) {
    companion object {
        fun json(body: String, status: Int = 200, headers: Map<String, String> = emptyMap(), delayMs: Long = 0L) =
            SimReply(status, body, headers + ("Content-Type" to "application/json"), delayMs = delayMs)

        fun status(status: Int, headers: Map<String, String> = emptyMap()) = SimReply(status, "{}", headers + ("Content-Type" to "application/json"))

        fun html(body: String, status: Int = 200) = SimReply(status, body, mapOf("Content-Type" to "text/html; charset=utf-8"))

        fun drop() = SimReply(drop = true)
    }
}

internal class SimServer(val host: String = "127.0.0.1") : AutoCloseable {
    private val http: HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getByName(host), 0), 0)
    private val exact = ConcurrentHashMap<String, (SimRequest) -> SimReply>()
    private val prefixes = CopyOnWriteArrayList<Triple<String, String, (SimRequest) -> SimReply>>()

    val requests = CopyOnWriteArrayList<SimRequest>()

    /** "METHOD path -> status" for every request this server answered, in order (a failed test prints it). */
    val answered = CopyOnWriteArrayList<String>()

    @Volatile
    var fallback: (SimRequest) -> SimReply = { SimReply.status(404) }

    val port: Int get() = http.address.port
    val base: String get() = "http://$host:$port"

    init {
        http.executor = Executors.newCachedThreadPool { runnable -> Thread(runnable, "sim-svc-http").also { it.isDaemon = true } }
        http.createContext("/") { exchange -> serve(exchange) }
        http.start()
    }

    /** Answers [method] [path] (exact, no query); a later call for the same route replaces the earlier handler. */
    fun on(method: String, path: String, handler: (SimRequest) -> SimReply) {
        exact["${method.uppercase()} $path"] = handler
    }

    fun on(method: String, path: String, reply: SimReply) = on(method, path) { reply }

    /** Answers every [method] request whose path starts with [prefix] and has no exact route. */
    fun onPrefix(method: String, prefix: String, handler: (SimRequest) -> SimReply) {
        prefixes += Triple(method.uppercase(), prefix, handler)
    }

    fun requestsTo(method: String, path: String): List<SimRequest> =
        requests.filter { it.method.equals(method, ignoreCase = true) && it.path == path }

    fun count(method: String, path: String): Int = requestsTo(method, path).size

    private fun serve(exchange: HttpExchange) {
        try {
            val body = exchange.requestBody.use { it.readBytes() }.toString(Charsets.UTF_8)
            val headers = exchange.requestHeaders.entries.associate { (name, values) -> name.lowercase() to values.joinToString(",") }
            val uri = exchange.requestURI
            val request = SimRequest(exchange.requestMethod.uppercase(), uri.rawPath ?: "/", uri.rawQuery, headers, body)
            requests += request
            val handler = exact["${request.method} ${request.path}"]
                ?: prefixes.firstOrNull { (method, prefix, _) -> method == request.method && request.path.startsWith(prefix) }?.third
                ?: fallback
            val reply = try {
                handler(request)
            } catch (error: Throwable) {
                SimReply(500, "sim handler failed: $error")
            }
            answered += "${request.method} ${request.path} -> ${if (reply.drop) "dropped" else reply.status}"
            if (reply.delayMs > 0) Thread.sleep(reply.delayMs)
            if (reply.drop) {
                exchange.close()
                return
            }
            val payload = reply.bytes ?: reply.body.toByteArray(Charsets.UTF_8)
            reply.headers.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
            val noBody = payload.isEmpty() || request.method == "HEAD" || reply.status == 204
            exchange.sendResponseHeaders(reply.status, if (noBody) -1L else payload.size.toLong())
            if (!noBody) exchange.responseBody.use { it.write(payload) }
        } catch (error: Throwable) {
            runCatching { exchange.close() }
        } finally {
            runCatching { exchange.close() }
        }
    }

    override fun close() {
        http.stop(0)
    }
}

/**
 * Sends the app's HTTP calls to the mocks. AddonHttpClientProvider.get() hands out a private static `client`
 * (AddonPlatform.android.kt:112-118); SimHttp swaps it for a copy with one more application interceptor:
 * a host in [hostPorts] goes to that local port with its path unchanged, any other non-loopback host goes to
 * [offsitePort] under /_offsite/<host>/..., so a test never reaches the internet. Loopback hosts pass through.
 */
internal object SimHttp {
    private var original: OkHttpClient? = null

    /** The client install() put in place; [stillInstalled] tells whether anything replaced it since. */
    @Volatile
    private var installed: OkHttpClient? = null

    /** "METHOD host+path -> code" for every call that went through the sim interceptor, in order. */
    val calls = CopyOnWriteArrayList<String>()

    fun stillInstalled(): Boolean = installed != null && field.get(owner()) === installed

    /** One line for a failure message: whether the mock client is still the app's client, what went through it, what the mock answered. */
    fun diagnostics(server: SimServer): String =
        "simClientInstalled=${stillInstalled()} interceptor=[${calls.joinToString("; ")}] server=[${server.answered.joinToString("; ")}]"

    private val field by lazy {
        AddonHttpClientProvider::class.java.getDeclaredField("client").also { it.isAccessible = true }
    }

    private fun owner(): Any? = if (Modifier.isStatic(field.modifiers)) null else AddonHttpClientProvider

    fun install(hostPorts: Map<String, Int>, offsitePort: Int?) {
        val current = original ?: (field.get(owner()) as OkHttpClient).also { original = it }
        val rewrite = object : Interceptor {
            override fun intercept(chain: Interceptor.Chain): Response {
                val request = chain.request()
                val host = request.url.host
                val port = hostPorts[host]
                val rewritten = when {
                    port != null -> request.url.newBuilder().scheme("http").host("127.0.0.1").port(port).build()
                    host == "localhost" || host.startsWith("127.") -> return chain.proceed(request)
                    offsitePort != null -> request.url.newBuilder()
                        .scheme("http").host("127.0.0.1").port(offsitePort)
                        .encodedPath("/_offsite/$host" + request.url.encodedPath)
                        .build()
                    else -> return chain.proceed(request)
                }
                val label = "${request.method} $host${request.url.encodedPath}"
                return try {
                    chain.proceed(request.newBuilder().url(rewritten).header("X-Sim-Host", host).build())
                        .also { calls += "$label -> ${it.code}" }
                } catch (error: Throwable) {
                    calls += "$label -> ${error.javaClass.simpleName}"
                    throw error
                }
            }
        }
        calls.clear()
        installed = current.newBuilder().addInterceptor(rewrite).build()
        field.set(owner(), installed)
    }

    fun restore() {
        val saved = original ?: return
        field.set(owner(), saved)
        original = null
        installed = null
    }
}

/**
 * A scenario that fails on the current code. The body must fail with an assertion; the test then passes and the line
 * goes to the report. When the body passes the bug is fixed: the test fails so that the marker is removed.
 */
internal object KnownBug {
    private val report: File by lazy {
        File(System.getProperty("user.dir"), "build/sim-svc/report.txt").also { it.parentFile.mkdirs() }
    }

    fun expect(id: String, cause: String, body: () -> Unit) {
        val failure = try {
            body()
            null
        } catch (error: AssertionError) {
            error
        }
        if (failure == null) {
            throw AssertionError("KnownBug $id no longer reproduces ($cause): remove the KnownBug wrapper and its line in SIM-C.md")
        }
        val line = "KNOWNBUG $id reproduces | $cause | ${failure.message?.lineSequence()?.firstOrNull().orEmpty()}"
        println(line)
        runCatching { report.appendText(line + "\n") }
    }
}

internal fun <T> List<T>.after(index: Int): List<T> = if (index >= size) emptyList() else subList(index, size)
