package com.tenshieditor.app.ui.settings

import com.tenshieditor.app.core.CacheManager
import com.tenshieditor.app.core.HardwareCodecDetector
import com.tenshieditor.app.data.AppSettings
import com.tenshieditor.app.data.SettingsRepository
import com.tenshieditor.app.testing.FakeCoreBridge
import com.tenshieditor.app.update.GitHubUpdater
import com.tenshieditor.app.update.HttpTransport
import com.tenshieditor.core.DeviceCapabilities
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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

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

    @Test
    fun settings_hides_and_rejects_av1_when_hardware_encoder_unavailable_and_clears_cache() = runTest(testDispatcher) {
        val cacheManager = CacheManager(tempFolder.newFolder("cache"))
        File(cacheManager.proxiesDir, "proxy.mp4").writeBytes(ByteArray(1024))

        val settingsRepo = object : SettingsRepository {
            private val flow = MutableStateFlow(AppSettings())
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override fun update(transform: (AppSettings) -> AppSettings) = flow.update(transform)
        }
        val detector = object : HardwareCodecDetector {
            override fun detectCapabilities() = DeviceCapabilities(true, true, hasHwAv1 = false)
            override fun diagnosticSummary() = "HW AV1: false"
        }
        val updater = GitHubUpdater(
            coreBridge = FakeCoreBridge(),
            repoSlug = "andrey/TenshiEditor",
            currentVersion = "0.1.0",
            updatesDir = cacheManager.updatesDir,
            transport = object : HttpTransport {
                override fun getText(url: String) = "{}"
                override fun downloadToFile(url: String, destination: File) {}
            },
        )

        val vm = SettingsViewModel(
            settingsRepository = settingsRepo,
            cacheManager = cacheManager,
            codecDetector = detector,
            updater = updater,
            appVersion = "0.1.0",
            ioDispatcher = testDispatcher,
        )
        vm.onEvent(SettingsUiEvent.RefreshStorage)
        advanceUntilIdle()
        assertEquals(1024L, vm.state.value.cacheUsage.previewProxiesBytes)

        vm.onEvent(SettingsUiEvent.SetDefaultCodec(VideoCodec.AV1))
        assertEquals(VideoCodec.H264, vm.state.value.settings.defaultCodec)

        vm.onEvent(SettingsUiEvent.ClearCache)
        advanceUntilIdle()
        assertEquals(0L, vm.state.value.cacheUsage.totalBytes)
    }
}
