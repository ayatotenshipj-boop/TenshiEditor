package com.tenshieditor.app.ui.editor

import android.view.HapticFeedbackConstants
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tenshieditor.app.media.PreviewPlayer
import com.tenshieditor.app.ui.theme.TenshiAccent
import com.tenshieditor.app.ui.theme.TenshiAccentSecondary
import com.tenshieditor.app.ui.theme.TenshiBackground
import com.tenshieditor.app.ui.theme.TenshiBorder
import com.tenshieditor.app.ui.theme.TenshiSurface
import com.tenshieditor.app.ui.theme.TenshiSurfaceElevated
import com.tenshieditor.core.AspectRatio
import com.tenshieditor.core.BoxSide
import com.tenshieditor.core.CropTransform
import com.tenshieditor.core.ProjectState
import com.tenshieditor.core.SlotKind
import com.tenshieditor.core.SplitAxis
import com.tenshieditor.core.TimelineSlot
import kotlinx.coroutines.delay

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

    val previewPlayer = remember(context) { PreviewPlayer(context) }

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

    // Drive ExoPlayer + frame playhead ticker cleanly during playback so Tap-to-sync works live.
    val latestState by rememberUpdatedState(state)
    LaunchedEffect(state.isPlaying, state.project?.audioUri, state.fpsInt) {
        val audioUri = state.project?.audioUri
        if (state.isPlaying) {
            val fps = state.fpsInt.coerceAtLeast(30)
            val startPosMs = (state.currentFrame * 1000L) / fps
            if (!audioUri.isNullOrBlank()) {
                previewPlayer.prepareMedia(audioUri, startPosMs)
                previewPlayer.setPlaying(true)
            }
            val frameIntervalMs = (1000L / fps).coerceAtLeast(16L)
            while (latestState.isPlaying) {
                delay(frameIntervalMs)
                val nextFrame = if (!audioUri.isNullOrBlank()) {
                    (previewPlayer.currentPositionMs() * fps) / 1000L
                } else {
                    latestState.currentFrame + 1L
                }
                if (nextFrame >= latestState.totalFrames - 1L) {
                    viewModel.onEvent(EditorUiEvent.ScrubToFrame(0L))
                    viewModel.onEvent(EditorUiEvent.TogglePlayback)
                    break
                } else {
                    viewModel.onEvent(EditorUiEvent.ScrubToFrame(nextFrame))
                }
            }
        } else {
            previewPlayer.setPlaying(false)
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
                            imageVector = if (state.isPlaying) Icons.Default.Close else Icons.Default.PlayArrow,
                            contentDescription = if (state.isPlaying) "Pausar" else "Reproduzir",
                        )
                    }
                    Button(
                        onClick = { onEvent(EditorUiEvent.RequestExport) },
                        modifier = Modifier.padding(end = 8.dp),
                    ) {
                        Text("Exportar")
                    }
                },
            )
        },
        bottomBar = {
            // Minimal bottom bar per spec: ONLY Sincronia and Caixas.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(TenshiSurface)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = { onEvent(EditorUiEvent.OpenSheet(EditorActiveSheet.SYNC)) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Sincronia")
                }
                Button(
                    onClick = { onEvent(EditorUiEvent.OpenSheet(EditorActiveSheet.BOXES)) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Caixas")
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 1. Clean preview canvas (3:4 or 4:5 — zero burned-in text or scores)
            CleanPreviewViewport(
                project = project,
                selectedSlot = state.selectedSlot,
                previewPlayer = previewPlayer,
                onCropChanged = { slotId, crop ->
                    onEvent(EditorUiEvent.UpdateWinnerCrop(slotId, crop))
                },
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 10.dp),
            )

            // 2. Fixed-center playhead timeline (video track + waveform + beat markers)
            TimelineCanvas(
                slots = project?.slots.orEmpty(),
                beatMarkerFrames = state.beatMarkerFrames,
                waveformPeaks = state.waveformPeaks,
                currentFrame = state.currentFrame,
                totalFrames = state.totalFrames,
                selectedSlotId = state.selectedSlotId,
                onScrubToFrame = { onEvent(EditorUiEvent.ScrubToFrame(it)) },
                onSelectSlot = { onEvent(EditorUiEvent.SelectSlot(it)) },
            )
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
            onDismiss = { onEvent(EditorUiEvent.DismissSheet) },
        )

        EditorActiveSheet.NONE -> Unit
    }
}

