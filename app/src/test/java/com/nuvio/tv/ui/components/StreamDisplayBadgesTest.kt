package com.nuvio.tv.ui.components

import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBadge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamDisplayBadgesTest {

    @Test
    fun `recompute reuses cached badge lists for identical stream instances and recomputes changed ones`() {
        val unchanged = stream(name = "Movie 2160p REMUX", infoHash = "hash1")
        val changing = stream(name = "Movie 1080p WEB-DL", infoHash = "hash2")
        val removed = stream(name = "Movie 720p WEBRip", infoHash = "hash3")

        val initial = listOf(unchanged, changing, removed)
        val firstMap = StreamDisplayBadges.recompute(
            prev = emptyMap(),
            prevStreams = emptyList(),
            streams = initial
        )
        assertEquals(3, firstMap.size)

        val updatedChanging = changing.copy(
            badges = listOf(StreamBadge(name = "🇲🇽 LATINO (Verificado)"))
        )
        val secondMap = StreamDisplayBadges.recompute(
            prev = firstMap,
            prevStreams = initial,
            streams = listOf(unchanged, updatedChanging)
        )

        assertEquals(2, secondMap.size)
        assertSame(firstMap[unchanged.badgeMergeKey()], secondMap[unchanged.badgeMergeKey()])
        assertNotSame(firstMap[changing.badgeMergeKey()], secondMap[updatedChanging.badgeMergeKey()])
        assertFalse(secondMap.containsKey(removed.badgeMergeKey()))
        assertTrue(
            secondMap[updatedChanging.badgeMergeKey()]
                ?.any { it.name.contains("LATINO (Verificado)") } == true
        )
    }

    @Test
    fun `withoutLatinoProvenance drops Latino and Spanish provenance badges while keeping technical badges`() {
        val mixed = listOf(
            StreamBadge(name = "💎 REMUX"),
            StreamBadge(name = "IMAX"),
            StreamBadge(name = "🇲🇽 LATINO (Verificado)"),
            StreamBadge(name = "🇪🇸 CASTELLANO"),
            StreamBadge(name = "🚫 Sin Latino (ENG)")
        )

        val stripped = mixed.withoutLatinoProvenance()
        assertEquals(listOf("💎 REMUX", "IMAX"), stripped.map { it.name })
    }

    private fun stream(
        name: String,
        infoHash: String,
        badges: List<StreamBadge> = emptyList()
    ) = Stream(
        name = name,
        title = name,
        description = null,
        url = "https://cdn.example/$infoHash.mkv",
        ytId = null,
        infoHash = infoHash,
        fileIdx = 0,
        externalUrl = null,
        behaviorHints = null,
        addonName = "Torrentio",
        addonLogo = null,
        badges = badges
    )
}
