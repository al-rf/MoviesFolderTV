package com.example.moviesfoldertv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Offline-cached TMDB movie & TV episode matcher designed specifically for
 * filenames that usually omit the release year. Detects S01E02 / 1x02 /
 * "Season 1 Episode 2" patterns automatically and uses strict title similarity
 * plus runtime verification to avoid mismatching home videos and remakes.
 */
class TmdbMetadataStore(context: Context) {

    data class TmdbEntry(
        val matched: Boolean,
        val tmdbId: Int,
        val displayTitle: String,
        val year: Int,
        val runtimeMinutes: Int,
        val artworkFile: String,
        val isBackdrop: Boolean,
        val checkedAtMs: Long,
        val voteAverage: Double = 0.0,
        val voteCount: Int = 0,
        val certification: String = "",
        val genres: String = "",
        val tagline: String = "",
        val overview: String = "",
        val director: String = "",
        val cast: String = "",
        val mediaType: String = "movie",
        val showName: String = "",
        val seasonNumber: Int = 0,
        val episodeNumber: Int = 0,
        val endEpisode: Int = 0,
        val episodeTitle: String = "",
        val posterFile: String = "",
        val logoFile: String = "",
        val logoChecked: Boolean = false,
        val matcherVersion: Int = MATCHER_VERSION,
        val showOverview: String = "",
        val showYear: Int = 0,
        val showVoteAverage: Double = 0.0,
        val showVoteCount: Int = 0,
        val showChecked: Boolean = false
    )

    data class TvEpisodeQuery(
        val showTitle: String,
        val year: Int?,
        val season: Int,
        val episode: Int,
        val endEpisode: Int? = null,
        val episodeTitleHint: String = ""
    )

    private data class Candidate(
        val id: Int,
        val title: String,
        val originalTitle: String,
        val year: Int,
        val popularity: Double,
        val voteCount: Int,
        val titleScore: Double,
        val yearScore: Double,
        val backdropPath: String,
        val posterPath: String
    )

    private data class DetailedCandidate(
        val candidate: Candidate,
        val title: String,
        val year: Int,
        val runtimeMinutes: Int,
        val backdropPath: String,
        val posterPath: String,
        val runtimeDiff: Int,
        val voteAverage: Double = 0.0,
        val voteCount: Int = 0,
        val certification: String = "",
        val genres: String = "",
        val tagline: String = "",
        val overview: String = "",
        val director: String = "",
        val cast: String = ""
    )

    private val cacheFile = File(context.filesDir, "tmdb_cache_v3.json")
    private val artDir = File(context.filesDir, "tmdb_art").apply { mkdirs() }
    private val cache = HashMap<String, TmdbEntry>()
    private val filePrefixIndex = HashMap<String, MutableList<String>>()
    private val seasonEpisodesCache = ConcurrentHashMap<String, JSONArray>()
    private val showDetailsCache = ConcurrentHashMap<Int, JSONObject>()
    private val saveExecutor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
    private val saveLock = Any()
    private val diskWriteLock = Any()
    @Volatile
    private var pendingSaveFuture: ScheduledFuture<*>? = null
    @Volatile
    private var dirty = false

    companion object {
        private const val API_BASE = "https://api.themoviedb.org/3"
        private const val IMG_BACKDROP_BASE = "https://image.tmdb.org/t/p/w1280"
        private const val IMG_STILL_BASE = "https://image.tmdb.org/t/p/w780"
        private const val IMG_POSTER_BASE = "https://image.tmdb.org/t/p/w342"
        private const val IMG_LOGO_BASE = "https://image.tmdb.org/t/p/w500"
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val READ_TIMEOUT_MS = 6_000
        private const val RETRY_UNMATCHED_AFTER_MS = 24L * 60L * 60L * 1000L
        private const val MIN_FEATURE_DURATION_MIN = 35
        const val MATCHER_VERSION = 4
        private val CAMERA_NAME_REGEX = Regex(
            """^(vid|mov|img|dsc|mvi|pxl|wp|screenshot|screen[_-]?recording)[_-]?\d""",
            RegexOption.IGNORE_CASE
        )
        private val APOSTROPHE_REGEX = Regex("""['’‘`´]+""")
        private val NON_ALNUM_REGEX = Regex("""[^a-z0-9\s]+""")
        private val MULTI_SPACE_REGEX = Regex("""\s+""")
        private val DIACRITICS_REGEX = Regex("""\p{M}+""")
        private val LEADING_ARTICLE_REGEX = Regex("""^(the|a|an)\s+""")
        private val EXTENDED_CUT_REGEX = Regex("""\b(extended|director'?s?[-_. ]?cut|unrated|special[-_. ]?edition|ultimate[-_. ]?edition|uncut|redux|final[-_. ]?cut|imax)\b""", RegexOption.IGNORE_CASE)
        private val SEQUEL_PREFIX_TOKENS = setOf(
            "part", "chapter", "vol", "volume", "book", "act", "episode", "ep"
        )
        private val UNCONDITIONAL_NUMERAL_MAP = mapOf(
            "ii" to "2", "iii" to "3", "iv" to "4", "vi" to "6",
            "vii" to "7", "viii" to "8", "ix" to "9", "xi" to "11", "xii" to "12",
            "two" to "2", "three" to "3", "four" to "4", "five" to "5",
            "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9",
            "ten" to "10", "eleven" to "11", "twelve" to "12"
        )
        // Matches S01E02 as well as multi-episode ranges: S01E19-E20, S01E19E20, S01E19-20, S01E19 & E20
        private val TV_SXXEXX_REGEX = Regex(
            """(?:^|[\s._\-\(\[])[sS](\d{1,2})[\s._\-]*[eE](\d{1,3})(?:(?:[\s._\-&+]+(?:[eE])?|[eE])(\d{1,3}))?(?=$|[\s._\-\)\]])"""
        )
        private val TV_SEASON_EP_REGEX = Regex(
            """(?:^|[\s._\-\(\[])(?:season|series)[\s._\-]*(\d{1,2})[\s._\-]*(?:episode|ep)[\s._\-]*(\d{1,3})(?:[\s._\-&+]+(?:episode|ep)?[\s._\-]*(\d{1,3}))?(?=$|[\s._\-\)\]])""",
            RegexOption.IGNORE_CASE
        )
        private val TV_NXNN_REGEX = Regex(
            """(?:^|[\s._\-\(\[])(\d{1,2})[xX](\d{2,3})(?:[\s._\-]+(\d{2,3}))?(?=$|[\s._\-\)\]])"""
        )
        private val TV_BRACKETED_REGEX = Regex("""\[[^\]]*]""")
        private val TV_PAREN_YEAR_REGEX = Regex("""\(([^)]*)\)""")
        private val TV_YEAR_TOKEN_REGEX = Regex("""^(19\d\d|20\d\d)$""")
        private val EP_MULTI_TAG_REGEX = Regex(
            """\b(web[-_. ]?dl|web[-_. ]?rip|blu[-_. ]?ray|bd[-_. ]?rip|br[-_. ]?rip|hd[-_. ]?rip|dvd[-_. ]?rip|dts[-_. ]?hd|ddp?[-_. ]?5[-_. ]?1|ddp?[-_. ]?7[-_. ]?1|ddp?[-_. ]?2[-_. ]?0|aac[-_. ]?2[-_. ]?0|aac[-_. ]?5[-_. ]?1|h[-_. ]?264|h[-_. ]?265|dual[-_. ]?audio|proper|repack)\b""",
            RegexOption.IGNORE_CASE
        )
        private val EP_RELEASE_TAG_REGEX = Regex(
            """^(2160p|1080p|720p|480p|360p|4k|uhd|fhd|hd|sd|bluray|bdrip|brrip|webrip|webdl|web|hdrip|dvdrip|hdtv|remux|amzn|nf|dsnp|hmax|atvp|hulu|x264|x265|h264|h265|hevc|avc|av1|xvid|divx|10bit|8bit|hdr|hdr10|hdr10plus|dv|dovi|imax|aac|ac3|eac3|ddp|dts|atmos|truehd|flac|mp3|rcvr|utr|qxr|tigole|joy|vyndros|yify|yts|rarbg|ntb|flux|psa|tgx|galaxyrg)$""",
            RegexOption.IGNORE_CASE
        )

        private val GENERIC_EPISODE_TITLE_REGEX = Regex(
            """^(?:episode|ep\.?)(?:\s*#?\s*\d+)?$|^e\d+$|^s\d+\s*e\d+$|^\d+x\d+$|^season\s+\d+[\s,._-]*episode\s+\d+$|^(?:tba|tbd|to\s+be\s+announced|untitled(?:\s+episode)?)$""",
            RegexOption.IGNORE_CASE
        )

        fun formatEpisodeCode(season: Int, episode: Int, endEpisode: Int = 0): String =
            if (endEpisode > episode) {
                String.format(Locale.US, "S%02dE%02d-E%02d", season, episode, endEpisode)
            } else {
                String.format(Locale.US, "S%02dE%02d", season, episode)
            }

        /**
         * Drops redundant/placeholder TMDB episode titles such as "Episode 4",
         * "S02E04", "Season 2, Episode 4", "TBA", or "Untitled".
         */
        fun cleanEpisodeTitle(season: Int, episode: Int, rawTitle: String): String {
            val trimmed = rawTitle.trim()
            if (trimmed.isEmpty()) return ""
            if (GENERIC_EPISODE_TITLE_REGEX.matches(trimmed)) return ""
            if (season > 0 && episode > 0) {
                val lower = trimmed.lowercase(Locale.US)
                if (lower == "season $season, episode $episode" ||
                    lower == "season $season episode $episode" ||
                    lower == "episode $episode" ||
                    lower == formatEpisodeCode(season, episode).lowercase(Locale.US) ||
                    lower == "${season}x$episode"
                ) {
                    return ""
                }
            }
            return trimmed
        }

        fun formatEpisodeLabel(
            season: Int,
            episode: Int,
            episodeTitle: String = "",
            endEpisode: Int = 0
        ): String {
            if (season <= 0 || episode <= 0) return episodeTitle.trim()
            val base = if (endEpisode > episode) {
                "Season $season, Episodes $episode–$endEpisode"
            } else {
                "Season $season, Episode $episode"
            }
            val clean = cleanEpisodeTitle(season, episode, episodeTitle)
            return if (clean.isNotEmpty()) "$base  ·  $clean" else base
        }
    }

    init {
        loadFromDisk()
        cleanupStaleCacheFiles()
    }

