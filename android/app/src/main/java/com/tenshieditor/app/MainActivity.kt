package com.tenshieditor.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.tenshieditor.app.core.CacheManager
import com.tenshieditor.app.core.CoreBridge
import com.tenshieditor.app.core.MediaUriValidator
import com.tenshieditor.app.media.AudioPcmDecoder
import com.tenshieditor.app.media.ExportResolutionPreset
import com.tenshieditor.app.media.ExportService
import com.tenshieditor.app.media.ExportUiState
import com.tenshieditor.app.media.ExportViewModel
import com.tenshieditor.app.media.MediaStoreExportOutputPublisher
import com.tenshieditor.app.media.PreviewProxyManager
import com.tenshieditor.app.media.PublishedExport
import com.tenshieditor.app.media.PublishingExportRunner
import com.tenshieditor.app.media.VideoAudioExtractor
import com.tenshieditor.app.ui.editor.ClipTrimSpeedScreen
import com.tenshieditor.app.ui.editor.EditorRoute
import com.tenshieditor.app.ui.editor.EditorUiEvent
import com.tenshieditor.app.ui.editor.EditorViewModel
import com.tenshieditor.app.ui.editor.MediaPickerScreen
import com.tenshieditor.app.ui.projects.ProjectsRoute
import com.tenshieditor.app.ui.projects.ProjectsViewModel
import com.tenshieditor.app.ui.settings.SettingsRoute
import com.tenshieditor.app.ui.settings.SettingsViewModel
import com.tenshieditor.app.ui.theme.TenshiAccent
import com.tenshieditor.app.ui.theme.TenshiBorder
import com.tenshieditor.app.ui.theme.TenshiMonoStyle
import com.tenshieditor.app.ui.theme.TenshiOnAccent
import com.tenshieditor.app.ui.theme.TenshiSurfaceElevated
import com.tenshieditor.app.ui.theme.TenshiTextPrimary
import com.tenshieditor.app.ui.theme.TenshiTextSecondary
import com.tenshieditor.app.ui.theme.TenshiTheme
import com.tenshieditor.app.update.GitHubUpdater
import com.tenshieditor.core.AspectRatio
import com.tenshieditor.core.BoxSide
import com.tenshieditor.core.ClipRef
import com.tenshieditor.core.CropTransform
import com.tenshieditor.core.ExportPlan
import com.tenshieditor.core.Fps
import com.tenshieditor.core.ProjectState
import com.tenshieditor.core.SlotKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private const val MAX_BEAT_IMPORT_BYTES = 16 * 1024 * 1024

private const val ROUTE_PROJECTS = "projects"
private const val ROUTE_SETTINGS = "settings"
private const val ROUTE_EDITOR = "editor"
private const val ROUTE_MEDIA_PICKER = "media_picker"
private const val ROUTE_TRIM_SPEED = "trim_speed"

private const val PICKER_NEW_BOX_A = "new_box_a"
private const val PICKER_NEW_BOX_B = "new_box_b"
private const val PICKER_REPLACE_BOX = "replace_box"
private const val PICKER_OVERRIDE_WINNER = "override_winner"
private const val PICKER_ADD_FREE_CLIP = "add_free_clip"
private const val PICKER_REPLACE_FREE_CLIP = "replace_free_clip"
private const val PICKER_EXTRACT_AUDIO = "extract_audio"

private data class ActiveTrimTarget(
    val isBoxMode: Boolean,
    val isFreeClip: Boolean = false,
    val boxId: String,
    val slotId: String,
    val side: BoxSide,
    val targetTitle: String,
    val clipName: String,
    val clipUri: String,
    val otherHalfUri: String? = null,
    val clipDurationUs: Long,
    val aspectRatio: AspectRatio,
    val fps: Int,
    val slotDurationFrames: Long,
    val initialSlipFrame: Long,
    val initialSpeed: Float,
    val initialScale: Float = 1f,
    val initialCropX: Float,
    val initialCropY: Float,
    val initialWinnerCrop: CropTransform = CropTransform(1f, 0f, 0f),
)

class MainActivity : ComponentActivity() {

    private val appContainer: AppContainer
        get() = (application as TenshiApp).container

    private val coreBridge: CoreBridge get() = appContainer.coreBridge
    private val cacheManager: CacheManager get() = appContainer.cacheManager
    private val projectRepository get() = appContainer.projectRepository
    private val settingsRepository get() = appContainer.settingsRepository
    private val previewProxyManager: PreviewProxyManager get() = appContainer.previewProxyManager
    private val codecDetector get() = appContainer.codecDetector
    private val deviceTier get() = appContainer.deviceTier
    private val updater: GitHubUpdater get() = appContainer.updater

