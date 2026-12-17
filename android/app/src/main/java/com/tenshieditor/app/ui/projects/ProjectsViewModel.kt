package com.tenshieditor.app.ui.projects

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tenshieditor.app.core.HardwareCodecDetector
import com.tenshieditor.app.data.ProjectRepository
import com.tenshieditor.app.data.SettingsRepository
import com.tenshieditor.core.AspectRatio
import com.tenshieditor.core.BoxSide
import com.tenshieditor.core.DeviceCapabilities
import com.tenshieditor.core.Fps
import com.tenshieditor.core.ProjectState
import com.tenshieditor.core.SlotKind
import com.tenshieditor.core.VideoCodec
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

@Immutable
data class ProjectCardUi(
    val id: String,
    val name: String,
    val aspectLabel: String,
    val fpsLabel: String,
    val durationLabel: String,
    val updatedAtEpochMs: Long,
    val boxCount: Int,
    val previewClipAUri: String? = null,
    val previewClipBUri: String? = null,
    val previewIsSingleClip: Boolean = false,
)

@Immutable
data class ProjectsUiState(
    val projects: List<ProjectCardUi> = emptyList(),
    val isLoading: Boolean = false,
    val isCreateSheetOpen: Boolean = false,
    val renamingProjectId: String? = null,
    val deviceCapabilities: DeviceCapabilities = DeviceCapabilities(
        hasHwH264 = true,
        hasHwHevc = true,
        hasHwAv1 = false,
    ),
    val defaultCodec: VideoCodec = VideoCodec.H264,
    val errorMessage: String? = null,
)

sealed interface ProjectsUiEvent {
    data object Refresh : ProjectsUiEvent
    data object OpenCreateSheet : ProjectsUiEvent
    data object DismissCreateSheet : ProjectsUiEvent
    data class CreateProject(
        val name: String,
        val aspectRatio: AspectRatio,
        val fps: Fps,
        val codec: VideoCodec,
    ) : ProjectsUiEvent
    data class OpenProject(val id: String) : ProjectsUiEvent
    data class RequestRename(val id: String) : ProjectsUiEvent
    data object DismissRename : ProjectsUiEvent
    data class ConfirmRename(val id: String, val newName: String) : ProjectsUiEvent
    data class DuplicateProject(val id: String) : ProjectsUiEvent
    data class DeleteProject(val id: String) : ProjectsUiEvent
    data object OpenSettings : ProjectsUiEvent
}

sealed interface ProjectsUiEffect {
    data class NavigateToEditor(val projectId: String) : ProjectsUiEffect
    data object NavigateToSettings : ProjectsUiEffect
}

