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
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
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
import com.tenshieditor.app.core.MediaUriValidator
import com.tenshieditor.core.CropTransform
import com.tenshieditor.core.ExportPlan
import com.tenshieditor.core.ExportSlotKind
import com.tenshieditor.core.VideoCodec
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt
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

    fun startExportWithStatus(
        plan: ExportPlan,
        outputFile: File,
        hardwareCompatMode: Boolean,
        onProgress: (Float) -> Unit,
        onStatusMessage: (String) -> Unit,
        onCompleted: (File) -> Unit,
        onFailed: (String) -> Unit,
    ) {
        startExport(plan, outputFile, hardwareCompatMode, onProgress, onCompleted, onFailed)
    }

    fun cancel()
}

private const val ANTI_SEAM_MICRO_OVERSCAN = 1.004f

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
    private val scale: Float = 1f,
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
            scale = scale,
        )
        val overscan = if (framing.withinNaturalCover) ANTI_SEAM_MICRO_OVERSCAN else 1.0f
        matrix.reset()
        matrix.setScale(framing.scaleX * overscan, framing.scaleY * overscan)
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
        val overscan = if (framing.withinNaturalCover) ANTI_SEAM_MICRO_OVERSCAN else 1.0f
        matrix.reset()
        matrix.setScale(framing.scaleX * overscan, framing.scaleY * overscan)
        // Normalized screen fraction -> OpenGL NDC span (2.0); invert Y for OpenGL Y-up.
        if (abs(framing.translateXFraction) > 0.0001f || abs(framing.translateYFraction) > 0.0001f) {
            matrix.postTranslate(framing.translateXFraction * 2f, -framing.translateYFraction * 2f)
        }
        return Size(canvasWidth, canvasHeight)
    }

    override fun getMatrix(presentationTimeUs: Long): Matrix = matrix
}

/**
 * Lightweight linear gain processor (`0.0..1.5` = `0%..150%`) supporting both `PCM_16BIT` and
 * `PCM_FLOAT` for Media3 Transformer export (covers MP3/AAC/WAV/Opus sources safely).
 */
