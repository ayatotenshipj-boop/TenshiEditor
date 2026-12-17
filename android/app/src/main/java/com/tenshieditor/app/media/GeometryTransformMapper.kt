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
 * Unified center-crop + vertical framing parameters shared 1:1 between [PreviewPlayer]
 * (`TextureView` Android Y-down) and [SlotCenterCropToCanvasEffect] (OpenGL NDC Y-up).
 * Guarantees zero black-void borders for both portrait and landscape source clips.
 */
data class SlotFramingParams(
    val scaleX: Float,
    val scaleY: Float,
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
     * Computes exact center-crop scale and vertical framing translation (`cropY in [-0.5, 0.5]`)
     * for a 50% Top/Bottom Box slot. Positive `cropY` moves the video content downward (revealing
     * the upper part of the frame) without ever exposing black bars.
     */
    fun computeBoxSlotFraming(
        sourceAspect: Float,
        slotAspect: Float,
        cropY: Float,
    ): SlotFramingParams {
        val safeSrc = sourceAspect.takeIf { it.isFinite() && it > 0.01f } ?: 1f
        val safeSlot = slotAspect.takeIf { it.isFinite() && it > 0.01f } ?: 1f
        val baseSx = if (safeSrc > safeSlot) safeSrc / safeSlot else 1f
        val baseSy = if (safeSrc < safeSlot) safeSlot / safeSrc else 1f

        val safeCropY = if (cropY.isFinite()) cropY.coerceIn(-0.5f, 0.5f) else 0f
        if (abs(safeCropY) < 0.001f) {
            return SlotFramingParams(scaleX = baseSx, scaleY = baseSy, translateYFraction = 0f)
        }

        return if (baseSy > 1.02f) {
            // Portrait/tall clip inside wider 50% box: use existing vertical crop headroom.
            val maxPan = (baseSy - 1f) * 0.5f
            val ty = (safeCropY * 2f * maxPan).coerceIn(-maxPan, maxPan)
            SlotFramingParams(scaleX = baseSx, scaleY = baseSy, translateYFraction = ty)
        } else {
            // Landscape clip: apply gentle automatic zoom matching exact pan offset (zero black void).
            val extraZoom = 1f + abs(safeCropY) * 0.8f
            val ty = safeCropY * 0.4f
            SlotFramingParams(
                scaleX = baseSx * extraZoom,
                scaleY = baseSy * extraZoom,
                translateYFraction = ty,
            )
        }
    }

    /**
     * Computes exact center-crop + zoom/pan framing for a full-frame Winner slot.
     * Supports 1-finger panning along any aspect-cropped axis even at `scale == 1.0`, while
     * mathematically guaranteeing zero black borders on both preview and Media3 export.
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
        val totalSx = baseSx * safeScale
        val totalSy = baseSy * safeScale

        val maxPanX = ((totalSx - 1.0f) * 0.5f).coerceAtLeast(0f)
        val maxPanY = ((totalSy - 1.0f) * 0.5f).coerceAtLeast(0f)

        val safeTx = if (crop.tx.isFinite()) crop.tx.coerceIn(-maxPanX, maxPanX) else 0f
        val safeTy = if (crop.ty.isFinite()) crop.ty.coerceIn(-maxPanY, maxPanY) else 0f

        return WinnerFramingParams(
            scaleX = totalSx,
            scaleY = totalSy,
            translateXFraction = safeTx,
            translateYFraction = safeTy,
            maxPanX = maxPanX,
            maxPanY = maxPanY,
        )
    }
}
