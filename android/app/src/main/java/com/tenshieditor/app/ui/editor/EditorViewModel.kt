package com.tenshieditor.app.ui.editor

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tenshieditor.app.core.CoreBridge
import com.tenshieditor.app.data.ProjectRepository
import com.tenshieditor.app.data.SettingsRepository
import com.tenshieditor.core.AspectRatio
import com.tenshieditor.core.AudioSegment
import com.tenshieditor.core.BeatOnset
import com.tenshieditor.core.BoxSide
import com.tenshieditor.core.BoxSplitGeometry
import com.tenshieditor.core.ClipBox
import com.tenshieditor.core.ClipRef
import com.tenshieditor.core.CropTransform
import com.tenshieditor.core.Fps
import com.tenshieditor.core.ProjectState
import com.tenshieditor.core.SavedCombo
import com.tenshieditor.core.SlotKind
import com.tenshieditor.core.SpeedRamp
import com.tenshieditor.core.TimelineSlot
import com.tenshieditor.app.media.SpeedRampMath
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.abs

enum class EditorActiveSheet {
    NONE,
    SYNC,
    BOXES,
}

enum class BeatApplyMode(val label: String) {
    REPLACE("Substituir"),
    MERGE("Mesclar"),
    RANGE("Intervalo"),
}

enum class TimelineTrimMode(val label: String) {
    RIPPLE("Ripple"),
    ROLL("Fixar batidas"),
}

@Immutable
data class PendingAudioCutPrompt(
    val detectedBeatFrames: List<Long>,
    val totalFrames: Long,
)

@Immutable
data class EditorUiState(
    val project: ProjectState? = null,
    val isLoading: Boolean = true,
    val currentFrame: Long = 0L,
    val totalFrames: Long = 600L,
    val isPlaying: Boolean = false,
    val isScrubbing: Boolean = false,
    val isTapSyncBarOpen: Boolean = false,
    val showGrid: Boolean = false,
    val snapEnabled: Boolean = true,
    val timelineZoom: Float = 1.0f,
    val trimMode: TimelineTrimMode = TimelineTrimMode.RIPPLE,
    val moveBeatsOnRipple: Boolean = false,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val selectedSlotId: String? = null,
    val explicitSelectedSlotId: String? = null,
    val selectedAudioSegmentId: String? = null,
    val lastActiveBoxId: String? = null,
    val audioDisplayName: String? = null,
    val activeSheet: EditorActiveSheet = EditorActiveSheet.NONE,
    val pendingAudioCutPrompt: PendingAudioCutPrompt? = null,
    val detectedBpm: Float = 0f,
    val cachedOnsets: List<BeatOnset> = emptyList(),
    val beatSensitivity: Float = 0.50f,
    val beatApplyMode: BeatApplyMode = BeatApplyMode.REPLACE,
    val beatRangeStartFrame: Long? = null,
    val beatRangeEndFrame: Long? = null,
    val beatMarkerFrames: List<Long> = emptyList(),
    val tapSyncHistory: List<Long> = emptyList(),
    val waveformPeaks: List<Float> = emptyList(),
    val importedClips: List<ClipRef> = emptyList(),
    val hapticsEnabled: Boolean = true,
    val errorMessage: String? = null,
) {
    val fpsInt: Int
        get() = if (project?.fps == Fps.FPS30) 30 else 60

    val canvasWidth: Int
        get() = 1080

    val canvasHeight: Int
        get() = if (project?.aspectRatio == AspectRatio.RATIO4X5) 1350 else 1440

    val hasAudio: Boolean
        get() = !project?.audioUri.isNullOrBlank()

    val slotAtPlayhead: TimelineSlot?
        get() = project?.slots?.firstOrNull { currentFrame in it.startFrame until it.endFrame }
            ?: project?.slots?.firstOrNull { it.id == selectedSlotId }
            ?: project?.slots?.firstOrNull()

    val explicitSelectedSlot: TimelineSlot?
        get() = explicitSelectedSlotId?.let { id -> project?.slots?.firstOrNull { it.id == id } }

    val selectedSlot: TimelineSlot?
        get() = explicitSelectedSlot ?: slotAtPlayhead

    val activeRepeatBox: ClipBox?
        get() {
            val boxes = project?.boxes ?: return null
            if (boxes.isEmpty()) return null
            lastActiveBoxId?.let { id ->
                boxes.firstOrNull { it.id == id }?.let { return it }
            }
            return boxes.lastOrNull()
        }

    val activeWinnerSourceBox: ClipBox?
        get() {
            val proj = project ?: return null
            if (proj.boxes.isEmpty()) return null
            val slot = selectedSlot
            if (slot != null) {
                val idx = proj.slots.indexOfFirst { it.id == slot.id }
                if (idx >= 0) {
                    // Prefer the nearest preceding BoxSplit first so overridden winners never return a stale box.
                    for (i in idx downTo 0) {
                        val k = proj.slots[i].kind
                        if (k is SlotKind.BoxSplit) {
                            proj.boxes.firstOrNull { it.id == k.boxId }?.let { return it }
                        }
                    }
                    for (i in idx downTo 0) {
                        val k = proj.slots[i].kind
                        if (k is SlotKind.Winner) {
                            proj.boxes.firstOrNull { it.id == k.inheritedFromBoxId }?.let { return it }
                        }
                    }
                }
            }
            return activeRepeatBox
        }

    val isPlayheadOnBeat: Boolean
        get() = hasAudio && beatMarkerFrames.any { abs(it - currentFrame) <= 3L }

    val effectiveAudioSegments: List<AudioSegment>
        get() {
            val proj = project ?: return emptyList()
            if (proj.audioUri.isNullOrBlank()) return emptyList()
            if (proj.audioSegments.isNotEmpty()) return proj.audioSegments
            val frames = totalFrames.coerceAtLeast(1L)
            val durUs = proj.audioDurationUs.takeIf { it > 0L }
                ?: (frames * 1_000_000L / fpsInt.coerceAtLeast(1))
            return listOf(
                AudioSegment(
                    id = "aud-0",
                    startFrame = 0L,
                    endFrame = frames,
                    sourceStartUs = 0L,
                    sourceEndUs = durUs.coerceAtLeast(1L),
                    volume = 1.0f,
                    muted = false,
                )
            )
        }

    val selectedAudioSegment: AudioSegment?
        get() = selectedAudioSegmentId?.let { id -> effectiveAudioSegments.firstOrNull { it.id == id } }

    val remainingUnfilledFrames: Long
        get() {
            val lastEnd = project?.slots?.lastOrNull()?.endFrame ?: 0L
            return (totalFrames - lastEnd).coerceAtLeast(0L)
        }

    val hasUnfilledBeatSpace: Boolean
        get() = hasAudio && remainingUnfilledFrames > 0L
}

private fun computeImportedClips(project: ProjectState?): List<ClipRef> {
    val proj = project ?: return emptyList()
    val byUri = LinkedHashMap<String, ClipRef>()
    proj.importedClips.forEach { clip ->
        if (clip.uri.isNotBlank()) byUri.putIfAbsent(clip.uri, clip)
    }
    proj.boxes.asReversed().forEach { box ->
        if (box.clipA.uri.isNotBlank()) byUri.putIfAbsent(box.clipA.uri, box.clipA)
        if (box.clipB.uri.isNotBlank()) byUri.putIfAbsent(box.clipB.uri, box.clipB)
    }
    proj.slots.asReversed().forEach { slot ->
        when (val k = slot.kind) {
            is SlotKind.Winner -> {
                val override = k.overrideClip
                if (override != null && override.uri.isNotBlank()) {
                    byUri.putIfAbsent(override.uri, override)
                }
            }
            is SlotKind.Clip -> {
                if (k.clip.uri.isNotBlank()) byUri.putIfAbsent(k.clip.uri, k.clip)
            }
            is SlotKind.BoxSplit -> Unit
        }
    }
    return byUri.values.toList()
}

sealed interface EditorUiEvent {
    data class LoadProject(val projectId: String) : EditorUiEvent
    data object TogglePlayback : EditorUiEvent
    data object PausePlayback : EditorUiEvent
    data class SetScrubbing(val isScrubbing: Boolean) : EditorUiEvent
    data class ScrubToFrame(val frame: Long) : EditorUiEvent
    data class AdvancePlaybackFrame(val frame: Long) : EditorUiEvent
    data class NudgeFrame(val delta: Long) : EditorUiEvent
    data class JumpKick(val direction: Int) : EditorUiEvent
    data object ToggleBeatAtPlayhead : EditorUiEvent
    data object ToggleGrid : EditorUiEvent
    data object ToggleSnap : EditorUiEvent
    data class ChangeTimelineZoom(val delta: Float) : EditorUiEvent
    data class SetTimelineZoom(val zoom: Float) : EditorUiEvent
    data object Undo : EditorUiEvent
    data object Redo : EditorUiEvent
    data object SplitAtPlayhead : EditorUiEvent
    data class TrimSlotRipple(
        val slotId: String,
        val trimStart: Boolean,
        val deltaFrames: Long,
    ) : EditorUiEvent
    data class TrimSlotRoll(
        val leftSlotId: String,
        val newBoundaryFrame: Long,
    ) : EditorUiEvent
    data object DuplicateSelectedSlot : EditorUiEvent
    data object DeleteSelectedSlot : EditorUiEvent
    data object ToggleTrimMode : EditorUiEvent
    data object ToggleMoveBeatsOnRipple : EditorUiEvent
    data class ResolvePendingAudioCutPrompt(val cutOnBeats: Boolean) : EditorUiEvent
    data class AddFreeClip(val clip: ClipRef) : EditorUiEvent
    data class ReplaceFreeClip(val slotId: String, val clip: ClipRef) : EditorUiEvent
    data class UpdateClipTrimSpeed(
        val slotId: String,
        val slipFrame: Long,
        val speed: Float,
        val speedRamp: SpeedRamp = SpeedRampMath.EMPTY_RAMP,
    ) : EditorUiEvent
    data class UpdateClipCrop(val slotId: String, val crop: CropTransform) : EditorUiEvent
    data class ResetClipCrop(val slotId: String) : EditorUiEvent
    data class SelectSlot(val slotId: String?) : EditorUiEvent
    data object ClearSlotSelection : EditorUiEvent
    data class OpenSheet(val sheet: EditorActiveSheet) : EditorUiEvent
    data object DismissSheet : EditorUiEvent
    data class SetTapSyncBarOpen(val open: Boolean) : EditorUiEvent
    data class ReportError(val message: String) : EditorUiEvent

    // Sync events
    data class AnalyzeAudioPcm(
        val audioUri: String,
        val isAacCompatible: Boolean,
        val monoSamples: List<Float>,
        val sampleRate: Int,
        val durationUs: Long,
        val displayName: String? = null,
    ) : EditorUiEvent

    data class AnalyzeAudioPcmBytes(
        val audioUri: String,
        val isAacCompatible: Boolean,
        val pcmI16Le: ByteArray,
        val sampleRate: Int,
        val durationUs: Long,
        val displayName: String? = null,
        val startOffsetUs: Long = 0L,
        val precomputedWaveformPeaks: List<Float> = emptyList(),
    ) : EditorUiEvent {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is AnalyzeAudioPcmBytes) return false
            return audioUri == other.audioUri &&
                isAacCompatible == other.isAacCompatible &&
                pcmI16Le.contentEquals(other.pcmI16Le) &&
                sampleRate == other.sampleRate &&
                durationUs == other.durationUs &&
                displayName == other.displayName &&
                startOffsetUs == other.startOffsetUs &&
                precomputedWaveformPeaks == other.precomputedWaveformPeaks
        }

        override fun hashCode(): Int {
            var result = audioUri.hashCode()
            result = 31 * result + isAacCompatible.hashCode()
            result = 31 * result + pcmI16Le.contentHashCode()
            result = 31 * result + sampleRate
            result = 31 * result + durationUs.hashCode()
            result = 31 * result + (displayName?.hashCode() ?: 0)
            result = 31 * result + startOffsetUs.hashCode()
            result = 31 * result + precomputedWaveformPeaks.hashCode()
            return result
        }
    }

    data class UpdateBeatSensitivity(val sensitivity: Float) : EditorUiEvent
    data object CommitBeatSensitivity : EditorUiEvent
    data class SetBeatApplyMode(val mode: BeatApplyMode) : EditorUiEvent
    data class SetBeatRange(val startFrame: Long?, val endFrame: Long?) : EditorUiEvent
    data class ImportBeatBytes(val fileName: String, val bytes: ByteArray) : EditorUiEvent {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is ImportBeatBytes) return false
            return fileName == other.fileName && bytes.contentEquals(other.bytes)
        }

        override fun hashCode(): Int = 31 * fileName.hashCode() + bytes.contentHashCode()
    }
    data object TapSyncAtCurrentFrame : EditorUiEvent
    data object UndoLastTapSync : EditorUiEvent
    data class NudgeBeatMarker(val markerFrame: Long, val deltaFrames: Long) : EditorUiEvent
    data class RemoveBeatMarker(val markerFrame: Long) : EditorUiEvent
    data object ClearBeatMarkers : EditorUiEvent

    // Caixas (exclusively Top/Bottom 50%/50%) & Winner events
    data class CreateBox(
        val name: String,
        val clipA: ClipRef,
        val clipB: ClipRef,
    ) : EditorUiEvent
    data class ReplaceBoxClip(val boxId: String, val side: BoxSide, val clip: ClipRef) : EditorUiEvent
    data class UpdateBoxClipTrimSpeed(
        val boxId: String,
        val side: BoxSide,
        val slipFrame: Long,
        val speed: Float,
        val cropY: Float,
        val cropX: Float = 0f,
        val scale: Float? = null,
        val speedRamp: SpeedRamp = SpeedRampMath.EMPTY_RAMP,
    ) : EditorUiEvent
    data class UpdateBoxCrop(
        val boxId: String,
        val side: BoxSide,
        val cropX: Float,
        val cropY: Float,
        val scale: Float? = null,
    ) : EditorUiEvent
    data class ResetBoxCrop(val boxId: String) : EditorUiEvent
    data class RenameBox(val boxId: String, val newName: String) : EditorUiEvent
    data class ToggleBoxFavorite(val boxId: String) : EditorUiEvent
    data class DuplicateBox(val boxId: String) : EditorUiEvent
    data class InvertBoxSides(val boxId: String) : EditorUiEvent
    data class DeleteBox(val boxId: String) : EditorUiEvent
    data class AssignBoxToSlot(val slotId: String, val boxId: String) : EditorUiEvent
    data class UseBoxHere(val boxId: String) : EditorUiEvent
    data class AssignWinnerToSlot(
        val slotId: String,
        val side: BoxSide,
        val sourceBoxId: String? = null,
    ) : EditorUiEvent
    data class AppendNextBeatSlotWithBox(val boxId: String) : EditorUiEvent
    data class AppendNextBeatSlotWithWinner(
        val side: BoxSide,
        val sourceBoxId: String? = null,
    ) : EditorUiEvent
    data class FillRemainingBeatsWithBox(val boxId: String) : EditorUiEvent
    data class ApplySavedCombo(val slotId: String, val comboId: String) : EditorUiEvent
    data class SelectAudioSegment(val segmentId: String?) : EditorUiEvent
    data object SplitAudioAtPlayhead : EditorUiEvent
    data class DeleteAudioSegmentRipple(val segmentId: String) : EditorUiEvent
    data class ToggleAudioSegmentMute(val segmentId: String) : EditorUiEvent
    data class TrimAudioSegmentRipple(
        val segmentId: String,
        val trimStart: Boolean,
        val deltaFrames: Long,
    ) : EditorUiEvent
    data class OverrideWinnerClip(val slotId: String, val clip: ClipRef) : EditorUiEvent
    data class ClearWinnerOverride(val slotId: String) : EditorUiEvent
    data class UpdateWinnerCrop(val slotId: String, val crop: CropTransform) : EditorUiEvent
    data class ResetWinnerCrop(val slotId: String) : EditorUiEvent
    data class UpdateWinnerTrimSpeed(
        val slotId: String,
        val slipFrame: Long,
        val speed: Float,
        val speedRamp: SpeedRamp = SpeedRampMath.EMPTY_RAMP,
    ) : EditorUiEvent
    data class SetProjectAudioVolume(val volume: Float) : EditorUiEvent
    data object ToggleProjectAudioMute : EditorUiEvent
    data object ToggleSelectedSlotMute : EditorUiEvent
    data class SetSelectedSlotVolume(val volume: Float) : EditorUiEvent
    data class ToggleBoxSideMute(val boxId: String, val side: BoxSide) : EditorUiEvent
    data object RequestExport : EditorUiEvent
}

