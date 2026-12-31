package com.nuvio.app.features.sim.svc

import android.app.Application
import com.nuvio.app.features.rclone.IndexHit
import com.nuvio.app.features.rclone.RcloneIndexing
import com.nuvio.app.features.rclone.RcloneItemRef
import com.nuvio.app.features.rclone.sim.SimIndexStore
import com.nuvio.app.features.rclone.RcloneTracking
import com.nuvio.app.features.tracking.TrackingExternalIds
import com.nuvio.app.features.tracking.TrackingEpisode
import com.nuvio.app.features.tracking.TrackingMediaKind
import com.nuvio.app.features.tracking.TrackingMediaReference
import com.nuvio.app.features.tracking.TrackingScrobbleAction
import com.nuvio.app.features.tracking.TrackingScrobbleEvent
import com.nuvio.app.features.trakt.TraktAuthRepository
import com.nuvio.app.features.trakt.TraktAuthState
import com.nuvio.app.features.trakt.TraktAuthStorage
import com.nuvio.app.features.trakt.TraktConfig
import com.nuvio.app.features.trakt.TraktConnectionMode
import com.nuvio.app.features.trakt.TraktLibraryRepository
import com.nuvio.app.features.trakt.TraktLibraryStorage
import com.nuvio.app.features.trakt.TraktHistoryService
import com.nuvio.app.features.trakt.TraktEpisodeResolution
import com.nuvio.app.features.trakt.TraktSyncRepository
import com.nuvio.app.features.trakt.TraktSyncStorage
import com.nuvio.app.features.trakt.TraktTrackingProgressProvider
import com.nuvio.app.features.tracking.TrackingRefreshIntent
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.trakt.TraktScrobbleRepository
import com.nuvio.app.features.trakt.traktAuthJson
import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watching.sync.TraktWatchedSyncAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/*
 * Trakt against a mock api.trakt.tv (SimHttp redirects the constant BASE_URL "https://api.trakt.tv" of
 * TraktScrobbleRepository.kt, TraktAuthRepository.kt, TraktSyncRemote.kt, TraktLibraryRepository.kt
 * and TraktHistoryService.kt to the local server). The real repositories run unchanged: auth state in the
 * Robolectric SharedPreferences, the service gate (ServiceGates), the retry loops, the merge logic.
 *
 * Needs a Trakt client id in the build (TraktAuthRepository.hasRequiredCredentials; the token refresh
 * refuses to refresh a token without it). The sim workflow adds one to local.properties and sets NUVIO_SIM_SVC=1, where
 * a blank id is an error; a plain Check run without one skips these tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TraktSimTest {
    private lateinit var server: SimServer
    private val defaultTraktEpisode = TraktHistoryService.traktEpisode

    @Before
    fun setUp() {
        val present = TraktConfig.CLIENT_ID.isNotBlank()
        if (!present) check(System.getenv("NUVIO_SIM_SVC") != "1") { "NUVIO_SIM_SVC=1 but TRAKT_CLIENT_ID is blank in the build" }
        Assume.assumeTrue("TRAKT_CLIENT_ID is blank in this build; the Trakt simulation is skipped", present)
        // The cloud-mark lookup reads the rclone index; a host JVM has no sqlite native library, so use the in-memory store.
        RcloneIndexing.storeProvider = { SimIndexStore() }
        server = SimServer()
        TraktMock.defaults(server)
        SimHttp.install(mapOf("api.trakt.tv" to server.port), server.port)
        val context = RuntimeEnvironment.getApplication()
        TraktAuthStorage.initialize(context)
        TraktLibraryStorage.initialize(context)
        TraktSyncStorage.initialize(context)
        TraktAuthRepository.clearLocalState()
        TraktAuthRepository.onPushAccepted()
        TraktSyncRepository.clearLocalState()
        TraktLibraryRepository.clearLocalState()
        // Series mapping would call addon manifests; the scenarios here are about Trakt, so numbers pass through.
        TraktHistoryService.traktEpisode = { TraktEpisodeResolution.Unchanged }
        signIn()
    }

    @After
    fun tearDown() {
        SimHttp.restore()
        RcloneIndexing.storeProvider = null
        TraktHistoryService.traktEpisode = defaultTraktEpisode
        if (::server.isInitialized) server.close()
        // Leave no signed-in Trakt behind: other host tests in this JVM (ExternalPlaybackProgressTest) would push to it.
        // clearLocalState only resets memory: TraktAuthStorage keeps the Application's prefs object of this test, still holding
        // the sign-in, and a later test that never initialises it would read that and see Trakt connected.
        runCatching { TraktAuthStorage.removeProfile(1) }
        runCatching { TraktAuthRepository.clearLocalState() }
        runCatching { TraktSyncRepository.clearLocalState() }
        runCatching { TraktLibraryRepository.clearLocalState() }
    }

    private fun signIn(access: String = "access-1", refresh: String = "refresh-1") {
        val state = TraktAuthState(
            accessToken = access,
            refreshToken = refresh,
            tokenType = "bearer",
            createdAt = System.currentTimeMillis() / 1000L,
            expiresIn = 7_776_000,
            username = "simuser",
        )
        TraktAuthStorage.savePayload(1, traktAuthJson.encodeToString(state))
        TraktAuthRepository.onProfileChanged(1)
    }

    private fun movie(imdb: String, title: String) = TrackingMediaReference(
        kind = TrackingMediaKind.MOVIE,
        title = title,
        year = 2010,
        ids = TrackingExternalIds(imdb = imdb),
    )

    private fun scrobble(action: TrackingScrobbleAction, media: TrackingMediaReference, percent: Double) = runBlocking {
        withTimeout(120_000) { TraktScrobbleRepository.scrobble(1, action, TrackingScrobbleEvent(media, percent)) }
    }

    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun refreshSync() = runBlocking {
        withTimeout(120_000) { TraktSyncRepository.refresh(TrackingRefreshIntent.USER_INITIATED) }
    }

    /** commitStop refreshes asynchronously; give the background refresh a moment to reach the server. */
    private fun waitForActivities(atLeast: Int) = runBlocking {
        withTimeout(30_000) { while (server.count("GET", "/sync/last_activities") < atLeast) delay(25) }
    }

    // 1. scrobble start / pause / stop --------------------------------------------------------------------------

    @Test
    fun scrobble_start_pause_stop_reach_trakt_with_ids_progress_and_credentials() {
        val media = movie("tt9000001", "Sim One")
        scrobble(TrackingScrobbleAction.START, media, 12.0)
        scrobble(TrackingScrobbleAction.PAUSE, media, 40.0)
        scrobble(TrackingScrobbleAction.STOP, media, 41.0)

        val posts = server.requests.filter { it.method == "POST" && it.path.startsWith("/scrobble/") }
        assertEquals(listOf("start", "pause", "stop"), posts.map { it.path.substringAfterLast('/') })
        val first = obj(posts.first().body)
        assertEquals("tt9000001", first["movie"]!!.jsonObject["ids"]!!.jsonObject["imdb"]!!.jsonPrimitive.content)
        assertEquals(12.0, first["progress"]!!.jsonPrimitive.content.toDouble(), 0.01)
        assertEquals(41.0, obj(posts.last().body)["progress"]!!.jsonPrimitive.content.toDouble(), 0.01)
        posts.forEach { post ->
            assertEquals("Bearer access-1", post.header("authorization"))
            assertEquals("2", post.header("trakt-api-version"))
            assertEquals(TraktConfig.CLIENT_ID, post.header("trakt-api-key"))
        }
        // A delivered stop refreshes the sync snapshot (TraktScrobbleRepository.commitStop: refreshAsync after stop).
        waitForActivities(1)
    }

    @Test
    fun episode_scrobble_names_the_show_and_the_season_and_number() {
        val media = TrackingMediaReference(
            kind = TrackingMediaKind.SHOW,
            title = "Sim Show",
            year = 2019,
            ids = TrackingExternalIds(imdb = "tt9000002"),
            episode = TrackingEpisode(season = 2, number = 3, title = "Three"),
        )
        scrobble(TrackingScrobbleAction.START, media, 5.0)
        val post = server.requestsTo("POST", "/scrobble/start").single()
        val body = obj(post.body)
        assertEquals("tt9000002", body["show"]!!.jsonObject["ids"]!!.jsonObject["imdb"]!!.jsonPrimitive.content)
        assertEquals("2", body["episode"]!!.jsonObject["season"]!!.jsonPrimitive.content)
        assertEquals("3", body["episode"]!!.jsonObject["number"]!!.jsonPrimitive.content)
    }

    // 2. stop failing offline / 429 -> queued -> replayed ------------------------------------------------------------

    private fun failStopThenRecover(failure: SimReply, imdb: String): Pair<List<SimRequest>, List<SimRequest>> {
        server.on("POST", "/scrobble/stop", failure)
        scrobble(TrackingScrobbleAction.STOP, movie(imdb, "Queue Me"), 92.0)
        val failed = server.requestsTo("POST", "/scrobble/stop")
        val mark = server.requests.size
        server.on("POST", "/scrobble/stop", SimReply.json("""{"id":1}""", 201))
        // The next sync refresh is where a queued stop is replayed; twice, so a replay that repeats shows.
        refreshSync()
        refreshSync()
        val replayed = server.requests.after(mark).filter { it.method == "POST" && it.path == "/scrobble/stop" }
        return failed to replayed
    }

    @Test
    fun stop_rejected_with_429_is_queued_and_replayed_on_the_next_refresh() {
        val (failed, replayed) = failStopThenRecover(
            SimReply.json("{}", 429, mapOf("Retry-After" to "1")),
            "tt9000003",
        )
        assertTrue(failed.isNotEmpty(), "the stop never reached the server")
        assertEquals(1, replayed.size, "stop replays after recovery")
        assertEquals(failed.first().body, replayed.single().body)
    }

    @Test
    fun stop_lost_to_a_dropped_connection_is_queued_and_replayed_on_the_next_refresh() {
        val (failed, replayed) = failStopThenRecover(SimReply.drop(), "tt9000004")
        assertTrue(failed.isNotEmpty(), "the stop never reached the server")
        assertEquals(1, replayed.size, "stop replays after recovery")
        assertEquals(failed.first().body, replayed.first().body)
    }

    @Test
    fun stop_rejected_with_422_is_dropped_and_never_replayed() {
        val (failed, replayed) = failStopThenRecover(SimReply.json("{}", 422), "tt9000005")
        assertEquals(1, failed.size, "a 4xx is not retried")
        assertTrue(replayed.isEmpty(), "a stop Trakt refused for good must not come back: $replayed")
    }

    @Test
    fun stop_answered_409_counts_as_delivered_and_refreshes_the_snapshot() {
        server.on("POST", "/scrobble/stop", SimReply.json("""{"error":"already"}""", 409))
        scrobble(TrackingScrobbleAction.STOP, movie("tt9000006", "Already"), 95.0)
        assertEquals(1, server.count("POST", "/scrobble/stop"))
        waitForActivities(1)
    }

    @Test
    fun a_failed_start_is_not_retried_or_queued() {
        server.on("POST", "/scrobble/start", SimReply.json("{}", 503))
        scrobble(TrackingScrobbleAction.START, movie("tt9000007", "Start Fails"), 1.0)
        assertEquals(1, server.count("POST", "/scrobble/start"))
        refreshSync()
        assertEquals(1, server.count("POST", "/scrobble/start"), "a start must not be replayed later")
    }

    // 3. history push ---------------------------------------------------------------------------------------------

    private fun watched(id: String, type: String, name: String, season: Int? = null, episode: Int? = null) = WatchedItem(
        id = id,
        type = type,
        name = name,
        releaseInfo = "2001",
        season = season,
        episode = episode,
        markedAtEpochMs = 1_700_000_000_000L,
    )

    private fun push(vararg items: WatchedItem) = runBlocking {
        withTimeout(120_000) { TraktWatchedSyncAdapter.push(1, items.toList()) }
    }

    @Test
    fun history_push_with_mixed_ids_and_cloud_marks_sends_each_title_under_the_ids_it_has() {
        // A cloud file the app matched to a title is pushed under that title's imdb id (cloudWatchedAsCatalogItem);
        // one it never matched stays local and does not fail the batch.
        val matchedRef = RcloneItemRef("gd", "Movies/Heat (1995).mkv")
        RcloneTracking.remember(
            IndexHit(
                remote = "gd", path = "Movies/Heat (1995).mkv", name = "Heat (1995).mkv", size = 1L,
                title = "Heat", year = 1995, season = null, episode = null, badges = "",
                matchId = "tmdb:movie:949|imdb:tt0113277",
            ),
        )
        val unmatchedRef = RcloneItemRef("gd", "Misc/unknown.mkv")
        server.on("POST", "/sync/history", SimReply.json("""{"added":{"movies":3,"episodes":4},"not_found":{"movies":[],"shows":[],"seasons":[],"episodes":[]}}""", 201))

        push(
            watched("tt0133093", "movie", "The Matrix"),
            watched("tmdb:603", "movie", "The Matrix tmdb"),
            watched("trakt:1390", "series", "Game of Thrones", season = 3, episode = 4),
            watched("tt0944947", "series", "Game of Thrones imdb", season = 1, episode = 1),
            watched("tt0944947", "series", "Game of Thrones imdb", season = 1, episode = 2),
            watched(matchedRef.encode(), "movie", "Heat"),
            watched(unmatchedRef.encode(), "movie", "Unknown"),
        )

        val post = server.requestsTo("POST", "/sync/history").single()
        assertEquals("Bearer access-1", post.header("authorization"))
        val body = obj(post.body)
        val movies = body["movies"]!!.jsonArray
        val shows = body["shows"]!!.jsonArray
        fun ids(element: kotlinx.serialization.json.JsonElement) = element.jsonObject["ids"]!!.jsonObject
        assertTrue(movies.any { ids(it)["imdb"]?.jsonPrimitive?.content == "tt0133093" }, "imdb movie missing: $movies")
        assertTrue(movies.any { ids(it)["tmdb"]?.jsonPrimitive?.content == "603" }, "tmdb movie missing: $movies")
        assertTrue(movies.any { ids(it)["imdb"]?.jsonPrimitive?.content == "tt0113277" }, "matched cloud mark missing: $movies")
        assertEquals(3, movies.size, "the unmatched cloud mark must not be sent: $movies")
        assertTrue(shows.any { ids(it)["trakt"]?.jsonPrimitive?.content == "1390" }, "trakt-id show missing: $shows")
        val got = shows.first { ids(it)["imdb"]?.jsonPrimitive?.content == "tt0944947" }.jsonObject
        val episodes = got["seasons"]!!.jsonArray.single().jsonObject["episodes"]!!.jsonArray
        assertEquals(listOf("1", "2"), episodes.map { it.jsonObject["number"]!!.jsonPrimitive.content }, "episodes of one show are merged")
        assertEquals(2, shows.size)
    }

    @Test
    fun history_push_keeps_transient_failures_queued_and_drops_permanent_ones() {
        // traktHistoryPushFailed: 429, 5xx, 401/403 and no answer keep the batch for the next sync (push throws);
        // any other 4xx drops it (push returns).
        val permanent = listOf(400, 404, 409, 422)
        for (status in permanent) {
            server.on("POST", "/sync/history", SimReply.json("{}", status))
            val outcome = runCatching { push(watched("tt9100001", "movie", "Drop $status")) }
            assertTrue(outcome.isSuccess, "HTTP $status is permanent: the batch is dropped, push must not throw (${outcome.exceptionOrNull()})")
        }
        val transient = listOf(429, 500, 503)
        for (status in transient) {
            server.on("POST", "/sync/history", SimReply.json("{}", status, mapOf("Retry-After" to "1")))
            val outcome = runCatching { push(watched("tt9100002", "movie", "Keep $status")) }
            assertTrue(outcome.isFailure, "HTTP $status is transient: push must throw so the sync keeps the batch")
        }
        server.on("POST", "/sync/history", SimReply.drop())
        assertTrue(runCatching { push(watched("tt9100003", "movie", "Offline")) }.isFailure, "no answer keeps the batch")
    }

    // 4. 401 -> refresh -> reconnect state ----------------------------------------------------------------------------

    @Test
    fun a_401_on_push_refreshes_the_token_once_and_a_second_401_shows_reconnect() {
        server.on("POST", "/sync/history", SimReply.json("{}", 401))
        server.on("POST", "/oauth/token") {
            val now = System.currentTimeMillis() / 1000L
            SimReply.json("""{"access_token":"access-2","refresh_token":"refresh-2","token_type":"bearer","expires_in":7776000,"created_at":$now}""")
        }
        assertTrue(runCatching { push(watched("tt9200001", "movie", "401 first")) }.isFailure)
        val refresh = server.requestsTo("POST", "/oauth/token").single()
        assertTrue(refresh.body.contains("\"refresh_token\":\"refresh-1\""), "refresh must send the stored refresh token: ${refresh.body}")
        assertEquals(TraktConnectionMode.CONNECTED, TraktAuthRepository.uiState.value.mode, "one 401 keeps the account connected")

        assertTrue(runCatching { push(watched("tt9200002", "movie", "401 second")) }.isFailure)
        assertEquals("Bearer access-2", server.requestsTo("POST", "/sync/history").last().header("authorization"), "the retry uses the new token")
        val ui = TraktAuthRepository.uiState.value
        assertEquals(TraktConnectionMode.DISCONNECTED, ui.mode, "a 401 right after a good refresh means the grant is dead")
        assertFalse(TraktAuthRepository.isAuthenticated.value)
        assertFalse(ui.errorMessage.isNullOrBlank(), "the reconnect message must show")
        assertEquals(1, server.count("POST", "/oauth/token"), "no refresh storm")
        val stored = TraktAuthStorage.loadPayload(1)?.let { traktAuthJson.decodeFromString<TraktAuthState>(it) }
        assertFalse(stored?.isAuthenticated == true, "the dead tokens are removed from storage")
    }

    @Test
    fun a_refresh_token_rejected_with_400_disconnects_at_once() {
        server.on("POST", "/sync/history", SimReply.json("{}", 401))
        server.on("POST", "/oauth/token", SimReply.json("""{"error":"invalid_grant"}""", 400))
        assertTrue(runCatching { push(watched("tt9200003", "movie", "401 then 400")) }.isFailure)
        assertEquals(TraktConnectionMode.DISCONNECTED, TraktAuthRepository.uiState.value.mode)
        assertFalse(TraktAuthRepository.isAuthenticated.value)
    }

    // 5. Continue Watching removal: queue and tombstone ---------------------------------------------------------------

    private fun episodePlayback(id: Int, imdb: String, season: Int, number: Int) =
        """[{"id":$id,"progress":40.0,"paused_at":"${Instant.now()}","type":"episode","episode":{"season":$season,"number":$number,"title":"Ep","ids":{"trakt":$id}},"show":{"title":"Remove Me","year":2020,"ids":{"trakt":$id,"imdb":"$imdb","tmdb":$id}}}]"""

    private fun cards(imdb: String) =
        TraktTrackingProgressProvider.snapshot().entries.filter { it.parentMetaId == imdb }

    private fun removeCard(imdb: String, season: Int, episode: Int) = runBlocking {
        withTimeout(120_000) {
            // A background refresh the previous scenario started can still be running when this one refreshes
            // (the gate then skips it); ask again until the card is in.
            var asks = 0
            while (cards(imdb).none { it.seasonNumber == season && it.episodeNumber == episode } && asks++ < 5) {
                delay(300)
                TraktSyncRepository.refresh(TrackingRefreshIntent.USER_INITIATED)
            }
            val entry = cards(imdb).firstOrNull { it.seasonNumber == season && it.episodeNumber == episode }
                ?: throw AssertionError(
                    "no card $imdb $season/$episode after $asks asks; sync state=${TraktSyncRepository.state.value.let { "error=${it.errorMessage} loading=${it.isLoading} checked=${it.snapshot.lastCheckedAtEpochMs}" }}" +
                        " playbackGets=${server.count("GET", "/sync/playback/episodes")} activityGets=${server.count("GET", "/sync/last_activities")} cards=${TraktTrackingProgressProvider.snapshot().entries.map { it.parentMetaId }}",
                )
            TraktTrackingProgressProvider.applyOptimisticRemoval(listOf(entry))
            TraktTrackingProgressProvider.removeProgress(listOf(entry))
        }
    }

    @Test
    fun removed_continue_watching_card_stays_gone_while_a_stale_refresh_lands() {
        val imdb = "tt7000001"
        server.on("GET", "/sync/playback/episodes", SimReply.json(episodePlayback(77, imdb, 1, 2)))
        server.on("DELETE", "/sync/playback/77", SimReply(204))
        refreshSync()
        assertTrue(cards(imdb).isNotEmpty(), "the card is there before the remove")

        removeCard(imdb, 1, 2)
        assertEquals(1, server.count("DELETE", "/sync/playback/77"), "the remote delete was sent")
        // A refresh that read the list before the delete still carries the card; the removal tombstone hides it.
        refreshSync()
        assertTrue(cards(imdb).none { it.seasonNumber == 1 && it.episodeNumber == 2 }, "the removed card came back")
    }

    @Test
    fun playback_removal_that_failed_offline_is_queued_and_sent_on_the_next_refresh() {
        val imdb = "tt7000002"
        server.on("GET", "/sync/playback/episodes", SimReply.json(episodePlayback(88, imdb, 1, 1)))
        server.on("DELETE", "/sync/playback/88", SimReply.drop())
        refreshSync()
        removeCard(imdb, 1, 1)
        val failed = server.count("DELETE", "/sync/playback/88")
        assertTrue(failed >= 1, "the delete never reached the server")

        server.on("DELETE", "/sync/playback/88", SimReply(204))
        refreshSync()
        assertTrue(server.count("DELETE", "/sync/playback/88") > failed, "the queued removal was not retried")
        val after = server.count("DELETE", "/sync/playback/88")
        refreshSync()
        assertEquals(after, server.count("DELETE", "/sync/playback/88"), "a delivered removal must not repeat")
    }

    @Test
    fun playback_removal_rate_limited_with_429_is_queued_and_sent_on_the_next_refresh() {
        val imdb = "tt7000003"
        server.on("GET", "/sync/playback/episodes", SimReply.json(episodePlayback(99, imdb, 2, 2)))
        server.on("DELETE", "/sync/playback/99", SimReply.json("{}", 429, mapOf("Retry-After" to "1")))
        refreshSync()
        removeCard(imdb, 2, 2)
        val failed = server.count("DELETE", "/sync/playback/99")
        server.on("DELETE", "/sync/playback/99", SimReply(204))
        refreshSync()
        assertTrue(server.count("DELETE", "/sync/playback/99") > failed, "the queued removal was not retried")
    }

    // 6. library: a failing list keeps what loaded -----------------------------------------------------------------

    private fun listItem(rank: Int, trakt: Int, imdb: String, title: String) =
        """{"rank":$rank,"id":$trakt,"listed_at":"2026-12-01T00:00:00.000Z","type":"movie","movie":{"title":"$title","year":1995,"ids":{"trakt":$trakt,"imdb":"$imdb","tmdb":$trakt}}}"""

    @Test
    fun a_failing_list_keeps_the_lists_that_loaded_and_reports_the_error() {
        server.on(
            "GET", "/users/me/lists",
            SimReply.json(
                """[{"name":"Alpha","type":"personal","privacy":"private","item_count":1,"updated_at":"2026-12-01T00:00:00.000Z","ids":{"trakt":11,"slug":"alpha"}}]""",
            ),
        )
        server.on("GET", "/users/me/watchlist/movies/rank", SimReply.json("[" + listItem(1, 1, "tt0000101", "Watch One") + "]"))
        server.on("GET", "/users/me/lists/11/items/movie", SimReply.json("[" + listItem(1, 2, "tt0000102", "Alpha One") + "]"))
        runBlocking { withTimeout(120_000) { TraktLibraryRepository.refreshNow() } }
        val first = TraktLibraryRepository.uiState.value
        assertTrue(first.allItems.any { it.id == "tt0000102" }, "the list loaded: ${first.errorMessage}")

        server.on("GET", "/users/me/lists/11/items/movie", SimReply.status(404))
        // Upstream skips a forced refresh that follows another within 10 s (FORCE_REFRESH_DEDUP_MS), so
        // move the clock past it; the real wait would only slow the sim down.
        val realNow = TraktLibraryRepository.now
        TraktLibraryRepository.now = { realNow() + 60_000L }
        try {
            runBlocking { withTimeout(120_000) { TraktLibraryRepository.refreshNow() } }
        } finally {
            TraktLibraryRepository.now = realNow
        }
        val second = TraktLibraryRepository.uiState.value
        assertTrue(second.allItems.any { it.id == "tt0000101" }, "the watchlist that loaded stays")
        assertNotNull(second.errorMessage, "the failed list is reported")
        assertTrue(second.hasLoaded && !second.isLoading)
    }

    // 7. the snapshot engine: a failing part keeps the previous snapshot ---------------------------------------------

    private fun now() = Instant.now().toString()

    private fun activities(stamp: String) =
        """{"all":"$stamp","movies":{"watched_at":"$stamp","paused_at":"$stamp"},"episodes":{"watched_at":"$stamp","paused_at":"$stamp"},"watchlist":{"updated_at":"$stamp"}}"""

    private fun progressIds() = TraktSyncRepository.projection.value.progress.map(WatchProgressEntry::parentMetaId)

    @Test
    fun sync_snapshot_merges_playback_and_watched_shows() {
        server.on(
            "GET", "/sync/playback/movies",
            SimReply.json("""[{"id":501,"progress":35.0,"paused_at":"${now()}","type":"movie","movie":{"title":"Half Seen","year":1995,"ids":{"trakt":1,"imdb":"tt0000501","tmdb":501}}}]"""),
        )
        server.on(
            "GET", "/sync/watched/shows",
            SimReply.json(
                """[{"plays":2,"last_watched_at":"${now()}","show":{"title":"Seed Show","year":2021,"ids":{"trakt":6,"slug":"seed-show","imdb":"tt0000506","tmdb":66}},""" +
                    """"seasons":[{"number":1,"episodes":[{"number":1,"plays":1,"last_watched_at":"${now()}"},{"number":2,"plays":1,"last_watched_at":"${now()}"}]}]}]""",
                headers = mapOf("X-Pagination-Page-Count" to "1"),
            ),
        )
        refreshSync()
        val state = TraktSyncRepository.state.value
        assertTrue(progressIds().contains("tt0000501"), "in-progress movie missing: ${progressIds()}")
        assertTrue(state.snapshot.isInitialized)
        assertNull(state.errorMessage)
    }

    @Test
    fun a_part_failing_keeps_the_previous_snapshot_and_reports_the_error() {
        server.on(
            "GET", "/sync/playback/movies",
            SimReply.json("""[{"id":501,"progress":35.0,"paused_at":"${now()}","type":"movie","movie":{"title":"Half Seen","year":1995,"ids":{"trakt":1,"imdb":"tt0000501","tmdb":501}}}]"""),
        )
        refreshSync()
        assertTrue(progressIds().contains("tt0000501"))

        // New stamps make the engine read the lists again; one of them fails.
        server.on("GET", "/sync/last_activities", SimReply.json(activities("2026-12-02T00:00:00.000Z")))
        server.on("GET", "/sync/watched/shows", SimReply.status(404))
        refreshSync()
        val state = TraktSyncRepository.state.value
        assertTrue(progressIds().contains("tt0000501"), "what loaded stays visible")
        assertNotNull(state.errorMessage, "the failed part is reported")
        assertFalse(state.isLoading)
    }
}
