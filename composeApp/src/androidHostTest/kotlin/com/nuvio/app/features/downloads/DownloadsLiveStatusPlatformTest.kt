package com.nuvio.app.features.downloads

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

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
}
