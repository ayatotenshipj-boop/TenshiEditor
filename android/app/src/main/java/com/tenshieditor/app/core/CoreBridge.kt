package com.tenshieditor.app.core

import com.tenshieditor.core.AudioEditResult
import com.tenshieditor.core.AudioSegment
import com.tenshieditor.core.BeatAnalysisResult
import com.tenshieditor.core.BeatOnset
import com.tenshieditor.core.BoxSplitGeometry
import com.tenshieditor.core.ClipRef
import com.tenshieditor.core.CropTransform
import com.tenshieditor.core.DeviceCapabilities
import com.tenshieditor.core.ExportPlan
import com.tenshieditor.core.ExportProfile
import com.tenshieditor.core.FrameRange
import com.tenshieditor.core.Mp4Metadata
import com.tenshieditor.core.ParsedBeatSheet
import com.tenshieditor.core.ProjectState
import com.tenshieditor.core.SpeedRamp
import com.tenshieditor.core.SpeedRampPoint
import com.tenshieditor.core.SpeedRampPreset
import com.tenshieditor.core.SpeedRampStep
import com.tenshieditor.core.TimelineSlot
import com.tenshieditor.core.UpdateInfo
import com.tenshieditor.core.coreVersion
import com.tenshieditor.core.ffiAppendFreeClipSlot
import com.tenshieditor.core.ffiBuildContiguousSlotsFromBeats
import com.tenshieditor.core.ffiBuildExportPlan
import com.tenshieditor.core.ffiBuildSpeedRampSteps
import com.tenshieditor.core.ffiClampBoxCropY
import com.tenshieditor.core.ffiClampClipSpeed
import com.tenshieditor.core.ffiClampCropTransform
import com.tenshieditor.core.ffiClampSlipFrame
import com.tenshieditor.core.ffiClampSlipFrameWithSpeed
import com.tenshieditor.core.ffiComputeBoxSplitRects
import com.tenshieditor.core.ffiComputeConsumedSourceUs
import com.tenshieditor.core.ffiComputeConsumedSourceUsWithRamp
import com.tenshieditor.core.ffiComputeNextBeatSlotRange
import com.tenshieditor.core.ffiComputeRampSourceOffsetUs
import com.tenshieditor.core.ffiComputeWaveformPeaks
import com.tenshieditor.core.ffiComputeWaveformPeaksI16Bytes
import com.tenshieditor.core.ffiDeleteAudioSegmentRipple
import com.tenshieditor.core.ffiDeleteSlotRipple
import com.tenshieditor.core.ffiDeserializeProjectJson
import com.tenshieditor.core.ffiDetectBeatsPcm
import com.tenshieditor.core.ffiDetectBeatsPcmI16Bytes
import com.tenshieditor.core.ffiDetectBeatsPcmI16BytesWithOffset
import com.tenshieditor.core.ffiDetectBeatsPcmWithOffset
import com.tenshieditor.core.ffiDuplicateSlot
import com.tenshieditor.core.ffiEvaluateSpeedRamp
import com.tenshieditor.core.ffiFilterOnsetsBySensitivity
import com.tenshieditor.core.ffiInspectMp4File
import com.tenshieditor.core.ffiParseAmprojBytes
import com.tenshieditor.core.ffiParseBeatXml
import com.tenshieditor.core.ffiParseGithubRelease
import com.tenshieditor.core.ffiParseSha256ChecksumFile
import com.tenshieditor.core.ffiSerializeProjectJson
import com.tenshieditor.core.ffiSnapUsToFrame
import com.tenshieditor.core.ffiSpeedRampPresetPoints
import com.tenshieditor.core.ffiSplitAudioSegmentAtFrame
import com.tenshieditor.core.ffiSplitSlotAtFrame
import com.tenshieditor.core.ffiTrimAudioSegmentRipple
import com.tenshieditor.core.ffiTrimSlotRipple
import com.tenshieditor.core.ffiTrimSlotRoll
import com.tenshieditor.core.ffiValidateTimeline
import com.tenshieditor.core.ffiVerifyFileSha256

/**
 * Abstraction over the Mozilla UniFFI Rust core (`com.tenshieditor.core`).
 * Allows JVM unit tests to run deterministically without loading Android `.so` binaries.
 */
