package com.tenshieditor.app.ui.editor

import com.tenshieditor.core.AspectRatio
import com.tenshieditor.core.BoxSide
import com.tenshieditor.core.ClipBox
import com.tenshieditor.core.ClipRef
import com.tenshieditor.core.CropTransform
import com.tenshieditor.core.Fps
import com.tenshieditor.core.ProjectState
import com.tenshieditor.core.SlotKind
import com.tenshieditor.core.TimelineSlot
import com.tenshieditor.core.VideoCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipFramingPropagatorTest {

    private fun clip(
        uri: String,
        name: String,
        w: UInt = 1920u,
        h: UInt = 1080u,
        durUs: Long = 5_000_000L,
    ) = ClipRef(
        id = "c-${name.hashCode()}",
        uri = uri,
        displayName = name,
        durationUs = durUs,
        width = w,
        height = h,
        rotationDeg = 0u,
        keyframesUs = listOf(0L),
    )

    private fun makeBox(
        id: String,
        name: String,
        clipA: ClipRef,
        clipB: ClipRef,
        scaleA: Float = 1f,
        cropXA: Float = 0f,
        cropYA: Float = 0f,
        scaleB: Float = 1f,
        cropXB: Float = 0f,
        cropYB: Float = 0f,
    ) = ClipBox(
        id = id,
        name = name,
        isFavorite = false,
        clipA = clipA,
        clipB = clipB,
        clipASlipFrame = 0L,
        clipASpeed = 1f,
        clipASpeedRamp = com.tenshieditor.app.media.SpeedRampMath.EMPTY_RAMP,
        clipAScale = scaleA,
        clipACropX = cropXA,
        clipACropY = cropYA,
        clipAVolume = 1f,
        clipAMuted = true,
        clipBSlipFrame = 0L,
        clipBSpeed = 1f,
        clipBSpeedRamp = com.tenshieditor.app.media.SpeedRampMath.EMPTY_RAMP,
        clipBScale = scaleB,
        clipBCropX = cropXB,
        clipBCropY = cropYB,
        clipBVolume = 1f,
        clipBMuted = true,
    )

    private fun baseProject(
        boxes: List<ClipBox> = emptyList(),
        slots: List<TimelineSlot> = emptyList(),
    ) = ProjectState(
        schemaVersion = 4u,
        id = "proj-prop",
        name = "Prop Test",
        aspectRatio = AspectRatio.RATIO3X4,
        fps = Fps.FPS60,
        codec = VideoCodec.H264,
        audioUri = null,
        audioDisplayName = null,
        audioIsAacCompatible = true,
        audioVolume = 1f,
        audioMuted = false,
        audioDurationUs = 0L,
        audioSegments = emptyList(),
        updatedAtEpochMs = 0L,
        boxes = boxes,
        slots = slots,
        importedClips = emptyList(),
        beatMarkerFrames = emptyList(),
        waveformPeaks = emptyList(),
        detectedBpm = 0f,
        beatSensitivity = 0.5f,
        cachedOnsets = emptyList(),
        savedCombos = emptyList(),
    )

    @Test
    fun isSameClip_matches_by_uri_or_normalized_name_and_resolution() {
        val a = clip("content://media/1", "Gojo_Edit.mp4")
        val sameUri = clip("content://media/1", "other.mp4")
        val sameNameDiffUri = clip("content://media/99", "  gojo_edit.mp4 ")
        val diffRes = clip("content://media/99", "Gojo_Edit.mp4", w = 1080u, h = 1920u)
        val diffName = clip("content://media/2", "Sukuna_Edit.mp4")

        assertTrue(ClipFramingPropagator.isSameClip(a, sameUri))
        assertTrue(ClipFramingPropagator.isSameClip(a, sameNameDiffUri))
        assertFalse(ClipFramingPropagator.isSameClip(a, diffRes))
        assertFalse(ClipFramingPropagator.isSameClip(a, diffName))
    }

    @Test
    fun propagateFullFrameCropForward_updates_only_future_matching_clips_with_same_previous_framing() {
        val gojo1 = clip("content://1", "Gojo.mp4")
        val gojoCopy = clip("content://2", "gojo.mp4")
        val sukuna = clip("content://3", "Sukuna.mp4")

        val box = makeBox("box-1", "Caixa 1", gojo1, sukuna)

        val defaultCrop = CropTransform(1f, 0f, 0f)
        val customCrop = CropTransform(1.3f, -0.25f, 0.1f)
        val emptyRamp = com.tenshieditor.app.media.SpeedRampMath.EMPTY_RAMP
        val slots = listOf(
            // idx 0: earlier Gojo slot -> must NOT be modified
            TimelineSlot("s0", 0, 60, SlotKind.Clip(gojo1, 0L, 1f, emptyRamp, defaultCrop, 1f, false)),
            // idx 1: edited source slot
            TimelineSlot("s1", 60, 120, SlotKind.Clip(gojo1, 0L, 1f, emptyRamp, defaultCrop, 1f, false)),
            // idx 2: future Winner inheriting Gojo with default crop -> MUST update
            TimelineSlot("s2", 120, 180, SlotKind.Winner("box-1", BoxSide.A, null, 0L, 1f, emptyRamp, defaultCrop, true, 1f, true)),
            // idx 3: future Clip with same name (different URI) & default crop -> MUST update
            TimelineSlot("s3", 180, 240, SlotKind.Clip(gojoCopy, 0L, 1f, emptyRamp, defaultCrop, 1f, false)),
            // idx 4: future Gojo already manually framed -> must NOT overwrite
            TimelineSlot("s4", 240, 300, SlotKind.Clip(gojo1, 0L, 1f, emptyRamp, customCrop, 1f, false)),
            // idx 5: future different clip (Sukuna) -> must NOT update
            TimelineSlot("s5", 300, 360, SlotKind.Clip(sukuna, 0L, 1f, emptyRamp, defaultCrop, 1f, false)),
        )

        val newCrop = CropTransform(1.2f, 0.35f, -0.15f)
        val result = ClipFramingPropagator.propagateFullFrameCropForward(
            project = baseProject(boxes = listOf(box), slots = slots),
            sourceSlotId = "s1",
            newCrop = newCrop,
        )

        assertEquals(2, result.propagatedCount)
        assertEquals(defaultCrop, (result.value.slots[0].kind as SlotKind.Clip).crop)
        assertEquals(newCrop, (result.value.slots[1].kind as SlotKind.Clip).crop)
        assertEquals(newCrop, (result.value.slots[2].kind as SlotKind.Winner).crop)
        assertEquals(newCrop, (result.value.slots[3].kind as SlotKind.Clip).crop)
        assertEquals(customCrop, (result.value.slots[4].kind as SlotKind.Clip).crop)
        assertEquals(defaultCrop, (result.value.slots[5].kind as SlotKind.Clip).crop)
    }

    @Test
    fun propagateBoxHalfCropForward_updates_only_future_boxes_matching_clip_and_old_position() {
        val gojo = clip("content://1", "Gojo.mp4")
        val sukuna = clip("content://2", "Sukuna.mp4")
        val yuji = clip("content://3", "Yuji.mp4")

        val boxPrev = makeBox("b0", "B0", gojo, sukuna)
        val boxSrc = makeBox("b1", "B1", gojo, yuji)
        val boxAheadSame = makeBox("b2", "B2", yuji, gojo)
        val boxAheadCustom = makeBox("b3", "B3", gojo, sukuna, scaleA = 1.4f, cropXA = 0.2f, cropYA = -0.1f)

        val slots = listOf(
            TimelineSlot("s0", 0, 60, SlotKind.BoxSplit("b0", null, null, null, null)),
            TimelineSlot("s1", 60, 120, SlotKind.BoxSplit("b1", null, null, null, null)),
            TimelineSlot("s2", 120, 180, SlotKind.BoxSplit("b2", null, null, null, null)),
            TimelineSlot("s3", 180, 240, SlotKind.BoxSplit("b3", null, null, null, null)),
        )

        val result = ClipFramingPropagator.propagateBoxHalfCropForward(
            project = baseProject(boxes = listOf(boxPrev, boxSrc, boxAheadSame, boxAheadCustom), slots = slots),
            sourceSlotId = "s1",
            sourceBoxId = "b1",
            side = BoxSide.A,
            newX = 0.28f,
            newY = -0.12f,
            newScale = 1.15f,
        )

        assertEquals(1, result.propagatedCount)
        val boxesById = result.value.boxes.associateBy { it.id }
        // b0 is earlier -> untouched
        assertEquals(0f, boxesById["b0"]!!.clipACropX, 1e-5f)
        // b1 is source -> updated
        assertEquals(0.28f, boxesById["b1"]!!.clipACropX, 1e-5f)
        assertEquals(-0.12f, boxesById["b1"]!!.clipACropY, 1e-5f)
        assertEquals(1.15f, boxesById["b1"]!!.clipAScale, 1e-5f)
        // b2 has Gojo on side B with same default framing -> propagated!
        assertEquals(0.28f, boxesById["b2"]!!.clipBCropX, 1e-5f)
        assertEquals(-0.12f, boxesById["b2"]!!.clipBCropY, 1e-5f)
        assertEquals(1.15f, boxesById["b2"]!!.clipBScale, 1e-5f)
        // b2 side A is Yuji -> untouched
        assertEquals(0f, boxesById["b2"]!!.clipACropX, 1e-5f)
        // b3 had custom framing -> untouched
        assertEquals(0.2f, boxesById["b3"]!!.clipACropX, 1e-5f)
        assertEquals(1.4f, boxesById["b3"]!!.clipAScale, 1e-5f)
    }
}
