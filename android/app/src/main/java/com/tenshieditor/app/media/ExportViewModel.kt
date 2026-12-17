package com.tenshieditor.app.media

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tenshieditor.app.core.CacheManager
import com.tenshieditor.app.core.CoreBridge
import com.tenshieditor.app.core.HardwareCodecDetector
import com.tenshieditor.app.data.SettingsRepository
import com.tenshieditor.core.ExportPlan
import com.tenshieditor.core.ProjectState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class PublishedExport(
    val displayPath: String,
    val contentUri: String? = null,
)

interface ExportOutputPublisher {
    suspend fun publish(renderedTempFile: File, targetFile: File): PublishedExport
}

object FileExportOutputPublisher : ExportOutputPublisher {
    override suspend fun publish(renderedTempFile: File, targetFile: File): PublishedExport {
        targetFile.parentFile?.mkdirs()
        if (targetFile.exists()) {
            targetFile.delete()
        }
        if (!renderedTempFile.renameTo(targetFile)) {
            renderedTempFile.copyTo(targetFile, overwrite = true)
            renderedTempFile.delete()
        }
        return PublishedExport(displayPath = targetFile.absolutePath, contentUri = null)
    }
}

/**
 * Publishes finished MP4 bases to the public `Movies/TenshiEditor` MediaStore collection
 * on Android 10+ so CapCut, Alight Motion, and Gallery see exports immediately.
 */
class MediaStoreExportOutputPublisher(
    private val context: Context,
) : ExportOutputPublisher {
    override suspend fun publish(renderedTempFile: File, targetFile: File): PublishedExport {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return FileExportOutputPublisher.publish(renderedTempFile, targetFile)
        }

        val resolver = context.contentResolver
        val fileName = targetFile.name.ifBlank { "TenshiEditor_${System.currentTimeMillis()}.mp4" }
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(
                MediaStore.Video.Media.RELATIVE_PATH,
                "${Environment.DIRECTORY_MOVIES}/TenshiEditor",
            )
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }

        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: return FileExportOutputPublisher.publish(renderedTempFile, targetFile)

        try {
            resolver.openOutputStream(uri)?.use { out ->
                renderedTempFile.inputStream().use { input ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
            } ?: error("Não foi possível abrir o destino MediaStore para gravação")

            val doneValues = ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }
            resolver.update(uri, doneValues, null, null)
            renderedTempFile.delete()
            return PublishedExport(
                displayPath = "Movies/TenshiEditor/$fileName",
                contentUri = uri.toString(),
            )
        } catch (err: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw err
        }
    }
}

/**
 * Runner interface for [ExportViewModel] that executes export + final publishing atomically
 * (backed by [ExportService] on Android so MediaStore copy stays inside the ForegroundService).
 */
interface PublishingExportRunner {
    fun startExport(
        plan: ExportPlan,
        tempOutputFile: File,
        finalOutputFile: File,
        hardwareCompatMode: Boolean,
        onProgress: (Float) -> Unit,
        onCompleted: (PublishedExport) -> Unit,
        onFailed: (String) -> Unit,
    )

    fun cancel()
}

@Immutable
data class ExportUiState(
    val isExporting: Boolean = false,
    val progress: Float = 0f,
    val completedFilePath: String? = null,
    val completedContentUri: String? = null,
    val errorMessage: String? = null,
)

class ExportViewModel(
    private val coreBridge: CoreBridge,
    private val codecDetector: HardwareCodecDetector,
    private val settingsRepository: SettingsRepository,
    private val cacheManager: CacheManager,
    private val exportRunner: VideoExportRunner? = null,
    private val publishingRunner: PublishingExportRunner? = null,
    private val outputPublisher: ExportOutputPublisher = FileExportOutputPublisher,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _state = MutableStateFlow(ExportUiState())
    val state: StateFlow<ExportUiState> = _state.asStateFlow()

    private var activeTempOutput: File? = null

    fun startExport(project: ProjectState, finalOutputFile: File) {
        if (_state.value.isExporting) return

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
            ExportUiState(
                isExporting = true,
                progress = 0f,
                completedFilePath = null,
                completedContentUri = null,
                errorMessage = null,
            )
        }

        val serviceRunner = publishingRunner
        if (serviceRunner != null) {
            serviceRunner.startExport(
                plan = plan,
                tempOutputFile = tempFile,
                finalOutputFile = finalOutputFile,
                hardwareCompatMode = currentSettings.hardwareCompatibilityMode,
                onProgress = { progress ->
                    _state.update { it.copy(progress = progress.coerceIn(0f, 1f)) }
                },
                onCompleted = { published ->
                    activeTempOutput = null
                    _state.update {
                        it.copy(
                            isExporting = false,
                            progress = 1f,
                            completedFilePath = published.displayPath,
                            completedContentUri = published.contentUri,
                            errorMessage = null,
                        )
                    }
                },
                onFailed = { error ->
                    cleanupTempFile()
                    _state.update {
                        it.copy(
                            isExporting = false,
                            progress = 0f,
                            completedFilePath = null,
                            completedContentUri = null,
                            errorMessage = error,
                        )
                    }
                },
            )
            return
        }

        val directRunner = exportRunner ?: return
        directRunner.startExport(
            plan = plan,
            outputFile = tempFile,
            hardwareCompatMode = currentSettings.hardwareCompatibilityMode,
            onProgress = { progress ->
                _state.update { it.copy(progress = progress.coerceIn(0f, 1f)) }
            },
            onCompleted = { renderedFile ->
                viewModelScope.launch {
                    val publishResult = runCatching {
                        withContext(ioDispatcher) {
                            outputPublisher.publish(renderedFile, finalOutputFile)
                        }
                    }
                    activeTempOutput = null
                    publishResult
                        .onSuccess { published ->
                            _state.update {
                                it.copy(
                                    isExporting = false,
                                    progress = 1f,
                                    completedFilePath = published.displayPath,
                                    completedContentUri = published.contentUri,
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
                                    completedContentUri = null,
                                    errorMessage = "Falha ao salvar MP4 final: ${err.message}",
                                )
                            }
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
                        completedContentUri = null,
                        errorMessage = error,
                    )
                }
            },
        )
    }

    fun cancelExport() {
        publishingRunner?.cancel()
        exportRunner?.cancel()
        activeTempOutput = null
        _state.update {
            ExportUiState(
                isExporting = false,
                progress = 0f,
                completedFilePath = null,
                completedContentUri = null,
                errorMessage = null,
            )
        }
    }

    fun clearStatus() {
        _state.update {
            it.copy(
                completedFilePath = null,
                completedContentUri = null,
                errorMessage = null,
            )
        }
    }

    private fun cleanupTempFile() {
        val file = activeTempOutput
        activeTempOutput = null
        if (file != null && file.exists()) {
            file.delete()
        }
    }
}
