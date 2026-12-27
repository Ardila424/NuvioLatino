@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.ui.util.towardEnd
import com.nuvio.tv.ui.util.isRtlLayout
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import com.nuvio.tv.core.diagnostics.NuvioEvents
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import android.view.KeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import coil3.request.ImageRequest
import coil3.request.crossfade
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import com.nuvio.tv.core.party.PartySource
import com.nuvio.tv.core.party.matches
import com.nuvio.tv.ui.util.contentTextDirection
import com.nuvio.tv.ui.util.toAbsoluteAlignment
import com.nuvio.tv.ui.util.localizeEpisodeTitle
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.nuvio.tv.core.player.ExternalPlayerLauncher
import com.nuvio.tv.core.streams.NativeStreamBadgeDetector
import com.nuvio.tv.core.streams.StreamBadgePlacement
import com.nuvio.tv.core.util.AppLanguage
import com.nuvio.tv.core.streams.StreamBadgeSettings
import com.nuvio.tv.data.local.PlayerPreference
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBadge
import com.nuvio.tv.ui.components.SourceChipItem
import com.nuvio.tv.ui.components.SourceChipStatus
import com.nuvio.tv.ui.components.P2pConsentDialog
import com.nuvio.tv.ui.components.StreamInlineBadges
import com.nuvio.tv.ui.components.displayBadges
import com.nuvio.tv.ui.components.hasVerifiedLatinoBadge
import com.nuvio.tv.ui.components.withoutLatinoProvenance
import com.nuvio.tv.ui.components.StreamOption
import com.nuvio.tv.ui.components.StreamOptionDialog
import com.nuvio.tv.ui.components.StreamRefreshChip
import com.nuvio.tv.ui.components.StreamToolbarChip
import com.nuvio.tv.ui.components.StreamToolbarText
import com.nuvio.tv.ui.components.RewatchPromptOverlay
import com.nuvio.tv.ui.components.StreamBadgeChips
import com.nuvio.tv.ui.components.StreamsSkeletonList
import com.nuvio.tv.ui.components.labelRes
import com.nuvio.tv.ui.screens.player.LoadingOverlay
import com.nuvio.tv.ui.screens.player.AddonFilterChips
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.navigation.sourceSelectionRestoreTarget
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope

import kotlinx.coroutines.delay as coroutineDelay
import kotlinx.coroutines.launch as coroutineLaunch
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.res.stringResource
import com.nuvio.tv.R
import android.util.Log
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource

private val MULTILINE_DESCRIPTION_REGEX = Regex("\\s*\\r?\\n\\s*")


