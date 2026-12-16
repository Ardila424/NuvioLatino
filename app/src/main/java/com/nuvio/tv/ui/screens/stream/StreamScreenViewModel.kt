package com.nuvio.tv.ui.screens.stream

import android.content.Context
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.R
import com.nuvio.tv.core.diagnostics.DiagnosticsSnapshotHolder
import com.nuvio.tv.core.diagnostics.StreamScreenSnapshot
import com.nuvio.tv.core.debrid.DebridProviders
import com.nuvio.tv.core.debrid.DebridStreamPresentation
import com.nuvio.tv.core.debrid.DirectDebridResolveResult
import com.nuvio.tv.core.debrid.DirectDebridResolver
import com.nuvio.tv.core.debrid.DirectDebridStreamPreparer
import com.nuvio.tv.core.plugin.PluginManager
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.torrent.TorrentSettings
import com.nuvio.tv.core.torrent.TorrentService
import com.nuvio.tv.core.torrent.TorrentState
import com.nuvio.tv.core.player.StreamAutoPlayPolicy
import com.nuvio.tv.core.player.StreamAutoPlaySelector
import com.nuvio.tv.core.diagnostics.NuvioEvents
import com.nuvio.tv.core.latino.LatinoStreamRanker
import com.nuvio.tv.core.latino.ReleaseGroupLatinoStats
import com.nuvio.tv.core.latino.ReleaseGroupStatsStore
import com.nuvio.tv.core.tracking.TrackingMediaKind
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.core.tracking.TrackingScrobbleCoordinator
import com.nuvio.tv.core.tracking.buildTrackingMediaReference
import com.nuvio.tv.core.util.AppLanguage
import com.nuvio.tv.core.util.parseRuntimeMinutes
import com.nuvio.tv.core.util.withAppLocale
import com.nuvio.tv.core.streams.StreamAudioProbeResult
import com.nuvio.tv.core.streams.StreamAudioProbeService
import com.nuvio.tv.core.tmdb.TmdbService
import java.util.concurrent.ConcurrentHashMap
import com.nuvio.tv.core.debrid.StreamTextSizeParser
import com.nuvio.tv.core.streams.AudioProbeCachePolicy
import com.nuvio.tv.core.streams.NativeStreamBadgeDetector
import com.nuvio.tv.core.streams.StreamBadgePresentation
import com.nuvio.tv.core.streams.YouTubeStreamResolver
import com.nuvio.tv.data.local.PlayerPreference
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.PlayerSettingsDataStore
import com.nuvio.tv.data.local.StreamAutoPlayMode
import com.nuvio.tv.data.local.StreamBadgeSettingsDataStore
import com.nuvio.tv.data.local.StreamLinkCacheDataStore
import com.nuvio.tv.data.local.BingeGroupCacheDataStore
import com.nuvio.tv.data.mediaserver.ServerPlayback
import com.nuvio.tv.data.mediaserver.ServerPlaybackTarget
import com.nuvio.tv.data.mediaserver.ServerStreams
import com.nuvio.tv.data.mediaserver.serverPlaybackMessageRes
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBadge
import com.nuvio.tv.domain.model.Video
import com.nuvio.tv.domain.model.StreamDebridCacheState
import com.nuvio.tv.domain.model.enabledAddons
import com.nuvio.tv.ui.components.StreamDisplayBadges
import com.nuvio.tv.ui.components.displayBadges
import com.nuvio.tv.ui.components.hasVerifiedLatinoBadge
import com.nuvio.tv.ui.screens.player.LatinoAudioHints
import com.nuvio.tv.domain.model.flattenInSearchOrder
import com.nuvio.tv.domain.repository.AddonRepository
import com.nuvio.tv.domain.repository.MetaRepository
import com.nuvio.tv.domain.repository.StreamRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import com.nuvio.tv.ui.components.SourceChipItem
import com.nuvio.tv.ui.components.SourceChipStatus
import com.nuvio.tv.ui.screens.player.AutoPlayResolveAttempt
import com.nuvio.tv.ui.screens.player.SourceFallbackHandoff
import com.nuvio.tv.ui.screens.player.StreamSidecarSubtitles
import com.nuvio.tv.ui.screens.player.nextSourceFallbackCandidate
import com.nuvio.tv.ui.screens.player.resolveWithSourceFallback
import com.nuvio.tv.ui.util.localizedGenreLabel
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import javax.inject.Inject

private const val TAG = "StreamScreenViewModel"
private const val DIRECT_AUTOPLAY_HARD_TIMEOUT_MS = 60_000L
private const val STREAM_FILTER_PAGE_SIZE = 100
private const val BATCH_PROBE_COUNT = 12
private const val REAL_DEBRID_BATCH_PROBE_COUNT = 6

/** Real network verifications allowed per "Verificar más" click. */
private const val VERIFY_MORE_BUDGET = 8
private const val REAL_DEBRID_VERIFY_MORE_BUDGET = 4
private const val NO_AUDIO_DATA_BADGE = "❔ Sin datos de audio"
private const val BATCH_PROBE_CONCURRENCY = 2
private const val FOCUS_PROBE_DELAY_MS = 1_200L
private const val INVARIANTS_DEBOUNCE_MS = 500L
private const val BADGE_PUBLISH_INTERVAL_MS = 400L

