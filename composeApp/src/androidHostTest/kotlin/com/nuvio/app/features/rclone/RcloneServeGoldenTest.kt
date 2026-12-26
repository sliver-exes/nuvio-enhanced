package com.nuvio.app.features.rclone

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json

/**
 * native/rclone/testdata/serve-start.json is the request the rclone workflow's smoke test sends to a real
 * rclone: authentication required, Range reads served, every write refused. The app has to send the same one.
 */
class RcloneServeGoldenTest {
    @Test
    fun theServeRequestIsTheOneTheLibrarySmokeTestRuns() {
        val file = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .map { File(it, "native/rclone/testdata/serve-start.json") }
            .first { it.isFile }
        val golden = file.readText()
            .replace("__FS__", "remote:path")
            .replace("__USER__", "user")
            .replace("__PASS__", "pass")
        val built = RcloneServe.startParams("remote:path", RcloneServeCredentials("user", "pass"))
        assertEquals(Json.parseToJsonElement(golden), built)
    }
}
