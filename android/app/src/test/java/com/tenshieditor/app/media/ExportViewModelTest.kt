package com.tenshieditor.app.media

import com.tenshieditor.app.core.CacheManager
import com.tenshieditor.app.core.HardwareCodecDetector
import com.tenshieditor.app.data.AppSettings
import com.tenshieditor.app.data.SettingsRepository
import com.tenshieditor.app.testing.FakeCoreBridge
import com.tenshieditor.core.AspectRatio
import com.tenshieditor.core.ClipBox
import com.tenshieditor.core.ClipRef
import com.tenshieditor.core.DeviceCapabilities
import com.tenshieditor.core.ExportPlan
import com.tenshieditor.core.Fps
import com.tenshieditor.core.ProjectState
import com.tenshieditor.core.SlotKind
import com.tenshieditor.core.TimelineSlot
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class ExportViewModelTest {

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

    private fun sampleProject(): ProjectState {
        val clip = ClipRef("c1", "content://video/1", "Clip 1", 5_000_000L, 1920u, 1080u, 0u, listOf(0L))
        return ProjectState(
            schemaVersion = 4u,
            id = "p1",
            name = "Test",
            aspectRatio = AspectRatio.RATIO3X4,
            fps = Fps.FPS60,
            codec = VideoCodec.H264,
            audioUri = null,
            audioDisplayName = null,
            audioIsAacCompatible = false,
            audioVolume = 1.0f,
            audioMuted = false,
            audioDurationUs = 0L,
            audioSegments = emptyList(),
            updatedAtEpochMs = 0L,
            boxes = listOf(ClipBox("b1", "Caixa 1", false, clip, clip, 0L, 1.0f, SpeedRampMath.EMPTY_RAMP, 1.0f, 0.0f, 0.0f, 1.0f, true, 0L, 1.0f, SpeedRampMath.EMPTY_RAMP, 1.0f, 0.0f, 0.0f, 1.0f, true)),
            slots = listOf(
                TimelineSlot(
                    id = "s0",
                    startFrame = 0L,
                    endFrame = 60L,
                    kind = SlotKind.BoxSplit("b1", null, null, null, null),
                )
            ),
            importedClips = listOf(clip),
            beatMarkerFrames = emptyList(),
            waveformPeaks = emptyList(),
            detectedBpm = 0f,
            beatSensitivity = 0.50f,
            cachedOnsets = emptyList(),
            savedCombos = emptyList(),
        )
    }

    @Test
    fun export_cancel_or_error_deletes_partial_output_file_and_resets_state() = runTest(testDispatcher) {
        val cacheManager = CacheManager(tempFolder.newFolder("export_cache"))
        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings())
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val detector = object : HardwareCodecDetector {
            override fun detectCapabilities() = DeviceCapabilities(true, true, false)
            override fun diagnosticSummary() = "test"
        }

        var writtenTempFile: File? = null
        val runner = object : VideoExportRunner {
            override fun startExport(
                plan: ExportPlan,
                outputFile: File,
                hardwareCompatMode: Boolean,
                onProgress: (Float) -> Unit,
                onCompleted: (File) -> Unit,
                onFailed: (String) -> Unit,
            ) {
                outputFile.writeBytes(byteArrayOf(0, 1, 2, 3))
                writtenTempFile = outputFile
                onProgress(0.4f)
                onFailed("encoder interrupted")
            }

            override fun cancel() {}
        }

        val vm = ExportViewModel(
            coreBridge = FakeCoreBridge(),
            codecDetector = detector,
            settingsRepository = settingsRepo,
            cacheManager = cacheManager,
            exportRunner = runner,
            ioDispatcher = testDispatcher,
        )
        vm.startExport(sampleProject(), File(tempFolder.root, "final.mp4"))
        advanceUntilIdle()

        val temp = requireNotNull(writtenTempFile)
        assertFalse("partial output file must be deleted on error", temp.exists())
        assertFalse(vm.state.value.isExporting)
        assertNotNull(vm.state.value.errorMessage)
    }

    @Test
    fun export_completion_moves_file_out_of_disposable_cache_to_final_output() = runTest(testDispatcher) {
        val cacheManager = CacheManager(tempFolder.newFolder("export_cache_ok"))
        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings())
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val detector = object : HardwareCodecDetector {
            override fun detectCapabilities() = DeviceCapabilities(true, true, false)
            override fun diagnosticSummary() = "test"
        }

        var renderedTemp: File? = null
        val runner = object : VideoExportRunner {
            override fun startExport(
                plan: ExportPlan,
                outputFile: File,
                hardwareCompatMode: Boolean,
                onProgress: (Float) -> Unit,
                onCompleted: (File) -> Unit,
                onFailed: (String) -> Unit,
            ) {
                outputFile.writeBytes(byteArrayOf(9, 8, 7, 6))
                renderedTemp = outputFile
                onProgress(1f)
                onCompleted(outputFile)
            }

            override fun cancel() {}
        }

        val vm = ExportViewModel(
            coreBridge = FakeCoreBridge(),
            codecDetector = detector,
            settingsRepository = settingsRepo,
            cacheManager = cacheManager,
            exportRunner = runner,
            ioDispatcher = testDispatcher,
        )
        val destination = File(tempFolder.newFolder("movies"), "exported.mp4")
        vm.startExport(sampleProject(), destination)
        advanceUntilIdle()

        assertTrue("final file must exist outside cache", destination.exists())
        assertEquals(destination.absolutePath, vm.state.value.completedFilePath)
        assertFalse("temp file in cache must be removed after move", requireNotNull(renderedTemp).exists())
    }

    @Test
    fun lighter_export_preset_scales_plan_dimensions_and_fps_while_preserving_original_clip_uris() = runTest(testDispatcher) {
        val cacheManager = CacheManager(tempFolder.newFolder("export_cache_light"))
        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings())
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val detector = object : HardwareCodecDetector {
            override fun detectCapabilities() = DeviceCapabilities(true, true, false)
            override fun diagnosticSummary() = "test"
        }

        var capturedPlan: ExportPlan? = null
        var proxyPauseEvents = mutableListOf<Boolean>()
        val runner = object : VideoExportRunner {
            override fun startExport(
                plan: ExportPlan,
                outputFile: File,
                hardwareCompatMode: Boolean,
                onProgress: (Float) -> Unit,
                onCompleted: (File) -> Unit,
                onFailed: (String) -> Unit,
            ) {
                capturedPlan = plan
                outputFile.writeBytes(byteArrayOf(1, 2))
                onCompleted(outputFile)
            }

            override fun cancel() {}
        }

        val vm = ExportViewModel(
            coreBridge = FakeCoreBridge(),
            codecDetector = detector,
            settingsRepository = settingsRepo,
            cacheManager = cacheManager,
            exportRunner = runner,
            onExportActiveChanged = { proxyPauseEvents += it },
            ioDispatcher = testDispatcher,
        )
        val destination = File(tempFolder.newFolder("movies_light"), "light.mp4")
        vm.startExport(
            project = sampleProject(),
            finalOutputFile = destination,
            resolutionPreset = ExportResolutionPreset.LIGHT_720P,
            targetFpsOverride = 30,
        )
        advanceUntilIdle()

        val plan = requireNotNull(capturedPlan)
        assertEquals(720u, plan.width)
        assertEquals(960u, plan.height)
        assertEquals(30u, plan.fps)
        val split = plan.slots.first().kind as com.tenshieditor.core.ExportSlotKind.BoxSplit
        assertEquals("content://video/1", split.clipAUri)
        assertEquals(720u, split.geometry.rectA.width)
        assertEquals(480u, split.geometry.rectA.height)
        assertEquals(listOf(true, false), proxyPauseEvents)
    }
}