interface CoreBridge {
    fun version(): String
    fun snapUsToFrame(timestampUs: Long, fps: Int): Long
    fun parseBeatXml(xmlBytes: ByteArray, fps: Int): ParsedBeatSheet
    fun parseAmprojBytes(zipBytes: ByteArray, fps: Int): ParsedBeatSheet
    fun detectBeatsPcm(monoSamples: List<Float>, sampleRate: Int): BeatAnalysisResult
    fun detectBeatsPcmWithOffset(
        monoSamples: List<Float>,
        sampleRate: Int,
        startOffsetUs: Long,
    ): BeatAnalysisResult = detectBeatsPcm(monoSamples, sampleRate)
    fun detectBeatsPcmI16Bytes(pcmI16Le: ByteArray, sampleRate: Int): BeatAnalysisResult
    fun detectBeatsPcmI16BytesWithOffset(
        pcmI16Le: ByteArray,
        sampleRate: Int,
        startOffsetUs: Long,
    ): BeatAnalysisResult = detectBeatsPcmI16Bytes(pcmI16Le, sampleRate)
    fun filterOnsetsBySensitivity(onsets: List<BeatOnset>, sensitivity: Float, fps: Int): List<Long>
    fun computeWaveformPeaks(monoSamples: List<Float>, bucketCount: Int): List<Float>
    fun computeWaveformPeaksI16Bytes(pcmI16Le: ByteArray, bucketCount: Int): List<Float>
    fun inspectMp4File(path: String): Mp4Metadata
    fun computeBoxSplitRects(canvasW: Int, canvasH: Int): BoxSplitGeometry
    fun clampClipSpeed(speed: Float): Float
    fun clampBoxCropY(cropY: Float): Float
    fun computeConsumedSourceUs(slotDurationUs: Long, speed: Float): Long
    fun speedRampPresetPoints(preset: SpeedRampPreset): List<SpeedRampPoint> =
        com.tenshieditor.app.media.SpeedRampMath.presetPoints(preset)
    fun evaluateSpeedRamp(ramp: SpeedRamp, fallbackSpeed: Float, normT: Float): Float =
        com.tenshieditor.app.media.SpeedRampMath.evaluate(ramp, fallbackSpeed, normT)
    fun computeRampSourceOffsetUs(
        ramp: SpeedRamp,
        fallbackSpeed: Float,
        slotDurationUs: Long,
        outputOffsetUs: Long,
    ): Long = com.tenshieditor.app.media.SpeedRampMath.computeSourceOffsetUs(
        ramp,
        fallbackSpeed,
        slotDurationUs,
        outputOffsetUs,
    )
    fun computeConsumedSourceUsWithRamp(
        slotDurationUs: Long,
        fallbackSpeed: Float,
        ramp: SpeedRamp,
    ): Long = com.tenshieditor.app.media.SpeedRampMath.computeConsumedSourceUs(
        slotDurationUs,
        fallbackSpeed,
        ramp,
    )
    fun buildSpeedRampSteps(
        ramp: SpeedRamp,
        fallbackSpeed: Float,
        slotDurationUs: Long,
        stepCount: Int = 24,
    ): List<SpeedRampStep> = com.tenshieditor.app.media.SpeedRampMath.buildSteps(
        ramp,
        fallbackSpeed,
        slotDurationUs,
        stepCount,
    )
    fun clampCropTransform(crop: CropTransform): CropTransform
    fun clampSlipFrame(requestedSlip: Long, clipDurationUs: Long, slotFrames: Long, fps: Int): Long
    fun clampSlipFrameWithSpeed(
        requestedSlip: Long,
        clipDurationUs: Long,
        slotFrames: Long,
        fps: Int,
        speed: Float,
    ): Long
    fun buildContiguousSlotsFromBeats(
        beatFrames: List<Long>,
        totalFrames: Long,
        defaultBoxId: String,
    ): List<TimelineSlot>
    fun computeNextBeatSlotRange(
        beatFrames: List<Long>,
        currentEndFrame: Long,
        totalFrames: Long,
    ): FrameRange?
    fun splitAudioSegmentAtFrame(
        segments: List<AudioSegment>,
        segmentId: String,
        splitFrame: Long,
        newSegmentId: String,
        fps: Int,
    ): List<AudioSegment>
    fun deleteAudioSegmentRipple(
        segments: List<AudioSegment>,
        beatFrames: List<Long>,
        segmentId: String,
    ): AudioEditResult
    fun trimAudioSegmentRipple(
        segments: List<AudioSegment>,
        beatFrames: List<Long>,
        segmentId: String,
        trimStart: Boolean,
        deltaFrames: Long,
        fps: Int,
        maxSourceDurationUs: Long,
    ): AudioEditResult
    fun splitSlotAtFrame(
        project: ProjectState,
        slotId: String,
        splitFrame: Long,
        newSlotId: String,
    ): List<TimelineSlot>
    fun trimSlotRipple(
        project: ProjectState,
        slotId: String,
        trimStart: Boolean,
        deltaFrames: Long,
    ): List<TimelineSlot>
    fun trimSlotRoll(
        project: ProjectState,
        leftSlotId: String,
        newBoundaryFrame: Long,
    ): List<TimelineSlot>
    fun duplicateSlot(
        project: ProjectState,
        slotId: String,
        newSlotId: String,
    ): List<TimelineSlot>
    fun deleteSlotRipple(
        project: ProjectState,
        slotId: String,
    ): List<TimelineSlot>
    fun appendFreeClipSlot(
        project: ProjectState,
        clip: ClipRef,
        slotId: String,
    ): List<TimelineSlot>
    fun validateTimeline(project: ProjectState)
    fun buildExportPlan(
        project: ProjectState,
        caps: DeviceCapabilities,
        profile: ExportProfile,
    ): ExportPlan
    fun serializeProjectJson(project: ProjectState): String
    fun deserializeProjectJson(json: String): ProjectState
    fun parseGitHubRelease(json: String, currentVersion: String, expectedRepo: String): UpdateInfo?
    fun parseSha256ChecksumFile(text: String): String
    fun verifyFileSha256(filePath: String, expectedHex: String): Boolean
}

