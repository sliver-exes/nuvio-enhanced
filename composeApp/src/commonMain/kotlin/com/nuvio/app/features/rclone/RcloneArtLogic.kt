package com.nuvio.app.features.rclone

/** Sidecar artwork and info files that sit beside videos (Kodi / Jellyfin / Plex conventions). Pure and tested. */
internal object RcloneSidecars {
    val IMAGE_EXTENSIONS: Set<String> = setOf("jpg", "jpeg", "png", "webp")

    // Folder-level art, most wanted first: a poster beats a banner.
    private val folderArt = listOf("poster", "folder", "cover", "default", "movie", "show")
    private val videoArtSuffixes = listOf("-poster", ".poster", "-thumb", "-landscape", "")
    private val folderInfo = listOf("movie", "tvshow")

    /** True for an image that can be art for a video of this folder; everything else is dropped from the listing. */
    fun isArtName(name: String, videoBases: Set<String>): Boolean {
        val base = name.substringBeforeLast('.').lowercase()
        if (base in folderArt) return true
        return videoArtSuffixes.any { suffix -> suffix.isNotEmpty() && base.endsWith(suffix) && base.removeSuffix(suffix) in videoBases } ||
            base in videoBases
    }

    fun isInfoName(name: String, videoBases: Set<String>): Boolean {
        val base = name.substringBeforeLast('.').lowercase()
        return base in folderInfo || base in videoBases
    }

    /** The image for one video: its own ("Movie-poster.jpg", "Movie.jpg") first, then the folder's poster. */
    fun imageFor(videoName: String, images: List<String>): String? {
        val base = videoName.substringBeforeLast('.').lowercase()
        val byBase = images.associateBy { it.substringBeforeLast('.').lowercase() }
        for (suffix in videoArtSuffixes) byBase[base + suffix]?.let { return it }
        return folderImage(images)
    }

    /** A poster that belongs to the whole folder (a movie folder, or a series folder when looked at from a season). */
    fun folderImage(images: List<String>): String? {
        val byBase = images.associateBy { it.substringBeforeLast('.').lowercase() }
        for (name in folderArt) byBase[name]?.let { return it }
        return null
    }

    /** The .nfo for one video: "Movie.nfo", else the folder's movie.nfo / tvshow.nfo. */
    fun infoFor(videoName: String, nfos: List<String>): String? {
        val base = videoName.substringBeforeLast('.').lowercase()
        val byBase = nfos.associateBy { it.substringBeforeLast('.').lowercase() }
        byBase[base]?.let { return it }
        for (name in folderInfo) byBase[name]?.let { return it }
        return null
    }

    /** The series-level .nfo (tvshow.nfo), read from the series folder for episodes. */
    fun seriesInfo(nfos: List<String>): String? = nfos.firstOrNull { it.equals("tvshow.nfo", ignoreCase = true) }
}

/** What a Kodi / Jellyfin .nfo says about a title. */
internal class RcloneNfo(
    val kind: String?,
    val title: String?,
    val year: Int?,
    val tmdbId: String?,
    val imdbId: String?,
    val posterUrl: String?,
)

internal object RcloneNfoParser {
    private val root = Regex("(?i)<(movie|tvshow|episodedetails)[ >]")
    private val title = Regex("(?i)<title>([\\s\\S]*?)</title>")
    private val year = Regex("(?i)<year>\\s*(\\d{4})\\s*</year>")
    private val dated = Regex("(?i)<(?:premiered|releasedate|aired)>\\s*(\\d{4})")
    private val tmdbTag = Regex("(?i)<tmdbid>\\s*(\\d+)\\s*</tmdbid>")
    private val tmdbUnique = Regex("(?i)<uniqueid[^>]*type=\"tmdb\"[^>]*>\\s*(\\d+)\\s*</uniqueid>")
    private val imdbTag = Regex("(?i)<imdbid>\\s*(tt\\d+)\\s*</imdbid>")
    private val imdbUnique = Regex("(?i)<uniqueid[^>]*type=\"imdb\"[^>]*>\\s*(tt\\d+)\\s*</uniqueid>")
    private val imdbId = Regex("(?i)<id>\\s*(tt\\d+)\\s*</id>")
    private val posterThumb = Regex("(?i)<thumb[^>]*aspect=\"poster\"[^>]*>\\s*(https?://[^<\\s]+)\\s*</thumb>")

