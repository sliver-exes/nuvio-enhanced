import groovy.json.JsonSlurper
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

// Applied by androidApp/build.gradle.kts. Puts libnuviorclone.so (rclone as a JNI library, built by
// .github/workflows/rclone.yml) into the APK for every requested ABI the release carries. Each file is
// downloaded once, checked against the SHA-256 pinned in native/rclone/manifest.json, and cached in build/rclone.
// An ABI the release has no build for (x86, x86_64) packages without it; RcloneBridge.createOrNull() then returns null.
// Task actions capture plain values only, for the configuration cache.
val rcloneManifest = rootProject.layout.projectDirectory.file("native/rclone/manifest.json")
val rcloneMetadata = JsonSlurper().parseText(providers.fileContents(rcloneManifest).asText.get()) as Map<*, *>
val rcloneBaseUrl = rcloneMetadata["downloadBaseUrl"] as String
val rcloneBuilds = rcloneMetadata["android"] as Map<*, *>
val rcloneOffline = gradle.startParameter.isOffline
val rcloneCache = rootProject.layout.buildDirectory.dir("rclone/android")

@Suppress("UNCHECKED_CAST")
val rcloneAbis = (extra["nuvioAbis"] as List<String>).filter { it in rcloneBuilds.keys }

val rcloneTasks = rcloneAbis.map { abi ->
    tasks.register("fetchRclone${abi.replace("-", "")}") {
        val build = rcloneBuilds[abi] as Map<*, *>
        val fileName = build["file"] as String
        val expected = build["sha256"] as String
        val baseUrl = rcloneBaseUrl
        val offline = rcloneOffline
        val cached = rcloneCache.map { it.file("$abi/libnuviorclone.so") }
        val output = layout.buildDirectory.file("generated/rclone/jniLibs/$abi/libnuviorclone.so")
        inputs.file(rcloneManifest)
        outputs.file(output)

        doLast {
            fun sha256(file: File): String {
                val digest = MessageDigest.getInstance("SHA-256")
                file.inputStream().use { input ->
                    val buffer = ByteArray(65536)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                    }
                }
                return digest.digest().joinToString("") { "%02x".format(it) }
            }
            check(expected.matches(Regex("[0-9a-f]{64}"))) { "Invalid rclone checksum for $abi" }
            check(baseUrl.matches(Regex("https://github\\.com/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+/releases/download/[A-Za-z0-9_.-]+"))) {
                "Invalid rclone release URL"
            }
            val library = cached.get().asFile
            if (!library.exists() || sha256(library) != expected) {
                check(!offline) { "The rclone $abi library is missing or corrupt. Run once online to download it." }
                library.parentFile.mkdirs()
                val temporary = File.createTempFile("rclone-", ".part", library.parentFile)
                try {
                    logger.lifecycle("Downloading verified rclone library for $abi")
                    val connection = URI("$baseUrl/$fileName").toURL().openConnection()
                    connection.connectTimeout = 30000
                    connection.readTimeout = 120000
                    connection.getInputStream().use { input -> temporary.outputStream().use { input.copyTo(it) } }
                    check(sha256(temporary) == expected) { "The rclone $abi download failed SHA-256 verification" }
                    Files.move(temporary.toPath(), library.toPath(), StandardCopyOption.REPLACE_EXISTING)
                } finally {
                    temporary.delete()
                }
            }
            val target = output.get().asFile
            target.parentFile.mkdirs()
            library.copyTo(target, overwrite = true)
        }
    }
}
tasks.named("preBuild") { dependsOn(rcloneTasks) }
