package com.tenshieditor.app.ui.settings

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tenshieditor.app.core.CacheManager
import com.tenshieditor.app.core.CacheUsageBreakdown
import com.tenshieditor.app.core.HardwareCodecDetector
import com.tenshieditor.app.data.AnimationPreference
import com.tenshieditor.app.data.AppSettings
import com.tenshieditor.app.data.CacheLimitPreset
import com.tenshieditor.app.data.PreviewQuality
import com.tenshieditor.app.data.SettingsRepository
import com.tenshieditor.app.update.GitHubUpdater
import com.tenshieditor.core.DeviceCapabilities
import com.tenshieditor.core.ExportProfile
import com.tenshieditor.core.UpdateInfo
import com.tenshieditor.core.VideoCodec
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Immutable
data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    val capabilities: DeviceCapabilities = DeviceCapabilities(true, true, false),
    val cacheUsage: CacheUsageBreakdown = CacheUsageBreakdown(),
    val isCheckingUpdate: Boolean = false,
    val availableUpdate: UpdateInfo? = null,
    val updateStatusMessage: String? = null,
    val appVersion: String = "0.3.0",
)

sealed interface SettingsUiEvent {
    data object RefreshStorage : SettingsUiEvent
    data class SetDefaultCodec(val codec: VideoCodec) : SettingsUiEvent
    data class SetPreviewQuality(val quality: PreviewQuality) : SettingsUiEvent
    data class SetExportProfile(val profile: ExportProfile) : SettingsUiEvent
    data class SetHardwareCompatMode(val enabled: Boolean) : SettingsUiEvent
    data class SetAnimationPreference(val preference: AnimationPreference) : SettingsUiEvent
    data class SetHapticEnabled(val enabled: Boolean) : SettingsUiEvent
    data class SetCacheLimit(val preset: CacheLimitPreset) : SettingsUiEvent
    data object ClearCache : SettingsUiEvent
    data object CheckUpdate : SettingsUiEvent
    data object OpenReleasePage : SettingsUiEvent
    data object DownloadAndInstallUpdate : SettingsUiEvent
    data object CopyDiagnostics : SettingsUiEvent
}

sealed interface SettingsUiEffect {
    data class CopyTextToClipboard(val label: String, val content: String) : SettingsUiEffect
    data class OpenExternalUrl(val url: String) : SettingsUiEffect
    data class LaunchApkInstaller(val apkFile: File) : SettingsUiEffect
    data class ShowMessage(val message: String) : SettingsUiEffect
}