class UniFfiCoreBridge : CoreBridge {
    override fun version(): String = coreVersion()

    override fun snapUsToFrame(timestampUs: Long, fps: Int): Long {
        require(fps > 0) { "fps must be positive: $fps" }
        return ffiSnapUsToFrame(timestampUs, fps.toUInt())
    }

    override fun parseBeatXml(xmlBytes: ByteArray, fps: Int): ParsedBeatSheet {
        require(fps > 0) { "fps must be positive: $fps" }
        return ffiParseBeatXml(xmlBytes, fps.toUInt())
    }

    override fun parseAmprojBytes(zipBytes: ByteArray, fps: Int): ParsedBeatSheet {
        require(fps > 0) { "fps must be positive: $fps" }
        return ffiParseAmprojBytes(zipBytes, fps.toUInt())
    }

    override fun detectBeatsPcm(monoSamples: List<Float>, sampleRate: Int): BeatAnalysisResult {
        require(sampleRate > 0) { "sampleRate must be positive: $sampleRate" }
        return ffiDetectBeatsPcm(monoSamples, sampleRate.toUInt())
    }

    override fun detectBeatsPcmWithOffset(
        monoSamples: List<Float>,
        sampleRate: Int,
        startOffsetUs: Long,
    ): BeatAnalysisResult {
        require(sampleRate > 0) { "sampleRate must be positive: $sampleRate" }
        return ffiDetectBeatsPcmWithOffset(monoSamples, sampleRate.toUInt(), startOffsetUs.coerceAtLeast(0L))
    }

    override fun detectBeatsPcmI16Bytes(pcmI16Le: ByteArray, sampleRate: Int): BeatAnalysisResult {
        require(sampleRate > 0) { "sampleRate must be positive: $sampleRate" }
        return ffiDetectBeatsPcmI16Bytes(pcmI16Le, sampleRate.toUInt())
    }

