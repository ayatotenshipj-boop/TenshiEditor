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
    fun box_slot_xy_drag_never_induces_auto_zoom() {
        val slotAspect = 1080f / 720f
        val centeredPortrait = GeometryTransformMapper.computeBoxSlotFraming(
            sourceAspect = 9f / 16f,
            slotAspect = slotAspect,
            cropX = 0f,
            cropY = 0f,
            scale = 1.0f,
        )
        val draggedPortrait = GeometryTransformMapper.computeBoxSlotFraming(
            sourceAspect = 9f / 16f,
            slotAspect = slotAspect,
            cropX = 0.4f,
            cropY = 0.5f,
            scale = 1.0f,
        )
        assertEquals(centeredPortrait.scaleX, draggedPortrait.scaleX, 1e-5f)
        assertEquals(centeredPortrait.scaleY, draggedPortrait.scaleY, 1e-5f)
        assertEquals(0.4f, draggedPortrait.translateXFraction, 1e-5f)
        assertEquals(0.5f, draggedPortrait.translateYFraction, 1e-5f)

        val centeredLandscape = GeometryTransformMapper.computeBoxSlotFraming(
            sourceAspect = 16f / 9f,
            slotAspect = slotAspect,
            cropX = 0f,
            cropY = 0f,
            scale = 1.0f,
        )
        val draggedLandscape = GeometryTransformMapper.computeBoxSlotFraming(
            sourceAspect = 16f / 9f,
            slotAspect = slotAspect,
            cropX = 0.25f,
            cropY = -0.35f,
            scale = 1.0f,
        )
        assertEquals(centeredLandscape.scaleX, draggedLandscape.scaleX, 1e-5f)
        assertEquals(centeredLandscape.scaleY, draggedLandscape.scaleY, 1e-5f)
        assertEquals(0.25f, draggedLandscape.translateXFraction, 1e-5f)
        assertEquals(-0.35f, draggedLandscape.translateYFraction, 1e-5f)
        assertTrue(!draggedLandscape.withinNaturalCover)
    }

    @Test
    fun winner_framing_xy_drag_never_induces_auto_zoom() {
        val centeredWide = GeometryTransformMapper.computeWinnerFraming(
            sourceAspect = 16f / 9f,
            canvasAspect = 3f / 4f,
            crop = com.tenshieditor.core.CropTransform(scale = 1.0f, tx = 0f, ty = 0f),
        )
        val wideXY = GeometryTransformMapper.computeWinnerFraming(
            sourceAspect = 16f / 9f,
            canvasAspect = 3f / 4f,
            crop = com.tenshieditor.core.CropTransform(scale = 1.0f, tx = 0.3f, ty = -0.25f),
        )
        assertEquals(centeredWide.scaleX, wideXY.scaleX, 1e-5f)
        assertEquals(centeredWide.scaleY, wideXY.scaleY, 1e-5f)
        assertEquals(1.0f, wideXY.effectiveScale, 1e-5f)
        assertEquals(0.3f, wideXY.translateXFraction, 1e-5f)
        assertEquals(-0.25f, wideXY.translateYFraction, 1e-5f)

        val centeredTall = GeometryTransformMapper.computeWinnerFraming(
            sourceAspect = 9f / 16f,
            canvasAspect = 3f / 4f,
            crop = com.tenshieditor.core.CropTransform(scale = 1.0f, tx = 0f, ty = 0f),
        )
        val tallXY = GeometryTransformMapper.computeWinnerFraming(
            sourceAspect = 9f / 16f,
            canvasAspect = 3f / 4f,
            crop = com.tenshieditor.core.CropTransform(scale = 1.0f, tx = 0.2f, ty = -0.15f),
        )
        assertEquals(centeredTall.scaleX, tallXY.scaleX, 1e-5f)
        assertEquals(centeredTall.scaleY, tallXY.scaleY, 1e-5f)
        assertEquals(1.0f, tallXY.effectiveScale, 1e-5f)
        assertEquals(0.2f, tallXY.translateXFraction, 1e-5f)
        assertEquals(-0.15f, tallXY.translateYFraction, 1e-5f)
    }

    @Test
    fun box_slot_framing_supports_explicit_pinch_scale_1x_to_3x() {
        val base = GeometryTransformMapper.computeBoxSlotFraming(
            sourceAspect = 16f / 9f,
            slotAspect = 1080f / 720f,
            cropX = 0f,
            cropY = 0f,
            scale = 1.0f,
        )
        val zoomed = GeometryTransformMapper.computeBoxSlotFraming(
            sourceAspect = 16f / 9f,
            slotAspect = 1080f / 720f,
            cropX = 0.2f,
            cropY = -0.25f,
            scale = 2.0f,
        )
        assertEquals(base.scaleX * 2.0f, zoomed.scaleX, 1e-4f)
        assertEquals(base.scaleY * 2.0f, zoomed.scaleY, 1e-4f)
        assertEquals(0.2f, zoomed.translateXFraction, 1e-4f)
        assertEquals(-0.25f, zoomed.translateYFraction, 1e-4f)
        assertTrue(zoomed.withinNaturalCover)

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
