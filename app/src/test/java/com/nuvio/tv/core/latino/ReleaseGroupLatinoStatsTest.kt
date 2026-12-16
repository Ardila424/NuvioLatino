package com.nuvio.tv.core.latino

import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBehaviorHints
import com.nuvio.tv.domain.model.StreamClientResolve
import com.nuvio.tv.domain.model.StreamClientResolveParsed
import com.nuvio.tv.domain.model.StreamClientResolveRaw
import com.nuvio.tv.domain.model.StreamClientResolveStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseGroupLatinoStatsTest {

    @Test
    fun `groupOf extracts from parsed group first then filename then StreamRankingFacts`() {
        val fromParsed = stream(
            name = "Movie.2024.REMUX-OTHER.mkv",
            parsedGroup = "FraMeSToR ",
            filename = "Movie.2024.REMUX-BHDStudio.mkv"
        )
        assertEquals("framestor", ReleaseGroupLatinoStats.groupOf(fromParsed))

        val fromFilename = stream(
            name = "Torrentio 4K",
            filename = "Movie.2024.2160p.BluRay.REMUX.HEVC-BHDStudio.mkv"
        )
        assertEquals("bhdstudio", ReleaseGroupLatinoStats.groupOf(fromFilename))

        val fromTitleOnly = stream(
            name = "Movie.2024.1080p.WEB-DL.DDP5.1.H.264-FLUX",
            filename = null
        )
        assertEquals("flux", ReleaseGroupLatinoStats.groupOf(fromTitleOnly))

        val noGroup = stream(name = "Plain Title WEB-DL", filename = null)
        assertNull(ReleaseGroupLatinoStats.groupOf(noGroup))
    }

    @Test
    fun `probability uses Beta(1,1) prior and groupBonus stays 0 below 3 samples`() {
        val zeroSamples = ReleaseGroupLatinoStats.GroupStat(latino = 0, noLatino = 0)
        assertEquals(0.5, ReleaseGroupLatinoStats.probability(zeroSamples), 1e-6)
        assertEquals(0.0, ReleaseGroupLatinoStats.groupBonus(zeroSamples), 1e-6)

        val twoSamples = ReleaseGroupLatinoStats.GroupStat(latino = 2, noLatino = 0)
        assertEquals(0.0, ReleaseGroupLatinoStats.groupBonus(twoSamples), 1e-6)

        val strongLatino = ReleaseGroupLatinoStats.GroupStat(latino = 9, noLatino = 1)
        assertTrue(ReleaseGroupLatinoStats.groupBonus(strongLatino) > 0.8)
        assertTrue(ReleaseGroupLatinoStats.groupBonus(strongLatino) <= 1.5)

        val strongNoLatino = ReleaseGroupLatinoStats.GroupStat(latino = 0, noLatino = 10)
        assertTrue(ReleaseGroupLatinoStats.groupBonus(strongNoLatino) < -0.8)
        assertTrue(ReleaseGroupLatinoStats.groupBonus(strongNoLatino) >= -1.5)
    }

    private fun stream(
        name: String,
        filename: String? = null,
        parsedGroup: String? = null
    ) = Stream(
        name = name,
        title = null,
        description = null,
        url = "https://cdn.example/video.mkv",
        ytId = null,
        infoHash = null,
        fileIdx = null,
        externalUrl = null,
        behaviorHints = StreamBehaviorHints(
            notWebReady = null,
            bingeGroup = null,
            countryWhitelist = null,
            proxyHeaders = null,
            filename = filename
        ),
        addonName = "Torrentio",
        addonLogo = null,
        clientResolve = parsedGroup?.let { group ->
            StreamClientResolve(
                type = "debrid",
                infoHash = null,
                fileIdx = null,
                magnetUri = null,
                sources = null,
                torrentName = null,
                filename = filename,
                mediaType = null,
                mediaId = null,
                mediaOnlyId = null,
                title = null,
                season = null,
                episode = null,
                service = "torbox",
                serviceIndex = null,
                serviceExtension = null,
                isCached = true,
                stream = StreamClientResolveStream(
                    raw = StreamClientResolveRaw(
                        torrentName = null,
                        filename = filename,
                        size = null,
                        folderSize = null,
                        tracker = null,
                        indexer = null,
                        network = null,
                        parsed = StreamClientResolveParsed(
                            rawTitle = name,
                            parsedTitle = null,
                            year = null,
                            resolution = null,
                            seasons = null,
                            episodes = null,
                            quality = null,
                            hdr = null,
                            codec = null,
                            audio = null,
                            channels = null,
                            languages = emptyList(),
                            group = group,
                            network = null,
                            edition = null,
                            duration = null,
                            bitDepth = null,
                            extended = null,
                            theatrical = null,
                            remastered = null,
                            unrated = null
                        )
                    )
                )
            )
        }
    )
}
