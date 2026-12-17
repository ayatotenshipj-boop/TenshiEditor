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
import com.tenshieditor.core.SplitAxis
import com.tenshieditor.core.TimelineSlot
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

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
}

sealed interface EditorUiEvent {
    data class LoadProject(val projectId: String) : EditorUiEvent
    data object TogglePlayback : EditorUiEvent
    data class ScrubToFrame(val frame: Long) : EditorUiEvent
    data class SelectSlot(val slotId: String) : EditorUiEvent
    data class OpenSheet(val sheet: EditorActiveSheet) : EditorUiEvent
    data object DismissSheet : EditorUiEvent

    // Sync events
    data class AnalyzeAudioPcm(
        val audioUri: String,
        val isAacCompatible: Boolean,
        val monoSamples: List<Float>,
        val sampleRate: Int,
        val durationUs: Long,
    ) : EditorUiEvent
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

    // Caixas & Winner events
    data class CreateBox(
        val name: String,
        val clipA: ClipRef,
        val clipB: ClipRef,
        val splitAxis: SplitAxis = SplitAxis.TOP_BOTTOM,
    ) : EditorUiEvent
    data class ToggleBoxSplitAxis(val boxId: String) : EditorUiEvent
    data class AssignBoxToSlot(val slotId: String, val boxId: String) : EditorUiEvent
    data class AssignWinnerToSlot(val slotId: String, val side: BoxSide) : EditorUiEvent
    data class OverrideWinnerClip(val slotId: String, val clip: ClipRef) : EditorUiEvent
    data class UpdateWinnerCrop(val slotId: String, val crop: CropTransform) : EditorUiEvent
    data class UpdateWinnerSlip(val slotId: String, val requestedSlipFrame: Long) : EditorUiEvent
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

    fun computeSplitGeometry(axis: SplitAxis): BoxSplitGeometry {
        val current = _state.value
        return coreBridge.computeBoxSplitRects(current.canvasWidth, current.canvasHeight, axis)
    }

    fun onEvent(event: EditorUiEvent) {
        when (event) {
            is EditorUiEvent.LoadProject -> loadProject(event.projectId)
            EditorUiEvent.TogglePlayback -> _state.update { it.copy(isPlaying = !it.isPlaying) }
            is EditorUiEvent.ScrubToFrame -> scrubToFrame(event.frame)
            is EditorUiEvent.SelectSlot -> _state.update { it.copy(selectedSlotId = event.slotId) }
            is EditorUiEvent.OpenSheet -> _state.update { it.copy(activeSheet = event.sheet) }
            EditorUiEvent.DismissSheet -> _state.update { it.copy(activeSheet = EditorActiveSheet.NONE) }
            is EditorUiEvent.AnalyzeAudioPcm -> analyzeAudio(event)
            is EditorUiEvent.UpdateBeatSensitivity -> updateBeatSensitivity(event.sensitivity)
            is EditorUiEvent.ImportBeatBytes -> importBeatFile(event.fileName, event.bytes)
            EditorUiEvent.TapSyncAtCurrentFrame -> tapSyncAtCurrentFrame()
            EditorUiEvent.UndoLastTapSync -> undoLastTapSync()
            is EditorUiEvent.CreateBox -> createBox(event)
            is EditorUiEvent.ToggleBoxSplitAxis -> toggleBoxSplitAxis(event.boxId)
            is EditorUiEvent.AssignBoxToSlot -> assignBoxToSlot(event.slotId, event.boxId)
            is EditorUiEvent.AssignWinnerToSlot -> assignWinner(event.slotId, event.side)
            is EditorUiEvent.OverrideWinnerClip -> overrideWinnerClip(event.slotId, event.clip)
            is EditorUiEvent.UpdateWinnerCrop -> updateWinnerCrop(event.slotId, event.crop)
            is EditorUiEvent.UpdateWinnerSlip -> updateWinnerSlip(event.slotId, event.requestedSlipFrame)
            EditorUiEvent.RequestExport -> requestExport()
        }
    }

