package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RcloneSheetLogicTest {
    private val idle = IndexStatus(IndexRunState.Idle, 1_000L, 1_000L, 1_234L, 0)

    @Test
    fun theLineOfARemoteFollowsItsPlaceInTheQueue() {
        val state = RcloneIndexState(running = "a", runningFiles = 699, queued = listOf("b", "c"))
        assertEquals(RemoteLine.Running(699), RcloneSheetLogic.remoteLine("a", state))
        assertEquals(RemoteLine.Queued(1), RcloneSheetLogic.remoteLine("b", state))
        assertEquals(RemoteLine.Queued(2), RcloneSheetLogic.remoteLine("c", state))
    }

    @Test
    fun aRemoteSwitchedOffShowsOffNotPartial() {
        val none = IndexStatus(IndexRunState.Idle, 1, 0L, 40L, 0, leftFolders = 7)
        val state = RcloneIndexState(status = mapOf("a" to none))
        assertEquals(RemoteLine.Off, RcloneSheetLogic.remoteLine("a", state, active = false))
        assertEquals(RemoteLine.Partial(40L, 7L), RcloneSheetLogic.remoteLine("a", state, active = true))
    }

    @Test
    fun anIdleRemoteShowsWhatItsIndexHolds() {
        val state = RcloneIndexState(status = mapOf("a" to idle))
        assertEquals(RemoteLine.Indexed(1_000L, 1_234L), RcloneSheetLogic.remoteLine("a", state))
        assertEquals(RemoteLine.NotIndexed, RcloneSheetLogic.remoteLine("never", state))
    }

    @Test
    fun anIncompleteIndexReportsTheFoldersLeft() {
        val left = IndexStatus(IndexRunState.Idle, 3, 0L, 40L, 0, leftFolders = 7, lastFinishMs = 2_000L)
        val state = RcloneIndexState(status = mapOf("a" to left))
        assertEquals(RemoteLine.Partial(40L, 7L), RcloneSheetLogic.remoteLine("a", state))
        val none = IndexStatus(IndexRunState.Idle, 4, 0L, 40L, 0)
        assertEquals(RemoteLine.Partial(40L, 0L), RcloneSheetLogic.remoteLine("b", RcloneIndexState(status = mapOf("b" to none))))
    }

    @Test
    fun errorCodesOfWarningsAreNeverSizes() {
        val warnings = listOf(
            HealthWarning("Big", 2_500_000L, 1L),
            HealthWarning("Locked/a", RcloneIndexWarnings.UNREADABLE, 1L),
            HealthWarning("Locked/b", RcloneIndexWarnings.UNREADABLE, 1L),
            HealthWarning("Slow", RcloneIndexWarnings.RETRY_LATER, 1L),
        )
        val summary = WarningSummary.of(warnings)
        assertEquals(1, summary.tooBig!!.count)
        assertEquals("Big", summary.tooBig!!.firstPath)
        assertEquals(2, summary.unreadable!!.count)
        assertEquals("Locked/a", summary.unreadable!!.firstPath)
        assertEquals(1, summary.retryLater!!.count)
        assertEquals("Slow", summary.retryLater!!.firstPath)
        val onlyCodes = WarningSummary.of(warnings.drop(1))
        assertEquals(null, onlyCodes.tooBig)
        assertTrue(WarningSummary.of(emptyList()).isEmpty)
    }

    @Test
    fun theHeadOfALineHeldForWifiSaysSo() {
        val state = RcloneIndexState(queued = listOf("a", "b"), waitingForWifi = true)
        assertEquals(RemoteLine.WaitingForWifi, RcloneSheetLogic.remoteLine("a", state))
        assertEquals(RemoteLine.Queued(2), RcloneSheetLogic.remoteLine("b", state))
    }

    @Test
    fun aRowOffersStopWhileItsRemoteRunsOrWaits() {
        assertTrue(RcloneSheetLogic.showsStop(RemoteLine.Running(1)))
        assertTrue(RcloneSheetLogic.showsStop(RemoteLine.Queued(1)))
        assertTrue(RcloneSheetLogic.showsStop(RemoteLine.WaitingForWifi))
        assertFalse(RcloneSheetLogic.showsStop(RemoteLine.NotIndexed))
    }

    @Test
    fun theBottomButtonIsStopWhileARunOrQueueExists() {
        assertFalse(RcloneSheetLogic.showsStopAll(RcloneIndexState()))
        assertTrue(RcloneSheetLogic.showsStopAll(RcloneIndexState(running = "a")))
        assertTrue(RcloneSheetLogic.showsStopAll(RcloneIndexState(queued = listOf("a"))))
    }

    @Test
    fun onlySupportedSwitchedOnRemotesCount() {
        val remotes = listOf(RcloneRemote("a", "drive", true), RcloneRemote("b", "x", false), RcloneRemote("c", "drive", true))
        assertEquals(1, RcloneSheetLogic.activeCount(remotes, setOf("a", "b")))
        assertEquals(0, RcloneSheetLogic.activeCount(remotes, emptySet()))
    }
}
