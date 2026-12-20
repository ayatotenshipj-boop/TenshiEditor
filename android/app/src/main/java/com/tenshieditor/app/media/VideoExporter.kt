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
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.Clock
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultAssetLoaderFactory
import androidx.media3.transformer.DefaultDecoderFactory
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
import com.tenshieditor.core.SpeedRamp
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

            val allowedRoots = listOf(context.cacheDir, File(context.filesDir, "projects"))
            val preflightError = verifyReadableMediaUris(
                entries = collectMediaUriEntries(plan),
                canReadUri = { uriStr -> canReadMediaUri(uriStr, allowedRoots) },
            )
            if (preflightError != null) {
                activeOutputFile = null
                cleanupPartialFile()
                onFailed(preflightError)
                return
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

            val decoderFactory = DefaultDecoderFactory.Builder(context.applicationContext)
                .setEnableDecoderFallback(true)
                .build()
            val extractorsFactory = DefaultExtractorsFactory()
                .setConstantBitrateSeekingEnabled(true)
                .setConstantBitrateSeekingAlwaysEnabled(true)
            val mediaSourceFactory = DefaultMediaSourceFactory(
                context.applicationContext,
                extractorsFactory,
            )
            val bitmapLoader = DataSourceBitmapLoader.Builder(context.applicationContext).build()
            val assetLoaderFactory = DefaultAssetLoaderFactory(
                context.applicationContext,
                decoderFactory,
                Clock.DEFAULT,
                mediaSourceFactory,
                bitmapLoader,
            )

            val transformerBuilder = Transformer.Builder(context.applicationContext)
                .setVideoMimeType(mimeType)
                .setAssetLoaderFactory(assetLoaderFactory)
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
                            var root: Throwable? = exportException.cause
                            while (root?.cause != null && root.cause !== root) {
                                root = root.cause
                            }
                            onFailed(
                                formatExportError(
                                    errorCodeName = ExportException.getErrorCodeName(exportException.errorCode),
                                    rawMessage = exportException.message,
                                    causeClassName = root?.javaClass?.name,
                                    causeMessage = root?.message,
                                )
                            )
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
        val hasAllPrimaryItemsWithAudio = plan.slots.isNotEmpty() && plan.slots.all { slot ->
            when (val k = slot.kind) {
                is ExportSlotKind.BoxSplit -> !k.clipAMuted && k.clipAVolume > 0.001f
                is ExportSlotKind.Winner -> !k.muted && k.volume > 0.001f
                is ExportSlotKind.Clip -> !k.muted && k.volume > 0.001f
            }
        }
        val secondaryHasInitialGap = hasAnySplit && plan.slots.firstOrNull()?.kind !is ExportSlotKind.BoxSplit

        val audioPolicy = computeSequenceAudioPolicy(
            hasPrimaryClipAudio = hasPrimaryClipAudio,
            hasAllPrimaryItemsWithAudio = hasAllPrimaryItemsWithAudio,
            hasSecondaryClipAudio = hasSecondaryClipAudio,
            secondaryHasInitialGap = secondaryHasInitialGap,
            hasAudioTrackItems = !plan.audioUri.isNullOrBlank() && !plan.audioMuted && plan.audioVolume > 0.001f,
            audioHasGapsOrMultipleSegments = plan.audioSegments.size > 1 ||
                plan.audioSegments.any { it.muted || it.volume <= 0.001f } ||
                (plan.audioSegments.firstOrNull()?.startUs ?: 0L) > 0L,
        )

        val primaryTrackItems = mutableListOf<EditedMediaItem>()
        val secondarySequenceBuilder = if (hasAnySplit) {
            val tracks = if (audioPolicy.secondaryForceAudioTrack || hasSecondaryClipAudio) {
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
                        speedRamp = kind.speedRamp,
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
                        speedRamp = kind.speedRamp,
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
                        speedRamp = kind.clipASpeedRamp,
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
                        speedRamp = kind.clipBSpeedRamp,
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
            EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO))
                .addItems(primaryTrackItems)
                .build()
        } else {
            val primaryTracks = if (audioPolicy.primaryForceAudioTrack || hasPrimaryClipAudio) {
                setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO)
            } else {
                setOf(C.TRACK_TYPE_VIDEO)
            }
            EditedMediaItemSequence.Builder(primaryTracks)
                .addItems(primaryTrackItems)
                .build()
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
                    var addedRealAudioItem = false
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
                            val effectiveSegVol = resolveEffectiveSegmentVolume(seg.volume)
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
                                        buildClippingConfiguration(clipStart, clipEnd)
                                    )
                                    .build()
                            )
                                .setRemoveVideo(true)
                                .setEffects(Effects(segProcessors, emptyList()))
                                .build()
                            audioSeqBuilder.addItem(audioItem)
                            addedRealAudioItem = true
                            val actualDurUs = (clipEnd - clipStart).coerceAtLeast(0L)
                            if (actualDurUs < segDurUs) {
                                audioSeqBuilder.addGap(segDurUs - actualDurUs)
                            }
                        }
                        cursorUs = effectiveStartUs + segDurUs
                    }
                    if (addedRealAudioItem) {
                        sequences += audioSeqBuilder.build()
                    }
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
                                buildClippingConfiguration(0L, audioDurationUs)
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
        speedRamp: SpeedRamp? = null,
        removeAudio: Boolean,
        volume: Float = 1.0f,
        effects: List<Effect>,
    ): List<EditedMediaItem> {
        val safeSpeed = SpeedRampMath.clampSpeed(speed)
        val rampActive = SpeedRampMath.isActive(speedRamp)
        val avgEffectiveSpeed = if (rampActive) {
            val consumedUs = SpeedRampMath.computeConsumedSourceUs(targetDurationUs, safeSpeed, speedRamp)
            SpeedRampMath.clampSpeed((consumedUs.toDouble() / targetDurationUs.coerceAtLeast(1L).toDouble()).toFloat())
        } else {
            safeSpeed
        }
        val audioProcessors = buildList<AudioProcessor> {
            if (!removeAudio && abs(volume - 1f) > 0.01f) {
                add(GainAudioProcessor(volume))
            }
        }

        val segments = computeExactClipSegments(
            startUs = startUs,
            targetDurationUs = targetDurationUs,
            clipDurationUs = clipDurationUs,
            speed = avgEffectiveSpeed,
        )
        return segments.map { seg ->
            val mediaItem = MediaItem.Builder()
                .setUri(Uri.parse(uri))
                .setClippingConfiguration(
                    buildClippingConfiguration(seg.startUs, seg.endUs)
                )
                .build()
            val provider: SpeedProvider = if (rampActive) {
                // Media3 SpeedProvider evaluates timestamps on the raw unclipped source timeline,
                // so every step MUST be shifted by +seg.startUs!
                buildRampSpeedProvider(
                    ramp = speedRamp,
                    fallbackSpeed = safeSpeed,
                    clipStartUs = seg.startUs,
                    targetDurationUs = seg.outputDurationUs,
                )
            } else {
                ConstantSpeedProvider(safeSpeed)
            }
            EditedMediaItem.Builder(mediaItem)
                .setRemoveAudio(removeAudio)
                .setSpeed(provider)
                .setEffects(Effects(audioProcessors, effects))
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

    private fun canReadMediaUri(uriString: String, allowedRoots: List<File>): Boolean {
        if (!MediaUriValidator.isAllowedUri(uriString, allowedRoots)) return false
        val parsed = runCatching { Uri.parse(uriString) }.getOrNull() ?: return false
        return when (parsed.scheme?.lowercase()) {
            "content" -> runCatching {
                context.contentResolver.openAssetFileDescriptor(parsed, "r")?.use { afd ->
                    afd.length != 0L
                } ?: false
            }.getOrDefault(false)
            "file" -> runCatching {
                val path = parsed.path ?: return@runCatching false
                val f = File(path)
                f.isFile && f.canRead() && f.length() > 0L
            }.getOrDefault(false)
            else -> false
        }
    }

    private fun collectMediaUriEntries(plan: ExportPlan): List<MediaUriCheckEntry> {
        val entries = mutableListOf<MediaUriCheckEntry>()
        val seen = HashSet<String>()
        plan.audioUri?.takeIf { it.isNotBlank() && !plan.audioMuted && plan.audioVolume > 0.001f }?.let { uri ->
            if (seen.add(uri)) entries += MediaUriCheckEntry(label = "Áudio base", uri = uri)
        }
        plan.slots.forEachIndexed { idx, slot ->
            val pos = idx + 1
            when (val k = slot.kind) {
                is ExportSlotKind.BoxSplit -> {
                    if (seen.add(k.clipAUri)) entries += MediaUriCheckEntry("Bloco #$pos (Clipe A)", k.clipAUri)
                    if (seen.add(k.clipBUri)) entries += MediaUriCheckEntry("Bloco #$pos (Clipe B)", k.clipBUri)
                }
                is ExportSlotKind.Winner -> {
                    if (seen.add(k.clipUri)) entries += MediaUriCheckEntry("Bloco #$pos (Vencedor)", k.clipUri)
                }
                is ExportSlotKind.Clip -> {
                    if (seen.add(k.clipUri)) entries += MediaUriCheckEntry("Clipe #$pos", k.clipUri)
                }
            }
        }
        return entries
    }

    internal class ConstantSpeedProvider(private val speed: Float) : SpeedProvider {
        private val safeSpeed = SpeedRampMath.clampSpeed(speed)
        override fun getSpeed(timeUs: Long): Float = safeSpeed
        override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = C.TIME_UNSET
    }

    internal data class RawSpeedStep(
        val rawStartUs: Long,
        val rawEndUs: Long,
        val speed: Float,
    )

    internal class RampSpeedProvider(
        private val rawSteps: List<RawSpeedStep>,
    ) : SpeedProvider {
        override fun getSpeed(timeUs: Long): Float {
            if (rawSteps.isEmpty()) return 1.0f
            for (step in rawSteps) {
                if (timeUs < step.rawEndUs) return step.speed
            }
            return rawSteps.last().speed
        }

        override fun getNextSpeedChangeTimeUs(timeUs: Long): Long {
            for (i in 1 until rawSteps.size) {
                val start = rawSteps[i].rawStartUs
                if (start > timeUs) return start
            }
            return C.TIME_UNSET
        }
    }

    internal data class MediaUriCheckEntry(val label: String, val uri: String)

    internal data class SequenceAudioPolicy(
        val primaryForceAudioTrack: Boolean,
        val secondaryForceAudioTrack: Boolean,
        val audioForceAudioTrack: Boolean,
    )

    companion object {

        internal fun buildClippingConfiguration(
            startPositionUs: Long,
            endPositionUs: Long,
        ): MediaItem.ClippingConfiguration {
            val safeStartUs = startPositionUs.coerceAtLeast(0L)
            val safeEndUs = if (endPositionUs == C.TIME_END_OF_SOURCE) {
                C.TIME_END_OF_SOURCE
            } else {
                endPositionUs.coerceAtLeast(safeStartUs + 1L)
            }
            return MediaItem.ClippingConfiguration.Builder()
                .setStartPositionUs(safeStartUs)
                .setEndPositionUs(safeEndUs)
                .setAllowUnseekableMedia(true)
                .build()
        }

        internal fun verifyReadableMediaUris(
            entries: List<MediaUriCheckEntry>,
            canReadUri: (String) -> Boolean,
        ): String? {
            for (entry in entries) {
                if (!canReadUri(entry.uri)) {
                    return "${entry.label} está inacessível ou com permissão expirada. Reimporte o arquivo antes de exportar."
                }
            }
            return null
        }

        internal fun computeSequenceAudioPolicy(
            hasPrimaryClipAudio: Boolean,
            hasAllPrimaryItemsWithAudio: Boolean,
            hasSecondaryClipAudio: Boolean,
            secondaryHasInitialGap: Boolean,
            hasAudioTrackItems: Boolean,
            audioHasGapsOrMultipleSegments: Boolean,
        ): SequenceAudioPolicy = SequenceAudioPolicy(
            // Force audio track whenever clip audio is enabled so muted siblings, initial gaps,
            // or video-only source files receive silent audio instead of triggering Asset loader error.
            primaryForceAudioTrack = hasPrimaryClipAudio && (!hasAllPrimaryItemsWithAudio || hasPrimaryClipAudio),
            secondaryForceAudioTrack = hasSecondaryClipAudio && (secondaryHasInitialGap || hasSecondaryClipAudio),
            audioForceAudioTrack = hasAudioTrackItems && audioHasGapsOrMultipleSegments,
        )

        internal fun formatExportError(
            errorCodeName: String,
            rawMessage: String?,
            causeClassName: String?,
            causeMessage: String?,
        ): String {
            val code = errorCodeName.ifBlank { "ERROR_CODE_UNSPECIFIED" }
            val causeType = causeClassName.orEmpty()
            val causeDetail = causeMessage?.trim().orEmpty()
            val summary = when {
                causeType.contains("SecurityException") ||
                    causeDetail.contains("Permission Denial", ignoreCase = true) ->
                    "Permissão de leitura da mídia expirada. Reimporte os clipes ou o áudio antes de exportar."
                causeType.contains("FileNotFoundException") ||
                    code.contains("FILE_NOT_FOUND") ->
                    "Arquivo de mídia não encontrado. Reimporte o clipe ou o áudio antes de exportar."
                causeType.contains("IllegalClippingException") ||
                    causeDetail.contains("not seekable", ignoreCase = true) ->
                    "Um dos arquivos de mídia não possui índice de busca compatível com o corte. Tente reimportar ou converter o arquivo."
                code.contains("DECODER") || code.contains("DECODING") ->
                    "Falha no decodificador de vídeo/áudio do aparelho. Feche outros apps ou ative o modo de compatibilidade."
                code.contains("ENCODER") || code.contains("ENCODING") ->
                    "Falha no codificador de vídeo do aparelho. Tente resolução 720p ou modo de compatibilidade."
                causeDetail.isNotBlank() -> causeDetail
                !rawMessage.isNullOrBlank() -> rawMessage
                else -> "Erro desconhecido na exportação Media3."
            }
            val extra = if (causeDetail.isNotBlank() && !summary.contains(causeDetail)) {
                " ($causeDetail)"
            } else {
                ""
            }
            return "$summary$extra [$code]"
        }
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

        internal fun buildRampSpeedProvider(
            ramp: SpeedRamp?,
            fallbackSpeed: Float,
            clipStartUs: Long,
            targetDurationUs: Long,
            stepCount: Int = SpeedRampMath.DEFAULT_RAMP_STEPS,
        ): RampSpeedProvider {
            val baseOffset = clipStartUs.coerceAtLeast(0L)
            val steps = SpeedRampMath.buildSteps(ramp, fallbackSpeed, targetDurationUs, stepCount)
            val rawSteps = steps.map { s ->
                RawSpeedStep(
                    rawStartUs = baseOffset + s.sourceStartUs,
                    rawEndUs = baseOffset + s.sourceEndUs,
                    speed = s.speed,
                )
            }
            return RampSpeedProvider(rawSteps)
        }

        internal fun resolveEffectiveSegmentVolume(segmentVolume: Float): Float =
            segmentVolume.takeIf { it.isFinite() }?.coerceIn(0f, 1.5f) ?: 1.0f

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
