package com.tenshieditor.app.media

import com.tenshieditor.core.SpeedRamp
import com.tenshieditor.core.SpeedRampPoint
import com.tenshieditor.core.SpeedRampPreset
import com.tenshieditor.core.SpeedRampStep
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Pure Kotlin mirror of the Rust core's After Effects-style Speed Graph math.
 * Used identically by [PreviewPlayer], [Media3VideoExporter], [com.tenshieditor.app.ui.editor.ClipTrimSpeedScreen],
 * and JVM unit tests without requiring the native `.so` library.
 */
object SpeedRampMath {
    const val MIN_SPEED: Float = 0.25f
    const val MAX_SPEED: Float = 4.0f
    const val MIN_INFLUENCE: Float = 0.05f
    const val MAX_INFLUENCE: Float = 0.95f
    const val DEFAULT_INFLUENCE: Float = 0.3333f
    const val DEFAULT_RAMP_STEPS: Int = 24
    private const val SIMPSON_SUB_INTERVALS: Int = 64

    val EMPTY_RAMP: SpeedRamp = SpeedRamp(SpeedRampPreset.NONE, emptyList())

    fun clampSpeed(speed: Float): Float =
        if (speed.isFinite()) speed.coerceIn(MIN_SPEED, MAX_SPEED) else 1.0f

    fun clampInfluence(influence: Float): Float =
        if (influence.isFinite()) influence.coerceIn(MIN_INFLUENCE, MAX_INFLUENCE) else DEFAULT_INFLUENCE

    fun isActive(ramp: SpeedRamp?): Boolean {
        if (ramp == null) return false
        if (ramp.preset == SpeedRampPreset.NONE) return false
        return ramp.preset != SpeedRampPreset.CUSTOM || ramp.points.size >= 2
    }

    fun presetPoints(preset: SpeedRampPreset): List<SpeedRampPoint> {
        fun pt(pos: Float, speed: Float, inf: Float) =
            SpeedRampPoint(position = pos, speed = speed, inInfluence = inf, outInfluence = inf)
        return when (preset) {
            SpeedRampPreset.NONE, SpeedRampPreset.CUSTOM -> emptyList()
            SpeedRampPreset.EASE_IN -> listOf(pt(0.0f, 0.35f, 0.45f), pt(1.0f, 2.60f, 0.45f))
            SpeedRampPreset.EASE_OUT -> listOf(pt(0.0f, 2.60f, 0.45f), pt(1.0f, 0.35f, 0.45f))
            SpeedRampPreset.BULLET -> listOf(pt(0.0f, 2.50f, 0.40f), pt(0.5f, 0.30f, 0.55f), pt(1.0f, 2.50f, 0.40f))
            SpeedRampPreset.JUMP_CUT -> listOf(pt(0.0f, 0.60f, 0.40f), pt(0.5f, 3.20f, 0.50f), pt(1.0f, 0.60f, 0.40f))
            SpeedRampPreset.MONTAGE -> listOf(
                pt(0.0f, 1.80f, 0.35f),
                pt(0.32f, 0.45f, 0.45f),
                pt(0.68f, 1.00f, 0.35f),
                pt(1.0f, 2.20f, 0.40f),
            )
        }
    }

    fun normalizePoints(ramp: SpeedRamp?, fallbackSpeed: Float): List<SpeedRampPoint> {
        val base = clampSpeed(fallbackSpeed)
        val raw = when {
            ramp == null || ramp.preset == SpeedRampPreset.NONE -> listOf(
                SpeedRampPoint(0.0f, base, DEFAULT_INFLUENCE, DEFAULT_INFLUENCE),
                SpeedRampPoint(1.0f, base, DEFAULT_INFLUENCE, DEFAULT_INFLUENCE),
            )
            ramp.points.isNotEmpty() -> ramp.points
            else -> presetPoints(ramp.preset)
        }
        if (raw.size < 2) {
            return listOf(
                SpeedRampPoint(0.0f, base, DEFAULT_INFLUENCE, DEFAULT_INFLUENCE),
                SpeedRampPoint(1.0f, base, DEFAULT_INFLUENCE, DEFAULT_INFLUENCE),
            )
        }
        val sorted = raw.take(8).map { p ->
            SpeedRampPoint(
                position = if (p.position.isFinite()) p.position.coerceIn(0.0f, 1.0f) else 0.0f,
                speed = clampSpeed(p.speed),
                inInfluence = clampInfluence(p.inInfluence),
                outInfluence = clampInfluence(p.outInfluence),
            )
        }.sortedBy { it.position }.toMutableList()
        sorted[0] = sorted[0].copy(position = 0.0f)
        sorted[sorted.lastIndex] = sorted.last().copy(position = 1.0f)
        return sorted
    }

    fun sanitize(ramp: SpeedRamp?, fallbackSpeed: Float): SpeedRamp {
        if (!isActive(ramp) || ramp == null) return EMPTY_RAMP
        return SpeedRamp(preset = ramp.preset, points = normalizePoints(ramp, fallbackSpeed))
    }

    private fun evalCubicBezier1d(p0: Double, p1: Double, p2: Double, p3: Double, u: Double): Double {
        val inv = 1.0 - u
        return inv * inv * inv * p0 +
            3.0 * inv * inv * u * p1 +
            3.0 * inv * u * u * p2 +
            u * u * u * p3
    }

