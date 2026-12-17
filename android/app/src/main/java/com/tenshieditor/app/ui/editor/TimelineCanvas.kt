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
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tenshieditor.app.ui.theme.LocalTenshiMotion
import com.tenshieditor.app.ui.theme.TenshiAccent
import com.tenshieditor.app.ui.theme.TenshiBorder
import com.tenshieditor.app.ui.theme.TenshiClipA
import com.tenshieditor.app.ui.theme.TenshiClipB
import com.tenshieditor.app.ui.theme.TenshiMonoStyle
import com.tenshieditor.app.ui.theme.TenshiRulerBg
import com.tenshieditor.app.ui.theme.TenshiSurface
import com.tenshieditor.app.ui.theme.TenshiTextSecondary
import com.tenshieditor.app.ui.theme.TenshiTextTertiary
import com.tenshieditor.app.ui.theme.TenshiTimelineBg
import com.tenshieditor.core.BoxSide
import com.tenshieditor.core.ClipBox
import com.tenshieditor.core.SlotKind
import com.tenshieditor.core.TimelineSlot
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Alight Motion-style fixed-center playhead timeline with real momentum inertia:
 * - Horizontal drag + exponential decay fling (`animateDecay`) + optional magnetic `Snap ◆`.
 * - Top ruler with clickable `#00E5B8` beat diamonds (`◆`) that pulse on playhead cross.
 * - Continuous vertical `#00E5B8` beat lines spanning ruler, video blocks, and waveform.
 * - Strict 90° perpendicular contiguous video blocks (zero gap) + bottom `K1..Kn` kick guide.
 * - Draw-phase frame reads prevent 60fps recomposition churn.
 */
