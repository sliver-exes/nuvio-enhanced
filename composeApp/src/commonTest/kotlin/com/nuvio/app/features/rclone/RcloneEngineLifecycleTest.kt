package com.nuvio.app.features.rclone

import com.nuvio.app.core.logging.InAppLogEntry
import com.nuvio.app.core.logging.InAppLogger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private class LifecycleEngine(private val hasFreeMemory: Boolean) : RcloneEngine {
    val calls = mutableListOf<String>()
    var freed = 0

    override fun initialize(configPath: String, tpsLimit: Double): String? = null

    override fun call(method: String, input: String): RcloneEngineResult {
        calls += method
        return if (method == "options/get") RcloneEngineResult(200, """{"main":{"TPSLimit":12.0}}""") else RcloneEngineResult(200, "{}")
    }

    override fun freeMemory(): Boolean {
        if (hasFreeMemory) freed++
        return hasFreeMemory
    }
}

class RcloneEngineLifecycleTest {
    private fun hit(path: String, size: Long = 1L, badges: String = "1080p") = path.substringAfterLast('/').let { name ->
        val parsed = RcloneNameParser.parse(name)
        IndexHit("gd", path, name, size, parsed.title, parsed.year, parsed.season, parsed.episode, badges)
    }

    // ---- idle ----------------------------------------------------------------------------------------------

    @Test
    fun theEngineIsTrimmedOnceAfterFiveIdleMinutes() {
        var now = 0L
        val idle = RcloneIdleTracker(now = { now })
        now = 5 * 60_000L - 1
        assertFalse(idle.shouldTrim(busy = false))
        now = 5 * 60_000L
        assertTrue(idle.shouldTrim(busy = false))
        idle.markTrimmed()
        now += 60 * 60_000L
        assertFalse(idle.shouldTrim(busy = false), "one trim per idle period")
        idle.touch()
        now += 5 * 60_000L
        assertTrue(idle.shouldTrim(busy = false))
    }

    @Test
    fun activityAndOpenPlayersKeepTheEngineUp() {
        var now = 0L
        val idle = RcloneIdleTracker(now = { now })
        now = 4 * 60_000L
        idle.touch()
        now = 8 * 60_000L
        assertFalse(idle.shouldTrim(busy = false))
        now = 9 * 60_000L
        assertFalse(idle.shouldTrim(busy = true), "a player is open")
        assertTrue(idle.shouldTrim(busy = false))
    }

    @Test
    fun aHoldOutlastsTheIdleTime() {
        var now = 0L
        val idle = RcloneIdleTracker(now = { now })
        idle.holdFor(RcloneIdleTracker.EXTERNAL_PLAYER_HOLD_MS)
        now = RcloneIdleTracker.EXTERNAL_PLAYER_HOLD_MS - 1
        assertFalse(idle.shouldTrim(busy = false))
        now = RcloneIdleTracker.EXTERNAL_PLAYER_HOLD_MS + RcloneIdleTracker.IDLE_STOP_MS
        assertTrue(idle.shouldTrim(busy = false))
        // A shorter hold never shortens a longer one.
        idle.markTrimmed()
        idle.holdFor(1_000)
        now += 1_000
        assertFalse(idle.shouldTrim(busy = false))
    }

    @Test
    fun everyRcCallCountsAsActivityAndTrimUsesTheLibraryOrAPlainCollection() = runTest {
        var touched = 0
        val withExport = LifecycleEngine(hasFreeMemory = true)
        val bridge = RcloneBridge(withExport, onActivity = { touched++ })
        bridge.initialize("/private/rclone.conf")
        assertTrue(touched > 0)
        assertEquals("free-os-memory", bridge.trimMemory())
        assertEquals(1, withExport.freed)
        assertFalse("core/gc" in withExport.calls)

        val old = LifecycleEngine(hasFreeMemory = false)
        val oldBridge = RcloneBridge(old)
        oldBridge.initialize("/private/rclone.conf")
        assertEquals("gc", oldBridge.trimMemory())
        assertTrue("core/gc" in old.calls)
    }

    // ---- 4K tuning -----------------------------------------------------------------------------------------

    @Test
    fun theServeAsksForBigChunksThatGrow() {
        val vfs = RcloneServe.startParams("remote:", RcloneServeCredentials("u", "p")).getValue("vfsOpt").jsonObject
        assertEquals("268435456", vfs.getValue("ChunkSize").jsonPrimitive.content)
        assertEquals("1073741824", vfs.getValue("ChunkSizeLimit").jsonPrimitive.content)
        assertEquals("true", vfs.getValue("ReadOnly").jsonPrimitive.content)
    }

