package com.nuvio.app.features.archive.formats

import com.nuvio.app.features.archive.ArchivePasswordProvider
import com.nuvio.app.features.livetv.LiveTvSecretStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private class MapSecretStore : LiveTvSecretStore {
    val values = HashMap<String, String>()
    override fun read(key: String): String? = values[key]
    override fun write(key: String, value: String?) {
        if (value == null) values.remove(key) else values[key] = value
    }
}

class ArchivePasswordMemoryTest {
    private val store = MapSecretStore()
    private val memory = ArchivePasswordMemory(store, maxPerSite = 3)

    @Test
    fun siteIsTheHostWithoutWwwPortOrCredentials() {
        assertEquals("host.example", memory.siteOf("https://www.Host.Example:8443/a/b.rar?x=1"))
        assertEquals("host.example", memory.siteOf("http://user:pw@host.example/f.7z"))
        assertNull(memory.siteOf("file:///no/host.rar"))
    }

    @Test
    fun rememberKeepsNewestFirstWithoutDuplicatesAndCapsTheList() {
        memory.remember("a.test", "one")
        memory.remember("a.test", "two")
        memory.remember("a.test", "one")
        assertEquals(listOf("one", "two"), memory.candidates("a.test"))
        memory.remember("a.test", "three")
        memory.remember("a.test", "four")
        assertEquals(listOf("four", "three", "one"), memory.candidates("a.test"))
    }

    @Test
    fun sitesAreSeparate() {
        memory.remember("a.test", "pw-a")
        memory.remember("b.test", "pw-b")
        assertEquals(listOf("pw-a"), memory.candidates("a.test"))
        assertEquals(listOf("pw-b"), memory.candidates("b.test"))
        assertEquals(emptyList(), memory.candidates("c.test"))
    }

    @Test
    fun forgetRemovesOneAndClearsTheKeyWhenEmpty() {
        memory.remember("a.test", "x")
        memory.remember("a.test", "y")
        memory.forget("a.test", "x")
        assertEquals(listOf("y"), memory.candidates("a.test"))
        memory.forget("a.test", "y")
        assertEquals(emptyList(), memory.candidates("a.test"))
        assertEquals(0, store.values.size)
    }

    @Test
    fun emptyOrMultilinePasswordsAreNotStored() {
        memory.remember("a.test", "")
        memory.remember("a.test", "a\nb")
        assertEquals(emptyList(), memory.candidates("a.test"))
    }

    @Test
    fun providerOffersRememberedPasswordsBeforeThePrompt() {
        memory.remember("a.test", "old")
        memory.remember("a.test", "newer")
        val asked = ArrayList<Int>()
        val dialog = ArchivePasswordProvider { _, attempt -> asked.add(attempt); "typed" }
        val provider = RememberingPasswordProvider("a.test", memory, dialog)
        assertEquals("newer", provider.password("x.rar", 1))
        assertEquals("old", provider.password("x.rar", 2))
        assertEquals(emptyList(), asked)
        assertEquals("typed", provider.password("x.rar", 3))
        assertEquals(listOf(1), asked)
        provider.confirm()
        assertEquals(listOf("typed", "newer", "old"), memory.candidates("a.test"))
    }

    @Test
    fun providerGivesUpWhenThereIsNoDialogOrTheUserCancels() {
        val none = RememberingPasswordProvider("a.test", memory, null)
        assertNull(none.password("x.rar", 1))
        val cancelled = RememberingPasswordProvider("a.test", memory, ArchivePasswordProvider { _, _ -> null })
        assertNull(cancelled.password("x.rar", 1))
        cancelled.confirm()
        assertEquals(emptyList(), memory.candidates("a.test"))
    }
}
