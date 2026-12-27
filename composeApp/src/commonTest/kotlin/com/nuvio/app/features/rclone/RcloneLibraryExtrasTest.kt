package com.nuvio.app.features.rclone

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.tracking.TrackingMediaKind
import com.nuvio.app.features.watched.watchedItemKey
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun hit(
    path: String,
    remote: String = "gd",
    title: String? = "The Matrix",
    year: Int? = 1999,
    season: Int? = null,
    episode: Int? = null,
    matchId: String? = null,
    badges: String = "1080p",
) = IndexHit(remote, path, path.substringAfterLast('/'), 1_000L, title, year, season, episode, badges, matchId)

private fun entry(
    parent: String,
    video: String = parent,
    percent: Float? = null,
    completed: Boolean = false,
    updated: Long = 1L,
) = WatchProgressEntry(
    contentType = "movie",
    parentMetaId = parent,
    parentMetaType = "movie",
    videoId = video,
    title = "t",
    lastPositionMs = 1_000L,
    durationMs = 0L,
    lastUpdatedEpochMs = updated,
    isCompleted = completed,
    progressPercent = percent,
)

class RcloneWatchTest {
    private val file = RcloneItemRef("gd", "Movies/A.mkv")

    @Test
    fun noEntryMeansNothingWatched() {
        val state = RcloneWatch.resolve("gd", "Movies/A.mkv", emptyList(), emptySet())
        assertFalse(state.watched)
        assertFalse(state.inProgress)
    }

    @Test
    fun partialProgressShowsTheBar() {
        val state = RcloneWatch.resolve("gd", "Movies/A.mkv", listOf(entry(file.encode(), percent = 40f)), emptySet())
        assertTrue(state.inProgress)
        assertEquals(0.4f, state.fraction, 0.001f)
    }

    @Test
    fun theNewestEntryOfEitherIdWins() {
        val cloud = RclonePaths.videoId("gd", "Movies/A.mkv")
        val entries = listOf(entry(file.encode(), percent = 10f, updated = 1), entry(cloud, percent = 70f, updated = 2))
        assertEquals(0.7f, RcloneWatch.resolve("gd", "Movies/A.mkv", entries, emptySet()).fraction, 0.001f)
    }

    @Test
    fun completedEntryOrWatchedKeyIsWatched() {
        val done = RcloneWatch.resolve("gd", "Movies/A.mkv", listOf(entry(file.encode(), completed = true)), emptySet())
        assertTrue(done.watched)
        assertFalse(done.inProgress)
        val marked = RcloneWatch.resolve("gd", "Movies/A.mkv", emptyList(), setOf(watchedItemKey("movie", file.encode())))
        assertTrue(marked.watched)
    }

    @Test
    fun otherFilesDoNotLeakIn() {
        val other = RcloneItemRef("gd", "Movies/B.mkv").encode()
        val state = RcloneWatch.resolve("gd", "Movies/A.mkv", listOf(entry(other, completed = true)), setOf(watchedItemKey("movie", other)))
        assertFalse(state.watched)
    }
}

class RcloneDownloadsTest {
    @Test
    fun urlPathDecodesWhatEncodeUrlPathWrote() {
        for (path in listOf("Movies/A B (2019).mkv", "Filme/Müller & Söhne 100%.mkv", "日本/アニメ 01.mkv", "a/b+c.mkv")) {
            val url = RclonePaths.fileUrl("http://127.0.0.1:41873/", path)
            assertEquals(path, RcloneDownloads.urlPath(url))
        }
    }

    @Test
    fun urlPathIgnoresQueryAndNeedsAPath() {
        assertEquals("a b.mkv", RcloneDownloads.urlPath("http://127.0.0.1:1/a%20b.mkv?x=1"))
        assertNull(RcloneDownloads.urlPath("http://127.0.0.1:1/"))
        assertNull(RcloneDownloads.urlPath("nonsense"))
    }