    private val viewModelFactory by lazy {
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = when (modelClass) {
                ProjectsViewModel::class.java -> ProjectsViewModel(
                    projectRepository = projectRepository,
                    settingsRepository = settingsRepository,
                    codecDetector = codecDetector,
                ) as T

                SettingsViewModel::class.java -> SettingsViewModel(
                    settingsRepository = settingsRepository,
                    cacheManager = cacheManager,
                    codecDetector = codecDetector,
                    updater = updater,
                    appVersion = BuildConfig.VERSION_NAME,
                    onCacheCleared = { previewProxyManager.invalidateCacheIndex() },
                ) as T

                EditorViewModel::class.java -> EditorViewModel(
                    projectRepository = projectRepository,
                    settingsRepository = settingsRepository,
                    coreBridge = coreBridge,
                    waveformBucketCount = deviceTier.waveformBuckets,
                ) as T

                ExportViewModel::class.java -> {
                    val publisher = MediaStoreExportOutputPublisher(applicationContext)
                    val serviceRunner = object : PublishingExportRunner {
                        override fun startExport(
                            plan: ExportPlan,
                            tempOutputFile: File,
                            finalOutputFile: File,
                            hardwareCompatMode: Boolean,
                            onProgress: (Float) -> Unit,
                            onCompleted: (PublishedExport) -> Unit,
                            onFailed: (String) -> Unit,
                        ) {
                            ExportService.start(
                                applicationContext,
                                ExportService.PendingExportRequest(
                                    plan = plan,
                                    tempOutputFile = tempOutputFile,
                                    finalOutputFile = finalOutputFile,
                                    outputPublisher = publisher,
                                    hardwareCompatMode = hardwareCompatMode,
                                    onProgress = onProgress,
                                    onCompleted = onCompleted,
                                    onFailed = onFailed,
                                ),
                            )
                        }

                        override fun cancel() {
                            ExportService.cancel(applicationContext)
                        }
                    }
                    ExportViewModel(
                        coreBridge = coreBridge,
                        codecDetector = codecDetector,
                        settingsRepository = settingsRepository,
                        cacheManager = cacheManager,
                        publishingRunner = serviceRunner,
                        onExportActiveChanged = { active ->
                            if (active) {
                                previewProxyManager.pauseForExport()
                            } else {
                                previewProxyManager.resumeAfterExport()
                            }
                        },
                    ) as T
                }

                else -> throw IllegalArgumentException("Unknown ViewModel: ${modelClass.name}")
            }
        }
    }

    private val projectsViewModel: ProjectsViewModel by lazy {
        ViewModelProvider(this, viewModelFactory)[ProjectsViewModel::class.java]
    }
    private val settingsViewModel: SettingsViewModel by lazy {
        ViewModelProvider(this, viewModelFactory)[SettingsViewModel::class.java]
    }
    private val editorViewModel: EditorViewModel by lazy {
        ViewModelProvider(this, viewModelFactory)[EditorViewModel::class.java]
    }
    private val exportViewModel: ExportViewModel by lazy {
        ViewModelProvider(this, viewModelFactory)[ExportViewModel::class.java]
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        setContent {
            val appSettings by settingsRepository.settings.collectAsStateWithLifecycle()
            TenshiTheme(animationPreference = appSettings.animationPreference) {
                TenshiAppHost()
            }
        }
    }

    @Composable
    private fun TenshiAppHost() {
        var routeKind by rememberSaveable { mutableStateOf(ROUTE_PROJECTS) }
        var activeEditorProjectId by rememberSaveable { mutableStateOf<String?>(null) }
        var pickerMode by rememberSaveable { mutableStateOf(PICKER_NEW_BOX_A) }
        var pickerBoxId by rememberSaveable { mutableStateOf<String?>(null) }
        var pickerSideName by rememberSaveable { mutableStateOf(BoxSide.A.name) }
        var pickerSlotId by rememberSaveable { mutableStateOf<String?>(null) }
        var pendingBoxClipAUri by rememberSaveable { mutableStateOf<String?>(null) }
        var pendingBoxClipAName by rememberSaveable { mutableStateOf<String?>(null) }
        var pendingExportProjectId by rememberSaveable { mutableStateOf<String?>(null) }
        var pendingExportPresetName by rememberSaveable { mutableStateOf(ExportResolutionPreset.NATIVE_1080P.name) }
        var pendingExportFpsOverride by rememberSaveable { mutableStateOf<Int?>(null) }
        var exportDialogProject by remember { mutableStateOf<ProjectState?>(null) }
        var trimIsBoxMode by rememberSaveable { mutableStateOf(false) }
        var trimIsFreeClip by rememberSaveable { mutableStateOf(false) }
        var trimBoxId by rememberSaveable { mutableStateOf("") }
        var trimSlotId by rememberSaveable { mutableStateOf("") }
        var trimSideName by rememberSaveable { mutableStateOf(BoxSide.A.name) }
        var activeTrimTarget by remember { mutableStateOf<ActiveTrimTarget?>(null) }
        var audioExtractProgress by remember { mutableStateOf<Float?>(null) }

        val exportState by exportViewModel.state.collectAsStateWithLifecycle()
        val appSettings by settingsRepository.settings.collectAsStateWithLifecycle()

        BackHandler(enabled = routeKind != ROUTE_PROJECTS) {
            routeKind = when (routeKind) {
                ROUTE_MEDIA_PICKER, ROUTE_TRIM_SPEED -> ROUTE_EDITOR
                else -> ROUTE_PROJECTS
            }
        }

        fun buildTrimTarget(
            isBoxMode: Boolean,
            boxId: String,
            slotId: String,
            side: BoxSide,
        ): ActiveTrimTarget? {
            val ed = editorViewModel.state.value
            val proj = ed.project ?: return null
            if (isBoxMode) {
                val box = proj.boxes.firstOrNull { it.id == boxId } ?: return null
                val clip = if (side == BoxSide.A) box.clipA else box.clipB
                val otherClip = if (side == BoxSide.A) box.clipB else box.clipA
                val slotFrames = (proj.slots.firstOrNull { it.id == slotId }?.let { it.endFrame - it.startFrame }
                    ?: ed.selectedSlot?.let { it.endFrame - it.startFrame }
                    ?: ed.fpsInt.toLong()).coerceAtLeast(1L)
                return ActiveTrimTarget(
                    isBoxMode = true,
                    boxId = box.id,
                    slotId = slotId.ifBlank { ed.selectedSlot?.id.orEmpty() },
                    side = side,
                    targetTitle = "${box.name} • Clip ${side.name} (${if (side == BoxSide.A) "Cima" else "Baixo"})",
                    clipName = clip.displayName.ifBlank { "Clip ${side.name}" },
                    clipUri = clip.uri,
                    otherHalfUri = otherClip.uri,
                    clipDurationUs = clip.durationUs,
                    aspectRatio = proj.aspectRatio,
                    fps = ed.fpsInt,
                    slotDurationFrames = slotFrames,
                    initialSlipFrame = if (side == BoxSide.A) box.clipASlipFrame else box.clipBSlipFrame,
                    initialSpeed = if (side == BoxSide.A) box.clipASpeed else box.clipBSpeed,
                    initialScale = if (side == BoxSide.A) box.clipAScale else box.clipBScale,
                    initialCropX = if (side == BoxSide.A) box.clipACropX else box.clipBCropX,
                    initialCropY = if (side == BoxSide.A) box.clipACropY else box.clipBCropY,
                )
            }
            val slot = proj.slots.firstOrNull { it.id == slotId } ?: ed.selectedSlot ?: return null
            val slotIdx = proj.slots.indexOfFirst { it.id == slot.id }.coerceAtLeast(0)
            return when (val kind = slot.kind) {
                is SlotKind.BoxSplit -> buildTrimTarget(isBoxMode = true, boxId = kind.boxId, slotId = slot.id, side = BoxSide.A)
                is SlotKind.Winner -> {
                    val clip = kind.overrideClip ?: proj.boxes
                        .firstOrNull { it.id == kind.inheritedFromBoxId }
                        ?.let { if (kind.side == BoxSide.A) it.clipA else it.clipB }
                        ?: return null
                    ActiveTrimTarget(
                        isBoxMode = false,
                        boxId = kind.inheritedFromBoxId,
                        slotId = slot.id,
                        side = kind.side,
                        targetTitle = "Ponto #${slotIdx + 1} • Vencedor ${kind.side.name}",
                        clipName = clip.displayName.ifBlank { "Vencedor ${kind.side.name}" },
                        clipUri = clip.uri,
                        clipDurationUs = clip.durationUs,
                        aspectRatio = proj.aspectRatio,
                        fps = ed.fpsInt,
                        slotDurationFrames = (slot.endFrame - slot.startFrame).coerceAtLeast(1L),
                        initialSlipFrame = kind.slipFrame,
                        initialSpeed = kind.speed,
                        initialCropX = 0f,
                        initialCropY = 0f,
                        initialWinnerCrop = kind.crop,
                    )
                }
                is SlotKind.Clip -> ActiveTrimTarget(
                    isBoxMode = false,
                    isFreeClip = true,
                    boxId = "",
                    slotId = slot.id,
                    side = BoxSide.A,
                    targetTitle = "Clipe #${slotIdx + 1}",
                    clipName = kind.clip.displayName.ifBlank { "Clipe" },
                    clipUri = kind.clip.uri,
                    clipDurationUs = kind.clip.durationUs,
                    aspectRatio = proj.aspectRatio,
                    fps = ed.fpsInt,
                    slotDurationFrames = (slot.endFrame - slot.startFrame).coerceAtLeast(1L),
                    initialSlipFrame = kind.slipFrame,
                    initialSpeed = kind.speed,
                    initialCropX = 0f,
                    initialCropY = 0f,
                    initialWinnerCrop = kind.crop,
                )
            }
        }

        fun openBoxClipTrim(boxId: String, side: BoxSide) {
            val slotId = editorViewModel.state.value.selectedSlot?.id.orEmpty()
            val built = buildTrimTarget(isBoxMode = true, boxId = boxId, slotId = slotId, side = side) ?: return
            trimIsBoxMode = true
            trimIsFreeClip = false
            trimBoxId = built.boxId
            trimSlotId = built.slotId
            trimSideName = side.name
            activeTrimTarget = built
            editorViewModel.onEvent(EditorUiEvent.DismissSheet)
            routeKind = ROUTE_TRIM_SPEED
        }

        fun openSelectedSlotTrim() {
            val slot = editorViewModel.state.value.selectedSlot ?: return
            val built = buildTrimTarget(isBoxMode = false, boxId = "", slotId = slot.id, side = BoxSide.A) ?: return
            trimIsBoxMode = built.isBoxMode
            trimIsFreeClip = built.isFreeClip
            trimBoxId = built.boxId
            trimSlotId = built.slotId
            trimSideName = built.side.name
            activeTrimTarget = built
            editorViewModel.onEvent(EditorUiEvent.DismissSheet)
            routeKind = ROUTE_TRIM_SPEED
        }

        fun loadAndAnalyzeAudioUri(uri: Uri, audioName: String?) {
            if (!isAllowedMediaUri(uri)) {
                editorViewModel.onEvent(EditorUiEvent.ReportError("URI de áudio não permitida."))
                return
            }
            lifecycleScope.launch {
                val resolvedName = audioName ?: resolveDisplayNameOffMainThread(uri)
                    ?.substringBeforeLast('.')
                    ?.ifBlank { null }
                runCatching {
                    AudioPcmDecoder.decodeMonoPcm(
                        context = applicationContext,
                        uri = uri,
                        waveformBucketCount = deviceTier.waveformBuckets,
                    )
                }.onSuccess { decoded ->
                    editorViewModel.onEvent(
                        EditorUiEvent.AnalyzeAudioPcmBytes(
                            audioUri = uri.toString(),
                            isAacCompatible = decoded.isAacCompatible,
                            pcmI16Le = decoded.pcmI16Le,
                            sampleRate = decoded.sampleRate,
                            durationUs = decoded.durationUs,
                            displayName = resolvedName,
                            startOffsetUs = decoded.firstPtsUs,
                            precomputedWaveformPeaks = decoded.waveformPeaks,
                        )
                    )
                }.onFailure { err ->
                    val durationUs = readMediaDurationUsOffMainThread(uri)
                    editorViewModel.onEvent(
                        EditorUiEvent.AnalyzeAudioPcmBytes(
                            audioUri = uri.toString(),
                            isAacCompatible = false,
                            pcmI16Le = ByteArray(0),
                            sampleRate = 22_050,
                            durationUs = durationUs,
                            displayName = resolvedName,
                        )
                    )
                    editorViewModel.onEvent(
                        EditorUiEvent.ReportError(
                            "Áudio carregado sem análise automática: ${err.message ?: "formato não suportado"}"
                        )
                    )
                }
            }
        }

        fun handlePickedVideo(uri: Uri, explicitName: String?) {
            if (!isAllowedMediaUri(uri)) {
                editorViewModel.onEvent(EditorUiEvent.ReportError("URI de vídeo inválida."))
                return
            }
            takeReadPermission(uri)
            when (pickerMode) {
                PICKER_NEW_BOX_A -> {
                    pendingBoxClipAUri = uri.toString()
                    pendingBoxClipAName = explicitName
                    pickerMode = PICKER_NEW_BOX_B
                }

                PICKER_NEW_BOX_B -> {
                    val clipAUriStr = pendingBoxClipAUri
                    val clipAName = pendingBoxClipAName
                    pendingBoxClipAUri = null
                    pendingBoxClipAName = null
                    routeKind = ROUTE_EDITOR
                    if (clipAUriStr != null) {
                        lifecycleScope.launch {
                            val clipA = inspectContentUriClipOffMainThread(Uri.parse(clipAUriStr), clipAName)
                            val clipB = inspectContentUriClipOffMainThread(uri, explicitName)
                            if (clipA != null && clipB != null) {
                                editorViewModel.onEvent(
                                    EditorUiEvent.CreateBox(name = "", clipA = clipA, clipB = clipB)
                                )
                            } else {
                                editorViewModel.onEvent(
                                    EditorUiEvent.ReportError("Falha ao ler um dos clipes da Caixa.")
                                )
                            }
                        }
                    }
                }

                PICKER_REPLACE_BOX -> {
                    val boxId = pickerBoxId
                    val side = runCatching { BoxSide.valueOf(pickerSideName) }.getOrDefault(BoxSide.A)
                    routeKind = ROUTE_EDITOR
                    if (boxId != null) {
                        lifecycleScope.launch {
                            val clip = inspectContentUriClipOffMainThread(uri, explicitName)
                            if (clip != null) {
                                editorViewModel.onEvent(EditorUiEvent.ReplaceBoxClip(boxId, side, clip))
                                openBoxClipTrim(boxId, side)
                            } else {
                                editorViewModel.onEvent(
                                    EditorUiEvent.ReportError("Não foi possível ler o vídeo selecionado.")
                                )
                            }
                        }
                    }
                }

                PICKER_OVERRIDE_WINNER -> {
                    val slotId = pickerSlotId
                    routeKind = ROUTE_EDITOR
                    if (slotId != null) {
                        lifecycleScope.launch {
                            val clip = inspectContentUriClipOffMainThread(uri, explicitName)
                            if (clip != null) {
                                editorViewModel.onEvent(EditorUiEvent.OverrideWinnerClip(slotId, clip))
                                openSelectedSlotTrim()
                            } else {
                                editorViewModel.onEvent(
                                    EditorUiEvent.ReportError("Não foi possível ler o vídeo selecionado.")
                                )
                            }
                        }
                    }
                }

                PICKER_ADD_FREE_CLIP -> {
                    routeKind = ROUTE_EDITOR
                    lifecycleScope.launch {
                        val clip = inspectContentUriClipOffMainThread(uri, explicitName)
                        if (clip != null) {
                            editorViewModel.onEvent(EditorUiEvent.AddFreeClip(clip))
                        } else {
                            editorViewModel.onEvent(
                                EditorUiEvent.ReportError("Não foi possível ler o vídeo selecionado.")
                            )
                        }
                    }
                }

                PICKER_REPLACE_FREE_CLIP -> {
                    val slotId = pickerSlotId
                    routeKind = ROUTE_EDITOR
                    if (slotId != null) {
                        lifecycleScope.launch {
                            val clip = inspectContentUriClipOffMainThread(uri, explicitName)
                            if (clip != null) {
                                editorViewModel.onEvent(EditorUiEvent.ReplaceFreeClip(slotId, clip))
                            } else {
                                editorViewModel.onEvent(
                                    EditorUiEvent.ReportError("Não foi possível ler o vídeo selecionado.")
                                )
                            }
                        }
                    }
                }

                PICKER_EXTRACT_AUDIO -> {
                    val projectId = activeEditorProjectId ?: editorViewModel.state.value.project?.id
                    routeKind = ROUTE_EDITOR
                    if (projectId == null) return
                    lifecycleScope.launch {
                        val videoName = (explicitName ?: resolveDisplayNameOffMainThread(uri))
                            ?.substringBeforeLast('.')
                            ?.ifBlank { null }
                        val validationError = VideoAudioExtractor.prevalidateVideoAudio(applicationContext, uri)
                        if (validationError != null) {
                            editorViewModel.onEvent(EditorUiEvent.ReportError(validationError))
                            return@launch
                        }
                        audioExtractProgress = 0f
                        appContainer.videoAudioExtractor.extractAudioFromVideo(
                            projectId = projectId,
                            sourceVideoUri = uri,
                            onProgress = { p -> audioExtractProgress = p },
                            onCompleted = { extracted ->
                                audioExtractProgress = null
                                loadAndAnalyzeAudioUri(
                                    uri = Uri.parse(extracted.fileUri),
                                    audioName = videoName?.let { "$it (áudio)" } ?: "Áudio extraído",
                                )
                            },
                            onFailed = { reason ->
                                audioExtractProgress = null
                                editorViewModel.onEvent(EditorUiEvent.ReportError(reason))
                            },
                        )
                    }
                }
            }
        }

        val notificationPermissionLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) {
            val pendingId = pendingExportProjectId
            val preset = runCatching {
                ExportResolutionPreset.valueOf(pendingExportPresetName)
            }.getOrDefault(ExportResolutionPreset.NATIVE_1080P)
            val fpsOverride = pendingExportFpsOverride
            pendingExportProjectId = null
            if (pendingId != null) {
                lifecycleScope.launch {
                    val project = editorViewModel.state.value.project?.takeIf { it.id == pendingId }
                        ?: projectRepository.getProject(pendingId)
                    if (project != null) {
                        launchExport(project, preset, fpsOverride)
                    }
                }
            }
        }

        val systemGalleryVideoLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
                handlePickedVideo(uri, explicitName = null)
            }
        }

        val pickBeatFileLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
                takeReadPermission(uri)
                lifecycleScope.launch {
                    val bytes = readBoundedBytesOffMainThread(uri, MAX_BEAT_IMPORT_BYTES + 1)
                    if (bytes != null) {
                        val fileName = resolveDisplayNameOffMainThread(uri) ?: "beats.xml"
                        editorViewModel.onEvent(EditorUiEvent.ImportBeatBytes(fileName, bytes))
                    } else {
                        editorViewModel.onEvent(
                            EditorUiEvent.ReportError("Não foi possível ler o arquivo de batidas.")
                        )
                    }
                }
            }
        }

        val pickAudioLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
                takeReadPermission(uri)
                loadAndAnalyzeAudioUri(uri, audioName = null)
            }
        }

        when (routeKind) {
            ROUTE_PROJECTS -> ProjectsRoute(
                viewModel = projectsViewModel,
                onNavigateToEditor = { id ->
                    activeEditorProjectId = id
                    routeKind = ROUTE_EDITOR
                },
                onNavigateToSettings = { routeKind = ROUTE_SETTINGS },
                modifier = Modifier.fillMaxSize(),
            )

            ROUTE_SETTINGS -> SettingsRoute(
                viewModel = settingsViewModel,
                onBack = { routeKind = ROUTE_PROJECTS },
                onOpenReleaseUrl = { url ->
                    runCatching {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )

            ROUTE_EDITOR -> {
                val pid = activeEditorProjectId
                if (pid == null) {
                    LaunchedEffect(Unit) {
                        routeKind = ROUTE_PROJECTS
                    }
                } else {
                    EditorRoute(
                        projectId = pid,
                        viewModel = editorViewModel,
                        proxyManager = previewProxyManager,
                        previewQuality = appSettings.previewQuality,
                        onBack = { routeKind = ROUTE_PROJECTS },
                        onPickAudioForSync = { pickAudioLauncher.launch(arrayOf("audio/*")) },
                        onExtractAudioFromVideo = {
                            editorViewModel.onEvent(EditorUiEvent.DismissSheet)
                            pickerMode = PICKER_EXTRACT_AUDIO
                            routeKind = ROUTE_MEDIA_PICKER
                        },
                        onPickBeatXmlOrAmproj = {
                            pickBeatFileLauncher.launch(
                                arrayOf("text/xml", "application/xml", "application/zip", "*/*")
                            )
                        },
                        onCreateNewBox = {
                            editorViewModel.onEvent(EditorUiEvent.DismissSheet)
                            pickerMode = PICKER_NEW_BOX_A
                            pickerBoxId = null
                            pickerSlotId = null
                            pendingBoxClipAUri = null
                            routeKind = ROUTE_MEDIA_PICKER
                        },
                        onReplaceBoxClip = { boxId, side ->
                            editorViewModel.onEvent(EditorUiEvent.DismissSheet)
                            pickerMode = PICKER_REPLACE_BOX
                            pickerBoxId = boxId
                            pickerSideName = side.name
                            routeKind = ROUTE_MEDIA_PICKER
                        },
                        onAdjustBoxClip = { boxId, side ->
                            openBoxClipTrim(boxId, side)
                        },
                        onAdjustSelectedSlot = {
                            openSelectedSlotTrim()
                        },
                        onOverrideWinnerClip = { slotId ->
                            editorViewModel.onEvent(EditorUiEvent.DismissSheet)
                            pickerMode = PICKER_OVERRIDE_WINNER
                            pickerSlotId = slotId
                            routeKind = ROUTE_MEDIA_PICKER
                        },
                        onAddFreeClip = {
                            editorViewModel.onEvent(EditorUiEvent.DismissSheet)
                            pickerMode = PICKER_ADD_FREE_CLIP
                            pickerSlotId = null
                            routeKind = ROUTE_MEDIA_PICKER
                        },
                        onReplaceFreeClip = { slotId ->
                            editorViewModel.onEvent(EditorUiEvent.DismissSheet)
                            pickerMode = PICKER_REPLACE_FREE_CLIP
                            pickerSlotId = slotId
                            routeKind = ROUTE_MEDIA_PICKER
                        },
                        onStartExport = { project ->
                            exportDialogProject = project
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            ROUTE_MEDIA_PICKER -> {
                val editorState by editorViewModel.state.collectAsStateWithLifecycle()
                val hint = when (pickerMode) {
                    PICKER_NEW_BOX_A -> "Clip A (Cima)"
                    PICKER_NEW_BOX_B -> "Clip B (Baixo)"
                    PICKER_REPLACE_BOX -> {
                        if (pickerSideName == BoxSide.A.name) "Trocar Clip A" else "Trocar Clip B"
                    }
                    PICKER_ADD_FREE_CLIP -> "Adicionar Vídeo Livre"
                    PICKER_REPLACE_FREE_CLIP -> "Substituir Clipe"
                    PICKER_EXTRACT_AUDIO -> "Extrair Áudio de Vídeo"
                    else -> "Trocar Vencedor"
                }
                MediaPickerScreen(
                    targetHint = hint,
                    importedClips = editorState.importedClips,
                    onBack = { routeKind = ROUTE_EDITOR },
                    onImportFromSystemGallery = {
                        systemGalleryVideoLauncher.launch(arrayOf("video/mp4", "video/*"))
                    },
                    onVideoSelected = { uriStr, name ->
                        handlePickedVideo(Uri.parse(uriStr), explicitName = name)
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }

            ROUTE_TRIM_SPEED -> {
                val editorState by editorViewModel.state.collectAsStateWithLifecycle()
                LaunchedEffect(routeKind, activeEditorProjectId, editorState.project?.id) {
                    val pid = activeEditorProjectId
                    if (pid != null && editorState.project?.id != pid) {
                        editorViewModel.onEvent(EditorUiEvent.LoadProject(pid))
                    } else if (activeTrimTarget == null && editorState.project != null) {
                        val side = runCatching { BoxSide.valueOf(trimSideName) }.getOrDefault(BoxSide.A)
                        val rehydrated = buildTrimTarget(trimIsBoxMode, trimBoxId, trimSlotId, side)
                        if (rehydrated != null) {
                            activeTrimTarget = rehydrated
                        } else {
                            routeKind = ROUTE_EDITOR
                        }
                    }
                }
                val target = activeTrimTarget
                if (target != null) {
                    ClipTrimSpeedScreen(
                        targetTitle = target.targetTitle,
                        clipName = target.clipName,
                        clipUri = target.clipUri,
                        previewUri = previewProxyManager.resolveUri(target.clipUri),
                        otherHalfUri = target.otherHalfUri,
                        clipDurationUs = target.clipDurationUs,
                        aspectRatio = target.aspectRatio,
                        fps = target.fps,
                        slotDurationFrames = target.slotDurationFrames,
                        isBoxMode = target.isBoxMode,
                        boxSide = target.side,
                        initialSlipFrame = target.initialSlipFrame,
                        initialSpeed = target.initialSpeed,
                        initialScale = target.initialScale,
                        initialCropX = target.initialCropX,
                        initialCropY = target.initialCropY,
                        initialWinnerCrop = target.initialWinnerCrop,
                        onSwitchBoxSide = if (target.isBoxMode) {
                            { nextSide, curSlip, curSpeed, curCropX, curCropY, curScale ->
                                editorViewModel.onEvent(
                                    EditorUiEvent.UpdateBoxClipTrimSpeed(
                                        boxId = target.boxId,
                                        side = target.side,
                                        slipFrame = curSlip,
                                        speed = curSpeed,
                                        cropX = curCropX,
                                        cropY = curCropY,
                                        scale = curScale,
                                    )
                                )
                                openBoxClipTrim(target.boxId, nextSide)
                            }
                        } else {
                            null
                        },
                        onBack = {
                            activeTrimTarget = null
                            routeKind = ROUTE_EDITOR
                        },
                        onApply = { slipFrame, speed, cropX, cropY, scale ->
                            if (target.isBoxMode) {
                                editorViewModel.onEvent(
                                    EditorUiEvent.UpdateBoxClipTrimSpeed(
                                        boxId = target.boxId,
                                        side = target.side,
                                        slipFrame = slipFrame,
                                        speed = speed,
                                        cropX = cropX,
                                        cropY = cropY,
                                        scale = scale,
                                    )
                                )
                            } else if (target.isFreeClip) {
                                editorViewModel.onEvent(
                                    EditorUiEvent.UpdateClipTrimSpeed(
                                        slotId = target.slotId,
                                        slipFrame = slipFrame,
                                        speed = speed,
                                    )
                                )
                            } else {
                                editorViewModel.onEvent(
                                    EditorUiEvent.UpdateWinnerTrimSpeed(
                                        slotId = target.slotId,
                                        slipFrame = slipFrame,
                                        speed = speed,
                                    )
                                )
                            }
                            activeTrimTarget = null
                            routeKind = ROUTE_EDITOR
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }

        audioExtractProgress?.let { progress ->
            AlertDialog(
                onDismissRequest = {},
                title = { Text("Extraindo áudio do vídeo...") },
                text = {
                    Column {
                        LinearProgressIndicator(
                            progress = { progress },
                            color = TenshiAccent,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("${(progress * 100).toInt()}% concluído", style = TenshiMonoStyle)
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            appContainer.videoAudioExtractor.cancel()
                            audioExtractProgress = null
                        },
                    ) {
                        Text("Cancelar")
                    }
                },
            )
        }

        exportDialogProject?.let { proj ->
            ExportOptionsDialog(
                project = proj,
                onDismiss = { exportDialogProject = null },
                onConfirmExport = { preset, fpsOverride ->
                    exportDialogProject = null
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.POST_NOTIFICATIONS,
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        pendingExportProjectId = proj.id
                        pendingExportPresetName = preset.name
                        pendingExportFpsOverride = fpsOverride
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        launchExport(proj, preset, fpsOverride)
                    }
                },
            )
        }

        ExportStatusDialog(
            state = exportState,
            onCancel = exportViewModel::cancelExport,
            onDismiss = exportViewModel::clearStatus,
            onOpenExported = { uriString ->
                runCatching {
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(Uri.parse(uriString), "video/mp4")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(intent)
                }
            },
            onShareExported = { uriString ->
                runCatching {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "video/mp4"
                        putExtra(Intent.EXTRA_STREAM, Uri.parse(uriString))
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(intent, "Compartilhar base MP4"))
                }
            },
        )
    }

    private fun launchExport(
        project: ProjectState,
        resolutionPreset: ExportResolutionPreset = ExportResolutionPreset.NATIVE_1080P,
        targetFpsOverride: Int? = null,
    ) {
        val moviesDir = getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: filesDir
        val safeName = project.name.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "TenshiBase" }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outFile = File(moviesDir, "${safeName}_${stamp}.mp4")
        exportViewModel.startExport(
            project = project,
            finalOutputFile = outFile,
            resolutionPreset = resolutionPreset,
            targetFpsOverride = targetFpsOverride,
        )
    }

    private fun isAllowedMediaUri(uri: Uri): Boolean =
        MediaUriValidator.isAllowedUri(
            uriString = uri.toString(),
            allowedRootDirs = listOf(cacheDir, appContainer.projectsRootDir),
        )

    private fun takeReadPermission(uri: Uri) {
        runCatching {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private suspend fun resolveDisplayNameOffMainThread(uri: Uri): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx) else null
                    } else {
                        null
                    }
                }
            }.getOrNull() ?: uri.lastPathSegment
        }

    private suspend fun readBoundedBytesOffMainThread(uri: Uri, maxBytes: Int): ByteArray? =
        withContext(Dispatchers.IO) {
            runCatching {
                contentResolver.openInputStream(uri)?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        val allowed = (maxBytes - total).coerceAtLeast(0)
                        if (allowed == 0) break
                        val toWrite = minOf(read, allowed)
                        out.write(buf, 0, toWrite)
                        total += toWrite
                    }
                    out.toByteArray()
                }
            }.getOrNull()
        }

    private suspend fun inspectContentUriClipOffMainThread(
        uri: Uri,
        explicitName: String? = null,
    ): ClipRef? = withContext(Dispatchers.IO) {
        if (!isAllowedMediaUri(uri)) return@withContext null
        val resolvedName = (explicitName ?: resolveDisplayNameOffMainThread(uri))
            ?.substringBeforeLast('.')
            ?.ifBlank { explicitName }
            ?: "Clipe"

        val rustMeta = runCatching {
            contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                coreBridge.inspectMp4File("/proc/self/fd/${pfd.fd}")
            }
        }.getOrNull()

        if (rustMeta != null && rustMeta.durationUs > 0L && rustMeta.width > 0u && rustMeta.height > 0u) {
            return@withContext ClipRef(
                id = UUID.randomUUID().toString().take(8),
                uri = uri.toString(),
                displayName = resolvedName,
                durationUs = rustMeta.durationUs,
                width = rustMeta.width,
                height = rustMeta.height,
                rotationDeg = rustMeta.rotationDeg,
                keyframesUs = rustMeta.keyframesUs.ifEmpty { listOf(0L) },
            )
        }

        runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(this@MainActivity, uri)
                val hasVideo = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
                if (!hasVideo.equals("yes", ignoreCase = true)) {
                    return@runCatching null
                }
                val durationMs =
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                        ?: return@runCatching null
                val width =
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toUIntOrNull()
                        ?: return@runCatching null
                val height =
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toUIntOrNull()
                        ?: return@runCatching null
                if (durationMs <= 0L || width == 0u || height == 0u) {
                    return@runCatching null
                }
                val rotation =
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toUShortOrNull()
                        ?: 0u.toUShort()
                ClipRef(
                    id = UUID.randomUUID().toString().take(8),
                    uri = uri.toString(),
                    displayName = resolvedName,
                    durationUs = durationMs * 1_000L,
                    width = width,
                    height = height,
                    rotationDeg = rotation,
                    keyframesUs = listOf(0L),
                )
            } finally {
                retriever.release()
            }
        }.getOrNull()
    }

    private suspend fun readMediaDurationUsOffMainThread(uri: Uri): Long =
        withContext(Dispatchers.IO) {
            runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(this@MainActivity, uri)
                    val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull() ?: 10_000L
                    ms * 1_000L
                } finally {
                    retriever.release()
                }
            }.getOrDefault(10_000_000L)
        }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExportOptionsDialog(
    project: ProjectState,
    onDismiss: () -> Unit,
    onConfirmExport: (ExportResolutionPreset, Int) -> Unit,
) {
    var selectedPreset by remember(project.id) { mutableStateOf(ExportResolutionPreset.NATIVE_1080P) }
    var selectedFps by remember(project.id) {
        mutableStateOf(if (project.fps == Fps.FPS30) 30 else 60)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Exportar vídeo") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "A exportação usa sempre os clipes originais em qualidade real.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TenshiTextSecondary,
                )

                ExportResolutionPreset.entries.forEach { preset ->
                    val selected = selectedPreset == preset
                    val dims = if (project.aspectRatio == AspectRatio.RATIO4X5) {
                        "${preset.width4x5}×${preset.height4x5}"
                    } else {
                        "${preset.width3x4}×${preset.height3x4}"
                    }
                    Surface(
                        color = if (selected) TenshiAccent.copy(alpha = 0.14f) else TenshiSurfaceElevated,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                width = 1.dp,
                                color = if (selected) TenshiAccent else TenshiBorder,
                                shape = RoundedCornerShape(10.dp),
                            )
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { selectedPreset = preset },
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = preset.label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (selected) TenshiAccent else TenshiTextPrimary,
                                )
                                Text(
                                    text = dims,
                                    style = TenshiMonoStyle,
                                    color = TenshiTextSecondary,
                                )
                            }
                            Text(
                                text = preset.detail,
                                style = MaterialTheme.typography.labelSmall,
                                color = TenshiTextSecondary,
                            )
                        }
                    }
                }

                Text(
                    text = "Taxa de quadros",
                    style = MaterialTheme.typography.labelMedium,
                    color = TenshiTextSecondary,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = selectedFps == 60,
                        onClick = { selectedFps = 60 },
                        label = { Text("60 FPS") },
                    )
                    FilterChip(
                        selected = selectedFps == 30,
                        onClick = { selectedFps = 30 },
                        label = { Text("30 FPS (leve)") },
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar")
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirmExport(selectedPreset, selectedFps) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = TenshiAccent,
                    contentColor = TenshiOnAccent,
                ),
            ) {
                Text("Exportar")
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExportStatusDialog(
    state: ExportUiState,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    onOpenExported: (String) -> Unit,
    onShareExported: (String) -> Unit,
) {
    if (state.isExporting) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Exportando base MP4...") },
            text = {
                Column {
                    LinearProgressIndicator(
                        progress = { state.progress },
                        color = TenshiAccent,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("${(state.progress * 100).toInt()}% concluído", style = TenshiMonoStyle)
                }
            },
            confirmButton = {
                TextButton(onClick = onCancel) {
                    Text("Cancelar")
                }
            },
        )
    } else if (state.completedFilePath != null || state.errorMessage != null) {
        val contentUri = state.completedContentUri
        AlertDialog(
            onDismissRequest = onDismiss,
            title = {
                Text(if (state.completedFilePath != null) "Exportação concluída" else "Falha na exportação")
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        state.completedFilePath?.let { "Base salva na Galeria:\n$it" }
                            ?: state.errorMessage.orEmpty()
                    )
                    if (contentUri != null) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { onOpenExported(contentUri) }) {
                                Text("Abrir vídeo", color = TenshiAccent)
                            }
                            TextButton(onClick = { onShareExported(contentUri) }) {
                                Text("Compartilhar", color = TenshiAccent)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDismiss) {
                    Text("OK")
                }
            },
        )
    }
}
