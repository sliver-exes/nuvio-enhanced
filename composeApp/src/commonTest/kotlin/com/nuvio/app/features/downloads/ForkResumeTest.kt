package com.nuvio.app.features.downloads

import com.nuvio.app.features.streams.StreamItem
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Issue 22 (a changed link continues the partial file) and the host rules of issue 23. */
class ForkResumeTest {
    private val file = ByteArray(400_000) { (it * 31 + 7).toByte() }
    private val total = file.size.toLong()

    private fun remote(
        source: ByteArray = file,
        sourceTotal: Long = source.size.toLong(),
        validator: String? = "\"v1\"",
        log: MutableList<LongRange>? = null,
        status: Int = 206,
    ): suspend (Long, Long) -> RangeProbe? = { start, end ->
        log?.add(start..end)
        if (status != 206) RangeProbe(status, null, ByteArray(0))
        else RangeProbe(206, "bytes $start-$end/$sourceTotal", source.copyOfRange(start.toInt(), (end + 1).toInt()), validator)
    }

    private fun local(partial: ByteArray): (Long, Int) -> ByteArray = { offset, length -> partial.copyOfRange(offset.toInt(), offset.toInt() + length) }

    private suspend fun check(
        ranges: List<Pair<Long, Long>>,
        disk: ByteArray = file,
        previous: String? = "\"v1\"",
        remote: suspend (Long, Long) -> RangeProbe? = remote(),
        expectedTotal: Long? = total,
    ) = checkSameFile(ranges, expectedTotal, previous, local(disk), remote)

    // ---- same-file check ------------------------------------------------------------------------------------------

    @Test
    fun sameLengthValidatorAndBytesIsTheSameFile() = runTest {
        val log = mutableListOf<LongRange>()
        val verdict = check(listOf(0L to 200_000L), remote = remote(log = log))
        assertEquals(SameFile.Yes(prefixOnly = false, validator = "\"v1\""), verdict)
        // A 64 KB sample at each end of the finished range, nothing more.
        assertEquals(listOf(0L..65_535L, 134_464L..199_999L), log)
    }

    @Test
    fun sampleIsTakenAtAFinishedOffsetNotAtTheStartOfTheFile() = runTest {
        val log = mutableListOf<LongRange>()
        val verdict = check(listOf(100_000L to 130_000L), remote = remote(log = log))
        assertIs<SameFile.Yes>(verdict)
        assertEquals(listOf(100_000L..129_999L), log)
    }

    @Test
    fun differentTotalLengthIsAnotherFile() = runTest {
        val longer = file + ByteArray(10)
        assertEquals("size ${longer.size} instead of $total", (check(listOf(0L to 1000L), remote = remote(source = longer)) as SameFile.No).reason)
    }

    @Test
    fun differentValidatorIsAnotherFileButAnAbsentOneIsNot() = runTest {
        assertIs<SameFile.No>(check(listOf(0L to 1000L), remote = remote(validator = "\"v2\"")))
        assertIs<SameFile.Yes>(check(listOf(0L to 1000L), remote = remote(validator = null)))
        assertIs<SameFile.Yes>(check(listOf(0L to 1000L), previous = null, remote = remote(validator = "\"v2\"")))
        // Last-Modified is compared the same way when that is all the host gives.
        val modified = "Tue, 05 Jan 2027 10:00:00 GMT"
        assertIs<SameFile.Yes>(check(listOf(0L to 1000L), previous = modified, remote = remote(validator = modified)))
        assertIs<SameFile.No>(check(listOf(0L to 1000L), previous = modified, remote = remote(validator = "Tue, 05 Jan 2027 11:00:00 GMT")))
    }

    @Test
    fun differentBytesAreAnotherFile() = runTest {
        val other = file.copyOf().also { it[5] = (it[5] + 1).toByte() }
        assertIs<SameFile.No>(check(listOf(0L to 1000L), remote = remote(source = other)))
    }

    @Test
    fun aBadLaterRangeOnlyLimitsWhatIsKept() = runTest {
        val disk = file.copyOf().also { it[300_000] = (it[300_000] + 1).toByte() }
        val verdict = check(listOf(0L to 10_000L, 290_000L to 310_000L), disk = disk)
        assertEquals(SameFile.Yes(prefixOnly = true, validator = "\"v1\""), verdict)
    }

