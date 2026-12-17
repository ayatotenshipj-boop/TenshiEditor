package com.tenshieditor.app.ui.editor

import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tenshieditor.app.media.PreviewPlayer
import com.tenshieditor.app.media.PreviewRenderState
import com.tenshieditor.app.ui.theme.TenshiAccent
import com.tenshieditor.app.ui.theme.TenshiAccentSecondary
import com.tenshieditor.app.ui.theme.TenshiBackground
import com.tenshieditor.app.ui.theme.TenshiBorder
import com.tenshieditor.app.ui.theme.TenshiSurface
import com.tenshieditor.app.ui.theme.TenshiSurfaceElevated
import com.tenshieditor.app.ui.theme.TenshiTextSecondary
import com.tenshieditor.core.AspectRatio
import com.tenshieditor.core.BoxSide
import com.tenshieditor.core.CropTransform
import com.tenshieditor.core.ProjectState
import com.tenshieditor.core.SlotKind
import com.tenshieditor.core.SplitAxis
import com.tenshieditor.core.TimelineSlot
import kotlin.math.abs

private val PauseBarsIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "PauseBars",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(6f, 5f)
            lineTo(10f, 5f)
            lineTo(10f, 19f)
            lineTo(6f, 19f)
            close()
        }
        path(fill = SolidColor(Color.White)) {
            moveTo(14f, 5f)
            lineTo(18f, 5f)
            lineTo(18f, 19f)
            lineTo(14f, 19f)
            close()
        }
    }.build()
}

