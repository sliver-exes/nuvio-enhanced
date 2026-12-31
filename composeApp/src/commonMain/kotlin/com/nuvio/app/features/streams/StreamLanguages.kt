package com.nuvio.app.features.streams

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * Finds the audio languages a stream's own text names, for the language chips on the Streams
 * screen. Reads name, title, description and the file name; never guesses from the addon or
 * the title of the movie. Codes are ISO 639-1, plus [MULTI] for "Multi Audio" / "Dual Audio"
 * releases that do not say which languages they carry.
 */
internal object StreamLanguages {
    const val MULTI = "multi"

    private val words: Map<String, String> = buildMap {
        fun add(code: String, vararg tokens: String) = tokens.forEach { put(it, code) }
        add("en", "english")
        add("hi", "hindi")
        add("ta", "tamil")
        add("te", "telugu")
        add("ml", "malayalam")
        add("kn", "kannada")
        add("bn", "bengali", "bangla")
        add("mr", "marathi")
        add("pa", "punjabi")
        add("gu", "gujarati")
        add("ur", "urdu")
        add("ja", "japanese")
        add("ko", "korean")
        add("zh", "chinese", "mandarin", "cantonese")
        add("es", "spanish", "espanol", "castellano", "latino")
        add("fr", "french", "francais", "truefrench", "vff", "vfq")
        add("de", "german", "deutsch")
        add("it", "italian", "italiano")
        add("pt", "portuguese", "portugues", "dublado")
        add("ru", "russian")
        add("ar", "arabic")
        add("tr", "turkish")
        add("nl", "dutch")
        add("pl", "polish")
        add("sv", "swedish")
        add("th", "thai")
        add("vi", "vietnamese")
        add("id", "indonesian")
        add("ms", "malay")
        add("uk", "ukrainian")
        add("he", "hebrew")
        add("cs", "czech")
        add("hu", "hungarian")
        add("el", "greek")
        add("da", "danish")
        add("no", "norwegian")
        add("fi", "finnish")
        add("ro", "romanian")
    }

    /** Three-letter codes. Only read when written in capitals or Capitalised, e.g. "HIN", "Eng". */
    private val codes: Map<String, String> = buildMap {
        fun add(code: String, vararg tokens: String) = tokens.forEach { put(it, code) }
        add("en", "eng")
        add("hi", "hin")
        add("ta", "tam")
        add("te", "tel")
        add("gu", "guj")
        add("ur", "urd")
        add("ja", "jpn")
        add("ko", "kor")
        add("zh", "chi", "zho")
        add("es", "spa")
        add("fr", "fre", "fra")
        add("de", "ger", "deu")
        add("it", "ita")
        add("pt", "por")
        add("ru", "rus")
        add("ar", "ara")
        add("tr", "tur")
        add("nl", "dut", "nld")
        add("pl", "pol")
        add("sv", "swe")
        add("th", "tha")
        add("vi", "vie")
        add("uk", "ukr")
        add("he", "heb")
        add("cs", "cze", "ces")
        add("hu", "hun")
        add("el", "gre", "ell")
        add("ro", "rum", "ron")
    }

    /** Codes that are also common words or names; only accepted when written fully in capitals. Name-like codes (ben, mar, dan, fin, nor, ind, pan, kan, mal) are not read at all. */
    private val capitalsOnly = setOf("tel", "tam", "tha", "pol", "ara", "heb", "chi", "ger", "fre", "gre", "rum", "dut", "cze", "swe")

    private val subtitleWords = setOf("sub", "subs", "subbed", "subtitle", "subtitles", "esub", "esubs", "hardsub", "hardsubs", "softsub", "softsubs", "vostfr", "vosta", "cc", "caption", "captions")

