package com.tenshieditor.app

import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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
import com.tenshieditor.app.media.VideoExportRunner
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

private const val MAX_BEAT_IMPORT_BYTES = 16 * 1024 * 1024

private sealed interface AppRoute {
    data object Projects : AppRoute
    data object Settings : AppRoute
    data class Editor(val projectId: String) : AppRoute
}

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
                    val serviceRunner = object : VideoExportRunner {
                        override fun startExport(
                            plan: ExportPlan,
                            outputFile: File,
                            hardwareCompatMode: Boolean,
                            onProgress: (Float) -> Unit,
                            onCompleted: (File) -> Unit,
                            onFailed: (String) -> Unit,
                        ) {
                            ExportService.start(
                                applicationContext,
                                ExportService.PendingExportRequest(
                                    plan = plan,
                                    outputFile = outputFile,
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
                        exportRunner = serviceRunner,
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
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        setContent {
            TenshiTheme {
                TenshiAppHost()
            }
        }
    }

    @Composable
    private fun TenshiAppHost() {
        var currentRoute by remember { mutableStateOf<AppRoute>(AppRoute.Projects) }
        var pendingOverrideSlotId by remember { mutableStateOf<String?>(null) }
        var pendingBoxClipA by remember { mutableStateOf<ClipRef?>(null) }
        val exportState by exportViewModel.state.collectAsStateWithLifecycle()

        val pickBeatFileLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
                takeReadPermission(uri)
                lifecycleScope.launch {
                    val bytes = readBoundedBytesOffMainThread(uri, MAX_BEAT_IMPORT_BYTES + 1)
                    if (bytes != null) {
                        val fileName = uri.lastPathSegment ?: "beats.xml"
                        editorViewModel.onEvent(EditorUiEvent.ImportBeatBytes(fileName, bytes))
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
                    editorViewModel.onEvent(EditorUiEvent.OverrideWinnerClip(slotId, clip))
                }
            }
        }

        val pickClipBLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            val clipA = pendingBoxClipA
            pendingBoxClipA = null
            if (uri != null && clipA != null) {
                takeReadPermission(uri)
                lifecycleScope.launch {
                    val clipB = inspectContentUriClipOffMainThread(uri)
                    editorViewModel.onEvent(
                        EditorUiEvent.CreateBox(
                            name = "",
                            clipA = clipA,
                            clipB = clipB,
                        )
                    )
                }
            }
        }

        val pickClipALauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
                takeReadPermission(uri)
                lifecycleScope.launch {
                    pendingBoxClipA = inspectContentUriClipOffMainThread(uri)
                    pickClipBLauncher.launch(arrayOf("video/mp4", "video/*"))
                }
            }
        }

        val pickAudioLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
                takeReadPermission(uri)
                lifecycleScope.launch {
                    val decoded = runCatching {
                        AudioPcmDecoder.decodeMonoPcm(applicationContext, uri)
                    }.getOrNull()
                    if (decoded != null) {
                        editorViewModel.onEvent(
                            EditorUiEvent.AnalyzeAudioPcm(
                                audioUri = uri.toString(),
                                isAacCompatible = decoded.isAacCompatible,
                                monoSamples = decoded.samples,
                                sampleRate = decoded.sampleRate,
                                durationUs = decoded.durationUs,
                            )
                        )
                    } else {
                        val durationUs = readMediaDurationUsOffMainThread(uri)
                        editorViewModel.onEvent(
                            EditorUiEvent.AnalyzeAudioPcm(
                                audioUri = uri.toString(),
                                isAacCompatible = false,
                                monoSamples = emptyList(),
                                sampleRate = 44_100,
                                durationUs = durationUs,
                            )
                        )
                    }
                }
            }
        }

        when (val route = currentRoute) {
            AppRoute.Projects -> ProjectsRoute(
                viewModel = projectsViewModel,
                onNavigateToEditor = { id -> currentRoute = AppRoute.Editor(id) },
                onNavigateToSettings = { currentRoute = AppRoute.Settings },
                modifier = Modifier.fillMaxSize(),
            )

            AppRoute.Settings -> SettingsRoute(
                viewModel = settingsViewModel,
                onBack = { currentRoute = AppRoute.Projects },
                onInstallApk = { verifiedApk ->
                    startActivity(updater.buildInstallIntent(this@MainActivity, verifiedApk))
                },
                modifier = Modifier.fillMaxSize(),
            )

            is AppRoute.Editor -> EditorRoute(
                projectId = route.projectId,
                viewModel = editorViewModel,
                onBack = { currentRoute = AppRoute.Projects },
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
                    val moviesDir = getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: filesDir
                    val outFile = File(moviesDir, "${project.name.replace(Regex("[^a-zA-Z0-9_-]"), "_")}.mp4")
                    exportViewModel.startExport(project, outFile)
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        ExportStatusDialog(
            state = exportState,
            onCancel = exportViewModel::cancelExport,
            onDismiss = exportViewModel::clearStatus,
        )
    }

    private fun takeReadPermission(uri: Uri) {
        runCatching {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private suspend fun readBoundedBytesOffMainThread(uri: Uri, maxBytes: Int): ByteArray? =
        withContext(Dispatchers.IO) {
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
        }

    /**
     * Inspects MP4 headers off the Main Thread via Rust (`shiguredo_mp4` over `/proc/self/fd/{fd}`)
     * for zero-copy exact keyframes, duration, resolution, and rotation, falling back cleanly
     * to [MediaMetadataRetriever] for non-MP4 containers.
     */
    private suspend fun inspectContentUriClipOffMainThread(uri: Uri): ClipRef =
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
        }

    private suspend fun readMediaDurationUsOffMainThread(uri: Uri): Long =
        withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(this@MainActivity, uri)
                val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 10_000L
                ms * 1_000L
            } finally {
                retriever.release()
            }
        }
}

@Composable
private fun ExportStatusDialog(
    state: ExportUiState,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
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
        AlertDialog(
            onDismissRequest = onDismiss,
            title = {
                Text(if (state.completedFilePath != null) "Exportação concluída" else "Falha na exportação")
            },
            text = {
                Text(
                    state.completedFilePath?.let { "Arquivo salvo em:\n$it" }
                        ?: state.errorMessage.orEmpty()
                )
            },
            confirmButton = {
                TextButton(onClick = onDismiss) {
                    Text("OK")
                }
            },
        )
    }
}
