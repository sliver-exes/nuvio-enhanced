package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RcloneSortKeyTest {
    /** The order SQLite gives: key, then name, as UTF-8 bytes. */
    private fun sqlOrder(names: List<String>): List<String> =
        names.sortedWith(Comparator { a, b ->
            val byKey = compareUtf8(RcloneSortKey.of(a), RcloneSortKey.of(b))
            if (byKey != 0) byKey else compareUtf8(a, b)
        })

    private fun compareUtf8(a: String, b: String): Int {
        val x = a.encodeToByteArray()
        val y = b.encodeToByteArray()
        for (i in 0 until minOf(x.size, y.size)) {
            val d = (x[i].toInt() and 0xFF) - (y[i].toInt() and 0xFF)
            if (d != 0) return d
        }
        return x.size - y.size
    }

    @Test
    fun numbersSortAsNumbers() {
        val names = listOf("11 - resume", "2 - linux", "0 - tests", "10 - project", "1 - intro")
        assertEquals(
            listOf("0 - tests", "1 - intro", "2 - linux", "10 - project", "11 - resume"),
            sqlOrder(names),
        )
    }

    @Test
    fun caseDoesNotMatterAndTheNameBreaksTies() {
        assertEquals(listOf("alpha", "Beta", "gamma"), sqlOrder(listOf("gamma", "Beta", "alpha")))
        assertEquals(listOf("A", "a"), sqlOrder(listOf("a", "A")))
        assertEquals(RcloneSortKey.of("ABC"), RcloneSortKey.of("abc"))
    }

    @Test
    fun episodeNumbersAndLeadingZeros() {
        assertEquals(
            listOf("ep2.mkv", "ep02b.mkv", "ep10.mkv"),
            sqlOrder(listOf("ep10.mkv", "ep02b.mkv", "ep2.mkv")),
        )
        assertEquals(RcloneSortKey.of("S01E02"), RcloneSortKey.of("s1e2"))
        assertTrue(RcloneSortKey.of("S1E9") < RcloneSortKey.of("S1E10"))
        assertEquals("0".repeat(20), RcloneSortKey.of("000"))
    }

    @Test
    fun emojiAndOddCharactersKeepTheirPlace() {
        val names = listOf("🎬 Movies", "Zebra", "￿odd", "plain", "日本語", "10", "9")
        val sorted = sqlOrder(names)
        assertEquals(listOf("9", "10"), sorted.filter { it == "9" || it == "10" })
        assertEquals("plain", sorted[sorted.indexOf("9") + 2])
        // A key never loses or reorders characters: a prefix of the name stays a prefix of the key.
        assertTrue(RcloneSortKey.of("🎬 Movies/10 a").startsWith(RcloneSortKey.of("🎬 Movies") + "/"))
    }

    @Test
    fun theKeyOfAPathIsTheKeysOfItsSegments() {
        assertEquals(
            RcloneSortKey.of("Films 2") + "/" + RcloneSortKey.of("10 - a"),
            RcloneSortKey.of("Films 2/10 - a"),
        )
    }

    @Test
    fun theKeyOrderMatchesTheComparatorOnPlainNames() {
        val names = listOf("b2", "B10", "a", "A1", "c", "a10", "a9", "10", "2", "x01", "x1b")
        val byKey = names.sortedWith(Comparator { a, b -> RcloneSortKey.of(a).compareTo(RcloneSortKey.of(b)) })
        val byComparator = names.sortedWith(RcloneListing.naturalOrder)
        assertEquals(byComparator.map { it.lowercase() }, byKey.map { it.lowercase() })
    }

    private class FakeTable(rows: Int) : SortKeyTable {
        val text = (1..rows).associate { it.toLong() to "file $it" }
        val keys = HashMap<Long, String>()
        var transactions = 0

        override fun missing(afterId: Long, limit: Int) =
            text.keys.sorted().filter { it > afterId && (keys[it] ?: "").isEmpty() }.take(limit).map { it to text.getValue(it) }

        override fun assign(keys: List<Pair<Long, String>>) {
            transactions++
            for ((id, key) in keys) this.keys[id] = key
        }
    }

    @Test
    fun backfillFillsEveryRowInBatchesAndIsIdempotent() {
        val table = FakeTable(RcloneSortKey.BATCH * 2 + 5)
        assertEquals(RcloneSortKey.BATCH * 2 + 5, RcloneSortKey.backfill(table))
        assertEquals(3, table.transactions)
        assertEquals(RcloneSortKey.of("file 7"), table.keys[7L])
        assertEquals(0, RcloneSortKey.backfill(table))
        assertEquals(3, table.transactions)
    }

    @Test
    fun backfillResumesWhereAnInterruptedRunStopped() {
        val table = FakeTable(10)
        for (id in 1L..4L) table.keys[id] = "done"
        assertEquals(6, RcloneSortKey.backfill(table))
        assertEquals("done", table.keys[1L])
        assertEquals(RcloneSortKey.of("file 10"), table.keys[10L])
    }
}
