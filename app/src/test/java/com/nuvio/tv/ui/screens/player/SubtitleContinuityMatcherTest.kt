package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.domain.model.Subtitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubtitleContinuityMatcherTest {

    @Test
    fun `matches same addon and language family preferring video release group`() {
        val remembered = PlayerRuntimeController.RememberedSubtitleSelection.Addon(
            id = "sub-ep1",
            url = "https://subs.example/Series.S01E01.WEB-DL-FLUX.srt",
            language = "es",
            addonName = "OpenSubtitles",
            label = "ES LAT · T1 E1 · Series.S01E01.WEB-DL-FLUX",
            releaseGroup = "flux"
        )
        val otherAddon = sub(
            id = "other-addon",
            lang = "es",
            addonName = "SubDL",
            label = "ES LAT · T1 E2 · Series.S01E02.WEB-DL-BHD"
        )
        val wrongGroup = sub(
            id = "os-other",
            lang = "spa",
            addonName = "OpenSubtitles",
            label = "ES LAT · T1 E2 · Series.S01E02.WEB-DL-NTb"
        )
        val matchingVideoGroup = sub(
            id = "os-bhd",
            lang = "spa",
            addonName = "OpenSubtitles",
            label = "ES LAT · T1 E2 · Series.S01E02.WEB-DL-BHD"
        )

        val picked = SubtitleContinuityMatcher.pick(
            candidates = listOf(otherAddon, wrongGroup, matchingVideoGroup),
            remembered = remembered,
            videoReleaseGroup = "BHD",
            isEpisode = true
        )

        assertEquals(matchingVideoGroup, picked)
    }

    @Test
    fun `never crosses latino remembered selection to castilian candidate`() {
        val remembered = PlayerRuntimeController.RememberedSubtitleSelection.Addon(
            id = "sub-lat",
            url = "https://subs.example/lat.srt",
            language = "es",
            addonName = "OpenSubtitles",
            label = "ES LAT · T1 E1 · Show.S01E01-GRP",
            releaseGroup = "grp"
        )
        val castilianOnly = sub(
            id = "os-esp",
            lang = "es",
            addonName = "OpenSubtitles",
            label = "ES ESP · T1 E2 · Show.S01E02-GRP"
        )

        val picked = SubtitleContinuityMatcher.pick(
            candidates = listOf(castilianOnly),
            remembered = remembered,
            videoReleaseGroup = "GRP",
            isEpisode = true
        )

        assertNull(picked)
    }

    @Test
    fun `does not apply to movies`() {
        val remembered = PlayerRuntimeController.RememberedSubtitleSelection.Addon(
            id = "sub-1",
            url = "https://subs.example/movie.srt",
            language = "es",
            addonName = "OpenSubtitles",
            label = "ES LAT · Movie-GRP",
            releaseGroup = "grp"
        )
        val candidate = sub(
            id = "sub-2",
            lang = "es",
            addonName = "OpenSubtitles",
            label = "ES LAT · Movie-GRP"
        )

        assertNull(
            SubtitleContinuityMatcher.pick(
                candidates = listOf(candidate),
                remembered = remembered,
                videoReleaseGroup = "grp",
                isEpisode = false
            )
        )
    }

    private fun sub(
        id: String,
        lang: String,
        addonName: String,
        label: String? = null
    ) = Subtitle(
        id = id,
        url = "https://subs.example/$id.srt",
        lang = lang,
        addonName = addonName,
        addonLogo = null,
        label = label
    )
}
