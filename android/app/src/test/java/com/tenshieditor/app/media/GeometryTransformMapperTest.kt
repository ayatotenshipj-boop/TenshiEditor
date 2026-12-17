package com.tenshieditor.app.media

import com.tenshieditor.core.PixelRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GeometryTransformMapperTest {

    @Test
    fun top_bottom_pixel_rects_map_to_contiguous_media3_ndc_halves_with_zero_gap() {
        val topRect = PixelRect(x = 0u, y = 0u, width = 1080u, height = 720u)
        val bottomRect = PixelRect(x = 0u, y = 720u, width = 1080u, height = 720u)

        val topNdc = GeometryTransformMapper.toNormalizedTransform(topRect, 1080, 1440)
        val bottomNdc = GeometryTransformMapper.toNormalizedTransform(bottomRect, 1080, 1440)

        assertEquals(1.0f, topNdc.scaleX, 1e-5f)
        assertEquals(0.5f, topNdc.scaleY, 1e-5f)
        assertEquals(0.0f, topNdc.offsetX, 1e-5f)
        assertEquals(0.5f, topNdc.offsetY, 1e-5f)

        assertEquals(1.0f, bottomNdc.scaleX, 1e-5f)
        assertEquals(0.5f, bottomNdc.scaleY, 1e-5f)
        assertEquals(0.0f, bottomNdc.offsetX, 1e-5f)
        assertEquals(-0.5f, bottomNdc.offsetY, 1e-5f)

        // Odd height canvas (1081x1351): top=675, bottom=676 -> top bottom-edge == bottom top-edge
        val oddTop = GeometryTransformMapper.toNormalizedTransform(PixelRect(0u, 0u, 1081u, 675u), 1081, 1351)
        val oddBottom = GeometryTransformMapper.toNormalizedTransform(PixelRect(0u, 675u, 1081u, 676u), 1081, 1351)
        val topBottomEdge = oddTop.offsetY - oddTop.scaleY
        val bottomTopEdge = oddBottom.offsetY + oddBottom.scaleY
        assertEquals(topBottomEdge, bottomTopEdge, 1e-5f)
    }

    @Test
    fun box_slot_vertical_framing_never_exposes_black_borders_for_portrait_or_landscape_clips() {
        // Portrait 9:16 inside 3:2 top box -> scaleY > 1, pan stays within (scaleY - 1) / 2
        val portrait = GeometryTransformMapper.computeBoxSlotFraming(
            sourceAspect = 9f / 16f,
            slotAspect = 1080f / 720f,
            cropY = 0.5f,
        )
        assertTrue(portrait.scaleY > 2.5f)
        assertTrue(abs(portrait.translateYFraction) <= (portrait.scaleY - 1f) * 0.5f + 1e-4f)

        // Landscape 16:9 inside 3:2 top box -> auto zoom guarantees |ty| <= (scaleY - 1) / 2
        val landscape = GeometryTransformMapper.computeBoxSlotFraming(
            sourceAspect = 16f / 9f,
            slotAspect = 1080f / 720f,
            cropY = -0.5f,
        )
        assertTrue(landscape.scaleY > 1.3f)
        assertTrue(abs(landscape.translateYFraction) <= (landscape.scaleY - 1f) * 0.5f + 1e-4f)
    }

    @Test
    fun winner_framing_allows_one_finger_pan_along_cropped_axis_at_1x_without_black_borders() {
        // 16:9 clip inside 3:4 canvas at 1.0x scale has horizontal crop headroom for 1-finger panning
        val wide = GeometryTransformMapper.computeWinnerFraming(
            sourceAspect = 16f / 9f,
            canvasAspect = 3f / 4f,
            crop = com.tenshieditor.core.CropTransform(scale = 1.0f, tx = 0.5f, ty = 0.5f),
        )
        assertTrue("16:9 in 3:4 must allow horizontal pan at 1x", wide.maxPanX > 0.6f)
        assertEquals(0.5f, wide.translateXFraction, 1e-4f)
        assertEquals("16:9 in 3:4 at 1x has no vertical headroom", 0.0f, wide.translateYFraction, 1e-4f)
        assertTrue(abs(wide.translateXFraction) <= (wide.scaleX - 1f) * 0.5f + 1e-4f)

        // 9:16 clip inside 3:4 canvas at 1.0x scale has vertical crop headroom
        val tall = GeometryTransformMapper.computeWinnerFraming(
            sourceAspect = 9f / 16f,
            canvasAspect = 3f / 4f,
            crop = com.tenshieditor.core.CropTransform(scale = 1.0f, tx = 0.5f, ty = -0.15f),
        )
        assertEquals(0.0f, tall.translateXFraction, 1e-4f)
        assertEquals(-0.15f, tall.translateYFraction, 1e-4f)
        assertTrue(abs(tall.translateYFraction) <= (tall.scaleY - 1f) * 0.5f + 1e-4f)
    }
}