    @Test
    fun aBadPercentSequenceStaysAsWritten() {
        assertEquals("100%", RcloneDownloads.percentDecode("100%"))
        assertEquals("a%zzb", RcloneDownloads.percentDecode("a%zzb"))
    }

    @Test
    fun remoteComesFromTheStreamLineAndLongestNameWins() {
        val line = RcloneStreamMatcher.detail(hit("Movies/A.mkv", remote = "gd-crypt"))
        assertEquals("gd-crypt", RcloneDownloads.remoteOf(line, listOf("gd", "gd-crypt")))
        assertNull(RcloneDownloads.remoteOf(line, listOf("other")))
        assertNull(RcloneDownloads.remoteOf(null, listOf("gd")))
    }

    @Test
    fun aMovieIsGroupedByItsMatchedIdElseByItsFile() {
        val plain = RcloneDownloads.targetFor(hit("Movies/The Matrix (1999).mkv"))
        assertEquals("movie", plain.contentType)
        assertEquals(RcloneItemRef("gd", "Movies/The Matrix (1999).mkv").encode(), plain.parentMetaId)
        val matched = RcloneDownloads.targetFor(hit("Movies/The Matrix (1999).mkv", matchId = "tmdb:movie:603|imdb:tt0133093"))
        assertEquals("tt0133093", matched.parentMetaId)
        // The video id is always the cloud id, which the offline badge and the Downloaded group recognise.
        assertEquals(RclonePaths.videoId("gd", "Movies/The Matrix (1999).mkv"), matched.videoId)
        assertEquals(RclonePaths.videoId("gd", "Movies/The Matrix (1999).mkv"), plain.videoId)
        assertNull(matched.season)
    }

    @Test
    fun episodesOfOneShowShareAParent() {
        val a = RcloneDownloads.targetFor(hit("Show/S01E01.mkv", title = "Some Show", year = null, season = 1, episode = 1))
        val b = RcloneDownloads.targetFor(hit("Show/S01E02.mkv", title = "Some Show", year = null, season = 1, episode = 2))
        assertEquals("series", a.contentType)
        assertEquals(a.parentMetaId, b.parentMetaId)
        assertEquals(2, b.episode)
        assertEquals(RclonePaths.videoId("gd", "Show/S01E01.mkv"), a.videoId)
        // A file without a season is season 1.
        assertEquals(1, RcloneDownloads.targetFor(hit("Show/05.mkv", title = "Some Show", year = null, episode = 5)).season)
    }
}

class RcloneTrackingTest {
    @AfterTest
    fun reset() = RcloneTracking.forget()

    @Test
    fun matchIdBecomesCatalogIdAndTrackerIds() {
        val movie = assertNotNull(RcloneTracking.identityOf("tmdb:movie:603|imdb:tt0133093", null))
        assertEquals("tt0133093", movie.catalogId)
        assertEquals("movie", movie.type)
        assertEquals("tt0133093", movie.ids.imdb)
        assertEquals(603L, movie.ids.tmdb)
        val noImdb = assertNotNull(RcloneTracking.identityOf("tmdb:tv:1399", 2))
        assertEquals("tmdb:1399", noImdb.catalogId)
        assertEquals("series", noImdb.type)
        assertEquals(TrackingMediaKind.SHOW, noImdb.kind)
        val anime = assertNotNull(RcloneTracking.identityOf("anilist:21", 5))
        assertEquals("anilist:21", anime.catalogId)
        assertEquals(TrackingMediaKind.ANIME, anime.kind)
        assertEquals(21L, anime.ids.anilist)
    }

    @Test
    fun noUsableMatchIdMeansNoIdentity() {
        assertNull(RcloneTracking.identityOf(null, null))
        assertNull(RcloneTracking.identityOf("", null))
        assertNull(RcloneTracking.identityOf("tmdb:movie:x", null))
    }

    @Test
    fun bothPlaybackIdsNameTheSameFile() {
        val expected = RcloneItemRef("gd", "a/b:c.mkv").encode()
        assertEquals(expected, RcloneTracking.fileKey(expected))
        assertEquals(expected, RcloneTracking.fileKey(RclonePaths.videoId("gd", "a/b:c.mkv")))
        assertNull(RcloneTracking.fileKey("tt0133093"))
        assertNull(RcloneTracking.fileKey(null))
    }

