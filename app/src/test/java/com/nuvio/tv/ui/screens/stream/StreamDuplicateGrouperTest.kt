package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBadge
import com.nuvio.tv.domain.model.StreamBehaviorHints
import com.nuvio.tv.domain.model.StreamClientResolve
import com.nuvio.tv.testing.StreamBundleFixture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.IdentityHashMap

class StreamDuplicateGrouperTest {

    private val hashA = "a1b2c3d4e5f60718293a4b5c6d7e8f9012345678"
    private val hashB = "f1e2d3c4b5a69788796a5b4c3d2e1f0087654321"

    @Test
    fun `same hash fileIdx and service across 2 addons produces 1 group with 1 alternate`() {
        val torrentio = stream(addonName = "Torrentio", infoHash = hashA, fileIdx = 0, service = "torbox", size = 50_000_000_000L)
        val comet = stream(addonName = "Comet", infoHash = hashA, fileIdx = 0, service = "torbox", size = 50_000_000_000L)

        val groups = StreamDuplicateGrouper.group(listOf(torrentio, comet))

        assertEquals(1, groups.size)
        assertEquals("Torrentio", groups[0].primary.addonName)
        assertEquals(listOf(comet), groups[0].alternates)
    }

    @Test
    fun `same hash with different fileIdx stays as 2 separate groups`() {
        val ep1 = stream(addonName = "Torrentio", infoHash = hashA, fileIdx = 0, service = "torbox")
        val ep2 = stream(addonName = "Comet", infoHash = hashA, fileIdx = 1, service = "torbox")

        val groups = StreamDuplicateGrouper.group(listOf(ep1, ep2))

        assertEquals(2, groups.size)
        assertTrue(groups.all { it.alternates.isEmpty() })
    }

    @Test
    fun `same hash with different services stays as 2 separate groups`() {
        val torbox = stream(addonName = "Torrentio", infoHash = hashA, fileIdx = 0, service = "torbox")
        val realDebrid = stream(addonName = "Torrentio", infoHash = hashA, fileIdx = 0, service = "realdebrid")

        val groups = StreamDuplicateGrouper.group(listOf(torbox, realDebrid))

        assertEquals(2, groups.size)
        assertTrue(groups.all { it.alternates.isEmpty() })
    }

    @Test
    fun `streams without infoHash never group together`() {
        val s1 = stream(addonName = "A", infoHash = null, fileIdx = 0, service = "torbox", filename = "Movie.mkv")
        val s2 = stream(addonName = "B", infoHash = null, fileIdx = 0, service = "torbox", filename = "Movie.mkv")

        assertNull(StreamDuplicateGrouper.identityKey(s1))
        val groups = StreamDuplicateGrouper.group(listOf(s1, s2))
        assertEquals(2, groups.size)
    }

    @Test
    fun `uppercase and lowercase infoHash group together`() {
        val lower = stream(addonName = "Torrentio", infoHash = hashA.lowercase(), fileIdx = 2, service = "torbox")
        val upper = stream(addonName = "MediaFusion", infoHash = hashA.uppercase(), fileIdx = 2, service = "TorBox")

        val groups = StreamDuplicateGrouper.group(listOf(lower, upper))

        assertEquals(1, groups.size)
        assertEquals(1, groups[0].alternates.size)
    }

    @Test
    fun `sizes differing by more than 1 percent are split into separate groups`() {
        val size40 = stream(addonName = "Torrentio", infoHash = hashA, fileIdx = 0, service = "torbox", size = 40_000_000_000L)
        val size42 = stream(addonName = "Comet", infoHash = hashA, fileIdx = 0, service = "torbox", size = 42_000_000_000L)

        val groups = StreamDuplicateGrouper.group(listOf(size40, size42))

        assertEquals(2, groups.size)
    }

