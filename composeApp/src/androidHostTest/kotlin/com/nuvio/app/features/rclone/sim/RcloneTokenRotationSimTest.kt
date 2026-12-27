package com.nuvio.app.features.rclone.sim

import com.nuvio.app.features.livetv.LiveTvSecretStore
import com.nuvio.app.features.rclone.*
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Test

/**
 * OAuth token write-back against the real rclone v1.76.0. A sealed config (the app's [RcloneConfigVault]) holds an
 * OAuth remote with an expired token. rclone refreshes it through a local token endpoint (`token_url`,
 * lib/oauthutil/oauthutil.go:518), and the rotated refresh token has to land back in the sealed file: still
 * encrypted, readable with the passphrase the key file wraps, and still there after a restart. The passphrase goes in
 * RCLONE_CONFIG_PASS because this test starts a plain `rcd`; the app sends config/unlock instead. No secret is logged.
 */
class RcloneTokenRotationSimTest {
    @Before
    fun needsRcd() {
        Assume.assumeTrue("the rclone simulation is not configured (CI job rclone-sim)", SimEnv.configured)
        Assume.assumeTrue("no rclone binary path in env.properties", SimEnv.binary != null)
    }

    private class MapSecrets : LiveTvSecretStore {
        val map = HashMap<String, String>()
        override fun read(key: String) = map[key]
        override fun write(key: String, value: String?) { if (value == null) map.remove(key) else map[key] = value }
    }

    private fun freePort() = ServerSocket(0).use { it.localPort }

    private fun startRcd(conf: File, passphrase: String, log: File): Pair<Process, String> {
        val port = freePort()
        val process = ProcessBuilder(
            SimEnv.binary!!.path, "rcd", "--rc-addr", "127.0.0.1:$port", "--rc-no-auth", "--tpslimit", "12", "--config", conf.path,
        ).redirectErrorStream(true).also { it.environment()["RCLONE_CONFIG_PASS"] = passphrase }.redirectOutput(log).start()
        val url = "http://127.0.0.1:$port"
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            if (runCatching { SimEngine(url).call("core/version", "{}").status == 200 }.getOrDefault(false)) return process to url
            Thread.sleep(300)
        }
        process.destroy()
        error("rcd did not come up")
    }

    private fun stop(process: Process) {
        process.destroy()
        process.waitFor(10, TimeUnit.SECONDS)
    }

    @Test
    fun aRefreshedOAuthTokenIsWrittenBackToTheSealedConfigAndSurvivesARestart() {
        val root = File(SimEnv.dir.parentFile, "sec-token").also { it.deleteRecursively(); it.mkdirs() }
        val appDir = File(root, "app").also { it.mkdirs() }
        val refreshesSeen = CopyOnWriteArrayList<String>()
        val tokenServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        tokenServer.createContext("/token") { exchange ->
            val body = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
            val form = body.split("&").associate { it.substringBefore("=") to URLDecoder.decode(it.substringAfter("=", ""), "UTF-8") }
            refreshesSeen += form["refresh_token"].orEmpty()
            val reply = """{"access_token":"SIMTOKEN-access-new","token_type":"Bearer","refresh_token":"SIMTOKEN-refresh-rotated","expires_in":3600}"""
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, reply.length.toLong())
            exchange.responseBody.use { it.write(reply.toByteArray()) }
        }
        tokenServer.start()
        try {
            val plain = "[drv]\ntype = drive\nclient_id = cid\nclient_secret = csec\n" +
                "token_url = http://127.0.0.1:${tokenServer.address.port}/token\n" +
                "token = {\"access_token\":\"SIMTOKEN-access-old\",\"token_type\":\"Bearer\",\"refresh_token\":\"SIMTOKEN-refresh-old\",\"expiry\":\"2020-01-01T00:00:00Z\"}\n"
            val vault = RcloneConfigVault(MapSecrets())
            val sealed = vault.seal(plain)
            val conf = File(appDir, RCLONE_CONFIG_FILE).also { it.writeText(sealed.confText) }
            File(appDir, RcloneConfigVault.KEY_FILE).writeText(sealed.keyFileText)

            // 1. a call on the OAuth remote makes rclone refresh the expired token (the Google call after it fails: not under test)
            val (first, firstUrl) = startRcd(conf, sealed.passphrase, File(root, "rcd1.log"))
            try {
                SimEngine(firstUrl).call("operations/list", """{"fs":"drv:","remote":""}""")
            } finally {
                stop(first)
            }
            assertEquals(listOf("SIMTOKEN-refresh-old"), refreshesSeen.toList(), "rclone asked the token endpoint once, with the old refresh token")

            // 2. the file rclone rewrote is still rclone-encrypted, the key file is untouched, and no secret is readable
            val onDisk = conf.readText()
            assertEquals(RcloneConfigCrypto.Kind.Encrypted, RcloneConfigCrypto.kind(onDisk), "rewritten file is still encrypted")
            assertTrue(onDisk != sealed.confText, "rclone wrote the refreshed token back")
            assertEquals(sealed.keyFileText, File(appDir, RcloneConfigVault.KEY_FILE).readText(), "key file is not rewritten")
            assertFalse("SIMTOKEN" in onDisk || "type = drive" in onDisk, "no plaintext in the rewritten file")

            // 3. a restart: the app opens the key file with the vault, and the rotated token is what the file holds
            val restartPass = (vault.open(File(appDir, RcloneConfigVault.KEY_FILE).readText()) as RcloneConfigVault.Opened.Ok).passphrase
            val opened = RcloneConfigCrypto.decrypt(onDisk, restartPass)
            assertEquals(RcloneConfigCrypto.PasswordCheck.Correct, opened.check)
            val text = assertNotNull(opened.plaintext)
            assertTrue("SIMTOKEN-refresh-rotated" in text, "the rotated refresh token is in the sealed config")
            assertFalse("SIMTOKEN-refresh-old" in text, "the old refresh token is gone")

            // 4. and a second real rclone started on that file sees the rotated token
            val (second, secondUrl) = startRcd(conf, restartPass, File(root, "rcd2.log"))
            try {
                val dump = SimEngine(secondUrl).call("config/dump", "{}")
                assertEquals(200, dump.status)
                assertTrue("SIMTOKEN-refresh-rotated" in dump.output.replace("\\\"", "\""), "the restarted rclone reads the rotated token")
            } finally {
                stop(second)
            }
            assertEquals(setOf(RCLONE_CONFIG_FILE, RcloneConfigVault.KEY_FILE), appDir.listFiles()!!.map { it.name }.toSet(), "no stray files")
        } finally {
            tokenServer.stop(0)
        }
    }
}
