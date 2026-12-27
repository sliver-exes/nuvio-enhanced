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
    fun aFreshImportHasEveryRemoteOff() {
        assertEquals(emptySet(), resolveRcloneSelection(null, remotes))
    }

    @Test
    fun aSavedChoiceKeepsOnlyRemotesThatStillExistAndWork() {
        assertEquals(setOf("box", "drive"), resolveRcloneSelection(listOf("box", "drive", "gone", "azure"), remotes))
        assertEquals(emptySet(), resolveRcloneSelection(emptyList(), remotes))
    }

    @Test
    fun combineUnionAndAliasRecordTheRemotesTheyAreBuiltFrom() {
        val parsed = RcloneRemotes.parse(
            """
            [pb]
            type = drive
            [box]
            type = dropbox
            [Nuvio]
            type = combine
            upstreams = movies=pb:Movies "tv=box:TV"
            [all]
            type = union
            upstreams = pb:a box:b:ro /local/path
            [short]
            type = alias
            remote = box:deep
            """.trimIndent(),
        )
        assertEquals(listOf("pb", "box"), parsed.single { it.name == "Nuvio" }.members)
        assertEquals(listOf("pb", "box"), parsed.single { it.name == "all" }.members)
        assertEquals(listOf("box"), parsed.single { it.name == "short" }.members)
    }

    @Test
    fun upstreamWordsWithoutAColonNameNoRemote() {
        assertEquals(listOf("a", "b"), RcloneRemotes.upstreamRemotes("combine", "x=a:p y=b: z=/tmp"))
    }

    @Test
    fun alsoInNamesOnlySwitchedOnRemotesThatContainIt() {
        val all = listOf(
            RcloneRemote("pb", "drive", true),
            RcloneRemote("Nuvio", "combine", true, members = listOf("pb")),
            RcloneRemote("Off", "combine", true, members = listOf("pb")),
        )
        assertEquals(listOf("Nuvio"), RcloneRemotes.alsoIn("pb", all, setOf("pb", "Nuvio")))
        assertEquals(emptyList(), RcloneRemotes.alsoIn("Nuvio", all, setOf("pb", "Nuvio")))
    }
}

class RcloneHideTest {
    private val remotes = listOf("a", "b", "c", "d").map { RcloneRemote(it, "drive", true, null, emptyList()) }

    @Test
    fun hidingTurnsARemoteOffAndUnhidingLeavesItOff() {
        val hid = applyHide(emptySet(), setOf("a", "b"), "a", hide = true)
        assertEquals(setOf("a"), hid.hidden)
        assertEquals(setOf("b"), hid.selected)
        val back = applyHide(hid.hidden, hid.selected, "a", hide = false)
        assertEquals(emptySet(), back.hidden)
        assertEquals(setOf("b"), back.selected)
    }

    @Test
    fun hidingAnActiveRemoteIsASwitchOffForTheQueue() {
        val hid = applyHide(emptySet(), setOf("a", "b"), "a", hide = true)
        val (on, off) = selectionChange(setOf("a", "b"), hid.selected)
        assertEquals(emptyList(), on)
        assertEquals(listOf("a"), off)
    }

    @Test
    fun aHiddenRemoteNeverComesBackOnFromASavedSelection() {
        assertEquals(setOf("b"), resolveRcloneSelection(listOf("a", "b"), remotes, hidden = setOf("a")))
    }

    @Test
    fun hiddenNamesSurviveAReplacedConfigWhenTheyStillExist() {
        val replaced = remotes.filter { it.name != "d" }
        assertEquals(setOf("a"), resolveRcloneHidden(listOf("a", "d", "zzz"), replaced))
    }

    @Test
    fun sheetOrderIsActiveThenOthersThenHidden() {
        val (shown, hid) = orderRemotesForSheet(remotes, selected = setOf("c", "b"), hidden = setOf("a"))
        assertEquals(listOf("b", "c", "d"), shown.map { it.name })
        assertEquals(listOf("a"), hid.map { it.name })
    }
}

class RcloneSelectionMigrationTest {
    @Test
    fun aFileFrom400CannotTellAChoiceFromTheDefaultSoEveryRemoteStartsOff() {
        assertEquals(emptyList(), migratedSelection(listOf("box", "drive"), selectionModel = 0))
        assertEquals(emptyList(), migratedSelection(emptyList(), selectionModel = 0))
    }

    @Test
    fun aFreshOrLaterFileKeepsItsChoice() {
        assertEquals(null, migratedSelection(null, selectionModel = 0))
        assertEquals(listOf("box"), migratedSelection(listOf("box"), selectionModel = SELECTION_MODEL))
        assertEquals(emptyList(), migratedSelection(emptyList(), selectionModel = SELECTION_MODEL))
    }
}
