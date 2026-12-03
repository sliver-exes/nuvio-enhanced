package com.nuvio.app.features.downloads

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DownloadsLiveStatusPlatformTest {
    private val context = RuntimeEnvironment.getApplication()

    private fun actionCount(status: DownloadStatus): Int =
        DownloadsLiveStatusPlatform
            .buildNotification(context, downloadItem().copy(status = status))
            .actions
            .size

    @Test
    fun downloadingOffersPauseAndCancel() {
        assertEquals(2, actionCount(DownloadStatus.Downloading))
    }

    @Test
    fun pausedAndFailedOfferResumeAndCancel() {
        assertEquals(2, actionCount(DownloadStatus.Paused))
        assertEquals(2, actionCount(DownloadStatus.Failed))
    }

    @Test
    fun artworkPrefersEpisodeThumbnailThenPosterThenBackground() {
        val item = downloadItem().copy(
            episodeThumbnail = "https://img.example/thumb.jpg",
            poster = "https://img.example/poster.jpg",
            background = "https://img.example/bg.jpg",
        )
        assertEquals("https://img.example/thumb.jpg", DownloadNotificationArtwork.url(item))
        assertEquals("https://img.example/poster.jpg", DownloadNotificationArtwork.url(item.copy(episodeThumbnail = null)))
        assertEquals("https://img.example/bg.jpg", DownloadNotificationArtwork.url(item.copy(episodeThumbnail = null, poster = null)))
    }

    @Test
    fun artworkSkipsNonHttpSources() {
        val item = downloadItem().copy(episodeThumbnail = "file:///thumb.jpg", poster = "")
        assertNull(DownloadNotificationArtwork.url(item))
    }
}
