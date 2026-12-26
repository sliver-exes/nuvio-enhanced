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

class RcloneRemoteSelectionTest {
    private val config = """
        [box]
        type = dropbox

        [vault]
        type = crypt
        remote = box:vault

        [drive]
        type = drive

        [azure]
        type = azureblob

        [lonely-crypt]
        type = crypt
        remote = missing:x
    """.trimIndent()

    private val remotes = RcloneRemotes.parse(config)

    @Test
    fun aCryptRemoteRecordsWhatItWraps() {
        assertEquals("box:vault", remotes.single { it.name == "vault" }.wraps)
        assertEquals(null, remotes.single { it.name == "box" }.wraps)
    }

    @Test
    fun everythingSupportedIsSelectedExceptTheBaseBehindACrypt() {
        assertEquals(setOf("vault", "drive", "lonely-crypt"), RcloneRemotes.defaultSelection(remotes))
    }

    @Test
    fun aSavedChoiceKeepsOnlyRemotesThatStillExistAndWork() {
        assertEquals(setOf("box", "drive"), resolveRcloneSelection(listOf("box", "drive", "gone", "azure"), remotes))
        assertEquals(emptySet(), resolveRcloneSelection(emptyList(), remotes))
        assertEquals(RcloneRemotes.defaultSelection(remotes), resolveRcloneSelection(null, remotes))
    }
}
