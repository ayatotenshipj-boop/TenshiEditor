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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tenshieditor.app.data.PreviewQuality
import com.tenshieditor.app.media.ActivePreviewPaneMode
import com.tenshieditor.app.media.DeviceVideoRepository
import com.tenshieditor.app.media.PreviewPlayer
import com.tenshieditor.app.media.PreviewProxyManager
import com.tenshieditor.app.media.PreviewRenderState
import com.tenshieditor.app.ui.theme.LocalTenshiMotion
import com.tenshieditor.app.ui.theme.TenshiAccent
import com.tenshieditor.app.ui.theme.TenshiBackground
import com.tenshieditor.app.ui.theme.TenshiBorder
import com.tenshieditor.app.ui.theme.TenshiClipA
import com.tenshieditor.app.ui.theme.TenshiClipB
import com.tenshieditor.app.ui.theme.TenshiIcons
import com.tenshieditor.app.ui.theme.TenshiNumericStyle
import com.tenshieditor.app.ui.theme.TenshiOnAccent
import com.tenshieditor.app.ui.theme.TenshiSurface
import com.tenshieditor.app.ui.theme.TenshiSurfaceElevated
import com.tenshieditor.app.ui.theme.TenshiTextPrimary
import com.tenshieditor.app.ui.theme.TenshiTextSecondary
import com.tenshieditor.app.ui.theme.TenshiTextTertiary
import com.tenshieditor.core.AspectRatio
import com.tenshieditor.core.AudioSegment
import com.tenshieditor.core.BoxSide
import com.tenshieditor.core.ClipBox
import com.tenshieditor.core.CropTransform
import com.tenshieditor.core.ProjectState
import com.tenshieditor.core.SlotKind
import com.tenshieditor.core.TimelineSlot
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.abs