    private fun evalCubicBezierDeriv(p0: Double, p1: Double, p2: Double, p3: Double, u: Double): Double {
        val inv = 1.0 - u
        return 3.0 * inv * inv * (p1 - p0) +
            6.0 * inv * u * (p2 - p1) +
            3.0 * u * u * (p3 - p2)
    }

    fun evaluate(ramp: SpeedRamp?, fallbackSpeed: Float, normT: Float): Float {
        if (!isActive(ramp)) return clampSpeed(fallbackSpeed)
        val pts = normalizePoints(ramp, fallbackSpeed)
        val t = if (normT.isFinite()) normT.coerceIn(0.0f, 1.0f).toDouble() else 0.0
        if (t <= 0.0) return pts.first().speed
        if (t >= 1.0) return pts.last().speed

        var segIdx = 0
        for (i in 0 until (pts.size - 1)) {
            if (t <= pts[i + 1].position.toDouble()) {
                segIdx = i
                break
            }
        }
        val a = pts[segIdx]
        val b = pts[segIdx + 1]
        val t0 = a.position.toDouble()
        val t1 = b.position.toDouble()
        val dt = (t1 - t0).coerceAtLeast(1e-6)
        val p1x = t0 + a.outInfluence.toDouble() * dt
        val p2x = t1 - b.inInfluence.toDouble() * dt

        var lo = 0.0
        var hi = 1.0
        var u = ((t - t0) / dt).coerceIn(0.0, 1.0)
        repeat(8) {
            val x = evalCubicBezier1d(t0, p1x, p2x, t1, u) - t
            if (abs(x) < 1e-6) return@repeat
            if (x < 0.0) lo = u else hi = u
            val dx = evalCubicBezierDeriv(t0, p1x, p2x, t1, u)
            u = if (abs(dx) > 1e-6) {
                val next = u - x / dx
                if (next > lo && next < hi) next else 0.5 * (lo + hi)
            } else {
                0.5 * (lo + hi)
            }
        }
        val v0 = a.speed.toDouble()
        val v1 = b.speed.toDouble()
        return clampSpeed(evalCubicBezier1d(v0, v0, v1, v1, u).toFloat())
    }

    fun computeSourceOffsetUs(
        ramp: SpeedRamp?,
        fallbackSpeed: Float,
        slotDurationUs: Long,
        outputOffsetUs: Long,
    ): Long {
        if (slotDurationUs <= 0L || outputOffsetUs <= 0L) return 0L
        val clampedOut = outputOffsetUs.coerceAtMost(slotDurationUs)
        if (!isActive(ramp)) {
            return (clampedOut.toDouble() * clampSpeed(fallbackSpeed).toDouble()).roundToLong().coerceAtLeast(0L)
        }
        val tEnd = clampedOut.toDouble() / slotDurationUs.toDouble()
        val h = tEnd / SIMPSON_SUB_INTERVALS.toDouble()
        var sum = evaluate(ramp, fallbackSpeed, 0.0f).toDouble() +
            evaluate(ramp, fallbackSpeed, tEnd.toFloat()).toDouble()
        for (i in 1 until SIMPSON_SUB_INTERVALS) {
            val ti = i.toDouble() * h
            val coeff = if (i % 2 == 1) 4.0 else 2.0
            sum += coeff * evaluate(ramp, fallbackSpeed, ti.toFloat()).toDouble()
        }
        val avgIntegral = (h / 3.0) * sum
        return (avgIntegral * slotDurationUs.toDouble()).roundToLong().coerceAtLeast(0L)
    }

    fun computeConsumedSourceUs(slotDurationUs: Long, fallbackSpeed: Float, ramp: SpeedRamp?): Long =
        computeSourceOffsetUs(ramp, fallbackSpeed, slotDurationUs, slotDurationUs)

    fun buildSteps(
        ramp: SpeedRamp?,
        fallbackSpeed: Float,
        slotDurationUs: Long,
        stepCount: Int = DEFAULT_RAMP_STEPS,
    ): List<SpeedRampStep> {
        if (slotDurationUs <= 0L) return emptyList()
        if (!isActive(ramp)) {
            val safeSpeed = clampSpeed(fallbackSpeed)
            val srcEnd = (slotDurationUs.toDouble() * safeSpeed.toDouble()).roundToLong().coerceAtLeast(1L)
            return listOf(
                SpeedRampStep(
                    outputStartUs = 0L,
                    outputEndUs = slotDurationUs,
                    sourceStartUs = 0L,
                    sourceEndUs = srcEnd,
                    speed = safeSpeed,
                )
            )
        }
        val n = stepCount.coerceIn(1, 64).toLong()
        val out = ArrayList<SpeedRampStep>(n.toInt())
        var prevSrc = 0L
        for (i in 0L until n) {
            val outStart = (slotDurationUs * i) / n
            val outEnd = if (i == n - 1L) slotDurationUs else (slotDurationUs * (i + 1L)) / n
            val outDur = (outEnd - outStart).coerceAtLeast(1L)
            val rawSrcEnd = computeSourceOffsetUs(ramp, fallbackSpeed, slotDurationUs, outEnd)
            val srcEnd = maxOf(rawSrcEnd, prevSrc + 1L)
            val stepSpeed = clampSpeed(((srcEnd - prevSrc).toDouble() / outDur.toDouble()).toFloat())
            out += SpeedRampStep(
                outputStartUs = outStart,
                outputEndUs = outEnd,
                sourceStartUs = prevSrc,
                sourceEndUs = srcEnd,
                speed = stepSpeed,
            )
            prevSrc = srcEnd
        }
        return out
    }
}
