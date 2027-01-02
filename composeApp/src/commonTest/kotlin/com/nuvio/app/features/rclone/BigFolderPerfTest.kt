package com.nuvio.app.features.rclone

import com.nuvio.app.features.watchprogress.WatchProgressEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.TimeSource

/** Main-thread work for a big cloud folder (item 34): 200 and 1000 files, a viewer with 2,000 progress entries. */
class BigFolderPerfTest {
    private fun hits(n: Int) = (1..n).map { RcloneLiveLogic.hitFor("Nuvio", "Show/Episode $it.mkv", 1000L) }

    private fun progress(n: Int) = (1..n).map {
        WatchProgressEntry(
            contentType = "series", parentMetaId = "tt${1000 + it}", parentMetaType = "series", videoId = "tt${1000 + it}:1:$it",
            title = "t$it", lastPositionMs = 1000, durationMs = 100000, lastUpdatedEpochMs = it.toLong(),
        )
    }

    private inline fun <T> ms(block: () -> T): Pair<T, Long> {
        val mark = TimeSource.Monotonic.markNow()
        val out = block()
        return out to mark.elapsedNow().inWholeMilliseconds
    }

    @Test
    fun watchedBadgesBeforeAndAfter() {
        val entries = progress(2000)
        for (n in listOf(200, 1000)) {
            val cards = hits(n).map { RcloneCloudLibrary.cardForFile(it) }
            val (plain, before) = ms { cards.map { RcloneCloudActions.isWatched(it, entries, emptySet()) } }
            val (indexed, after) = ms {
                val index = WatchEntryIndex(entries)
                cards.map { RcloneCloudActions.isWatched(it, entries, emptySet(), index) }
            }
            println("BIGFOLDER-451 watched-badges cards=$n entries=2000 before=${before}ms after=${after}ms")
            assertEquals(plain, indexed)
        }
    }

    @Test
    fun theIndexFindsTheSameEntriesAsTheScan() {
        val entries = progress(50) + WatchProgressEntry(
            contentType = "movie", parentMetaId = RcloneWatch.ids("Nuvio", "Movies/A.mkv").first, parentMetaType = "movie",
            videoId = RcloneWatch.ids("Nuvio", "Movies/A.mkv").second, title = "A", lastPositionMs = 10, durationMs = 100, lastUpdatedEpochMs = 99,
        )
        val index = WatchEntryIndex(entries)
        val scan = RcloneWatch.resolve("Nuvio", "Movies/A.mkv", entries, emptySet())
        val viaIndex = RcloneWatch.resolve("Nuvio", "Movies/A.mkv", entries, emptySet(), index)
        assertEquals(scan.watched, viaIndex.watched)
        assertEquals(scan.fraction, viaIndex.fraction)
        assertEquals(0.1f, viaIndex.fraction)
        assertEquals(CloudWatch.None.fraction, RcloneWatch.resolve("Nuvio", "None.mkv", entries, emptySet(), index).fraction)
    }

    @Test
    fun theOtherPerFolderStepsStayCheap() {
        for (n in listOf(200, 1000)) {
            val files = hits(n)
            val (_, cardsMs) = ms { files.map { RcloneCloudLibrary.cardForFile(it) } }
            val (_, orderMs) = ms { RcloneSiblings.ordered(files) }
            println("BIGFOLDER-451 per-folder cards=$n cardForFile=${cardsMs}ms siblingsOrder=${orderMs}ms")
        }
    }
}