    private val flags: Map<String, String> = mapOf(
        "GB" to "en", "US" to "en", "AU" to "en", "CA" to "en", "IN" to "hi", "JP" to "ja", "KR" to "ko",
        "CN" to "zh", "TW" to "zh", "HK" to "zh", "ES" to "es", "MX" to "es", "AR" to "es", "FR" to "fr",
        "DE" to "de", "IT" to "it", "PT" to "pt", "BR" to "pt", "RU" to "ru", "SA" to "ar", "TR" to "tr",
        "NL" to "nl", "PL" to "pl", "SE" to "sv", "TH" to "th", "VN" to "vi", "ID" to "id", "MY" to "ms",
        "UA" to "uk", "IL" to "he", "CZ" to "cs", "HU" to "hu", "GR" to "el", "DK" to "da", "NO" to "no",
        "FI" to "fi", "RO" to "ro", "PK" to "ur", "BD" to "bn",
    )

    /** English names, for chips of languages the app has no translated label for. */
    private val names: Map<String, String> = buildMap {
        words.forEach { (word, code) -> if (!containsKey(code)) put(code, word.replaceFirstChar { it.uppercase() }) }
        put("en", "English"); put("hi", "Hindi"); put("zh", "Chinese"); put("es", "Spanish"); put("fr", "French")
        put("bn", "Bengali"); put("pt", "Portuguese"); put("nl", "Dutch"); put("de", "German"); put("it", "Italian")
        put("ms", "Malay"); put("id", "Indonesian"); put("pa", "Punjabi")
    }

    fun nameOf(code: String): String = names[code] ?: code.uppercase()

    /** Languages named by [stream], in the order first found. Empty when it names none. */
    fun detect(stream: StreamItem, titles: List<String> = emptyList()): Set<String> {
        val key = DetectKey(stream.name, stream.title, stream.description, stream.behaviorHints.filename, titles)
        synchronized(cacheLock) { cache[key] }?.let { return it }
        val found = detectIn(titles, key.name, key.title, key.description, key.filename)
        synchronized(cacheLock) {
            if (cache.size >= CACHE_LIMIT) cache.clear()
            cache[key] = found
        }
        return found
    }

    // A stream is read once: the list is detected for the chips, again for the filter and again per layout, and the
    // text of a stream never changes, so the answer is kept by the text that was read (and the titles blanked out of it).
    private class DetectKey(val name: String?, val title: String?, val description: String?, val filename: String?, val titles: List<String>) {
        override fun equals(other: Any?): Boolean =
            other is DetectKey && name == other.name && title == other.title && description == other.description &&
                filename == other.filename && titles == other.titles

        override fun hashCode(): Int = listOf(name, title, description, filename, titles).hashCode()
    }

    private const val CACHE_LIMIT = 8_192
    private val cacheLock = SynchronizedObject()
    private val cache = HashMap<DetectKey, Set<String>>()

    fun detect(vararg texts: String?): Set<String> = detectIn(emptyList(), *texts)

    /**
     * Languages named by [texts] once the movie or episode [titles] are blanked out of them, so
     * "The French Connection 1971 1080p Hindi" is Hindi only.
     */
    fun detectIn(titles: List<String>, vararg texts: String?): Set<String> {
        val found = linkedSetOf<String>()
        var indiaFlag = false
        val titleWords = titles.map(::wordsOf).filter { it.isNotEmpty() }
        for (raw in texts) {
            if (raw.isNullOrBlank()) continue
            val text = if (titleWords.isEmpty()) raw else blankTitles(raw, titleWords)
            val tokens = tokenize(text)
            val wordFound = scanWords(tokens, found)
            val flagCodes = scanFlags(text)
            flagCodes.forEach { code -> if (code == "hi" && !wordFound) indiaFlag = true else if (code != "hi") found += code }
        }
        if (indiaFlag && found.none { it in INDIAN }) found += "hi"
        return found
    }

    private val INDIAN = setOf("hi", "ta", "te", "ml", "kn", "bn", "mr", "pa", "gu", "ur")

    private class Word(val lower: String, val start: Int, val end: Int)

