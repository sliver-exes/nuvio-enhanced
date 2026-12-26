package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RcloneRemotesTest {
    private val config = """
        # comment
        [box]
        type = dropbox
        token = {"access_token":"x"}

        [vault]
        type = crypt
        remote = box:vault

        [azure]
        type = azureblob
        account = a

        [broken]
        token = y
    """.trimIndent()

    @Test
    fun remotesWithACompiledBackendAreSupported() {
        val remotes = RcloneRemotes.parse(config).associateBy { it.name }
        assertTrue(remotes.getValue("box").supported)
        assertTrue(remotes.getValue("vault").supported)
    }

    @Test
    fun aRemoteWithoutACompiledBackendIsListedAsNotSupported() {
        val azure = RcloneRemotes.parse(config).single { it.name == "azure" }
        assertEquals("azureblob", azure.type)
        assertFalse(azure.supported)
    }

    @Test
    fun aRemoteWithoutATypeIsNotSupportedAndDoesNotThrow() {
        val broken = RcloneRemotes.parse(config).single { it.name == "broken" }
        assertEquals(null, broken.type)
        assertFalse(broken.supported)
    }

    @Test
    fun emptyConfigHasNoRemotes() {
        assertEquals(emptyList(), RcloneRemotes.parse(""))
    }
}
