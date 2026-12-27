package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.builtins.serializer

class RcloneRpcPolicyTest {
    private fun obj(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    private fun accepts(method: String, json: String = "{}") = RcloneRpcPolicy.validate(method, obj(json))

    private fun rejects(method: String, json: String = "{}") {
        assertFailsWith<RcloneRejectedException>("$method $json") { RcloneRpcPolicy.validate(method, obj(json)) }
    }

    @Test
    fun theAllowlistIsExactlyTheReadOnlyCalls() {
        assertEquals(
            setOf(
                "core/version", "config/listremotes", "operations/list", "operations/stat", "operations/fsinfo",
                "serve/start", "serve/stop", "serve/list", "options/get",
            ),
            RcloneRpcPolicy.allowedMethods,
        )
    }

    @Test
    fun readOnlyCallsAreAccepted() {
        accepts("core/version")
        accepts("config/listremotes")
        accepts("serve/list")
        accepts("options/get")
        accepts("operations/list", """{"fs":"dropbox:Movies","remote":""}""")
        accepts("operations/list", """{"fs":"my drive:","remote":"Films/2024","opt":{"noModTime":true,"noMimeType":true,"recurse":false}}""")
        accepts("operations/stat", """{"fs":"dropbox:Movies","remote":"a.mkv"}""")
        accepts("operations/fsinfo", """{"fs":"dropbox:"}""")
        accepts("operations/list", """{"fs":"dropbox:","remote":"A","opt":{"recurse":true,"filesOnly":true,"noMimeType":true}}""")
        accepts("serve/start", """{"fs":"dropbox:Movies"}""")
        accepts("serve/stop", """{"id":"http-0a1b2c3d"}""")
    }

    @Test
    fun everyCallThatWritesIsRejected() {
        listOf(
            "operations/deletefile", "operations/delete", "operations/purge", "operations/rmdir", "operations/rmdirs",
            "operations/mkdir", "operations/copyfile", "operations/movefile", "operations/uploadfile",
            "operations/cleanup", "operations/publiclink", "operations/command", "operations/settier",
            "sync/copy", "sync/move", "sync/sync", "sync/bisync",
            "config/create", "config/update", "config/delete", "config/password", "config/setpath", "config/get",
            "config/dump", "config/providers", "options/set", "options/local",
            "core/command", "core/obscure", "core/bwlimit", "core/quit", "core/gc",
            "job/status", "mount/mount", "mount/unmountall", "rc/noop", "backend/command", "fscache/clear",
            "serve/types", "vfs/forget", "cache/expire",
            "", "OPERATIONS/LIST", "operations/list ", "/operations/list",
        ).forEach { rejects(it) }
    }

    @Test
    fun fsinfoTakesOnlyARemote() {
        rejects("operations/fsinfo", "{}")
        rejects("operations/fsinfo", """{"fs":"dropbox:","remote":"x"}""")
        rejects("operations/fsinfo", """{"fs":"::backend:"}""")
        rejects("operations/fsinfo", """{"fs":"dropbox:../x"}""")
    }

    @Test
    fun parametersOutsideTheCallAreRejected() {
        rejects("core/version", """{"a":1}""")
        rejects("config/listremotes", """{"fs":"x:"}""")
        rejects("operations/list", """{"fs":"dropbox:"}""")
        rejects("operations/list", """{"remote":""}""")
        rejects("operations/list", """{"fs":"dropbox:","remote":"","extra":"1"}""")
        rejects("operations/list", """{"fs":1,"remote":""}""")
        rejects("operations/list", """{"fs":"dropbox:","remote":null}""")
    }

    @Test
    fun listAcceptsADepthLimitAndNothingElseInConfig() {
        accepts("operations/list", """{"fs":"dropbox:","remote":"A","opt":{"recurse":true},"_config":{"MaxDepth":2}}""")
        accepts("operations/list", """{"fs":"dropbox:","remote":"A","_config":{"MaxDepth":8}}""")
    }

    @Test
    fun noCallCanRaiseOrRemoveTheTransactionLimit() {
        // The limiter is built once at start-up from the global config (rclone v1.76.0 fs/accounting/tpslimit.go:16-23),
        // so these are the only doors that could still touch it: a per-call _config and the options calls.
        for (key in listOf("TPSLimit", "TPSLimitBurst", "tpslimit", "tpslimit-burst", "TpsLimit")) {
            rejects("operations/list", """{"fs":"dropbox:","remote":"","_config":{"$key":0}}""")
            rejects("operations/list", """{"fs":"dropbox:","remote":"","_config":{"MaxDepth":2,"$key":1000}}""")
            rejects("operations/list", """{"fs":"dropbox:","remote":"","_config":{"$key":"0"}}""")
            rejects("operations/stat", """{"fs":"dropbox:","remote":"a","_config":{"$key":0}}""")
            rejects("serve/start", """{"fs":"dropbox:","_config":{"$key":0}}""")
            rejects("operations/fsinfo", """{"fs":"dropbox:","_config":{"$key":0}}""")
            rejects("options/set", """{"main":{"$key":0}}""")
            rejects("core/version", """{"_config":{"$key":0}}""")
            rejects("options/get", """{"_config":{"$key":0}}""")
        }
        rejects("options/set", """{"main":{"TPSLimit":0}}""")
        rejects("core/bwlimit", """{"rate":"off"}""")
    }

    @Test
    fun theListConfigAllowlistHasNoRateLimitKey() {
        accepts("operations/list", """{"fs":"dropbox:","remote":"","_config":{"MaxDepth":2,"ConnectTimeout":"15s","Timeout":"30s","LowLevelRetries":2}}""")
        rejects("operations/list", """{"fs":"dropbox:","remote":"","_config":{"TPSLimit":12}}""")
    }

    @Test
    fun controlParametersAreRejected() {
        rejects("operations/list", """{"fs":"dropbox:","remote":"","_config":{"TPSLimit":0}}""")
        rejects("operations/list", """{"fs":"dropbox:","remote":"","_config":{"MaxDepth":2,"TPSLimit":0}}""")
        rejects("operations/list", """{"fs":"dropbox:","remote":"","_config":{"MaxDepth":0}}""")
        rejects("operations/list", """{"fs":"dropbox:","remote":"","_config":{"MaxDepth":"2"}}""")
        rejects("operations/list", """{"fs":"dropbox:","remote":"","_config":{"MaxDepth":99}}""")
        rejects("operations/stat", """{"fs":"dropbox:","remote":"a","_config":{"MaxDepth":2}}""")
        rejects("operations/list", """{"fs":"dropbox:","remote":"","_async":true}""")
        rejects("operations/list", """{"fs":"dropbox:","remote":"","_filter":{}}""")
        rejects("core/version", """{"_group":"x"}""")
    }

    @Test
    fun onlyNamedRemotesAreAccepted() {
        listOf(
            "/data/user/0/app/files:",
            "/sdcard",
            "relative/path",
            ":local:/sdcard",
            ":http,url='http://x':",
            "remote,env_auth=true:",
            "remote,provider=x:path",
            "-flag:",
            "",
            ":",
            "dropbox",
        ).forEach {
            rejects("operations/list", """{"fs":${Json.encodeToString(String.serializer(), it)},"remote":""}""")
        }
    }

    @Test
    fun pathsCannotLeaveTheRemote() {
        rejects("operations/list", """{"fs":"dropbox:../other","remote":""}""")
        rejects("operations/list", """{"fs":"dropbox:a/../../b","remote":""}""")
        rejects("operations/list", """{"fs":"dropbox:","remote":"../x"}""")
        rejects("operations/stat", """{"fs":"dropbox:","remote":"a\\..\\b"}""")
        accepts("operations/list", """{"fs":"dropbox:a..b/c...","remote":"..hidden"}""")
    }

    @Test
    fun listingOptionsAreLimitedToDisplayOnes() {
        rejects("operations/list", """{"fs":"d:","remote":"","opt":{"showHash":true}}""")
        rejects("operations/list", """{"fs":"d:","remote":"","opt":{"metadata":true}}""")
        rejects("operations/list", """{"fs":"d:","remote":"","opt":{"hashTypes":["md5"]}}""")
        rejects("operations/list", """{"fs":"d:","remote":"","opt":{"recurse":"yes"}}""")
        rejects("operations/list", """{"fs":"d:","remote":"","opt":[]}""")
    }

    @Test
    fun serveStartTakesOnlyTheRemote() {
        listOf(
            """{"fs":"d:","type":"webdav"}""",
            """{"fs":"d:","addr":"0.0.0.0:8080"}""",
            """{"fs":"d:","opt":{"HTTP":{"ListenAddr":["0.0.0.0:80"]}}}""",
            """{"fs":"d:","vfsOpt":{"ReadOnly":false}}""",
            """{"fs":"d:","read_only":false}""",
            """{"fs":"d:","user":"a","pass":"b"}""",
            """{"type":"http"}""",
            """{}""",
        ).forEach { rejects("serve/start", it) }
    }

    @Test
    fun serveStopNeedsAnHttpServerId() {
        rejects("serve/stop", """{"id":"webdav-0a1b2c3d"}""")
        rejects("serve/stop", """{"id":"http-xyz"}""")
        rejects("serve/stop", """{"id":"http-0a1b2c3d/../x"}""")
        rejects("serve/stop")
    }

    @Test
    fun theConfigUnlockCallIsInternalAndNotOnTheAllowlist() {
        assertEquals("config/unlock", RcloneRpcPolicy.CONFIG_UNLOCK)
        assertEquals(false, RcloneRpcPolicy.CONFIG_UNLOCK in RcloneRpcPolicy.allowedMethods)
        rejects("config/unlock", """{"configPassword":"x"}""")
    }
}