    fun parse(text: String): RcloneNfo? {
        val kind = root.find(text)?.groupValues?.get(1)?.lowercase() ?: return null
        val name = title.find(text)?.groupValues?.get(1)?.let(::unescape)?.trim()?.takeIf { it.isNotEmpty() }
        return RcloneNfo(
            kind = kind,
            title = name,
            year = (year.find(text) ?: dated.find(text))?.groupValues?.get(1)?.toIntOrNull(),
            tmdbId = (tmdbTag.find(text) ?: tmdbUnique.find(text))?.groupValues?.get(1),
            imdbId = (imdbTag.find(text) ?: imdbUnique.find(text) ?: imdbId.find(text))?.groupValues?.get(1),
            posterUrl = posterThumb.find(text)?.groupValues?.get(1)?.let(::unescape),
        )
    }

    private fun unescape(raw: String): String {
        var text = raw.trim()
        if (text.startsWith("<![CDATA[") && text.endsWith("]]>")) return text.removePrefix("<![CDATA[").removeSuffix("]]>").trim()
        text = text.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
        return text.replace("&amp;", "&")
    }
}

internal enum class ArtMedia { Movie, Tv, Anime }

/** One search result from TMDB or AniList. [id] is the source's own id. */
internal class ArtCandidate(
    /** "tmdb" or "anilist". */
    val source: String,
    val id: String,
    val media: ArtMedia,
    val title: String,
    val altTitles: List<String>,
    val year: Int?,
    val posterUrl: String?,
)

/** What the file (and its folders) say about the title being looked up. */
internal class ArtQuery(
    val title: String,
    val year: Int?,
    val season: Int?,
    val episode: Int?,
    val anime: Boolean,
) {
    val isEpisode: Boolean get() = episode != null

    /** The cache key: one lookup per title (and year), whichever episode or file asked. */
    val key: String
        get() = RcloneNameParser.normalizeTitle(title) + "|" + (year ?: "") + (if (isEpisode) "|tv" else "")
}

internal class ScoredCandidate(val candidate: ArtCandidate, val confidence: Double)

/**
 * Decides whether a file name is worth an online lookup and whether a search result is the title. Everything is
 * local arithmetic, so the threshold behaviour is unit-tested.
 */
internal object RcloneMatcher {
    /** A match needs this much when the name carries a year or an episode number. */
    const val ACCEPT = 0.85

    /** Tags only ("Some.Movie.1080p.BluRay"): the title has to be as good as exact. */
    const val ACCEPT_TITLE_ONLY = 0.95

    /** Title-like: a year, an episode number, or release tags. Plain names ("lecture 3", "IMG_0042") are not. */
    fun isTitleLike(parsed: RcloneParsedName, query: ArtQuery): Boolean {
        val normalized = RcloneNameParser.normalizeTitle(query.title)
        if (normalized.length < 2 || normalized.all { it.isDigit() || it == ' ' }) return false
        return parsed.year != null || query.year != null || parsed.episode != null || parsed.badges.isNotEmpty()
    }

    fun required(query: ArtQuery): Double =
        if (query.year != null || query.episode != null) ACCEPT else ACCEPT_TITLE_ONLY

    /** 0..1: how alike two titles are, by whole words and by letter pairs. */
    fun similarity(a: String, b: String): Double {
        val na = RcloneNameParser.normalizeTitle(a)
        val nb = RcloneNameParser.normalizeTitle(b)
        if (na.isEmpty() || nb.isEmpty()) return 0.0
        if (na == nb) return 1.0
        val wordsA = na.split(' ').toSet()
        val wordsB = nb.split(' ').toSet()
        val words = 2.0 * wordsA.intersect(wordsB).size / (wordsA.size + wordsB.size)
        val pairs = bigramDice(na, nb) * 0.95
        return maxOf(words, pairs)
    }

    private fun bigrams(text: String): Map<String, Int> {
        val out = HashMap<String, Int>()
        for (i in 0 until text.length - 1) {
            val pair = text.substring(i, i + 2)
            out[pair] = (out[pair] ?: 0) + 1
        }
        return out
    }

    private fun bigramDice(a: String, b: String): Double {
        if (a.length < 2 || b.length < 2) return 0.0
        val ba = bigrams(a)
        val bb = bigrams(b)
        var shared = 0
        for ((pair, count) in ba) shared += minOf(count, bb[pair] ?: 0)
        return 2.0 * shared / ((a.length - 1) + (b.length - 1))
    }

