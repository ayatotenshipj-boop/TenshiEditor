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
import com.tenshieditor.core.AspectRatio
import com.tenshieditor.core.ExportPlan
import com.tenshieditor.core.ExportProfile
import com.tenshieditor.core.ExportSlotKind
import com.tenshieditor.core.ProjectState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                    }
                    out.flush()
                }
            } ?: error("Não foi possível abrir o destino MediaStore para gravação")

            currentCoroutineContext().ensureActive()
            val doneValues = ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }
            resolver.update(uri, doneValues, null, null)
            return PublishedExport(
                displayPath = "Movies/TenshiEditor/$fileName",
                contentUri = uri.toString(),
            )
        } catch (err: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw err
        } finally {
            runCatching { if (renderedTempFile.exists()) renderedTempFile.delete() }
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

    fun startExportWithStatus(
        plan: ExportPlan,
        tempOutputFile: File,
        finalOutputFile: File,
        hardwareCompatMode: Boolean,
        onProgress: (Float) -> Unit,
        onStatusMessage: (String) -> Unit,
        onCompleted: (PublishedExport) -> Unit,
        onFailed: (String) -> Unit,
    ) {
        startExport(
            plan,
            tempOutputFile,
            finalOutputFile,
            hardwareCompatMode,
            onProgress,
            onCompleted,
            onFailed,
        )
    }

    fun cancel()
}

enum class ExportResolutionPreset(
    val label: String,
    val detail: String,
    val width3x4: Int,
    val height3x4: Int,
    val width4x5: Int,
    val height4x5: Int,
) {
    NATIVE_1080P(
        label = "Nativa (1080p)",
        detail = "Máxima qualidade dos clipes originais",
        width3x4 = 1080,
        height3x4 = 1440,
        width4x5 = 1080,
        height4x5 = 1350,
    ),
    LIGHT_720P(
        label = "Leve (720p)",
        detail = "Mais rápida e arquivo menor",
        width3x4 = 720,
        height3x4 = 960,
        width4x5 = 720,
        height4x5 = 900,
    ),
    ULTRA_LIGHT_540P(
        label = "Ultra leve (540p)",
        detail = "Renderização rápida para testes",
        width3x4 = 528,
        height3x4 = 704,
        width4x5 = 512,
        height4x5 = 640,
    ),
}

