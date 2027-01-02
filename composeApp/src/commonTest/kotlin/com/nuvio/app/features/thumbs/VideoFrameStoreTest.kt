package com.nuvio.app.features.thumbs

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path.Companion.toPath

class VideoFrameStoreTest {
    private val dir = (videoFrameTempDirectory() / "frames-${kotlin.random.Random.nextLong().toString(16).removePrefix("-")}").also {
        videoFrameFileSystem().createDirectories(it)
    }

    @AfterTest
    fun clean() {
        videoFrameFileSystem().deleteRecursively(dir)
    }

    private val jpeg = byteArrayOf(1, 2, 3)

    @Test
    fun aFrameIsTakenOnceAndThenReadFromDisk() = runTest {
        var grabs = 0
        val store = VideoFrameStore({ dir.toString() }, { _, _, _, _ -> grabs++; jpeg })
        assertNull(store.cached("a"))
        val first = store.frameFor("a", "/v/a.mp4")
        assertNotNull(first)
        assertTrue(first.startsWith("file://") && first.endsWith(".jpg"))
        assertEquals(first, store.frameFor("a", "/v/a.mp4"))
        assertEquals(first, store.cached("a"))
        assertEquals(1, grabs)
        assertEquals(jpeg.toList(), videoFrameFileSystem().read(first.removePrefix("file://").toPath()) { readByteArray() }.toList())
    }

    @Test
    fun atMostTwoExtractionsRunAtOnce() = runTest {
        val lock = Mutex()
        var running = 0
        var peak = 0
        val store = VideoFrameStore({ dir.toString() }, { _, _, _, _ ->
            lock.withLock { running++; peak = maxOf(peak, running) }
            delay(40)
            lock.withLock { running-- }
            jpeg
        })
        (1..8).map { async { store.frameFor("k$it", "/v/$it.mp4") } }.awaitAll().forEach { assertNotNull(it) }
        assertEquals(2, peak)
    }

    @Test
    fun aVideoThatGaveNoFrameIsNotAskedAgainThisSession() = runTest {
        var grabs = 0
        val store = VideoFrameStore({ dir.toString() }, { _, _, _, _ -> grabs++; null })
        assertNull(store.frameFor("x", "/v/x.mkv"))
        assertNull(store.frameFor("x", "/v/x.mkv"))
        assertEquals(1, grabs)
    }

    @Test
    fun aNetworkVideoIsReadFromNearItsStartAndNoFolderMeansNoFrame() = runTest {
        var seenAt = 0L
        val store = VideoFrameStore({ dir.toString() }, { _, _, _, at -> seenAt = at; jpeg })
        store.frameFor("r", "http://127.0.0.1/x.mkv", remote = true)
        assertEquals(VideoFrameStore.REMOTE_AT_MS, seenAt)
        store.frameFor("l", "/v/l.mp4")
        assertEquals(VideoFrameStore.LOCAL_AT_MS, seenAt)
        val none = VideoFrameStore({ null }, { _, _, _, _ -> jpeg })
        assertNull(none.frameFor("z", "/v/z.mp4"))
    }

    @Test
    fun theOldestFramesGoWhenTooManyAreKept() = runTest {
        val store = VideoFrameStore({ dir.toString() }, { _, _, _, _ -> jpeg }, keepFiles = 3)
        (1..6).forEach { videoFrameFileSystem().write(dir / "old$it.jpg") { write(jpeg) } }
        store.frameFor("new", "/v/n.mp4")
        assertEquals(3, videoFrameFileSystem().list(dir).count { it.name.endsWith(".jpg") })
    }
}
