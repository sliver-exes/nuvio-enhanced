package com.nuvio.app.features.streams

// fork:streams:badge-regex - java.util.regex recurses on long input or nested user patterns and
// throws StackOverflowError (an Error, not caught by runCatching); treat that as "no match".
internal actual fun compileBadgeRegex(pattern: String): BadgeRegex? =
    kotlinBadgeRegex(pattern)?.let(::stackSafe)

internal fun stackSafe(inner: BadgeRegex): BadgeRegex = BadgeRegex { input ->
    try {
        inner.containsMatchIn(input)
    } catch (_: StackOverflowError) {
        false
    }
}
