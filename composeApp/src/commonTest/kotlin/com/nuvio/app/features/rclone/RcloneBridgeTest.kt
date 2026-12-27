package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private class FakeEngine(
    private val reportedTpsLimit: Double? = null,
    private val startError: String? = null,
    private val serveReply: String = """{"id":"http-0a1b2c3d","addr":"127.0.0.1:41873"}""",
) : RcloneEngine {
    var configPath: String? = null
    var tpsLimit: Double? = null
    val calls = mutableListOf<Pair<String, String>>()

    override fun initialize(configPath: String, tpsLimit: Double): String? {
        this.configPath = configPath
        this.tpsLimit = tpsLimit
        return startError
    }

    override fun call(method: String, input: String): RcloneEngineResult {
        calls += method to input
        return when (method) {
            "options/get" -> RcloneEngineResult(200, """{"main":{"TPSLimit":${reportedTpsLimit ?: tpsLimit}}}""")
            "serve/start" -> RcloneEngineResult(200, serveReply)
            "config/listremotes" -> RcloneEngineResult(200, """{"remotes":["box","vault"]}""")
            "operations/list" ->
                if ("fail:" in input) {
                    RcloneEngineResult(500, """{"error":"couldn't login","input":{"pass":"hunter2"}}""")
                } else {
                    RcloneEngineResult(200, """{"list":[]}""")
                }
            else -> RcloneEngineResult(200, "{}")
        }
    }
}

class RcloneBridgeTest {
    private val seeded: (Int) -> ByteArray = { size -> ByteArray(size) { (it + 1).toByte() } }

    private suspend fun ready(engine: FakeEngine = FakeEngine()) =
        RcloneBridge(engine, randomBytes = seeded).also { it.initialize("/private/rclone.conf") }

    @Test
    fun theDefaultLimitIsTwelveTransactionsPerSecond() {
        assertEquals(12.0, RcloneBridge.DEFAULT_TPS_LIMIT)
    }

    @Test
    fun theUserRangeNeverReachesZeroOrUnlimited() {
        assertEquals(12.0, RcloneBridge.DEFAULT_TPS_LIMIT)
        assertTrue(RcloneLibrary.MIN_TPS_LIMIT > 0.0, "0 would switch the limiter off (rclone tpslimit.go:18)")
        assertTrue(RcloneLibrary.MAX_TPS_LIMIT.isFinite())
        assertTrue(RcloneBridge.DEFAULT_TPS_LIMIT in RcloneLibrary.MIN_TPS_LIMIT..RcloneLibrary.MAX_TPS_LIMIT)
        assertEquals(12.0, RcloneUiState().tpsLimit)
    }

    @Test
    fun aBridgeBuiltWithoutALimitStartsRcloneAtTwelve() = runTest {
        val engine = FakeEngine()
        RcloneBridge(engine).initialize("/private/rclone.conf", configPassword = null)
        assertEquals(12.0, engine.tpsLimit)
    }

    @Test
    fun initializeStartsRcloneWithTheConfigAndTwelveTps() = runTest {
        val engine = FakeEngine()
        RcloneBridge(engine).initialize("/private/rclone.conf")
        assertEquals("/private/rclone.conf", engine.configPath)
        assertEquals(12.0, engine.tpsLimit)
        assertEquals(listOf("options/get"), engine.calls.map { it.first })
    }

    @Test
    fun aLimitThatIsNotActiveFailsInitialize() = runTest {
        val bridge = RcloneBridge(FakeEngine(reportedTpsLimit = 0.0))
        assertFailsWith<IllegalStateException> { bridge.initialize("/private/rclone.conf") }
    }

    @Test
    fun aLibraryThatDoesNotStartFailsInitialize() = runTest {
        val bridge = RcloneBridge(FakeEngine(startError = "config locked"))
        assertFailsWith<IllegalStateException> { bridge.initialize("/private/rclone.conf") }
    }

    @Test
    fun callsBeforeInitializeAreRefused() = runTest {
        val engine = FakeEngine()
        assertFailsWith<IllegalStateException> { RcloneBridge(engine).rpc("core/version") }
        assertTrue(engine.calls.isEmpty())
    }

    @Test
    fun aRejectedCallNeverReachesRclone() = runTest {
        val engine = FakeEngine()
        val bridge = ready(engine)
        engine.calls.clear()
        listOf(
            "operations/deletefile" to """{"fs":"d:","remote":"a.mkv"}""",
            "sync/sync" to "{}",
            "config/delete" to """{"name":"d"}""",
            "operations/list" to """{"fs":"/sdcard","remote":""}""",
            "operations/list" to "not json",
            "operations/list" to "[]",
        ).forEach { (method, json) ->
            assertFailsWith<RcloneRejectedException>("$method $json") { bridge.rpc(method, json) }
        }
        assertTrue(engine.calls.isEmpty())
    }

    @Test
    fun allowedCallsAreForwarded() = runTest {
        val engine = FakeEngine()
        val bridge = ready(engine)
        assertEquals("""{"list":[]}""", bridge.rpc("operations/list", """{"fs":"d:","remote":""}"""))
        assertEquals("operations/list", engine.calls.last().first)
    }