    @Test
    fun aLinkThatAnswersNothingUsefulIsUnverifiedNeverDifferent() = runTest {
        assertEquals(SameFile.Unverified("HTTP 403", 403), check(listOf(0L to 1000L), remote = remote(status = 403)))
        assertEquals(SameFile.Unverified("no answer", null), check(listOf(0L to 1000L), remote = { _, _ -> null }))
    }

    @Test
    fun aLinkThatIgnoresRangeCannotContinueAPartial() = runTest {
        assertIs<SameFile.No>(check(listOf(0L to 1000L), remote = remote(status = 200)))
    }

    @Test
    fun unknownSizeOrOversizedPartialIsNotVerifiable() = runTest {
        assertIs<SameFile.No>(check(listOf(0L to 1000L), expectedTotal = null))
        assertIs<SameFile.No>(check(listOf(0L to total + 1)))
        assertIs<SameFile.Unverified>(check(emptyList()))
    }

    // ---- attaching a new link ---------------------------------------------------------------------------------------

    private fun urlItem(status: DownloadStatus, url: String, name: String = "Film.mkv", bytes: Long = 500, totalBytes: Long? = 1000) =
        buildUrlDownloadItem("d1", url, emptyMap(), name, 1L).copy(status = status, downloadedBytes = bytes, totalBytes = totalBytes)

    @Test
    fun theSameFileUnderANewLinkAttachesToTheUnfinishedOne() {
        val failed = urlItem(DownloadStatus.Failed, "https://a.example/x")
        assertEquals(failed, pickPartialToAttach(listOf(failed), urlDownloadShownName("https://b.example/y", "Film.mkv"), "https://b.example/y"))
        val paused = urlItem(DownloadStatus.Paused, "https://a.example/x")
        assertNotNull(pickPartialToAttach(listOf(paused), "Film.mkv", "https://b.example/y"))
    }

    @Test
    fun nothingAttachesWhenThereIsNoPartialOrItIsAnotherFile() {
        assertNull(pickPartialToAttach(listOf(urlItem(DownloadStatus.Completed, "https://a.example/x")), "Film.mkv", "https://b.example/y"))
        assertNull(pickPartialToAttach(listOf(urlItem(DownloadStatus.Downloading, "https://a.example/x")), "Film.mkv", "https://b.example/y"))
        assertNull(pickPartialToAttach(listOf(urlItem(DownloadStatus.Failed, "https://a.example/x", bytes = 0)), "Film.mkv", "https://b.example/y"))
        assertNull(pickPartialToAttach(listOf(urlItem(DownloadStatus.Failed, "https://a.example/x", totalBytes = null)), "Film.mkv", "https://b.example/y"))
        assertNull(pickPartialToAttach(listOf(urlItem(DownloadStatus.Failed, "https://a.example/x")), "Other.mkv", "https://b.example/y"))
        // The link it already has is an ordinary duplicate, not a new link.
        assertNull(pickPartialToAttach(listOf(urlItem(DownloadStatus.Failed, "https://a.example/x")), "Film.mkv", "https://a.example/x"))
    }

    @Test
    fun attachingKeepsTheFileNameAndAsksForTheCheck() {
        val failed = urlItem(DownloadStatus.Failed, "https://a.example/x").copy(errorMessage = "HTTP 403")
        val attached = failed.withNewSource("https://b.example/y", mapOf("Cookie" to "a=b"), 9L)
        assertEquals(failed.fileName, attached.fileName)
        assertEquals(failed.fileName, attached.resumeFromFileName, "the transfer verifies the new link before it writes")
        assertEquals(DownloadStatus.Queued, attached.status)
        assertEquals("https://b.example/y", attached.sourceUrl)
        assertNull(attached.errorMessage)
        assertEquals(500L, attached.downloadedBytes)
        assertEquals(1000L, attached.totalBytes)
    }

    @Test
    fun aStreamEnqueuedAgainAdoptsTheUnfinishedPartial() {
        val failed = urlItem(DownloadStatus.Failed, "https://a.example/x")
        assertEquals(ReplacementKind.AdoptPartial, planReplacement(failed, existingHasPlayableFile = false, newIsTorrent = false))
        assertEquals(ReplacementKind.Discard, planReplacement(failed.copy(downloadedBytes = 0), false, false))
    }

    // ---- expired link -----------------------------------------------------------------------------------------------

