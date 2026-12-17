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
}
