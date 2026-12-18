package com.tenshieditor.app.media

import com.tenshieditor.core.BoxSide
import com.tenshieditor.core.ExportPlan
import com.tenshieditor.core.ExportSlotKind
import java.util.Locale

enum class InspectionRegion {
    FULL,
    TOP_HALF_GL,
    BOTTOM_HALF_GL,
}

data class BlackClipIncident(
    val slotIndex: Int,
    val slotId: String,
    val side: BoxSide?,
    val timestampUs: Long,
)

data class RetryAdjustment(
    val updatedPlan: ExportPlan,
    val retryKey: String,
    val statusMessage: String,
)

data class SlotInspectionSchedule(
    val slotIndex: Int,
    val slotId: String,
    val startUs: Long,
    val endUs: Long,
    val isBoxSplit: Boolean,
    val checkpointTimestampsUs: List<Long>,
)

/**
 * Pure deterministic black-frame analysis and `b -> a` auto-recovery logic for Media3 exports.
 *
 * - Evaluates a tiny `16x16` RGBA OpenGL readback (1 KB) without allocations.
 * - Accounts for OpenGL bottom-up row ordering: rows `9..14` = Top half (Clip A),
 *   rows `1..6` = Bottom half (Clip B), skipping the 1-pixel outer border & center seam.
 * - Flags a region black ONLY when `meanLuma < 10.0` AND `maxLuma < 24` across all sampled
 *   checkpoints in a slot, avoiding false positives on dark scenes or brief 1-frame fades.
 * - On incident, first tries shifting the affected clip 1 second earlier (`slipUs - 1_000_000L`,
 *   clamped >= 0) up to 1 retry per `(slotId, side)` and max 3 retries per export; if already
 *   at `0.0s` or still black after shifting back, escalates immediately with an exact error.
 */
object ExportBlackFrameGuard {

    const val SAMPLE_SIZE: Int = 16
    const val SAMPLE_BYTE_COUNT: Int = SAMPLE_SIZE * SAMPLE_SIZE * 4
    const val ONE_SECOND_US: Long = 1_000_000L
    const val MAX_TOTAL_RETRIES: Int = 3

    private const val MEAN_LUMA_THRESHOLD: Double = 10.0
    private const val MAX_LUMA_THRESHOLD: Int = 24

    fun retryKey(slotId: String, side: BoxSide?): String =
        "$slotId:${side?.name ?: "FULL"}"

    fun buildSchedules(plan: ExportPlan): List<SlotInspectionSchedule> =
        plan.slots.mapIndexedNotNull { idx, slot ->
            val dur = (slot.endUs - slot.startUs).coerceAtLeast(0L)
            if (dur < 30_000L) return@mapIndexedNotNull null
            val checkpoints = if (dur < 150_000L) {
                listOf(
                    slot.startUs + (dur * 35L) / 100L,
                    slot.startUs + (dur * 70L) / 100L,
                )
            } else {
                listOf(
                    slot.startUs + (dur * 25L) / 100L,
                    slot.startUs + (dur * 55L) / 100L,
                    slot.startUs + (dur * 80L) / 100L,
                )
            }.distinct().sorted()

            SlotInspectionSchedule(
                slotIndex = idx,
                slotId = slot.slotId,
                startUs = slot.startUs,
                endUs = slot.endUs,
                isBoxSplit = slot.kind is ExportSlotKind.BoxSplit,
                checkpointTimestampsUs = checkpoints,
            )
        }

    /**
     * Evaluates whether the specified region inside a `16x16` OpenGL RGBA buffer (row 0 = bottom,
     * row 15 = top) is completely black/blank.
     */
    fun isRegionBlack(rgba16x16: ByteArray, region: InspectionRegion): Boolean {
        if (rgba16x16.size < SAMPLE_BYTE_COUNT) return false
        val rowRange = when (region) {
            InspectionRegion.FULL -> 1..14
            InspectionRegion.TOP_HALF_GL -> 9..14
            InspectionRegion.BOTTOM_HALF_GL -> 1..6
        }
        val colRange = 1..14

        var lumaSum = 0L
        var maxLuma = 0
        var count = 0
        for (row in rowRange) {
            val rowOffset = row * SAMPLE_SIZE * 4
            for (col in colRange) {
                val base = rowOffset + col * 4
                val r = rgba16x16[base].toInt() and 0xFF
                val g = rgba16x16[base + 1].toInt() and 0xFF
                val b = rgba16x16[base + 2].toInt() and 0xFF
                val luma = (77 * r + 150 * g + 29 * b) ushr 8
                lumaSum += luma
                if (luma > maxLuma) maxLuma = luma
                count++
            }
        }
        if (count == 0) return false
        val meanLuma = lumaSum.toDouble() / count.toDouble()
        return meanLuma < MEAN_LUMA_THRESHOLD && maxLuma < MAX_LUMA_THRESHOLD
    }

