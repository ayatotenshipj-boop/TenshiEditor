package com.tenshieditor.app.media

import com.tenshieditor.core.PixelRect

/**
 * Normalized Device Coordinates (`[-1.0, 1.0]`) consumed by Media3 overlay / crop transforms.
 * Deterministic 1:1 mapping from Rust's pixel-exact [PixelRect] so preview and export
 * never diverge by even a single pixel.
 */
data class NormalizedFrameTransform(
    val scaleX: Float,
    val scaleY: Float,
    val offsetX: Float,
    val offsetY: Float,
)

object GeometryTransformMapper {

    fun toNormalizedTransform(
        rect: PixelRect,
        canvasWidth: Int,
        canvasHeight: Int,
    ): NormalizedFrameTransform {
        require(canvasWidth > 0 && canvasHeight > 0) { "Canvas dimensions must be positive" }

        val w = rect.width.toFloat() / canvasWidth.toFloat()
        val h = rect.height.toFloat() / canvasHeight.toFloat()

        // Pixel center in [0, canvas] mapped to NDC [-1, 1] (Y-up in OpenGL / Media3).
        val centerXNorm = (rect.x.toFloat() + rect.width.toFloat() / 2f) / canvasWidth.toFloat()
        val centerYNorm = (rect.y.toFloat() + rect.height.toFloat() / 2f) / canvasHeight.toFloat()

        val ndcX = centerXNorm * 2f - 1f
        val ndcY = 1f - centerYNorm * 2f

        return NormalizedFrameTransform(
            scaleX = w,
            scaleY = h,
            offsetX = ndcX,
            offsetY = ndcY,
        )
    }
}
