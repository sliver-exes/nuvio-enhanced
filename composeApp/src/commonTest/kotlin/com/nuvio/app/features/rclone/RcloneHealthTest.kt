package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RcloneHealthTest {
    @Test
    fun auth_errors_are_sorted_as_expired() {
        assertEquals(RemoteHealthKind.AuthExpired, RcloneHealthLogic.classify("rclone operations/list failed (500): couldn't list: oauth2: token expired and refresh token is not set"))
        assertEquals(RemoteHealthKind.AuthExpired, RcloneHealthLogic.classify("rclone x failed (401): Unauthorized"))
        assertEquals(RemoteHealthKind.AuthExpired, RcloneHealthLogic.classify("invalid_grant"))
    }

    @Test
    fun network_errors_are_sorted_as_unreachable() {
        assertEquals(RemoteHealthKind.Unreachable, RcloneHealthLogic.classify("rclone core/stats did not answer in 30 s"))
        assertEquals(RemoteHealthKind.Unreachable, RcloneHealthLogic.classify("dial tcp: lookup host: no such host"))
    }

    @Test
    fun anything_else_is_a_plain_error() {
        assertEquals(RemoteHealthKind.Error, RcloneHealthLogic.classify("directory not found"))
        assertEquals(RemoteHealthKind.Error, RcloneHealthLogic.classify(null))
    }

    @Test
    fun secrets_are_blanked() {
        val cleaned = RcloneHealthLogic.clean("login failed password=hunter2 for https://u:pw@host/x?sig=abc123 Bearer abcDEF.123 token: zzz")!!
        assertFalse("hunter2" in cleaned)
        assertFalse("pw@" in cleaned)
        assertFalse("abc123" in cleaned)
        assertFalse("abcDEF" in cleaned)
        assertFalse("zzz" in cleaned)
        assertTrue("password=***" in cleaned)
    }

    @Test
    fun detail_is_one_short_line() {
        val cleaned = RcloneHealthLogic.clean("first line\nsecond line " + "x".repeat(500))!!
        assertEquals("first line", cleaned)
        assertTrue(RcloneHealthLogic.clean("y".repeat(500))!!.length <= 120)
        assertNull(RcloneHealthLogic.clean("  \n "))
    }

    @Test
    fun ok_has_no_detail() {
        val ok = RcloneHealthLogic.ok(5)
        assertEquals(RemoteHealthKind.Ok, ok.kind)
        assertNull(ok.detail)
    }
}
