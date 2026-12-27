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
        assertEquals(RemoteHealthKind.AuthExpired, RcloneHealthLogic.classify("rclone x failed (401): forbidden"))
        // A 403 alone is a folder or account that may not read, not a dead sign-in.
        assertEquals(RemoteHealthKind.Error, RcloneHealthLogic.classify("rclone x failed (403): forbidden"))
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

    @Test
    fun a_403_or_permission_denied_alone_is_access_denied_not_an_expired_sign_in() {
        for (text in listOf(
            "rclone operations/list failed (500): googleapi: Error 403: The user does not have sufficient permissions",
            "rclone operations/list failed (500): permission denied",
            "rclone operations/list failed (500): access denied",
            "sftp: Forbidden 403",
        )) {
            assertEquals(RemoteHealthKind.Error, RcloneHealthLogic.classify(text), text)
            assertTrue(RcloneHealthLogic.isAccessDenied(text), text)
            val detail = RcloneHealthLogic.failure(text, 1).detail!!
            assertTrue(detail.startsWith(RcloneHealthLogic.ACCESS_DENIED), detail)
        }
    }

    @Test
    fun a_403_with_auth_wording_or_a_401_still_means_sign_in_expired() {
        assertEquals(RemoteHealthKind.AuthExpired, RcloneHealthLogic.classify("403 invalid_grant: token has been revoked"))
        assertEquals(RemoteHealthKind.AuthExpired, RcloneHealthLogic.classify("403 expired_access_token"))
        assertEquals(RemoteHealthKind.AuthExpired, RcloneHealthLogic.classify("failed (401): permission denied"))
        assertEquals(RemoteHealthKind.AuthExpired, RcloneHealthLogic.failure("401 unauthorized", 1).kind)
    }

    @Test
    fun a_rate_limit_403_is_a_plain_error_not_access_denied() {
        val text = "googleapi: Error 403: Rate Limit Exceeded, rateLimitExceeded"
        assertEquals(RemoteHealthKind.Error, RcloneHealthLogic.classify(text))
        assertFalse(RcloneHealthLogic.isAccessDenied(text))
        assertFalse(RcloneHealthLogic.failure(text, 1).detail!!.startsWith(RcloneHealthLogic.ACCESS_DENIED))
    }
}
