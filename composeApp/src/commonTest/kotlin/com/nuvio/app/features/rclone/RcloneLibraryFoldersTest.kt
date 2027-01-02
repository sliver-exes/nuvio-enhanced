package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RcloneLibraryFoldersTest {
    @Test
    fun aSavedFolderOpensInItsRemotesCloudCatalogue() {
        val id = RcloneCloudIds.folderId("gd", "Courses/Math 101")
        val target = RcloneLibraryFolders.target(id, listOf("gd", "s3"))!!
        assertEquals("cloud:gd", target.catalogKey)
        assertEquals("gd", target.scope)
        assertEquals("Courses/Math 101", target.path)
    }

    @Test
    fun aRemoteThatIsNotActiveOpensUnderAllActiveWithTheRemoteFirst() {
        val target = RcloneLibraryFolders.target(RcloneCloudIds.folderId("old", "A/B"), listOf("gd"))!!
        assertEquals("cloud:all", target.catalogKey)
        assertEquals(null, target.scope)
        assertEquals("old/A/B", target.path)
        assertEquals("old" to "A/B", RcloneDiscover.resolve(target.scope, target.path))
    }

    @Test
    fun theRootOfARemoteIsAFolderToo() {
        val target = RcloneLibraryFolders.target(RcloneCloudIds.folderId("gd", ""), listOf("gd"))!!
        assertEquals("", target.path)
        assertEquals("gd" to "", RcloneDiscover.resolve(target.scope, target.path))
    }

    @Test
    fun anythingElseIsNotAFolder() {
        assertNull(RcloneLibraryFolders.target(RcloneItemRef("gd", "Courses/a.mkv").encode(), listOf("gd")))
        assertNull(RcloneLibraryFolders.target("tt0111161", listOf("gd")))
    }
}