/**
 * Renders the clean 3:4 or 4:5 WIS frame viewport using a hardware [SurfaceView] backed by [PreviewPlayer].
 * Supports continuous drag + pinch framing gestures when a Winner slot is selected using the exact
 * normalized (`[-1, 1]` of viewport) coordinate contract shared with `Media3VideoExporter`.
 */
@Composable
private fun CleanPreviewViewport(
    project: ProjectState?,
    selectedSlot: TimelineSlot?,
    previewPlayer: PreviewPlayer?,
    onCropChanged: (slotId: String, CropTransform) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ratio = if (project?.aspectRatio == AspectRatio.RATIO4X5) 0.8f else 0.75f
    val slotKind = selectedSlot?.kind
    val latestCrop by rememberUpdatedState(
        if (slotKind is SlotKind.Winner) slotKind.crop else CropTransform(1f, 0f, 0f)
    )

    BoxWithConstraints(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        // Key pointerInput ONLY on selectedSlot.id so transform gestures never cancel mid-drag.
        val gestureModifier = if (selectedSlot != null && slotKind is SlotKind.Winner) {
            Modifier.pointerInput(selectedSlot.id) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val current = latestCrop
                    val nextScale = (current.scale * zoom).coerceIn(1.0f, 4.0f)
                    val nextTx = (current.tx + pan.x / size.width.coerceAtLeast(1)).coerceIn(-1f, 1f)
                    val nextTy = (current.ty + pan.y / size.height.coerceAtLeast(1)).coerceIn(-1f, 1f)
                    onCropChanged(selectedSlot.id, CropTransform(nextScale, nextTx, nextTy))
                }
            }
        } else {
            Modifier
        }

        Box(
            modifier = Modifier
                .fillMaxHeight()
                .aspectRatio(ratio)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.Black)
                .border(1.dp, TenshiBorder, RoundedCornerShape(8.dp))
                .then(gestureModifier),
        ) {
            if (previewPlayer != null) {
                AndroidView(
                    factory = { ctx ->
                        SurfaceView(ctx).also { surfaceView ->
                            previewPlayer.attachSurface(surfaceView)
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }

            when (slotKind) {
                is SlotKind.BoxSplit -> {
                    val box = project?.boxes?.firstOrNull { it.id == slotKind.boxId }
                    if (box?.splitAxis == SplitAxis.LEFT_RIGHT) {
                        Row(modifier = Modifier.fillMaxSize()) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .background(TenshiAccent.copy(alpha = 0.14f))
                            )
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .background(TenshiAccentSecondary.copy(alpha = 0.14f))
                            )
                        }
                    } else {
                        // Default WIS Top / Bottom stacked split (zero seam)
                        Column(modifier = Modifier.fillMaxSize()) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .background(TenshiAccent.copy(alpha = 0.14f))
                            )
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .background(TenshiAccentSecondary.copy(alpha = 0.14f))
                            )
                        }
                    }
                }

                is SlotKind.Winner -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = slotKind.crop.scale
                                scaleY = slotKind.crop.scale
                                translationX = slotKind.crop.tx * size.width
                                translationY = slotKind.crop.ty * size.height
                            }
                            .background(
                                if (slotKind.side == BoxSide.A) {
                                    TenshiAccent.copy(alpha = 0.18f)
                                } else {
                                    TenshiAccentSecondary.copy(alpha = 0.18f)
                                }
                            )
                    )
                }

                null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(TenshiSurfaceElevated),
                    )
                }
            }
        }
    }
}
