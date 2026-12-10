package com.nuvio.app.features.downloads

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadResumeTest {
    @Test
    fun parsesContentRangeForms() {
        assertEquals(HttpContentRange(5, 10, 11), parseHttpContentRange("bytes 5-10/11"))
        assertEquals(HttpContentRange(0, 9, null), parseHttpContentRange("bytes 0-9/*"))
        assertEquals(HttpContentRange(null, null, 5), parseHttpContentRange("bytes */5"))
        assertNull(parseHttpContentRange("bytes 10-5/11"))
        assertNull(parseHttpContentRange("bytes 5-11/11"))
        assertNull(parseHttpContentRange("garbage"))
        assertNull(parseHttpContentRange(null))
    }

    @Test
    fun matching206Resumes() {
        assertEquals(RangeOutcome.Resume, classifyRangeResponse(5, 206, "bytes 5-10/11", 11))
        assertEquals(RangeOutcome.Resume, classifyRangeResponse(5, 206, "bytes 5-10/11", null))
    }

    @Test
    fun wrongStartOrChangedSizeRestarts() {
        assertIs<RangeOutcome.Restart>(classifyRangeResponse(5, 206, "bytes 2-4/5", 5))
        assertIs<RangeOutcome.Restart>(classifyRangeResponse(5, 206, null, null))
        assertIs<RangeOutcome.Restart>(classifyRangeResponse(5, 206, "bytes 5-10/11", 20))
    }

    @Test
    fun ignoredRangeRestarts() {
        assertIs<RangeOutcome.Restart>(classifyRangeResponse(5, 200, null, null))
    }

    @Test
    fun unsatisfiedRangeIsCompleteOnlyWhenOffsetEqualsTotal() {
        assertEquals(RangeOutcome.AlreadyComplete, classifyRangeResponse(5, 416, "bytes */5", null))
        assertIs<RangeOutcome.Restart>(classifyRangeResponse(5, 416, "bytes */9", null))
        assertIs<RangeOutcome.Restart>(classifyRangeResponse(5, 416, null, null))
    }

    @Test
    fun noOffsetIsAFreshDownloadAndErrorsFail() {
        assertEquals(RangeOutcome.Fresh, classifyRangeResponse(0, 200, null, null))
        assertEquals(RangeOutcome.Failed, classifyRangeResponse(0, 404, null, null))
        assertEquals(RangeOutcome.Failed, classifyRangeResponse(5, 503, null, null))
    }

    private val file = ByteArray(300_000) { (it * 31 + 7).toByte() }

    private fun remote(source: ByteArray = file, total: Long = source.size.toLong(), log: MutableList<LongRange>? = null):
        suspend (Long, Long) -> RangeProbe? = { start, end ->
        log?.add(start..end)
        RangeProbe(206, "bytes $start-$end/$total", source.copyOfRange(start.toInt(), (end + 1).toInt()))
    }

    private fun local(partial: ByteArray): (Long, Int) -> ByteArray = { offset, length ->
        partial.copyOfRange(offset.toInt(), offset.toInt() + length)
    }

    @Test
    fun identicalFileResumesAtThePartialLength() = runTest {
        val partial = file.copyOf(200_000)
        val log = mutableListOf<LongRange>()
        val verdict = verifyResumeOverlap(partial.size.toLong(), file.size.toLong(), local(partial), remote(log = log))
        assertEquals(ResumeVerdict.Resume(200_000), verdict)
        // Head and the 64 KB just before the resume offset, nothing else.
        assertEquals(listOf(0L..65_535L, 134_464L..199_999L), log)
    }

    @Test
    fun smallPartialIsCheckedWithASingleRequest() = runTest {
        val partial = file.copyOf(1_000)
        val log = mutableListOf<LongRange>()
        assertEquals(
            ResumeVerdict.Resume(1_000),
            verifyResumeOverlap(1_000, file.size.toLong(), local(partial), remote(log = log)),
        )
        assertEquals(1, log.size)
    }

    @Test
    fun differentTotalSizeRestarts() = runTest {
        val partial = file.copyOf(1_000)
        val verdict = verifyResumeOverlap(1_000, 123L, local(partial), remote())
        assertIs<ResumeVerdict.Restart>(verdict)
    }

    @Test
    fun sameSizeButDifferentHeadRestarts() = runTest {
        val other = file.copyOf().also { it[10] = (it[10] + 1).toByte() }
        val partial = file.copyOf(200_000)
        val verdict = verifyResumeOverlap(200_000, file.size.toLong(), local(partial), remote(other))
        assertIs<ResumeVerdict.Restart>(verdict)
    }

    @Test
    fun sameSizeButDifferentTailRestarts() = runTest {
        val other = file.copyOf().also { it[199_999] = (it[199_999] + 1).toByte() }
        val partial = file.copyOf(200_000)
        val verdict = verifyResumeOverlap(200_000, file.size.toLong(), local(partial), remote(other))
        assertIs<ResumeVerdict.Restart>(verdict)
    }

    @Test
    fun serverWithoutRangeSupportRestarts() = runTest {
        val partial = file.copyOf(1_000)
        val verdict = verifyResumeOverlap(
            1_000, file.size.toLong(), local(partial),
            { _, _ -> RangeProbe(200, null, file) },
        )
        assertIs<ResumeVerdict.Restart>(verdict)
    }

    @Test
    fun failedProbeUnknownTotalAndEmptyPartialRestart() = runTest {
        val partial = file.copyOf(1_000)
        assertIs<ResumeVerdict.Restart>(verifyResumeOverlap(1_000, file.size.toLong(), local(partial), { _, _ -> null }))
        assertIs<ResumeVerdict.Restart>(verifyResumeOverlap(1_000, null, local(partial), remote()))
        assertIs<ResumeVerdict.Restart>(verifyResumeOverlap(0, file.size.toLong(), local(partial), remote()))
        assertIs<ResumeVerdict.Restart>(verifyResumeOverlap(400_000, file.size.toLong(), local(partial), remote()))
    }

    @Test
    fun probeThatAnswersTheWrongRangeIsRejected() = runTest {
        val partial = file.copyOf(1_000)
        val verdict = verifyResumeOverlap(
            1_000, file.size.toLong(), local(partial),
            { start, end -> RangeProbe(206, "bytes ${start + 1}-${end + 1}/${file.size}", file.copyOfRange(1, 1_001)) },
        )
        assertIs<ResumeVerdict.Restart>(verdict)
    }

    private fun item(
        status: DownloadStatus,
        downloaded: Long = 0L,
        total: Long? = null,
        torrent: DownloadTorrentSource? = null,
    ) = DownloadItem(
        id = "a", contentType = "movie", parentMetaId = "m", parentMetaType = "movie", videoId = "m",
        title = "T", streamTitle = "s", providerName = "p", sourceUrl = "https://x/y.mkv", torrent = torrent,
        fileName = "T_a.mkv", status = status, downloadedBytes = downloaded, totalBytes = total,
        createdAtEpochMs = 1, updatedAtEpochMs = 1,
    )

    @Test
    fun finishedDownloadIsKeptUntilTheNewOneCompletes() {
        val done = item(DownloadStatus.Completed, 10, 10)
        assertEquals(ReplacementKind.KeepOldUntilDone, planReplacement(done, true, false))
        assertEquals(ReplacementKind.Discard, planReplacement(done, false, false))
    }

    @Test
    fun unfinishedDownloadWithBytesIsAdopted() {
        assertEquals(ReplacementKind.AdoptPartial, planReplacement(item(DownloadStatus.Paused, 5, 10), false, false))
        assertEquals(ReplacementKind.AdoptPartial, planReplacement(item(DownloadStatus.Failed, 5, 10), false, false))
        assertEquals(ReplacementKind.Discard, planReplacement(item(DownloadStatus.Paused, 0, 10), false, false))
        assertEquals(ReplacementKind.Discard, planReplacement(item(DownloadStatus.Paused, 5, null), false, false))
        assertEquals(ReplacementKind.None, planReplacement(null, false, false))
        assertTrue(planReplacement(item(DownloadStatus.Paused, 5, 10), false, true) == ReplacementKind.Discard)
    }

    @Test
    fun adoptedDownloadStartsFromTheSafeLength() {
        assertEquals(400L, adoptedStartBytes(800L, 400L))
        assertEquals(800L, adoptedStartBytes(800L, 900L))
        assertEquals(800L, adoptedStartBytes(800L, null))
        // Nothing safe on disk yet: keep the old figure so the replacement is still adoptable.
        assertEquals(800L, adoptedStartBytes(800L, 0L))
        assertEquals(0L, adoptedStartBytes(-1L, 5L))
    }
}
