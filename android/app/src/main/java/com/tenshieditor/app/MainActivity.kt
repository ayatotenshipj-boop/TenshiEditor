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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.tenshieditor.app.core.AndroidHardwareCodecDetector
import com.tenshieditor.app.core.CacheManager
import com.tenshieditor.app.core.CoreBridge
import com.tenshieditor.app.core.UniFfiCoreBridge
import com.tenshieditor.app.core.detectDeviceTier
import com.tenshieditor.app.data.FileProjectRepository
import com.tenshieditor.app.data.SharedPrefsSettingsRepository
import com.tenshieditor.app.media.AudioPcmDecoder
import com.tenshieditor.app.media.ExportService
import com.tenshieditor.app.media.ExportUiState
import com.tenshieditor.app.media.ExportViewModel
import com.tenshieditor.app.media.MediaStoreExportOutputPublisher
import com.tenshieditor.app.media.PublishedExport
import com.tenshieditor.app.media.PublishingExportRunner
import com.tenshieditor.app.ui.editor.EditorRoute
import com.tenshieditor.app.ui.editor.EditorUiEvent
import com.tenshieditor.app.ui.editor.EditorViewModel
import com.tenshieditor.app.ui.projects.ProjectsRoute
import com.tenshieditor.app.ui.projects.ProjectsViewModel
import com.tenshieditor.app.ui.settings.SettingsRoute
import com.tenshieditor.app.ui.settings.SettingsViewModel
import com.tenshieditor.app.ui.theme.TenshiTheme
import com.tenshieditor.app.update.GitHubUpdater
import com.tenshieditor.core.ClipRef
import com.tenshieditor.core.ExportPlan
import com.tenshieditor.core.ProjectState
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

class MainActivity : ComponentActivity() {