@Immutable
data class ExportUiState(
    val isExporting: Boolean = false,
    val progress: Float = 0f,
    val statusMessage: String? = null,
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
    private val onExportActiveChanged: (Boolean) -> Unit = {},
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _state = MutableStateFlow(ExportUiState())
    val state: StateFlow<ExportUiState> = _state.asStateFlow()

    private var activeTempOutput: File? = null

    fun startExport(
        project: ProjectState,
        finalOutputFile: File,
        resolutionPreset: ExportResolutionPreset = ExportResolutionPreset.NATIVE_1080P,
        targetFpsOverride: Int? = null,
    ) {
        if (_state.value.isExporting) return

        val caps = codecDetector.detectCapabilities()
        val currentSettings = settingsRepository.settings.value

        val basePlan = runCatching {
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

        val rawPlan = applyExportPreset(
            basePlan = basePlan,
            aspectRatio = project.aspectRatio,
            resolutionPreset = resolutionPreset,
            targetFpsOverride = targetFpsOverride,
            profile = currentSettings.exportProfile,
        )
        // #27: Validate size & frame rate against actual hardware encoder; fall back to H.264/30fps.
        val requestedMime = when (rawPlan.codec) {
            com.tenshieditor.core.VideoCodec.H264 -> "video/avc"
            com.tenshieditor.core.VideoCodec.HEVC -> "video/hevc"
            com.tenshieditor.core.VideoCodec.AV1 -> "video/av01"
        }
        val plan = if (codecDetector.supportsSizeAndRate(
                requestedMime,
                rawPlan.width.toInt(),
                rawPlan.height.toInt(),
                rawPlan.fps.toDouble(),
            )
        ) {
            rawPlan
        } else if (codecDetector.supportsSizeAndRate(
                "video/avc",
                rawPlan.width.toInt(),
                rawPlan.height.toInt(),
                rawPlan.fps.toDouble(),
            )
        ) {
            rawPlan.copy(codec = com.tenshieditor.core.VideoCodec.H264)
        } else {
            rawPlan.copy(
                codec = com.tenshieditor.core.VideoCodec.H264,
                fps = rawPlan.fps.coerceAtMost(30u),
            )
        }

        val safeProjectId = project.id.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "project" }
        val tempFile = File(cacheManager.exportTempDir, "${safeProjectId}_render.mp4")
        activeTempOutput = tempFile
        onExportActiveChanged(true)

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
            serviceRunner.startExportWithStatus(
                plan = plan,
                tempOutputFile = tempFile,
                finalOutputFile = finalOutputFile,
                hardwareCompatMode = currentSettings.hardwareCompatibilityMode,
                onProgress = { progress ->
                    _state.update { it.copy(progress = progress.coerceIn(0f, 1f)) }
                },
                onStatusMessage = { msg ->
                    _state.update { it.copy(statusMessage = msg) }
                },
                onCompleted = { published ->
                    activeTempOutput = null
                    onExportActiveChanged(false)
                    _state.update {
                        it.copy(
                            isExporting = false,
                            progress = 1f,
                            statusMessage = null,
                            completedFilePath = published.displayPath,
                            completedContentUri = published.contentUri,
                            errorMessage = null,
                        )
                    }
                },
                onFailed = { error ->
                    cleanupTempFile()
                    onExportActiveChanged(false)
                    _state.update {
                        it.copy(
                            isExporting = false,
                            progress = 0f,
                            statusMessage = null,
                            completedFilePath = null,
                            completedContentUri = null,
                            errorMessage = error,
                        )
                    }
                },
            )
            return
        }

        val directRunner = exportRunner ?: run {
            onExportActiveChanged(false)
            return
        }
        directRunner.startExportWithStatus(
            plan = plan,
            outputFile = tempFile,
            hardwareCompatMode = currentSettings.hardwareCompatibilityMode,
            onProgress = { progress ->
                _state.update { it.copy(progress = progress.coerceIn(0f, 1f)) }
            },
            onStatusMessage = { msg ->
                _state.update { it.copy(statusMessage = msg) }
            },
            onCompleted = { renderedFile ->
                viewModelScope.launch {
                    val publishResult = runCatching {
                        withContext(ioDispatcher) {
                            outputPublisher.publish(renderedFile, finalOutputFile)
                        }
                    }
                    activeTempOutput = null
                    onExportActiveChanged(false)
                    publishResult
                        .onSuccess { published ->
                            _state.update {
                                it.copy(
                                    isExporting = false,
                                    progress = 1f,
                                    statusMessage = null,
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
                                    statusMessage = null,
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
                onExportActiveChanged(false)
                _state.update {
                    it.copy(
                        isExporting = false,
                        progress = 0f,
                        statusMessage = null,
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
        cleanupTempFile()
        onExportActiveChanged(false)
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

    private fun applyExportPreset(
        basePlan: ExportPlan,
        aspectRatio: AspectRatio,
        resolutionPreset: ExportResolutionPreset,
        targetFpsOverride: Int?,
        profile: ExportProfile,
    ): ExportPlan {
        val (targetW, targetH) = if (aspectRatio == AspectRatio.RATIO4X5) {
            resolutionPreset.width4x5 to resolutionPreset.height4x5
        } else {
            resolutionPreset.width3x4 to resolutionPreset.height3x4
        }
        val effectiveFps = (targetFpsOverride ?: basePlan.fps.toInt()).coerceIn(24, 60)
        if (targetW == basePlan.width.toInt() &&
            targetH == basePlan.height.toInt() &&
            effectiveFps == basePlan.fps.toInt()
        ) {
            return basePlan
        }
        val targetGeometry = coreBridge.computeBoxSplitRects(targetW, targetH)
        val gopFrames = when (profile) {
            ExportProfile.SMOOTH_EDITING -> (effectiveFps / 2).coerceAtLeast(1)
            ExportProfile.COMPACT -> effectiveFps * 2
        }
        val updatedSlots = basePlan.slots.map { slot ->
            val kind = slot.kind
            if (kind is ExportSlotKind.BoxSplit) {
                slot.copy(kind = kind.copy(geometry = targetGeometry))
            } else {
                slot
            }
        }
        return basePlan.copy(
            width = targetW.toUInt(),
            height = targetH.toUInt(),
            fps = effectiveFps.toUInt(),
            keyframeIntervalFrames = gopFrames.toUInt(),
            slots = updatedSlots,
        )
    }

    private fun cleanupTempFile() {
        val file = activeTempOutput
        activeTempOutput = null
        if (file != null && file.exists()) {
            file.delete()
        }
    }
}
