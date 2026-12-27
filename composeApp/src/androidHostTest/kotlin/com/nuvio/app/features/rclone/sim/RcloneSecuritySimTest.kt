package com.nuvio.app.features.rclone.sim

import com.nuvio.app.features.livetv.LiveTvSecretStore
import com.nuvio.app.features.rclone.*
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume
import org.junit.Before
import org.junit.Test

/**
 * Config security against the real rclone v1.76.0 (rclone-sim.yml). For each password format the text is made by the
 * real CLI (openssl, `rclone config encryption set`) or by the app (NUVIOENC1), then follows the app's path: resolve,
 * password, [RcloneConfigVault] seal, files written to a folder. A real `rclone rcd` then reads that sealed config
 * (the passphrase goes in RCLONE_CONFIG_PASS because rcd has no config/unlock before it reads the file; the app does
 * the unlock call, which the bridge also sends here), the remotes are listed through [RcloneBridge], writes are refused
 * and the folder is scanned for any plaintext.
 */
class RcloneSecuritySimTest {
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

    private val marker = "SIMSECRET-7f3a91"
    private val password = "sim-correct-horse"

    private fun run(vararg command: String, env: Map<String, String> = emptyMap(), stdin: String? = null): String {
        val builder = ProcessBuilder(*command).redirectErrorStream(true)
        builder.environment().putAll(env)
        val process = builder.start()
        if (stdin != null) process.outputStream.use { it.write(stdin.toByteArray()) } else process.outputStream.close()
        val out = process.inputStream.readBytes().toString(Charsets.UTF_8)
        check(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) { "${command.first()} failed: ${out.take(200)}" }
        return out
    }

    private fun confFor(data: File) = "[loc]\ntype = local\ndescription = $marker\n\n[other]\ntype = alias\nremote = ${data.path}\n"

    private fun freePort() = ServerSocket(0).use { it.localPort }

    private fun scanForPlaintext(dir: File) {
        dir.walkTopDown().filter { it.isFile }.forEach { f ->
            val text = f.readBytes().toString(Charsets.ISO_8859_1)
            assertFalse(marker in text, "plaintext marker in ${f.name}")
            assertFalse("type = local" in text, "plaintext section in ${f.name}")
            assertFalse(password in text, "password in ${f.name}")
        }
    }