    fun confidence(query: ArtQuery, candidate: ArtCandidate): Double {
        val sim = (listOf(candidate.title) + candidate.altTitles).maxOf { similarity(query.title, it) }
        var score = sim
        val queryYear = query.year
        val candidateYear = candidate.year
        if (queryYear != null && candidateYear != null) {
            val gap = if (queryYear > candidateYear) queryYear - candidateYear else candidateYear - queryYear
            score += when (gap) {
                0 -> 0.08
                1 -> 0.0
                else -> -0.30
            }
        } else if (queryYear != null) {
            score -= 0.05
        }
        // SxxEyy names an episode of a series, never a film.
        if (query.isEpisode && candidate.media == ArtMedia.Movie) score -= 0.4
        if (!query.isEpisode && candidate.media == ArtMedia.Anime && !query.anime) score -= 0.05
        return score.coerceIn(0.0, 1.0)
    }

    /**
     * The best candidate at or above the threshold, or null. Without a year a second, different title that scores
     * nearly the same makes the name ambiguous ("Dune"), and the file is left unmatched rather than guessed.
     */
    fun best(query: ArtQuery, candidates: List<ArtCandidate>): ScoredCandidate? {
        val need = required(query)
        val scored = candidates
            .filter { it.posterUrl != null }
            .map { ScoredCandidate(it, confidence(query, it)) }
            .sortedByDescending { it.confidence }
        val top = scored.firstOrNull() ?: return null
        if (top.confidence < need) return null
        if (query.year == null) {
            val rival = scored.drop(1).firstOrNull { it.candidate.id != top.candidate.id || it.candidate.source != top.candidate.source }
            if (rival != null && rival.confidence >= need && top.confidence - rival.confidence < 0.02) return null
        }
        return top
    }
}

/** Builds the lookup from a file path: the file name first, the series folder for episodes whose name has no title. */
internal object RcloneLookupNames {
    // A "title" that is only the episode marker: "S01E02", "1x02", "E5", "Episode 5".
    private val episodeOnly = Regex("s\\d{1,2} ?e\\d{1,3}|\\d{1,2}x\\d{2,3}|e\\d{1,3}|ep ?\\d{1,3}|episode ?\\d{0,3}")
    private val seasonFolder = Regex("(?i)^(?:season|series|saison|staffel|s)[ ._-]*\\d{1,2}$|^specials?$|^extras?$")

    fun query(path: String, parsed: RcloneParsedName): ArtQuery {
        var title = parsed.title
        var year = parsed.year
        if (parsed.episode != null) {
            seriesFolder(path)?.let { folder ->
                val fromFolder = RcloneNameParser.parse(folder)
                if (isWeak(title) && fromFolder.title.isNotBlank()) title = fromFolder.title
                if (year == null) year = fromFolder.year
            }
        }
        val anime = parsed.episode != null && parsed.season == null && parsed.group != null
        return ArtQuery(title, year, parsed.season, parsed.episode, anime)
    }

    /** The folder that names the series: the nearest parent that is not "Season 1" / "Specials". */
    fun seriesFolder(path: String): String? {
        var parent = RclonePaths.parent(path)
        while (parent.isNotEmpty()) {
            val name = RclonePaths.name(parent)
            if (!seasonFolder.matches(name.trim())) return name
            parent = RclonePaths.parent(parent)
        }
        return null
    }

    /** The folder above the season folders, where a series poster lives; null when there is no such folder. */
    fun seriesFolderPath(path: String): String? {
        var parent = RclonePaths.parent(path)
        while (parent.isNotEmpty()) {
            if (!seasonFolder.matches(RclonePaths.name(parent).trim())) return parent
            parent = RclonePaths.parent(parent)
        }
        return null
    }

    fun isWeak(title: String): Boolean {
        val normalized = RcloneNameParser.normalizeTitle(title)
        return normalized.length < 3 || normalized.all { it.isDigit() || it == ' ' } || episodeOnly.matches(normalized) ||
            !isTitleName(title)
    }

    private const val MONTHS = "jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?"
    private val dateInName = Regex("(?i)\\b(?:\\d{1,2} (?:$MONTHS)|(?:$MONTHS) \\d{1,2}|\\d{4} \\d{1,2} \\d{1,2}|\\d{1,2} \\d{1,2} \\d{4})\\b")
    private val monthOrDay = Regex("(?i)^(?:$MONTHS|mon(?:day)?|tue(?:s(?:day)?)?|wed(?:nesday)?|thu(?:rs(?:day)?)?|fri(?:day)?|sat(?:urday)?|sun(?:day)?)$")

    /**
     * False for a name that cannot be a film or show title and must not be searched online: it holds a date ("29-Mar",
     * "2024-03-15"), or it has fewer than three letters left once numbers, months and weekdays are dropped
     * ("127--29-Mar"). A leading number alone ("12 Angry Men", "2001 A Space Odyssey") is still a title.
     */
    /** A folder named by a date or a number ("127--29-Mar", "2024-03-15", "12"): a recording or a course, not a film or show. */
    fun isDatedOrNumbered(folderName: String): Boolean {
        val spaced = folderName.replace(Regex("[-_.]+"), " ").trim()
        return spaced.isNotEmpty() && (dateInName.containsMatchIn(spaced) || spaced.none { it.isLetter() })
    }

