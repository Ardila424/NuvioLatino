package com.nuvio.tv.data.repository

import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OpenSubtitlesRestSubtitleSourceTest {

    private val adapter = Moshi.Builder().build().adapter<List<Map<String, Any?>>>(
        Types.newParameterizedType(
            List::class.java,
            Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
        )
    )

    @Test
    fun seriesVideoIdParsesSeasonAndEpisode() {
        val target = OpenSubtitlesRestSubtitleSource.parseTarget("series", "tt2098220", "tt2098220:2:72")!!
        assertEquals("episode-72/imdbid-2098220/season-2", target.pathFor(target.season, target.episode))
        assertEquals("episode-130/imdbid-2098220/season-1", target.pathFor(1, 130))
    }

    @Test
    fun movieUsesOnlyImdbId() {
        val target = OpenSubtitlesRestSubtitleSource.parseTarget("movie", "tt0111161", null)!!
        assertEquals("imdbid-0111161", target.pathFor(target.season, target.episode))
    }

    @Test
    fun nonImdbIdsAreIgnored() {
        assertNull(OpenSubtitlesRestSubtitleSource.parseTarget("series", "tmdb:123", "tmdb:123:1:2"))
        assertNull(OpenSubtitlesRestSubtitleSource.parseTarget("series", "tt1", "tt1"))
    }

    @Test
    fun absoluteEpisodeAddsEarlierSeasons() {
        val videos = (1..58).map { 1 to it } + (1..78).map { 2 to it } + (1..12).map { 3 to it } + listOf(0 to 1)
        assertEquals(130, OpenSubtitlesRestSubtitleSource.computeAbsoluteEpisode(videos, 2, 72))
        assertEquals(58 + 78 + 3, OpenSubtitlesRestSubtitleSource.computeAbsoluteEpisode(videos, 3, 3))
        assertNull(OpenSubtitlesRestSubtitleSource.computeAbsoluteEpisode(emptyList(), 2, 72))
    }

    @Test
    fun parsesEveryLanguageSortedByDownloadsAndNormalizesCodes() {
        val body = """
            [
              {"IDSubtitleFile":"1","SubLanguageID":"spa","SubDownloadsCnt":"5"},
              {"IDSubtitleFile":"2","SubLanguageID":"spa","SubDownloadsCnt":"75"},
              {"IDSubtitleFile":"3","SubLanguageID":"ger","SubDownloadsCnt":"1"},
              {"IDSubtitleFile":"3","SubLanguageID":"ger","SubDownloadsCnt":"1"},
              {"IDSubtitleFile":"4","SubLanguageID":"pob","SubDownloadsCnt":"9"},
              {"SubLanguageID":"eng"}
            ]
        """.trimIndent()
        val result = OpenSubtitlesRestSubtitleSource.parseSearchResults(body, adapter)
        assertEquals(listOf("osrest-2", "osrest-4", "osrest-1", "osrest-3"), result.map { it.id })
        assertEquals(listOf("spa", "por", "spa", "deu"), result.map { it.lang })
        assertEquals(
            "https://subs5.strem.io/en/download/subencoding-stremio-utf8/src-api/file/2",
            result.first().url
        )
    }

    @Test
    fun invalidBodyGivesEmptyList() {
        assertEquals(emptyList<Any>(), OpenSubtitlesRestSubtitleSource.parseSearchResults("<html>", adapter))
    }

    @Test
    fun onlyPreferredLanguagesAreKept() {
        val body = """
            [
              {"IDSubtitleFile":"1","SubLanguageID":"spa"},
              {"IDSubtitleFile":"2","SubLanguageID":"spl"},
              {"IDSubtitleFile":"3","SubLanguageID":"eng"},
              {"IDSubtitleFile":"4","SubLanguageID":"ita"},
              {"IDSubtitleFile":"5","SubLanguageID":"pob"},
              {"IDSubtitleFile":"6","SubLanguageID":"fre"}
            ]
        """.trimIndent()
        val all = OpenSubtitlesRestSubtitleSource.parseSearchResults(body, adapter)
        val kept = OpenSubtitlesRestSubtitleSource.filterToLanguages(all, listOf("es-419", "en"))
        assertEquals(listOf("osrest-1", "osrest-2", "osrest-3"), kept.map { it.id }.sorted())
        assertEquals(all, OpenSubtitlesRestSubtitleSource.filterToLanguages(all, emptyList()))
    }

    @Test
    fun labelsShowLanguageTagEpisodeAndFileName() {
        val body = """
            [
              {"IDSubtitleFile":"1","SubLanguageID":"spa","SeriesSeason":"1","SeriesEpisode":"130",
               "SubFileName":"[CR][LAT] Hunter x Hunter (2011) - S01E130 - Magic x to x Destroy.ass"},
              {"IDSubtitleFile":"2","SubLanguageID":"spa","SeriesSeason":"1","SeriesEpisode":"130",
               "SubFileName":"Hunter x Hunter - 130 [Espanol].ass"},
              {"IDSubtitleFile":"3","SubLanguageID":"eng","SeriesSeason":"0","SeriesEpisode":"0"}
            ]
        """.trimIndent()
        val labels = OpenSubtitlesRestSubtitleSource.parseSearchResults(body, adapter).associate { it.id to it.label }
        assertEquals("ES LAT · T1 E130 · [CR][LAT] Hunter x Hunter (2011) - S01E130 - Magic x to ", labels["osrest-1"])
        assertEquals("ES · T1 E130 · Hunter x Hunter - 130 [Espanol]", labels["osrest-2"])
        assertEquals("EN", labels["osrest-3"])
    }

    @Test
    fun languageTagsDistinguishSpanishVariants() {
        assertEquals("ES LAT", OpenSubtitlesRestSubtitleSource.languageTag("spl", "x.srt"))
        assertEquals("ES ESP", OpenSubtitlesRestSubtitleSource.languageTag("spn", "x.srt"))
        assertEquals("ES LAT", OpenSubtitlesRestSubtitleSource.languageTag("spa", "Show.S01E01.LATINO.srt"))
        assertEquals("ES ESP", OpenSubtitlesRestSubtitleSource.languageTag("spa", "Show.S01E01.castellano.srt"))
        assertEquals("ES", OpenSubtitlesRestSubtitleSource.languageTag("spa", "Show.S01E01.srt"))
        assertEquals("PT-BR", OpenSubtitlesRestSubtitleSource.languageTag("pob", "x.srt"))
    }

    @Test
    fun absoluteCandidatesTryBothNumberingsAndPreferTheOneInTheFileName() {
        // Cinemeta: season 2 restarts at 1 (58 + 72 = 130), but the catalogue may already be absolute (72).
        assertEquals(listOf(130, 72), OpenSubtitlesRestSubtitleSource.orderAbsoluteCandidates(72, 130, null))
        assertEquals(listOf(72, 130), OpenSubtitlesRestSubtitleSource.orderAbsoluteCandidates(72, 130, "Hunter x Hunter - 72 [1080p].mkv"))
        assertEquals(listOf(130, 72), OpenSubtitlesRestSubtitleSource.orderAbsoluteCandidates(72, 130, "Hunter.x.Hunter.S02E130.mkv"))
        assertEquals(listOf(72), OpenSubtitlesRestSubtitleSource.orderAbsoluteCandidates(72, null, null))
    }
}
