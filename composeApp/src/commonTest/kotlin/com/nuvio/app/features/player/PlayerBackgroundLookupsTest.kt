package com.nuvio.app.features.player

import com.nuvio.app.core.network.NetworkCondition
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlayerBackgroundLookupsTest {
    @Test
    fun unreachableAddonServersCountAsOffline() {
        assertTrue(isOfflineCondition(NetworkCondition.NoInternet))
        assertTrue(isOfflineCondition(NetworkCondition.ServersUnreachable))
        assertFalse(isOfflineCondition(NetworkCondition.Online))
        assertFalse(isOfflineCondition(NetworkCondition.Unknown))
    }

    @Test
    fun playerMetaIsNotFetchedOffline() {
        assertTrue(shouldFetchPlayerMeta(videosEmpty = true, offline = false))
        assertFalse(shouldFetchPlayerMeta(videosEmpty = true, offline = true))
        assertFalse(shouldFetchPlayerMeta(videosEmpty = false, offline = false))
    }

    @Test
    fun addonSubtitlesAreAutoFetchedOnlyForOnlineStreams() {
        assertTrue(shouldAutoFetchAddonSubtitles("https://host/movie.mkv", offline = false))
        assertFalse(shouldAutoFetchAddonSubtitles("https://host/movie.mkv", offline = true))
        assertFalse(shouldAutoFetchAddonSubtitles("file:///storage/emulated/0/Movies/a.mkv", offline = false))
        assertFalse(shouldAutoFetchAddonSubtitles("content://com.android.externalstorage.documents/tree/x/document/y", offline = false))
    }

    @Test
    fun conditionNamesStayInSync() {
        assertEquals(
            setOf("NoInternet", "ServersUnreachable"),
            NetworkCondition.entries.filter(::isOfflineCondition).map { it.name }.toSet(),
        )
    }
}
