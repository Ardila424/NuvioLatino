package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBadge
import com.nuvio.tv.ui.components.hasVerifiedLatinoBadge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamScreenInvariantsTest {

    @Test
    fun `reproduces Latino (0) bug via I1 chip_vs_cards when chip miscounts explicit marker`() {
        val explicitLatinoWithoutBadges = stream(
            name = "[TB ⚡] Latinobrid",
            description = "📦 REMUX · 🌐 Latino/Inglés",
            badges = emptyList()
        )
        // Simulate the old broken chip predicate that only checked stream.badges.
        val buggyChipCount = listOf(explicitLatinoWithoutBadges).count { s ->
            s.badges.any { it.name.contains("LATINO (Verificado)") }
        }
        assertEquals(0, buggyChipCount)

        val violations = StreamScreenInvariants.check(
            StreamScreenInvariants.Input(
                allStreams = listOf(explicitLatinoWithoutBadges),
                filteredForLatino = null,
                latinoChipCount = buggyChipCount,
                latinoEnabled = true
            )
        )

        assertTrue(violations.any { it.id == "chip_vs_cards" })
    }

    @Test
    fun `coherent stream list produces no violations`() {
        val s1 = stream(
            name = "[TB ⚡] Latinobrid",
            description = "📦 REMUX · 🌐 Latino/Inglés",
            badges = emptyList()
        )
        val s2 = stream(
            name = "Movie 2160p REMUX",
            badges = listOf(StreamBadge(name = "🇲🇽 LATINO (Verificado)"))
        )
        val s3 = stream(
            name = "Movie English Only",
            description = "English 5.1",
            badges = emptyList()
        )
        val all = listOf(s1, s2, s3)
        val filtered = StreamListComputer.filterStreamsByQuickFilter(
            allStreams = all,
            addonFilter = null,
            quickFilter = StreamQuickFilter.LATINO_VERIFIED
        )
        val chipCount = all.count { it.hasVerifiedLatinoBadge() }

        val violations = StreamScreenInvariants.check(
            StreamScreenInvariants.Input(
                allStreams = all,
                filteredForLatino = filtered,
                latinoChipCount = chipCount,
                latinoEnabled = true
            )
        )

        assertTrue(violations.isEmpty())
        assertEquals(2, chipCount)
        assertEquals(2, filtered.size)
    }

    @Test
    fun `contradictory verified and sin latino badges trigger I3`() {
        val contradictory = stream(
            name = "Broken Stream",
            badges = listOf(
                StreamBadge(name = "🇲🇽 LATINO (Verificado)"),
                StreamBadge(name = "🚫 Sin Latino (ENG)")
            )
        )

        val violations = StreamScreenInvariants.check(
            StreamScreenInvariants.Input(
                allStreams = listOf(contradictory),
                filteredForLatino = null,
                latinoChipCount = 0,
                latinoEnabled = true
            )
        )

        assertTrue(violations.any { it.id == "contradictory_badges" })
    }

    @Test
    fun `filter mismatch against chip count triggers I2`() {
        val s1 = stream(
            name = "Movie 2160p REMUX",
            badges = listOf(StreamBadge(name = "🇲🇽 LATINO (Verificado)"))
        )

        val violations = StreamScreenInvariants.check(
            StreamScreenInvariants.Input(
                allStreams = listOf(s1),
                filteredForLatino = emptyList(),
                latinoChipCount = 1,
                latinoEnabled = true
            )
        )

        assertTrue(violations.any { it.id == "filter_vs_chip" })
    }

    private fun stream(
        name: String,
        description: String? = null,
        badges: List<StreamBadge> = emptyList()
    ) = Stream(
        name = name,
        title = null,
        description = description,
        url = "https://cdn.example/movie.mkv",
        ytId = null,
        infoHash = null,
        fileIdx = null,
        externalUrl = null,
        behaviorHints = null,
        addonName = "Torrentio",
        addonLogo = null,
        badges = badges
    )
}
