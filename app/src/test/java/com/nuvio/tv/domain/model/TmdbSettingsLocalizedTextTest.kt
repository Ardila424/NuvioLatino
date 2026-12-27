package com.nuvio.tv.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TmdbSettingsLocalizedTextTest {

    @Test
    fun `english keeps the stored settings`() {
        val stored = TmdbSettings(enabled = false, language = "en")
        assertEquals(stored, stored.withLocalizedText())
        val storedUs = TmdbSettings(enabled = false, language = "en-US")
        assertEquals(storedUs, storedUs.withLocalizedText())
    }

    @Test
    fun `tmdb off in spanish turns on text only`() {
        val effective = TmdbSettings(enabled = false, modernHomeEnabled = false, language = "es-MX")
            .withLocalizedText()
        assertTrue(effective.enabled)
        assertTrue(effective.modernHomeEnabled)
        assertTrue(effective.useBasicInfo)
        assertTrue(effective.useEpisodes)
        assertTrue(effective.enrichContinueWatching)
        assertFalse(effective.useArtwork)
        assertFalse(effective.useDetails)
        assertFalse(effective.useCredits)
        assertFalse(effective.useProductions)
        assertFalse(effective.useNetworks)
        assertFalse(effective.useSeasonPosters)
        assertFalse(effective.useTrailers)
        assertFalse(effective.useMoreLikeThis)
        assertFalse(effective.useCollections)
        assertEquals("es-MX", effective.language)
    }

    @Test
    fun `tmdb on keeps the user's groups and forces only text and modern home`() {
        val stored = TmdbSettings(
            enabled = true,
            modernHomeEnabled = false,
            language = "es",
            useArtwork = false,
            useBasicInfo = false,
            useCredits = true,
            useTrailers = false
        )
        val effective = stored.withLocalizedText()
        assertTrue(effective.enabled)
        assertTrue(effective.modernHomeEnabled)
        assertTrue(effective.useBasicInfo)
        assertFalse(effective.useArtwork)
        assertTrue(effective.useCredits)
        assertFalse(effective.useTrailers)
    }
}