    private val stream = StreamItem(name = "Torbox 1080p", description = "Film.2027.1080p.mkv", url = "https://old.example/t1", addonName = "Torbox", addonId = "torbox")

    private fun streamItem(s: StreamItem = stream) = urlItem(DownloadStatus.Failed, s.url!!).copy(
        parentMetaId = "tt1", providerAddonId = s.addonId, streamTitle = s.streamLabel, streamSubtitle = s.streamSubtitle,
        sourceStreamKey = com.nuvio.app.features.fork.ForkStreamKeys.of(s),
    )

    @Test
    fun theSameStreamWithANewLinkIsFoundAgain() {
        val fresh = stream.copy(url = "https://new.example/t2")
        val others = listOf(stream.copy(name = "Torbox 720p", url = "https://new.example/other"), fresh, fresh.copy(addonId = "other"))
        assertEquals(fresh, pickReresolved(streamItem(), others))
    }

    @Test
    fun anUnchangedLinkIsMatchedByItsKeyFirst() {
        val twin = stream.copy(url = "https://new.example/twin")
        assertEquals(stream, pickReresolved(streamItem(), listOf(twin, stream)))
    }

    @Test
    fun downloadsWithoutAnAddonSourceCannotBeRefreshed() {
        assertNull(pickReresolved(streamItem().copy(providerAddonId = null), listOf(stream)))
        assertNull(pickReresolved(streamItem(), listOf(stream.copy(addonId = "other"))))
        assertTrue(streamItem().canRefreshLink())
        assertFalse(streamItem().copy(status = DownloadStatus.Downloading).canRefreshLink())
        assertFalse(urlItem(DownloadStatus.Failed, "https://a.example/x").canRefreshLink(), "a browser link has no addon to ask")
    }

    @Test
    fun oneAutomaticLookupPerFailureUntilItMakesProgress() {
        val gate = ReresolveGate()
        assertTrue(gate.tryAcquire("d", 100))
        assertFalse(gate.tryAcquire("d", 100), "the new link failed at once: no loop")
        assertTrue(gate.tryAcquire("d", 101))
        assertTrue(gate.tryAcquire("e", 0))
    }

    @Test
    fun expiredStatusesAreTheOnesALinkDiesWith() {
        listOf(401, 403, 404, 410).forEach { assertTrue(isExpiredLinkStatus(it)) }
        listOf(200, 206, 408, 429, 500, 503).forEach { assertFalse(isExpiredLinkStatus(it)) }
    }

    @Test
    fun aFailureSignalIsReadOnce() {
        ForkResumeSignals.markStatus("x", 403)
        assertEquals(ResumeFailure.ExpiredLink, ForkResumeSignals.take("x"))
        assertNull(ForkResumeSignals.take("x"))
        ForkResumeSignals.markStatus("x", 500)
        assertNull(ForkResumeSignals.take("x"))
    }

    // ---- hosts (issue 23) -------------------------------------------------------------------------------------------

    @Test
    fun aRefusalHalvesTheHostShareAndACleanFileRaisesIt() {
        AdaptiveHostLimits.reset()
        val url = "https://cdn.example/a.mkv"
        assertEquals(8, AdaptiveHostLimits.allowed(url, 8))
        assertEquals(4, AdaptiveHostLimits.refused(url, 8))
        assertEquals(4, AdaptiveHostLimits.allowed("https://CDN.example/b.mkv?x=1", 8), "per host, not per file")
        assertEquals(2, AdaptiveHostLimits.refused(url, 4))
        assertEquals(1, AdaptiveHostLimits.refused(url, 2))
        assertEquals(1, AdaptiveHostLimits.refused(url, 1), "never under one")
        assertEquals(8, AdaptiveHostLimits.allowed("https://other.example/a", 8))
        AdaptiveHostLimits.clean(url, used = 1, wanted = 8)
        assertEquals(2, AdaptiveHostLimits.allowed(url, 8))
        AdaptiveHostLimits.clean(url, used = 1, wanted = 8)
        assertEquals(2, AdaptiveHostLimits.allowed(url, 8), "only a file that used the whole share ramps it")
        AdaptiveHostLimits.reset()
    }

