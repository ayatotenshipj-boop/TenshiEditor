package com.tenshieditor.app.ui.editor

import com.tenshieditor.core.BoxSide
import com.tenshieditor.core.ClipBox
import com.tenshieditor.core.ClipRef
import com.tenshieditor.core.CropTransform
import com.tenshieditor.core.ProjectState
import com.tenshieditor.core.SlotKind
import kotlin.math.abs

data class PropagationResult<T>(
    val value: T,
    val propagatedCount: Int,
)

/**
 * Pure deterministic framing propagation rules:
 * When the user manually frames a clip in the preview, repeats that framing to subsequent
 * clips (`index > sourceIndex`) ONLY when they represent the same clip AND still share the
 * exact previous `(scale, x, y)` framing (so already-customized future clips are never overwritten).
 */
object ClipFramingPropagator {

    private const val FRAMING_EPS = 0.005f
    private const val DURATION_TOLERANCE_US = 100_000L

    /**
     * Two clips are considered identical if they have the same non-blank URI, OR share the same
     * normalized display name + matching resolution and duration (within 100ms).
     */
    fun isSameClip(a: ClipRef, b: ClipRef): Boolean {
        if (a.uri.isNotBlank() && b.uri.isNotBlank() && a.uri == b.uri) {
            return true
        }
        val nameA = a.displayName.trim().lowercase()
        val nameB = b.displayName.trim().lowercase()
        if (nameA.isBlank() || nameA != nameB) return false

        val dimsKnown = a.width > 0u && a.height > 0u && b.width > 0u && b.height > 0u
        if (dimsKnown && (a.width != b.width || a.height != b.height)) return false

        val durKnown = a.durationUs > 0L && b.durationUs > 0L
        if (durKnown && abs(a.durationUs - b.durationUs) > DURATION_TOLERANCE_US) return false

        return true
    }

    fun sameFraming(
        scaleA: Float,
        xA: Float,
        yA: Float,
        scaleB: Float,
        xB: Float,
        yB: Float,
    ): Boolean = abs(scaleA - scaleB) <= FRAMING_EPS &&
        abs(xA - xB) <= FRAMING_EPS &&
        abs(yA - yB) <= FRAMING_EPS

    fun sameCrop(a: CropTransform, b: CropTransform): Boolean =
        sameFraming(a.scale, a.tx, a.ty, b.scale, b.tx, b.ty)

    /**
     * Updates [sourceSlotId] (`Winner` or `Clip`) with [newCrop], and propagates [newCrop] forward
     * to every subsequent `Winner`/`Clip` slot (`index > sourceIndex`) that references the same
     * effective clip AND still has the exact same framing as [sourceSlotId] had before the drag.
     */
    fun propagateFullFrameCropForward(
        project: ProjectState,
        sourceSlotId: String,
        newCrop: CropTransform,
    ): PropagationResult<ProjectState> {
        val sourceIdx = project.slots.indexOfFirst { it.id == sourceSlotId }
        if (sourceIdx < 0) return PropagationResult(project, 0)

        val sourceSlot = project.slots[sourceIdx]
        val (sourceClip, oldCrop) = when (val kind = sourceSlot.kind) {
            is SlotKind.Winner -> resolveWinnerClip(project, kind) to kind.crop
            is SlotKind.Clip -> kind.clip to kind.crop
            is SlotKind.BoxSplit -> return PropagationResult(project, 0)
        }

        var propagated = 0
        val updatedSlots = project.slots.mapIndexed { idx, slot ->
            if (idx == sourceIdx) {
                when (val kind = slot.kind) {
                    is SlotKind.Winner -> slot.copy(kind = kind.copy(crop = newCrop))
                    is SlotKind.Clip -> slot.copy(kind = kind.copy(crop = newCrop))
                    is SlotKind.BoxSplit -> slot
                }
            } else if (idx > sourceIdx && sourceClip != null) {
                when (val kind = slot.kind) {
                    is SlotKind.Winner -> {
                        val candidateClip = resolveWinnerClip(project, kind)
                        if (candidateClip != null &&
                            isSameClip(sourceClip, candidateClip) &&
                            sameCrop(kind.crop, oldCrop)
                        ) {
                            propagated++
                            slot.copy(kind = kind.copy(crop = newCrop))
                        } else {
                            slot
                        }
                    }
                    is SlotKind.Clip -> {
                        if (isSameClip(sourceClip, kind.clip) && sameCrop(kind.crop, oldCrop)) {
                            propagated++
                            slot.copy(kind = kind.copy(crop = newCrop))
                        } else {
                            slot
                        }
                    }
                    is SlotKind.BoxSplit -> slot
                }
            } else {
                slot
            }
        }
        return PropagationResult(project.copy(slots = updatedSlots), propagated)
    }

