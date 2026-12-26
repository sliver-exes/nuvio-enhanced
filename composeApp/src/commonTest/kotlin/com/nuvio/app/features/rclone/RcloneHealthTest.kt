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

    @Test
    fun a_failed_token_refresh_over_a_bad_network_is_unreachable_not_expired() {
        // lib/oauthutil/oauthutil.go:377 wraps every refresh failure as "couldn't fetch token: ..."
        val refresh = "rclone operations/list failed (500): couldn't fetch token: Post \"https://api.dropboxapi.com/oauth2/token\": dial tcp: i/o timeout"
        assertEquals(RemoteHealthKind.Unreachable, RcloneHealthLogic.classify(refresh))
        assertEquals(RemoteHealthKind.Unreachable, RcloneHealthLogic.classify("couldn't fetch token: oauth2: cannot fetch token: 503 Service Unavailable"))
    }

    @Test
    fun a_dead_refresh_token_is_still_expired() {
        // maybeWrapOAuthError (oauthutil.go:308-311)
        assertEquals(RemoteHealthKind.AuthExpired, RcloneHealthLogic.classify("couldn't fetch token: invalid_grant: maybe token expired? - try refreshing with \"rclone config reconnect pb-drop:\""))
        assertEquals(RemoteHealthKind.AuthExpired, RcloneHealthLogic.classify("token expired and there's no refresh token - manually refresh"))
    }

    @Test
    fun status_codes_only_count_as_whole_numbers() {
        assertEquals(RemoteHealthKind.Error, RcloneHealthLogic.classify("directory not found: Show.S01/E4010.mkv geofence 5030"))
        assertEquals(RemoteHealthKind.AuthExpired, RcloneHealthLogic.classify("rclone x failed (403): forbidden"))
    }

    @Test
    fun a_new_run_clears_the_old_verdict_and_progress_confirms_it() {
        RcloneHealth.forget()
        RcloneHealth.recordFailure("r", IllegalStateException("rclone operations/list did not answer in 120 s"))
        assertEquals(RemoteHealthKind.Unreachable, RcloneHealth.state.value["r"]?.kind)
        RcloneHealth.clear("r")
        assertNull(RcloneHealth.state.value["r"])
        RcloneHealth.confirmOk("r")
        assertEquals(RemoteHealthKind.Ok, RcloneHealth.state.value["r"]?.kind)
        RcloneHealth.forget()
    }

    @Test
    fun the_empty_index_note_is_a_plain_error() {
        assertEquals(RemoteHealthKind.Error, RcloneHealthLogic.classify(RcloneHealthLogic.EMPTY_INDEX))
    }
}
