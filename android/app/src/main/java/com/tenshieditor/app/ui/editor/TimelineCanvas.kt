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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.tenshieditor.app.ui.theme.TenshiAccent
import com.tenshieditor.app.ui.theme.TenshiAccentSecondary
import com.tenshieditor.app.ui.theme.TenshiBorder
import com.tenshieditor.app.ui.theme.TenshiSurface
import com.tenshieditor.app.ui.theme.TenshiSurfaceElevated
import com.tenshieditor.core.BoxSide
import com.tenshieditor.core.SlotKind
import com.tenshieditor.core.TimelineSlot
import kotlin.math.roundToLong

private const val PIXELS_PER_FRAME = 3.5f

/**
 * Alight Motion-style fixed-center playhead timeline:
 * - Top track: 90° perpendicular contiguous video blocks (zero gaps).
 * - Bottom track: audio waveform peaks + beat markers locked to integer frames.
 */
@Composable
fun TimelineCanvas(
    slots: List<TimelineSlot>,
    beatMarkerFrames: List<Long>,
    waveformPeaks: List<Float>,
    currentFrame: Long,
    totalFrames: Long,
    selectedSlotId: String?,
    onScrubToFrame: (Long) -> Unit,
    onSelectSlot: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestFrame by rememberUpdatedState(currentFrame)
    val latestSlots by rememberUpdatedState(slots)
    val latestTotalFrames by rememberUpdatedState(totalFrames)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(172.dp)
            .background(TenshiSurface)
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, dragAmount ->
                    change.consume()
                    val deltaFrames = (-dragAmount / PIXELS_PER_FRAME).roundToLong()
                    if (deltaFrames != 0L) {
                        onScrubToFrame(latestFrame + deltaFrames)
                    }
                }
            }
            .pointerInput(Unit) {
                detectTapGestures { tapOffset ->
                    val centerX = size.width / 2f
                    val tappedFrame = latestFrame + ((tapOffset.x - centerX) / PIXELS_PER_FRAME).roundToLong()
                    val clamped = tappedFrame.coerceIn(0L, (latestTotalFrames - 1L).coerceAtLeast(0L))
                    onScrubToFrame(clamped)
                    latestSlots.firstOrNull { clamped in it.startFrame until it.endFrame }?.let { slot ->
                        onSelectSlot(slot.id)
                    }
                }
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val centerX = size.width / 2f
            val videoTop = 16f
            val videoHeight = 64f
            val waveTop = 96f
            val waveHeight = 56f

            fun frameToX(frame: Long): Float = centerX + (frame - currentFrame) * PIXELS_PER_FRAME

            // 1. Video track: perpendicular 90° contiguous blocks (zero gaps)
            for (slot in slots) {
                val left = frameToX(slot.startFrame)
                val right = frameToX(slot.endFrame)
                if (right < 0f || left > size.width) continue

                val fillColor = when (val kind = slot.kind) {
                    is SlotKind.BoxSplit -> TenshiSurfaceElevated
                    is SlotKind.Winner -> if (kind.side == BoxSide.A) {
                        TenshiAccent.copy(alpha = 0.38f)
                    } else {
                        TenshiAccentSecondary.copy(alpha = 0.38f)
                    }
                }
                val isSelected = slot.id == selectedSlotId

                drawRect(
                    color = fillColor,
                    topLeft = Offset(left, videoTop),
                    size = Size((right - left).coerceAtLeast(1f), videoHeight),
                )
                drawRect(
                    color = if (isSelected) Color.White else TenshiBorder,
                    topLeft = Offset(left, videoTop),
                    size = Size((right - left).coerceAtLeast(1f), videoHeight),
                    style = Stroke(width = if (isSelected) 2.5f else 1f),
                )
            }

            // 2. Audio waveform track
            if (waveformPeaks.isNotEmpty() && totalFrames > 0L) {
                val waveCenterY = waveTop + waveHeight / 2f
                val framesPerBucket = totalFrames.toFloat() / waveformPeaks.size.toFloat()
                waveformPeaks.forEachIndexed { idx, amp ->
                    val x = frameToX((idx * framesPerBucket).roundToLong())
                    if (x in 0f..size.width) {
                        val halfBar = (amp.coerceIn(0f, 1f) * (waveHeight * 0.46f)).coerceAtLeast(2f)
                        drawLine(
                            color = TenshiAccent.copy(alpha = 0.65f),
                            start = Offset(x, waveCenterY - halfBar),
                            end = Offset(x, waveCenterY + halfBar),
                            strokeWidth = 2f,
                        )
                    }
                }
            }

            // 3. Beat markers locked to integer frame grid
            for (beatFrame in beatMarkerFrames) {
                val x = frameToX(beatFrame)
                if (x in 0f..size.width) {
                    drawLine(
                        color = Color(0xFFFFD166),
                        start = Offset(x, videoTop),
                        end = Offset(x, waveTop + waveHeight),
                        strokeWidth = 1.5f,
                    )
                }
            }

            // 4. Fixed central playhead needle
            drawLine(
                color = Color.White,
                start = Offset(centerX, 0f),
                end = Offset(centerX, size.height),
                strokeWidth = 2.5f,
            )
        }
    }
}
