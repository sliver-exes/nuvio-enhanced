package com.nuvio.app.features.rclone

import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.addons.AddonExtraProperty
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.AddonResource
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.library.LibraryClock
import com.nuvio.app.features.rclone.sim.SimIndexStore
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test

/** One dead addon must not end the lookup; every addon dead is remembered for an hour, not a week. */
class RcloneAddonFailoverTest {
    private class MemStore : RcloneTextStore {
        val files = ConcurrentHashMap<String, String>()
        override fun read(path: String): String? = files[path]
        override fun write(path: String, text: String) {
            files[path] = text
        }
    }

    private val store = MemStore()
    private val asked = CopyOnWriteArrayList<String>()

    private fun addon(host: String): ManagedAddon {
        val url = "https://$host/manifest.json"
        return ManagedAddon(
            manifestUrl = url,
            manifest = AddonManifest(
                id = host, name = host, description = "", version = "1",
                resources = listOf(AddonResource("catalog", listOf("movie", "series"))),
                types = listOf("movie", "series"),
                catalogs = listOf(
                    AddonCatalog("movie", "top", "Popular", extra = listOf(AddonExtraProperty("search"))),
                    AddonCatalog("series", "top", "Popular", extra = listOf(AddonExtraProperty("search"))),
                ),
                transportUrl = url,
            ),
        )
    }

    private fun hooks(alive: Set<String>) {
        RcloneArtOnline.testHooks = ArtOnlineTestHooks(
            get = { url ->
                asked += url
                if (alive.none { url.contains(it) }) throw IOException("dead addon")
                if (url.contains("/movie/")) {
                    """{"metas":[{"id":"tt1160419","type":"movie","name":"Dune","releaseInfo":"2021","poster":"http://img.example/d.jpg"}]}"""
                } else {
                    """{"metas":[]}"""
                }
            },
            post = { _, _ -> throw IOException("no AniList here") },
            tmdbKey = "",
            imdbFor = { null },
        )
    }

    @Before
    fun setUp() {
        RcloneArt.testStore = store
        RcloneArtOnline.addonGapMs = 0
        RcloneIndexing.storeProvider = { SimIndexStore() }
    }

    @After
    fun tearDown() {
        RcloneArtOnline.testHooks = null
        RcloneArtOnline.addonSources = { com.nuvio.app.features.addons.AddonRepository.uiState.value.addons.filter { it.isActive } }
        RcloneArtOnline.addonGapMs = 300L
        RcloneArt.testStore = null
        RcloneIndexing.storeProvider = null
    }

    @Test
    fun aDeadAddonIsSkippedAndTheNextOneAnswers() = runBlocking {
        RcloneArtOnline.addonSources = { listOf(addon("dead.example"), addon("alive.example")) }
        hooks(alive = setOf("alive.example"))
        val info = assertNotNull(RcloneArt.lookup("Nuvio", "Dune (2021)/Dune.2021.mkv", "Dune.2021.mkv"))
        assertEquals("tt1160419", info.imdb)
        assertTrue(asked.any { it.contains("dead.example") }, "the dead addon was tried first: $asked")
        assertTrue(asked.any { it.contains("alive.example") }, "and the next one after it: $asked")
    }

    @Test
    fun everyAddonDeadIsAOneHourMissNotASevenDayOneAndNotRetriedMeanwhile() = runBlocking {
        RcloneArtOnline.addonSources = { listOf(addon("dead.example"), addon("dead2.example")) }
        hooks(alive = emptySet())
        assertNull(RcloneArt.lookup("Nuvio", "Dune (2021)/Dune.2021.mkv", "Dune.2021.mkv"))
        val stored = store.files.values.single()
        val at = Regex("\"at\":(\\d+)").find(stored)!!.groupValues[1].toLong()
        val remaining = at + 7L * 24 * 3600 * 1000 - LibraryClock.nowEpochMs()
        assertTrue(remaining in (3_500_000L..3_600_000L), "the miss expires in about one hour, not $remaining ms")
        val calls = asked.size
        assertTrue(calls >= 2, "both addons were tried: $asked")
        assertNull(RcloneArt.lookup("Nuvio", "Dune (2021)/Dune.2021.mkv", "Dune.2021.mkv"))
        assertEquals(calls, asked.size, "the remembered miss stops the next lookup from asking again")
    }
}