    override fun detectBeatsPcmI16BytesWithOffset(
        pcmI16Le: ByteArray,
        sampleRate: Int,
        startOffsetUs: Long,
    ): BeatAnalysisResult {
        require(sampleRate > 0) { "sampleRate must be positive: $sampleRate" }
        return ffiDetectBeatsPcmI16BytesWithOffset(pcmI16Le, sampleRate.toUInt(), startOffsetUs.coerceAtLeast(0L))
    }

    override fun filterOnsetsBySensitivity(
        onsets: List<BeatOnset>,
        sensitivity: Float,
        fps: Int,
    ): List<Long> {
        require(fps > 0) { "fps must be positive: $fps" }
        return ffiFilterOnsetsBySensitivity(onsets, sensitivity, fps.toUInt())
    }

    override fun computeWaveformPeaks(monoSamples: List<Float>, bucketCount: Int): List<Float> {
        require(bucketCount >= 0) { "bucketCount must be non-negative: $bucketCount" }
        return ffiComputeWaveformPeaks(monoSamples, bucketCount.coerceAtMost(4_096).toUInt())
    }

    override fun computeWaveformPeaksI16Bytes(pcmI16Le: ByteArray, bucketCount: Int): List<Float> {
        require(bucketCount >= 0) { "bucketCount must be non-negative: $bucketCount" }
        return ffiComputeWaveformPeaksI16Bytes(pcmI16Le, bucketCount.coerceAtMost(4_096).toUInt())
    }

    override fun inspectMp4File(path: String): Mp4Metadata =
        ffiInspectMp4File(path)

    override fun computeBoxSplitRects(
        canvasW: Int,
        canvasH: Int,
    ): BoxSplitGeometry {
        require(canvasW > 0 && canvasH > 0) { "canvas dimensions must be positive: ${canvasW}x$canvasH" }
        return ffiComputeBoxSplitRects(canvasW.toUInt(), canvasH.toUInt())
    }

    override fun clampClipSpeed(speed: Float): Float = ffiClampClipSpeed(speed)

    override fun clampBoxCropY(cropY: Float): Float = ffiClampBoxCropY(cropY)

    override fun computeConsumedSourceUs(slotDurationUs: Long, speed: Float): Long =
        ffiComputeConsumedSourceUs(slotDurationUs, speed)

    override fun speedRampPresetPoints(preset: SpeedRampPreset): List<SpeedRampPoint> =
        ffiSpeedRampPresetPoints(preset)

    override fun evaluateSpeedRamp(ramp: SpeedRamp, fallbackSpeed: Float, normT: Float): Float =
        ffiEvaluateSpeedRamp(ramp, fallbackSpeed, normT)

    override fun computeRampSourceOffsetUs(
        ramp: SpeedRamp,
        fallbackSpeed: Float,
        slotDurationUs: Long,
        outputOffsetUs: Long,
    ): Long = ffiComputeRampSourceOffsetUs(ramp, fallbackSpeed, slotDurationUs, outputOffsetUs)

    override fun computeConsumedSourceUsWithRamp(
        slotDurationUs: Long,
        fallbackSpeed: Float,
        ramp: SpeedRamp,
    ): Long = ffiComputeConsumedSourceUsWithRamp(slotDurationUs, fallbackSpeed, ramp)

    override fun buildSpeedRampSteps(
        ramp: SpeedRamp,
        fallbackSpeed: Float,
        slotDurationUs: Long,
        stepCount: Int,
    ): List<SpeedRampStep> = ffiBuildSpeedRampSteps(ramp, fallbackSpeed, slotDurationUs, stepCount.toUInt())

    override fun clampCropTransform(crop: CropTransform): CropTransform =
        ffiClampCropTransform(crop)

    override fun clampSlipFrame(
        requestedSlip: Long,
        clipDurationUs: Long,
        slotFrames: Long,
        fps: Int,
    ): Long {
        require(fps > 0) { "fps must be positive: $fps" }
        return ffiClampSlipFrame(requestedSlip, clipDurationUs, slotFrames, fps.toUInt())
    }

    override fun clampSlipFrameWithSpeed(
        requestedSlip: Long,
        clipDurationUs: Long,
        slotFrames: Long,
        fps: Int,
        speed: Float,
    ): Long {
        require(fps > 0) { "fps must be positive: $fps" }
        return ffiClampSlipFrameWithSpeed(requestedSlip, clipDurationUs, slotFrames, fps.toUInt(), speed)
    }