@HiltViewModel
class StreamScreenViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val streamRepository: StreamRepository,
    private val addonRepository: AddonRepository,
    private val pluginManager: PluginManager,
    private val metaRepository: MetaRepository,
    private val playerSettingsDataStore: PlayerSettingsDataStore,
    private val streamLinkCacheDataStore: StreamLinkCacheDataStore,
    private val streamBadgePresentation: StreamBadgePresentation,
    streamBadgeSettingsDataStore: StreamBadgeSettingsDataStore,
    private val bingeGroupCacheDataStore: BingeGroupCacheDataStore,
    private val torrentSettings: TorrentSettings,
    private val watchProgressRepository: WatchProgressRepository,
    private val trackingScrobbleCoordinator: TrackingScrobbleCoordinator,
    private val directDebridResolver: DirectDebridResolver,
    private val directDebridStreamPreparer: DirectDebridStreamPreparer,
    private val debridStreamPresentation: DebridStreamPresentation,
    private val youTubeStreamResolver: YouTubeStreamResolver,
    private val externalPlaybackTracker: com.nuvio.tv.core.player.ExternalPlaybackTracker,
    val rewatchConsentRepository: com.nuvio.tv.data.simkl.SimklRewatchConsentRepository,
    private val subtitleRepository: com.nuvio.tv.domain.repository.SubtitleRepository,
    private val subtitleFileCache: com.nuvio.tv.core.player.SubtitleFileCache,
    private val torrentService: TorrentService,
    private val usenetSourceSettings: com.nuvio.tv.core.usenet.UsenetSourceSettings,
    private val serverStreams: ServerStreams,
    private val serverPlayback: ServerPlayback,
    private val streamAudioProbeService: StreamAudioProbeService,
    private val releaseGroupStats: ReleaseGroupStatsStore,
    private val verdictFeedbackDataStore: com.nuvio.tv.data.local.VerdictFeedbackDataStore,
    private val diagnosticsSnapshotHolder: DiagnosticsSnapshotHolder,
    private val tmdbService: TmdbService,
    party: com.nuvio.tv.core.party.PartyRepository,
    profileManager: com.nuvio.tv.core.profile.ProfileManager,
    savedStateHandle: SavedStateHandle
) : ViewModel() {
    private var autoPlayHandledForSession = false
    private var directAutoPlayModeInitializedForSession = false
    private var directAutoPlayFlowEnabledForSession = false

    /** The add-ons the auto source selection picked from, so its fallback picks by the same rules. */
    private var autoPlayInstalledAddonNames: Set<String> = emptySet()
    private var isTorrentStreamStarted = false
    private var streamLoadJob: Job? = null
    private var streamLoadScope: kotlinx.coroutines.CoroutineScope? = null
    private var streamLoadCompleted = false
    private val usenetPrefetchOwner = Any()
    private var usenetSelectionStarted = false
    private var sourceChipErrorDismissJob: Job? = null
    private var pendingCacheSaveJob: Job? = null
    private var streamBadgePresentationJob: Job? = null
    private var streamFilterExpandJob: Job? = null
    private var streamFilterFullList: List<Stream> = emptyList()
    private var streamBadgePresentationRequestId = 0L
    private var badgedAddonNames: Set<String> = emptySet()
    private var playbackMetaVideos: List<Video>? = null
    private var streamFocusProbeJob: Job? = null
    private val probedStreamKeys = ConcurrentHashMap.newKeySet<String>()
    /** Cache keys already re-checked by "Verificar más" in this session (each is forced once). */
    private val forcedThisSession = ConcurrentHashMap.newKeySet<String>()
    private var batchProbeStarted = false
    private var batchProbeJob: Job? = null
    private val batchProbeSemaphore = Semaphore(BATCH_PROBE_CONCURRENCY)
    private var latinAlternativeTitles: List<String> = emptyList()
    private var releaseGroupStatsSnapshot: Map<String, ReleaseGroupLatinoStats.GroupStat> = emptyMap()
    private val inheritedPackKeys = ConcurrentHashMap.newKeySet<String>()
    private var previousEpisodeReleaseGroup: String? = null
    private var previousEpisodeInfoHash: String? = null
    @Volatile
    private var groupDuplicatesEnabled: Boolean = true
    @Volatile
    private var lastUngroupedFilteredCount: Int = 0
    @Volatile
    private var lastDisplayedGroups: List<StreamGroup> = emptyList()

    @Volatile
    private var latinoFeaturesEnabled: Boolean = AppLanguage.isSpanish()

    private val embeddedStreamGroupName: String by lazy {
        context.getString(R.string.stream_embedded_group)
    }
    private val embeddedStreamFallbackName: String by lazy {
        context.getString(R.string.stream_embedded_fallback_name)
    }

    private val videoId: String = savedStateHandle["videoId"] ?: ""
    private val contentType: String = savedStateHandle["contentType"] ?: ""
    private val title: String = savedStateHandle["title"] ?: ""
    private val poster: String? = savedStateHandle.getOptionalString("poster")
    private val backdrop: String? = savedStateHandle.getOptionalString("backdrop")
    private val logo: String? = savedStateHandle.getOptionalString("logo")
    private val season: Int? = savedStateHandle.get<String>("season")?.toIntOrNull()
    private val episode: Int? = savedStateHandle.get<String>("episode")?.toIntOrNull()
    private val episodeName: String? = savedStateHandle.getOptionalString("episodeName")
    private val runtime: Int? = savedStateHandle.get<String>("runtime")?.toIntOrNull()
    private val genres: String? = savedStateHandle.getOptionalString("genres")
        ?.let { localizeGenreString(context, it) }
    private val year: String? = savedStateHandle.getOptionalString("year")
    private val contentId: String? = savedStateHandle.getOptionalString("contentId")
    private val contentName: String? = savedStateHandle.getOptionalString("contentName")
    private val contentLanguage: String? = savedStateHandle.getOptionalString("contentLanguage")
    private val playbackProfileId: Int = savedStateHandle.get<String>("profileId")?.toIntOrNull()
        ?: profileManager.activeProfileId.value
    private val manualSelection: Boolean = savedStateHandle.get<String>("manualSelection")
        ?.toBooleanStrictOrNull()
        ?: false
    private val streamCacheKey: String = "${contentType.lowercase()}|$videoId"
    private val partyKey: String = com.nuvio.tv.core.party.partyMediaKey(
        metaType = contentType,
        metaId = contentId ?: videoId.substringBefore(":"),
        season = season,
        episode = episode
    )

    val partySource: StateFlow<com.nuvio.tv.core.party.PartySource?> = party.state
        .map { state -> state.party?.media?.takeIf { it.key == partyKey }?.source }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val sharedStream: StateFlow<SharedStream?> = combine(party.state, party.sharedStream) { state, stream ->
        val current = state.party
        if (current == null || current.isHost || stream == null || stream.mediaKey != partyKey) {
            null
        } else {
            SharedStream(
                hostName = current.member(current.hostMemberId)?.displayName.orEmpty(),
                stream = stream.toStream()
            )
        }
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _uiState = MutableStateFlow(
        StreamScreenUiState(
            videoId = videoId,
            contentType = contentType,
            title = title,
            poster = poster,
            backdrop = backdrop,
            logo = logo,
            season = season,
            episode = episode,
            episodeName = episodeName,
            runtime = runtime,
            genres = genres,
            year = year
        )
    )
    val uiState: StateFlow<StreamScreenUiState> = _uiState.asStateFlow()
    val watchProgress = run {
        val id = contentId ?: videoId.substringBefore(":")
        if (season != null && episode != null) {
            watchProgressRepository.getEpisodeProgress(id, season, episode, playbackProfileId)
        } else {
            watchProgressRepository.getProgress(id, playbackProfileId)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val streamBadgeSettings = streamBadgeSettingsDataStore.settings

    val playerPreference = playerSettingsDataStore.playerSettings
        .map { it.playerPreference }
        .distinctUntilChanged()

    val p2pEnabled = torrentSettings.settings
        .map { it.p2pEnabled }
        .distinctUntilChanged()

    fun enableP2p() = torrentSettings.setP2pEnabled(true)

    private inline fun updateUiStateIfChanged(
        transform: (StreamScreenUiState) -> StreamScreenUiState
    ) {
        _uiState.update { state ->
            val next = transform(state)
            if (next == state) state else next
        }
    }

    private fun scheduleStreamBadgePresentation(groups: List<AddonStreams>) {
        // Only process addon groups that haven't been badged yet
        val newGroups = groups.filter { it.addonName !in badgedAddonNames }
        if (newGroups.isEmpty()) return

        // Don't cancel a running job — let it finish its current addons.
        // After it completes, it will check for any new addons that arrived.
        if (streamBadgePresentationJob?.isActive == true) return

        streamBadgePresentationJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            // Skip rebuilding stream lists only when neither custom rules nor
            // native Latino badges/probes are active.
            if (!streamBadgePresentation.hasActiveFilters() && !latinoFeaturesEnabled) {
                badgedAddonNames = badgedAddonNames + newGroups.map { it.addonName }.toSet()
                return@launch
            }
            var pending = newGroups
            // Badging still runs in small chunks (cancellable, early cards first), but the result is
            // published at most every BADGE_PUBLISH_INTERVAL_MS. Publishing per 5-stream chunk re-copied,
            // re-sorted and re-rendered the whole ~670-stream list ~135 times: ~25 s of CPU and GC churn
            // on the TV, which is what made scrolling stutter for the first 40-50 s.
            val unpublished = LinkedHashMap<String, Stream>()
            var lastPublishNanos = 0L
            while (pending.isNotEmpty()) {
                val allNewStreams = pending.flatMap { it.streams }
                val chunks = allNewStreams.chunked(5)
                for ((chunkIndex, chunk) in chunks.withIndex()) {
                    ensureActive()
                    val chunkGroup = AddonStreams(addonName = "", addonLogo = null, streams = chunk)
                    val badgedChunk = streamBadgePresentation.apply(listOf(chunkGroup), latinTitles = latinAlternativeTitles)
                        .firstOrNull()?.streams ?: chunk
                    val annotatedChunk = annotateSameSourceBadges(badgedChunk)
                    ensureActive()
                    annotatedChunk.forEach { unpublished[it.badgeMergeKey()] = it }
                    val isLastChunk = chunkIndex == chunks.lastIndex
                    val sinceLastPublishMs = (System.nanoTime() - lastPublishNanos) / 1_000_000L
                    if (!isLastChunk && lastPublishNanos != 0L && sinceLastPublishMs < BADGE_PUBLISH_INTERVAL_MS) {
                        continue
                    }
                    val badgedByKey: Map<String, Stream> = HashMap(unpublished)
                    unpublished.clear()
                    lastPublishNanos = System.nanoTime()
                    updateUiStateIfChanged { state ->
                        val updatedAddonStreams = state.addonStreams.map { group ->
                            group.copy(
                                streams = group.streams.map { stream ->
                                    badgedByKey[stream.badgeMergeKey()] ?: stream
                                }
                            )
                        }
                        val updatedAllStreams = updatedAddonStreams.flattenInSearchOrder()
                        val fullGrouped = computeGroupedDisplay(
                            allStreams = updatedAllStreams,
                            addonFilter = state.selectedAddonFilter,
                            quickFilter = state.selectedQuickFilter,
                            sortMode = state.selectedSortMode
                        )
                        lastUngroupedFilteredCount = fullGrouped.ungroupedCount
                        lastDisplayedGroups = fullGrouped.groups
                        streamFilterFullList = fullGrouped.primaries
                        val pageEnd = state.filteredStreams.size
                            .coerceAtLeast(STREAM_FILTER_PAGE_SIZE.coerceAtMost(fullGrouped.primaries.size))
                            .coerceAtMost(fullGrouped.primaries.size)
                        state.copy(
                            addonStreams = updatedAddonStreams,
                            allStreams = updatedAllStreams,
                            displayBadgesByKey = recomputeDisplayBadgesWithPrimaries(
                                prevMap = state.displayBadgesByKey,
                                prevStreams = state.allStreams,
                                updatedAllStreams = updatedAllStreams,
                                groups = fullGrouped.groups
                            ),
                            filteredStreams = if (pageEnd >= fullGrouped.primaries.size) fullGrouped.primaries
                                else fullGrouped.primaries.subList(0, pageEnd),
                            duplicateAlternatesByPrimaryKey = fullGrouped.alternatesByKey
                        )
                    }
                }
                // Mark processed addons as done
                badgedAddonNames = badgedAddonNames + pending.map { it.addonName }.toSet()
                // Check if new addons arrived while we were processing
                val currentAddons = _uiState.value.addonStreams
                pending = currentAddons.filter { it.addonName !in badgedAddonNames }
            }
            scheduleInvariantsAndChipCounts()
            applyCachedVerdicts()
            maybeStartBatchProbe()
        }
    }

    private fun refreshBadgesWithLatinTitles() {
        if (!latinoFeaturesEnabled) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            val currentAddons = _uiState.value.addonStreams
            if (currentAddons.isEmpty()) return@launch
            val badgedAddons = streamBadgePresentation.apply(currentAddons, latinTitles = latinAlternativeTitles)
                .map { group -> group.copy(streams = annotateSameSourceBadges(group.streams)) }
            val updatedAllStreams = badgedAddons.flatMap { it.streams }
            updateUiStateIfChanged { state ->
                val fullGrouped = computeGroupedDisplay(
                    allStreams = updatedAllStreams,
                    addonFilter = state.selectedAddonFilter,
                    quickFilter = state.selectedQuickFilter,
                    sortMode = state.selectedSortMode
                )
                lastUngroupedFilteredCount = fullGrouped.ungroupedCount
                lastDisplayedGroups = fullGrouped.groups
                streamFilterFullList = fullGrouped.primaries
                val pageEnd = state.filteredStreams.size
                    .coerceAtLeast(STREAM_FILTER_PAGE_SIZE.coerceAtMost(fullGrouped.primaries.size))
                    .coerceAtMost(fullGrouped.primaries.size)
                state.copy(
                    addonStreams = badgedAddons,
                    allStreams = updatedAllStreams,
                    displayBadgesByKey = recomputeDisplayBadgesWithPrimaries(
                        prevMap = state.displayBadgesByKey,
                        prevStreams = state.allStreams,
                        updatedAllStreams = updatedAllStreams,
                        groups = fullGrouped.groups
                    ),
                    filteredStreams = if (pageEnd >= fullGrouped.primaries.size) fullGrouped.primaries
                        else fullGrouped.primaries.subList(0, pageEnd),
                    duplicateAlternatesByPrimaryKey = fullGrouped.alternatesByKey
                )
            }
            scheduleInvariantsAndChipCounts()
            applyCachedVerdicts()
            maybeStartBatchProbe()
        }
    }

    private fun onStreamFocused(stream: Stream) {
        streamFocusProbeJob?.cancel()
        if (!latinoFeaturesEnabled) return
        // 1080p cards are promoted from their explicit release markers
        // (Lat/Latino/MX) without any debrid call. Focus probing stays REMUX
        // only, where reading the real file header is worth the API cost.
        if (!NativeStreamBadgeDetector.isRemux(stream)) return
        if (!stream.isSafeToProbe() && !stream.isUnknownCacheTorbox()) return
        val key = stream.badgeMergeKey()
        if (probedStreamKeys.contains(key)) return

        streamFocusProbeJob = viewModelScope.launch {
            delay(FOCUS_PROBE_DELAY_MS)
            ensureActive()
            when (val result = streamAudioProbeService.probeStreamAudio(stream, season, episode, origin = "focus")) {
                is StreamAudioProbeResult.Success -> {
                    probedStreamKeys.add(key)
                    if (!result.fromCache) {
                        recordReleaseGroupStat(stream, result.hasLatino)
                    }
                    applyProbedStreamResult(stream, result)
                }
                StreamAudioProbeResult.Inconclusive -> {
                    // Remember inconclusive results too: re-probing them on every
                    // focus event wastes debrid quota for no new information.
                    probedStreamKeys.add(key)
                    applyInconclusiveProbe(stream)
                }
                is StreamAudioProbeResult.RateLimited -> Unit
            }
        }
    }

    /**
     * Verifies the audio of the top Remux streams as soon as the list loads,
     * so "at a glance" Latino verification is ready without waiting for focus.
     * Runs at most once per stream list load; a bounded semaphore protects
     * debrid accounts from a burst of probe requests.
     */
    private fun maybeStartBatchProbe() {
        if (!latinoFeaturesEnabled) return
        if (batchProbeStarted) return
        val allStreams = _uiState.value.allStreams
        if (allStreams.isEmpty()) return
        batchProbeStarted = true
        val ordered = balancedRemuxCandidates(allStreams)
        val candidates = ordered.take(batchLimitFor(ordered, BATCH_PROBE_COUNT, REAL_DEBRID_BATCH_PROBE_COUNT))
        val providerLabel = candidates.firstOrNull()?.let {
            it.clientResolve?.service ?: if (!it.getStreamUrl().isNullOrBlank()) "http" else "debrid"
        } ?: "none"
        NuvioEvents.emit("batch_start", "count" to candidates.size, "provider" to providerLabel)
        batchProbeJob = viewModelScope.launch { runBatchProbe(candidates, origin = "batch") }
    }

    private fun batchLimitFor(candidates: List<Stream>, defaultLimit: Int, realDebridLimit: Int): Int {
        val usesRealDebrid = candidates.isNotEmpty() && candidates.all {
            DebridProviders.REAL_DEBRID_ID.equals(it.clientResolve?.service, ignoreCase = true)
        }
        return if (usesRealDebrid) realDebridLimit else defaultLimit
    }

    /**
     * REMUX candidates ordered so 4K and 1080p both get a share. Sorting by size
     * alone let the huge 4K files fill every slot and 1080p REMUX never got probed.
     * Spanish/Multi markers come first within each resolution group (no network).
     */
    private fun balancedRemuxCandidates(streams: List<Stream>): List<Stream> {
        val ordering = compareByDescending<Stream> {
            LatinoStreamRanker.remuxProbeScore(
                stream = it,
                latinTitles = latinAlternativeTitles,
                stats = releaseGroupStatsSnapshot,
                isInheritedPack = inheritedPackKeys.contains(it.badgeMergeKey())
            )
        }.thenByDescending { StreamTextSizeParser.effectiveSizeBytes(it) ?: 0L }
        val remux = streams.filter { NativeStreamBadgeDetector.isRemux(it) && it.isSafeToProbe() }
        val uhd = remux.filter { NativeStreamBadgeDetector.is4K(it) }.sortedWith(ordering)
        val other = remux.filterNot { NativeStreamBadgeDetector.is4K(it) }.sortedWith(ordering)
        return buildList {
            val max = maxOf(uhd.size, other.size)
            for (i in 0 until max) {
                uhd.getOrNull(i)?.let { add(it) }
                other.getOrNull(i)?.let { add(it) }
            }
        }
    }

    /** Probe state for a stream: already has a file or name verdict badge. */
    private fun Stream.hasLatinoVerdict(): Boolean =
        LatinoStreamRanker.hasVerifiedLatinoBadge(this) || LatinoStreamRanker.isVerifiedNoLatino(this)

    private fun Stream.hasFileProbeVerdict(): Boolean =
        badges.any {
            (it.name.contains("LATINO (Verificado)") && it.tagStyle != "latino-name") ||
                it.name.startsWith("🚫 Sin Latino") ||
                it.name == NO_AUDIO_DATA_BADGE
        }

    /**
     * Debrid providers may add an uncached torrent to the account while
     * resolving it. TorBox is safe (addOnlyIfCached), but Real-Debrid and
     * Premiumize can start caching a multi-GB REMUX, and addon proxy URLs
     * marked `[TB⬇]` can trigger uncached additions on the addon backend.
     * Only probe cached streams or non-debrid direct URLs.
     */
    private fun Stream.isSafeToProbe(): Boolean {
        if (NativeStreamBadgeDetector.hasUncachedDebridMarker(this)) return false
        val resolve = clientResolve ?: return true
        if (!resolve.type.equals("debrid", ignoreCase = true)) return true
        return resolve.isCached == true || debridCacheStatus?.state == StreamDebridCacheState.CACHED
    }

    /**
     * TorBox streams whose cache state is still unknown. TorBox only adds torrents
     * that are already cached when resolving, so a focus probe cannot grow the
     * account. Real-Debrid and Premiumize stay blocked until the cache is confirmed.
     */
    private fun Stream.isUnknownCacheTorbox(): Boolean {
        if (NativeStreamBadgeDetector.hasUncachedDebridMarker(this)) return false
        val resolve = clientResolve ?: return false
        if (!resolve.type.equals("debrid", ignoreCase = true)) return false
        if (!DebridProviders.TORBOX_ID.equals(resolve.service, ignoreCase = true)) return false
        return resolve.isCached != false && debridCacheStatus?.state != StreamDebridCacheState.NOT_CACHED
    }

    /**
     * Probes the next batch of REMUX sources on demand from the "Verify more"
     * action. Only REMUX is probed: 1080p sources are numerous and probing them
     * would burn through debrid quota for very little extra Latino coverage.
     */
    fun setLatinoFeaturesEnabled(enabled: Boolean) {
        if (latinoFeaturesEnabled == enabled) return
        latinoFeaturesEnabled = enabled
        if (!enabled) {
            batchProbeJob?.cancel()
            batchProbeJob = null
            streamFocusProbeJob?.cancel()
            streamFocusProbeJob = null
            batchProbeStarted = false
        } else {
            batchProbeStarted = false
            maybeStartBatchProbe()
        }
    }

    fun probeMoreStreams() {
        if (!latinoFeaturesEnabled) return
        if (batchProbeJob?.isActive == true) return
        if (_uiState.value.allStreams.isEmpty()) return
        batchProbeJob = viewModelScope.launch {
            // 1) Stored verdicts first: free, no API call.
            applyCachedVerdicts()
            // 2) Stop early if the best tier already has a verified Latino stream.
            if (hasBestTierLatinoVerified(_uiState.value.allStreams)) return@launch
            // 3) Budgeted real checks. Each stream is forced at most once per session.
            val ranked = rankLatinoRemux(_uiState.value.allStreams)
                .filter { !it.hasLatinoVerdict() && !forcedThisSession.contains(AudioProbeCachePolicy.cacheKey(it)) }
            val candidates = ranked.take(batchLimitFor(ranked, VERIFY_MORE_BUDGET, REAL_DEBRID_VERIFY_MORE_BUDGET))
            if (candidates.isEmpty()) return@launch
            candidates.forEach { forcedThisSession.add(AudioProbeCachePolicy.cacheKey(it)) }
            val providerLabel = candidates.firstOrNull()?.let {
                it.clientResolve?.service ?: if (!it.getStreamUrl().isNullOrBlank()) "http" else "debrid"
            } ?: "none"
            NuvioEvents.emit("batch_start", "count" to candidates.size, "provider" to providerLabel)
            runBatchProbe(candidates, forceRefresh = true, stopOnBestTier = true, origin = "more")
        }
    }

    /** Applies stored Latino verdicts to REMUX rows in one batch without touching the network. */
    private suspend fun applyCachedVerdicts() {
        val updates = HashMap<String, Pair<List<StreamBadge>, Boolean>>()
        _uiState.value.allStreams
            .filter { NativeStreamBadgeDetector.isRemux(it) && !it.hasFileProbeVerdict() }
            .forEach { stream ->
                val cached = streamAudioProbeService.cachedProbeResult(stream)
                if (cached is StreamAudioProbeResult.Success) {
                    probedStreamKeys.add(stream.badgeMergeKey())
                    inheritedPackKeys.remove(stream.badgeMergeKey())
                    updates[stream.badgeMergeKey()] = buildProbeBadges(cached) to cached.hasLatino
                } else if (cached is StreamAudioProbeResult.Inconclusive && !stream.hasLatinoVerdict()) {
                    updates[stream.badgeMergeKey()] = listOf(noAudioDataBadge()) to false
                } else if (cached == null && season != null && !stream.hasLatinoVerdict()) {
                    val inherited = streamAudioProbeService.inheritedPackResult(stream, season)
                    if (inherited != null && inherited.hasLatino) {
                        inheritedPackKeys.add(stream.badgeMergeKey())
                        updates[stream.badgeMergeKey()] = listOf(inheritedLatinoBadge()) to true
                    }
                }
            }
        if (updates.isEmpty()) return
        replaceProbeBadgesBatch(updates)
    }

    /** Ranking for Latino REMUX: 4K first, then Spanish/Multi markers, then size. */
    private fun rankLatinoRemux(streams: List<Stream>): List<Stream> =
        streams
            .filter { NativeStreamBadgeDetector.isRemux(it) && it.isSafeToProbe() }
            .sortedWith(
                compareByDescending<Stream> { NativeStreamBadgeDetector.is4K(it) }
                    .thenByDescending {
                        LatinoStreamRanker.remuxProbeScore(
                            stream = it,
                            latinTitles = latinAlternativeTitles,
                            stats = releaseGroupStatsSnapshot,
                            isInheritedPack = inheritedPackKeys.contains(it.badgeMergeKey())
                        )
                    }
                    .thenByDescending { StreamTextSizeParser.effectiveSizeBytes(it) ?: 0L }
            )
            .distinctBy { AudioProbeCachePolicy.cacheKey(it) }

    /** True when a verified Latino REMUX exists at the best resolution present (4K if any, else 1080p). */
    private fun hasBestTierLatinoVerified(streams: List<Stream>): Boolean {
        val remux = streams.filter { NativeStreamBadgeDetector.isRemux(it) }
        val has4k = remux.any { NativeStreamBadgeDetector.is4K(it) }
        return remux.any { stream ->
            NativeStreamBadgeDetector.is4K(stream) == has4k &&
                LatinoStreamRanker.hasVerifiedLatinoBadge(stream)
        }
    }

    private suspend fun runBatchProbe(
        candidates: List<Stream>,
        forceRefresh: Boolean = false,
        stopOnBestTier: Boolean = false,
        origin: String = "batch"
    ) {
        // Real concurrency: launch the candidates and let the semaphore cap
        // in-flight probes at BATCH_PROBE_CONCURRENCY.
        val stoppedByRateLimit = java.util.concurrent.atomic.AtomicBoolean(false)
        val stoppedByBestTier = java.util.concurrent.atomic.AtomicBoolean(false)
        val probedCount = java.util.concurrent.atomic.AtomicInteger(0)
        val latinoCount = java.util.concurrent.atomic.AtomicInteger(0)
        try {
            kotlinx.coroutines.coroutineScope {
                candidates.forEach { stream ->
                    launch {
                        if (stoppedByRateLimit.get()) return@launch
                        if (stopOnBestTier && hasBestTierLatinoVerified(_uiState.value.allStreams)) {
                            stoppedByBestTier.set(true)
                            return@launch
                        }
                        val key = stream.badgeMergeKey()
                        if (!forceRefresh && probedStreamKeys.contains(key)) return@launch
                        batchProbeSemaphore.withPermit {
                            if (stoppedByRateLimit.get()) return@withPermit
                            if (stopOnBestTier && hasBestTierLatinoVerified(_uiState.value.allStreams)) {
                                stoppedByBestTier.set(true)
                                return@withPermit
                            }
                            ensureActive()
                            val result = streamAudioProbeService.probeStreamAudio(
                                stream, season, episode, forceRefresh, origin = origin
                            )
                            when (result) {
                                is StreamAudioProbeResult.Success -> {
                                    probedCount.incrementAndGet()
                                    if (result.hasLatino) latinoCount.incrementAndGet()
                                    probedStreamKeys.add(key)
                                    if (!result.fromCache) {
                                        recordReleaseGroupStat(stream, result.hasLatino)
                                    }
                                    applyProbedStreamResult(stream, result)
                                }
                                StreamAudioProbeResult.Inconclusive -> {
                                    probedCount.incrementAndGet()
                                    probedStreamKeys.add(key)
                                    applyInconclusiveProbe(stream)
                                }
                                is StreamAudioProbeResult.RateLimited -> {
                                    Log.d(
                                        TAG,
                                        "Batch probe paused: HTTP ${result.httpCode} (cooldown ${result.retryAfterMs}ms)"
                                    )
                                    stoppedByRateLimit.set(true)
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            val stoppedBy = when {
                stoppedByRateLimit.get() -> "rate_limit"
                stoppedByBestTier.get() -> "best_tier"
                else -> "done"
            }
            NuvioEvents.emit(
                "batch_end",
                "probed" to probedCount.get(),
                "latino" to latinoCount.get(),
                "stoppedBy" to stoppedBy
            )
        }
    }

    fun explainVerdict(stream: Stream) {
        val hasAlternates = !_uiState.value.duplicateAlternatesByPrimaryKey[stream.badgeMergeKey()].isNullOrEmpty()
        if (!latinoFeaturesEnabled && !hasAlternates) return
        viewModelScope.launch {
            val cached = streamAudioProbeService.cachedProbeResult(stream)
            val inherited = if (cached == null) {
                streamAudioProbeService.inheritedPackResult(stream, season)
            } else {
                null
            }
            val stats = runCatching { releaseGroupStats.snapshot() }
                .getOrDefault(releaseGroupStatsSnapshot)
            releaseGroupStatsSnapshot = stats
            val explanation = VerdictExplainer.explain(
                stream = stream,
                cached = cached,
                inherited = inherited,
                latinTitles = latinAlternativeTitles,
                groupStats = stats,
                inconclusiveReason = streamAudioProbeService.lastInconclusiveReason(stream)
            )
            updateUiStateIfChanged {
                it.copy(
                    verdictExplanation = explanation,
                    verdictExplanationStream = stream,
                    verdictReprobeInProgress = false
                )
            }
        }
    }

    fun dismissVerdict() {
        updateUiStateIfChanged {
            it.copy(
                verdictExplanation = null,
                verdictExplanationStream = null,
                verdictReprobeInProgress = false
            )
        }
    }

    fun reprobe(stream: Stream) {
        if (!latinoFeaturesEnabled) return
        if (!stream.isSafeToProbe()) return
        if (_uiState.value.verdictReprobeInProgress) return
        viewModelScope.launch {
            updateUiStateIfChanged { it.copy(verdictReprobeInProgress = true) }
            try {
                val result = streamAudioProbeService.probeStreamAudio(
                    stream = stream,
                    season = season,
                    episode = episode,
                    forceRefresh = true,
                    origin = "explain"
                )
                val key = stream.badgeMergeKey()
                when (result) {
                    is StreamAudioProbeResult.Success -> {
                        probedStreamKeys.add(key)
                        if (!result.fromCache) {
                            recordReleaseGroupStat(stream, result.hasLatino)
                        }
                        applyProbedStreamResult(stream, result)
                    }
                    StreamAudioProbeResult.Inconclusive -> {
                        probedStreamKeys.add(key)
                        applyInconclusiveProbe(stream)
                    }
                    is StreamAudioProbeResult.RateLimited -> Unit
                }
                if (_uiState.value.verdictExplanationStream?.badgeMergeKey() == key) {
                    val refreshedCached = streamAudioProbeService.cachedProbeResult(stream)
                    val refreshedInherited = if (refreshedCached == null) {
                        streamAudioProbeService.inheritedPackResult(stream, season)
                    } else {
                        null
                    }
                    val stats = runCatching { releaseGroupStats.snapshot() }
                        .getOrDefault(releaseGroupStatsSnapshot)
                    releaseGroupStatsSnapshot = stats
                    val refreshed = VerdictExplainer.explain(
                        stream = _uiState.value.allStreams.firstOrNull { it.badgeMergeKey() == key } ?: stream,
                        cached = refreshedCached,
                        inherited = refreshedInherited,
                        latinTitles = latinAlternativeTitles,
                        groupStats = stats,
                        inconclusiveReason = streamAudioProbeService.lastInconclusiveReason(stream)
                    )
                    updateUiStateIfChanged {
                        it.copy(
                            verdictExplanation = refreshed,
                            verdictReprobeInProgress = false
                        )
                    }
                } else {
                    updateUiStateIfChanged { it.copy(verdictReprobeInProgress = false) }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Reprobe failed: ${e.message}")
                updateUiStateIfChanged { it.copy(verdictReprobeInProgress = false) }
            }
        }
    }

    fun reportWrongVerdict(stream: Stream, userSays: String) {
        val explanation = _uiState.value.verdictExplanation
        val verdictName = explanation?.level?.name ?: "UNKNOWN"
        val provenanceName = explanation?.provenance?.name ?: "NONE"
        viewModelScope.launch {
            runCatching {
                verdictFeedbackDataStore.record(
                    stream = stream,
                    verdict = verdictName,
                    userSays = userSays,
                    provenance = provenanceName
                )
            }
            NuvioEvents.emit(
                "verdict_feedback",
                "k" to NuvioEvents.streamKey(stream),
                "verdict" to verdictName,
                "userSays" to userSays,
                "provenance" to provenanceName
            )
            dismissVerdict()
            scheduleInvariantsAndChipCounts()
        }
    }

    private fun recordReleaseGroupStat(stream: Stream, hasLatino: Boolean) {
        val group = ReleaseGroupLatinoStats.groupOf(stream) ?: return
        val cacheKey = AudioProbeCachePolicy.cacheKey(stream)
        releaseGroupStats.record(group, cacheKey, hasLatino)
        NuvioEvents.emit(
            "group_stats_update",
            "group" to group,
            "hasLatino" to hasLatino
        )
    }

    private fun applyProbedStreamResult(stream: Stream, result: StreamAudioProbeResult.Success) {
        val newBadges = buildProbeBadges(result)
        replaceProbeBadges(stream.badgeMergeKey(), newBadges, dropMulti = result.hasLatino)
    }

    private fun buildProbeBadges(result: StreamAudioProbeResult.Success): List<StreamBadge> {
        val newBadges = mutableListOf<StreamBadge>()
        if (result.hasLatino) {
            newBadges += StreamBadge(
                name = "🇲🇽 LATINO (Verificado)",
                tagColor = "#059669",
                textColor = "#FFFFFF",
                borderColor = "#10B981"
            )
        } else if (result.detectedLanguages.isNotEmpty()) {
            val langsSummary = result.detectedLanguages.take(3).joinToString(", ") { it.uppercase() }
            val label = if (langsSummary.isNotBlank()) "🚫 Sin Latino ($langsSummary)" else "🚫 Sin Latino"
            newBadges += StreamBadge(
                name = label,
                tagColor = "#4B5563",
                textColor = "#D1D5DB",
                borderColor = "#6B7280"
            )
        }
        if (result.hasCastellano) {
            newBadges += StreamBadge(
                name = "🇪🇸 CASTELLANO",
                tagColor = "#B45309",
                textColor = "#FFFFFF",
                borderColor = "#F59E0B"
            )
        }

        // A file with no Spanish track and no language tags still got probed:
        // show the neutral badge instead of leaving the row silent.
        if (newBadges.isEmpty()) newBadges += noAudioDataBadge()
        return newBadges
    }

    /** The probe ran but read no audio languages (timeout, no URL, untagged tracks). */
    private fun applyInconclusiveProbe(stream: Stream) {
        if (stream.hasLatinoVerdict()) return
        replaceProbeBadges(stream.badgeMergeKey(), listOf(noAudioDataBadge()), dropMulti = false, keepLatino = true)
    }

    private fun noAudioDataBadge() = StreamBadge(
        name = NO_AUDIO_DATA_BADGE,
        tagColor = "#374151",
        textColor = "#D1D5DB",
        borderColor = "#6B7280"
    )

    private fun inheritedLatinoBadge() = StreamBadge(
        name = "🇲🇽 LATINO (heredado)",
        tagColor = "#059669",
        textColor = "#FFFFFF",
        borderColor = "#10B981",
        tagStyle = "latino-inherited"
    )

    private fun sameSourceBadge() = StreamBadge(
        name = "↻ MISMA FUENTE",
        tagColor = "#0F766E",
        textColor = "#FFFFFF",
        borderColor = "#14B8A6",
        tagStyle = "same-source"
    )

    private fun annotateSameSourceBadges(streams: List<Stream>): List<Stream> {
        if (season == null || episode == null) return streams
        if (previousEpisodeReleaseGroup.isNullOrBlank() && previousEpisodeInfoHash.isNullOrBlank()) return streams
        return streams.map { stream ->
            if (stream.badges.any { it.name.contains("MISMA FUENTE") }) {
                stream
            } else if (StreamListComputer.isSameEpisodeSource(
                    stream,
                    previousEpisodeReleaseGroup,
                    previousEpisodeInfoHash
                )
            ) {
                stream.copy(badges = stream.badges + sameSourceBadge())
            } else {
                stream
            }
        }
    }

    private fun replaceProbeBadges(
        targetKey: String,
        newBadges: List<StreamBadge>,
        dropMulti: Boolean,
        keepLatino: Boolean = false
    ) {
        replaceProbeBadgesBatch(
            updates = mapOf(targetKey to (newBadges to dropMulti)),
            keepLatino = keepLatino
        )
    }

    private fun replaceProbeBadgesBatch(
        updates: Map<String, Pair<List<StreamBadge>, Boolean>>,
        keepLatino: Boolean = false
    ) {
        updateUiStateIfChanged { state ->
            val updatedAddonStreams = state.addonStreams.map { group ->
                group.copy(
                    streams = group.streams.map { s ->
                        val update = updates[s.badgeMergeKey()]
                        if (update != null) {
                            val (newBadges, dropMulti) = update
                            val filteredBadges = s.badges.filterNot {
                                it.name == NO_AUDIO_DATA_BADGE ||
                                    (!keepLatino && (
                                        it.name.contains("LATINO", ignoreCase = true) ||
                                            it.name.contains("Sin Latino", ignoreCase = true) ||
                                            it.name.contains("CASTELLANO", ignoreCase = true) ||
                                            (dropMulti && it.name == "🌐 MULTI")
                                        ))
                            }
                            s.copy(badges = filteredBadges + newBadges)
                        } else {
                            s
                        }
                    }
                )
            }
            val updatedAllStreams = updatedAddonStreams.flatMap { it.streams }
            // Deliberately filter-only (no ranking): this runs on every probe
            // result and sorting 600+ streams on the main thread made filter and
            // sort changes feel unresponsive on low-end boxes.
            val fullFiltered = filterStreamsByQuickFilter(
                updatedAllStreams,
                state.selectedAddonFilter,
                state.selectedQuickFilter
            )
            val groupedAll = if (groupDuplicatesEnabled) {
                StreamDuplicateGrouper.group(fullFiltered)
            } else {
                fullFiltered.map { StreamGroup(primary = it, alternates = emptyList()) }
            }
            val stableGroups = stabilizeGroupOrder(state.filteredStreams, groupedAll)
            lastUngroupedFilteredCount = fullFiltered.size
            lastDisplayedGroups = stableGroups
            val stablePrimaries = stableGroups.map { it.primary }
            streamFilterFullList = stablePrimaries
            val pageEnd = state.filteredStreams.size
                .coerceAtLeast(STREAM_FILTER_PAGE_SIZE.coerceAtMost(stablePrimaries.size))
                .coerceAtMost(stablePrimaries.size)
            state.copy(
                addonStreams = updatedAddonStreams,
                allStreams = updatedAllStreams,
                displayBadgesByKey = recomputeDisplayBadgesWithPrimaries(
                    prevMap = state.displayBadgesByKey,
                    prevStreams = state.allStreams,
                    updatedAllStreams = updatedAllStreams,
                    groups = stableGroups
                ),
                filteredStreams = stablePrimaries.take(pageEnd),
                duplicateAlternatesByPrimaryKey = groupedAll
                    .filter { it.alternates.isNotEmpty() }
                    .associate { it.primary.badgeMergeKey() to it.alternates }
            )
        }
        scheduleInvariantsAndChipCounts()
    }

    init {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            // Links kept by earlier versions still hold their indexer's API key: take it out.
            runCatching {
                val sources = usenetSourceSettings.read()
                if (sources.indexers.isNotEmpty()) streamLinkCacheDataStore.rewriteNzbUrls {
                    com.nuvio.tv.core.usenet.BuiltInUsenetService.withoutApiKeys(it, sources)
                }
            }
        }
        viewModelScope.launch {
            // A release tried while this list is shown is labelled: moved to the end when it failed for good.
            val unplayable = com.nuvio.tv.core.usenet.UnplayableReleases.get(context)
            unplayable.revision.drop(1).collect { arrangeUsenetOutcomes(unplayable) }
        }
        viewModelScope.launch {
            _uiState
                .map { state -> state.directAutoPlayMessage to state.directAutoPlayProgress }
                .distinctUntilChanged()
                .collectLatest { (message, progress) ->
                    externalPlaybackTracker.updateAutoNextOverlayStatus(message, progress)
                }
        }
        if (manualSelection) {
            // Returning from a playback error: keep the user on stream selection.
            autoPlayHandledForSession = true
            directAutoPlayModeInitializedForSession = true
            directAutoPlayFlowEnabledForSession = false
            _uiState.update {
                it.copy(
                    isDirectAutoPlayFlow = false,
                    showDirectAutoPlayOverlay = false,
                    autoPlayDecided = true,
                    autoPlayStream = null,
                    autoPlayPlaybackInfo = null,
                    directAutoPlayMessage = null
                )
            }
        }
        viewModelScope.launch {
            streamBadgeSettings
                .map { it.groupDuplicateStreams }
                .distinctUntilChanged()
                .collectLatest { enabled ->
                    if (groupDuplicatesEnabled != enabled) {
                        groupDuplicatesEnabled = enabled
                        reapplyCurrentFilterAndGrouping()
                    }
                }
        }
        loadMissingMetaDetailsIfNeeded()
        loadStreams()
    }

    private fun SavedStateHandle.getOptionalString(key: String): String? {
        return get<String>(key)?.takeIf { it.isNotBlank() }
    }

    fun onEvent(event: StreamScreenEvent) {
        when (event) {
            is StreamScreenEvent.OnAddonFilterSelected -> filterByAddon(event.addonName)
            is StreamScreenEvent.OnQuickFilterSelected -> filterByQuickFilter(event.filter)
            is StreamScreenEvent.OnSortModeSelected -> setSortMode(event.mode)
            is StreamScreenEvent.OnStreamSelected -> {
                usenetSelectionStarted = true
                cancelStreamsLoad()
            }
            is StreamScreenEvent.OnStreamFocused -> onStreamFocused(event.stream)
            StreamScreenEvent.OnAutoPlayConsumed -> {
                if (autoPlayHandledForSession &&
                    _uiState.value.autoPlayStream == null &&
                    _uiState.value.autoPlayPlaybackInfo == null
                ) {
                    return
                }
                autoPlayHandledForSession = true
                directAutoPlayFlowEnabledForSession = false
                // Don't dismiss overlay if external player is active - it should
                // stay visible until user returns from external player.
                val keepOverlay = externalPlaybackTracker.isTracking
                updateUiStateIfChanged {
                    it.copy(
                        autoPlayStream = null,
                        autoPlayPlaybackInfo = null,
                        isDirectAutoPlayFlow = false,
                        showDirectAutoPlayOverlay = if (keepOverlay) true else false,
                        directAutoPlayMessage = null
                    )
                }
            }
            StreamScreenEvent.OnRefresh -> {
                updateUiStateIfChanged {
                    it.copy(
                        isLoading = true,
                        error = null,
                        selectedAddonFilter = null,
                        selectedQuickFilter = StreamQuickFilter.ALL,
                        filteredStreams = emptyList()
                    )
                }
                loadStreams(forceRefresh = true)
            }
            StreamScreenEvent.OnRetry -> loadStreams()
            StreamScreenEvent.OnBackPress -> { /* Handle in screen */ }
            StreamScreenEvent.OnResume -> {
                hostInForeground.value = true
                usenetSelectionStarted = false
                prefetchTopUsenet()
                if (!externalPlaybackTracker.isTracking) {
                    streamRepository.setLocalPluginSearchPaused(false)
                }
                // Reattach to the repository-owned session if playback stopped
                // this screen's collector before every source finished.
                if (!streamLoadCompleted && streamLoadJob == null) {
                    loadStreams()
                }
            }
        }
    }

    fun cancelStreamsLoad() {
        if (!usenetSelectionStarted) com.nuvio.tv.core.usenet.UsenetSidecar.peek()?.cancelPrefetch(usenetPrefetchOwner)
        streamLoadScope?.cancel()
        streamLoadScope = null
        streamLoadJob = null
        streamBadgePresentationJob?.cancel()
        streamBadgePresentationRequestId += 1
        streamFocusProbeJob?.cancel()
        batchProbeJob?.cancel()
        batchProbeJob = null
        updateUiStateIfChanged { it.copy(isLoading = false) }
    }

    private fun shouldUseDirectAutoPlayFlow(
        playerPreference: PlayerPreference,
        streamAutoPlayMode: StreamAutoPlayMode
    ): Boolean {
        return streamAutoPlayMode != StreamAutoPlayMode.MANUAL
    }

    private fun loadStreams(forceRefresh: Boolean = false) {
        usenetSelectionStarted = false
        if (forceRefresh) com.nuvio.tv.core.usenet.UsenetSidecar.peek()?.cancelPrefetch(usenetPrefetchOwner)
        streamRepository.setLocalPluginSearchPaused(false)
        streamLoadScope?.cancel()
        streamLoadScope = null
        streamLoadJob = null
        streamBadgePresentationJob?.cancel()
        streamBadgePresentationRequestId += 1
        streamFocusProbeJob?.cancel()
        batchProbeJob?.cancel()
        batchProbeStarted = false
        if (forceRefresh || _uiState.value.addonStreams.isEmpty()) {
            badgedAddonNames = emptySet()
            inheritedPackKeys.clear()
        }

        val cleanImdbId = (contentId ?: videoId).substringBefore(":")
        if (latinoFeaturesEnabled && cleanImdbId.startsWith("tt") && latinAlternativeTitles.isEmpty()) {
            viewModelScope.launch {
                val titles = tmdbService.getLatinAlternativeTitles(cleanImdbId, contentType)
                if (titles.isNotEmpty()) {
                    latinAlternativeTitles = titles
                    refreshBadgesWithLatinTitles()
                }
            }
        }

        sourceChipErrorDismissJob?.cancel()
        val newScope = kotlinx.coroutines.CoroutineScope(viewModelScope.coroutineContext + kotlinx.coroutines.SupervisorJob())
        streamLoadScope = newScope
        streamLoadJob = newScope.launch {
            streamLoadCompleted = false
            if (latinoFeaturesEnabled) {
                releaseGroupStatsSnapshot = runCatching { releaseGroupStats.snapshot() }
                    .getOrDefault(emptyMap())
            }
            val playerSettings = playerSettingsDataStore.playerSettings.first()
            if (manualSelection) {
                directAutoPlayModeInitializedForSession = true
                directAutoPlayFlowEnabledForSession = false
                autoPlayHandledForSession = true
            } else if (!directAutoPlayModeInitializedForSession) {
                directAutoPlayFlowEnabledForSession = shouldUseDirectAutoPlayFlow(
                    playerPreference = playerSettings.playerPreference,
                    streamAutoPlayMode = playerSettings.streamAutoPlayMode
                )
                // In MANUAL mode, still enable direct auto-play if a persisted
                // binge group exists - same behavior as playNextEpisode in the player.
                if (!directAutoPlayFlowEnabledForSession &&
                    playerSettings.streamAutoPlayPreferBingeGroupForNextEpisode &&
                    playerSettings.streamAutoPlayReuseBingeGroup
                ) {
                    val hasBingeGroup = contentId?.let {
                        bingeGroupCacheDataStore.get(it) != null || bingeGroupCacheDataStore.getReleaseGroup(it) != null
                    } ?: false
                    if (hasBingeGroup) {
                        directAutoPlayFlowEnabledForSession = true
                    }
                }
                directAutoPlayModeInitializedForSession = true
            }

            if (
                playerSettings.streamAutoPlayMode == StreamAutoPlayMode.REGEX_MATCH &&
                !StreamAutoPlayPolicy.isRegexSelectionConfigured(playerSettings.streamAutoPlayRegex)
            ) {
                directAutoPlayFlowEnabledForSession = false
                autoPlayHandledForSession = true
            }

            val directFlowActive = directAutoPlayFlowEnabledForSession
            var resolvedAutoPlayTarget = false

            if (directFlowActive) {
                updateUiStateIfChanged {
                    it.copy(
                        isDirectAutoPlayFlow = true,
                        showDirectAutoPlayOverlay = true,
                        autoPlayDecided = true,
                        directAutoPlayMessage = if (playerSettings.showPlayerLoadingStatus) {
                            context.getString(R.string.stream_finding_source)
                        } else {
                            null
                        }
                    )
                }
            } else {
                updateUiStateIfChanged {
                    it.copy(autoPlayDecided = true)
                }
            }

            if (!autoPlayHandledForSession && playerSettings.streamReuseLastLinkEnabled) {
                val cached = streamLinkCacheDataStore.getValid(
                    contentKey = streamCacheKey,
                    maxAgeMs = playerSettings.streamReuseLastLinkCacheHours * 60L * 60L * 1000L
                )
                // A Usenet release opens again like a chosen result, with today's providers, unless
                // it has failed since or no provider is enabled; the list then shows as usual.
                val cachedUsenet = cached?.nzbUrl?.let { nzbUrl ->
                    val sources = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching { usenetSourceSettings.read() }.getOrNull()
                    }
                    sources?.let { config ->
                        com.nuvio.tv.core.usenet.BuiltInUsenetService.restoredStream(nzbUrl, cached.streamName,
                            cached.releaseTitle, cached.videoSize, cached.publishedAt, config,
                            series = !contentType.equals("movie", ignoreCase = true))
                            ?.copy(usenetSeason = cached.usenetSeason, usenetEpisode = cached.usenetEpisode)?.also { restored ->
                            // No search lists it: its download and playback count for the indexer its link names.
                            com.nuvio.tv.core.usenet.BuiltInUsenetService.keptLinkIndexer(nzbUrl, config)?.let { indexer ->
                                com.nuvio.tv.core.usenet.UsenetSourceStats.get(context).remember(listOfNotNull(restored.nzbUrl),
                                    indexer.id, com.nuvio.tv.core.usenet.contentKindOf(contentType))
                            }
                        }
                    }?.takeUnless { com.nuvio.tv.core.usenet.UnplayableReleases.get(context).contains(it) }
                }
                if (cachedUsenet != null) {
                    autoPlayHandledForSession = true
                    resolvedAutoPlayTarget = true
                    updateUiStateIfChanged { it.copy(autoPlayStream = cachedUsenet, showDirectAutoPlayOverlay = true) }
                } else if (cached != null && cached.nzbUrl == null) {
                    autoPlayHandledForSession = true
                    resolvedAutoPlayTarget = true
                    val isCachedTorrent = cached.infoHash != null && cached.url.isNullOrBlank()
                    val showOverlay = playerSettings.playerPreference == PlayerPreference.EXTERNAL
                    val cachedPlaybackUrl = cached.url.takeIf { u -> u.isNotBlank() }
                        ?: if (isCachedTorrent) cached.infoHash?.let { h -> "torrent://$h" } else null
                    val cachedHintStream = Stream(
                        name = cached.streamName,
                        title = null,
                        description = cached.streamDescription,
                        url = cached.url.takeIf { u -> u.isNotBlank() },
                        ytId = null,
                        infoHash = cached.infoHash,
                        fileIdx = cached.fileIdx,
                        externalUrl = null,
                        behaviorHints = com.nuvio.tv.domain.model.StreamBehaviorHints(
                            notWebReady = null,
                            bingeGroup = cached.bingeGroup,
                            countryWhitelist = null,
                            proxyHeaders = null,
                            videoSize = cached.videoSize,
                            filename = cached.filename
                        ),
                        addonName = cached.addonName ?: "",
                        addonLogo = cached.addonLogo
                    )
                    registerLatinoAudioHintIfAvailable(cachedHintStream, cachedPlaybackUrl)
                    updateUiStateIfChanged {
                        it.copy(
                            autoPlayPlaybackInfo = StreamPlaybackInfo(
                                url = cached.url.takeIf { u -> u.isNotBlank() },
                                title = title,
                                streamName = cached.streamName,
                                year = cached.year ?: year,
                                isExternal = false,
                                isTorrent = isCachedTorrent,
                                infoHash = cached.infoHash,
                                ytId = null,
                                headers = cached.headers,
                                contentId = contentId ?: videoId.substringBefore(":"),
                                contentType = contentType,
                                contentName = contentName ?: title,
                                poster = poster,
                                backdrop = backdrop,
                                logo = logo,
                                videoId = videoId,
                                season = season,
                                episode = episode,
                                episodeTitle = episodeName,
                                bingeGroup = cached.bingeGroup,
                                profileId = playbackProfileId,
                                filename = cached.filename,
                                videoHash = cached.videoHash,
                                videoSize = cached.videoSize,
                                fileIdx = cached.fileIdx,
                                sources = cached.sources,
                                contentLanguage = cached.contentLanguage ?: contentLanguage,
                                audioDelayMs = cached.audioDelayMs,
                                audioDelayLanguage = cached.audioDelayLanguage,
                                clearKeys = cached.clearKeys,
                                addonName = cached.addonName,
                                addonLogo = cached.addonLogo,
                                streamDescription = cached.streamDescription,
                                fromLinkCache = true
                            ),
                            showDirectAutoPlayOverlay = showOverlay || it.showDirectAutoPlayOverlay,
                            isDirectAutoPlayFlow = showOverlay || it.isDirectAutoPlayFlow
                        )
                    }
                }
            }

            updateUiStateIfChanged {
                it.copy(
                    isLoading = forceRefresh || it.allStreams.isEmpty(),
                    error = null,
                    showDirectAutoPlayOverlay = if (directFlowActive) true else it.showDirectAutoPlayOverlay
                )
            }

            val isNativeServerRequest = serverStreams.isNativeRequest(videoId)
            val serverSourceNames = serverStreams.sources(contentType, videoId, season, episode).map { it.name }
            val preferredServerNames = serverStreams.preferredSourceNames(contentType, videoId)
            val installedAddons = if (isNativeServerRequest) {
                emptyList()
            } else {
                addonRepository.getInstalledAddons().first().enabledAddons()
            }
            val installedAddonOrder = installedAddons.map { it.displayName }
            val usenetAddonsAbove = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { usenetSourceSettings.read().addonsAbove }.getOrNull()
            }
            val sourceOrder = com.nuvio.tv.core.usenet.BuiltInUsenetOrder.sourceOrder(installedAddons, usenetAddonsAbove)
            autoPlayInstalledAddonNames = installedAddonOrder.toSet()
            val directDebridSourceNames = emptyList<String>()
            val directDebridAvailable = false
            val persistedBingeGroup = if (playerSettings.streamAutoPlayPreferBingeGroupForNextEpisode &&
                playerSettings.streamAutoPlayReuseBingeGroup) {
                contentId?.let { bingeGroupCacheDataStore.get(it) }
            } else null
            val persistedFilename = if (persistedBingeGroup != null) {
                contentId?.let { bingeGroupCacheDataStore.getFilename(it) }
            } else null
            val persistedInfoHash = contentId?.let { bingeGroupCacheDataStore.getInfoHash(it) }
            val persistedReleaseGroup = if (playerSettings.streamAutoPlayPreferBingeGroupForNextEpisode &&
                playerSettings.streamAutoPlayReuseBingeGroup) {
                contentId?.let { bingeGroupCacheDataStore.getReleaseGroup(it) }
            } else null
            if (season != null && episode != null) {
                previousEpisodeReleaseGroup = contentId?.let { bingeGroupCacheDataStore.getReleaseGroup(it) }
                previousEpisodeInfoHash = persistedInfoHash
            }

            fun applySuccess(addonStreamGroups: List<AddonStreams>, isAllLoaded: Boolean) {
                val orderedAddonStreams = StreamAutoPlaySelector.orderAddonStreams(
                    addonStreamGroups,
                    sourceOrder,
                    preferredServerNames
                )

                // Preserve badges already computed by prior badge jobs so they
                // don't vanish when repository emits fresh (badge-less) streams.
                val existingBadgedStreams = _uiState.value.allStreams
                    .filter { it.badges.isNotEmpty() }
                    .associateBy { it.badgeMergeKey() }

                val mergedAddonStreams = if (existingBadgedStreams.isEmpty()) {
                    orderedAddonStreams
                } else {
                    orderedAddonStreams.map { group ->
                        group.copy(
                            streams = group.streams.map { stream ->
                                val existing = existingBadgedStreams[stream.badgeMergeKey()]
                                val hasVerified = existing?.badges?.any {
                                    it.name.contains("Verificado") || it.name.startsWith("🚫 Sin Latino")
                                } ?: false
                                if (existing != null && (hasVerified || stream.badges.isEmpty())) {
                                    stream.copy(badges = existing.badges)
                                } else {
                                    stream
                                }
                            }
                        )
                    }
                }

                val allStreams = mergedAddonStreams.flattenInSearchOrder()
                // Results-page only: no extra search, delay, or request from details.
                prefetchTopUsenet(allStreams)
                val availableAddons = mergedAddonStreams.map { it.addonName }

                // Early binge group match: if we have a persisted binge group, try to
                // match it immediately on every emission without waiting for all addons.
                // When a persisted filename is available, prefer binge group + filename first.
                val earlyBingeGroupMatch = if (!autoPlayHandledForSession && !resolvedAutoPlayTarget && persistedBingeGroup != null) {
                    val nextFilename = if (persistedFilename != null) {
                        val extracted = com.nuvio.tv.core.player.FilenameEpisodeMatcher.extractSeasonEpisode(persistedFilename)
                        if (extracted != null) {
                            com.nuvio.tv.core.player.FilenameEpisodeMatcher.buildNextFilename(
                                filename = persistedFilename,
                                currentSeason = extracted.first,
                                currentEpisode = extracted.second,
                                nextSeason = season,
                                nextEpisode = episode ?: 0
                            ) ?: persistedFilename
                        } else {
                            // No episode pattern (e.g. movie) — match the exact filename.
                            persistedFilename
                        }
                    } else null
                    // Try binge group + filename first
                    val bingeAndFilename = if (nextFilename != null) {
                        allStreams.firstOrNull { stream ->
                            !stream.isExternal() &&
                                stream.behaviorHints?.bingeGroup == persistedBingeGroup &&
                                com.nuvio.tv.core.player.FilenameEpisodeMatcher.matches(
                                    stream.behaviorHints?.filename, nextFilename
                                )
                        }
                    } else null
                    // Try binge group + infoHash when filename match failed or was unavailable
                    val bingeAndInfoHash = if (bingeAndFilename == null && persistedInfoHash != null) {
                        allStreams.firstOrNull { stream ->
                            !stream.isExternal() &&
                                stream.behaviorHints?.bingeGroup == persistedBingeGroup &&
                                stream.infoHash?.equals(persistedInfoHash, ignoreCase = true) == true
                        }
                    } else null
                    // Fall back to binge group alone
                    bingeAndFilename ?: bingeAndInfoHash ?: StreamAutoPlaySelector.selectAutoPlayStream(
                        streams = allStreams,
                        mode = playerSettings.streamAutoPlayMode,
                        regexPattern = playerSettings.streamAutoPlayRegex,
                        source = playerSettings.streamAutoPlaySource,
                        installedAddonNames = installedAddonOrder.toSet(),
                        selectedAddons = playerSettings.streamAutoPlaySelectedAddons,
                        selectedPlugins = playerSettings.streamAutoPlaySelectedPlugins,
                        preferredBingeGroup = persistedBingeGroup,
                        preferBingeGroupInSelection = true,
                        bingeGroupOnly = true,
                        preferredReleaseGroup = if (isAllLoaded) persistedReleaseGroup else null
                    )
                } else null

                // Auto-select only after all addons have responded or the
                // configured timeout has elapsed. This gives slower addons a
                // chance to return higher-quality streams before the selector
                // picks from whatever is available.
                val shouldAutoSelect = !autoPlayHandledForSession && !resolvedAutoPlayTarget && isAllLoaded
                val selectedAutoPlayStream = if (earlyBingeGroupMatch != null) {
                    earlyBingeGroupMatch
                } else if (!shouldAutoSelect) {
                    null
                } else {
                    StreamAutoPlaySelector.selectAutoPlayStream(
                        streams = allStreams,
                        mode = playerSettings.streamAutoPlayMode,
                        regexPattern = playerSettings.streamAutoPlayRegex,
                        source = playerSettings.streamAutoPlaySource,
                        installedAddonNames = installedAddonOrder.toSet(),
                        selectedAddons = playerSettings.streamAutoPlaySelectedAddons,
                        selectedPlugins = playerSettings.streamAutoPlaySelectedPlugins,
                        preferredBingeGroup = persistedBingeGroup,
                        preferBingeGroupInSelection = persistedBingeGroup != null,
                        preferredReleaseGroup = persistedReleaseGroup
                    )
                }
                if (selectedAutoPlayStream != null) {
                    resolvedAutoPlayTarget = true
                }

                val currentFilter = _uiState.value.selectedAddonFilter?.takeIf { it in availableAddons }
                val currentQuickFilter = _uiState.value.selectedQuickFilter
                val currentSortMode = _uiState.value.selectedSortMode
                val groupedDisplay = computeGroupedDisplay(
                    allStreams = allStreams,
                    addonFilter = currentFilter,
                    quickFilter = currentQuickFilter,
                    sortMode = currentSortMode
                )
                lastUngroupedFilteredCount = groupedDisplay.ungroupedCount
                lastDisplayedGroups = groupedDisplay.groups
                streamFilterFullList = groupedDisplay.primaries
                val currentPageSize = _uiState.value.filteredStreams.size
                val isFirstLoad = currentPageSize == 0
                val paginatedStreams = if (isFirstLoad && groupedDisplay.primaries.size > STREAM_FILTER_PAGE_SIZE) {
                    groupedDisplay.primaries.subList(0, STREAM_FILTER_PAGE_SIZE)
                } else {
                    groupedDisplay.primaries
                }

                updateUiStateIfChanged {
                    it.copy(
                        isLoading = false,
                        addonStreams = mergedAddonStreams,
                        allStreams = allStreams,
                        displayBadgesByKey = recomputeDisplayBadgesWithPrimaries(
                            prevMap = it.displayBadgesByKey,
                            prevStreams = it.allStreams,
                            updatedAllStreams = allStreams,
                            groups = groupedDisplay.groups
                        ),
                        filteredStreams = paginatedStreams,
                        duplicateAlternatesByPrimaryKey = groupedDisplay.alternatesByKey,
                        selectedAddonFilter = currentFilter,
                        availableAddons = availableAddons,
                        sourceChips = mergeSourceChipStatuses(
                            existing = _uiState.value.sourceChips,
                            succeededNames = mergedAddonStreams.map { it.addonName }
                        ),
                        // Preserve an already-resolved stream: the post-collect
                        // "isAllLoaded=true" pass re-runs the selector with
                        // shouldAutoSelect=false once a target is resolved, and
                        // would otherwise clobber the real pick with null before
                        // Compose observes it.
                        autoPlayStream = selectedAutoPlayStream ?: it.autoPlayStream,
                        error = null,
                        // A Usenet release (a reused one) still opening behind the overlay: the
                        // list must not show, or a press on it would open another source over it.
                        showDirectAutoPlayOverlay = if (directAutoPlayFlowEnabledForSession || it.autoPlayPlaybackInfo != null ||
                            streamResolutionJob?.isActive == true) {
                            true
                        } else {
                            false
                        }
                    )
                }
                scheduleStreamBadgePresentation(mergedAddonStreams)
                scheduleInvariantsAndChipCounts()
            }

            if (shouldAttemptEmbeddedMetaStreamLookup()) {
                getEmbeddedStreamsFromMeta()?.let { embeddedAddonStreams ->
                    Log.d(
                        TAG,
                        "Using embedded video streams for videoId=$videoId count=${embeddedAddonStreams.streams.size}"
                    )
                    applySuccess(listOf(embeddedAddonStreams), isAllLoaded = true)
                    emitScreenStreamsLoaded()
                    updateSourceChipsForEmbedded(embeddedAddonStreams.addonName)
                    if (directAutoPlayFlowEnabledForSession && !resolvedAutoPlayTarget) {
                        directAutoPlayFlowEnabledForSession = false
                        updateUiStateIfChanged {
                            it.copy(
                                isDirectAutoPlayFlow = false,
                                showDirectAutoPlayOverlay = false,
                                directAutoPlayMessage = null
                            )
                        }
                    }
                    return@launch
                }
            }

            val alreadySucceededNames = if (forceRefresh) {
                emptySet()
            } else {
                _uiState.value.addonStreams.mapTo(linkedSetOf()) { it.addonName }
            }
            updateSourceChipsForFetchStart(
                installedAddons = installedAddons,
                directDebridSourceNames = directDebridSourceNames,
                serverSourceNames = serverSourceNames,
                includePlugins = !isNativeServerRequest,
                alreadySucceededNames = alreadySucceededNames
            )

            var lastSuccessData: List<AddonStreams>? = null
            var autoSelectTriggered = false
            var timeoutElapsed = false
            var debridPreparationLaunched = false
            val isUnlimitedTimeout = playerSettings.streamAutoPlayTimeoutSeconds == PlayerSettings.STREAM_AUTOPLAY_TIMEOUT_UNLIMITED

            fun launchDirectDebridPreparationIfNeeded(streamGroups: List<AddonStreams>) {
                if (debridPreparationLaunched || streamGroups.none { group -> group.streams.any { it.isReadyForDebridPreparation() } }) {
                    return
                }
                debridPreparationLaunched = true
                viewModelScope.launch {
                    directDebridStreamPreparer.prepare(
                        streams = _uiState.value.allStreams,
                        season = season,
                        episode = episode,
                        playerSettings = playerSettings,
                        installedAddonNames = installedAddonOrder.toSet()
                    ) { original, prepared ->
                        updateUiStateIfChanged { state ->
                            val updatedGroups = directDebridStreamPreparer.replacePreparedStream(
                                groups = state.addonStreams,
                                original = original,
                                prepared = prepared
                            )
                            if (updatedGroups == state.addonStreams) {
                                state
                            } else {
                                val updatedAllStreams = updatedGroups.flatMap { addonStreams ->
                                    addonStreams.streams
                                }
                                val groupedDisplay = computeGroupedDisplay(
                                    allStreams = updatedAllStreams,
                                    addonFilter = state.selectedAddonFilter,
                                    quickFilter = state.selectedQuickFilter,
                                    sortMode = state.selectedSortMode
                                )
                                lastUngroupedFilteredCount = groupedDisplay.ungroupedCount
                                lastDisplayedGroups = groupedDisplay.groups
                                streamFilterFullList = groupedDisplay.primaries
                                val pageEnd = state.filteredStreams.size
                                    .coerceAtLeast(STREAM_FILTER_PAGE_SIZE.coerceAtMost(groupedDisplay.primaries.size))
                                    .coerceAtMost(groupedDisplay.primaries.size)
                                state.copy(
                                    addonStreams = updatedGroups,
                                    allStreams = updatedAllStreams,
                                    displayBadgesByKey = recomputeDisplayBadgesWithPrimaries(
                                        prevMap = state.displayBadgesByKey,
                                        prevStreams = state.allStreams,
                                        updatedAllStreams = updatedAllStreams,
                                        groups = groupedDisplay.groups
                                    ),
                                    filteredStreams = if (pageEnd >= groupedDisplay.primaries.size) groupedDisplay.primaries
                                        else groupedDisplay.primaries.subList(0, pageEnd),
                                    duplicateAlternatesByPrimaryKey = groupedDisplay.alternatesByKey
                                )
                            }
                        }
                        scheduleInvariantsAndChipCounts()
                    }
                }
            }

            val streamLoadInner = launch {
                streamRepository.getStreamsFromAllAddons(
                    type = contentType,
                    videoId = videoId,
                    season = season,
                    episode = episode,
                    forceRefresh = forceRefresh,
                    priorityBingeGroup = persistedBingeGroup,
                    contentId = contentId
                ).collect { result ->
                    when (result) {
                        is NetworkResult.Success -> {
                            lastSuccessData = result.data
                            applySuccess(result.data, isAllLoaded = false)
                            launchDirectDebridPreparationIfNeeded(result.data)

                            if (autoSelectTriggered || resolvedAutoPlayTarget || autoPlayHandledForSession) {
                                // Already resolved — nothing more to do.
                            } else if (timeoutElapsed) {
                                // Timeout elapsed: run full auto-select (binge
                                // group preferred, then fallback to mode).
                                applySuccess(result.data, isAllLoaded = true)
                                if (resolvedAutoPlayTarget) {
                                    autoSelectTriggered = true
                                } else if (directAutoPlayFlowEnabledForSession && !isUnlimitedTimeout) {
                                    // Bounded/instant timeout: no match found.
                                    // If there are still torrents with a pending
                                    // debrid cache check, wait for the next emission
                                    // (which will carry the CACHED/NOT_CACHED result)
                                    // instead of showing the picker immediately.
                                    val hasCheckingTorrents = result.data.any { group ->
                                        group.streams.any { s ->
                                            s.isTorrent() && s.debridCacheStatus?.state == com.nuvio.tv.domain.model.StreamDebridCacheState.CHECKING
                                        }
                                    }
                                    if (!hasCheckingTorrents) {
                                        autoPlayHandledForSession = true
                                        directAutoPlayFlowEnabledForSession = false
                                        updateUiStateIfChanged {
                                            it.copy(
                                                isDirectAutoPlayFlow = false,
                                                showDirectAutoPlayOverlay = false,
                                                directAutoPlayMessage = null
                                            )
                                        }
                                    }
                                }
                            } else if (directFlowActive && persistedBingeGroup != null) {
                                // Before timeout: eagerly check binge group only
                                // (no fallback to FIRST_STREAM/REGEX yet). If a
                                // match is found we can start playback immediately
                                // without waiting for the full timeout.
                                val orderedStreams = StreamAutoPlaySelector.orderAddonStreams(
                                    result.data, sourceOrder, preferredServerNames
                                )
                                val allStreams = orderedStreams.flattenInSearchOrder()
                                val earlyMatch = StreamAutoPlaySelector.selectAutoPlayStream(
                                    streams = allStreams,
                                    mode = playerSettings.streamAutoPlayMode,
                                    regexPattern = playerSettings.streamAutoPlayRegex,
                                    source = playerSettings.streamAutoPlaySource,
                                    installedAddonNames = installedAddonOrder.toSet(),
                                    selectedAddons = playerSettings.streamAutoPlaySelectedAddons,
                                    selectedPlugins = playerSettings.streamAutoPlaySelectedPlugins,
                                    preferredBingeGroup = persistedBingeGroup,
                                    preferBingeGroupInSelection = true,
                                    bingeGroupOnly = true
                                )
                                if (earlyMatch != null) {
                                    resolvedAutoPlayTarget = true
                                    autoSelectTriggered = true
                                    updateUiStateIfChanged {
                                        it.copy(
                                            autoPlayStream = earlyMatch,
                                            showDirectAutoPlayOverlay = true
                                        )
                                    }
                                }
                            }
                        }
                        is NetworkResult.Error -> {
                            if (directAutoPlayFlowEnabledForSession) {
                                directAutoPlayFlowEnabledForSession = false
                            }
                            updateUiStateIfChanged {
                                it.copy(
                                    isLoading = false,
                                    error = result.message,
                                    isDirectAutoPlayFlow = false,
                                    showDirectAutoPlayOverlay = false,
                                    directAutoPlayMessage = null
                                )
                            }
                        }
                        NetworkResult.Loading -> {
                            updateUiStateIfChanged {
                                it.copy(
                                    isLoading = forceRefresh || it.allStreams.isEmpty(),
                                    showDirectAutoPlayOverlay = if (directAutoPlayFlowEnabledForSession) {
                                        true
                                    } else {
                                        it.showDirectAutoPlayOverlay
                                    }
                                )
                            }
                        }
                    }
                }
                // All addons finished — run auto-select if not yet triggered
                if (!autoSelectTriggered) {
                    autoSelectTriggered = true
                    lastSuccessData?.let { applySuccess(it, isAllLoaded = true) }
                }
                markRemainingSourceChipsAsError()
                if (directAutoPlayFlowEnabledForSession && !resolvedAutoPlayTarget) {
                    directAutoPlayFlowEnabledForSession = false
                    // All addons finished with no instant stream to auto-play: drop the loader and
                    // reveal the manual picker now instead of holding until the hard timeout. Clear
                    // isLoading too, so an empty result set doesn't leave the screen stuck loading.
                    updateUiStateIfChanged {
                        it.copy(
                            isLoading = false,
                            isDirectAutoPlayFlow = false,
                            showDirectAutoPlayOverlay = false,
                            directAutoPlayMessage = null
                        )
                    }
                    externalPlaybackTracker.releaseAutoNextOverlay(forceRelease = true)
                }
            }

            // Timeout semantics:
            // - 0 (instant): timeoutElapsed immediately, first addon response
            //   triggers auto-select; if no match -> dismiss overlay at once.
            // - 1-30s (bounded): wait the configured delay, then auto-select
            //   from whatever streams arrived; if no match -> dismiss overlay.
            // - unlimited: check each addon response as it arrives; if a match
            //   is found use it immediately; otherwise keep waiting until all
            //   addons finish or the hard timeout (60s) forces a fallback.
            val timeoutMs = playerSettings.streamAutoPlayTimeoutSeconds * 1_000L
            if (PlayerSettings.isBoundedTimeout(playerSettings.streamAutoPlayTimeoutSeconds)) {
                delay(timeoutMs)
            }
            timeoutElapsed = true
            val directDebridLoadedByTimeout = !directDebridAvailable ||
                lastSuccessData?.any { it.addonName in directDebridSourceNames } == true
            if (!autoSelectTriggered && lastSuccessData != null && directDebridLoadedByTimeout) {
                applySuccess(lastSuccessData, isAllLoaded = true)
                if (resolvedAutoPlayTarget) {
                    autoSelectTriggered = true
                }
            }

            // For instant/bounded timeout: if streams arrived but no auto-play
            // target was resolved, tear down the overlay immediately so the
            // user sees the stream picker.
            // For unlimited: keep the overlay — we continue checking as more
            // addons respond until the hard timeout below.
            if (directFlowActive && !resolvedAutoPlayTarget && lastSuccessData != null && !isUnlimitedTimeout) {
                // If torrents are still pending cache check, the next emission
                // will carry the result — don't tear down yet.
                val hasCheckingTorrents = lastSuccessData?.any { group ->
                    group.streams.any { s ->
                        s.isTorrent() && s.debridCacheStatus?.state == com.nuvio.tv.domain.model.StreamDebridCacheState.CHECKING
                    }
                } == true
                if (!hasCheckingTorrents) {
                    autoPlayHandledForSession = true
                    directAutoPlayFlowEnabledForSession = false
                    updateUiStateIfChanged {
                        it.copy(
                            isDirectAutoPlayFlow = false,
                            showDirectAutoPlayOverlay = false,
                            directAutoPlayMessage = null
                        )
                    }
                }
            }

            // Hard wall-clock fallback: if the upstream stream flow never terminates
            // (e.g. a scraper hangs and keeps the plugin channelFlow open), the direct
            // autoplay overlay would otherwise stay visible indefinitely. Force a
            // teardown so the user lands in the manual stream list with whatever
            // results have already arrived.
            if (directFlowActive) {
                delay(DIRECT_AUTOPLAY_HARD_TIMEOUT_MS)
                // A resolved target that never actually started playback (e.g. a dead
                // Reuse Last Link) leaves the loader up, since every earlier teardown is
                // gated on !resolvedAutoPlayTarget. Only stuck if still foregrounded: a
                // healthy external launch backgrounds us and keeps the VM alive behind
                // the player for the whole episode.
                val hasResolvedOverlay = resolvedAutoPlayTarget &&
                    (_uiState.value.showDirectAutoPlayOverlay || _uiState.value.externalPlayerOverlayVisible)
                if (hasResolvedOverlay) {
                    DirectAutoPlayWatchdogPolicy.awaitForeground(hostInForeground)
                }
                val phantomStuck = DirectAutoPlayWatchdogPolicy.shouldTearDownResolvedTarget(
                    resolvedAutoPlayTarget = resolvedAutoPlayTarget,
                    hostInForeground = hostInForeground.value,
                    showDirectAutoPlayOverlay = _uiState.value.showDirectAutoPlayOverlay,
                    externalPlayerOverlayVisible = _uiState.value.externalPlayerOverlayVisible
                )
                if ((directAutoPlayFlowEnabledForSession && !resolvedAutoPlayTarget) || phantomStuck) {
                    Log.w(TAG, "Direct autoplay hard timeout reached; falling back to manual selection")
                    lastSuccessData?.let {
                        if (!autoSelectTriggered) {
                            autoSelectTriggered = true
                            applySuccess(it, isAllLoaded = true)
                        }
                    }
                    if (!resolvedAutoPlayTarget || phantomStuck) {
                        directAutoPlayFlowEnabledForSession = false
                        updateUiStateIfChanged {
                            it.copy(
                                isLoading = false,
                                isDirectAutoPlayFlow = false,
                                showDirectAutoPlayOverlay = false,
                                externalPlayerOverlayVisible = false,
                                autoPlayPlaybackInfo = null,
                                directAutoPlayMessage = null
                            )
                        }
                        externalPlaybackTracker.releaseAutoNextOverlay(forceRelease = true)
                        streamLoadInner.cancel()
                        markRemainingSourceChipsAsError()
                    }
                }
            }
            // Wait for the inner collection to actually finish before
            // marking the load as completed.  Without this join the outer
            // coroutine races past the timeout/hard-timeout blocks and
            // sets streamLoadCompleted = true while addons are still
            // being fetched — which makes OnResume think there is nothing
            // left to do when the user returns from the player.
            streamLoadInner.join()
            // Only mark completed if the coroutine was NOT cancelled.
            // ensureActive() throws CancellationException if the scope
            // was cancelled (e.g. user selected a stream and navigated
            // to the player), preventing a false "completed" flag that
            // would block resumption on return.
            ensureActive()
            streamLoadCompleted = true
            emitScreenStreamsLoaded()
        }
    }

    private fun emitScreenStreamsLoaded() {
        val currentStreams = _uiState.value.allStreams
        NuvioEvents.emit(
            "screen_streams_loaded",
            "videoId" to videoId,
            "season" to season,
            "episode" to episode,
            "total" to currentStreams.size,
            "remux" to currentStreams.count { NativeStreamBadgeDetector.isRemux(it) }
        )
    }

    private fun shouldAttemptEmbeddedMetaStreamLookup(): Boolean {
        if (serverStreams.isNativeRequest(videoId)) return false
        val metaId = contentId?.takeIf { it.isNotBlank() } ?: return false
        if (contentType.isBlank()) return false
        if (metaRepository.getCachedMeta(contentType, metaId)?.videos?.any {
                it.id == videoId && it.streams.isNotEmpty()
            } == true) return true
        if (contentType.equals("other", ignoreCase = true)) return true

        val canonicalVideoMetaId = videoId.substringBefore(":")
        return !metaId.equals(canonicalVideoMetaId, ignoreCase = true)
    }

    private suspend fun updateSourceChipsForFetchStart(
        installedAddons: List<com.nuvio.tv.domain.model.Addon>,
        directDebridSourceNames: List<String>,
        serverSourceNames: List<String>,
        includePlugins: Boolean,
        alreadySucceededNames: Set<String> = emptySet()
    ) {
        val addonNames = installedAddons
            .filter { it.supportsStreamResourceForChip(contentType) }
            .map { it.displayName }

        val pluginNames = try {
            if (includePlugins && pluginManager.pluginsEnabled.first()) {
                val groupByRepository = pluginManager.groupStreamsByRepository.first()
                val scrapers = pluginManager.enabledScrapers.first()
                    .filter { it.supportsType(contentType) }
                if (groupByRepository) {
                    val repositoriesById = pluginManager.repositories.first().associateBy { it.id }
                    scrapers
                        .map { scraper ->
                            repositoriesById[scraper.repositoryId]?.name?.takeIf { it.isNotBlank() } ?: scraper.name
                        }
                        .distinct()
                } else {
                    scrapers
                        .map { it.name }
                        .distinct()
                }
            } else {
                emptyList()
            }
        } catch (_: Exception) {
            emptyList()
        }

        val orderedNames = (directDebridSourceNames + serverSourceNames + addonNames + pluginNames).distinct()
        if (orderedNames.isEmpty()) {
            updateUiStateIfChanged { it.copy(sourceChips = emptyList()) }
            return
        }

        updateUiStateIfChanged { state ->
            state.copy(
                sourceChips = orderedNames.map { name ->
                    if (name in alreadySucceededNames) {
                        SourceChipItem(name = name, status = SourceChipStatus.SUCCESS)
                    } else {
                        SourceChipItem(name = name, status = SourceChipStatus.LOADING)
                    }
                }
            )
        }
    }

    private fun updateSourceChipsForEmbedded(name: String) {
        updateUiStateIfChanged { state ->
            val chips = if (state.sourceChips.any { it.name == name }) {
                state.sourceChips.map { chip ->
                    if (chip.name == name) chip.copy(status = SourceChipStatus.SUCCESS) else chip
                }
            } else {
                listOf(SourceChipItem(name = name, status = SourceChipStatus.SUCCESS))
            }
            state.copy(sourceChips = chips)
        }
    }

    private fun mergeSourceChipStatuses(
        existing: List<SourceChipItem>,
        succeededNames: List<String>
    ): List<SourceChipItem> {
        if (existing.isEmpty()) {
            return succeededNames.distinct().map { name ->
                SourceChipItem(name = name, status = SourceChipStatus.SUCCESS)
            }
        }

        val successSet = succeededNames.toSet()
        val updated = existing.filter { it.status != SourceChipStatus.SUCCESS || it.name in successSet }
            .map { chip -> if (chip.name in successSet) chip.copy(status = SourceChipStatus.SUCCESS) else chip }
            .toMutableList()

        val knownNames = updated.map { it.name }.toSet()
        succeededNames.forEach { name ->
            if (name !in knownNames) {
                updated += SourceChipItem(name = name, status = SourceChipStatus.SUCCESS)
            }
        }
        return updated
    }

    private fun markRemainingSourceChipsAsError() {
        var markedAnyError = false
        updateUiStateIfChanged { state ->
            val hasPending = state.sourceChips.any { it.status == SourceChipStatus.LOADING }
            if (!hasPending) return@updateUiStateIfChanged state
            markedAnyError = true
            state.copy(
                sourceChips = state.sourceChips.map { chip ->
                    if (chip.status == SourceChipStatus.LOADING) {
                        chip.copy(status = SourceChipStatus.ERROR)
                    } else {
                        chip
                    }
                }
            )
        }
        if (markedAnyError) {
            scheduleErrorChipRemoval()
        }
    }

    private fun scheduleErrorChipRemoval() {
        sourceChipErrorDismissJob?.cancel()
        sourceChipErrorDismissJob = viewModelScope.launch {
            delay(1600L)
            updateUiStateIfChanged { state ->
                val remaining = state.sourceChips.filterNot { it.status == SourceChipStatus.ERROR }
                if (remaining.size == state.sourceChips.size) state else state.copy(sourceChips = remaining)
            }
        }
    }

    private fun com.nuvio.tv.domain.model.Addon.supportsStreamResourceForChip(type: String): Boolean {
        return resources.any { resource ->
            resource.name == "stream" &&
                (resource.types.isEmpty() || resource.types.any { it.equals(type, ignoreCase = true) }) &&
                run {
                    val prefixes = resource.idPrefixes?.takeIf { it.isNotEmpty() }
                        ?: idPrefixes.takeIf { it.isNotEmpty() }
                    prefixes == null || prefixes.any { prefix -> videoId.startsWith(prefix) }
                }
        }
    }

    private suspend fun getEmbeddedStreamsFromMeta(): AddonStreams? {
        val metaId = contentId?.takeIf { it.isNotBlank() } ?: return null
        val cached = metaRepository.getCachedMeta(contentType, metaId)
            ?.takeIf { meta -> meta.videos.any { it.id == videoId && it.streams.isNotEmpty() } }
        val meta = cached ?: run {
            val result = metaRepository.getMetaFromAllAddons(type = contentType, id = metaId)
                .first { it !is NetworkResult.Loading }
            (result as? NetworkResult.Success)?.data
        } ?: return null
        val video = meta.videos.firstOrNull { it.id == videoId } ?: return null
        if (video.streams.isEmpty()) return null

        val streams = video.streams.map { stream ->
            stream.copy(
                name = stream.name ?: stream.title ?: stream.description ?: embeddedStreamFallbackName,
                addonName = embeddedStreamGroupName,
                addonLogo = null
            )
        }

        return AddonStreams(
            addonName = embeddedStreamGroupName,
            addonLogo = null,
            streams = streams
        )
    }

    private fun loadMissingMetaDetailsIfNeeded() {
        val requiresMetadataLookup = genres.isNullOrBlank() || year.isNullOrBlank() || runtime == null
        val metaId = contentId ?: videoId.substringBefore(":")
        if (metaId.isBlank() || contentType.isBlank()) return

        viewModelScope.launch {
            val result = metaRepository.getMetaFromAllAddons(type = contentType, id = metaId)
                .first { it !is NetworkResult.Loading }

            if (result !is NetworkResult.Success) return@launch

            val meta = result.data
            playbackMetaVideos = meta.videos
            val metaGenres = meta.genres.takeIf { it.isNotEmpty() }
                ?.joinToString(" • ") { localizedGenreLabel(context, it) }
            if (!requiresMetadataLookup && metaGenres == null) return@launch
            val metaYear = meta.releaseInfo
                ?.substringBefore("-")
                ?.takeIf { it.isNotBlank() }
            val metaRuntime = extractRuntimeMinutes(meta)

            _uiState.update { state ->
                val posterValue = state.poster ?: meta.poster
                val backdropValue = state.backdrop ?: meta.backdropUrl
                val logoValue = state.logo ?: meta.logo
                val genresValue = metaGenres ?: state.genres?.takeIf { it.isNotBlank() }
                val yearValue = state.year?.takeIf { it.isNotBlank() } ?: metaYear
                val runtimeValue = state.runtime ?: metaRuntime
                if (state.poster == posterValue &&
                    state.backdrop == backdropValue &&
                    state.logo == logoValue &&
                    state.genres == genresValue &&
                    state.year == yearValue &&
                    state.runtime == runtimeValue
                ) {
                    state
                } else {
                    state.copy(
                        poster = posterValue,
                        backdrop = backdropValue,
                        logo = logoValue,
                        genres = genresValue,
                        year = yearValue,
                        runtime = runtimeValue
                    )
                }
            }
        }
    }

    private fun extractRuntimeMinutes(meta: Meta): Int? {
        if (season != null && episode != null) {
            return meta.videos.firstOrNull { it.season == season && it.episode == episode }?.runtime
        }
        return parseRuntimeMinutes(meta.runtime)
    }

    private var streamFilterJob: Job? = null
    private var invariantsCheckJob: Job? = null

    private fun arrangeUsenetOutcomes(unplayable: com.nuvio.tv.core.usenet.UnplayableReleases) {
        val availableFirst = usenetSourceSettings.read().availableFirst
        updateUiStateIfChanged { state ->
            val groups = com.nuvio.tv.core.usenet.BuiltInUsenetService.arrangeOutcomes(state.addonStreams, unplayable::contains,
                unplayable::played, availableFirst, unplayable::sibling)
            if (groups == state.addonStreams) return@updateUiStateIfChanged state
            val allStreams = groups.flattenInSearchOrder()
            val groupedDisplay = computeGroupedDisplay(
                allStreams = allStreams,
                addonFilter = state.selectedAddonFilter,
                quickFilter = state.selectedQuickFilter,
                sortMode = state.selectedSortMode
            )
            lastUngroupedFilteredCount = groupedDisplay.ungroupedCount
            lastDisplayedGroups = groupedDisplay.groups
            streamFilterFullList = groupedDisplay.primaries
            val pageEnd = state.filteredStreams.size.coerceAtLeast(STREAM_FILTER_PAGE_SIZE.coerceAtMost(groupedDisplay.primaries.size))
                .coerceAtMost(groupedDisplay.primaries.size)
            state.copy(
                addonStreams = groups,
                allStreams = allStreams,
                displayBadgesByKey = recomputeDisplayBadgesWithPrimaries(
                    prevMap = state.displayBadgesByKey,
                    prevStreams = state.allStreams,
                    updatedAllStreams = allStreams,
                    groups = groupedDisplay.groups
                ),
                filteredStreams = if (pageEnd >= groupedDisplay.primaries.size) groupedDisplay.primaries else groupedDisplay.primaries.subList(0, pageEnd),
                duplicateAlternatesByPrimaryKey = groupedDisplay.alternatesByKey
            )
        }
        scheduleInvariantsAndChipCounts()
    }

    private fun filterByAddon(addonName: String?) {
        streamFilterExpandJob?.cancel()
        streamFilterJob?.cancel()
        val currentAddon = _uiState.value.selectedAddonFilter
        if (currentAddon == addonName) return
        val currentQuick = _uiState.value.selectedQuickFilter
        val currentSort = _uiState.value.selectedSortMode
        val streams = _uiState.value.allStreams

        updateUiStateIfChanged { state ->
            state.copy(selectedAddonFilter = addonName)
        }

        streamFilterJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            val groupedDisplay = computeGroupedDisplay(streams, addonName, currentQuick, currentSort)
            ensureActive()
            lastUngroupedFilteredCount = groupedDisplay.ungroupedCount
            lastDisplayedGroups = groupedDisplay.groups
            streamFilterFullList = groupedDisplay.primaries
            val paginatedStreams = if (groupedDisplay.primaries.size > STREAM_FILTER_PAGE_SIZE) {
                groupedDisplay.primaries.subList(0, STREAM_FILTER_PAGE_SIZE)
            } else {
                groupedDisplay.primaries
            }
            updateUiStateIfChanged { state ->
                if (state.selectedAddonFilter == addonName && state.selectedQuickFilter == currentQuick) {
                    state.copy(
                        filteredStreams = paginatedStreams,
                        displayBadgesByKey = recomputeDisplayBadgesWithPrimaries(
                            prevMap = state.displayBadgesByKey,
                            prevStreams = state.allStreams,
                            updatedAllStreams = state.allStreams,
                            groups = groupedDisplay.groups
                        ),
                        duplicateAlternatesByPrimaryKey = groupedDisplay.alternatesByKey
                    )
                } else {
                    state
                }
            }
            scheduleInvariantsAndChipCounts()
        }
    }

    private fun filterByQuickFilter(quickFilter: StreamQuickFilter) {
        streamFilterExpandJob?.cancel()
        streamFilterJob?.cancel()
        val currentFilter = _uiState.value.selectedQuickFilter
        val nextFilter = if (currentFilter == quickFilter && quickFilter != StreamQuickFilter.ALL) {
            StreamQuickFilter.ALL
        } else {
            quickFilter
        }
        val currentAddon = _uiState.value.selectedAddonFilter
        val currentSort = _uiState.value.selectedSortMode
        val streams = _uiState.value.allStreams

        updateUiStateIfChanged { state ->
            state.copy(selectedQuickFilter = nextFilter)
        }

        streamFilterJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            val groupedDisplay = computeGroupedDisplay(streams, currentAddon, nextFilter, currentSort)
            ensureActive()
            lastUngroupedFilteredCount = groupedDisplay.ungroupedCount
            lastDisplayedGroups = groupedDisplay.groups
            streamFilterFullList = groupedDisplay.primaries
            val paginatedStreams = if (groupedDisplay.primaries.size > STREAM_FILTER_PAGE_SIZE) {
                groupedDisplay.primaries.subList(0, STREAM_FILTER_PAGE_SIZE)
            } else {
                groupedDisplay.primaries
            }
            updateUiStateIfChanged { state ->
                if (state.selectedQuickFilter == nextFilter && state.selectedAddonFilter == currentAddon) {
                    state.copy(
                        filteredStreams = paginatedStreams,
                        displayBadgesByKey = recomputeDisplayBadgesWithPrimaries(
                            prevMap = state.displayBadgesByKey,
                            prevStreams = state.allStreams,
                            updatedAllStreams = state.allStreams,
                            groups = groupedDisplay.groups
                        ),
                        duplicateAlternatesByPrimaryKey = groupedDisplay.alternatesByKey
                    )
                } else {
                    state
                }
            }
            scheduleInvariantsAndChipCounts()
        }
    }

    private fun filterStreamsByQuickFilter(
        allStreams: List<Stream>,
        addonFilter: String?,
        quickFilter: StreamQuickFilter
    ): List<Stream> = StreamListComputer.filterStreamsByQuickFilter(
        allStreams = allStreams,
        addonFilter = addonFilter,
        quickFilter = quickFilter,
        latinAlternativeTitles = latinAlternativeTitles
    )

    private data class GroupedDisplayResult(
        val ungroupedCount: Int,
        val groups: List<StreamGroup>,
        val primaries: List<Stream>,
        val alternatesByKey: Map<String, List<Stream>>
    )

    private fun computeGroupedDisplay(
        allStreams: List<Stream>,
        addonFilter: String?,
        quickFilter: StreamQuickFilter,
        sortMode: StreamSortMode = StreamSortMode.CALIDAD
    ): GroupedDisplayResult {
        val sorted = computeFilteredStreams(allStreams, addonFilter, quickFilter, sortMode)
        val groups = if (groupDuplicatesEnabled) {
            StreamDuplicateGrouper.group(sorted)
        } else {
            sorted.map { StreamGroup(primary = it, alternates = emptyList()) }
        }
        val primaries = groups.map { it.primary }
        val alternatesByKey = groups
            .filter { it.alternates.isNotEmpty() }
            .associate { it.primary.badgeMergeKey() to it.alternates }
        return GroupedDisplayResult(
            ungroupedCount = sorted.size,
            groups = groups,
            primaries = primaries,
            alternatesByKey = alternatesByKey
        )
    }

    private fun stabilizeGroupOrder(
        previousVisible: List<Stream>,
        groupedAll: List<StreamGroup>
    ): List<StreamGroup> {
        if (previousVisible.isEmpty()) return groupedAll
        val groupByMemberKey = HashMap<String, StreamGroup>(groupedAll.size * 2)
        for (group in groupedAll) {
            groupByMemberKey[group.primary.badgeMergeKey()] = group
            for (alt in group.alternates) {
                groupByMemberKey[alt.badgeMergeKey()] = group
            }
        }
        val seenPrimaryKeys = HashSet<String>(groupedAll.size)
        val ordered = ArrayList<StreamGroup>(groupedAll.size)
        for (prev in previousVisible) {
            val group = groupByMemberKey[prev.badgeMergeKey()] ?: continue
            if (seenPrimaryKeys.add(group.primary.badgeMergeKey())) {
                ordered += group
            }
        }
        for (group in groupedAll) {
            if (seenPrimaryKeys.add(group.primary.badgeMergeKey())) {
                ordered += group
            }
        }
        return ordered
    }

    private fun recomputeDisplayBadgesWithPrimaries(
        prevMap: Map<String, List<StreamBadge>>,
        prevStreams: List<Stream>,
        updatedAllStreams: List<Stream>,
        groups: List<StreamGroup>
    ): Map<String, List<StreamBadge>> {
        val base = StreamDisplayBadges.recompute(
            prev = prevMap,
            prevStreams = prevStreams,
            streams = updatedAllStreams
        )
        if (groups.none { it.alternates.isNotEmpty() }) return base
        val merged = HashMap(base)
        for (group in groups) {
            if (group.alternates.isNotEmpty()) {
                merged[group.primary.badgeMergeKey()] = group.primary.displayBadges(showLatinoBadges = true)
            }
        }
        return merged
    }

    private fun reapplyCurrentFilterAndGrouping() {
        val state = _uiState.value
        val streams = state.allStreams
        if (streams.isEmpty()) return
        streamFilterJob?.cancel()
        streamFilterJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            val groupedDisplay = computeGroupedDisplay(
                streams,
                state.selectedAddonFilter,
                state.selectedQuickFilter,
                state.selectedSortMode
            )
            ensureActive()
            lastUngroupedFilteredCount = groupedDisplay.ungroupedCount
            lastDisplayedGroups = groupedDisplay.groups
            streamFilterFullList = groupedDisplay.primaries
            val paginated = if (groupedDisplay.primaries.size > STREAM_FILTER_PAGE_SIZE) {
                groupedDisplay.primaries.subList(0, STREAM_FILTER_PAGE_SIZE)
            } else {
                groupedDisplay.primaries
            }
            updateUiStateIfChanged { current ->
                current.copy(
                    filteredStreams = paginated,
                    displayBadgesByKey = recomputeDisplayBadgesWithPrimaries(
                        prevMap = current.displayBadgesByKey,
                        prevStreams = current.allStreams,
                        updatedAllStreams = current.allStreams,
                        groups = groupedDisplay.groups
                    ),
                    duplicateAlternatesByPrimaryKey = groupedDisplay.alternatesByKey
                )
            }
            scheduleInvariantsAndChipCounts()
        }
    }

    private fun computeFilteredStreams(
        allStreams: List<Stream>,
        addonFilter: String?,
        quickFilter: StreamQuickFilter,
        sortMode: StreamSortMode = StreamSortMode.CALIDAD
    ): List<Stream> = StreamListComputer.computeFilteredStreams(
        allStreams = allStreams,
        addonFilter = addonFilter,
        quickFilter = quickFilter,
        sortMode = sortMode,
        latinAlternativeTitles = latinAlternativeTitles,
        preferredReleaseGroup = if (season != null && episode != null) previousEpisodeReleaseGroup else null,
        preferredInfoHash = if (season != null && episode != null) previousEpisodeInfoHash else null
    )

    private fun scheduleInvariantsAndChipCounts() {
        if (!NuvioEvents.isEnabled()) return
        invariantsCheckJob?.cancel()
        invariantsCheckJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            delay(INVARIANTS_DEBOUNCE_MS)
            ensureActive()
            val state = _uiState.value
            val allStreams = state.allStreams
            if (allStreams.isEmpty()) return@launch
            val latinoChip = allStreams.count { it.hasVerifiedLatinoBadge() }
            val latinoCards = StreamScreenInvariants.countDisplayedLatinoCards(
                allStreams = allStreams,
                latinoEnabled = latinoFeaturesEnabled,
                precomputedBadgesByKey = state.displayBadgesByKey
            )
            val spanishCount = allStreams.count { NativeStreamBadgeDetector.isSpanishOrLatino(it) }
            val remuxCount = allStreams.count { NativeStreamBadgeDetector.isRemux(it) }
            NuvioEvents.emit(
                "chip_counts",
                "latinoChip" to latinoChip,
                "latinoCards" to latinoCards,
                "spanish" to spanishCount,
                "remux" to remuxCount,
                "filter" to state.selectedQuickFilter.name
            )
            // Recompute the Latino filter on the same snapshot instead of reading streamFilterFullList:
            // that list is rebuilt asynchronously after a chip press, so reading it here raced and
            // reported false "filter_vs_chip" violations (filtered=674 chip=66 on the TV).
            val filteredForLatino = if (latinoFeaturesEnabled) {
                StreamListComputer.filterStreamsByQuickFilter(
                    allStreams = allStreams,
                    addonFilter = null,
                    quickFilter = StreamQuickFilter.LATINO_VERIFIED,
                    latinAlternativeTitles = latinAlternativeTitles
                )
            } else {
                null
            }
            val violations = StreamScreenInvariants.check(
                StreamScreenInvariants.Input(
                    allStreams = allStreams,
                    filteredForLatino = filteredForLatino,
                    latinoChipCount = latinoChip,
                    latinoEnabled = latinoFeaturesEnabled,
                    displayBadgesByKey = state.displayBadgesByKey
                )
            ) + StreamScreenInvariants.checkGrouping(
                ungroupedCount = lastUngroupedFilteredCount,
                groups = lastDisplayedGroups
            )
            violations.forEach { violation ->
                NuvioEvents.emit(
                    "invariant_violation",
                    "id" to violation.id,
                    "detail" to violation.detail
                )
            }
            publishDiagnosticsSnapshot(state, allStreams, latinoChip, latinoCards)
        }
    }

    private suspend fun publishDiagnosticsSnapshot(
        state: StreamScreenUiState,
        allStreams: List<Stream>,
        latinoChip: Int,
        latinoCards: Int
    ) {
        val cachedProbes = LinkedHashMap<String, StreamScreenSnapshot.CachedProbeSummary>()
        for (stream in allStreams) {
            if (NativeStreamBadgeDetector.isRemux(stream)) {
                val cached = runCatching { streamAudioProbeService.cachedProbeResult(stream) }.getOrNull()
                if (cached is StreamAudioProbeResult.Success) {
                    cachedProbes[NuvioEvents.streamKey(stream)] = StreamScreenSnapshot.summarizeProbe(cached)
                }
            }
        }
        val feedbackEntries = runCatching { verdictFeedbackDataStore.recent(50) }.getOrDefault(emptyList())
        val baseInput = StreamScreenSnapshot.Input(
            appVersion = BuildConfig.VERSION_NAME,
            capturedAtMs = System.currentTimeMillis(),
            videoId = videoId,
            contentType = contentType,
            season = season,
            episode = episode,
            selectedQuickFilter = state.selectedQuickFilter,
            selectedSortMode = state.selectedSortMode,
            selectedAddonFilter = state.selectedAddonFilter,
            latinAlternativeTitles = latinAlternativeTitles.toList(),
            latinoEnabled = latinoFeaturesEnabled,
            preferredReleaseGroup = if (season != null && episode != null) previousEpisodeReleaseGroup else null,
            preferredInfoHash = if (season != null && episode != null) previousEpisodeInfoHash else null,
            chipCounts = StreamScreenSnapshot.computeChipCounts(
                streams = allStreams,
                latinAlternativeTitles = latinAlternativeTitles,
                latinoEnabled = latinoFeaturesEnabled
            ).copy(
                latinoChip = latinoChip,
                latinoCards = latinoCards
            ),
            streams = allStreams,
            cachedProbes = cachedProbes,
            verdictFeedback = feedbackEntries
        )
        diagnosticsSnapshotHolder.publish {
            StreamScreenSnapshot.build(
                baseInput.copy(
                    events = NuvioEvents.snapshot(),
                    violations = NuvioEvents.violations()
                )
            )
        }
    }

    private fun setSortMode(mode: StreamSortMode) {
        if (_uiState.value.selectedSortMode == mode) return
        Log.d(TAG, "Sort mode -> $mode (${_uiState.value.allStreams.size} streams)")
        updateUiStateIfChanged { it.copy(selectedSortMode = mode) }

        val state = _uiState.value
        val streams = state.allStreams
        if (streams.isEmpty()) return

        streamFilterJob?.cancel()
        streamFilterJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            val groupedDisplay = computeGroupedDisplay(
                streams,
                state.selectedAddonFilter,
                state.selectedQuickFilter,
                mode
            )
            ensureActive()
            lastUngroupedFilteredCount = groupedDisplay.ungroupedCount
            lastDisplayedGroups = groupedDisplay.groups
            streamFilterFullList = groupedDisplay.primaries
            val paginated = if (groupedDisplay.primaries.size > STREAM_FILTER_PAGE_SIZE) {
                groupedDisplay.primaries.subList(0, STREAM_FILTER_PAGE_SIZE)
            } else {
                groupedDisplay.primaries
            }
            updateUiStateIfChanged { current ->
                if (current.selectedSortMode == mode) {
                    current.copy(
                        filteredStreams = paginated,
                        displayBadgesByKey = recomputeDisplayBadgesWithPrimaries(
                            prevMap = current.displayBadgesByKey,
                            prevStreams = current.allStreams,
                            updatedAllStreams = current.allStreams,
                            groups = groupedDisplay.groups
                        ),
                        duplicateAlternatesByPrimaryKey = groupedDisplay.alternatesByKey
                    )
                } else {
                    current
                }
            }
            scheduleInvariantsAndChipCounts()
        }
    }

    fun expandFilteredStreamsIfNeeded() {
        val current = _uiState.value.filteredStreams
        val full = streamFilterFullList
        if (current.size >= full.size) return
        val nextEnd = (current.size + STREAM_FILTER_PAGE_SIZE).coerceAtMost(full.size)
        updateUiStateIfChanged {
            it.copy(filteredStreams = full.subList(0, nextEnd))
        }
    }

    private var streamResolutionJob: Job? = null
    private var usenetPlayerLaunchJob: Job? = null
    private val pendingUsenetPlayback = com.nuvio.tv.core.usenet.PendingUsenetPlayback { url ->
        com.nuvio.tv.core.player.StreamFallbackHandoff.take(streamCacheKey, playbackProfileId, url)
        com.nuvio.tv.core.usenet.UsenetSidecar.peek()?.release(url)
    }

    fun abandonPendingUsenetPlayback() = pendingUsenetPlayback.release()

    suspend fun resolveStreamForPlayback(
        stream: Stream,
        saveLastLink: Boolean = true,
        progressPercent: Double = 0.0
    ): StreamPlaybackInfo? {
        usenetPlayerLaunchJob?.cancel()
        usenetPlayerLaunchJob = null
        abandonPendingUsenetPlayback()
        // The question is part of choosing a source, not of resolving it. Ask for every source
        // that will play in Nuvio, before the resolver can put a loading overlay on screen.
        if (!stream.isExternal()) {
            preparePlaybackForStream(progressPercent)
        }
        if (!stream.isUsenet()) {
            // Normal HTTP/debrid/torrent selections never enter the Usenet fallback queue.
            streamResolutionJob?.cancel()
            streamResolutionJob = null
            return resolveForPlayback(stream, saveLastLink) { failure ->
                showDirectDebridPlaybackError(failure.message, failure.refreshStreams)
            }
        }
        val selectionJob = kotlinx.coroutines.currentCoroutineContext()[Job]
        if (streamResolutionJob !== selectionJob) streamResolutionJob?.cancel()
        streamResolutionJob = selectionJob
        val session = com.nuvio.tv.core.player.StreamFallbackSession(
            stream, _uiState.value.filteredStreams.ifEmpty { _uiState.value.allStreams },
            maxAttempts = com.nuvio.tv.core.usenet.UsenetSettings.read(context).fallbackMaxAttempts,
            isEnabled = { com.nuvio.tv.core.usenet.UsenetSettings.read(context).fallbackEnabled },
            isUnplayable = { com.nuvio.tv.core.usenet.UnplayableReleases.get(context).contains(it) },
            messages = com.nuvio.tv.core.player.streamFallbackMessages(context)
        )
        var candidate: Stream? = stream
        var pendingResolutionError: String? = null
        try {
            while (candidate != null) {
                val selectedCandidate = candidate
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (session.attempts > 0) {
                    updateUiStateIfChanged {
                        it.copy(
                            showDirectAutoPlayOverlay = true,
                            directAutoPlayMessage = com.nuvio.tv.core.player.nextStreamMessage(
                                context, session.attempts, session.lastFailureReason
                            ),
                            playbackErrorMessage = null
                        )
                    }
                }
                val result = try {
                    session.prepareCandidate(selectedCandidate) {
                        resolveForPlayback(
                            selectedCandidate, saveLastLink, session.attempts, session.lastFailureReason,
                            onUsenetFailure = { pendingResolutionError = it }
                        ) { failure -> showDirectDebridPlaybackError(failure.message, failure.refreshStreams) }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    pendingResolutionError = error.message
                    null
                }
                if (result != null) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    if (session.attempts > 0 && !session.enabled) break
                    session.resolved(selectedCandidate.copy(url = result.url, nzbUrl = null, servers = null))
                    com.nuvio.tv.core.player.StreamFallbackHandoff.put(
                        streamCacheKey, playbackProfileId, playbackUrlFor(result), session
                    )
                    // Auto-play keeps its cover until the player opens: the list must not flash
                    // while the link is saved.
                    releaseResolveOverlay()
                    return result
                }
                candidate = session.next()
            }
        } finally {
            if (streamResolutionJob === selectionJob) streamResolutionJob = null
        }
        showDirectDebridPlaybackError(
            session.failureMessage ?: pendingResolutionError ?: context.getString(R.string.player_stream_fallback_exhausted),
            refreshStreams = false
        )
        return null
    }

    /**
     * Resolves [stream] for playback. A debrid result that cannot be played goes to [onDebridFailure]
     * instead of being shown, so the auto-play fallback can try another source before showing it.
     * A Usenet stream is opened by the engine; its failure goes to [onUsenetFailure] and is thrown.
     */
    private suspend fun resolveForPlayback(
        stream: Stream,
        saveLastLink: Boolean,
        fallbackAttempt: Int = 0,
        fallbackReason: String? = null,
        onUsenetFailure: (String) -> Unit = {},
        onDebridFailure: (DebridResolveFailure) -> Unit
    ): StreamPlaybackInfo? {
        usenetSelectionStarted = true
        if (!stream.isUsenet()) com.nuvio.tv.core.usenet.UsenetSidecar.peek()?.cancelPrefetch(usenetPrefetchOwner)
        if (stream.isUsenet()) {
            val showLoadingStatus = playerSettingsDataStore.playerSettings.first().showPlayerLoadingStatus
            updateUiStateIfChanged {
                it.copy(
                    showDirectAutoPlayOverlay = true,
                    directAutoPlayMessage = when {
                        fallbackAttempt > 0 -> com.nuvio.tv.core.player.nextStreamMessage(context, fallbackAttempt, fallbackReason)
                        showLoadingStatus -> context.getString(R.string.usenet_opening)
                        else -> null
                    },
                    playbackErrorMessage = null
                )
            }
            return try {
                val resolved = com.nuvio.tv.core.usenet.UsenetSidecar.get(context).resolve(stream, season, episode, playbackProfileId)
                pendingUsenetPlayback.replace(requireNotNull(resolved.url))
                releaseResolveOverlay()
                // The session link ends with its session: the release itself is kept for reuse.
                getStreamForPlayback(resolved, saveLastLink = false).also { info ->
                    if (saveLastLink) saveUsenetLastLink(stream)
                    registerLatinoAudioHintIfAvailable(stream, playbackUrlFor(info))
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) {
                usenetSelectionStarted = false
                onUsenetFailure(e.message ?: context.getString(R.string.usenet_failed))
                throw e
            }
        }
        stream.serverTarget?.let { target -> return prepareServerStream(stream, target) }
        if (stream.youTubeIdToResolve() != null) {
            return resolveYouTubeStreamForPlayback(stream)
        }
        if (!directDebridResolver.shouldResolveToPlayableStream(stream)) {
            Log.d(TAG, "resolveStreamForPlayback: no debrid resolve needed, using direct URL")
            return getStreamForPlayback(stream, saveLastLink).also { info ->
                registerLatinoAudioHintIfAvailable(stream, playbackUrlFor(info))
            }
        }

        Log.d(TAG, "resolveStreamForPlayback: starting debrid resolve for stream=${stream.name} addon=${stream.addonName}")
        val resolveStartMs = System.currentTimeMillis()

        val showLoadingStatus = playerSettingsDataStore.playerSettings.first().showPlayerLoadingStatus
        updateUiStateIfChanged {
            it.copy(
                showDirectAutoPlayOverlay = true,
                directAutoPlayMessage = if (showLoadingStatus) {
                    context.getString(R.string.debrid_resolving_stream)
                } else {
                    null
                },
                playbackErrorMessage = null
            )
        }

        val basePlaybackInfo = getStreamForPlayback(stream)
        val result = directDebridResolver.resolve(stream, season, episode)
        val resolveMs = System.currentTimeMillis() - resolveStartMs
        Log.d(TAG, "resolveStreamForPlayback: debrid resolve completed in ${resolveMs}ms result=${result::class.simpleName}")

        return when (result) {
            is DirectDebridResolveResult.Success -> {
                releaseResolveOverlay()
                cancelStreamsLoad()
                val resolved = basePlaybackInfo.copy(
                    url = result.url,
                    isExternal = false,
                    isTorrent = false,
                    headers = null,
                    filename = result.filename ?: basePlaybackInfo.filename,
                    videoSize = result.videoSize ?: basePlaybackInfo.videoSize
                )
                StreamSidecarSubtitles.set(result.url, stream.subtitles)
                registerLatinoAudioHintIfAvailable(stream, result.url)
                // Save resolved URL to cache for reuse last link
                if (!result.url.isNullOrBlank()) {
                    pendingCacheSaveJob = viewModelScope.launch {
                        streamLinkCacheDataStore.save(
                            contentKey = streamCacheKey,
                            url = result.url,
                            streamName = resolved.streamName,
                            headers = null,
                            filename = resolved.filename,
                            videoHash = resolved.videoHash,
                            videoSize = resolved.videoSize,
                            bingeGroup = resolved.bingeGroup,
                            contentLanguage = contentLanguage,
                            year = year
                        )
                    }
                }
                resolved
            }
            DirectDebridResolveResult.MissingApiKey -> {
                onDebridFailure(DebridResolveFailure(context.getString(R.string.debrid_missing_api_key), refreshStreams = false))
                null
            }
            DirectDebridResolveResult.NotCached -> {
                onDebridFailure(DebridResolveFailure(context.getString(R.string.debrid_not_cached), refreshStreams = false))
                null
            }
            DirectDebridResolveResult.Stale -> {
                onDebridFailure(DebridResolveFailure(context.getString(R.string.debrid_stale_stream), refreshStreams = true))
                null
            }
            DirectDebridResolveResult.Error,
            is DirectDebridResolveResult.RateLimited -> {
                onDebridFailure(DebridResolveFailure(context.getString(R.string.debrid_resolution_failed), refreshStreams = false))
                null
            }
        }
    }

    /**
     * Resolves the stream auto source selection picked, falling back past a debrid result that
     * cannot be played.
     *
     * An expired result, one no longer cached or a failed resolve used to end the auto-play here and
     * show the list. With falling back to the next matching source on, the next stream the selection
     * would pick is resolved instead, up to the configured number of further sources, the way the
     * player falls back when a source fails to start. Only the last failure is shown. The sources
     * tried here are handed to the player, so its own fallback skips them and the count covers both.
     */
    suspend fun resolveAutoPlayStreamForPlayback(stream: Stream, progressPercent: Double = 0.0): StreamPlaybackInfo? {
        val settings = playerSettingsDataStore.playerSettings.first()
        // Usenet keeps its own fallback to the next Usenet results.
        if (!settings.streamAutoPlayFallbackActive || stream.isUsenet()) {
            return resolveStreamForPlayback(stream, progressPercent = progressPercent)
        }
        if (!stream.isExternal()) {
            preparePlaybackForStream(progressPercent)
        }
        val run = resolveWithSourceFallback<StreamPlaybackInfo, DebridResolveFailure>(
            first = stream,
            maxSources = settings.streamAutoPlayFallbackMaxSources,
            resolve = { candidate ->
                var failure: DebridResolveFailure? = null
                // A Usenet source goes through the Usenet fallback, which shows its own failure.
                val playbackInfo = if (candidate.isUsenet()) {
                    resolveStreamForPlayback(candidate, progressPercent = progressPercent)
                } else {
                    resolveForPlayback(candidate, saveLastLink = true) { failure = it }
                }
                when {
                    playbackInfo != null -> AutoPlayResolveAttempt.Resolved(playbackInfo)
                    // A failure other than a debrid one was already shown where it happened.
                    else -> failure?.let { AutoPlayResolveAttempt.Failed(it) } ?: AutoPlayResolveAttempt.Ended
                }
            },
            nextCandidate = { failed, triedKeys ->
                nextSourceFallbackCandidate(
                    streams = _uiState.value.allStreams,
                    settings = settings,
                    installedAddonNames = autoPlayInstalledAddonNames,
                    triedKeys = triedKeys,
                    failedAddonName = failed.addonName,
                    failedInfoHash = failed.getEffectiveInfoHash()
                )?.also { next ->
                    Log.i(
                        TAG,
                        "Auto-selected source from ${failed.addonName} could not be resolved, " +
                            "falling back to ${next.name ?: next.addonName} from ${next.addonName}"
                    )
                }
            }
        )
        val playbackInfo = run.resolved
        if (playbackInfo == null) {
            run.failure?.let { failure -> showDirectDebridPlaybackError(failure.message, failure.refreshStreams) }
            return null
        }
        // A source that needs no debrid resolve does not take down what a failed one showed.
        if (run.attempts > 0) releaseResolveOverlay()
        SourceFallbackHandoff.set(
            url = playbackUrlFor(playbackInfo),
            triedSources = SourceFallbackHandoff.TriedSources(keys = run.triedKeys, attempts = run.attempts)
        )
        return playbackInfo
    }

    private suspend fun prepareServerStream(stream: Stream, target: ServerPlaybackTarget): StreamPlaybackInfo? {
        val session = try {
            serverPlayback.prepare(target)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            updateUiStateIfChanged {
                it.copy(
                    showDirectAutoPlayOverlay = false,
                    directAutoPlayMessage = null,
                    playbackErrorMessage = context.getString(error.serverPlaybackMessageRes())
                )
            }
            return null
        }
        val playbackInfo = getStreamForPlayback(stream).copy(
            url = session.url,
            headers = session.headers.takeIf { it.isNotEmpty() },
            isServerStream = true
        )
        StreamSidecarSubtitles.set(session.url, session.subtitles + stream.subtitles)
        registerLatinoAudioHintIfAvailable(stream, session.url)
        return playbackInfo
    }

    private suspend fun resolveYouTubeStreamForPlayback(stream: Stream): StreamPlaybackInfo? {
        Log.d(TAG, "resolveStreamForPlayback: resolving YouTube stream=${stream.name} addon=${stream.addonName}")
        val showLoadingStatus = playerSettingsDataStore.playerSettings.first().showPlayerLoadingStatus
        updateUiStateIfChanged {
            it.copy(
                showDirectAutoPlayOverlay = true,
                directAutoPlayMessage = if (showLoadingStatus) {
                    context.getString(R.string.youtube_resolving_stream)
                } else {
                    null
                },
                playbackErrorMessage = null
            )
        }

        val resolved = youTubeStreamResolver.resolve(stream)
        if (resolved == null) {
            showDirectDebridPlaybackError(context.getString(R.string.youtube_resolution_failed), refreshStreams = false)
            return null
        }
        if (!_uiState.value.isDirectAutoPlayFlow) {
            updateUiStateIfChanged {
                it.copy(
                    showDirectAutoPlayOverlay = false,
                    directAutoPlayMessage = null
                )
            }
        } else {
            updateUiStateIfChanged {
                it.copy(directAutoPlayMessage = null)
            }
        }
        // The resolved URL stops working after a few hours, so it isn't kept for reusing the last link.
        return getStreamForPlayback(resolved, saveLastLink = false).also { info ->
            registerLatinoAudioHintIfAvailable(resolved, playbackUrlFor(info))
        }
    }

    fun onPlaybackErrorShown() {
        updateUiStateIfChanged { it.copy(playbackErrorMessage = null) }
    }

    /**
     * Lets a tracker ask its pre-play question while the source is still on screen. This is a read
     * only preparation; the player owns the actual start and the answer is kept for its stop.
     */
    suspend fun preparePlayback(playbackInfo: StreamPlaybackInfo, progressPercent: Double) {
        val item = buildScrobbleItem(playbackInfo) ?: return
        trackingScrobbleCoordinator.preparePlayback(item, progressPercent)
    }

    /**
     * Asks the pre-play question before a debrid resolve can put a resolving overlay on screen.
     * The source metadata is already in the screen's saved state; the resolved URL is irrelevant
     * to whether a rewatch should be offered, and building the item must not cancel stream loads.
     */
    suspend fun preparePlaybackForStream(progressPercent: Double) {
        val item = buildCurrentMediaScrobbleItem() ?: return
        trackingScrobbleCoordinator.preparePlayback(item, progressPercent)
    }

    private suspend fun registerLatinoAudioHintIfAvailable(stream: Stream, playbackUrl: String?) {
        if (!latinoFeaturesEnabled) return
        val targetUrl = playbackUrl?.takeIf { it.isNotBlank() } ?: return
        val cached = streamAudioProbeService.cachedProbeResult(stream)
        val hint = when {
            cached != null -> LatinoAudioHints.fromProbeResult(stream, cached, inherited = false)
            season != null -> streamAudioProbeService.inheritedPackResult(stream, season)
                ?.let { pack -> LatinoAudioHints.fromProbeResult(stream, pack, inherited = true) }
            else -> null
        } ?: return
        LatinoAudioHints.put(targetUrl, hint)
    }

    fun rememberPlayedPlugin(bingeGroup: String?) {
        pluginManager.recordPluginProviderPlay(bingeGroup)
    }

    fun onInternalPlayerLaunching(playbackInfo: StreamPlaybackInfo) {
        pendingUsenetPlayback.handoff(playbackInfo.url)
        usenetSelectionStarted = true
        com.nuvio.tv.core.usenet.UsenetSidecar.peek()?.cancelPrefetch(usenetPrefetchOwner)
        streamRepository.setLocalPluginSearchPaused(true)
        updateUiStateIfChanged {
            it.copy(showDirectAutoPlayOverlay = false, directAutoPlayMessage = null)
        }
    }

    /**
     * Returns true if an external player is currently active (launched but not yet returned).
     * Used to keep the overlay visible while external player is on screen.
     */
    fun isExternalPlayerActive(): Boolean = externalPlaybackTracker.isTracking

    fun isExternalPlayerAutoLaunch(): Boolean = externalPlaybackTracker.isAutoLaunch

    /** True when this screen was reached by an auto-next that the user has since aborted, so its
     *  pending auto-launch should be skipped (fall back to the source list). */
    fun isAutoNextContinuationAborted(): Boolean = externalPlaybackTracker.isAutoNextContinuationAborted()

    fun consumeAbortedAutoNextContinuation() = externalPlaybackTracker.consumeAbortedAutoNextContinuation()

    /** Release the MainActivity auto-next loader once this Stream screen has settled. Hides the
     *  overlay only; it must not abort the chain, or a fast settle would suppress the next advance. */
    fun dismissExternalAutoNextOverlay(forceRelease: Boolean = false) {
        externalPlaybackTracker.releaseAutoNextOverlay(forceRelease = forceRelease)
    }

    /** Set to true when external player is launched, reset on stop. */
    private var externalPlayerLaunched = false
    private var externalPlayerLaunchTimeMs = 0L

    // Foreground gate for the stuck-loader timeout; healthy external playback
    // backgrounds us (ON_STOP). True at init since the screen starts visible.
    private val hostInForeground = MutableStateFlow(true)

    fun onHostStopped() {
        usenetPlayerLaunchJob?.cancel()
        usenetPlayerLaunchJob = null
        abandonPendingUsenetPlayback()
        if (streamResolutionJob?.isActive == true) {
            streamResolutionJob?.cancel()
            streamResolutionJob = null
            updateUiStateIfChanged { it.copy(showDirectAutoPlayOverlay = false, directAutoPlayMessage = null) }
        }
        hostInForeground.value = false
        com.nuvio.tv.core.usenet.UsenetSidecar.peek()?.cancelPrefetch(usenetPrefetchOwner)
    }

    private fun prefetchTopUsenet(streams: List<Stream> = _uiState.value.allStreams) {
        if (usenetSelectionStarted || !hostInForeground.value) return
        streams.firstOrNull { it.isUsenet() }?.let {
            val sidecar = com.nuvio.tv.core.usenet.UsenetSidecar.get(context)
            sidecar.prewarmForSources()
            sidecar.prefetch(usenetPrefetchOwner, it, season, episode, playbackProfileId)
        }
    }
    private var externalOverlayHideJob: kotlinx.coroutines.Job? = null

    fun stopExternalPlayerTracking() {
        if (!externalPlayerLaunched) return
        // Ignore if called during subtitle fetch (MAX_VALUE) or within 500ms of
        // actual player launch — this is a spurious ON_RESUME from DisposableEffect
        // registration, not a real return from external player.
        if (externalPlayerLaunchTimeMs == Long.MAX_VALUE) return
        if (System.currentTimeMillis() - externalPlayerLaunchTimeMs < 500L) return
        externalPlayerLaunched = false
        externalPlayerLaunchTimeMs = 0L
        if (isTorrentStreamStarted) {
            torrentService.stopStream()
            isTorrentStreamStarted = false
        }
        // Like the torrent above: otherwise the engine keeps the session's memory and connections.
        pendingUsenetPlayback.externalPlayerReturned()
        if (com.nuvio.tv.core.player.ZidooPlayerMonitor.isZidooDevice()) {
            externalPlaybackTracker.dismissOverlayOnly()
        } else {
            externalPlaybackTracker.stopTracking()
        }
        streamRepository.setLocalPluginSearchPaused(false)
        updateUiStateIfChanged {
            it.copy(
                showDirectAutoPlayOverlay = false,
                directAutoPlayMessage = null,
                directAutoPlayProgress = null
            )
        }
        // Secondary cover. The primary flash fix is the tracker's auto-next loader (raised in
        // MainActivity.onStart on return); this just keeps the stream-screen loader up ~0.7s so
        // the episode list can't paint underneath during the handoff. On auto-next, navigation
        // replaces this screen first; on a plain exit the cover lingers ~0.7s then the list shows.
        externalOverlayHideJob?.cancel()
        externalOverlayHideJob = viewModelScope.launch {
            kotlinx.coroutines.delay(700L)
            updateUiStateIfChanged { it.copy(externalPlayerOverlayVisible = false) }
        }
    }

    /** Takes down what a debrid or Usenet resolve put on screen, keeping the direct auto-play cover itself. */
    private fun releaseResolveOverlay() {
        if (!_uiState.value.isDirectAutoPlayFlow) {
            updateUiStateIfChanged {
                it.copy(
                    showDirectAutoPlayOverlay = false,
                    directAutoPlayMessage = null
                )
            }
        } else {
            updateUiStateIfChanged {
                it.copy(directAutoPlayMessage = null)
            }
        }
    }

    private fun showDirectDebridPlaybackError(message: String, refreshStreams: Boolean) {
        abandonPendingUsenetPlayback()
        directAutoPlayFlowEnabledForSession = false
        updateUiStateIfChanged {
            it.copy(
                isDirectAutoPlayFlow = false,
                showDirectAutoPlayOverlay = false,
                directAutoPlayMessage = null,
                autoPlayStream = null,
                playbackErrorMessage = message
            )
        }
        if (refreshStreams) {
            loadStreams(forceRefresh = true)
        }
    }

    /**
     * Gets the selected stream for playback
     */
    fun getStreamForPlayback(stream: Stream, saveLastLink: Boolean = true): StreamPlaybackInfo {
        cancelStreamsLoad()
        val playbackInfo = StreamPlaybackInfo(
            url = stream.getStreamUrl(),
            title = _uiState.value.title,
            streamName = stream.name ?: stream.addonName,
            year = year,
            isExternal = stream.isExternal(),
            isTorrent = stream.isTorrent(),
            infoHash = stream.getEffectiveInfoHash(),
            ytId = stream.ytId,
            headers = stream.behaviorHints?.proxyHeaders?.request,
            contentId = contentId ?: videoId.substringBefore(":"),  // Use explicit contentId or extract from videoId
            contentType = contentType,
            contentName = contentName ?: title,
            poster = poster,
            backdrop = backdrop,
            logo = logo,
            videoId = videoId,
            season = season,
            episode = episode,
            episodeTitle = episodeName,
            bingeGroup = stream.behaviorHints?.bingeGroup,
            profileId = playbackProfileId,
            filename = stream.behaviorHints?.filename,
            videoHash = stream.behaviorHints?.videoHash,
            videoSize = stream.behaviorHints?.videoSize,
            addonName = stream.addonName,
            addonLogo = stream.addonLogo,
            streamDescription = stream.description,
            fileIdx = stream.getEffectiveFileIdx(),
            sources = stream.sources,
            contentLanguage = contentLanguage,
            audioDelayMs = stream.behaviorHints?.audioDelayMs,
            audioDelayLanguage = stream.behaviorHints?.audioDelayLanguage,
            clearKeys = stream.behaviorHints?.clearKeys,
            streamType = stream.declaredType,
            releaseGroup = ReleaseGroupLatinoStats.groupOf(stream),
            debridService = stream.clientResolve?.service
        )
        StreamSidecarSubtitles.set(playbackUrlFor(playbackInfo), stream.subtitles)

        val url = playbackInfo.url
        if (saveLastLink && !url.isNullOrBlank() && !playbackInfo.isExternal) {
            pendingCacheSaveJob = viewModelScope.launch {
                streamLinkCacheDataStore.save(
                    contentKey = streamCacheKey,
                    url = url,
                    streamName = playbackInfo.streamName,
                    headers = playbackInfo.headers,
                    filename = playbackInfo.filename,
                    videoHash = playbackInfo.videoHash,
                    videoSize = playbackInfo.videoSize,
                    bingeGroup = playbackInfo.bingeGroup,
                    contentLanguage = contentLanguage,
                    year = year,
                    audioDelayMs = playbackInfo.audioDelayMs,
                    audioDelayLanguage = playbackInfo.audioDelayLanguage,
                    clearKeys = playbackInfo.clearKeys,
                    addonName = playbackInfo.addonName,
                    addonLogo = playbackInfo.addonLogo,
                    streamDescription = playbackInfo.streamDescription
                )
            }
        }
        return playbackInfo
    }

    /** Only built-in releases: their providers are rebuilt from today's settings when reused. */
    private fun saveUsenetLastLink(stream: Stream) {
        val nzbUrl = stream.nzbUrl ?: return
        if (stream.builtInUsenetRank == null) return
        pendingCacheSaveJob = viewModelScope.launch {
            // The link cache is not encrypted: the link is kept without its indexer's API key.
            // Without the sources to find the key in it, the link is not kept at all.
            val sources = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { usenetSourceSettings.read() }.getOrNull()
            } ?: return@launch
            streamLinkCacheDataStore.save(
                contentKey = streamCacheKey,
                url = "",
                streamName = stream.name ?: stream.addonName,
                headers = null,
                videoSize = stream.behaviorHints?.videoSize,
                contentLanguage = contentLanguage,
                year = year,
                nzbUrl = com.nuvio.tv.core.usenet.BuiltInUsenetService.withoutApiKeys(nzbUrl, sources),
                releaseTitle = stream.title,
                publishedAt = stream.publishedAt,
                usenetSeason = stream.usenetSeason,
                usenetEpisode = stream.usenetEpisode
            )
        }
    }

    suspend fun awaitStreamLinkCacheSave() {
        pendingCacheSaveJob?.join()
    }

    private suspend fun persistBingeGroupForPlayback(playbackInfo: StreamPlaybackInfo) {
        val cid = playbackInfo.contentId?.takeIf { it.isNotBlank() } ?: return
        val releaseGroup = playbackInfo.releaseGroup ?: (playbackInfo.filename ?: playbackInfo.streamName)
            .let { com.nuvio.tv.core.streams.ReleaseNameValues.releaseGroup(it) }
            ?.lowercase()
            ?.replace(" ", "")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        bingeGroupCacheDataStore.replace(
            contentId = cid,
            bingeGroup = playbackInfo.bingeGroup,
            filename = playbackInfo.filename,
            infoHash = playbackInfo.infoHash,
            releaseGroup = releaseGroup,
            service = playbackInfo.debridService
        )
    }

    fun persistBingeGroupForStream(stream: Stream) {
        val cid = contentId?.takeIf { it.isNotBlank() } ?: return
        val bg = stream.behaviorHints?.bingeGroup
        val fn = stream.behaviorHints?.filename
        val ih = stream.getEffectiveInfoHash()
        val rg = ReleaseGroupLatinoStats.groupOf(stream)
        val svc = stream.clientResolve?.service
        viewModelScope.launch {
            bingeGroupCacheDataStore.replace(cid, bg, fn, ih, rg, svc)
        }
    }

    override fun onCleared() {
        usenetPlayerLaunchJob?.cancel()
        abandonPendingUsenetPlayback()
        pendingUsenetPlayback.externalPlayerReturned()
        streamResolutionJob?.cancel()
        com.nuvio.tv.core.usenet.UsenetSidecar.peek()?.cancelPrefetch(usenetPrefetchOwner)
        super.onCleared()
        if (isTorrentStreamStarted && !externalPlaybackTracker.isOwningTorrentStream) {
            torrentService.stopStream()
            isTorrentStreamStarted = false
        }
        externalOverlayHideJob?.cancel()
        streamFocusProbeJob?.cancel()
        batchProbeJob?.cancel()
        streamLoadScope?.cancel()
        streamLoadScope = null
        streamLoadJob = null
        sourceChipErrorDismissJob?.cancel()
    }

    /**
     * Get the resume position (in ms) for the given playback info.
     * Returns 0 if no progress is saved.
     */
    suspend fun getResumePositionMs(playbackInfo: StreamPlaybackInfo): Long {
        val contentId = playbackInfo.contentId ?: return 0L
        val progress = if (playbackInfo.season != null && playbackInfo.episode != null) {
            watchProgressRepository.getEpisodeProgress(
                contentId,
                playbackInfo.season,
                playbackInfo.episode,
                playbackInfo.profileId
            )
        } else {
            watchProgressRepository.getProgress(contentId, playbackInfo.profileId)
        }
        val wp = progress.first() ?: return 0L
        // Don't resume if completed
        if (wp.isCompleted()) return 0L
        return wp.position
    }

    /**
     * Launch external player via the centralized [ExternalPlaybackTracker].
     * Handles metadata, keep-alive service, Zidoo polling, and ActivityResult - all
     * independently of composable lifecycle.
     *
     * If "Forward subtitles to external player" is enabled, fetches subtitles in
     * preferred language before launching (with overlay feedback).
     */
    suspend fun launchExternalPlayer(
        playbackInfo: StreamPlaybackInfo,
        url: String,
        resumePositionMs: Long = 0L,
        startFromBeginning: Boolean = false,
        autoLaunch: Boolean = false,
        context: android.content.Context
    ) {
        val usenet = com.nuvio.tv.core.usenet.UsenetSidecar.isSessionUrl(url)
        val launchJob = kotlinx.coroutines.currentCoroutineContext()[Job]
        if (usenet) usenetPlayerLaunchJob = launchJob
        try {
            launchExternalPlayerPrepared(playbackInfo, url, resumePositionMs, startFromBeginning, autoLaunch, context)
        } finally {
            if (usenet && usenetPlayerLaunchJob === launchJob) usenetPlayerLaunchJob = null
            // After a successful launch handoff this is a no-op. Otherwise an
            // exception/cancellation during subtitle or resume preparation must
            // release the session that never reached a player.
            if (usenet) pendingUsenetPlayback.release(url)
        }
    }

    private suspend fun launchExternalPlayerPrepared(
        playbackInfo: StreamPlaybackInfo,
        url: String,
        resumePositionMs: Long,
        startFromBeginning: Boolean,
        autoLaunch: Boolean,
        context: android.content.Context
    ) {
        /*
         * The question is asked from the selected source before resolve; this path only launches
         * the player after that answer. Do not ask again here.
         */
        streamRepository.setLocalPluginSearchPaused(true)
        externalOverlayHideJob?.cancel()
        // Preserve the current message; blanking it made the card's Crossfade flash
        // empty before the subtitle/skip fetch set the next one.
        updateUiStateIfChanged {
            it.copy(
                showDirectAutoPlayOverlay = true,
                externalPlayerOverlayVisible = true
            )
        }

        // Persist only the stream that actually launches. A missing group clears stale reuse state.
        persistBingeGroupForPlayback(playbackInfo)
        if (latinoFeaturesEnabled) {
            LatinoAudioHints.take(url)?.let { hint ->
                NuvioEvents.emit(
                    "audio_hint_skipped",
                    "k" to hint.streamKey,
                    "engine" to "external",
                    "trackNumber" to hint.trackNumber,
                    "ordinal" to hint.ordinal,
                    "reason" to "external"
                )
            }
        }

        var playUrl = url
        if (playbackInfo.isTorrent || url.startsWith("torrent:")) {
            val torrentSettingsData = torrentSettings.settings.first()
            val statsHidden = torrentSettingsData.hideTorrentStats

            updateUiStateIfChanged {
                it.copy(
                    directAutoPlayMessage = context.getString(R.string.player_torrent_starting_engine),
                    directAutoPlayProgress = null
                )
            }
            
            val fileLimit = playbackInfo.videoSize ?: Long.MAX_VALUE
            val preloadTarget = minOf(5_242_880L, fileLimit)

            val preloadCompleted = kotlinx.coroutines.CompletableDeferred<Unit>()
            val statsJob = viewModelScope.launch {
                torrentService.state.collectLatest { torrentState ->
                    when (torrentState) {
                        is TorrentState.Idle -> { /* No-op */ }
                        is TorrentState.Connecting -> {
                            updateUiStateIfChanged {
                                it.copy(
                                    directAutoPlayMessage = context.getString(R.string.player_torrent_connecting_peers),
                                    directAutoPlayProgress = null
                                )
                            }
                        }
                        is TorrentState.Streaming -> {
                            val message = if (statsHidden) {
                                null
                            } else {
                                val speed = formatSpeed(context, torrentState.downloadSpeed)
                                val peerInfo = context.getString(R.string.player_torrent_peer_info, torrentState.seeds, torrentState.peers)
                                val mbLoaded = formatMB(context, torrentState.loadedBytes)
                                context.getString(R.string.player_torrent_loading_status, mbLoaded, peerInfo, speed)
                            }

                            val progress = (torrentState.deliveredBytes.toFloat() / preloadTarget).coerceIn(0f, 1f)

                            updateUiStateIfChanged {
                                it.copy(
                                    directAutoPlayMessage = message,
                                    directAutoPlayProgress = progress
                                )
                            }

                            if (torrentState.deliveredBytes >= preloadTarget) {
                                preloadCompleted.complete(Unit)
                            }
                        }
                        is TorrentState.Error -> {
                            preloadCompleted.completeExceptionally(Exception(torrentState.message))
                        }
                    }
                }
            }

            var call: okhttp3.Call? = null
            var fetchJob: kotlinx.coroutines.Job? = null
            var keepStreamForPlayer = false
            try {
                val trackers = playbackInfo.sources
                    ?.filter { it.startsWith("tracker:") }
                    ?.map { it.removePrefix("tracker:") }
                    ?: emptyList()
                val localUrl = torrentService.startStream(
                    infoHash = playbackInfo.infoHash ?: "",
                    fileIdx = playbackInfo.fileIdx,
                    filename = playbackInfo.filename,
                    trackers = trackers
                )
                playUrl = localUrl
                isTorrentStreamStarted = true

                val client = okhttp3.OkHttpClient.Builder()
                    .dns(com.nuvio.tv.core.network.IPv4FirstDns())
                    .socketFactory(com.nuvio.tv.core.network.NoDelaySocketFactory)
                    .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
                    .build()
                val request = okhttp3.Request.Builder()
                    .url(localUrl)
                    .build()
                val activeCall = client.newCall(request)
                call = activeCall

                fetchJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    try {
                        activeCall.execute().use { response ->
                            if (response.isSuccessful) {
                                val byteStream = response.body?.byteStream()
                                val buffer = ByteArray(16384)
                                while (this@launch.isActive) {
                                    val read = byteStream?.read(buffer) ?: -1
                                    if (read == -1) break
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.d(TAG, "Preload background HTTP request cancelled or failed: ${e.message}")
                    }
                }

                val preloaded = kotlinx.coroutines.withTimeoutOrNull(60_000L) {
                    preloadCompleted.await()
                    true
                } ?: false

                if (!preloaded) {
                    throw Exception(context.getString(R.string.torrent_error_start_timeout, 60))
                }
                keepStreamForPlayer = true
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start torrent stream for external player", e)
                updateUiStateIfChanged {
                    it.copy(
                        showDirectAutoPlayOverlay = false,
                        externalPlayerOverlayVisible = false,
                        directAutoPlayMessage = null,
                        directAutoPlayProgress = null,
                        playbackErrorMessage = context.getString(
                            R.string.player_error_failed_start_torrent,
                            e.message ?: context.getString(R.string.error_unknown)
                        )
                    )
                }
                externalPlaybackTracker.releaseAutoNextOverlay(forceRelease = true)
                streamRepository.setLocalPluginSearchPaused(false)
                return
            } finally {
                call?.cancel()
                fetchJob?.cancel()
                statsJob.cancel()
                if (!keepStreamForPlayer && isTorrentStreamStarted) {
                    torrentService.stopStream()
                    isTorrentStreamStarted = false
                }
            }
        }

        externalPlayerLaunched = true
        // Block stopExternalPlayerTracking during subtitle fetch and player launch.
        // Will be set to real timestamp right before the player intent is sent.
        externalPlayerLaunchTimeMs = Long.MAX_VALUE

        val contentId = playbackInfo.contentId ?: videoId.substringBefore(":")
        val metadata = com.nuvio.tv.core.player.ExternalPlaybackMetadata(
            contentId = contentId,
            contentType = playbackInfo.contentType ?: "movie",
            contentName = playbackInfo.contentName ?: playbackInfo.title,
            poster = playbackInfo.poster,
            backdrop = playbackInfo.backdrop,
            logo = playbackInfo.logo,
            videoId = playbackInfo.videoId ?: contentId,
            season = playbackInfo.season,
            episode = playbackInfo.episode,
            episodeTitle = playbackInfo.episodeTitle,
            year = playbackInfo.year,
            profileId = playbackInfo.profileId
        )

        var launched = false
        try {
            val settings = playerSettingsDataStore.playerSettings.first()
            val subtitleInputs = if (settings.externalPlayerForwardSubtitles) {
                fetchSubtitlesForExternalPlayer(metadata, playbackInfo, settings)
            } else {
                null
            }
            if (settings.externalPlayerSendSkipSegments) {
                updateUiStateIfChanged {
                    it.copy(
                        directAutoPlayMessage = if (settings.showPlayerLoadingStatus) {
                            context.getString(R.string.external_player_loading_skip_segments)
                        } else {
                            null
                        },
                        directAutoPlayProgress = null
                    )
                }
            }

            // Set timestamp right before actual launch so the 500ms guard
            // protects against spurious ON_RESUME after the player intent is sent.
            externalPlayerLaunchTimeMs = System.currentTimeMillis()

            launched = externalPlaybackTracker.launchPlayer(
                metadata = metadata,
                url = playUrl,
                title = metadata.buildPlayerTitle(),
                headers = playbackInfo.headers,
                resumePositionMs = resumePositionMs,
                startFromBeginning = startFromBeginning,
                subtitles = subtitleInputs,
                autoLaunch = autoLaunch,
                nextEpisodeSnapshot = playbackMetaVideos?.let { videos ->
                    externalPlaybackTracker.resolveNextEpisodeSnapshot(metadata, videos)
                },
                ownsTorrentStream = isTorrentStreamStarted,
                context = context
            )
            if (launched) {
                rememberPlayedPlugin(playbackInfo.bingeGroup)
                // The external player cannot close the Usenet session; stopExternalPlayerTracking does.
                pendingUsenetPlayback.handoffExternal(playbackInfo.url)
            }
        } finally {
            if (!launched) {
                pendingUsenetPlayback.release(playbackInfo.url)
                abortExternalHandoff()
            }
        }
    }

    private fun abortExternalHandoff() {
        if (externalPlaybackTracker.isOwningTorrentStream) return
        streamRepository.setLocalPluginSearchPaused(false)
        externalPlayerLaunched = false
        externalPlayerLaunchTimeMs = 0L
        if (isTorrentStreamStarted) {
            torrentService.stopStream()
            isTorrentStreamStarted = false
        }
        updateUiStateIfChanged {
            it.copy(
                showDirectAutoPlayOverlay = false,
                externalPlayerOverlayVisible = false,
                directAutoPlayMessage = null,
                directAutoPlayProgress = null
            )
        }
    }

    /**
     * Fetch subtitles in preferred language for external player.
     * Shows "Loading subtitles..." on overlay during fetch.
     * Returns null on failure (player launches without subtitles).
     */
    private suspend fun fetchSubtitlesForExternalPlayer(
        metadata: com.nuvio.tv.core.player.ExternalPlaybackMetadata,
        playbackInfo: StreamPlaybackInfo,
        settings: PlayerSettings
    ): List<com.nuvio.tv.core.player.SubtitleInput>? {
        val preferred = settings.subtitleStyle.preferredLanguage.trim().lowercase()
        if (preferred == "none") return null

        val preferredLanguages = listOfNotNull(
            preferred,
            settings.subtitleStyle.secondaryPreferredLanguage?.trim()?.lowercase()
                ?.takeIf { it != "none" && it.isNotBlank() }
        ).distinct()

        if (preferredLanguages.isEmpty()) return null

        val showLoadingStatus = settings.showPlayerLoadingStatus
        updateUiStateIfChanged {
            it.copy(
                directAutoPlayMessage = if (showLoadingStatus) {
                    context.getString(R.string.subtitle_loading_addon)
                } else {
                    null
                }
            )
        }

        return try {
            val addonSubtitles = subtitleRepository.getSubtitles(
                type = metadata.contentType,
                id = metadata.contentId,
                videoId = metadata.videoId,
                videoHash = playbackInfo.videoHash,
                videoSize = playbackInfo.videoSize,
                filename = playbackInfo.filename,
                onProgress = { completed, total, addonName ->
                    val msg = if (completed == 0) {
                        context.getString(R.string.player_loading_subtitles_from, total)
                    } else if (addonName != null) {
                        context.getString(R.string.player_loading_subtitles_addon, addonName, completed, total)
                    } else {
                        context.getString(R.string.player_loading_subtitles_progress, completed, total)
                    }
                    if (showLoadingStatus) {
                        updateUiStateIfChanged { it.copy(directAutoPlayMessage = msg) }
                    }
                }
            )
            val allSubtitles = (
                StreamSidecarSubtitles.forUrl(playbackUrlFor(playbackInfo).orEmpty()) + addonSubtitles
            ).distinctBy { "${it.id}|${it.url}" }

            // Filter to preferred languages only, treating Spanish regional
            // variants (es / es-419 / spa / spl) as a single family.
            val filtered = allSubtitles.filter { subtitle ->
                preferredLanguages.any { lang ->
                    com.nuvio.tv.ui.screens.player.PlayerSubtitleUtils.matchesLanguageFamily(
                        subtitle.lang, lang
                    )
                }
            }

            if (filtered.isEmpty()) {
                Log.d(TAG, "No subtitles found for preferred languages: $preferredLanguages")
                null
            } else {
                Log.d(TAG, "Found ${filtered.size} subtitles for external player, downloading to cache...")
                val inputs = filtered.map { subtitle ->
                    com.nuvio.tv.core.player.SubtitleInput(
                        url = subtitle.url,
                        name = "${subtitle.getDisplayLanguage()} - ${subtitle.addonName}",
                        lang = subtitle.lang
                    )
                }
                // Download subtitle files to local cache and convert to content:// URIs
                subtitleFileCache.cacheSubtitles(
                    inputs,
                    episode?.let { com.nuvio.tv.core.player.SubtitleEpisode(season = season, episode = it) },
                )
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (e: Exception) {
            Log.w(TAG, "Failed to fetch subtitles for external player", e)
            null
        }
    }

    private fun buildScrobbleItem(playbackInfo: StreamPlaybackInfo): TrackingMediaReference? =
        buildScrobbleItem(
            contentId = playbackInfo.contentId,
            contentType = playbackInfo.contentType,
            videoId = playbackInfo.videoId,
            title = playbackInfo.contentName ?: playbackInfo.title,
            releaseInfo = playbackInfo.year,
            seasonNumber = playbackInfo.season,
            episodeNumber = playbackInfo.episode,
            episodeTitle = playbackInfo.episodeTitle
        )

    /**
     * Builds the tracking item from the screen's own metadata, without touching the stream loader.
     *
     * The selected source does not change the item: the player already resolved the same fields
     * from the saved state when it built its own scrobble. The question only needs that item, so it
     * must not call `getStreamForPlayback`, which cancels the current stream and badge loads.
     */
    private fun buildCurrentMediaScrobbleItem(): TrackingMediaReference? =
        buildScrobbleItem(
            contentId = contentId ?: videoId.substringBefore(":"),
            contentType = contentType,
            videoId = videoId,
            title = contentName ?: title,
            releaseInfo = year,
            seasonNumber = season,
            episodeNumber = episode,
            episodeTitle = episodeName
        )

    /**
     * The single item builder shared by the pre-play question and the player paths, so the two
     * cannot disagree about the series, episode, or external ids the grant is keyed by.
     */
    private fun buildScrobbleItem(
        contentId: String?,
        contentType: String?,
        videoId: String?,
        title: String?,
        releaseInfo: String?,
        seasonNumber: Int?,
        episodeNumber: Int?,
        episodeTitle: String?
    ): TrackingMediaReference? {
        val rawContentId = contentId ?: return null
        val reference = buildTrackingMediaReference(
            contentType = contentType ?: "movie",
            parentMetaId = rawContentId,
            videoId = videoId,
            title = title,
            releaseInfo = releaseInfo,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            episodeTitle = episodeTitle
        )
        return reference.takeIf { media ->
            media.hasResolvableIdentity &&
                (media.kind == TrackingMediaKind.MOVIE ||
                    media.kind == TrackingMediaKind.ANIME ||
                    media.episode != null)
        }
    }

}

data class StreamPlaybackInfo(
    val url: String?,
    val title: String,
    val streamName: String,
    val year: String?,
    val isExternal: Boolean,
    val isTorrent: Boolean,
    val infoHash: String?,
    val ytId: String?,
    val headers: Map<String, String>?,
    // Watch progress metadata
    val contentId: String?,
    val contentType: String?,
    val contentName: String?,
    val poster: String?,
    val backdrop: String?,
    val logo: String?,
    val videoId: String?,
    val season: Int?,
    val episode: Int?,
    val episodeTitle: String?,
    val bingeGroup: String?,
    val profileId: Int,
    val filename: String? = null,
    val videoHash: String? = null,
    val videoSize: Long? = null,
    val addonName: String? = null,
    val addonLogo: String? = null,
    val streamDescription: String? = null,
    val fileIdx: Int? = null,
    val sources: List<String>? = null,
    val contentLanguage: String? = null,
    val audioDelayMs: Int? = null,
    val audioDelayLanguage: String? = null,
    /** ClearKey DRM pairs: only the internal player can be handed them. */
    val clearKeys: String? = null,
    val isServerStream: Boolean = false,
    /** The link was taken from the reuse-last-link cache, not picked fresh from add-ons. */
    val fromLinkCache: Boolean = false,
    val streamType: String? = null,
    val releaseGroup: String? = null,
    val debridService: String? = null
) {
    /** A media server link or ClearKey keys cannot be handed to an external player. */
    val forcesInternalPlayer: Boolean get() = isServerStream || clearKeys != null
}

/** A debrid result that could not be played: what to show, and whether the results are stale. */
private data class DebridResolveFailure(val message: String, val refreshStreams: Boolean)

private fun playbackUrlFor(playbackInfo: StreamPlaybackInfo): String? =
    playbackInfo.url?.takeIf { it.isNotBlank() }
        ?: if (playbackInfo.isTorrent) playbackInfo.infoHash?.let { "torrent://$it" } else null

private fun Stream.isReadyForDebridPreparation(): Boolean =
    getStreamUrl() == null &&
        (isDirectDebrid() || (needsLocalDebridResolve() && debridCacheStatus?.state == StreamDebridCacheState.CACHED))

private fun localizeGenreString(context: android.content.Context, value: String): String =
    value.split('•', ',')
        .map { localizedGenreLabel(context, it.trim()) }
        .filter { it.isNotBlank() }
        .joinToString(" • ")

private fun formatSpeed(context: android.content.Context, bytesPerSec: Long): String {
    return when {
        bytesPerSec >= 1_048_576 -> context.getString(R.string.unit_speed_mb_s, String.format("%.1f", bytesPerSec / 1_048_576.0))
        bytesPerSec >= 1_024 -> context.getString(R.string.unit_speed_kb_s, String.format("%.0f", bytesPerSec / 1_024.0))
        else -> context.getString(R.string.unit_speed_b_s, bytesPerSec)
    }
}

private fun formatMB(context: android.content.Context, bytes: Long): String =
    context.getString(R.string.unit_size_mb, String.format("%.1f", bytes / 1_048_576.0))