    @Test
    fun biggerGrowingChunksNeedFarFewerRequests() {
        val gib = 1024L * 1024 * 1024
        val file = 40 * gib
        val defaults = RcloneStreamTuning.requestsFor(file, chunk = 128L * 1024 * 1024, limit = 0)
        val tuned = RcloneStreamTuning.requestsFor(file)
        assertEquals(320, defaults)
        assertEquals(42, tuned)
        assertEquals(0, RcloneStreamTuning.requestsFor(0))
    }

    // ---- next episode --------------------------------------------------------------------------------------

    @Test
    fun theNextEpisodeIsTheNextInOrderEvenAcrossSeasons() {
        val files = listOf(
            hit("tv/Show/S01/Show.S01E01.1080p.mkv"),
            hit("tv/Show/S01/Show.S01E02.1080p.mkv"),
            hit("tv/Show/S01/Show.S01E03.1080p.mkv"),
            hit("tv/Show/S02/Show.S02E01.1080p.mkv"),
        )
        assertEquals("tv/Show/S01/Show.S01E03.1080p.mkv", RcloneNextEpisode.pickHit("tv/Show/S01/Show.S01E02.1080p.mkv", files.reversed())?.path)
        assertEquals("tv/Show/S02/Show.S02E01.1080p.mkv", RcloneNextEpisode.pickHit("tv/Show/S01/Show.S01E03.1080p.mkv", files)?.path)
        assertNull(RcloneNextEpisode.pickHit("tv/Show/S02/Show.S02E01.1080p.mkv", files))
    }

    @Test
    fun aMovieHasNoNextFile() {
        assertNull(RcloneNextEpisode.pickHit("m/Movie.2020.2160p.mkv", listOf(hit("m/Other.2020.mkv"))))
    }

    @Test
    fun twoCopiesOfTheNextEpisodePreferTheSameFolderThenTheSameResolution() {
        val current = "a/Show.S01E01.2160p.mkv"
        val elsewhere = hit("b/Show.S01E02.2160p.mkv", size = 90, badges = "2160p")
        val sameFolderLowRes = hit("a/Show.S01E02.720p.mkv", size = 10, badges = "720p")
        val sameFolderSameRes = hit("a/Show.S01E02.2160p.mkv", size = 20, badges = "2160p")
        assertEquals(sameFolderSameRes.path, RcloneNextEpisode.pickHit(current, listOf(elsewhere, sameFolderLowRes, sameFolderSameRes))?.path)
        assertEquals(sameFolderLowRes.path, RcloneNextEpisode.pickHit(current, listOf(elsewhere, sameFolderLowRes))?.path)
    }

    @Test
    fun aSeasonLessNameCountsAsSeasonOne() {
        val files = listOf(hit("anime/Show - 05.mkv"), hit("anime/Show - 06.mkv"))
        assertEquals("anime/Show - 06.mkv", RcloneNextEpisode.pickHit("anime/Show - 05.mkv", files)?.path)
    }

    @Test
    fun preloadStartsInTheLastMinuteOrAtTheCredits() {
        val hour = 3_600_000L
        assertFalse(RclonePreloadPolicy.due(hour - 61_000, hour, null))
        assertTrue(RclonePreloadPolicy.due(hour - 60_000, hour, null))
        assertFalse(RclonePreloadPolicy.due(hour - 300_000, hour, hour - 120_000))
        assertTrue(RclonePreloadPolicy.due(hour - 120_000, hour, hour - 120_000))
        assertFalse(RclonePreloadPolicy.due(0, 0, null))
        assertTrue(RclonePreloadPolicy.memoryAllows(null))
        assertFalse(RclonePreloadPolicy.memoryAllows(399))
        assertTrue(RclonePreloadPolicy.memoryAllows(400))
    }

    // ---- log redaction -------------------------------------------------------------------------------------

    private val secrets = listOf(
        "ya29.A0ARrdaM-this-is-a-fake-google-access-token-0123456789",
        "1//0gFakeRefreshTokenValueThatIsLongEnough_ABCDEFGHIJ",
        "hunter2hunter2",
        "sig-abc123def456",
        "Zm9vOmJhcg==FAKEBASICSECRET",
        "s3cr3tPassw0rd",
    )

