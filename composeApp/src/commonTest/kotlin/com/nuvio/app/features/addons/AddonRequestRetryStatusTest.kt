package com.nuvio.app.features.addons

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AddonRequestRetryStatusTest {
    @Test
    fun `client errors are not retried except 408 and 429`() {
        assertFalse(isRetryableAddonFailure(AddonHttpStatusException(404, "x")))
        assertFalse(isRetryableAddonFailure(AddonHttpStatusException(401, "x")))
        assertTrue(isRetryableAddonFailure(AddonHttpStatusException(408, "x")))
        assertTrue(isRetryableAddonFailure(AddonHttpStatusException(429, "x")))
        assertTrue(isRetryableAddonFailure(AddonHttpStatusException(503, "x")))
        assertTrue(isRetryableAddonFailure(IllegalStateException("network")))
    }

    @Test
    fun `a 404 fails on the first attempt`() = runBlocking {
        var calls = 0
        assertFailsWith<AddonHttpStatusException> {
            withAddonRequestRetry("test", "https://example.invalid/x") {
                calls++
                throw AddonHttpStatusException(404, "HTTP 404")
            }
        }
        assertEquals(1, calls)
    }
}
