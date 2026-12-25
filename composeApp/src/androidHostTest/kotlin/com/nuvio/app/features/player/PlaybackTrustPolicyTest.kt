package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackTrustPolicyTest {

    @Test
    fun localNetworkHostsMayBeUntrusted() {
        listOf(
            "10.0.0.5", "172.16.1.1", "172.31.255.1", "192.168.1.20", "127.0.0.1",
            "169.254.10.10", "[::1]", "::1", "fd12:3456::1", "fe80::1", "localhost",
            "nas.local", "media.lan", "box.home.arpa", "NAS.LOCAL.",
        ).forEach { host ->
            assertTrue(PlaybackTrustPolicy.mayBeUntrusted(host, allowAll = false), host)
        }
    }

    @Test
    fun publicHostsAreAlwaysValidated() {
        listOf(
            "example.com", "8.8.8.8", "172.32.0.1", "172.15.0.1", "192.169.0.1",
            "2001:db8::1", "local.example.com", "notlocal", "", "10.0.0.5.example.com",
        ).forEach { host ->
            assertFalse(PlaybackTrustPolicy.mayBeUntrusted(host, allowAll = false), host)
        }
        assertFalse(PlaybackTrustPolicy.mayBeUntrusted(null, allowAll = false))
    }

    @Test
    fun settingAllowsEveryHost() {
        assertTrue(PlaybackTrustPolicy.mayBeUntrusted("example.com", allowAll = true))
    }

    @Test
    fun sourceUrlsAreJudgedByHost() {
        assertTrue(PlaybackTrustPolicy.mayBeUntrustedUrl("https://192.168.1.20:8920/v.mkv", allowAll = false))
        assertTrue(PlaybackTrustPolicy.mayBeUntrustedUrl("https://example.com/v.mkv", "https://nas.local/a.m4a", allowAll = false))
        assertFalse(PlaybackTrustPolicy.mayBeUntrustedUrl("https://example.com/v.mkv", null, allowAll = false))
        assertFalse(PlaybackTrustPolicy.mayBeUntrustedUrl("file:///data/v.mkv", "not a url", allowAll = false))
        assertTrue(PlaybackTrustPolicy.mayBeUntrustedUrl("https://example.com/v.mkv", allowAll = true))
    }
}
