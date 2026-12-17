package com.tenshieditor.app.media

import com.tenshieditor.core.PixelRect
import kotlin.math.abs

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

/**
 * Unified center-crop + X/Y framing parameters shared 1:1 between [PreviewPlayer]
 * (`TextureView` Android Y-down) and [SlotCenterCropToCanvasEffect] (OpenGL NDC Y-up).
 * Guarantees zero black-void borders for both portrait and landscape source clips.
 */
data class SlotFramingParams(
    val scaleX: Float,
    val scaleY: Float,
    val translateXFraction: Float,
    val translateYFraction: Float,
)

/**
 * Unified center-crop + pan/zoom parameters for full-frame Winner slots, shared 1:1 between
 * [PreviewPlayer] (`TextureView` Android Y-down) and [WinnerCropToCanvasEffect] (OpenGL NDC Y-up).
 * Allows natural 1-finger panning along cropped axes even at `scale == 1.0` with zero black void.
 */
data class WinnerFramingParams(
    val scaleX: Float,
    val scaleY: Float,
    val translateXFraction: Float,
    val translateYFraction: Float,
    val maxPanX: Float,
    val maxPanY: Float,
    val effectiveScale: Float = 1.0f,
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

    /**
     * Computes exact center-crop scale (`1.0..3.0`) and X/Y framing translation (`cropX`, `cropY`
     * in `[-0.5, 0.5]`) for a 50% Top/Bottom Box slot. Preserves natural center-crop headroom with
     * zero extra zoom, and applies exact uniform coverage zoom only when panning past natural edges
     * (zero black bars).
     */
    fun computeBoxSlotFraming(
        sourceAspect: Float,
        slotAspect: Float,
        cropX: Float = 0f,
        cropY: Float = 0f,
        scale: Float = 1f,
    ): SlotFramingParams {
        val safeSrc = sourceAspect.takeIf { it.isFinite() && it > 0.01f } ?: 1f
        val safeSlot = slotAspect.takeIf { it.isFinite() && it > 0.01f } ?: 1f
        val baseSx = if (safeSrc > safeSlot) safeSrc / safeSlot else 1f
        val baseSy = if (safeSrc < safeSlot) safeSlot / safeSrc else 1f

        val safeScale = if (scale.isFinite()) scale.coerceIn(1.0f, 3.0f) else 1.0f
        val safeCropX = if (cropX.isFinite()) cropX.coerceIn(-0.5f, 0.5f) else 0f
        val safeCropY = if (cropY.isFinite()) cropY.coerceIn(-0.5f, 0.5f) else 0f
        if (safeScale <= 1.0005f && abs(safeCropX) < 0.0005f && abs(safeCropY) < 0.0005f) {
            return SlotFramingParams(
                scaleX = baseSx,
                scaleY = baseSy,
                translateXFraction = 0f,
                translateYFraction = 0f,
            )
        }

        val needZoomX = (1f + 2f * abs(safeCropX)) / baseSx
        val needZoomY = (1f + 2f * abs(safeCropY)) / baseSy
        val extraZoom = maxOf(safeScale, needZoomX, needZoomY)
        val totalSx = baseSx * extraZoom
        val totalSy = baseSy * extraZoom
        val maxPanX = ((totalSx - 1f) * 0.5f).coerceAtLeast(0f)
        val maxPanY = ((totalSy - 1f) * 0.5f).coerceAtLeast(0f)

        return SlotFramingParams(
            scaleX = totalSx,
            scaleY = totalSy,
            translateXFraction = safeCropX.coerceIn(-maxPanX, maxPanX),
            translateYFraction = safeCropY.coerceIn(-maxPanY, maxPanY),
        )
    }

    /**
     * Computes exact center-crop + zoom/pan framing for a full-frame Winner slot.
     * Supports fluid 1-finger panning along BOTH X and Y axes even at `scale == 1.0`,
     * applying uniform auto-cover zoom only when exceeding natural crop headroom so
     * both preview and Media3 export stay 100% free of black borders.
     */
    fun computeWinnerFraming(
        sourceAspect: Float,
        canvasAspect: Float,
        crop: com.tenshieditor.core.CropTransform,
    ): WinnerFramingParams {
        val safeCanvas = canvasAspect.takeIf { it.isFinite() && it > 0.01f } ?: 0.75f
        val safeSrc = sourceAspect.takeIf { it.isFinite() && it > 0.01f } ?: safeCanvas
        val baseSx = if (safeSrc > safeCanvas) safeSrc / safeCanvas else 1f
        val baseSy = if (safeSrc < safeCanvas) safeCanvas / safeSrc else 1f

        val safeScale = if (crop.scale.isFinite()) crop.scale.coerceIn(1.0f, 4.0f) else 1.0f
        val rawTx = if (crop.tx.isFinite()) crop.tx else 0f
        val rawTy = if (crop.ty.isFinite()) crop.ty else 0f

        val coverScaleX = (1.0f + 2.0f * abs(rawTx)) / baseSx
        val coverScaleY = (1.0f + 2.0f * abs(rawTy)) / baseSy
        val effectiveScale = maxOf(safeScale, coverScaleX, coverScaleY).coerceIn(1.0f, 4.0f)

        val totalSx = baseSx * effectiveScale
        val totalSy = baseSy * effectiveScale

        val maxPanX = ((totalSx - 1.0f) * 0.5f).coerceAtLeast(0f)
        val maxPanY = ((totalSy - 1.0f) * 0.5f).coerceAtLeast(0f)

        val safeTx = rawTx.coerceIn(-maxPanX, maxPanX)
        val safeTy = rawTy.coerceIn(-maxPanY, maxPanY)

        return WinnerFramingParams(
            scaleX = totalSx,
            scaleY = totalSy,
            translateXFraction = safeTx,
            translateYFraction = safeTy,
            maxPanX = maxPanX,
            maxPanY = maxPanY,
            effectiveScale = effectiveScale,
        )
    }
}
