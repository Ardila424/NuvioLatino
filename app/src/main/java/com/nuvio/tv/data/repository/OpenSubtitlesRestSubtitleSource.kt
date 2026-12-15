package com.nuvio.tv.data.repository

import android.util.Log
import com.nuvio.tv.domain.model.Subtitle
import com.nuvio.tv.ui.screens.player.PlayerSubtitleUtils
import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Backup subtitle source that queries the public OpenSubtitles REST search (no account or API key,
 * the documented generic user agent is enough) and returns every subtitle found, in every language.
 *
 * It exists because the addon route is keyed on the stream's file hash and on the IMDb season/episode
 * pair. Some catalogues (anime above all) are indexed on OpenSubtitles with absolute episode numbers
 * under season 1, so the addon returns nothing even though subtitles exist.
 *
 * Attempts, stopping at the first that returns results:
 *  1. IMDb id + season + episode (as the addon would ask).
 *  2. IMDb id + season 1 + an absolute episode number. Two candidates are tried, because catalogues
 *     disagree: the episode number as is (the season already continues the count) and the sum of the
 *     earlier seasons from Cinemeta (the season restarts at 1). Results are labelled with the
 *     episode OpenSubtitles says each file belongs to, so a wrong guess is visible. When the stream
 *     file name mentions one of the numbers, that candidate is listed first.
 *  3. Search by the stream's file name.
 */
