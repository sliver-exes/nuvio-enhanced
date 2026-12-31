package com.nuvio.app.features.sim.svc

/**
 * The Trakt endpoints the app calls, with quiet defaults (empty lists, one fresh activity stamp). Paths are copied from the
 * code: TraktSyncRemote.kt (activities, watched, playback, dropped, ratings: the snapshot engine's reads);
 * TraktLibraryRepository.kt (lists, watchlist); TraktAuthRepository.kt (settings, token); TraktScrobbleRepository.kt
 * (scrobble); TraktHistoryService.kt (history writes, playback delete). A test replaces the routes it cares about with [SimServer.on].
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
            "/sync/ratings/movies",
            "/sync/ratings/shows",
            "/sync/ratings/episodes",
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
