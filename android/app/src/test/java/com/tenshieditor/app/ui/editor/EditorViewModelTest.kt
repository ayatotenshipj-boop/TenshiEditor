package com.tenshieditor.app.ui.editor

import com.tenshieditor.app.data.AppSettings
import com.tenshieditor.app.data.FileProjectRepository
import com.tenshieditor.app.data.SettingsRepository
import com.tenshieditor.app.testing.FakeCoreBridge
import com.tenshieditor.core.AspectRatio
import com.tenshieditor.core.BoxSide
import com.tenshieditor.core.ClipRef
import com.tenshieditor.core.CropTransform
import com.tenshieditor.core.Fps
import com.tenshieditor.core.SlotKind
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class EditorViewModelTest {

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

    private fun clip(id: String) = ClipRef(
        id = id,
        uri = "content://video/$id",
        displayName = "Clip $id",
        durationUs = 5_000_000L,
        width = 1920u,
        height = 1080u,
        rotationDeg = 0u,
        keyframesUs = listOf(0L),
    )

    @Test
    fun box_supports_speed_slip_crop_y_inheritance_isolated_override_and_undo() = runTest(testDispatcher) {
        val bridge = FakeCoreBridge()
        val repo = FileProjectRepository(tempFolder.newFolder("proj_editor"), bridge, ioDispatcher = testDispatcher)
        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings())
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val created = repo.createProject("Edit 1", AspectRatio.RATIO3X4, Fps.FPS60, VideoCodec.H264)
        val vm = EditorViewModel(repo, settingsRepo, bridge, defaultDispatcher = testDispatcher)

        vm.onEvent(EditorUiEvent.LoadProject(created.id))
        advanceUntilIdle()

        vm.onEvent(EditorUiEvent.CreateBox("Caixa 1", clip("a1"), clip("b1")))
        advanceUntilIdle()

        val box = vm.state.value.project!!.boxes.first()
        assertEquals(1.0f, box.clipASpeed, 1e-5f)

        // Update Clip A slip, speed (1.5x), and vertical cropY (-0.25)
        vm.onEvent(EditorUiEvent.UpdateBoxClipTrimSpeed(box.id, BoxSide.A, 15L, 1.5f, -0.25f))
        advanceUntilIdle()
        val tunedBox = vm.state.value.project!!.boxes.first()
        assertEquals(1.5f, tunedBox.clipASpeed, 1e-5f)
        assertEquals(-0.25f, tunedBox.clipACropY, 1e-5f)

        // Add beat via tap-to-sync at frame 60 -> creates 2 contiguous slots (0..60, 60..600)
        vm.onEvent(EditorUiEvent.ScrubToFrame(60L))
        vm.onEvent(EditorUiEvent.TapSyncAtCurrentFrame)
        advanceUntilIdle()
        assertEquals(2, vm.state.value.project!!.slots.size)

        // Assign Winner A to second slot -> inherits from Caixa 1 without duplicating clip
        val secondSlotId = vm.state.value.project!!.slots[1].id
        vm.onEvent(EditorUiEvent.AssignWinnerToSlot(secondSlotId, BoxSide.A))
        advanceUntilIdle()
        val winner = vm.state.value.project!!.slots[1].kind as SlotKind.Winner
        assertEquals(box.id, winner.inheritedFromBoxId)
        assertEquals(BoxSide.A, winner.side)
        assertNull(winner.overrideClip)

        // Adjust Winner speed to 2.0x
        vm.onEvent(EditorUiEvent.UpdateWinnerTrimSpeed(secondSlotId, 10L, 2.0f))
        advanceUntilIdle()
        val fastWinner = vm.state.value.project!!.slots[1].kind as SlotKind.Winner
        assertEquals(2.0f, fastWinner.speed, 1e-5f)

        // Override clip ONLY on this point -> Caixa 1 clip_a remains "a1"
        vm.onEvent(EditorUiEvent.OverrideWinnerClip(secondSlotId, clip("custom-99")))
        advanceUntilIdle()
        val updatedWinner = vm.state.value.project!!.slots[1].kind as SlotKind.Winner
        assertEquals("custom-99", updatedWinner.overrideClip?.id)
        assertEquals("a1", vm.state.value.project!!.boxes.first().clipA.id)

        // General Undo reverts the override cleanly
        assertTrue(vm.state.value.canUndo)
        vm.onEvent(EditorUiEvent.Undo)
        advanceUntilIdle()
        val revertedWinner = vm.state.value.project!!.slots[1].kind as SlotKind.Winner
        assertNull(revertedWinner.overrideClip)
        assertEquals(2.0f, revertedWinner.speed, 1e-5f)

        // Undo tap-to-sync removes frame 60
        vm.onEvent(EditorUiEvent.UndoLastTapSync)
        advanceUntilIdle()
        assertTrue(vm.state.value.beatMarkerFrames.isEmpty())
    }

    @Test
    fun sensitivity_slider_updates_markers_without_rerunning_pcm_analysis() = runTest(testDispatcher) {
        val bridge = FakeCoreBridge()
        val repo = FileProjectRepository(tempFolder.newFolder("proj_sens"), bridge, ioDispatcher = testDispatcher)
        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings())
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val created = repo.createProject("Beat Edit", AspectRatio.RATIO3X4, Fps.FPS60, VideoCodec.H264)
        val vm = EditorViewModel(repo, settingsRepo, bridge, defaultDispatcher = testDispatcher)

        vm.onEvent(EditorUiEvent.LoadProject(created.id))
        advanceUntilIdle()
        vm.onEvent(EditorUiEvent.CreateBox("Caixa 1", clip("a1"), clip("b1")))
        advanceUntilIdle()

        vm.onEvent(
            EditorUiEvent.AnalyzeAudioPcm(
                audioUri = "content://audio/1",
                isAacCompatible = true,
                monoSamples = listOf(0.1f, 0.9f, -0.8f),
                sampleRate = 44_100,
                durationUs = 3_000_000L,
            )
        )
        advanceUntilIdle()
        assertEquals(1, bridge.detectBeatsCalls)

        vm.onEvent(EditorUiEvent.UpdateBeatSensitivity(0.15f))
        val sparseCount = vm.state.value.beatMarkerFrames.size
        vm.onEvent(EditorUiEvent.UpdateBeatSensitivity(0.95f))
        val denseCount = vm.state.value.beatMarkerFrames.size
        advanceUntilIdle()

        assertEquals("PCM analysis must not re-run when dragging slider", 1, bridge.detectBeatsCalls)
        assertTrue("higher sensitivity must include more or equal markers", denseCount >= sparseCount)
    }

    @Test
    fun winner_crop_clamps_black_void_and_midpoint_preserves_winner_on_early_beat_insert() = runTest(testDispatcher) {
        val bridge = FakeCoreBridge()
        val repo = FileProjectRepository(tempFolder.newFolder("proj_crop"), bridge, ioDispatcher = testDispatcher)
        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings())
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val created = repo.createProject("Framing Test", AspectRatio.RATIO3X4, Fps.FPS60, VideoCodec.H264)
        val vm = EditorViewModel(repo, settingsRepo, bridge, defaultDispatcher = testDispatcher)

        vm.onEvent(EditorUiEvent.LoadProject(created.id))
        advanceUntilIdle()
        vm.onEvent(EditorUiEvent.CreateBox("Caixa 1", clip("a1"), clip("b1")))
        advanceUntilIdle()

        // Add beat at 120 -> slots [0..120, 120..600]; mark second slot as Winner B
        vm.onEvent(EditorUiEvent.ScrubToFrame(120L))
        vm.onEvent(EditorUiEvent.TapSyncAtCurrentFrame)
        advanceUntilIdle()
        val secondId = vm.state.value.project!!.slots[1].id
        vm.onEvent(EditorUiEvent.AssignWinnerToSlot(secondId, BoxSide.B))
        advanceUntilIdle()

        // Clamp crop at scale 1.0 -> pan must be forced to 0.0 (zero black void)
        vm.onEvent(EditorUiEvent.UpdateWinnerCrop(secondId, CropTransform(1.0f, 0.8f, -0.8f)))
        advanceUntilIdle()
        val clamped1x = (vm.state.value.project!!.slots[1].kind as SlotKind.Winner).crop
        assertEquals(0.0f, clamped1x.tx, 1e-5f)
        assertEquals(0.0f, clamped1x.ty, 1e-5f)

        // Insert an earlier beat at frame 60 -> slots [0..60, 60..120, 120..600].
        vm.onEvent(EditorUiEvent.ScrubToFrame(60L))
        vm.onEvent(EditorUiEvent.TapSyncAtCurrentFrame)
        advanceUntilIdle()
        val slots = vm.state.value.project!!.slots
        assertEquals(3, slots.size)
        assertTrue(slots[1].kind is SlotKind.BoxSplit)
        assertTrue(slots[2].kind is SlotKind.Winner)
        assertEquals(BoxSide.B, (slots[2].kind as SlotKind.Winner).side)
    }
}
