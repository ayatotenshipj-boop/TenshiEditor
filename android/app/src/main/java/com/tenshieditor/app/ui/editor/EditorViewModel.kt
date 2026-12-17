package com.tenshieditor.app.ui.editor

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tenshieditor.app.core.CoreBridge
import com.tenshieditor.app.data.ProjectRepository
import com.tenshieditor.app.data.SettingsRepository
import com.tenshieditor.core.AspectRatio
import com.tenshieditor.core.BeatOnset
import com.tenshieditor.core.BoxSide
import com.tenshieditor.core.BoxSplitGeometry
import com.tenshieditor.core.ClipBox
import com.tenshieditor.core.ClipRef
import com.tenshieditor.core.CropTransform
import com.tenshieditor.core.Fps
import com.tenshieditor.core.ProjectState
import com.tenshieditor.core.SlotKind
import com.tenshieditor.core.TimelineSlot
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
    val canUndo: Boolean = false,
    val selectedSlotId: String? = null,
    val activeSheet: EditorActiveSheet = EditorActiveSheet.NONE,
    val detectedBpm: Float = 0f,
    val cachedOnsets: List<BeatOnset> = emptyList(),
    val beatSensitivity: Float = 0.45f,
    val beatMarkerFrames: List<Long> = emptyList(),
    val tapSyncHistory: List<Long> = emptyList(),
    val waveformPeaks: List<Float> = emptyList(),
    val hapticsEnabled: Boolean = true,
    val errorMessage: String? = null,
) {
    val fpsInt: Int
        get() = if (project?.fps == Fps.FPS30) 30 else 60

    val canvasWidth: Int
        get() = 1080

    val canvasHeight: Int
        get() = if (project?.aspectRatio == AspectRatio.RATIO4X5) 1350 else 1440

    val selectedSlot: TimelineSlot?
        get() = project?.slots?.firstOrNull { it.id == selectedSlotId }
            ?: project?.slots?.firstOrNull { currentFrame in it.startFrame until it.endFrame }
            ?: project?.slots?.firstOrNull()

    val isPlayheadOnBeat: Boolean
        get() = beatMarkerFrames.any { abs(it - currentFrame) <= 3L }
}

