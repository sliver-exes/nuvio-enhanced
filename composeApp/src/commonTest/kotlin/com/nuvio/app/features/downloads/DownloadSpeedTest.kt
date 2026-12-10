package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DownloadSpeedTest {
    private val mb = 1024L * 1024L

    @Test
    fun firstSampleOnlySeedsBaseline() {
        val tracker = DownloadSpeedTracker()
        tracker.record("a", 0L, 1_000L)
        assertNull(tracker.speeds["a"])
    }

    @Test
    fun speedIsBytesPerSecondThenSmoothed() {
        val tracker = DownloadSpeedTracker()
        tracker.record("a", 0L, 1_000L)
        tracker.record("a", 2 * mb, 2_000L)
        assertEquals(2 * mb, tracker.speeds["a"])
        tracker.record("a", 3 * mb, 3_000L)
        assertEquals((2 * mb * 7 + mb * 3) / 10, tracker.speeds["a"])
    }

    @Test
    fun samplesInsideTheMinimumWindowAreSkipped() {
        val tracker = DownloadSpeedTracker()
        tracker.record("a", 0L, 1_000L)
        tracker.record("a", mb, 1_400L)
        assertNull(tracker.speeds["a"])
        tracker.record("a", mb, 1_500L)
        assertEquals(2 * mb, tracker.speeds["a"])
    }

    @Test
    fun negativeDeltaReseedsBaseline() {
        val tracker = DownloadSpeedTracker()
        tracker.record("a", 0L, 0L)
        tracker.record("a", mb, 1_000L)
        tracker.record("a", 0L, 2_000L)
        assertEquals(mb, tracker.speeds["a"])
        tracker.record("a", mb, 3_000L)
        assertEquals((mb * 7 + mb * 3) / 10, tracker.speeds["a"])
    }

    @Test
    fun forgetClearsOnlyThatItem() {
        val tracker = DownloadSpeedTracker()
        for (id in listOf("a", "b")) {
            tracker.record(id, 0L, 0L)
            tracker.record(id, mb, 1_000L)
        }
        tracker.forget("a")
        assertNull(tracker.speeds["a"])
        assertEquals(mb, tracker.speeds["b"])
        tracker.record("a", 5 * mb, 4_000L)
        assertNull(tracker.speeds["a"])
    }

    @Test
    fun uiAndNotificationShareOneFormatter() {
        val template = "%1\$s/s"
        val bytes = 2_060_000L
        assertEquals("1.9 MB/s", formatDownloadSpeed(bytes, template))
        assertEquals(formatDownloadSpeed(bytes, template), formatDownloadSpeed(bytes, template))
        assertEquals("512 B/s", formatDownloadSpeed(512L, template))
        assertEquals("1.5 KB/s", formatDownloadSpeed(1536L, template))
    }
}