    /** Letter and digit runs of [text] with their positions; punctuation and dots only separate. */
    private fun wordsOf(text: String): List<Word> {
        val out = ArrayList<Word>()
        var start = -1
        for (i in 0..text.length) {
            val inWord = i < text.length && text[i].isLetterOrDigit()
            if (inWord && start < 0) start = i
            if (!inWord && start >= 0) {
                out += Word(text.substring(start, i).lowercase(), start, i)
                start = -1
            }
        }
        return out
    }

    private fun blankTitles(text: String, titleWords: List<List<Word>>): String {
        val words = wordsOf(text)
        val chars = text.toCharArray()
        for (title in titleWords) {
            var i = 0
            while (i + title.size <= words.size) {
                if (title.indices.all { words[i + it].lower == title[it].lower }) {
                    for (c in words[i].start until words[i + title.size - 1].end) chars[c] = ' '
                    i += title.size
                } else {
                    i++
                }
            }
        }
        return chars.concatToString()
    }

    private class Token(val raw: String, val lower: String)

    private fun tokenize(text: String): List<Token> {
        val tokens = ArrayList<Token>()
        val current = StringBuilder()
        fun flush() {
            if (current.isNotEmpty()) {
                val raw = current.toString()
                tokens += Token(raw, raw.lowercase())
                current.clear()
            }
        }
        for (ch in text) {
            if (ch.isLetter()) current.append(ch) else flush()
        }
        flush()
        return tokens
    }

    /** True when at least one audio language word or code was read. */
    private fun scanWords(tokens: List<Token>, into: MutableSet<String>): Boolean {
        // Type of each token: language code, or null.
        val langs = arrayOfNulls<String>(tokens.size)
        tokens.forEachIndexed { i, t ->
            langs[i] = words[t.lower] ?: codeOf(t)
        }
        val subtitle = BooleanArray(tokens.size)
        // A run of language tokens right before "subs" is subtitles: "Eng Hindi Subs", "ESub".
        for (i in tokens.indices) {
            if (tokens[i].lower in subtitleWords) {
                var j = i - 1
                while (j >= 0 && langs[j] != null) { subtitle[j] = true; j-- }
            }
        }
        // And the run right after a plural "Subs:" / "Subtitles": "Subs: English, French".
        for (i in tokens.indices) {
            val w = tokens[i].lower
            if (w == "subs" || w == "subtitles" || w == "subtitle" || w == "sub") {
                var j = i + 1
                while (j < tokens.size && langs[j] != null) { subtitle[j] = true; j++ }
            }
        }
        var any = false
        tokens.forEachIndexed { i, t ->
            val code = langs[i]
            if (code != null && !subtitle[i]) {
                into += code
                any = true
            } else if (code == null && isMultiAudio(tokens, i)) {
                into += MULTI
            }
        }
        return any
    }

    private fun codeOf(t: Token): String? {
        val code = codes[t.lower] ?: return null
        val upper = t.raw.all { it.isUpperCase() }
        val capitalised = t.raw[0].isUpperCase() && t.raw.drop(1).all { it.isLowerCase() }
        return when {
            upper -> code
            capitalised && t.lower !in capitalsOnly -> code
            else -> null
        }
    }

    private fun isMultiAudio(tokens: List<Token>, i: Int): Boolean {
        val w = tokens[i].lower
        val next = tokens.getOrNull(i + 1)?.lower
        return when (w) {
            "multiaudio", "dualaudio", "multilang", "multilanguage" -> true
            "multi", "dual" -> next == "audio" || next == "lang" || next == "language" || next == "languages" ||
                (w == "multi" && (tokens[i].raw == "MULTI" || tokens[i].raw == "MULTi") && next !in subtitleWords)
            else -> false
        }
    }

    private fun scanFlags(text: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i + 3 < text.length) {
            val a = regional(text, i)
            val b = if (a != null) regional(text, i + 2) else null
            if (a != null && b != null) {
                flags["$a$b"]?.let(out::add)
                i += 4
            } else {
                i++
            }
        }
        return out
    }

    private fun regional(text: String, at: Int): Char? {
        val high = text[at]
        val low = text.getOrNull(at + 1) ?: return null
        if (high != '\uD83C' || low < '\uDDE6' || low > '\uDDFF') return null
        return 'A' + (low - '\uDDE6')
    }
}

