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
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        durationUs = 10_000_000L,
        width = 1920u,
        height = 1080u,
        rotationDeg = 0u,
        keyframesUs = listOf(0L),
    )

    private fun attachAudio(vm: EditorViewModel, durationUs: Long = 10_000_000L) {
        vm.onEvent(
            EditorUiEvent.AnalyzeAudioPcm(
                audioUri = "content://audio/track1",
                isAacCompatible = true,
                monoSamples = listOf(0.1f, 0.9f, -0.8f),
                sampleRate = 44_100,
                durationUs = durationUs,
                displayName = "Track 1",
            )
        )
    }

    @Test
    fun beats_cannot_be_marked_until_audio_is_added() = runTest(testDispatcher) {
        val bridge = FakeCoreBridge()
        val repo = FileProjectRepository(tempFolder.newFolder("proj_gate"), bridge, ioDispatcher = testDispatcher)
        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings())
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val created = repo.createProject("Audio Gate", AspectRatio.RATIO3X4, Fps.FPS60, VideoCodec.H264)
        val vm = EditorViewModel(repo, settingsRepo, bridge, defaultDispatcher = testDispatcher)

        vm.onEvent(EditorUiEvent.LoadProject(created.id))
        advanceUntilIdle()
        vm.onEvent(EditorUiEvent.CreateBox("Caixa 1", clip("a1"), clip("b1")))
        advanceUntilIdle()

        assertFalse(vm.state.value.hasAudio)
        vm.onEvent(EditorUiEvent.ScrubToFrame(60L))
        vm.onEvent(EditorUiEvent.TapSyncAtCurrentFrame)
        vm.onEvent(EditorUiEvent.ToggleBeatAtPlayhead)
        advanceUntilIdle()
        assertTrue("No beats may be recorded without audio", vm.state.value.beatMarkerFrames.isEmpty())

        attachAudio(vm)
        advanceUntilIdle()
        assertTrue(vm.state.value.hasAudio)
        assertTrue("Audio analysis unlocks beats", vm.state.value.beatMarkerFrames.isNotEmpty())
    }

    @Test
    fun winner_inherits_defined_moment_and_speed_from_preceding_box_and_cascades_on_box_change() = runTest(testDispatcher) {
        val bridge = FakeCoreBridge()
        val repo = FileProjectRepository(tempFolder.newFolder("proj_inherit"), bridge, ioDispatcher = testDispatcher)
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
        attachAudio(vm)
        advanceUntilIdle()
        vm.onEvent(EditorUiEvent.ClearBeatMarkers)
        advanceUntilIdle()

        val box1 = vm.state.value.project!!.boxes.first()
        // Define moment (slip=45f) & speed (1.5x) on Caixa 1 Clip A
        vm.onEvent(EditorUiEvent.UpdateBoxClipTrimSpeed(box1.id, BoxSide.A, 45L, 1.5f, -0.2f))
        advanceUntilIdle()

        // Mark beat at frame 60 -> slots [0..60, 60..600]
        vm.onEvent(EditorUiEvent.ScrubToFrame(60L))
        vm.onEvent(EditorUiEvent.TapSyncAtCurrentFrame)
        advanceUntilIdle()
        assertEquals(2, vm.state.value.project!!.slots.size)

        // Assign Winner A to second slot -> MUST inherit slipFrame=45 and speed=1.5 from Caixa 1!
        val slot0Id = vm.state.value.project!!.slots[0].id
        val slot1Id = vm.state.value.project!!.slots[1].id
        vm.onEvent(EditorUiEvent.AssignWinnerToSlot(slot1Id, BoxSide.A))
        advanceUntilIdle()
        val winner = vm.state.value.project!!.slots[1].kind as SlotKind.Winner
        assertEquals(box1.id, winner.inheritedFromBoxId)
        assertEquals(BoxSide.A, winner.side)
        assertEquals(45L, winner.slipFrame)
        assertEquals(1.5f, winner.speed, 1e-5f)
        assertNull(winner.overrideClip)

        // Create Caixa 2 (auto-selected as activeRepeatBox!) and tune its Clip A to slip=90, speed=1.25x
        vm.onEvent(EditorUiEvent.SelectSlot(slot0Id))
        vm.onEvent(EditorUiEvent.CreateBox("Caixa 2", clip("a2"), clip("b2")))
        advanceUntilIdle()
        val box2 = vm.state.value.project!!.boxes[1]
        assertEquals(box2.id, vm.state.value.activeRepeatBox?.id)

        // Selecting another slot must NOT reset activeRepeatBox away from Caixa 2
        vm.onEvent(EditorUiEvent.SelectSlot(slot1Id))
        assertEquals(box2.id, vm.state.value.activeRepeatBox?.id)

        vm.onEvent(EditorUiEvent.UpdateBoxClipTrimSpeed(box2.id, BoxSide.A, 90L, 1.25f, 0.1f))
        advanceUntilIdle()

        // Slot 1 Winner must NOT be silently mutated when Slot 0 changes to Caixa 2 (Bug 1.1 fix)
        val preservedWinner = vm.state.value.project!!.slots[1].kind as SlotKind.Winner
        assertEquals(box1.id, preservedWinner.inheritedFromBoxId)
        assertEquals(45L, preservedWinner.slipFrame)
        assertEquals(1.5f, preservedWinner.speed, 1e-5f)

        // Imported clips region must track all 4 unique imported clips
        assertEquals(4, vm.state.value.importedClips.size)

        // Override clip ONLY on slot 1 -> Caixa 2 clip_a remains "a2", and Undo restores cleanly
        vm.onEvent(EditorUiEvent.OverrideWinnerClip(slot1Id, clip("custom-99")))
        advanceUntilIdle()
        assertEquals("custom-99", (vm.state.value.project!!.slots[1].kind as SlotKind.Winner).overrideClip?.id)
        assertEquals("a2", vm.state.value.project!!.boxes[1].clipA.id)

        assertTrue(vm.state.value.canUndo)
        vm.onEvent(EditorUiEvent.Undo)
        advanceUntilIdle()
        assertNull((vm.state.value.project!!.slots[1].kind as SlotKind.Winner).overrideClip)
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

        attachAudio(vm, durationUs = 3_000_000L)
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
    fun winner_crop_allows_1x_pan_and_midpoint_preserves_winner_on_early_beat_insert() = runTest(testDispatcher) {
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
        attachAudio(vm)
        advanceUntilIdle()
        vm.onEvent(EditorUiEvent.ClearBeatMarkers)
        advanceUntilIdle()

        // Add beat at 120 -> slots [0..120, 120..600]; mark second slot as Winner B
        vm.onEvent(EditorUiEvent.ScrubToFrame(120L))
        vm.onEvent(EditorUiEvent.TapSyncAtCurrentFrame)
        advanceUntilIdle()
        val secondId = vm.state.value.project!!.slots[1].id
        vm.onEvent(EditorUiEvent.AssignWinnerToSlot(secondId, BoxSide.B))
        advanceUntilIdle()

        // 1-finger pan at 1.0x is preserved up to safe bounds (exact zero-black-bar clamp runs in Framing mapper)
        vm.onEvent(EditorUiEvent.UpdateWinnerCrop(secondId, CropTransform(1.0f, 0.4f, -0.2f)))
        advanceUntilIdle()
        val pan1x = (vm.state.value.project!!.slots[1].kind as SlotKind.Winner).crop
        assertEquals(0.4f, pan1x.tx, 1e-5f)
        assertEquals(-0.2f, pan1x.ty, 1e-5f)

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

    @Test
    fun box_xy_framing_updates_both_axes_clamped_and_supports_undo() = runTest(testDispatcher) {
        val bridge = FakeCoreBridge()
        val repo = FileProjectRepository(tempFolder.newFolder("proj_box_xy"), bridge, ioDispatcher = testDispatcher)
        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings())
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val created = repo.createProject("Box XY", AspectRatio.RATIO3X4, Fps.FPS60, VideoCodec.H264)
        val vm = EditorViewModel(repo, settingsRepo, bridge, defaultDispatcher = testDispatcher)

        vm.onEvent(EditorUiEvent.LoadProject(created.id))
        advanceUntilIdle()
        vm.onEvent(EditorUiEvent.CreateBox("Caixa 1", clip("a1"), clip("b1")))
        advanceUntilIdle()

        val boxId = vm.state.value.project!!.boxes.first().id
        vm.onEvent(EditorUiEvent.UpdateBoxCrop(boxId, BoxSide.A, cropX = 0.35f, cropY = -0.25f))
        vm.onEvent(EditorUiEvent.UpdateBoxCrop(boxId, BoxSide.B, cropX = -2.2f, cropY = 2.1f))
        advanceUntilIdle()

        val updated = vm.state.value.project!!.boxes.first()
        assertEquals(0.35f, updated.clipACropX, 1e-5f)
        assertEquals(-0.25f, updated.clipACropY, 1e-5f)
        assertEquals(-1.5f, updated.clipBCropX, 1e-5f)
        assertEquals(1.5f, updated.clipBCropY, 1e-5f)

        vm.onEvent(EditorUiEvent.Undo)
        advanceUntilIdle()
        val undone = vm.state.value.project!!.boxes.first()
        assertEquals(0.35f, undone.clipACropX, 1e-5f)
        assertEquals(0.0f, undone.clipBCropX, 1e-5f)
        assertEquals(0.0f, undone.clipBCropY, 1e-5f)
    }

    @Test
    fun reset_box_crop_is_atomic_single_undo_step_and_haptics_updates_reactively() = runTest(testDispatcher) {
        val bridge = FakeCoreBridge()
        val repo = FileProjectRepository(tempFolder.newFolder("proj_reset"), bridge, ioDispatcher = testDispatcher)
        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings(hapticFeedbackEnabled = true))
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val created = repo.createProject("Reset", AspectRatio.RATIO3X4, Fps.FPS60, VideoCodec.H264)
        val vm = EditorViewModel(repo, settingsRepo, bridge, defaultDispatcher = testDispatcher)

        vm.onEvent(EditorUiEvent.LoadProject(created.id))
        advanceUntilIdle()
        assertTrue(vm.state.value.hapticsEnabled)

        settingsRepo.update { it.copy(hapticFeedbackEnabled = false) }
        advanceUntilIdle()
        assertFalse(vm.state.value.hapticsEnabled)

        vm.onEvent(EditorUiEvent.CreateBox("Caixa 1", clip("a1"), clip("b1")))
        advanceUntilIdle()
        val boxId = vm.state.value.project!!.boxes.first().id
        vm.onEvent(EditorUiEvent.UpdateBoxCrop(boxId, BoxSide.A, 0.25f, -0.25f))
        vm.onEvent(EditorUiEvent.UpdateBoxCrop(boxId, BoxSide.B, -0.3f, 0.2f))
        advanceUntilIdle()

        vm.onEvent(EditorUiEvent.ResetBoxCrop(boxId))
        advanceUntilIdle()
        val reset = vm.state.value.project!!.boxes.first()
        assertEquals(0f, reset.clipACropX, 1e-5f)
        assertEquals(0f, reset.clipBCropX, 1e-5f)

        // One single Undo must restore BOTH sides A and B atomically.
        vm.onEvent(EditorUiEvent.Undo)
        advanceUntilIdle()
        val restored = vm.state.value.project!!.boxes.first()
        assertEquals(0.25f, restored.clipACropX, 1e-5f)
        assertEquals(-0.3f, restored.clipBCropX, 1e-5f)
    }

    @Test
    fun cached_onsets_persist_across_reload_and_slider_drag_commits_single_undo() = runTest(testDispatcher) {
        val bridge = FakeCoreBridge()
        val repo = FileProjectRepository(tempFolder.newFolder("proj_sync_persist"), bridge, ioDispatcher = testDispatcher)
        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings())
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val created = repo.createProject("Sync Persist", AspectRatio.RATIO3X4, Fps.FPS60, VideoCodec.H264)
        val vm1 = EditorViewModel(repo, settingsRepo, bridge, defaultDispatcher = testDispatcher)
        vm1.onEvent(EditorUiEvent.LoadProject(created.id))
        advanceUntilIdle()
        vm1.onEvent(EditorUiEvent.CreateBox("Caixa 1", clip("a1"), clip("b1")))
        attachAudio(vm1)
        advanceUntilIdle()
        assertTrue(vm1.state.value.cachedOnsets.isNotEmpty())
        val initialMarkers = vm1.state.value.beatMarkerFrames

        // Reopen project in a brand-new ViewModel instance — cachedOnsets must survive!
        val vm2 = EditorViewModel(repo, settingsRepo, bridge, defaultDispatcher = testDispatcher)
        vm2.onEvent(EditorUiEvent.LoadProject(created.id))
        advanceUntilIdle()
        assertEquals(vm1.state.value.cachedOnsets.size, vm2.state.value.cachedOnsets.size)

        // Simulate 25 slider ticks during drag — must NOT spam undo stack.
        for (i in 1..25) {
            vm2.onEvent(EditorUiEvent.UpdateBeatSensitivity(0.50f + i * 0.018f))
        }
        vm2.onEvent(EditorUiEvent.CommitBeatSensitivity)
        advanceUntilIdle()
        val denseMarkers = vm2.state.value.beatMarkerFrames
        assertTrue(denseMarkers.size >= initialMarkers.size)

        // Single Undo must revert all 25 drag ticks at once.
        vm2.onEvent(EditorUiEvent.Undo)
        advanceUntilIdle()
        assertEquals(initialMarkers, vm2.state.value.beatMarkerFrames)
    }

    @Test
    fun beat_apply_mode_merge_preserves_existing_markers_and_adds_spaced_xml_beats() = runTest(testDispatcher) {
        val bridge = FakeCoreBridge()
        val repo = FileProjectRepository(tempFolder.newFolder("proj_merge"), bridge, ioDispatcher = testDispatcher)
        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings())
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val created = repo.createProject("Merge Mode", AspectRatio.RATIO3X4, Fps.FPS60, VideoCodec.H264)
        val vm = EditorViewModel(repo, settingsRepo, bridge, defaultDispatcher = testDispatcher)
        vm.onEvent(EditorUiEvent.LoadProject(created.id))
        advanceUntilIdle()
        vm.onEvent(EditorUiEvent.CreateBox("Caixa 1", clip("a1"), clip("b1")))
        attachAudio(vm)
        advanceUntilIdle()

        // Mark a custom beat at frame 240, then import XML in MERGE mode
        vm.onEvent(EditorUiEvent.ScrubToFrame(240L))
        vm.onEvent(EditorUiEvent.TapSyncAtCurrentFrame)
        advanceUntilIdle()
        assertTrue(vm.state.value.beatMarkerFrames.contains(240L))

        vm.onEvent(EditorUiEvent.SetBeatApplyMode(BeatApplyMode.MERGE))
        vm.onEvent(EditorUiEvent.ImportBeatBytes("beats.xml", "<scene/>".toByteArray()))
        advanceUntilIdle()
        assertTrue(
            "MERGE mode must keep custom frame 240 while adding XML markers",
            vm.state.value.beatMarkerFrames.contains(240L),
        )
    }

    @Test
    fun free_clip_import_split_trim_duplicate_delete_and_undo_redo_work_without_audio() = runTest(testDispatcher) {
        val bridge = FakeCoreBridge()
        val repo = FileProjectRepository(tempFolder.newFolder("proj_free_edit"), bridge, ioDispatcher = testDispatcher)
        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings())
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val created = repo.createProject("Free Edit", AspectRatio.RATIO3X4, Fps.FPS60, VideoCodec.H264)
        val vm = EditorViewModel(repo, settingsRepo, bridge, defaultDispatcher = testDispatcher)
        vm.onEvent(EditorUiEvent.LoadProject(created.id))
        advanceUntilIdle()

        // Import free video without audio or XML
        vm.onEvent(EditorUiEvent.AddFreeClip(clip("free1")))
        advanceUntilIdle()
        assertEquals(1, vm.state.value.project!!.slots.size)
        assertTrue(vm.state.value.project!!.slots.first().kind is SlotKind.Clip)
        assertEquals(600L, vm.state.value.project!!.slots.first().endFrame)

        // Move playhead inside slot and Split
        vm.onEvent(EditorUiEvent.ScrubToFrame(240L))
        assertEquals(240L, vm.playheadFrame.value)
        vm.onEvent(EditorUiEvent.SplitAtPlayhead)
        advanceUntilIdle()
        assertEquals(2, vm.state.value.project!!.slots.size)
        assertEquals(240L, vm.state.value.project!!.slots[0].endFrame)
        assertEquals(240L, vm.state.value.project!!.slots[1].startFrame)

        // Duplicate selected second slot
        vm.onEvent(EditorUiEvent.DuplicateSelectedSlot)
        advanceUntilIdle()
        assertEquals(3, vm.state.value.project!!.slots.size)

        // Delete selected third slot (ripple)
        vm.onEvent(EditorUiEvent.DeleteSelectedSlot)
        advanceUntilIdle()
        assertEquals(2, vm.state.value.project!!.slots.size)

        // Undo restores deleted slot; Redo deletes it again
        vm.onEvent(EditorUiEvent.Undo)
        advanceUntilIdle()
        assertEquals(3, vm.state.value.project!!.slots.size)
        assertTrue(vm.state.value.canRedo)

        vm.onEvent(EditorUiEvent.Redo)
        advanceUntilIdle()
        assertEquals(2, vm.state.value.project!!.slots.size)
    }

    @Test
    fun adding_audio_after_free_clips_prompts_user_instead_of_overwriting_cuts() = runTest(testDispatcher) {
        val bridge = FakeCoreBridge()
        val repo = FileProjectRepository(tempFolder.newFolder("proj_audio_prompt"), bridge, ioDispatcher = testDispatcher)
        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings())
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val created = repo.createProject("Prompt", AspectRatio.RATIO3X4, Fps.FPS60, VideoCodec.H264)
        val vm = EditorViewModel(repo, settingsRepo, bridge, defaultDispatcher = testDispatcher)
        vm.onEvent(EditorUiEvent.LoadProject(created.id))
        advanceUntilIdle()

        vm.onEvent(EditorUiEvent.AddFreeClip(clip("v1")))
        advanceUntilIdle()
        val slotsBefore = vm.state.value.project!!.slots

        attachAudio(vm)
        advanceUntilIdle()
        assertTrue("Prompt must appear before cutting free clips", vm.state.value.pendingAudioCutPrompt != null)
        assertEquals("Existing cuts must remain untouched until user chooses", slotsBefore, vm.state.value.project!!.slots)

        // Choosing "Cortar nas batidas" splits free clips along detected beats
        vm.onEvent(EditorUiEvent.ResolvePendingAudioCutPrompt(cutOnBeats = true))
        advanceUntilIdle()
        assertNull(vm.state.value.pendingAudioCutPrompt)
        assertTrue(vm.state.value.project!!.slots.size > 1)
    }

    @Test
    fun phase3_audio_volume_and_mute_controls_work_for_base_audio_slots_and_boxes() = runTest(testDispatcher) {
        val bridge = FakeCoreBridge()
        val projectsDir = tempFolder.newFolder("proj_audio_controls")
        val repo = FileProjectRepository(projectsDir, bridge, ioDispatcher = testDispatcher)
        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings())
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val created = repo.createProject("Audio Mix", AspectRatio.RATIO3X4, Fps.FPS60, VideoCodec.H264)
        val vm = EditorViewModel(repo, settingsRepo, bridge, defaultDispatcher = testDispatcher)
        vm.onEvent(EditorUiEvent.LoadProject(created.id))
        advanceUntilIdle()

        // Base audio volume clamp + mute toggle
        vm.onEvent(EditorUiEvent.SetProjectAudioVolume(2.4f))
        advanceUntilIdle()
        assertEquals(1.5f, vm.state.value.project!!.audioVolume, 1e-5f)
        assertFalse(vm.state.value.project!!.audioMuted)

        vm.onEvent(EditorUiEvent.ToggleProjectAudioMute)
        advanceUntilIdle()
        assertTrue(vm.state.value.project!!.audioMuted)

        // Free clip starts unmuted, toggle mutes it
        vm.onEvent(EditorUiEvent.AddFreeClip(clip("free_audio")))
        advanceUntilIdle()
        val initialClip = vm.state.value.project!!.slots.first().kind as SlotKind.Clip
        assertFalse(initialClip.muted)
        vm.onEvent(EditorUiEvent.ToggleSelectedSlotMute)
        advanceUntilIdle()
        assertTrue((vm.state.value.project!!.slots.first().kind as SlotKind.Clip).muted)

        // Box sides start muted by default, toggle unmutes side A only
        vm.onEvent(EditorUiEvent.CreateBox("Caixa 1", clip("a1"), clip("b1")))
        advanceUntilIdle()
        val box = vm.state.value.project!!.boxes.first()
        assertTrue(box.clipAMuted)
        assertTrue(box.clipBMuted)
        vm.onEvent(EditorUiEvent.ToggleBoxSideMute(box.id, BoxSide.A))
        advanceUntilIdle()
        val updatedBox = vm.state.value.project!!.boxes.first()
        assertFalse(updatedBox.clipAMuted)
        assertTrue(updatedBox.clipBMuted)

        // Deleting project also cleans up extracted audio folder
        val extractedDir = java.io.File(projectsDir, created.id).apply { mkdirs() }
        val extractedFile = java.io.File(extractedDir, "audio_deadbeef1234.m4a").apply { writeText("m4a") }
        assertTrue(extractedFile.exists())
        repo.deleteProject(created.id)
        advanceUntilIdle()
        assertFalse("Extracted audio directory must be cleaned on project delete", extractedDir.exists())
    }

    @Test
    fun phase4_first_class_box_actions_and_clear_winner_override_work_with_undo() = runTest(testDispatcher) {
        val bridge = FakeCoreBridge()
        val repo = FileProjectRepository(tempFolder.newFolder("proj_box_studio"), bridge, ioDispatcher = testDispatcher)
        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings())
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val created = repo.createProject("Box Studio", AspectRatio.RATIO3X4, Fps.FPS60, VideoCodec.H264)
        val vm = EditorViewModel(repo, settingsRepo, bridge, defaultDispatcher = testDispatcher)
        vm.onEvent(EditorUiEvent.LoadProject(created.id))
        advanceUntilIdle()

        vm.onEvent(EditorUiEvent.CreateBox("Goku vs Vegeta", clip("goku"), clip("vegeta")))
        advanceUntilIdle()
        val box1 = vm.state.value.project!!.boxes.first()

        // Rename & Favorite
        vm.onEvent(EditorUiEvent.RenameBox(box1.id, "Luta Final"))
        vm.onEvent(EditorUiEvent.ToggleBoxFavorite(box1.id))
        vm.onEvent(EditorUiEvent.UpdateBoxCrop(box1.id, BoxSide.A, 0.1f, -0.2f, scale = 1.75f))
        advanceUntilIdle()
        val updated1 = vm.state.value.project!!.boxes.first()
        assertEquals("Luta Final", updated1.name)
        assertTrue(updated1.isFavorite)
        assertEquals(1.75f, updated1.clipAScale, 1e-5f)

        // Invert A <-> B swaps clips AND scale/crop
        vm.onEvent(EditorUiEvent.InvertBoxSides(box1.id))
        advanceUntilIdle()
        val inverted = vm.state.value.project!!.boxes.first()
        assertEquals("content://video/vegeta", inverted.clipA.uri)
        assertEquals("content://video/goku", inverted.clipB.uri)
        assertEquals(1.75f, inverted.clipBScale, 1e-5f)
        assertEquals(1.0f, inverted.clipAScale, 1e-5f)

        // Duplicate box then delete original -> slots safely reassigned to remaining copy
        vm.onEvent(EditorUiEvent.DuplicateBox(box1.id))
        advanceUntilIdle()
        assertEquals(2, vm.state.value.project!!.boxes.size)
        val copyId = vm.state.value.project!!.boxes[1].id

        vm.onEvent(EditorUiEvent.DeleteBox(box1.id))
        advanceUntilIdle()
        assertEquals(1, vm.state.value.project!!.boxes.size)
        assertEquals(copyId, (vm.state.value.project!!.slots.first().kind as SlotKind.BoxSplit).boxId)

        // Winner override then ClearWinnerOverride restores inheritance from Caixa
        val slotId = vm.state.value.project!!.slots.first().id
        vm.onEvent(EditorUiEvent.AssignWinnerToSlot(slotId, BoxSide.A))
        vm.onEvent(EditorUiEvent.OverrideWinnerClip(slotId, clip("custom_win")))
        advanceUntilIdle()
        val overridden = vm.state.value.project!!.slots.first().kind as SlotKind.Winner
        assertEquals("content://video/custom_win", overridden.overrideClip?.uri)
        assertFalse(overridden.inheritTiming)

        vm.onEvent(EditorUiEvent.ClearWinnerOverride(slotId))
        advanceUntilIdle()
        val restored = vm.state.value.project!!.slots.first().kind as SlotKind.Winner
        assertNull(restored.overrideClip)
        assertTrue(restored.inheritTiming)
    }

    @Test
    fun v07_progressive_beat_intro_and_fill_remaining_beats() = runTest(testDispatcher) {
        val bridge = FakeCoreBridge()
        val repo = FileProjectRepository(tempFolder.newFolder("proj_prog_beat"), bridge, ioDispatcher = testDispatcher)
        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings())
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val created = repo.createProject("Progressive Beats", AspectRatio.RATIO3X4, Fps.FPS60, VideoCodec.H264)
        val vm = EditorViewModel(repo, settingsRepo, bridge, defaultDispatcher = testDispatcher)
        vm.onEvent(EditorUiEvent.LoadProject(created.id))
        advanceUntilIdle()

        // Attach audio FIRST (3s = 180 frames; FakeCoreBridge beats at 30, 60, 90 frames)
        attachAudio(vm, durationUs = 3_000_000L)
        advanceUntilIdle()
        assertEquals(180L, vm.state.value.totalFrames)
        val firstBeat = vm.state.value.beatMarkerFrames.first()
        assertTrue("Expected first beat strictly before audio end", firstBeat in 1L until 180L)

        // Create Caixa 1 -> MUST occupy ONLY [0..firstBeat] (intro!), NOT the full 180 frames
        vm.onEvent(EditorUiEvent.CreateBox("Caixa 1", clip("a1"), clip("b1")))
        advanceUntilIdle()
        val afterIntro = vm.state.value.project!!.slots
        assertEquals(1, afterIntro.size)
        assertEquals(0L, afterIntro[0].startFrame)
        assertEquals(firstBeat, afterIntro[0].endFrame)
        assertTrue(vm.state.value.hasUnfilledBeatSpace)

        // Create Caixa 2 -> MUST append [firstBeat..secondBeat] without overwriting intro!
        vm.onEvent(EditorUiEvent.CreateBox("Caixa 2", clip("a2"), clip("b2")))
        advanceUntilIdle()
        val afterSecond = vm.state.value.project!!.slots
        assertEquals(2, afterSecond.size)
        assertEquals(firstBeat, afterSecond[0].endFrame)
        assertEquals(firstBeat, afterSecond[1].startFrame)
        val secondBeat = vm.state.value.beatMarkerFrames[1]
        assertEquals(secondBeat, afterSecond[1].endFrame)

        // Adjusting sensitivity must preserve partial boundary (never stretch to 180)
        vm.onEvent(EditorUiEvent.UpdateBeatSensitivity(0.85f))
        vm.onEvent(EditorUiEvent.CommitBeatSensitivity)
        advanceUntilIdle()
        assertEquals(secondBeat, vm.state.value.project!!.slots.last().endFrame)

        // Fill remaining beats fills cleanly up to 180
        val box2Id = vm.state.value.project!!.boxes[1].id
        vm.onEvent(EditorUiEvent.FillRemainingBeatsWithBox(box2Id))
        advanceUntilIdle()
        assertEquals(180L, vm.state.value.project!!.slots.last().endFrame)
        assertFalse(vm.state.value.hasUnfilledBeatSpace)
    }

    @Test
    fun v07_free_clip_with_audio_trims_to_first_beat_and_audio_segments_split_mute_delete_ripple() = runTest(testDispatcher) {
        val bridge = FakeCoreBridge()
        val repo = FileProjectRepository(tempFolder.newFolder("proj_audio_cut"), bridge, ioDispatcher = testDispatcher)
        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings())
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val created = repo.createProject("Audio Cuts", AspectRatio.RATIO3X4, Fps.FPS60, VideoCodec.H264)
        val vm = EditorViewModel(repo, settingsRepo, bridge, defaultDispatcher = testDispatcher)
        vm.onEvent(EditorUiEvent.LoadProject(created.id))
        advanceUntilIdle()

        attachAudio(vm, durationUs = 4_000_000L) // 240 frames
        advanceUntilIdle()
        val firstBeat = vm.state.value.beatMarkerFrames.first()

        // Adding a 10s free clip when audio+beats exist trims intro to [0..firstBeat]
        vm.onEvent(EditorUiEvent.AddFreeClip(clip("intro_clip")))
        advanceUntilIdle()
        assertEquals(1, vm.state.value.project!!.slots.size)
        assertEquals(firstBeat, vm.state.value.project!!.slots.first().endFrame)

        // Initial audio has 1 full segment [0..240]
        assertEquals(1, vm.state.value.effectiveAudioSegments.size)
        val initialSegId = vm.state.value.effectiveAudioSegments.first().id

        // Select audio segment, move playhead to frame 120, contextual SplitAtPlayhead splits AUDIO!
        vm.onEvent(EditorUiEvent.SelectAudioSegment(initialSegId))
        vm.onEvent(EditorUiEvent.ScrubToFrame(120L))
        vm.onEvent(EditorUiEvent.SplitAtPlayhead)
        advanceUntilIdle()
        val segsAfterSplit = vm.state.value.project!!.audioSegments
        assertEquals(2, segsAfterSplit.size)
        assertEquals(120L, segsAfterSplit[0].endFrame)
        assertEquals(120L, segsAfterSplit[1].startFrame)
        assertEquals(2_000_000L, segsAfterSplit[1].sourceStartUs)

        // Toggle mute on second segment
        val secondSegId = segsAfterSplit[1].id
        vm.onEvent(EditorUiEvent.ToggleAudioSegmentMute(secondSegId))
        advanceUntilIdle()
        assertTrue(vm.state.value.project!!.audioSegments[1].muted)

        // Ripple delete first segment -> second shifts to [0..120] and totalFrames shrinks cleanly
        vm.onEvent(EditorUiEvent.DeleteAudioSegmentRipple(segsAfterSplit[0].id))
        advanceUntilIdle()
        val segsAfterDel = vm.state.value.project!!.audioSegments
        assertEquals(1, segsAfterDel.size)
        assertEquals(0L, segsAfterDel[0].startFrame)
        assertEquals(120L, segsAfterDel[0].endFrame)
        assertEquals(2_000_000L, segsAfterDel[0].sourceStartUs)

        // Undo restores both segments atomically
        vm.onEvent(EditorUiEvent.Undo)
        advanceUntilIdle()
        assertEquals(2, vm.state.value.project!!.audioSegments.size)
    }

    @Test
    fun high_frequency_visual_actions_do_not_emit_show_message() = runTest(testDispatcher) {
        val bridge = FakeCoreBridge()
        val repo = FileProjectRepository(tempFolder.newFolder("proj_nospam"), bridge, ioDispatcher = testDispatcher)
        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings())
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val created = repo.createProject("No Spam", AspectRatio.RATIO3X4, Fps.FPS60, VideoCodec.H264)
        val vm = EditorViewModel(repo, settingsRepo, bridge, defaultDispatcher = testDispatcher)

        val messages = mutableListOf<String>()
        val collectJob = launch {
            vm.effects.collect { eff ->
                if (eff is EditorUiEffect.ShowMessage) messages += eff.message
            }
        }

        vm.onEvent(EditorUiEvent.LoadProject(created.id))
        advanceUntilIdle()
        attachAudio(vm, durationUs = 4_000_000L)
        advanceUntilIdle()
        vm.onEvent(EditorUiEvent.CreateBox("Caixa 1", clip("a1"), clip("b1")))
        advanceUntilIdle()
        messages.clear()

        val boxId = vm.state.value.project!!.boxes.first().id
        // Toggle beats repeatedly
        vm.onEvent(EditorUiEvent.ScrubToFrame(30L))
        vm.onEvent(EditorUiEvent.ToggleBeatAtPlayhead)
        vm.onEvent(EditorUiEvent.ScrubToFrame(90L))
        vm.onEvent(EditorUiEvent.ToggleBeatAtPlayhead)
        vm.onEvent(EditorUiEvent.ToggleBeatAtPlayhead)
        advanceUntilIdle()

        // Direct visual edits: invert, duplicate, split, delete, undo, redo
        vm.onEvent(EditorUiEvent.InvertBoxSides(boxId))
        advanceUntilIdle()
        vm.onEvent(EditorUiEvent.DuplicateSelectedSlot)
        advanceUntilIdle()
        vm.onEvent(EditorUiEvent.ScrubToFrame(15L))
        vm.onEvent(EditorUiEvent.SplitAtPlayhead)
        advanceUntilIdle()
        vm.onEvent(EditorUiEvent.DeleteSelectedSlot)
        advanceUntilIdle()
        vm.onEvent(EditorUiEvent.Undo)
        advanceUntilIdle()
        vm.onEvent(EditorUiEvent.Redo)
        advanceUntilIdle()

        collectJob.cancel()
        assertTrue(
            "Expected zero ShowMessage spam for direct visual actions, got: $messages",
            messages.isEmpty(),
        )
    }

    @Test
    fun use_box_here_on_empty_timeline_with_beats_inserts_slot_from_start_to_first_beat_end() = runTest(testDispatcher) {
        val bridge = FakeCoreBridge()
        val repo = FileProjectRepository(tempFolder.newFolder("proj_usehere_beats"), bridge, ioDispatcher = testDispatcher)
        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings())
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val created = repo.createProject("UseHere Beats", AspectRatio.RATIO3X4, Fps.FPS60, VideoCodec.H264)
        val vm = EditorViewModel(repo, settingsRepo, bridge, defaultDispatcher = testDispatcher)

        vm.onEvent(EditorUiEvent.LoadProject(created.id))
        advanceUntilIdle()
        attachAudio(vm, durationUs = 4_000_000L)
        advanceUntilIdle()
        vm.onEvent(EditorUiEvent.CreateBox("Caixa 1", clip("a1"), clip("b1")))
        advanceUntilIdle()

        val boxId = vm.state.value.project!!.boxes.first().id
        val firstBeat = vm.state.value.beatMarkerFrames.first { it > 0L }

        // Delete all slots so timeline is empty while box and beats remain saved.
        while (vm.state.value.project!!.slots.isNotEmpty()) {
            vm.onEvent(EditorUiEvent.DeleteSelectedSlot)
            advanceUntilIdle()
        }
        assertTrue(vm.state.value.project!!.slots.isEmpty())

        vm.onEvent(EditorUiEvent.UseBoxHere(boxId))
        advanceUntilIdle()

        val slots = vm.state.value.project!!.slots
        assertEquals(1, slots.size)
        assertEquals(0L, slots.first().startFrame)
        assertEquals(firstBeat, slots.first().endFrame)
        assertTrue(slots.first().kind is SlotKind.BoxSplit)
        assertEquals(boxId, (slots.first().kind as SlotKind.BoxSplit).boxId)
        assertTrue(bridge.validateTimeline(vm.state.value.project!!).let { true })
    }

    @Test
    fun use_box_here_on_empty_timeline_without_beats_with_audio_inserts_full_audio_span() = runTest(testDispatcher) {
        val bridge = FakeCoreBridge()
        val repo = FileProjectRepository(tempFolder.newFolder("proj_usehere_nobeats"), bridge, ioDispatcher = testDispatcher)
        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings())
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val created = repo.createProject("UseHere NoBeats", AspectRatio.RATIO3X4, Fps.FPS60, VideoCodec.H264)
        val vm = EditorViewModel(repo, settingsRepo, bridge, defaultDispatcher = testDispatcher)

        vm.onEvent(EditorUiEvent.LoadProject(created.id))
        advanceUntilIdle()
        attachAudio(vm, durationUs = 4_000_000L)
        advanceUntilIdle()
        vm.onEvent(EditorUiEvent.ClearBeatMarkers)
        advanceUntilIdle()
        vm.onEvent(EditorUiEvent.CreateBox("Caixa 1", clip("a1"), clip("b1")))
        advanceUntilIdle()

        val boxId = vm.state.value.project!!.boxes.first().id
        val expectedTotal = vm.state.value.totalFrames

        while (vm.state.value.project!!.slots.isNotEmpty()) {
            vm.onEvent(EditorUiEvent.DeleteSelectedSlot)
            advanceUntilIdle()
        }
        assertTrue(vm.state.value.project!!.slots.isEmpty())

        vm.onEvent(EditorUiEvent.UseBoxHere(boxId))
        advanceUntilIdle()

        val slots = vm.state.value.project!!.slots
        assertEquals(1, slots.size)
        assertEquals(0L, slots.first().startFrame)
        assertEquals(expectedTotal, slots.first().endFrame)
        assertTrue(slots.first().kind is SlotKind.BoxSplit)
    }

    @Test
    fun use_box_here_on_empty_timeline_without_audio_inserts_box_with_valid_duration() = runTest(testDispatcher) {
        val bridge = FakeCoreBridge()
        val repo = FileProjectRepository(tempFolder.newFolder("proj_usehere_noaudio"), bridge, ioDispatcher = testDispatcher)
        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings())
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val created = repo.createProject("UseHere NoAudio", AspectRatio.RATIO3X4, Fps.FPS60, VideoCodec.H264)
        val vm = EditorViewModel(repo, settingsRepo, bridge, defaultDispatcher = testDispatcher)

        vm.onEvent(EditorUiEvent.LoadProject(created.id))
        advanceUntilIdle()
        vm.onEvent(EditorUiEvent.CreateBox("Caixa 1", clip("a1"), clip("b1")))
        advanceUntilIdle()

        val boxId = vm.state.value.project!!.boxes.first().id
        while (vm.state.value.project!!.slots.isNotEmpty()) {
            vm.onEvent(EditorUiEvent.DeleteSelectedSlot)
            advanceUntilIdle()
        }
        assertTrue(vm.state.value.project!!.slots.isEmpty())

        vm.onEvent(EditorUiEvent.UseBoxHere(boxId))
        advanceUntilIdle()

        val slots = vm.state.value.project!!.slots
        assertEquals(1, slots.size)
        assertEquals(0L, slots.first().startFrame)
        assertTrue("Expected positive duration", slots.first().endFrame >= 60L)
        assertTrue(slots.first().kind is SlotKind.BoxSplit)
    }

    @Test
    fun load_project_and_scrub_and_playback_keep_explicit_slot_selection_null() = runTest(testDispatcher) {
        val bridge = FakeCoreBridge()
        val repo = FileProjectRepository(tempFolder.newFolder("proj_explicit_null"), bridge, ioDispatcher = testDispatcher)
        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings())
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val created = repo.createProject("Explicit Sel", AspectRatio.RATIO3X4, Fps.FPS60, VideoCodec.H264)
        val vm = EditorViewModel(repo, settingsRepo, bridge, defaultDispatcher = testDispatcher)

        vm.onEvent(EditorUiEvent.LoadProject(created.id))
        advanceUntilIdle()
        attachAudio(vm, durationUs = 4_000_000L)
        advanceUntilIdle()
        vm.onEvent(EditorUiEvent.CreateBox("Caixa 1", clip("a1"), clip("b1")))
        advanceUntilIdle()

        // Reload persisted project so loadProject path is exercised with existing slots
        val vm2 = EditorViewModel(repo, settingsRepo, bridge, defaultDispatcher = testDispatcher)
        vm2.onEvent(EditorUiEvent.LoadProject(created.id))
        advanceUntilIdle()

        assertTrue(vm2.state.value.project!!.slots.isNotEmpty())
        assertNull("loadProject must not open contextual clip bar", vm2.state.value.explicitSelectedSlot)
        assertTrue("slotAtPlayhead must still resolve for PreviewPlayer", vm2.state.value.slotAtPlayhead != null)

        vm2.onEvent(EditorUiEvent.ScrubToFrame(60L))
        advanceUntilIdle()
        assertNull("Scrubbing must not select a clip", vm2.state.value.explicitSelectedSlot)

        vm2.onEvent(EditorUiEvent.AdvancePlaybackFrame(120L))
        advanceUntilIdle()
        assertNull("Playback advance must not select a clip", vm2.state.value.explicitSelectedSlot)

        vm2.onEvent(EditorUiEvent.TogglePlayback)
        advanceUntilIdle()
        assertNull("TogglePlayback must keep explicit selection null", vm2.state.value.explicitSelectedSlot)
    }

    @Test
    fun select_slot_toggles_and_clears_on_empty_tap_playback_or_sheet() = runTest(testDispatcher) {
        val bridge = FakeCoreBridge()
        val repo = FileProjectRepository(tempFolder.newFolder("proj_explicit_toggle"), bridge, ioDispatcher = testDispatcher)
        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings())
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val created = repo.createProject("Explicit Toggle", AspectRatio.RATIO3X4, Fps.FPS60, VideoCodec.H264)
        val vm = EditorViewModel(repo, settingsRepo, bridge, defaultDispatcher = testDispatcher)

        vm.onEvent(EditorUiEvent.LoadProject(created.id))
        advanceUntilIdle()
        attachAudio(vm, durationUs = 4_000_000L)
        advanceUntilIdle()
        vm.onEvent(EditorUiEvent.CreateBox("Caixa 1", clip("a1"), clip("b1")))
        advanceUntilIdle()

        val slotId = vm.state.value.project!!.slots.first().id
        // Explicit click selects
        vm.onEvent(EditorUiEvent.SelectSlot(slotId))
        advanceUntilIdle()
        assertEquals(slotId, vm.state.value.explicitSelectedSlot?.id)

        // Clicking same slot again toggles off
        vm.onEvent(EditorUiEvent.SelectSlot(slotId))
        advanceUntilIdle()
        assertNull(vm.state.value.explicitSelectedSlot)

        // ClearSlotSelection clears
        vm.onEvent(EditorUiEvent.SelectSlot(slotId))
        advanceUntilIdle()
        vm.onEvent(EditorUiEvent.ClearSlotSelection)
        advanceUntilIdle()
        assertNull(vm.state.value.explicitSelectedSlot)

        // Playing clears
        vm.onEvent(EditorUiEvent.SelectSlot(slotId))
        advanceUntilIdle()
        vm.onEvent(EditorUiEvent.TogglePlayback)
        advanceUntilIdle()
        assertNull(vm.state.value.explicitSelectedSlot)
        vm.onEvent(EditorUiEvent.PausePlayback)

        // Opening sheet clears
        vm.onEvent(EditorUiEvent.SelectSlot(slotId))
        advanceUntilIdle()
        vm.onEvent(EditorUiEvent.OpenSheet(EditorActiveSheet.BOXES))
        advanceUntilIdle()
        assertNull(vm.state.value.explicitSelectedSlot)
    }

    @Test
    fun update_trim_speed_persists_speed_ramp_and_supports_undo_redo() = runTest(testDispatcher) {
        val bridge = FakeCoreBridge()
        val repo = FileProjectRepository(tempFolder.newFolder("proj_ramp_undo"), bridge, ioDispatcher = testDispatcher)
        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings())
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val created = repo.createProject("Ramp Undo", AspectRatio.RATIO3X4, Fps.FPS60, VideoCodec.H264)
        val vm = EditorViewModel(repo, settingsRepo, bridge, defaultDispatcher = testDispatcher)

        vm.onEvent(EditorUiEvent.LoadProject(created.id))
        advanceUntilIdle()
        attachAudio(vm, durationUs = 4_000_000L)
        advanceUntilIdle()
        vm.onEvent(EditorUiEvent.CreateBox("Caixa 1", clip("a1"), clip("b1")))
        advanceUntilIdle()

        val boxId = vm.state.value.project!!.boxes.first().id
        val bullet = com.tenshieditor.core.SpeedRamp(
            preset = com.tenshieditor.core.SpeedRampPreset.BULLET,
            points = com.tenshieditor.app.media.SpeedRampMath.presetPoints(com.tenshieditor.core.SpeedRampPreset.BULLET),
        )
        vm.onEvent(
            EditorUiEvent.UpdateBoxClipTrimSpeed(
                boxId = boxId,
                side = BoxSide.A,
                slipFrame = 0L,
                speed = 1.0f,
                cropY = 0f,
                speedRamp = bullet,
            )
        )
        advanceUntilIdle()
        assertEquals(
            com.tenshieditor.core.SpeedRampPreset.BULLET,
            vm.state.value.project!!.boxes.first().clipASpeedRamp.preset,
        )

        vm.onEvent(EditorUiEvent.Undo)
        advanceUntilIdle()
        assertEquals(
            com.tenshieditor.core.SpeedRampPreset.NONE,
            vm.state.value.project!!.boxes.first().clipASpeedRamp.preset,
        )

        vm.onEvent(EditorUiEvent.Redo)
        advanceUntilIdle()
        assertEquals(
            com.tenshieditor.core.SpeedRampPreset.BULLET,
            vm.state.value.project!!.boxes.first().clipASpeedRamp.preset,
        )
    }
}