sealed interface EditorUiEvent {
    data class LoadProject(val projectId: String) : EditorUiEvent
    data object TogglePlayback : EditorUiEvent
    data object PausePlayback : EditorUiEvent
    data class SetScrubbing(val isScrubbing: Boolean) : EditorUiEvent
    data class ScrubToFrame(val frame: Long) : EditorUiEvent
    data class NudgeFrame(val delta: Long) : EditorUiEvent
    data class JumpKick(val direction: Int) : EditorUiEvent
    data object ToggleBeatAtPlayhead : EditorUiEvent
    data object ToggleGrid : EditorUiEvent
    data object ToggleSnap : EditorUiEvent
    data class ChangeTimelineZoom(val delta: Float) : EditorUiEvent
    data object Undo : EditorUiEvent
    data class SelectSlot(val slotId: String) : EditorUiEvent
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
    ) : EditorUiEvent

    data class AnalyzeAudioPcmBytes(
        val audioUri: String,
        val isAacCompatible: Boolean,
        val pcmI16Le: ByteArray,
        val sampleRate: Int,
        val durationUs: Long,
    ) : EditorUiEvent {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is AnalyzeAudioPcmBytes) return false
            return audioUri == other.audioUri &&
                isAacCompatible == other.isAacCompatible &&
                pcmI16Le.contentEquals(other.pcmI16Le) &&
                sampleRate == other.sampleRate &&
                durationUs == other.durationUs
        }

        override fun hashCode(): Int {
            var result = audioUri.hashCode()
            result = 31 * result + isAacCompatible.hashCode()
            result = 31 * result + pcmI16Le.contentHashCode()
            result = 31 * result + sampleRate
            result = 31 * result + durationUs.hashCode()
            return result
        }
    }

    data class UpdateBeatSensitivity(val sensitivity: Float) : EditorUiEvent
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
    ) : EditorUiEvent
    data class AssignBoxToSlot(val slotId: String, val boxId: String) : EditorUiEvent
    data class AssignWinnerToSlot(val slotId: String, val side: BoxSide) : EditorUiEvent
    data class OverrideWinnerClip(val slotId: String, val clip: ClipRef) : EditorUiEvent
    data class UpdateWinnerCrop(val slotId: String, val crop: CropTransform) : EditorUiEvent
    data class ResetWinnerCrop(val slotId: String) : EditorUiEvent
    data class UpdateWinnerSlip(val slotId: String, val requestedSlipFrame: Long) : EditorUiEvent
    data class UpdateWinnerTrimSpeed(
        val slotId: String,
        val slipFrame: Long,
        val speed: Float,
    ) : EditorUiEvent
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

    private val _effects = Channel<EditorUiEffect>(Channel.BUFFERED)
    val effects: Flow<EditorUiEffect> = _effects.receiveAsFlow()

    private val undoStack = ArrayDeque<ProjectState>()
    private var debouncedSaveJob: Job? = null

    fun computeSplitGeometry(): BoxSplitGeometry {
        val current = _state.value
        return coreBridge.computeBoxSplitRects(current.canvasWidth, current.canvasHeight)
    }

    fun onEvent(event: EditorUiEvent) {
        when (event) {
            is EditorUiEvent.LoadProject -> loadProject(event.projectId)
            EditorUiEvent.TogglePlayback -> _state.update { it.copy(isPlaying = !it.isPlaying) }
            EditorUiEvent.PausePlayback -> _state.update { it.copy(isPlaying = false) }
            is EditorUiEvent.SetScrubbing -> _state.update {
                it.copy(
                    isScrubbing = event.isScrubbing,
                    isPlaying = if (event.isScrubbing) false else it.isPlaying,
                )
            }
            is EditorUiEvent.ScrubToFrame -> scrubToFrame(event.frame)
            is EditorUiEvent.NudgeFrame -> scrubToFrame(_state.value.currentFrame + event.delta)
            is EditorUiEvent.JumpKick -> jumpKick(event.direction)
            EditorUiEvent.ToggleBeatAtPlayhead -> toggleBeatAtPlayhead()
            EditorUiEvent.ToggleGrid -> _state.update { it.copy(showGrid = !it.showGrid) }
            EditorUiEvent.ToggleSnap -> _state.update { it.copy(snapEnabled = !it.snapEnabled) }
            is EditorUiEvent.ChangeTimelineZoom -> _state.update {
                it.copy(timelineZoom = (it.timelineZoom + event.delta).coerceIn(0.5f, 2.5f))
            }
            EditorUiEvent.Undo -> performUndo()
            is EditorUiEvent.SelectSlot -> _state.update { it.copy(selectedSlotId = event.slotId) }
            is EditorUiEvent.OpenSheet -> _state.update {
                it.copy(activeSheet = event.sheet, isTapSyncBarOpen = false)
            }
            EditorUiEvent.DismissSheet -> _state.update { it.copy(activeSheet = EditorActiveSheet.NONE) }
            is EditorUiEvent.SetTapSyncBarOpen -> _state.update {
                it.copy(
                    isTapSyncBarOpen = event.open,
                    activeSheet = if (event.open) EditorActiveSheet.NONE else it.activeSheet,
                )
            }
            is EditorUiEvent.ReportError -> emitEffect(EditorUiEffect.ShowMessage(event.message))
            is EditorUiEvent.AnalyzeAudioPcm -> analyzeAudioFloats(event)
            is EditorUiEvent.AnalyzeAudioPcmBytes -> analyzeAudioBytes(event)
            is EditorUiEvent.UpdateBeatSensitivity -> updateBeatSensitivity(event.sensitivity)
            is EditorUiEvent.ImportBeatBytes -> importBeatFile(event.fileName, event.bytes)
            EditorUiEvent.TapSyncAtCurrentFrame -> tapSyncAtCurrentFrame()
            EditorUiEvent.UndoLastTapSync -> undoLastTapSync()
            is EditorUiEvent.NudgeBeatMarker -> nudgeBeatMarker(event.markerFrame, event.deltaFrames)
            is EditorUiEvent.RemoveBeatMarker -> removeBeatMarker(event.markerFrame)
            EditorUiEvent.ClearBeatMarkers -> clearBeatMarkers()
            is EditorUiEvent.CreateBox -> createBox(event)
            is EditorUiEvent.ReplaceBoxClip -> replaceBoxClip(event.boxId, event.side, event.clip)
            is EditorUiEvent.UpdateBoxClipTrimSpeed -> updateBoxClipTrimSpeed(event)
            is EditorUiEvent.AssignBoxToSlot -> assignBoxToSlot(event.slotId, event.boxId)
            is EditorUiEvent.AssignWinnerToSlot -> assignWinner(event.slotId, event.side)
            is EditorUiEvent.OverrideWinnerClip -> overrideWinnerClip(event.slotId, event.clip)
            is EditorUiEvent.UpdateWinnerCrop -> updateWinnerCrop(event.slotId, event.crop)
            is EditorUiEvent.ResetWinnerCrop -> updateWinnerCrop(event.slotId, CropTransform(1f, 0f, 0f))
            is EditorUiEvent.UpdateWinnerSlip -> updateWinnerSlip(event.slotId, event.requestedSlipFrame)
            is EditorUiEvent.UpdateWinnerTrimSpeed -> updateWinnerTrimSpeed(event)
            EditorUiEvent.RequestExport -> requestExport()
        }
    }

    private fun pushUndoSnapshot(project: ProjectState) {
        if (undoStack.size >= 20) {
            undoStack.removeFirst()
        }
        undoStack.addLast(project)
    }

    private fun performUndo() {
        val previous = undoStack.removeLastOrNull()
        if (previous == null) {
            emitEffect(EditorUiEffect.ShowMessage("Nada para desfazer."))
            return
        }
        val totalFrames = previous.slots.lastOrNull()?.endFrame?.coerceAtLeast(60L)
            ?: _state.value.totalFrames
        val markers = previous.beatMarkerFrames
        persistAndPublish(previous, debounce = false, recordUndo = false) { s ->
            s.copy(
                totalFrames = totalFrames,
                beatMarkerFrames = markers,
                selectedSlotId = previous.slots.firstOrNull { it.id == s.selectedSlotId }?.id
                    ?: previous.slots.firstOrNull()?.id,
                canUndo = undoStack.isNotEmpty(),
            )
        }
        emitEffect(EditorUiEffect.ShowMessage("Ação desfeita."))
    }

    private fun loadProject(projectId: String) {
        // Guard against redundant reload when returning from MediaPicker or ClipTrimSpeed:
        // preserves live in-memory project, undoStack, currentFrame, zoom, grid, and cachedOnsets.
        val current = _state.value
        if (current.project?.id == projectId && !current.isLoading && current.errorMessage == null) {
            return
        }
        debouncedSaveJob?.cancel()
        undoStack.clear()
        viewModelScope.launch {
            _state.update {
                EditorUiState(
                    isLoading = true,
                    hapticsEnabled = settingsRepository.settings.value.hapticFeedbackEnabled,
                )
            }
            val loaded = projectRepository.getProject(projectId)
            if (loaded == null) {
                _state.update { it.copy(isLoading = false, errorMessage = "Projeto não encontrado.") }
                return@launch
            }
            val totalFrames = loaded.slots.lastOrNull()?.endFrame?.coerceAtLeast(60L)
                ?: ((loaded.beatMarkerFrames.maxOrNull() ?: 540L) + 60L).coerceAtLeast(600L)
            val markers = if (loaded.beatMarkerFrames.isNotEmpty()) {
                loaded.beatMarkerFrames
            } else {
                loaded.slots.drop(1).map { it.startFrame }
            }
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
                    canUndo = false,
                    activeSheet = EditorActiveSheet.NONE,
                    detectedBpm = loaded.detectedBpm,
                    cachedOnsets = emptyList(),
                    beatSensitivity = loaded.beatSensitivity.coerceIn(0f, 1f),
                    beatMarkerFrames = markers,
                    tapSyncHistory = emptyList(),
                    waveformPeaks = loaded.waveformPeaks,
                    selectedSlotId = loaded.slots.firstOrNull()?.id,
                    hapticsEnabled = settingsRepository.settings.value.hapticFeedbackEnabled,
                    errorMessage = null,
                )
            }
        }
    }

    private fun scrubToFrame(frame: Long) {
        val total = _state.value.totalFrames.coerceAtLeast(1L)
        val clamped = frame.coerceIn(0L, total - 1L)
        val hitMarker = _state.value.beatMarkerFrames.contains(clamped)
        _state.update { current ->
            val matchingSlot = current.project?.slots?.firstOrNull {
                clamped in it.startFrame until it.endFrame
            }
            current.copy(
                currentFrame = clamped,
                selectedSlotId = matchingSlot?.id ?: current.selectedSlotId,
            )
        }
        if (hitMarker && _state.value.hapticsEnabled) {
            emitEffect(EditorUiEffect.TriggerHapticTick)
        }
    }

    private fun jumpKick(direction: Int) {
        val current = _state.value
        val markers = current.beatMarkerFrames
        val target = if (direction > 0) {
            markers.firstOrNull { it > current.currentFrame + 2L } ?: 0L
        } else {
            markers.lastOrNull { it < current.currentFrame - 2L } ?: 0L
        }
        scrubToFrame(target)
        if (current.hapticsEnabled) {
            emitEffect(EditorUiEffect.TriggerHapticTick)
        }
    }

    private fun toggleBeatAtPlayhead() {
        val current = _state.value
        val project = current.project ?: return
        val frame = current.currentFrame
        if (frame <= 0L || frame >= current.totalFrames) {
            emitEffect(EditorUiEffect.ShowMessage("Posicione a agulha depois do frame 0."))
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
                beatMarkerFrames = nextMarkers,
                selectedSlotId = updatedProject.slots.firstOrNull {
                    s.currentFrame in it.startFrame until it.endFrame
                }?.id ?: s.selectedSlotId,
            )
        }
        if (current.hapticsEnabled) {
            emitEffect(EditorUiEffect.TriggerHapticTick)
        }
        emitEffect(
            EditorUiEffect.ShowMessage(
                if (nearby != null) "Batida removida." else "Batida marcada no frame F$frame."
            )
        )
    }

    private fun nudgeBeatMarker(markerFrame: Long, deltaFrames: Long) {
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
        val currentProject = _state.value.project ?: return
        val fps = _state.value.fpsInt
        viewModelScope.launch {
            runCatching {
                withContext(defaultDispatcher) {
                    val beats = coreBridge.detectBeatsPcm(event.monoSamples, event.sampleRate)
                    val peaks = coreBridge.computeWaveformPeaks(event.monoSamples, waveformBucketCount)
                    val totalFrames = coreBridge.snapUsToFrame(event.durationUs, fps).coerceAtLeast(fps.toLong())
                    Triple(beats, peaks, totalFrames)
                }
            }.onSuccess { (beats, peaks, totalFrames) ->
                applyAudioAnalysis(
                    currentProject = currentProject,
                    audioUri = event.audioUri,
                    isAacCompatible = event.isAacCompatible,
                    beats = beats,
                    peaks = peaks,
                    totalFrames = totalFrames,
                    fps = fps,
                )
            }.onFailure { err ->
                emitEffect(EditorUiEffect.ShowMessage("Erro na análise de áudio: ${err.message}"))
            }
        }
    }

    private fun analyzeAudioBytes(event: EditorUiEvent.AnalyzeAudioPcmBytes) {
        val currentProject = _state.value.project ?: return
        val fps = _state.value.fpsInt
        viewModelScope.launch {
            runCatching {
                withContext(defaultDispatcher) {
                    val beats = coreBridge.detectBeatsPcmI16Bytes(event.pcmI16Le, event.sampleRate)
                    val peaks = coreBridge.computeWaveformPeaksI16Bytes(event.pcmI16Le, waveformBucketCount)
                    val totalFrames = coreBridge.snapUsToFrame(event.durationUs, fps).coerceAtLeast(fps.toLong())
                    Triple(beats, peaks, totalFrames)
                }
            }.onSuccess { (beats, peaks, totalFrames) ->
                applyAudioAnalysis(
                    currentProject = currentProject,
                    audioUri = event.audioUri,
                    isAacCompatible = event.isAacCompatible,
                    beats = beats,
                    peaks = peaks,
                    totalFrames = totalFrames,
                    fps = fps,
                )
            }.onFailure { err ->
                emitEffect(EditorUiEffect.ShowMessage("Erro na análise de áudio: ${err.message}"))
            }
        }
    }

    private fun applyAudioAnalysis(
        currentProject: ProjectState,
        audioUri: String,
        isAacCompatible: Boolean,
        beats: com.tenshieditor.core.BeatAnalysisResult,
        peaks: List<Float>,
        totalFrames: Long,
        fps: Int,
    ) {
        val sensitivity = _state.value.beatSensitivity
        val markers = coreBridge.filterOnsetsBySensitivity(
            onsets = beats.onsets,
            sensitivity = sensitivity,
            fps = fps,
        )
        val baseProject = currentProject.copy(
            audioUri = audioUri,
            audioIsAacCompatible = isAacCompatible,
            beatMarkerFrames = markers,
            waveformPeaks = peaks,
            detectedBpm = beats.bpm,
            beatSensitivity = sensitivity,
        )
        val updatedProject = rebuildProjectSlots(
            project = baseProject,
            beatFrames = markers,
            totalFrames = totalFrames,
        )
        persistAndPublish(updatedProject, debounce = false) { s ->
            s.copy(
                detectedBpm = beats.bpm,
                cachedOnsets = beats.onsets,
                beatMarkerFrames = markers,
                waveformPeaks = peaks,
                totalFrames = totalFrames,
                selectedSlotId = updatedProject.slots.firstOrNull()?.id ?: s.selectedSlotId,
            )
        }
        emitEffect(EditorUiEffect.ShowMessage("${markers.size} batidas detectadas (${beats.bpm.toInt()} BPM)."))
    }

    private fun updateBeatSensitivity(sensitivity: Float) {
        val clamped = sensitivity.coerceIn(0f, 1f)
        val current = _state.value
        val project = current.project ?: return
        if (current.cachedOnsets.isEmpty()) {
            _state.update { it.copy(beatSensitivity = clamped) }
            return
        }
        val markers = runCatching {
            coreBridge.filterOnsetsBySensitivity(
                onsets = current.cachedOnsets,
                sensitivity = clamped,
                fps = current.fpsInt,
            )
        }.getOrElse {
            emitEffect(EditorUiEffect.ShowMessage("Falha ao filtrar batidas: ${it.message}"))
            return
        }
        val updatedProject = rebuildProjectSlots(
            project = project.copy(beatMarkerFrames = markers, beatSensitivity = clamped),
            beatFrames = markers,
            totalFrames = current.totalFrames,
        )
        persistAndPublish(updatedProject, debounce = true) { s ->
            s.copy(
                beatSensitivity = clamped,
                beatMarkerFrames = markers,
            )
        }
    }

    private fun importBeatFile(fileName: String, bytes: ByteArray) {
        val project = _state.value.project ?: return
        val fps = _state.value.fpsInt
        viewModelScope.launch {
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
                val maxFrame = (sheet.snappedFrames.maxOrNull() ?: 0L) + fps.toLong()
                val totalFrames = maxOf(_state.value.totalFrames, maxFrame)
                val updatedProject = rebuildProjectSlots(
                    project = project.copy(beatMarkerFrames = sheet.snappedFrames),
                    beatFrames = sheet.snappedFrames,
                    totalFrames = totalFrames,
                )
                persistAndPublish(updatedProject, debounce = false) { s ->
                    s.copy(
                        beatMarkerFrames = sheet.snappedFrames,
                        totalFrames = totalFrames,
                        activeSheet = EditorActiveSheet.NONE,
                    )
                }
                emitEffect(EditorUiEffect.ShowMessage("${sheet.snappedFrames.size} batidas importadas."))
            }.onFailure { err ->
                emitEffect(EditorUiEffect.ShowMessage("Arquivo rejeitado: ${err.message}"))
            }
        }
    }

    private fun tapSyncAtCurrentFrame() {
        val current = _state.value
        val project = current.project ?: return
        val frame = current.currentFrame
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
        val project = _state.value.project ?: return
        val boxIndex = project.boxes.size + 1
        val resolvedName = event.name.trim().ifEmpty { "Caixa $boxIndex" }
        val newBox = ClipBox(
            id = "box-${UUID.randomUUID().toString().take(8)}",
            name = resolvedName,
            clipA = event.clipA,
            clipB = event.clipB,
            clipASlipFrame = 0L,
            clipASpeed = 1.0f,
            clipACropY = 0.0f,
            clipBSlipFrame = 0L,
            clipBSpeed = 1.0f,
            clipBCropY = 0.0f,
        )
        val updatedBoxes = project.boxes + newBox
        val updatedSlots = if (project.slots.isEmpty()) {
            runCatching {
                coreBridge.buildContiguousSlotsFromBeats(
                    beatFrames = _state.value.beatMarkerFrames,
                    totalFrames = _state.value.totalFrames,
                    defaultBoxId = newBox.id,
                )
            }.getOrElse {
                emitEffect(EditorUiEffect.ShowMessage("Falha ao criar blocos: ${it.message}"))
                return
            }
        } else {
            project.slots
        }
        val updatedProject = project.copy(boxes = updatedBoxes, slots = updatedSlots)
        persistAndPublish(updatedProject, debounce = false) { s ->
            s.copy(selectedSlotId = s.selectedSlotId ?: updatedSlots.firstOrNull()?.id)
        }
    }

    private fun replaceBoxClip(boxId: String, side: BoxSide, clip: ClipRef) {
        val project = _state.value.project ?: return
        val updatedBoxes = project.boxes.map { box ->
            if (box.id == boxId) {
                if (side == BoxSide.A) {
                    box.copy(clipA = clip, clipASlipFrame = 0L, clipASpeed = 1.0f, clipACropY = 0.0f)
                } else {
                    box.copy(clipB = clip, clipBSlipFrame = 0L, clipBSpeed = 1.0f, clipBCropY = 0.0f)
                }
            } else {
                box
            }
        }
        persistAndPublish(project.copy(boxes = updatedBoxes), debounce = false) { it }
    }

    private fun updateBoxClipTrimSpeed(event: EditorUiEvent.UpdateBoxClipTrimSpeed) {
        val project = _state.value.project ?: return
        val fps = _state.value.fpsInt
        val slotFrames = (_state.value.selectedSlot?.let { it.endFrame - it.startFrame } ?: fps.toLong())
            .coerceAtLeast(1L)
        val safeSpeed = runCatching { coreBridge.clampClipSpeed(event.speed) }
            .getOrElse { event.speed.coerceIn(0.25f, 4.0f) }
        val safeCropY = runCatching { coreBridge.clampBoxCropY(event.cropY) }
            .getOrElse { event.cropY.coerceIn(-0.5f, 0.5f) }

        val updatedBoxes = project.boxes.map { box ->
            if (box.id == event.boxId) {
                val clipDur = if (event.side == BoxSide.A) box.clipA.durationUs else box.clipB.durationUs
                val safeSlip = runCatching {
                    coreBridge.clampSlipFrameWithSpeed(event.slipFrame, clipDur, slotFrames, fps, safeSpeed)
                }.getOrDefault(event.slipFrame.coerceAtLeast(0L))
                if (event.side == BoxSide.A) {
                    box.copy(clipASlipFrame = safeSlip, clipASpeed = safeSpeed, clipACropY = safeCropY)
                } else {
                    box.copy(clipBSlipFrame = safeSlip, clipBSpeed = safeSpeed, clipBCropY = safeCropY)
                }
            } else {
                box
            }
        }
        persistAndPublish(project.copy(boxes = updatedBoxes), debounce = false) { it }
        emitEffect(EditorUiEffect.ShowMessage("Momento e velocidade (%.2fx) aplicados.".format(safeSpeed)))
    }

    private fun assignBoxToSlot(slotId: String, boxId: String) {
        val project = _state.value.project ?: return
        if (project.boxes.none { it.id == boxId }) return
        val updatedSlots = project.slots.map { slot ->
            if (slot.id == slotId) {
                slot.copy(kind = SlotKind.BoxSplit(boxId = boxId))
            } else {
                slot
            }
        }
        persistAndPublish(project.copy(slots = updatedSlots), debounce = false) { it }
    }

    private fun assignWinner(slotId: String, side: BoxSide) {
        val project = _state.value.project ?: return
        val slotIndex = project.slots.indexOfFirst { it.id == slotId }
        if (slotIndex < 0) return

        val inheritedBoxId = findPrecedingBoxId(project, slotIndex)
            ?: project.boxes.firstOrNull()?.id
            ?: return

        val updatedSlots = project.slots.mapIndexed { idx, slot ->
            if (idx == slotIndex) {
                slot.copy(
                    kind = SlotKind.Winner(
                        inheritedFromBoxId = inheritedBoxId,
                        side = side,
                        overrideClip = null,
                        slipFrame = 0L,
                        speed = 1.0f,
                        crop = CropTransform(scale = 1.0f, tx = 0.0f, ty = 0.0f),
                    )
                )
            } else {
                slot
            }
        }
        persistAndPublish(project.copy(slots = updatedSlots), debounce = false) { it }
    }

    private fun overrideWinnerClip(slotId: String, clip: ClipRef) {
        val project = _state.value.project ?: return
        val updatedSlots = project.slots.map { slot ->
            if (slot.id == slotId) {
                val currentKind = slot.kind
                if (currentKind is SlotKind.Winner) {
                    slot.copy(kind = currentKind.copy(overrideClip = clip, slipFrame = 0L, speed = 1.0f))
                } else {
                    slot
                }
            } else {
                slot
            }
        }
        persistAndPublish(project.copy(slots = updatedSlots), debounce = false) { it }
    }

    private fun updateWinnerCrop(slotId: String, crop: CropTransform) {
        val project = _state.value.project ?: return
        val safeCrop = runCatching { coreBridge.clampCropTransform(crop) }
            .getOrElse {
                val s = crop.scale.coerceIn(1.0f, 4.0f)
                val maxPan = (s - 1.0f) * 0.5f
                CropTransform(s, crop.tx.coerceIn(-maxPan, maxPan), crop.ty.coerceIn(-maxPan, maxPan))
            }
        val updatedSlots = project.slots.map { slot ->
            if (slot.id == slotId && slot.kind is SlotKind.Winner) {
                val winner = slot.kind as SlotKind.Winner
                slot.copy(kind = winner.copy(crop = safeCrop))
            } else {
                slot
            }
        }
        persistAndPublish(project.copy(slots = updatedSlots), debounce = true, recordUndo = false) { it }
    }

    private fun updateWinnerSlip(slotId: String, requestedSlipFrame: Long) {
        val project = _state.value.project ?: return
        val fps = _state.value.fpsInt
        val updatedSlots = project.slots.map { slot ->
            if (slot.id == slotId && slot.kind is SlotKind.Winner) {
                val winner = slot.kind as SlotKind.Winner
                val clip = resolveEffectiveClip(project, winner)
                val safeSlip = if (clip != null) {
                    runCatching {
                        coreBridge.clampSlipFrameWithSpeed(
                            requestedSlip = requestedSlipFrame,
                            clipDurationUs = clip.durationUs,
                            slotFrames = slot.endFrame - slot.startFrame,
                            fps = fps,
                            speed = winner.speed,
                        )
                    }.getOrDefault(0L)
                } else {
                    0L
                }
                slot.copy(kind = winner.copy(slipFrame = safeSlip))
            } else {
                slot
            }
        }
        persistAndPublish(project.copy(slots = updatedSlots), debounce = true) { it }
    }

    private fun updateWinnerTrimSpeed(event: EditorUiEvent.UpdateWinnerTrimSpeed) {
        val project = _state.value.project ?: return
        val fps = _state.value.fpsInt
        val safeSpeed = runCatching { coreBridge.clampClipSpeed(event.speed) }
            .getOrElse { event.speed.coerceIn(0.25f, 4.0f) }

        val updatedSlots = project.slots.map { slot ->
            if (slot.id == event.slotId && slot.kind is SlotKind.Winner) {
                val winner = slot.kind as SlotKind.Winner
                val clip = resolveEffectiveClip(project, winner)
                val safeSlip = if (clip != null) {
                    runCatching {
                        coreBridge.clampSlipFrameWithSpeed(
                            requestedSlip = event.slipFrame,
                            clipDurationUs = clip.durationUs,
                            slotFrames = slot.endFrame - slot.startFrame,
                            fps = fps,
                            speed = safeSpeed,
                        )
                    }.getOrDefault(0L)
                } else {
                    0L
                }
                slot.copy(kind = winner.copy(slipFrame = safeSlip, speed = safeSpeed))
            } else {
                slot
            }
        }
        persistAndPublish(project.copy(slots = updatedSlots), debounce = false) { it }
        emitEffect(EditorUiEffect.ShowMessage("Momento e velocidade (%.2fx) aplicados.".format(safeSpeed)))
    }

    private fun requestExport() {
        val project = _state.value.project ?: return
        runCatching { coreBridge.validateTimeline(project) }
            .onSuccess { emitEffect(EditorUiEffect.StartExport(project)) }
            .onFailure { err ->
                emitEffect(EditorUiEffect.ShowMessage("Timeline incompleta: ${err.message}"))
            }
    }

    private fun rebuildProjectSlots(
        project: ProjectState,
        beatFrames: List<Long>,
        totalFrames: Long,
    ): ProjectState {
        val defaultBoxId = project.boxes.firstOrNull()?.id ?: return project
        val newSlots = runCatching {
            coreBridge.buildContiguousSlotsFromBeats(
                beatFrames = beatFrames,
                totalFrames = totalFrames,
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
            when (val kind = project.slots[i].kind) {
                is SlotKind.BoxSplit -> return kind.boxId
                is SlotKind.Winner -> return kind.inheritedFromBoxId
            }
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
                    canUndo = undoStack.isNotEmpty(),
                )
            )
        }
        debouncedSaveJob?.cancel()
        if (debounce) {
            debouncedSaveJob = viewModelScope.launch {
                delay(300L)
                runCatching { projectRepository.saveProject(updatedProject) }
            }
        } else {
            viewModelScope.launch {
                runCatching { projectRepository.saveProject(updatedProject) }
            }
        }
    }

    private fun emitEffect(effect: EditorUiEffect) {
        viewModelScope.launch { _effects.send(effect) }
    }
}
