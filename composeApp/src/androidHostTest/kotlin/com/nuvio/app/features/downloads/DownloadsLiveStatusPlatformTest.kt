package com.nuvio.app.features.downloads

import android.app.Notification
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
    fun completedIsDismissibleWithoutActions() {
        val notification = DownloadsLiveStatusPlatform
            .buildNotification(context, downloadItem().copy(status = DownloadStatus.Completed))
        assertEquals(0, notification.actions?.size ?: 0)
        assertTrue(notification.flags and Notification.FLAG_AUTO_CANCEL != 0)
        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT == 0)
    }

    @Test
    fun completedKeepsTitleAndStaysOutOfTheActiveGroup() {
        val item = downloadItem()
        val active = DownloadsLiveStatusPlatform
            .buildNotification(context, item.copy(status = DownloadStatus.Downloading))
        val done = DownloadsLiveStatusPlatform
            .buildNotification(context, item.copy(status = DownloadStatus.Completed))
        assertEquals(item.title, done.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertTrue(done.group != null && done.group != active.group)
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