    @Test
    fun aLaterRefusalNeverRaisesTheShare() {
        AdaptiveHostLimits.reset()
        val url = "https://cdn.example/a.mkv"
        AdaptiveHostLimits.refused(url, 2)
        assertEquals(1, AdaptiveHostLimits.allowed(url, 8))
        assertEquals(1, AdaptiveHostLimits.refused(url, 8))
        AdaptiveHostLimits.reset()
    }

    @Test
    fun everyRequestCarriesABrowserUserAgentUnlessTheLinkHasOne() {
        assertEquals(BROWSER_USER_AGENT, downloadRequestHeaders(emptyMap())["User-Agent"])
        assertEquals("X", downloadRequestHeaders(mapOf("user-agent" to "X"))["user-agent"])
        assertFalse(downloadRequestHeaders(mapOf("user-agent" to "X")).containsKey("User-Agent"))
        assertEquals("a=b", downloadRequestHeaders(mapOf("Cookie" to "a=b"))["Cookie"])
    }

    @Test
    fun refusedStatusesAreTheOnesAFewerConnectionsTryCanCure() {
        listOf(401, 403, 429).forEach { assertTrue(isHostRefusalStatus(it)) }
        listOf(200, 206, 404, 410, 416, 500, 503).forEach { assertFalse(isHostRefusalStatus(it)) }
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 8000L), (1..5).map(::refusalBackoffMillis))
    }

    // ---- connections per download (issue 24) ------------------------------------------------------------------------

    @Test
    fun theRampClimbsWhileSpeedRisesAndFallsBackToTheLastGoodCount() {
        val ramp = RampPlanner(start = 1, max = 32)
        assertEquals(2, ramp.onSample(1.0))
        assertEquals(4, ramp.onSample(2.0))
        assertEquals(8, ramp.onSample(4.0))
        assertEquals(4, ramp.onSample(4.2), "8 connections were not 15% faster: back to 4")
        assertTrue(ramp.settled)
        assertEquals(4, ramp.best)
        assertNull(ramp.onSample(100.0), "a settled ramp stays put")
    }

    @Test
    fun theRampStopsAtTheMostItMayUse() {
        val ramp = RampPlanner(start = 1, max = 4)
        assertEquals(2, ramp.onSample(1.0))
        assertEquals(4, ramp.onSample(2.0))
        assertNull(ramp.onSample(4.0))
        assertTrue(ramp.settled)
        assertEquals(4, ramp.best)
    }

    @Test
    fun aRampStartsFromWhatTheHostDidBestBefore() {
        val ramp = RampPlanner(start = 8, max = 32)
        assertEquals(8, ramp.current)
        assertEquals(16, ramp.onSample(10.0))
        assertEquals(RampPlanner(start = 99, max = 32).current, 32, "never above the maximum")
    }

    @Test
    fun aRefusalEndsTheClimbAtTheCountThatWorked() {
        val ramp = RampPlanner(start = 1, max = 32)
        assertEquals(2, ramp.onSample(1.0))
        ramp.stopAt(1)
        assertTrue(ramp.settled)
        assertEquals(1, ramp.current)
        assertEquals(1, ramp.best)
        assertNull(ramp.onSample(2.0))
    }

    @Test
    fun theConnectionsSettingDefaultsToAutoAndKeepsWhatWasChosen() {
        assertEquals(ConnectionsSetting.Auto, ConnectionsSetting.DEFAULT)
        assertEquals(ConnectionsSetting.Auto, ConnectionsSetting.fromStorage(null))
        assertEquals(ConnectionsSetting.Auto, ConnectionsSetting.fromStorage("7"))
        assertEquals(listOf(null, 1, 2, 4, 8, 16, 32), ConnectionsSetting.entries.map { it.count })
        ConnectionsSetting.entries.forEach { assertEquals(it, ConnectionsSetting.fromStorage(it.storageValue)) }
        assertEquals(32, ConnectionsSetting.Auto.maxConnections)
        assertEquals(4, ConnectionsSetting.Four.maxConnections)
        assertEquals(32, SEGMENT_COUNT_MAX)
    }

    @Test
    fun aHostRemembersItsBestCount() {
        AdaptiveHostLimits.reset()
        assertNull(AdaptiveHostLimits.bestFor("https://cdn.example/a"))
        AdaptiveHostLimits.rememberBest("https://cdn.example/a", 16)
        assertEquals(16, AdaptiveHostLimits.bestFor("https://CDN.example/b?x"))
        AdaptiveHostLimits.reset()
    }
}