    /**
     * Updates [sourceBoxId] on [side] with `(newX, newY, newScale)`, and propagates that framing
     * forward to distinct [ClipBox]es whose first timeline appearance is strictly after
     * [sourceSlotId] and whose side A or B matches both [isSameClip] and the previous framing.
     */
    fun propagateBoxHalfCropForward(
        project: ProjectState,
        sourceSlotId: String?,
        sourceBoxId: String,
        side: BoxSide,
        newX: Float,
        newY: Float,
        newScale: Float?,
    ): PropagationResult<ProjectState> {
        val sourceBox = project.boxes.firstOrNull { it.id == sourceBoxId }
            ?: return PropagationResult(project, 0)

        val sourceClip = if (side == BoxSide.A) sourceBox.clipA else sourceBox.clipB
        val oldX = if (side == BoxSide.A) sourceBox.clipACropX else sourceBox.clipBCropX
        val oldY = if (side == BoxSide.A) sourceBox.clipACropY else sourceBox.clipBCropY
        val oldScale = if (side == BoxSide.A) sourceBox.clipAScale else sourceBox.clipBScale
        val resolvedNewScale = newScale ?: oldScale

        val sourceIdx = sourceSlotId?.let { id -> project.slots.indexOfFirst { it.id == id } }
            ?.takeIf { it >= 0 }
            ?: project.slots.indexOfFirst { (it.kind as? SlotKind.BoxSplit)?.boxId == sourceBoxId }

        val firstBoxSlotIndex = HashMap<String, Int>()
        project.slots.forEachIndexed { idx, slot ->
            val k = slot.kind as? SlotKind.BoxSplit ?: return@forEachIndexed
            firstBoxSlotIndex.putIfAbsent(k.boxId, idx)
        }

        var propagated = 0
        val updatedBoxes = project.boxes.map { box ->
            if (box.id == sourceBoxId) {
                if (side == BoxSide.A) {
                    box.copy(clipAScale = resolvedNewScale, clipACropX = newX, clipACropY = newY)
                } else {
                    box.copy(clipBScale = resolvedNewScale, clipBCropX = newX, clipBCropY = newY)
                }
            } else {
                val candidateFirstIdx = firstBoxSlotIndex[box.id]
                val isStrictlyAhead = sourceIdx >= 0 && candidateFirstIdx != null && candidateFirstIdx > sourceIdx
                if (!isStrictlyAhead) {
                    box
                } else {
                    var nextBox: ClipBox = box
                    if (isSameClip(sourceClip, box.clipA) &&
                        sameFraming(oldScale, oldX, oldY, box.clipAScale, box.clipACropX, box.clipACropY)
                    ) {
                        nextBox = nextBox.copy(
                            clipAScale = resolvedNewScale,
                            clipACropX = newX,
                            clipACropY = newY,
                        )
                        propagated++
                    }
                    if (isSameClip(sourceClip, box.clipB) &&
                        sameFraming(oldScale, oldX, oldY, box.clipBScale, box.clipBCropX, box.clipBCropY)
                    ) {
                        nextBox = nextBox.copy(
                            clipBScale = resolvedNewScale,
                            clipBCropX = newX,
                            clipBCropY = newY,
                        )
                        propagated++
                    }
                    nextBox
                }
            }
        }
        return PropagationResult(project.copy(boxes = updatedBoxes), propagated)
    }

    private fun resolveWinnerClip(project: ProjectState, winner: SlotKind.Winner): ClipRef? {
        winner.overrideClip?.let { return it }
        val box = project.boxes.firstOrNull { it.id == winner.inheritedFromBoxId } ?: return null
        return if (winner.side == BoxSide.A) box.clipA else box.clipB
    }
}
