package com.nuvio.tv.core.latino

import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBadge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LatinoStreamRankerTest {

    @Test
    fun `language tiers are ordered from verified latino to verified no spanish`() {
        val tiers = listOf(
            LatinoStreamRanker.languageTier(stream(badges = listOf(verifiedLatino()))),
            LatinoStreamRanker.languageTier(stream(badges = listOf(sinLatino("SPA, ENG")))),
            LatinoStreamRanker.languageTier(stream(name = "Movie Latino 1080p")),
            LatinoStreamRanker.languageTier(stream(name = "Movie Castellano 1080p")),
            LatinoStreamRanker.languageTier(stream(name = "Movie 1080p")),
            LatinoStreamRanker.languageTier(stream(badges = listOf(sinLatino("ENG, FRA"))))
        )

        assertEquals(tiers.sortedDescending(), tiers)
        assertEquals(tiers.distinct().size, tiers.size)
    }

    @Test
    fun `verified latino outranks a better quality unverified latino`() {
        val verified = LatinoStreamRanker.attributes(
            stream(name = "Movie 1080p", badges = listOf(verifiedLatino()))
        )
        val unverified = LatinoStreamRanker.attributes(
            stream(name = "Movie 2160p REMUX Latino")
        )

        assertTrue(verified.latinoScore > unverified.latinoScore)
    }

    @Test
    fun `unknown streams outrank verified no spanish streams`() {
        val unknown = LatinoStreamRanker.languageTier(stream(name = "Movie 1080p"))
        val noSpanish = LatinoStreamRanker.languageTier(
            stream(name = "Movie 1080p", badges = listOf(sinLatino("ENG")))
        )

        assertTrue(unknown > noSpanish)
    }

    @Test
    fun `quality tier orders remux above web-dl above plain`() {
        val remux = LatinoStreamRanker.attributes(
            stream(name = "Movie 2160p", quality = "REMUX", badges = listOf(verifiedLatino()))
        )
        val webDl = LatinoStreamRanker.attributes(
            stream(name = "Movie 2160p WEB-DL", badges = listOf(verifiedLatino()))
        )
        val plain = LatinoStreamRanker.attributes(
            stream(name = "Movie 2160p", badges = listOf(verifiedLatino()))
        )

        assertTrue(remux.latinoScore > webDl.latinoScore)
        assertTrue(webDl.latinoScore > plain.latinoScore)
    }

    @Test
    fun `higher resolution wins within the same quality tier`() {
        val uhd = LatinoStreamRanker.attributes(
            stream(name = "Movie 2160p WEB-DL", badges = listOf(verifiedLatino()))
        )
        val fullHd = LatinoStreamRanker.attributes(
            stream(name = "Movie 1080p WEB-DL", badges = listOf(verifiedLatino()))
        )

        assertTrue(uhd.resolutionScore > fullHd.resolutionScore)
        assertTrue(uhd.latinoScore > fullHd.latinoScore)
    }

    @Test
    fun `recognizes spanish codes inside a no-latino probe result`() {
        assertTrue(LatinoStreamRanker.isVerifiedNoLatinoWithSpanish(stream(badges = listOf(sinLatino("SPA, ENG")))))
        assertTrue(LatinoStreamRanker.isVerifiedNoLatinoWithSpanish(stream(badges = listOf(sinLatino("ES-419, ENG")))))
        assertTrue(LatinoStreamRanker.isVerifiedNoLatinoWithSpanish(stream(badges = listOf(sinLatino("ENG, ES)")))))
        assertFalse(LatinoStreamRanker.isVerifiedNoLatinoWithSpanish(stream(badges = listOf(sinLatino("ENG, FRA")))))
        assertFalse(LatinoStreamRanker.isVerifiedNoLatinoWithSpanish(stream(name = "Movie 1080p")))
    }

    @Test
    fun `hdr adds a small bonus`() {
        val hdr = LatinoStreamRanker.attributes(
            stream(name = "Movie 2160p WEB-DL HDR", badges = listOf(verifiedLatino()))
        )
        val sdr = LatinoStreamRanker.attributes(
            stream(name = "Movie 2160p WEB-DL", badges = listOf(verifiedLatino()))
        )

        assertTrue(hdr.hdrScore > 0)
        assertTrue(hdr.latinoScore > sdr.latinoScore)
    }

    @Test
    fun `shared verified latino predicate matches explicit name markers even when stream badges are empty`() {
        val explicitNameOnly = stream(
            name = "[TB ⚡] Latinobrid",
            description = "📦 REMUX · 🌐 Latino/Inglés/Francés"
        )
        assertTrue(LatinoStreamRanker.hasVerifiedLatinoBadge(explicitNameOnly))

        val probedSinLatino = explicitNameOnly.copy(badges = listOf(sinLatino("SPA, ENG")))
        assertFalse(LatinoStreamRanker.hasVerifiedLatinoBadge(probedSinLatino))

        val probedLatino = stream(name = "Movie 2160p", badges = listOf(verifiedLatino()))
        assertTrue(LatinoStreamRanker.hasVerifiedLatinoBadge(probedLatino))
    }

    @Test
    fun `remuxProbePriority orders latino above castellano above multi above plain`() {
        val latino = stream(name = "Movie 2160p REMUX", description = "🌐 Latino/Inglés")
        val castellano = stream(name = "Movie 2160p REMUX Castellano")
        val multi = stream(name = "Movie 2160p REMUX MULTi")
        val plain = stream(name = "Movie 2160p REMUX English")

        assertTrue(LatinoStreamRanker.remuxProbePriority(latino) > LatinoStreamRanker.remuxProbePriority(castellano))
        assertTrue(LatinoStreamRanker.remuxProbePriority(castellano) > LatinoStreamRanker.remuxProbePriority(multi))
        assertTrue(LatinoStreamRanker.remuxProbePriority(multi) > LatinoStreamRanker.remuxProbePriority(plain))
    }

    @Test
    fun `remuxProbeScore boosts latino-heavy group while keeping explicit latino marker on top`() {
        val explicitLatino = stream(name = "Movie 2160p REMUX Latino-OTHER")
        val neutralGoodGroup = stream(name = "Movie 2160p REMUX-GOODGRP")
        val neutralBadGroup = stream(name = "Movie 2160p REMUX-BADGRP")
        val stats = mapOf(
            "goodgrp" to ReleaseGroupLatinoStats.GroupStat(latino = 8, noLatino = 0),
            "badgrp" to ReleaseGroupLatinoStats.GroupStat(latino = 0, noLatino = 8)
        )

        val explicitScore = LatinoStreamRanker.remuxProbeScore(explicitLatino, stats = stats)
        val goodScore = LatinoStreamRanker.remuxProbeScore(neutralGoodGroup, stats = stats)
        val badScore = LatinoStreamRanker.remuxProbeScore(neutralBadGroup, stats = stats)

        assertTrue(explicitScore > goodScore)
        assertTrue(goodScore > badScore)
    }

    @Test
    fun `inherited pack badge is not counted as verified latino and boosts remuxProbeScore`() {
        val inherited = stream(
            name = "Show S01E02 2160p REMUX",
            badges = listOf(StreamBadge(name = "🇲🇽 LATINO (heredado)"))
        )
        val plain = stream(name = "Show S01E02 2160p REMUX")

        assertFalse(LatinoStreamRanker.hasVerifiedLatinoBadge(inherited))
        assertTrue(
            LatinoStreamRanker.remuxProbeScore(inherited, isInheritedPack = true) >
                LatinoStreamRanker.remuxProbeScore(plain, isInheritedPack = false)
        )
    }

    @Test
    fun `qualitySortKey puts 4K first, then remux, imax, source quality, resolution, hdr, and size`() {
        val remux1080 = stream(name = "Movie 1080p REMUX BluRay")
        val webDl4kDv = stream(name = "Movie 2160p WEB-DL DV")
        val remuxImax = stream(name = "Movie 2160p IMAX BluRay REMUX")
        val remuxPlain = stream(name = "Movie 2160p BluRay REMUX DV", description = "90 GB")
        val hdrDv = stream(name = "Movie 2160p WEB-DL DV")
        val hdr10Plus = stream(name = "Movie 2160p WEB-DL HDR10+")
        val hdr = stream(name = "Movie 2160p WEB-DL HDR")

        assertTrue(LatinoStreamRanker.qualitySortKey(webDl4kDv) > LatinoStreamRanker.qualitySortKey(remux1080))
        assertTrue(LatinoStreamRanker.qualitySortKey(remuxPlain) > LatinoStreamRanker.qualitySortKey(webDl4kDv))
        assertTrue(LatinoStreamRanker.qualitySortKey(remux1080) > LatinoStreamRanker.qualitySortKey(stream(name = "Movie 1080p WEB-DL")))
        assertTrue(LatinoStreamRanker.qualitySortKey(remuxImax) > LatinoStreamRanker.qualitySortKey(remuxPlain))
        assertTrue(LatinoStreamRanker.qualitySortKey(hdrDv) > LatinoStreamRanker.qualitySortKey(hdr10Plus))
        assertTrue(LatinoStreamRanker.qualitySortKey(hdr10Plus) > LatinoStreamRanker.qualitySortKey(hdr))
    }

    @Test
    fun `qualitySortKey puts 4K last on devices that cannot decode it`() {
        val webDl4k = stream(name = "Movie 2160p WEB-DL DV")
        val remux1080 = stream(name = "Movie 1080p REMUX BluRay")
        val web1080 = stream(name = "Movie 1080p WEB-DL")
        try {
            LatinoStreamRanker.uhdPlaybackSupported = false
            assertTrue(LatinoStreamRanker.qualitySortKey(remux1080) > LatinoStreamRanker.qualitySortKey(webDl4k))
            assertTrue(LatinoStreamRanker.qualitySortKey(web1080) > LatinoStreamRanker.qualitySortKey(webDl4k))
            assertTrue(LatinoStreamRanker.qualitySortKey(remux1080) > LatinoStreamRanker.qualitySortKey(web1080))
        } finally {
            LatinoStreamRanker.uhdPlaybackSupported = true
        }
    }

    private fun stream(
        name: String = "Movie 1080p",
        quality: String? = null,
        description: String? = null,
        badges: List<StreamBadge> = emptyList()
    ) = Stream(
        name = name,
        title = null,
        description = description,
        url = "http://host/${name.hashCode()}.mkv",
        ytId = null,
        infoHash = null,
        fileIdx = null,
        externalUrl = null,
        behaviorHints = null,
        addonName = "addon",
        addonLogo = null,
        quality = quality,
        badges = badges
    )

    private fun verifiedLatino() = StreamBadge(name = "🇲🇽 LATINO (Verificado)")

    private fun sinLatino(languages: String) = StreamBadge(name = "🚫 Sin Latino ($languages)")
}