    /**
     * Deletes superseded cache files (v1/v2), temp files, old w500 *_bd.jpg files,
     * and any unreferenced artwork JPEGs left behind in filesDir.
     */
    @Synchronized
    private fun cleanupStaleCacheFiles() {
        val parent = cacheFile.parentFile
        if (parent != null && parent.isDirectory) {
            listOf("tmdb_cache_v1.json", "tmdb_cache_v2.json", "tmdb_cache_v1.json.tmp", "tmdb_cache_v2.json.tmp", "tmdb_cache_v3.json.tmp")
                .forEach { name ->
                    try {
                        val stale = File(parent, name)
                        if (stale.exists()) stale.delete()
                    } catch (_: Exception) {
                    }
                }
        }

        val files = artDir.listFiles() ?: return
        val hasCurrentCache = cacheFile.exists()
        val referenced = HashSet<String>()
        for (entry in cache.values) {
            if (entry.artworkFile.isNotEmpty()) referenced.add(entry.artworkFile)
            if (entry.posterFile.isNotEmpty()) referenced.add(entry.posterFile)
            if (entry.logoFile.isNotEmpty()) referenced.add(entry.logoFile)
        }
        for (file in files) {
            if (!file.isFile) continue
            val name = file.name
            val isTemp = name.endsWith(".tmp")
            val isLegacyW500 = name.endsWith("_bd.jpg")
            val isOrphan = hasCurrentCache && name !in referenced
            if (isTemp || isLegacyW500 || isOrphan) {
                try {
                    file.delete()
                } catch (_: Exception) {
                }
            }
        }
    }

    fun isConfigured(): Boolean = BuildConfig.TMDB_API_KEY.trim().isNotEmpty()

    fun cacheKeyFor(filename: String, sizeBytes: Long, durationMs: Long): String {
        val durationMin = if (durationMs > 0L) durationMs / 60_000L else 0L
        return "${filename.lowercase(Locale.US)}:$sizeBytes:$durationMin"
    }

    @Synchronized
    fun getCached(key: String): TmdbEntry? = cache[key]

    fun loadArtworkBitmap(
        entry: TmdbEntry?,
        targetW: Int,
        targetH: Int,
        config: Bitmap.Config = Bitmap.Config.ARGB_8888
    ): Bitmap? {
        if (entry == null || !entry.matched || entry.artworkFile.isEmpty()) return null
        val file = File(artDir, entry.artworkFile)
        if (!file.exists() || !file.isFile || file.length() <= 0L) return null
        return decodeSampledFile(file, targetW, targetH, config)
    }

    fun loadPosterBitmap(
        entry: TmdbEntry?,
        targetW: Int,
        targetH: Int,
        config: Bitmap.Config = Bitmap.Config.ARGB_8888
    ): Bitmap? {
        if (entry == null || !entry.matched || entry.posterFile.isEmpty()) return null
        val file = File(artDir, entry.posterFile)
        if (!file.exists() || !file.isFile || file.length() <= 0L) return null
        return decodeSampledFile(file, targetW, targetH, config)
    }

    fun loadLogoBitmap(
        entry: TmdbEntry?,
        targetW: Int,
        targetH: Int,
        config: Bitmap.Config = Bitmap.Config.ARGB_8888
    ): Bitmap? {
        if (entry == null || !entry.matched || entry.logoFile.isEmpty()) return null
        val file = File(artDir, entry.logoFile)
        if (!file.exists() || !file.isFile || file.length() <= 0L) return null
        return decodeSampledFile(file, targetW, targetH, config)
    }

    private fun prefixOfKey(key: String): String {
        val lastColon = key.lastIndexOf(':')
        return if (lastColon >= 0) key.substring(0, lastColon + 1) else key
    }

    private fun indexKey(key: String) {
        val prefix = prefixOfKey(key)
        val bucket = filePrefixIndex.getOrPut(prefix) { mutableListOf() }
        if (!bucket.contains(key)) bucket.add(key)
    }

    private fun unindexKey(key: String) {
        val prefix = prefixOfKey(key)
        val bucket = filePrefixIndex[prefix] ?: return
        bucket.remove(key)
        if (bucket.isEmpty()) filePrefixIndex.remove(prefix)
    }

    @Synchronized
    fun findCachedForFile(filename: String, sizeBytes: Long): TmdbEntry? {
        val prefix = "${filename.lowercase(Locale.US)}:$sizeBytes:"
        val keys = filePrefixIndex[prefix] ?: return null
        var fallback: TmdbEntry? = null
        for (k in keys) {
            val entry = cache[k] ?: continue
            if (entry.matched) return entry
            if (fallback == null) fallback = entry
        }
        return fallback
    }

    @Synchronized
    fun removeEntry(key: String) {
        val removed = cache.remove(key) ?: return
        unindexKey(key)
        deleteArtworkIfUnused(removed.artworkFile)
        deleteArtworkIfUnused(removed.posterFile)
        deleteArtworkIfUnused(removed.logoFile)
        scheduleSaveDebounced()
    }

    @Synchronized
    fun removeEntriesForFile(filename: String, sizeBytes: Long) {
        val prefix = "${filename.lowercase(Locale.US)}:$sizeBytes:"
        val keys = filePrefixIndex.remove(prefix)?.toList().orEmpty()
        if (keys.isEmpty()) return
        val orphanFiles = mutableSetOf<String>()
        for (k in keys) {
            val removed = cache.remove(k) ?: continue
            if (removed.artworkFile.isNotEmpty()) orphanFiles.add(removed.artworkFile)
            if (removed.posterFile.isNotEmpty()) orphanFiles.add(removed.posterFile)
            if (removed.logoFile.isNotEmpty()) orphanFiles.add(removed.logoFile)
        }
        for (art in orphanFiles) {
            deleteArtworkIfUnused(art)
        }
        scheduleSaveDebounced()
    }

