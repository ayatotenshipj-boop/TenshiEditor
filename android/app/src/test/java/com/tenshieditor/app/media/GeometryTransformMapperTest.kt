package com.tenshieditor.app.media

import com.tenshieditor.core.PixelRect
import org.junit.Assert.assertEquals
import org.junit.Test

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
    }

    @Test
    fun left_right_and_odd_dimension_rects_maintain_exact_ndc_seam_continuity() {
        val leftRect = PixelRect(x = 0u, y = 0u, width = 540u, height = 1440u)
        val rightRect = PixelRect(x = 540u, y = 0u, width = 540u, height = 1440u)

        val leftNdc = GeometryTransformMapper.toNormalizedTransform(leftRect, 1080, 1440)
        val rightNdc = GeometryTransformMapper.toNormalizedTransform(rightRect, 1080, 1440)

        assertEquals(0.5f, leftNdc.scaleX, 1e-5f)
        assertEquals(1.0f, leftNdc.scaleY, 1e-5f)
        assertEquals(-0.5f, leftNdc.offsetX, 1e-5f)
        assertEquals(0.0f, leftNdc.offsetY, 1e-5f)

        assertEquals(0.5f, rightNdc.scaleX, 1e-5f)
        assertEquals(1.0f, rightNdc.scaleY, 1e-5f)
        assertEquals(0.5f, rightNdc.offsetX, 1e-5f)
        assertEquals(0.0f, rightNdc.offsetY, 1e-5f)

        // Odd height canvas (1081x1351): top=675, bottom=676 -> top bottom-edge == bottom top-edge
        val oddTop = GeometryTransformMapper.toNormalizedTransform(PixelRect(0u, 0u, 1081u, 675u), 1081, 1351)
        val oddBottom = GeometryTransformMapper.toNormalizedTransform(PixelRect(0u, 675u, 1081u, 676u), 1081, 1351)
        val topBottomEdge = oddTop.offsetY - oddTop.scaleY
        val bottomTopEdge = oddBottom.offsetY + oddBottom.scaleY
        assertEquals(topBottomEdge, bottomTopEdge, 1e-5f)
    }
}