@Composable
fun TimelineCanvas(
    slots: List<TimelineSlot>,
    boxes: List<ClipBox>,
    beatMarkerFrames: List<Long>,
    waveformPeaks: List<Float>,
    currentFrameProvider: () -> Long,
    totalFrames: Long,
    fps: Int,
    selectedSlotId: String?,
    snapEnabled: Boolean,
    zoom: Float,
    isPlaying: Boolean,
    onScrubToFrame: (Long) -> Unit,
    onSelectSlot: (String) -> Unit,
    onToggleSnap: () -> Unit,
    onZoomChange: (Float) -> Unit,
    onScrubStateChanged: (Boolean) -> Unit = {},
    timelineHeight: Dp = 198.dp,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val motion = LocalTenshiMotion.current
    val scope = rememberCoroutineScope()
    val textMeasurer = rememberTextMeasurer()

    val safeFps = fps.coerceAtLeast(30)
    val safeZoom = zoom.coerceIn(0.5f, 2.5f)
    val pxPerSec = remember(density, safeZoom) { with(density) { (112.dp * safeZoom).toPx() } }
    val pxPerFrame = remember(pxPerSec, safeFps) { pxPerSec / safeFps.toFloat() }

    // Scale vertical track geometry proportionally for compact (640dp) and landscape screens.
    val heightScale = (timelineHeight / 198.dp).coerceIn(0.62f, 1.0f)
    val rulerHeightPx = remember(density, heightScale) { with(density) { (34.dp * heightScale).toPx() } }
    val videoTopPx = remember(density, heightScale) { with(density) { (40.dp * heightScale).toPx() } }
    val videoHeightPx = remember(density, heightScale) { with(density) { (68.dp * heightScale).toPx() } }
    val waveTopPx = remember(density, heightScale) { with(density) { (116.dp * heightScale).toPx() } }
    val waveHeightPx = remember(density, heightScale) { with(density) { (54.dp * heightScale).toPx() } }
    val guideTopPx = remember(density, heightScale) { with(density) { (174.dp * heightScale).toPx() } }
    val diamondHitRadiusPx = remember(density) { with(density) { 18.dp.toPx() } }
    val minSlotLabelWidthPx = remember(density) { with(density) { 42.dp.toPx() } }
    val tickHeightPx = remember(density) { with(density) { 6.dp.toPx() } }
    val tickPadXPx = remember(density) { with(density) { 3.dp.toPx() } }
    val slotPadXPx = remember(density) { with(density) { 4.dp.toPx() } }
    val labelMarginEndPx = remember(density) { with(density) { 24.dp.toPx() } }

    val selectedStroke = remember(density) { Stroke(width = with(density) { 2.dp.toPx() }) }
    val normalStroke = remember(density) { Stroke(width = with(density) { 1.dp.toPx() }) }
    val waveStrokePx = remember(density) { with(density) { 1.8.dp.toPx() } }
    val beatStrokePx = remember(density) { with(density) { 1.15.dp.toPx() } }
    val playheadStrokePx = remember(density) { with(density) { 1.75.dp.toPx() } }
    val diamondHalfPx = remember(density) { with(density) { 5.5.dp.toPx() } }
    val triangleHalfPx = remember(density) { with(density) { 6.dp.toPx() } }
    val triangleHeightPx = remember(density) { with(density) { 8.5.dp.toPx() } }

    val boxIndexById = remember(boxes) {
        boxes.mapIndexed { idx, box -> box.id to (idx + 1) }.toMap()
    }
    val beatSet = remember(beatMarkerFrames) { beatMarkerFrames.toSet() }

    // Beat-cross pulse animation via snapshotFlow so currentFrameProvider stays out of composition
    // and advancing frames never cancels the pulse fade-out mid-flight.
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
    val latestBeats by rememberUpdatedState(beatMarkerFrames)
    val latestTotalFrames by rememberUpdatedState(totalFrames)
    val latestSnapEnabled by rememberUpdatedState(snapEnabled)
    val latestOnScrub by rememberUpdatedState(onScrubToFrame)
    val latestOnSelect by rememberUpdatedState(onSelectSlot)
    val latestOnScrubState by rememberUpdatedState(onScrubStateChanged)

    val labelStyle = remember { TenshiMonoStyle.copy(fontSize = 9.sp, color = Color.White) }
    val tickStyle = remember { TenshiMonoStyle.copy(fontSize = 9.sp, color = TenshiTextTertiary) }
    val kickStyle = remember { TenshiMonoStyle.copy(fontSize = 9.sp, color = TenshiAccent) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(timelineHeight)
            .background(TenshiTimelineBg)
            .pointerInput(pxPerFrame) {
                val velocityTracker = VelocityTracker()
                var dragRemainderPx = 0f
                var dragFrame = 0L

                fun snapIfClose(frame: Long): Long {
                    if (!latestSnapEnabled) return frame
                    val thresholdFrames = (safeFps * 0.09f).roundToLong().coerceAtLeast(3L)
                    val nearest = latestBeats.minByOrNull { abs(it - frame) } ?: return frame
                    return if (abs(nearest - frame) <= thresholdFrames) nearest else frame
                }

                detectHorizontalDragGestures(
                    onDragStart = {
                        inertiaJob?.cancel()
                        inertiaJob = null
                        velocityTracker.resetTracking()
                        dragRemainderPx = 0f
                        dragFrame = latestFrameProvider()
                        latestOnScrubState(true)
                    },
                    onDragEnd = {
                        dragRemainderPx = 0f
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
                        latestOnScrubState(false)
                    },
                ) { change, dragAmount ->
                    change.consume()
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
            .pointerInput(pxPerFrame) {
                detectTapGestures { tapOffset ->
                    inertiaJob?.cancel()
                    inertiaJob = null
                    val centerX = size.width / 2f
                    val currentFrame = latestFrameProvider()
                    val tappedFrame = currentFrame + ((tapOffset.x - centerX) / pxPerFrame).roundToLong()
                    val clamped = tappedFrame.coerceIn(0L, (latestTotalFrames - 1L).coerceAtLeast(0L))

                    // Tap on ruler diamond jumps directly to nearest beat marker (dp-scaled radius)
                    if (tapOffset.y <= rulerHeightPx) {
                        val hitRadiusFrames = (diamondHitRadiusPx / pxPerFrame).roundToLong().coerceAtLeast(3L)
                        val hitBeat = latestBeats.minByOrNull { abs(it - clamped) }
                            ?.takeIf { abs(it - clamped) <= hitRadiusFrames }
                        if (hitBeat != null) {
                            latestOnScrub(hitBeat)
                            return@detectTapGestures
                        }
                    }

                    latestOnScrub(clamped)
                    latestSlots.firstOrNull { clamped in it.startFrame until it.endFrame }?.let { slot ->
                        latestOnSelect(slot.id)
                    }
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
            for (sec in 0L..totalSecs) {
                val x = frameToX(sec * safeFps)
                if (x in -labelMarginEndPx..(size.width + labelMarginEndPx)) {
                    drawLine(
                        color = TenshiTextTertiary.copy(alpha = 0.7f),
                        start = Offset(x, rulerHeightPx - tickHeightPx),
                        end = Offset(x, rulerHeightPx),
                        strokeWidth = 1f,
                    )
                    if (x in 0f..(size.width - labelMarginEndPx)) {
                        drawText(
                            textMeasurer = textMeasurer,
                            text = "${sec}s",
                            topLeft = Offset(x + tickPadXPx, 1.dp.toPx()),
                            style = tickStyle,
                        )
                    }
                }
            }

            // 2. Video track: strict 90° perpendicular contiguous blocks (zero gaps)
            for (slot in slots) {
                val left = frameToX(slot.startFrame)
                val right = frameToX(slot.endFrame)
                if (right < 0f || left > size.width) continue

                val widthPx = (right - left).coerceAtLeast(1f)
                val isSelected = slot.id == selectedSlotId

                when (val kind = slot.kind) {
                    is SlotKind.BoxSplit -> {
                        val halfH = videoHeightPx / 2f
                        drawRect(
                            color = TenshiClipA.copy(alpha = 0.28f),
                            topLeft = Offset(left, videoTopPx),
                            size = Size(widthPx, halfH),
                        )
                        drawRect(
                            color = TenshiClipB.copy(alpha = 0.28f),
                            topLeft = Offset(left, videoTopPx + halfH),
                            size = Size(widthPx, videoHeightPx - halfH),
                        )
                        drawLine(
                            color = TenshiAccent.copy(alpha = 0.65f),
                            start = Offset(left, videoTopPx + halfH),
                            end = Offset(left + widthPx, videoTopPx + halfH),
                            strokeWidth = 1f,
                        )
                    }
                    is SlotKind.Winner -> {
                        val tint = if (kind.side == BoxSide.A) TenshiClipA else TenshiClipB
                        drawRect(
                            color = tint.copy(alpha = 0.42f),
                            topLeft = Offset(left, videoTopPx),
                            size = Size(widthPx, videoHeightPx),
                        )
                    }
                }

                // Crisp 90° cut border
                drawRect(
                    color = if (isSelected) Color.White else TenshiBorder,
                    topLeft = Offset(left, videoTopPx),
                    size = Size(widthPx, videoHeightPx),
                    style = if (isSelected) selectedStroke else normalStroke,
                )

                // Slot compact label (clamped inside visible viewport so drawText never gets negative maxWidth)
                val labelX = maxOf(left + slotPadXPx, slotPadXPx)
                val visibleSpanPx = minOf(right, size.width) - labelX
                if (labelX < size.width - labelMarginEndPx && visibleSpanPx > minSlotLabelWidthPx) {
                    val label = when (val kind = slot.kind) {
                        is SlotKind.BoxSplit -> "C${boxIndexById[kind.boxId] ?: 1} A/B"
                        is SlotKind.Winner -> {
                            val sideChar = if (kind.side == BoxSide.A) "A" else "B"
                            if (kind.overrideClip != null) "$sideChar*" else sideChar
                        }
                    }
                    drawText(
                        textMeasurer = textMeasurer,
                        text = label,
                        topLeft = Offset(labelX, videoTopPx + videoHeightPx - 14.dp.toPx()),
                        style = labelStyle,
                    )
                }
            }

            // 3. Audio waveform track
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

            if (waveformPeaks.isNotEmpty() && totalFrames > 0L) {
                val waveCenterY = waveTopPx + waveHeightPx / 2f
                val framesPerBucket = totalFrames.toFloat() / waveformPeaks.size.toFloat()
                val minHalfBar = waveStrokePx
                val maxHalfBar = waveHeightPx * 0.44f
                for (idx in waveformPeaks.indices) {
                    val framePos = idx * framesPerBucket
                    val x = floatFrameToX(framePos)
                    if (x in 0f..size.width) {
                        val peak = waveformPeaks[idx].coerceIn(0f, 1f)
                        val nearBeat = beatSet.any { abs(it - framePos.roundToLong()) <= (safeFps / 12).coerceAtLeast(2) }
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

            // 4. Continuous vertical #00E5B8 beat lines + ruler diamonds (◆) + K1..Kn guide
            val diamondCenterY = rulerHeightPx * 0.54f
            for ((index, beatFrame) in beatMarkerFrames.withIndex()) {
                val x = frameToX(beatFrame)
                if (x !in -16f..(size.width + 16f)) continue

                // Continuous vertical line across ruler -> clips -> waveform
                drawLine(
                    color = TenshiAccent.copy(alpha = 0.58f),
                    start = Offset(x, diamondCenterY + diamondHalfPx),
                    end = Offset(x, waveTopPx + waveHeightPx),
                    strokeWidth = beatStrokePx,
                )

                // Ruler diamond (pulses when playhead crosses this beat)
                val isPulsing = pulse > 0.01f && beatFrame == lastPulsedBeatFrame
                val r = diamondHalfPx * (if (isPulsing) 1f + pulse * 0.55f else 1f)
                val diamondPath = Path().apply {
                    moveTo(x, diamondCenterY - r)
                    lineTo(x + r, diamondCenterY)
                    lineTo(x, diamondCenterY + r)
                    lineTo(x - r, diamondCenterY)
                    close()
                }
                drawPath(path = diamondPath, color = TenshiAccent)
                drawPath(path = diamondPath, color = Color(0xFF0A0A0A), style = normalStroke)

                // Bottom Kick label K1, K2...
                if (x in 0f..(size.width - labelMarginEndPx) && guideTopPx + 10.dp.toPx() <= size.height) {
                    drawText(
                        textMeasurer = textMeasurer,
                        text = "K${index + 1}",
                        topLeft = Offset(x + tickPadXPx, guideTopPx),
                        style = kickStyle,
                    )
                }
            }

            // 5. Fixed central playhead triangle + glowing needle
            val needleColor = if (pulse > 0.05f) TenshiAccent else Color.White
            val triPath = Path().apply {
                moveTo(centerX - triangleHalfPx, 0f)
                lineTo(centerX + triangleHalfPx, 0f)
                lineTo(centerX, triangleHeightPx)
                close()
            }
            drawPath(path = triPath, color = TenshiAccent)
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

        // Top-right floating controls: Snap ◆ & Timeline Zoom (- 1.0x +) with comfortable touch targets
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 2.dp, end = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                color = TenshiSurface.copy(alpha = 0.94f),
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .heightIn(min = 32.dp)
                    .border(
                        width = 1.dp,
                        color = if (snapEnabled) TenshiAccent.copy(alpha = 0.6f) else TenshiBorder,
                        shape = RoundedCornerShape(999.dp),
                    )
                    .clip(RoundedCornerShape(999.dp))
                    .clickable(onClick = onToggleSnap),
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp)) {
                    Text(
                        text = "Snap ◆",
                        style = TenshiMonoStyle.copy(fontSize = 10.sp),
                        color = if (snapEnabled) TenshiAccent else TenshiTextSecondary,
                        maxLines = 1,
                    )
                }
            }

            Surface(
                color = TenshiSurface.copy(alpha = 0.94f),
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier
                    .heightIn(min = 32.dp)
                    .border(1.dp, TenshiBorder, RoundedCornerShape(999.dp)),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 2.dp),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 32.dp, minHeight = 32.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .clickable { onZoomChange(-0.25f) },
                    ) {
                        Text(
                            text = "−",
                            style = TenshiMonoStyle.copy(fontSize = 13.sp),
                            color = TenshiTextSecondary,
                        )
                    }
                    Text(
                        text = "%.1fx".format(safeZoom),
                        style = TenshiMonoStyle.copy(fontSize = 9.5.sp),
                        color = TenshiTextSecondary,
                        maxLines = 1,
                    )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 32.dp, minHeight = 32.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .clickable { onZoomChange(0.25f) },
                    ) {
                        Text(
                            text = "+",
                            style = TenshiMonoStyle.copy(fontSize = 13.sp),
                            color = TenshiTextSecondary,
                        )
                    }
                }
            }
        }
    }
}