@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun StreamScreen(
    viewModel: StreamScreenViewModel = hiltViewModel(),
    startFromBeginning: Boolean = false,
    restoreSourceSelection: Boolean = false,
    onSourceSelectionRestoreHandled: () -> Unit = {},
    onBackPress: () -> Unit,
    onStreamSelected: (StreamPlaybackInfo) -> Unit,
    onAutoPlayResolved: (StreamPlaybackInfo) -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val watchProgress by viewModel.watchProgress.collectAsStateWithLifecycle()
    val resumeProgress = streamResumeProgress(watchProgress, startFromBeginning)
    val resumePositionMs = resumeProgress?.position?.takeIf { it > 0L }
    val resumePercent = resumeProgress?.progressPercentage?.takeIf { it > 0f }
    val resumeText = when {
        resumePositionMs != null -> stringResource(
            R.string.stream_resume_from_time,
            com.nuvio.tv.ui.screens.detail.formatPlaybackTime(resumePositionMs)
        )
        resumePercent != null -> stringResource(R.string.stream_resume_from_percent, (resumePercent * 100).toInt())
        else -> null
    }
    val sharedStream by viewModel.sharedStream.collectAsStateWithLifecycle()
    val partySource by viewModel.partySource.collectAsStateWithLifecycle()
    val playerPreference by viewModel.playerPreference.collectAsStateWithLifecycle(
        initialValue = null
    )
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val latinoFeaturesEnabled = AppLanguage.latinoFeaturesEnabled(LocalConfiguration.current)
    LaunchedEffect(latinoFeaturesEnabled) {
        viewModel.setLatinoFeaturesEnabled(latinoFeaturesEnabled)
    }
    var focusedStreamIndex by rememberSaveable { mutableStateOf(0) }
    var restoreFocusedStream by rememberSaveable { mutableStateOf(false) }
    var pendingRestoreOnResume by rememberSaveable { mutableStateOf(false) }
    var showPlayerChoiceDialog by remember { mutableStateOf(false) }
    var pendingPlaybackInfo by remember { mutableStateOf<StreamPlaybackInfo?>(null) }
    var showP2pConsentDialog by remember { mutableStateOf(false) }
    var pendingTorrentPlaybackInfo by remember { mutableStateOf<StreamPlaybackInfo?>(null) }
    val p2pEnabled by viewModel.p2pEnabled.collectAsStateWithLifecycle(initialValue = false)
    val streamBadgeSettings by viewModel.streamBadgeSettings.collectAsStateWithLifecycle(
        initialValue = StreamBadgeSettings()
    )
    val scope = rememberCoroutineScope()

    /*
     * Host the question in this screen, beside the P2P consent dialog, instead of the activity
     * level overlay. The local host is what makes the dialog appear over the source list before the
     * player is navigated to; the activity host remains only as a fallback for questions raised
     * after this screen is gone.
     */
    DisposableEffect(viewModel.rewatchConsentRepository) {
        viewModel.rewatchConsentRepository.setLocalHostActive(true)
        onDispose {
            viewModel.rewatchConsentRepository.setLocalHostActive(false)
            if (viewModel.rewatchConsentRepository.question.value != null) {
                viewModel.rewatchConsentRepository.dismiss()
            }
        }
    }

    val streamHazeState = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) HazeState() else null
    }

    LaunchedEffect(restoreSourceSelection) {
        if (restoreSourceSelection) {
            pendingRestoreOnResume = false
            restoreFocusedStream = true
        }
    }

    fun launchExternalPlayer(playbackInfo: StreamPlaybackInfo) {
        val url = playbackInfo.url ?: if (playbackInfo.isTorrent) "torrent://${playbackInfo.infoHash}" else return
        scope.coroutineLaunch {
            viewModel.launchExternalPlayer(
                playbackInfo = playbackInfo,
                url = url,
                startFromBeginning = startFromBeginning,
                context = context
            )
        }
    }

    fun openExternalInBrowser(playbackInfo: StreamPlaybackInfo): Boolean {
        if (!playbackInfo.isExternal) return false
        val url = playbackInfo.url?.takeIf { it.isNotBlank() } ?: return false
        val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        runCatching {
            context.startActivity(browserIntent)
        }.onFailure {
            ExternalPlayerLauncher.launch(
                context = context,
                url = url,
                title = playbackInfo.title,
                headers = playbackInfo.headers,
                startFromBeginning = startFromBeginning
            )
        }
        return true
    }

    fun launchInternalPlayer(playbackInfo: StreamPlaybackInfo) {
        scope.coroutineLaunch {
            viewModel.onInternalPlayerLaunching(playbackInfo)
            onStreamSelected(playbackInfo)
        }
    }

    fun routePlayback(playbackInfo: StreamPlaybackInfo) {
        if (openExternalInBrowser(playbackInfo)) {
            return
        }
        val preference = if (playbackInfo.forcesInternalPlayer) PlayerPreference.INTERNAL else playerPreference ?: return
        if (playbackInfo.isTorrent && !p2pEnabled) {
            pendingTorrentPlaybackInfo = playbackInfo
            showP2pConsentDialog = true
            return
        }
        when (preference) {
            PlayerPreference.INTERNAL -> {
                launchInternalPlayer(playbackInfo = playbackInfo)
            }
            PlayerPreference.EXTERNAL -> {
                if (playbackInfo.url != null || playbackInfo.isTorrent) {
                    launchExternalPlayer(playbackInfo)
                }
            }
            PlayerPreference.ASK_EVERY_TIME -> {
                pendingPlaybackInfo = playbackInfo
                showPlayerChoiceDialog = true
            }
        }
    }

    fun routeAutoPlay(playbackInfo: StreamPlaybackInfo) {
        if (openExternalInBrowser(playbackInfo)) {
            viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
            return
        }
        // Always check P2P consent for torrents, even in direct auto-play flow
        if (playbackInfo.isTorrent && !p2pEnabled) {
            pendingTorrentPlaybackInfo = playbackInfo
            showP2pConsentDialog = true
            return
        }
        val preference = if (playbackInfo.forcesInternalPlayer) PlayerPreference.INTERNAL else playerPreference ?: return
        if (uiState.isDirectAutoPlayFlow) {
            // Respect player preference even in direct autoplay flow
            when (preference) {
                PlayerPreference.EXTERNAL -> {
                    val url = playbackInfo.url ?: if (playbackInfo.isTorrent) "torrent://${playbackInfo.infoHash}" else null
                    url?.let { urlString ->
                        scope.coroutineLaunch {
                            viewModel.launchExternalPlayer(
                                playbackInfo = playbackInfo,
                                url = urlString,
                                startFromBeginning = startFromBeginning,
                                autoLaunch = true,
                                context = context
                            )
                            // Delay pop so external player appears on top
                            coroutineDelay(1000)
                            viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                            onBackPress()
                        }
                    }
                }
                PlayerPreference.ASK_EVERY_TIME -> {
                    pendingPlaybackInfo = playbackInfo
                    showPlayerChoiceDialog = true
                    viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                }
                else -> {
                    scope.coroutineLaunch {
                        viewModel.onInternalPlayerLaunching(playbackInfo)
                        onAutoPlayResolved(playbackInfo)
                    }
                }
            }
            return
        } else {
            pendingRestoreOnResume = true
            routePlayback(playbackInfo)
            viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
        }
    }

    BackHandler {
        onBackPress()
    }

    LaunchedEffect(uiState.autoPlayStream) {
        val stream = uiState.autoPlayStream ?: return@LaunchedEffect
        // User aborted the auto-next chain that navigated here ΓÇö don't auto-launch; show the list.
        if (viewModel.isAutoNextContinuationAborted()) {
            viewModel.consumeAbortedAutoNextContinuation()
            viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
            return@LaunchedEffect
        }
        val playbackInfo = viewModel.resolveAutoPlayStreamForPlayback(
            stream = stream,
            progressPercent = (resumePercent?.toDouble() ?: 0.0) * 100.0
        )
        if (playbackInfo == null) {
            viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
            return@LaunchedEffect
        }
        // Torrent streams have url == null but carry an infoHash; navigation
        // builds a torrent:// sentinel URL downstream.
        if (playbackInfo.url != null || (playbackInfo.isTorrent && playbackInfo.infoHash != null)) {
            viewModel.awaitStreamLinkCacheSave()
            routeAutoPlay(playbackInfo)
        }
    }

    LaunchedEffect(uiState.playbackErrorMessage) {
        val message = uiState.playbackErrorMessage ?: return@LaunchedEffect
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        viewModel.onPlaybackErrorShown()
    }

    // Once streams are resolved, release the MainActivity auto-next loader so it doesn't
    // mask this screen (whether it auto-launches a player or shows the manual list).
    LaunchedEffect(uiState.isLoading) {
        if (!uiState.isLoading) {
            viewModel.dismissExternalAutoNextOverlay(
                forceRelease = !uiState.isDirectAutoPlayFlow ||
                    playerPreference != PlayerPreference.EXTERNAL
            )
        }
    }

    LaunchedEffect(uiState.autoPlayPlaybackInfo) {
        val playbackInfo = uiState.autoPlayPlaybackInfo ?: return@LaunchedEffect
        // User aborted the auto-next chain that navigated here ΓÇö don't auto-launch; show the list.
        if (viewModel.isAutoNextContinuationAborted()) {
            viewModel.consumeAbortedAutoNextContinuation()
            viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
            return@LaunchedEffect
        }
        if (playbackInfo.url != null || (playbackInfo.isTorrent && playbackInfo.infoHash != null)) {
            // Torrent cached links still need P2P consent
            if (playbackInfo.isTorrent && !p2pEnabled) {
                pendingTorrentPlaybackInfo = playbackInfo
                showP2pConsentDialog = true
                return@LaunchedEffect
            }
            // Cached last links do not pass through resolveStreamForPlayback, so ask here too.
            viewModel.preparePlayback(
                playbackInfo,
                (resumePercent?.toDouble() ?: 0.0) * 100.0
            )
            // Respect player preference for cached links too
            when (if (playbackInfo.forcesInternalPlayer) PlayerPreference.INTERNAL else playerPreference ?: return@LaunchedEffect) {
                PlayerPreference.EXTERNAL -> {
                    val url = playbackInfo.url ?: if (playbackInfo.isTorrent) "torrent://${playbackInfo.infoHash}" else null
                    url?.let { urlString ->
                        Log.d("StreamScreen", "autoPlayPlaybackInfo EXTERNAL: launching player, will pop after 800ms")
                        viewModel.launchExternalPlayer(
                            playbackInfo = playbackInfo,
                            url = urlString,
                            startFromBeginning = startFromBeginning,
                            autoLaunch = true,
                            context = context
                        )
                    }
                    // Delay pop so external player appears on top, keep overlay visible
                    coroutineDelay(1000)
                    Log.d("StreamScreen", "autoPlayPlaybackInfo EXTERNAL: popping now")
                    viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                    onBackPress()
                }
                PlayerPreference.ASK_EVERY_TIME -> {
                    pendingPlaybackInfo = playbackInfo
                    showPlayerChoiceDialog = true
                    viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                }
                else -> {
                    viewModel.onInternalPlayerLaunching(playbackInfo)
                    onAutoPlayResolved(playbackInfo)
                    viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                }
            }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                // Always dismiss overlay and stop tracking on resume
                // covers both ActivityResult path and fire-and-forget path.
                viewModel.stopExternalPlayerTracking()
                viewModel.onEvent(StreamScreenEvent.OnResume)
                if (pendingRestoreOnResume) {
                    restoreFocusedStream = true
                    pendingRestoreOnResume = false
                }
            } else if (event == Lifecycle.Event.ON_STOP) {
                // Backgrounded by the external player: playback behind it is healthy,
                // so the stuck-loader timeout must not treat it as stuck.
                viewModel.onHostStopped()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.abandonPendingUsenetPlayback()
        }
    }

    val showOverlay = uiState.showDirectAutoPlayOverlay || uiState.externalPlayerOverlayVisible

    Box(
        modifier = Modifier.fillMaxSize()
    ) {
        // Full screen backdrop
        StreamBackdrop(
            backdrop = uiState.backdrop ?: uiState.poster,
            isLoading = uiState.isLoading,
            modifier = if (streamHazeState != null && uiState.autoPlayDecided && !showOverlay) {
                Modifier.hazeSource(state = streamHazeState)
            } else {
                Modifier
            }
        )

        val handleStreamSelected: (Stream) -> Unit = { stream ->
            val currentIndex = uiState.filteredStreams.indexOfFirst {
                it.url == stream.url &&
                    it.infoHash == stream.infoHash &&
                    it.ytId == stream.ytId &&
                    it.serverTarget == stream.serverTarget &&
                    it.addonName == stream.addonName
            }
            if (currentIndex >= 0) {
                focusedStreamIndex = currentIndex
            }
            scope.coroutineLaunch {
                val playbackInfo = viewModel.resolveStreamForPlayback(
                    stream = stream,
                    progressPercent = (resumePercent?.toDouble() ?: 0.0) * 100.0
                )
                if (playbackInfo != null) {
                    viewModel.persistBingeGroupForStream(stream)
                    pendingRestoreOnResume = true
                    routePlayback(playbackInfo)
                    viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                }
            }
        }

        if (!uiState.autoPlayDecided) {
            // Don't render overlay or stream list until ViewModel decides
            // whether direct autoplay is active ΓÇö prevents single-frame flash.
        } else if (showOverlay) {
            LoadingOverlay(
                visible = true,
                backdropUrl = uiState.backdrop ?: uiState.poster,
                logoUrl = uiState.logo,
                title = uiState.title,
                message = if (uiState.directAutoPlayMessage != null) {
                    uiState.directAutoPlayMessage
                } else {
                    null
                },
                progress = uiState.directAutoPlayProgress,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            // Content overlay
            Row(
                modifier = Modifier.fillMaxSize()
            ) {
                // Left side - Title/Logo (centered vertically)
                LeftContentSection(
                    title = uiState.title,
                    logo = uiState.logo,
                    isEpisode = uiState.isEpisode,
                    season = uiState.season,
                    episode = uiState.episode,
                    episodeName = uiState.episodeName,
                    runtime = uiState.runtime,
                    genres = uiState.genres,
                    year = uiState.year,
                    modifier = Modifier
                        .weight(0.4f)
                        .fillMaxHeight()
                )

                // Right side - Streams container
                RightStreamSection(
                    isLoading = uiState.isLoading,
                    resumeText = resumeText,
                    error = uiState.error,
                    streams = uiState.filteredStreams,
                    displayBadgesByKey = uiState.displayBadgesByKey,
                    duplicateAlternatesByPrimaryKey = uiState.duplicateAlternatesByPrimaryKey,
                    availableAddons = uiState.availableAddons,
                    sourceChips = uiState.sourceChips,
                    selectedAddonFilter = uiState.selectedAddonFilter,
                    showFileSizeBadges = streamBadgeSettings.showFileSizeBadges,
                    showAddonLogo = streamBadgeSettings.showAddonLogo,
                    allStreams = uiState.allStreams,
                    selectedQuickFilter = uiState.selectedQuickFilter,
                    selectedSortMode = uiState.selectedSortMode,
                    badgePlacement = streamBadgeSettings.badgePlacement,
                    hasBadgeRules = streamBadgeSettings.rules.hasImport,
                    onAddonFilterSelected = { viewModel.onEvent(StreamScreenEvent.OnAddonFilterSelected(it)) },
                    onQuickFilterSelected = { viewModel.onEvent(StreamScreenEvent.OnQuickFilterSelected(it)) },
                    onSortModeSelected = { viewModel.onEvent(StreamScreenEvent.OnSortModeSelected(it)) },
                    onVerifyMore = { viewModel.probeMoreStreams() },
                    latinoFeaturesEnabled = latinoFeaturesEnabled,
                    onStreamFocused = { viewModel.onEvent(StreamScreenEvent.OnStreamFocused(it)) },
                    onStreamLongClick = if (latinoFeaturesEnabled || uiState.duplicateAlternatesByPrimaryKey.isNotEmpty()) {
                        { stream -> viewModel.explainVerdict(stream) }
                    } else null,
                    onRefresh = { viewModel.onEvent(StreamScreenEvent.OnRefresh) },
                    sharedStream = sharedStream,
                    partySource = partySource,
                    onSharedStreamSelected = { stream ->
                        scope.coroutineLaunch {
                            val playbackInfo = viewModel.resolveStreamForPlayback(
                                stream = stream,
                                saveLastLink = false,
                                progressPercent = (resumePercent?.toDouble() ?: 0.0) * 100.0
                            )
                            if (playbackInfo != null) {
                                pendingRestoreOnResume = true
                                routePlayback(playbackInfo)
                                viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                            }
                        }
                    },
                    onStreamSelected = handleStreamSelected,
                    focusedStreamIndex = focusedStreamIndex,
                    shouldRestoreFocusedStream = restoreFocusedStream,
                    onRestoreFocusedStreamHandled = {
                        restoreFocusedStream = false
                        if (restoreSourceSelection) {
                            onSourceSelectionRestoreHandled()
                        }
                    },
                    onRetry = { viewModel.onEvent(StreamScreenEvent.OnRetry) },
                    onExpandStreams = { viewModel.expandFilteredStreamsIfNeeded() },
                    hazeState = streamHazeState,
                    modifier = Modifier
                        .weight(0.6f)
                        .fillMaxHeight()
                )
            }
        }

        RewatchPromptOverlay(
            repository = viewModel.rewatchConsentRepository,
            isLocalHost = true
        )

        // Player choice dialog for "Ask every time" preference
        if (showPlayerChoiceDialog && pendingPlaybackInfo != null) {
            PlayerChoiceDialog(
                onInternalSelected = {
                    showPlayerChoiceDialog = false
                    pendingPlaybackInfo?.let { launchInternalPlayer(it) }
                    pendingPlaybackInfo = null
                },
                onExternalSelected = {
                    showPlayerChoiceDialog = false
                    pendingPlaybackInfo?.let { info ->
                        if (info.url != null || info.isTorrent) {
                            launchExternalPlayer(info)
                        }
                    }
                    pendingPlaybackInfo = null
                },
                onDismiss = {
                    viewModel.abandonPendingUsenetPlayback()
                    showPlayerChoiceDialog = false
                    pendingPlaybackInfo = null
                }
            )
        }

        val explanation = uiState.verdictExplanation
        val explainedStream = uiState.verdictExplanationStream
        if (explanation != null && explainedStream != null) {
            val alternates = uiState.duplicateAlternatesByPrimaryKey[explainedStream.badgeMergeKey()].orEmpty()
            VerdictExplanationDialog(
                explanation = explanation,
                isReprobing = uiState.verdictReprobeInProgress,
                showDiagnosticFeedback = NuvioEvents.isEnabled(),
                alternates = alternates,
                onSelectAlternate = { alt ->
                    viewModel.dismissVerdict()
                    handleStreamSelected(alt)
                },
                onReprobe = { viewModel.reprobe(explainedStream) },
                onReportWrong = { userSays -> viewModel.reportWrongVerdict(explainedStream, userSays) },
                onDismiss = { viewModel.dismissVerdict() }
            )
        }

        if (showP2pConsentDialog && pendingTorrentPlaybackInfo != null) {
            P2pConsentDialog(
                onEnableP2p = {
                    viewModel.enableP2p()
                    showP2pConsentDialog = false
                    val info = pendingTorrentPlaybackInfo!!
                    pendingTorrentPlaybackInfo = null
                    routePlayback(info)
                },
                onDismiss = {
                    showP2pConsentDialog = false
                    pendingTorrentPlaybackInfo = null
                    // Cancelled P2P consent ΓÇö fall back to manual stream selection
                    viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                }
            )
        }

    }
}

