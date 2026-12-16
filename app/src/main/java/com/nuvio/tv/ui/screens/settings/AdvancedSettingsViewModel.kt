package com.nuvio.tv.ui.screens.settings

import android.content.Context
import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.R
import com.nuvio.tv.core.diagnostics.DiagnosticsSnapshotHolder
import com.nuvio.tv.core.qr.QrCodeGenerator
import com.nuvio.tv.core.runtime.AppRestarter
import com.nuvio.tv.core.server.DeviceIpAddress
import com.nuvio.tv.core.server.DiagnosticsBundleServer
import com.nuvio.tv.core.util.withAppLocale
import com.nuvio.tv.data.local.DeviceLocalPlayerPreferences
import com.nuvio.tv.data.local.DiagnosticsSettingsDataStore
import com.nuvio.tv.data.local.ImagePerformancePreferences
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.PlayerSettingsDataStore
import com.nuvio.tv.data.local.SentrySettingsDataStore
import coil3.SingletonImageLoader
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AdvancedSettingsUiState(
    val fastHorizontalNavigationEnabled: Boolean = false,
    val smoothBringIntoViewEnabled: Boolean = true,
    val composeHighlighterEnabled: Boolean = false,
    val playbackIssueReportsEnabled: Boolean = false,
    val playerStatsHudEnabled: Boolean = false,
    val rgb565Enabled: Boolean = true,
    val hardwareBitmapsEnabled: Boolean = false,
    val sentryEnabled: Boolean = true,
    val latinoDiagnosticsEnabled: Boolean = false,
    val diagnosticsShareActive: Boolean = false,
    val diagnosticsShareQrBitmap: Bitmap? = null,
    val diagnosticsShareUrl: String? = null,
    val diagnosticsShareError: String? = null,
    val usenet: com.nuvio.tv.core.usenet.UsenetConfiguration = com.nuvio.tv.core.usenet.UsenetConfiguration()
)

sealed class AdvancedSettingsEvent {
    data class SetUsenet(val configuration: com.nuvio.tv.core.usenet.UsenetConfiguration) : AdvancedSettingsEvent()
    data class SetFastHorizontalNavigationEnabled(val enabled: Boolean) : AdvancedSettingsEvent()
    data class SetSmoothBringIntoViewEnabled(val enabled: Boolean) : AdvancedSettingsEvent()
    data class SetComposeHighlighterEnabled(val enabled: Boolean) : AdvancedSettingsEvent()
    data class SetPlaybackIssueReportsEnabled(val enabled: Boolean) : AdvancedSettingsEvent()
    data class SetPlayerStatsHudEnabled(val enabled: Boolean) : AdvancedSettingsEvent()
    data class SetRgb565Enabled(val enabled: Boolean) : AdvancedSettingsEvent()
    data class SetHardwareBitmapsEnabled(val enabled: Boolean) : AdvancedSettingsEvent()
    data class SetSentryEnabled(val enabled: Boolean) : AdvancedSettingsEvent()
    data class SetLatinoDiagnosticsEnabled(val enabled: Boolean) : AdvancedSettingsEvent()
    data object StartDiagnosticsShare : AdvancedSettingsEvent()
    data object StopDiagnosticsShare : AdvancedSettingsEvent()
}

