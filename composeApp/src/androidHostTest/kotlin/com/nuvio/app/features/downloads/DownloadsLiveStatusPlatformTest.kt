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

    @Test
    fun episodeNotificationNamesShowSeasonEpisodeAndTitle() {
        val ep = downloadItem().copy(title = "Show", seasonNumber = 1, episodeNumber = 1, episodeTitle = "Pilot")
        assertEquals("Show · S1 E1 · Pilot", ep.notificationTitle())
        assertEquals("Show · S2 E3", ep.copy(seasonNumber = 2, episodeNumber = 3, episodeTitle = " ").notificationTitle())
        val done = DownloadsLiveStatusPlatform.buildNotification(context, ep.copy(status = DownloadStatus.Completed))
        assertEquals("Show · S1 E1 · Pilot", done.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertTrue(done.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("Season 1 Episode 1"))
    }

    @Test
    fun movieKeepsItsTitle() {
        val movie = downloadItem().copy(seasonNumber = null, episodeNumber = null, episodeTitle = null)
        assertEquals(movie.title, movie.notificationTitle())
    }

    @Test
    fun torrentWithoutBytesSaysItIsWaiting() {
        val item = downloadItem().copy(
            status = DownloadStatus.Downloading,
            downloadedBytes = 0L,
            torrent = DownloadTorrentSource(infoHash = "abc", fileIdx = 0, filename = "a.mkv", trackers = emptyList()),
        )
        val text = DownloadsLiveStatusPlatform.buildNotification(context, item)
            .extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertTrue(text.contains("Waiting for torrent"))
    }
}
