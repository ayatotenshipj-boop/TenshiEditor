package com.tenshieditor.app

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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.tenshieditor.app.core.AndroidHardwareCodecDetector
import com.tenshieditor.app.core.CacheManager
import com.tenshieditor.app.core.CoreBridge
import com.tenshieditor.app.core.UniFfiCoreBridge
import com.tenshieditor.app.data.FileProjectRepository
import com.tenshieditor.app.data.SharedPrefsSettingsRepository
import com.tenshieditor.app.media.AudioPcmDecoder
import com.tenshieditor.app.media.ExportService
import kotlinx.coroutines.launch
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
import java.io.File
import java.util.UUID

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
    private val updater by lazy {
        GitHubUpdater(
            coreBridge = coreBridge,
            repoSlug = BuildConfig.GITHUB_REPO,
            currentVersion = BuildConfig.VERSION_NAME,
            updatesDir = cacheManager.updatesDir,
        )
    }

    private val projectsViewModel by lazy {
        ProjectsViewModel(projectRepository, settingsRepository, codecDetector)
    }
    private val settingsViewModel by lazy {
        SettingsViewModel(
            settingsRepository = settingsRepository,
            cacheManager = cacheManager,
            codecDetector = codecDetector,
            updater = updater,
            appVersion = BuildConfig.VERSION_NAME,
        )
    }
    private val editorViewModel by lazy {
        EditorViewModel(projectRepository, settingsRepository, coreBridge)
    }
    private val exportViewModel by lazy {
        val serviceRunner = object : VideoExportRunner {
            override fun startExport(
                plan: ExportPlan,
                outputFile: File,
                onProgress: (Float) -> Unit,
                onCompleted: (File) -> Unit,
                onFailed: (String) -> Unit,
            ) {
                ExportService.start(
                    applicationContext,
                    ExportService.PendingExportRequest(
                        plan = plan,
                        outputFile = outputFile,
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
        )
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
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes != null) {
                    val fileName = uri.lastPathSegment ?: "beats.xml"
                    editorViewModel.onEvent(EditorUiEvent.ImportBeatBytes(fileName, bytes))
                }
            }
        }

        val pickClipForOverrideLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            val slotId = pendingOverrideSlotId
            pendingOverrideSlotId = null
            if (uri != null && slotId != null) {
                val clip = inspectContentUriClip(uri)
                editorViewModel.onEvent(EditorUiEvent.OverrideWinnerClip(slotId, clip))
            }
        }

        val pickClipBLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            val clipA = pendingBoxClipA
            pendingBoxClipA = null
            if (uri != null && clipA != null) {
                val clipB = inspectContentUriClip(uri)
                editorViewModel.onEvent(
                    EditorUiEvent.CreateBox(
                        name = "",
                        clipA = clipA,
                        clipB = clipB,
                    )
                )
            }
        }

        val pickClipALauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
                pendingBoxClipA = inspectContentUriClip(uri)
                pickClipBLauncher.launch(arrayOf("video/mp4", "video/*"))
            }
        }

        val pickAudioLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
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
                        val durationUs = readMediaDurationUs(uri)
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

    private fun inspectContentUriClip(uri: Uri): ClipRef {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this, uri)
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
                    ?: 0u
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

    private fun readMediaDurationUs(uri: Uri): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this, uri)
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