sealed interface EditorUiEffect {
    data object TriggerHapticTick : EditorUiEffect
    data class ShowMessage(val message: String) : EditorUiEffect
    data class StartExport(val project: ProjectState) : EditorUiEffect
}

class EditorViewModel(
    private val projectRepository: ProjectRepository,
    private val settingsRepository: SettingsRepository,
    private val coreBridge: CoreBridge,
    private val waveformBucketCount: Int = 240,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    private val _state = MutableStateFlow(
        EditorUiState(hapticsEnabled = settingsRepository.settings.value.hapticFeedbackEnabled)
    )
    val state: StateFlow<EditorUiState> = _state.asStateFlow()

    /**
     * Dedicated 60 Hz playhead stream decoupled from [EditorUiState] so playback and inertial
     * scrubbing never trigger full-screen recomposition of the editor scaffold.
     */
    private val _playheadFrame = MutableStateFlow(0L)
    val playheadFrame: StateFlow<Long> = _playheadFrame.asStateFlow()

    private val _effects = Channel<EditorUiEffect>(Channel.BUFFERED)
    val effects: Flow<EditorUiEffect> = _effects.receiveAsFlow()

    private data class AudioAnalysisCacheEntry(
        val cachedOnsets: List<BeatOnset>,
        val waveformPeaks: List<Float>,
    )

    private val audioAnalysisCache = LinkedHashMap<String, AudioAnalysisCacheEntry>(4, 0.75f, true)
    private val undoStack = ArrayDeque<ProjectState>()
    private val redoStack = ArrayDeque<ProjectState>()
    private var sensitivityDragStartProject: ProjectState? = null
    private var loadProjectJob: Job? = null
    private var audioAnalysisJob: Job? = null
    private var beatImportJob: Job? = null
    private var saveJob: Job? = null

    init {
        viewModelScope.launch {
            settingsRepository.settings.collect { appSettings ->
                _state.update { s ->
                    if (s.hapticsEnabled == appSettings.hapticFeedbackEnabled) s
                    else s.copy(hapticsEnabled = appSettings.hapticFeedbackEnabled)
                }
            }
        }
    }

    fun computeSplitGeometry(): BoxSplitGeometry {
        val current = _state.value
        return coreBridge.computeBoxSplitRects(current.canvasWidth, current.canvasHeight)
    }

    fun onEvent(event: EditorUiEvent) {
        when (event) {
            is EditorUiEvent.LoadProject -> loadProject(event.projectId)
            EditorUiEvent.TogglePlayback -> _state.update {
                val nextPlaying = !it.isPlaying
                it.copy(
                    isPlaying = nextPlaying,
                    explicitSelectedSlotId = if (nextPlaying) null else it.explicitSelectedSlotId,
                    selectedAudioSegmentId = if (nextPlaying) null else it.selectedAudioSegmentId,
                )
            }
            EditorUiEvent.PausePlayback -> _state.update { it.copy(isPlaying = false) }
            is EditorUiEvent.SetScrubbing -> {
                _state.update {
                    it.copy(
                        isScrubbing = event.isScrubbing,
                        isPlaying = if (event.isScrubbing) false else it.isPlaying,
                        currentFrame = if (!event.isScrubbing) _playheadFrame.value else it.currentFrame,
                    )
                }
            }
            is EditorUiEvent.ScrubToFrame -> scrubToFrame(event.frame, allowHaptics = true, syncStateFrame = false)
            is EditorUiEvent.AdvancePlaybackFrame -> scrubToFrame(event.frame, allowHaptics = false, syncStateFrame = false)
            is EditorUiEvent.NudgeFrame -> scrubToFrame(_playheadFrame.value + event.delta, allowHaptics = true, syncStateFrame = true)
            is EditorUiEvent.JumpKick -> jumpKick(event.direction)
            EditorUiEvent.ToggleBeatAtPlayhead -> toggleBeatAtPlayhead()
            EditorUiEvent.ToggleGrid -> _state.update { it.copy(showGrid = !it.showGrid) }
            EditorUiEvent.ToggleSnap -> _state.update { it.copy(snapEnabled = !it.snapEnabled) }
            is EditorUiEvent.ChangeTimelineZoom -> _state.update {
                it.copy(timelineZoom = (it.timelineZoom + event.delta).coerceIn(0.25f, 8.0f))
            }
            is EditorUiEvent.SetTimelineZoom -> _state.update {
                it.copy(timelineZoom = event.zoom.takeIf { z -> z.isFinite() }?.coerceIn(0.25f, 8.0f) ?: it.timelineZoom)
            }
            EditorUiEvent.Undo -> performUndo()
            EditorUiEvent.Redo -> performRedo()
            EditorUiEvent.SplitAtPlayhead -> splitAtPlayhead()
            is EditorUiEvent.TrimSlotRipple -> trimSlotRipple(event.slotId, event.trimStart, event.deltaFrames)
            is EditorUiEvent.TrimSlotRoll -> trimSlotRoll(event.leftSlotId, event.newBoundaryFrame)
            EditorUiEvent.DuplicateSelectedSlot -> duplicateSelectedSlot()
            EditorUiEvent.DeleteSelectedSlot -> deleteSelectedSlot()
            EditorUiEvent.ToggleTrimMode -> _state.update {
                it.copy(
                    trimMode = if (it.trimMode == TimelineTrimMode.RIPPLE) {
                        TimelineTrimMode.ROLL
                    } else {
                        TimelineTrimMode.RIPPLE
                    }
                )
            }
            EditorUiEvent.ToggleMoveBeatsOnRipple -> _state.update {
                it.copy(moveBeatsOnRipple = !it.moveBeatsOnRipple)
            }
            is EditorUiEvent.ResolvePendingAudioCutPrompt -> resolvePendingAudioCutPrompt(event.cutOnBeats)
            is EditorUiEvent.AddFreeClip -> addFreeClip(event.clip)
            is EditorUiEvent.ReplaceFreeClip -> replaceFreeClip(event.slotId, event.clip)
            is EditorUiEvent.UpdateClipTrimSpeed -> updateClipTrimSpeed(event)
            is EditorUiEvent.UpdateClipCrop -> updateClipCrop(event.slotId, event.crop, propagateForward = true)
            is EditorUiEvent.ResetClipCrop -> updateClipCrop(event.slotId, CropTransform(1f, 0f, 0f), propagateForward = false)
            is EditorUiEvent.SelectSlot -> selectSlot(event.slotId)
            EditorUiEvent.ClearSlotSelection -> selectSlot(null)
            is EditorUiEvent.OpenSheet -> _state.update {
                it.copy(
                    activeSheet = event.sheet,
                    isTapSyncBarOpen = false,
                    explicitSelectedSlotId = null,
                )
            }
            EditorUiEvent.DismissSheet -> _state.update { it.copy(activeSheet = EditorActiveSheet.NONE) }
            is EditorUiEvent.SetTapSyncBarOpen -> {
                if (event.open && !requireAudioPresent()) return
                _state.update {
                    it.copy(
                        isTapSyncBarOpen = event.open,
                        activeSheet = if (event.open) EditorActiveSheet.NONE else it.activeSheet,
                    )
                }
            }
            is EditorUiEvent.ReportError -> emitEffect(EditorUiEffect.ShowMessage(event.message))
            is EditorUiEvent.AnalyzeAudioPcm -> analyzeAudioFloats(event)
            is EditorUiEvent.AnalyzeAudioPcmBytes -> analyzeAudioBytes(event)
            is EditorUiEvent.UpdateBeatSensitivity -> updateBeatSensitivity(event.sensitivity)
            EditorUiEvent.CommitBeatSensitivity -> commitBeatSensitivity()
            is EditorUiEvent.SetBeatApplyMode -> _state.update { it.copy(beatApplyMode = event.mode) }
            is EditorUiEvent.SetBeatRange -> _state.update {
                it.copy(
                    beatRangeStartFrame = event.startFrame,
                    beatRangeEndFrame = event.endFrame,
                )
            }
            is EditorUiEvent.ImportBeatBytes -> importBeatFile(event.fileName, event.bytes)
            EditorUiEvent.TapSyncAtCurrentFrame -> tapSyncAtCurrentFrame()
            EditorUiEvent.UndoLastTapSync -> undoLastTapSync()
            is EditorUiEvent.NudgeBeatMarker -> nudgeBeatMarker(event.markerFrame, event.deltaFrames)
            is EditorUiEvent.RemoveBeatMarker -> removeBeatMarker(event.markerFrame)
            EditorUiEvent.ClearBeatMarkers -> clearBeatMarkers()
            is EditorUiEvent.CreateBox -> createBox(event)
            is EditorUiEvent.ReplaceBoxClip -> replaceBoxClip(event.boxId, event.side, event.clip)
            is EditorUiEvent.UpdateBoxClipTrimSpeed -> updateBoxClipTrimSpeed(event)
            is EditorUiEvent.UpdateBoxCrop -> updateBoxCrop(event)
            is EditorUiEvent.ResetBoxCrop -> resetBoxCrop(event.boxId)
            is EditorUiEvent.RenameBox -> renameBox(event.boxId, event.newName)
            is EditorUiEvent.ToggleBoxFavorite -> toggleBoxFavorite(event.boxId)
            is EditorUiEvent.DuplicateBox -> duplicateBox(event.boxId)
            is EditorUiEvent.InvertBoxSides -> invertBoxSides(event.boxId)
            is EditorUiEvent.DeleteBox -> deleteBox(event.boxId)
            is EditorUiEvent.AssignBoxToSlot -> assignBoxToSlot(event.slotId, event.boxId)
            is EditorUiEvent.UseBoxHere -> useBoxHere(event.boxId)
            is EditorUiEvent.AssignWinnerToSlot -> assignWinner(event.slotId, event.side, event.sourceBoxId)
            is EditorUiEvent.AppendNextBeatSlotWithBox -> appendNextBeatSlotWithBox(event.boxId)
            is EditorUiEvent.AppendNextBeatSlotWithWinner -> appendNextBeatSlotWithWinner(event.side, event.sourceBoxId)
            is EditorUiEvent.FillRemainingBeatsWithBox -> fillRemainingBeatsWithBox(event.boxId)
            is EditorUiEvent.ApplySavedCombo -> applySavedCombo(event.slotId, event.comboId)
            is EditorUiEvent.SelectAudioSegment -> selectAudioSegment(event.segmentId)
            EditorUiEvent.SplitAudioAtPlayhead -> splitAudioAtPlayhead()
            is EditorUiEvent.DeleteAudioSegmentRipple -> deleteAudioSegmentRipple(event.segmentId)
            is EditorUiEvent.ToggleAudioSegmentMute -> toggleAudioSegmentMute(event.segmentId)
            is EditorUiEvent.TrimAudioSegmentRipple -> trimAudioSegmentRipple(
                event.segmentId,
                event.trimStart,
                event.deltaFrames,
            )
            is EditorUiEvent.OverrideWinnerClip -> overrideWinnerClip(event.slotId, event.clip)
            is EditorUiEvent.ClearWinnerOverride -> clearWinnerOverride(event.slotId)
            is EditorUiEvent.UpdateWinnerCrop -> updateWinnerCrop(event.slotId, event.crop, propagateForward = true)
            is EditorUiEvent.ResetWinnerCrop -> updateWinnerCrop(event.slotId, CropTransform(1f, 0f, 0f), propagateForward = false)
            is EditorUiEvent.UpdateWinnerTrimSpeed -> updateWinnerTrimSpeed(event)
            is EditorUiEvent.SetProjectAudioVolume -> setProjectAudioVolume(event.volume)
            EditorUiEvent.ToggleProjectAudioMute -> toggleProjectAudioMute()
            EditorUiEvent.ToggleSelectedSlotMute -> toggleSelectedSlotMute()
            is EditorUiEvent.SetSelectedSlotVolume -> setSelectedSlotVolume(event.volume)
            is EditorUiEvent.ToggleBoxSideMute -> toggleBoxSideMute(event.boxId, event.side)
            EditorUiEvent.RequestExport -> requestExport()
        }
    }

    private fun requireAudioPresent(): Boolean {
        if (_state.value.hasAudio) return true
        emitEffect(EditorUiEffect.ShowMessage("Adicione um áudio primeiro para marcar batidas."))
        return false
    }

    private fun selectSlot(slotId: String?) {
        // Explicit click toggles selection; preserve lastActiveBoxId so "+ -> Repetir" stays intact.
        _state.update { s ->
            val nextExplicit = when {
                slotId == null -> null
                s.explicitSelectedSlotId == slotId -> null
                else -> slotId
            }
            s.copy(
                explicitSelectedSlotId = nextExplicit,
                selectedSlotId = nextExplicit ?: s.selectedSlotId,
                selectedAudioSegmentId = if (nextExplicit != null) null else s.selectedAudioSegmentId,
            )
        }
    }

    private fun selectAudioSegment(segmentId: String?) {
        _state.update { it.copy(selectedAudioSegmentId = segmentId) }
    }

    private fun cacheAudioAnalysis(project: ProjectState) {
        val uri = project.audioUri?.takeIf { it.isNotBlank() } ?: return
        if (project.cachedOnsets.isEmpty() && project.waveformPeaks.isEmpty()) return
        audioAnalysisCache[uri] = AudioAnalysisCacheEntry(
            cachedOnsets = project.cachedOnsets,
            waveformPeaks = project.waveformPeaks,
        )
        while (audioAnalysisCache.size > 3) {
            val eldest = audioAnalysisCache.entries.firstOrNull()?.key ?: break
            audioAnalysisCache.remove(eldest)
        }
    }

    private fun stripForUndo(project: ProjectState): ProjectState {
        cacheAudioAnalysis(project)
        return project.copy(cachedOnsets = emptyList(), waveformPeaks = emptyList())
    }

    private fun rehydrateFromCache(project: ProjectState): ProjectState {
        val uri = project.audioUri?.takeIf { it.isNotBlank() } ?: return project
        val cached = audioAnalysisCache[uri] ?: return project
        val onsets = project.cachedOnsets.ifEmpty { cached.cachedOnsets }
        val peaks = project.waveformPeaks.ifEmpty { cached.waveformPeaks }
        return if (onsets === project.cachedOnsets && peaks === project.waveformPeaks) {
            project
        } else {
            project.copy(cachedOnsets = onsets, waveformPeaks = peaks)
        }
    }

    private fun pushUndoSnapshot(project: ProjectState) {
        if (undoStack.size >= 30) {
            undoStack.removeFirst()
        }
        undoStack.addLast(stripForUndo(project))
        redoStack.clear()
    }

    private fun performUndo() {
        val rawPrevious = undoStack.removeLastOrNull()
        if (rawPrevious == null) {
            emitEffect(EditorUiEffect.ShowMessage("Nada para desfazer."))
            return
        }
        val previous = rehydrateFromCache(rawPrevious)
        _state.value.project?.let { current ->
            if (redoStack.size >= 30) redoStack.removeFirst()
            redoStack.addLast(stripForUndo(current))
        }
        val audioEnd = previous.audioSegments.lastOrNull()?.endFrame ?: 0L
        val slotEnd = previous.slots.lastOrNull()?.endFrame ?: 0L
        val totalFrames = maxOf(audioEnd, slotEnd).takeIf { it > 0L }?.coerceAtLeast(60L)
            ?: _state.value.totalFrames
        val markers = if (!previous.audioUri.isNullOrBlank()) previous.beatMarkerFrames else emptyList()
        _playheadFrame.value = _playheadFrame.value.coerceIn(0L, (totalFrames - 1L).coerceAtLeast(0L))
        persistAndPublish(previous, debounce = false, recordUndo = false) { s ->
            val audioDisplay = previous.audioUri?.let { uri ->
                if (uri == s.project?.audioUri) s.audioDisplayName
                else sanitizeAudioDisplayName(previous.audioDisplayName ?: uri)
            }
            s.copy(
                currentFrame = _playheadFrame.value,
                totalFrames = totalFrames,
                beatMarkerFrames = markers,
                waveformPeaks = if (!previous.audioUri.isNullOrBlank()) previous.waveformPeaks else emptyList(),
                cachedOnsets = if (!previous.audioUri.isNullOrBlank()) previous.cachedOnsets else emptyList(),
                detectedBpm = if (!previous.audioUri.isNullOrBlank()) previous.detectedBpm else 0f,
                audioDisplayName = audioDisplay,
                selectedSlotId = previous.slots.firstOrNull { it.id == s.selectedSlotId }?.id
                    ?: previous.slots.firstOrNull()?.id,
                explicitSelectedSlotId = previous.slots.firstOrNull { it.id == s.explicitSelectedSlotId }?.id,
                selectedAudioSegmentId = previous.audioSegments.firstOrNull { it.id == s.selectedAudioSegmentId }?.id,
                lastActiveBoxId = previous.boxes.firstOrNull { it.id == s.lastActiveBoxId }?.id
                    ?: previous.boxes.lastOrNull()?.id,
                canUndo = undoStack.isNotEmpty(),
                canRedo = redoStack.isNotEmpty(),
            )
        }
    }

    private fun performRedo() {
        val rawNext = redoStack.removeLastOrNull()
        if (rawNext == null) {
            emitEffect(EditorUiEffect.ShowMessage("Nada para refazer."))
            return
        }
        val next = rehydrateFromCache(rawNext)
        _state.value.project?.let { current ->
            if (undoStack.size >= 30) undoStack.removeFirst()
            undoStack.addLast(stripForUndo(current))
        }
        val audioEnd = next.audioSegments.lastOrNull()?.endFrame ?: 0L
        val slotEnd = next.slots.lastOrNull()?.endFrame ?: 0L
        val totalFrames = maxOf(audioEnd, slotEnd).takeIf { it > 0L }?.coerceAtLeast(60L)
            ?: _state.value.totalFrames
        val markers = if (!next.audioUri.isNullOrBlank()) next.beatMarkerFrames else emptyList()
        _playheadFrame.value = _playheadFrame.value.coerceIn(0L, (totalFrames - 1L).coerceAtLeast(0L))
        persistAndPublish(next, debounce = false, recordUndo = false) { s ->
            val audioDisplay = next.audioUri?.let { uri ->
                if (uri == s.project?.audioUri) s.audioDisplayName
                else sanitizeAudioDisplayName(next.audioDisplayName ?: uri)
            }
            s.copy(
                currentFrame = _playheadFrame.value,
                totalFrames = totalFrames,
                beatMarkerFrames = markers,
                waveformPeaks = if (!next.audioUri.isNullOrBlank()) next.waveformPeaks else emptyList(),
                cachedOnsets = if (!next.audioUri.isNullOrBlank()) next.cachedOnsets else emptyList(),
                detectedBpm = if (!next.audioUri.isNullOrBlank()) next.detectedBpm else 0f,
                audioDisplayName = audioDisplay,
                selectedSlotId = next.slots.firstOrNull { it.id == s.selectedSlotId }?.id
                    ?: next.slots.firstOrNull()?.id,
                explicitSelectedSlotId = next.slots.firstOrNull { it.id == s.explicitSelectedSlotId }?.id,
                selectedAudioSegmentId = next.audioSegments.firstOrNull { it.id == s.selectedAudioSegmentId }?.id,
                lastActiveBoxId = next.boxes.firstOrNull { it.id == s.lastActiveBoxId }?.id
                    ?: next.boxes.lastOrNull()?.id,
                canUndo = undoStack.isNotEmpty(),
                canRedo = redoStack.isNotEmpty(),
            )
        }
    }

    private fun loadProject(projectId: String) {
        val current = _state.value
        if (current.project?.id == projectId && !current.isLoading && current.errorMessage == null) {
            return
        }
        // #7: Flush any pending debounced project save before switching projects so edits aren't lost.
        val pendingToFlush = if (saveJob?.isActive == true) _state.value.project else null
        loadProjectJob?.cancel()
        audioAnalysisJob?.cancel()
        beatImportJob?.cancel()
        saveJob?.cancel()
        if (pendingToFlush != null) {
            viewModelScope.launch(kotlinx.coroutines.NonCancellable) {
                runCatching { projectRepository.saveProject(pendingToFlush) }
            }
        }
        audioAnalysisCache.clear()
        undoStack.clear()
        redoStack.clear()
        sensitivityDragStartProject = null
        _playheadFrame.value = 0L
        loadProjectJob = viewModelScope.launch {
            _state.update {
                EditorUiState(
                    isLoading = true,
                    hapticsEnabled = settingsRepository.settings.value.hapticFeedbackEnabled,
                )
            }
            val loaded = runCatching { projectRepository.getProject(projectId) }.getOrNull()
            if (loaded == null) {
                _state.update { it.copy(isLoading = false, errorMessage = "Projeto não encontrado.") }
                return@launch
            }
            val hasAudio = !loaded.audioUri.isNullOrBlank()
            val audioEnd = loaded.audioSegments.lastOrNull()?.endFrame ?: 0L
            val slotEnd = loaded.slots.lastOrNull()?.endFrame ?: 0L
            val totalFrames = maxOf(audioEnd, slotEnd).takeIf { it > 0L }?.coerceAtLeast(60L)
                ?: ((loaded.beatMarkerFrames.maxOrNull() ?: 540L) + 60L).coerceAtLeast(600L)
            val markers = if (!hasAudio) {
                emptyList()
            } else if (loaded.beatMarkerFrames.isNotEmpty()) {
                loaded.beatMarkerFrames
            } else {
                loaded.slots.drop(1).map { it.startFrame }
            }
            cacheAudioAnalysis(loaded)
            _state.update {
                EditorUiState(
                    project = loaded,
                    isLoading = false,
                    currentFrame = 0L,
                    totalFrames = totalFrames,
                    isPlaying = false,
                    isScrubbing = false,
                    isTapSyncBarOpen = false,
                    showGrid = false,
                    snapEnabled = true,
                    timelineZoom = 1.0f,
                    trimMode = if (markers.isNotEmpty()) TimelineTrimMode.ROLL else TimelineTrimMode.RIPPLE,
                    moveBeatsOnRipple = false,
                    canUndo = false,
                    canRedo = false,
                    activeSheet = EditorActiveSheet.NONE,
                    pendingAudioCutPrompt = null,
                    detectedBpm = loaded.detectedBpm,
                    cachedOnsets = loaded.cachedOnsets,
                    beatSensitivity = loaded.beatSensitivity.coerceIn(0f, 1f),
                    beatApplyMode = BeatApplyMode.REPLACE,
                    beatRangeStartFrame = null,
                    beatRangeEndFrame = null,
                    beatMarkerFrames = markers,
                    tapSyncHistory = emptyList(),
                    waveformPeaks = loaded.waveformPeaks,
                    importedClips = computeImportedClips(loaded),
                    selectedSlotId = loaded.slots.firstOrNull()?.id,
                    explicitSelectedSlotId = null,
                    lastActiveBoxId = loaded.boxes.lastOrNull()?.id,
                    audioDisplayName = loaded.audioUri?.let { uri ->
                        sanitizeAudioDisplayName(loaded.audioDisplayName ?: uri)
                    },
                    hapticsEnabled = settingsRepository.settings.value.hapticFeedbackEnabled,
                    errorMessage = null,
                )
            }
        }
    }

    private fun scrubToFrame(
        frame: Long,
        allowHaptics: Boolean,
        syncStateFrame: Boolean = false,
    ) {
        val current = _state.value
        val total = current.totalFrames.coerceAtLeast(1L)
        val clamped = frame.coerceIn(0L, total - 1L)
        _playheadFrame.value = clamped

        val hitMarker = allowHaptics && current.hasAudio && current.beatMarkerFrames.contains(clamped)
        val matchingSlotId = current.project?.slots?.firstOrNull {
            clamped in it.startFrame until it.endFrame
        }?.id

        // Only emit into EditorUiState when discrete slot selection changes or explicit sync requested,
        // completely eliminating 60 Hz full-screen Compose recomposition during playback and scrubbing.
        val nextSlotId = matchingSlotId ?: current.selectedSlotId
        if (nextSlotId != current.selectedSlotId || (syncStateFrame && current.currentFrame != clamped)) {
            _state.update { s ->
                s.copy(
                    currentFrame = if (syncStateFrame) clamped else s.currentFrame,
                    selectedSlotId = nextSlotId,
                )
            }
        }
        if (hitMarker && current.hapticsEnabled) {
            emitEffect(EditorUiEffect.TriggerHapticTick)
        }
    }

    private fun jumpKick(direction: Int) {
        val current = _state.value
        if (!requireAudioPresent()) return
        val markers = current.beatMarkerFrames
        val playhead = _playheadFrame.value
        val target = if (direction > 0) {
            markers.firstOrNull { it > playhead + 2L } ?: 0L
        } else {
            markers.lastOrNull { it < playhead - 2L } ?: 0L
        }
        scrubToFrame(target, allowHaptics = false, syncStateFrame = true)
        if (current.hapticsEnabled) {
            emitEffect(EditorUiEffect.TriggerHapticTick)
        }
    }

    private fun toggleBeatAtPlayhead() {
        if (!requireAudioPresent()) return
        val current = _state.value
        val project = current.project ?: return
        val frame = _playheadFrame.value
        if (frame <= 0L || frame >= current.totalFrames) {
            emitEffect(EditorUiEffect.ShowMessage("Posicione a agulha depois do início."))
            return
        }
        val nearby = current.beatMarkerFrames.firstOrNull { abs(it - frame) <= 3L }
        val nextMarkers = if (nearby != null) {
            current.beatMarkerFrames.filterNot { it == nearby }
        } else {
            (current.beatMarkerFrames + frame).distinct().sorted()
        }
        val updatedProject = rebuildProjectSlots(
            project = project.copy(beatMarkerFrames = nextMarkers),
            beatFrames = nextMarkers,
            totalFrames = current.totalFrames,
        )
        persistAndPublish(updatedProject, debounce = false) { s ->
            s.copy(
                currentFrame = frame,
                beatMarkerFrames = nextMarkers,
                selectedSlotId = updatedProject.slots.firstOrNull {
                    frame in it.startFrame until it.endFrame
                }?.id ?: s.selectedSlotId,
            )
        }
        if (current.hapticsEnabled) {
            emitEffect(EditorUiEffect.TriggerHapticTick)
        }
    }

    private fun nudgeBeatMarker(markerFrame: Long, deltaFrames: Long) {
        if (!requireAudioPresent()) return
        val current = _state.value
        val project = current.project ?: return
        val target = (markerFrame + deltaFrames).coerceIn(1L, (current.totalFrames - 1L).coerceAtLeast(1L))
        val nextMarkers = current.beatMarkerFrames
            .map { if (it == markerFrame) target else it }
            .distinct()
            .sorted()
        val updatedProject = rebuildProjectSlots(
            project = project.copy(beatMarkerFrames = nextMarkers),
            beatFrames = nextMarkers,
            totalFrames = current.totalFrames,
        )
        persistAndPublish(updatedProject, debounce = true) { s ->
            s.copy(beatMarkerFrames = nextMarkers)
        }
    }

    private fun removeBeatMarker(markerFrame: Long) {
        val current = _state.value
        val project = current.project ?: return
        val nextMarkers = current.beatMarkerFrames.filterNot { it == markerFrame }
        val updatedProject = rebuildProjectSlots(
            project = project.copy(beatMarkerFrames = nextMarkers),
            beatFrames = nextMarkers,
            totalFrames = current.totalFrames,
        )
        persistAndPublish(updatedProject, debounce = false) { s ->
            s.copy(
                beatMarkerFrames = nextMarkers,
                tapSyncHistory = s.tapSyncHistory.filterNot { it == markerFrame },
            )
        }
    }

    private fun clearBeatMarkers() {
        val current = _state.value
        val project = current.project ?: return
        val updatedProject = rebuildProjectSlots(
            project = project.copy(beatMarkerFrames = emptyList()),
            beatFrames = emptyList(),
            totalFrames = current.totalFrames,
        )
        persistAndPublish(updatedProject, debounce = false) { s ->
            s.copy(
                beatMarkerFrames = emptyList(),
                tapSyncHistory = emptyList(),
                currentFrame = 0L,
            )
        }
    }

    private fun analyzeAudioFloats(event: EditorUiEvent.AnalyzeAudioPcm) {
        val targetProjectId = _state.value.project?.id ?: return
        val fps = _state.value.fpsInt
        audioAnalysisJob?.cancel()
        audioAnalysisJob = viewModelScope.launch {
            runCatching {
                withContext(defaultDispatcher) {
                    val beats = coreBridge.detectBeatsPcm(event.monoSamples, event.sampleRate)
                    val peaks = coreBridge.computeWaveformPeaks(event.monoSamples, waveformBucketCount)
                    val totalFrames = coreBridge.snapUsToFrame(event.durationUs, fps).coerceAtLeast(fps.toLong())
                    Triple(beats, peaks, totalFrames)
                }
            }.onSuccess { (beats, peaks, totalFrames) ->
                val latestProject = _state.value.project
                if (latestProject == null || latestProject.id != targetProjectId) return@onSuccess
                applyAudioAnalysis(
                    currentProject = latestProject,
                    audioUri = event.audioUri,
                    displayName = event.displayName,
                    isAacCompatible = event.isAacCompatible,
                    beats = beats,
                    peaks = peaks,
                    totalFrames = totalFrames,
                    durationUs = event.durationUs,
                    fps = _state.value.fpsInt,
                )
            }.onFailure { err ->
                emitEffect(EditorUiEffect.ShowMessage("Erro na análise de áudio: ${err.message}"))
            }
        }
    }

    private fun analyzeAudioBytes(event: EditorUiEvent.AnalyzeAudioPcmBytes) {
        val targetProjectId = _state.value.project?.id ?: return
        val fps = _state.value.fpsInt
        audioAnalysisJob?.cancel()
        audioAnalysisJob = viewModelScope.launch {
            runCatching {
                withContext(defaultDispatcher) {
                    val beats = coreBridge.detectBeatsPcmI16BytesWithOffset(
                        pcmI16Le = event.pcmI16Le,
                        sampleRate = event.sampleRate,
                        startOffsetUs = event.startOffsetUs,
                    )
                    val peaks = if (event.precomputedWaveformPeaks.isNotEmpty()) {
                        event.precomputedWaveformPeaks
                    } else {
                        coreBridge.computeWaveformPeaksI16Bytes(event.pcmI16Le, waveformBucketCount)
                    }
                    val totalFrames = coreBridge.snapUsToFrame(event.durationUs, fps).coerceAtLeast(fps.toLong())
                    Triple(beats, peaks, totalFrames)
                }
            }.onSuccess { (beats, peaks, totalFrames) ->
                val latestProject = _state.value.project
                if (latestProject == null || latestProject.id != targetProjectId) return@onSuccess
                applyAudioAnalysis(
                    currentProject = latestProject,
                    audioUri = event.audioUri,
                    displayName = event.displayName,
                    isAacCompatible = event.isAacCompatible,
                    beats = beats,
                    peaks = peaks,
                    totalFrames = totalFrames,
                    durationUs = event.durationUs,
                    fps = _state.value.fpsInt,
                )
            }.onFailure { err ->
                emitEffect(EditorUiEffect.ShowMessage("Erro na análise de áudio: ${err.message}"))
            }
        }
    }

    private fun applyAudioAnalysis(
        currentProject: ProjectState,
        audioUri: String,
        displayName: String?,
        isAacCompatible: Boolean,
        beats: com.tenshieditor.core.BeatAnalysisResult,
        peaks: List<Float>,
        totalFrames: Long,
        durationUs: Long,
        fps: Int,
    ) {
        val currentState = _state.value
        val sensitivity = currentState.beatSensitivity
        val detectedMarkers = coreBridge.filterOnsetsBySensitivity(
            onsets = beats.onsets,
            sensitivity = sensitivity,
            fps = fps,
        )
        val sameAudioUri = currentState.hasAudio && currentProject.audioUri == audioUri
        val markers = if (sameAudioUri) {
            combineBeatMarkers(
                existing = currentState.beatMarkerFrames,
                incoming = detectedMarkers,
                mode = currentState.beatApplyMode,
                rangeStart = currentState.beatRangeStartFrame,
                rangeEnd = currentState.beatRangeEndFrame,
                fps = fps,
            )
        } else {
            detectedMarkers
        }
        val safeDurationUs = durationUs.takeIf { it > 0L }
            ?: (totalFrames * 1_000_000L / fps.coerceAtLeast(1))
        val initialSegments = if (sameAudioUri && currentProject.audioSegments.isNotEmpty()) {
            currentProject.audioSegments
        } else {
            listOf(
                AudioSegment(
                    id = "aud-0",
                    startFrame = 0L,
                    endFrame = totalFrames,
                    sourceStartUs = 0L,
                    sourceEndUs = safeDurationUs,
                    volume = 1.0f,
                    muted = false,
                )
            )
        }
        val baseProject = currentProject.copy(
            audioUri = audioUri,
            audioIsAacCompatible = isAacCompatible,
            audioDurationUs = safeDurationUs,
            audioSegments = initialSegments,
            beatMarkerFrames = markers,
            waveformPeaks = peaks,
            detectedBpm = beats.bpm,
            beatSensitivity = sensitivity,
            cachedOnsets = beats.onsets,
        )
        val hasExistingFreeEdits = currentProject.slots.any { it.kind is SlotKind.Clip } &&
            currentProject.audioUri.isNullOrBlank()
        val effectiveTotalFrames = if (hasExistingFreeEdits) {
            maxOf(totalFrames, currentProject.slots.lastOrNull()?.endFrame ?: totalFrames)
        } else {
            totalFrames
        }
        val updatedProject = if (hasExistingFreeEdits) {
            baseProject
        } else {
            rebuildProjectSlots(
                project = baseProject,
                beatFrames = markers,
                totalFrames = effectiveTotalFrames,
            )
        }
        persistAndPublish(updatedProject, debounce = false) { s ->
            s.copy(
                detectedBpm = beats.bpm,
                cachedOnsets = beats.onsets,
                beatMarkerFrames = markers,
                waveformPeaks = peaks,
                totalFrames = effectiveTotalFrames,
                selectedAudioSegmentId = null,
                trimMode = if (markers.isNotEmpty()) TimelineTrimMode.ROLL else s.trimMode,
                pendingAudioCutPrompt = if (hasExistingFreeEdits && markers.isNotEmpty()) {
                    PendingAudioCutPrompt(detectedBeatFrames = markers, totalFrames = effectiveTotalFrames)
                } else {
                    null
                },
                audioDisplayName = displayName?.takeIf { it.isNotBlank() }
                    ?: audioUri.substringAfterLast('/'),
                selectedSlotId = updatedProject.slots.firstOrNull()?.id ?: s.selectedSlotId,
            )
        }
        val msg = if (markers.isNotEmpty()) {
            "${markers.size} batidas detectadas (${beats.bpm.toInt()} BPM)."
        } else {
            "Áudio adicionado! Agora você pode marcar batidas."
        }
        emitEffect(EditorUiEffect.ShowMessage(msg))
    }

    private fun updateBeatSensitivity(sensitivity: Float) {
        if (!requireAudioPresent()) return
        val clamped = sensitivity.coerceIn(0f, 1f)
        val current = _state.value
        val project = current.project ?: return
        val onsets = current.cachedOnsets.ifEmpty { project.cachedOnsets }
        if (onsets.isEmpty()) {
            _state.update { it.copy(beatSensitivity = clamped) }
            return
        }
        if (sensitivityDragStartProject == null) {
            sensitivityDragStartProject = project
        }
        val filtered = runCatching {
            coreBridge.filterOnsetsBySensitivity(
                onsets = onsets,
                sensitivity = clamped,
                fps = current.fpsInt,
            )
        }.getOrElse {
            emitEffect(EditorUiEffect.ShowMessage("Falha ao filtrar batidas: ${it.message}"))
            return
        }
        val baseExisting = sensitivityDragStartProject?.beatMarkerFrames ?: current.beatMarkerFrames
        val markers = combineBeatMarkers(
            existing = baseExisting,
            incoming = filtered,
            mode = current.beatApplyMode,
            rangeStart = current.beatRangeStartFrame,
            rangeEnd = current.beatRangeEndFrame,
            fps = current.fpsInt,
        )
        val updatedProject = rebuildProjectSlots(
            project = project.copy(
                beatMarkerFrames = markers,
                beatSensitivity = clamped,
                cachedOnsets = onsets,
            ),
            beatFrames = markers,
            totalFrames = current.totalFrames,
        )
        // Do not spam undoStack while dragging; CommitBeatSensitivity records one atomic undo step.
        persistAndPublish(updatedProject, debounce = true, recordUndo = false) { s ->
            s.copy(
                beatSensitivity = clamped,
                cachedOnsets = onsets,
                beatMarkerFrames = markers,
            )
        }
    }

    private fun commitBeatSensitivity() {
        val before = sensitivityDragStartProject ?: return
        sensitivityDragStartProject = null
        val after = _state.value.project ?: return
        if (before != after) {
            pushUndoSnapshot(before)
            _state.update { it.copy(canUndo = undoStack.isNotEmpty(), canRedo = redoStack.isNotEmpty()) }
            saveJob?.cancel()
            saveJob = viewModelScope.launch {
                runCatching { projectRepository.saveProject(after) }
            }
        }
    }

    private fun combineBeatMarkers(
        existing: List<Long>,
        incoming: List<Long>,
        mode: BeatApplyMode,
        rangeStart: Long?,
        rangeEnd: Long?,
        fps: Int,
    ): List<Long> {
        val minGapFrames = kotlin.math.ceil(0.13 * fps.coerceAtLeast(1)).toLong().coerceAtLeast(2L)
        return when (mode) {
            BeatApplyMode.REPLACE -> incoming.distinct().sorted()
            BeatApplyMode.MERGE -> {
                val merged = existing.toMutableList()
                for (frame in incoming) {
                    if (merged.all { abs(it - frame) >= minGapFrames }) {
                        merged.add(frame)
                    }
                }
                merged.distinct().sorted()
            }
            BeatApplyMode.RANGE -> {
                val lo = minOf(rangeStart ?: 0L, rangeEnd ?: Long.MAX_VALUE)
                val hi = maxOf(rangeStart ?: 0L, rangeEnd ?: Long.MAX_VALUE)
                val outside = existing.filter { it < lo || it > hi }
                val inside = incoming.filter { it in lo..hi }
                (outside + inside).distinct().sorted()
            }
        }
    }

    private fun importBeatFile(fileName: String, bytes: ByteArray) {
        if (!requireAudioPresent()) return
        val targetProjectId = _state.value.project?.id ?: return
        val fps = _state.value.fpsInt
        beatImportJob?.cancel()
        beatImportJob = viewModelScope.launch {
            runCatching {
                withContext(defaultDispatcher) {
                    val isZipMagic = bytes.size >= 4 &&
                        bytes[0] == 0x50.toByte() &&
                        bytes[1] == 0x4B.toByte()
                    if (isZipMagic || fileName.lowercase().endsWith(".amproj")) {
                        coreBridge.parseAmprojBytes(bytes, fps)
                    } else {
                        coreBridge.parseBeatXml(bytes, fps)
                    }
                }
            }.onSuccess { sheet ->
                val currentState = _state.value
                val latestProject = currentState.project
                if (latestProject == null || latestProject.id != targetProjectId) return@onSuccess
                val combined = combineBeatMarkers(
                    existing = currentState.beatMarkerFrames,
                    incoming = sheet.snappedFrames,
                    mode = currentState.beatApplyMode,
                    rangeStart = currentState.beatRangeStartFrame,
                    rangeEnd = currentState.beatRangeEndFrame,
                    fps = currentState.fpsInt,
                )
                val maxFrame = (combined.maxOrNull() ?: 0L) + currentState.fpsInt.toLong()
                val totalFrames = maxOf(currentState.totalFrames, maxFrame)
                val updatedProject = rebuildProjectSlots(
                    project = latestProject.copy(beatMarkerFrames = combined),
                    beatFrames = combined,
                    totalFrames = totalFrames,
                )
                persistAndPublish(updatedProject, debounce = false) { s ->
                    s.copy(
                        beatMarkerFrames = combined,
                        totalFrames = totalFrames,
                        activeSheet = EditorActiveSheet.NONE,
                    )
                }
                emitEffect(EditorUiEffect.ShowMessage("${combined.size} batidas na timeline."))
            }.onFailure { err ->
                emitEffect(EditorUiEffect.ShowMessage("Arquivo rejeitado: ${err.message}"))
            }
        }
    }

    private fun tapSyncAtCurrentFrame() {
        if (!requireAudioPresent()) return
        val current = _state.value
        val project = current.project ?: return
        val frame = _playheadFrame.value
        if (frame <= 0L || frame >= current.totalFrames) return
        if (current.beatMarkerFrames.contains(frame)) return

        val nextMarkers = (current.beatMarkerFrames + frame).distinct().sorted()
        val updatedProject = rebuildProjectSlots(
            project = project.copy(beatMarkerFrames = nextMarkers),
            beatFrames = nextMarkers,
            totalFrames = current.totalFrames,
        )
        persistAndPublish(updatedProject, debounce = false) { s ->
            s.copy(
                beatMarkerFrames = nextMarkers,
                tapSyncHistory = s.tapSyncHistory + frame,
            )
        }
        if (current.hapticsEnabled) {
            emitEffect(EditorUiEffect.TriggerHapticTick)
        }
    }

    private fun undoLastTapSync() {
        val current = _state.value
        val project = current.project ?: return
        val lastTap = current.tapSyncHistory.lastOrNull() ?: return
        val nextMarkers = current.beatMarkerFrames.filterNot { it == lastTap }
        val updatedProject = rebuildProjectSlots(
            project = project.copy(beatMarkerFrames = nextMarkers),
            beatFrames = nextMarkers,
            totalFrames = current.totalFrames,
        )
        persistAndPublish(updatedProject, debounce = false) { s ->
            s.copy(
                beatMarkerFrames = nextMarkers,
                tapSyncHistory = s.tapSyncHistory.dropLast(1),
            )
        }
    }

    private fun createBox(event: EditorUiEvent.CreateBox) {
        val current = _state.value
        val project = current.project ?: return
        val fps = current.fpsInt
        val boxIndex = project.boxes.size + 1
        val resolvedName = event.name.trim().ifEmpty { "Caixa $boxIndex" }
        val newBox = ClipBox(
            id = "box-${UUID.randomUUID().toString().take(8)}",
            name = resolvedName,
            isFavorite = false,
            clipA = event.clipA,
            clipB = event.clipB,
            clipASlipFrame = 0L,
            clipASpeed = 1.0f,
            clipASpeedRamp = SpeedRampMath.EMPTY_RAMP,
            clipAScale = 1.0f,
            clipACropX = 0.0f,
            clipACropY = 0.0f,
            clipAVolume = 1.0f,
            clipAMuted = true,
            clipBSlipFrame = 0L,
            clipBSpeed = 1.0f,
            clipBSpeedRamp = SpeedRampMath.EMPTY_RAMP,
            clipBScale = 1.0f,
            clipBCropX = 0.0f,
            clipBCropY = 0.0f,
            clipBVolume = 1.0f,
            clipBMuted = true,
        )
        val updatedBoxes = project.boxes + newBox
        val updatedImported = mergeImportedClips(project.importedClips, event.clipA, event.clipB)
        var newlyCreatedSlotId: String? = null
        var newlyCreatedStartFrame: Long? = null
        val lastEnd = project.slots.lastOrNull()?.endFrame ?: 0L
        val updatedSlots = if (project.slots.isEmpty()) {
            if (current.hasAudio && current.beatMarkerFrames.isNotEmpty()) {
                val introRange = coreBridge.computeNextBeatSlotRange(
                    beatFrames = current.beatMarkerFrames,
                    currentEndFrame = 0L,
                    totalFrames = current.totalFrames,
                )
                if (introRange != null) {
                    val introId = "slot-${UUID.randomUUID().toString().take(8)}"
                    newlyCreatedSlotId = introId
                    newlyCreatedStartFrame = introRange.startFrame
                    listOf(
                        TimelineSlot(
                            id = introId,
                            startFrame = introRange.startFrame,
                            endFrame = introRange.endFrame,
                            kind = SlotKind.BoxSplit(
                                boxId = newBox.id,
                                clipASlipOverride = null,
                                clipBSlipOverride = null,
                                clipASpeedOverride = null,
                                clipBSpeedOverride = null,
                            ),
                        )
                    )
                } else {
                    emptyList()
                }
            } else {
                runCatching {
                    coreBridge.buildContiguousSlotsFromBeats(
                        beatFrames = emptyList(),
                        totalFrames = current.totalFrames,
                        defaultBoxId = newBox.id,
                    )
                }.getOrElse {
                    emitEffect(EditorUiEffect.ShowMessage("Falha ao criar blocos: ${it.message}"))
                    return
                }
            }
        } else if (current.hasAudio && lastEnd < current.totalFrames) {
            // Progressive beat workflow: append the next beat interval without overwriting the intro!
            val nextRange = coreBridge.computeNextBeatSlotRange(
                beatFrames = current.beatMarkerFrames,
                currentEndFrame = lastEnd,
                totalFrames = current.totalFrames,
            )
            if (nextRange != null) {
                val nextId = "slot-${UUID.randomUUID().toString().take(8)}"
                newlyCreatedSlotId = nextId
                newlyCreatedStartFrame = nextRange.startFrame
                project.slots + TimelineSlot(
                    id = nextId,
                    startFrame = nextRange.startFrame,
                    endFrame = nextRange.endFrame,
                    kind = SlotKind.BoxSplit(
                        boxId = newBox.id,
                        clipASlipOverride = null,
                        clipBSlipOverride = null,
                        clipASpeedOverride = null,
                        clipBSpeedOverride = null,
                    ),
                )
            } else {
                project.slots
            }
        } else {
            val selectedId = current.selectedSlot?.id
            if (selectedId != null) {
                project.slots.map { slot ->
                    if (slot.id == selectedId) {
                        slot.copy(
                            kind = SlotKind.BoxSplit(
                                boxId = newBox.id,
                                clipASlipOverride = null,
                                clipBSlipOverride = null,
                                clipASpeedOverride = null,
                                clipBSpeedOverride = null,
                            )
                        )
                    } else {
                        slot
                    }
                }
            } else {
                project.slots
            }
        }
        val updatedProject = project.copy(
            boxes = updatedBoxes,
            slots = updatedSlots,
            importedClips = updatedImported,
            savedCombos = recordSavedCombo(project.savedCombos, newBox),
        )
        if (newlyCreatedStartFrame != null) {
            _playheadFrame.value = newlyCreatedStartFrame
        }
        persistAndPublish(updatedProject, debounce = false) { s ->
            s.copy(
                currentFrame = newlyCreatedStartFrame ?: s.currentFrame,
                selectedSlotId = newlyCreatedSlotId ?: s.selectedSlotId ?: updatedSlots.firstOrNull()?.id,
                selectedAudioSegmentId = null,
                lastActiveBoxId = newBox.id,
            )
        }
    }

    private fun replaceBoxClip(boxId: String, side: BoxSide, clip: ClipRef) {
        val project = _state.value.project ?: return
        val fps = _state.value.fpsInt
        var updatedBoxRef: ClipBox? = null
        val updatedBoxes = project.boxes.map { box ->
            if (box.id == boxId) {
                val next = if (side == BoxSide.A) {
                    box.copy(
                        clipA = clip,
                        clipASlipFrame = 0L,
                        clipASpeed = 1.0f,
                        clipAScale = 1.0f,
                        clipACropX = 0.0f,
                        clipACropY = 0.0f,
                    )
                } else {
                    box.copy(
                        clipB = clip,
                        clipBSlipFrame = 0L,
                        clipBSpeed = 1.0f,
                        clipBScale = 1.0f,
                        clipBCropX = 0.0f,
                        clipBCropY = 0.0f,
                    )
                }
                updatedBoxRef = next
                next
            } else {
                box
            }
        }
        val syncedSlots = updatedBoxRef?.let { box ->
            syncDependentWinnersForBoxSide(project.slots, box, side, fps)
        } ?: project.slots
        val updatedImported = mergeImportedClips(project.importedClips, clip)
        persistAndPublish(
            project.copy(boxes = updatedBoxes, slots = syncedSlots, importedClips = updatedImported),
            debounce = false,
        ) { s ->
            s.copy(lastActiveBoxId = boxId)
        }
    }

    private fun updateBoxClipTrimSpeed(event: EditorUiEvent.UpdateBoxClipTrimSpeed) {
        val project = _state.value.project ?: return
        val fps = _state.value.fpsInt
        val slotFrames = (_state.value.selectedSlot?.let { it.endFrame - it.startFrame } ?: fps.toLong())
            .coerceAtLeast(1L)
        val safeSpeed = clampSpeed(event.speed)
        val safeRamp = SpeedRampMath.sanitize(event.speedRamp, safeSpeed)
        val safeCropX = clampCropY(event.cropX)
        val safeCropY = clampCropY(event.cropY)

        var updatedBoxRef: ClipBox? = null
        val updatedBoxes = project.boxes.map { box ->
            if (box.id == event.boxId) {
                val clipDur = if (event.side == BoxSide.A) box.clipA.durationUs else box.clipB.durationUs
                val safeSlip = clampSlip(event.slipFrame, clipDur, slotFrames, fps, safeSpeed)
                val next = if (event.side == BoxSide.A) {
                    box.copy(
                        clipASlipFrame = safeSlip,
                        clipASpeed = safeSpeed,
                        clipASpeedRamp = safeRamp,
                        clipAScale = event.scale?.takeIf { it.isFinite() }?.coerceIn(1f, 3f) ?: box.clipAScale,
                        clipACropX = safeCropX,
                        clipACropY = safeCropY,
                    )
                } else {
                    box.copy(
                        clipBSlipFrame = safeSlip,
                        clipBSpeed = safeSpeed,
                        clipBSpeedRamp = safeRamp,
                        clipBScale = event.scale?.takeIf { it.isFinite() }?.coerceIn(1f, 3f) ?: box.clipBScale,
                        clipBCropX = safeCropX,
                        clipBCropY = safeCropY,
                    )
                }
                updatedBoxRef = next
                next
            } else {
                box
            }
        }
        // Keep all dependent (non-overridden) Winner slots synced with the box's defined moment & speed
        val syncedSlots = updatedBoxRef?.let { box ->
            syncDependentWinnersForBoxSide(project.slots, box, event.side, fps)
        } ?: project.slots

        persistAndPublish(project.copy(boxes = updatedBoxes, slots = syncedSlots), debounce = false) { s ->
            s.copy(lastActiveBoxId = event.boxId)
        }
    }

    private fun updateBoxCrop(event: EditorUiEvent.UpdateBoxCrop) {
        val project = _state.value.project ?: return
        val safeCropX = clampCropY(event.cropX)
        val safeCropY = clampCropY(event.cropY)
        val safeScale = event.scale?.takeIf { it.isFinite() }?.coerceIn(1f, 3f)
        val result = ClipFramingPropagator.propagateBoxHalfCropForward(
            project = project,
            sourceSlotId = _state.value.selectedSlotId,
            sourceBoxId = event.boxId,
            side = event.side,
            newX = safeCropX,
            newY = safeCropY,
            newScale = safeScale,
        )
        persistAndPublish(result.value, debounce = false, recordUndo = true) { it }
        if (result.propagatedCount > 0) {
            emitEffect(
                EditorUiEffect.ShowMessage(
                    "Enquadramento aplicado a +${result.propagatedCount} clipe(s) igual(is) adiante."
                )
            )
        }
    }

    private fun resetBoxCrop(boxId: String) {
        val project = _state.value.project ?: return
        val updatedBoxes = project.boxes.map { box ->
            if (box.id == boxId) {
                box.copy(
                    clipAScale = 1f,
                    clipACropX = 0f,
                    clipACropY = 0f,
                    clipBScale = 1f,
                    clipBCropX = 0f,
                    clipBCropY = 0f,
                )
            } else {
                box
            }
        }
        persistAndPublish(project.copy(boxes = updatedBoxes), debounce = false, recordUndo = true) { it }
    }

    private fun renameBox(boxId: String, newName: String) {
        val project = _state.value.project ?: return
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        val updatedBoxes = project.boxes.map { box ->
            if (box.id == boxId) box.copy(name = trimmed.take(40)) else box
        }
        if (updatedBoxes != project.boxes) {
            persistAndPublish(project.copy(boxes = updatedBoxes), debounce = false) { it }
        }
    }

    private fun toggleBoxFavorite(boxId: String) {
        val project = _state.value.project ?: return
        val updatedBoxes = project.boxes.map { box ->
            if (box.id == boxId) box.copy(isFavorite = !box.isFavorite) else box
        }
        persistAndPublish(project.copy(boxes = updatedBoxes), debounce = false) { it }
    }

    private fun duplicateBox(boxId: String) {
        val project = _state.value.project ?: return
        val original = project.boxes.firstOrNull { it.id == boxId } ?: return
        val copy = original.copy(
            id = "box-${UUID.randomUUID().toString().take(8)}",
            name = "${original.name} (cópia)",
            isFavorite = false,
        )
        persistAndPublish(project.copy(boxes = project.boxes + copy), debounce = false) { s ->
            s.copy(lastActiveBoxId = copy.id)
        }
        emitEffect(EditorUiEffect.ShowMessage("Caixa duplicada: ${copy.name}"))
    }

    private fun invertBoxSides(boxId: String) {
        val project = _state.value.project ?: return
        val fps = _state.value.fpsInt
        var swappedBoxRef: ClipBox? = null
        val updatedBoxes = project.boxes.map { box ->
            if (box.id == boxId) {
                val swapped = box.copy(
                    clipA = box.clipB,
                    clipASlipFrame = box.clipBSlipFrame,
                    clipASpeed = box.clipBSpeed,
                    clipASpeedRamp = box.clipBSpeedRamp,
                    clipAScale = box.clipBScale,
                    clipACropX = box.clipBCropX,
                    clipACropY = box.clipBCropY,
                    clipAVolume = box.clipBVolume,
                    clipAMuted = box.clipBMuted,
                    clipB = box.clipA,
                    clipBSlipFrame = box.clipASlipFrame,
                    clipBSpeed = box.clipASpeed,
                    clipBSpeedRamp = box.clipASpeedRamp,
                    clipBScale = box.clipAScale,
                    clipBCropX = box.clipACropX,
                    clipBCropY = box.clipACropY,
                    clipBVolume = box.clipAVolume,
                    clipBMuted = box.clipAMuted,
                )
                swappedBoxRef = swapped
                swapped
            } else {
                box
            }
        }
        val syncedSlots = swappedBoxRef?.let { box ->
            val afterA = syncDependentWinnersForBoxSide(project.slots, box, BoxSide.A, fps)
            syncDependentWinnersForBoxSide(afterA, box, BoxSide.B, fps)
        } ?: project.slots
        persistAndPublish(project.copy(boxes = updatedBoxes, slots = syncedSlots), debounce = false) { s ->
            s.copy(lastActiveBoxId = boxId)
        }
    }

    private fun deleteBox(boxId: String) {
        val project = _state.value.project ?: return
        if (project.boxes.none { it.id == boxId }) return
        val remainingBoxes = project.boxes.filterNot { it.id == boxId }
        val fallbackBox = remainingBoxes.lastOrNull()
        val updatedSlots = if (fallbackBox != null) {
            project.slots.map { slot ->
                when (val k = slot.kind) {
                    is SlotKind.BoxSplit -> if (k.boxId == boxId) {
                        slot.copy(
                            kind = SlotKind.BoxSplit(
                                boxId = fallbackBox.id,
                                clipASlipOverride = null,
                                clipBSlipOverride = null,
                                clipASpeedOverride = null,
                                clipBSpeedOverride = null,
                            )
                        )
                    } else {
                        slot
                    }
                    is SlotKind.Winner -> if (k.inheritedFromBoxId == boxId && k.overrideClip == null) {
                        slot.copy(kind = k.copy(inheritedFromBoxId = fallbackBox.id))
                    } else {
                        slot
                    }
                    is SlotKind.Clip -> slot
                }
            }
        } else {
            // Keep independent free clips and overridden winners; drop orphaned split slots
            val kept = project.slots.filter { slot ->
                when (val k = slot.kind) {
                    is SlotKind.Clip -> true
                    is SlotKind.Winner -> k.overrideClip != null
                    is SlotKind.BoxSplit -> false
                }
            }
            // Re-pack kept slots contiguously from frame 0
            var cursor = 0L
            kept.map { slot ->
                val len = (slot.endFrame - slot.startFrame).coerceAtLeast(1L)
                val packed = slot.copy(startFrame = cursor, endFrame = cursor + len)
                cursor += len
                packed
            }
        }
        persistAndPublish(project.copy(boxes = remainingBoxes, slots = updatedSlots), debounce = false) { s ->
            s.copy(
                lastActiveBoxId = if (s.lastActiveBoxId == boxId) fallbackBox?.id else s.lastActiveBoxId,
                selectedSlotId = updatedSlots.firstOrNull { it.id == s.selectedSlotId }?.id
                    ?: updatedSlots.firstOrNull()?.id,
                explicitSelectedSlotId = updatedSlots.firstOrNull { it.id == s.explicitSelectedSlotId }?.id,
            )
        }
        emitEffect(EditorUiEffect.ShowMessage("Caixa excluída."))
    }

    private fun assignBoxToSlot(slotId: String, boxId: String) {
        val project = _state.value.project ?: return
        val targetBox = project.boxes.firstOrNull { it.id == boxId } ?: return
        val fps = _state.value.fpsInt
        val slotIndex = project.slots.indexOfFirst { it.id == slotId }
        if (slotIndex < 0) return

        val assignedSlots = project.slots.mapIndexed { idx, slot ->
            if (idx == slotIndex) {
                slot.copy(
                    kind = SlotKind.BoxSplit(
                        boxId = boxId,
                        clipASlipOverride = null,
                        clipBSlipOverride = null,
                        clipASpeedOverride = null,
                        clipBSpeedOverride = null,
                    )
                )
            } else {
                slot
            }
        }
        // Do not silently cascade or mutate subsequent Winner slots (Bug 1.1 fix).
        persistAndPublish(
            project.copy(
                slots = assignedSlots,
                savedCombos = recordSavedCombo(project.savedCombos, targetBox),
            ),
            debounce = false,
        ) { s ->
            s.copy(lastActiveBoxId = boxId)
        }
    }

    private fun useBoxHere(boxId: String) {
        val current = _state.value
        val project = current.project ?: return
        val targetBox = project.boxes.firstOrNull { it.id == boxId } ?: return
        if (project.slots.isEmpty()) {
            val fps = current.fpsInt.coerceAtLeast(1)
            val endFrame = when {
                current.hasAudio && current.beatMarkerFrames.isNotEmpty() -> {
                    coreBridge.computeNextBeatSlotRange(
                        beatFrames = current.beatMarkerFrames,
                        currentEndFrame = 0L,
                        totalFrames = current.totalFrames.coerceAtLeast(1L),
                    )?.endFrame ?: current.totalFrames.coerceAtLeast(fps.toLong())
                }
                current.hasAudio -> current.totalFrames.coerceAtLeast(1L)
                else -> {
                    val naturalFrames = if (targetBox.clipA.durationUs > 0L) {
                        (targetBox.clipA.durationUs * fps) / 1_000_000L
                    } else {
                        fps.toLong() * 3L
                    }
                    naturalFrames.coerceIn(fps.toLong(), maxOf(current.totalFrames, 600L))
                }
            }.coerceAtLeast(1L)
            val newSlotId = "slot-${UUID.randomUUID().toString().take(8)}"
            val newSlot = TimelineSlot(
                id = newSlotId,
                startFrame = 0L,
                endFrame = endFrame,
                kind = SlotKind.BoxSplit(
                    boxId = boxId,
                    clipASlipOverride = null,
                    clipBSlipOverride = null,
                    clipASpeedOverride = null,
                    clipBSpeedOverride = null,
                ),
            )
            _playheadFrame.value = 0L
            persistAndPublish(
                project.copy(
                    slots = listOf(newSlot),
                    savedCombos = recordSavedCombo(project.savedCombos, targetBox),
                ),
                debounce = false,
            ) { s ->
                s.copy(
                    totalFrames = if (s.hasAudio) maxOf(s.totalFrames, endFrame) else endFrame,
                    currentFrame = 0L,
                    selectedSlotId = newSlotId,
                    selectedAudioSegmentId = null,
                    lastActiveBoxId = boxId,
                )
            }
            if (current.hapticsEnabled) emitEffect(EditorUiEffect.TriggerHapticTick)
            return
        }
        val slot = current.selectedSlot
        if (slot != null) {
            assignBoxToSlot(slot.id, boxId)
        } else if (current.hasUnfilledBeatSpace) {
            appendNextBeatSlotWithBox(boxId)
        }
    }

    private fun assignWinner(slotId: String, side: BoxSide, sourceBoxId: String? = null) {
        val current = _state.value
        val project = current.project ?: return
        val fps = current.fpsInt
        val slotIndex = project.slots.indexOfFirst { it.id == slotId }
        if (slotIndex < 0) return

        val inheritedBoxId = sourceBoxId?.takeIf { id -> project.boxes.any { it.id == id } }
            ?: findPrecedingBoxId(project, slotIndex)
            ?: current.lastActiveBoxId
            ?: project.boxes.lastOrNull()?.id
            ?: return
        val inheritedBox = project.boxes.firstOrNull { it.id == inheritedBoxId } ?: return

        val slot = project.slots[slotIndex]
        val slotFrames = (slot.endFrame - slot.startFrame).coerceAtLeast(1L)
        val sideClip = if (side == BoxSide.A) inheritedBox.clipA else inheritedBox.clipB
        val rawSlip = if (side == BoxSide.A) inheritedBox.clipASlipFrame else inheritedBox.clipBSlipFrame
        val rawSpeed = if (side == BoxSide.A) inheritedBox.clipASpeed else inheritedBox.clipBSpeed
        val safeSpeed = clampSpeed(rawSpeed)
        val safeSlip = clampSlip(rawSlip, sideClip.durationUs, slotFrames, fps, safeSpeed)

        val updatedSlots = project.slots.mapIndexed { idx, s ->
            if (idx == slotIndex) {
                s.copy(
                    kind = SlotKind.Winner(
                        inheritedFromBoxId = inheritedBoxId,
                        side = side,
                        overrideClip = null,
                        slipFrame = safeSlip,
                        speed = safeSpeed,
                        speedRamp = SpeedRampMath.sanitize(
                            if (side == BoxSide.A) inheritedBox.clipASpeedRamp else inheritedBox.clipBSpeedRamp,
                            safeSpeed,
                        ),
                        crop = CropTransform(scale = 1.0f, tx = 0.0f, ty = 0.0f),
                        inheritTiming = true,
                        volume = 1.0f,
                        muted = true,
                    )
                )
            } else {
                s
            }
        }
        persistAndPublish(project.copy(slots = updatedSlots), debounce = false) { s ->
            s.copy(lastActiveBoxId = inheritedBoxId)
        }
    }

    private fun overrideWinnerClip(slotId: String, clip: ClipRef) {
        val project = _state.value.project ?: return
        val updatedSlots = project.slots.map { slot ->
            if (slot.id == slotId) {
                val currentKind = slot.kind
                if (currentKind is SlotKind.Winner) {
                    slot.copy(
                        kind = currentKind.copy(
                            overrideClip = clip,
                            slipFrame = 0L,
                            speed = 1.0f,
                            crop = CropTransform(1f, 0f, 0f),
                            inheritTiming = false,
                        )
                    )
                } else {
                    slot
                }
            } else {
                slot
            }
        }
        val updatedImported = mergeImportedClips(project.importedClips, clip)
        persistAndPublish(project.copy(slots = updatedSlots, importedClips = updatedImported), debounce = false) { it }
    }

    private fun clearWinnerOverride(slotId: String) {
        val project = _state.value.project ?: return
        val fps = _state.value.fpsInt
        val updatedSlots = project.slots.map { slot ->
            val k = slot.kind
            if (slot.id == slotId && k is SlotKind.Winner) {
                val box = project.boxes.firstOrNull { it.id == k.inheritedFromBoxId }
                    ?: project.boxes.lastOrNull()
                if (box != null) {
                    val clip = if (k.side == BoxSide.A) box.clipA else box.clipB
                    val rawSlip = if (k.side == BoxSide.A) box.clipASlipFrame else box.clipBSlipFrame
                    val rawSpeed = clampSpeed(if (k.side == BoxSide.A) box.clipASpeed else box.clipBSpeed)
                    val safeSlip = clampSlip(rawSlip, clip.durationUs, slot.endFrame - slot.startFrame, fps, rawSpeed)
                    slot.copy(
                        kind = k.copy(
                            inheritedFromBoxId = box.id,
                            overrideClip = null,
                            slipFrame = safeSlip,
                            speed = rawSpeed,
                            crop = CropTransform(1f, 0f, 0f),
                            inheritTiming = true,
                        )
                    )
                } else {
                    slot
                }
            } else {
                slot
            }
        }
        persistAndPublish(project.copy(slots = updatedSlots), debounce = false) { it }
        emitEffect(EditorUiEffect.ShowMessage("Vencedor restaurado da Caixa."))
    }

    private fun updateWinnerCrop(slotId: String, crop: CropTransform, propagateForward: Boolean = true) {
        val project = _state.value.project ?: return
        val safeCrop = runCatching { coreBridge.clampCropTransform(crop) }
            .getOrElse {
                val s = crop.scale.coerceIn(1.0f, 4.0f)
                val maxPan = s * 1.5f
                CropTransform(s, crop.tx.coerceIn(-maxPan, maxPan), crop.ty.coerceIn(-maxPan, maxPan))
            }
        if (propagateForward) {
            val result = ClipFramingPropagator.propagateFullFrameCropForward(
                project = project,
                sourceSlotId = slotId,
                newCrop = safeCrop,
            )
            persistAndPublish(result.value, debounce = false, recordUndo = true) { it }
            if (result.propagatedCount > 0) {
                emitEffect(
                    EditorUiEffect.ShowMessage(
                        "Enquadramento aplicado a +${result.propagatedCount} clipe(s) igual(is) adiante."
                    )
                )
            }
        } else {
            val updatedSlots = project.slots.map { slot ->
                if (slot.id == slotId && slot.kind is SlotKind.Winner) {
                    val winner = slot.kind as SlotKind.Winner
                    slot.copy(kind = winner.copy(crop = safeCrop))
                } else {
                    slot
                }
            }
            persistAndPublish(project.copy(slots = updatedSlots), debounce = false, recordUndo = true) { it }
        }
    }

    private fun updateWinnerTrimSpeed(event: EditorUiEvent.UpdateWinnerTrimSpeed) {
        val project = _state.value.project ?: return
        val fps = _state.value.fpsInt
        val safeSpeed = clampSpeed(event.speed)

        val updatedSlots = project.slots.map { slot ->
            if (slot.id == event.slotId && slot.kind is SlotKind.Winner) {
                val winner = slot.kind as SlotKind.Winner
                val clip = resolveEffectiveClip(project, winner)
                val safeSlip = if (clip != null) {
                    clampSlip(event.slipFrame, clip.durationUs, slot.endFrame - slot.startFrame, fps, safeSpeed)
                } else {
                    0L
                }
                slot.copy(
                    kind = winner.copy(
                        slipFrame = safeSlip,
                        speed = safeSpeed,
                        speedRamp = SpeedRampMath.sanitize(event.speedRamp, safeSpeed),
                        inheritTiming = false,
                    )
                )
            } else {
                slot
            }
        }
        persistAndPublish(project.copy(slots = updatedSlots), debounce = false) { it }
    }

    private fun setProjectAudioVolume(volume: Float) {
        val project = _state.value.project ?: return
        val clamped = if (volume.isFinite()) volume.coerceIn(0f, 1.5f) else 1.0f
        persistAndPublish(
            project.copy(audioVolume = clamped, audioMuted = clamped <= 0.001f),
            debounce = true,
            recordUndo = false,
        ) { it }
    }

    private fun toggleProjectAudioMute() {
        val project = _state.value.project ?: return
        val nextMuted = !project.audioMuted
        val nextVolume = if (!nextMuted && project.audioVolume <= 0.001f) 1.0f else project.audioVolume
        persistAndPublish(
            project.copy(audioMuted = nextMuted, audioVolume = nextVolume),
            debounce = false,
        ) { it }
    }

    private fun toggleSelectedSlotMute() {
        val current = _state.value
        val project = current.project ?: return
        val slot = current.selectedSlot ?: return
        val updatedSlots = project.slots.map { s ->
            if (s.id != slot.id) return@map s
            when (val k = s.kind) {
                is SlotKind.Clip -> s.copy(kind = k.copy(muted = !k.muted))
                is SlotKind.Winner -> s.copy(kind = k.copy(muted = !k.muted))
                is SlotKind.BoxSplit -> s
            }
        }
        if (updatedSlots != project.slots) {
            persistAndPublish(project.copy(slots = updatedSlots), debounce = false) { it }
        }
    }

    private fun setSelectedSlotVolume(volume: Float) {
        val current = _state.value
        val project = current.project ?: return
        val slot = current.selectedSlot ?: return
        val clamped = if (volume.isFinite()) volume.coerceIn(0f, 1.5f) else 1.0f
        val updatedSlots = project.slots.map { s ->
            if (s.id != slot.id) return@map s
            when (val k = s.kind) {
                is SlotKind.Clip -> s.copy(kind = k.copy(volume = clamped, muted = clamped <= 0.001f))
                is SlotKind.Winner -> s.copy(kind = k.copy(volume = clamped, muted = clamped <= 0.001f))
                is SlotKind.BoxSplit -> s
            }
        }
        if (updatedSlots != project.slots) {
            persistAndPublish(project.copy(slots = updatedSlots), debounce = true, recordUndo = false) { it }
        }
    }

    private fun toggleBoxSideMute(boxId: String, side: BoxSide) {
        val project = _state.value.project ?: return
        val updatedBoxes = project.boxes.map { box ->
            if (box.id != boxId) box
            else if (side == BoxSide.A) box.copy(clipAMuted = !box.clipAMuted)
            else box.copy(clipBMuted = !box.clipBMuted)
        }
        persistAndPublish(project.copy(boxes = updatedBoxes), debounce = false) { it }
    }

    private fun requestExport() {
        val project = _state.value.project ?: return
        runCatching { coreBridge.validateTimeline(project) }
            .onSuccess { emitEffect(EditorUiEffect.StartExport(project)) }
            .onFailure { err ->
                emitEffect(EditorUiEffect.ShowMessage("Timeline incompleta: ${err.message}"))
            }
    }

    private fun applySavedCombo(slotId: String, comboId: String) {
        val current = _state.value
        val project = current.project ?: return
        val combo = project.savedCombos.firstOrNull { it.id == comboId } ?: return
        val existingBox = project.boxes.firstOrNull {
            it.clipA.uri == combo.clipA.uri && it.clipB.uri == combo.clipB.uri
        }
        val targetBox = existingBox ?: ClipBox(
            id = "box-${UUID.randomUUID().toString().take(8)}",
            name = combo.label.ifBlank { "Caixa ${project.boxes.size + 1}" },
            isFavorite = false,
            clipA = combo.clipA,
            clipB = combo.clipB,
            clipASlipFrame = combo.clipASlipFrame,
            clipASpeed = clampSpeed(combo.clipASpeed),
            clipASpeedRamp = SpeedRampMath.EMPTY_RAMP,
            clipAScale = 1.0f,
            clipACropX = 0.0f,
            clipACropY = 0.0f,
            clipAVolume = 1.0f,
            clipAMuted = true,
            clipBSlipFrame = combo.clipBSlipFrame,
            clipBSpeed = clampSpeed(combo.clipBSpeed),
            clipBSpeedRamp = SpeedRampMath.EMPTY_RAMP,
            clipBScale = 1.0f,
            clipBCropX = 0.0f,
            clipBCropY = 0.0f,
            clipBVolume = 1.0f,
            clipBMuted = true,
        )
        val updatedBoxes = if (existingBox != null) project.boxes else project.boxes + targetBox
        val updatedSlots = project.slots.map { slot ->
            if (slot.id == slotId) {
                slot.copy(
                    kind = SlotKind.BoxSplit(
                        boxId = targetBox.id,
                        clipASlipOverride = null,
                        clipBSlipOverride = null,
                        clipASpeedOverride = null,
                        clipBSpeedOverride = null,
                    )
                )
            } else {
                slot
            }
        }
        persistAndPublish(
            project.copy(
                boxes = updatedBoxes,
                slots = updatedSlots,
                savedCombos = recordSavedCombo(project.savedCombos, targetBox),
            ),
            debounce = false,
        ) { s ->
            s.copy(lastActiveBoxId = targetBox.id)
        }
        if (current.hapticsEnabled) emitEffect(EditorUiEffect.TriggerHapticTick)
    }

    private fun recordSavedCombo(
        existing: List<SavedCombo>,
        box: ClipBox,
    ): List<SavedCombo> {
        val nowMs = System.currentTimeMillis()
        val label = box.name.ifBlank {
            "${box.clipA.displayName.substringBeforeLast('.')} / ${box.clipB.displayName.substringBeforeLast('.')}"
        }
        val entry = SavedCombo(
            id = "combo-${box.id}",
            label = label.take(36),
            clipA = box.clipA,
            clipB = box.clipB,
            clipASlipFrame = box.clipASlipFrame,
            clipASpeed = clampSpeed(box.clipASpeed),
            clipBSlipFrame = box.clipBSlipFrame,
            clipBSpeed = clampSpeed(box.clipBSpeed),
            usedAtEpochMs = nowMs,
        )
        return (listOf(entry) + existing.filterNot {
            it.clipA.uri == box.clipA.uri && it.clipB.uri == box.clipB.uri
        }).take(12)
    }

    private fun syncDependentWinnersForBoxSide(
        slots: List<TimelineSlot>,
        box: ClipBox,
        side: BoxSide,
        fps: Int,
    ): List<TimelineSlot> {
        val clip = if (side == BoxSide.A) box.clipA else box.clipB
        val rawSlip = if (side == BoxSide.A) box.clipASlipFrame else box.clipBSlipFrame
        val rawSpeed = if (side == BoxSide.A) box.clipASpeed else box.clipBSpeed
        val safeSpeed = clampSpeed(rawSpeed)
        return slots.map { slot ->
            val kind = slot.kind as? SlotKind.Winner
            if (kind != null &&
                kind.overrideClip == null &&
                kind.inheritTiming &&
                kind.inheritedFromBoxId == box.id &&
                kind.side == side
            ) {
                val safeSlip = clampSlip(rawSlip, clip.durationUs, slot.endFrame - slot.startFrame, fps, safeSpeed)
                val safeRamp = SpeedRampMath.sanitize(
                    if (side == BoxSide.A) box.clipASpeedRamp else box.clipBSpeedRamp,
                    safeSpeed,
                )
                slot.copy(kind = kind.copy(slipFrame = safeSlip, speed = safeSpeed, speedRamp = safeRamp))
            } else {
                slot
            }
        }
    }

    private fun splitAtPlayhead() {
        val current = _state.value
        if (current.selectedAudioSegmentId != null) {
            splitAudioAtPlayhead()
            return
        }
        val project = current.project ?: return
        val frame = _playheadFrame.value
        val targetSlot = project.slots.firstOrNull { frame in (it.startFrame + 1L) until it.endFrame }
            ?: run {
                emitEffect(EditorUiEffect.ShowMessage("Posicione a agulha dentro de um bloco para dividir."))
                return
            }
        val newSlotId = "slot-${UUID.randomUUID().toString().take(8)}"
        val nextSlots = runCatching {
            coreBridge.splitSlotAtFrame(project, targetSlot.id, frame, newSlotId)
        }.getOrElse { err ->
            emitEffect(EditorUiEffect.ShowMessage("Não foi possível dividir: ${err.message}"))
            return
        }
        persistAndPublish(project.copy(slots = nextSlots), debounce = false) { s ->
            s.copy(selectedSlotId = newSlotId)
        }
        if (current.hapticsEnabled) {
            emitEffect(EditorUiEffect.TriggerHapticTick)
        }
    }

    private fun splitAudioAtPlayhead() {
        val current = _state.value
        val project = current.project ?: return
        val segments = current.effectiveAudioSegments
        if (segments.isEmpty()) {
            emitEffect(EditorUiEffect.ShowMessage("Adicione um áudio para cortar."))
            return
        }
        val frame = _playheadFrame.value
        val target = segments.firstOrNull { frame in (it.startFrame + 1L) until it.endFrame }
            ?: run {
                emitEffect(EditorUiEffect.ShowMessage("Posicione a agulha dentro de um trecho de áudio para dividir."))
                return
            }
        val newSegId = "aud-${UUID.randomUUID().toString().take(8)}"
        val nextSegments = runCatching {
            coreBridge.splitAudioSegmentAtFrame(segments, target.id, frame, newSegId, current.fpsInt)
        }.getOrElse { err ->
            emitEffect(EditorUiEffect.ShowMessage("Não foi possível dividir o áudio: ${err.message}"))
            return
        }
        val durUs = project.audioDurationUs.takeIf { it > 0L }
            ?: segments.maxOfOrNull { it.sourceEndUs } ?: 0L
        persistAndPublish(
            project.copy(audioSegments = nextSegments, audioDurationUs = durUs),
            debounce = false,
        ) { s ->
            s.copy(selectedAudioSegmentId = newSegId)
        }
        if (current.hapticsEnabled) emitEffect(EditorUiEffect.TriggerHapticTick)
    }

    private fun deleteAudioSegmentRipple(segmentId: String) {
        val current = _state.value
        val project = current.project ?: return
        val segments = current.effectiveAudioSegments
        if (segments.none { it.id == segmentId }) return
        val result = runCatching {
            coreBridge.deleteAudioSegmentRipple(segments, current.beatMarkerFrames, segmentId)
        }.getOrElse { err ->
            emitEffect(EditorUiEffect.ShowMessage("Não foi possível remover trecho de áudio: ${err.message}"))
            return
        }
        if (result.segments.isEmpty()) {
            val videoEnd = project.slots.lastOrNull()?.endFrame?.coerceAtLeast(60L) ?: 600L
            val clamped = _playheadFrame.value.coerceIn(0L, (videoEnd - 1L).coerceAtLeast(0L))
            _playheadFrame.value = clamped
            persistAndPublish(
                project.copy(
                    audioUri = null,
                    audioDurationUs = 0L,
                    audioSegments = emptyList(),
                    beatMarkerFrames = emptyList(),
                    waveformPeaks = emptyList(),
                    detectedBpm = 0f,
                    cachedOnsets = emptyList(),
                ),
                debounce = false,
            ) { s ->
                s.copy(
                    totalFrames = videoEnd,
                    currentFrame = clamped,
                    beatMarkerFrames = emptyList(),
                    waveformPeaks = emptyList(),
                    detectedBpm = 0f,
                    cachedOnsets = emptyList(),
                    audioDisplayName = null,
                    selectedAudioSegmentId = null,
                )
            }
            emitEffect(EditorUiEffect.ShowMessage("Áudio removido."))
            return
        }
        val videoEnd = project.slots.lastOrNull()?.endFrame ?: 0L
        val nextTotal = maxOf(result.totalAudioFrames, videoEnd).coerceAtLeast(60L)
        val clamped = _playheadFrame.value.coerceIn(0L, (nextTotal - 1L).coerceAtLeast(0L))
        _playheadFrame.value = clamped
        val nextSelectedSeg = result.segments.firstOrNull { clamped in it.startFrame until it.endFrame }?.id
            ?: result.segments.lastOrNull()?.id
        persistAndPublish(
            project.copy(
                audioSegments = result.segments,
                beatMarkerFrames = result.beatMarkerFrames,
            ),
            debounce = false,
        ) { s ->
            s.copy(
                totalFrames = nextTotal,
                currentFrame = clamped,
                beatMarkerFrames = result.beatMarkerFrames,
                selectedAudioSegmentId = nextSelectedSeg,
            )
        }
        if (current.hapticsEnabled) emitEffect(EditorUiEffect.TriggerHapticTick)
        emitEffect(EditorUiEffect.ShowMessage("Trecho de áudio removido."))
    }

    private fun toggleAudioSegmentMute(segmentId: String) {
        val current = _state.value
        val project = current.project ?: return
        val segments = current.effectiveAudioSegments
        if (segments.none { it.id == segmentId }) return
        val nextSegments = segments.map { seg ->
            if (seg.id == segmentId) seg.copy(muted = !seg.muted) else seg
        }
        val durUs = project.audioDurationUs.takeIf { it > 0L }
            ?: segments.maxOfOrNull { it.sourceEndUs } ?: 0L
        persistAndPublish(
            project.copy(audioSegments = nextSegments, audioDurationUs = durUs),
            debounce = false,
        ) { s ->
            s.copy(selectedAudioSegmentId = segmentId)
        }
    }

    private fun trimAudioSegmentRipple(segmentId: String, trimStart: Boolean, deltaFrames: Long) {
        if (deltaFrames == 0L) return
        val current = _state.value
        val project = current.project ?: return
        val segments = current.effectiveAudioSegments
        if (segments.none { it.id == segmentId }) return
        val maxSourceUs = project.audioDurationUs.takeIf { it > 0L }
            ?: segments.maxOfOrNull { it.sourceEndUs } ?: 0L
        val result = runCatching {
            coreBridge.trimAudioSegmentRipple(
                segments = segments,
                beatFrames = current.beatMarkerFrames,
                segmentId = segmentId,
                trimStart = trimStart,
                deltaFrames = deltaFrames,
                fps = current.fpsInt,
                maxSourceDurationUs = maxSourceUs,
            )
        }.getOrElse { return }
        val videoEnd = project.slots.lastOrNull()?.endFrame ?: 0L
        val nextTotal = maxOf(result.totalAudioFrames, videoEnd).coerceAtLeast(60L)
        val clamped = _playheadFrame.value.coerceIn(0L, (nextTotal - 1L).coerceAtLeast(0L))
        _playheadFrame.value = clamped
        persistAndPublish(
            project.copy(
                audioSegments = result.segments,
                audioDurationUs = maxSourceUs,
                beatMarkerFrames = result.beatMarkerFrames,
            ),
            debounce = false,
        ) { s ->
            s.copy(
                totalFrames = nextTotal,
                currentFrame = clamped,
                beatMarkerFrames = result.beatMarkerFrames,
                selectedAudioSegmentId = segmentId,
            )
        }
    }

    private fun appendNextBeatSlotWithBox(boxId: String) {
        val current = _state.value
        val project = current.project ?: return
        if (project.boxes.none { it.id == boxId }) return
        val lastEnd = project.slots.lastOrNull()?.endFrame ?: 0L
        val range = coreBridge.computeNextBeatSlotRange(
            beatFrames = if (current.hasAudio) current.beatMarkerFrames else emptyList(),
            currentEndFrame = lastEnd,
            totalFrames = current.totalFrames,
        ) ?: run {
            emitEffect(EditorUiEffect.ShowMessage("Toda a duração do áudio já está preenchida."))
            return
        }
        val newSlotId = "slot-${UUID.randomUUID().toString().take(8)}"
        val newSlot = TimelineSlot(
            id = newSlotId,
            startFrame = range.startFrame,
            endFrame = range.endFrame,
            kind = SlotKind.BoxSplit(
                boxId = boxId,
                clipASlipOverride = null,
                clipBSlipOverride = null,
                clipASpeedOverride = null,
                clipBSpeedOverride = null,
            ),
        )
        _playheadFrame.value = range.startFrame
        persistAndPublish(project.copy(slots = project.slots + newSlot), debounce = false) { s ->
            s.copy(
                currentFrame = range.startFrame,
                selectedSlotId = newSlotId,
                selectedAudioSegmentId = null,
                lastActiveBoxId = boxId,
            )
        }
        if (current.hapticsEnabled) emitEffect(EditorUiEffect.TriggerHapticTick)
    }

    private fun appendNextBeatSlotWithWinner(side: BoxSide, sourceBoxId: String? = null) {
        val current = _state.value
        val project = current.project ?: return
        val sourceBox = sourceBoxId?.let { id -> project.boxes.firstOrNull { it.id == id } }
            ?: current.activeWinnerSourceBox
            ?: project.boxes.lastOrNull()
            ?: run {
                emitEffect(EditorUiEffect.ShowMessage("Crie uma Caixa primeiro."))
                return
            }
        val lastEnd = project.slots.lastOrNull()?.endFrame ?: 0L
        val range = coreBridge.computeNextBeatSlotRange(
            beatFrames = if (current.hasAudio) current.beatMarkerFrames else emptyList(),
            currentEndFrame = lastEnd,
            totalFrames = current.totalFrames,
        ) ?: run {
            emitEffect(EditorUiEffect.ShowMessage("Toda a duração do áudio já está preenchida."))
            return
        }
        val fps = current.fpsInt
        val clip = if (side == BoxSide.A) sourceBox.clipA else sourceBox.clipB
        val rawSlip = if (side == BoxSide.A) sourceBox.clipASlipFrame else sourceBox.clipBSlipFrame
        val rawSpeed = clampSpeed(if (side == BoxSide.A) sourceBox.clipASpeed else sourceBox.clipBSpeed)
        val safeSlip = clampSlip(rawSlip, clip.durationUs, range.endFrame - range.startFrame, fps, rawSpeed)
        val newSlotId = "slot-${UUID.randomUUID().toString().take(8)}"
        val newSlot = TimelineSlot(
            id = newSlotId,
            startFrame = range.startFrame,
            endFrame = range.endFrame,
            kind = SlotKind.Winner(
                inheritedFromBoxId = sourceBox.id,
                side = side,
                overrideClip = null,
                slipFrame = safeSlip,
                speed = rawSpeed,
                speedRamp = SpeedRampMath.sanitize(
                    if (side == BoxSide.A) sourceBox.clipASpeedRamp else sourceBox.clipBSpeedRamp,
                    rawSpeed,
                ),
                crop = CropTransform(1f, 0f, 0f),
                inheritTiming = true,
                volume = 1f,
                muted = true,
            ),
        )
        _playheadFrame.value = range.startFrame
        persistAndPublish(project.copy(slots = project.slots + newSlot), debounce = false) { s ->
            s.copy(
                currentFrame = range.startFrame,
                selectedSlotId = newSlotId,
                selectedAudioSegmentId = null,
                lastActiveBoxId = sourceBox.id,
            )
        }
        if (current.hapticsEnabled) emitEffect(EditorUiEffect.TriggerHapticTick)
    }

    private fun fillRemainingBeatsWithBox(boxId: String) {
        val current = _state.value
        val project = current.project ?: return
        if (project.boxes.none { it.id == boxId }) return
        val lastEnd = project.slots.lastOrNull()?.endFrame ?: 0L
        if (lastEnd >= current.totalFrames) {
            emitEffect(EditorUiEffect.ShowMessage("A timeline já está preenchida até o fim do áudio."))
            return
        }
        val boundaries = buildList {
            add(lastEnd)
            if (current.hasAudio) {
                addAll(current.beatMarkerFrames.filter { it in (lastEnd + 1L) until current.totalFrames })
            }
            add(current.totalFrames)
        }.distinct().sorted()

        val addedSlots = boundaries.zipWithNext().mapNotNull { (start, end) ->
            if (end <= start) return@mapNotNull null
            TimelineSlot(
                id = "slot-${UUID.randomUUID().toString().take(8)}",
                startFrame = start,
                endFrame = end,
                kind = SlotKind.BoxSplit(
                    boxId = boxId,
                    clipASlipOverride = null,
                    clipBSlipOverride = null,
                    clipASpeedOverride = null,
                    clipBSpeedOverride = null,
                ),
            )
        }
        if (addedSlots.isEmpty()) return
        val firstNew = addedSlots.first()
        _playheadFrame.value = firstNew.startFrame
        persistAndPublish(project.copy(slots = project.slots + addedSlots), debounce = false) { s ->
            s.copy(
                currentFrame = firstNew.startFrame,
                selectedSlotId = firstNew.id,
                selectedAudioSegmentId = null,
                lastActiveBoxId = boxId,
            )
        }
        emitEffect(EditorUiEffect.ShowMessage("+${addedSlots.size} bloco(s) preenchido(s) até o fim."))
    }

    private fun trimSlotRipple(slotId: String, trimStart: Boolean, deltaFrames: Long) {
        if (deltaFrames == 0L) return
        val current = _state.value
        val project = current.project ?: return
        val oldSlot = project.slots.firstOrNull { it.id == slotId } ?: return
        val nextSlots = runCatching {
            coreBridge.trimSlotRipple(project, slotId, trimStart, deltaFrames)
        }.getOrElse { return }
        val newTotal = nextSlots.lastOrNull()?.endFrame?.coerceAtLeast(60L) ?: current.totalFrames
        val effectiveTotal = if (current.hasAudio) maxOf(newTotal, current.totalFrames) else newTotal
        val oldTotal = project.slots.lastOrNull()?.endFrame ?: current.totalFrames
        val diff = newTotal - oldTotal

        val nextBeats = if (current.moveBeatsOnRipple && diff != 0L && current.beatMarkerFrames.isNotEmpty()) {
            val pivot = if (trimStart) oldSlot.startFrame else oldSlot.endFrame
            current.beatMarkerFrames.mapNotNull { b ->
                val shifted = if (b >= pivot) b + diff else b
                shifted.takeIf { it in 1L until effectiveTotal }
            }.distinct().sorted()
        } else {
            current.beatMarkerFrames
        }
        val clampedPlayhead = _playheadFrame.value.coerceIn(0L, (effectiveTotal - 1L).coerceAtLeast(0L))
        _playheadFrame.value = clampedPlayhead
        persistAndPublish(
            project.copy(slots = nextSlots, beatMarkerFrames = nextBeats),
            debounce = false,
        ) { s ->
            s.copy(
                totalFrames = effectiveTotal,
                beatMarkerFrames = nextBeats,
                currentFrame = clampedPlayhead,
            )
        }
    }

    private fun trimSlotRoll(leftSlotId: String, newBoundaryFrame: Long) {
        val current = _state.value
        val project = current.project ?: return
        val nextSlots = runCatching {
            coreBridge.trimSlotRoll(project, leftSlotId, newBoundaryFrame)
        }.getOrElse { return }
        persistAndPublish(project.copy(slots = nextSlots), debounce = false) { it }
    }

    private fun duplicateSelectedSlot() {
        val current = _state.value
        val project = current.project ?: return
        val slot = current.selectedSlot ?: return
        val newSlotId = "slot-${UUID.randomUUID().toString().take(8)}"
        val nextSlots = runCatching {
            coreBridge.duplicateSlot(project, slot.id, newSlotId)
        }.getOrElse { err ->
            emitEffect(EditorUiEffect.ShowMessage("Falha ao duplicar: ${err.message}"))
            return
        }
        val newTotal = maxOf(current.totalFrames, nextSlots.lastOrNull()?.endFrame ?: current.totalFrames)
        persistAndPublish(project.copy(slots = nextSlots), debounce = false) { s ->
            s.copy(
                totalFrames = newTotal,
                selectedSlotId = newSlotId,
            )
        }
    }

    private fun deleteSelectedSlot() {
        val current = _state.value
        val project = current.project ?: return
        val slot = current.selectedSlot ?: return
        val nextSlots = runCatching {
            coreBridge.deleteSlotRipple(project, slot.id)
        }.getOrElse { err ->
            emitEffect(EditorUiEffect.ShowMessage("Falha ao excluir: ${err.message}"))
            return
        }
        val newTotal = nextSlots.lastOrNull()?.endFrame?.coerceAtLeast(60L)
            ?: if (current.hasAudio) current.totalFrames else 600L
        val clampedPlayhead = _playheadFrame.value.coerceIn(0L, (newTotal - 1L).coerceAtLeast(0L))
        _playheadFrame.value = clampedPlayhead
        val nextSelected = nextSlots.firstOrNull { clampedPlayhead in it.startFrame until it.endFrame }?.id
            ?: nextSlots.lastOrNull()?.id
        persistAndPublish(project.copy(slots = nextSlots), debounce = false) { s ->
            s.copy(
                totalFrames = if (s.hasAudio) maxOf(s.totalFrames, newTotal) else newTotal,
                currentFrame = clampedPlayhead,
                selectedSlotId = nextSelected,
                explicitSelectedSlotId = nextSlots.firstOrNull { it.id == s.explicitSelectedSlotId }?.id,
            )
        }
    }

    private fun addFreeClip(clip: ClipRef) {
        val current = _state.value
        val project = current.project ?: return
        val newSlotId = "slot-${UUID.randomUUID().toString().take(8)}"
        val lastEnd = project.slots.lastOrNull()?.endFrame ?: 0L
        val nextSlots = if (current.hasAudio && current.beatMarkerFrames.isNotEmpty() && lastEnd < current.totalFrames) {
            val nextRange = coreBridge.computeNextBeatSlotRange(
                beatFrames = current.beatMarkerFrames,
                currentEndFrame = lastEnd,
                totalFrames = current.totalFrames,
            )
            if (nextRange != null) {
                project.slots + TimelineSlot(
                    id = newSlotId,
                    startFrame = nextRange.startFrame,
                    endFrame = nextRange.endFrame,
                    kind = SlotKind.Clip(
                        clip = clip,
                        slipFrame = 0L,
                        speed = 1.0f,
                        speedRamp = SpeedRampMath.EMPTY_RAMP,
                        crop = CropTransform(1f, 0f, 0f),
                        volume = 1.0f,
                        muted = false,
                    ),
                )
            } else {
                coreBridge.appendFreeClipSlot(project, clip, newSlotId)
            }
        } else {
            coreBridge.appendFreeClipSlot(project, clip, newSlotId)
        }
        val updatedImported = mergeImportedClips(project.importedClips, clip)
        val newTotal = nextSlots.lastOrNull()?.endFrame?.coerceAtLeast(60L) ?: current.totalFrames
        val effectiveTotal = if (current.hasAudio) maxOf(current.totalFrames, newTotal) else newTotal
        val startOfNew = nextSlots.lastOrNull()?.startFrame ?: 0L
        _playheadFrame.value = startOfNew
        persistAndPublish(
            project.copy(slots = nextSlots, importedClips = updatedImported),
            debounce = false,
        ) { s ->
            s.copy(
                totalFrames = effectiveTotal,
                currentFrame = startOfNew,
                selectedSlotId = newSlotId,
                selectedAudioSegmentId = null,
            )
        }
        val msg = if (current.hasAudio && current.beatMarkerFrames.isNotEmpty() && lastEnd < current.totalFrames) {
            if (lastEnd == 0L) "Clipe adicionado na intro (até a 1ª batida)."
            else "Clipe ajustado até a próxima batida."
        } else {
            "Vídeo adicionado à timeline."
        }
        emitEffect(EditorUiEffect.ShowMessage(msg))
    }

    private fun replaceFreeClip(slotId: String, clip: ClipRef) {
        val project = _state.value.project ?: return
        val updatedSlots = project.slots.map { slot ->
            val k = slot.kind
            if (slot.id == slotId && k is SlotKind.Clip) {
                slot.copy(
                    kind = k.copy(
                        clip = clip,
                        slipFrame = 0L,
                        crop = CropTransform(1f, 0f, 0f),
                    )
                )
            } else {
                slot
            }
        }
        val updatedImported = mergeImportedClips(project.importedClips, clip)
        persistAndPublish(project.copy(slots = updatedSlots, importedClips = updatedImported), debounce = false) { it }
        emitEffect(EditorUiEffect.ShowMessage("Clipe substituído."))
    }

    private fun updateClipTrimSpeed(event: EditorUiEvent.UpdateClipTrimSpeed) {
        val project = _state.value.project ?: return
        val fps = _state.value.fpsInt
        val safeSpeed = clampSpeed(event.speed)
        val updatedSlots = project.slots.map { slot ->
            val k = slot.kind
            if (slot.id == event.slotId && k is SlotKind.Clip) {
                val safeSlip = clampSlip(event.slipFrame, k.clip.durationUs, slot.endFrame - slot.startFrame, fps, safeSpeed)
                slot.copy(
                    kind = k.copy(
                        slipFrame = safeSlip,
                        speed = safeSpeed,
                        speedRamp = SpeedRampMath.sanitize(event.speedRamp, safeSpeed),
                    )
                )
            } else {
                slot
            }
        }
        persistAndPublish(project.copy(slots = updatedSlots), debounce = false) { it }
    }

    private fun updateClipCrop(slotId: String, crop: CropTransform, propagateForward: Boolean = true) {
        val project = _state.value.project ?: return
        val safeCrop = runCatching { coreBridge.clampCropTransform(crop) }
            .getOrElse {
                val s = crop.scale.coerceIn(1.0f, 4.0f)
                val maxPan = s * 1.5f
                CropTransform(s, crop.tx.coerceIn(-maxPan, maxPan), crop.ty.coerceIn(-maxPan, maxPan))
            }
        if (propagateForward) {
            val result = ClipFramingPropagator.propagateFullFrameCropForward(
                project = project,
                sourceSlotId = slotId,
                newCrop = safeCrop,
            )
            persistAndPublish(result.value, debounce = false, recordUndo = true) { it }
            if (result.propagatedCount > 0) {
                emitEffect(
                    EditorUiEffect.ShowMessage(
                        "Enquadramento aplicado a +${result.propagatedCount} clipe(s) igual(is) adiante."
                    )
                )
            }
        } else {
            val updatedSlots = project.slots.map { slot ->
                val k = slot.kind
                if (slot.id == slotId && k is SlotKind.Clip) {
                    slot.copy(kind = k.copy(crop = safeCrop))
                } else {
                    slot
                }
            }
            persistAndPublish(project.copy(slots = updatedSlots), debounce = false, recordUndo = true) { it }
        }
    }

    private fun resolvePendingAudioCutPrompt(cutOnBeats: Boolean) {
        val current = _state.value
        val prompt = current.pendingAudioCutPrompt ?: return
        val project = current.project ?: return
        if (!cutOnBeats) {
            _state.update { it.copy(pendingAudioCutPrompt = null) }
            return
        }
        // Split existing slots cleanly at each beat frame inside the timeline range.
        var working = project
        for (beat in prompt.detectedBeatFrames) {
            val target = working.slots.firstOrNull { beat in (it.startFrame + 1L) until it.endFrame }
                ?: continue
            val newId = "slot-${UUID.randomUUID().toString().take(8)}"
            val nextSlots = runCatching {
                coreBridge.splitSlotAtFrame(working, target.id, beat, newId)
            }.getOrNull() ?: continue
            working = working.copy(slots = nextSlots)
        }
        persistAndPublish(working, debounce = false) { s ->
            s.copy(
                pendingAudioCutPrompt = null,
                selectedSlotId = working.slots.firstOrNull()?.id ?: s.selectedSlotId,
            )
        }
        emitEffect(EditorUiEffect.ShowMessage("Timeline cortada nas batidas!"))
    }

    private fun mergeImportedClips(existing: List<ClipRef>, vararg additions: ClipRef): List<ClipRef> {
        val byUri = LinkedHashMap<String, ClipRef>()
        additions.forEach { clip ->
            if (clip.uri.isNotBlank()) byUri[clip.uri] = clip
        }
        existing.forEach { clip ->
            if (clip.uri.isNotBlank()) byUri.putIfAbsent(clip.uri, clip)
        }
        return byUri.values.toList()
    }

    private fun clampSpeed(speed: Float): Float =
        runCatching { coreBridge.clampClipSpeed(speed) }.getOrElse { speed.coerceIn(0.25f, 4.0f) }

    private fun clampCropY(cropY: Float): Float =
        runCatching { coreBridge.clampBoxCropY(cropY) }.getOrElse { cropY.coerceIn(-1.5f, 1.5f) }

    /**
     * Clamps [requestedSlip] strictly inside `[0, clipFrames - 1]` so the user's chosen clip
     * moment is never wiped back to `0` on a longer trailing slot (both [PreviewPlayer] and
     * [VideoExporter] loop seamlessly when a slot extends past the clip's end).
     */
    private fun clampSlip(
        requestedSlip: Long,
        clipDurationUs: Long,
        @Suppress("UNUSED_PARAMETER") slotFrames: Long,
        fps: Int,
        @Suppress("UNUSED_PARAMETER") speed: Float,
    ): Long = runCatching {
        coreBridge.clampSlipFrameWithSpeed(
            requestedSlip = requestedSlip,
            clipDurationUs = clipDurationUs,
            slotFrames = 1L,
            fps = fps,
            speed = 1.0f,
        )
    }.getOrDefault(requestedSlip.coerceAtLeast(0L))

    private fun rebuildProjectSlots(
        project: ProjectState,
        beatFrames: List<Long>,
        totalFrames: Long,
    ): ProjectState {
        val defaultBoxId = _state.value.lastActiveBoxId
            ?.takeIf { id -> project.boxes.any { it.id == id } }
            ?: project.boxes.lastOrNull()?.id
            ?: return project
        // Preserve partial progressive boundary so tweaking beats never stretches an intro across the whole song.
        val existingEnd = project.slots.lastOrNull()?.endFrame
        val targetEnd = if (existingEnd != null && existingEnd in 1L until totalFrames) {
            existingEnd
        } else {
            totalFrames
        }
        val newSlots = runCatching {
            coreBridge.buildContiguousSlotsFromBeats(
                beatFrames = beatFrames,
                totalFrames = targetEnd,
                defaultBoxId = defaultBoxId,
            )
        }.getOrElse {
            return project
        }
        val merged = newSlots.map { slot ->
            val midFrame = slot.startFrame + (slot.endFrame - slot.startFrame) / 2L
            val matchingOld = project.slots.firstOrNull { old ->
                midFrame in old.startFrame until old.endFrame
            }
            if (matchingOld != null) slot.copy(kind = matchingOld.kind) else slot
        }
        return project.copy(slots = merged)
    }

    private fun findPrecedingBoxId(project: ProjectState, fromIndex: Int): String? {
        for (i in fromIndex downTo 0) {
            val kind = project.slots[i].kind
            if (kind is SlotKind.BoxSplit) return kind.boxId
        }
        for (i in fromIndex downTo 0) {
            val kind = project.slots[i].kind
            if (kind is SlotKind.Winner) return kind.inheritedFromBoxId
        }
        return null
    }

    private fun resolveEffectiveClip(project: ProjectState, winner: SlotKind.Winner): ClipRef? {
        winner.overrideClip?.let { return it }
        val box = project.boxes.firstOrNull { it.id == winner.inheritedFromBoxId } ?: return null
        return if (winner.side == BoxSide.A) box.clipA else box.clipB
    }

    private fun persistAndPublish(
        updatedProject: ProjectState,
        debounce: Boolean,
        recordUndo: Boolean = true,
        extraState: (EditorUiState) -> EditorUiState,
    ) {
        if (recordUndo) {
            _state.value.project?.let { prev ->
                if (prev != updatedProject) {
                    pushUndoSnapshot(prev)
                }
            }
        }
        _state.update { current ->
            extraState(
                current.copy(
                    project = updatedProject,
                    importedClips = computeImportedClips(updatedProject),
                    canUndo = undoStack.isNotEmpty(),
                    canRedo = redoStack.isNotEmpty(),
                )
            )
        }
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            if (debounce) {
                delay(300L)
            }
            runCatching { projectRepository.saveProject(updatedProject) }
        }
    }

    private fun emitEffect(effect: EditorUiEffect) {
        viewModelScope.launch { _effects.send(effect) }
    }
}

private val EXTRACTED_AUDIO_HASH_REGEX = Regex("^audio_[0-9a-fA-F]{8,}(\\.[a-zA-Z0-9]+)?$")

internal fun sanitizeAudioDisplayName(raw: String?): String {
    if (raw.isNullOrBlank()) return "Áudio"
    val decoded = raw
        .substringAfterLast('/')
        .substringAfterLast(':')
        .substringBefore('?')
        .trim()
    return when {
        decoded.isBlank() -> "Áudio"
        EXTRACTED_AUDIO_HASH_REGEX.matches(decoded) -> "Áudio extraído"
        else -> decoded
    }
}
