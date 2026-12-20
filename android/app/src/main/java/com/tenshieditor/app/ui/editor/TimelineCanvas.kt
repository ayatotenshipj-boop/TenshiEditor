package com.tenshieditor.app.ui.editor

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tenshieditor.app.ui.theme.LocalTenshiMotion
import com.tenshieditor.app.ui.theme.TenshiAccent
import com.tenshieditor.app.ui.theme.TenshiBorder
import com.tenshieditor.app.ui.theme.TenshiClipA
import com.tenshieditor.app.ui.theme.TenshiClipB
import com.tenshieditor.app.ui.theme.TenshiNumericStyle
import com.tenshieditor.app.ui.theme.TenshiRulerBg
import com.tenshieditor.app.ui.theme.TenshiSurface
import com.tenshieditor.app.ui.theme.TenshiSurfaceElevated
import com.tenshieditor.app.ui.theme.TenshiTextSecondary
import com.tenshieditor.app.ui.theme.TenshiTextTertiary
import com.tenshieditor.app.ui.theme.TenshiTimelineBg
import com.tenshieditor.core.AudioSegment
import com.tenshieditor.core.BoxSide
import com.tenshieditor.core.ClipBox
import com.tenshieditor.core.SlotKind
import com.tenshieditor.core.TimelineSlot
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Inertial fixed-center playhead timeline showing REAL video filmstrip frames inside every
 * BoxSplit (Top 50% Clip A / Bottom 50% Clip B) and Winner slot, clean beat diamonds (`◆`),
 * and an audio waveform lane (with tap-to-add prompt when no audio is loaded yet).
 */
