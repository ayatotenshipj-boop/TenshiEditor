package com.tenshieditor.app.media

import android.content.Context
import android.graphics.Matrix
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.OverlaySettings
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.SpeedChangeEffect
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
import kotlin.math.abs
import kotlin.math.roundToLong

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
 * Single-pass OpenGL center-crop effect that always outputs constant [canvasWidth]x[canvasHeight]
 * textures pre-compensated for `DefaultVideoCompositor`'s `(slotWidth/canvasWidth, slotHeight/canvasHeight)`
 * scale. Eliminates both 2x BoxSplit aspect stretching and mid-stream GL texture reallocation.
 */
@UnstableApi
class SlotCenterCropToCanvasEffect(
    private val slotWidth: Int,
    private val slotHeight: Int,
    private val canvasWidth: Int,
    private val canvasHeight: Int,
    private val cropX: Float = 0f,
    private val cropY: Float = 0f,
) : MatrixTransformation {
    private val matrix = Matrix()

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        val inAspect = inputWidth.toFloat() / inputHeight.coerceAtLeast(1).toFloat()
        val slotAspect = slotWidth.toFloat() / slotHeight.coerceAtLeast(1).toFloat()
        val framing = GeometryTransformMapper.computeBoxSlotFraming(
            sourceAspect = inAspect,
            slotAspect = slotAspect,
            cropX = cropX,
            cropY = cropY,
        )
        matrix.reset()
        matrix.setScale(framing.scaleX, framing.scaleY)
        // Normalized screen fraction -> OpenGL NDC span (2.0); invert Y for OpenGL Y-up.
        if (abs(framing.translateXFraction) > 0.0001f || abs(framing.translateYFraction) > 0.0001f) {
            matrix.postTranslate(framing.translateXFraction * 2f, -framing.translateYFraction * 2f)
        }
        return Size(canvasWidth, canvasHeight)
    }

    override fun getMatrix(presentationTimeUs: Long): Matrix = matrix
}

/**
 * Single-pass OpenGL center-crop + pan/zoom effect for full-frame Winner slots, sharing
 * [GeometryTransformMapper.computeWinnerFraming] 1:1 with [PreviewPlayer.applySlotVideoTransform].
 * Preserves aspect-cropped headroom so 1-finger panning at `scale == 1.0` exports identically.
 */
@UnstableApi
class WinnerCropToCanvasEffect(
    private val canvasWidth: Int,
    private val canvasHeight: Int,
    private val crop: CropTransform,
) : MatrixTransformation {
    private val matrix = Matrix()

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        val inAspect = inputWidth.toFloat() / inputHeight.coerceAtLeast(1).toFloat()
        val canvasAspect = canvasWidth.toFloat() / canvasHeight.coerceAtLeast(1).toFloat()
        val framing = GeometryTransformMapper.computeWinnerFraming(
            sourceAspect = inAspect,
            canvasAspect = canvasAspect,
            crop = crop,
        )
        matrix.reset()
        matrix.setScale(framing.scaleX, framing.scaleY)
        // Normalized screen fraction -> OpenGL NDC span (2.0); invert Y for OpenGL Y-up.
        if (abs(framing.translateXFraction) > 0.0001f || abs(framing.translateYFraction) > 0.0001f) {
            matrix.postTranslate(framing.translateXFraction * 2f, -framing.translateYFraction * 2f)
        }
        return Size(canvasWidth, canvasHeight)
    }

    override fun getMatrix(presentationTimeUs: Long): Matrix = matrix
}