    @Test
    fun `verified latino member becomes primary even when second and copies verdict badges`() {
        val first = stream(addonName = "Torrentio", infoHash = hashA, fileIdx = 0, service = "torbox")
        val secondVerified = stream(
            addonName = "Comet",
            infoHash = hashA,
            fileIdx = 0,
            service = "torbox",
            badges = listOf(StreamBadge(name = "🇲🇽 LATINO (Verificado)"))
        )

        val groups = StreamDuplicateGrouper.group(listOf(first, secondVerified))

        assertEquals(1, groups.size)
        assertEquals("Comet", groups[0].primary.addonName)
        assertTrue(groups[0].primary.badges.any { it.name.contains("LATINO (Verificado)") })
        assertEquals(listOf(first), groups[0].alternates)
    }

    @Test
    fun `group order follows first member position and conserves all members without duplicates`() {
        val g1a = stream(addonName = "Torrentio", infoHash = hashA, fileIdx = 0, service = "torbox")
        val g2 = stream(addonName = "Comet", infoHash = hashB, fileIdx = 0, service = "torbox")
        val g1b = stream(addonName = "MediaFusion", infoHash = hashA, fileIdx = 0, service = "torbox")
        val ungrouped = stream(addonName = "HTTP", infoHash = null, fileIdx = null, service = null)
        val input = listOf(g1a, g2, g1b, ungrouped)

        val groups = StreamDuplicateGrouper.group(input)

        assertEquals(3, groups.size)
        assertEquals("Torrentio", groups[0].primary.addonName)
        assertEquals("Comet", groups[1].primary.addonName)
        assertEquals("HTTP", groups[2].primary.addonName)
        assertEquals(listOf(g1b), groups[0].alternates)

        val total = groups.sumOf { 1 + it.alternates.size }
        assertEquals(input.size, total)
        val seen = Collections.newSetFromMap(IdentityHashMap<Stream, Boolean>())
        groups.forEach { grp ->
            assertTrue(seen.add(grp.primary))
            grp.alternates.forEach { alt -> assertTrue(seen.add(alt)) }
        }
        assertTrue(StreamScreenInvariants.checkGrouping(input.size, groups).isEmpty())
    }

    @Test
    fun `sample-latino bundle passes through grouper without losing any stream`() {
        val loaded = StreamBundleFixture.loadResource("/bundles/sample-latino.json")
        val sorted = StreamListComputer.computeFilteredStreams(
            allStreams = loaded.streams,
            addonFilter = loaded.bundle.selectedAddonFilter,
            quickFilter = loaded.quickFilter,
            sortMode = loaded.sortMode,
            latinAlternativeTitles = loaded.bundle.latinAlternativeTitles
        )
        val groups = StreamDuplicateGrouper.group(sorted)

        assertEquals(sorted.size, groups.sumOf { 1 + it.alternates.size })
        assertTrue(StreamScreenInvariants.checkGrouping(sorted.size, groups).isEmpty())
    }

    private fun stream(
        addonName: String,
        infoHash: String?,
        fileIdx: Int?,
        service: String?,
        filename: String? = null,
        size: Long? = null,
        badges: List<StreamBadge> = emptyList()
    ) = Stream(
        name = "$addonName · 2160p REMUX",
        title = filename ?: "Movie.2026.2160p.REMUX-BTM",
        description = null,
        url = if (infoHash == null) "https://cdn.example/$addonName.mkv" else null,
        ytId = null,
        infoHash = infoHash,
        fileIdx = fileIdx,
        externalUrl = null,
        behaviorHints = StreamBehaviorHints(
            notWebReady = null,
            bingeGroup = null,
            countryWhitelist = null,
            proxyHeaders = null,
            videoSize = size,
            filename = filename
        ),
        addonName = addonName,
        addonLogo = null,
        clientResolve = service?.let {
            StreamClientResolve(
                type = "debrid",
                infoHash = infoHash,
                fileIdx = fileIdx,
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
                service = it,
                serviceIndex = null,
                serviceExtension = null,
                isCached = true
            )
        },
        badges = badges
    )
}
