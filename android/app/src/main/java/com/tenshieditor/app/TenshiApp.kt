package com.tenshieditor.app

import android.app.Application
import android.content.ComponentCallbacks2
import com.tenshieditor.app.core.AndroidHardwareCodecDetector
import com.tenshieditor.app.core.CacheManager
import com.tenshieditor.app.core.CoreBridge
import com.tenshieditor.app.core.DeviceTier
import com.tenshieditor.app.core.HardwareCodecDetector
import com.tenshieditor.app.core.UniFfiCoreBridge
import com.tenshieditor.app.core.detectDeviceTier
import com.tenshieditor.app.data.FileProjectRepository
import com.tenshieditor.app.data.ProjectRepository
import com.tenshieditor.app.data.SettingsRepository
import com.tenshieditor.app.data.SharedPrefsSettingsRepository
import com.tenshieditor.app.media.DeviceVideoRepository
import com.tenshieditor.app.media.MediaImportCoordinator
import com.tenshieditor.app.media.PreviewProxyManager
import com.tenshieditor.app.media.VideoAudioExtractor
import com.tenshieditor.app.update.GitHubUpdater
import java.io.File
import java.util.concurrent.Executors

/**
 * Process-scoped dependency container surviving Activity recreation, rotation, and split-screen.
 * Prevents Activity leaks and `RejectedExecutionException` when background proxy or export tasks
 * outlive an individual [MainActivity] instance.
 */
class AppContainer(application: Application) {
    val projectsRootDir: File = File(application.filesDir, "projects").apply { mkdirs() }
    val coreBridge: CoreBridge by lazy { UniFfiCoreBridge() }
    val cacheManager: CacheManager by lazy { CacheManager(application.cacheDir) }
    val projectRepository: ProjectRepository by lazy {
        FileProjectRepository(projectsRootDir, coreBridge)
    }
    val settingsRepository: SettingsRepository by lazy {
        SharedPrefsSettingsRepository(application.applicationContext)
    }
    val previewProxyManager: PreviewProxyManager by lazy {
        PreviewProxyManager(
            context = application.applicationContext,
            cacheManager = cacheManager,
            cacheLimitBytesProvider = { settingsRepository.settings.value.cacheLimit.bytes },
        )
    }
    val videoAudioExtractor: VideoAudioExtractor by lazy {
        VideoAudioExtractor(
            context = application.applicationContext,
            projectsRootDir = projectsRootDir,
        )
    }
    val mediaImportCoordinator: MediaImportCoordinator by lazy {
        MediaImportCoordinator(
            context = application.applicationContext,
            coreBridge = coreBridge,
            allowedRootDirs = listOf(application.cacheDir, projectsRootDir),
        )
    }
    val codecDetector: HardwareCodecDetector by lazy { AndroidHardwareCodecDetector() }
    val deviceTier: DeviceTier by lazy { detectDeviceTier(application.applicationContext) }
    val updater: GitHubUpdater by lazy {
        GitHubUpdater(
            coreBridge = coreBridge,
            repoSlug = BuildConfig.GITHUB_REPO,
            currentVersion = BuildConfig.VERSION_NAME,
        )
    }
}

class TenshiApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Sweep any orphaned temporary export renders left behind by a previous process kill.
        Executors.newSingleThreadExecutor().let { exec ->
            exec.execute {
                runCatching { container.cacheManager.cleanupOrphanedExportTemps() }
                exec.shutdown()
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        DeviceVideoRepository.evictMemoryCache(level)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        @Suppress("DEPRECATION")
        DeviceVideoRepository.evictMemoryCache(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
    }
}