    override fun buildContiguousSlotsFromBeats(
        beatFrames: List<Long>,
        totalFrames: Long,
        defaultBoxId: String,
    ): List<TimelineSlot> =
        ffiBuildContiguousSlotsFromBeats(beatFrames, totalFrames, defaultBoxId)

    override fun computeNextBeatSlotRange(
        beatFrames: List<Long>,
        currentEndFrame: Long,
        totalFrames: Long,
    ): FrameRange? = ffiComputeNextBeatSlotRange(beatFrames, currentEndFrame, totalFrames)

    override fun splitAudioSegmentAtFrame(
        segments: List<AudioSegment>,
        segmentId: String,
        splitFrame: Long,
        newSegmentId: String,
        fps: Int,
    ): List<AudioSegment> {
        require(fps > 0) { "fps must be positive: $fps" }
        return ffiSplitAudioSegmentAtFrame(segments, segmentId, splitFrame, newSegmentId, fps.toUInt())
    }

    override fun deleteAudioSegmentRipple(
        segments: List<AudioSegment>,
        beatFrames: List<Long>,
        segmentId: String,
    ): AudioEditResult = ffiDeleteAudioSegmentRipple(segments, beatFrames, segmentId)

    override fun trimAudioSegmentRipple(
        segments: List<AudioSegment>,
        beatFrames: List<Long>,
        segmentId: String,
        trimStart: Boolean,
        deltaFrames: Long,
        fps: Int,
        maxSourceDurationUs: Long,
    ): AudioEditResult {
        require(fps > 0) { "fps must be positive: $fps" }
        return ffiTrimAudioSegmentRipple(
            segments,
            beatFrames,
            segmentId,
            trimStart,
            deltaFrames,
            fps.toUInt(),
            maxSourceDurationUs,
        )
    }

    override fun splitSlotAtFrame(
        project: ProjectState,
        slotId: String,
        splitFrame: Long,
        newSlotId: String,
    ): List<TimelineSlot> = ffiSplitSlotAtFrame(project, slotId, splitFrame, newSlotId)

    override fun trimSlotRipple(
        project: ProjectState,
        slotId: String,
        trimStart: Boolean,
        deltaFrames: Long,
    ): List<TimelineSlot> = ffiTrimSlotRipple(project, slotId, trimStart, deltaFrames)

    override fun trimSlotRoll(
        project: ProjectState,
        leftSlotId: String,
        newBoundaryFrame: Long,
    ): List<TimelineSlot> = ffiTrimSlotRoll(project, leftSlotId, newBoundaryFrame)

    override fun duplicateSlot(
        project: ProjectState,
        slotId: String,
        newSlotId: String,
    ): List<TimelineSlot> = ffiDuplicateSlot(project, slotId, newSlotId)

    override fun deleteSlotRipple(
        project: ProjectState,
        slotId: String,
    ): List<TimelineSlot> = ffiDeleteSlotRipple(project, slotId)

    override fun appendFreeClipSlot(
        project: ProjectState,
        clip: ClipRef,
        slotId: String,
    ): List<TimelineSlot> = ffiAppendFreeClipSlot(project, clip, slotId)

    override fun validateTimeline(project: ProjectState) =
        ffiValidateTimeline(project)

    override fun buildExportPlan(
        project: ProjectState,
        caps: DeviceCapabilities,
        profile: ExportProfile,
    ): ExportPlan = ffiBuildExportPlan(project, caps, profile)

    override fun serializeProjectJson(project: ProjectState): String =
        ffiSerializeProjectJson(project)

    override fun deserializeProjectJson(json: String): ProjectState =
        ffiDeserializeProjectJson(json)

    override fun parseGitHubRelease(
        json: String,
        currentVersion: String,
        expectedRepo: String,
    ): UpdateInfo? = ffiParseGithubRelease(json, currentVersion, expectedRepo)

    override fun parseSha256ChecksumFile(text: String): String =
        ffiParseSha256ChecksumFile(text)

    override fun verifyFileSha256(filePath: String, expectedHex: String): Boolean =
        ffiVerifyFileSha256(filePath, expectedHex)
}
