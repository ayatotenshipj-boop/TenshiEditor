package com.tenshieditor.app.ui.editor

import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tenshieditor.app.media.PreviewPlayer
import com.tenshieditor.app.media.PreviewRenderState
import com.tenshieditor.app.ui.theme.LocalTenshiMotion
import com.tenshieditor.app.ui.theme.TenshiAccent
import com.tenshieditor.app.ui.theme.TenshiBackground
import com.tenshieditor.app.ui.theme.TenshiBorder
import com.tenshieditor.app.ui.theme.TenshiClipA
import com.tenshieditor.app.ui.theme.TenshiClipB
import com.tenshieditor.app.ui.theme.TenshiIcons
import com.tenshieditor.app.ui.theme.TenshiMonoStyle
import com.tenshieditor.app.ui.theme.TenshiOnAccent
import com.tenshieditor.app.ui.theme.TenshiSurface
import com.tenshieditor.app.ui.theme.TenshiSurfaceElevated
import com.tenshieditor.app.ui.theme.TenshiTextPrimary
import com.tenshieditor.app.ui.theme.TenshiTextSecondary
import com.tenshieditor.app.ui.theme.TenshiTextTertiary
import com.tenshieditor.core.AspectRatio
import com.tenshieditor.core.BoxSide
import com.tenshieditor.core.CropTransform
import com.tenshieditor.core.ProjectState
import com.tenshieditor.core.SlotKind
import com.tenshieditor.core.TimelineSlot
import com.tenshieditor.core.VideoCodec
import kotlin.math.abs

