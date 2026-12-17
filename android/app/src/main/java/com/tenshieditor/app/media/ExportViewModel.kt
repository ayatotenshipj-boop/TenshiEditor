package com.tenshieditor.app.media

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import com.tenshieditor.app.core.CacheManager
import com.tenshieditor.app.core.CoreBridge
import com.tenshieditor.app.core.HardwareCodecDetector
import com.tenshieditor.app.data.SettingsRepository
import com.tenshieditor.core.ProjectState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File

@Immutable
data class ExportUiState(
    val isExporting: Boolean = false,
    val progress: Float = 0f,
    val completedFilePath: String? = null,
    val errorMessage: String? = null,
)

class ExportViewModel(
    private val coreBridge: CoreBridge,
    private val codecDetector: HardwareCodecDetector,
    private val settingsRepository: SettingsRepository,
    private val cacheManager: CacheManager,
    private val exportRunner: VideoExportRunner,
) : ViewModel() {

    private val _state = MutableStateFlow(ExportUiState())
    val state: StateFlow<ExportUiState> = _state.asStateFlow()

    private var activeTempOutput: File? = null

    fun startExport(project: ProjectState, finalOutputFile: File) {
        val caps = codecDetector.detectCapabilities()
        val currentSettings = settingsRepository.settings.value

        val plan = runCatching {
            coreBridge.buildExportPlan(project, caps, currentSettings.exportProfile)
        }.getOrElse { err ->
            _state.update {
                it.copy(
                    isExporting = false,
                    progress = 0f,
                    errorMessage = err.message ?: "Falha ao validar plano de exportação",
                )
            }
            return
        }

        val tempFile = File(cacheManager.exportTempDir, "${project.id}_render.mp4")
        activeTempOutput = tempFile

        _state.update {
            ExportUiState(isExporting = true, progress = 0f, completedFilePath = null, errorMessage = null)
        }

        exportRunner.startExport(
            plan = plan,
            outputFile = tempFile,
            hardwareCompatMode = currentSettings.hardwareCompatibilityMode,
            onProgress = { progress ->
                _state.update { it.copy(progress = progress.coerceIn(0f, 1f)) }
            },
            onCompleted = { renderedFile ->
                val moveResult = runCatching { moveFileAcrossMountPoints(renderedFile, finalOutputFile) }
                activeTempOutput = null
                moveResult
                    .onSuccess { destination ->
                        _state.update {
                            it.copy(
                                isExporting = false,
                                progress = 1f,
                                completedFilePath = destination.absolutePath,
                                errorMessage = null,
                            )
                        }
                    }
                    .onFailure { err ->
                        if (renderedFile.exists()) renderedFile.delete()
                        _state.update {
                            it.copy(
                                isExporting = false,
                                progress = 0f,
                                completedFilePath = null,
                                errorMessage = "Falha ao salvar MP4 final: ${err.message}",
                            )
                        }
                    }
            },
            onFailed = { error ->
                cleanupTempFile()
                _state.update {
                    it.copy(
                        isExporting = false,
                        progress = 0f,
                        completedFilePath = null,
                        errorMessage = error,
                    )
                }
            },
        )
    }

    fun cancelExport() {
        // Runner cancels Transformer and deletes partial temp file on its owning thread.
        exportRunner.cancel()
        activeTempOutput = null
        _state.update {
            ExportUiState(isExporting = false, progress = 0f, completedFilePath = null, errorMessage = null)
        }
    }

    fun clearStatus() {
        _state.update { it.copy(completedFilePath = null, errorMessage = null) }
    }

    private fun moveFileAcrossMountPoints(source: File, destination: File): File {
        destination.parentFile?.mkdirs()
        if (destination.exists()) {
            destination.delete()
        }
        if (source.renameTo(destination)) {
            return destination
        }
        // Fallback for cross-filesystem moves (internal cacheDir -> external Movies dir).
        source.copyTo(destination, overwrite = true)
        source.delete()
        return destination
    }

    private fun cleanupTempFile() {
        val file = activeTempOutput
        activeTempOutput = null
        if (file != null && file.exists()) {
            file.delete()
        }
    }
}