@Singleton
class OpenSubtitlesRestSubtitleSource @Inject constructor(
    okHttpClient: OkHttpClient
) {
    private val client: OkHttpClient = okHttpClient.newBuilder()
        .callTimeout(CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
        .build()
    private val listAdapter: JsonAdapter<List<Map<String, Any?>>> = Moshi.Builder().build().adapter(
        Types.newParameterizedType(
            List::class.java,
            Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
        )
    )
    private val mapAdapter: JsonAdapter<Map<String, Any?>> = Moshi.Builder().build().adapter(
        Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
    )
    private val cache = ConcurrentHashMap<String, List<Subtitle>>()

    /**
     * @param videoId stream video id, e.g. "tt2098220:2:72" for series or "tt0111161" for movies.
     */
    suspend fun fetch(
        type: String,
        id: String,
        videoId: String?,
        filename: String?,
        languages: List<String>
    ): List<Subtitle> = withContext(Dispatchers.IO) {
        val target = parseTarget(type, id, videoId) ?: return@withContext emptyList()
        val cacheKey = "${target.imdbDigits}:${target.season}:${target.episode}"
        // The cache holds every language found; the preferred-language filter is applied on the way out.
        cache[cacheKey]?.let { return@withContext filterToLanguages(it, languages) }

        var results = search(target.pathFor(target.season, target.episode))
        if (results.isEmpty() && target.season != null && target.episode != null && target.season > 1) {
            val summed = absoluteEpisode(target.imdbId, target.season, target.episode)
            val candidates = orderAbsoluteCandidates(
                asIs = target.episode,
                summed = summed,
                filename = filename
            )
            results = candidates
                .flatMap { search(target.pathFor(1, it)) }
                .distinctBy { it.id }
        }
        if (results.isEmpty() && !filename.isNullOrBlank()) {
            val query = filename.substringBeforeLast('.').take(MAX_QUERY_CHARS)
            results = search("query-${encode(query.lowercase())}")
        }
        if (results.isNotEmpty()) cache[cacheKey] = results
        val filtered = filterToLanguages(results, languages)
        Log.d(TAG, "OpenSubtitles REST fallback for $videoId -> ${filtered.size} of ${results.size} subtitles")
        filtered
    }

    private fun search(path: String): List<Subtitle> {
        val request = Request.Builder()
            .url("$BASE_URL/search/$path")
            .header("User-Agent", USER_AGENT)
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.w(TAG, "OpenSubtitles REST search failed: HTTP ${response.code}")
                    return emptyList()
                }
                parseSearchResults(response.body?.string().orEmpty(), listAdapter)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "OpenSubtitles REST search error: ${e.message}")
            emptyList()
        }
    }

    private fun absoluteEpisode(imdbId: String, season: Int, episode: Int): Int? {
        val request = Request.Builder().url("$CINEMETA_URL/$imdbId.json").build()
        return try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val root = mapAdapter.fromJson(response.body?.string().orEmpty()) ?: return null
                val meta = root["meta"] as? Map<*, *> ?: return null
                val videos = (meta["videos"] as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()
                computeAbsoluteEpisode(
                    seasonOf = videos.mapNotNull { video ->
                        val s = (video["season"] as? Number)?.toInt() ?: return@mapNotNull null
                        val e = (video["episode"] as? Number)?.toInt() ?: return@mapNotNull null
                        s to e
                    },
                    season = season,
                    episode = episode
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Cinemeta lookup for absolute episode failed: ${e.message}")
            null
        }
    }

    internal data class Target(
        val imdbId: String,
        val season: Int?,
        val episode: Int?
    ) {
        val imdbDigits: String get() = imdbId.removePrefix("tt")

        fun pathFor(seasonNumber: Int?, episodeNumber: Int?): String =
            if (seasonNumber != null && episodeNumber != null) {
                "episode-$episodeNumber/imdbid-$imdbDigits/season-$seasonNumber"
            } else {
                "imdbid-$imdbDigits"
            }
    }

    companion object {
        private const val TAG = "OpenSubtitlesRest"
        private const val BASE_URL = "https://rest.opensubtitles.org"
        private const val CINEMETA_URL = "https://v3-cinemeta.strem.io/meta/series"
        private const val USER_AGENT = "TemporaryUserAgent"
        private const val CALL_TIMEOUT_SEC = 12L
        private const val MAX_QUERY_CHARS = 120
        private const val MAX_LABEL_NAME_CHARS = 56
        internal const val SOURCE_NAME = "OpenSubtitles"

        // Same proxy the official Stremio OpenSubtitles addon serves: plain UTF-8 text, no .gz.
        private const val DOWNLOAD_URL = "https://subs5.strem.io/en/download/subencoding-stremio-utf8/src-api/file"

        private fun encode(value: String): String =
            URLEncoder.encode(value, "UTF-8").replace("+", "%20")

        /**
         * Keeps only subtitles in the user's preferred languages (Spanish variants count as one family).
         * With no usable preference there is nothing to filter on, so everything is kept.
         */
        internal fun filterToLanguages(subtitles: List<Subtitle>, languages: List<String>): List<Subtitle> {
            val targets = languages.filter { it.isNotBlank() }
            if (targets.isEmpty()) return subtitles
            return subtitles.filter { subtitle ->
                targets.any { PlayerSubtitleUtils.matchesLanguageFamily(subtitle.lang, it) }
            }
        }

        internal fun parseTarget(type: String, id: String, videoId: String?): Target? {
            val isSeries = type.equals("series", ignoreCase = true) || type.equals("tv", ignoreCase = true)
            val raw = (videoId?.takeIf { it.isNotBlank() } ?: id)
            val parts = raw.split(':')
            val imdbId = parts.firstOrNull()?.takeIf { it.startsWith("tt") && it.drop(2).all(Char::isDigit) }
                ?: return null
            if (!isSeries) return Target(imdbId, null, null)
            val season = parts.getOrNull(1)?.toIntOrNull()
            val episode = parts.getOrNull(2)?.toIntOrNull()
            if (season == null || episode == null) return null
            return Target(imdbId, season, episode)
        }

        /** Episode number counting every regular season before [season] (season 0 specials excluded). */
        internal fun computeAbsoluteEpisode(seasonOf: List<Pair<Int, Int>>, season: Int, episode: Int): Int? {
            if (seasonOf.isEmpty()) return null
            val previous = seasonOf.count { (s, _) -> s in 1 until season }
            return if (previous == 0) null else previous + episode
        }

        internal fun parseSearchResults(
            body: String,
            adapter: JsonAdapter<List<Map<String, Any?>>>
        ): List<Subtitle> {
            val rows = try {
                adapter.fromJson(body)
            } catch (e: Exception) {
                null
            } ?: return emptyList()
            return rows
                .mapNotNull { row ->
                    val fileId = row["IDSubtitleFile"]?.toString()?.takeIf { it.isNotBlank() }
                        ?: return@mapNotNull null
                    val rawLang = row["SubLanguageID"]?.toString()?.takeIf { it.isNotBlank() }
                        ?: return@mapNotNull null
                    val downloads = row["SubDownloadsCnt"]?.toString()?.toIntOrNull() ?: 0
                    val fileName = row["SubFileName"]?.toString().orEmpty()
                    downloads to Subtitle(
                        id = "osrest-$fileId",
                        url = "$DOWNLOAD_URL/$fileId",
                        lang = normalizeLanguage(rawLang),
                        addonName = SOURCE_NAME,
                        addonLogo = null,
                        label = buildLabel(
                            rawLang = rawLang,
                            fileName = fileName,
                            season = row["SeriesSeason"]?.toString()?.toIntOrNull(),
                            episode = row["SeriesEpisode"]?.toString()?.toIntOrNull()
                        )
                    )
                }
                .distinctBy { it.second.id }
                .sortedByDescending { it.first }
                .map { it.second }
        }

        /**
         * Absolute episode numbers to try under season 1, best guess first. When the stream file name
         * has a standalone number equal to one candidate, that one goes first; otherwise the sum of
         * the earlier seasons does (what stream addons following Cinemeta numbering serve).
         */
        internal fun orderAbsoluteCandidates(asIs: Int, summed: Int?, filename: String?): List<Int> {
            val candidates = listOfNotNull(summed?.takeIf { it != asIs }, asIs)
            val numbers = filename
                ?.let { Regex("(?<![0-9])0*([0-9]{1,4})(?![0-9])").findAll(it).mapNotNull { m -> m.groupValues[1].toIntOrNull() }.toSet() }
                .orEmpty()
            val mentioned = candidates.filter { it in numbers }
            return if (mentioned.size == 1) listOf(mentioned.first()) + candidates.filter { it != mentioned.first() } else candidates
        }

        /** Short language tag shown to the viewer: ES LAT, ES ESP, EN, PT-BR... */
        internal fun languageTag(rawLang: String, fileName: String): String {
            val code = rawLang.lowercase()
            val hint = fileName.lowercase()
            val latin = Regex("(?<![a-z])(lat|latino|latam|es-?419)(?![a-z])").containsMatchIn(hint)
            val castilian = Regex("(?<![a-z])(castellano|es-?es|spain)(?![a-z])").containsMatchIn(hint)
            return when {
                code == "spl" || (code == "spa" && latin) -> "ES LAT"
                code == "spn" || (code == "spa" && castilian) -> "ES ESP"
                code == "spa" -> "ES"
                code == "eng" -> "EN"
                code == "pob" || code == "pom" -> "PT-BR"
                code == "por" -> "PT"
                else -> normalizeLanguage(code).uppercase()
            }
        }

        /** "ES LAT · T1 E72 · file name", with the episode OpenSubtitles lists for the file. */
        internal fun buildLabel(rawLang: String, fileName: String, season: Int?, episode: Int?): String {
            val parts = mutableListOf(languageTag(rawLang, fileName))
            if (episode != null && episode > 0) {
                parts += if (season != null && season > 0) "T$season E$episode" else "E$episode"
            }
            val name = fileName.substringBeforeLast('.', fileName).trim().take(MAX_LABEL_NAME_CHARS)
            if (name.isNotBlank()) parts += name
            return parts.joinToString(" · ")
        }

        /** OpenSubtitles REST uses ISO 639-2/B plus a few of its own codes; the app expects 639-2/T. */
        internal fun normalizeLanguage(code: String): String = when (code.lowercase()) {
            "ger" -> "deu"
            "fre" -> "fra"
            "dut" -> "nld"
            "chi", "zht", "zhe" -> "zho"
            "cze" -> "ces"
            "gre" -> "ell"
            "rum" -> "ron"
            "per" -> "fas"
            "slo" -> "slk"
            "mac" -> "mkd"
            "may" -> "msa"
            "geo" -> "kat"
            "ice" -> "isl"
            "arm" -> "hye"
            "baq" -> "eus"
            "bur" -> "mya"
            "alb" -> "sqi"
            "scc" -> "srp"
            "pob", "pom" -> "por"
            "spl" -> "es-419"
            "spn" -> "spa"
            else -> code.lowercase()
        }
    }
}
