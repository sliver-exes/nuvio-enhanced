package com.nuvio.app.features.trakt

import com.nuvio.app.features.addons.RawHttpResponse
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class TraktGetRetryTest {
    private fun response(status: Int, headers: Map<String, String> = emptyMap()) = RawHttpResponse(
        status = status,
        statusText = "",
        url = "https://api.trakt.tv/users/me/lists",
        body = "[]",
        headers = headers,
    )

    @Test
    fun `rate limit is retried after the Retry-After the server sent`() = runTest {
        val answers = ArrayDeque(listOf(response(429, mapOf("Retry-After" to "7")), response(200)))
        val sleeps = mutableListOf<Long>()

        val result = traktGetWithRetry(
            url = "https://api.trakt.tv/users/me/lists",
            headers = emptyMap(),
            sleep = { sleeps += it },
            request = { _, _ -> answers.removeFirst() },
        )

        assertEquals(200, result.status)
        assertEquals(listOf(7_000L), sleeps)
    }

    @Test
    fun `a persistent server error stops after three attempts and returns the last answer`() = runTest {
        var calls = 0
        val result = traktGetWithRetry(
            url = "https://api.trakt.tv/sync/playback/movies",
            headers = emptyMap(),
            sleep = {},
            request = { _, _ -> calls += 1; response(503) },
        )

        assertEquals(503, result.status)
        assertEquals(3, calls)
    }

    @Test
    fun `a client error is not retried`() = runTest {
        var calls = 0
        val result = traktGetWithRetry(
            url = "https://api.trakt.tv/sync/playback/movies",
            headers = emptyMap(),
            sleep = {},
            request = { _, _ -> calls += 1; response(401) },
        )

        assertEquals(401, result.status)
        assertEquals(1, calls)
    }
}