class ProjectsViewModel(
    private val projectRepository: ProjectRepository,
    private val settingsRepository: SettingsRepository,
    private val codecDetector: HardwareCodecDetector,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _state = MutableStateFlow(
        ProjectsUiState(
            defaultCodec = settingsRepository.settings.value.defaultCodec,
        )
    )
    val state: StateFlow<ProjectsUiState> = _state.asStateFlow()

    private val _effects = Channel<ProjectsUiEffect>(Channel.BUFFERED)
    val effects: Flow<ProjectsUiEffect> = _effects.receiveAsFlow()

    init {
        viewModelScope.launch {
            val caps = runCatching {
                withContext(ioDispatcher) { codecDetector.detectCapabilities() }
            }.getOrNull()
            if (caps != null) {
                _state.update { it.copy(deviceCapabilities = caps) }
            }
        }
    }

    fun onEvent(event: ProjectsUiEvent) {
        when (event) {
            ProjectsUiEvent.Refresh -> loadProjects()
            ProjectsUiEvent.OpenCreateSheet -> _state.update {
                it.copy(
                    isCreateSheetOpen = true,
                    defaultCodec = settingsRepository.settings.value.defaultCodec,
                )
            }
            ProjectsUiEvent.DismissCreateSheet -> _state.update { it.copy(isCreateSheetOpen = false) }
            is ProjectsUiEvent.CreateProject -> createProject(event)
            is ProjectsUiEvent.OpenProject -> emitEffect(ProjectsUiEffect.NavigateToEditor(event.id))
            is ProjectsUiEvent.RequestRename -> _state.update { it.copy(renamingProjectId = event.id) }
            ProjectsUiEvent.DismissRename -> _state.update { it.copy(renamingProjectId = null) }
            is ProjectsUiEvent.ConfirmRename -> renameProject(event.id, event.newName)
            is ProjectsUiEvent.DuplicateProject -> duplicateProject(event.id)
            is ProjectsUiEvent.DeleteProject -> deleteProject(event.id)
            ProjectsUiEvent.OpenSettings -> emitEffect(ProjectsUiEffect.NavigateToSettings)
        }
    }

    private fun loadProjects() {
        viewModelScope.launch {
            _state.update { it.copy(isLoading = true, errorMessage = null) }
            runCatching { projectRepository.listProjects() }
                .onSuccess { list ->
                    _state.update {
                        it.copy(
                            projects = list.map(::toCardUi),
                            isLoading = false,
                        )
                    }
                }
                .onFailure { err ->
                    _state.update { it.copy(isLoading = false, errorMessage = err.message) }
                }
        }
    }

    private fun createProject(event: ProjectsUiEvent.CreateProject) {
        val caps = _state.value.deviceCapabilities
        val safeCodec = if (event.codec == VideoCodec.AV1 && !caps.hasHwAv1) {
            VideoCodec.H264
        } else {
            event.codec
        }
        viewModelScope.launch {
            runCatching {
                val created = projectRepository.createProject(
                    name = event.name,
                    aspectRatio = event.aspectRatio,
                    fps = event.fps,
                    codec = safeCodec,
                )
                val updatedList = projectRepository.listProjects().map(::toCardUi)
                created to updatedList
            }.onSuccess { (created, updatedList) ->
                _state.update {
                    it.copy(
                        projects = updatedList,
                        isCreateSheetOpen = false,
                        errorMessage = null,
                    )
                }
                _effects.send(ProjectsUiEffect.NavigateToEditor(created.id))
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        isCreateSheetOpen = false,
                        errorMessage = "Não foi possível criar projeto: ${err.message}",
                    )
                }
            }
        }
    }

    private fun renameProject(id: String, newName: String) {
        viewModelScope.launch {
            runCatching {
                projectRepository.renameProject(id, newName)
                projectRepository.listProjects().map(::toCardUi)
            }.onSuccess { updated ->
                _state.update { it.copy(projects = updated, renamingProjectId = null, errorMessage = null) }
            }.onFailure { err ->
                _state.update { it.copy(renamingProjectId = null, errorMessage = "Erro ao renomear: ${err.message}") }
            }
        }
    }

    private fun duplicateProject(id: String) {
        viewModelScope.launch {
            runCatching {
                projectRepository.duplicateProject(id)
                projectRepository.listProjects().map(::toCardUi)
            }.onSuccess { updated ->
                _state.update { it.copy(projects = updated, errorMessage = null) }
            }.onFailure { err ->
                _state.update { it.copy(errorMessage = "Erro ao duplicar: ${err.message}") }
            }
        }
    }

    private fun deleteProject(id: String) {
        viewModelScope.launch {
            runCatching {
                projectRepository.deleteProject(id)
                projectRepository.listProjects().map(::toCardUi)
            }.onSuccess { updated ->
                _state.update { it.copy(projects = updated, errorMessage = null) }
            }.onFailure { err ->
                _state.update { it.copy(errorMessage = "Erro ao excluir: ${err.message}") }
            }
        }
    }

    private fun emitEffect(effect: ProjectsUiEffect) {
        viewModelScope.launch { _effects.send(effect) }
    }

    private fun toCardUi(project: ProjectState): ProjectCardUi {
        val fpsInt = when (project.fps) {
            Fps.FPS30 -> 30
            Fps.FPS60 -> 60
        }
        val totalFrames = project.slots.lastOrNull()?.endFrame ?: 0L
        val totalSeconds = if (fpsInt > 0) totalFrames / fpsInt else 0L
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        val firstSlot = project.slots.firstOrNull()
        val (previewA, previewB, singleClip) = when (val kind = firstSlot?.kind) {
            is SlotKind.BoxSplit -> {
                val box = project.boxes.firstOrNull { it.id == kind.boxId } ?: project.boxes.firstOrNull()
                Triple(box?.clipA?.uri, box?.clipB?.uri, false)
            }
            is SlotKind.Winner -> {
                val winnerUri = kind.overrideClip?.uri ?: project.boxes
                    .firstOrNull { it.id == kind.inheritedFromBoxId }
                    ?.let { if (kind.side == BoxSide.A) it.clipA.uri else it.clipB.uri }
                Triple(winnerUri, null, true)
            }
            is SlotKind.Clip -> Triple(kind.clip.uri, null, true)
            null -> {
                val box = project.boxes.firstOrNull()
                Triple(box?.clipA?.uri, box?.clipB?.uri, false)
            }
        }
        return ProjectCardUi(
            id = project.id,
            name = project.name,
            aspectLabel = when (project.aspectRatio) {
                AspectRatio.RATIO3X4 -> "3:4"
                AspectRatio.RATIO4X5 -> "4:5"
            },
            fpsLabel = "${fpsInt}fps",
            durationLabel = "%d:%02d".format(minutes, seconds),
            updatedAtEpochMs = project.updatedAtEpochMs,
            boxCount = project.boxes.size,
            previewClipAUri = previewA?.takeIf { it.isNotBlank() },
            previewClipBUri = previewB?.takeIf { it.isNotBlank() },
            previewIsSingleClip = singleClip,
        )
    }
}
