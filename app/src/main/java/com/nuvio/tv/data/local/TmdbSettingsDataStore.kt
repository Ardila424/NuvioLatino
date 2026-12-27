package com.nuvio.tv.data.local

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.domain.model.TmdbSettings
import com.nuvio.tv.domain.model.withLocalizedText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

import com.nuvio.tv.LocaleCache
import java.util.Locale

@Singleton
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class TmdbSettingsDataStore @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager
) {
    companion object {
        private const val FEATURE = "tmdb_settings"
        const val TMDB_LANGUAGE_AUTO = "auto"

        fun resolveEffectiveLanguage(stored: String?): String {
            if (stored.isNullOrBlank() || stored.equals(TMDB_LANGUAGE_AUTO, ignoreCase = true)) {
                val appTag = LocaleCache.localeTag.takeIf { it.isNotBlank() && it != LocaleCache.UNSET }
                val systemTag = Locale.getDefault().toLanguageTag()
                return (appTag ?: systemTag).takeIf { it.isNotBlank() && it != "und" } ?: "en"
            }
            return stored
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun store(profileId: Int = profileManager.activeProfileId.value) =
        factory.get(profileId, FEATURE)

    private val enabledKey = booleanPreferencesKey("tmdb_enabled")
    private val modernHomeEnabledKey = booleanPreferencesKey("tmdb_modern_home_enabled")
    private val enrichContinueWatchingKey = booleanPreferencesKey("tmdb_enrich_continue_watching")
    private val languageKey = stringPreferencesKey("tmdb_language")
    private val useArtworkKey = booleanPreferencesKey("tmdb_use_artwork")
    private val useBasicInfoKey = booleanPreferencesKey("tmdb_use_basic_info")
    private val useDetailsKey = booleanPreferencesKey("tmdb_use_details")
    private val useCreditsKey = booleanPreferencesKey("tmdb_use_credits")
    private val useProductionsKey = booleanPreferencesKey("tmdb_use_productions")
    private val useNetworksKey = booleanPreferencesKey("tmdb_use_networks")
    private val useEpisodesKey = booleanPreferencesKey("tmdb_use_episodes")
    private val useSeasonPostersKey = booleanPreferencesKey("tmdb_use_season_posters")
    private val useTrailersKey = booleanPreferencesKey("tmdb_use_trailers")
    private val useMoreLikeThisKey = booleanPreferencesKey("tmdb_use_more_like_this")
    private val useCollectionsKey = booleanPreferencesKey("tmdb_use_collections")

    // Bumped when the app language changes so "match app language" re-resolves even though the
    // stored preference ("auto") did not change and DataStore would not emit again.
    private val appLanguageRevision = MutableStateFlow(0)

    /** The values stored for the active profile, as the TMDB settings screen shows and edits them. */
    val rawSettings: StateFlow<TmdbSettings> = profileManager.activeProfileId.flatMapLatest { pid ->
        combine(factory.get(pid, FEATURE).data, appLanguageRevision) { prefs, _ -> prefs }.map { prefs ->
            val storedLang = prefs[languageKey]
            val effectiveLang = resolveEffectiveLanguage(storedLang)
            TmdbSettings(
                enabled = prefs[enabledKey] ?: false,
                modernHomeEnabled = prefs[modernHomeEnabledKey] ?: false,
                enrichContinueWatching = prefs[enrichContinueWatchingKey] ?: true,
                language = effectiveLang,
                languagePreference = storedLang ?: TMDB_LANGUAGE_AUTO,
                useArtwork = prefs[useArtworkKey] ?: true,
                useBasicInfo = prefs[useBasicInfoKey] ?: true,
                useDetails = prefs[useDetailsKey] ?: true,
                useCredits = prefs[useCreditsKey] ?: true,
                useProductions = prefs[useProductionsKey] ?: true,
                useNetworks = prefs[useNetworksKey] ?: true,
                useEpisodes = prefs[useEpisodesKey] ?: true,
                useSeasonPosters = prefs[useSeasonPostersKey] ?: false,
                useTrailers = prefs[useTrailersKey] ?: true,
                useMoreLikeThis = prefs[useMoreLikeThisKey] ?: true,
                useCollections = prefs[useCollectionsKey] ?: true
            )
        }
    }.stateIn(scope, SharingStarted.Eagerly, TmdbSettings())

    /**
     * The settings the app runs with: [rawSettings] plus TMDB text in the app language, so titles
     * and synopses follow the app language even on profiles that never enabled TMDB.
     */
    val settings: StateFlow<TmdbSettings> = rawSettings
        .map { it.withLocalizedText() }
        .stateIn(scope, SharingStarted.Eagerly, TmdbSettings().withLocalizedText())

    suspend fun setEnabled(enabled: Boolean) {
        store().edit { it[enabledKey] = enabled }
    }

    suspend fun setModernHomeEnabled(enabled: Boolean) {
        store().edit { it[modernHomeEnabledKey] = enabled }
    }

    suspend fun setEnrichContinueWatching(enabled: Boolean) {
        store().edit { it[enrichContinueWatchingKey] = enabled }
    }

    suspend fun setLanguage(language: String) {
        store().edit { it[languageKey] = language.ifBlank { TMDB_LANGUAGE_AUTO } }
    }

    suspend fun onAppLanguageChanged(newAppLanguageTag: String, previousTag: String? = null) {
        store().edit { prefs ->
            val current = prefs[languageKey]
            val previousBase = previousTag?.substringBefore('-')?.lowercase()
            val currentBase = current?.substringBefore('-')?.lowercase()
            val followsPreviousApp = previousBase != null && currentBase == previousBase
            val wasFollowingApp = current == null ||
                current.isBlank() ||
                current.equals(TMDB_LANGUAGE_AUTO, ignoreCase = true) ||
                current.equals("en", ignoreCase = true) ||
                (previousTag != null && current.equals(previousTag, ignoreCase = true)) ||
                followsPreviousApp
            if (wasFollowingApp) {
                prefs[languageKey] = TMDB_LANGUAGE_AUTO
            }
        }
        appLanguageRevision.value += 1
    }

    suspend fun setUseArtwork(enabled: Boolean) {
        store().edit { it[useArtworkKey] = enabled }
    }

    suspend fun setUseBasicInfo(enabled: Boolean) {
        store().edit { it[useBasicInfoKey] = enabled }
    }

    suspend fun setUseDetails(enabled: Boolean) {
        store().edit { it[useDetailsKey] = enabled }
    }

    suspend fun setUseCredits(enabled: Boolean) {
        store().edit { it[useCreditsKey] = enabled }
    }

    suspend fun setUseProductions(enabled: Boolean) {
        store().edit { it[useProductionsKey] = enabled }
    }

    suspend fun setUseNetworks(enabled: Boolean) {
        store().edit { it[useNetworksKey] = enabled }
    }

    suspend fun setUseEpisodes(enabled: Boolean) {
        store().edit { it[useEpisodesKey] = enabled }
    }

    suspend fun setUseSeasonPosters(enabled: Boolean) {
        store().edit { it[useSeasonPostersKey] = enabled }
    }

    suspend fun setUseTrailers(enabled: Boolean) {
        store().edit { it[useTrailersKey] = enabled }
    }

    suspend fun setUseMoreLikeThis(enabled: Boolean) {
        store().edit { it[useMoreLikeThisKey] = enabled }
    }

    suspend fun setUseCollections(enabled: Boolean) {
        store().edit { it[useCollectionsKey] = enabled }
    }
}
