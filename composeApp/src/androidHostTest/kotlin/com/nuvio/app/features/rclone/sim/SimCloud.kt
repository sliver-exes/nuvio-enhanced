package com.nuvio.app.features.rclone.sim

import com.nuvio.app.features.rclone.*
import java.io.File

/*
 * Helpers of the cloud library simulations (RcloneCloudLibrarySimTest, RcloneCloudSearchSimTest, RcloneCloudMetaSimTest).
 * New file: SimSupport.kt and RcloneSimTest.kt are not touched. Fixtures are written under the sim-mut remote and
 * removed again, so the counts of the other sim tests are never affected.
 */

/** One line per scenario, in the test log and in the CI report (the "KnownBug report" group of the sim job, and its summary). */
internal fun scenario(id: String, text: String) {
    val line = "SCENARIO $id ok | $text"
    println(line)
    SimEnv.reportFile?.appendText(line + "\n")
}

/** A fixture folder of sim-mut: files are written on construction and the folder is removed by [close]. */
internal class MutFixture(private val folder: String, files: List<String>) : AutoCloseable {
    private val root = File(SimFixtures.mutDir, folder)

    init {
        root.deleteRecursively()
        for (relative in files) {
            val file = File(root, relative)
            file.parentFile.mkdirs()
            file.writeText("x")
        }
    }

    /** The remote's path of [relative] inside the fixture. */
    fun path(relative: String): String = if (relative.isEmpty()) folder else "$folder/$relative"

    override fun close() {
        root.deleteRecursively()
    }
}

internal fun videoHits(store: SimIndexStore, remote: String): List<IndexHit> =
    store.entries(remote).filter { it.kind == INDEX_KIND_VIDEO }.map {
        IndexHit(remote, it.path, it.name, it.size, it.title, it.year, it.season, it.episode, it.badges)
    }

/** The real indexer over the real rclone for [remote]: the store and its video rows. */
internal fun indexed(remote: String, store: SimIndexStore = SimIndexStore()): Pair<SimIndexStore, List<IndexHit>> {
    SimIndex.run(remote, store)
    return store to videoHits(store, remote)
}

internal fun filesOf(cards: List<CloudCard>): Set<String> = cards.flatMap { card ->
    when (card.kind) {
        CloudCardKind.Movie -> listOf(card.path)
        CloudCardKind.Series -> card.episodes.map { it.path }
        CloudCardKind.Folder -> emptyList()
    }
}.toSet()

/**
 * What the app's [RcloneCloudSearchSource] reads, over the simulation: the index is [SimIndexStore] filled by the real
 * indexer (searching by the rule of [RcloneCloudSearch.matches], as the SQL does), the live listing is the real rclone
 * through [SimApp.listForDownload] (the same call as RcloneLibrary.listForDownload). Every live call is recorded.
 */
internal class SimSearchSource(
    private val store: SimIndexStore,
    override val remotes: List<String>,
    private val prefs: RcloneBrowseState = RcloneBrowseState(),
    /** Folders the index is taken not to have listed, whatever the store says. */
    private val unlisted: Set<String> = emptySet(),
    var liveFails: Boolean = false,
) : CloudSearchSource {
    val liveCalls = ArrayList<Pair<String, String>>()

    override suspend fun searchUnder(query: String, remotes: List<String>, folder: String, limit: Int): List<IndexHit> =
        remotes.flatMap { remote ->
            videoHits(store, remote).filter { RcloneCloudSearch.isUnder(it.path, folder) && RcloneCloudSearch.matches(it, query) }
        }.sortedBy { it.path }.take(limit)

    override suspend fun folderListed(remote: String, folder: String): Boolean = folder !in unlisted && store.folderListed(remote, folder)

    override suspend fun indexIncomplete(remote: String): Boolean =
        RcloneSeriesDownloadLogic.indexIncomplete(mapOf(remote to store.status(remote)), listOf(remote))

    override suspend fun listLive(remote: String, folder: String): List<IndexHit>? {
        liveCalls += remote to folder
        return if (liveFails) null else SimApp.listForDownload(remote, folder, includeSubfolders = true)
    }

    override fun prefs(): RcloneBrowseState = prefs
}