    @Test
    fun anUnmatchedCloudFileIsNeverScrobbled() {
        val id = RcloneItemRef("gd", "Movies/A.mkv").encode()
        RcloneTracking.remember(hit("Movies/A.mkv"))
        val media = assertNotNull(RcloneTracking.mediaFor(id, id, "movie"))
        assertFalse(media.hasResolvableIdentity)
        // The same through the id Continue Watching resumes with.
        val resumed = RclonePaths.videoId("gd", "Movies/A.mkv")
        assertFalse(assertNotNull(RcloneTracking.mediaFor(resumed, resumed, "cloud")).hasResolvableIdentity)
    }

    @Test
    fun aMatchedMovieScrobblesUnderItsTitle() {
        val file = hit("Movies/A.mkv", matchId = "tmdb:movie:603|imdb:tt0133093")
        RcloneTracking.remember(file)
        val id = RcloneItemRef("gd", file.path).encode()
        val media = assertNotNull(RcloneTracking.mediaFor(id, id, "movie"))
        assertTrue(media.hasResolvableIdentity)
        assertEquals("tt0133093", media.ids.imdb)
        assertEquals(TrackingMediaKind.MOVIE, media.kind)
        assertNull(media.episode)
        assertEquals(1999, media.year)
    }

    @Test
    fun aMatchedEpisodeCarriesSeasonAndEpisode() {
        val file = hit("Show/S02E05.mkv", title = "Show", year = null, season = 2, episode = 5, matchId = "tmdb:tv:1399|imdb:tt0944947")
        RcloneTracking.remember(file)
        val media = assertNotNull(RcloneTracking.mediaFor(RcloneItemRef("gd", file.path).encode(), null, "movie"))
        assertEquals(TrackingMediaKind.SHOW, media.kind)
        assertEquals(2, media.episode?.season)
        assertEquals(5, media.episode?.number)
    }

    @Test
    fun aDownloadUnderTheRealCatalogueIdScrobblesThroughTheNormalPath() {
        val file = hit("Movies/A.mkv", matchId = "tmdb:movie:603|imdb:tt0133093")
        RcloneTracking.remember(file)
        val video = RclonePaths.videoId("gd", file.path)
        assertNull(RcloneTracking.mediaFor("tt0133093", video, "movie"))
    }

    @Test
    fun otherIdsAreLeftToTheNormalPath() {
        assertNull(RcloneTracking.mediaFor("tt0133093", "tt0133093", "movie"))
    }

    @Test
    fun rememberingAnUnmatchedRowForgetsAnOldMatch() {
        val path = "Movies/A.mkv"
        RcloneTracking.remember(hit(path, matchId = "imdb:tt0133093"))
        assertNotNull(RcloneTracking.knownFile(RcloneItemRef("gd", path).encode()))
        RcloneTracking.remember(hit(path))
        assertNull(RcloneTracking.knownFile(RcloneItemRef("gd", path).encode()))
    }

    @Test
    fun saveUsesTheMatchedTitleOnlyForAMatchedFile() {
        val matchedPath = "Movies/A.mkv"
        RcloneTracking.remember(hit(matchedPath, matchId = "tmdb:movie:603|imdb:tt0133093"))
        val page = MetaDetails(id = RcloneItemRef("gd", matchedPath).encode(), type = "movie", name = "The Matrix")
        val saved = RcloneTracking.saveTarget(page)
        assertEquals("tt0133093", saved.id)
        assertEquals("movie", saved.type)
        val unmatched = MetaDetails(id = RcloneItemRef("gd", "Movies/B.mkv").encode(), type = "movie", name = "B")
        assertEquals(unmatched, RcloneTracking.saveTarget(unmatched))
        val plain = MetaDetails(id = "tt1", type = "movie", name = "X")
        assertEquals(plain, RcloneTracking.saveTarget(plain))
    }
}