@HiltViewModel
class AdvancedSettingsViewModel @Inject constructor(
    private val layoutPreferenceDataStore: LayoutPreferenceDataStore,
    private val playerSettingsDataStore: PlayerSettingsDataStore,
    private val deviceLocalPlayerPreferences: DeviceLocalPlayerPreferences,
    private val sentrySettingsDataStore: SentrySettingsDataStore,
    private val diagnosticsSettingsDataStore: DiagnosticsSettingsDataStore,
    private val diagnosticsSnapshotHolder: DiagnosticsSnapshotHolder,
    private val imagePerformancePreferences: ImagePerformancePreferences,
    private val appRestarter: AppRestarter,
    private val usenetSettings: com.nuvio.tv.core.usenet.UsenetSettings,
    @param:ApplicationContext private val appContext: Context
) : ViewModel() {
    private val _uiState = MutableStateFlow(AdvancedSettingsUiState())
    val uiState: StateFlow<AdvancedSettingsUiState> = _uiState.asStateFlow()
    private var diagnosticsServer: DiagnosticsBundleServer? = null

    init {
        viewModelScope.launch {
            usenetSettings.settings.collectLatest { configuration -> _uiState.update { it.copy(usenet = configuration) } }
        }
        _uiState.update {
            it.copy(
                rgb565Enabled = imagePerformancePreferences.rgb565Enabled,
                hardwareBitmapsEnabled = imagePerformancePreferences.hardwareBitmapsEnabled
            )
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.fastHorizontalNavigationEnabled.collectLatest { enabled ->
                _uiState.update { it.copy(fastHorizontalNavigationEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.smoothBringIntoViewEnabled.collectLatest { enabled ->
                _uiState.update { it.copy(smoothBringIntoViewEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.composeHighlighterEnabled.collectLatest { enabled ->
                _uiState.update { it.copy(composeHighlighterEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            playerSettingsDataStore.playerSettings.collectLatest { settings ->
                _uiState.update { it.copy(playbackIssueReportsEnabled = settings.playbackIssueReportsEnabled) }
            }
        }
        viewModelScope.launch {
            deviceLocalPlayerPreferences.playerStatsHudEnabled.collectLatest { enabled ->
                _uiState.update { it.copy(playerStatsHudEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            sentrySettingsDataStore.enabled.collectLatest { enabled ->
                _uiState.update { it.copy(sentryEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            diagnosticsSettingsDataStore.latinoDiagnosticsEnabled.collectLatest { enabled ->
                _uiState.update { it.copy(latinoDiagnosticsEnabled = enabled) }
            }
        }
    }

    fun onEvent(event: AdvancedSettingsEvent) {
        when (event) {
            is AdvancedSettingsEvent.SetUsenet -> usenetSettings.update(event.configuration)
            is AdvancedSettingsEvent.SetFastHorizontalNavigationEnabled -> {
                viewModelScope.launch {
                    layoutPreferenceDataStore.setFastHorizontalNavigationEnabled(event.enabled)
                }
            }
            is AdvancedSettingsEvent.SetSmoothBringIntoViewEnabled -> {
                viewModelScope.launch {
                    layoutPreferenceDataStore.setSmoothBringIntoViewEnabled(event.enabled)
                }
            }
            is AdvancedSettingsEvent.SetComposeHighlighterEnabled -> {
                viewModelScope.launch {
                    layoutPreferenceDataStore.setComposeHighlighterEnabled(event.enabled)
                }
            }
            is AdvancedSettingsEvent.SetPlaybackIssueReportsEnabled -> {
                viewModelScope.launch {
                    playerSettingsDataStore.setPlaybackIssueReportsEnabled(event.enabled)
                }
            }
            is AdvancedSettingsEvent.SetPlayerStatsHudEnabled -> {
                viewModelScope.launch {
                    deviceLocalPlayerPreferences.setPlayerStatsHudEnabled(event.enabled)
                }
            }
            is AdvancedSettingsEvent.SetRgb565Enabled -> {
                if (imagePerformancePreferences.setRgb565Enabled(event.enabled)) {
                    _uiState.update { it.copy(rgb565Enabled = event.enabled) }
                    appRestarter.restart()
                }
            }
            is AdvancedSettingsEvent.SetHardwareBitmapsEnabled -> {
                if (imagePerformancePreferences.setHardwareBitmapsEnabled(event.enabled)) {
                    _uiState.update { it.copy(hardwareBitmapsEnabled = event.enabled) }
                    SingletonImageLoader.get(appContext).memoryCache?.clear()
                }
            }
            is AdvancedSettingsEvent.SetSentryEnabled -> {
                viewModelScope.launch {
                    sentrySettingsDataStore.setEnabled(event.enabled)
                }
            }
            is AdvancedSettingsEvent.SetLatinoDiagnosticsEnabled -> {
                viewModelScope.launch {
                    diagnosticsSettingsDataStore.setLatinoDiagnosticsEnabled(event.enabled)
                }
            }
            AdvancedSettingsEvent.StartDiagnosticsShare -> startDiagnosticsShare()
            AdvancedSettingsEvent.StopDiagnosticsShare -> stopDiagnosticsShare()
        }
    }

    private fun startDiagnosticsShare() {
        stopDiagnosticsServer()
        val ip = DeviceIpAddress.get(appContext)
        if (ip == null) {
            _uiState.update {
                it.copy(
                    diagnosticsShareActive = true,
                    diagnosticsShareQrBitmap = null,
                    diagnosticsShareUrl = null,
                    diagnosticsShareError = appContext.withAppLocale().getString(R.string.error_network_required)
                )
            }
            return
        }
        val startedServer = DiagnosticsBundleServer.startOnAvailablePort(
            bundleProvider = { diagnosticsSnapshotHolder.get() }
        )
        if (startedServer == null) {
            _uiState.update {
                it.copy(
                    diagnosticsShareActive = true,
                    diagnosticsShareQrBitmap = null,
                    diagnosticsShareUrl = null,
                    diagnosticsShareError = appContext.withAppLocale().getString(R.string.error_server_ports_unavailable)
                )
            }
            return
        }
        diagnosticsServer = startedServer
        val url = "http://$ip:${startedServer.listeningPort}/?t=${startedServer.accessToken}"
        _uiState.update {
            it.copy(
                diagnosticsShareActive = true,
                diagnosticsShareQrBitmap = QrCodeGenerator.generate(url, 512),
                diagnosticsShareUrl = url,
                diagnosticsShareError = null
            )
        }
    }

    private fun stopDiagnosticsShare() {
        stopDiagnosticsServer()
        _uiState.update {
            it.copy(
                diagnosticsShareActive = false,
                diagnosticsShareQrBitmap = null,
                diagnosticsShareUrl = null,
                diagnosticsShareError = null
            )
        }
    }

    private fun stopDiagnosticsServer() {
        runCatching { diagnosticsServer?.stop() }
        diagnosticsServer = null
    }

    override fun onCleared() {
        stopDiagnosticsServer()
        super.onCleared()
    }
}
