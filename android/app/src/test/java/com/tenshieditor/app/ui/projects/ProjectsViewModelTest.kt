package com.tenshieditor.app.ui.projects

import com.tenshieditor.app.core.HardwareCodecDetector
import com.tenshieditor.app.data.AppSettings
import com.tenshieditor.app.data.FileProjectRepository
import com.tenshieditor.app.data.SettingsRepository
import com.tenshieditor.app.testing.FakeCoreBridge
import com.tenshieditor.core.AspectRatio
import com.tenshieditor.core.DeviceCapabilities
import com.tenshieditor.core.Fps
import com.tenshieditor.core.VideoCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class ProjectsViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createVm(hasHwAv1: Boolean = false): ProjectsViewModel {
        val repo = FileProjectRepository(
            projectsDir = tempFolder.newFolder("projects"),
            coreBridge = FakeCoreBridge(),
            ioDispatcher = testDispatcher,
        )
        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings())
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val detector = object : HardwareCodecDetector {
            override fun detectCapabilities() = DeviceCapabilities(true, true, hasHwAv1)
            override fun diagnosticSummary() = "test"
        }
        return ProjectsViewModel(repo, settingsRepo, detector, ioDispatcher = testDispatcher)
    }

    @Test
    fun creating_project_with_blank_name_generates_default_name_and_respects_3x4_or_4x5() = runTest(testDispatcher) {
        val vm = createVm()
        vm.onEvent(
            ProjectsUiEvent.CreateProject(
                name = "   ",
                aspectRatio = AspectRatio.RATIO3X4,
                fps = Fps.FPS60,
                codec = VideoCodec.H264,
            )
        )
        advanceUntilIdle()

        val list = vm.state.value.projects
        assertEquals(1, list.size)
        assertEquals("Projeto 1", list.first().name)
        assertEquals("3:4", list.first().aspectLabel)
        assertEquals("60fps", list.first().fpsLabel)
    }

    @Test
    fun rename_duplicate_delete_project_updates_state_atomically() = runTest(testDispatcher) {
        val vm = createVm()
        vm.onEvent(
            ProjectsUiEvent.CreateProject(
                name = "Gojo vs Sukuna",
                aspectRatio = AspectRatio.RATIO4X5,
                fps = Fps.FPS30,
                codec = VideoCodec.HEVC,
            )
        )
        advanceUntilIdle()

        val id = vm.state.value.projects.first().id
        vm.onEvent(ProjectsUiEvent.ConfirmRename(id, "Gojo vs Sukuna Final"))
        advanceUntilIdle()
        assertEquals("Gojo vs Sukuna Final", vm.state.value.projects.first().name)

        vm.onEvent(ProjectsUiEvent.DuplicateProject(id))
        advanceUntilIdle()
        assertEquals(2, vm.state.value.projects.size)

        vm.onEvent(ProjectsUiEvent.DeleteProject(id))
        advanceUntilIdle()
        assertEquals(1, vm.state.value.projects.size)
        assertTrue(vm.state.value.projects.first().name.contains("cópia"))
    }
}
