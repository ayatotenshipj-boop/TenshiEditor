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
    fun box_slot_xy_framing_never_exposes_black_borders_for_portrait_or_landscape_clips() {
        // Portrait 9:16 inside 3:2 top box -> natural Y headroom (no extra zoom needed), X auto-covers cleanly
        val portraitY = GeometryTransformMapper.computeBoxSlotFraming(
            sourceAspect = 9f / 16f,
            slotAspect = 1080f / 720f,
            cropX = 0f,
            cropY = 0.5f,
        )
        assertTrue(portraitY.scaleY > 2.5f)
        assertTrue(abs(portraitY.translateYFraction) <= (portraitY.scaleY - 1f) * 0.5f + 1e-4f)
        assertEquals(0.5f, portraitY.translateYFraction, 1e-4f)

        // Landscape 16:9 inside 3:2 top box -> natural X headroom + auto-cover when panning X and Y
        val landscapeXY = GeometryTransformMapper.computeBoxSlotFraming(
            sourceAspect = 16f / 9f,
            slotAspect = 1080f / 720f,
            cropX = 0.25f,
            cropY = -0.35f,
        )
        assertEquals(0.25f, landscapeXY.translateXFraction, 1e-4f)
        assertEquals(-0.35f, landscapeXY.translateYFraction, 1e-4f)
        assertTrue(abs(landscapeXY.translateXFraction) <= (landscapeXY.scaleX - 1f) * 0.5f + 1e-4f)
        assertTrue(abs(landscapeXY.translateYFraction) <= (landscapeXY.scaleY - 1f) * 0.5f + 1e-4f)
    }

    @Test
    fun winner_framing_allows_fluid_x_and_y_pan_at_1x_without_black_borders() {
        // 16:9 clip inside 3:4 canvas at 1.0x: horizontal pan stays 1.0x inside headroom,
        // and vertical Y breakout auto-covers uniformly with zero black bars.
        val wideHorizontalOnly = GeometryTransformMapper.computeWinnerFraming(
            sourceAspect = 16f / 9f,
            canvasAspect = 3f / 4f,
            crop = com.tenshieditor.core.CropTransform(scale = 1.0f, tx = 0.5f, ty = 0.0f),
        )
        assertTrue("16:9 in 3:4 must allow horizontal pan at 1x", wideHorizontalOnly.maxPanX > 0.6f)
        assertEquals(0.5f, wideHorizontalOnly.translateXFraction, 1e-4f)
        assertEquals(1.0f, wideHorizontalOnly.scaleY, 1e-4f)

        val wideXY = GeometryTransformMapper.computeWinnerFraming(
            sourceAspect = 16f / 9f,
            canvasAspect = 3f / 4f,
            crop = com.tenshieditor.core.CropTransform(scale = 1.0f, tx = 0.3f, ty = -0.25f),
        )
        assertEquals(0.3f, wideXY.translateXFraction, 1e-4f)
        assertEquals(-0.25f, wideXY.translateYFraction, 1e-4f)
        assertTrue(abs(wideXY.translateXFraction) <= (wideXY.scaleX - 1f) * 0.5f + 1e-4f)
        assertTrue(abs(wideXY.translateYFraction) <= (wideXY.scaleY - 1f) * 0.5f + 1e-4f)

        // 9:16 clip inside 3:4 canvas at 1.0x scale: vertical and horizontal pan both stay borderless
        val tall = GeometryTransformMapper.computeWinnerFraming(
            sourceAspect = 9f / 16f,
            canvasAspect = 3f / 4f,
            crop = com.tenshieditor.core.CropTransform(scale = 1.0f, tx = 0.2f, ty = -0.15f),
        )
        assertEquals(0.2f, tall.translateXFraction, 1e-4f)
        assertEquals(-0.15f, tall.translateYFraction, 1e-4f)
        assertTrue(abs(tall.translateXFraction) <= (tall.scaleX - 1f) * 0.5f + 1e-4f)
        assertTrue(abs(tall.translateYFraction) <= (tall.scaleY - 1f) * 0.5f + 1e-4f)
        assertTrue("effectiveScale must reflect auto-cover zoom for smooth pinch start", tall.effectiveScale > 1.0f)
    }

    @Test
    fun box_slot_framing_supports_pinch_scale_1x_to_3x_with_zero_black_borders() {
        val zoomed = GeometryTransformMapper.computeBoxSlotFraming(
            sourceAspect = 16f / 9f,
            slotAspect = 1080f / 720f,
            cropX = 0.2f,
            cropY = -0.25f,
            scale = 2.0f,
        )
        assertTrue("2x scale must scale both axes by >= 2x", zoomed.scaleY >= 2.0f - 1e-4f)
        assertEquals(0.2f, zoomed.translateXFraction, 1e-4f)
        assertEquals(-0.25f, zoomed.translateYFraction, 1e-4f)
        assertTrue(abs(zoomed.translateXFraction) <= (zoomed.scaleX - 1f) * 0.5f + 1e-4f)
        assertTrue(abs(zoomed.translateYFraction) <= (zoomed.scaleY - 1f) * 0.5f + 1e-4f)

        val clampedMax = GeometryTransformMapper.computeBoxSlotFraming(
            sourceAspect = 3f / 2f,
            slotAspect = 3f / 2f,
            cropX = 0f,
            cropY = 0f,
            scale = 9.0f,
        )
        assertEquals(3.0f, clampedMax.scaleX, 1e-4f)
        assertEquals(3.0f, clampedMax.scaleY, 1e-4f)
    }
}