class RcloneRecentRowTest {
    @Test
    fun aMatchedFileShowsItsPosterAndYear() {
        val info = RcloneMatchInfo("The Matrix", 1999, ArtMedia.Movie, "https://img/p.jpg", "tt0133093")
        val card = RcloneRecent.preview(hit("Movies/matrix.mkv"), info)
        assertEquals("https://img/p.jpg", card.poster)
        assertEquals("The Matrix", card.name)
        assertEquals("1999", card.releaseInfo)
        assertEquals(RcloneItemRef("gd", "Movies/matrix.mkv").encode(), card.id)
    }

    @Test
    fun anUnmatchedFileShowsNameAndBadges() {
        val card = RcloneRecent.preview(hit("Movies/matrix.mkv", badges = "2160p · HDR "), null)
        assertNull(card.poster)
        assertEquals("2160p · HDR", card.releaseInfo)
        assertEquals("The Matrix (1999)", card.name)
    }

    @Test
    fun aMatchWithoutAPosterFallsBackToTheNameCard() {
        val info = RcloneMatchInfo("The Matrix", 1999, ArtMedia.Movie, null, null)
        assertNull(RcloneRecent.preview(hit("Movies/matrix.mkv"), info).poster)
    }

    @Test
    fun theHomeKeyIsRecognised() {
        assertTrue(RcloneRecent.isHomeKey(RcloneRecent.HOME_KEY))
        assertFalse(RcloneRecent.isHomeKey("server:1:2"))
    }
}

class RcloneCorrectionTest {
    @AfterTest
    fun reset() = RcloneTracking.forget()

    private val query = ArtQuery("Matrix", 1999, null, null, false)
    private fun candidate(title: String, year: Int?) = ArtCandidate("tmdb", "1", ArtMedia.Movie, title, emptyList(), year, "https://img/p.jpg")

    @Test
    fun theYearFieldTakesFourDigitsOrNothing() {
        assertEquals(1999, parseCorrectionYear(" 1999 "))
        assertNull(parseCorrectionYear("99"))
        assertNull(parseCorrectionYear(""))
        assertNull(parseCorrectionYear("19a9"))
    }

    @Test
    fun aConfirmedIdKeepsItsTitleIdsAndSaysSo() {
        val id = "tmdb:movie:603|imdb:tt0133093"
        assertFalse(RcloneMatchId.isConfirmed(id))
        val confirmed = RcloneMatchId.confirm(id)
        assertTrue(RcloneMatchId.isConfirmed(confirmed))
        assertEquals(confirmed, RcloneMatchId.confirm(confirmed))
        assertEquals(RcloneMatchId.titlePageIds(id), RcloneMatchId.titlePageIds(confirmed))
        assertEquals("tt0133093", RcloneTracking.identityOf(confirmed, null)?.catalogId)
    }

    @Test
    fun theCorrectedIdReplacesTheOldOneForTrackingAndSave() {
        val path = "Movies/matrix.mkv"
        RcloneTracking.remember(hit(path, matchId = "tmdb:movie:111|imdb:tt0000111"))
        assertEquals("tt0000111", RcloneTracking.knownFile(RcloneItemRef("gd", path).encode())?.identity?.catalogId)
        RcloneTracking.remember(hit(path, matchId = RcloneMatchId.confirm("tmdb:movie:603|imdb:tt0133093")))
        assertEquals("tt0133093", RcloneTracking.knownFile(RcloneItemRef("gd", path).encode())?.identity?.catalogId)
    }

    @Test
    fun anUnconfirmedMatchNeedsTheConfidenceThreshold() {
        // Only what passes best() is ever written as an id; anything below the bar is dropped, so it is never scrobbled.
        assertNull(RcloneMatcher.best(query, listOf(candidate("Completely Different Film", 1999))))
        assertNull(RcloneMatcher.best(query, listOf(candidate("Matrix", 1971))))
        assertNotNull(RcloneMatcher.best(query, listOf(candidate("Matrix", 1999))))
    }
}
