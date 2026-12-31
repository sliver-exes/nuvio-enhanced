package com.nuvio.app.features.sim.svc

import android.app.Application
import com.nuvio.app.features.rclone.IndexHit
import com.nuvio.app.features.rclone.RcloneItemRef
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
import com.nuvio.app.features.trakt.TraktProgressRepository
import com.nuvio.app.features.trakt.TraktScrobbleRepository
import com.nuvio.app.features.trakt.TraktWatchedShowSnapshotRepository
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
 * TraktScrobbleRepository.kt:26, TraktAuthRepository.kt:44, TraktProgressRepository.kt:50, TraktLibraryRepository.kt:34
 * and TraktWatchedSyncAdapter.kt:34 to the local server). The real repositories run unchanged: auth state in the
 * Robolectric SharedPreferences, the service gate (ServiceGates), the retry loops, the merge logic.
 *
 * Needs a Trakt client id in the build (TraktAuthRepository.kt:138 hasRequiredCredentials; TraktAuthRepository.kt:637
 * refuses to refresh a token without it). The sim workflow adds one to local.properties and sets NUVIO_SIM_SVC=1, where
 * a blank id is an error; a plain Check run without one skips these tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TraktSimTest {
    private lateinit var server: SimServer

    @Before
    fun setUp() {
        val present = TraktConfig.CLIENT_ID.isNotBlank()
        if (!present) check(System.getenv("NUVIO_SIM_SVC") != "1") { "NUVIO_SIM_SVC=1 but TRAKT_CLIENT_ID is blank in the build" }
        Assume.assumeTrue("TRAKT_CLIENT_ID is blank in this build; the Trakt simulation is skipped", present)
        server = SimServer()
        TraktMock.defaults(server)
        SimHttp.install(mapOf("api.trakt.tv" to server.port), server.port)
        val context = RuntimeEnvironment.getApplication()
        TraktAuthStorage.initialize(context)
        TraktLibraryStorage.initialize(context)
        TraktAuthRepository.clearLocalState()
        TraktAuthRepository.onPushAccepted()
        TraktProgressRepository.clearLocalState()
        TraktLibraryRepository.clearLocalState()
        TraktWatchedShowSnapshotRepository.clear()
        signIn()
    }

    @After
    fun tearDown() {
        SimHttp.restore()
        if (::server.isInitialized) server.close()
        // Leave no signed-in Trakt behind: other host tests in this JVM (ExternalPlaybackProgressTest) would push to it.
        // clearLocalState only resets memory: TraktAuthStorage keeps the Application's prefs object of this test, still holding
        // the sign-in, and a later test that never initialises it would read that and see Trakt connected.
        runCatching { TraktAuthStorage.removeProfile(1) }
        runCatching { TraktAuthRepository.clearLocalState() }
        runCatching { TraktProgressRepository.clearLocalState() }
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
        // A delivered stop refreshes Continue Watching (TraktScrobbleRepository.kt: invalidateAndRefresh after stop).
        assertTrue(server.count("GET", "/sync/playback/movies") >= 1, "no progress refresh after stop")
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
        runBlocking {
            withTimeout(120_000) {
                // The next progress refresh is where a queued stop is replayed; twice, so a replay that repeats shows.
                TraktProgressRepository.refreshNow()
                TraktProgressRepository.refreshNow()
            }
        }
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
    fun stop_answered_409_counts_as_delivered_and_refreshes_progress() {
        server.on("POST", "/scrobble/stop", SimReply.json("""{"error":"already"}""", 409))
        scrobble(TrackingScrobbleAction.STOP, movie("tt9000006", "Already"), 95.0)
        assertEquals(1, server.count("POST", "/scrobble/stop"))
        assertTrue(server.count("GET", "/sync/playback/movies") >= 1, "409 is delivered: progress refreshes")
    }

    @Test
    fun a_failed_start_is_not_retried_or_queued() {
        server.on("POST", "/scrobble/start", SimReply.json("{}", 503))
        scrobble(TrackingScrobbleAction.START, movie("tt9000007", "Start Fails"), 1.0)
        assertEquals(1, server.count("POST", "/scrobble/start"))
        runBlocking { withTimeout(120_000) { TraktProgressRepository.refreshNow() } }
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
        // A cloud file the app matched to a title is pushed under that title's imdb id (TraktWatchedSyncAdapter.kt:204-216,
        // cloudWatchedAsCatalogItem); one it never matched stays local and does not fail the batch.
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
            watched("tvdb:81189", "series", "Breaking Bad", season = 1, episode = 2),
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
        assertTrue(shows.any { ids(it)["tvdb"]?.jsonPrimitive?.content == "81189" }, "tvdb show missing: $shows")
        assertTrue(shows.any { ids(it)["trakt"]?.jsonPrimitive?.content == "1390" }, "trakt-id show missing: $shows")
        val got = shows.first { ids(it)["imdb"]?.jsonPrimitive?.content == "tt0944947" }.jsonObject
        val episodes = got["seasons"]!!.jsonArray.single().jsonObject["episodes"]!!.jsonArray
        assertEquals(listOf("1", "2"), episodes.map { it.jsonObject["number"]!!.jsonPrimitive.content }, "episodes of one show are merged")
        assertEquals(3, shows.size)
    }

    @Test
    fun history_push_keeps_transient_failures_queued_and_drops_permanent_ones() {
        // TraktWatchedSyncAdapter.kt:48-61 traktHistoryPushFailed: 429 and 5xx and no answer keep the batch for the next sync
        // (push throws); any other 4xx drops it (push returns).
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

    // 5. Remove -> tombstone vs a stale refresh --------------------------------------------------------------------

    private fun episodePlayback(id: Int, imdb: String, season: Int, number: Int) =
        """[{"id":$id,"progress":40.0,"paused_at":"${Instant.now()}","type":"episode","episode":{"season":$season,"number":$number,"title":"Ep","ids":{"trakt":$id}},"show":{"title":"Remove Me","year":2020,"ids":{"trakt":$id,"imdb":"$imdb","tmdb":$id}}}]"""

    @Test
    fun removed_continue_watching_card_stays_gone_when_a_refresh_that_started_before_the_delete_lands() {
        val imdb = "tt7000001"
        val playback = AtomicReference(episodePlayback(77, imdb, 1, 2))
        val slowNext = AtomicBoolean(false)
        server.on("GET", "/sync/playback/episodes") {
            val body = playback.get()
            if (slowNext.compareAndSet(true, false)) SimReply.json(body, delayMs = 2_500L) else SimReply.json(body)
        }
        server.on("DELETE", "/sync/playback/77") {
            playback.set("[]")
            SimReply(204)
        }
        runBlocking {
            withTimeout(120_000) {
                TraktProgressRepository.refreshNow()
                assertTrue(TraktProgressRepository.uiState.value.entries.any { it.parentMetaId == imdb }, "the card is there before the remove")

                slowNext.set(true)
                val stale = async(Dispatchers.Default) { TraktProgressRepository.refreshNow() }
                // wait until the slow GET has reached the server (it read the list before the delete), then remove
                while (server.count("GET", "/sync/playback/episodes") < 2) delay(20)
                TraktProgressRepository.removeProgress(imdb, 1, 2)
                // removeProgress invalidates the in-flight refresh (TraktProgressRepository.invalidateInFlightRefreshes), so the
                // stale refresh ends cancelled: that is the fix, not a failure. Our own job stays active.
                try {
                    stale.await()
                } catch (_: kotlinx.coroutines.CancellationException) {
                    check(isActive) { "the test's own job was cancelled" }
                }
            }
        }
        assertEquals(1, server.count("DELETE", "/sync/playback/77"), "the remote delete was sent")
        val back = TraktProgressRepository.uiState.value.entries.any { it.parentMetaId == imdb }
        assertFalse(back, "the removed card came back after the stale refresh")
    }

    // 6. library: a failing list does not take the others down ---------------------------------------------------

    private fun listItem(rank: Int, trakt: Int, imdb: String, title: String) =
        """{"rank":$rank,"id":$trakt,"listed_at":"2026-12-01T00:00:00.000Z","type":"movie","movie":{"title":"$title","year":1995,"ids":{"trakt":$trakt,"imdb":"$imdb","tmdb":$trakt}}}"""

    @Test
    fun a_failing_list_keeps_the_other_lists_and_only_the_failed_one_is_fetched_again() {
        server.on(
            "GET", "/users/me/lists",
            SimReply.json(
                """[{"name":"Alpha","type":"personal","privacy":"private","item_count":1,"updated_at":"2026-12-01T00:00:00.000Z","ids":{"trakt":11,"slug":"alpha"}},""" +
                    """{"name":"Beta","type":"personal","privacy":"private","item_count":1,"updated_at":"2026-12-01T00:00:00.000Z","ids":{"trakt":22,"slug":"beta"}}]""",
            ),
        )
        server.on("GET", "/users/me/watchlist/movies/rank", SimReply.json("[" + listItem(1, 1, "tt0000101", "Watch One") + "]"))
        server.on("GET", "/users/me/lists/11/items/movie", SimReply.json("[" + listItem(1, 2, "tt0000102", "Alpha One") + "]"))
        server.on("GET", "/users/me/lists/22/items/movie", SimReply.status(404))

        runBlocking { withTimeout(120_000) { TraktLibraryRepository.refreshNow() } }
        val first = TraktLibraryRepository.uiState.value
        assertEquals(
            3,
            first.listTabs.size,
            "watchlist + two personal lists; state: hasLoaded=${first.hasLoaded} isLoading=${first.isLoading} error=${first.errorMessage} " +
                "authed=${runBlocking { TraktAuthRepository.authorizedHeaders() != null }} " +
                "GET /users/me/lists x${server.count("GET", "/users/me/lists")} watchlist x${server.count("GET", "/users/me/watchlist/movies/rank")} " +
                SimHttp.diagnostics(server),
        )
        assertEquals(1, first.entriesByList["trakt:watchlist"].orEmpty().size)
        assertEquals(1, first.entriesByList["trakt:list:11"].orEmpty().size)
        assertEquals(0, first.entriesByList["trakt:list:22"].orEmpty().size)
        assertNotNull(first.errorMessage, "the failed list is reported")
        assertTrue(first.hasLoaded && !first.isLoading)
        assertTrue(first.allItems.any { it.id == "tt0000102" }, "lists that loaded are shown")

        server.on("GET", "/users/me/lists/22/items/movie", SimReply.json("[" + listItem(1, 3, "tt0000103", "Beta One") + "]"))
        val list11Before = server.count("GET", "/users/me/lists/11/items/movie")
        val watchlistBefore = server.count("GET", "/users/me/watchlist/movies/rank")
        runBlocking { withTimeout(120_000) { TraktLibraryRepository.refreshNow() } }
        val second = TraktLibraryRepository.uiState.value
        assertEquals(1, second.entriesByList["trakt:list:22"].orEmpty().size, "the healed list loads")
        assertNull(second.errorMessage, "the error clears when every list loaded")
        assertEquals(list11Before, server.count("GET", "/users/me/lists/11/items/movie"), "a list that loaded is not fetched again")
        assertEquals(watchlistBefore, server.count("GET", "/users/me/watchlist/movies/rank"), "the watchlist is not fetched again")
        assertEquals(1, server.count("GET", "/users/me/lists"), "tabs are cached")
    }

    // 7. Next Up / Continue Watching: partial failures ---------------------------------------------------------

    private fun now() = Instant.now().toString()

    private fun installProgressFixtures() {
        server.on(
            "GET", "/sync/playback/movies",
            SimReply.json("""[{"id":501,"progress":35.0,"paused_at":"${now()}","type":"movie","movie":{"title":"Half Seen","year":1995,"ids":{"trakt":1,"imdb":"tt0000501","tmdb":501}}}]"""),
        )
        server.on(
            "GET", "/sync/history/episodes",
            SimReply.json("""[{"id":9,"watched_at":"${now()}","action":"watch","type":"episode","episode":{"season":1,"number":3,"title":"Three","ids":{"trakt":3}},"show":{"title":"History Show","year":2020,"ids":{"trakt":5,"imdb":"tt0000505","tmdb":55}}}]"""),
        )
        server.on(
            "GET", "/sync/watched/shows",
            SimReply.json(
                """[{"plays":2,"last_watched_at":"${now()}","show":{"title":"Seed Show","year":2021,"ids":{"trakt":6,"slug":"seed-show","imdb":"tt0000506","tmdb":66}},""" +
                    """"seasons":[{"number":1,"episodes":[{"number":1,"plays":1,"last_watched_at":"${now()}"},{"number":2,"plays":1,"last_watched_at":"${now()}"}]}]}]""",
                // one page: without this header the app asks for the next page until its page cap (TraktWatchedShowSnapshotRepository.kt fetchPages)
                headers = mapOf("X-Pagination-Page-Count" to "1"),
            ),
        )
    }

    private fun refreshProgress() = runBlocking { withTimeout(120_000) { TraktProgressRepository.refreshNow() } }

    private fun shown(imdb: String) = TraktProgressRepository.uiState.value.entries.any { it.parentMetaId == imdb }

    @Test
    fun progress_refresh_merges_playback_history_and_watched_show_seeds() {
        installProgressFixtures()
        refreshProgress()
        val ui = TraktProgressRepository.uiState.value
        assertTrue(shown("tt0000501"), "in-progress movie missing: ${ui.entries.map { it.parentMetaId }}")
        assertTrue(shown("tt0000505"), "history episode missing: ${ui.entries.map { it.parentMetaId }}")
        assertTrue(shown("tt0000506"), "watched-show seed (Next Up) missing: ${ui.entries.map { it.parentMetaId }}")
        assertTrue(ui.hasLoadedRemoteProgress)
        assertNull(ui.errorMessage)
    }

    @Test
    fun next_up_seeds_failing_keeps_playback_and_history_and_reports_the_error() {
        installProgressFixtures()
        server.on("GET", "/sync/watched/shows", SimReply.status(404))
        refreshProgress()
        val ui = TraktProgressRepository.uiState.value
        assertTrue(shown("tt0000501"))
        assertTrue(shown("tt0000505"), "history still shows when the seeds fail")
        assertFalse(shown("tt0000506"))
        assertTrue(ui.hasLoadedRemoteProgress, "what loaded is used (TraktProgressRepository.kt mergeTraktHistoryParts)")
        assertNotNull(ui.errorMessage, "the failed part is reported")
    }

    @Test
    fun history_failing_keeps_playback_and_next_up_seeds() {
        installProgressFixtures()
        server.on("GET", "/sync/history/episodes", SimReply.status(404))
        refreshProgress()
        val ui = TraktProgressRepository.uiState.value
        assertTrue(shown("tt0000501"))
        assertTrue(shown("tt0000506"), "Next Up seeds still show when history fails")
        assertFalse(shown("tt0000505"))
        assertTrue(ui.hasLoadedRemoteProgress)
        assertNotNull(ui.errorMessage)
    }

    @Test
    fun history_and_seeds_both_failing_keeps_playback_and_marks_the_load_incomplete() {
        installProgressFixtures()
        server.on("GET", "/sync/history/episodes", SimReply.status(404))
        server.on("GET", "/sync/watched/shows", SimReply.status(404))
        refreshProgress()
        val ui = TraktProgressRepository.uiState.value
        assertTrue(shown("tt0000501"), "the playback list loaded and stays visible")
        assertFalse(ui.hasLoadedRemoteProgress)
        assertNotNull(ui.errorMessage)
        assertFalse(ui.isLoading)
    }
}