    private fun deleteArtworkIfUnused(filename: String) {
        if (filename.isEmpty()) return
        val stillUsed = cache.values.any { it.artworkFile == filename || it.posterFile == filename || it.logoFile == filename }
        if (!stillUsed) {
            try {
                File(artDir, filename).delete()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Resolves movie metadata from TMDB when not cached (or stale). Returns null if
     * TMDB is not configured or a transient network error occurred (never caches failures).
     */
    fun resolveAndCache(
        key: String,
        rawFilename: String,
        queryTitle: String,
        filenameYear: Int?,
        durationMs: Long,
        forceRetryUnmatched: Boolean,
        parentDirName: String = "",
        grandParentDirName: String = ""
    ): TmdbEntry? {
        if (!isConfigured()) return null

        val tvQuery = parseTvEpisodeQuery(rawFilename, parentDirName, grandParentDirName)
        val existing = getCached(key)
        val now = System.currentTimeMillis()
        if (existing != null) {
            if (existing.matched) {
                val artExists = existing.artworkFile.isEmpty() || File(artDir, existing.artworkFile).exists()
                val posterExists = existing.posterFile.isNotEmpty() && File(artDir, existing.posterFile).exists()
                val logoExists = existing.logoFile.isNotEmpty() && File(artDir, existing.logoFile).exists()
                if (artExists && posterExists) {
                    var current = existing
                    if (current.mediaType == "tv" && current.showName.isNotEmpty() && current.displayTitle.contains(" · S")) {
                        current = current.copy(displayTitle = current.showName)
                        putAndSave(key, current)
                    }
                    // Lightweight show-level backfill for cached TV entries so show heroes always show series info.
                    if (current.mediaType == "tv" && current.tmdbId > 0 && !current.showChecked) {
                        current = backfillShowInfo(key, current)
                    }
                    // Lightweight logo backfill for existing cached items (fetched once; misses stored).
                    if ((!current.logoChecked || (current.logoFile.isNotEmpty() && !logoExists)) && current.tmdbId > 0) {
                        current = backfillLogo(key, current)
                    }
                    return current
                }
                // Lightweight poster backfill for v3.0/v3.1 cached items (no re-search, keeps backdrop).
                if (artExists && !posterExists && existing.tmdbId > 0) {
                    var backfilled = backfillPoster(key, existing) ?: existing
                    if (backfilled.mediaType == "tv" && backfilled.tmdbId > 0 && !backfilled.showChecked) {
                        backfilled = backfillShowInfo(key, backfilled)
                    }
                    if (!backfilled.logoChecked && backfilled.tmdbId > 0) {
                        backfilled = backfillLogo(key, backfilled)
                    }
                    return backfilled
                }
            } else {
                // Retry automatically on matcher upgrades (e.g. apostrophe & multi-episode fixes in v3.9)
                // or when a TV episode was previously cached as a movie miss.
                val retryBecauseNowTv = tvQuery != null && existing.mediaType != "tv"
                val retryBecauseMatcherUpgrade = existing.matcherVersion < MATCHER_VERSION
                if (!forceRetryUnmatched && !retryBecauseNowTv && !retryBecauseMatcherUpgrade && (now - existing.checkedAtMs) < RETRY_UNMATCHED_AFTER_MS) {
                    return existing
                }
            }
        }

        if (tvQuery != null) {
            return resolveTvEpisodeAndCache(key, tvQuery, durationMs, existing, now)
        }

        val cleanQuery = queryTitle.trim()
        if (cleanQuery.length < 2 || CAMERA_NAME_REGEX.containsMatchIn(rawFilename.substringBeforeLast('.', rawFilename))) {
            val miss = TmdbEntry(false, 0, "", 0, 0, "", false, now)
            putAndSave(key, miss)
            return miss
        }

        val videoDurationMin = if (durationMs > 0L) (durationMs / 60_000.0).toInt() else 0

        // Step 1: Search TMDB (using optional year if filename happened to include one)
        val searchResults = searchMovies(cleanQuery, filenameYear)
            ?: return existing // Transient network error: do not overwrite cache

        var candidates = scoreCandidates(searchResults, cleanQuery, filenameYear)
        if (candidates.isEmpty() && filenameYear != null) {
            // Retry without year in case filename year was off by 1
            val retryResults = searchMovies(cleanQuery, null) ?: return existing
            candidates = scoreCandidates(retryResults, cleanQuery, filenameYear)
        }
        if (candidates.isEmpty()) {
            // Retry with normalized query (helps titles missing apostrophes like "A Bugs Life" -> "A Bug's Life")
            val altQuery = buildFallbackSearchQuery(cleanQuery)
            if (altQuery != null && !altQuery.equals(cleanQuery, ignoreCase = true)) {
                val altResults = searchMovies(altQuery, filenameYear) ?: searchMovies(altQuery, null)
                if (altResults != null) {
                    candidates = scoreCandidates(altResults, cleanQuery, filenameYear)
                }
            }
        }

        if (candidates.isEmpty()) {
            val miss = TmdbEntry(false, 0, "", 0, 0, "", false, now)
            putAndSave(key, miss)
            return miss
        }

        // Step 2: Disambiguate & verify against actual video runtime (critical without year!)
        val (winner, hadTransientFailure) = pickBestMatch(candidates, filenameYear, videoDurationMin, rawFilename)
        if (winner == null) {
            if (hadTransientFailure) {
                return existing // Do not cache transient /movie/{id} network failures
            }
            val miss = TmdbEntry(false, 0, "", 0, 0, "", false, now)
            putAndSave(key, miss)
            return miss
        }

        // Step 3: Download BOTH 16:9 backdrop (w1280) for background AND 2:3 portrait poster (w342) for shelf card
        val movieId = winner.candidate.id
        val (backdropFile, isBackdrop) = downloadMovieBackdrop(movieId, winner.backdropPath)
        val posterFile = downloadPosterFile("${movieId}_ps342.jpg", winner.posterPath)
        val (logoFile, logoChecked) = resolveAndDownloadLogo(movieId, isTv = false)
        val displayTitle = winner.title.trim()

        val entry = TmdbEntry(
            matched = true,
            tmdbId = movieId,
            displayTitle = displayTitle,
            year = winner.year,
            runtimeMinutes = winner.runtimeMinutes,
            artworkFile = backdropFile.ifEmpty { posterFile },
            isBackdrop = if (backdropFile.isNotEmpty()) isBackdrop else false,
            checkedAtMs = now,
            voteAverage = winner.voteAverage,
            voteCount = winner.voteCount,
            certification = winner.certification,
            genres = winner.genres,
            tagline = winner.tagline,
            overview = winner.overview,
            director = winner.director,
            cast = winner.cast,
            posterFile = posterFile,
            logoFile = logoFile,
            logoChecked = logoChecked
        )
        putAndSave(key, entry)
        return entry
    }

    /**
     * Extracts show title, optional premiere year, season, and episode from common
     * TV naming patterns (S01E02, 1x02, "Season 1 Episode 2"). Returns null for movies.
     */
    fun parseTvEpisodeQuery(
        rawFilename: String,
        parentDirName: String = "",
        grandParentDirName: String = ""
    ): TvEpisodeQuery? {
        val base = rawFilename.substringBeforeLast('.', rawFilename).trim()
        if (base.isEmpty()) return null

        val match = TV_SXXEXX_REGEX.find(base)
            ?: TV_SEASON_EP_REGEX.find(base)
            ?: TV_NXNN_REGEX.find(base)
            ?: return null

        val season = match.groupValues[1].toIntOrNull() ?: return null
        val episode = match.groupValues[2].toIntOrNull() ?: return null
        if (season !in 1..50 || episode !in 1..999) return null
        val rawEndEp = match.groupValues.getOrNull(3)?.toIntOrNull()
        val endEpisode = rawEndEp?.takeIf { it > episode && it <= episode + 4 && it <= 999 }

        var prefix = base.substring(0, match.range.first).trim()
        if (prefix.isEmpty()) {
            // Fall back to parent/grandparent folder name (e.g. Movies/Breaking Bad/Season 1/S01E01.mkv)
            prefix = inferShowFromFolders(parentDirName, grandParentDirName)
        }
        if (prefix.isEmpty()) return null

        prefix = prefix.replace(TV_BRACKETED_REGEX, " ")
        prefix = prefix.replace(TV_PAREN_YEAR_REGEX) { m ->
            val inner = m.groupValues[1].trim()
            if (TV_YEAR_TOKEN_REGEX.matches(inner)) " $inner " else " "
        }
        prefix = prefix
            .replace(Regex("""\s*[-–—]+\s*"""), " ")
            .replace('.', ' ')
            .replace('_', ' ')
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        if (prefix.isEmpty()) return null

        val tokens = prefix.split(' ').filter { it.isNotBlank() }
        if (tokens.isEmpty()) return null

        var year: Int? = null
        val titleTokens = if (tokens.size >= 2 && TV_YEAR_TOKEN_REGEX.matches(tokens.last())) {
            year = tokens.last().toIntOrNull()
            tokens.dropLast(1)
        } else {
            tokens
        }

        val showTitle = titleTokens.joinToString(" ").trimEnd(' ', '-', '–', '—', ':').trim()
        if (showTitle.length < 2) return null
        if (CAMERA_NAME_REGEX.containsMatchIn(showTitle)) return null

        val suffixRaw = if (match.range.last + 1 < base.length) {
            base.substring(match.range.last + 1)
        } else ""
        val episodeTitleHint = extractEpisodeTitleHint(suffixRaw)

        return TvEpisodeQuery(
            showTitle = showTitle,
            year = year,
            season = season,
            episode = episode,
            endEpisode = endEpisode,
            episodeTitleHint = episodeTitleHint
        )
    }

    private fun extractEpisodeTitleHint(suffixRaw: String): String {
        if (suffixRaw.isBlank()) return ""
        val s = suffixRaw
            .replace(TV_BRACKETED_REGEX, " ")
            .replace(TV_PAREN_YEAR_REGEX, " ")
            .replace(EP_MULTI_TAG_REGEX, " ")
            .replace(Regex("""^[\s._\-–—:]+"""), "")
            .replace(Regex("""[\s._]+"""), " ")
            .replace(Regex("""\s*[-–—]+\s*"""), " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        if (s.isEmpty()) return ""
        val kept = mutableListOf<String>()
        for (rawTok in s.split(' ')) {
            val tok = rawTok.trim(' ', '-', '–', '—', ':', ';', ',', '.')
            if (tok.isEmpty()) continue
            if (EP_RELEASE_TAG_REGEX.matches(tok)) break
            kept.add(tok)
        }
        val hint = kept.joinToString(" ").trim()
        if (hint.length < 3) return ""
        if (GENERIC_EPISODE_TITLE_REGEX.matches(hint)) return ""
        return hint
    }

    private fun inferShowFromFolders(parentDirName: String, grandParentDirName: String): String {
        val seasonFolderRegex = Regex("""^(season|series|s|staffel|saison)[\s._-]*\d+$""", RegexOption.IGNORE_CASE)
        val skipNames = setOf("movies", "tv", "tv shows", "shows", "series", "videos", "downloads", "media", "subs", "subtitles", "sdcard", "emulated", "storage", "0")
        val usbUuidRegex = Regex("""^[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}$""")
        for (candidate in listOf(parentDirName.trim(), grandParentDirName.trim())) {
            if (candidate.isEmpty()) continue
            if (candidate.lowercase(Locale.US) in skipNames) continue
            if (seasonFolderRegex.matches(candidate)) continue
            if (usbUuidRegex.matches(candidate)) continue
            return candidate
        }
        return ""
    }

    private fun fetchSeasonEpisodes(tvId: Int, season: Int): Pair<JSONArray?, Int> {
        val cacheKey = "${tvId}_s${season}"
        seasonEpisodesCache[cacheKey]?.let { return it to 200 }
        val url = "$API_BASE/tv/$tvId/season/$season?language=en-US"
        val (body, code) = httpGetStringWithCode(url)
        if (body == null) return null to code
        return try {
            val arr = JSONObject(body).optJSONArray("episodes") ?: JSONArray()
            seasonEpisodesCache[cacheKey] = arr
            arr to code
        } catch (_: Exception) {
            null to code
        }
    }

    private fun softenPossessive(norm: String): String {
        return norm.split(' ')
            .filter { it.isNotEmpty() }
            .joinToString(" ") { tok ->
                if (tok.length >= 4 && tok.endsWith("s") && !tok.endsWith("ss")) tok.dropLast(1) else tok
            }
    }

    private fun computeEpisodeTitleScore(rawHint: String, rawCandidate: String): Double {
        val h = normalizeForMatch(rawHint)
        val c = normalizeForMatch(rawCandidate)
        if (h.isEmpty() || c.isEmpty()) return 0.0
        if (h == c) return 1.0
        val hSoft = softenPossessive(h)
        val cSoft = softenPossessive(c)
        if (hSoft == cSoft) return 0.99
        val hCompact = hSoft.replace(" ", "")
        val cCompact = cSoft.replace(" ", "")
        if (hCompact.length >= 6 && hCompact == cCompact) return 0.97
        if (hSoft.length >= 6 && (cSoft.startsWith("$hSoft ") || hSoft.startsWith("$cSoft "))) return 0.90
        if (hSoft.length >= 6 && (cSoft.contains(hSoft) || hSoft.contains(cSoft))) return 0.86

        val hTokens = hSoft.split(' ').filter { it.isNotEmpty() && it !in setOf("the", "a", "an", "of", "and") }.toSet()
        val cTokens = cSoft.split(' ').filter { it.isNotEmpty() && it !in setOf("the", "a", "an", "of", "and") }.toSet()
        if (hTokens.isEmpty() || cTokens.isEmpty()) return 0.0
        val inter = hTokens.intersect(cTokens).size.toDouble()
        val union = hTokens.union(cTokens).size.toDouble()
        val overlap = inter / minOf(hTokens.size, cTokens.size).toDouble()
        val jaccard = inter / union
        return if (minOf(hTokens.size, cTokens.size) >= 2 && overlap >= 0.85) {
            maxOf(jaccard, 0.82)
        } else {
            jaccard
        }
    }

    private fun findEpisodeInSeasonArray(arr: JSONArray, epNum: Int): JSONObject? {
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (obj.optInt("episode_number", -1) == epNum) return obj
        }
        return null
    }

    private fun findBestEpisodeByTitle(
        arr: JSONArray,
        titleHint: String,
        videoDurationMin: Int
    ): Pair<JSONObject, Double>? {
        if (titleHint.isBlank()) return null
        var bestEp: JSONObject? = null
        var bestScore = 0.0
        var bestMetric = Double.NEGATIVE_INFINITY
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val name = obj.optString("name", "").trim()
            if (name.isEmpty() || name == "null") continue
            val tScore = computeEpisodeTitleScore(titleHint, name)
            if (tScore < 0.62) continue
            val rt = obj.optInt("runtime", 0)
            val rtPenalty = if (videoDurationMin > 0 && rt > 0) minOf(abs(rt - videoDurationMin), 40) * 0.004 else 0.0
            val metric = tScore - rtPenalty
            if (metric > bestMetric) {
                bestMetric = metric
                bestScore = tScore
                bestEp = obj
            }
        }
        return if (bestEp != null) bestEp to bestScore else null
    }

    private fun resolveTvEpisodeAndCache(
        key: String,
        tvQuery: TvEpisodeQuery,
        durationMs: Long,
        existing: TmdbEntry?,
        now: Long
    ): TmdbEntry? {
        val videoDurationMin = if (durationMs > 0L) (durationMs / 60_000.0).toInt() else 0

        val searchResults = searchTvShows(tvQuery.showTitle, tvQuery.year)
            ?: return existing
        var candidates = scoreTvCandidates(searchResults, tvQuery.showTitle, tvQuery.year)
        if (candidates.isEmpty() && tvQuery.year != null) {
            val retryResults = searchTvShows(tvQuery.showTitle, null) ?: return existing
            candidates = scoreTvCandidates(retryResults, tvQuery.showTitle, tvQuery.year)
        }
        if (candidates.isEmpty()) {
            val miss = TmdbEntry(false, 0, "", 0, 0, "", false, now, mediaType = "tv")
            putAndSave(key, miss)
            return miss
        }

        // Disambiguate shows with the same name (e.g., The Office UK vs US) and handle
        // mismatched TMDB vs TVDB/broadcast/production episode numbering (e.g. Phineas and Ferb S02E35).
        var bestCand: Candidate? = null
        var bestEp: JSONObject? = null
        var bestExtraEps: List<JSONObject> = emptyList()
        var bestExpectedRuntime = 0
        var bestSeasonNum = tvQuery.season
        var bestEpisodeNum = tvQuery.episode
        var bestEndEpisodeNum = 0
        var bestScore = Double.NEGATIVE_INFINITY

        var fallbackCand: Candidate? = null
        var fallbackEp: JSONObject? = null
        var fallbackExtraEps: List<JSONObject> = emptyList()
        var fallbackRuntime = 0
        var fallbackSeasonNum = tvQuery.season
        var fallbackEpisodeNum = tvQuery.episode
        var fallbackEndEpisodeNum = 0

        var showOnlyCand: Candidate? = null
        var hadTransientFailure = false
        var checkedAny = false

        val toCheck = candidates.take(4)
        val endEp = tvQuery.endEpisode
        val hasTitleHint = tvQuery.episodeTitleHint.isNotBlank()

        for (cand in toCheck) {
            if (showOnlyCand == null && cand.titleScore >= 0.94) {
                showOnlyCand = cand
            }

            // 1) Try exact SxxExx first
            var (epJson, status) = fetchEpisodeDetailsWithStatus(cand.id, tvQuery.season, tvQuery.episode)
            var matchedSeason = tvQuery.season
            var matchedEpisode = tvQuery.episode
            var titleScoreMatch = 0.0
            var usedTitleFallback = false
            var extraEps = mutableListOf<JSONObject>()

            if (epJson != null) {
                checkedAny = true
                if (hasTitleHint) {
                    val exactName = epJson.optString("name", "")
                    titleScoreMatch = computeEpisodeTitleScore(tvQuery.episodeTitleHint, exactName)
                }
            } else if (status != 404) {
                hadTransientFailure = true
            } else {
                checkedAny = true
            }

            val exactRt = epJson?.optInt("runtime", 0) ?: 0
            val exactRtSuspicious = epJson != null && videoDurationMin > 0 && exactRt > 0 &&
                abs(exactRt - videoDurationMin) > maxOf(12, (exactRt * 0.30).toInt())
            val needsSeasonTitleScan = hasTitleHint && (epJson == null || titleScoreMatch < 0.60 || exactRtSuspicious)

            // 2) If exact SxxExx missed, title disagreed, or runtime looked wrong,
            //    scan the full season (cached in memory) and then Season 0 (Specials) by episode title.
            if (needsSeasonTitleScan) {
                val (seasonArr, sCode) = fetchSeasonEpisodes(cand.id, tvQuery.season)
                if (seasonArr != null) {
                    checkedAny = true
                    val byTitle = findBestEpisodeByTitle(seasonArr, tvQuery.episodeTitleHint, videoDurationMin)
                    if (byTitle != null && byTitle.second >= 0.62 && (byTitle.second > titleScoreMatch + 0.08 || epJson == null)) {
                        val mappedEp = byTitle.first
                        epJson = mappedEp
                        matchedSeason = mappedEp.optInt("season_number", tvQuery.season).takeIf { it >= 0 } ?: tvQuery.season
                        matchedEpisode = mappedEp.optInt("episode_number", tvQuery.episode).takeIf { it > 0 } ?: tvQuery.episode
                        titleScoreMatch = byTitle.second
                        usedTitleFallback = true
                    }
                } else if (sCode != 404) {
                    hadTransientFailure = true
                }

                // Also check Specials (Season 0) for holiday/TV movies like Christmas Vacation
                if ((!usedTitleFallback && (epJson == null || titleScoreMatch < 0.62)) && cand.titleScore >= 0.88) {
                    val (specialsArr, spCode) = fetchSeasonEpisodes(cand.id, 0)
                    if (specialsArr != null) {
                        val spMatch = findBestEpisodeByTitle(specialsArr, tvQuery.episodeTitleHint, videoDurationMin)
                        if (spMatch != null && spMatch.second >= 0.70) {
                            val mappedSpecial = spMatch.first
                            epJson = mappedSpecial
                            matchedSeason = 0
                            matchedEpisode = mappedSpecial.optInt("episode_number", 0)
                            titleScoreMatch = spMatch.second
                            usedTitleFallback = true
                        }
                    } else if (spCode != 404) {
                        hadTransientFailure = true
                    }
                }
            }

            if (epJson == null) continue

            // Multi-episode ranges (only when not remapped by a single-special title match)
            var resolvedEndForCand = 0
            if (!usedTitleFallback && endEp != null && endEp > matchedEpisode) {
                val (seasonArr, _) = fetchSeasonEpisodes(cand.id, matchedSeason)
                for (epNum in (matchedEpisode + 1)..endEp) {
                    val extraJson = if (seasonArr != null) {
                        findEpisodeInSeasonArray(seasonArr, epNum)
                    } else {
                        fetchEpisodeDetailsWithStatus(cand.id, matchedSeason, epNum).first
                    }
                    if (extraJson != null) extraEps.add(extraJson)
                }
                if (extraEps.isNotEmpty()) resolvedEndForCand = endEp
            }

            val singleRt = epJson.optInt("runtime", 0)
            val combinedRt = if (extraEps.isNotEmpty()) {
                val sum = singleRt + extraEps.sumOf { it.optInt("runtime", 0) }
                if (sum > 0) sum else singleRt * (extraEps.size + 1)
            } else {
                singleRt
            }

            if (fallbackCand == null && cand.titleScore >= 0.92) {
                fallbackCand = cand
                fallbackEp = epJson
                fallbackExtraEps = extraEps
                fallbackRuntime = combinedRt
                fallbackSeasonNum = matchedSeason
                fallbackEpisodeNum = matchedEpisode
                fallbackEndEpisodeNum = resolvedEndForCand
            }

            val rtDiff = if (videoDurationMin > 0 && combinedRt > 0) abs(combinedRt - videoDurationMin) else 0
            if (videoDurationMin > 0 && combinedRt > 0 && titleScoreMatch < 0.80) {
                val maxAllowed = if (extraEps.isNotEmpty()) {
                    maxOf(12, (combinedRt * 0.35).toInt())
                } else {
                    maxOf(10, (combinedRt * 0.25).toInt())
                }
                val looksLikeDoubleSegment = extraEps.isEmpty() &&
                    cand.titleScore >= 0.94 &&
                    singleRt in 7..25 &&
                    abs(videoDurationMin - singleRt * 2) <= 6
                if (rtDiff > maxAllowed && !looksLikeDoubleSegment) continue
            }

            val score = (cand.titleScore + cand.yearScore) * 100.0 +
                titleScoreMatch * 45.0 -
                minOf(rtDiff, 35) * 1.6 +
                minOf(cand.popularity, 100.0) * 0.08
            if (score > bestScore) {
                bestScore = score
                bestCand = cand
                bestEp = epJson
                bestExtraEps = extraEps
                bestExpectedRuntime = combinedRt
                bestSeasonNum = matchedSeason
                bestEpisodeNum = matchedEpisode
                bestEndEpisodeNum = resolvedEndForCand
            }
        }

        // Last resort: high-confidence exact show title match where TMDB episode runtime is incomplete/different
        if (bestCand == null && fallbackCand != null && fallbackEp != null &&
            (candidates.size == 1 || fallbackCand.titleScore >= 0.96)
        ) {
            bestCand = fallbackCand
            bestEp = fallbackEp
            bestExtraEps = fallbackExtraEps
            bestExpectedRuntime = fallbackRuntime
            bestSeasonNum = fallbackSeasonNum
            bestEpisodeNum = fallbackEpisodeNum
            bestEndEpisodeNum = fallbackEndEpisodeNum
        }

        // Show-level fallback: if the show itself matches clearly (e.g. "Phineas and Ferb" >= 0.94)
        // and the file clearly contains SxxExx, group it inside the show card instead of stranding it in Other.
        if (bestCand == null && showOnlyCand != null) {
            val showDetails = fetchTvShowDetails(showOnlyCand.id)
            val showName = showDetails?.optString("name", showOnlyCand.title)
                ?.takeIf { it.isNotBlank() && it != "null" }
                ?.trim()
                ?: showOnlyCand.title
            val showBackdrop = showDetails?.optString("backdrop_path", showOnlyCand.backdropPath)
                ?.takeIf { it.isNotEmpty() && it != "null" } ?: showOnlyCand.backdropPath
            val showPoster = showDetails?.optString("poster_path", showOnlyCand.posterPath)
                ?.takeIf { it.isNotEmpty() && it != "null" } ?: showOnlyCand.posterPath
            val (backdropFile, isBackdrop) = downloadTvBackdrop(
                tvId = showOnlyCand.id,
                season = tvQuery.season,
                episode = tvQuery.episode,
                showBackdropPath = showBackdrop,
                episodeStillPath = ""
            )
            val posterFile = downloadPosterFile("tv_${showOnlyCand.id}_ps342.jpg", showPoster)
            val (logoFile, logoChecked) = resolveAndDownloadLogo(showOnlyCand.id, isTv = true)
            val showYear = showDetails?.optString("first_air_date", "")?.take(4)?.toIntOrNull() ?: showOnlyCand.year
            val showOverview = showDetails?.optString("overview", "")?.takeIf { it.isNotBlank() && it != "null" }?.trim() ?: ""
            val showVoteAvg = showDetails?.optDouble("vote_average", 0.0)?.takeIf { !it.isNaN() && it > 0.0 } ?: 0.0
            val showVoteCnt = showDetails?.optInt("vote_count", showOnlyCand.voteCount) ?: showOnlyCand.voteCount
            val showGenres = extractGenres(showDetails)
            val showTagline = showDetails?.optString("tagline", "")?.takeIf { it.isNotBlank() && it != "null" }?.trim() ?: ""
            val showCreator = extractCreators(showDetails)
            val showCast = extractCast(showDetails)
            val entry = TmdbEntry(
                matched = true,
                tmdbId = showOnlyCand.id,
                displayTitle = showName,
                year = showYear,
                runtimeMinutes = videoDurationMin,
                artworkFile = backdropFile.ifEmpty { posterFile },
                isBackdrop = if (backdropFile.isNotEmpty()) isBackdrop else false,
                checkedAtMs = now,
                voteAverage = showVoteAvg,
                voteCount = showVoteCnt,
                certification = extractTvCertification(showDetails?.optJSONObject("content_ratings")),
                genres = showGenres,
                tagline = showTagline,
                overview = showOverview,
                director = showCreator,
                cast = showCast,
                mediaType = "tv",
                showName = showName,
                seasonNumber = tvQuery.season,
                episodeNumber = tvQuery.episode,
                endEpisode = endEp ?: 0,
                episodeTitle = tvQuery.episodeTitleHint,
                posterFile = posterFile,
                logoFile = logoFile,
                logoChecked = logoChecked,
                showOverview = showOverview,
                showYear = showYear,
                showVoteAverage = showVoteAvg,
                showVoteCount = showVoteCnt,
                showChecked = (showDetails != null)
            )
            putAndSave(key, entry)
            return entry
        }

        if (bestCand == null || bestEp == null) {
            if (hadTransientFailure && !checkedAny) {
                return existing
            }
            val miss = TmdbEntry(false, 0, "", 0, 0, "", false, now, mediaType = "tv")
            putAndSave(key, miss)
            return miss
        }

        val showDetails = fetchTvShowDetails(bestCand.id)
        val showName = showDetails?.optString("name", bestCand.title)
            ?.takeIf { it.isNotBlank() && it != "null" }
            ?.trim()
            ?: bestCand.title
        val epTitles = mutableListOf<String>()
        val firstClean = cleanEpisodeTitle(
            bestSeasonNum,
            bestEpisodeNum,
            bestEp.optString("name", "").takeIf { it.isNotBlank() && it != "null" } ?: ""
        )
        if (firstClean.isNotEmpty()) epTitles.add(firstClean)
        for (extra in bestExtraEps) {
            val extraNum = extra.optInt("episode_number", 0)
            val cleanExtra = cleanEpisodeTitle(
                bestSeasonNum,
                extraNum,
                extra.optString("name", "").takeIf { it.isNotBlank() && it != "null" } ?: ""
            )
            if (cleanExtra.isNotEmpty() && !epTitles.contains(cleanExtra)) {
                epTitles.add(cleanExtra)
            }
        }
        val epTitle = epTitles.joinToString(" & ")

        val epAirYear = bestEp.optString("air_date", "").take(4).toIntOrNull()
        val showYear = showDetails?.optString("first_air_date", "")?.take(4)?.toIntOrNull()
        val year = epAirYear ?: showYear ?: bestCand.year

        val epRuntime = if (bestExpectedRuntime > 0) bestExpectedRuntime else bestEp.optInt("runtime", 0)
        val fallbackRt = if (epRuntime > 0) epRuntime else {
            val arr = showDetails?.optJSONArray("episode_run_time")
            if (arr != null && arr.length() > 0) arr.optInt(0, 0) else 0
        }

        val genresList = mutableListOf<String>()
        val genresArr = showDetails?.optJSONArray("genres")
        if (genresArr != null) {
            for (i in 0 until minOf(genresArr.length(), 3)) {
                val g = genresArr.optJSONObject(i)?.optString("name", "")?.trim() ?: ""
                if (g.isNotEmpty() && g != "null") genresList.add(g)
            }
        }

        val tagline = showDetails?.optString("tagline", "")
            ?.takeIf { it.isNotBlank() && it != "null" }?.trim() ?: ""
        val epOverview = bestEp.optString("overview", "")
            .takeIf { it.isNotBlank() && it != "null" }?.trim() ?: ""
        val showOverview = showDetails?.optString("overview", "")
            ?.takeIf { it.isNotBlank() && it != "null" }?.trim() ?: ""
        val overview = epOverview.ifEmpty { showOverview }

        val epVoteCount = bestEp.optInt("vote_count", 0)
        val epVoteAvg = bestEp.optDouble("vote_average", 0.0).takeIf { !it.isNaN() && it > 0.0 } ?: 0.0
        val showVoteAvg = showDetails?.optDouble("vote_average", 0.0)?.takeIf { !it.isNaN() && it > 0.0 } ?: 0.0
        val voteAvg = if (epVoteCount >= 5 && epVoteAvg > 0.0) epVoteAvg else showVoteAvg.ifZero { epVoteAvg }
        val voteCnt = maxOf(showDetails?.optInt("vote_count", bestCand.voteCount) ?: bestCand.voteCount, epVoteCount)

        val certification = extractTvCertification(showDetails?.optJSONObject("content_ratings"))

        val creatorsList = mutableListOf<String>()
        val createdBy = showDetails?.optJSONArray("created_by")
        if (createdBy != null) {
            for (i in 0 until minOf(createdBy.length(), 2)) {
                val name = createdBy.optJSONObject(i)?.optString("name", "")?.trim() ?: ""
                if (name.isNotEmpty() && name != "null") creatorsList.add(name)
            }
        }
        val creator = creatorsList.joinToString(", ")

        val castList = mutableListOf<String>()
        val castArr = showDetails?.optJSONObject("credits")?.optJSONArray("cast")
        if (castArr != null) {
            for (i in 0 until minOf(castArr.length(), 4)) {
                val name = castArr.optJSONObject(i)?.optString("name", "")?.trim() ?: ""
                if (name.isNotEmpty() && name != "null") castList.add(name)
            }
        }

        val showBackdrop = showDetails?.optString("backdrop_path", bestCand.backdropPath)
            ?.takeIf { it.isNotEmpty() && it != "null" } ?: bestCand.backdropPath
        val showPoster = showDetails?.optString("poster_path", bestCand.posterPath)
            ?.takeIf { it.isNotEmpty() && it != "null" } ?: bestCand.posterPath
        val epStill = bestEp.optString("still_path", "").takeIf { it.isNotEmpty() && it != "null" } ?: ""

        val (backdropFile, isBackdrop) = downloadTvBackdrop(
            tvId = bestCand.id,
            season = bestSeasonNum,
            episode = bestEpisodeNum,
            showBackdropPath = showBackdrop,
            episodeStillPath = epStill
        )
        val posterFile = downloadPosterFile("tv_${bestCand.id}_ps342.jpg", showPoster)
        val (logoFile, logoChecked) = resolveAndDownloadLogo(bestCand.id, isTv = true)

        val seriesYear = showYear ?: bestCand.year
        val seriesVoteCnt = showDetails?.optInt("vote_count", bestCand.voteCount) ?: bestCand.voteCount
        val entry = TmdbEntry(
            matched = true,
            tmdbId = bestCand.id,
            displayTitle = showName,
            year = year,
            runtimeMinutes = fallbackRt,
            artworkFile = backdropFile.ifEmpty { posterFile },
            isBackdrop = if (backdropFile.isNotEmpty()) isBackdrop else false,
            checkedAtMs = now,
            voteAverage = voteAvg,
            voteCount = voteCnt,
            certification = certification,
            genres = genresList.joinToString(", "),
            tagline = tagline,
            overview = overview,
            director = creator,
            cast = castList.joinToString(", "),
            mediaType = "tv",
            showName = showName,
            seasonNumber = bestSeasonNum,
            episodeNumber = bestEpisodeNum,
            endEpisode = bestEndEpisodeNum,
            episodeTitle = epTitle,
            posterFile = posterFile,
            logoFile = logoFile,
            logoChecked = logoChecked,
            showOverview = showOverview,
            showYear = seriesYear,
            showVoteAverage = showVoteAvg,
            showVoteCount = seriesVoteCnt,
            showChecked = (showDetails != null)
        )
        putAndSave(key, entry)
        return entry
    }

    private fun Double.ifZero(fallback: () -> Double): Double = if (this > 0.0) this else fallback()

    private fun searchTvShows(query: String, year: Int?): JSONArray? {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val yearParam = if (year != null && year in 1900..2035) "&first_air_date_year=$year" else ""
        val url = "$API_BASE/search/tv?query=$encoded&include_adult=false&language=en-US&page=1$yearParam"
        val body = httpGetString(url) ?: return null
        return try {
            JSONObject(body).optJSONArray("results") ?: JSONArray()
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchTvShowDetails(tvId: Int): JSONObject? {
        showDetailsCache[tvId]?.let { return it }
        val url = "$API_BASE/tv/$tvId?language=en-US&append_to_response=content_ratings,credits"
        val body = httpGetString(url) ?: return null
        return try {
            JSONObject(body).also { showDetailsCache[tvId] = it }
        } catch (_: Exception) {
            null
        }
    }

    private fun extractGenres(details: JSONObject?): String {
        val arr = details?.optJSONArray("genres") ?: return ""
        val out = mutableListOf<String>()
        for (i in 0 until minOf(arr.length(), 3)) {
            val g = arr.optJSONObject(i)?.optString("name", "")?.trim() ?: ""
            if (g.isNotEmpty() && g != "null") out.add(g)
        }
        return out.joinToString(", ")
    }

    private fun extractCreators(details: JSONObject?): String {
        val arr = details?.optJSONArray("created_by") ?: return ""
        val out = mutableListOf<String>()
        for (i in 0 until minOf(arr.length(), 2)) {
            val name = arr.optJSONObject(i)?.optString("name", "")?.trim() ?: ""
            if (name.isNotEmpty() && name != "null") out.add(name)
        }
        return out.joinToString(", ")
    }

    private fun extractCast(details: JSONObject?): String {
        val arr = details?.optJSONObject("credits")?.optJSONArray("cast") ?: return ""
        val out = mutableListOf<String>()
        for (i in 0 until minOf(arr.length(), 4)) {
            val name = arr.optJSONObject(i)?.optString("name", "")?.trim() ?: ""
            if (name.isNotEmpty() && name != "null") out.add(name)
        }
        return out.joinToString(", ")
    }

    private fun fetchEpisodeDetailsWithStatus(tvId: Int, season: Int, episode: Int): Pair<JSONObject?, Int> {
        val url = "$API_BASE/tv/$tvId/season/$season/episode/$episode?language=en-US"
        val (body, code) = httpGetStringWithCode(url)
        if (body == null) return null to code
        return try {
            JSONObject(body) to code
        } catch (_: Exception) {
            null to code
        }
    }

    private fun scoreTvCandidates(results: JSONArray, queryTitle: String, filenameYear: Int?): List<Candidate> {
        val normQuery = normalizeForMatch(queryTitle)
        if (normQuery.isEmpty()) return emptyList()
        val list = mutableListOf<Candidate>()

        val limit = minOf(results.length(), 10)
        for (i in 0 until limit) {
            val obj = results.optJSONObject(i) ?: continue
            val id = obj.optInt("id", 0)
            if (id <= 0) continue
            val title = obj.optString("name", "").trim()
            val origTitle = obj.optString("original_name", "").trim()
            if (title.isEmpty() && origTitle.isEmpty()) continue

            val titleScore = maxOf(
                computeTitleScore(normQuery, normalizeForMatch(title)),
                computeTitleScore(normQuery, normalizeForMatch(origTitle))
            )
            if (titleScore < 0.72) continue

            val firstAir = obj.optString("first_air_date", "")
            val year = firstAir.take(4).toIntOrNull() ?: 0
            val yearScore = if (filenameYear != null && year > 0) {
                when (abs(filenameYear - year)) {
                    0 -> 0.25
                    1 -> 0.14
                    else -> -0.45
                }
            } else {
                0.0
            }

            list.add(
                Candidate(
                    id = id,
                    title = title.ifEmpty { origTitle },
                    originalTitle = origTitle,
                    year = year,
                    popularity = obj.optDouble("popularity", 0.0),
                    voteCount = obj.optInt("vote_count", 0),
                    titleScore = titleScore,
                    yearScore = yearScore,
                    backdropPath = obj.optString("backdrop_path", "").takeIf { it != "null" } ?: "",
                    posterPath = obj.optString("poster_path", "").takeIf { it != "null" } ?: ""
                )
            )
        }

        return list.sortedWith(
            compareByDescending<Candidate> { it.titleScore + it.yearScore }
                .thenByDescending { it.popularity }
        ).take(5)
    }

    private fun extractTvCertification(contentRatings: JSONObject?): String {
        val results = contentRatings?.optJSONArray("results") ?: return ""
        var fallback = ""
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val iso = item.optString("iso_3166_1", "")
            val rating = item.optString("rating", "").trim()
            if (rating.isNotEmpty() && rating != "null") {
                if (iso == "US") return rating
                if (fallback.isEmpty()) fallback = rating
            }
        }
        return fallback
    }

    private fun downloadTvBackdrop(
        tvId: Int,
        season: Int,
        episode: Int,
        showBackdropPath: String,
        episodeStillPath: String
    ): Pair<String, Boolean> {
        val candidates = mutableListOf<Triple<String, String, Boolean>>()
        // Prefix with "tv_" so IDs can never collide with movies sharing the same TMDB integer ID.
        if (showBackdropPath.isNotEmpty()) {
            candidates.add(Triple("$IMG_BACKDROP_BASE$showBackdropPath", "tv_${tvId}_bd1280.jpg", true))
        }
        if (episodeStillPath.isNotEmpty()) {
            candidates.add(Triple("$IMG_STILL_BASE$episodeStillPath", "tv_${tvId}_s${season}e${episode}_st.jpg", true))
        }
        return downloadFirstValidArtwork(candidates)
    }

    private fun downloadMovieBackdrop(movieId: Int, backdropPath: String): Pair<String, Boolean> {
        if (backdropPath.isEmpty()) return "" to false
        return downloadFirstValidArtwork(
            listOf(Triple("$IMG_BACKDROP_BASE$backdropPath", "${movieId}_bd1280.jpg", true))
        )
    }

    private fun downloadPosterFile(filename: String, posterPath: String): String {
        if (posterPath.isEmpty()) return ""
        val (saved, _) = downloadFirstValidArtwork(
            listOf(Triple("$IMG_POSTER_BASE$posterPath", filename, false))
        )
        return saved
    }

    private fun backfillPoster(key: String, existing: TmdbEntry): TmdbEntry? {
        val isTv = existing.mediaType == "tv"
        val details = if (isTv) fetchTvShowDetails(existing.tmdbId) else fetchMovieDetails(existing.tmdbId)
        val posterPath = details?.optString("poster_path", "")?.takeIf { it.isNotEmpty() && it != "null" } ?: ""
        if (posterPath.isEmpty()) return null
        val filename = if (isTv) "tv_${existing.tmdbId}_ps342.jpg" else "${existing.tmdbId}_ps342.jpg"
        val saved = downloadPosterFile(filename, posterPath)
        if (saved.isEmpty()) return null
        val updated = existing.copy(
            posterFile = saved,
            displayTitle = if (isTv && existing.showName.isNotEmpty()) existing.showName else existing.displayTitle
        )
        putAndSave(key, updated)
        return updated
    }

    private fun backfillShowInfo(key: String, existing: TmdbEntry): TmdbEntry {
        if (existing.mediaType != "tv" || existing.tmdbId <= 0 || existing.showChecked) return existing
        val showDetails = fetchTvShowDetails(existing.tmdbId) ?: return existing
        val sYear = showDetails.optString("first_air_date", "").take(4).toIntOrNull() ?: 0
        val sOverview = showDetails.optString("overview", "")
            .takeIf { it.isNotBlank() && it != "null" }?.trim() ?: ""
        val sVoteAvg = showDetails.optDouble("vote_average", 0.0)
            .takeIf { !it.isNaN() && it > 0.0 } ?: 0.0
        val sVoteCnt = showDetails.optInt("vote_count", 0)
        val sTagline = showDetails.optString("tagline", "")
            .takeIf { it.isNotBlank() && it != "null" }?.trim() ?: ""
        val sGenres = extractGenres(showDetails)
        val sCreator = extractCreators(showDetails)
        val sCast = extractCast(showDetails)
        val sCert = extractTvCertification(showDetails.optJSONObject("content_ratings"))
        return applyShowInfoToSeries(
            targetKey = key,
            tvId = existing.tmdbId,
            showYear = sYear,
            showOverview = sOverview,
            showVoteAvg = sVoteAvg,
            showVoteCnt = sVoteCnt,
            tagline = sTagline,
            genres = sGenres,
            director = sCreator,
            cast = sCast,
            certification = sCert
        ) ?: existing
    }

    @Synchronized
    private fun applyShowInfoToSeries(
        targetKey: String,
        tvId: Int,
        showYear: Int,
        showOverview: String,
        showVoteAvg: Double,
        showVoteCnt: Int,
        tagline: String,
        genres: String,
        director: String,
        cast: String,
        certification: String
    ): TmdbEntry? {
        var changed = false
        for (k in cache.keys.toList()) {
            val e = cache[k] ?: continue
            if (e.matched && e.mediaType == "tv" && e.tmdbId == tvId) {
                val updated = e.copy(
                    showYear = showYear,
                    showOverview = showOverview,
                    showVoteAverage = showVoteAvg,
                    showVoteCount = showVoteCnt,
                    showChecked = true,
                    tagline = e.tagline.ifEmpty { tagline },
                    genres = e.genres.ifEmpty { genres },
                    director = e.director.ifEmpty { director },
                    cast = e.cast.ifEmpty { cast },
                    certification = e.certification.ifEmpty { certification }
                )
                if (updated != e) {
                    cache[k] = updated
                    changed = true
                }
            }
        }
        if (changed) {
            scheduleSaveDebounced()
        }
        return cache[targetKey]
    }

    private fun backfillLogo(key: String, existing: TmdbEntry): TmdbEntry {
        val isTv = existing.mediaType == "tv"
        val (logoFile, checked) = resolveAndDownloadLogo(existing.tmdbId, isTv)
        if (!checked) return existing
        if (existing.logoChecked && existing.logoFile == logoFile) return existing
        val updated = existing.copy(
            logoFile = logoFile,
            logoChecked = true
        )
        putAndSave(key, updated)
        return updated
    }

    /**
     * Fetches the best transparent raster title logo from TMDB (Netflix-style hero wordmark).
     * Returns Pair(savedFilename, checkedSuccessfully). Transient network errors return
     * Pair("", false) so they retry next session; confirmed misses and overly dark logos
     * return Pair("", true) so the Hero falls back cleanly to crisp title typography.
     */
    private fun resolveAndDownloadLogo(tmdbId: Int, isTv: Boolean): Pair<String, Boolean> {
        if (tmdbId <= 0) return "" to true
        val filename = if (isTv) "logo_tv_${tmdbId}.png" else "logo_movie_${tmdbId}.png"
        val target = File(artDir, filename)
        if (target.exists() && target.isFile && target.length() > 256L) {
            return filename to true
        }

        val endpoint = if (isTv) "tv" else "movie"
        val url = "$API_BASE/$endpoint/$tmdbId/images?include_image_language=en,null"
        val (body, code) = httpGetStringWithCode(url)
        if (body == null) {
            return if (code == 404) "" to true else "" to false
        }
        val logos = try {
            JSONObject(body).optJSONArray("logos") ?: JSONArray()
        } catch (_: Exception) {
            return "" to false
        }
        if (logos.length() == 0) return "" to true

        data class LogoCandidate(val path: String, val score: Double)
        val ranked = mutableListOf<LogoCandidate>()
        for (i in 0 until logos.length()) {
            val obj = logos.optJSONObject(i) ?: continue
            val fp = obj.optString("file_path", "").trim()
            if (fp.isEmpty() || fp == "null") continue
            val lower = fp.lowercase(Locale.US)
            // Skip vector SVGs (Android BitmapFactory cannot decode SVG).
            if (lower.endsWith(".svg")) continue
            if (!lower.endsWith(".png") && !lower.endsWith(".webp") && !lower.endsWith(".jpg") && !lower.endsWith(".jpeg")) {
                continue
            }
            val iso = obj.optString("iso_639_1", "").lowercase(Locale.US)
            val width = obj.optInt("width", 0)
            val height = obj.optInt("height", 0)
            if (width < 120 || height < 24) continue
            val aspect = if (height > 0) width.toFloat() / height.toFloat() else 0f
            // Prefer wide horizontal wordmarks over square icons or tiny strips.
            if (aspect < 1.15f || aspect > 8.5f) continue
            val voteAvg = obj.optDouble("vote_average", 0.0).takeIf { !it.isNaN() } ?: 0.0
            val voteCount = obj.optInt("vote_count", 0)
            var score = when (iso) {
                "en" -> 100.0
                "null", "" -> 60.0
                else -> 20.0
            }
            if (lower.endsWith(".png")) score += 18.0
            else if (lower.endsWith(".webp")) score += 12.0
            if (aspect in 1.6f..5.5f) score += 12.0
            score += (voteAvg * 4.0) + minOf(voteCount, 12) * 1.5
            ranked.add(LogoCandidate(fp, score))
        }
        if (ranked.isEmpty()) return "" to true

        ranked.sortByDescending { it.score }
        var hadNetworkFailure = false
        for (cand in ranked.take(4)) {
            val bytes = httpGetBytes("$IMG_LOGO_BASE${cand.path}")
            if (bytes == null || bytes.size < 256) {
                hadNetworkFailure = true
                continue
            }
            // Reject logos whose opaque pixels are too dark to read over dark hero scrims.
            val checkBmp = try {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } catch (_: Throwable) {
                null
            } ?: continue
            val readable = isLogoReadableOnDark(checkBmp)
            val hasAlpha = checkBmp.hasAlpha()
            try {
                checkBmp.recycle()
            } catch (_: Exception) {
            }
            if (!readable || !hasAlpha) {
                continue
            }
            return try {
                val tmp = File(artDir, "$filename.tmp")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
                filename to true
            } catch (_: Exception) {
                "" to false
            }
        }
        return if (hadNetworkFailure) "" to false else "" to true
    }

    private fun isLogoReadableOnDark(bmp: Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return false
        val stepX = maxOf(1, w / 48)
        val stepY = maxOf(1, h / 24)
        var opaqueCount = 0
        var lumSum = 0.0
        var brightCount = 0
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val px = bmp.getPixel(x, y)
                val a = (px ushr 24) and 0xFF
                if (a >= 100) {
                    val r = (px ushr 16) and 0xFF
                    val g = (px ushr 8) and 0xFF
                    val b = px and 0xFF
                    val lum = 0.2126 * r + 0.7152 * g + 0.0722 * b
                    opaqueCount++
                    lumSum += lum
                    if (lum >= 120.0) brightCount++
                }
                x += stepX
            }
            y += stepY
        }
        if (opaqueCount < 8) return false
        val meanLum = lumSum / opaqueCount
        val brightRatio = brightCount.toDouble() / opaqueCount
        return meanLum >= 62.0 || brightRatio >= 0.28
    }

    private fun searchMovies(query: String, year: Int?): JSONArray? {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val yearParam = if (year != null && year in 1900..2035) "&year=$year" else ""
        val url = "$API_BASE/search/movie?query=$encoded&include_adult=false&language=en-US&page=1$yearParam"
        val body = httpGetString(url) ?: return null
        return try {
            JSONObject(body).optJSONArray("results") ?: JSONArray()
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchMovieDetails(movieId: Int): JSONObject? {
        val url = "$API_BASE/movie/$movieId?language=en-US&append_to_response=release_dates,credits"
        val body = httpGetString(url) ?: return null
        return try {
            JSONObject(body)
        } catch (_: Exception) {
            null
        }
    }

    private fun scoreCandidates(results: JSONArray, queryTitle: String, filenameYear: Int?): List<Candidate> {
        val normQuery = normalizeForMatch(queryTitle)
        if (normQuery.isEmpty()) return emptyList()
        val list = mutableListOf<Candidate>()

        val limit = minOf(results.length(), 10)
        for (i in 0 until limit) {
            val obj = results.optJSONObject(i) ?: continue
            val id = obj.optInt("id", 0)
            if (id <= 0) continue
            val title = obj.optString("title", "").trim()
            val origTitle = obj.optString("original_title", "").trim()
            if (title.isEmpty() && origTitle.isEmpty()) continue

            val titleScore = maxOf(
                computeTitleScore(normQuery, normalizeForMatch(title)),
                computeTitleScore(normQuery, normalizeForMatch(origTitle))
            )
            if (titleScore < 0.72) continue

            val releaseDate = obj.optString("release_date", "")
            val year = releaseDate.take(4).toIntOrNull() ?: 0
            val yearScore = if (filenameYear != null && year > 0) {
                when (abs(filenameYear - year)) {
                    0 -> 0.25
                    1 -> 0.14
                    else -> -0.45
                }
            } else {
                0.0
            }

            list.add(
                Candidate(
                    id = id,
                    title = title.ifEmpty { origTitle },
                    originalTitle = origTitle,
                    year = year,
                    popularity = obj.optDouble("popularity", 0.0),
                    voteCount = obj.optInt("vote_count", 0),
                    titleScore = titleScore,
                    yearScore = yearScore,
                    backdropPath = obj.optString("backdrop_path", "").takeIf { it != "null" } ?: "",
                    posterPath = obj.optString("poster_path", "").takeIf { it != "null" } ?: ""
                )
            )
        }

        return list.sortedWith(
            compareByDescending<Candidate> { it.titleScore + it.yearScore }
                .thenByDescending { it.popularity }
        ).take(5)
    }

    private fun pickBestMatch(
        candidates: List<Candidate>,
        filenameYear: Int?,
        videoDurationMin: Int,
        rawFilename: String = ""
    ): Pair<DetailedCandidate?, Boolean> {
        val isExtendedOrSpecial = EXTENDED_CUT_REGEX.containsMatchIn(rawFilename)
        // Short clips (< 35 min) are almost never theatrical movies unless year + title match closely.
        if (videoDurationMin in 1 until MIN_FEATURE_DURATION_MIN) {
            if (filenameYear == null) return null to false
            val top = candidates.firstOrNull {
                it.titleScore >= 0.94 && it.year > 0 && abs(it.year - filenameYear) <= 1
            } ?: return null to false
            val details = fetchMovieDetails(top.id) ?: return null to true
            val rt = details.optInt("runtime", 0)
            if (rt <= 0 || abs(rt - videoDurationMin) > 4) return null to false
            return buildDetailedCandidate(top, details, rt, abs(rt - videoDurationMin)) to false
        }

        // Main path: verify runtime for every top candidate so no-year titles & remakes resolve cleanly.
        if (videoDurationMin >= MIN_FEATURE_DURATION_MIN) {
            val verified = mutableListOf<DetailedCandidate>()
            var fetchedAny = false
            var hadFailure = false
            for (cand in candidates) {
                val details = fetchMovieDetails(cand.id)
                if (details == null) {
                    hadFailure = true
                    continue
                }
                fetchedAny = true
                val rt = details.optInt("runtime", 0)
                if (rt <= 0) continue
                val diff = abs(rt - videoDurationMin)
                val yearClose = filenameYear != null && cand.year > 0 && abs(cand.year - filenameYear) <= 1
                val baseTolerance = when {
                    isExtendedOrSpecial && videoDurationMin > rt -> maxOf(25, (rt * 0.32).toInt(), 55)
                    yearClose && cand.titleScore >= 0.94 -> maxOf(18, (rt * 0.25).toInt())
                    cand.titleScore >= 0.96 -> maxOf(12, (rt * 0.14).toInt())
                    else -> maxOf(8, (rt * 0.08).toInt())
                }
                if (diff <= baseTolerance) {
                    verified.add(buildDetailedCandidate(cand, details, rt, diff))
                }
            }
            if (verified.isEmpty()) return null to (hadFailure && !fetchedAny)
            return verified.maxByOrNull { dc ->
                (dc.candidate.titleScore + dc.candidate.yearScore) * 100.0 -
                    dc.runtimeDiff * 4.0 +
                    minOf(dc.candidate.popularity, 100.0) * 0.06
            } to false
        }

        // Fallback when container duration couldn't be read at all: require very high title confidence.
        val exact = candidates.filter { it.titleScore >= 0.94 }
        val chosen = when {
            filenameYear != null -> exact.firstOrNull { it.year > 0 && abs(it.year - filenameYear) <= 1 }
            exact.size == 1 && exact[0].voteCount >= 30 -> exact[0]
            exact.size > 1 -> {
                val byPop = exact.sortedByDescending { it.popularity }
                if (byPop[0].voteCount >= 100 && byPop[0].popularity > byPop[1].popularity * 2.5) byPop[0] else null
            }
            else -> null
        } ?: return null to false

        val details = fetchMovieDetails(chosen.id)
        if (details != null) {
            val rt = details.optInt("runtime", 0)
            return buildDetailedCandidate(chosen, details, rt, 0) to false
        }
        return DetailedCandidate(
            candidate = chosen,
            title = chosen.title,
            year = chosen.year,
            runtimeMinutes = 0,
            backdropPath = chosen.backdropPath,
            posterPath = chosen.posterPath,
            runtimeDiff = 0
        ) to false
    }

    private fun buildDetailedCandidate(
        cand: Candidate,
        details: JSONObject,
        runtimeMinutes: Int,
        runtimeDiff: Int
    ): DetailedCandidate {
        val genresList = mutableListOf<String>()
        val genresArr = details.optJSONArray("genres")
        if (genresArr != null) {
            for (i in 0 until minOf(genresArr.length(), 3)) {
                val name = genresArr.optJSONObject(i)?.optString("name", "")?.trim() ?: ""
                if (name.isNotEmpty() && name != "null") {
                    genresList.add(name)
                }
            }
        }

        val tagline = details.optString("tagline", "").takeIf { it.isNotBlank() && it != "null" }?.trim() ?: ""
        val overview = details.optString("overview", "").takeIf { it.isNotBlank() && it != "null" }?.trim() ?: ""
        val voteAvg = details.optDouble("vote_average", 0.0).takeIf { !it.isNaN() && it > 0.0 } ?: 0.0
        val voteCnt = details.optInt("vote_count", cand.voteCount).coerceAtLeast(0)

        val certification = extractCertification(details.optJSONObject("release_dates"))

        var director = ""
        val castList = mutableListOf<String>()
        val credits = details.optJSONObject("credits")
        if (credits != null) {
            val crewArr = credits.optJSONArray("crew")
            if (crewArr != null) {
                for (i in 0 until crewArr.length()) {
                    val member = crewArr.optJSONObject(i) ?: continue
                    if (member.optString("job", "") == "Director") {
                        val name = member.optString("name", "").trim()
                        if (name.isNotEmpty() && name != "null") {
                            director = name
                            break
                        }
                    }
                }
            }
            val castArr = credits.optJSONArray("cast")
            if (castArr != null) {
                for (i in 0 until minOf(castArr.length(), 4)) {
                    val name = castArr.optJSONObject(i)?.optString("name", "")?.trim() ?: ""
                    if (name.isNotEmpty() && name != "null") {
                        castList.add(name)
                    }
                }
            }
        }

        return DetailedCandidate(
            candidate = cand,
            title = details.optString("title", cand.title).takeIf { it.isNotEmpty() && it != "null" } ?: cand.title,
            year = details.optString("release_date", "").take(4).toIntOrNull() ?: cand.year,
            runtimeMinutes = runtimeMinutes,
            backdropPath = details.optString("backdrop_path", cand.backdropPath).takeIf { it.isNotEmpty() && it != "null" } ?: cand.backdropPath,
            posterPath = details.optString("poster_path", cand.posterPath).takeIf { it.isNotEmpty() && it != "null" } ?: cand.posterPath,
            runtimeDiff = runtimeDiff,
            voteAverage = voteAvg,
            voteCount = voteCnt,
            certification = certification,
            genres = genresList.joinToString(", "),
            tagline = tagline,
            overview = overview,
            director = director,
            cast = castList.joinToString(", ")
        )
    }

    private fun extractCertification(releaseDates: JSONObject?): String {
        val results = releaseDates?.optJSONArray("results") ?: return ""
        var fallback = ""
        for (i in 0 until results.length()) {
            val country = results.optJSONObject(i) ?: continue
            val iso = country.optString("iso_3166_1", "")
            val dates = country.optJSONArray("release_dates") ?: continue
            var found = ""
            for (j in 0 until dates.length()) {
                val entry = dates.optJSONObject(j) ?: continue
                val cert = entry.optString("certification", "").trim()
                if (cert.isNotEmpty() && cert != "null") {
                    val releaseType = entry.optInt("type", 0)
                    // Prefer theatrical (3) / digital (4) rating entries
                    if (releaseType == 3 || releaseType == 4) {
                        found = cert
                        break
                    } else if (found.isEmpty()) {
                        found = cert
                    }
                }
            }
            if (iso == "US" && found.isNotEmpty()) return found
            if (fallback.isEmpty() && found.isNotEmpty()) fallback = found
        }
        return fallback
    }

    private fun downloadFirstValidArtwork(candidates: List<Triple<String, String, Boolean>>): Pair<String, Boolean> {
        for ((url, filename, isBackdrop) in candidates) {
            val target = File(artDir, filename)
            if (target.exists() && target.length() > 0L) return filename to isBackdrop

            val bytes = httpGetBytes(url) ?: continue
            if (bytes.size < 512) continue
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) continue

            val saved = try {
                val tmp = File(artDir, "$filename.tmp")
                tmp.writeBytes(bytes)
                if (target.exists()) target.delete()
                if (tmp.renameTo(target)) true else {
                    tmp.delete()
                    false
                }
            } catch (_: Exception) {
                false
            }
            if (saved) return filename to isBackdrop
        }
        return "" to false
    }

    private fun computeTitleScore(normQuery: String, normCandidate: String): Double {
        if (normQuery.isEmpty() || normCandidate.isEmpty()) return 0.0
        if (normQuery == normCandidate) return 1.0

        val qStripped = normQuery.replace(LEADING_ARTICLE_REGEX, "").trim()
        val cStripped = normCandidate.replace(LEADING_ARTICLE_REGEX, "").trim()
        if (qStripped.isNotEmpty() && qStripped == cStripped) return 0.95

        // Space-collapsed comparison handles "SpiderMan" <-> "Spider-Man", "Wall E" <-> "WALL·E", "Bug s" <-> "Bugs"
        val qCompact = qStripped.replace(" ", "")
        val cCompact = cStripped.replace(" ", "")
        if (qCompact.length >= 3 && qCompact == cCompact) return 0.96

        val qTokens = qStripped.split(' ').filter { it.isNotEmpty() }.toSet()
        val cTokens = cStripped.split(' ').filter { it.isNotEmpty() }.toSet()
        if (qTokens.isEmpty() || cTokens.isEmpty()) return 0.0

        val intersection = qTokens.intersect(cTokens).size.toDouble()
        val union = qTokens.union(cTokens).size.toDouble()
        val jaccard = intersection / union

        // Boost when all query words appear in a subtitle-style candidate title
        if (qTokens.size >= 2 && intersection == qTokens.size.toDouble() && cTokens.size <= qTokens.size + 3) {
            return maxOf(jaccard, 0.82)
        }
        // Prefix match handles dropped subtitles ("Borat", "Birds of Prey", "Dr. Strangelove")
        if (qStripped.length >= 4 && cStripped.startsWith("$qStripped ")) {
            val qWordCount = qStripped.split(' ').size
            if (qWordCount >= 2 || qStripped.length >= 5) {
                return maxOf(jaccard, 0.86)
            }
        }
        if (cStripped.length >= 5 && qStripped.startsWith("$cStripped ") && cTokens.size >= 2) {
            return maxOf(jaccard, 0.80)
        }
        return jaccard
    }

    private fun buildFallbackSearchQuery(query: String): String? {
        val cleaned = query.replace(APOSTROPHE_REGEX, "").replace(Regex("""[._]+"""), " ").replace(MULTI_SPACE_REGEX, " ").trim()
        val tokens = cleaned.split(' ').filter { it.isNotBlank() }
        // If a query ends with possessive-looking plural (e.g. "Bugs"), drop trailing 's' in a gentle retry.
        val softened = tokens.map { tok ->
            if (tok.length >= 4 && tok.endsWith("s", ignoreCase = true) && !tok.endsWith("ss", ignoreCase = true)) {
                tok.dropLast(1)
            } else {
                tok
            }
        }.joinToString(" ")
        return when {
            cleaned.isNotEmpty() && !cleaned.equals(query, ignoreCase = true) -> cleaned
            softened.isNotEmpty() && !softened.equals(query, ignoreCase = true) -> softened
            else -> null
        }
    }

    private fun normalizeForMatch(raw: String): String {
        if (raw.isBlank()) return ""
        val nfd = Normalizer.normalize(raw, Normalizer.Form.NFD)
        val cleaned = nfd
            .replace(DIACRITICS_REGEX, "")
            .lowercase(Locale.US)
            // Strip apostrophes BEFORE punctuation normalization so "A Bug's Life" == "A Bugs Life"
            .replace(APOSTROPHE_REGEX, "")
            .replace("&", " and ")
            .replace(NON_ALNUM_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        if (cleaned.isEmpty()) return ""

        // Normalize sequel numerals (II/Two -> 2, III/Three -> 3, etc.) without touching "I, Robot".
        val tokens = cleaned.split(' ')
        val normalized = ArrayList<String>(tokens.size)
        for (idx in tokens.indices) {
            val tok = tokens[idx]
            val prev = if (idx > 0) tokens[idx - 1] else ""
            val mapped = when {
                UNCONDITIONAL_NUMERAL_MAP.containsKey(tok) -> UNCONDITIONAL_NUMERAL_MAP[tok]!!
                (tok == "i" || tok == "one") && prev in SEQUEL_PREFIX_TOKENS -> "1"
                (tok == "v" || tok == "x") && prev in SEQUEL_PREFIX_TOKENS -> if (tok == "v") "5" else "10"
                else -> tok
            }
            normalized.add(mapped)
        }
        return normalized.joinToString(" ")
    }

    private fun httpGetString(urlString: String): String? = httpGetStringWithCode(urlString).first

    private fun httpGetStringWithCode(urlString: String): Pair<String?, Int> {
        val conn = openTmdbConnection(urlString) ?: return null to -1
        return try {
            val code = conn.responseCode
            if (code !in 200..299) return null to code
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() } to code
        } catch (_: Exception) {
            null to -1
        } finally {
            conn.disconnect()
        }
    }

    private fun httpGetBytes(urlString: String): ByteArray? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "GET"
                instanceFollowRedirects = true
            }
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var read: Int
                while (input.read(buf).also { read = it } != -1) {
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun openTmdbConnection(urlString: String): HttpURLConnection? {
        val token = BuildConfig.TMDB_API_KEY.trim()
        if (token.isEmpty()) return null
        val isBearer = token.startsWith("eyJ") || token.length > 64
        val finalUrl = if (isBearer) {
            urlString
        } else {
            val sep = if (urlString.contains("?")) "&" else "?"
            "$urlString${sep}api_key=${URLEncoder.encode(token, "UTF-8")}"
        }
        return try {
            (URL(finalUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("Accept", "application/json")
                if (isBearer) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun decodeSampledFile(
        file: File,
        targetW: Int,
        targetH: Int,
        config: Bitmap.Config
    ): Bitmap? {
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, opts)
            var sample = 1
            while (opts.outWidth / (sample * 2) >= targetW && opts.outHeight / (sample * 2) >= targetH) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = config
            }
            BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    private fun putAndSave(key: String, entry: TmdbEntry) {
        cache[key] = entry
        indexKey(key)
        scheduleSaveDebounced()
    }

    private fun scheduleSaveDebounced() {
        dirty = true
        synchronized(saveLock) {
            pendingSaveFuture?.cancel(false)
            if (saveExecutor.isShutdown) return
            pendingSaveFuture = try {
                saveExecutor.schedule({ writeSnapshotIfDirty() }, 350L, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                null
            }
        }
    }

    fun flushPendingSave() {
        synchronized(saveLock) {
            pendingSaveFuture?.cancel(false)
            pendingSaveFuture = null
        }
        if (dirty) {
            writeSnapshotIfDirty()
        }
    }

    fun shutdown() {
        flushPendingSave()
        try {
            saveExecutor.shutdown()
        } catch (_: Exception) {
        }
    }

    @Synchronized
    private fun snapshotCacheJson(): String {
        val root = JSONObject()
        for ((k, v) in cache) {
            root.put(
                k,
                JSONObject().apply {
                    put("matched", v.matched)
                    put("tmdbId", v.tmdbId)
                    put("displayTitle", v.displayTitle)
                    put("year", v.year)
                    put("runtimeMinutes", v.runtimeMinutes)
                    put("artworkFile", v.artworkFile)
                    put("isBackdrop", v.isBackdrop)
                    put("checkedAtMs", v.checkedAtMs)
                    put("voteAverage", v.voteAverage)
                    put("voteCount", v.voteCount)
                    put("certification", v.certification)
                    put("genres", v.genres)
                    put("tagline", v.tagline)
                    put("overview", v.overview)
                    put("director", v.director)
                    put("cast", v.cast)
                    put("mediaType", v.mediaType)
                    put("showName", v.showName)
                    put("seasonNumber", v.seasonNumber)
                    put("episodeNumber", v.episodeNumber)
                    put("endEpisode", v.endEpisode)
                    put("episodeTitle", v.episodeTitle)
                    put("posterFile", v.posterFile)
                    put("logoFile", v.logoFile)
                    put("logoChecked", v.logoChecked)
                    put("matcherVersion", v.matcherVersion)
                    put("showOverview", v.showOverview)
                    put("showYear", v.showYear)
                    put("showVoteAverage", v.showVoteAverage)
                    put("showVoteCount", v.showVoteCount)
                    put("showChecked", v.showChecked)
                }
            )
        }
        return root.toString()
    }

    private fun writeSnapshotIfDirty() {
        if (!dirty) return
        dirty = false
        val payload = snapshotCacheJson()
        savePayloadToDisk(payload)
    }

    private fun loadFromDisk() {
        if (!cacheFile.exists()) return
        try {
            val root = JSONObject(cacheFile.readText(Charsets.UTF_8))
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val obj = root.optJSONObject(k) ?: continue
                val loadedEntry = TmdbEntry(
                    matched = obj.optBoolean("matched", false),
                    tmdbId = obj.optInt("tmdbId", 0),
                    displayTitle = obj.optString("displayTitle", ""),
                    year = obj.optInt("year", 0),
                    runtimeMinutes = obj.optInt("runtimeMinutes", 0),
                    artworkFile = obj.optString("artworkFile", ""),
                    isBackdrop = obj.optBoolean("isBackdrop", obj.optString("artworkFile", "").contains("_bd")),
                    checkedAtMs = obj.optLong("checkedAtMs", 0L),
                    voteAverage = obj.optDouble("voteAverage", 0.0).takeIf { !it.isNaN() } ?: 0.0,
                    voteCount = obj.optInt("voteCount", 0),
                    certification = obj.optString("certification", ""),
                    genres = obj.optString("genres", ""),
                    tagline = obj.optString("tagline", ""),
                    overview = obj.optString("overview", ""),
                    director = obj.optString("director", ""),
                    cast = obj.optString("cast", ""),
                    mediaType = obj.optString("mediaType", "movie").ifEmpty { "movie" },
                    showName = obj.optString("showName", ""),
                    seasonNumber = obj.optInt("seasonNumber", 0),
                    episodeNumber = obj.optInt("episodeNumber", 0),
                    endEpisode = obj.optInt("endEpisode", 0),
                    episodeTitle = obj.optString("episodeTitle", ""),
                    posterFile = obj.optString("posterFile", ""),
                    logoFile = obj.optString("logoFile", ""),
                    logoChecked = obj.optBoolean("logoChecked", false),
                    matcherVersion = obj.optInt("matcherVersion", 1),
                    showOverview = obj.optString("showOverview", ""),
                    showYear = obj.optInt("showYear", 0),
                    showVoteAverage = obj.optDouble("showVoteAverage", 0.0).takeIf { !it.isNaN() } ?: 0.0,
                    showVoteCount = obj.optInt("showVoteCount", 0),
                    showChecked = obj.optBoolean("showChecked", false)
                ).let { entry ->
                    // Upgrade v3.1 "Show Name · S01E02" titles to clean pure show names offline.
                    if (entry.mediaType == "tv" && entry.showName.isNotEmpty() && entry.displayTitle.contains(" · S")) {
                        entry.copy(displayTitle = entry.showName)
                    } else {
                        entry
                    }
                }
                cache[k] = loadedEntry
                indexKey(k)
            }
        } catch (_: Exception) {
            cache.clear()
            filePrefixIndex.clear()
        }
    }

    private fun savePayloadToDisk(payload: String) {
        synchronized(diskWriteLock) {
        try {
            val tmp = File(cacheFile.parentFile, "${cacheFile.name}.tmp")
            tmp.writeText(payload, Charsets.UTF_8)
            if (!tmp.renameTo(cacheFile)) {
                val bak = File(cacheFile.parentFile, "${cacheFile.name}.bak")
                if (cacheFile.exists()) {
                    try {
                        if (bak.exists()) bak.delete()
                        cacheFile.copyTo(bak, overwrite = true)
                        cacheFile.delete()
                    } catch (_: Exception) {
                    }
                }
                if (!tmp.renameTo(cacheFile)) {
                    try {
                        tmp.copyTo(cacheFile, overwrite = true)
                        tmp.delete()
                    } catch (_: Exception) {
                        if (!cacheFile.exists() && bak.exists()) {
                            bak.renameTo(cacheFile)
                        }
                    }
                } else if (bak.exists()) {
                    bak.delete()
                }
            }
        } catch (_: Exception) {
        }
        }
    }
}
