package com.nuvio.tv.domain.model

data class TmdbSettings(
    val enabled: Boolean = false,
    val modernHomeEnabled: Boolean = false,
    val enrichContinueWatching: Boolean = true,
    // TMDB language preference (ISO-639-1, default English)
    val language: String = "en",
    // Configured language preference ("auto" or explicit ISO language code)
    val languagePreference: String = "auto",
    // Group: Artwork (logo, backdrop)
    val useArtwork: Boolean = true,
    // Group: Basic Info (description, genres, rating)
    val useBasicInfo: Boolean = true,
    // Group: Details (runtime, status, country, language)
    val useDetails: Boolean = true,
    // Group: Credits (cast with photos, director, writer)
    val useCredits: Boolean = true,
    // Group: Production companies
    val useProductions: Boolean = true,
    // Group: Networks (logo)
    val useNetworks: Boolean = true,
    // Group: Episodes (episode titles, overviews, thumbnails)
    val useEpisodes: Boolean = true,
    val useSeasonPosters: Boolean = false,
    // Group: Trailers (TMDB trailer candidates merged into detail metadata)
    val useTrailers: Boolean = true,
    // Group: Recommendations (more like this)
    val useMoreLikeThis: Boolean = true,
    // Group: Collections
    val useCollections: Boolean = true
)

/**
 * Settings the app actually runs with. When the TMDB language is not English, titles, synopses and
 * episode text always come from TMDB in that language, whatever the per-profile TMDB switches say:
 * otherwise a profile that never enabled TMDB (or not for the Modern home) shows the addon's text,
 * which is usually English, in a Spanish app.
 *
 * Only the text groups are forced. When TMDB was off, artwork, credits, trailers and the rest stay
 * off, so the profile looks as before except for the language. The TMDB settings screen keeps
 * showing the stored values ([TmdbSettingsDataStore.rawSettings]).
 */
fun TmdbSettings.withLocalizedText(): TmdbSettings {
    if (language.isBlank() || language.startsWith("en", ignoreCase = true)) return this
    val textOnly = !enabled
    return copy(
        enabled = true,
        modernHomeEnabled = true,
        enrichContinueWatching = if (textOnly) true else enrichContinueWatching,
        useBasicInfo = true,
        useEpisodes = true,
        useArtwork = if (textOnly) false else useArtwork,
        useDetails = if (textOnly) false else useDetails,
        useCredits = if (textOnly) false else useCredits,
        useProductions = if (textOnly) false else useProductions,
        useNetworks = if (textOnly) false else useNetworks,
        useSeasonPosters = if (textOnly) false else useSeasonPosters,
        useTrailers = if (textOnly) false else useTrailers,
        useMoreLikeThis = if (textOnly) false else useMoreLikeThis,
        useCollections = if (textOnly) false else useCollections
    )
}