    /**
     * Attempts solution `b`: shifts the offending clip 1 second earlier (`slipUs - 1s`, clamped >= 0).
     * Returns `null` when that `(slotId, side)` was already retried, total retry cap is reached,
     * or the clip is already at `0.0s` (signaling immediate escalation to solution `a` error).
     */
    fun tryShiftClipBackOneSecond(
        plan: ExportPlan,
        incident: BlackClipIncident,
        alreadyRetried: Set<String>,
    ): RetryAdjustment? {
        val key = retryKey(incident.slotId, incident.side)
        if (alreadyRetried.contains(key) || alreadyRetried.size >= MAX_TOTAL_RETRIES) {
            return null
        }
        val idx = plan.slots.indexOfFirst { it.slotId == incident.slotId }
            .takeIf { it >= 0 } ?: incident.slotIndex.takeIf { it in plan.slots.indices }
            ?: return null

        val targetSlot = plan.slots[idx]
        val updatedKind: ExportSlotKind = when (val k = targetSlot.kind) {
            is ExportSlotKind.BoxSplit -> when (incident.side) {
                BoxSide.A -> {
                    if (k.clipASlipUs <= 0L) return null
                    k.copy(clipASlipUs = (k.clipASlipUs - ONE_SECOND_US).coerceAtLeast(0L))
                }
                BoxSide.B -> {
                    if (k.clipBSlipUs <= 0L) return null
                    k.copy(clipBSlipUs = (k.clipBSlipUs - ONE_SECOND_US).coerceAtLeast(0L))
                }
                null -> return null
            }
            is ExportSlotKind.Winner -> {
                if (k.slipUs <= 0L) return null
                k.copy(slipUs = (k.slipUs - ONE_SECOND_US).coerceAtLeast(0L))
            }
            is ExportSlotKind.Clip -> {
                if (k.slipUs <= 0L) return null
                k.copy(slipUs = (k.slipUs - ONE_SECOND_US).coerceAtLeast(0L))
            }
        }

        val updatedSlots = plan.slots.mapIndexed { i, slot ->
            if (i == idx) slot.copy(kind = updatedKind) else slot
        }
        val sideSuffix = when (incident.side) {
            BoxSide.A -> " (Clip A)"
            BoxSide.B -> " (Clip B)"
            null -> ""
        }
        val status = "Clipe preto no bloco #${idx + 1}$sideSuffix (${formatTimestamp(incident.timestampUs)}) — recuando 1s e reexportando..."
        return RetryAdjustment(
            updatedPlan = plan.copy(slots = updatedSlots),
            retryKey = key,
            statusMessage = status,
        )
    }

    /**
     * Solution `a`: exact, actionable error naming block index, Clip A/B side, and timestamp.
     */
    fun formatBlackClipError(
        plan: ExportPlan,
        incident: BlackClipIncident,
        triedAutoShift: Boolean,
    ): String {
        val blockNum = (plan.slots.indexOfFirst { it.slotId == incident.slotId }
            .takeIf { it >= 0 } ?: incident.slotIndex) + 1
        val sidePart = when (incident.side) {
            BoxSide.A -> "Clip A "
            BoxSide.B -> "Clip B "
            null -> ""
        }
        val ts = formatTimestamp(incident.timestampUs)
        return if (triedAutoShift) {
            "Exportação interrompida: ${sidePart}no bloco #$blockNum ($ts) ficou totalmente preto mesmo após recuar 1s. Ajuste o momento desse clipe na timeline."
        } else {
            "Exportação interrompida: ${sidePart}no bloco #$blockNum ($ts) ficou totalmente preto e já está no início (0.0s). Troque ou ajuste o momento desse clipe."
        }
    }

    fun formatTimestamp(timestampUs: Long): String {
        val totalTenths = (timestampUs.coerceAtLeast(0L) / 100_000L)
        val mins = totalTenths / 600L
        val secs = (totalTenths % 600L) / 10.0
        return String.format(Locale.US, "%02d:%04.1f", mins, secs)
    }
}
