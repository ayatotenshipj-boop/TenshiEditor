package com.tenshieditor.app.testing

import com.tenshieditor.app.core.CoreBridge
import com.tenshieditor.core.AspectRatio
import com.tenshieditor.core.AudioEditResult
import com.tenshieditor.core.AudioSegment
import com.tenshieditor.core.BeatAnalysisResult
import com.tenshieditor.core.BeatOnset
import com.tenshieditor.core.BoxSide
import com.tenshieditor.core.BoxSplitGeometry
import com.tenshieditor.core.ClipRef
import com.tenshieditor.core.CropTransform
import com.tenshieditor.core.DeviceCapabilities
import com.tenshieditor.core.ExportAudioSegment
import com.tenshieditor.core.ExportPlan
import com.tenshieditor.core.ExportProfile
import com.tenshieditor.core.ExportSlotKind
import com.tenshieditor.core.ExportSlotPlan
import com.tenshieditor.core.Fps
import com.tenshieditor.core.FrameRange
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
        if (cropY.isFinite()) cropY.coerceIn(-1.5f, 1.5f) else 0.0f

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
                kind = SlotKind.BoxSplit(
                    boxId = defaultBoxId,
                    clipASlipOverride = null,
                    clipBSlipOverride = null,
                    clipASpeedOverride = null,
                    clipBSpeedOverride = null,
                ),
            )
        }
    }

    override fun computeNextBeatSlotRange(
        beatFrames: List<Long>,
        currentEndFrame: Long,
        totalFrames: Long,
    ): FrameRange? {
        val start = currentEndFrame.coerceAtLeast(0L)
        if (totalFrames <= 0L || start >= totalFrames) return null
        val next = beatFrames.filter { it in (start + 1L) until totalFrames }.minOrNull()
        return FrameRange(start, next ?: totalFrames)
    }

    override fun splitAudioSegmentAtFrame(
        segments: List<AudioSegment>,
        segmentId: String,
        splitFrame: Long,
        newSegmentId: String,
        fps: Int,
    ): List<AudioSegment> {
        val idx = segments.indexOfFirst { it.id == segmentId }
        require(idx >= 0) { "audio segment not found" }
        val seg = segments[idx]
        require(splitFrame > seg.startFrame && splitFrame < seg.endFrame) { "splitFrame out of bounds" }
        val deltaUs = (splitFrame - seg.startFrame) * 1_000_000L / fps.coerceAtLeast(1)
        val midUs = (seg.sourceStartUs + deltaUs).coerceIn(seg.sourceStartUs + 1L, (seg.sourceEndUs - 1L).coerceAtLeast(seg.sourceStartUs + 1L))
        val left = seg.copy(endFrame = splitFrame, sourceEndUs = midUs)
        val right = seg.copy(id = newSegmentId, startFrame = splitFrame, sourceStartUs = midUs)
        return segments.subList(0, idx) + listOf(left, right) + segments.subList(idx + 1, segments.size)
    }

    override fun deleteAudioSegmentRipple(
        segments: List<AudioSegment>,
        beatFrames: List<Long>,
        segmentId: String,
    ): AudioEditResult {
        val idx = segments.indexOfFirst { it.id == segmentId }
        require(idx >= 0) { "audio segment not found" }
        val removed = segments[idx]
        val dur = (removed.endFrame - removed.startFrame).coerceAtLeast(0L)
        var cursor = 0L
        val out = segments.filterIndexed { i, _ -> i != idx }.map { s ->
            val len = (s.endFrame - s.startFrame).coerceAtLeast(1L)
            val next = s.copy(startFrame = cursor, endFrame = cursor + len)
            cursor += len
            next
        }
        val beats = beatFrames.mapNotNull { b ->
            when {
                b <= removed.startFrame -> b
                b <= removed.endFrame -> null
                else -> b - dur
            }
        }.filter { it in 1L until cursor }.distinct().sorted()
        return AudioEditResult(out, beats, cursor)
    }

    override fun trimAudioSegmentRipple(
        segments: List<AudioSegment>,
        beatFrames: List<Long>,
        segmentId: String,
        trimStart: Boolean,
        deltaFrames: Long,
        fps: Int,
        maxSourceDurationUs: Long,
    ): AudioEditResult {
        val idx = segments.indexOfFirst { it.id == segmentId }
        require(idx >= 0) { "audio segment not found" }
        val seg = segments[idx]
        val oldLen = (seg.endFrame - seg.startFrame).coerceAtLeast(1L)
        val minLen = oldLen.coerceIn(1L, 6L)
        val safeFps = fps.coerceAtLeast(1)
        val applied = if (trimStart) {
            val maxExtend = snapUsToFrame(seg.sourceStartUs, safeFps)
            deltaFrames.coerceIn(-maxExtend, oldLen - minLen)
        } else {
            val cap = maxOf(maxSourceDurationUs, seg.sourceEndUs)
            val maxExtend = snapUsToFrame(cap - seg.sourceEndUs, safeFps)
            deltaFrames.coerceIn(-(oldLen - minLen), maxExtend)
        }
        val newLen = if (trimStart) oldLen - applied else oldLen + applied
        val deltaUs = applied * 1_000_000L / safeFps
        val nextSrcStart = if (trimStart) (seg.sourceStartUs + deltaUs).coerceIn(0L, (seg.sourceEndUs - 1L).coerceAtLeast(0L)) else seg.sourceStartUs
        val nextSrcEnd = if (!trimStart) (seg.sourceEndUs + deltaUs).coerceIn(seg.sourceStartUs + 1L, maxOf(maxSourceDurationUs, seg.sourceEndUs)) else seg.sourceEndUs
        var cursor = 0L
        val out = segments.mapIndexed { i, s ->
            if (i == idx) {
                val n = s.copy(startFrame = cursor, endFrame = cursor + newLen, sourceStartUs = nextSrcStart, sourceEndUs = nextSrcEnd)
                cursor += newLen
                n
            } else {
                val len = (s.endFrame - s.startFrame).coerceAtLeast(1L)
                val n = s.copy(startFrame = cursor, endFrame = cursor + len)
                cursor += len
                n
            }
        }
        val shift = newLen - oldLen
        val beats = beatFrames.mapNotNull { b ->
            if (trimStart) {
                when {
                    b < seg.startFrame -> b
                    applied > 0 && b > seg.startFrame && b <= seg.startFrame + applied -> null
                    else -> b + shift
                }
            } else {
                when {
                    b <= (if (applied < 0) seg.startFrame + newLen else seg.endFrame) -> b
                    b <= seg.endFrame -> null
                    else -> b + shift
                }
            }
        }.filter { it in 1L until cursor }.distinct().sorted()
        return AudioEditResult(out, beats, cursor)
    }

    override fun splitSlotAtFrame(
        project: ProjectState,
        slotId: String,
        splitFrame: Long,
        newSlotId: String,
    ): List<TimelineSlot> {
        val idx = project.slots.indexOfFirst { it.id == slotId }
        require(idx >= 0) { "slot not found: $slotId" }
        val slot = project.slots[idx]
        require(splitFrame > slot.startFrame && splitFrame < slot.endFrame) { "splitFrame out of bounds" }
        val delta = splitFrame - slot.startFrame
        val left = slot.copy(endFrame = splitFrame)
        val rightKind = when (val k = slot.kind) {
            is SlotKind.BoxSplit -> {
                val box = project.boxes.first { it.id == k.boxId }
                val slipA = (k.clipASlipOverride ?: box.clipASlipFrame) + (delta * (k.clipASpeedOverride ?: box.clipASpeed)).roundToLong()
                val slipB = (k.clipBSlipOverride ?: box.clipBSlipFrame) + (delta * (k.clipBSpeedOverride ?: box.clipBSpeed)).roundToLong()
                k.copy(clipASlipOverride = slipA, clipBSlipOverride = slipB)
            }
            is SlotKind.Winner -> k.copy(
                slipFrame = k.slipFrame + (delta * k.speed).roundToLong(),
                inheritTiming = false,
            )
            is SlotKind.Clip -> k.copy(
                slipFrame = k.slipFrame + (delta * k.speed).roundToLong(),
            )
        }
        val right = TimelineSlot(newSlotId, splitFrame, slot.endFrame, rightKind)
        return project.slots.subList(0, idx) + listOf(left, right) + project.slots.subList(idx + 1, project.slots.size)
    }

    override fun trimSlotRipple(
        project: ProjectState,
        slotId: String,
        trimStart: Boolean,
        deltaFrames: Long,
    ): List<TimelineSlot> {
        val idx = project.slots.indexOfFirst { it.id == slotId }
        require(idx >= 0) { "slot not found: $slotId" }
        val slot = project.slots[idx]
        val oldLen = (slot.endFrame - slot.startFrame).coerceAtLeast(1L)
        val minLen = oldLen.coerceIn(1L, 6L)
        val newLen = if (trimStart) (oldLen - deltaFrames).coerceAtLeast(minLen) else (oldLen + deltaFrames).coerceAtLeast(minLen)
        val diff = newLen - oldLen
        return project.slots.mapIndexed { i, s ->
            when {
                i < idx -> s
                i == idx -> s.copy(endFrame = s.startFrame + newLen)
                else -> s.copy(startFrame = s.startFrame + diff, endFrame = s.endFrame + diff)
            }
        }
    }

    override fun trimSlotRoll(
        project: ProjectState,
        leftSlotId: String,
        newBoundaryFrame: Long,
    ): List<TimelineSlot> {
        val idx = project.slots.indexOfFirst { it.id == leftSlotId }
        require(idx >= 0 && idx + 1 < project.slots.size) { "invalid roll target" }
        val left = project.slots[idx]
        val right = project.slots[idx + 1]
        val minB = left.startFrame + (left.endFrame - left.startFrame).coerceIn(1L, 6L)
        val maxB = right.endFrame - (right.endFrame - right.startFrame).coerceIn(1L, 6L)
        val clamped = newBoundaryFrame.coerceIn(minB, maxB)
        return project.slots.mapIndexed { i, s ->
            when (i) {
                idx -> s.copy(endFrame = clamped)
                idx + 1 -> s.copy(startFrame = clamped)
                else -> s
            }
        }
    }

    override fun duplicateSlot(
        project: ProjectState,
        slotId: String,
        newSlotId: String,
    ): List<TimelineSlot> {
        val idx = project.slots.indexOfFirst { it.id == slotId }
        require(idx >= 0) { "slot not found: $slotId" }
        val src = project.slots[idx]
        val dur = (src.endFrame - src.startFrame).coerceAtLeast(1L)
        val copy = src.copy(id = newSlotId, startFrame = src.endFrame, endFrame = src.endFrame + dur)
        val trailing = project.slots.subList(idx + 1, project.slots.size).map {
            it.copy(startFrame = it.startFrame + dur, endFrame = it.endFrame + dur)
        }
        return project.slots.subList(0, idx + 1) + listOf(copy) + trailing
    }

    override fun deleteSlotRipple(
        project: ProjectState,
        slotId: String,
    ): List<TimelineSlot> {
        val idx = project.slots.indexOfFirst { it.id == slotId }
        require(idx >= 0) { "slot not found: $slotId" }
        val dur = (project.slots[idx].endFrame - project.slots[idx].startFrame).coerceAtLeast(1L)
        val trailing = project.slots.subList(idx + 1, project.slots.size).map {
            it.copy(startFrame = it.startFrame - dur, endFrame = it.endFrame - dur)
        }
        return project.slots.subList(0, idx) + trailing
    }

    override fun appendFreeClipSlot(
        project: ProjectState,
        clip: ClipRef,
        slotId: String,
    ): List<TimelineSlot> {
        val fps = if (project.fps == Fps.FPS30) 30 else 60
        val clipFrames = snapUsToFrame(clip.durationUs, fps).coerceIn(15L, fps * 600L)
        val start = project.slots.lastOrNull()?.endFrame ?: 0L
        return project.slots + TimelineSlot(
            id = slotId,
            startFrame = start,
            endFrame = start + clipFrames,
            kind = SlotKind.Clip(
                clip = clip,
                slipFrame = 0L,
                speed = 1.0f,
                speedRamp = com.tenshieditor.app.media.SpeedRampMath.EMPTY_RAMP,
                crop = CropTransform(1f, 0f, 0f),
                volume = 1.0f,
                muted = false,
            ),
        )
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
                        clipASlipUs = (k.clipASlipOverride ?: box.clipASlipFrame) * 1_000_000L / fps,
                        clipASpeed = clampClipSpeed(k.clipASpeedOverride ?: box.clipASpeed),
                        clipASpeedRamp = com.tenshieditor.app.media.SpeedRampMath.sanitize(
                            box.clipASpeedRamp,
                            k.clipASpeedOverride ?: box.clipASpeed,
                        ),
                        clipAScale = box.clipAScale.coerceIn(1f, 3f),
                        clipACropX = clampBoxCropY(box.clipACropX),
                        clipACropY = clampBoxCropY(box.clipACropY),
                        clipAVolume = box.clipAVolume.coerceIn(0f, 1.5f),
                        clipAMuted = box.clipAMuted,
                        clipBUri = box.clipB.uri,
                        clipBDurationUs = box.clipB.durationUs,
                        clipBSlipUs = (k.clipBSlipOverride ?: box.clipBSlipFrame) * 1_000_000L / fps,
                        clipBSpeed = clampClipSpeed(k.clipBSpeedOverride ?: box.clipBSpeed),
                        clipBSpeedRamp = com.tenshieditor.app.media.SpeedRampMath.sanitize(
                            box.clipBSpeedRamp,
                            k.clipBSpeedOverride ?: box.clipBSpeed,
                        ),
                        clipBScale = box.clipBScale.coerceIn(1f, 3f),
                        clipBCropX = clampBoxCropY(box.clipBCropX),
                        clipBCropY = clampBoxCropY(box.clipBCropY),
                        clipBVolume = box.clipBVolume.coerceIn(0f, 1.5f),
                        clipBMuted = box.clipBMuted,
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
                        speedRamp = com.tenshieditor.app.media.SpeedRampMath.sanitize(k.speedRamp, k.speed),
                        crop = clampCropTransform(k.crop),
                        volume = k.volume.coerceIn(0f, 1.5f),
                        muted = k.muted,
                    )
                }
                is SlotKind.Clip -> {
                    ExportSlotKind.Clip(
                        clipUri = k.clip.uri,
                        clipDurationUs = k.clip.durationUs,
                        slipUs = k.slipFrame * 1_000_000L / fps,
                        speed = clampClipSpeed(k.speed),
                        speedRamp = com.tenshieditor.app.media.SpeedRampMath.sanitize(k.speedRamp, k.speed),
                        crop = clampCropTransform(k.crop),
                        volume = k.volume.coerceIn(0f, 1.5f),
                        muted = k.muted,
                    )
                }
            }
            ExportSlotPlan(slot.id, startUs, endUs, endUs - startUs, kind)
        }
        val totalFrames = project.slots.last().endFrame
        val totalDurationUs = totalFrames * 1_000_000L / fps
        val audioSegments = if (project.audioUri != null) {
            if (project.audioSegments.isEmpty()) {
                listOf(
                    ExportAudioSegment(
                        startUs = 0L,
                        endUs = totalDurationUs,
                        sourceStartUs = 0L,
                        sourceEndUs = totalDurationUs,
                        volume = project.audioVolume.coerceIn(0f, 1.5f),
                        muted = project.audioMuted,
                    )
                )
            } else {
                project.audioSegments.mapNotNull { seg ->
                    val sUs = seg.startFrame * 1_000_000L / fps
                    val eUs = (seg.endFrame * 1_000_000L / fps).coerceAtMost(totalDurationUs)
                    if (sUs >= totalDurationUs || eUs <= sUs) return@mapNotNull null
                    ExportAudioSegment(
                        startUs = sUs,
                        endUs = eUs,
                        sourceStartUs = seg.sourceStartUs,
                        sourceEndUs = (seg.sourceStartUs + (eUs - sUs)).coerceAtMost(seg.sourceEndUs).coerceAtLeast(seg.sourceStartUs + 1L),
                        volume = (project.audioVolume * seg.volume).coerceIn(0f, 1.5f),
                        muted = project.audioMuted || seg.muted,
                    )
                }
            }
        } else {
            emptyList()
        }
        return ExportPlan(
            width = w.toUInt(),
            height = h.toUInt(),
            fps = fps.toUInt(),
            codec = project.codec,
            keyframeIntervalFrames = if (profile == ExportProfile.SMOOTH_EDITING) (fps / 2).toUInt() else (fps * 2).toUInt(),
            canCopyAudio = project.audioUri != null && project.audioIsAacCompatible && !project.audioMuted && audioSegments.size == 1 && audioSegments[0].sourceStartUs == 0L,
            audioUri = project.audioUri,
            audioVolume = project.audioVolume.coerceIn(0f, 1.5f),
            audioMuted = project.audioMuted,
            audioSegments = audioSegments,
            totalFrames = totalFrames,
            totalDurationUs = totalDurationUs,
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
