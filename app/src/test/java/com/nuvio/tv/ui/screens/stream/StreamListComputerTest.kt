package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBadge
import com.nuvio.tv.domain.model.StreamBehaviorHints
import org.junit.Assert.assertEquals
import org.junit.Test

class StreamListComputerTest {

    @Test
    fun `default sort mode is CALIDAD`() {
        assertEquals(StreamSortMode.CALIDAD, StreamScreenUiState().selectedSortMode)
    }

    @Test
    fun `remux 1080p outranks web-dl 4k by default`() {
        val webDl4k = stream(
            name = "TorBox · 4K",
            title = "Movie.2025.2160p.WEB-DL.DV.H265-GRP",
            description = "24.0 GB"
        )
        val remux1080 = stream(
            name = "TorBox · 1080p REMUX",
            title = "Movie.2025.1080p.BluRay.REMUX.AVC-GRP",
            description = "28.0 GB"
        )

        val sorted = StreamListComputer.computeFilteredStreams(
            allStreams = listOf(webDl4k, remux1080),
            addonFilter = null,
            quickFilter = StreamQuickFilter.ALL
        )

        assertEquals(listOf(remux1080, webDl4k), sorted)
    }

    @Test
    fun `remux imax outranks non-imax remux even if smaller or lower hdr`() {
        val remuxNormal = stream(
            name = "Movie 2160p BluRay REMUX DV",
            description = "85.0 GB"
        )
        val remuxImax = stream(
            name = "Movie 2160p IMAX BluRay REMUX",
            description = "62.0 GB"
        )

        val sorted = StreamListComputer.computeFilteredStreams(
            allStreams = listOf(remuxNormal, remuxImax),
            addonFilter = null,
            quickFilter = StreamQuickFilter.ALL
        )

        assertEquals(listOf(remuxImax, remuxNormal), sorted)
    }

    @Test
    fun `verified latino 720p webrip stays below unverified 4k remux in default CALIDAD order`() {
        val latino720WebRip = stream(
            name = "Movie.2025.720p.WEBRip.LATINO-BTM",
            description = "2.5 GB",
            badges = listOf(StreamBadge(name = "🇲🇽 LATINO (Verificado)"))
        )
        val unverified4kRemux = stream(
            name = "Movie.2025.2160p.UHD.BluRay.REMUX.DV-FLUX",
            description = "78.0 GB"
        )

        val sorted = StreamListComputer.computeFilteredStreams(
            allStreams = listOf(latino720WebRip, unverified4kRemux),
            addonFilter = null,
            quickFilter = StreamQuickFilter.ALL
        )

        assertEquals(listOf(unverified4kRemux, latino720WebRip), sorted)
    }

    @Test
    fun `same quality breaks ties by larger size and same-source only ties within identical quality key`() {
        val small = stream(
            name = "Show.S01E02.2160p.WEB-DL.HDR-SAMEGRP",
            description = "8.0 GB"
        )
        val large = stream(
            name = "Show.S01E02.2160p.WEB-DL.HDR-OTHERGRP",
            description = "12.0 GB"
        )
        val sameSizeSameGroup = stream(
            name = "Show.S01E02.2160p.WEB-DL.HDR-SAMEGRP",
            description = "12.0 GB"
        )

        // Larger size still beats smaller size even when smaller has SAMEGRP
        val sizeWins = StreamListComputer.computeFilteredStreams(
            allStreams = listOf(small, large),
            addonFilter = null,
            quickFilter = StreamQuickFilter.ALL,
            preferredReleaseGroup = "samegrp"
        )
        assertEquals(listOf(large, small), sizeWins)

        // With identical quality key (same size/quality/res/hdr), SAMEGRP breaks the tie
        val sameQualityTie = StreamListComputer.computeFilteredStreams(
            allStreams = listOf(large, sameSizeSameGroup),
            addonFilter = null,
            quickFilter = StreamQuickFilter.ALL,
            preferredReleaseGroup = "samegrp"
        )
        assertEquals(listOf(sameSizeSameGroup, large), sameQualityTie)
    }

    private fun stream(
        name: String,
        title: String? = null,
        description: String? = null,
        badges: List<StreamBadge> = emptyList(),
        videoSize: Long? = null
    ) = Stream(
        name = name,
        title = title,
        description = description,
        url = "https://cdn.example/${name.hashCode()}.mkv",
        ytId = null,
        infoHash = null,
        fileIdx = null,
        externalUrl = null,
        behaviorHints = StreamBehaviorHints(
            notWebReady = null,
            bingeGroup = null,
            countryWhitelist = null,
            proxyHeaders = null,
            videoSize = videoSize
        ),
        addonName = "Torrentio",
        addonLogo = null,
        badges = badges
    )
}