    private fun loadProject(projectId: String) {
        viewModelScope.launch {
            _state.update { it.copy(isLoading = true, errorMessage = null) }
            val loaded = projectRepository.getProject(projectId)
            if (loaded == null) {
                _state.update { it.copy(isLoading = false, errorMessage = "Projeto não encontrado.") }
                return@launch
            }
            val totalFrames = loaded.slots.lastOrNull()?.endFrame?.coerceAtLeast(60L) ?: 600L
            val markers = loaded.slots.drop(1).map { it.startFrame }
            _state.update {
                it.copy(
                    project = loaded,
                    isLoading = false,
                    totalFrames = totalFrames,
                    beatMarkerFrames = markers,
                    selectedSlotId = loaded.slots.firstOrNull()?.id,
                    hapticsEnabled = settingsRepository.settings.value.hapticFeedbackEnabled,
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

    private fun analyzeAudio(event: EditorUiEvent.AnalyzeAudioPcm) {
        val currentProject = _state.value.project ?: return
        val fps = _state.value.fpsInt
        viewModelScope.launch {
            val analysis = withContext(defaultDispatcher) {
                val beats = coreBridge.detectBeatsPcm(event.monoSamples, event.sampleRate)
                val peaks = coreBridge.computeWaveformPeaks(event.monoSamples, waveformBucketCount)
                val totalFrames = coreBridge.snapUsToFrame(event.durationUs, fps).coerceAtLeast(fps.toLong())
                Triple(beats, peaks, totalFrames)
            }
            val (beats, peaks, totalFrames) = analysis
            val markers = coreBridge.filterOnsetsBySensitivity(
                onsets = beats.onsets,
                sensitivity = _state.value.beatSensitivity,
                fps = fps,
            )
            val updatedProject = rebuildProjectSlots(
                project = currentProject.copy(
                    audioUri = event.audioUri,
                    audioIsAacCompatible = event.isAacCompatible,
                ),
                beatFrames = markers,
                totalFrames = totalFrames,
            )
            persistAndPublish(updatedProject) { s ->
                s.copy(
                    detectedBpm = beats.bpm,
                    cachedOnsets = beats.onsets,
                    beatMarkerFrames = markers,
                    waveformPeaks = peaks,
                    totalFrames = totalFrames,
                )
            }
        }
    }

    private fun updateBeatSensitivity(sensitivity: Float) {
        val clamped = sensitivity.coerceIn(0f, 1f)
        val current = _state.value
        val project = current.project ?: return
        if (current.cachedOnsets.isEmpty()) {
            _state.update { it.copy(beatSensitivity = clamped) }
            return
        }
        // Instant zero-recompute filtering in Rust.
        val markers = coreBridge.filterOnsetsBySensitivity(
            onsets = current.cachedOnsets,
            sensitivity = clamped,
            fps = current.fpsInt,
        )
        val updatedProject = rebuildProjectSlots(project, markers, current.totalFrames)
        persistAndPublish(updatedProject) { s ->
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
                    if (fileName.lowercase().endsWith(".amproj")) {
                        coreBridge.parseAmprojBytes(bytes, fps)
                    } else {
                        coreBridge.parseBeatXml(bytes, fps)
                    }
                }
            }.onSuccess { sheet ->
                val maxFrame = (sheet.snappedFrames.maxOrNull() ?: 0L) + fps.toLong()
                val totalFrames = maxOf(_state.value.totalFrames, maxFrame)
                val updatedProject = rebuildProjectSlots(project, sheet.snappedFrames, totalFrames)
                persistAndPublish(updatedProject) { s ->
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
        val updatedProject = rebuildProjectSlots(project, nextMarkers, current.totalFrames)
        persistAndPublish(updatedProject) { s ->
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
        val updatedProject = rebuildProjectSlots(project, nextMarkers, current.totalFrames)
        persistAndPublish(updatedProject) { s ->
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
            splitAxis = event.splitAxis,
        )
        val updatedBoxes = project.boxes + newBox
        val updatedSlots = if (project.slots.isEmpty()) {
            coreBridge.buildContiguousSlotsFromBeats(
                beatFrames = _state.value.beatMarkerFrames,
                totalFrames = _state.value.totalFrames,
                defaultBoxId = newBox.id,
            )
        } else {
            project.slots
        }
        val updatedProject = project.copy(boxes = updatedBoxes, slots = updatedSlots)
        persistAndPublish(updatedProject) { s ->
            s.copy(selectedSlotId = s.selectedSlotId ?: updatedSlots.firstOrNull()?.id)
        }
    }

    private fun toggleBoxSplitAxis(boxId: String) {
        val project = _state.value.project ?: return
        val updatedBoxes = project.boxes.map { box ->
            if (box.id == boxId) {
                val nextAxis = if (box.splitAxis == SplitAxis.TOP_BOTTOM) {
                    SplitAxis.LEFT_RIGHT
                } else {
                    SplitAxis.TOP_BOTTOM
                }
                box.copy(splitAxis = nextAxis)
            } else {
                box
            }
        }
        persistAndPublish(project.copy(boxes = updatedBoxes)) { it }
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
        persistAndPublish(project.copy(slots = updatedSlots)) { it }
    }

    private fun assignWinner(slotId: String, side: BoxSide) {
        val project = _state.value.project ?: return
        val slotIndex = project.slots.indexOfFirst { it.id == slotId }
        if (slotIndex < 0) return

        // Inherit from the nearest preceding Caixa (or the first available Caixa if none precedes).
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
                        crop = CropTransform(scale = 1.0f, tx = 0.0f, ty = 0.0f),
                    )
                )
            } else {
                slot
            }
        }
        persistAndPublish(project.copy(slots = updatedSlots)) { it }
    }

    private fun overrideWinnerClip(slotId: String, clip: ClipRef) {
        val project = _state.value.project ?: return
        val updatedSlots = project.slots.map { slot ->
            if (slot.id == slotId) {
                val currentKind = slot.kind
                if (currentKind is SlotKind.Winner) {
                    slot.copy(kind = currentKind.copy(overrideClip = clip, slipFrame = 0L))
                } else {
                    slot
                }
            } else {
                slot
            }
        }
        // Notice: `project.boxes` is NEVER mutated when overriding a single point's clip.
        persistAndPublish(project.copy(slots = updatedSlots)) { it }
    }

    private fun updateWinnerCrop(slotId: String, crop: CropTransform) {
        val project = _state.value.project ?: return
        val safeCrop = CropTransform(
            scale = crop.scale.coerceIn(1.0f, 4.0f),
            tx = crop.tx.coerceIn(-1.0f, 1.0f),
            ty = crop.ty.coerceIn(-1.0f, 1.0f),
        )
        val updatedSlots = project.slots.map { slot ->
            if (slot.id == slotId && slot.kind is SlotKind.Winner) {
                val winner = slot.kind as SlotKind.Winner
                slot.copy(kind = winner.copy(crop = safeCrop))
            } else {
                slot
            }
        }
        persistAndPublish(project.copy(slots = updatedSlots)) { it }
    }

    private fun updateWinnerSlip(slotId: String, requestedSlipFrame: Long) {
        val project = _state.value.project ?: return
        val fps = _state.value.fpsInt
        val updatedSlots = project.slots.map { slot ->
            if (slot.id == slotId && slot.kind is SlotKind.Winner) {
                val winner = slot.kind as SlotKind.Winner
                val clip = resolveEffectiveClip(project, winner)
                val safeSlip = if (clip != null) {
                    coreBridge.clampSlipFrame(
                        requestedSlip = requestedSlipFrame,
                        clipDurationUs = clip.durationUs,
                        slotFrames = slot.endFrame - slot.startFrame,
                        fps = fps,
                    )
                } else {
                    0L
                }
                slot.copy(kind = winner.copy(slipFrame = safeSlip))
            } else {
                slot
            }
        }
        persistAndPublish(project.copy(slots = updatedSlots)) { it }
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
        val newSlots = coreBridge.buildContiguousSlotsFromBeats(
            beatFrames = beatFrames,
            totalFrames = totalFrames,
            defaultBoxId = defaultBoxId,
        )
        // Preserve existing Winner/Box assignments by slot index where available.
        val merged = newSlots.mapIndexed { idx, slot ->
            val old = project.slots.getOrNull(idx)
            if (old != null) slot.copy(kind = old.kind) else slot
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
        extraState: (EditorUiState) -> EditorUiState,
    ) {
        _state.update { current ->
            extraState(current.copy(project = updatedProject))
        }
        viewModelScope.launch {
            projectRepository.saveProject(updatedProject)
        }
    }

    private fun emitEffect(effect: EditorUiEffect) {
        viewModelScope.launch { _effects.send(effect) }
    }
}