/** One chip of the language filter: the code, and how many streams of the list carry it. */
internal data class StreamLanguageOption(val code: String, val count: Int)

/** Languages found in [streams], most streams first, then by code. */
internal fun streamLanguageOptions(streams: List<StreamItem>, titles: List<String> = emptyList()): List<StreamLanguageOption> {
    val counts = LinkedHashMap<String, Int>()
    streams.forEach { stream -> StreamLanguages.detect(stream, titles).forEach { counts[it] = (counts[it] ?: 0) + 1 } }
    return counts.map { StreamLanguageOption(it.key, it.value) }
        .sortedWith(compareByDescending<StreamLanguageOption> { it.count }.thenBy { it.code })
}

/** The chips are shown only when the list has at least two languages to choose between. */
internal const val MIN_LANGUAGE_CHIPS = 2

/** Streams carrying any of [selected]; all of them when nothing is selected. */
internal fun List<StreamItem>.filterByLanguages(selected: Set<String>, titles: List<String> = emptyList()): List<StreamItem> =
    if (selected.isEmpty()) this else filter { stream -> StreamLanguages.detect(stream, titles).any { it in selected } }

/**
 * Splits [groups] by the picked [selected] languages. `matching` keeps the streams that carry one
 * of them. `unlisted` keeps the streams whose text names no language at all, or only Multi / Dual Audio, so no playable link is
 * lost: the screen shows them in a collapsed section. Streams that name only other languages are the
 * ones the filter hides. Own sources (downloaded, rclone) are left exactly as they are. With nothing selected, everything is `matching`.
 */
internal data class LanguageSplit(val matching: List<AddonStreamGroup>, val unlisted: List<AddonStreamGroup>)

internal fun splitByLanguages(groups: List<AddonStreamGroup>, selected: Set<String>, titles: List<String> = emptyList()): LanguageSplit {
    if (selected.isEmpty()) return LanguageSplit(groups, emptyList())
    val matching = ArrayList<AddonStreamGroup>(groups.size)
    val unlisted = ArrayList<AddonStreamGroup>()
    groups.forEach { group ->
        // The user's own copies (downloaded, rclone) are never filtered or moved: they stay in their place.
        if (group.isLocalDownload || group.isRcloneSource) {
            matching += group
            return@forEach
        }
        val detected = group.streams.map { it to StreamLanguages.detect(it, titles) }
        matching += group.copy(streams = detected.filter { (_, langs) -> langs.any { it in selected } }.map { it.first })
        // Named no language, or only "Multi / Dual Audio" (which may well carry the wanted one): kept in the collapsed row.
        val rest = detected
            .filter { (_, langs) -> langs.none { it in selected } && langs.all { it == StreamLanguages.MULTI } }
            .map { it.first }
        if (rest.isNotEmpty()) unlisted += group.copy(streams = rest, isLoading = false)
    }
    return LanguageSplit(matching, unlisted)
}

/**
 * The chip order. The first time a list is shown it goes by count. While more streams load, chips
 * already shown keep their place and new languages are appended, so nothing jumps under the finger.
 * A language that is no longer in [options] drops out.
 */
internal fun stableLanguageOrder(previous: List<String>, options: List<StreamLanguageOption>): List<StreamLanguageOption> {
    if (previous.isEmpty()) return options
    val byCode = options.associateBy { it.code }
    val kept = previous.mapNotNull { byCode[it] }
    val keptCodes = kept.map { it.code }.toSet()
    return kept + options.filter { it.code !in keptCodes }
}

/** [saved] kept to the languages the current list has; what the chips should start with. */
internal fun restoredLanguageSelection(saved: Set<String>, options: List<StreamLanguageOption>): Set<String> =
    saved.intersect(options.map { it.code }.toSet())
