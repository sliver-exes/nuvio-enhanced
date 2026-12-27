package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class RcloneReadOnlyAuditTest {
    private val allRcMethods = listOf(
        "backend/command",
        "config/create",
        "config/delete",
        "config/dump",
        "config/get",
        "config/listremotes",
        "config/oauthstatus",
        "config/oauthstop",
        "config/password",
        "config/paths",
        "config/providers",
        "config/setpath",
        "config/unlock",
        "config/unset",
        "config/update",
        "core/bwlimit",
        "core/command",
        "core/disks",
        "core/du",
        "core/gc",
        "core/group-list",
        "core/memstats",
        "core/obscure",
        "core/pid",
        "core/quit",
        "core/stats",
        "core/stats-delete",
        "core/stats-reset",
        "core/transferred",
        "core/version",
        "debug/set-block-profile-rate",
        "debug/set-gc-percent",
        "debug/set-mutex-profile-fraction",
        "debug/set-soft-memory-limit",
        "fscache/clear",
        "fscache/entries",
        "job/batch",
        "job/list",
        "job/status",
        "job/stop",
        "job/stopgroup",
        "mount/listmounts",
        "mount/mount",
        "mount/types",
        "mount/unmount",
        "mount/unmountall",
        "operations/about",
        "operations/check",
        "operations/cleanup",
        "operations/copyfile",
        "operations/copyurl",
        "operations/delete",
        "operations/deletefile",
        "operations/fsinfo",
        "operations/getfile",
        "operations/hashsum",
        "operations/hashsumfile",
        "operations/index",
        "operations/list",
        "operations/mkdir",
        "operations/movefile",
        "operations/publiclink",
        "operations/purge",
        "operations/rmdir",
        "operations/rmdirs",
        "operations/settier",
        "operations/settierfile",
        "operations/size",
        "operations/stat",
        "operations/uploadfile",
        "options/blocks",
        "options/get",
        "options/info",
        "options/local",
        "options/set",
        "rc/error",
        "rc/fatal",
        "rc/list",
        "rc/noop",
        "rc/noopauth",
        "rc/panic",
        "serve/list",
        "serve/start",
        "serve/stop",
        "serve/stopall",
        "serve/types",
        "sync/bisync",
        "sync/copy",
        "sync/move",
        "sync/sync",
        "vfs/forget",
        "vfs/list",
        "vfs/poll-interval",
        "vfs/queue",
        "vfs/queue-set-expiry",
        "vfs/refresh",
        "vfs/stats"
    )

    private val readOnly = setOf(
        "core/version", "config/listremotes", "operations/list", "operations/stat", "operations/fsinfo",
        "serve/start", "serve/stop", "serve/list", "options/get",
    )

    @Test
    fun everyOtherRcMethodOfRclone176IsRefused() {
        assertEquals(readOnly, RcloneRpcPolicy.allowedMethods)
        val refused = allRcMethods.filter { it !in readOnly }
        assertTrue(refused.size > 80)
        refused.forEach { method ->
            assertFailsWith<RcloneRejectedException>(method) { RcloneRpcPolicy.validate(method, Json.parseToJsonElement("{}").jsonObject) }
        }
    }

    private class CountingEngine : RcloneEngine {
        val calls = mutableListOf<String>()
        var serveInput: String? = null
        override fun initialize(configPath: String, tpsLimit: Double): String? = null
        override fun call(method: String, input: String): RcloneEngineResult {
            calls += method
            if (method == "serve/start") serveInput = input
            return when (method) {
                "options/get" -> RcloneEngineResult(200, """{"main":{"TPSLimit":12.0}}""")
                "serve/start" -> RcloneEngineResult(200, """{"id":"http-0a1b2c3d","addr":"127.0.0.1:41873"}""")
                else -> RcloneEngineResult(200, "{}")
            }
        }
    }

    @Test
    fun aWriteNeverReachesTheEngineAndServeIsReadOnly() = runTest {
        val engine = CountingEngine()
        val bridge = RcloneBridge(engine, randomBytes = { size -> ByteArray(size) { 1 } })
        bridge.initialize("/private/rclone.conf")
        val writes = listOf(
            "operations/deletefile" to """{"fs":"box:","remote":"a.mkv"}""",
            "operations/purge" to """{"fs":"box:","remote":"x"}""",
            "operations/mkdir" to """{"fs":"box:","remote":"x"}""",
            "operations/copyfile" to """{"srcFs":"box:","srcRemote":"a","dstFs":"box:","dstRemote":"b"}""",
            "operations/movefile" to """{"srcFs":"box:","srcRemote":"a","dstFs":"box:","dstRemote":"b"}""",
            "operations/uploadfile" to """{"fs":"box:","remote":"x"}""",
            "sync/sync" to """{"srcFs":"box:","dstFs":"box:x"}""",
            "config/create" to """{"name":"n","type":"local"}""",
            "config/delete" to """{"name":"box"}""",
            "config/unlock" to """{"configPassword":"x"}""",
            "backend/command" to """{"command":"cleanup","fs":"box:"}""",
            "core/command" to """{"command":"delete","arg":["box:a"]}""",
            "job/stop" to """{"jobid":1}""",
        )
        writes.forEach { (method, body) ->
            assertFailsWith<RcloneRejectedException>(method) { bridge.rpc(method, body) }
        }
        // `_async`/`_config` smuggling on an allowed call is refused too
        assertFailsWith<RcloneRejectedException> { bridge.rpc("operations/list", """{"fs":"box:","remote":"","_async":true}""") }
        assertFailsWith<RcloneRejectedException> { bridge.rpc("operations/list", """{"fs":"box:","remote":"","_config":{"DryRun":false}}""") }
        assertEquals(listOf("options/get"), engine.calls)
        bridge.startServer("box:Movies")
        val serve = Json.parseToJsonElement(engine.serveInput!!).jsonObject
        assertEquals(true, serve["vfsOpt"]!!.jsonObject["ReadOnly"]!!.jsonPrimitive.boolean)
        assertEquals("http", serve["type"]!!.jsonPrimitive.content)
        assertEquals(true, serve["opt"]!!.jsonObject["DisableZip"]!!.jsonPrimitive.boolean)
    }
}
