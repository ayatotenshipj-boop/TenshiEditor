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
 * Follows Alight Motion semantics: X/Y translation NEVER induces automatic zoom.
 */
data class SlotFramingParams(
    val scaleX: Float,
    val scaleY: Float,
    val translateXFraction: Float,
    val translateYFraction: Float,
    val withinNaturalCover: Boolean = true,
)

/**
 * Unified center-crop + pan/zoom parameters for full-frame Winner/Clip slots, shared 1:1 between
 * [PreviewPlayer] (`TextureView` Android Y-down) and [WinnerCropToCanvasEffect] (OpenGL NDC Y-up).
 * Follows Alight Motion semantics: 1-finger X/Y translation NEVER induces automatic zoom;
 * zoom is controlled strictly via explicit `crop.scale` (2-finger pinch).
 */
data class WinnerFramingParams(
    val scaleX: Float,
    val scaleY: Float,
    val translateXFraction: Float,
    val translateYFraction: Float,
    val maxPanX: Float,
    val maxPanY: Float,
    val effectiveScale: Float = 1.0f,
    val withinNaturalCover: Boolean = true,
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
     * Computes exact center-crop scale (`1.0..3.0`) and Alight Motion-style free X/Y framing
     * translation (`cropX`, `cropY` in `[-1.5, 1.5]`) for a 50% Top/Bottom Box slot.
     *
     * Strict invariant: `scaleX == baseSx * scale` and `scaleY == baseSy * scale` — dragging
     * along X, Y, or both axes simultaneously NEVER modifies zoom.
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
        val safeCropX = if (cropX.isFinite()) cropX.coerceIn(-1.5f, 1.5f) else 0f
        val safeCropY = if (cropY.isFinite()) cropY.coerceIn(-1.5f, 1.5f) else 0f

        val totalSx = baseSx * safeScale
        val totalSy = baseSy * safeScale
        val naturalMaxPanX = ((totalSx - 1f) * 0.5f).coerceAtLeast(0f)
        val naturalMaxPanY = ((totalSy - 1f) * 0.5f).coerceAtLeast(0f)
        val withinCover = abs(safeCropX) <= naturalMaxPanX + 0.001f &&
            abs(safeCropY) <= naturalMaxPanY + 0.001f

        return SlotFramingParams(
            scaleX = totalSx,
            scaleY = totalSy,
            translateXFraction = safeCropX,
            translateYFraction = safeCropY,
            withinNaturalCover = withinCover,
        )
    }

    /**
     * Computes exact center-crop + Alight Motion-style free pan/zoom framing for a full-frame
     * Winner/Clip slot.
     *
     * Strict invariant: `scaleX == baseSx * safeScale` and `scaleY == baseSy * safeScale` —
     * dragging along X, Y, or both axes simultaneously NEVER triggers automatic zoom.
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

        val totalSx = baseSx * safeScale
        val totalSy = baseSy * safeScale

        val maxPan = safeScale * 1.5f
        val safeTx = rawTx.coerceIn(-maxPan, maxPan)
        val safeTy = rawTy.coerceIn(-maxPan, maxPan)

        val naturalMaxPanX = ((totalSx - 1.0f) * 0.5f).coerceAtLeast(0f)
        val naturalMaxPanY = ((totalSy - 1.0f) * 0.5f).coerceAtLeast(0f)
        val withinCover = abs(safeTx) <= naturalMaxPanX + 0.001f &&
            abs(safeTy) <= naturalMaxPanY + 0.001f

        return WinnerFramingParams(
            scaleX = totalSx,
            scaleY = totalSy,
            translateXFraction = safeTx,
            translateYFraction = safeTy,
            maxPanX = maxPan,
            maxPanY = maxPan,
            effectiveScale = safeScale,
            withinNaturalCover = withinCover,
        )
    }
}