class SettingsViewModel(
    private val settingsRepository: SettingsRepository,
    private val cacheManager: CacheManager,
    private val codecDetector: HardwareCodecDetector,
    private val updater: GitHubUpdater,
    private val appVersion: String,
    private val onCacheCleared: () -> Unit = {},
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _state = MutableStateFlow(
        SettingsUiState(
            settings = settingsRepository.settings.value,
            capabilities = codecDetector.detectCapabilities(),
            appVersion = appVersion,
        )
    )
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    private val _effects = Channel<SettingsUiEffect>(Channel.BUFFERED)
    val effects: Flow<SettingsUiEffect> = _effects.receiveAsFlow()

    fun onEvent(event: SettingsUiEvent) {
        when (event) {
            SettingsUiEvent.RefreshStorage -> refreshCache()
            is SettingsUiEvent.SetDefaultCodec -> updateSettings { current ->
                val caps = _state.value.capabilities
                val safe = if (event.codec == VideoCodec.AV1 && !caps.hasHwAv1) {
                    VideoCodec.H264
                } else {
                    event.codec
                }
                current.copy(defaultCodec = safe)
            }
            is SettingsUiEvent.SetPreviewQuality -> updateSettings { it.copy(previewQuality = event.quality) }
            is SettingsUiEvent.SetExportProfile -> updateSettings { it.copy(exportProfile = event.profile) }
            is SettingsUiEvent.SetHardwareCompatMode -> updateSettings {
                it.copy(hardwareCompatibilityMode = event.enabled)
            }
            is SettingsUiEvent.SetAnimationPreference -> updateSettings {
                it.copy(animationPreference = event.preference)
            }
            is SettingsUiEvent.SetHapticEnabled -> updateSettings {
                it.copy(hapticFeedbackEnabled = event.enabled)
            }
            is SettingsUiEvent.SetCacheLimit -> {
                updateSettings { it.copy(cacheLimit = event.preset) }
                viewModelScope.launch {
                    val updated = withContext(ioDispatcher) {
                        cacheManager.enforceLimit(event.preset.bytes)
                    }
                    _state.update { it.copy(cacheUsage = updated) }
                }
            }
            SettingsUiEvent.ClearCache -> clearCache()
            SettingsUiEvent.CheckUpdate -> checkUpdate()
            SettingsUiEvent.OpenReleasePage -> openReleasePage()
            SettingsUiEvent.DownloadAndInstallUpdate -> openReleasePage()
            SettingsUiEvent.CopyDiagnostics -> copyDiagnostics()
        }
    }

    private fun updateSettings(transform: (AppSettings) -> AppSettings) {
        settingsRepository.update(transform)
        _state.update { it.copy(settings = settingsRepository.settings.value) }
    }

    private fun refreshCache() {
        viewModelScope.launch {
            val usage = withContext(ioDispatcher) { cacheManager.usageBreakdown() }
            _state.update { it.copy(cacheUsage = usage) }
        }
    }

    private fun clearCache() {
        viewModelScope.launch {
            val usage = withContext(ioDispatcher) { cacheManager.clearCache() }
            onCacheCleared()
            _state.update { it.copy(cacheUsage = usage) }
            _effects.send(SettingsUiEffect.ShowMessage("Cache limpo com segurança."))
        }
    }

    private fun checkUpdate() {
        viewModelScope.launch {
            _state.update { it.copy(isCheckingUpdate = true, updateStatusMessage = null) }
            updater.checkForUpdate()
                .onSuccess { info ->
                    if (info == null) {
                        _state.update {
                            it.copy(
                                isCheckingUpdate = false,
                                availableUpdate = null,
                                updateStatusMessage = "Você já está na versão mais recente ($appVersion).",
                            )
                        }
                    } else {
                        _state.update {
                            it.copy(
                                isCheckingUpdate = false,
                                availableUpdate = info,
                                updateStatusMessage = "Nova versão ${info.version} disponível.",
                            )
                        }
                    }
                }
                .onFailure { err ->
                    _state.update {
                        it.copy(
                            isCheckingUpdate = false,
                            updateStatusMessage = "Falha ao verificar atualização: ${err.message}",
                        )
                    }
                }
        }
    }

    private fun openReleasePage() {
        val info = _state.value.availableUpdate ?: return
        val url = updater.buildReleasePageUrl(info)
        viewModelScope.launch {
            _effects.send(SettingsUiEffect.OpenExternalUrl(url))
        }
    }

    @Suppress("unused")
    private fun downloadAndInstall() {
        val info = _state.value.availableUpdate ?: return
        viewModelScope.launch {
            _state.update {
                it.copy(
                    isCheckingUpdate = true,
                    updateStatusMessage = "Baixando e validando SHA-256...",
                )
            }
            updater.downloadAndVerifyApk(info)
                .onSuccess { apkFile ->
                    _state.update {
                        it.copy(
                            isCheckingUpdate = false,
                            updateStatusMessage = "SHA-256 verificado. Abrindo instalador...",
                        )
                    }
                    _effects.send(SettingsUiEffect.LaunchApkInstaller(apkFile))
                }
                .onFailure { err ->
                    _state.update {
                        it.copy(
                            isCheckingUpdate = false,
                            updateStatusMessage = err.message ?: "Falha na validação da atualização.",
                        )
                    }
                }
        }
    }

    private fun copyDiagnostics() {
        val summary = buildString {
            append("TenshiEditor v").append(appVersion).append('\n')
            append(codecDetector.diagnosticSummary())
        }
        viewModelScope.launch {
            _effects.send(SettingsUiEffect.CopyTextToClipboard("Diagnóstico TenshiEditor", summary))
            _effects.send(SettingsUiEffect.ShowMessage("Diagnóstico copiado."))
        }
    }
}