@Composable
fun TimelineCanvas(
    slots: List<TimelineSlot>,
    boxes: List<ClipBox>,
    clipThumbnails: Map<String, List<ImageBitmap>>,
    hasAudio: Boolean,
    beatMarkerFrames: List<Long>,
    waveformPeaks: List<Float>,
    currentFrameProvider: () -> Long,
    totalFrames: Long,
    fps: Int,
    selectedSlotId: String?,
    snapEnabled: Boolean,
    zoom: Float,
    trimMode: TimelineTrimMode = TimelineTrimMode.RIPPLE,
    isPlaying: Boolean,
    onScrubToFrame: (Long) -> Unit,
    onSelectSlot: (String?) -> Unit,
    onToggleSnap: () -> Unit,
    onToggleTrimMode: () -> Unit = {},
    onZoomChange: (Float) -> Unit,
    onZoomSet: (Float) -> Unit = {},
    onTrimSlotRipple: (slotId: String, trimStart: Boolean, deltaFrames: Long) -> Unit = { _, _, _ -> },
    onTrimSlotRoll: (leftSlotId: String, newBoundaryFrame: Long) -> Unit = { _, _ -> },
    onScrubStateChanged: (Boolean) -> Unit = {},
    onAddAudio: () -> Unit = {},
    audioSegments: List<AudioSegment> = emptyList(),
    audioDurationUs: Long = 0L,
    selectedAudioSegmentId: String? = null,
    onSelectAudioSegment: (String?) -> Unit = {},
    onTrimAudioSegmentRipple: (segmentId: String, trimStart: Boolean, deltaFrames: Long) -> Unit = { _, _, _ -> },
    isOptimizingPreview: Boolean = false,
    timelineHeight: Dp = 216.dp,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val motion = LocalTenshiMotion.current
    val scope = rememberCoroutineScope()
    val textMeasurer = rememberTextMeasurer()

    val safeFps = fps.coerceAtLeast(30)
    val safeZoom = zoom.coerceIn(0.25f, 8.0f)
    val pxPerSec = remember(density, safeZoom) { with(density) { (112.dp * safeZoom).toPx() } }
    val pxPerFrame = remember(pxPerSec, safeFps) { pxPerSec / safeFps.toFloat() }

    val utilityHeaderHeight = 44.dp
    val canvasAreaHeight = (timelineHeight - utilityHeaderHeight).coerceAtLeast(108.dp)
    val heightScale = (canvasAreaHeight / 172.dp).coerceIn(0.60f, 1.0f)
    val rulerHeightPx = remember(density, heightScale) { with(density) { (26.dp * heightScale).toPx() } }
    val videoTopPx = remember(density, heightScale) { with(density) { (32.dp * heightScale).toPx() } }
    val videoHeightPx = remember(density, heightScale) { with(density) { (82.dp * heightScale).toPx() } }
    val waveTopPx = remember(density, heightScale) { with(density) { (120.dp * heightScale).toPx() } }
    val waveHeightPx = remember(density, heightScale) { with(density) { (48.dp * heightScale).toPx() } }
    val diamondHitRadiusPx = remember(density) { with(density) { 18.dp.toPx() } }
    val trimHandleHitPx = remember(density) { with(density) { 24.dp.toPx() } }
    val trimHandleWidthPx = remember(density) { with(density) { 6.dp.toPx() } }
    val badgeMinWidthPx = remember(density) { with(density) { 42.dp.toPx() } }
    val tickHeightPx = remember(density) { with(density) { 6.dp.toPx() } }
    val tickPadXPx = remember(density) { with(density) { 3.dp.toPx() } }
    val labelMarginEndPx = remember(density) { with(density) { 24.dp.toPx() } }
    val accentStripePx = remember(density) { with(density) { 2.5.dp.toPx() } }

    val selectedStroke = remember(density) { Stroke(width = with(density) { 2.dp.toPx() }) }
    val normalStroke = remember(density) { Stroke(width = with(density) { 1.dp.toPx() }) }
    val waveStrokePx = remember(density) { with(density) { 1.8.dp.toPx() } }
    val beatStrokePx = remember(density) { with(density) { 1.15.dp.toPx() } }
    val playheadStrokePx = remember(density) { with(density) { 1.75.dp.toPx() } }
    val diamondHalfPx = remember(density) { with(density) { 5.dp.toPx() } }
    val triangleHalfPx = remember(density) { with(density) { 6.dp.toPx() } }
    val triangleHeightPx = remember(density) { with(density) { 8.dp.toPx() } }

    val boxById = remember(boxes) { boxes.associateBy { it.id } }
    val boxIndexById = remember(boxes) {
        boxes.mapIndexed { idx, b -> b.id to (idx + 1) }.toMap()
    }
    val waveformNearBeat = remember(waveformPeaks.size, beatMarkerFrames, totalFrames, safeFps) {
        BooleanArray(waveformPeaks.size) { idx ->
            if (beatMarkerFrames.isEmpty() || totalFrames <= 0L || waveformPeaks.isEmpty()) {
                false
            } else {
                val framesPerBucket = totalFrames.toFloat() / waveformPeaks.size.toFloat()
                val framePos = (idx * framesPerBucket).roundToLong()
                val tolerance = (safeFps / 12).coerceAtLeast(2)
                beatMarkerFrames.any { abs(it - framePos) <= tolerance }
            }
        }
    }
    val reusableDiamondPath = remember { Path() }
    val reusableTriPath = remember { Path() }

    val pulseProgress = remember { Animatable(0f) }
    var lastPulsedBeatFrame by remember { mutableLongStateOf(-1L) }
    val latestMotion by rememberUpdatedState(motion)
    val latestBeatsForPulse by rememberUpdatedState(beatMarkerFrames)
    val latestFrameProviderForPulse by rememberUpdatedState(currentFrameProvider)

    LaunchedEffect(Unit) {
        var pulseJob: Job? = null
        snapshotFlow { latestFrameProviderForPulse() }
            .distinctUntilChanged()
            .collect { frame ->
                val activeMotion = latestMotion
                val beats = latestBeatsForPulse
                if (!activeMotion.animationsEnabled || beats.isEmpty()) return@collect
                val hit = beats.firstOrNull { abs(it - frame) <= 1L }
                if (hit != null && hit != lastPulsedBeatFrame) {
                    lastPulsedBeatFrame = hit
                    pulseJob?.cancel()
                    pulseJob = scope.launch {
                        pulseProgress.snapTo(1f)
                        pulseProgress.animateTo(
                            targetValue = 0f,
                            animationSpec = tween(durationMillis = activeMotion.pulseDurationMs),
                        )
                    }
                } else if (hit == null) {
                    lastPulsedBeatFrame = -1L
                }
            }
    }

    var inertiaJob by remember { mutableStateOf<Job?>(null) }
    LaunchedEffect(isPlaying) {
        if (isPlaying) {
            inertiaJob?.cancel()
            inertiaJob = null
        }
    }

    val latestFrameProvider by rememberUpdatedState(currentFrameProvider)
    val latestSlots by rememberUpdatedState(slots)
    val latestSelectedSlotId by rememberUpdatedState(selectedSlotId)
    val latestTrimMode by rememberUpdatedState(trimMode)
    val latestZoom by rememberUpdatedState(safeZoom)
    val latestBeats by rememberUpdatedState(beatMarkerFrames)
    val latestTotalFrames by rememberUpdatedState(totalFrames)
    val latestSnapEnabled by rememberUpdatedState(snapEnabled)
    val latestHasAudio by rememberUpdatedState(hasAudio)
    val latestAudioSegments by rememberUpdatedState(audioSegments)
    val latestSelectedAudioSegId by rememberUpdatedState(selectedAudioSegmentId)
    val latestOnScrub by rememberUpdatedState(onScrubToFrame)
    val latestOnSelect by rememberUpdatedState(onSelectSlot)
    val latestOnSelectAudio by rememberUpdatedState(onSelectAudioSegment)
    val latestOnZoomSet by rememberUpdatedState(onZoomSet)
    val latestOnTrimRipple by rememberUpdatedState(onTrimSlotRipple)
    val latestOnTrimRoll by rememberUpdatedState(onTrimSlotRoll)
    val latestOnTrimAudioRipple by rememberUpdatedState(onTrimAudioSegmentRipple)
    val latestOnScrubState by rememberUpdatedState(onScrubStateChanged)
    val latestOnAddAudio by rememberUpdatedState(onAddAudio)

    val tickStyle = remember { TenshiNumericStyle.copy(fontSize = 9.sp, color = TenshiTextTertiary) }
    val slotBadgeStyle = remember {
        TenshiNumericStyle.copy(fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
    }
    val audioHintStyle = remember { TenshiNumericStyle.copy(fontSize = 11.sp, color = TenshiAccent) }
    val audioHintLayout = remember(textMeasurer, audioHintStyle) {
        textMeasurer.measure("+ Adicionar áudio para marcar batidas", style = audioHintStyle)
    }
    val rulerLabelCache = remember(textMeasurer, tickStyle) { HashMap<Long, TextLayoutResult>() }
    val slotBadgeCache = remember(textMeasurer, slotBadgeStyle) { HashMap<String, TextLayoutResult>() }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(timelineHeight)
            .background(TenshiTimelineBg),
    ) {
        // Dedicated non-overlapping Timeline utility strip: Snap & Zoom sit cleanly ABOVE the ruler & clips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(utilityHeaderHeight)
                .background(TenshiRulerBg)
                .border(0.5.dp, TenshiBorder)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            if (isOptimizingPreview) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(TenshiAccent),
                    )
                    Text(
                        text = "Otimizando preview…",
                        style = TenshiNumericStyle.copy(fontSize = 10.sp),
                        color = TenshiAccent,
                        maxLines = 1,
                    )
                }
            } else {
                Spacer(modifier = Modifier.width(1.dp))
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (slots.size > 1) {
                    Surface(
                        color = if (trimMode == TimelineTrimMode.ROLL) TenshiAccent.copy(alpha = 0.14f) else TenshiSurface,
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .height(34.dp)
                            .border(
                                width = 1.dp,
                                color = if (trimMode == TimelineTrimMode.ROLL) TenshiAccent.copy(alpha = 0.65f) else TenshiBorder,
                                shape = RoundedCornerShape(999.dp),
                            )
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(onClick = onToggleTrimMode),
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp)) {
                            Text(
                                text = trimMode.label,
                                style = TenshiNumericStyle.copy(fontSize = 10.sp),
                                color = if (trimMode == TimelineTrimMode.ROLL) TenshiAccent else TenshiTextSecondary,
                                maxLines = 1,
                            )
                        }
                    }
                }
                if (hasAudio) {
                    Surface(
                        color = if (snapEnabled) TenshiAccent.copy(alpha = 0.14f) else TenshiSurface,
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .height(34.dp)
                            .border(
                                width = 1.dp,
                                color = if (snapEnabled) TenshiAccent.copy(alpha = 0.65f) else TenshiBorder,
                                shape = RoundedCornerShape(999.dp),
                            )
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(onClick = onToggleSnap),
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp)) {
                            Text(
                                text = "Snap ◆",
                                style = TenshiNumericStyle.copy(fontSize = 10.sp),
                                color = if (snapEnabled) TenshiAccent else TenshiTextSecondary,
                                maxLines = 1,
                            )
                        }
                    }
                }

                Surface(
                    color = TenshiSurface,
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier
                        .height(34.dp)
                        .border(1.dp, TenshiBorder, RoundedCornerShape(999.dp)),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 2.dp),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .defaultMinSize(minWidth = 36.dp, minHeight = 34.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable { onZoomChange(-0.25f) },
                        ) {
                            Text(
                                text = "−",
                                style = TenshiNumericStyle.copy(fontSize = 14.sp),
                                color = TenshiTextSecondary,
                            )
                        }
                        Text(
                            text = "%.1fx".format(safeZoom),
                            style = TenshiNumericStyle.copy(fontSize = 10.sp),
                            color = TenshiTextSecondary,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 2.dp),
                        )
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .defaultMinSize(minWidth = 36.dp, minHeight = 34.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable { onZoomChange(0.25f) },
                        ) {
                            Text(
                                text = "+",
                                style = TenshiNumericStyle.copy(fontSize = 14.sp),
                                color = TenshiTextSecondary,
                            )
                        }
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .pointerInput(Unit) {
                    // 2-finger pinch-to-zoom (0.25x..8.0x) without blocking 1-finger scrub/trim.
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val event = awaitPointerEvent()
                            val pressedCount = event.changes.count { it.pressed }
                            if (pressedCount >= 2) {
                                val zoomChange = event.calculateZoom()
                                if (abs(zoomChange - 1f) > 0.01f) {
                                    latestOnZoomSet((latestZoom * zoomChange).coerceIn(0.25f, 8.0f))
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }
                .pointerInput(pxPerFrame, videoTopPx, videoHeightPx) {
                val velocityTracker = VelocityTracker()
                var dragRemainderPx = 0f
                var dragFrame = 0L
                var activeTrimSlotId: String? = null
                var activeTrimAudioSegId: String? = null
                var activeTrimIsStart = false

                fun snapIfClose(frame: Long): Long {
                    if (!latestSnapEnabled || latestBeats.isEmpty()) return frame
                    val thresholdFrames = (safeFps * 0.09f).roundToLong().coerceAtLeast(3L)
                    val nearest = latestBeats.minByOrNull { abs(it - frame) } ?: return frame
                    return if (abs(nearest - frame) <= thresholdFrames) nearest else frame
                }

                detectHorizontalDragGestures(
                    onDragStart = { startOffset ->
                        inertiaJob?.cancel()
                        inertiaJob = null
                        velocityTracker.resetTracking()
                        dragRemainderPx = 0f
                        dragFrame = latestFrameProvider()
                        activeTrimSlotId = null
                        activeTrimAudioSegId = null

                        // Check if drag started on the selected video slot's left/right Trim handle
                        val selId = latestSelectedSlotId
                        if (selId != null && startOffset.y in videoTopPx..(videoTopPx + videoHeightPx)) {
                            val selSlot = latestSlots.firstOrNull { it.id == selId }
                            if (selSlot != null) {
                                val cx = size.width / 2f
                                val leftX = cx + (selSlot.startFrame - dragFrame) * pxPerFrame
                                val rightX = cx + (selSlot.endFrame - dragFrame) * pxPerFrame
                                val slotWidthPx = (rightX - leftX).coerceAtLeast(1f)
                                val innerReachPx = minOf(trimHandleHitPx, slotWidthPx * 0.45f)
                                val inLeftHandle = startOffset.x in (leftX - trimHandleHitPx)..(leftX + innerReachPx)
                                val inRightHandle = startOffset.x in (rightX - innerReachPx)..(rightX + trimHandleHitPx)
                                val distLeft = abs(startOffset.x - leftX)
                                val distRight = abs(startOffset.x - rightX)
                                if (inLeftHandle && (!inRightHandle || distLeft <= distRight)) {
                                    activeTrimSlotId = selSlot.id
                                    activeTrimIsStart = true
                                } else if (inRightHandle) {
                                    activeTrimSlotId = selSlot.id
                                    activeTrimIsStart = false
                                }
                            }
                        }
                        // Check if drag started on the selected audio segment's left/right Trim handle
                        val selAudioId = latestSelectedAudioSegId
                        if (activeTrimSlotId == null &&
                            selAudioId != null &&
                            startOffset.y in waveTopPx..(waveTopPx + waveHeightPx)
                        ) {
                            val selSeg = latestAudioSegments.firstOrNull { it.id == selAudioId }
                            if (selSeg != null) {
                                val cx = size.width / 2f
                                val leftX = cx + (selSeg.startFrame - dragFrame) * pxPerFrame
                                val rightX = cx + (selSeg.endFrame - dragFrame) * pxPerFrame
                                val distLeft = abs(startOffset.x - leftX)
                                val distRight = abs(startOffset.x - rightX)
                                if (distLeft <= trimHandleHitPx && distLeft <= distRight) {
                                    activeTrimAudioSegId = selSeg.id
                                    activeTrimIsStart = true
                                } else if (distRight <= trimHandleHitPx) {
                                    activeTrimAudioSegId = selSeg.id
                                    activeTrimIsStart = false
                                }
                            }
                        }
                        if (activeTrimSlotId == null && activeTrimAudioSegId == null) {
                            latestOnScrubState(true)
                        }
                    },
                    onDragEnd = {
                        dragRemainderPx = 0f
                        if (activeTrimSlotId != null || activeTrimAudioSegId != null) {
                            activeTrimSlotId = null
                            activeTrimAudioSegId = null
                            return@detectHorizontalDragGestures
                        }
                        val velocityPxPerSec = velocityTracker.calculateVelocity().x
                        val velocityFramesPerSec = (-velocityPxPerSec / pxPerFrame)
                            .coerceIn(-safeFps * 9f, safeFps * 9f)
                        val maxFrame = (latestTotalFrames - 1L).coerceAtLeast(0L)

                        if (abs(velocityFramesPerSec) < safeFps * 0.14f) {
                            val snapped = snapIfClose(dragFrame).coerceIn(0L, maxFrame)
                            if (snapped != dragFrame) {
                                latestOnScrub(snapped)
                            }
                            latestOnScrubState(false)
                        } else {
                            inertiaJob = scope.launch {
                                try {
                                    val decay = exponentialDecay<Float>(frictionMultiplier = 2.4f)
                                    val animState = AnimationState(
                                        initialValue = dragFrame.toFloat(),
                                        initialVelocity = velocityFramesPerSec,
                                    )
                                    animState.animateDecay(decay) {
                                        val nextFrame = value.roundToLong().coerceIn(0L, maxFrame)
                                        if (nextFrame != latestFrameProvider()) {
                                            latestOnScrub(nextFrame)
                                        }
                                        if (value <= 0f || value >= maxFrame.toFloat()) {
                                            cancelAnimation()
                                        }
                                    }
                                    val settled = snapIfClose(latestFrameProvider()).coerceIn(0L, maxFrame)
                                    if (settled != latestFrameProvider()) {
                                        latestOnScrub(settled)
                                    }
                                } finally {
                                    latestOnScrubState(false)
                                }
                            }
                        }
                    },
                    onDragCancel = {
                        dragRemainderPx = 0f
                        val wasTrim = activeTrimSlotId != null || activeTrimAudioSegId != null
                        activeTrimSlotId = null
                        activeTrimAudioSegId = null
                        if (!wasTrim) {
                            latestOnScrubState(false)
                        }
                    },
                ) { change, dragAmount ->
                    change.consume()
                    val trimSlotId = activeTrimSlotId
                    val trimAudioId = activeTrimAudioSegId
                    if (trimSlotId != null) {
                        dragRemainderPx += dragAmount
                        val deltaFrames = (dragRemainderPx / pxPerFrame).toLong()
                        if (deltaFrames != 0L) {
                            dragRemainderPx -= deltaFrames * pxPerFrame
                            val curSlots = latestSlots
                            val idx = curSlots.indexOfFirst { it.id == trimSlotId }
                            if (idx >= 0) {
                                val slot = curSlots[idx]
                                if (latestTrimMode == TimelineTrimMode.ROLL) {
                                    if (activeTrimIsStart && idx > 0) {
                                        val leftNeighbor = curSlots[idx - 1]
                                        latestOnTrimRoll(leftNeighbor.id, slot.startFrame + deltaFrames)
                                    } else if (!activeTrimIsStart && idx < curSlots.lastIndex) {
                                        latestOnTrimRoll(slot.id, slot.endFrame + deltaFrames)
                                    } else {
                                        latestOnTrimRipple(slot.id, activeTrimIsStart, deltaFrames)
                                    }
                                } else {
                                    latestOnTrimRipple(slot.id, activeTrimIsStart, deltaFrames)
                                }
                            }
                        }
                    } else if (trimAudioId != null) {
                        dragRemainderPx += dragAmount
                        val deltaFrames = (dragRemainderPx / pxPerFrame).toLong()
                        if (deltaFrames != 0L) {
                            dragRemainderPx -= deltaFrames * pxPerFrame
                            latestOnTrimAudioRipple(trimAudioId, activeTrimIsStart, deltaFrames)
                        }
                    } else {
                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                        dragRemainderPx += -dragAmount
                        val deltaFrames = (dragRemainderPx / pxPerFrame).toLong()
                        if (deltaFrames != 0L) {
                            dragRemainderPx -= deltaFrames * pxPerFrame
                            dragFrame = (dragFrame + deltaFrames)
                                .coerceIn(0L, (latestTotalFrames - 1L).coerceAtLeast(0L))
                            latestOnScrub(dragFrame)
                        }
                    }
                }
            }
            .pointerInput(pxPerFrame, waveTopPx) {
                detectTapGestures { tapOffset ->
                    inertiaJob?.cancel()
                    inertiaJob = null

                    // Tapping the empty audio lane opens audio picker directly
                    if (!latestHasAudio && tapOffset.y >= waveTopPx) {
                        latestOnAddAudio()
                        return@detectTapGestures
                    }

                    val centerX = size.width / 2f
                    val currentFrame = latestFrameProvider()
                    val tappedFrame = currentFrame + ((tapOffset.x - centerX) / pxPerFrame).roundToLong()
                    val clamped = tappedFrame.coerceIn(0L, (latestTotalFrames - 1L).coerceAtLeast(0L))

                    if (tapOffset.y <= rulerHeightPx) {
                        latestOnSelect(null)
                        latestOnSelectAudio(null)
                        if (latestBeats.isNotEmpty()) {
                            val hitRadiusFrames = (diamondHitRadiusPx / pxPerFrame).roundToLong().coerceAtLeast(3L)
                            val hitBeat = latestBeats.minByOrNull { abs(it - clamped) }
                                ?.takeIf { abs(it - clamped) <= hitRadiusFrames }
                            if (hitBeat != null) {
                                latestOnScrub(hitBeat)
                                return@detectTapGestures
                            }
                        }
                        latestOnScrub(clamped)
                        return@detectTapGestures
                    }

                    latestOnScrub(clamped)
                    if (latestHasAudio && tapOffset.y in waveTopPx..(waveTopPx + waveHeightPx)) {
                        val hitAudio = latestAudioSegments.firstOrNull { clamped in it.startFrame until it.endFrame }
                        if (hitAudio != null) {
                            latestOnSelect(null)
                            latestOnSelectAudio(hitAudio.id)
                            return@detectTapGestures
                        }
                    }
                    if (tapOffset.y in videoTopPx..(videoTopPx + videoHeightPx)) {
                        latestSlots.firstOrNull { clamped in it.startFrame until it.endFrame }?.let { slot ->
                            latestOnSelect(slot.id)
                            return@detectTapGestures
                        }
                    }
                    latestOnSelect(null)
                    latestOnSelectAudio(null)
                }
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val currentFrame = currentFrameProvider()
            val centerX = size.width / 2f
            val pulse = pulseProgress.value

            fun frameToX(frame: Long): Float = centerX + (frame - currentFrame) * pxPerFrame
            fun floatFrameToX(frame: Float): Float = centerX + (frame - currentFrame.toFloat()) * pxPerFrame

            // 1. Ruler background & second ticks
            drawRect(
                color = TenshiRulerBg,
                topLeft = Offset.Zero,
                size = Size(size.width, rulerHeightPx),
            )
            drawLine(
                color = TenshiBorder,
                start = Offset(0f, rulerHeightPx),
                end = Offset(size.width, rulerHeightPx),
                strokeWidth = 1f,
            )

            val totalSecs = ((totalFrames + safeFps - 1L) / safeFps).coerceAtLeast(1L)
            val secStep = when {
                safeZoom < 0.45f -> 5L
                safeZoom < 0.75f -> 2L
                else -> 1L
            }
            var sec = 0L
            while (sec <= totalSecs) {
                val x = frameToX(sec * safeFps)
                if (x in -labelMarginEndPx..(size.width + labelMarginEndPx)) {
                    drawLine(
                        color = TenshiTextTertiary.copy(alpha = 0.7f),
                        start = Offset(x, rulerHeightPx - tickHeightPx),
                        end = Offset(x, rulerHeightPx),
                        strokeWidth = 1f,
                    )
                    if (x in 0f..(size.width - labelMarginEndPx)) {
                        val layout = rulerLabelCache.getOrPut(sec) {
                            textMeasurer.measure("${sec}s", style = tickStyle)
                        }
                        drawText(
                            textLayoutResult = layout,
                            topLeft = Offset(x + tickPadXPx, 1.dp.toPx()),
                        )
                    }
                }
                sec += secStep
            }

            // 2. Video track: REAL video frames tiled cleanly inside every BoxSplit, Winner & Clip slot
            for (slot in slots) {
                val left = frameToX(slot.startFrame)
                val right = frameToX(slot.endFrame)
                if (right < 0f || left > size.width) continue

                val widthPx = (right - left).coerceAtLeast(1f)
                val isSelected = slot.id == selectedSlotId
                var badgeLabel = ""

                clipRect(
                    left = maxOf(0f, left),
                    top = videoTopPx,
                    right = minOf(size.width, right),
                    bottom = videoTopPx + videoHeightPx,
                ) {
                    when (val kind = slot.kind) {
                        is SlotKind.BoxSplit -> {
                            val box = boxById[kind.boxId]
                            val halfH = videoHeightPx / 2f
                            val effSlipA = kind.clipASlipOverride ?: (box?.clipASlipFrame ?: 0L)
                            val effSpeedA = kind.clipASpeedOverride ?: (box?.clipASpeed ?: 1f)
                            val effSlipB = kind.clipBSlipOverride ?: (box?.clipBSlipFrame ?: 0L)
                            val effSpeedB = kind.clipBSpeedOverride ?: (box?.clipBSpeed ?: 1f)
                            val boxNum = boxIndexById[kind.boxId] ?: 1
                            badgeLabel = if (kind.clipASlipOverride != null || kind.clipBSlipOverride != null) {
                                "C$boxNum*"
                            } else {
                                "C$boxNum"
                            }

                            // Top 50%: Clip A real frames + subtle blue edge identity bar
                            val framesA = box?.let { clipThumbnails[it.clipA.uri] }.orEmpty()
                            drawFilmstripRow(
                                frames = framesA,
                                leftPx = left,
                                rightPx = right,
                                topPx = videoTopPx,
                                heightPx = halfH,
                                clipDurationUs = box?.clipA?.durationUs ?: 0L,
                                slipFrame = effSlipA,
                                speed = effSpeedA,
                                slotFrames = (slot.endFrame - slot.startFrame).coerceAtLeast(1L),
                                fps = safeFps,
                                fallbackColor = TenshiSurfaceElevated,
                            )
                            drawRect(
                                color = TenshiClipA,
                                topLeft = Offset(left, videoTopPx),
                                size = Size(widthPx, accentStripePx),
                            )

                            // Bottom 50%: Clip B real frames + subtle rose edge identity bar
                            val framesB = box?.let { clipThumbnails[it.clipB.uri] }.orEmpty()
                            drawFilmstripRow(
                                frames = framesB,
                                leftPx = left,
                                rightPx = right,
                                topPx = videoTopPx + halfH,
                                heightPx = videoHeightPx - halfH,
                                clipDurationUs = box?.clipB?.durationUs ?: 0L,
                                slipFrame = effSlipB,
                                speed = effSpeedB,
                                slotFrames = (slot.endFrame - slot.startFrame).coerceAtLeast(1L),
                                fps = safeFps,
                                fallbackColor = TenshiSurface,
                            )
                            drawRect(
                                color = TenshiClipB,
                                topLeft = Offset(left, videoTopPx + videoHeightPx - accentStripePx),
                                size = Size(widthPx, accentStripePx),
                            )

                            // Crisp thin center divider between Top/Bottom filmstrips
                            drawLine(
                                color = Color.Black.copy(alpha = 0.85f),
                                start = Offset(left, videoTopPx + halfH),
                                end = Offset(right, videoTopPx + halfH),
                                strokeWidth = 1.dp.toPx(),
                            )
                        }

                        is SlotKind.Winner -> {
                            val box = boxById[kind.inheritedFromBoxId]
                            val clip = kind.overrideClip ?: box?.let {
                                if (kind.side == BoxSide.A) it.clipA else it.clipB
                            }
                            val frames = clip?.let { clipThumbnails[it.uri] }.orEmpty()
                            val accent = if (kind.side == BoxSide.A) TenshiClipA else TenshiClipB
                            val boxNum = boxIndexById[kind.inheritedFromBoxId]
                            val isOverridden = kind.overrideClip != null || !kind.inheritTiming
                            val speedSuffix = if (abs(kind.speed - 1f) > 0.04f) " %.1fx".format(kind.speed) else ""
                            val prefix = if (boxNum != null) "C$boxNum·${kind.side.name}" else "Win ${kind.side.name}"
                            badgeLabel = "$prefix${if (isOverridden) "*" else ""}$speedSuffix"

                            drawFilmstripRow(
                                frames = frames,
                                leftPx = left,
                                rightPx = right,
                                topPx = videoTopPx,
                                heightPx = videoHeightPx,
                                clipDurationUs = clip?.durationUs ?: 0L,
                                slipFrame = kind.slipFrame,
                                speed = kind.speed,
                                slotFrames = (slot.endFrame - slot.startFrame).coerceAtLeast(1L),
                                fps = safeFps,
                                fallbackColor = TenshiSurfaceElevated,
                            )
                            drawRect(
                                color = accent,
                                topLeft = Offset(left, videoTopPx),
                                size = Size(widthPx, accentStripePx * 1.2f),
                            )
                        }

                        is SlotKind.Clip -> {
                            val frames = clipThumbnails[kind.clip.uri].orEmpty()
                            val speedSuffix = if (abs(kind.speed - 1f) > 0.04f) " %.1fx".format(kind.speed) else ""
                            badgeLabel = "Clip$speedSuffix"

                            drawFilmstripRow(
                                frames = frames,
                                leftPx = left,
                                rightPx = right,
                                topPx = videoTopPx,
                                heightPx = videoHeightPx,
                                clipDurationUs = kind.clip.durationUs,
                                slipFrame = kind.slipFrame,
                                speed = kind.speed,
                                slotFrames = (slot.endFrame - slot.startFrame).coerceAtLeast(1L),
                                fps = safeFps,
                                fallbackColor = TenshiSurfaceElevated,
                            )
                            drawRect(
                                color = TenshiAccent,
                                topLeft = Offset(left, videoTopPx),
                                size = Size(widthPx, accentStripePx * 1.2f),
                            )
                        }
                    }

                    // Compact slot identity pill (cached TextLayoutResult -> zero per-frame measurement)
                    if (badgeLabel.isNotEmpty() && widthPx >= badgeMinWidthPx) {
                        val badgeLayout = slotBadgeCache.getOrPut(badgeLabel) {
                            textMeasurer.measure(badgeLabel, style = slotBadgeStyle)
                        }
                        val padH = 4.dp.toPx()
                        val padV = 1.5.dp.toPx()
                        val pillW = badgeLayout.size.width + padH * 2f
                        val pillH = badgeLayout.size.height + padV * 2f
                        val pillX = maxOf(left + 4.dp.toPx(), 4.dp.toPx())
                        if (pillX + pillW <= right - 2.dp.toPx()) {
                            drawRoundRect(
                                color = Color.Black.copy(alpha = 0.68f),
                                topLeft = Offset(pillX, videoTopPx + accentStripePx + 3.dp.toPx()),
                                size = Size(pillW, pillH),
                                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                            )
                            drawText(
                                textLayoutResult = badgeLayout,
                                topLeft = Offset(pillX + padH, videoTopPx + accentStripePx + 3.dp.toPx() + padV),
                            )
                        }
                    }
                }

                // Crisp 90° cut border + Trim edge handles on the selected slot
                drawRect(
                    color = if (isSelected) Color.White else TenshiBorder,
                    topLeft = Offset(left, videoTopPx),
                    size = Size(widthPx, videoHeightPx),
                    style = if (isSelected) selectedStroke else normalStroke,
                )
                if (isSelected && widthPx >= trimHandleWidthPx * 2.5f) {
                    drawRoundRect(
                        color = Color.White,
                        topLeft = Offset(left, videoTopPx + 4.dp.toPx()),
                        size = Size(trimHandleWidthPx, videoHeightPx - 8.dp.toPx()),
                        cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                    )
                    drawRoundRect(
                        color = Color.White,
                        topLeft = Offset(right - trimHandleWidthPx, videoTopPx + 4.dp.toPx()),
                        size = Size(trimHandleWidthPx, videoHeightPx - 8.dp.toPx()),
                        cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                    )
                }
            }

            // 2b. Subtle progressive beat placeholders in the unfilled video area
            val filledVideoEnd = slots.lastOrNull()?.endFrame ?: 0L
            if (hasAudio && filledVideoEnd < totalFrames) {
                var cursorF = filledVideoEnd
                val nextBounds = beatMarkerFrames.filter { it in (filledVideoEnd + 1L) until totalFrames } + totalFrames
                for (bEnd in nextBounds) {
                    val left = frameToX(cursorF)
                    val right = frameToX(bEnd)
                    if (right >= 0f && left <= size.width && right > left) {
                        drawRect(
                            color = TenshiSurface.copy(alpha = 0.28f),
                            topLeft = Offset(left, videoTopPx),
                            size = Size((right - left).coerceAtLeast(1f), videoHeightPx),
                        )
                        drawRect(
                            color = TenshiBorder.copy(alpha = 0.45f),
                            topLeft = Offset(left, videoTopPx),
                            size = Size((right - left).coerceAtLeast(1f), videoHeightPx),
                            style = normalStroke,
                        )
                    }
                    cursorF = bEnd
                }
            }

            // 3. Audio waveform track (segmented, tappable, trimmable)
            drawRect(
                color = Color(0xFF101015),
                topLeft = Offset(0f, waveTopPx),
                size = Size(size.width, waveHeightPx),
            )
            drawLine(
                color = TenshiBorder,
                start = Offset(0f, waveTopPx),
                end = Offset(size.width, waveTopPx),
                strokeWidth = 1f,
            )
            drawLine(
                color = TenshiBorder,
                start = Offset(0f, waveTopPx + waveHeightPx),
                end = Offset(size.width, waveTopPx + waveHeightPx),
                strokeWidth = 1f,
            )

            if (!hasAudio) {
                val hx = ((size.width - audioHintLayout.size.width) / 2f).coerceAtLeast(8f)
                val hy = waveTopPx + (waveHeightPx - audioHintLayout.size.height) / 2f
                drawText(textLayoutResult = audioHintLayout, topLeft = Offset(hx, hy))
            } else if (audioSegments.isNotEmpty()) {
                val waveCenterY = waveTopPx + waveHeightPx / 2f
                val minHalfBar = waveStrokePx
                val maxHalfBar = waveHeightPx * 0.40f
                val totalSourceUs = audioDurationUs.takeIf { it > 0L }
                    ?: audioSegments.maxOfOrNull { it.sourceEndUs }?.coerceAtLeast(1L)
                    ?: 1L
                val bucketCount = waveformPeaks.size

                for (seg in audioSegments) {
                    val segLeft = frameToX(seg.startFrame)
                    val segRight = frameToX(seg.endFrame)
                    if (segRight < 0f || segLeft > size.width) continue
                    val segWidth = (segRight - segLeft).coerceAtLeast(1f)
                    val isAudioSelected = seg.id == selectedAudioSegmentId

                    drawRect(
                        color = when {
                            seg.muted -> Color(0xFF18141C)
                            isAudioSelected -> TenshiAccent.copy(alpha = 0.14f)
                            else -> Color(0xFF151922)
                        },
                        topLeft = Offset(segLeft, waveTopPx + 1f),
                        size = Size(segWidth, (waveHeightPx - 2f).coerceAtLeast(1f)),
                    )

                    if (bucketCount > 0) {
                        clipRect(
                            left = maxOf(0f, segLeft),
                            top = waveTopPx,
                            right = minOf(size.width, segRight),
                            bottom = waveTopPx + waveHeightPx,
                        ) {
                            val startFrac = (seg.sourceStartUs.toFloat() / totalSourceUs.toFloat()).coerceIn(0f, 1f)
                            val endFrac = (seg.sourceEndUs.toFloat() / totalSourceUs.toFloat()).coerceIn(startFrac, 1f)
                            val startBucket = floor(startFrac * bucketCount).toInt().coerceIn(0, bucketCount - 1)
                            val endBucket = ceil(endFrac * bucketCount).toInt().coerceIn(startBucket + 1, bucketCount)
                            val spanBuckets = (endBucket - startBucket).coerceAtLeast(1)
                            val segFrames = (seg.endFrame - seg.startFrame).coerceAtLeast(1L).toFloat()

                            for (b in startBucket until endBucket) {
                                val localT = (b - startBucket).toFloat() / spanBuckets.toFloat()
                                val framePos = seg.startFrame + localT * segFrames
                                val x = floatFrameToX(framePos)
                                if (x in 0f..size.width) {
                                    val peak = waveformPeaks[b].coerceIn(0f, 1f)
                                    val color = when {
                                        seg.muted -> TenshiTextTertiary.copy(alpha = 0.25f)
                                        peak > 0.72f -> TenshiAccent.copy(alpha = 0.88f)
                                        else -> TenshiTextSecondary.copy(alpha = 0.45f)
                                    }
                                    val halfBar = (peak * maxHalfBar).coerceAtLeast(minHalfBar)
                                    drawLine(
                                        color = color,
                                        start = Offset(x, waveCenterY - halfBar),
                                        end = Offset(x, waveCenterY + halfBar),
                                        strokeWidth = waveStrokePx,
                                    )
                                }
                            }
                        }
                    }

                    if (seg.muted && segWidth >= badgeMinWidthPx) {
                        val muteLayout = slotBadgeCache.getOrPut("MUDO") {
                            textMeasurer.measure("MUDO", style = slotBadgeStyle)
                        }
                        val mx = maxOf(segLeft + 6.dp.toPx(), 6.dp.toPx())
                        if (mx + muteLayout.size.width < segRight - 4.dp.toPx()) {
                            drawText(
                                textLayoutResult = muteLayout,
                                topLeft = Offset(mx, waveTopPx + 4.dp.toPx()),
                            )
                        }
                    }

                    drawRect(
                        color = if (isAudioSelected) TenshiAccent else TenshiBorder,
                        topLeft = Offset(segLeft, waveTopPx),
                        size = Size(segWidth, waveHeightPx),
                        style = if (isAudioSelected) selectedStroke else normalStroke,
                    )
                    if (isAudioSelected && segWidth >= trimHandleWidthPx * 2.5f) {
                        drawRoundRect(
                            color = TenshiAccent,
                            topLeft = Offset(segLeft, waveTopPx + 4.dp.toPx()),
                            size = Size(trimHandleWidthPx, waveHeightPx - 8.dp.toPx()),
                            cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                        )
                        drawRoundRect(
                            color = TenshiAccent,
                            topLeft = Offset(segRight - trimHandleWidthPx, waveTopPx + 4.dp.toPx()),
                            size = Size(trimHandleWidthPx, waveHeightPx - 8.dp.toPx()),
                            cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                        )
                    }
                }
            } else if (waveformPeaks.isNotEmpty() && totalFrames > 0L) {
                val waveCenterY = waveTopPx + waveHeightPx / 2f
                val framesPerBucket = totalFrames.toFloat() / waveformPeaks.size.toFloat()
                val minHalfBar = waveStrokePx
                val maxHalfBar = waveHeightPx * 0.44f
                for (idx in waveformPeaks.indices) {
                    val framePos = idx * framesPerBucket
                    val x = floatFrameToX(framePos)
                    if (x in 0f..size.width) {
                        val peak = waveformPeaks[idx].coerceIn(0f, 1f)
                        val nearBeat = idx < waveformNearBeat.size && waveformNearBeat[idx]
                        val color = if (nearBeat || peak > 0.72f) {
                            TenshiAccent.copy(alpha = 0.85f)
                        } else {
                            TenshiTextSecondary.copy(alpha = 0.40f)
                        }
                        val halfBar = (peak * maxHalfBar).coerceAtLeast(minHalfBar)
                        drawLine(
                            color = color,
                            start = Offset(x, waveCenterY - halfBar),
                            end = Offset(x, waveCenterY + halfBar),
                            strokeWidth = waveStrokePx,
                        )
                    }
                }
            }

            // 4. Continuous vertical #00E5B8 beat lines + ruler diamonds (◆)
            val diamondCenterY = rulerHeightPx * 0.54f
            for (beatFrame in beatMarkerFrames) {
                val x = frameToX(beatFrame)
                if (x !in -16f..(size.width + 16f)) continue

                drawLine(
                    color = TenshiAccent.copy(alpha = 0.58f),
                    start = Offset(x, diamondCenterY + diamondHalfPx),
                    end = Offset(x, waveTopPx + waveHeightPx),
                    strokeWidth = beatStrokePx,
                )

                val isPulsing = pulse > 0.01f && beatFrame == lastPulsedBeatFrame
                val r = diamondHalfPx * (if (isPulsing) 1f + pulse * 0.55f else 1f)
                reusableDiamondPath.reset()
                reusableDiamondPath.moveTo(x, diamondCenterY - r)
                reusableDiamondPath.lineTo(x + r, diamondCenterY)
                reusableDiamondPath.lineTo(x, diamondCenterY + r)
                reusableDiamondPath.lineTo(x - r, diamondCenterY)
                reusableDiamondPath.close()
                drawPath(path = reusableDiamondPath, color = TenshiAccent)
                drawPath(path = reusableDiamondPath, color = Color(0xFF0A0A0A), style = normalStroke)
            }

            // 5. Fixed central playhead triangle + glowing needle
            val needleColor = if (pulse > 0.05f) TenshiAccent else Color.White
            reusableTriPath.reset()
            reusableTriPath.moveTo(centerX - triangleHalfPx, 0f)
            reusableTriPath.lineTo(centerX + triangleHalfPx, 0f)
            reusableTriPath.lineTo(centerX, triangleHeightPx)
            reusableTriPath.close()
            drawPath(path = reusableTriPath, color = TenshiAccent)
            if (pulse > 0.05f) {
                drawLine(
                    color = TenshiAccent.copy(alpha = 0.45f * pulse),
                    start = Offset(centerX, triangleHeightPx),
                    end = Offset(centerX, size.height),
                    strokeWidth = playheadStrokePx * 3.5f,
                )
            }
            drawLine(
                color = needleColor,
                start = Offset(centerX, triangleHeightPx),
                end = Offset(centerX, size.height),
                strokeWidth = playheadStrokePx,
            )
        }
        }
    }
}