/**
 * Hardware-accelerated Media3 Transformer (`1.10.1`) exporter driven strictly by an immutable Rust [ExportPlan].
 *
 * - BoxSplit slots center-crop Clip A and Clip B in a single GL pass (`SlotCenterCropToCanvasEffect`),
 *   then composite them at exact NDC anchors AND scales (`setScale(ndc.scaleX, ndc.scaleY)`).
 * - Winner slots apply clamped zoom (`scale`) and normalized pan (`tx`, `ty`) matching `PreviewPlayer` 1:1,
 *   while emitting `addGap(slot.durationUs)` on the secondary track (zero duplicate HW video decoder).
 * - All clipping uses microsecond precision (`setStartPositionUs`/`setEndPositionUs`) with short-clip looping.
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
            try {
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

                val transformerBuilder = Transformer.Builder(context.applicationContext)
                    .setVideoMimeType(mimeType)
                    .setEncoderFactory(encoderFactory)

                if (plan.audioUri != null && !plan.canCopyAudio) {
                    transformerBuilder.setAudioMimeType(MimeTypes.AUDIO_AAC)
                }

                val transformer = transformerBuilder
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
            } catch (err: Throwable) {
                stopProgressPolling()
                activeTransformer = null
                cleanupPartialFile()
                onFailed(err.message ?: "Falha ao iniciar exportação Media3")
            }
        }
    }

    override fun cancel() {
        mainHandler.post { cancelOnMainThread() }
    }

    private fun cancelOnMainThread() {
        stopProgressPolling()
        val current = activeTransformer
        activeTransformer = null
        runCatching { current?.cancel() }
        cleanupPartialFile()
    }

    private fun buildComposition(plan: ExportPlan): Composition {
        val width = plan.width.toInt()
        val height = plan.height.toInt()

        val hasAnySplit = plan.slots.any { it.kind is ExportSlotKind.BoxSplit }
        val removeClipAudio = plan.audioUri != null

        val primaryTrackItems = mutableListOf<EditedMediaItem>()
        val secondarySequenceBuilder = if (hasAnySplit) {
            EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO))
        } else {
            null
        }

        for (slot in plan.slots) {
            val slotDurationUs = slot.durationUs.coerceAtLeast(16_667L)
            when (val kind = slot.kind) {
                is ExportSlotKind.Winner -> {
                    val winnerEffect = WinnerCropToCanvasEffect(
                        canvasWidth = width,
                        canvasHeight = height,
                        crop = kind.crop,
                    )

                    primaryTrackItems += buildExactDurationClipItems(
                        uri = kind.clipUri,
                        startUs = kind.slipUs.coerceAtLeast(0L),
                        targetDurationUs = slotDurationUs,
                        clipDurationUs = kind.clipDurationUs,
                        speed = kind.speed,
                        removeAudio = removeClipAudio,
                        effects = listOf(winnerEffect),
                    )

                    // Zero duplicate HW decoder: insert an exact microsecond gap on the secondary track.
                    secondarySequenceBuilder?.addGap(slotDurationUs)
                }

                is ExportSlotKind.BoxSplit -> {
                    val rectA = kind.geometry.rectA
                    val rectB = kind.geometry.rectB

                    val cropEffectA = SlotCenterCropToCanvasEffect(
                        slotWidth = rectA.width.toInt(),
                        slotHeight = rectA.height.toInt(),
                        canvasWidth = width,
                        canvasHeight = height,
                        cropX = kind.clipACropX,
                        cropY = kind.clipACropY,
                    )
                    val cropEffectB = SlotCenterCropToCanvasEffect(
                        slotWidth = rectB.width.toInt(),
                        slotHeight = rectB.height.toInt(),
                        canvasWidth = width,
                        canvasHeight = height,
                        cropX = kind.clipBCropX,
                        cropY = kind.clipBCropY,
                    )

                    primaryTrackItems += buildExactDurationClipItems(
                        uri = kind.clipAUri,
                        startUs = kind.clipASlipUs.coerceAtLeast(0L),
                        targetDurationUs = slotDurationUs,
                        clipDurationUs = kind.clipADurationUs,
                        speed = kind.clipASpeed,
                        removeAudio = removeClipAudio,
                        effects = listOf(cropEffectA),
                    )

                    val clipBItems = buildExactDurationClipItems(
                        uri = kind.clipBUri,
                        startUs = kind.clipBSlipUs.coerceAtLeast(0L),
                        targetDurationUs = slotDurationUs,
                        clipDurationUs = kind.clipBDurationUs,
                        speed = kind.clipBSpeed,
                        removeAudio = true,
                        effects = listOf(cropEffectB),
                    )
                    secondarySequenceBuilder?.addItems(clipBItems)
                }
            }
        }

        val sequences = mutableListOf<EditedMediaItemSequence>()
        sequences += if (removeClipAudio) {
            EditedMediaItemSequence.withVideoFrom(primaryTrackItems)
        } else {
            EditedMediaItemSequence.withAudioAndVideoFrom(primaryTrackItems)
        }

        secondarySequenceBuilder?.let {
            sequences += it.build()
        }

        plan.audioUri?.let { audioUri ->
            val audioDurationUs = plan.totalDurationUs.coerceAtLeast(16_667L)
            val audioItem = EditedMediaItem.Builder(
                MediaItem.Builder()
                    .setUri(Uri.parse(audioUri))
                    .setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionUs(0L)
                            .setEndPositionUs(audioDurationUs)
                            .build()
                    )
                    .build()
            )
                .setRemoveVideo(true)
                .build()
            sequences += EditedMediaItemSequence.withAudioFrom(listOf(audioItem))
        }

        val targetFps = plan.fps.toFloat().coerceIn(24f, 60f)
        val compositionEffects = Effects(
            emptyList(),
            listOf(FrameDropEffect.createDefaultFrameDropEffect(targetFps)),
        )

        val builder = Composition.Builder(sequences)
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            .setEffects(compositionEffects)

        if (hasAnySplit) {
            builder.setVideoCompositorSettings(buildSplitCompositorSettings(plan, width, height))
        }
        return builder.build()
    }

    /**
     * Emits one or more microsecond-clipped [EditedMediaItem]s whose exact combined output duration
     * equals [targetDurationUs] at playback [speed] (`0.25x..4.00x`), looping seamlessly if the
     * source clip is shorter than the required source span.
     */
    private fun buildExactDurationClipItems(
        uri: String,
        startUs: Long,
        targetDurationUs: Long,
        clipDurationUs: Long,
        speed: Float,
        removeAudio: Boolean,
        effects: List<Effect>,
    ): List<EditedMediaItem> {
        val safeTargetUs = targetDurationUs.coerceAtLeast(16_667L)
        val safeSpeed = speed.takeIf { it.isFinite() }?.coerceIn(0.25f, 4.0f) ?: 1.0f
        val hasSpeedChange = abs(safeSpeed - 1.0f) > 0.005f
        val requiredSourceUs = (safeTargetUs.toDouble() * safeSpeed.toDouble())
            .roundToLong()
            .coerceAtLeast(16_667L)
        val safeClipDurUs = clipDurationUs.takeIf { it > 0L } ?: (startUs + requiredSourceUs)
        val effectiveEffects = if (hasSpeedChange) {
            effects + SpeedChangeEffect(safeSpeed)
        } else {
            effects
        }
        val muteClipAudio = removeAudio || hasSpeedChange

        val items = mutableListOf<EditedMediaItem>()
        var remainingOutputUs = safeTargetUs
        var cursorStartUs = startUs.coerceIn(0L, (safeClipDurUs - 1L).coerceAtLeast(0L))

        while (remainingOutputUs > 0L) {
            if (items.isNotEmpty() && remainingOutputUs < 16_667L) break
            val minSourceSpanUs = (16_667.0 * safeSpeed.toDouble()).roundToLong().coerceAtLeast(4_000L)
            if ((safeClipDurUs - cursorStartUs) < minSourceSpanUs && safeClipDurUs >= minSourceSpanUs) {
                cursorStartUs = 0L
            }
            val neededSourceUs = (remainingOutputUs.toDouble() * safeSpeed.toDouble())
                .roundToLong()
                .coerceAtLeast(minSourceSpanUs)
            val availableSourceUs = (safeClipDurUs - cursorStartUs).coerceAtLeast(minSourceSpanUs)
            val segmentSourceUs = minOf(neededSourceUs, availableSourceUs)
            val segmentOutputUs = (segmentSourceUs.toDouble() / safeSpeed.toDouble())
                .roundToLong()
                .coerceAtLeast(1L)

            val mediaItem = MediaItem.Builder()
                .setUri(Uri.parse(uri))
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionUs(cursorStartUs)
                        .setEndPositionUs(cursorStartUs + segmentSourceUs)
                        .build()
                )
                .build()
            items += EditedMediaItem.Builder(mediaItem)
                .setRemoveAudio(muteClipAudio)
                .setEffects(Effects(emptyList(), effectiveEffects))
                .build()
            remainingOutputUs = (remainingOutputUs - segmentOutputUs).coerceAtLeast(0L)
            cursorStartUs = 0L
        }
        return items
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
                return StaticOverlaySettings.Builder()
                    .setScale(ndc.scaleX, ndc.scaleY)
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
