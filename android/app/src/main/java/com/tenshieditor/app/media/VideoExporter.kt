package com.tenshieditor.app.media

import android.content.Context
import android.graphics.Matrix
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.OverlaySettings
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.Presentation
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.tenshieditor.core.CropTransform
import com.tenshieditor.core.ExportPlan
import com.tenshieditor.core.ExportSlotKind
import com.tenshieditor.core.VideoCodec
import java.io.File

interface VideoExportRunner {
    fun startExport(
        plan: ExportPlan,
        outputFile: File,
        hardwareCompatMode: Boolean,
        onProgress: (Float) -> Unit,
        onCompleted: (File) -> Unit,
        onFailed: (String) -> Unit,
    )

    fun cancel()
}

/**
 * Hardware-accelerated Media3 Transformer (`1.10.1`) exporter driven strictly by an immutable Rust [ExportPlan].
 *
 * - BoxSplit slots center-crop Clip A and Clip B independently to `rectA` and `rectB` pixel dimensions,
 *   then composite them at their exact NDC anchors with zero aspect distortion and zero seam.
 * - Winner slots apply both zoom (`scale`) and normalized pan (`tx`, `ty`) matching the Compose preview.
 * - Cleans up partial output files after Transformer cancellation or failure.
 */
@OptIn(UnstableApi::class)
class Media3VideoExporter(private val context: Context) : VideoExportRunner {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeTransformer: Transformer? = null
    private var activeOutputFile: File? = null
    private var progressRunnable: Runnable? = null

    override fun startExport(
        plan: ExportPlan,
        outputFile: File,
        hardwareCompatMode: Boolean,
        onProgress: (Float) -> Unit,
        onCompleted: (File) -> Unit,
        onFailed: (String) -> Unit,
    ) {
        mainHandler.post {
            cancelOnMainThread()
            outputFile.parentFile?.mkdirs()
            if (outputFile.exists()) {
                outputFile.delete()
            }
            activeOutputFile = outputFile

            val composition = buildComposition(plan)
            val mimeType = when (plan.codec) {
                VideoCodec.H264 -> MimeTypes.VIDEO_H264
                VideoCodec.HEVC -> MimeTypes.VIDEO_H265
                VideoCodec.AV1 -> MimeTypes.VIDEO_AV1
            }

            val iFrameIntervalSec = (plan.keyframeIntervalFrames.toFloat() / plan.fps.toFloat())
                .coerceAtLeast(0.25f)

            val encoderFactory = DefaultEncoderFactory.Builder(context.applicationContext)
                .setEnableFallback(hardwareCompatMode)
                .setRequestedVideoEncoderSettings(
                    VideoEncoderSettings.Builder()
                        .setiFrameIntervalSeconds(iFrameIntervalSec)
                        .build()
                )
                .build()

            val transformer = Transformer.Builder(context.applicationContext)
                .setVideoMimeType(mimeType)
                .setEncoderFactory(encoderFactory)
                .addListener(
                    object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            stopProgressPolling()
                            activeTransformer = null
                            activeOutputFile = null
                            onProgress(1f)
                            onCompleted(outputFile)
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException,
                        ) {
                            stopProgressPolling()
                            activeTransformer = null
                            cleanupPartialFile()
                            onFailed(exportException.message ?: "Erro na exportação Media3")
                        }
                    }
                )
                .build()

