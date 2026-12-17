package com.tenshieditor.app.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.tenshieditor.app.ui.theme.TenshiAccent
import com.tenshieditor.app.ui.theme.TenshiAccentSecondary
import com.tenshieditor.app.ui.theme.TenshiBeatGold
import com.tenshieditor.app.ui.theme.TenshiBorder
import com.tenshieditor.app.ui.theme.TenshiSurface
import com.tenshieditor.app.ui.theme.TenshiSurfaceElevated
import com.tenshieditor.core.BoxSide
import com.tenshieditor.core.SlotKind
import com.tenshieditor.core.TimelineSlot
import kotlin.math.roundToLong

/**
 * Alight Motion-style fixed-center playhead timeline:
 * - Top track: 90° perpendicular contiguous video blocks (zero gaps).
 * - Bottom track: audio waveform peaks + beat markers locked to integer frames.
 * - All geometry scales via `dp.toPx()` for uniform proportions across 320-480+ dpi phones.
 * - Reads `currentFrameProvider()` only in the Canvas draw phase to prevent 60fps recomposition churn.
 */
@Composable
fun TimelineCanvas(
    slots: List<TimelineSlot>,
    beatMarkerFrames: List<Long>,
    waveformPeaks: List<Float>,
    currentFrameProvider: () -> Long,
    totalFrames: Long,
    selectedSlotId: String?,
    onScrubToFrame: (Long) -> Unit,
    onSelectSlot: (String) -> Unit,
    onScrubStateChanged: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val pxPerFrame = remember(density) { with(density) { 2.4.dp.toPx() } }
    val videoTopPx = remember(density) { with(density) { 12.dp.toPx() } }
    val videoHeightPx = remember(density) { with(density) { 64.dp.toPx() } }
    val waveTopPx = remember(density) { with(density) { 88.dp.toPx() } }
    val waveHeightPx = remember(density) { with(density) { 60.dp.toPx() } }

    val selectedStroke = remember(density) { Stroke(width = with(density) { 2.dp.toPx() }) }
    val normalStroke = remember(density) { Stroke(width = with(density) { 1.dp.toPx() }) }
    val waveStrokePx = remember(density) { with(density) { 1.5.dp.toPx() } }
    val beatStrokePx = remember(density) { with(density) { 1.25.dp.toPx() } }
    val playheadStrokePx = remember(density) { with(density) { 2.dp.toPx() } }

    val winnerAColor = remember { TenshiAccent.copy(alpha = 0.40f) }
    val winnerBColor = remember { TenshiAccentSecondary.copy(alpha = 0.40f) }
    val waveColor = remember { TenshiAccent.copy(alpha = 0.68f) }

    val latestFrameProvider by rememberUpdatedState(currentFrameProvider)
    val latestSlots by rememberUpdatedState(slots)
    val latestTotalFrames by rememberUpdatedState(totalFrames)
    val latestOnScrub by rememberUpdatedState(onScrubToFrame)
    val latestOnSelect by rememberUpdatedState(onSelectSlot)
    val latestOnScrubState by rememberUpdatedState(onScrubStateChanged)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(164.dp)
            .background(TenshiSurface)
            .pointerInput(pxPerFrame) {
                var dragRemainderPx = 0f
                var dragFrame = 0L
                detectHorizontalDragGestures(
                    onDragStart = {
                        dragRemainderPx = 0f
                        dragFrame = latestFrameProvider()
                        latestOnScrubState(true)
                    },
                    onDragEnd = {
                        dragRemainderPx = 0f
                        latestOnScrubState(false)
                    },
                    onDragCancel = {
                        dragRemainderPx = 0f
                        latestOnScrubState(false)
                    },
                ) { change, dragAmount ->
                    change.consume()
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
                    val centerX = size.width / 2f
                    val currentFrame = latestFrameProvider()
                    val tappedFrame = currentFrame + ((tapOffset.x - centerX) / pxPerFrame).roundToLong()
                    val clamped = tappedFrame.coerceIn(0L, (latestTotalFrames - 1L).coerceAtLeast(0L))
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

            fun frameToX(frame: Long): Float = centerX + (frame - currentFrame) * pxPerFrame
            fun floatFrameToX(frame: Float): Float = centerX + (frame - currentFrame.toFloat()) * pxPerFrame

            // 1. Video track: perpendicular 90° contiguous blocks (zero gaps)
            for (slot in slots) {
                val left = frameToX(slot.startFrame)
                val right = frameToX(slot.endFrame)
                if (right < 0f || left > size.width) continue

                val fillColor = when (val kind = slot.kind) {
                    is SlotKind.BoxSplit -> TenshiSurfaceElevated
                    is SlotKind.Winner -> if (kind.side == BoxSide.A) winnerAColor else winnerBColor
                }
                val isSelected = slot.id == selectedSlotId
                val rectSize = Size((right - left).coerceAtLeast(1f), videoHeightPx)
                val topLeft = Offset(left, videoTopPx)

                drawRect(color = fillColor, topLeft = topLeft, size = rectSize)
                drawRect(
                    color = if (isSelected) Color.White else TenshiBorder,
                    topLeft = topLeft,
                    size = rectSize,
                    style = if (isSelected) selectedStroke else normalStroke,
                )
            }

            // 2. Audio waveform track (float frame spacing prevents clumping)
            if (waveformPeaks.isNotEmpty() && totalFrames > 0L) {
                val waveCenterY = waveTopPx + waveHeightPx / 2f
                val framesPerBucket = totalFrames.toFloat() / waveformPeaks.size.toFloat()
                val minHalfBar = waveStrokePx
                val maxHalfBar = waveHeightPx * 0.46f
                for (idx in waveformPeaks.indices) {
                    val x = floatFrameToX(idx * framesPerBucket)
                    if (x in 0f..size.width) {
                        val halfBar = (waveformPeaks[idx].coerceIn(0f, 1f) * maxHalfBar)
                            .coerceAtLeast(minHalfBar)
                        drawLine(
                            color = waveColor,
                            start = Offset(x, waveCenterY - halfBar),
                            end = Offset(x, waveCenterY + halfBar),
                            strokeWidth = waveStrokePx,
                        )
                    }
                }
            }

            // 3. Beat markers locked to integer frame grid
            for (beatFrame in beatMarkerFrames) {
                val x = frameToX(beatFrame)
                if (x in 0f..size.width) {
                    drawLine(
                        color = TenshiBeatGold,
                        start = Offset(x, videoTopPx),
                        end = Offset(x, waveTopPx + waveHeightPx),
                        strokeWidth = beatStrokePx,
                    )
                }
            }

            // 4. Fixed central playhead needle
            drawLine(
                color = Color.White,
                start = Offset(centerX, 0f),
                end = Offset(centerX, size.height),
                strokeWidth = playheadStrokePx,
            )
        }
    }
}