    private fun assertClean(text: String) {
        secrets.forEach { assertFalse(it in text, "leaked $it in: $text") }
    }

    @Test
    fun secretsNeverSurviveRedaction() {
        val messages = listOf(
            """token: {"access_token":"${secrets[0]}","refresh_token":"${secrets[1]}","expiry":"2026-12-26T10:00:00Z"}""",
            "GET https://dl.example.com/file.mkv?sig=${secrets[3]}&token=${secrets[0]} failed",
            "login failed for https://bob:${secrets[5]}@host.example/path",
            "Authorization: Basic ${secrets[4]}",
            "request Authorization=Bearer ${secrets[0]} rejected",
            "serve start pass=${secrets[2]} user=nabc123",
            """{"BasicUser":"nabc","BasicPass":"${secrets[2]}"}""",
            "config password=${secrets[5]}",
            "RCLONE_ENCRYPT_V0:\nZm9vYmFyZm9vYmFyZm9vYmFyZm9vYmFy${secrets[1]}\n",
        )
        messages.forEach { assertClean(RcloneRedact.redact(it)) }
    }

    @Test
    fun configTextIsReplacedWholesale() {
        val config = "[gdrive]\ntype = drive\nclient_secret = ${secrets[5]}\ntoken = {\"access_token\":\"${secrets[0]}\"}\n"
        assertTrue(RcloneRedact.looksLikeConfig(config))
        assertEquals(RcloneRedact.CONFIG_HIDDEN, RcloneRedact.redact(config))
        assertEquals(RcloneRedact.CONFIG_HIDDEN, RcloneRedact.redact("remote = a\nother = b\nthird = c"))
    }

    @Test
    fun urlsKeepHostAndPathButLoseTheQuery() {
        assertEquals("fetched https://cdn.example.com/a/b.mkv?… ok", RcloneRedact.redact("fetched https://cdn.example.com/a/b.mkv?X-Amz-Signature=abc&Expires=1 ok"))
    }

    @Test
    fun plainLogLinesAreLeftAlone() {
        val line = "playback ready in 412 ms (engine, server and subtitle names)"
        assertEquals(line, RcloneRedact.redact(line))
        assertEquals("serve started in 35 ms (cold start; a running server is reused)", RcloneRedact.redact("serve started in 35 ms (cold start; a running server is reused)"))
    }

    @Test
    fun fakeSecretsPushedThroughTheLogPathNeverReachTheLogOrItsSink() {
        val sunk = mutableListOf<InAppLogEntry>()
        val previousSink = InAppLogger.sink
        InAppLogger.clear()
        InAppLogger.sink = { sunk += it }
        try {
            RcloneLog.info("""refresh ok token={"access_token":"${secrets[0]}","refresh_token":"${secrets[1]}"}""")
            RcloneLog.warn("download https://dl.example.com/x.mkv?sig=${secrets[3]} failed, pass=${secrets[2]}")
            RcloneLog.info("[remote]\ntype = onedrive\nclient_secret = ${secrets[5]}")
            RcloneLog.warn("Authorization: Basic ${secrets[4]}")
            val dump = InAppLogger.dump()
            assertClean(dump)
            sunk.forEach { assertClean(it.line) }
            assertTrue(sunk.size == 4)
            assertTrue(dump.contains("[Rclone]"))
        } finally {
            InAppLogger.sink = previousSink
            InAppLogger.clear()
        }
    }

    @Test
    fun rcloneErrorTextIsRedactedBeforeItReachesAnException() = runTest {
        val engine = object : RcloneEngine {
            override fun initialize(configPath: String, tpsLimit: Double): String? = null
            override fun call(method: String, input: String): RcloneEngineResult = when (method) {
                "options/get" -> RcloneEngineResult(200, """{"main":{"TPSLimit":12.0}}""")
                else -> RcloneEngineResult(500, """{"error":"Get \"https://dl.example.com/f?sig=${secrets[3]}\": denied"}""")
            }
        }
        val bridge = RcloneBridge(engine)
        bridge.initialize("/private/rclone.conf")
        val failure = runCatching { bridge.rpc("operations/list", """{"fs":"box:","remote":""}""") }.exceptionOrNull()
        assertTrue(failure is RcloneRpcException)
        assertClean(failure?.message.orEmpty())
    }
}
