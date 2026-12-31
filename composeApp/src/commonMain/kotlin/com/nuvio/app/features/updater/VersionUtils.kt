package com.nuvio.app.features.updater

internal data class SemanticVersion(
    val major: Long,
    val minor: Long,
    val patch: Long,
    val prerelease: List<String>,
    /** `-rN` re-release of the same version; sorts above the plain version. */
    val revision: Long = 0,
) : Comparable<SemanticVersion> {
    override fun compareTo(other: SemanticVersion): Int {
        compareValues(major, other.major).takeIf { it != 0 }?.let { return it }
        compareValues(minor, other.minor).takeIf { it != 0 }?.let { return it }
        compareValues(patch, other.patch).takeIf { it != 0 }?.let { return it }

        if (prerelease.isEmpty() && other.prerelease.isEmpty()) {
            return compareValues(revision, other.revision)
        }
        if (prerelease.isEmpty()) return 1
        if (other.prerelease.isEmpty()) return -1

        val sharedSize = minOf(prerelease.size, other.prerelease.size)
        for (index in 0 until sharedSize) {
            comparePrereleaseIdentifier(
                prerelease[index],
                other.prerelease[index]
            ).takeIf { it != 0 }?.let { return it }
        }
        return compareValues(prerelease.size, other.prerelease.size)
    }

    private fun comparePrereleaseIdentifier(left: String, right: String): Int {
        val leftNumeric = left.all(Char::isDigit)
        val rightNumeric = right.all(Char::isDigit)

        if (leftNumeric && rightNumeric) {
            val normalizedLeft = left.trimStart('0').ifEmpty { "0" }
            val normalizedRight = right.trimStart('0').ifEmpty { "0" }
            compareValues(normalizedLeft.length, normalizedRight.length)
                .takeIf { it != 0 }
                ?.let { return it }
            return normalizedLeft.compareTo(normalizedRight)
        }
        if (leftNumeric) return -1
        if (rightNumeric) return 1
        // "nightly-10" is one identifier when the separator is a hyphen: compare the trailing number numerically.
        val leftSplit = trailingNumber.matchEntire(left)
        val rightSplit = trailingNumber.matchEntire(right)
        if (leftSplit != null && rightSplit != null && leftSplit.groupValues[1] == rightSplit.groupValues[1]) {
            return comparePrereleaseIdentifier(leftSplit.groupValues[2], rightSplit.groupValues[2])
        }
        return left.compareTo(right)
    }

    private companion object {
        val trailingNumber = Regex("^(.+)-(\\d+)$")
    }
}

internal object VersionUtils {
    private val revisionPattern = Regex("^r(\\d+)$")
    private val versionPattern = Regex(
        "^(\\d+)\\.(\\d+)\\.(\\d+)" +
            "(?:-([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?" +
            "(?:\\+[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?$"
    )

    fun normalize(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.trim().removePrefix("v").removePrefix("V")
    }

    fun parse(raw: String?): SemanticVersion? {
        val match = versionPattern.matchEntire(normalize(raw)) ?: return null
        val identifiers = match.groupValues[4]
            .takeIf(String::isNotEmpty)
            ?.split('.')
            .orEmpty()
        val revision = identifiers.singleOrNull()
            ?.let { revisionPattern.matchEntire(it) }
            ?.groupValues?.get(1)
            ?.toLongOrNull()
        return SemanticVersion(
            major = match.groupValues[1].toLongOrNull() ?: return null,
            minor = match.groupValues[2].toLongOrNull() ?: return null,
            patch = match.groupValues[3].toLongOrNull() ?: return null,
            prerelease = if (revision != null) emptyList() else identifiers,
            revision = revision ?: 0,
        )
    }

    fun isPrerelease(raw: String?): Boolean = parse(raw)?.prerelease?.isNotEmpty() == true

    fun isSameBaseVersion(left: String?, right: String?): Boolean {
        val leftVersion = parse(left) ?: return false
        val rightVersion = parse(right) ?: return false
        return leftVersion.major == rightVersion.major &&
            leftVersion.minor == rightVersion.minor &&
            leftVersion.patch == rightVersion.patch
    }

    private val buildNoteLine = Regex("^Updated build (\\d+)\\.[ \\t]*$", RegexOption.MULTILINE)

    /**
     * The build number a re-release (`ci-rerelease-notes.sh`) writes into the release notes as `Updated build N.`
     * The last such line wins. Null when the notes carry none, as on a first release.
     */
    fun buildFromNotes(notes: String?): Int? =
        notes?.let { buildNoteLine.findAll(it).lastOrNull() }?.groupValues?.get(1)?.toIntOrNull()

    /**
     * Newer by version, or the same version re-released with a higher build. The build is compared only when both
     * sides are known: [remoteBuild] from the release notes, [localBuild] from the installed app (versionCode or
     * CFBundleVersion). Once the new build is installed the two are equal, so the offer ends.
     */
    fun isRemoteNewer(remote: String?, local: String?, remoteBuild: Int? = null, localBuild: Int? = null): Boolean {
        val remoteVersion = parse(remote) ?: return false
        val localVersion = parse(local) ?: return false
        if (remoteVersion != localVersion) return remoteVersion > localVersion
        return remoteBuild != null && localBuild != null && remoteBuild > localBuild
    }
}