    /** See [isTitleName]. */
    fun isTitleName(name: String): Boolean {
        val spaced = name.replace(Regex("[-_.]+"), " ").trim()
        if (dateInName.containsMatchIn(spaced)) return false
        return spaced.split(' ').filter { word -> word.isNotEmpty() && word.all { it.isLetter() } && !monthOrDay.matches(word) }
            .sumOf { it.length } >= 3
    }
}

/** The id the index keeps for a matched file ("tmdb:movie:603|imdb:tt0133093"), which the stream provider reads back. */
internal object RcloneMatchId {
    fun encode(candidate: ArtCandidate, imdb: String?): String {
        if (candidate.source == "addon") return "imdb:${candidate.id}"
        val main = when (candidate.source) {
            "anilist" -> "anilist:${candidate.id}"
            else -> "tmdb:${if (candidate.media == ArtMedia.Movie) "movie" else "tv"}:${candidate.id}"
        }
        return if (imdb.isNullOrBlank()) main else "$main|imdb:$imdb"
    }

    /** Marks an id as picked by the user ("Not this?"): trusted without a confidence check. */
    fun confirm(id: String): String = if (isConfirmed(id)) id else "$id|confirmed:1"

    fun isConfirmed(id: String): Boolean = parse(id)["confirmed"] == "1"

    /**
     * The ids a matched file answers to, spelled the way a title page names its title (the catalogue id the stream
     * request carries): IMDb "tt0133093", TMDB "tmdb:603" (no media type, as in TmdbCollectionSourceResolver's
     * `id = "tmdb:$id"`), AniList "anilist:21". The index keeps one row per id, so the lookup is an equality on it.
     */
    fun titlePageIds(id: String): List<String> =
        parse(id).mapNotNull { (source, value) ->
            when (source) {
                "imdb" -> value.takeIf { it.startsWith("tt") }
                "tmdb" -> value.substringAfter(':', "").takeIf { it.isNotEmpty() }?.let { "tmdb:$it" }
                "anilist" -> "anilist:$value"
                else -> null
            }
        }

    /** Parts by source: "tmdb" -> "movie:603", "imdb" -> "tt0133093", "anilist" -> "21". */
    fun parse(id: String): Map<String, String> =
        id.split('|').mapNotNull { part ->
            val colon = part.indexOf(':')
            if (colon <= 0) null else part.substring(0, colon) to part.substring(colon + 1)
        }.toMap()
}

/** Decides if a decoded frame is black, so the thumbnail can try another moment. */
internal object RcloneBlankFrame {
    /** [argb] holds packed 0xAARRGGBB pixels. Black means a dark mean and almost no bright pixel. */
    fun isBlack(argb: IntArray): Boolean {
        if (argb.isEmpty()) return false
        var sum = 0L
        var bright = 0
        for (pixel in argb) {
            val r = (pixel shr 16) and 0xff
            val g = (pixel shr 8) and 0xff
            val b = pixel and 0xff
            val luma = (r * 299 + g * 587 + b * 114) / 1000
            sum += luma
            if (luma > 48) bright++
        }
        val mean = sum.toDouble() / argb.size
        return mean < 14.0 && bright.toDouble() / argb.size < 0.02
    }
}

/** Moments to try for a thumbnail, in order: about 10 s in, a minute in, then the first keyframe. */
internal object RcloneThumbPlan {
    val POSITIONS_MS: List<Long> = listOf(10_000L, 60_000L, 0L)
    const val MAX_PARALLEL = 2
    const val FRAME_WIDTH_PX = 320
    const val JPEG_QUALITY = 80
    const val CACHE_CAP_BYTES = 200L * 1024 * 1024
}

internal class ArtFileInfo(val name: String, val size: Long, val lastUsed: Long)

/** Least-recently-used eviction: which cache entries to drop so the rest fit under [capBytes]. */
internal object RcloneLru {
    fun evictions(files: List<ArtFileInfo>, capBytes: Long): List<String> {
        var total = files.sumOf { it.size }
        if (total <= capBytes) return emptyList()
        val out = ArrayList<String>()
        for (file in files.sortedBy { it.lastUsed }) {
            if (total <= capBytes) break
            out += file.name
            total -= file.size
        }
        return out
    }
}