@Composable
fun EditorRoute(
    projectId: String,
    viewModel: EditorViewModel,
    onBack: () -> Unit,
    onPickAudioForSync: () -> Unit,
    onPickBeatXmlOrAmproj: () -> Unit,
    onCreateNewBox: () -> Unit,
    onOverrideWinnerClip: (slotId: String) -> Unit,
    onStartExport: (ProjectState) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val view = LocalView.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val previewPlayer = remember(context) {
        PreviewPlayer(
            context = context,
            onLifecyclePaused = { viewModel.onEvent(EditorUiEvent.PausePlayback) },
        )
    }
    val renderState by previewPlayer.renderState.collectAsStateWithLifecycle()

    DisposableEffect(lifecycleOwner, previewPlayer) {
        lifecycleOwner.lifecycle.addObserver(previewPlayer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(previewPlayer)
            previewPlayer.release()
        }
    }

    LaunchedEffect(projectId) {
        viewModel.onEvent(EditorUiEvent.LoadProject(projectId))
    }

    // Single state collector drives video & paused-audio sync without per-frame coroutine churn.
    LaunchedEffect(viewModel, previewPlayer) {
        viewModel.state.collect { s ->
            previewPlayer.syncToFrame(
                project = s.project,
                slot = s.selectedSlot,
                currentFrame = s.currentFrame,
                fps = s.fpsInt,
                isPlaying = s.isPlaying,
                isScrubbing = s.isScrubbing,
            )
            val audioUri = s.project?.audioUri
            if (!s.isPlaying && !audioUri.isNullOrBlank()) {
                val posMs = (s.currentFrame * 1_000L) / s.fpsInt.coerceAtLeast(30)
                previewPlayer.seekAudioMs(posMs)
            }
        }
    }

    // Drive audio clock + monotonic frame ticker cleanly during playback (exact 30/60 FPS, zero drift).
    val latestState by rememberUpdatedState(state)
    LaunchedEffect(state.isPlaying, state.project?.audioUri, state.fpsInt) {
        val audioUri = state.project?.audioUri
        if (state.isPlaying) {
            val fps = state.fpsInt.coerceAtLeast(30)
            val startFrame = state.currentFrame
            val startPosMs = (startFrame * 1_000L) / fps
            if (!audioUri.isNullOrBlank()) {
                previewPlayer.prepareAudio(audioUri, startPosMs)
                previewPlayer.setAudioPlaying(true)
            }
            val startClockNanos = SystemClock.elapsedRealtimeNanos()
            while (latestState.isPlaying) {
                withFrameNanos { }
                if (!latestState.isPlaying) break
                if (!audioUri.isNullOrBlank() && previewPlayer.isAudioEnded()) {
                    viewModel.onEvent(EditorUiEvent.ScrubToFrame(0L))
                    viewModel.onEvent(EditorUiEvent.PausePlayback)
                    break
                }
                val nextFrame = if (!audioUri.isNullOrBlank()) {
                    (previewPlayer.currentAudioPositionMs() * fps) / 1_000L
                } else {
                    val elapsedNs = (SystemClock.elapsedRealtimeNanos() - startClockNanos).coerceAtLeast(0L)
                    startFrame + (elapsedNs * fps) / 1_000_000_000L
                }
                if (nextFrame >= latestState.totalFrames - 1L) {
                    viewModel.onEvent(EditorUiEvent.ScrubToFrame(0L))
                    viewModel.onEvent(EditorUiEvent.PausePlayback)
                    break
                } else if (nextFrame != latestState.currentFrame) {
                    viewModel.onEvent(EditorUiEvent.ScrubToFrame(nextFrame))
                }
            }
        } else {
            previewPlayer.setAudioPlaying(false)
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                EditorUiEffect.TriggerHapticTick -> {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                is EditorUiEffect.ShowMessage -> snackbarHostState.showSnackbar(effect.message)
                is EditorUiEffect.StartExport -> onStartExport(effect.project)
            }
        }
    }

    EditorScreenContent(
        state = state,
        renderState = renderState,
        previewPlayer = previewPlayer,
        snackbarHostState = snackbarHostState,
        onBack = onBack,
        onEvent = viewModel::onEvent,
        onPickAudioForSync = onPickAudioForSync,
        onPickBeatXmlOrAmproj = onPickBeatXmlOrAmproj,
        onCreateNewBox = onCreateNewBox,
        onOverrideWinnerClip = onOverrideWinnerClip,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreenContent(
    state: EditorUiState,
    renderState: PreviewRenderState,
    previewPlayer: PreviewPlayer?,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onEvent: (EditorUiEvent) -> Unit,
    onPickAudioForSync: () -> Unit,
    onPickBeatXmlOrAmproj: () -> Unit,
    onCreateNewBox: () -> Unit,
    onOverrideWinnerClip: (slotId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val project = state.project
    val latestCurrentFrame by rememberUpdatedState(state.currentFrame)

    val handleCropChanged = remember(previewPlayer, onEvent) {
        { slotId: String, crop: CropTransform ->
            previewPlayer?.updateWinnerCropLive(crop)
            onEvent(EditorUiEvent.UpdateWinnerCrop(slotId, crop))
        }
    }
    val handleResetCrop = remember(previewPlayer, onEvent) {
        { slotId: String ->
            previewPlayer?.updateWinnerCropLive(CropTransform(1f, 0f, 0f))
            onEvent(EditorUiEvent.ResetWinnerCrop(slotId))
        }
    }

    // Dismiss Live Tap-to-Sync strip on System Back before navigating out of the editor.
    BackHandler(enabled = state.isTapSyncBarOpen) {
        onEvent(EditorUiEvent.SetTapSyncBarOpen(false))
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = TenshiBackground,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = project?.name ?: "Editor",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = TenshiBackground),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Voltar",
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { onEvent(EditorUiEvent.TogglePlayback) }) {
                        Icon(
                            imageVector = if (state.isPlaying) PauseBarsIcon else Icons.Default.PlayArrow,
                            contentDescription = if (state.isPlaying) "Pausar" else "Reproduzir",
                        )
                    }
                    Button(
                        onClick = { onEvent(EditorUiEvent.RequestExport) },
                        enabled = project != null,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        modifier = Modifier.padding(end = 8.dp),
                    ) {
                        Text(
                            text = "Exportar",
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                },
            )
        },
        bottomBar = {
            // Minimal bottom bar per spec: ONLY Sincronia and Caixas, padded above gesture nav bar.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(TenshiSurface)
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = { onEvent(EditorUiEvent.OpenSheet(EditorActiveSheet.SYNC)) },
                    enabled = project != null,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text("Sincronia", maxLines = 1, softWrap = false)
                }
                Button(
                    onClick = { onEvent(EditorUiEvent.OpenSheet(EditorActiveSheet.BOXES)) },
                    enabled = project != null,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Text("Caixas", maxLines = 1, softWrap = false)
                }
            }
        },
    ) { innerPadding ->
        when {
            state.isLoading && project == null -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }

            state.errorMessage != null && project == null -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = state.errorMessage,
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center,
                        )
                        Button(
                            onClick = onBack,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Voltar aos projetos")
                        }
                    }
                }
            }

            else -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // 1. Clean preview canvas (3:4 or 4:5 — real video frames, zero burned-in text or scores)
                    CleanPreviewViewport(
                        project = project,
                        selectedSlot = state.selectedSlot,
                        renderState = renderState,
                        previewPlayer = previewPlayer,
                        onCropChanged = handleCropChanged,
                        onResetCrop = handleResetCrop,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )

                    // 2. Compact timecode & frame-nudge strip (-1f / timecode / +1f)
                    TimecodeNudgeStrip(
                        currentFrame = state.currentFrame,
                        fps = state.fpsInt,
                        markerCount = state.beatMarkerFrames.size,
                        onNudge = { delta -> onEvent(EditorUiEvent.NudgeFrame(delta)) },
                    )

                    // 3. Optional non-modal live Tap-to-Sync strip (keeps audio/video/timeline active)
                    if (state.isTapSyncBarOpen) {
                        LiveTapSyncBar(
                            isPlaying = state.isPlaying,
                            canUndo = state.tapSyncHistory.isNotEmpty(),
                            onTogglePlayback = { onEvent(EditorUiEvent.TogglePlayback) },
                            onTap = { onEvent(EditorUiEvent.TapSyncAtCurrentFrame) },
                            onUndo = { onEvent(EditorUiEvent.UndoLastTapSync) },
                            onClose = { onEvent(EditorUiEvent.SetTapSyncBarOpen(false)) },
                        )
                    }

                    // 4. Fixed-center playhead timeline (video track + waveform + beat markers)
                    TimelineCanvas(
                        slots = project?.slots.orEmpty(),
                        beatMarkerFrames = state.beatMarkerFrames,
                        waveformPeaks = state.waveformPeaks,
                        currentFrameProvider = { latestCurrentFrame },
                        totalFrames = state.totalFrames,
                        selectedSlotId = state.selectedSlotId,
                        onScrubToFrame = { onEvent(EditorUiEvent.ScrubToFrame(it)) },
                        onSelectSlot = { onEvent(EditorUiEvent.SelectSlot(it)) },
                        onScrubStateChanged = { scrubbing -> onEvent(EditorUiEvent.SetScrubbing(scrubbing)) },
                    )
                }
            }
        }
    }

    when (state.activeSheet) {
        EditorActiveSheet.SYNC -> SyncSheet(
            detectedBpm = state.detectedBpm,
            sensitivity = state.beatSensitivity,
            markerCount = state.beatMarkerFrames.size,
            canUndoTap = state.tapSyncHistory.isNotEmpty(),
            onPickAudioForAutoSync = onPickAudioForSync,
            onSensitivityChange = { onEvent(EditorUiEvent.UpdateBeatSensitivity(it)) },
            onImportXmlOrAmproj = onPickBeatXmlOrAmproj,
            onOpenLiveTapSync = { onEvent(EditorUiEvent.SetTapSyncBarOpen(true)) },
            onTapSync = { onEvent(EditorUiEvent.TapSyncAtCurrentFrame) },
            onUndoTapSync = { onEvent(EditorUiEvent.UndoLastTapSync) },
            onDismiss = { onEvent(EditorUiEvent.DismissSheet) },
        )

        EditorActiveSheet.BOXES -> BoxSheet(
            boxes = project?.boxes.orEmpty(),
            selectedSlot = state.selectedSlot,
            onCreateNewBox = onCreateNewBox,
            onToggleBoxSplitAxis = { onEvent(EditorUiEvent.ToggleBoxSplitAxis(it)) },
            onAssignBoxToSlot = { slotId, boxId ->
                onEvent(EditorUiEvent.AssignBoxToSlot(slotId, boxId))
            },
            onAssignWinner = { slotId, side ->
                onEvent(EditorUiEvent.AssignWinnerToSlot(slotId, side))
            },
            onOverrideWinnerClip = onOverrideWinnerClip,
            onUpdateWinnerSlip = { slotId, slip ->
                onEvent(EditorUiEvent.UpdateWinnerSlip(slotId, slip))
            },
            onResetWinnerCrop = handleResetCrop,
            onDismiss = { onEvent(EditorUiEvent.DismissSheet) },
        )

        EditorActiveSheet.NONE -> Unit
    }
}