@UnstableApi
private class GainAudioProcessor(private val gain: Float) : BaseAudioProcessor() {
    private val clampedGain = gain.takeIf { it.isFinite() }?.coerceIn(0f, 1.5f) ?: 1f

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        return if (abs(clampedGain - 1f) < 0.005f) {
            AudioProcessor.AudioFormat.NOT_SET
        } else {
            inputAudioFormat
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val out = replaceOutputBuffer(remaining)
        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_FLOAT -> {
                while (inputBuffer.remaining() >= 4) {
                    val scaled = (inputBuffer.float * clampedGain).coerceIn(-1.0f, 1.0f)
                    out.putFloat(scaled)
                }
            }
            else -> {
                while (inputBuffer.remaining() >= 2) {
                    val sample = inputBuffer.short.toInt()
                    val scaled = (sample * clampedGain).roundToInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    out.putShort(scaled.toShort())
                }
            }
        }
        out.flip()
    }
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
    private var activeRunGeneration: Long = 0L

    override fun startExport(
        plan: ExportPlan,
        outputFile: File,
        hardwareCompatMode: Boolean,
        onProgress: (Float) -> Unit,
        onCompleted: (File) -> Unit,
        onFailed: (String) -> Unit,
    ) {
        startExportWithStatus(
            plan = plan,
            outputFile = outputFile,
            hardwareCompatMode = hardwareCompatMode,
            onProgress = onProgress,
            onStatusMessage = {},
            onCompleted = onCompleted,
            onFailed = onFailed,
        )
    }

    override fun startExportWithStatus(
        plan: ExportPlan,
        outputFile: File,
        hardwareCompatMode: Boolean,
        onProgress: (Float) -> Unit,
        onStatusMessage: (String) -> Unit,
        onCompleted: (File) -> Unit,
        onFailed: (String) -> Unit,
    ) {
        mainHandler.post {
            cancelOnMainThread()
            val runGen = ++activeRunGeneration
            val retriedKeys = LinkedHashSet<String>()
            launchAttemptOnMainThread(
                runGen = runGen,
                plan = plan,
                outputFile = outputFile,
                hardwareCompatMode = hardwareCompatMode,
                retriedKeys = retriedKeys,
                onProgress = onProgress,
                onStatusMessage = onStatusMessage,
                onCompleted = onCompleted,
                onFailed = onFailed,
            )
        }
    }

    private fun launchAttemptOnMainThread(
        runGen: Long,
        plan: ExportPlan,
        outputFile: File,
        hardwareCompatMode: Boolean,
        retriedKeys: MutableSet<String>,
        onProgress: (Float) -> Unit,
        onStatusMessage: (String) -> Unit,
        onCompleted: (File) -> Unit,
        onFailed: (String) -> Unit,
    ) {
        if (runGen != activeRunGeneration) return
        try {
            stopProgressPolling()
            activeTransformer?.let { runCatching { it.cancel() } }
            activeTransformer = null
            outputFile.parentFile?.mkdirs()
            if (outputFile.exists()) {
                outputFile.delete()
            }
            activeOutputFile = outputFile

            var incidentHandled = false
            val onBlackClipDetected: (BlackClipIncident) -> Unit = { incident ->
                mainHandler.post {
                    if (runGen != activeRunGeneration || incidentHandled) return@post
                    incidentHandled = true
                    stopProgressPolling()
                    val current = activeTransformer
                    activeTransformer = null
                    runCatching { current?.cancel() }
                    cleanupPartialFile()

                    val key = ExportBlackFrameGuard.retryKey(incident.slotId, incident.side)
                    val alreadyTriedThis = retriedKeys.contains(key)
                    val adjustment = ExportBlackFrameGuard.tryShiftClipBackOneSecond(
                        plan = plan,
                        incident = incident,
                        alreadyRetried = retriedKeys,
                    )
                    if (adjustment != null) {
                        retriedKeys.add(adjustment.retryKey)
                        onStatusMessage(adjustment.statusMessage)
                        onProgress(0f)
                        launchAttemptOnMainThread(
                            runGen = runGen,
                            plan = adjustment.updatedPlan,
                            outputFile = outputFile,
                            hardwareCompatMode = hardwareCompatMode,
                            retriedKeys = retriedKeys,
                            onProgress = onProgress,
                            onStatusMessage = onStatusMessage,
                            onCompleted = onCompleted,
                            onFailed = onFailed,
                        )
                    } else {
                        onFailed(
                            ExportBlackFrameGuard.formatBlackClipError(
                                plan = plan,
                                incident = incident,
                                triedAutoShift = alreadyTriedThis,
                            )
                        )
                    }
                }
            }

            val composition = buildComposition(plan, onBlackClipDetected)
            val mimeType = when (plan.codec) {
                VideoCodec.H264 -> MimeTypes.VIDEO_H264
                VideoCodec.HEVC -> MimeTypes.VIDEO_H265
                VideoCodec.AV1 -> MimeTypes.VIDEO_AV1
            }

            val iFrameIntervalSec = (plan.keyframeIntervalFrames.toFloat() / plan.fps.toFloat())
                .coerceAtLeast(0.25f)

            val targetBitrateBps = computeTargetBitrateBps(
                width = plan.width.toInt(),
                height = plan.height.toInt(),
                fps = plan.fps.toInt(),
                isSmoothEditing = plan.keyframeIntervalFrames <= plan.fps,
                compatMode = hardwareCompatMode,
            )

            val encoderFactory = DefaultEncoderFactory.Builder(context.applicationContext)
                // Always allow encoder fallback so non-mod-16 ratios like 4:5 (1080x1350)
                // never fail hard on strict hardware encoders.
                .setEnableFallback(true)
                .setRequestedVideoEncoderSettings(
                    VideoEncoderSettings.Builder()
                        .setiFrameIntervalSeconds(iFrameIntervalSec)
                        .setBitrate(targetBitrateBps)
                        .build()
                )
                .build()

            val transformerBuilder = Transformer.Builder(context.applicationContext)
                .setVideoMimeType(mimeType)
                .setEncoderFactory(encoderFactory)

            // #8: Force AAC whenever audio is re-encoded, trimmed, or mixed with clip audio.
            val hasActiveClipAudio = plan.slots.any { s ->
                when (val k = s.kind) {
                    is ExportSlotKind.BoxSplit ->
                        (!k.clipAMuted && k.clipAVolume > 0.001f) ||
                            (!k.clipBMuted && k.clipBVolume > 0.001f)
                    is ExportSlotKind.Winner -> !k.muted && k.volume > 0.001f
                    is ExportSlotKind.Clip -> !k.muted && k.volume > 0.001f
                }
            }
            if ((plan.audioUri != null && !plan.canCopyAudio) || hasActiveClipAudio) {
                transformerBuilder.setAudioMimeType(MimeTypes.AUDIO_AAC)
            }

            val transformer = transformerBuilder
                .addListener(
                    object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            if (runGen != activeRunGeneration || incidentHandled) return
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
                            if (runGen != activeRunGeneration || incidentHandled) return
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
            if (runGen != activeRunGeneration) return
            stopProgressPolling()
            activeTransformer = null
            cleanupPartialFile()
            onFailed(err.message ?: "Falha ao iniciar exportação Media3")
        }
    }

    override fun cancel() {
        mainHandler.post { cancelOnMainThread() }
    }

    private fun cancelOnMainThread() {
        activeRunGeneration++
        stopProgressPolling()
        val current = activeTransformer
        activeTransformer = null
        runCatching { current?.cancel() }
        cleanupPartialFile()
    }

    private fun buildComposition(
        plan: ExportPlan,
        onBlackClipDetected: (BlackClipIncident) -> Unit,
    ): Composition {
        val allowedRoots = listOf(context.cacheDir, File(context.filesDir, "projects"))
        fun requireAllowedUri(uri: String) {
            require(MediaUriValidator.isAllowedUri(uri, allowedRoots)) {
                "URI de mídia não autorizada na exportação."
            }
        }
        plan.audioUri?.let { requireAllowedUri(it) }
        plan.slots.forEach { slot ->
            when (val k = slot.kind) {
                is ExportSlotKind.BoxSplit -> {
                    requireAllowedUri(k.clipAUri)
                    requireAllowedUri(k.clipBUri)
                }
                is ExportSlotKind.Winner -> requireAllowedUri(k.clipUri)
                is ExportSlotKind.Clip -> requireAllowedUri(k.clipUri)
            }
        }

        val width = plan.width.toInt()
        val height = plan.height.toInt()

        val hasAnySplit = plan.slots.any { it.kind is ExportSlotKind.BoxSplit }
        val hasPrimaryClipAudio = plan.slots.any { slot ->
            when (val k = slot.kind) {
                is ExportSlotKind.BoxSplit -> !k.clipAMuted && k.clipAVolume > 0.001f
                is ExportSlotKind.Winner -> !k.muted && k.volume > 0.001f
                is ExportSlotKind.Clip -> !k.muted && k.volume > 0.001f
            }
        }
        val hasSecondaryClipAudio = plan.slots.any { slot ->
            val k = slot.kind
            k is ExportSlotKind.BoxSplit && !k.clipBMuted && k.clipBVolume > 0.001f
        }

        val primaryTrackItems = mutableListOf<EditedMediaItem>()
        val secondarySequenceBuilder = if (hasAnySplit) {
            val tracks = if (hasSecondaryClipAudio) {
                setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO)
            } else {
                setOf(C.TRACK_TYPE_VIDEO)
            }
            EditedMediaItemSequence.Builder(tracks)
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
                        removeAudio = kind.muted || kind.volume <= 0.001f,
                        volume = kind.volume,
                        effects = listOf(winnerEffect),
                    )

                    // Zero duplicate HW decoder: insert an exact microsecond gap on the secondary track.
                    secondarySequenceBuilder?.addGap(slotDurationUs)
                }

                is ExportSlotKind.Clip -> {
                    val clipEffect = WinnerCropToCanvasEffect(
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
                        removeAudio = kind.muted || kind.volume <= 0.001f,
                        volume = kind.volume,
                        effects = listOf(clipEffect),
                    )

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
                        scale = kind.clipAScale,
                    )
                    val cropEffectB = SlotCenterCropToCanvasEffect(
                        slotWidth = rectB.width.toInt(),
                        slotHeight = rectB.height.toInt(),
                        canvasWidth = width,
                        canvasHeight = height,
                        cropX = kind.clipBCropX,
                        cropY = kind.clipBCropY,
                        scale = kind.clipBScale,
                    )

                    primaryTrackItems += buildExactDurationClipItems(
                        uri = kind.clipAUri,
                        startUs = kind.clipASlipUs.coerceAtLeast(0L),
                        targetDurationUs = slotDurationUs,
                        clipDurationUs = kind.clipADurationUs,
                        speed = kind.clipASpeed,
                        removeAudio = kind.clipAMuted || kind.clipAVolume <= 0.001f,
                        volume = kind.clipAVolume,
                        effects = listOf(cropEffectA),
                    )

                    val clipBItems = buildExactDurationClipItems(
                        uri = kind.clipBUri,
                        startUs = kind.clipBSlipUs.coerceAtLeast(0L),
                        targetDurationUs = slotDurationUs,
                        clipDurationUs = kind.clipBDurationUs,
                        speed = kind.clipBSpeed,
                        removeAudio = kind.clipBMuted || kind.clipBVolume <= 0.001f,
                        volume = kind.clipBVolume,
                        effects = listOf(cropEffectB),
                    )
                    secondarySequenceBuilder?.addItems(clipBItems)
                }
            }
        }

        val sequences = mutableListOf<EditedMediaItemSequence>()
        sequences += if (!hasPrimaryClipAudio) {
            EditedMediaItemSequence.withVideoFrom(primaryTrackItems)
        } else {
            EditedMediaItemSequence.withAudioAndVideoFrom(primaryTrackItems)
        }

        secondarySequenceBuilder?.let {
            sequences += it.build()
        }

        plan.audioUri?.let { audioUri ->
            if (!plan.audioMuted && plan.audioVolume > 0.001f) {
                val segments = plan.audioSegments
                val hasActiveSegment = segments.any { !it.muted && it.volume > 0.001f && it.endUs > it.startUs }
                if (segments.isNotEmpty() && hasActiveSegment) {
                    val audioSeqBuilder = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO))
                    var cursorUs = 0L
                    val sortedSegments = segments
                        .filter { it.endUs > it.startUs && it.sourceEndUs > it.sourceStartUs }
                        .sortedBy { it.startUs }
                    for (seg in sortedSegments) {
                        val effectiveStartUs = maxOf(seg.startUs, cursorUs)
                        val segDurUs = (seg.endUs - effectiveStartUs).coerceAtLeast(0L)
                        if (segDurUs <= 0L) continue
                        if (effectiveStartUs > cursorUs) {
                            audioSeqBuilder.addGap(effectiveStartUs - cursorUs)
                        }
                        if (seg.muted || seg.volume <= 0.001f) {
                            audioSeqBuilder.addGap(segDurUs)
                        } else {
                            val effectiveSegVol = (plan.audioVolume * seg.volume).coerceIn(0f, 1.5f)
                            val segProcessors = if (abs(effectiveSegVol - 1f) > 0.01f) {
                                listOf<AudioProcessor>(GainAudioProcessor(effectiveSegVol))
                            } else {
                                emptyList()
                            }
                            val trimShiftUs = (effectiveStartUs - seg.startUs).coerceAtLeast(0L)
                            val clipStart = (seg.sourceStartUs + trimShiftUs).coerceAtLeast(0L)
                            val maxClipEnd = (clipStart + segDurUs).coerceAtLeast(clipStart + 1_000L)
                            val clipEnd = seg.sourceEndUs.coerceIn(clipStart + 1_000L, maxClipEnd)
                            val audioItem = EditedMediaItem.Builder(
                                MediaItem.Builder()
                                    .setUri(Uri.parse(audioUri))
                                    .setClippingConfiguration(
                                        MediaItem.ClippingConfiguration.Builder()
                                            .setStartPositionUs(clipStart)
                                            .setEndPositionUs(clipEnd)
                                            .build()
                                    )
                                    .build()
                            )
                                .setRemoveVideo(true)
                                .setEffects(Effects(segProcessors, emptyList()))
                                .build()
                            audioSeqBuilder.addItem(audioItem)
                            val actualDurUs = (clipEnd - clipStart).coerceAtLeast(0L)
                            if (actualDurUs < segDurUs) {
                                audioSeqBuilder.addGap(segDurUs - actualDurUs)
                            }
                        }
                        cursorUs = effectiveStartUs + segDurUs
                    }
                    sequences += audioSeqBuilder.build()
                } else if (segments.isEmpty()) {
                    val audioDurationUs = plan.totalDurationUs.coerceAtLeast(16_667L)
                    val baseAudioProcessors = if (abs(plan.audioVolume - 1f) > 0.01f) {
                        listOf<AudioProcessor>(GainAudioProcessor(plan.audioVolume))
                    } else {
                        emptyList()
                    }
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
                        .setEffects(Effects(baseAudioProcessors, emptyList()))
                        .build()
                    sequences += EditedMediaItemSequence.withAudioFrom(listOf(audioItem))
                }
            }
        }

        val targetFps = plan.fps.toFloat().coerceIn(24f, 60f)
        val inspectionSchedules = ExportBlackFrameGuard.buildSchedules(plan)
        val videoCompositionEffects = buildList<Effect> {
            add(FrameDropEffect.createDefaultFrameDropEffect(targetFps))
            if (inspectionSchedules.isNotEmpty()) {
                add(BlackFrameDetectorGlEffect(inspectionSchedules, onBlackClipDetected))
            }
        }
        val compositionEffects = Effects(emptyList(), videoCompositionEffects)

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
        volume: Float = 1.0f,
        effects: List<Effect>,
    ): List<EditedMediaItem> {
        val safeSpeed = speed.takeIf { it.isFinite() }?.coerceIn(0.25f, 4.0f) ?: 1.0f
        val hasSpeedChange = abs(safeSpeed - 1.0f) > 0.005f
        val effectiveEffects = if (hasSpeedChange) {
            effects + SpeedChangeEffect(safeSpeed)
        } else {
            effects
        }
        val audioProcessors = buildList<AudioProcessor> {
            if (!removeAudio && hasSpeedChange) {
                add(SonicAudioProcessor().apply { setSpeed(safeSpeed) })
            }
            if (!removeAudio && abs(volume - 1f) > 0.01f) {
                add(GainAudioProcessor(volume))
            }
        }

        val segments = computeExactClipSegments(
            startUs = startUs,
            targetDurationUs = targetDurationUs,
            clipDurationUs = clipDurationUs,
            speed = safeSpeed,
        )
        return segments.map { seg ->
            val mediaItem = MediaItem.Builder()
                .setUri(Uri.parse(uri))
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionUs(seg.startUs)
                        .setEndPositionUs(seg.endUs)
                        .build()
                )
                .build()
            EditedMediaItem.Builder(mediaItem)
                .setRemoveAudio(removeAudio)
                .setEffects(Effects(audioProcessors, effectiveEffects))
                .build()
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

    internal data class ClipSegment(
        val startUs: Long,
        val endUs: Long,
        val outputDurationUs: Long,
    )

    companion object {
        private const val MAX_LOOP_SEGMENTS = 2_000

        /**
         * Pure microsecond segment planner guaranteeing:
         * 1. `segments.sumOf { it.outputDurationUs } == targetDurationUs.coerceAtLeast(16_667L)`
         *    (eliminating cumulative `<16.6ms` per-slot drift on looped/sped-up edits).
         * 2. Strict `0 <= startUs < endUs <= safeClipDurUs` for every emitted segment.
         */
        internal fun computeExactClipSegments(
            startUs: Long,
            targetDurationUs: Long,
            clipDurationUs: Long,
            speed: Float,
        ): List<ClipSegment> {
            val safeTargetUs = targetDurationUs.coerceAtLeast(16_667L)
            val safeSpeed = speed.takeIf { it.isFinite() }?.coerceIn(0.25f, 4.0f) ?: 1.0f
            val requiredTotalSourceUs = (safeTargetUs.toDouble() * safeSpeed.toDouble())
                .roundToLong()
                .coerceAtLeast(1_000L)
            val safeClipDurUs = clipDurationUs.takeIf { it > 0L } ?: (startUs.coerceAtLeast(0L) + requiredTotalSourceUs)

            val segments = mutableListOf<ClipSegment>()
            var remainingOutputUs = safeTargetUs
            var cursorStartUs = startUs.coerceIn(0L, (safeClipDurUs - 1L).coerceAtLeast(0L))
            var iterations = 0

            while (remainingOutputUs > 0L && iterations < MAX_LOOP_SEGMENTS) {
                iterations++
                val neededSourceUs = (remainingOutputUs.toDouble() * safeSpeed.toDouble())
                    .roundToLong()
                    .coerceAtLeast(1L)

                // If only a tiny remainder (< 1 frame @ 60fps) is left, absorb it into the previous
                // segment when headroom exists so we never drop frames or emit 1ms micro-clips.
                if (segments.isNotEmpty() && remainingOutputUs < 16_667L) {
                    val last = segments.last()
                    if (last.endUs + neededSourceUs <= safeClipDurUs) {
                        segments[segments.lastIndex] = last.copy(
                            endUs = last.endUs + neededSourceUs,
                            outputDurationUs = last.outputDurationUs + remainingOutputUs,
                        )
                        remainingOutputUs = 0L
                        break
                    }
                }

                if (cursorStartUs >= safeClipDurUs) {
                    cursorStartUs = 0L
                }
                val availableSourceUs = (safeClipDurUs - cursorStartUs).coerceAtLeast(1L)
                // Avoid emitting a sub-frame stub right before wrapping if the full clip has room.
                if (availableSourceUs < 8_000L && neededSourceUs > availableSourceUs && safeClipDurUs >= 16_667L) {
                    cursorStartUs = 0L
                    continue
                }

                val segmentSourceUs = minOf(neededSourceUs, availableSourceUs).coerceAtLeast(1L)
                val endUs = (cursorStartUs + segmentSourceUs).coerceAtMost(safeClipDurUs)
                val actualSourceUs = (endUs - cursorStartUs).coerceAtLeast(1L)

                val segmentOutputUs = if (actualSourceUs >= neededSourceUs) {
                    remainingOutputUs
                } else {
                    (actualSourceUs.toDouble() / safeSpeed.toDouble())
                        .roundToLong()
                        .coerceIn(1L, remainingOutputUs)
                }

                segments += ClipSegment(
                    startUs = cursorStartUs,
                    endUs = endUs,
                    outputDurationUs = segmentOutputUs,
                )
                remainingOutputUs = (remainingOutputUs - segmentOutputUs).coerceAtLeast(0L)
                cursorStartUs = 0L
            }

            if (segments.isEmpty()) {
                val endUs = minOf(requiredTotalSourceUs, safeClipDurUs).coerceAtLeast(1L)
                segments += ClipSegment(startUs = 0L, endUs = endUs, outputDurationUs = safeTargetUs)
            }
            return segments
        }

        internal fun computeTargetBitrateBps(
            width: Int,
            height: Int,
            fps: Int,
            isSmoothEditing: Boolean,
            compatMode: Boolean,
        ): Int {
            val pixelsPerSec = width.coerceAtLeast(256).toLong() *
                height.coerceAtLeast(256).toLong() *
                fps.coerceIn(24, 60).toLong()
            val bitsPerPixel = when {
                compatMode -> 0.14
                isSmoothEditing -> 0.22
                else -> 0.16
            }
            return (pixelsPerSec * bitsPerPixel)
                .roundToLong()
                .coerceIn(2_500_000L, 24_000_000L)
                .toInt()
        }
    }
}
