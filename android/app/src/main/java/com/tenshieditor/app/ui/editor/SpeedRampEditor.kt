package com.tenshieditor.app.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tenshieditor.app.media.SpeedRampMath
import com.tenshieditor.app.ui.theme.TenshiAccent
import com.tenshieditor.app.ui.theme.TenshiBorder
import com.tenshieditor.app.ui.theme.TenshiMonoStyle
import com.tenshieditor.app.ui.theme.TenshiSurfaceElevated
import com.tenshieditor.app.ui.theme.TenshiTextPrimary
import com.tenshieditor.app.ui.theme.TenshiTextSecondary
import com.tenshieditor.core.SpeedRamp
import com.tenshieditor.core.SpeedRampPoint
import com.tenshieditor.core.SpeedRampPreset
import kotlin.math.hypot
import kotlin.math.roundToInt

private val RAMP_PRESETS: List<Pair<SpeedRampPreset, String>> = listOf(
    SpeedRampPreset.NONE to "Nenhum",
    SpeedRampPreset.EASE_IN to "Ease In",
    SpeedRampPreset.EASE_OUT to "Ease Out",
    SpeedRampPreset.BULLET to "Bullet",
    SpeedRampPreset.JUMP_CUT to "Jump Cut",
    SpeedRampPreset.MONTAGE to "Montage",
    SpeedRampPreset.CUSTOM to "Livre",
)

/**
 * Interactive After Effects-style Speed Graph curve editor:
 * - Presets (`Ease In`, `Ease Out`, `Bullet`, `Jump Cut`, `Montage`, `Livre`).
 * - Draggable cubic Bézier keyframes with horizontal tangents (zero unintended rewind).
 * - Per-point **Influence** slider (`5%..95%`) mirroring AE Keyframe Velocity.
 * - `+ Ponto` (up to 6 points) and `Remover` (inner points).
 */