@Composable
fun EditorRoute(
    projectId: String,
    viewModel: EditorViewModel,
    proxyManager: PreviewProxyManager,
    previewQuality: PreviewQuality,
    onBack: () -> Unit,
    onPickAudioForSync: () -> Unit,
    onExtractAudioFromVideo: () -> Unit = {},
    onPickBeatXmlOrAmproj: () -> Unit,
    onCreateNewBox: () -> Unit,
    onReplaceBoxClip: (boxId: String, side: BoxSide) -> Unit,
    onAdjustBoxClip: (boxId: String, side: BoxSide) -> Unit,
    onAdjustSelectedSlot: () -> Unit,
    onOverrideWinnerClip: (slotId: String) -> Unit,
    onAddFreeClip: () -> Unit = {},
    onReplaceFreeClip: (slotId: String) -> Unit = {},
    onStartExport: (ProjectState) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val view = LocalView.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val previewPlayer = remember(context, proxyManager) {
        PreviewPlayer(
            context = context,
            onLifecyclePaused = { viewModel.onEvent(EditorUiEvent.PausePlayback) },
            onProxyFailed = { brokenUri -> proxyManager.reportProxyBroken(brokenUri) },
        )
    }
    val renderState by previewPlayer.renderState.collectAsStateWithLifecycle()
    val proxyMap by proxyManager.proxies.collectAsStateWithLifecycle()
    val isBuildingProxies by proxyManager.isBuilding.collectAsStateWithLifecycle()

    // Extract & cache lightweight video filmstrip frames + low-res 30fps preview proxies.
    val referencedClips = remember(state.project?.boxes, state.project?.slots) {
        val proj = state.project ?: return@remember emptyList<Pair<String, Long>>()
        val map = LinkedHashMap<String, Long>()
        proj.boxes.forEach { box ->
            if (box.clipA.uri.isNotBlank()) map.putIfAbsent(box.clipA.uri, box.clipA.durationUs)
            if (box.clipB.uri.isNotBlank()) map.putIfAbsent(box.clipB.uri, box.clipB.durationUs)
        }
        proj.slots.forEach { slot ->
            when (val k = slot.kind) {
                is SlotKind.Winner -> {
                    val override = k.overrideClip
                    if (override != null && override.uri.isNotBlank()) {
                        map.putIfAbsent(override.uri, override.durationUs)
                    }
                }
                is SlotKind.Clip -> {
                    if (k.clip.uri.isNotBlank()) {
                        map.putIfAbsent(k.clip.uri, k.clip.durationUs)
                    }
                }
                is SlotKind.BoxSplit -> Unit
            }
        }
        map.entries.map { it.key to it.value }
    }
    var clipThumbnails by remember { mutableStateOf<Map<String, List<ImageBitmap>>>(emptyMap()) }

    LaunchedEffect(referencedClips, previewQuality) {
        if (referencedClips.isNotEmpty()) {
            proxyManager.ensureProxies(referencedClips, previewQuality)
        }
    }

    LaunchedEffect(proxyMap, previewPlayer) {
        previewPlayer.updateProxyMap(proxyMap)
    }

    LaunchedEffect(referencedClips) {
        if (referencedClips.isEmpty()) {
            clipThumbnails = emptyMap()
            return@LaunchedEffect
        }
        val updated = LinkedHashMap(clipThumbnails)
        for ((uri, durUs) in referencedClips) {
            if (!updated.containsKey(uri)) {
                val strip = DeviceVideoRepository.loadTimelineFilmstrip(context, uri, durUs, count = 8)
                if (strip.isNotEmpty()) {
                    updated[uri] = strip
                    clipThumbnails = LinkedHashMap(updated)
                }
            }
        }
    }

    LaunchedEffect(state.isPlaying, proxyManager) {
        if (state.isPlaying) {
            proxyManager.pauseForPlayback()
        } else {
            proxyManager.resumeAfterPlayback()
        }
    }

    DisposableEffect(proxyManager) {
        onDispose {
            proxyManager.resumeAfterPlayback()
        }
    }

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
        val playerStateFlow = viewModel.state
            .map { s ->
                PlayerSyncSnapshot(
                    project = s.project,
                    slot = s.selectedSlot,
                    fps = s.fpsInt,
                    isPlaying = s.isPlaying,
                    isScrubbing = s.isScrubbing,
                )
            }
            .distinctUntilChanged()

        combine(playerStateFlow, viewModel.playheadFrame) { snap, frame -> snap to frame }
            .collect { (snap, frame) ->
                previewPlayer.syncToFrame(
                    project = snap.project,
                    slot = snap.slot,
                    currentFrame = frame,
                    fps = snap.fps,
                    isPlaying = snap.isPlaying,
                    isScrubbing = snap.isScrubbing,
                )
                previewPlayer.syncAudioToFrame(
                    project = snap.project,
                    currentFrame = frame,
                    fps = snap.fps,
                    isPlaying = snap.isPlaying,
                )
            }
    }

    val latestState by rememberUpdatedState(state)
    LaunchedEffect(state.isPlaying, state.project?.audioUri, state.fpsInt) {
        if (state.isPlaying) {
            val fps = state.fpsInt.coerceAtLeast(30)
            val startFrame = viewModel.playheadFrame.value
            previewPlayer.syncAudioToFrame(
                project = latestState.project,
                currentFrame = startFrame,
                fps = fps,
                isPlaying = true,
            )
            val startClockNanos = SystemClock.elapsedRealtimeNanos()
            while (latestState.isPlaying) {
                withFrameNanos { }
                if (!latestState.isPlaying) break
                val elapsedNs = (SystemClock.elapsedRealtimeNanos() - startClockNanos).coerceAtLeast(0L)
                val nextFrame = startFrame + (elapsedNs * fps) / 1_000_000_000L
                if (nextFrame >= latestState.totalFrames - 1L) {
                    viewModel.onEvent(EditorUiEvent.AdvancePlaybackFrame(0L))
                    viewModel.onEvent(EditorUiEvent.PausePlayback)
                    break
                } else if (nextFrame != viewModel.playheadFrame.value) {
                    viewModel.onEvent(EditorUiEvent.AdvancePlaybackFrame(nextFrame))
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
        playheadFrameFlow = viewModel.playheadFrame,
        renderState = renderState,
        isOptimizingPreview = isBuildingProxies,
        clipThumbnails = clipThumbnails,
        previewPlayer = previewPlayer,
        snackbarHostState = snackbarHostState,
        onBack = onBack,
        onEvent = viewModel::onEvent,
        onPickAudioForSync = onPickAudioForSync,
        onExtractAudioFromVideo = onExtractAudioFromVideo,
        onPickBeatXmlOrAmproj = onPickBeatXmlOrAmproj,
        onCreateNewBox = onCreateNewBox,
        onReplaceBoxClip = onReplaceBoxClip,
        onAdjustBoxClip = onAdjustBoxClip,
        onAdjustSelectedSlot = onAdjustSelectedSlot,
        onOverrideWinnerClip = onOverrideWinnerClip,
        onAddFreeClip = onAddFreeClip,
        onReplaceFreeClip = onReplaceFreeClip,
        modifier = modifier,
    )
}

private data class PlayerSyncSnapshot(
    val project: ProjectState?,
    val slot: TimelineSlot?,
    val fps: Int,
    val isPlaying: Boolean,
    val isScrubbing: Boolean,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreenContent(
    state: EditorUiState,
    playheadFrameFlow: StateFlow<Long>,
    renderState: PreviewRenderState,
    isOptimizingPreview: Boolean = false,
    clipThumbnails: Map<String, List<ImageBitmap>>,
    previewPlayer: PreviewPlayer?,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onEvent: (EditorUiEvent) -> Unit,
    onPickAudioForSync: () -> Unit,
    onExtractAudioFromVideo: () -> Unit = {},
    onPickBeatXmlOrAmproj: () -> Unit,
    onCreateNewBox: () -> Unit,
    onReplaceBoxClip: (boxId: String, side: BoxSide) -> Unit,
    onAdjustBoxClip: (boxId: String, side: BoxSide) -> Unit,
    onAdjustSelectedSlot: () -> Unit,
    onOverrideWinnerClip: (slotId: String) -> Unit,
    onAddFreeClip: () -> Unit = {},
    onReplaceFreeClip: (slotId: String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val project = state.project
    val latestProject by rememberUpdatedState(project)
    val motion = LocalTenshiMotion.current
    var quickAddMenuOpen by remember { mutableStateOf(false) }
    var audioMenuOpen by remember { mutableStateOf(false) }

    val handleWinnerCropCommit = remember(previewPlayer, onEvent) {
        { slotId: String, crop: CropTransform ->
            previewPlayer?.updateWinnerCropLive(crop)
            val isFreeClip = latestProject?.slots?.firstOrNull { it.id == slotId }?.kind is SlotKind.Clip
            if (isFreeClip) {
                onEvent(EditorUiEvent.UpdateClipCrop(slotId, crop))
            } else {
                onEvent(EditorUiEvent.UpdateWinnerCrop(slotId, crop))
            }
        }
    }
    val handleResetWinnerCrop = remember(previewPlayer, onEvent) {
        { slotId: String ->
            previewPlayer?.updateWinnerCropLive(CropTransform(1f, 0f, 0f))
            val isFreeClip = latestProject?.slots?.firstOrNull { it.id == slotId }?.kind is SlotKind.Clip
            if (isFreeClip) {
                onEvent(EditorUiEvent.ResetClipCrop(slotId))
            } else {
                onEvent(EditorUiEvent.ResetWinnerCrop(slotId))
            }
        }
    }
    val handleBoxCropCommit = remember(previewPlayer, onEvent) {
        { boxId: String, side: BoxSide, cropX: Float, cropY: Float, scale: Float ->
            previewPlayer?.updateBoxCropLive(side, cropX, cropY, scale)
            onEvent(EditorUiEvent.UpdateBoxCrop(boxId, side, cropX, cropY, scale))
        }
    }
    val handleResetBoxCrop = remember(previewPlayer, onEvent) {
        { boxId: String ->
            previewPlayer?.updateBoxCropLive(BoxSide.A, 0f, 0f, 1f)
            previewPlayer?.updateBoxCropLive(BoxSide.B, 0f, 0f, 1f)
            onEvent(EditorUiEvent.ResetBoxCrop(boxId))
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
                    IconButton(
                        onClick = { onEvent(EditorUiEvent.Redo) },
                        enabled = state.canRedo,
                    ) {
                        Icon(
                            imageVector = TenshiIcons.Redo,
                            contentDescription = "Refazer",
                            tint = if (state.canRedo) TenshiTextPrimary else TenshiTextTertiary,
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
            // Clean Bottom Toolbar: Áudio, Sincronia, Caixas, Ajustar, + Quick Add
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(TenshiSurface)
                    .border(0.5.dp, TenshiBorder)
                    .navigationBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    BottomToolAction(
                        icon = TenshiIcons.MusicNote,
                        label = "Áudio",
                        accent = !state.hasAudio,
                        enabled = project != null,
                        onClick = { audioMenuOpen = true },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    DropdownMenu(
                        expanded = audioMenuOpen,
                        onDismissRequest = { audioMenuOpen = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Escolher música (MP3/WAV)") },
                            onClick = {
                                audioMenuOpen = false
                                onPickAudioForSync()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Extrair áudio de vídeo", color = TenshiAccent) },
                            onClick = {
                                audioMenuOpen = false
                                onExtractAudioFromVideo()
                            },
                        )
                    }
                }
                BottomToolAction(
                    icon = TenshiIcons.SyncWaveform,
                    label = "Batidas",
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
                    icon = TenshiIcons.SplitScissors,
                    label = if (state.selectedAudioSegmentId != null) "Cortar som" else "Dividir",
                    accent = state.selectedAudioSegmentId != null,
                    enabled = project != null && (project.slots.isNotEmpty() || state.selectedAudioSegmentId != null),
                    onClick = { onEvent(EditorUiEvent.SplitAtPlayhead) },
                    modifier = Modifier.weight(1f),
                )
                BottomToolAction(
                    icon = TenshiIcons.AdjustClock,
                    label = "Ajustar",
                    accent = state.hasAudio && project?.slots?.isNotEmpty() == true,
                    enabled = project != null && project.slots.isNotEmpty(),
                    onClick = onAdjustSelectedSlot,
                    modifier = Modifier.weight(1f),
                )

                Box(modifier = Modifier.padding(start = 4.dp)) {
                    Surface(
                        color = TenshiAccent,
                        shape = CircleShape,
                        modifier = Modifier
                            .size(46.dp)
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
                        val repeatBox = state.activeRepeatBox
                        val winnerBox = state.activeWinnerSourceBox
                        if (repeatBox != null) {
                            if (state.hasUnfilledBeatSpace) {
                                DropdownMenuItem(
                                    text = { Text("+ Próx. batida (${repeatBox.name})", color = TenshiAccent) },
                                    onClick = {
                                        quickAddMenuOpen = false
                                        onEvent(EditorUiEvent.AppendNextBeatSlotWithBox(repeatBox.id))
                                    },
                                )
                                DropdownMenuItem(
                                    text = {
                                        val label = winnerBox?.let { "+ Próx. Vencedor A (${it.name})" } ?: "+ Próx. Vencedor A"
                                        Text(label, color = TenshiClipA)
                                    },
                                    onClick = {
                                        quickAddMenuOpen = false
                                        onEvent(EditorUiEvent.AppendNextBeatSlotWithWinner(BoxSide.A))
                                    },
                                )
                                DropdownMenuItem(
                                    text = {
                                        val label = winnerBox?.let { "+ Próx. Vencedor B (${it.name})" } ?: "+ Próx. Vencedor B"
                                        Text(label, color = TenshiClipB)
                                    },
                                    onClick = {
                                        quickAddMenuOpen = false
                                        onEvent(EditorUiEvent.AppendNextBeatSlotWithWinner(BoxSide.B))
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Preencher resto com ${repeatBox.name}", color = TenshiTextSecondary) },
                                    onClick = {
                                        quickAddMenuOpen = false
                                        onEvent(EditorUiEvent.FillRemainingBeatsWithBox(repeatBox.id))
                                    },
                                )
                                HorizontalDivider(color = TenshiBorder)
                            }
                            DropdownMenuItem(
                                text = { Text("Repetir ${repeatBox.name}") },
                                onClick = {
                                    quickAddMenuOpen = false
                                    val slot = state.selectedSlot
                                    if (slot != null) {
                                        onEvent(EditorUiEvent.AssignBoxToSlot(slot.id, repeatBox.id))
                                    } else {
                                        onCreateNewBox()
                                    }
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    val label = winnerBox?.let { "Vencedor A (${it.name})" } ?: "Vencedor A"
                                    Text(label, color = TenshiClipA)
                                },
                                onClick = {
                                    quickAddMenuOpen = false
                                    state.selectedSlot?.let {
                                        onEvent(EditorUiEvent.AssignWinnerToSlot(it.id, BoxSide.A))
                                    }
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    val label = winnerBox?.let { "Vencedor B (${it.name})" } ?: "Vencedor B"
                                    Text(label, color = TenshiClipB)
                                },
                                onClick = {
                                    quickAddMenuOpen = false
                                    state.selectedSlot?.let {
                                        onEvent(EditorUiEvent.AssignWinnerToSlot(it.id, BoxSide.B))
                                    }
                                },
                            )
                            HorizontalDivider(color = TenshiBorder)
                            DropdownMenuItem(
                                text = { Text("+ Nova Caixa", color = TenshiAccent) },
                                onClick = {
                                    quickAddMenuOpen = false
                                    onCreateNewBox()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("+ Vídeo livre", color = TenshiTextPrimary) },
                                onClick = {
                                    quickAddMenuOpen = false
                                    onAddFreeClip()
                                },
                            )
                        } else {
                            DropdownMenuItem(
                                text = { Text("+ Criar Caixa 1", color = TenshiAccent) },
                                onClick = {
                                    quickAddMenuOpen = false
                                    onCreateNewBox()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("+ Vídeo livre (sem música/XML)", color = TenshiTextPrimary) },
                                onClick = {
                                    quickAddMenuOpen = false
                                    onAddFreeClip()
                                },
                            )
                        }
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
                val selectedAudioSegment = state.selectedAudioSegment
                val boxSlotKind = if (selectedAudioSegment == null) selectedSlot?.kind as? SlotKind.BoxSplit else null
                val winnerSlotKind = if (selectedAudioSegment == null) selectedSlot?.kind as? SlotKind.Winner else null
                val freeClipSlotKind = if (selectedAudioSegment == null) selectedSlot?.kind as? SlotKind.Clip else null

                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    val isLandscapeCompact = maxWidth > maxHeight && maxHeight < 440.dp
                    val adaptiveTimelineHeight = when {
                        isLandscapeCompact -> (maxHeight * 0.60f).coerceIn(146.dp, 196.dp)
                        maxHeight < 480.dp -> if (state.isTapSyncBarOpen) 148.dp else 168.dp
                        maxHeight < 560.dp -> if (state.isTapSyncBarOpen) 168.dp else 192.dp
                        else -> 216.dp
                    }

                    if (isLandscapeCompact) {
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
                                onWinnerCropCommitted = handleWinnerCropCommit,
                                onResetWinnerCrop = handleResetWinnerCrop,
                                onBoxCropCommitted = handleBoxCropCommit,
                                onResetBoxCrop = handleResetBoxCrop,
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
                                    visible = selectedAudioSegment != null,
                                    enter = fadeIn(tween(motion.durationMs)) + expandVertically(tween(motion.durationMs)),
                                    exit = fadeOut(tween(motion.durationMs)) + shrinkVertically(tween(motion.durationMs)),
                                ) {
                                    if (selectedAudioSegment != null) {
                                        AudioContextBar(
                                            isMuted = selectedAudioSegment.muted,
                                            onSplit = { onEvent(EditorUiEvent.SplitAudioAtPlayhead) },
                                            onToggleMute = { onEvent(EditorUiEvent.ToggleAudioSegmentMute(selectedAudioSegment.id)) },
                                            onDelete = { onEvent(EditorUiEvent.DeleteAudioSegmentRipple(selectedAudioSegment.id)) },
                                            onDone = { onEvent(EditorUiEvent.SelectAudioSegment(null)) },
                                        )
                                    }
                                }
                                AnimatedVisibility(
                                    visible = selectedSlot != null && boxSlotKind != null,
                                    enter = fadeIn(tween(motion.durationMs)) + expandVertically(tween(motion.durationMs)),
                                    exit = fadeOut(tween(motion.durationMs)) + shrinkVertically(tween(motion.durationMs)),
                                ) {
                                    if (selectedSlot != null && boxSlotKind != null) {
                                        BoxContextBar(
                                            onAdjustA = { onAdjustBoxClip(boxSlotKind.boxId, BoxSide.A) },
                                            onAdjustB = { onAdjustBoxClip(boxSlotKind.boxId, BoxSide.B) },
                                            onInvertSides = { onEvent(EditorUiEvent.InvertBoxSides(boxSlotKind.boxId)) },
                                            onOpenBoxes = { onEvent(EditorUiEvent.OpenSheet(EditorActiveSheet.BOXES)) },
                                            onSetWinnerA = { onEvent(EditorUiEvent.AssignWinnerToSlot(selectedSlot.id, BoxSide.A)) },
                                            onSetWinnerB = { onEvent(EditorUiEvent.AssignWinnerToSlot(selectedSlot.id, BoxSide.B)) },
                                            onDelete = { onEvent(EditorUiEvent.DeleteSelectedSlot) },
                                        )
                                    }
                                }
                                AnimatedVisibility(
                                    visible = selectedSlot != null && winnerSlotKind != null,
                                    enter = fadeIn(tween(motion.durationMs)) + expandVertically(tween(motion.durationMs)),
                                    exit = fadeOut(tween(motion.durationMs)) + shrinkVertically(tween(motion.durationMs)),
                                ) {
                                    if (selectedSlot != null && winnerSlotKind != null) {
                                        WinnerContextBar(
                                            activeSide = winnerSlotKind.side,
                                            isMuted = winnerSlotKind.muted,
                                            hasOverrideClip = winnerSlotKind.overrideClip != null || !winnerSlotKind.inheritTiming,
                                            onSelectSide = { side ->
                                                onEvent(EditorUiEvent.AssignWinnerToSlot(selectedSlot.id, side))
                                            },
                                            onToggleMute = { onEvent(EditorUiEvent.ToggleSelectedSlotMute) },
                                            onAdjustMomentSpeed = onAdjustSelectedSlot,
                                            onOverrideClip = { onOverrideWinnerClip(selectedSlot.id) },
                                            onClearOverride = { onEvent(EditorUiEvent.ClearWinnerOverride(selectedSlot.id)) },
                                            onDelete = { onEvent(EditorUiEvent.DeleteSelectedSlot) },
                                        )
                                    }
                                }
                                AnimatedVisibility(
                                    visible = selectedSlot != null && freeClipSlotKind != null,
                                    enter = fadeIn(tween(motion.durationMs)) + expandVertically(tween(motion.durationMs)),
                                    exit = fadeOut(tween(motion.durationMs)) + shrinkVertically(tween(motion.durationMs)),
                                ) {
                                    if (selectedSlot != null && freeClipSlotKind != null) {
                                        ClipContextBar(
                                            isMuted = freeClipSlotKind.muted,
                                            onToggleMute = { onEvent(EditorUiEvent.ToggleSelectedSlotMute) },
                                            onAdjustMomentSpeed = onAdjustSelectedSlot,
                                            onReplaceClip = { onReplaceFreeClip(selectedSlot.id) },
                                            onDuplicate = { onEvent(EditorUiEvent.DuplicateSelectedSlot) },
                                            onDelete = { onEvent(EditorUiEvent.DeleteSelectedSlot) },
                                        )
                                    }
                                }
                                EditorTransportBar(
                                    playheadFrameFlow = playheadFrameFlow,
                                    fps = state.fpsInt,
                                    isPlaying = state.isPlaying,
                                    hasAudio = state.hasAudio,
                                    beatMarkerFrames = state.beatMarkerFrames,
                                    showGrid = state.showGrid,
                                    onNudgeFrame = { delta -> onEvent(EditorUiEvent.NudgeFrame(delta)) },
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
                                PlayheadAwareTimelineCanvas(
                                    playheadFrameFlow = playheadFrameFlow,
                                    slots = project?.slots.orEmpty(),
                                    boxes = project?.boxes.orEmpty(),
                                    clipThumbnails = clipThumbnails,
                                    hasAudio = state.hasAudio,
                                    beatMarkerFrames = if (state.hasAudio) state.beatMarkerFrames else emptyList(),
                                    waveformPeaks = if (state.hasAudio) state.waveformPeaks else emptyList(),
                                    totalFrames = state.totalFrames,
                                    fps = state.fpsInt,
                                    selectedSlotId = state.selectedSlotId,
                                    snapEnabled = state.snapEnabled,
                                    zoom = state.timelineZoom,
                                    trimMode = state.trimMode,
                                    isPlaying = state.isPlaying,
                                    onScrubToFrame = { onEvent(EditorUiEvent.ScrubToFrame(it)) },
                                    onSelectSlot = { onEvent(EditorUiEvent.SelectSlot(it)) },
                                    onToggleSnap = { onEvent(EditorUiEvent.ToggleSnap) },
                                    onToggleTrimMode = { onEvent(EditorUiEvent.ToggleTrimMode) },
                                    onZoomChange = { delta -> onEvent(EditorUiEvent.ChangeTimelineZoom(delta)) },
                                    onZoomSet = { z -> onEvent(EditorUiEvent.SetTimelineZoom(z)) },
                                    onTrimSlotRipple = { id, isStart, delta ->
                                        onEvent(EditorUiEvent.TrimSlotRipple(id, isStart, delta))
                                    },
                                    onTrimSlotRoll = { leftId, boundary ->
                                        onEvent(EditorUiEvent.TrimSlotRoll(leftId, boundary))
                                    },
                                    onScrubStateChanged = { scrubbing -> onEvent(EditorUiEvent.SetScrubbing(scrubbing)) },
                                    onAddAudio = onPickAudioForSync,
                                    audioSegments = state.effectiveAudioSegments,
                                    audioDurationUs = project?.audioDurationUs ?: 0L,
                                    selectedAudioSegmentId = state.selectedAudioSegmentId,
                                    onSelectAudioSegment = { segId -> onEvent(EditorUiEvent.SelectAudioSegment(segId)) },
                                    onTrimAudioSegmentRipple = { segId, isStart, delta ->
                                        onEvent(EditorUiEvent.TrimAudioSegmentRipple(segId, isStart, delta))
                                    },
                                    isOptimizingPreview = isOptimizingPreview,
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
                            CleanPreviewViewport(
                                project = project,
                                selectedSlot = selectedSlot,
                                renderState = renderState,
                                previewPlayer = previewPlayer,
                                showGrid = state.showGrid,
                                onWinnerCropCommitted = handleWinnerCropCommit,
                                onResetWinnerCrop = handleResetWinnerCrop,
                                onBoxCropCommitted = handleBoxCropCommit,
                                onResetBoxCrop = handleResetBoxCrop,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 12.dp, vertical = 4.dp),
                            )

                            AnimatedVisibility(
                                visible = selectedAudioSegment != null,
                                enter = fadeIn(tween(motion.durationMs)) + expandVertically(tween(motion.durationMs)),
                                exit = fadeOut(tween(motion.durationMs)) + shrinkVertically(tween(motion.durationMs)),
                            ) {
                                if (selectedAudioSegment != null) {
                                    AudioContextBar(
                                        isMuted = selectedAudioSegment.muted,
                                        onSplit = { onEvent(EditorUiEvent.SplitAudioAtPlayhead) },
                                        onToggleMute = { onEvent(EditorUiEvent.ToggleAudioSegmentMute(selectedAudioSegment.id)) },
                                        onDelete = { onEvent(EditorUiEvent.DeleteAudioSegmentRipple(selectedAudioSegment.id)) },
                                        onDone = { onEvent(EditorUiEvent.SelectAudioSegment(null)) },
                                    )
                                }
                            }

                            AnimatedVisibility(
                                visible = selectedSlot != null && boxSlotKind != null,
                                enter = fadeIn(tween(motion.durationMs)) + expandVertically(tween(motion.durationMs)),
                                exit = fadeOut(tween(motion.durationMs)) + shrinkVertically(tween(motion.durationMs)),
                            ) {
                                if (selectedSlot != null && boxSlotKind != null) {
                                    BoxContextBar(
                                        onAdjustA = { onAdjustBoxClip(boxSlotKind.boxId, BoxSide.A) },
                                        onAdjustB = { onAdjustBoxClip(boxSlotKind.boxId, BoxSide.B) },
                                        onInvertSides = { onEvent(EditorUiEvent.InvertBoxSides(boxSlotKind.boxId)) },
                                        onOpenBoxes = { onEvent(EditorUiEvent.OpenSheet(EditorActiveSheet.BOXES)) },
                                        onSetWinnerA = { onEvent(EditorUiEvent.AssignWinnerToSlot(selectedSlot.id, BoxSide.A)) },
                                        onSetWinnerB = { onEvent(EditorUiEvent.AssignWinnerToSlot(selectedSlot.id, BoxSide.B)) },
                                        onDelete = { onEvent(EditorUiEvent.DeleteSelectedSlot) },
                                    )
                                }
                            }

                            AnimatedVisibility(
                                visible = selectedSlot != null && winnerSlotKind != null,
                                enter = fadeIn(tween(motion.durationMs)) + expandVertically(tween(motion.durationMs)),
                                exit = fadeOut(tween(motion.durationMs)) + shrinkVertically(tween(motion.durationMs)),
                            ) {
                                if (selectedSlot != null && winnerSlotKind != null) {
                                    WinnerContextBar(
                                        activeSide = winnerSlotKind.side,
                                        isMuted = winnerSlotKind.muted,
                                        hasOverrideClip = winnerSlotKind.overrideClip != null || !winnerSlotKind.inheritTiming,
                                        onSelectSide = { side ->
                                            onEvent(EditorUiEvent.AssignWinnerToSlot(selectedSlot.id, side))
                                        },
                                        onToggleMute = { onEvent(EditorUiEvent.ToggleSelectedSlotMute) },
                                        onAdjustMomentSpeed = onAdjustSelectedSlot,
                                        onOverrideClip = { onOverrideWinnerClip(selectedSlot.id) },
                                        onClearOverride = { onEvent(EditorUiEvent.ClearWinnerOverride(selectedSlot.id)) },
                                        onDelete = { onEvent(EditorUiEvent.DeleteSelectedSlot) },
                                    )
                                }
                            }

                            AnimatedVisibility(
                                visible = selectedSlot != null && freeClipSlotKind != null,
                                enter = fadeIn(tween(motion.durationMs)) + expandVertically(tween(motion.durationMs)),
                                exit = fadeOut(tween(motion.durationMs)) + shrinkVertically(tween(motion.durationMs)),
                            ) {
                                if (selectedSlot != null && freeClipSlotKind != null) {
                                    ClipContextBar(
                                        isMuted = freeClipSlotKind.muted,
                                        onToggleMute = { onEvent(EditorUiEvent.ToggleSelectedSlotMute) },
                                        onAdjustMomentSpeed = onAdjustSelectedSlot,
                                        onReplaceClip = { onReplaceFreeClip(selectedSlot.id) },
                                        onDuplicate = { onEvent(EditorUiEvent.DuplicateSelectedSlot) },
                                        onDelete = { onEvent(EditorUiEvent.DeleteSelectedSlot) },
                                    )
                                }
                            }

                            EditorTransportBar(
                                playheadFrameFlow = playheadFrameFlow,
                                fps = state.fpsInt,
                                isPlaying = state.isPlaying,
                                hasAudio = state.hasAudio,
                                beatMarkerFrames = state.beatMarkerFrames,
                                showGrid = state.showGrid,
                                onNudgeFrame = { delta -> onEvent(EditorUiEvent.NudgeFrame(delta)) },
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

                            PlayheadAwareTimelineCanvas(
                                playheadFrameFlow = playheadFrameFlow,
                                slots = project?.slots.orEmpty(),
                                boxes = project?.boxes.orEmpty(),
                                clipThumbnails = clipThumbnails,
                                hasAudio = state.hasAudio,
                                beatMarkerFrames = if (state.hasAudio) state.beatMarkerFrames else emptyList(),
                                waveformPeaks = if (state.hasAudio) state.waveformPeaks else emptyList(),
                                totalFrames = state.totalFrames,
                                fps = state.fpsInt,
                                selectedSlotId = state.selectedSlotId,
                                snapEnabled = state.snapEnabled,
                                zoom = state.timelineZoom,
                                trimMode = state.trimMode,
                                isPlaying = state.isPlaying,
                                onScrubToFrame = { onEvent(EditorUiEvent.ScrubToFrame(it)) },
                                onSelectSlot = { onEvent(EditorUiEvent.SelectSlot(it)) },
                                onToggleSnap = { onEvent(EditorUiEvent.ToggleSnap) },
                                onToggleTrimMode = { onEvent(EditorUiEvent.ToggleTrimMode) },
                                onZoomChange = { delta -> onEvent(EditorUiEvent.ChangeTimelineZoom(delta)) },
                                onZoomSet = { z -> onEvent(EditorUiEvent.SetTimelineZoom(z)) },
                                onTrimSlotRipple = { id, isStart, delta ->
                                    onEvent(EditorUiEvent.TrimSlotRipple(id, isStart, delta))
                                },
                                onTrimSlotRoll = { leftId, boundary ->
                                    onEvent(EditorUiEvent.TrimSlotRoll(leftId, boundary))
                                },
                                onScrubStateChanged = { scrubbing -> onEvent(EditorUiEvent.SetScrubbing(scrubbing)) },
                                onAddAudio = onPickAudioForSync,
                                audioSegments = state.effectiveAudioSegments,
                                audioDurationUs = project?.audioDurationUs ?: 0L,
                                selectedAudioSegmentId = state.selectedAudioSegmentId,
                                onSelectAudioSegment = { segId -> onEvent(EditorUiEvent.SelectAudioSegment(segId)) },
                                onTrimAudioSegmentRipple = { segId, isStart, delta ->
                                    onEvent(EditorUiEvent.TrimAudioSegmentRipple(segId, isStart, delta))
                                },
                                isOptimizingPreview = isOptimizingPreview,
                                timelineHeight = adaptiveTimelineHeight,
                            )
                        }
                    }
                }
            }
        }
    }

    when (state.activeSheet) {
        EditorActiveSheet.SYNC -> {
            val liveFrame by playheadFrameFlow.collectAsStateWithLifecycle()
            SyncSheet(
                hasAudio = state.hasAudio,
                audioDisplayName = state.audioDisplayName,
                audioVolume = project?.audioVolume ?: 1.0f,
                audioMuted = project?.audioMuted ?: false,
                detectedBpm = state.detectedBpm,
                sensitivity = state.beatSensitivity,
                applyMode = state.beatApplyMode,
                rangeStartFrame = state.beatRangeStartFrame,
                rangeEndFrame = state.beatRangeEndFrame,
                beatMarkerFrames = if (state.hasAudio) state.beatMarkerFrames else emptyList(),
                waveformPeaks = if (state.hasAudio) state.waveformPeaks else emptyList(),
                currentFrame = liveFrame,
                totalFrames = state.totalFrames,
                fps = state.fpsInt,
                isPlaying = state.isPlaying,
                canUndoTap = state.tapSyncHistory.isNotEmpty(),
                onPickAudioForAutoSync = onPickAudioForSync,
                onExtractAudioFromVideo = {
                    onEvent(EditorUiEvent.DismissSheet)
                    onExtractAudioFromVideo()
                },
                onAudioVolumeChange = { onEvent(EditorUiEvent.SetProjectAudioVolume(it)) },
                onToggleAudioMute = { onEvent(EditorUiEvent.ToggleProjectAudioMute) },
                onSensitivityChange = { onEvent(EditorUiEvent.UpdateBeatSensitivity(it)) },
                onSensitivityCommit = { onEvent(EditorUiEvent.CommitBeatSensitivity) },
                onApplyModeChange = { onEvent(EditorUiEvent.SetBeatApplyMode(it)) },
                onRangeChange = { start, end -> onEvent(EditorUiEvent.SetBeatRange(start, end)) },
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
        }

        EditorActiveSheet.BOXES -> BoxSheet(
            boxes = project?.boxes.orEmpty(),
            slots = project?.slots.orEmpty(),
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
            onRenameBox = { boxId, newName -> onEvent(EditorUiEvent.RenameBox(boxId, newName)) },
            onToggleFavorite = { boxId -> onEvent(EditorUiEvent.ToggleBoxFavorite(boxId)) },
            onDuplicateBox = { boxId -> onEvent(EditorUiEvent.DuplicateBox(boxId)) },
            onInvertBoxSides = { boxId -> onEvent(EditorUiEvent.InvertBoxSides(boxId)) },
            onDeleteBox = { boxId -> onEvent(EditorUiEvent.DeleteBox(boxId)) },
            onToggleBoxSideMute = { boxId, side -> onEvent(EditorUiEvent.ToggleBoxSideMute(boxId, side)) },
            onDismiss = { onEvent(EditorUiEvent.DismissSheet) },
        )

        EditorActiveSheet.NONE -> Unit
    }

    state.pendingAudioCutPrompt?.let { prompt ->
        AlertDialog(
            onDismissRequest = { onEvent(EditorUiEvent.ResolvePendingAudioCutPrompt(cutOnBeats = false)) },
            title = { Text("Cortar clipes nas batidas?") },
            text = {
                Text(
                    "Foram detectadas ${prompt.detectedBeatFrames.size} batidas na música. " +
                        "Você quer manter seus cortes atuais ou dividir os clipes automaticamente nas batidas?",
                    color = TenshiTextSecondary,
                )
            },
            confirmButton = {
                Button(
                    onClick = { onEvent(EditorUiEvent.ResolvePendingAudioCutPrompt(cutOnBeats = false)) },
                ) {
                    Text("Manter meus cortes")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { onEvent(EditorUiEvent.ResolvePendingAudioCutPrompt(cutOnBeats = true)) },
                ) {
                    Text("Cortar nas batidas", color = TenshiAccent)
                }
            },
        )
    }
}

@Composable
private fun PlayheadAwareTimelineCanvas(
    playheadFrameFlow: StateFlow<Long>,
    slots: List<TimelineSlot>,
    boxes: List<ClipBox>,
    clipThumbnails: Map<String, List<ImageBitmap>>,
    hasAudio: Boolean,
    beatMarkerFrames: List<Long>,
    waveformPeaks: List<Float>,
    totalFrames: Long,
    fps: Int,
    selectedSlotId: String?,
    snapEnabled: Boolean,
    zoom: Float,
    trimMode: TimelineTrimMode,
    isPlaying: Boolean,
    onScrubToFrame: (Long) -> Unit,
    onSelectSlot: (String) -> Unit,
    onToggleSnap: () -> Unit,
    onToggleTrimMode: () -> Unit,
    onZoomChange: (Float) -> Unit,
    onZoomSet: (Float) -> Unit,
    onTrimSlotRipple: (slotId: String, trimStart: Boolean, deltaFrames: Long) -> Unit,
    onTrimSlotRoll: (leftSlotId: String, newBoundaryFrame: Long) -> Unit,
    onScrubStateChanged: (Boolean) -> Unit,
    onAddAudio: () -> Unit,
    audioSegments: List<AudioSegment>,
    audioDurationUs: Long,
    selectedAudioSegmentId: String?,
    onSelectAudioSegment: (String?) -> Unit,
    onTrimAudioSegmentRipple: (segmentId: String, trimStart: Boolean, deltaFrames: Long) -> Unit,
    isOptimizingPreview: Boolean,
    timelineHeight: Dp,
    modifier: Modifier = Modifier,
) {
    // State<Long> is only dereferenced inside Canvas draw phase -> zero 60Hz recomposition!
    val playheadState = playheadFrameFlow.collectAsStateWithLifecycle()
    TimelineCanvas(
        slots = slots,
        boxes = boxes,
        clipThumbnails = clipThumbnails,
        hasAudio = hasAudio,
        beatMarkerFrames = beatMarkerFrames,
        waveformPeaks = waveformPeaks,
        currentFrameProvider = { playheadState.value },
        totalFrames = totalFrames,
        fps = fps,
        selectedSlotId = selectedSlotId,
        snapEnabled = snapEnabled,
        zoom = zoom,
        trimMode = trimMode,
        isPlaying = isPlaying,
        onScrubToFrame = onScrubToFrame,
        onSelectSlot = onSelectSlot,
        onToggleSnap = onToggleSnap,
        onToggleTrimMode = onToggleTrimMode,
        onZoomChange = onZoomChange,
        onZoomSet = onZoomSet,
        onTrimSlotRipple = onTrimSlotRipple,
        onTrimSlotRoll = onTrimSlotRoll,
        onScrubStateChanged = onScrubStateChanged,
        onAddAudio = onAddAudio,
        audioSegments = audioSegments,
        audioDurationUs = audioDurationUs,
        selectedAudioSegmentId = selectedAudioSegmentId,
        onSelectAudioSegment = onSelectAudioSegment,
        onTrimAudioSegmentRipple = onTrimAudioSegmentRipple,
        isOptimizingPreview = isOptimizingPreview,
        timelineHeight = timelineHeight,
        modifier = modifier,
    )
}

@Composable
private fun AudioContextBar(
    isMuted: Boolean,
    onSplit: () -> Unit,
    onToggleMute: () -> Unit,
    onDelete: () -> Unit,
    onDone: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(TenshiSurface)
            .border(0.5.dp, TenshiAccent.copy(alpha = 0.45f))
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        ContextActionPill(
            label = "Dividir áudio",
            textColor = TenshiAccent,
            borderColor = TenshiAccent.copy(alpha = 0.55f),
            modifier = Modifier.weight(1.1f),
            onClick = onSplit,
        )
        ContextActionPill(
            label = if (isMuted) "Ativar som" else "Silenciar",
            textColor = if (isMuted) TenshiAccent else TenshiTextPrimary,
            borderColor = if (isMuted) TenshiAccent.copy(alpha = 0.5f) else TenshiBorder,
            modifier = Modifier.weight(1.0f),
            onClick = onToggleMute,
        )
        ContextActionPill(
            label = "Excluir",
            textColor = TenshiClipB,
            borderColor = TenshiClipB.copy(alpha = 0.5f),
            modifier = Modifier.weight(0.85f),
            onClick = onDelete,
        )
        ContextActionPill(
            label = "OK",
            textColor = TenshiTextSecondary,
            borderColor = TenshiBorder,
            modifier = Modifier.weight(0.55f),
            onClick = onDone,
        )
    }
}

@Composable
private fun ClipContextBar(
    isMuted: Boolean,
    onToggleMute: () -> Unit,
    onAdjustMomentSpeed: () -> Unit,
    onReplaceClip: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(TenshiSurface)
            .border(0.5.dp, TenshiBorder)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        ContextActionPill(
            label = if (isMuted) "Mudo" else "Som",
            textColor = if (isMuted) TenshiTextSecondary else TenshiAccent,
            borderColor = if (isMuted) TenshiBorder else TenshiAccent.copy(alpha = 0.5f),
            modifier = Modifier.weight(0.75f),
            onClick = onToggleMute,
        )
        ContextActionPill("Momento", TenshiTextPrimary, TenshiBorder, Modifier.weight(0.95f), onAdjustMomentSpeed)
        ContextActionPill("Trocar", TenshiAccent, TenshiAccent.copy(alpha = 0.45f), Modifier.weight(0.85f), onReplaceClip)
        ContextActionPill("Duplicar", TenshiTextPrimary, TenshiBorder, Modifier.weight(0.9f), onDuplicate)
        ContextActionPill("Excluir", TenshiClipB, TenshiClipB.copy(alpha = 0.45f), Modifier.weight(0.8f), onDelete)
    }
}

@Composable
private fun ContextActionPill(
    label: String,
    textColor: Color,
    borderColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        color = TenshiSurfaceElevated,
        shape = RoundedCornerShape(8.dp),
        modifier = modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 38.dp)
            .border(1.dp, borderColor, RoundedCornerShape(8.dp))
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 6.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun BoxContextBar(
    onAdjustA: () -> Unit,
    onAdjustB: () -> Unit,
    onInvertSides: () -> Unit,
    onOpenBoxes: () -> Unit,
    onSetWinnerA: () -> Unit,
    onSetWinnerB: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(TenshiSurface)
            .border(0.5.dp, TenshiBorder)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ContextActionPill("▲ A", TenshiClipA, TenshiClipA.copy(alpha = 0.5f), Modifier.widthIn(min = 52.dp), onAdjustA)
        ContextActionPill("▼ B", TenshiClipB, TenshiClipB.copy(alpha = 0.5f), Modifier.widthIn(min = 52.dp), onAdjustB)
        ContextActionPill("⇄", TenshiAccent, TenshiAccent.copy(alpha = 0.45f), Modifier.widthIn(min = 44.dp), onInvertSides)
        ContextActionPill("Caixas", TenshiTextPrimary, TenshiBorder, Modifier.widthIn(min = 66.dp), onOpenBoxes)
        ContextActionPill("★ A", TenshiClipA, TenshiClipA.copy(alpha = 0.35f), Modifier.widthIn(min = 50.dp), onSetWinnerA)
        ContextActionPill("★ B", TenshiClipB, TenshiClipB.copy(alpha = 0.35f), Modifier.widthIn(min = 50.dp), onSetWinnerB)
        ContextActionPill("✕", TenshiClipB, TenshiClipB.copy(alpha = 0.5f), Modifier.widthIn(min = 44.dp), onDelete)
    }
}

@Composable
private fun WinnerContextBar(
    activeSide: BoxSide,
    isMuted: Boolean,
    hasOverrideClip: Boolean,
    onSelectSide: (BoxSide) -> Unit,
    onToggleMute: () -> Unit,
    onAdjustMomentSpeed: () -> Unit,
    onOverrideClip: () -> Unit,
    onClearOverride: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(TenshiSurface)
            .border(0.5.dp, TenshiBorder)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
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
        ContextActionPill(
            label = if (isMuted) "Mudo" else "Som",
            textColor = if (isMuted) TenshiTextSecondary else TenshiAccent,
            borderColor = if (isMuted) TenshiBorder else TenshiAccent.copy(alpha = 0.5f),
            modifier = Modifier.weight(0.75f),
            onClick = onToggleMute,
        )
        ContextActionPill(
            label = "Momento",
            textColor = TenshiTextPrimary,
            borderColor = TenshiBorder,
            modifier = Modifier.weight(0.95f),
            onClick = onAdjustMomentSpeed,
        )
        ContextActionPill(
            label = "Trocar",
            textColor = TenshiAccent,
            borderColor = TenshiAccent.copy(alpha = 0.45f),
            modifier = Modifier.weight(0.85f),
            onClick = onOverrideClip,
        )
        if (hasOverrideClip) {
            ContextActionPill(
                label = "Restaurar",
                textColor = TenshiTextPrimary,
                borderColor = TenshiAccent.copy(alpha = 0.65f),
                modifier = Modifier.weight(0.95f),
                onClick = onClearOverride,
            )
        }
        ContextActionPill(
            label = "✕",
            textColor = TenshiClipB,
            borderColor = TenshiClipB.copy(alpha = 0.5f),
            modifier = Modifier.weight(0.5f),
            onClick = onDelete,
        )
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
                style = TenshiNumericStyle.copy(fontWeight = FontWeight.Bold),
                color = color,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun EditorTransportBar(
    playheadFrameFlow: StateFlow<Long>,
    fps: Int,
    isPlaying: Boolean,
    hasAudio: Boolean,
    beatMarkerFrames: List<Long>,
    showGrid: Boolean,
    onNudgeFrame: (Long) -> Unit,
    onJumpPrevKick: () -> Unit,
    onTogglePlay: () -> Unit,
    onJumpNextKick: () -> Unit,
    onToggleBeatAtPlayhead: () -> Unit,
    onToggleGrid: () -> Unit,
) {
    val currentFrame by playheadFrameFlow.collectAsStateWithLifecycle()
    val safeFps = fps.coerceAtLeast(30)
    val curSec = currentFrame.toDouble() / safeFps.toDouble()
    val curText = "%02d:%04.1f".format((curSec / 60).toInt(), curSec % 60.0)
    val canJumpKick = hasAudio && beatMarkerFrames.isNotEmpty()
    val isOnBeat = hasAudio && beatMarkerFrames.any { abs(it - currentFrame) <= 3L }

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
                style = TenshiNumericStyle.copy(fontSize = 12.sp),
                color = TenshiTextPrimary,
                maxLines = 1,
            )
            Text(
                text = "f$currentFrame",
                style = TenshiNumericStyle.copy(fontSize = 9.5.sp),
                color = TenshiTextTertiary,
                maxLines = 1,
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Surface(
                color = TenshiSurfaceElevated,
                shape = RoundedCornerShape(7.dp),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .defaultMinSize(minWidth = 34.dp, minHeight = 36.dp)
                    .border(1.dp, TenshiBorder, RoundedCornerShape(7.dp))
                    .clip(RoundedCornerShape(7.dp))
                    .clickable { onNudgeFrame(-1L) },
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 6.dp)) {
                    Text(
                        text = "-1f",
                        style = TenshiNumericStyle.copy(fontSize = 10.sp),
                        color = TenshiTextSecondary,
                        maxLines = 1,
                    )
                }
            }
            IconButton(
                onClick = onJumpPrevKick,
                enabled = canJumpKick,
                modifier = Modifier.size(38.dp),
            ) {
                Icon(
                    imageVector = TenshiIcons.SkipPrevKick,
                    contentDescription = "Batida anterior",
                    tint = if (canJumpKick) TenshiTextSecondary else TenshiTextTertiary,
                    modifier = Modifier.size(17.dp),
                )
            }
            Surface(
                color = Color.White,
                shape = CircleShape,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .size(40.dp)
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
            IconButton(
                onClick = onJumpNextKick,
                enabled = canJumpKick,
                modifier = Modifier.size(38.dp),
            ) {
                Icon(
                    imageVector = TenshiIcons.SkipNextKick,
                    contentDescription = "Próxima batida",
                    tint = if (canJumpKick) TenshiTextSecondary else TenshiTextTertiary,
                    modifier = Modifier.size(17.dp),
                )
            }
            Surface(
                color = TenshiSurfaceElevated,
                shape = RoundedCornerShape(7.dp),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .defaultMinSize(minWidth = 34.dp, minHeight = 36.dp)
                    .border(1.dp, TenshiBorder, RoundedCornerShape(7.dp))
                    .clip(RoundedCornerShape(7.dp))
                    .clickable { onNudgeFrame(1L) },
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 6.dp)) {
                    Text(
                        text = "+1f",
                        style = TenshiNumericStyle.copy(fontSize = 10.sp),
                        color = TenshiTextSecondary,
                        maxLines = 1,
                    )
                }
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Surface(
                color = when {
                    !hasAudio -> TenshiSurfaceElevated
                    isOnBeat -> TenshiAccent
                    else -> TenshiAccent.copy(alpha = 0.14f)
                },
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .defaultMinSize(minWidth = 38.dp, minHeight = 38.dp)
                    .border(
                        width = 1.dp,
                        color = if (hasAudio) TenshiAccent.copy(alpha = 0.5f) else TenshiBorder,
                        shape = RoundedCornerShape(8.dp),
                    )
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onToggleBeatAtPlayhead),
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 9.dp)) {
                    Text(
                        text = if (isOnBeat) "◆" else "+◆",
                        style = TenshiNumericStyle.copy(fontWeight = FontWeight.Bold),
                        color = when {
                            !hasAudio -> TenshiTextTertiary
                            isOnBeat -> TenshiOnAccent
                            else -> TenshiAccent
                        },
                        maxLines = 1,
                    )
                }
            }
            IconButton(onClick = onToggleGrid, modifier = Modifier.size(42.dp)) {
                Icon(
                    imageVector = TenshiIcons.GridThirds,
                    contentDescription = "Grade",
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
            modifier = Modifier.size(19.dp),
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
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

private enum class FramingAxisLock {
    UNDECIDED,
    X,
    Y,
    FREE,
}

private enum class FramingGuidePane {
    FULL,
    TOP,
    BOTTOM,
}

private data class FramingGuideState(
    val pane: FramingGuidePane,
    val axis: FramingAxisLock,
    val centeredX: Boolean = false,
    val centeredY: Boolean = false,
)

/**
 * Clean 3:4 or 4:5 WIS frame viewport with persistent dual-TextureViews (zero detach/recreate
 * across `BoxSplit <-> Winner A / Winner B` beat cuts) and Alight Motion-style instant direct
 * framing drag on BOTH Winner full-frame clips (1-finger X->Y axis drag + 2-finger pinch) and
 * BoxSplit halves (independent Top A / Bottom B 1-finger X->Y axis drag).
 *
 * All in-flight drag updates mutate `PreviewPlayer` (`TextureView.setTransform` + `invalidate`)
 * directly at native refresh rate with zero ViewModel state churn, committing once on release.
 */
@Composable
private fun CleanPreviewViewport(
    project: ProjectState?,
    selectedSlot: TimelineSlot?,
    renderState: PreviewRenderState,
    previewPlayer: PreviewPlayer?,
    showGrid: Boolean,
    onWinnerCropCommitted: (slotId: String, CropTransform) -> Unit,
    onResetWinnerCrop: (slotId: String) -> Unit,
    onBoxCropCommitted: (boxId: String, side: BoxSide, cropX: Float, cropY: Float, scale: Float) -> Unit,
    onResetBoxCrop: (boxId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    val ratio = if (project?.aspectRatio == AspectRatio.RATIO4X5) 0.8f else 0.75f
    val slotKind = selectedSlot?.kind
    val activeBox = remember(project?.boxes, slotKind) {
        if (slotKind is SlotKind.BoxSplit) {
            project?.boxes?.firstOrNull { it.id == slotKind.boxId }
        } else {
            null
        }
    }

    val latestWinnerCrop by rememberUpdatedState(
        when (slotKind) {
            is SlotKind.Winner -> slotKind.crop
            is SlotKind.Clip -> slotKind.crop
            else -> CropTransform(1f, 0f, 0f)
        }
    )
    val latestBoxCropXA by rememberUpdatedState(activeBox?.clipACropX ?: 0f)
    val latestBoxCropYA by rememberUpdatedState(activeBox?.clipACropY ?: 0f)
    val latestBoxScaleA by rememberUpdatedState(activeBox?.clipAScale ?: 1f)
    val latestBoxCropXB by rememberUpdatedState(activeBox?.clipBCropX ?: 0f)
    val latestBoxCropYB by rememberUpdatedState(activeBox?.clipBCropY ?: 0f)
    val latestBoxScaleB by rememberUpdatedState(activeBox?.clipBScale ?: 1f)
    val latestOnWinnerCropCommitted by rememberUpdatedState(onWinnerCropCommitted)
    val latestOnBoxCropCommitted by rememberUpdatedState(onBoxCropCommitted)
    var cropResetToken by remember(selectedSlot?.id) { mutableIntStateOf(0) }
    var framingGuide by remember(selectedSlot?.id) { mutableStateOf<FramingGuideState?>(null) }

    val effectivePaneMode = when (renderState.paneMode) {
        ActivePreviewPaneMode.NONE -> when (slotKind) {
            is SlotKind.BoxSplit -> ActivePreviewPaneMode.BOX_SPLIT
            is SlotKind.Winner, is SlotKind.Clip -> ActivePreviewPaneMode.WINNER_ON_A
            null -> ActivePreviewPaneMode.NONE
        }
        else -> renderState.paneMode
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
            val halfH = fittedH / 2f

            val isFullFrameSingle = slotKind is SlotKind.Winner || slotKind is SlotKind.Clip
            val singleMediaKey = when (slotKind) {
                is SlotKind.Winner -> "${slotKind.side}:${slotKind.overrideClip?.uri}"
                is SlotKind.Clip -> slotKind.clip.uri
                else -> ""
            }
            val winnerGestureModifier = if (selectedSlot != null && isFullFrameSingle) {
                Modifier.pointerInput(
                    selectedSlot.id,
                    singleMediaKey,
                    cropResetToken,
                    effectivePaneMode,
                ) {
                    val centerSnap = 0.018f

                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        previewPlayer?.setLiveFramingDrag(true)
                        val startCrop = latestWinnerCrop
                        var liveCrop = startCrop
                        var rawTx = startCrop.tx
                        var rawTy = startCrop.ty
                        var didPinch = false
                        var didMove = false
                        var wasCenteredX = abs(startCrop.tx) < centerSnap
                        var wasCenteredY = abs(startCrop.ty) < centerSnap

                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val pressedCount = event.changes.count { it.pressed }
                                if (pressedCount == 0) break

                                val w = size.width.coerceAtLeast(1).toFloat()
                                val h = size.height.coerceAtLeast(1).toFloat()
                                val panChange = event.calculatePan()

                                if (pressedCount >= 2) {
                                    didPinch = true
                                    didMove = true
                                    val zoomChange = event.calculateZoom()
                                    val centroid = event.calculateCentroid(useCurrent = true)
                                    val prevScale = liveCrop.scale.coerceAtLeast(1.0f)
                                    val nextScale = (prevScale * zoomChange).coerceIn(1.0f, 4.0f)
                                    val k = nextScale / prevScale
                                    val cx = centroid.x / w - 0.5f
                                    val cy = centroid.y / h - 0.5f
                                    val (maxPanX, maxPanY) = previewPlayer?.currentWinnerPanBounds(nextScale)
                                        ?: (nextScale * 1.5f to nextScale * 1.5f)
                                    rawTx = (cx - k * (cx - rawTx) + panChange.x / w).coerceIn(-maxPanX, maxPanX)
                                    rawTy = (cy - k * (cy - rawTy) + panChange.y / h).coerceIn(-maxPanY, maxPanY)
                                    liveCrop = CropTransform(nextScale, rawTx, rawTy)
                                    previewPlayer?.updateWinnerCropLive(liveCrop)
                                    val g = FramingGuideState(
                                        pane = FramingGuidePane.FULL,
                                        axis = FramingAxisLock.FREE,
                                        centeredX = abs(rawTx) < centerSnap,
                                        centeredY = abs(rawTy) < centerSnap,
                                    )
                                    if (framingGuide != g) framingGuide = g
                                    event.changes.forEach { it.consume() }
                                } else if (!didPinch && (abs(panChange.x) > 0.01f || abs(panChange.y) > 0.01f)) {
                                    didMove = true
                                    val (maxPanX, maxPanY) = previewPlayer?.currentWinnerPanBounds(liveCrop.scale)
                                        ?: (liveCrop.scale * 1.5f to liveCrop.scale * 1.5f)
                                    rawTx = (rawTx + panChange.x / w).coerceIn(-maxPanX, maxPanX)
                                    rawTy = (rawTy + panChange.y / h).coerceIn(-maxPanY, maxPanY)

                                    val isCenteredX = abs(rawTx) < centerSnap
                                    val isCenteredY = abs(rawTy) < centerSnap
                                    val nextTx = if (isCenteredX) 0f else rawTx
                                    val nextTy = if (isCenteredY) 0f else rawTy
                                    if ((isCenteredX && !wasCenteredX) || (isCenteredY && !wasCenteredY)) {
                                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    }
                                    wasCenteredX = isCenteredX
                                    wasCenteredY = isCenteredY

                                    // 1-finger drag strictly preserves scale (zero auto-zoom, Alight Motion behavior)
                                    liveCrop = CropTransform(liveCrop.scale, nextTx, nextTy)
                                    previewPlayer?.updateWinnerCropLive(liveCrop)
                                    val g = FramingGuideState(
                                        pane = FramingGuidePane.FULL,
                                        axis = FramingAxisLock.FREE,
                                        centeredX = isCenteredX,
                                        centeredY = isCenteredY,
                                    )
                                    if (framingGuide != g) framingGuide = g
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        } finally {
                            previewPlayer?.setLiveFramingDrag(false)
                            framingGuide = null
                            if (didMove && liveCrop != startCrop) {
                                latestOnWinnerCropCommitted(selectedSlot.id, liveCrop)
                            }
                        }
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
                    .then(winnerGestureModifier),
            ) {
                if (slotKind == null) {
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
                                text = "Toque em Caixas abaixo para escolher os clipes.",
                                style = MaterialTheme.typography.labelMedium,
                                color = TenshiTextSecondary,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                } else {
                    // Persistent dual TextureViews: never torn down on BoxSplit <-> Winner transitions.
                    val paneAModifier = when (effectivePaneMode) {
                        ActivePreviewPaneMode.WINNER_ON_A -> Modifier
                            .fillMaxSize()
                            .zIndex(2f)
                            .alpha(1f)
                        ActivePreviewPaneMode.WINNER_ON_B -> Modifier
                            .fillMaxWidth()
                            .height(halfH)
                            .offset(y = 0.dp)
                            .zIndex(0f)
                            .alpha(0f)
                        else -> Modifier
                            .fillMaxWidth()
                            .height(halfH)
                            .offset(y = 0.dp)
                            .zIndex(1f)
                            .alpha(1f)
                    }
                    val paneBModifier = when (effectivePaneMode) {
                        ActivePreviewPaneMode.WINNER_ON_B -> Modifier
                            .fillMaxSize()
                            .zIndex(2f)
                            .alpha(1f)
                        ActivePreviewPaneMode.WINNER_ON_A -> Modifier
                            .fillMaxWidth()
                            .height(fittedH - halfH)
                            .offset(y = halfH)
                            .zIndex(0f)
                            .alpha(0f)
                        else -> Modifier
                            .fillMaxWidth()
                            .height(fittedH - halfH)
                            .offset(y = halfH)
                            .zIndex(1f)
                            .alpha(1f)
                    }

                    fun buildBoxDragModifier(side: BoxSide): Modifier {
                        if (activeBox == null || slotKind !is SlotKind.BoxSplit) return Modifier
                        val guidePane = if (side == BoxSide.A) FramingGuidePane.TOP else FramingGuidePane.BOTTOM
                        return Modifier.pointerInput(activeBox.id, side, cropResetToken) {
                            val centerSnap = 0.018f

                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                previewPlayer?.setLiveFramingDrag(true)
                                val startX = if (side == BoxSide.A) latestBoxCropXA else latestBoxCropXB
                                val startY = if (side == BoxSide.A) latestBoxCropYA else latestBoxCropYB
                                val startScale = if (side == BoxSide.A) latestBoxScaleA else latestBoxScaleB
                                var rawX = startX
                                var rawY = startY
                                var liveX = startX
                                var liveY = startY
                                var liveScale = startScale.coerceIn(1f, 3f)
                                var didPinch = false
                                var didMove = false
                                var wasCenteredX = abs(startX) < centerSnap
                                var wasCenteredY = abs(startY) < centerSnap

                                try {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val pressedCount = event.changes.count { it.pressed }
                                        if (pressedCount == 0) break

                                        val w = size.width.coerceAtLeast(1).toFloat()
                                        val h = size.height.coerceAtLeast(1).toFloat()
                                        val panChange = event.calculatePan()

                                        if (pressedCount >= 2) {
                                            didPinch = true
                                            didMove = true
                                            val zoomChange = event.calculateZoom()
                                            val centroid = event.calculateCentroid(useCurrent = true)
                                            val prevScale = liveScale.coerceAtLeast(1f)
                                            liveScale = (prevScale * zoomChange).coerceIn(1f, 3f)
                                            val k = liveScale / prevScale
                                            val cx = centroid.x / w - 0.5f
                                            val cy = centroid.y / h - 0.5f
                                            rawX = (cx - k * (cx - rawX) + panChange.x / w).coerceIn(-1.5f, 1.5f)
                                            rawY = (cy - k * (cy - rawY) + panChange.y / h).coerceIn(-1.5f, 1.5f)
                                            liveX = rawX
                                            liveY = rawY
                                            previewPlayer?.updateBoxCropLive(side, liveX, liveY, liveScale)
                                            val g = FramingGuideState(
                                                pane = guidePane,
                                                axis = FramingAxisLock.FREE,
                                                centeredX = abs(liveX) < centerSnap,
                                                centeredY = abs(liveY) < centerSnap,
                                            )
                                            if (framingGuide != g) framingGuide = g
                                            event.changes.forEach { it.consume() }
                                        } else if (!didPinch && (abs(panChange.x) > 0.01f || abs(panChange.y) > 0.01f)) {
                                            didMove = true
                                            rawX = (rawX + panChange.x / w).coerceIn(-1.5f, 1.5f)
                                            rawY = (rawY + panChange.y / h).coerceIn(-1.5f, 1.5f)

                                            val isCenteredX = abs(rawX) < centerSnap
                                            val isCenteredY = abs(rawY) < centerSnap
                                            liveX = if (isCenteredX) 0f else rawX
                                            liveY = if (isCenteredY) 0f else rawY
                                            if ((isCenteredX && !wasCenteredX) || (isCenteredY && !wasCenteredY)) {
                                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                            }
                                            wasCenteredX = isCenteredX
                                            wasCenteredY = isCenteredY

                                            // 1-finger drag strictly preserves liveScale (zero auto-zoom)
                                            previewPlayer?.updateBoxCropLive(side, liveX, liveY, liveScale)
                                            val g = FramingGuideState(
                                                pane = guidePane,
                                                axis = FramingAxisLock.FREE,
                                                centeredX = isCenteredX,
                                                centeredY = isCenteredY,
                                            )
                                            if (framingGuide != g) framingGuide = g
                                            event.changes.forEach { it.consume() }
                                        }
                                    }
                                } finally {
                                    previewPlayer?.setLiveFramingDrag(false)
                                    framingGuide = null
                                    if (didMove && (liveX != startX || liveY != startY || liveScale != startScale)) {
                                        latestOnBoxCropCommitted(activeBox.id, side, liveX, liveY, liveScale)
                                    }
                                }
                            }
                        }
                    }

                    val boxDragAModifier = buildBoxDragModifier(BoxSide.A)
                    val boxDragBModifier = buildBoxDragModifier(BoxSide.B)

                    PreviewVideoPane(
                        previewPlayer = previewPlayer,
                        isSlotA = true,
                        isFrameReady = renderState.isSlotAReady,
                        placeholderColor = TenshiSurfaceElevated,
                        modifier = paneAModifier.then(boxDragAModifier),
                    )
                    PreviewVideoPane(
                        previewPlayer = previewPlayer,
                        isSlotA = false,
                        isFrameReady = renderState.isSlotBReady,
                        placeholderColor = TenshiSurface,
                        modifier = paneBModifier.then(boxDragBModifier),
                    )

                    // Alight Motion-style perpendicular X / Y framing guide lines (shown ONLY while dragging)
                    framingGuide?.let { guide ->
                        Canvas(
                            modifier = Modifier
                                .fillMaxSize()
                                .zIndex(3.5f),
                        ) {
                            val topY = when (guide.pane) {
                                FramingGuidePane.BOTTOM -> size.height / 2f
                                else -> 0f
                            }
                            val bottomY = when (guide.pane) {
                                FramingGuidePane.TOP -> size.height / 2f
                                else -> size.height
                            }
                            val centerX = size.width / 2f
                            val centerY = (topY + bottomY) / 2f
                            val strokeW = 1.5.dp.toPx()

                            if (guide.axis == FramingAxisLock.X || guide.axis == FramingAxisLock.FREE) {
                                val colorX = if (guide.centeredX) Color.White else TenshiAccent
                                drawLine(
                                    color = colorX.copy(alpha = 0.88f),
                                    start = Offset(0f, centerY),
                                    end = Offset(size.width, centerY),
                                    strokeWidth = strokeW,
                                )
                            }
                            if (guide.axis == FramingAxisLock.Y || guide.axis == FramingAxisLock.FREE) {
                                val colorY = if (guide.centeredY) Color.White else TenshiClipB
                                drawLine(
                                    color = colorY.copy(alpha = 0.88f),
                                    start = Offset(centerX, topY),
                                    end = Offset(centerX, bottomY),
                                    strokeWidth = strokeW,
                                )
                            }
                            if (guide.centeredX || guide.centeredY) {
                                drawCircle(
                                    color = Color.White,
                                    radius = 3.5.dp.toPx(),
                                    center = Offset(centerX, centerY),
                                )
                            }
                        }

                        val axisLabel = when (guide.axis) {
                            FramingAxisLock.X -> "Eixo X"
                            FramingAxisLock.Y -> "Eixo Y"
                            FramingAxisLock.FREE -> "X · Y"
                            FramingAxisLock.UNDECIDED -> ""
                        }
                        if (axisLabel.isNotEmpty()) {
                            Surface(
                                color = Color.Black.copy(alpha = 0.72f),
                                shape = RoundedCornerShape(999.dp),
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .zIndex(4f)
                                    .padding(8.dp),
                            ) {
                                Text(
                                    text = axisLabel,
                                    style = TenshiNumericStyle.copy(fontSize = 10.sp),
                                    color = if (guide.axis == FramingAxisLock.Y) TenshiClipB else TenshiAccent,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }

                    // Reset framing button ONLY when reframed
                    val singleCrop = when (slotKind) {
                        is SlotKind.Winner -> slotKind.crop
                        is SlotKind.Clip -> slotKind.crop
                        else -> null
                    }
                    if (singleCrop != null) {
                        val isCropped = singleCrop.scale > 1.01f ||
                            abs(singleCrop.tx) > 0.01f ||
                            abs(singleCrop.ty) > 0.01f
                        if (isCropped) {
                            Surface(
                                color = Color.Black.copy(alpha = 0.7f),
                                shape = RoundedCornerShape(20.dp),
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .zIndex(4f)
                                    .padding(8.dp),
                            ) {
                                TextButton(
                                    onClick = {
                                        cropResetToken++
                                        onResetWinnerCrop(selectedSlot.id)
                                    },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        text = "Centralizar",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TenshiAccent,
                                    )
                                }
                            }
                        }
                    } else if (activeBox != null) {
                        val isShifted = abs(activeBox.clipACropX) > 0.015f ||
                            abs(activeBox.clipACropY) > 0.015f ||
                            activeBox.clipAScale > 1.015f ||
                            abs(activeBox.clipBCropX) > 0.015f ||
                            abs(activeBox.clipBCropY) > 0.015f ||
                            activeBox.clipBScale > 1.015f
                        if (isShifted) {
                            Surface(
                                color = Color.Black.copy(alpha = 0.7f),
                                shape = RoundedCornerShape(20.dp),
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .zIndex(4f)
                                    .padding(8.dp),
                            ) {
                                TextButton(
                                    onClick = {
                                        cropResetToken++
                                        onResetBoxCrop(activeBox.id)
                                    },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        text = "Centralizar",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TenshiAccent,
                                    )
                                }
                            }
                        }
                    }
                }

                // Optional Rule-of-Thirds Grid overlay (never exported)
                if (showGrid) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .zIndex(3f),
                    ) {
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

        // Single clean minimal chip outside video (zero noisy technical clutter)
        if (slotKind != null) {
            Spacer(modifier = Modifier.height(4.dp))
            val (dotColor, badgeText) = when (slotKind) {
                is SlotKind.BoxSplit -> {
                    val boxName = project?.boxes?.firstOrNull { it.id == slotKind.boxId }?.name ?: "Caixa 1"
                    TenshiAccent to boxName
                }
                is SlotKind.Winner -> {
                    val side = if (slotKind.side == BoxSide.A) "Vencedor A" else "Vencedor B"
                    val color = if (slotKind.side == BoxSide.A) TenshiClipA else TenshiClipB
                    val speedText = if (abs(slotKind.speed - 1f) > 0.02f) " · %.2fx".format(slotKind.speed) else ""
                    color to "$side$speedText"
                }
                is SlotKind.Clip -> {
                    val name = slotKind.clip.displayName.ifBlank { "Clipe livre" }
                    val speedText = if (abs(slotKind.speed - 1f) > 0.02f) " · %.2fx".format(slotKind.speed) else ""
                    TenshiAccent to "$name$speedText"
                }
            }
            Surface(
                color = TenshiSurface,
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.border(1.dp, TenshiBorder, RoundedCornerShape(999.dp)),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(dotColor),
                    )
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = TenshiTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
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
