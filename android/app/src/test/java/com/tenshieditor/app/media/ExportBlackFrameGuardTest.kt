package com.tenshieditor.app.media

import com.tenshieditor.core.BoxSide
import com.tenshieditor.core.BoxSplitGeometry
import com.tenshieditor.core.CropTransform
import com.tenshieditor.core.ExportPlan
import com.tenshieditor.core.ExportSlotKind
import com.tenshieditor.core.ExportSlotPlan
import com.tenshieditor.core.PixelRect
import com.tenshieditor.core.VideoCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportBlackFrameGuardTest {

    private fun solidRgba(r: Int, g: Int, b: Int): ByteArray {
        val out = ByteArray(ExportBlackFrameGuard.SAMPLE_BYTE_COUNT)
        for (i in 0 until ExportBlackFrameGuard.SAMPLE_SIZE * ExportBlackFrameGuard.SAMPLE_SIZE) {
            out[i * 4] = r.toByte()
            out[i * 4 + 1] = g.toByte()
            out[i * 4 + 2] = b.toByte()
            out[i * 4 + 3] = 255.toByte()
        }
        return out
    }

    private fun splitRgba(topR: Int, topG: Int, topB: Int, botR: Int, botG: Int, botB: Int): ByteArray {
        val out = ByteArray(ExportBlackFrameGuard.SAMPLE_BYTE_COUNT)
        for (row in 0 until ExportBlackFrameGuard.SAMPLE_SIZE) {
            // OpenGL bottom-up: rows 8..15 are TOP half (Clip A), rows 0..7 are BOTTOM half (Clip B)
            val isTop = row >= 8
            val r = if (isTop) topR else botR
            val g = if (isTop) topG else botG
            val b = if (isTop) topB else botB
            for (col in 0 until ExportBlackFrameGuard.SAMPLE_SIZE) {
                val base = (row * ExportBlackFrameGuard.SAMPLE_SIZE + col) * 4
                out[base] = r.toByte()
                out[base + 1] = g.toByte()
                out[base + 2] = b.toByte()
                out[base + 3] = 255.toByte()
            }
        }
        return out
    }

    private fun samplePlan(slipAUs: Long = 2_500_000L, slipBUs: Long = 0L, winnerSlipUs: Long = 1_500_000L): ExportPlan {
        val geom = BoxSplitGeometry(
            rectA = PixelRect(0u, 0u, 1080u, 720u),
            rectB = PixelRect(0u, 720u, 1080u, 720u),
        )
        return ExportPlan(
            width = 1080u,
            height = 1440u,
            fps = 60u,
            codec = VideoCodec.H264,
            keyframeIntervalFrames = 30u,
            canCopyAudio = false,
            audioUri = null,
            audioVolume = 1f,
            audioMuted = false,
            audioSegments = emptyList(),
            totalFrames = 120L,
            totalDurationUs = 2_000_000L,
            slots = listOf(
                ExportSlotPlan(
                    slotId = "slot-0",
                    startUs = 0L,
                    endUs = 1_000_000L,
                    durationUs = 1_000_000L,
                    kind = ExportSlotKind.BoxSplit(
                        clipAUri = "content://a",
                        clipADurationUs = 5_000_000L,
                        clipASlipUs = slipAUs,
                        clipASpeed = 1f,
                        clipASpeedRamp = SpeedRampMath.EMPTY_RAMP,
                        clipAScale = 1f,
                        clipACropX = 0f,
                        clipACropY = 0f,
                        clipAVolume = 1f,
                        clipAMuted = true,
                        clipBUri = "content://b",
                        clipBDurationUs = 5_000_000L,
                        clipBSlipUs = slipBUs,
                        clipBSpeed = 1f,
                        clipBSpeedRamp = SpeedRampMath.EMPTY_RAMP,
                        clipBScale = 1f,
                        clipBCropX = 0f,
                        clipBCropY = 0f,
                        clipBVolume = 1f,
                        clipBMuted = true,
                        geometry = geom,
                    ),
                ),
                ExportSlotPlan(
                    slotId = "slot-1",
                    startUs = 1_000_000L,
                    endUs = 2_000_000L,
                    durationUs = 1_000_000L,
                    kind = ExportSlotKind.Winner(
                        clipUri = "content://a",
                        clipDurationUs = 5_000_000L,
                        slipUs = winnerSlipUs,
                        speed = 1f,
                        speedRamp = SpeedRampMath.EMPTY_RAMP,
                        crop = CropTransform(1f, 0f, 0f),
                        volume = 1f,
                        muted = true,
                    ),
                ),
            ),
        )
    }

    @Test
    fun isRegionBlack_detects_solid_black_and_avoids_false_positives_on_dark_scenes() {
        assertTrue(ExportBlackFrameGuard.isRegionBlack(solidRgba(0, 0, 0), InspectionRegion.FULL))
        assertTrue(ExportBlackFrameGuard.isRegionBlack(solidRgba(5, 6, 7), InspectionRegion.FULL))
        // Dark anime scene (luma ~35) must NOT trigger false positive
        assertFalse(ExportBlackFrameGuard.isRegionBlack(solidRgba(35, 35, 38), InspectionRegion.FULL))

        // Top half (Clip A) black while Bottom half (Clip B) visible -> only TOP_HALF_GL flags black
        val topBlackOnly = splitRgba(topR = 2, topG = 2, topB = 2, botR = 110, botG = 90, botB = 80)
        assertTrue(ExportBlackFrameGuard.isRegionBlack(topBlackOnly, InspectionRegion.TOP_HALF_GL))
        assertFalse(ExportBlackFrameGuard.isRegionBlack(topBlackOnly, InspectionRegion.BOTTOM_HALF_GL))
        assertFalse(ExportBlackFrameGuard.isRegionBlack(topBlackOnly, InspectionRegion.FULL))
    }

    @Test
    fun tryShiftClipBackOneSecond_shifts_exact_side_and_prevents_infinite_retry_loops() {
        val plan = samplePlan(slipAUs = 2_500_000L, slipBUs = 0L, winnerSlipUs = 1_500_000L)

        // Clip A at 2.5s -> shifts back 1s to 1.5s, leaving Winner untouched
        val incA = BlackClipIncident(0, "slot-0", BoxSide.A, 250_000L)
        val adjA = ExportBlackFrameGuard.tryShiftClipBackOneSecond(plan, incA, emptySet())
        assertNotNull(adjA)
        val updatedSplit = adjA!!.updatedPlan.slots[0].kind as ExportSlotKind.BoxSplit
        assertEquals(1_500_000L, updatedSplit.clipASlipUs)
        assertEquals(0L, updatedSplit.clipBSlipUs)
        assertEquals(1_500_000L, (adjA.updatedPlan.slots[1].kind as ExportSlotKind.Winner).slipUs)

        // Second retry on the same (slot-0, A) is blocked -> returns null to escalate to exact error
        val secondAttempt = ExportBlackFrameGuard.tryShiftClipBackOneSecond(
            adjA.updatedPlan,
            incA,
            setOf(adjA.retryKey),
        )
        assertNull(secondAttempt)

        // Clip B already at 0.0s -> cannot shift earlier -> returns null immediately
        val incB = BlackClipIncident(0, "slot-0", BoxSide.B, 250_000L)
        assertNull(ExportBlackFrameGuard.tryShiftClipBackOneSecond(plan, incB, emptySet()))
    }

    @Test
    fun formatBlackClipError_includes_block_number_side_and_timestamp() {
        val plan = samplePlan()
        val inc = BlackClipIncident(0, "slot-0", BoxSide.A, 4_200_000L)
        val msgTried = ExportBlackFrameGuard.formatBlackClipError(plan, inc, triedAutoShift = true)
        assertTrue(msgTried.contains("Clip A"))
        assertTrue(msgTried.contains("#1"))
        assertTrue(msgTried.contains("00:04.2"))
        assertTrue(msgTried.contains("recuar 1s"))

        val msgZero = ExportBlackFrameGuard.formatBlackClipError(plan, inc, triedAutoShift = false)
        assertTrue(msgZero.contains("0.0s"))
    }
}