@Composable
fun EditorRoute(
    projectId: String,
    viewModel: EditorViewModel,
    onBack: () -> Unit,
    onPickAudioForSync: () -> Unit,
    onPickBeatXmlOrAmproj: () -> Unit,
    onCreateNewBox: () -> Unit,
    onReplaceBoxClip: (boxId: String, side: BoxSide) -> Unit,
    onAdjustBoxClip: (boxId: String, side: BoxSide) -> Unit,
    onAdjustSelectedSlot: () -> Unit,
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
        onReplaceBoxClip = onReplaceBoxClip,
        onAdjustBoxClip = onAdjustBoxClip,
        onAdjustSelectedSlot = onAdjustSelectedSlot,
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
    onReplaceBoxClip: (boxId: String, side: BoxSide) -> Unit,
    onAdjustBoxClip: (boxId: String, side: BoxSide) -> Unit,
    onAdjustSelectedSlot: () -> Unit,
    onOverrideWinnerClip: (slotId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val project = state.project
    val motion = LocalTenshiMotion.current
    val latestCurrentFrame by rememberUpdatedState(state.currentFrame)
    var quickAddMenuOpen by remember { mutableStateOf(false) }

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
                    Column {
                        Text(
                            text = project?.name ?: "Editor",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (project != null) {
                            val ratioText = if (project.aspectRatio == AspectRatio.RATIO4X5) "4:5" else "3:4"
                            val codecText = when (project.codec) {
                                VideoCodec.H264 -> "H.264"
                                VideoCodec.HEVC -> "HEVC"
                                VideoCodec.AV1 -> "AV1"
                            }
                            Text(
                                text = "$ratioText · ${state.fpsInt}fps · $codecText",
                                style = TenshiMonoStyle.copy(fontSize = 10.sp),
                                color = TenshiTextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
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
                    IconButton(
                        onClick = { onEvent(EditorUiEvent.Undo) },
                        enabled = state.canUndo,
                    ) {
                        Icon(
                            imageVector = TenshiIcons.Undo,
                            contentDescription = "Desfazer",
                            tint = if (state.canUndo) TenshiTextPrimary else TenshiTextTertiary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Surface(
                        color = TenshiSurfaceElevated,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .padding(end = 10.dp)
                            .minimumInteractiveComponentSize()
                            .heightIn(min = 40.dp)
                            .border(1.dp, TenshiBorder, RoundedCornerShape(10.dp))
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = project != null) {
                                onEvent(EditorUiEvent.RequestExport)
                            },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Icon(
                                imageVector = TenshiIcons.ExportUpload,
                                contentDescription = null,
                                tint = TenshiAccent,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = "Exportar",
                                style = MaterialTheme.typography.labelMedium,
                                color = TenshiTextPrimary,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                },
            )
        },
        bottomBar = {
            // Minimal Bottom Toolbar: Sincronia, Caixas, Ajustar, + Quick Add Menu
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(TenshiSurface)
                    .border(0.5.dp, TenshiBorder)
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                BottomToolAction(
                    icon = TenshiIcons.SyncWaveform,
                    label = "Sincronia",
                    accent = false,
                    enabled = project != null,
                    onClick = { onEvent(EditorUiEvent.OpenSheet(EditorActiveSheet.SYNC)) },
                    modifier = Modifier.weight(1f),
                )
                BottomToolAction(
                    icon = TenshiIcons.SplitTopBottom,
                    label = "Caixas",
                    accent = false,
                    enabled = project != null,
                    onClick = { onEvent(EditorUiEvent.OpenSheet(EditorActiveSheet.BOXES)) },
                    modifier = Modifier.weight(1f),
                )
                BottomToolAction(
                    icon = TenshiIcons.AdjustClock,
                    label = "Ajustar",
                    accent = true,
                    enabled = project != null && project.boxes.isNotEmpty(),
                    onClick = onAdjustSelectedSlot,
                    modifier = Modifier.weight(1f),
                )

                Box(modifier = Modifier.padding(start = 6.dp)) {
                    Surface(
                        color = TenshiAccent,
                        shape = CircleShape,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .clickable(enabled = project != null) { quickAddMenuOpen = true },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = "Ação rápida",
                                tint = TenshiOnAccent,
                            )
                        }
                    }
                    DropdownMenu(
                        expanded = quickAddMenuOpen,
                        onDismissRequest = { quickAddMenuOpen = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Caixa (Cima / Baixo)") },
                            onClick = {
                                quickAddMenuOpen = false
                                val slot = state.selectedSlot
                                val firstBox = project?.boxes?.firstOrNull()
                                if (slot != null && firstBox != null) {
                                    onEvent(EditorUiEvent.AssignBoxToSlot(slot.id, firstBox.id))
                                } else {
                                    onCreateNewBox()
                                }
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Vencedor A (Cima)", color = TenshiClipA) },
                            onClick = {
                                quickAddMenuOpen = false
                                state.selectedSlot?.let {
                                    onEvent(EditorUiEvent.AssignWinnerToSlot(it.id, BoxSide.A))
                                }
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Vencedor B (Baixo)", color = TenshiClipB) },
                            onClick = {
                                quickAddMenuOpen = false
                                state.selectedSlot?.let {
                                    onEvent(EditorUiEvent.AssignWinnerToSlot(it.id, BoxSide.B))
                                }
                            },
                        )
                    }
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
                    CircularProgressIndicator(color = TenshiAccent)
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
                val selectedSlot = state.selectedSlot
                val winnerSlotKind = selectedSlot?.kind as? SlotKind.Winner

                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    val isLandscapeCompact = maxWidth > maxHeight && maxHeight < 440.dp
                    val adaptiveTimelineHeight = when {
                        isLandscapeCompact -> (maxHeight * 0.56f).coerceIn(124.dp, 168.dp)
                        maxHeight < 480.dp -> if (state.isTapSyncBarOpen) 124.dp else 142.dp
                        maxHeight < 560.dp -> if (state.isTapSyncBarOpen) 144.dp else 166.dp
                        else -> 198.dp
                    }

                    if (isLandscapeCompact) {
                        // Landscape / split-screen 2-pane layout so Preview & Timeline never crush to 0dp
                        Row(
                            modifier = Modifier.fillMaxSize(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CleanPreviewViewport(
                                project = project,
                                selectedSlot = selectedSlot,
                                renderState = renderState,
                                previewPlayer = previewPlayer,
                                showGrid = state.showGrid,
                                onCropChanged = handleCropChanged,
                                onResetCrop = handleResetCrop,
                                modifier = Modifier
                                    .weight(0.38f)
                                    .fillMaxHeight()
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                            Column(
                                modifier = Modifier
                                    .weight(0.62f)
                                    .fillMaxHeight(),
                            ) {
                                AnimatedVisibility(
                                    visible = selectedSlot != null && winnerSlotKind != null,
                                    enter = fadeIn(tween(motion.durationMs)) + expandVertically(tween(motion.durationMs)),
                                    exit = fadeOut(tween(motion.durationMs)) + shrinkVertically(tween(motion.durationMs)),
                                ) {
                                    if (selectedSlot != null && winnerSlotKind != null) {
                                        WinnerContextBar(
                                            activeSide = winnerSlotKind.side,
                                            onSelectSide = { side ->
                                                onEvent(EditorUiEvent.AssignWinnerToSlot(selectedSlot.id, side))
                                            },
                                            onAdjustMomentSpeed = onAdjustSelectedSlot,
                                            onOverrideClip = { onOverrideWinnerClip(selectedSlot.id) },
                                        )
                                    }
                                }
                                EditorTransportBar(
                                    currentFrame = state.currentFrame,
                                    totalFrames = state.totalFrames,
                                    fps = state.fpsInt,
                                    isPlaying = state.isPlaying,
                                    isOnBeat = state.isPlayheadOnBeat,
                                    showGrid = state.showGrid,
                                    onJumpPrevKick = { onEvent(EditorUiEvent.JumpKick(-1)) },
                                    onTogglePlay = { onEvent(EditorUiEvent.TogglePlayback) },
                                    onJumpNextKick = { onEvent(EditorUiEvent.JumpKick(1)) },
                                    onToggleBeatAtPlayhead = { onEvent(EditorUiEvent.ToggleBeatAtPlayhead) },
                                    onToggleGrid = { onEvent(EditorUiEvent.ToggleGrid) },
                                )
                                AnimatedVisibility(
                                    visible = state.isTapSyncBarOpen,
                                    enter = fadeIn(tween(motion.durationMs)) + expandVertically(tween(motion.durationMs)),
                                    exit = fadeOut(tween(motion.durationMs)) + shrinkVertically(tween(motion.durationMs)),
                                ) {
                                    LiveTapSyncBar(
                                        isPlaying = state.isPlaying,
                                        canUndo = state.tapSyncHistory.isNotEmpty(),
                                        onTogglePlayback = { onEvent(EditorUiEvent.TogglePlayback) },
                                        onTap = { onEvent(EditorUiEvent.TapSyncAtCurrentFrame) },
                                        onUndo = { onEvent(EditorUiEvent.UndoLastTapSync) },
                                        onClose = { onEvent(EditorUiEvent.SetTapSyncBarOpen(false)) },
                                    )
                                }
                                TimelineCanvas(
                                    slots = project?.slots.orEmpty(),
                                    boxes = project?.boxes.orEmpty(),
                                    beatMarkerFrames = state.beatMarkerFrames,
                                    waveformPeaks = state.waveformPeaks,
                                    currentFrameProvider = { latestCurrentFrame },
                                    totalFrames = state.totalFrames,
                                    fps = state.fpsInt,
                                    selectedSlotId = state.selectedSlotId,
                                    snapEnabled = state.snapEnabled,
                                    zoom = state.timelineZoom,
                                    isPlaying = state.isPlaying,
                                    onScrubToFrame = { onEvent(EditorUiEvent.ScrubToFrame(it)) },
                                    onSelectSlot = { onEvent(EditorUiEvent.SelectSlot(it)) },
                                    onToggleSnap = { onEvent(EditorUiEvent.ToggleSnap) },
                                    onZoomChange = { delta -> onEvent(EditorUiEvent.ChangeTimelineZoom(delta)) },
                                    onScrubStateChanged = { scrubbing -> onEvent(EditorUiEvent.SetScrubbing(scrubbing)) },
                                    timelineHeight = adaptiveTimelineHeight,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            // 1. Clean Preview (3:4 or 4:5 — zero text burned on video) + micro-legend OUTSIDE video
                            CleanPreviewViewport(
                                project = project,
                                selectedSlot = selectedSlot,
                                renderState = renderState,
                                previewPlayer = previewPlayer,
                                showGrid = state.showGrid,
                                onCropChanged = handleCropChanged,
                                onResetCrop = handleResetCrop,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            )

                            // 2. Contextual Winner Bar (visible ONLY when a Winner A/B block is selected)
                            AnimatedVisibility(
                                visible = selectedSlot != null && winnerSlotKind != null,
                                enter = fadeIn(tween(motion.durationMs)) + expandVertically(tween(motion.durationMs)),
                                exit = fadeOut(tween(motion.durationMs)) + shrinkVertically(tween(motion.durationMs)),
                            ) {
                                if (selectedSlot != null && winnerSlotKind != null) {
                                    WinnerContextBar(
                                        activeSide = winnerSlotKind.side,
                                        onSelectSide = { side ->
                                            onEvent(EditorUiEvent.AssignWinnerToSlot(selectedSlot.id, side))
                                        },
                                        onAdjustMomentSpeed = onAdjustSelectedSlot,
                                        onOverrideClip = { onOverrideWinnerClip(selectedSlot.id) },
                                    )
                                }
                            }

                            // 3. Transport Bar (timecode + F0, prev/play/next kick, +◆/◆ bookmark, Grid toggle)
                            EditorTransportBar(
                                currentFrame = state.currentFrame,
                                totalFrames = state.totalFrames,
                                fps = state.fpsInt,
                                isPlaying = state.isPlaying,
                                isOnBeat = state.isPlayheadOnBeat,
                                showGrid = state.showGrid,
                                onJumpPrevKick = { onEvent(EditorUiEvent.JumpKick(-1)) },
                                onTogglePlay = { onEvent(EditorUiEvent.TogglePlayback) },
                                onJumpNextKick = { onEvent(EditorUiEvent.JumpKick(1)) },
                                onToggleBeatAtPlayhead = { onEvent(EditorUiEvent.ToggleBeatAtPlayhead) },
                                onToggleGrid = { onEvent(EditorUiEvent.ToggleGrid) },
                            )

                            // 4. Optional non-modal live Tap-to-Sync strip
                            AnimatedVisibility(
                                visible = state.isTapSyncBarOpen,
                                enter = fadeIn(tween(motion.durationMs)) + expandVertically(tween(motion.durationMs)),
                                exit = fadeOut(tween(motion.durationMs)) + shrinkVertically(tween(motion.durationMs)),
                            ) {
                                LiveTapSyncBar(
                                    isPlaying = state.isPlaying,
                                    canUndo = state.tapSyncHistory.isNotEmpty(),
                                    onTogglePlayback = { onEvent(EditorUiEvent.TogglePlayback) },
                                    onTap = { onEvent(EditorUiEvent.TapSyncAtCurrentFrame) },
                                    onUndo = { onEvent(EditorUiEvent.UndoLastTapSync) },
                                    onClose = { onEvent(EditorUiEvent.SetTapSyncBarOpen(false)) },
                                )
                            }

                            // 5. Inertial Alight-Motion Timeline (adaptive height for 640dp..915dp screens)
                            TimelineCanvas(
                                slots = project?.slots.orEmpty(),
                                boxes = project?.boxes.orEmpty(),
                                beatMarkerFrames = state.beatMarkerFrames,
                                waveformPeaks = state.waveformPeaks,
                                currentFrameProvider = { latestCurrentFrame },
                                totalFrames = state.totalFrames,
                                fps = state.fpsInt,
                                selectedSlotId = state.selectedSlotId,
                                snapEnabled = state.snapEnabled,
                                zoom = state.timelineZoom,
                                isPlaying = state.isPlaying,
                                onScrubToFrame = { onEvent(EditorUiEvent.ScrubToFrame(it)) },
                                onSelectSlot = { onEvent(EditorUiEvent.SelectSlot(it)) },
                                onToggleSnap = { onEvent(EditorUiEvent.ToggleSnap) },
                                onZoomChange = { delta -> onEvent(EditorUiEvent.ChangeTimelineZoom(delta)) },
                                onScrubStateChanged = { scrubbing -> onEvent(EditorUiEvent.SetScrubbing(scrubbing)) },
                                timelineHeight = adaptiveTimelineHeight,
                            )
                        }
                    }
                }
            }
        }
    }

    when (state.activeSheet) {
        EditorActiveSheet.SYNC -> SyncSheet(
            detectedBpm = state.detectedBpm,
            sensitivity = state.beatSensitivity,
            beatMarkerFrames = state.beatMarkerFrames,
            waveformPeaks = state.waveformPeaks,
            currentFrame = state.currentFrame,
            totalFrames = state.totalFrames,
            fps = state.fpsInt,
            isPlaying = state.isPlaying,
            canUndoTap = state.tapSyncHistory.isNotEmpty(),
            onPickAudioForAutoSync = onPickAudioForSync,
            onSensitivityChange = { onEvent(EditorUiEvent.UpdateBeatSensitivity(it)) },
            onImportXmlOrAmproj = onPickBeatXmlOrAmproj,
            onTogglePlayback = { onEvent(EditorUiEvent.TogglePlayback) },
            onOpenLiveTapSync = { onEvent(EditorUiEvent.SetTapSyncBarOpen(true)) },
            onTapSync = { onEvent(EditorUiEvent.TapSyncAtCurrentFrame) },
            onUndoTapSync = { onEvent(EditorUiEvent.UndoLastTapSync) },
            onClearBeats = { onEvent(EditorUiEvent.ClearBeatMarkers) },
            onJumpToFrame = { onEvent(EditorUiEvent.ScrubToFrame(it)) },
            onNudgeMarker = { frame, delta -> onEvent(EditorUiEvent.NudgeBeatMarker(frame, delta)) },
            onRemoveMarker = { frame -> onEvent(EditorUiEvent.RemoveBeatMarker(frame)) },
            onDismiss = { onEvent(EditorUiEvent.DismissSheet) },
        )

        EditorActiveSheet.BOXES -> BoxSheet(
            boxes = project?.boxes.orEmpty(),
            selectedSlot = state.selectedSlot,
            fps = state.fpsInt,
            onCreateNewBox = onCreateNewBox,
            onAssignBoxToSlot = { slotId, boxId ->
                onEvent(EditorUiEvent.AssignBoxToSlot(slotId, boxId))
            },
            onReplaceBoxClip = onReplaceBoxClip,
            onAdjustBoxClip = onAdjustBoxClip,
            onAssignWinner = { slotId, side ->
                onEvent(EditorUiEvent.AssignWinnerToSlot(slotId, side))
            },
            onDismiss = { onEvent(EditorUiEvent.DismissSheet) },
        )

        EditorActiveSheet.NONE -> Unit
    }
}

@Composable
private fun WinnerContextBar(
    activeSide: BoxSide,
    onSelectSide: (BoxSide) -> Unit,
    onAdjustMomentSpeed: () -> Unit,
    onOverrideClip: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(TenshiSurface)
            .border(0.5.dp, TenshiBorder)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SidePill(
                label = "A",
                selected = activeSide == BoxSide.A,
                color = TenshiClipA,
                onClick = { onSelectSide(BoxSide.A) },
            )
            SidePill(
                label = "B",
                selected = activeSide == BoxSide.B,
                color = TenshiClipB,
                onClick = { onSelectSide(BoxSide.B) },
            )
        }
        Surface(
            color = TenshiSurfaceElevated,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier
                .weight(1f)
                .minimumInteractiveComponentSize()
                .heightIn(min = 38.dp)
                .border(1.dp, TenshiBorder, RoundedCornerShape(8.dp))
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onAdjustMomentSpeed),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp)) {
                Text(
                    text = "Ajustar mom./vel.",
                    style = MaterialTheme.typography.labelSmall,
                    color = TenshiTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
        Surface(
            color = TenshiSurfaceElevated,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier
                .weight(1f)
                .minimumInteractiveComponentSize()
                .heightIn(min = 38.dp)
                .border(1.dp, TenshiAccent.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onOverrideClip),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp)) {
                Text(
                    text = "Trocar só este",
                    style = MaterialTheme.typography.labelSmall,
                    color = TenshiAccent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun SidePill(
    label: String,
    selected: Boolean,
    color: Color,
    onClick: () -> Unit,
) {
    Surface(
        color = if (selected) color.copy(alpha = 0.22f) else TenshiSurfaceElevated,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .defaultMinSize(minWidth = 38.dp, minHeight = 38.dp)
            .border(1.dp, if (selected) color else color.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp)) {
            Text(
                text = label,
                style = TenshiMonoStyle.copy(fontWeight = FontWeight.Bold),
                color = color,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun EditorTransportBar(
    currentFrame: Long,
    totalFrames: Long,
    fps: Int,
    isPlaying: Boolean,
    isOnBeat: Boolean,
    showGrid: Boolean,
    onJumpPrevKick: () -> Unit,
    onTogglePlay: () -> Unit,
    onJumpNextKick: () -> Unit,
    onToggleBeatAtPlayhead: () -> Unit,
    onToggleGrid: () -> Unit,
) {
    val safeFps = fps.coerceAtLeast(30)
    val curSec = currentFrame.toDouble() / safeFps.toDouble()
    val totSec = totalFrames.toDouble() / safeFps.toDouble()
    val curText = "%02d:%05.2f".format((curSec / 60).toInt(), curSec % 60.0)
    val totText = "/ %02d:%05.2f".format((totSec / 60).toInt(), totSec % 60.0)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(TenshiSurface)
            .border(0.5.dp, TenshiBorder)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f, fill = false)) {
            Text(
                text = curText,
                style = TenshiMonoStyle.copy(fontWeight = FontWeight.SemiBold, fontSize = 11.5.sp),
                color = TenshiTextPrimary,
                maxLines = 1,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "F$currentFrame",
                    style = TenshiMonoStyle.copy(fontSize = 9.5.sp),
                    color = TenshiAccent,
                    maxLines = 1,
                )
                Text(
                    text = totText,
                    style = TenshiMonoStyle.copy(fontSize = 9.sp),
                    color = TenshiTextTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            IconButton(onClick = onJumpPrevKick, modifier = Modifier.size(44.dp)) {
                Icon(
                    imageVector = TenshiIcons.SkipPrevKick,
                    contentDescription = "Kick anterior",
                    tint = TenshiTextSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
            Surface(
                color = Color.White,
                shape = CircleShape,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .size(42.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onTogglePlay),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (isPlaying) TenshiIcons.PauseBars else Icons.Default.PlayArrow,
                        contentDescription = if (isPlaying) "Pausar" else "Reproduzir",
                        tint = TenshiBackground,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            IconButton(onClick = onJumpNextKick, modifier = Modifier.size(44.dp)) {
                Icon(
                    imageVector = TenshiIcons.SkipNextKick,
                    contentDescription = "Próximo kick",
                    tint = TenshiTextSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Surface(
                color = if (isOnBeat) TenshiAccent else TenshiAccent.copy(alpha = 0.12f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .defaultMinSize(minWidth = 40.dp, minHeight = 40.dp)
                    .border(1.dp, TenshiAccent.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onToggleBeatAtPlayhead),
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 9.dp)) {
                    Text(
                        text = if (isOnBeat) "◆" else "+◆",
                        style = TenshiMonoStyle.copy(fontWeight = FontWeight.Bold),
                        color = if (isOnBeat) TenshiOnAccent else TenshiAccent,
                        maxLines = 1,
                    )
                }
            }
            IconButton(onClick = onToggleGrid, modifier = Modifier.size(44.dp)) {
                Icon(
                    imageVector = TenshiIcons.GridThirds,
                    contentDescription = "Grade de terços",
                    tint = if (showGrid) TenshiAccent else TenshiTextSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun BottomToolAction(
    icon: ImageVector,
    label: String,
    accent: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tint = when {
        !enabled -> TenshiTextTertiary
        accent -> TenshiAccent
        else -> TenshiTextSecondary
    }
    Column(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            maxLines = 1,
        )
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
                    imageVector = if (isPlaying) TenshiIcons.PauseBars else Icons.Default.PlayArrow,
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
                    text = "BATIDA ◆",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = onUndo,
                enabled = canUndo,
            ) {
                Icon(
                    imageVector = TenshiIcons.Undo,
                    contentDescription = "Desfazer batida",
                    tint = if (canUndo) TenshiTextPrimary else TenshiTextTertiary,
                    modifier = Modifier.size(20.dp),
                )
            }
            TextButton(
                onClick = onClose,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Text("OK", maxLines = 1, softWrap = false)
            }
        }
    }
}

/**
 * Clean 3:4 or 4:5 WIS frame viewport (exclusively Top 50% / Bottom 50% on BoxSplit).
 * Zero text is ever burned onto the video frame; micro-legend renders cleanly OUTSIDE the video.
 */
@Composable
private fun CleanPreviewViewport(
    project: ProjectState?,
    selectedSlot: TimelineSlot?,
    renderState: PreviewRenderState,
    previewPlayer: PreviewPlayer?,
    showGrid: Boolean,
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

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            val availW = maxWidth
            val availH = maxHeight
            val fittedW = minOf(availW, availH * ratio)
            val fittedH = fittedW / ratio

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
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.Black)
                    .border(1.dp, TenshiBorder, RoundedCornerShape(6.dp))
                    .then(gestureModifier),
            ) {
                when (slotKind) {
                    is SlotKind.BoxSplit -> {
                        // Exclusively Top (50% Clip A) / Bottom (50% Clip B), zero seam
                        Column(modifier = Modifier.fillMaxSize()) {
                            paneA(
                                Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                renderState.isSlotAReady,
                                TenshiClipA.copy(alpha = 0.16f),
                            )
                            PreviewVideoPane(
                                previewPlayer = previewPlayer,
                                isSlotA = false,
                                isFrameReady = renderState.isSlotBReady,
                                placeholderColor = TenshiClipB.copy(alpha = 0.16f),
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                            )
                        }
                    }

                    is SlotKind.Winner -> {
                        paneA(
                            Modifier.fillMaxSize(),
                            renderState.isSlotAReady,
                            if (slotKind.side == BoxSide.A) {
                                TenshiClipA.copy(alpha = 0.20f)
                            } else {
                                TenshiClipB.copy(alpha = 0.20f)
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
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TenshiAccent,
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
                                    text = "Toque em Caixas abaixo para selecionar Clip A (Cima) e Clip B (Baixo).",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = TenshiTextSecondary,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                }

                // Optional Rule-of-Thirds Grid overlay (never exported)
                if (showGrid) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val gridColor = Color.White.copy(alpha = 0.22f)
                        val thirdW = size.width / 3f
                        val thirdH = size.height / 3f
                        drawLine(gridColor, Offset(thirdW, 0f), Offset(thirdW, size.height), 1f)
                        drawLine(gridColor, Offset(thirdW * 2f, 0f), Offset(thirdW * 2f, size.height), 1f)
                        drawLine(gridColor, Offset(0f, thirdH), Offset(size.width, thirdH), 1f)
                        drawLine(gridColor, Offset(0f, thirdH * 2f), Offset(size.width, thirdH * 2f), 1f)
                    }
                }
            }
        }

        // Micro-legend OUTSIDE video frame
        Spacer(modifier = Modifier.height(4.dp))
        val (dotColor, badgeText, rightHint) = when (slotKind) {
            is SlotKind.BoxSplit -> {
                val boxName = project?.boxes?.firstOrNull { it.id == slotKind.boxId }?.name?.uppercase()
                    ?: "CAIXA 1"
                Triple(TenshiAccent, "$boxName · CIMA / BAIXO", "50% / 50% · 90°")
            }
            is SlotKind.Winner -> {
                val side = if (slotKind.side == BoxSide.A) "A (CIMA)" else "B (BAIXO)"
                val color = if (slotKind.side == BoxSide.A) TenshiClipA else TenshiClipB
                val speedText = if (abs(slotKind.speed - 1f) > 0.02f) " · %.2fx".format(slotKind.speed) else ""
                Triple(color, "VENCEDOR $side$speedText", "Pince p/ enquadrar")
            }
            null -> Triple(TenshiTextTertiary, "SEM CAIXA ATIVA", "3:4 / 4:5")
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                color = TenshiSurface,
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier
                    .weight(1f, fill = false)
                    .border(1.dp, TenshiBorder, RoundedCornerShape(6.dp)),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(dotColor),
                    )
                    Text(
                        text = badgeText,
                        style = TenshiMonoStyle.copy(fontSize = 10.sp),
                        color = TenshiTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(modifier = Modifier.weight(0.01f))
            Text(
                text = rightHint,
                style = TenshiMonoStyle.copy(fontSize = 9.5.sp),
                color = TenshiTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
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
