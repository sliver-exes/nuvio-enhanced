package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The list-path reset (database version 4 to 5) is SQL on the bundled SQLite driver, which has no host build, so the
 * simulation cannot run it. These checks pin what can be read without SQLite: which databases it applies to, that it
 * empties every table of the schema, and that an emptied remote is "not indexed" and so queued for a full run.
 */
class RcloneIndexResetTest {
    @Test
    fun onlyAMirrorDatabaseBeforeTheFixIsReset() {
        assertTrue(RcloneIndexDb.needsRootPathReset(RcloneIndexDb.MIRROR_VERSION))
        assertFalse(RcloneIndexDb.needsRootPathReset(RcloneIndexDb.MIRROR_VERSION - 1))
        assertFalse(RcloneIndexDb.needsRootPathReset(RcloneIndexDb.ROOT_PATH_VERSION))
    }

    @Test
    fun theResetEmptiesEveryTableOfTheSchema() {
        val created = RcloneIndexDb.SCHEMA.mapNotNull { Regex("CREATE TABLE IF NOT EXISTS (\\w+)").find(it)?.groupValues?.get(1) }.toSet()
        val emptied = RcloneIndexDb.ROOT_PATH_RESET.mapNotNull { Regex("DELETE FROM (\\w+)").find(it)?.groupValues?.get(1) }.toSet()
        assertEquals(created, emptied)
    }

    @Test
    fun anEmptiedRemoteIsNotIndexedAndStartsAFullRun() {
        assertEquals(IndexMode.Full, modeForSwitchedOn(unindexed = true))
        assertEquals(IndexRunState.None, IndexStatus(IndexRunState.None, 0, 0, 0, 0).state)
    }
}
