package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertFalse

class BadgeStackSafeTest {
    @Test
    fun `stack overflow while matching is a miss`() {
        val regex = stackSafe(BadgeRegex { throw StackOverflowError() })
        assertFalse(regex.containsMatchIn("x"))
    }

    @Test
    fun `deeply nested alternation does not crash`() {
        val regex = compileBadgeRegex("(a|b)*c")!!
        assertFalse(regex.containsMatchIn("ab".repeat(200_000)))
    }
}
