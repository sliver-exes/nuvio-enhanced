package com.nuvio.app.features.livetv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LiveTvCredentialVaultTest {
    private class FakeStore(var broken: Boolean = false) : LiveTvSecretStore {
        val values = mutableMapOf<String, String>()
        override fun read(key: String): String? {
            if (broken) error("keystore unavailable")
            return values[key]
        }
        override fun write(key: String, value: String?) {
            if (broken) error("keystore unavailable")
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    @Test
    fun plainPasswordIsMovedToSecureStoreAndCleared() {
        val store = FakeStore()
        val result = LiveTvCredentialVault.load(store, "k", "secret")
        assertEquals("secret", result.password)
        assertEquals("", result.plainToKeep)
        assertEquals("secret", store.values["k"])
    }

    @Test
    fun plainPasswordStaysWhenSecureStoreFails() {
        val store = FakeStore(broken = true)
        val result = LiveTvCredentialVault.load(store, "k", "secret")
        assertEquals("secret", result.password)
        assertEquals("secret", result.plainToKeep)
    }

    @Test
    fun securedPasswordIsReadBack() {
        val store = FakeStore()
        store.values["k"] = "secret"
        val result = LiveTvCredentialVault.load(store, "k", "")
        assertEquals("secret", result.password)
        assertEquals("", result.plainToKeep)
    }

    @Test
    fun plainPasswordWinsOverAnOlderSecuredOne() {
        val store = FakeStore()
        store.values["k"] = "old"
        val result = LiveTvCredentialVault.load(store, "k", "new")
        assertEquals("new", result.password)
        assertEquals("", result.plainToKeep)
        assertEquals("new", store.values["k"])
    }

    @Test
    fun saveKeepsPlainOnlyWhenSecureWriteFails() {
        assertEquals("", LiveTvCredentialVault.save(FakeStore(), "k", "pw"))
        assertEquals("pw", LiveTvCredentialVault.save(FakeStore(broken = true), "k", "pw"))
    }

    @Test
    fun emptyPasswordRemovesSecuredValue() {
        val store = FakeStore()
        store.values["k"] = "old"
        assertEquals("", LiveTvCredentialVault.save(store, "k", ""))
        assertNull(store.values["k"])
    }

    @Test
    fun emptySaveKeepsSecuredPasswordWhenTheLoadFailed() {
        val store = FakeStore()
        store.values["unreadable"] = "secret"
        store.broken = true
        assertEquals("", LiveTvCredentialVault.load(store, "unreadable", "").password)
        store.broken = false
        assertEquals("", LiveTvCredentialVault.save(store, "unreadable", ""))
        assertEquals("secret", store.values["unreadable"])
    }

    @Test
    fun emptySaveClearsAfterASuccessfulLoad() {
        val store = FakeStore()
        store.values["readable"] = "secret"
        assertEquals("secret", LiveTvCredentialVault.load(store, "readable", "").password)
        assertEquals("", LiveTvCredentialVault.save(store, "readable", ""))
        assertNull(store.values["readable"])
    }
}

class LiveTvCacheCredentialTest {
    private val xtream = LiveTvXtreamSettings("http://host", "us er", "p@ss", true)

    @Test
    fun xtreamLoginIsRemovedFromSavedLinkAndRestored() {
        val url = "http://host/live/us%20er/p%40ss/12.ts"
        val saved = url.withoutXtreamCredentials("provider:xtream", xtream)
        assertEquals("http://host/live/{nuvio-xtream-user}/{nuvio-xtream-password}/12.ts", saved)
        assertEquals(url, saved.withXtreamCredentials("provider:xtream", xtream))
    }

    @Test
    fun otherPlaylistsAreLeftAlone() {
        val url = "http://host/live/us%20er/p%40ss/12.ts"
        assertEquals(url, url.withoutXtreamCredentials("m3u", xtream))
    }
}

class LiveTvLocalPlaylistReferenceTest {
    @Test
    fun referenceRoundTripsToFileName() {
        assertEquals("a_b.m3u", parseLocalPlaylistReference(localPlaylistReference("a_b.m3u")))
    }

    @Test
    fun playlistTextAndUnsafeNamesAreNotReferences() {
        assertNull(parseLocalPlaylistReference("#EXTM3U\n#EXTINF:-1,Ch\nhttp://x/1"))
        assertNull(parseLocalPlaylistReference("nuvio-file:../escape.m3u/x"))
    }
}
