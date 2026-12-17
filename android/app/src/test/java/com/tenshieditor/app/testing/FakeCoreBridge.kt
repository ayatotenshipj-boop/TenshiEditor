package com.tenshieditor.app.testing

import com.tenshieditor.app.core.CoreBridge
import com.tenshieditor.core.AspectRatio
import com.tenshieditor.core.BeatAnalysisResult
import com.tenshieditor.core.BeatOnset
import com.tenshieditor.core.BoxSide
import com.tenshieditor.core.BoxSplitGeometry
import com.tenshieditor.core.CropTransform
import com.tenshieditor.core.DeviceCapabilities
import com.tenshieditor.core.ExportPlan
import com.tenshieditor.core.ExportProfile
import com.tenshieditor.core.ExportSlotKind
import com.tenshieditor.core.ExportSlotPlan
import com.tenshieditor.core.Fps
import com.tenshieditor.core.Mp4Metadata
import com.tenshieditor.core.OnsetBand
import com.tenshieditor.core.ParsedBeatSheet
import com.tenshieditor.core.PixelRect
import com.tenshieditor.core.ProjectState
import com.tenshieditor.core.SlotKind
import com.tenshieditor.core.TimelineSlot
import com.tenshieditor.core.UpdateInfo
import com.tenshieditor.core.VideoCodec
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Pure-JVM deterministic implementation of [CoreBridge] for unit tests running without Android `.so`.
 */
