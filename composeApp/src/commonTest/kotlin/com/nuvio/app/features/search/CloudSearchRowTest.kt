package com.nuvio.app.features.search

import com.nuvio.app.features.rclone.IndexHit
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CloudSearchRowTest {
    private fun hit(remote: String, name: String, size: Long) =
        IndexHit(remote, "m/$name", name, size, null, null, null, null, "")

    @Test
    fun `same name and size on two remotes shows once`() {
        val rows = CloudSearchRowLogic.rows(listOf(hit("a", "x.mkv", 5), hit("b", "x.mkv", 5), hit("b", "x.mkv", 6)))
        assertEquals(listOf("a", "b"), rows.map { it.remote })
        assertEquals(listOf(5L, 6L), rows.map { it.size })
    }

    @Test
    fun `row is limited to ten`() {
        val rows = CloudSearchRowLogic.rows((1..25).map { hit("a", "f$it.mkv", it.toLong()) })
        assertEquals(10, rows.size)
        assertEquals("f1.mkv", rows.first().name)
    }

    @Test
    fun `query needs two characters`() {
        assertFalse(CloudSearchRowLogic.shouldSearch("a", listOf("r")))
        assertFalse(CloudSearchRowLogic.shouldSearch(" a ", listOf("r")))
        assertTrue(CloudSearchRowLogic.shouldSearch("ab", listOf("r")))
    }

    @Test
    fun `no active remotes never reaches the index`() = runTest {
        var calls = 0
        val rows = CloudSearchRowLogic.resolve("matrix", emptyList()) { _, _, _ -> calls++; emptyList() }
        assertTrue(rows.isEmpty())
        assertEquals(0, calls)
    }

    @Test
    fun `resolve fetches more than the limit then dedupes`() = runTest {
        var asked = 0
        val rows = CloudSearchRowLogic.resolve("matrix", listOf("a", "b")) { _, _, limit ->
            asked = limit
            listOf(hit("a", "m.mkv", 1), hit("b", "m.mkv", 1))
        }
        assertEquals(CloudSearchRowLogic.FETCH, asked)
        assertEquals(1, rows.size)
    }
}
