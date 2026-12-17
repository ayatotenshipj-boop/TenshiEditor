package com.tenshieditor.app

import android.app.Application
import com.tenshieditor.app.core.AndroidHardwareCodecDetector
import com.tenshieditor.app.core.CacheManager
import com.tenshieditor.app.core.CoreBridge
import com.tenshieditor.app.core.DeviceTierConfig
import com.tenshieditor.app.core.HardwareCodecDetector
import com.tenshieditor.app.core.UniFfiCoreBridge
import com.tenshieditor.app.core.detectDeviceTier
import com.tenshieditor.app.data.FileProjectRepository
import com.tenshieditor.app.data.ProjectRepository
import com.tenshieditor.app.data.SettingsRepository
import com.tenshieditor.app.data.SharedPrefsSettingsRepository
import com.tenshieditor.app.media.PreviewProxyManager
import com.tenshieditor.app.update.GitHubUpdater
import java.io.File
import java.util.concurrent.Executors

/**
 * Process-scoped dependency container surviving Activity recreation, rotation, and split-screen.
 * Prevents Activity leaks and `RejectedExecutionException` when background proxy or export tasks
 * outlive an individual [MainActivity] instance.
 */
class AppContainer(application: Application) {
    val coreBridge: CoreBridge by lazy { UniFfiCoreBridge() }
    val cacheManager: CacheManager by lazy { CacheManager(application.cacheDir) }
    val projectRepository: ProjectRepository by lazy {
        FileProjectRepository(File(application.filesDir, "projects"), coreBridge)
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
    val codecDetector: HardwareCodecDetector by lazy { AndroidHardwareCodecDetector() }
    val deviceTier: DeviceTierConfig by lazy { detectDeviceTier(application.applicationContext) }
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
}