            activeTransformer = transformer
            transformer.start(composition, outputFile.absolutePath)
            startProgressPolling(transformer, onProgress)
        }
    }

    override fun cancel() {
        mainHandler.post { cancelOnMainThread() }
    }

    private fun cancelOnMainThread() {
        stopProgressPolling()
        val current = activeTransformer
        activeTransformer = null
        current?.cancel()
        cleanupPartialFile()
    }

    private fun buildComposition(plan: ExportPlan): Composition {
        val width = plan.width.toInt()
        val height = plan.height.toInt()
        val fullCanvasPresentation = Presentation.createForWidthAndHeight(
            width,
            height,
            Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP,
        )

        val primaryTrackItems = mutableListOf<EditedMediaItem>()
        val secondaryTrackItems = mutableListOf<EditedMediaItem>()
        val hasAnySplit = plan.slots.any { it.kind is ExportSlotKind.BoxSplit }
        val removeClipAudio = plan.audioUri != null

        for (slot in plan.slots) {
            val durationMs = (slot.durationUs / 1_000L).coerceAtLeast(16L)
            when (val kind = slot.kind) {
                is ExportSlotKind.Winner -> {
                    val startMs = (kind.slipUs / 1_000L).coerceAtLeast(0L)
                    val mediaItem = MediaItem.Builder()
                        .setUri(Uri.parse(kind.clipUri))
                        .setClippingConfiguration(
                            MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(startMs)
                                .setEndPositionMs(startMs + durationMs)
                                .build()
                        )
                        .build()

                    val effects = mutableListOf<Effect>(fullCanvasPresentation)
                    if (kind.crop.scale != 1.0f || kind.crop.tx != 0.0f || kind.crop.ty != 0.0f) {
                        effects += buildCropMatrixEffect(kind.crop)
                    }

                    primaryTrackItems += EditedMediaItem.Builder(mediaItem)
                        .setRemoveAudio(removeClipAudio)
                        .setEffects(Effects(emptyList(), effects))
                        .build()

                    if (hasAnySplit) {
                        // Keep track alignment during Winner slots, always muted and alpha-hidden.
                        secondaryTrackItems += EditedMediaItem.Builder(mediaItem)
                            .setRemoveAudio(true)
                            .setEffects(Effects(emptyList(), listOf(fullCanvasPresentation)))
                            .build()
                    }
                }

                is ExportSlotKind.BoxSplit -> {
                    val rectA = kind.geometry.rectA
                    val rectB = kind.geometry.rectB

                    // Center-crop each clip to its exact PixelRect dimensions -> zero aspect squashing.
                    val presentationA = Presentation.createForWidthAndHeight(
                        rectA.width.toInt(),
                        rectA.height.toInt(),
                        Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP,
                    )
                    val presentationB = Presentation.createForWidthAndHeight(
                        rectB.width.toInt(),
                        rectB.height.toInt(),
                        Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP,
                    )

                    val clipAItem = MediaItem.Builder()
                        .setUri(Uri.parse(kind.clipAUri))
                        .setClippingConfiguration(
                            MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(0L)
                                .setEndPositionMs(durationMs)
                                .build()
                        )
                        .build()
                    val clipBItem = MediaItem.Builder()
                        .setUri(Uri.parse(kind.clipBUri))
                        .setClippingConfiguration(
                            MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(0L)
                                .setEndPositionMs(durationMs)
                                .build()
                        )
                        .build()

                    primaryTrackItems += EditedMediaItem.Builder(clipAItem)
                        .setRemoveAudio(removeClipAudio)
                        .setEffects(Effects(emptyList(), listOf(presentationA)))
                        .build()

                    secondaryTrackItems += EditedMediaItem.Builder(clipBItem)
                        .setRemoveAudio(true)
                        .setEffects(Effects(emptyList(), listOf(presentationB)))
                        .build()
                }
            }
        }

        val sequences = mutableListOf<EditedMediaItemSequence>()
        sequences += if (removeClipAudio) {
            EditedMediaItemSequence.withVideoFrom(primaryTrackItems)
        } else {
            EditedMediaItemSequence.withAudioAndVideoFrom(primaryTrackItems)
        }

        if (hasAnySplit && secondaryTrackItems.isNotEmpty()) {
            sequences += EditedMediaItemSequence.withVideoFrom(secondaryTrackItems)
        }

        plan.audioUri?.let { audioUri ->
            val audioDurationMs = (plan.totalDurationUs / 1_000L).coerceAtLeast(16L)
            val audioItem = EditedMediaItem.Builder(
                MediaItem.Builder()
                    .setUri(Uri.parse(audioUri))
                    .setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(0L)
                            .setEndPositionMs(audioDurationMs)
                            .build()
                    )
                    .build()
            )
                .setRemoveVideo(true)
                .build()
            sequences += EditedMediaItemSequence.withAudioFrom(listOf(audioItem))
        }

        val builder = Composition.Builder(sequences)
        if (hasAnySplit) {
            builder.setVideoCompositorSettings(buildSplitCompositorSettings(plan, width, height))
        }
        return builder.build()
    }

    /**
     * Applies identical normalized pan (`tx`, `ty` in `[-1, 1]` of viewport) and zoom (`scale`)
     * in OpenGL NDC (`[-1, 1]`, Y-up) matching `EditorScreen`'s `CleanPreviewViewport`.
     */
    private fun buildCropMatrixEffect(crop: CropTransform): MatrixTransformation {
        return MatrixTransformation { _ ->
            Matrix().apply {
                postScale(crop.scale, crop.scale)
                // Normalized screen fraction -> NDC span (2.0); invert Y for OpenGL Y-up.
                postTranslate(crop.tx * 2f, -crop.ty * 2f)
            }
        }
    }

    private fun buildSplitCompositorSettings(
        plan: ExportPlan,
        canvasW: Int,
        canvasH: Int,
    ): VideoCompositorSettings = object : VideoCompositorSettings {
        override fun getOutputSize(inputSizes: List<Size>): Size = Size(canvasW, canvasH)

        override fun getOverlaySettings(inputId: Int, presentationTimeUs: Long): OverlaySettings {
            val activeSlot = plan.slots.firstOrNull {
                presentationTimeUs in it.startUs until it.endUs
            } ?: plan.slots.lastOrNull()

            val kind = activeSlot?.kind
            if (kind is ExportSlotKind.BoxSplit) {
                val rect = if (inputId == 0) kind.geometry.rectA else kind.geometry.rectB
                val ndc = GeometryTransformMapper.toNormalizedTransform(rect, canvasW, canvasH)
                // Input frames are already cropped to rect.width x rect.height; anchor without squashing.
                return StaticOverlaySettings.Builder()
                    .setBackgroundFrameAnchor(ndc.offsetX, ndc.offsetY)
                    .setOverlayFrameAnchor(0f, 0f)
                    .build()
            }

            // Full-frame Winner slot: primary track fills 100%, secondary track hidden (alpha 0).
            return StaticOverlaySettings.Builder()
                .setAlphaScale(if (inputId == 0) 1f else 0f)
                .build()
        }
    }

    private fun startProgressPolling(transformer: Transformer, onProgress: (Float) -> Unit) {
        val holder = ProgressHolder()
        val runnable = object : Runnable {
            override fun run() {
                if (activeTransformer !== transformer) return
                val state = transformer.getProgress(holder)
                if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                    onProgress((holder.progress / 100f).coerceIn(0f, 1f))
                }
                mainHandler.postDelayed(this, 150L)
            }
        }
        progressRunnable = runnable
        mainHandler.postDelayed(runnable, 150L)
    }

    private fun stopProgressPolling() {
        progressRunnable?.let { mainHandler.removeCallbacks(it) }
        progressRunnable = null
    }

    private fun cleanupPartialFile() {
        val file = activeOutputFile
        activeOutputFile = null
        if (file != null && file.exists()) {
            file.delete()
        }
    }
}
