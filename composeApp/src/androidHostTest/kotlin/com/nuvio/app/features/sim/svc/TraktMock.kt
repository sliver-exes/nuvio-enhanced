package com.nuvio.app.features.sim.svc

/**
 * The Trakt endpoints the app calls, with quiet defaults (empty lists, one fresh activity stamp). Paths are copied from the
 * code: TraktProgressRepository.kt:280,696,697,754,774,678; TraktLibraryRepository.kt:473,604,634,642,666,674;
 * TraktWatchedShowSnapshotRepository.kt:191; TraktAuthRepository.kt:283,655; TraktScrobbleRepository.kt:238;
 * TraktWatchedSyncAdapter.kt:301,494. A test replaces the routes it cares about with [SimServer.on].
 */
internal object TraktMock {
    private const val STAMP = "2026-12-01T00:00:00.000Z"

    fun defaults(server: SimServer) {
        server.on(
            "GET", "/sync/last_activities",
            SimReply.json(
                """{"all":"$STAMP","movies":{"watched_at":"$STAMP","paused_at":"$STAMP"},"episodes":{"watched_at":"$STAMP","paused_at":"$STAMP"},"watchlist":{"updated_at":"$STAMP"}}""",
            ),
        )
        listOf(
            "/sync/playback/movies",
            "/sync/playback/episodes",
            "/sync/history/episodes",
            "/sync/history/movies",
            "/sync/watched/shows",
            "/sync/watched/movies",
            "/users/hidden/dropped",
            "/users/me/lists",
            "/users/me/watchlist/movies/rank",
            "/users/me/watchlist/shows/rank",
        ).forEach { path -> server.on("GET", path, SimReply.json("[]")) }
        server.on("GET", "/users/settings", SimReply.json("""{"user":{"username":"simuser","ids":{"slug":"simuser"}}}"""))
        server.on("POST", "/sync/history", SimReply.json("""{"added":{"movies":1,"episodes":1}}""", 201))
        server.on("POST", "/scrobble/start", SimReply.json("""{"id":1}""", 201))
        server.on("POST", "/scrobble/pause", SimReply.json("""{"id":1}""", 201))
        server.on("POST", "/scrobble/stop", SimReply.json("""{"id":1}""", 201))
        // Lists with an id: empty unless a test fills them. Anything else answers 404 (the server's fallback).
        server.onPrefix("GET", "/users/me/lists/") { SimReply.json("[]") }
    }
}