    private val coreBridge: CoreBridge by lazy { UniFfiCoreBridge() }
    private val cacheManager by lazy { CacheManager(cacheDir) }
    private val projectRepository by lazy {
        FileProjectRepository(File(filesDir, "projects"), coreBridge)
    }
    private val settingsRepository by lazy { SharedPrefsSettingsRepository(applicationContext) }
    private val codecDetector by lazy { AndroidHardwareCodecDetector() }
    private val deviceTier by lazy { detectDeviceTier(applicationContext) }
    private val updater by lazy {
        GitHubUpdater(
            coreBridge = coreBridge,
            repoSlug = BuildConfig.GITHUB_REPO,
            currentVersion = BuildConfig.VERSION_NAME,
            updatesDir = cacheManager.updatesDir,
        )
    }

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
            TenshiTheme {
                TenshiAppHost()
            }
        }
    }

    @Composable
    private fun TenshiAppHost() {
        var routeKind by rememberSaveable { mutableStateOf(ROUTE_PROJECTS) }
        var activeEditorProjectId by rememberSaveable { mutableStateOf<String?>(null) }
        var pendingOverrideSlotId by rememberSaveable { mutableStateOf<String?>(null) }
        var pendingBoxClipAUri by rememberSaveable { mutableStateOf<String?>(null) }
        var pendingExportProjectId by rememberSaveable { mutableStateOf<String?>(null) }
        val exportState by exportViewModel.state.collectAsStateWithLifecycle()

        BackHandler(enabled = routeKind != ROUTE_PROJECTS) {
            routeKind = ROUTE_PROJECTS
        }

        val notificationPermissionLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) {
            val pendingId = pendingExportProjectId
            pendingExportProjectId = null
            if (pendingId != null) {
                lifecycleScope.launch {
                    val project = editorViewModel.state.value.project?.takeIf { it.id == pendingId }
                        ?: projectRepository.getProject(pendingId)
                    if (project != null) {
                        launchExport(project)
                    }
                }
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
                        editorViewModel.onEvent(EditorUiEvent.ReportError("Não foi possível ler o arquivo de batidas."))
                    }
                }
            }
        }

        val pickClipForOverrideLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            val slotId = pendingOverrideSlotId
            pendingOverrideSlotId = null
            if (uri != null && slotId != null) {
                takeReadPermission(uri)
                lifecycleScope.launch {
                    val clip = inspectContentUriClipOffMainThread(uri)
                    if (clip != null) {
                        editorViewModel.onEvent(EditorUiEvent.OverrideWinnerClip(slotId, clip))
                    } else {
                        editorViewModel.onEvent(EditorUiEvent.ReportError("Não foi possível ler o vídeo selecionado."))
                    }
                }
            }
        }

        val pickClipBLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            val clipAUriStr = pendingBoxClipAUri
            pendingBoxClipAUri = null
            if (uri != null && clipAUriStr != null) {
                takeReadPermission(uri)
                lifecycleScope.launch {
                    val clipA = inspectContentUriClipOffMainThread(Uri.parse(clipAUriStr))
                    val clipB = inspectContentUriClipOffMainThread(uri)
                    if (clipA != null && clipB != null) {
                        editorViewModel.onEvent(
                            EditorUiEvent.CreateBox(
                                name = "",
                                clipA = clipA,
                                clipB = clipB,
                            )
                        )
                    } else {
                        editorViewModel.onEvent(EditorUiEvent.ReportError("Falha ao ler um dos clipes da Caixa."))
                    }
                }
            }
        }

        val pickClipALauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
                takeReadPermission(uri)
                pendingBoxClipAUri = uri.toString()
                pickClipBLauncher.launch(arrayOf("video/mp4", "video/*"))
            }
        }

        val pickAudioLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
                takeReadPermission(uri)
                lifecycleScope.launch {
                    runCatching {
                        AudioPcmDecoder.decodeMonoPcm(applicationContext, uri)
                    }.onSuccess { decoded ->
                        editorViewModel.onEvent(
                            EditorUiEvent.AnalyzeAudioPcmBytes(
                                audioUri = uri.toString(),
                                isAacCompatible = decoded.isAacCompatible,
                                pcmI16Le = decoded.pcmI16Le,
                                sampleRate = decoded.sampleRate,
                                durationUs = decoded.durationUs,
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
                onInstallApk = { verifiedApk ->
                    runCatching {
                        startActivity(updater.buildInstallIntent(this@MainActivity, verifiedApk))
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
                        onBack = { routeKind = ROUTE_PROJECTS },
                        onPickAudioForSync = { pickAudioLauncher.launch(arrayOf("audio/*")) },
                        onPickBeatXmlOrAmproj = {
                            pickBeatFileLauncher.launch(arrayOf("text/xml", "application/xml", "application/zip", "*/*"))
                        },
                        onCreateNewBox = { pickClipALauncher.launch(arrayOf("video/mp4", "video/*")) },
                        onOverrideWinnerClip = { slotId ->
                            pendingOverrideSlotId = slotId
                            pickClipForOverrideLauncher.launch(arrayOf("video/mp4", "video/*"))
                        },
                        onStartExport = { project ->
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                ContextCompat.checkSelfPermission(
                                    this@MainActivity,
                                    Manifest.permission.POST_NOTIFICATIONS,
                                ) != PackageManager.PERMISSION_GRANTED
                            ) {
                                pendingExportProjectId = project.id
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                launchExport(project)
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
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

    private fun launchExport(project: ProjectState) {
        val moviesDir = getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: filesDir
        val safeName = project.name.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "TenshiBase" }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outFile = File(moviesDir, "${safeName}_${stamp}.mp4")
        exportViewModel.startExport(project, outFile)
    }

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

    /**
     * Inspects MP4 headers off the Main Thread via Rust (`shiguredo_mp4` over `/proc/self/fd/{fd}`)
     * for zero-copy exact keyframes, duration, resolution, and rotation, falling back cleanly
     * to [MediaMetadataRetriever] for non-MP4 containers.
     */
    private suspend fun inspectContentUriClipOffMainThread(uri: Uri): ClipRef? =
        withContext(Dispatchers.IO) {
            val rustMeta = runCatching {
                contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    coreBridge.inspectMp4File("/proc/self/fd/${pfd.fd}")
                }
            }.getOrNull()

            if (rustMeta != null) {
                return@withContext ClipRef(
                    id = UUID.randomUUID().toString().take(8),
                    uri = uri.toString(),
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
                    val durationMs =
                        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                            ?: 3_000L
                    val width =
                        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toUIntOrNull()
                            ?: 1080u
                    val height =
                        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toUIntOrNull()
                            ?: 1920u
                    val rotation =
                        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toUShortOrNull()
                            ?: 0u.toUShort()
                    ClipRef(
                        id = UUID.randomUUID().toString().take(8),
                        uri = uri.toString(),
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
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("${(state.progress * 100).toInt()}% concluído")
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
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        state.completedFilePath?.let { "Base salva na Galeria:\n$it" }
                            ?: state.errorMessage.orEmpty()
                    )
                    if (contentUri != null) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { onOpenExported(contentUri) }) {
                                Text("Abrir vídeo")
                            }
                            TextButton(onClick = { onShareExported(contentUri) }) {
                                Text("Compartilhar")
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
