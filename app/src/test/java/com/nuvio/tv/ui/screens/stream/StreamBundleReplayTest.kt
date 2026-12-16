package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.core.diagnostics.StreamScreenSnapshot
import com.nuvio.tv.testing.StreamBundleFixture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.URI

class StreamBundleReplayTest {

    private fun discoverBundlePaths(): List<String> {
        val resourcePaths = mutableListOf<String>()
        val dirUrl = javaClass.classLoader?.getResource("bundles")
        if (dirUrl != null && dirUrl.protocol == "file") {
            val dir = File(URI(dirUrl.toString()))
            dir.listFiles { file -> file.isFile && file.extension.equals("json", ignoreCase = true) }
                ?.sortedBy { it.name }
                ?.forEach { file -> resourcePaths += "/bundles/${file.name}" }
        }
        if ("/bundles/sample-latino.json" !in resourcePaths) {
            resourcePaths += "/bundles/sample-latino.json"
        }
        return resourcePaths.distinct()
    }

    @Test
    fun `all captured stream bundles satisfy invariants and preserve chip counts`() {
        val bundlePaths = discoverBundlePaths()
        assertTrue("Expected at least sample-latino.json bundle", bundlePaths.isNotEmpty())

        for (path in bundlePaths) {
            val loaded = StreamBundleFixture.loadResource(path)
            val bundle = loaded.bundle

            val recomputedCounts = StreamScreenSnapshot.computeChipCounts(
                streams = loaded.streams,
                latinAlternativeTitles = bundle.latinAlternativeTitles,
                latinoEnabled = bundle.latinoEnabled
            )
            assertEquals("[$path] all count mismatch", bundle.chipCounts.all, recomputedCounts.all)
            assertEquals("[$path] latinoChip count mismatch", bundle.chipCounts.latinoChip, recomputedCounts.latinoChip)
            assertEquals("[$path] latinoCards count mismatch", bundle.chipCounts.latinoCards, recomputedCounts.latinoCards)
            assertEquals("[$path] spanish count mismatch", bundle.chipCounts.spanish, recomputedCounts.spanish)
            assertEquals("[$path] remux count mismatch", bundle.chipCounts.remux, recomputedCounts.remux)
            assertEquals("[$path] uhd4k count mismatch", bundle.chipCounts.uhd4k, recomputedCounts.uhd4k)

            val filteredForLatino = StreamListComputer.filterStreamsByQuickFilter(
                allStreams = loaded.streams,
                addonFilter = bundle.selectedAddonFilter,
                quickFilter = StreamQuickFilter.LATINO_VERIFIED,
                latinAlternativeTitles = bundle.latinAlternativeTitles
            )
            val violations = StreamScreenInvariants.check(
                StreamScreenInvariants.Input(
                    allStreams = loaded.streams,
                    filteredForLatino = if (bundle.selectedAddonFilter == null) filteredForLatino else null,
                    latinoChipCount = recomputedCounts.latinoChip,
                    latinoEnabled = bundle.latinoEnabled
                )
            )
            assertTrue("[$path] invariant violations: $violations", violations.isEmpty())

            // Verify full ranking + filter computation executes cleanly on the bundle
            val computed = StreamListComputer.computeFilteredStreams(
                allStreams = loaded.streams,
                addonFilter = bundle.selectedAddonFilter,
                quickFilter = loaded.quickFilter,
                sortMode = loaded.sortMode,
                latinAlternativeTitles = bundle.latinAlternativeTitles,
                preferredReleaseGroup = bundle.preferredReleaseGroup,
                preferredInfoHash = bundle.preferredInfoHash
            )
            assertTrue("[$path] filtered size exceeded total", computed.size <= loaded.streams.size)
        }
    }
}