@Composable
private fun TimecodeNudgeStrip(
    currentFrame: Long,
    fps: Int,
    markerCount: Int,
    onNudge: (Long) -> Unit,
) {
    val safeFps = fps.coerceAtLeast(1)
    val totalSeconds = currentFrame / safeFps
    val mins = totalSeconds / 60L
    val secs = totalSeconds % 60L
    val remFrame = currentFrame % safeFps
    val timecode = "%02d:%02d:%02df • %d batidas".format(mins, secs, remFrame, markerCount)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(TenshiBackground)
            .padding(horizontal = 12.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        TextButton(onClick = { onNudge(-1L) }) {
            Text("-1f")
        }
        Text(
            text = timecode,
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            color = TenshiTextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        TextButton(onClick = { onNudge(1L) }) {
            Text("+1f")
        }
    }
}

@Composable
private fun LiveTapSyncBar(
    isPlaying: Boolean,
    canUndo: Boolean,
    onTogglePlayback: () -> Unit,
    onTap: () -> Unit,
    onUndo: () -> Unit,
    onClose: () -> Unit,
) {
    val compactPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
    Surface(
        color = TenshiSurfaceElevated,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(12.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            IconButton(onClick = onTogglePlayback) {
                Icon(
                    imageVector = if (isPlaying) PauseBarsIcon else Icons.Default.PlayArrow,
                    contentDescription = if (isPlaying) "Pausar" else "Reproduzir",
                )
            }
            Button(
                onClick = onTap,
                contentPadding = compactPadding,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
            ) {
                Text(
                    text = "BATIDA (TAP)",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            OutlinedButton(
                onClick = onUndo,
                enabled = canUndo,
                contentPadding = compactPadding,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    text = "Desfazer",
                    maxLines = 1,
                    softWrap = false,
                )
            }
            TextButton(
                onClick = onClose,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
            ) {
                Text("OK", maxLines = 1, softWrap = false)
            }
        }
    }
}

/**
 * Renders the clean 3:4 or 4:5 WIS frame viewport using real hardware-decoded video on [TextureView]s
 * backed by [PreviewPlayer] (1:1 mathematical parity with `Media3VideoExporter`).
 * Retains [TextureView] A via `movableContentOf` across BoxSplit <-> Winner transitions (zero re-bind flash).
 */
@Composable
private fun CleanPreviewViewport(
    project: ProjectState?,
    selectedSlot: TimelineSlot?,
    renderState: PreviewRenderState,
    previewPlayer: PreviewPlayer?,
    onCropChanged: (slotId: String, CropTransform) -> Unit,
    onResetCrop: (slotId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ratio = if (project?.aspectRatio == AspectRatio.RATIO4X5) 0.8f else 0.75f
    val slotKind = selectedSlot?.kind
    val latestCrop by rememberUpdatedState(
        if (slotKind is SlotKind.Winner) slotKind.crop else CropTransform(1f, 0f, 0f)
    )
    val latestOnCropChanged by rememberUpdatedState(onCropChanged)
    var cropResetToken by remember(selectedSlot?.id) { mutableIntStateOf(0) }

    // Keep TextureView A mounted across BoxSplit <-> Winner transitions to prevent surface re-bind flashes.
    val paneA = remember(previewPlayer) {
        movableContentOf { paneModifier: Modifier, isReady: Boolean, placeholder: Color ->
            PreviewVideoPane(
                previewPlayer = previewPlayer,
                isSlotA = true,
                isFrameReady = isReady,
                placeholderColor = placeholder,
                modifier = paneModifier,
            )
        }
    }

    BoxWithConstraints(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        val availW = maxWidth
        val availH = maxHeight
        val fittedW = minOf(availW, availH * ratio)
        val fittedH = fittedW / ratio

        // Key pointerInput ONLY on selectedSlot.id + cropResetToken so drags never cancel mid-gesture.
        val gestureModifier = if (selectedSlot != null && slotKind is SlotKind.Winner) {
            Modifier.pointerInput(selectedSlot.id, cropResetToken) {
                var gestureCrop = latestCrop
                detectTransformGestures { centroid, pan, zoom, _ ->
                    val w = size.width.coerceAtLeast(1).toFloat()
                    val h = size.height.coerceAtLeast(1).toFloat()
                    val nextScale = (gestureCrop.scale * zoom).coerceIn(1.0f, 4.0f)
                    val k = nextScale / gestureCrop.scale.coerceAtLeast(1.0f)
                    val cx = centroid.x / w - 0.5f
                    val cy = centroid.y / h - 0.5f
                    val maxPan = (nextScale - 1.0f) * 0.5f
                    val nextTx = (cx - k * (cx - gestureCrop.tx) + pan.x / w).coerceIn(-maxPan, maxPan)
                    val nextTy = (cy - k * (cy - gestureCrop.ty) + pan.y / h).coerceIn(-maxPan, maxPan)
                    gestureCrop = CropTransform(nextScale, nextTx, nextTy)
                    latestOnCropChanged(selectedSlot.id, gestureCrop)
                }
            }
        } else {
            Modifier
        }

        Box(
            modifier = Modifier
                .size(width = fittedW, height = fittedH)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.Black)
                .border(1.dp, TenshiBorder, RoundedCornerShape(8.dp))
                .then(gestureModifier),
        ) {
            when (slotKind) {
                is SlotKind.BoxSplit -> {
                    val box = project?.boxes?.firstOrNull { it.id == slotKind.boxId }
                    if (box?.splitAxis == SplitAxis.LEFT_RIGHT) {
                        Row(modifier = Modifier.fillMaxSize()) {
                            paneA(
                                Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                                renderState.isSlotAReady,
                                TenshiAccent.copy(alpha = 0.16f),
                            )
                            PreviewVideoPane(
                                previewPlayer = previewPlayer,
                                isSlotA = false,
                                isFrameReady = renderState.isSlotBReady,
                                placeholderColor = TenshiAccentSecondary.copy(alpha = 0.16f),
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                            )
                        }
                    } else {
                        // Default WIS Top / Bottom stacked split (zero seam)
                        Column(modifier = Modifier.fillMaxSize()) {
                            paneA(
                                Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                renderState.isSlotAReady,
                                TenshiAccent.copy(alpha = 0.16f),
                            )
                            PreviewVideoPane(
                                previewPlayer = previewPlayer,
                                isSlotA = false,
                                isFrameReady = renderState.isSlotBReady,
                                placeholderColor = TenshiAccentSecondary.copy(alpha = 0.16f),
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                            )
                        }
                    }
                }

                is SlotKind.Winner -> {
                    paneA(
                        Modifier.fillMaxSize(),
                        renderState.isSlotAReady,
                        if (slotKind.side == BoxSide.A) {
                            TenshiAccent.copy(alpha = 0.20f)
                        } else {
                            TenshiAccentSecondary.copy(alpha = 0.20f)
                        },
                    )

                    val isCropped = slotKind.crop.scale > 1.01f ||
                        abs(slotKind.crop.tx) > 0.01f ||
                        abs(slotKind.crop.ty) > 0.01f
                    if (isCropped && selectedSlot != null) {
                        Surface(
                            color = Color.Black.copy(alpha = 0.65f),
                            shape = RoundedCornerShape(20.dp),
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(8.dp),
                        ) {
                            TextButton(
                                onClick = {
                                    cropResetToken++
                                    onResetCrop(selectedSlot.id)
                                },
                            ) {
                                Text(
                                    text = "Resetar enquadramento",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                }

                null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(TenshiSurfaceElevated),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(16.dp),
                        ) {
                            Text(
                                text = "Adicione uma Caixa",
                                style = MaterialTheme.typography.titleMedium,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Toque em Caixas abaixo para selecionar Clip A e Clip B.",
                                style = MaterialTheme.typography.labelMedium,
                                color = TenshiTextSecondary,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewVideoPane(
    previewPlayer: PreviewPlayer?,
    isSlotA: Boolean,
    isFrameReady: Boolean,
    placeholderColor: Color,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.clipToBounds()) {
        if (previewPlayer != null) {
            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).also { tv ->
                        if (isSlotA) {
                            previewPlayer.attachTextureViewA(tv)
                        } else {
                            previewPlayer.attachTextureViewB(tv)
                        }
                    }
                },
                onRelease = { tv ->
                    if (isSlotA) {
                        previewPlayer.detachTextureViewA(tv)
                    } else {
                        previewPlayer.detachTextureViewB(tv)
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (!isFrameReady) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(placeholderColor),
            )
        }
    }
}
