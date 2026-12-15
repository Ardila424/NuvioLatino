package com.nuvio.tv.ui.screens.home

import com.nuvio.tv.ui.util.asStable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Spanish-only hero rule: only localized TMDB text is shown, never catalog or old text. */
class LocalizedHeroResolutionTest {

    private fun base() = HeroPreview(
        title = "Catalog English Title",
        logo = "https://img/catalog-logo.png",
        description = "Catalog English synopsis",
        contentTypeText = "Movie",
        yearText = "2026",
        imdbText = "7.8",
        genres = emptyList<String>().asStable(),
        poster = "https://img/poster.jpg",
        backdrop = "https://img/backdrop.jpg",
        imageUrl = null
    )

    @Test
    fun `without localized text the previous scene is held and no catalog text is shown`() {
        val result = resolveLocalizedHero(base(), text = null, enrichmentGaveUp = false, imagesReady = true)

        assertTrue(result.holdPreviousScene)
        assertEquals("", result.preview.title)
        assertNull(result.preview.description)
        assertNull(result.preview.logo)
        assertTrue(result.preview.textPending)
    }

    @Test
    fun `blank localized title counts as missing`() {
        val text = HeroLocalizedText(title = "  ", description = "Sinopsis", logo = "https://img/logo.png")
        val result = resolveLocalizedHero(base(), text, enrichmentGaveUp = false, imagesReady = true)

        assertTrue(result.holdPreviousScene)
        assertEquals("", result.preview.title)
        assertNull(result.preview.description)
    }

    @Test
    fun `localized text replaces catalog text and is shown once images are ready`() {
        val text = HeroLocalizedText(title = "Obsesión", description = "Sinopsis en español", logo = "https://img/es-logo.png")
        val result = resolveLocalizedHero(base(), text, enrichmentGaveUp = false, imagesReady = true)

        assertFalse(result.holdPreviousScene)
        assertEquals("Obsesión", result.preview.title)
        assertEquals("Sinopsis en español", result.preview.description)
        assertEquals("https://img/es-logo.png", result.preview.logo)
        assertFalse(result.preview.textPending)
        assertEquals("https://img/backdrop.jpg", result.backdrop)
    }

    @Test
    fun `localized text keeps holding the old scene until backdrop and logo are ready`() {
        val text = HeroLocalizedText(title = "Obsesión", description = "Sinopsis", logo = "https://img/es-logo.png")
        val result = resolveLocalizedHero(base(), text, enrichmentGaveUp = false, imagesReady = false)

        assertTrue(result.holdPreviousScene)
        assertEquals("Obsesión", result.preview.title)
    }

    @Test
    fun `missing localized description or logo never falls back to the catalog ones`() {
        val text = HeroLocalizedText(title = "Obsesión", description = null, logo = null)
        val result = resolveLocalizedHero(base(), text, enrichmentGaveUp = false, imagesReady = true)

        assertNull(result.preview.description)
        assertNull(result.preview.logo)
    }

    @Test
    fun `when TMDB gave up and nothing is stored the catalog text is shown instead of a blank hero`() {
        val result = resolveLocalizedHero(base(), text = null, enrichmentGaveUp = true, imagesReady = false)

        assertFalse(result.holdPreviousScene)
        assertEquals("Catalog English Title", result.preview.title)
        assertEquals("Catalog English synopsis", result.preview.description)
    }

    @Test
    fun `stored localized text wins over a TMDB failure flag`() {
        val text = HeroLocalizedText(title = "Obsesión", description = "Sinopsis", logo = null)
        val result = resolveLocalizedHero(base(), text, enrichmentGaveUp = true, imagesReady = true)

        assertEquals("Obsesión", result.preview.title)
        assertFalse(result.holdPreviousScene)
    }

    @Test
    fun `backdrop falls back to image url then poster`() {
        val noBackdrop = base().copy(backdrop = null, imageUrl = "https://img/wide.jpg")
        assertEquals(
            "https://img/wide.jpg",
            resolveLocalizedHero(noBackdrop, null, enrichmentGaveUp = false, imagesReady = true).backdrop
        )
        val onlyPoster = base().copy(backdrop = " ", imageUrl = null)
        assertEquals(
            "https://img/poster.jpg",
            resolveLocalizedHero(onlyPoster, null, enrichmentGaveUp = false, imagesReady = true).backdrop
        )
    }
}
