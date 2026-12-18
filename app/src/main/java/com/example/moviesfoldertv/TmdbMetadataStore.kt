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
import kotlin.math.abs

/**
 * Offline-cached TMDB movie matcher designed specifically for filenames that
 * usually omit the release year. Uses strict title similarity + video runtime
 * verification to avoid mismatching home videos and to disambiguate remakes.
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
        val cast: String = ""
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

    companion object {
        private const val API_BASE = "https://api.themoviedb.org/3"
        private const val IMG_BACKDROP_BASE = "https://image.tmdb.org/t/p/w1280"
        private const val IMG_POSTER_BASE = "https://image.tmdb.org/t/p/w342"
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val READ_TIMEOUT_MS = 6_000
        private const val RETRY_UNMATCHED_AFTER_MS = 24L * 60L * 60L * 1000L
        private const val MIN_FEATURE_DURATION_MIN = 35
        private val CAMERA_NAME_REGEX = Regex(
            """^(vid|mov|img|dsc|mvi|pxl|wp|screenshot|screen[_-]?recording)[_-]?\d""",
            RegexOption.IGNORE_CASE
        )
        private val NON_ALNUM_REGEX = Regex("""[^a-z0-9\s]+""")
        private val MULTI_SPACE_REGEX = Regex("""\s+""")
        private val DIACRITICS_REGEX = Regex("""\p{M}+""")
        private val LEADING_ARTICLE_REGEX = Regex("""^(the|a|an)\s+""")
    }

    init {
        loadFromDisk()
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

    @Synchronized
    fun findCachedForFile(filename: String, sizeBytes: Long): TmdbEntry? {
        val prefix = "${filename.lowercase(Locale.US)}:$sizeBytes:"
        return cache.entries.firstOrNull { it.key.startsWith(prefix) && it.value.matched }?.value
            ?: cache.entries.firstOrNull { it.key.startsWith(prefix) }?.value
    }

    @Synchronized
    fun removeEntry(key: String) {
        val removed = cache.remove(key) ?: return
        deleteArtworkIfUnused(removed.artworkFile)
        saveToDisk()
    }

    @Synchronized
    fun removeEntriesForFile(filename: String, sizeBytes: Long) {
        val prefix = "${filename.lowercase(Locale.US)}:$sizeBytes:"
        val keys = cache.keys.filter { it.startsWith(prefix) }
        if (keys.isEmpty()) return
        val orphanFiles = mutableSetOf<String>()
        for (k in keys) {
            cache.remove(k)?.artworkFile?.takeIf { it.isNotEmpty() }?.let { orphanFiles.add(it) }
        }
        for (art in orphanFiles) {
            deleteArtworkIfUnused(art)
        }
        saveToDisk()
    }

    private fun deleteArtworkIfUnused(artworkFile: String) {
        if (artworkFile.isEmpty()) return
        val stillUsed = cache.values.any { it.artworkFile == artworkFile }
        if (!stillUsed) {
            try {
                File(artDir, artworkFile).delete()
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
        forceRetryUnmatched: Boolean
    ): TmdbEntry? {
        if (!isConfigured()) return null

        val existing = getCached(key)
        val now = System.currentTimeMillis()
        if (existing != null) {
            if (existing.matched) {
                val artExists = existing.artworkFile.isEmpty() || File(artDir, existing.artworkFile).exists()
                if (artExists) return existing
            } else if (!forceRetryUnmatched && (now - existing.checkedAtMs) < RETRY_UNMATCHED_AFTER_MS) {
                return existing
            }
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
            val miss = TmdbEntry(false, 0, "", 0, 0, "", false, now)
            putAndSave(key, miss)
            return miss
        }

        // Step 2: Disambiguate & verify against actual video runtime (critical without year!)
        val (winner, hadTransientFailure) = pickBestMatch(candidates, filenameYear, videoDurationMin)
        if (winner == null) {
            if (hadTransientFailure) {
                return existing // Do not cache transient /movie/{id} network failures
            }
            val miss = TmdbEntry(false, 0, "", 0, 0, "", false, now)
            putAndSave(key, miss)
            return miss
        }

        // Step 3: Download full-size 16:9 backdrop (w1280) or poster fallback (w342)
        val movieId = winner.candidate.id
        val (artworkFile, isBackdrop) = downloadBestArtwork(movieId, winner.backdropPath, winner.posterPath)
        // v2.9: keep the headline pure official title (year lives in the Info panel).
        val displayTitle = winner.title.trim()

        val entry = TmdbEntry(
            matched = true,
            tmdbId = movieId,
            displayTitle = displayTitle,
            year = winner.year,
            runtimeMinutes = winner.runtimeMinutes,
            artworkFile = artworkFile,
            isBackdrop = isBackdrop,
            checkedAtMs = now,
            voteAverage = winner.voteAverage,
            voteCount = winner.voteCount,
            certification = winner.certification,
            genres = winner.genres,
            tagline = winner.tagline,
            overview = winner.overview,
            director = winner.director,
            cast = winner.cast
        )
        putAndSave(key, entry)
        return entry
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
        videoDurationMin: Int
    ): Pair<DetailedCandidate?, Boolean> {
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
                val tolerance = maxOf(6, (rt * 0.06).toInt())
                if (diff <= tolerance) {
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

    private fun downloadBestArtwork(movieId: Int, backdropPath: String, posterPath: String): Pair<String, Boolean> {
        val candidates = mutableListOf<Triple<String, String, Boolean>>()
        if (backdropPath.isNotEmpty()) {
            candidates.add(Triple("$IMG_BACKDROP_BASE$backdropPath", "${movieId}_bd1280.jpg", true))
        }
        if (posterPath.isNotEmpty()) {
            candidates.add(Triple("$IMG_POSTER_BASE$posterPath", "${movieId}_ps.jpg", false))
        }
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

        val qTokens = qStripped.split(' ').filter { it.isNotEmpty() }.toSet()
        val cTokens = cStripped.split(' ').filter { it.isNotEmpty() }.toSet()
        if (qTokens.isEmpty() || cTokens.isEmpty()) return 0.0

        val intersection = qTokens.intersect(cTokens).size.toDouble()
        val union = qTokens.union(cTokens).size.toDouble()
        val jaccard = intersection / union

        // Small boost only when all query words are contained in a slightly longer subtitle-style title
        return if (qTokens.size >= 2 && intersection == qTokens.size.toDouble() && cTokens.size <= qTokens.size + 2) {
            maxOf(jaccard, 0.80)
        } else {
            jaccard
        }
    }

    private fun normalizeForMatch(raw: String): String {
        if (raw.isBlank()) return ""
        val nfd = Normalizer.normalize(raw, Normalizer.Form.NFD)
        return nfd
            .replace(DIACRITICS_REGEX, "")
            .lowercase(Locale.US)
            .replace("&", " and ")
            .replace(NON_ALNUM_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    private fun httpGetString(urlString: String): String? {
        val conn = openTmdbConnection(urlString) ?: return null
        return try {
            val code = conn.responseCode
            if (code !in 200..299) return null
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Exception) {
            null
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
        saveToDisk()
    }

    private fun loadFromDisk() {
        if (!cacheFile.exists()) return
        try {
            val root = JSONObject(cacheFile.readText(Charsets.UTF_8))
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val obj = root.optJSONObject(k) ?: continue
                cache[k] = TmdbEntry(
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
                    cast = obj.optString("cast", "")
                )
            }
        } catch (_: Exception) {
            cache.clear()
        }
    }

    private fun saveToDisk() {
        try {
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
                    }
                )
            }
            val tmp = File(cacheFile.parentFile, "${cacheFile.name}.tmp")
            tmp.writeText(root.toString(), Charsets.UTF_8)
            if (cacheFile.exists()) cacheFile.delete()
            tmp.renameTo(cacheFile)
        } catch (_: Exception) {
        }
    }
}