/**
 * Draws tiled real video frames horizontally inside a timeline slot strip, mapping each tile
 * to the corresponding moment (`slipFrame` + `speed`) of the source clip with center-crop.
 */
private fun DrawScope.drawFilmstripRow(
    frames: List<ImageBitmap>,
    leftPx: Float,
    rightPx: Float,
    topPx: Float,
    heightPx: Float,
    clipDurationUs: Long,
    slipFrame: Long,
    speed: Float,
    slotFrames: Long,
    fps: Int,
    fallbackColor: Color,
) {
    val slotWidth = (rightPx - leftPx).coerceAtLeast(1f)
    drawRect(
        color = fallbackColor,
        topLeft = Offset(leftPx, topPx),
        size = Size(slotWidth, heightPx),
    )
    if (frames.isEmpty() || heightPx < 4f) return

    val tileW = (heightPx * 1.15f).coerceAtLeast(20f)
    val visibleStart = maxOf(0f, leftPx)
    val visibleEnd = minOf(size.width, rightPx)
    if (visibleEnd <= visibleStart) return

    val startTileIdx = floor(((visibleStart - leftPx) / tileW).toDouble()).toInt().coerceAtLeast(0)
    val endTileIdx = ceil(((visibleEnd - leftPx) / tileW).toDouble()).toInt()
    val clipDurSec = (clipDurationUs / 1_000_000.0).coerceAtLeast(0.1)
    val slipSec = slipFrame.coerceAtLeast(0L).toDouble() / fps.coerceAtLeast(1).toDouble()
    val slotDurSec = slotFrames.coerceAtLeast(1L).toDouble() / fps.coerceAtLeast(1).toDouble()
    val safeSpeed = speed.takeIf { it.isFinite() }?.coerceIn(0.25f, 4.0f) ?: 1f

    val dstH = heightPx.roundToInt().coerceAtLeast(1)
    val dstW = ceil(tileW.toDouble()).toInt().coerceAtLeast(1)
    val dstY = topPx.roundToInt()

    for (tileIdx in startTileIdx until endTileIdx) {
        val tileLeft = leftPx + tileIdx * tileW
        if (tileLeft > visibleEnd) break
        val fracInSlot = ((tileLeft - leftPx + tileW * 0.5f) / slotWidth).coerceIn(0f, 1f)
        val sourceTimeSec = (slipSec + fracInSlot * slotDurSec * safeSpeed) % clipDurSec
        val frameIndex = ((sourceTimeSec / clipDurSec) * frames.size)
            .toInt()
            .coerceIn(0, frames.lastIndex)
        val bmp = frames[frameIndex]

        // Center-crop bitmap to match tile aspect ratio cleanly
        val bmpW = bmp.width
        val bmpH = bmp.height
        if (bmpW <= 0 || bmpH <= 0) continue
        val tileAspect = tileW / heightPx
        val bmpAspect = bmpW.toFloat() / bmpH.toFloat()
        val srcW: Int
        val srcH: Int
        if (bmpAspect > tileAspect) {
            srcH = bmpH
            srcW = (bmpH * tileAspect).roundToInt().coerceIn(1, bmpW)
        } else {
            srcW = bmpW
            srcH = (bmpW / tileAspect).roundToInt().coerceIn(1, bmpH)
        }
        val srcX = ((bmpW - srcW) / 2).coerceAtLeast(0)
        val srcY = ((bmpH - srcH) / 2).coerceAtLeast(0)

        drawImage(
            image = bmp,
            srcOffset = IntOffset(srcX, srcY),
            srcSize = IntSize(srcW, srcH),
            dstOffset = IntOffset(tileLeft.roundToInt(), dstY),
            dstSize = IntSize(dstW, dstH),
        )
    }
}