    @Test
    fun serveStartIsAlwaysReadOnlyOnLoopbackWithRandomAuth() = runTest {
        val engine = FakeEngine()
        val bridge = ready(engine)
        val server = bridge.startServer("dropbox:Movies")
        assertEquals("http://127.0.0.1:41873/", server.baseUrl)
        assertEquals("http-0a1b2c3d", server.id)

        val (method, input) = engine.calls.last()
        assertEquals("serve/start", method)
        val sent = Json.parseToJsonElement(input).jsonObject
        assertEquals("http", sent.getValue("type").jsonPrimitive.content)
        assertEquals("dropbox:Movies", sent.getValue("fs").jsonPrimitive.content)
        assertTrue(sent.getValue("vfsOpt").jsonObject.getValue("ReadOnly").jsonPrimitive.boolean)
        val opt = sent.getValue("opt").jsonObject
        assertEquals(
            listOf("127.0.0.1:0"),
            opt.getValue("HTTP").jsonObject.getValue("ListenAddr").jsonArray.map { it.jsonPrimitive.content },
        )
        val auth = opt.getValue("Auth").jsonObject
        assertEquals(server.credentials.user, auth.getValue("BasicUser").jsonPrimitive.content)
        assertEquals(server.credentials.password, auth.getValue("BasicPass").jsonPrimitive.content)
    }

    @Test
    fun serveStartThroughRpcIsForcedToo() = runTest {
        val engine = FakeEngine()
        val bridge = ready(engine)
        val reply = Json.parseToJsonElement(bridge.rpc("serve/start", """{"fs":"dropbox:"}""")).jsonObject
        assertEquals("127.0.0.1:41873", reply.getValue("addr").jsonPrimitive.content)
        assertTrue(Json.parseToJsonElement(engine.calls.last().second).jsonObject.getValue("vfsOpt").jsonObject
            .getValue("ReadOnly").jsonPrimitive.boolean)
        assertFailsWith<RcloneRejectedException> {
            bridge.rpc("serve/start", """{"fs":"dropbox:","vfsOpt":{"ReadOnly":false}}""")
        }
    }

    @Test
    fun aServerThatIsNotOnLoopbackIsStoppedAndRefused() = runTest {
        val engine = FakeEngine(serveReply = """{"id":"http-0a1b2c3d","addr":"0.0.0.0:41873"}""")
        val bridge = ready(engine)
        assertFailsWith<IllegalArgumentException> { bridge.startServer("dropbox:") }
        assertEquals("serve/stop", engine.calls.last().first)
    }

    @Test
    fun everyServerGetsItsOwnCredentials() = runTest {
        var counter = 0
        val bridge = RcloneBridge(FakeEngine(), randomBytes = { size -> ByteArray(size) { (++counter).toByte() } })
        bridge.initialize("/private/rclone.conf")
        val first = bridge.startServer("d:")
        val second = bridge.startServer("d:")
        assertNotEquals(first.credentials.user, second.credentials.user)
        assertNotEquals(first.credentials.password, second.credentials.password)
        assertEquals(16 + 1, first.credentials.user.length)
        assertEquals(48, first.credentials.password.length)
    }

    @Test
    fun errorsCarryRcloneTextButNeverTheEchoedRequest() = runTest {
        val bridge = ready()
        val error = assertFailsWith<RcloneRpcException> { bridge.rpc("operations/list", """{"fs":"fail:","remote":""}""") }
        assertFalse(error.message!!.contains("hunter2"))
        assertTrue(error.message!!.contains("couldn't login"))
    }

    @Test
    fun credentialsDoNotAppearInToString() {
        val credentials = RcloneServeCredentials.random(seeded)
        assertFalse(credentials.toString().contains(credentials.password))
        assertFalse(credentials.toString().contains(credentials.user))
    }

    @Test
    fun anEncryptedConfigIsUnlockedBeforeRcloneReadsAnything() = runTest {
        val engine = FakeEngine()
        RcloneBridge(engine).initialize("/private/rclone.conf", configPassword = "pw")
        assertEquals(listOf("config/unlock", "options/get"), engine.calls.map { it.first })
        assertEquals("pw", Json.parseToJsonElement(engine.calls.first().second).jsonObject.getValue("configPassword").jsonPrimitive.content)
    }

    @Test
    fun aPlainConfigIsNeverUnlocked() = runTest {
        val engine = FakeEngine()
        RcloneBridge(engine).initialize("/private/rclone.conf")
        assertFalse(engine.calls.any { it.first == "config/unlock" })
    }

    @Test
    fun unlockIsNotReachableThroughRpc() = runTest {
        val bridge = ready()
        assertFailsWith<RcloneRejectedException> { bridge.rpc("config/unlock", """{"configPassword":"x"}""") }
    }

    @Test
    fun aRunningBridgeCanBeUnlockedAgainAndListsRemoteNames() = runTest {
        val engine = FakeEngine()
        val bridge = RcloneBridge(engine).also { it.initialize("/private/rclone.conf") }
        bridge.unlockConfig("pw2")
        assertEquals("config/unlock", engine.calls.last().first)
        assertEquals(listOf("box", "vault"), bridge.remoteNames())
    }
}
