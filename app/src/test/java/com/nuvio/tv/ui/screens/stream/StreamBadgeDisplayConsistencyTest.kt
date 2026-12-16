package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBadge
import com.nuvio.tv.ui.components.displayBadges
import com.nuvio.tv.ui.components.hasVerifiedLatinoBadge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamBadgeDisplayConsistencyTest {

    @Test
    fun `hasVerifiedLatinoBadge matches displayBadges for name-only, probe-verified, and sin-latino`() {
        val nameVerified = stream(
            name = "[TB ⚡] Latinobrid",
            description = "📦 REMUX · 🌐 Latino/Inglés/Francés"
        )
        val probeVerified = stream(
            name = "Movie 2160p REMUX",
            badges = listOf(StreamBadge(name = "🇲🇽 LATINO (Verificado)"))
        )
        val probeRejected = nameVerified.copy(
            badges = listOf(StreamBadge(name = "🚫 Sin Latino (SPA, ENG)"))
        )
        val englishOnly = stream(
            name = "Movie 2160p REMUX",
            description = "Languages: English"
        )

        listOf(nameVerified, probeVerified, probeRejected, englishOnly).forEach { candidate ->
            val cardShowsVerified = candidate.displayBadges(showLatinoBadges = true)
                .any { it.name.contains("LATINO (Verificado)") }
            assertEquals(cardShowsVerified, candidate.hasVerifiedLatinoBadge())
        }

        assertTrue(nameVerified.hasVerifiedLatinoBadge())
        assertTrue(probeVerified.hasVerifiedLatinoBadge())
        assertFalse(probeRejected.hasVerifiedLatinoBadge())
        assertFalse(englishOnly.hasVerifiedLatinoBadge())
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
        addonName = "Latinobrid",
        addonLogo = null,
        badges = badges
    )
}