@Composable
internal fun StreamBackdrop(
    backdrop: String?,
    isLoading: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val backgroundColor = NuvioTheme.colors.Background
    val backdropModel = remember(context, backdrop) {
        backdrop?.let { image ->
            ImageRequest.Builder(context)
                .data(image)
                .crossfade(false)
                .build()
        }
    }
    val imageAlpha by animateFloatAsState(
        targetValue = if (isLoading) 0.7f else 0.5f,
        animationSpec = tween(500),
        label = "backdrop_image_alpha"
    )

    Box(modifier = modifier
        .fillMaxSize()
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    ) {
        // Backdrop image
        if (backdropModel != null) {
            AsyncImage(
                model = backdropModel,
                contentDescription = null,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = imageAlpha },
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopEnd
            )
        }

        StreamGradientLayer(
            bgColor = backgroundColor,
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
private fun StreamGradientLayer(
    bgColor: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .drawWithCache {
                val combinedGradient = Brush.horizontalGradient(
                    colorStops = arrayOf(
                        0.0f to bgColor,
                        0.15f to bgColor.copy(alpha = 0.85f),
                        0.30f to bgColor.copy(alpha = 0.40f),
                        0.50f to bgColor.copy(alpha = 0.15f),
                        0.70f to bgColor.copy(alpha = 0.40f),
                        0.85f to bgColor.copy(alpha = 0.85f),
                        1.0f to bgColor
                    ),
                    startX = 0f,
                    endX = size.width
                )
                onDrawBehind {
                    drawRect(brush = combinedGradient)
                }
            }
    )
}

@Composable
private fun LeftContentSection(
    title: String,
    logo: String?,
    isEpisode: Boolean,
    season: Int?,
    episode: Int?,
    episodeName: String?,
    runtime: Int?,
    genres: String?,
    year: String?,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var logoLoadFailed by remember(logo) { mutableStateOf(false) }
    val density = LocalDensity.current
    val logoModel = remember(context, logo) {
        logo?.let { image ->
            ImageRequest.Builder(context)
                .data(image)
                .crossfade(false)
                .build()
        }
    }
    val infoText = remember(genres, year) {
        listOfNotNull(genres, year).joinToString(" • ")
    }
    Box(
        modifier = modifier.padding(start = NuvioTheme.spacing.xxxl, end = NuvioTheme.spacing.xl),
        contentAlignment = Alignment.CenterStart
    ) {
        Column(
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth(0.8f)
        ) {
            if (logoModel != null && !logoLoadFailed) {
                AsyncImage(
                    model = logoModel,
                    contentDescription = title,
                    onError = { logoLoadFailed = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp),
                    contentScale = ContentScale.Fit,
                    alignment = Alignment.Center
                )
            } else {
                Text(
                    text = title,
                    style = MaterialTheme.typography.displaySmall,
                    color = NuvioTheme.colors.TextPrimary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
            }

            // Show episode info or movie info
            if (isEpisode && season != null && episode != null) {
                // Episode info
                Spacer(modifier = Modifier.height(NuvioTheme.spacing.sm))
                Text(
                    text = stringResource(R.string.stream_episode_label, season, episode),
                    style = MaterialTheme.typography.titleLarge,
                    color = NuvioTheme.extendedColors.textSecondary,
                    textAlign = TextAlign.Center
                )
                if (episodeName != null) {
                    Spacer(modifier = Modifier.height(NuvioTheme.spacing.xs))
                    val localizedEpisodeName = episodeName.localizeEpisodeTitle(LocalContext.current)
                    Text(
                        text = localizedEpisodeName,
                        style = MaterialTheme.typography.bodyLarge.copy(textDirection = localizedEpisodeName.contentTextDirection()),
                        color = NuvioTheme.colors.TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                }
                if (runtime != null) {
                    Spacer(modifier = Modifier.height(NuvioTheme.spacing.xs))
                    val runtimeText = if (runtime >= 60) {
                        val hours = runtime / 60
                        val mins = runtime % 60
                        if (mins > 0) "${hours}h ${mins}m" else "${hours}h"
                    } else {
                        "${runtime}m"
                    }
                    Text(
                        text = runtimeText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = NuvioTheme.extendedColors.textSecondary,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                // Movie info - genres and year
                Spacer(modifier = Modifier.height(NuvioTheme.spacing.sm))
                if (infoText.isNotEmpty()) {
                    Text(
                        text = infoText,
                        style = MaterialTheme.typography.bodyLarge,
                        color = NuvioTheme.extendedColors.textSecondary,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun RightStreamSection(
    isLoading: Boolean,
    resumeText: String?,
    error: String?,
    streams: List<Stream>,
    displayBadgesByKey: Map<String, List<StreamBadge>> = emptyMap(),
    duplicateAlternatesByPrimaryKey: Map<String, List<Stream>> = emptyMap(),
    availableAddons: List<String>,
    sourceChips: List<SourceChipItem>,
    selectedAddonFilter: String?,
    allStreams: List<Stream> = emptyList(),
    selectedQuickFilter: StreamQuickFilter = StreamQuickFilter.ALL,
    selectedSortMode: StreamSortMode = StreamSortMode.CALIDAD,
    onQuickFilterSelected: (StreamQuickFilter) -> Unit = {},
    onSortModeSelected: (StreamSortMode) -> Unit = {},
    onVerifyMore: () -> Unit = {},
    latinoFeaturesEnabled: Boolean = true,
    showFileSizeBadges: Boolean,
    showAddonLogo: Boolean,
    badgePlacement: StreamBadgePlacement,
    hasBadgeRules: Boolean = false,
    onAddonFilterSelected: (String?) -> Unit,
    onRefresh: () -> Unit,
    sharedStream: SharedStream?,
    partySource: PartySource?,
    onSharedStreamSelected: (Stream) -> Unit,
    onStreamSelected: (Stream) -> Unit,
    focusedStreamIndex: Int,
    shouldRestoreFocusedStream: Boolean,
    onRestoreFocusedStreamHandled: () -> Unit,
    onRetry: () -> Unit,
    onStreamFocused: (Stream) -> Unit = {},
    onStreamLongClick: ((Stream) -> Unit)? = null,
    onExpandStreams: () -> Unit = {},
    hazeState: HazeState?,
    modifier: Modifier = Modifier
) {
    val isRtl = isRtlLayout()
    var enter by remember { mutableStateOf(false) }
    var firstStreamFocusRequestId by remember { mutableStateOf(0) }
    var listHasFocus by remember { mutableStateOf(false) }
    var focusedStreamKeyInList by remember { mutableStateOf<String?>(null) }
    var userMovedFromFirstResult by remember { mutableStateOf(shouldRestoreFocusedStream) }
    var firstResultFocusAssigned by remember { mutableStateOf(shouldRestoreFocusedStream) }
    val scope = rememberCoroutineScope()
    var focusJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val orderedAddonNames = remember(availableAddons, sourceChips) {
        buildList {
            addAll(availableAddons)
            sourceChips.forEach { if (it.name !in this) add(it.name) }
        }
    }
    LaunchedEffect(latinoFeaturesEnabled) {
        if (!latinoFeaturesEnabled) {
            if (selectedQuickFilter == StreamQuickFilter.LATINO_VERIFIED ||
                selectedQuickFilter == StreamQuickFilter.SPANISH
            ) {
                onQuickFilterSelected(StreamQuickFilter.ALL)
            }
            if (selectedSortMode == StreamSortMode.MEJOR_CON_LATINO) {
                onSortModeSelected(StreamSortMode.CALIDAD)
            }
        }
    }
    val firstStreamKey = streams.firstOrNull()?.stableKey(0)
    val sourceFocusRequester = remember { FocusRequester() }
    val sortFocusRequester = remember { FocusRequester() }
    val refreshFocusRequester = remember { FocusRequester() }
    val verifyMoreFocusRequester = remember { FocusRequester() }
    val quickFilterFocusRequesters = remember { List(5) { FocusRequester() } }
    var showSourceMenu by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    fun restoreFocus(requester: FocusRequester) {
        focusJob?.cancel()
        focusJob = scope.coroutineLaunch {
            withFrameNanos {}
            runCatching { requester.requestFocus() }
        }
    }
    fun onAddonFilterSelectedGuarded(addon: String?) {
        userMovedFromFirstResult = true
        onAddonFilterSelected(addon)
        restoreFocus(sourceFocusRequester)
    }

    LaunchedEffect(Unit) {
        enter = true
    }
    LaunchedEffect(shouldRestoreFocusedStream) {
        if (shouldRestoreFocusedStream) {
            userMovedFromFirstResult = true
        }
    }
    LaunchedEffect(isLoading, firstStreamKey, userMovedFromFirstResult, firstResultFocusAssigned) {
        if (!isLoading && firstStreamKey != null && !userMovedFromFirstResult && !firstResultFocusAssigned) {
            firstResultFocusAssigned = true
            firstStreamFocusRequestId += 1
        }
    }
    var trackedFirstStreamKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(firstStreamKey, selectedAddonFilter, listHasFocus) {
        if (selectedAddonFilter != null) {
            trackedFirstStreamKey = firstStreamKey
            return@LaunchedEffect
        }
        val focusWasOnFirst = trackedFirstStreamKey != null &&
            focusedStreamKeyInList == trackedFirstStreamKey
        if (firstStreamKey != null && trackedFirstStreamKey != null &&
            firstStreamKey != trackedFirstStreamKey &&
            listHasFocus && focusWasOnFirst
        ) {
            firstStreamFocusRequestId += 1
        }
        trackedFirstStreamKey = firstStreamKey
    }
    Column(
        modifier = modifier
            .padding(top = NuvioTheme.spacing.xxxl, end = NuvioTheme.spacing.xxxl, bottom = NuvioTheme.spacing.xxxl)
    ) {
        androidx.compose.animation.AnimatedVisibility(
            visible = enter,
            enter = fadeIn(animationSpec = tween(260)) +
                slideInHorizontally(
                    animationSpec = tween(260),
                    initialOffsetX = { fullWidth -> (fullWidth * 0.06f).toInt().towardEnd(isRtl) }
                ),
            exit = fadeOut(animationSpec = tween(120))
        ) {
            // Content area ΓÇô resume pill, addon chips and streams all inside one card
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(NuvioTheme.radii.xl))
                    .then(
                        if (hazeState != null) {
                            Modifier.hazeEffect(state = hazeState) {
                                blurRadius = NuvioTheme.effects.blurPanel
                                noiseFactor = 0.04f
                                inputScale = HazeInputScale.Fixed(0.66f)
                            }
                        } else {
                            Modifier
                        }
                    )
                    .background(
                        if (hazeState != null) {
                            Color(0xFF1C1C1E).copy(alpha = 0.65f)
                        } else {
                            NuvioTheme.colors.BackgroundCard.copy(alpha = 0.5f)
                        }
                    )
                    .padding(NuvioTheme.spacing.lg)
            ) {
                resumeText?.let { text ->
                    Box(
                        modifier = Modifier
                            .padding(bottom = NuvioTheme.spacing.sm)
                            .height(36.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(NuvioTheme.colors.BackgroundCard)
                            .border(NuvioTheme.spacing.hairline, NuvioTheme.colors.Border, RoundedCornerShape(20.dp))
                            .padding(horizontal = NuvioTheme.spacing.lg),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = text,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = NuvioTheme.colors.TextPrimary
                        )
                    }
                }

                val activeStreamsForFilter = remember(allStreams, selectedAddonFilter) {
                    if (selectedAddonFilter == null) allStreams
                    else allStreams.filter { it.addonName == selectedAddonFilter }
                }
                val allSourcesLabel = stringResource(R.string.stream_filter_all)
                val addonOptions = remember(orderedAddonNames, allStreams, allSourcesLabel, latinoFeaturesEnabled) {
                    val counts = allStreams.groupingBy { it.addonName }.eachCount()
                    val verifiedCounts = if (latinoFeaturesEnabled) {
                        allStreams
                            .filter { it.hasVerifiedLatinoBadge() }
                            .groupingBy { it.addonName }
                            .eachCount()
                    } else {
                        emptyMap()
                    }
                    fun detail(total: Int, verified: Int): String =
                        if (verified > 0) "$total · $verified ✓" else total.toString()
                    buildList {
                        add(StreamOption(null, allSourcesLabel, detail(allStreams.size, verifiedCounts.values.sum())))
                        orderedAddonNames.forEach { name ->
                            add(StreamOption(name, name, detail(counts[name] ?: 0, verifiedCounts[name] ?: 0)))
                        }
                    }
                }
                val visibleSortMode = if (!latinoFeaturesEnabled &&
                    selectedSortMode == StreamSortMode.MEJOR_CON_LATINO
                ) {
                    StreamSortMode.CALIDAD
                } else {
                    selectedSortMode
                }
                val sortOptions = StreamSortMode.values()
                    .filter { latinoFeaturesEnabled || it != StreamSortMode.MEJOR_CON_LATINO }
                    .map { mode ->
                        StreamOption(mode.name, stringResource(mode.labelRes()))
                    }
                val latinoProbeStats = remember(activeStreamsForFilter) {
                    val fileVerified = activeStreamsForFilter.count { stream ->
                        !com.nuvio.tv.core.latino.LatinoStreamRanker.isVerifiedNoLatino(stream) &&
                            stream.badges.any {
                                it.name.contains("LATINO (Verificado)") &&
                                    it.tagStyle != "latino-name"
                            }
                    }
                    val nameVerified = activeStreamsForFilter.count { stream ->
                        stream.hasVerifiedLatinoBadge() && (
                            com.nuvio.tv.core.latino.LatinoStreamRanker.isVerifiedNoLatino(stream) ||
                                stream.badges.none {
                                    it.name.contains("LATINO (Verificado)") &&
                                        it.tagStyle != "latino-name"
                                }
                            )
                    }
                    val probed = activeStreamsForFilter.count { stream ->
                        stream.badges.any {
                            (it.name.contains("LATINO (Verificado)") &&
                                it.tagStyle != "latino-name") ||
                                it.name.startsWith("🚫 Sin Latino")
                        }
                    }
                    Triple(probed, fileVerified, nameVerified)
                }

                // Two-row toolbar: source + sort selectors, then the quick filters.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
                ) {
                    StreamToolbarText(
                        label = stringResource(R.string.stream_toolbar_source),
                        value = selectedAddonFilter ?: allSourcesLabel,
                        onClick = { showSourceMenu = true },
                        focusRequester = sourceFocusRequester,
                        modifier = Modifier.onKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                                quickFilterFocusRequesters
                                    .getOrNull(selectedQuickFilter.ordinal)
                                    ?.requestFocus()
                                true
                            } else false
                        }
                    )
                    StreamToolbarText(
                        label = stringResource(R.string.stream_toolbar_sort),
                        value = stringResource(visibleSortMode.labelRes()),
                        onClick = { showSortMenu = true },
                        focusRequester = sortFocusRequester,
                        modifier = Modifier.onKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                                quickFilterFocusRequesters
                                    .getOrNull(selectedQuickFilter.ordinal)
                                    ?.requestFocus()
                                true
                            } else false
                        }
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    StreamRefreshChip(
                        onClick = {
                            userMovedFromFirstResult = false
                            firstResultFocusAssigned = false
                            onRefresh()
                        },
                        focusRequester = refreshFocusRequester
                    )
                }

                if (activeStreamsForFilter.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(NuvioTheme.spacing.xs))
                    com.nuvio.tv.ui.components.QuickFilterChips(
                        allStreams = activeStreamsForFilter,
                        selectedFilter = selectedQuickFilter,
                        onFilterSelected = onQuickFilterSelected,
                        showLatinoFilters = latinoFeaturesEnabled,
                        externalFocusRequesters = quickFilterFocusRequesters,
                        onUpKey = { restoreFocus(sourceFocusRequester) },
                        onDownKey = {
                            if (latinoFeaturesEnabled &&
                                selectedQuickFilter == StreamQuickFilter.LATINO_VERIFIED
                            ) {
                                runCatching { verifyMoreFocusRequester.requestFocus() }
                            } else {
                                firstStreamFocusRequestId += 1
                            }
                        }
                    )
                }

                if (latinoFeaturesEnabled && selectedQuickFilter == StreamQuickFilter.LATINO_VERIFIED) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = NuvioTheme.spacing.xxs, start = NuvioTheme.spacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
                    ) {
                        Text(
                            text = stringResource(
                                R.string.stream_filter_latino_hint,
                                latinoProbeStats.first,
                                // Denominator is the REMUX candidates, not every source of the addon list.
                                activeStreamsForFilter.count { NativeStreamBadgeDetector.isRemux(it) },
                                latinoProbeStats.second,
                                latinoProbeStats.third
                            ),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.labelSmall,
                            color = NuvioTheme.extendedColors.textTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        StreamToolbarChip(
                            label = "",
                            value = stringResource(R.string.stream_filter_verify_more),
                            onClick = onVerifyMore,
                            focusRequester = verifyMoreFocusRequester,
                            showChevron = false,
                            modifier = Modifier.onKeyEvent { event ->
                                when {
                                    event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown -> {
                                        firstStreamFocusRequestId += 1
                                        true
                                    }
                                    event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp -> {
                                        quickFilterFocusRequesters
                                            .getOrNull(selectedQuickFilter.ordinal)
                                            ?.requestFocus()
                                        true
                                    }
                                    else -> false
                                }
                            }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(NuvioTheme.spacing.md))

                if (showSourceMenu) {
                    StreamOptionDialog(
                        title = stringResource(R.string.stream_toolbar_source),
                        options = addonOptions,
                        selectedId = selectedAddonFilter,
                        onSelect = { id ->
                            showSourceMenu = false
                            onAddonFilterSelectedGuarded(id)
                            restoreFocus(sourceFocusRequester)
                        },
                        onDismiss = {
                            showSourceMenu = false
                            restoreFocus(sourceFocusRequester)
                        }
                    )
                }
                if (showSortMenu) {
                    StreamOptionDialog(
                        title = stringResource(R.string.stream_toolbar_sort),
                        options = sortOptions,
                        selectedId = visibleSortMode.name,
                        onSelect = { id ->
                            showSortMenu = false
                            StreamSortMode.values().firstOrNull { it.name == id }
                                ?.let(onSortModeSelected)
                            restoreFocus(sortFocusRequester)
                        },
                        onDismiss = {
                            showSortMenu = false
                            restoreFocus(sortFocusRequester)
                        }
                    )
                }

                // Streams / loading / error / empty
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    when {
                        sharedStream == null && isLoading -> {
                            LoadingState(showAddonLogo = showAddonLogo)
                        }
                        sharedStream == null && error != null -> {
                            ErrorState(
                                message = error,
                                onRetry = onRetry
                            )
                        }
                        sharedStream == null && streams.isEmpty() -> {
                            EmptyState()
                        }
                        else -> {
                            StreamsList(
                                streams = streams,
                                displayBadgesByKey = displayBadgesByKey,
                                duplicateAlternatesByPrimaryKey = duplicateAlternatesByPrimaryKey,
                                sharedStream = sharedStream,
                                partySource = partySource,
                                onSharedStreamSelected = onSharedStreamSelected,
                                onStreamSelected = onStreamSelected,
                                focusedStreamIndex = focusedStreamIndex,
                                shouldRestoreFocusedStream = shouldRestoreFocusedStream,
                                onRestoreFocusedStreamHandled = onRestoreFocusedStreamHandled,
                                firstStreamFocusRequestId = firstStreamFocusRequestId,
                                availableAddons = availableAddons,
                                selectedAddonFilter = selectedAddonFilter,
                                showFileSizeBadges = showFileSizeBadges,
                                showAddonLogo = showAddonLogo,
                                badgePlacement = badgePlacement,
                                hasBadgeRules = hasBadgeRules,
                                onAddonFilterSelected = { onAddonFilterSelectedGuarded(it) },
                                orderedAddonNames = orderedAddonNames,
                                onRequestChipFocus = { restoreFocus(sourceFocusRequester) },
                                selectedQuickFilter = selectedQuickFilter,
                                selectedSortMode = selectedSortMode,
                                showLatinoBadges = latinoFeaturesEnabled,
                                onRequestQuickFilterFocus = if (activeStreamsForFilter.isNotEmpty()) {{
                                    val quickIdx = selectedQuickFilter.ordinal
                                        .coerceIn(0, quickFilterFocusRequesters.lastIndex)
                                    quickFilterFocusRequesters.getOrNull(quickIdx)?.requestFocus()
                                }} else null,
                                onUserNavigatedFromFirstResult = {
                                    userMovedFromFirstResult = true
                                },
                                onFocusedStreamKeyChanged = { focusedStreamKeyInList = it },
                                onFocusChanged = { listHasFocus = it },
                                onStreamFocused = onStreamFocused,
                                onStreamLongClick = onStreamLongClick,
                                onExpandStreams = onExpandStreams
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun LoadingState(showAddonLogo: Boolean = true) {
    StreamsSkeletonList(showAddonLogo = showAddonLogo)
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun ErrorState(
    message: String,
    onRetry: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.padding(NuvioTheme.spacing.xxl)
    ) {
        Icon(
            imageVector = Icons.Default.Warning,
            contentDescription = null,
            modifier = Modifier.size(NuvioTheme.spacing.xxxl),
            tint = NuvioTheme.colors.Error
        )

        Spacer(modifier = Modifier.height(NuvioTheme.spacing.lg))

        Text(
            text = message,
            style = MaterialTheme.typography.bodyLarge,
            color = NuvioTheme.extendedColors.textSecondary,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(NuvioTheme.spacing.xl))

        var isFocused by remember { mutableStateOf(false) }
        Card(
            onClick = onRetry,
            modifier = Modifier.onFocusChanged { isFocused = it.isFocused },
            colors = CardDefaults.colors(
                containerColor = NuvioTheme.colors.BackgroundCard,
                focusedContainerColor = NuvioTheme.colors.Secondary
            ),
            border = CardDefaults.border(
                focusedBorder = Border(
                    border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                    shape = RoundedCornerShape(NuvioTheme.radii.sm)
                )
            ),
            shape = CardDefaults.shape(shape = RoundedCornerShape(NuvioTheme.radii.sm)),
            scale = CardDefaults.scale(focusedScale = 1.02f)
        ) {
            Text(
                text = stringResource(R.string.stream_retry),
                style = MaterialTheme.typography.labelLarge,
                color = if (isFocused) NuvioTheme.colors.OnSecondary else NuvioTheme.colors.TextPrimary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
            )
        }
    }
}

@Composable
private fun EmptyState() {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.padding(NuvioTheme.spacing.xxl)
    ) {
        Text(
            text = stringResource(R.string.stream_no_streams),
            style = MaterialTheme.typography.bodyLarge,
            color = NuvioTheme.extendedColors.textSecondary,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(NuvioTheme.spacing.md))

        Text(
            text = stringResource(R.string.stream_no_streams_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = NuvioTheme.extendedColors.textSecondary,
            textAlign = TextAlign.Center
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun StreamsList(
    streams: List<Stream>,
    displayBadgesByKey: Map<String, List<StreamBadge>> = emptyMap(),
    duplicateAlternatesByPrimaryKey: Map<String, List<Stream>> = emptyMap(),
    sharedStream: SharedStream?,
    partySource: PartySource?,
    onSharedStreamSelected: (Stream) -> Unit,
    onStreamSelected: (Stream) -> Unit,
    focusedStreamIndex: Int = 0,
    shouldRestoreFocusedStream: Boolean = false,
    onRestoreFocusedStreamHandled: () -> Unit = {},
    firstStreamFocusRequestId: Int = 0,
    availableAddons: List<String> = emptyList(),
    selectedAddonFilter: String? = null,
    showFileSizeBadges: Boolean = true,
    showAddonLogo: Boolean = true,
    badgePlacement: StreamBadgePlacement = StreamBadgePlacement.BOTTOM,
    hasBadgeRules: Boolean = false,
    onAddonFilterSelected: (String?) -> Unit = {},
    orderedAddonNames: List<String> = emptyList(),
    onRequestChipFocus: (Int) -> Unit = {},
    selectedQuickFilter: StreamQuickFilter = StreamQuickFilter.ALL,
    selectedSortMode: StreamSortMode = StreamSortMode.CALIDAD,
    showLatinoBadges: Boolean = true,
    onRequestQuickFilterFocus: (() -> Unit)? = null,
    onUserNavigatedFromFirstResult: () -> Unit = {},
    onFocusedStreamKeyChanged: (String?) -> Unit = {},
    onFocusChanged: (Boolean) -> Unit = {},
    onStreamFocused: (Stream) -> Unit = {},
    onStreamLongClick: ((Stream) -> Unit)? = null,
    onExpandStreams: () -> Unit = {}
) {
    val isRtl = isRtlLayout()
    val lastKeyRepeatDispatchRef = remember { java.util.concurrent.atomic.AtomicLong(0L) }
    val restoreFocusRequester = remember { FocusRequester() }
    val streamListState = rememberLazyListState()
    val streamKeys = remember(streams) {
        val seen = mutableMapOf<String, Int>()
        streams.map { stream ->
            val base = stream.stableKey(0)
            val occurrence = seen.getOrDefault(base, 0)
            seen[base] = occurrence + 1
            stream.stableKey(occurrence)
        }
    }
    val firstStreamKey = streamKeys.firstOrNull()
    val streamFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    remember(streamKeys) {
        val validKeys = streamKeys.toHashSet()
        streamFocusRequesters.keys.retainAll(validKeys)
    }
    var firstCardHasFocus by remember(firstStreamKey) { mutableStateOf(false) }
    val sharedFocusRequester = remember { FocusRequester() }
    var sharedCardHasFocus by remember { mutableStateOf(false) }
    val partySourceLabel = stringResource(R.string.party_source)

    var focusedStreamKey by remember { mutableStateOf<String?>(null) }
    val prevStreamKeysRef = remember { mutableStateOf(streamKeys) }

    LaunchedEffect(streamKeys) {
        val prevKeys = prevStreamKeysRef.value
        prevStreamKeysRef.value = streamKeys
        val key = focusedStreamKey
        if (key != null && prevKeys !== streamKeys) {
            val oldIndex = prevKeys.indexOf(key)
            val newIndex = streamKeys.indexOf(key)
            if (oldIndex >= 0 && newIndex >= 0 && oldIndex != newIndex && oldIndex > 0) {
                val shift = newIndex - oldIndex
                val correctedFirst = (streamListState.firstVisibleItemIndex + shift)
                    .coerceIn(0, (streamKeys.size - 1).coerceAtLeast(0))
                try {
                    streamListState.scrollToItem(correctedFirst, streamListState.firstVisibleItemScrollOffset)
                } catch (_: Exception) { }
                withFrameNanos { }
                runCatching { streamFocusRequesters[key]?.requestFocus() }
            }
        }
    }

    // Reset scroll position to the top when the addon filter or quick filter changes
    LaunchedEffect(selectedAddonFilter, selectedQuickFilter) {
        streamListState.scrollToItem(0)
    }

    LaunchedEffect(firstStreamFocusRequestId) {
        val requestedKey = firstStreamKey
        if (firstStreamFocusRequestId <= 0 || requestedKey == null) return@LaunchedEffect
        streamListState.scrollToItem(0)
        repeat(30) {
            withFrameNanos { }
            if (firstCardHasFocus || sharedCardHasFocus) return@LaunchedEffect
            runCatching {
                if (sharedStream != null) sharedFocusRequester.requestFocus()
                else streamFocusRequesters.getValue(requestedKey).requestFocus()
            }
        }
    }

    val sharedStreamUrl = sharedStream?.stream?.url
    LaunchedEffect(sharedStreamUrl) {
        if (sharedStreamUrl == null || shouldRestoreFocusedStream) return@LaunchedEffect
        streamListState.scrollToItem(0)
        repeat(30) {
            withFrameNanos { }
            if (sharedCardHasFocus) return@LaunchedEffect
            runCatching { sharedFocusRequester.requestFocus() }
        }
    }

    LaunchedEffect(shouldRestoreFocusedStream, focusedStreamIndex, streams.size) {
        if (!shouldRestoreFocusedStream) return@LaunchedEffect
        val targetIndex = sourceSelectionRestoreTarget(focusedStreamIndex, streams.size)
        if (targetIndex == null) {
            onRestoreFocusedStreamHandled()
            return@LaunchedEffect
        }
        repeat(2) { withFrameNanos { } }
        try {
            streamListState.scrollToItem(targetIndex)
            withFrameNanos { }
            restoreFocusRequester.requestFocus()
        } catch (_: Exception) {
        }
        onRestoreFocusedStreamHandled()
    }

    // LazyColumn anchors the viewport to the key that was on top. After a
    // filter/sort change that key usually moves down (or disappears), so the
    // visible rows look unchanged until the user navigates. Jump to the top so
    // the change is immediately visible.
    var lastListQuery by remember {
        mutableStateOf(Triple(selectedAddonFilter, selectedQuickFilter, selectedSortMode))
    }
    LaunchedEffect(selectedAddonFilter, selectedQuickFilter, selectedSortMode) {
        val query = Triple(selectedAddonFilter, selectedQuickFilter, selectedSortMode)
        if (lastListQuery != query) {
            lastListQuery = query
            runCatching { streamListState.scrollToItem(0) }
        }
    }

    // Load more streams when scrolling near the bottom of the current page.
    val currentOnExpandStreams by rememberUpdatedState(onExpandStreams)
    LaunchedEffect(streamListState, streams.size) {
        snapshotFlow {
            streamListState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        }.collect { lastVisibleIndex ->
            if (lastVisibleIndex >= streams.size - 20) {
                currentOnExpandStreams()
            }
        }
    }

    LazyColumn(
        state = streamListState,
        modifier = Modifier
            .fillMaxSize()
            .onFocusChanged { onFocusChanged(it.hasFocus) }
            .onKeyEvent { event ->
                if (event.nativeKeyEvent.action != KeyEvent.ACTION_DOWN) return@onKeyEvent false

                // Throttle rapid key repeats (long-press)
                if (event.nativeKeyEvent.repeatCount > 0) {
                    val now = android.os.SystemClock.uptimeMillis()
                    if (now - lastKeyRepeatDispatchRef.get() < 112L) return@onKeyEvent true
                    lastKeyRepeatDispatchRef.set(now)
                }
                if (event.key == Key.DirectionDown) {
                    onUserNavigatedFromFirstResult()
                }
                // Left/right no longer switch the source from the list: the source is
                // chosen from the Fuente menu or the chips, so focus stays where it is.
                false
            },
        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm),
        contentPadding = PaddingValues(start = NuvioTheme.spacing.sm, end = NuvioTheme.spacing.sm, top = NuvioTheme.spacing.sm, bottom = NuvioTheme.spacing.xxl)
    ) {
        sharedStream?.let { shared ->
            item(key = "party_shared_stream") {
                Column(
                    modifier = Modifier.padding(vertical = NuvioTheme.spacing.xs),
                    verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
                ) {
                    Text(
                        text = stringResource(R.string.party_shared_by, shared.hostName),
                        style = MaterialTheme.typography.labelLarge,
                        color = NuvioTheme.colors.TextSecondary,
                        modifier = Modifier.padding(start = NuvioTheme.spacing.xs)
                    )
                    StreamCard(
                        stream = shared.stream,
                        showFileSizeBadges = showFileSizeBadges,
                        showAddonLogo = showAddonLogo,
                        badgePlacement = badgePlacement,
                        showLatinoBadges = showLatinoBadges,
                        onClick = { onSharedStreamSelected(shared.stream) },
                        focusRequester = sharedFocusRequester,
                        onFocusChanged = { focused -> sharedCardHasFocus = focused },
                        onUpKey = {
                            val idx = if (selectedAddonFilter == null) 1
                                      else orderedAddonNames.indexOf(selectedAddonFilter) + 2
                            onRequestChipFocus(idx)
                        },
                        outlined = true
                    )
                }
            }
        }
        itemsIndexed(streams, key = { index, _ ->
            streamKeys[index]
        }) { index, stream ->
            Box(modifier = Modifier.fillMaxWidth()) {
                val isPartySource = partySource?.matches(stream) == true
                StreamCard(
                    stream = stream,
                    precomputedBadges = displayBadgesByKey[stream.badgeMergeKey()],
                    duplicateCount = duplicateAlternatesByPrimaryKey[stream.badgeMergeKey()]?.size ?: 0,
                    showFileSizeBadges = showFileSizeBadges,
                    showAddonLogo = showAddonLogo,
                    badgePlacement = badgePlacement,
                    showLatinoBadges = showLatinoBadges,
                    reserveBadgeSpace = hasBadgeRules && stream.badges.isEmpty(),
                    label = partySourceLabel.takeIf { isPartySource },
                    onClick = { onStreamSelected(stream) },
                    onLongClick = onStreamLongClick?.let { callback -> { callback(stream) } },
                    focusRequester = when {
                        shouldRestoreFocusedStream && index == focusedStreamIndex.coerceIn(0, (streams.lastIndex).coerceAtLeast(0)) -> restoreFocusRequester
                        else -> streamFocusRequesters.getOrPut(streamKeys[index]) { FocusRequester() }
                    },
                    onFocusChanged = { focused ->
                        if (focused) {
                            focusedStreamKey = streamKeys.getOrNull(index)
                            onFocusedStreamKeyChanged(focusedStreamKey)
                            onStreamFocused(stream)
                        }
                        if (index == 0) {
                            firstCardHasFocus = focused
                        }
                    },
                    onUpKey = if (index == 0 && sharedStream == null) {{
                        if (onRequestQuickFilterFocus != null) {
                            onRequestQuickFilterFocus()
                        } else {
                            val idx = if (selectedAddonFilter == null) 1
                                      else orderedAddonNames.indexOf(selectedAddonFilter) + 2
                            onRequestChipFocus(idx)
                        }
                    }} else null
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun StreamCard(
    stream: Stream,
    precomputedBadges: List<StreamBadge>? = null,
    duplicateCount: Int = 0,
    showFileSizeBadges: Boolean,
    showAddonLogo: Boolean,
    badgePlacement: StreamBadgePlacement,
    showLatinoBadges: Boolean = true,
    reserveBadgeSpace: Boolean = false,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    focusRequester: FocusRequester? = null,
    onFocusChanged: ((Boolean) -> Unit)? = null,
    onUpKey: (() -> Unit)? = null,
    outlined: Boolean = false,
    label: String? = null
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val unknownStreamLabel = stringResource(R.string.stream_unknown)
    val streamName = remember(stream, unknownStreamLabel) { stream.getDisplayNameOrNull() ?: unknownStreamLabel }
    val streamDescription = remember(stream) {
        stream.getDisplayDescription()
            // Addon payloads are multi-line; flatten them so the whole thing
            // fits in a couple of dense lines instead of being truncated.
            ?.replace(MULTILINE_DESCRIPTION_REGEX, " · ")
            ?.trim()
    }
    // Use precomputed badges from ViewModel when available (F1) so scrolling
    // only applies the cheap provenance filter when Latino badges are off.
    val dupBadge = remember(duplicateCount) {
        if (duplicateCount > 0) {
            StreamBadge(
                name = "+$duplicateCount",
                tagStyle = "dup-count",
                tagColor = "#374151",
                textColor = "#E5E7EB",
                borderColor = "#6B7280"
            )
        } else {
            null
        }
    }
    val displayBadges = remember(stream, showLatinoBadges, precomputedBadges, dupBadge) {
        val base = if (precomputedBadges != null) {
            if (showLatinoBadges) precomputedBadges else precomputedBadges.withoutLatinoProvenance()
        } else {
            stream.displayBadges(showLatinoBadges)
        }
        if (dupBadge != null) base + dupBadge else base
    }
    var isFocused by remember { mutableStateOf(false) }

    val logoDecodeSize = remember(density) {
        with(density) { NuvioTheme.spacing.xl.roundToPx() } * 2
    }
    val addonLogoModel = remember(context, stream.addonLogo, logoDecodeSize) {
        stream.addonLogo?.let { logo ->
            ImageRequest.Builder(context)
                .data(logo)
                .size(width = logoDecodeSize, height = logoDecodeSize)
                .memoryCacheKey("${logo}_${logoDecodeSize}x${logoDecodeSize}")
                .crossfade(false)
                .build()
        }
    }

    val cardShape = RoundedCornerShape(14.dp)
    val glassFill = if (isFocused) {
        Color.White.copy(alpha = 0.10f)
    } else {
        Color.White.copy(alpha = 0.045f)
    }
    val glassBorder = when {
        isFocused -> NuvioTheme.colors.Primary.copy(alpha = 0.85f)
        outlined -> NuvioTheme.colors.Border
        else -> Color.White.copy(alpha = 0.09f)
    }
    val glassBorderWidth = if (isFocused) 1.5.dp else 1.dp

    Card(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged {
                isFocused = it.isFocused
                onFocusChanged?.invoke(it.isFocused)
            }
            .then(if (onUpKey != null) Modifier.onKeyEvent { event ->
                if (event.nativeKeyEvent.action == KeyEvent.ACTION_DOWN && event.key == Key.DirectionUp) {
                    onUpKey(); true
                } else false
            } else Modifier),
        colors = CardDefaults.colors(
            containerColor = glassFill,
            focusedContainerColor = glassFill,
            pressedContainerColor = glassFill
        ),
        shape = CardDefaults.shape(shape = cardShape),
        border = CardDefaults.border(
            border = Border(
                border = BorderStroke(glassBorderWidth, glassBorder),
                shape = cardShape
            ),
            focusedBorder = Border(
                border = BorderStroke(glassBorderWidth, glassBorder),
                shape = cardShape
            )
        ),
        scale = CardDefaults.scale(focusedScale = 1f)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                // Subtle top highlight to read as "liquid glass" over the
                // blurred panel behind the list.
                .background(
                    Brush.verticalGradient(
                        0f to Color.White.copy(alpha = 0.055f),
                        0.55f to Color.Transparent
                    )
                )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = NuvioTheme.spacing.md, vertical = NuvioTheme.spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xxs)
                ) {
                // Title and marks share one flow: short names keep every badge
                // on the title line, and only the real overflow wraps to a
                // second line. No "+N" counter, so nothing is hidden.
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs),
                    verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xxs),
                    itemVerticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = streamName,
                        style = MaterialTheme.typography.titleSmall.copy(
                            textDirection = streamName.contentTextDirection()
                        ),
                        color = NuvioTheme.colors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (label != null) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            color = NuvioTheme.colors.Secondary,
                            maxLines = 1
                        )
                    }
                    StreamInlineBadges(
                        badges = displayBadges,
                        fileSizeBytes = stream.behaviorHints?.videoSize,
                        showFileSizeBadge = showFileSizeBadges
                    )
                }

                stream.pluginSourceName?.takeIf { it.isNotBlank() && it != stream.addonName }?.let { sourceName ->
                    Text(
                        text = sourceName,
                        style = MaterialTheme.typography.labelSmall.copy(
                            textDirection = sourceName.contentTextDirection()
                        ),
                        color = NuvioTheme.extendedColors.textSecondary
                    )
                }

                streamDescription?.let { description ->
                    if (description.isNotBlank() && description != streamName) {
                        Text(
                            text = description,
                            modifier = Modifier.align(description.contentTextDirection().toAbsoluteAlignment()),
                            style = MaterialTheme.typography.labelSmall.copy(
                                textDirection = description.contentTextDirection()
                            ),
                            color = NuvioTheme.extendedColors.textSecondary,
                            // Full addon payload, densified; no truncation.
                            maxLines = Int.MAX_VALUE,
                            overflow = TextOverflow.Clip
                        )
                    }
                }

            }

            if (showAddonLogo) {
                Column(
                    horizontalAlignment = Alignment.End
                ) {
                    if (addonLogoModel != null) {
                        AsyncImage(
                            model = addonLogoModel,
                            // Decorative: the addon name is announced by the sibling Text below,
                            // so naming the logo too would duplicate it in the merged card.
                            contentDescription = null,
                            modifier = Modifier
                                .size(NuvioTheme.spacing.xxl)
                                .clip(RoundedCornerShape(NuvioTheme.radii.xs)),
                            contentScale = ContentScale.Fit
                        )
                    }

                    Spacer(modifier = Modifier.height(NuvioTheme.spacing.xs))

                    Text(
                        text = stream.addonName,
                        style = MaterialTheme.typography.labelSmall.copy(
                            textDirection = stream.addonName.contentTextDirection()
                        ),
                        color = NuvioTheme.extendedColors.textTertiary,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
}

@Composable
internal fun PlayerChoiceDialog(
    onInternalSelected: () -> Unit,
    onExternalSelected: () -> Unit,
    onDismiss: () -> Unit
) {
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(NuvioTheme.radii.xl))
                .background(NuvioTheme.colors.BackgroundCard)
        ) {
            Column(
                modifier = Modifier
                    .width(400.dp)
                    .padding(NuvioTheme.spacing.xl),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = stringResource(R.string.stream_player_picker_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = NuvioTheme.colors.TextPrimary,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(NuvioTheme.spacing.xl))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.lg),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    var internalFocused by remember { mutableStateOf(false) }
                    Card(
                        onClick = onInternalSelected,
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(focusRequester)
                            .onFocusChanged { internalFocused = it.isFocused },
                        colors = CardDefaults.colors(
                            containerColor = NuvioTheme.colors.BackgroundElevated,
                            focusedContainerColor = NuvioTheme.colors.Secondary
                        ),
                        border = CardDefaults.border(
                            focusedBorder = Border(
                                border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                                shape = RoundedCornerShape(NuvioTheme.radii.md)
                            )
                        ),
                        shape = CardDefaults.shape(shape = RoundedCornerShape(NuvioTheme.radii.md)),
                        scale = CardDefaults.scale(focusedScale = 1.05f)
                    ) {
                        Text(
                            text = stringResource(R.string.stream_player_internal),
                            style = MaterialTheme.typography.titleMedium,
                            color = if (internalFocused) NuvioTheme.colors.OnSecondary else NuvioTheme.colors.TextPrimary,
                            modifier = Modifier
                                .padding(horizontal = NuvioTheme.spacing.lg, vertical = 14.dp)
                                .fillMaxWidth(),
                            textAlign = TextAlign.Center
                        )
                    }

                    var externalFocused by remember { mutableStateOf(false) }
                    Card(
                        onClick = onExternalSelected,
                        modifier = Modifier
                            .weight(1f)
                            .onFocusChanged { externalFocused = it.isFocused },
                        colors = CardDefaults.colors(
                            containerColor = NuvioTheme.colors.BackgroundElevated,
                            focusedContainerColor = NuvioTheme.colors.Secondary
                        ),
                        border = CardDefaults.border(
                            focusedBorder = Border(
                                border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                                shape = RoundedCornerShape(NuvioTheme.radii.md)
                            )
                        ),
                        shape = CardDefaults.shape(shape = RoundedCornerShape(NuvioTheme.radii.md)),
                        scale = CardDefaults.scale(focusedScale = 1.05f)
                    ) {
                        Text(
                            text = stringResource(R.string.stream_player_external),
                            style = MaterialTheme.typography.titleMedium,
                            color = if (externalFocused) NuvioTheme.colors.OnSecondary else NuvioTheme.colors.TextPrimary,
                            modifier = Modifier
                                .padding(horizontal = NuvioTheme.spacing.lg, vertical = 14.dp)
                                .fillMaxWidth(),
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun VerdictExplanationDialog(
    explanation: VerdictExplanation,
    isReprobing: Boolean,
    showDiagnosticFeedback: Boolean = NuvioEvents.isEnabled(),
    alternates: List<Stream> = emptyList(),
    onSelectAlternate: (Stream) -> Unit = {},
    onReprobe: () -> Unit,
    onReportWrong: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val primaryButtonFocusRequester = remember { FocusRequester() }
    val feedbackFocusRequester = remember { FocusRequester() }
    var showFeedbackChoices by remember(explanation) { mutableStateOf(false) }
    val maxDialogHeight = (LocalConfiguration.current.screenHeightDp * 0.8f).dp

    LaunchedEffect(showFeedbackChoices) {
        if (showFeedbackChoices) {
            feedbackFocusRequester.requestFocus()
        } else {
            primaryButtonFocusRequester.requestFocus()
        }
    }

    val titleText = when (explanation.level) {
        VerdictLevel.PROBED -> stringResource(R.string.verdict_title_probed)
        VerdictLevel.INHERITED_PACK -> stringResource(R.string.verdict_title_inherited)
        VerdictLevel.BY_NAME -> stringResource(R.string.verdict_title_by_name)
        VerdictLevel.NONE -> stringResource(R.string.verdict_title_none)
    }

    val relativeTime = remember(explanation.probedAtMs) {
        explanation.probedAtMs?.let(::formatRelativeProbeAge)
    }

    val cannotProbeMessage = when (explanation.cannotProbeReason) {
        CannotProbeReason.UNCACHED_MARKER -> stringResource(R.string.verdict_probe_blocked_uncached_marker)
        CannotProbeReason.NOT_CACHED_DEBRID -> stringResource(R.string.verdict_probe_blocked_not_cached)
        null -> null
    }

    androidx.compose.ui.window.Dialog(
        onDismissRequest = {
            if (showFeedbackChoices) {
                showFeedbackChoices = false
            } else {
                onDismiss()
            }
        },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .width(580.dp)
                .heightIn(max = maxDialogHeight)
                .clip(RoundedCornerShape(NuvioTheme.radii.xl))
                .background(NuvioTheme.colors.BackgroundCard)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(NuvioTheme.spacing.xl),
                verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
            ) {
                Text(
                    text = titleText,
                    style = MaterialTheme.typography.headlineSmall,
                    color = NuvioTheme.colors.TextPrimary
                )

                val metaLine = listOfNotNull(
                    explanation.provenance?.name,
                    relativeTime,
                    explanation.provider?.takeIf { it.isNotBlank() }?.let {
                        stringResource(R.string.verdict_provider_prefix, it)
                    }
                ).joinToString(" · ")
                if (metaLine.isNotBlank()) {
                    Text(
                        text = metaLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = NuvioTheme.extendedColors.textSecondary
                    )
                }

                explanation.nameMarker?.takeIf { it.isNotBlank() }?.let { marker ->
                    Text(
                        text = stringResource(R.string.verdict_marker_prefix, marker),
                        style = MaterialTheme.typography.bodySmall,
                        color = NuvioTheme.extendedColors.textSecondary
                    )
                }

                explanation.groupStat?.let { stat ->
                    Text(
                        text = stringResource(
                            R.string.verdict_group_stat,
                            stat.group,
                            stat.latinoCount,
                            stat.totalCount
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = NuvioTheme.colors.Secondary
                    )
                }

                if (showFeedbackChoices) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false),
                        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
                    ) {
                        item(key = "feedback_prompt") {
                            Text(
                                text = stringResource(R.string.verdict_wrong_prompt),
                                style = MaterialTheme.typography.titleSmall,
                                color = NuvioTheme.colors.TextPrimary
                            )
                        }
                        item(key = "wrong_not_latino") {
                            VerdictDialogActionButton(
                                label = stringResource(R.string.verdict_wrong_not_latino),
                                onClick = { onReportWrong("NOT_LATINO") },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(feedbackFocusRequester)
                            )
                        }
                        item(key = "wrong_is_latino") {
                            VerdictDialogActionButton(
                                label = stringResource(R.string.verdict_wrong_is_latino),
                                onClick = { onReportWrong("IS_LATINO") },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        item(key = "wrong_is_castellano") {
                            VerdictDialogActionButton(
                                label = stringResource(R.string.verdict_wrong_is_castellano),
                                onClick = { onReportWrong("IS_CASTELLANO") },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        item(key = "wrong_back") {
                            VerdictDialogActionButton(
                                label = stringResource(R.string.verdict_btn_close),
                                onClick = { showFeedbackChoices = false },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (explanation.ambiguousSpanishTrackCount >= 2) {
                            item(key = "ambiguous_spanish_notice") {
                                VerdictDialogInfoItem(
                                    text = stringResource(
                                        R.string.verdict_ambiguous_spanish_notice,
                                        explanation.ambiguousSpanishTrackCount
                                    ),
                                    isWarning = true
                                )
                            }
                        }

                        // LazyListScope is not composable: no remember here (cheap pure mapping).
                        val reasonMessage = VerdictExplainer.inconclusiveMessage(explanation.inconclusiveReason)
                        if (explanation.trackLines.isNotEmpty()) {
                            items(
                                items = explanation.trackLines,
                                key = { it }
                            ) { line ->
                                VerdictDialogInfoItem(text = line, isWarning = false)
                            }
                        } else {
                            if (reasonMessage != null) {
                                item(key = "inconclusive_reason") {
                                    VerdictDialogInfoItem(
                                        text = if (reasonMessage.httpCode != null) {
                                            stringResource(reasonMessage.resId, reasonMessage.httpCode)
                                        } else {
                                            stringResource(reasonMessage.resId)
                                        },
                                        isWarning = true
                                    )
                                }
                            }
                            if (explanation.level == VerdictLevel.BY_NAME || explanation.level == VerdictLevel.NONE) {
                                item(key = "unverified_hint") {
                                    VerdictDialogInfoItem(
                                        text = stringResource(R.string.verdict_unverified_probe_hint),
                                        isWarning = false
                                    )
                                }
                            } else if (reasonMessage == null) {
                                item(key = "no_tracks") {
                                    VerdictDialogInfoItem(
                                        text = stringResource(R.string.verdict_no_tracks),
                                        isWarning = false
                                    )
                                }
                            }
                        }

                        if (cannotProbeMessage != null) {
                            item(key = "cannot_probe_reason") {
                                VerdictDialogInfoItem(text = cannotProbeMessage, isWarning = true)
                            }
                        }

                        if (alternates.isNotEmpty()) {
                            item(key = "alternates_header") {
                                Text(
                                    text = stringResource(R.string.verdict_alternates_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = NuvioTheme.colors.TextPrimary,
                                    modifier = Modifier.padding(top = NuvioTheme.spacing.xs)
                                )
                            }
                            itemsIndexed(
                                items = alternates,
                                key = { idx, alt -> "${alt.badgeMergeKey()}#$idx" }
                            ) { _, alt ->
                                VerdictAlternateSourceItem(
                                    stream = alt,
                                    onClick = { onSelectAlternate(alt) }
                                )
                            }
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        val probeButtonLabel = when {
                            isReprobing -> stringResource(R.string.verdict_btn_reprobing)
                            explanation.level == VerdictLevel.BY_NAME || explanation.level == VerdictLevel.NONE ->
                                stringResource(R.string.verdict_btn_verify_now)
                            else -> stringResource(R.string.verdict_btn_reprobe)
                        }
                        val probeEnabled = explanation.canProbe && !isReprobing
                        VerdictDialogActionButton(
                            label = probeButtonLabel,
                            enabled = probeEnabled,
                            onClick = { if (probeEnabled) onReprobe() },
                            modifier = Modifier
                                .weight(1f)
                                .then(
                                    if (explanation.canProbe) Modifier.focusRequester(primaryButtonFocusRequester)
                                    else Modifier
                                )
                        )
                        if (showDiagnosticFeedback) {
                            VerdictDialogActionButton(
                                label = stringResource(R.string.verdict_btn_wrong_diagnostics),
                                onClick = { showFeedbackChoices = true },
                                modifier = Modifier.weight(1.25f)
                            )
                        }
                        VerdictDialogActionButton(
                            label = stringResource(R.string.verdict_btn_close),
                            onClick = onDismiss,
                            modifier = Modifier
                                .weight(0.75f)
                                .then(
                                    if (!explanation.canProbe) Modifier.focusRequester(primaryButtonFocusRequester)
                                    else Modifier
                                )
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VerdictDialogInfoItem(
    text: String,
    isWarning: Boolean
) {
    var focused by remember { mutableStateOf(false) }
    Card(
        onClick = {},
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused },
        colors = CardDefaults.colors(
            containerColor = if (isWarning) {
                NuvioTheme.colors.BackgroundElevated.copy(alpha = 0.85f)
            } else {
                NuvioTheme.colors.BackgroundElevated.copy(alpha = 0.5f)
            },
            focusedContainerColor = NuvioTheme.colors.BackgroundElevated
        ),
        border = CardDefaults.border(
            focusedBorder = Border(
                border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                shape = RoundedCornerShape(NuvioTheme.radii.md)
            )
        ),
        shape = CardDefaults.shape(shape = RoundedCornerShape(NuvioTheme.radii.md)),
        scale = CardDefaults.scale(focusedScale = 1.0f)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (focused || !isWarning) NuvioTheme.colors.TextPrimary else NuvioTheme.colors.Secondary,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
        )
    }
}

@Composable
private fun VerdictAlternateSourceItem(
    stream: Stream,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val label = remember(stream) {
        val shortName = stream.getDisplayName()
            .replace(MULTILINE_DESCRIPTION_REGEX, " ")
            .take(80)
        "${stream.addonName} · $shortName"
    }
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused },
        colors = CardDefaults.colors(
            containerColor = NuvioTheme.colors.BackgroundElevated,
            focusedContainerColor = NuvioTheme.colors.Secondary
        ),
        border = CardDefaults.border(
            focusedBorder = Border(
                border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                shape = RoundedCornerShape(NuvioTheme.radii.md)
            )
        ),
        shape = CardDefaults.shape(shape = RoundedCornerShape(NuvioTheme.radii.md)),
        scale = CardDefaults.scale(focusedScale = 1.01f)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = if (focused) NuvioTheme.colors.OnSecondary else NuvioTheme.colors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp)
        )
    }
}

@Composable
private fun VerdictDialogActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    var focused by remember { mutableStateOf(false) }
    Card(
        onClick = { if (enabled) onClick() },
        modifier = modifier
            .focusProperties { canFocus = enabled }
            .onFocusChanged { focused = it.isFocused },
        colors = CardDefaults.colors(
            containerColor = if (enabled) {
                NuvioTheme.colors.BackgroundElevated
            } else {
                NuvioTheme.colors.BackgroundElevated.copy(alpha = 0.45f)
            },
            focusedContainerColor = NuvioTheme.colors.Secondary
        ),
        border = CardDefaults.border(
            focusedBorder = Border(
                border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                shape = RoundedCornerShape(NuvioTheme.radii.md)
            )
        ),
        shape = CardDefaults.shape(shape = RoundedCornerShape(NuvioTheme.radii.md)),
        scale = CardDefaults.scale(focusedScale = if (enabled) 1.03f else 1.0f)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            color = when {
                !enabled -> NuvioTheme.extendedColors.textSecondary.copy(alpha = 0.5f)
                focused -> NuvioTheme.colors.OnSecondary
                else -> NuvioTheme.colors.TextPrimary
            },
            modifier = Modifier
                .padding(horizontal = NuvioTheme.spacing.md, vertical = 10.dp)
                .fillMaxWidth(),
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun formatRelativeProbeAge(probedAtMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    val diffMs = (nowMs - probedAtMs).coerceAtLeast(0L)
    val minutes = diffMs / 60_000L
    val hours = diffMs / 3_600_000L
    val days = diffMs / 86_400_000L
    return when {
        days >= 2L -> "hace $days días"
        days == 1L -> "hace 1 día"
        hours >= 2L -> "hace $hours horas"
        hours == 1L -> "hace 1 hora"
        minutes >= 2L -> "hace $minutes min"
        else -> "hace un momento"
    }
}