    private fun scenario(name: String, pasted: (File) -> String, pastePassword: String) {
        val root = File(SimEnv.dir.parentFile, "sec-$name").also { it.deleteRecursively(); it.mkdirs() }
        val data = File(root, "data").also { it.mkdirs() }
        File(data, "movie.mkv").writeText("not really a video")
        File(data, "keep.txt").writeText("keep me")
        val appDir = File(root, "app").also { it.mkdirs() }

        // 1. the paste box: resolve, detect, password popup (a wrong password first: retry, no crash)
        val resolved = assertNotNull(RcloneConfigText.resolve(pasted(root)), "$name: resolve")
        assertTrue(RcloneConfigCrypto.kind(resolved) != RcloneConfigCrypto.Kind.Plain, "$name: detected as encrypted")
        assertEquals(RcloneConfigCrypto.PasswordCheck.Wrong, RcloneConfigCrypto.decrypt(resolved, "not the password").check)
        val opened = RcloneConfigCrypto.decrypt(resolved, pastePassword)
        assertEquals(RcloneConfigCrypto.PasswordCheck.Correct, opened.check, name)
        val plain = opened.plaintext!!
        assertTrue(RcloneRemotes.parse(plain).any { it.name == "loc" })

        // 2. at rest: sealed under a random passphrase, written like RcloneFiles does
        val vault = RcloneConfigVault(MapSecrets())
        val sealed = vault.seal(plain)
        File(appDir, RCLONE_CONFIG_FILE).writeText(sealed.confText)
        File(appDir, RcloneConfigVault.KEY_FILE).writeText(sealed.keyFileText)

        // 3. a real rclone reads the sealed file; the bridge lists the remotes
        val port = freePort()
        val rclone = SimEnv.binary!!
        val rcd = ProcessBuilder(
            rclone.path, "rcd", "--rc-addr", "127.0.0.1:$port", "--rc-no-auth", "--tpslimit", "12",
            "--config", File(appDir, RCLONE_CONFIG_FILE).path,
        ).redirectErrorStream(true).also { it.environment()["RCLONE_CONFIG_PASS"] = sealed.passphrase }
            .redirectOutput(File(root, "rcd.log")).start()
        try {
            val url = "http://127.0.0.1:$port"
            val deadline = System.currentTimeMillis() + 30_000
            while (System.currentTimeMillis() < deadline) {
                if (runCatching { SimEngine(url).call("core/version", "{}").status == 200 }.getOrDefault(false)) break
                Thread.sleep(300)
            }
            val bridge = RcloneBridge(SimEngine(url), RcloneBridge.DEFAULT_TPS_LIMIT)
            runBlocking {
                bridge.initialize(File(appDir, RCLONE_CONFIG_FILE).path, sealed.passphrase)
                assertEquals(setOf("loc", "other"), bridge.remoteNames().toSet(), "$name: remotes list")
                val list = Json.parseToJsonElement(
                    bridge.rpc("operations/list", """{"fs":"loc:${data.path}","remote":""}"""),
                ).jsonObject["list"]!!.jsonArray.map { it.jsonObject["Name"]!!.jsonPrimitive.content }
                assertEquals(setOf("movie.mkv", "keep.txt"), list.toSet())

                // 4. read-only: every write is refused before rclone, and the files are untouched
                val before = data.walkTopDown().map { it.relativeTo(data).path to (if (it.isFile) it.length() else -1L) }.toSet()
                for ((method, body) in listOf(
                    "operations/deletefile" to """{"fs":"loc:${data.path}","remote":"keep.txt"}""",
                    "operations/mkdir" to """{"fs":"loc:${data.path}","remote":"made-by-test"}""",
                    "operations/purge" to """{"fs":"loc:${data.path}","remote":""}""",
                    "operations/copyfile" to """{"srcFs":"loc:${data.path}","srcRemote":"keep.txt","dstFs":"loc:${data.path}","dstRemote":"copy.txt"}""",
                    "config/delete" to """{"name":"loc"}""",
                )) {
                    assertFailsWith<RcloneRejectedException>("$name $method") { runBlocking { bridge.rpc(method, body) } }
                }
                // and the served files cannot be written or deleted over HTTP either
                val server = bridge.startServer("loc:${data.path}")
                try {
                    fun request(verb: String, path: String, body: String? = null): Int {
                        val c = URL(server.baseUrl + path).openConnection() as HttpURLConnection
                        c.requestMethod = verb
                        c.setRequestProperty("Authorization", "Basic " + Base64.getEncoder().encodeToString("${server.credentials.user}:${server.credentials.password}".toByteArray()))
                        if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toByteArray()) } }
                        return try { c.responseCode } finally { c.disconnect() }
                    }
                    assertEquals(200, request("GET", "keep.txt"))
                    assertTrue(request("DELETE", "keep.txt") >= 400)
                    assertTrue(request("PUT", "new.txt", "x") >= 400)
                } finally {
                    bridge.stopServer(server.id)
                }
                val after = data.walkTopDown().map { it.relativeTo(data).path to (if (it.isFile) it.length() else -1L) }.toSet()
                assertEquals(before, after, "$name: the remote's files changed")
                assertEquals("keep me", File(data, "keep.txt").readText())
                assertFalse(File(data, "made-by-test").exists())
            }
        } finally {
            rcd.destroy()
            rcd.waitFor(10, TimeUnit.SECONDS)
        }
        // 5. nothing readable is left on disk: only the sealed conf and the wrapped key
        assertEquals(setOf(RCLONE_CONFIG_FILE, RcloneConfigVault.KEY_FILE), appDir.listFiles()!!.map { it.name }.toSet())
        scanForPlaintext(appDir)
    }

    private fun assertNotNull(value: String?, message: String): String {
        kotlin.test.assertNotNull(value, message)
        return value
    }

    @Test
    fun opensslEncryptedBase64PasteThenSealedAndReadOnly() = scenario(
        "openssl",
        pasted = { root ->
            val plain = File(root, "plain.conf").also { it.writeText(confFor(File(root, "data"))) }
            val b64 = run("openssl", "enc", "-aes-256-cbc", "-pbkdf2", "-salt", "-a", "-A", "-pass", "pass:$password", "-in", plain.path)
            plain.delete()
            // the user pastes the base64 that openssl printed, wrapped once more in base64
            Base64.getEncoder().encodeToString(b64.trim().toByteArray())
        },
        pastePassword = password,
    )

    @Test
    fun rcloneEncryptedConfigPasteThenSealedAndReadOnly() = scenario(
        "rclone",
        pasted = { root ->
            val conf = File(root, "to-encrypt.conf").also { it.writeText(confFor(File(root, "data"))) }
            run(SimEnv.binary!!.path, "--tpslimit", "12", "--config", conf.path, "--password-command", "echo '$password'", "config", "encryption", "set")
            val text = conf.readText()
            conf.delete()
            Base64.getEncoder().encodeToString(text.toByteArray())
        },
        pastePassword = password,
    )

    @Test
    fun inAppEncryptedConfigPasteThenSealedAndReadOnly() = scenario(
        "nuvioenc",
        pasted = { root ->
            val result = RcloneConfigEncrypt.encrypt(confFor(File(root, "data")), password, password)
            (result as RcloneConfigEncrypt.Result.Ok).text
        },
        pastePassword = password,
    )
}