class FakeCoreBridge(
    var sha256ValidResult: Boolean = true,
    var releaseUpdate: UpdateInfo? = null,
) : CoreBridge {

    private val serializedProjects = mutableMapOf<String, ProjectState>()
    var detectBeatsCalls: Int = 0

    override fun version(): String = "0.5.0-test"

    override fun snapUsToFrame(timestampUs: Long, fps: Int): Long {
        if (timestampUs <= 0L || fps <= 0) return 0L
        return (timestampUs * fps.toLong() + 500_000L) / 1_000_000L
    }

    override fun parseBeatXml(xmlBytes: ByteArray, fps: Int): ParsedBeatSheet {
        val frames = listOf(0L, fps.toLong() / 2L, fps.toLong())
        return ParsedBeatSheet(
            timestampsUs = frames.map { it * 1_000_000L / fps },
            snappedFrames = frames,
            fps = fps.toUInt(),
        )
    }

    override fun parseAmprojBytes(zipBytes: ByteArray, fps: Int): ParsedBeatSheet =
        parseBeatXml(zipBytes, fps)

    override fun detectBeatsPcm(monoSamples: List<Float>, sampleRate: Int): BeatAnalysisResult {
        detectBeatsCalls++
        return fakeBeatResult()
    }

    override fun detectBeatsPcmI16Bytes(pcmI16Le: ByteArray, sampleRate: Int): BeatAnalysisResult {
        detectBeatsCalls++
        return fakeBeatResult()
    }

    private fun fakeBeatResult(): BeatAnalysisResult = BeatAnalysisResult(
        bpm = 120f,
        onsets = listOf(
            BeatOnset(500_000L, 0.95f, OnsetBand.KICK),
            BeatOnset(750_000L, 0.35f, OnsetBand.SECONDARY),
            BeatOnset(1_000_000L, 0.90f, OnsetBand.KICK),
            BeatOnset(1_250_000L, 0.40f, OnsetBand.SECONDARY),
            BeatOnset(1_500_000L, 0.85f, OnsetBand.KICK),
        ),
    )

    override fun filterOnsetsBySensitivity(
        onsets: List<BeatOnset>,
        sensitivity: Float,
        fps: Int,
    ): List<Long> {
        val sens = sensitivity.coerceIn(0f, 1f)
        val threshold = 1.0f - sens * 0.95f
        val allowSecondary = sens > 0.45f
        return onsets
            .filter { onset ->
                when (onset.band) {
                    OnsetBand.KICK -> onset.strength >= threshold
                    OnsetBand.SECONDARY -> allowSecondary && onset.strength >= threshold
                }
            }
            .map { snapUsToFrame(it.timestampUs, fps) }
            .distinct()
            .sorted()
    }

    override fun computeWaveformPeaks(monoSamples: List<Float>, bucketCount: Int): List<Float> =
        List(bucketCount.coerceAtLeast(0)) { 0.5f }

    override fun computeWaveformPeaksI16Bytes(pcmI16Le: ByteArray, bucketCount: Int): List<Float> =
        List(bucketCount.coerceAtLeast(0)) { 0.5f }

    override fun inspectMp4File(path: String): Mp4Metadata = Mp4Metadata(
        durationUs = 5_000_000L,
        width = 1920u,
        height = 1080u,
        rotationDeg = 0u,
        hasAudio = true,
        videoCodec = "avc1",
        audioCodec = "mp4a",
        keyframesUs = listOf(0L, 1_000_000L),
    )

    override fun computeBoxSplitRects(
        canvasW: Int,
        canvasH: Int,
    ): BoxSplitGeometry {
        val topH = canvasH / 2
        val bottomH = canvasH - topH
        return BoxSplitGeometry(
            rectA = PixelRect(0u, 0u, canvasW.toUInt(), topH.toUInt()),
            rectB = PixelRect(0u, topH.toUInt(), canvasW.toUInt(), bottomH.toUInt()),
        )
    }

    override fun clampClipSpeed(speed: Float): Float =
        if (speed.isFinite()) speed.coerceIn(0.25f, 4.0f) else 1.0f

    override fun clampBoxCropY(cropY: Float): Float =
        if (cropY.isFinite()) cropY.coerceIn(-0.5f, 0.5f) else 0.0f

    override fun computeConsumedSourceUs(slotDurationUs: Long, speed: Float): Long {
        if (slotDurationUs <= 0L) return 0L
        return (slotDurationUs.toDouble() * clampClipSpeed(speed).toDouble()).roundToLong()
    }

    override fun clampCropTransform(crop: CropTransform): CropTransform {
        val scale = if (crop.scale.isFinite()) crop.scale.coerceIn(1.0f, 4.0f) else 1.0f
        val maxPan = scale * 1.5f
        val tx = if (crop.tx.isFinite()) crop.tx.coerceIn(-maxPan, maxPan) else 0f
        val ty = if (crop.ty.isFinite()) crop.ty.coerceIn(-maxPan, maxPan) else 0f
        return CropTransform(scale = scale, tx = tx, ty = ty)
    }

    override fun clampSlipFrame(
        requestedSlip: Long,
        clipDurationUs: Long,
        slotFrames: Long,
        fps: Int,
    ): Long = clampSlipFrameWithSpeed(requestedSlip, clipDurationUs, slotFrames, fps, 1.0f)

    override fun clampSlipFrameWithSpeed(
        requestedSlip: Long,
        clipDurationUs: Long,
        slotFrames: Long,
        fps: Int,
        speed: Float,
    ): Long {
        val safeSpeed = clampClipSpeed(speed)
        val clipFrames = (clipDurationUs * fps.toLong()) / 1_000_000L
        val consumedFrames = ceil(slotFrames.toDouble() * safeSpeed.toDouble()).toLong()
        val maxSlip = max(0L, clipFrames - consumedFrames)
        return min(max(0L, requestedSlip), maxSlip)
    }

    override fun buildContiguousSlotsFromBeats(
        beatFrames: List<Long>,
        totalFrames: Long,
        defaultBoxId: String,
    ): List<TimelineSlot> {
        val bounds = (listOf(0L) + beatFrames.filter { it in 1 until totalFrames } + listOf(totalFrames))
            .distinct()
            .sorted()
        return bounds.zipWithNext().mapIndexed { idx, (start, end) ->
            TimelineSlot(
                id = "slot-$idx",
                startFrame = start,
                endFrame = end,
                kind = SlotKind.BoxSplit(boxId = defaultBoxId),
            )
        }
    }

    override fun validateTimeline(project: ProjectState) {
        require(project.slots.isNotEmpty()) { "empty timeline" }
        project.slots.forEachIndexed { idx, slot ->
            if (idx == 0) require(slot.startFrame == 0L)
            require(slot.endFrame > slot.startFrame)
            if (idx > 0) require(slot.startFrame == project.slots[idx - 1].endFrame)
        }
    }

    override fun buildExportPlan(
        project: ProjectState,
        caps: DeviceCapabilities,
        profile: ExportProfile,
    ): ExportPlan {
        validateTimeline(project)
        if (project.codec == VideoCodec.AV1 && !caps.hasHwAv1) {
            throw IllegalStateException("AV1 unsupported")
        }
        val (w, h) = when (project.aspectRatio) {
            AspectRatio.RATIO3X4 -> 1080 to 1440
            AspectRatio.RATIO4X5 -> 1080 to 1350
        }
        val fps = if (project.fps == Fps.FPS60) 60 else 30
        val slots = project.slots.map { slot ->
            val startUs = slot.startFrame * 1_000_000L / fps
            val endUs = slot.endFrame * 1_000_000L / fps
            val kind = when (val k = slot.kind) {
                is SlotKind.BoxSplit -> {
                    val box = project.boxes.first { it.id == k.boxId }
                    ExportSlotKind.BoxSplit(
                        clipAUri = box.clipA.uri,
                        clipADurationUs = box.clipA.durationUs,
                        clipASlipUs = box.clipASlipFrame * 1_000_000L / fps,
                        clipASpeed = clampClipSpeed(box.clipASpeed),
                        clipACropX = clampBoxCropY(box.clipACropX),
                        clipACropY = clampBoxCropY(box.clipACropY),
                        clipBUri = box.clipB.uri,
                        clipBDurationUs = box.clipB.durationUs,
                        clipBSlipUs = box.clipBSlipFrame * 1_000_000L / fps,
                        clipBSpeed = clampClipSpeed(box.clipBSpeed),
                        clipBCropX = clampBoxCropY(box.clipBCropX),
                        clipBCropY = clampBoxCropY(box.clipBCropY),
                        geometry = computeBoxSplitRects(w, h),
                    )
                }
                is SlotKind.Winner -> {
                    val clip = k.overrideClip ?: run {
                        val box = project.boxes.first { it.id == k.inheritedFromBoxId }
                        if (k.side == BoxSide.A) box.clipA else box.clipB
                    }
                    ExportSlotKind.Winner(
                        clipUri = clip.uri,
                        clipDurationUs = clip.durationUs,
                        slipUs = k.slipFrame * 1_000_000L / fps,
                        speed = clampClipSpeed(k.speed),
                        crop = clampCropTransform(k.crop),
                    )
                }
            }
            ExportSlotPlan(slot.id, startUs, endUs, endUs - startUs, kind)
        }
        val totalFrames = project.slots.last().endFrame
        return ExportPlan(
            width = w.toUInt(),
            height = h.toUInt(),
            fps = fps.toUInt(),
            codec = project.codec,
            keyframeIntervalFrames = if (profile == ExportProfile.SMOOTH_EDITING) (fps / 2).toUInt() else (fps * 2).toUInt(),
            canCopyAudio = project.audioUri != null && project.audioIsAacCompatible,
            audioUri = project.audioUri,
            totalFrames = totalFrames,
            totalDurationUs = totalFrames * 1_000_000L / fps,
            slots = slots,
        )
    }

    override fun serializeProjectJson(project: ProjectState): String {
        serializedProjects[project.id] = project
        return project.id
    }

    override fun deserializeProjectJson(json: String): ProjectState =
        serializedProjects[json] ?: error("Unknown serialized project key: $json")

    override fun parseGitHubRelease(
        json: String,
        currentVersion: String,
        expectedRepo: String,
    ): UpdateInfo? = releaseUpdate

    override fun parseSha256ChecksumFile(text: String): String =
        text.trim().split(Regex("\\s+")).first()

    override fun verifyFileSha256(filePath: String, expectedHex: String): Boolean =
        sha256ValidResult
}