@Composable
fun SpeedRampEditor(
    ramp: SpeedRamp,
    fallbackSpeed: Float,
    playheadNormT: Float?,
    onRampChange: (SpeedRamp) -> Unit,
    modifier: Modifier = Modifier,
) {
    val activePoints = remember(ramp, fallbackSpeed) {
        if (SpeedRampMath.isActive(ramp)) {
            SpeedRampMath.normalizePoints(ramp, fallbackSpeed)
        } else {
            listOf(
                SpeedRampPoint(0.0f, SpeedRampMath.clampSpeed(fallbackSpeed), 0.3333f, 0.3333f),
                SpeedRampPoint(1.0f, SpeedRampMath.clampSpeed(fallbackSpeed), 0.3333f, 0.3333f),
            )
        }
    }
    var selectedIdx by remember(ramp.preset) { mutableIntStateOf(0) }
    val safeSelectedIdx = selectedIdx.coerceIn(0, activePoints.lastIndex.coerceAtLeast(0))
    val selectedPoint = activePoints.getOrNull(safeSelectedIdx)
    val latestPoints by rememberUpdatedState(activePoints)
    val latestOnRampChange by rememberUpdatedState(onRampChange)

    val speedRangeMin = SpeedRampMath.MIN_SPEED
    val speedRangeMax = SpeedRampMath.MAX_SPEED

    fun speedToY(speed: Float, height: Float, pad: Float): Float {
        val norm = ((speed - speedRangeMin) / (speedRangeMax - speedRangeMin)).coerceIn(0f, 1f)
        return pad + (1f - norm) * (height - pad * 2f)
    }

    fun yToSpeed(y: Float, height: Float, pad: Float): Float {
        val usable = (height - pad * 2f).coerceAtLeast(1f)
        val norm = (1f - ((y - pad) / usable)).coerceIn(0f, 1f)
        val raw = speedRangeMin + norm * (speedRangeMax - speedRangeMin)
        return ((raw * 20f).roundToInt() / 20f).coerceIn(speedRangeMin, speedRangeMax)
    }

    fun posToX(pos: Float, width: Float, pad: Float): Float =
        pad + pos.coerceIn(0f, 1f) * (width - pad * 2f)

    fun xToPos(x: Float, width: Float, pad: Float): Float {
        val usable = (width - pad * 2f).coerceAtLeast(1f)
        return ((x - pad) / usable).coerceIn(0f, 1f)
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Preset Chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            RAMP_PRESETS.forEach { (preset, label) ->
                val selected = ramp.preset == preset
                Surface(
                    color = if (selected) TenshiAccent.copy(alpha = 0.18f) else TenshiSurfaceElevated,
                    shape = RoundedCornerShape(9.dp),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minHeight = 38.dp)
                        .border(
                            width = 1.dp,
                            color = if (selected) TenshiAccent else TenshiBorder,
                            shape = RoundedCornerShape(9.dp),
                        )
                        .clip(RoundedCornerShape(9.dp))
                        .clickable {
                            when (preset) {
                                SpeedRampPreset.NONE -> onRampChange(SpeedRampMath.EMPTY_RAMP)
                                SpeedRampPreset.CUSTOM -> {
                                    val seed = if (SpeedRampMath.isActive(ramp)) activePoints else listOf(
                                        SpeedRampPoint(0.0f, 1.8f, 0.40f, 0.40f),
                                        SpeedRampPoint(0.5f, 0.45f, 0.50f, 0.50f),
                                        SpeedRampPoint(1.0f, 1.8f, 0.40f, 0.40f),
                                    )
                                    selectedIdx = (seed.size / 2).coerceIn(0, seed.lastIndex)
                                    onRampChange(SpeedRamp(SpeedRampPreset.CUSTOM, seed))
                                }
                                else -> {
                                    val pts = SpeedRampMath.presetPoints(preset)
                                    selectedIdx = (pts.size / 2).coerceIn(0, pts.lastIndex.coerceAtLeast(0))
                                    onRampChange(SpeedRamp(preset, pts))
                                }
                            }
                        },
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp)) {
                        Text(
                            text = label,
                            style = TenshiMonoStyle.copy(
                                fontSize = 11.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            ),
                            color = if (selected) TenshiAccent else TenshiTextSecondary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        // Speed Graph Canvas
        val padDp = 16.dp
        val refSpeeds = listOf(0.25f, 1.0f, 2.0f, 4.0f)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(208.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF0A0A0E))
                .border(1.dp, TenshiBorder, RoundedCornerShape(12.dp)),
        ) {
            Canvas(
                modifier = Modifier
                    .matchParentSize()
                    .pointerInput(Unit) {
                        val padPx = padDp.toPx()
                        val hitRadius = 28.dp.toPx()
                        detectTapGestures { offset ->
                            val pts = latestPoints
                            val hit = pts.indices.minByOrNull { i ->
                                val px = posToX(pts[i].position, size.width.toFloat(), padPx)
                                val py = speedToY(pts[i].speed, size.height.toFloat(), padPx)
                                hypot(offset.x - px, offset.y - py)
                            }
                            if (hit != null) {
                                val px = posToX(pts[hit].position, size.width.toFloat(), padPx)
                                val py = speedToY(pts[hit].speed, size.height.toFloat(), padPx)
                                if (hypot(offset.x - px, offset.y - py) <= hitRadius) {
                                    selectedIdx = hit
                                }
                            }
                        }
                    }
                    .pointerInput(Unit) {
                        val padPx = padDp.toPx()
                        val hitRadius = 34.dp.toPx()
                        var dragIndex = -1
                        detectDragGestures(
                            onDragStart = { start ->
                                val pts = latestPoints
                                val nearest = pts.indices.minByOrNull { i ->
                                    val px = posToX(pts[i].position, size.width.toFloat(), padPx)
                                    val py = speedToY(pts[i].speed, size.height.toFloat(), padPx)
                                    hypot(start.x - px, start.y - py)
                                }
                                dragIndex = if (nearest != null) {
                                    val px = posToX(pts[nearest].position, size.width.toFloat(), padPx)
                                    val py = speedToY(pts[nearest].speed, size.height.toFloat(), padPx)
                                    if (hypot(start.x - px, start.y - py) <= hitRadius) nearest else -1
                                } else -1
                                if (dragIndex >= 0) selectedIdx = dragIndex
                            },
                            onDragEnd = { dragIndex = -1 },
                            onDragCancel = { dragIndex = -1 },
                            onDrag = { change, _ ->
                                if (dragIndex !in latestPoints.indices) return@detectDragGestures
                                change.consume()
                                val pts = latestPoints.toMutableList()
                                val isEndpoint = dragIndex == 0 || dragIndex == pts.lastIndex
                                val nextPos = if (isEndpoint) {
                                    if (dragIndex == 0) 0.0f else 1.0f
                                } else {
                                    val minP = (pts[dragIndex - 1].position + 0.05f).coerceAtMost(0.95f)
                                    val maxP = (pts[dragIndex + 1].position - 0.05f).coerceAtLeast(minP)
                                    xToPos(change.position.x, size.width.toFloat(), padPx).coerceIn(minP, maxP)
                                }
                                val nextSpeed = yToSpeed(change.position.y, size.height.toFloat(), padPx)
                                pts[dragIndex] = pts[dragIndex].copy(position = nextPos, speed = nextSpeed)
                                latestOnRampChange(SpeedRamp(SpeedRampPreset.CUSTOM, pts))
                            },
                        )
                    },
            ) {
                val w = size.width
                val h = size.height
                val padPx = padDp.toPx()
                val dashEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)

                // Horizontal speed reference grid lines
                refSpeeds.forEach { spd ->
                    val y = speedToY(spd, h, padPx)
                    val isUnity = spd == 1.0f
                    drawLine(
                        color = if (isUnity) TenshiAccent.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.08f),
                        start = Offset(padPx, y),
                        end = Offset(w - padPx, y),
                        strokeWidth = if (isUnity) 1.5f else 1f,
                        pathEffect = if (isUnity) dashEffect else null,
                    )
                }

                // Vertical quarter guides
                for (q in 1..3) {
                    val x = posToX(q * 0.25f, w, padPx)
                    drawLine(
                        color = Color.White.copy(alpha = 0.05f),
                        start = Offset(x, padPx),
                        end = Offset(x, h - padPx),
                        strokeWidth = 1f,
                    )
                }

                // Sample smooth cubic Bézier curve directly via shared math
                val previewRamp = SpeedRamp(SpeedRampPreset.CUSTOM, activePoints)
                val curvePath = Path()
                val fillPath = Path()
                val samples = 64
                for (i in 0..samples) {
                    val t = i.toFloat() / samples.toFloat()
                    val spd = SpeedRampMath.evaluate(previewRamp, fallbackSpeed, t)
                    val x = posToX(t, w, padPx)
                    val y = speedToY(spd, h, padPx)
                    if (i == 0) {
                        curvePath.moveTo(x, y)
                        fillPath.moveTo(x, h - padPx)
                        fillPath.lineTo(x, y)
                    } else {
                        curvePath.lineTo(x, y)
                        fillPath.lineTo(x, y)
                    }
                }
                fillPath.lineTo(posToX(1f, w, padPx), h - padPx)
                fillPath.close()

                drawPath(
                    path = fillPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(TenshiAccent.copy(alpha = 0.28f), TenshiAccent.copy(alpha = 0.02f)),
                        startY = padPx,
                        endY = h - padPx,
                    ),
                )
                drawPath(
                    path = curvePath,
                    color = TenshiAccent,
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )

                // Live playhead cursor
                if (playheadNormT != null) {
                    val px = posToX(playheadNormT.coerceIn(0f, 1f), w, padPx)
                    drawLine(
                        color = Color.White.copy(alpha = 0.75f),
                        start = Offset(px, padPx),
                        end = Offset(px, h - padPx),
                        strokeWidth = 1.5.dp.toPx(),
                    )
                }

                // AE-style Influence tangent handles + draggable nodes
                activePoints.forEachIndexed { idx, pt ->
                    val cx = posToX(pt.position, w, padPx)
                    val cy = speedToY(pt.speed, h, padPx)
                    val isSelected = idx == safeSelectedIdx
                    if (isSelected) {
                        val handleColor = Color.White.copy(alpha = 0.55f)
                        if (idx > 0) {
                            val prev = activePoints[idx - 1]
                            val hx = posToX(pt.position - pt.inInfluence * (pt.position - prev.position), w, padPx)
                            drawLine(handleColor, Offset(cx, cy), Offset(hx, cy), strokeWidth = 1.5.dp.toPx())
                            drawCircle(Color.White, radius = 3.5.dp.toPx(), center = Offset(hx, cy))
                        }
                        if (idx < activePoints.lastIndex) {
                            val next = activePoints[idx + 1]
                            val hx = posToX(pt.position + pt.outInfluence * (next.position - pt.position), w, padPx)
                            drawLine(handleColor, Offset(cx, cy), Offset(hx, cy), strokeWidth = 1.5.dp.toPx())
                            drawCircle(Color.White, radius = 3.5.dp.toPx(), center = Offset(hx, cy))
                        }
                    }
                    drawCircle(
                        color = Color(0xFF0A0A0E),
                        radius = if (isSelected) 9.dp.toPx() else 7.dp.toPx(),
                        center = Offset(cx, cy),
                    )
                    drawCircle(
                        color = if (isSelected) Color.White else TenshiAccent,
                        radius = if (isSelected) 6.5.dp.toPx() else 5.dp.toPx(),
                        center = Offset(cx, cy),
                    )
                }
            }

            // Minimal axis labels
            Column(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(horizontal = 6.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(38.dp),
            ) {
                Text("4x", style = TenshiMonoStyle.copy(fontSize = 9.sp), color = TenshiTextSecondary)
                Text("2x", style = TenshiMonoStyle.copy(fontSize = 9.sp), color = TenshiTextSecondary)
                Text("1x", style = TenshiMonoStyle.copy(fontSize = 9.sp), color = TenshiAccent)
                Text("0.25x", style = TenshiMonoStyle.copy(fontSize = 9.sp), color = TenshiTextSecondary)
            }
        }

        // Point controls: Add / Remove + Selected Point Readout + AE Influence slider
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CompactNudgeChip("+ Ponto") {
                if (activePoints.size >= 6) return@CompactNudgeChip
                // Insert midpoint inside the widest interval
                var bestIdx = 0
                var bestGap = -1f
                for (i in 0 until activePoints.lastIndex) {
                    val gap = activePoints[i + 1].position - activePoints[i].position
                    if (gap > bestGap) {
                        bestGap = gap
                        bestIdx = i
                    }
                }
                if (bestGap < 0.08f) return@CompactNudgeChip
                val midPos = (activePoints[bestIdx].position + activePoints[bestIdx + 1].position) * 0.5f
                val midSpeed = SpeedRampMath.evaluate(
                    SpeedRamp(SpeedRampPreset.CUSTOM, activePoints),
                    fallbackSpeed,
                    midPos,
                )
                val next = activePoints.toMutableList()
                next.add(
                    bestIdx + 1,
                    SpeedRampPoint(midPos, midSpeed, 0.40f, 0.40f),
                )
                selectedIdx = bestIdx + 1
                onRampChange(SpeedRamp(SpeedRampPreset.CUSTOM, next))
            }

            if (activePoints.size > 2 && safeSelectedIdx in 1 until activePoints.lastIndex) {
                CompactNudgeChip("Remover") {
                    val next = activePoints.toMutableList()
                    next.removeAt(safeSelectedIdx)
                    selectedIdx = (safeSelectedIdx - 1).coerceAtLeast(0)
                    onRampChange(SpeedRamp(SpeedRampPreset.CUSTOM, next))
                }
            }

            if (selectedPoint != null) {
                Text(
                    text = "Pt #${safeSelectedIdx + 1}: %.2fx @ %d%%".format(
                        selectedPoint.speed,
                        (selectedPoint.position * 100f).roundToInt(),
                    ),
                    style = TenshiMonoStyle.copy(fontSize = 10.5.sp),
                    color = TenshiTextPrimary,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        if (selectedPoint != null && SpeedRampMath.isActive(ramp)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Suavidade (Influence)",
                        style = MaterialTheme.typography.labelSmall,
                        color = TenshiTextSecondary,
                    )
                    Text(
                        text = "${(selectedPoint.outInfluence * 100f).roundToInt()}%",
                        style = TenshiMonoStyle.copy(fontSize = 10.5.sp),
                        color = TenshiAccent,
                    )
                }
                Slider(
                    value = selectedPoint.outInfluence,
                    onValueChange = { raw ->
                        val clamped = SpeedRampMath.clampInfluence(raw)
                        val next = activePoints.toMutableList()
                        next[safeSelectedIdx] = next[safeSelectedIdx].copy(
                            inInfluence = clamped,
                            outInfluence = clamped,
                        )
                        onRampChange(SpeedRamp(SpeedRampPreset.CUSTOM, next))
                    },
                    valueRange = SpeedRampMath.MIN_INFLUENCE..SpeedRampMath.MAX_INFLUENCE,
                    colors = SliderDefaults.colors(
                        thumbColor = TenshiAccent,
                        activeTrackColor = TenshiAccent,
                        inactiveTrackColor = TenshiBorder,
                    ),
                )
            }
        }
    }
}
