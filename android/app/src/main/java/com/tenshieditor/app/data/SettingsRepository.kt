package com.tenshieditor.app.data

import android.content.Context
import androidx.compose.runtime.Immutable
import com.tenshieditor.core.ExportProfile
import com.tenshieditor.core.VideoCodec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class PreviewQuality {
    LIGHT_540P,
    AUTO,
    SHARP,
}

enum class AnimationPreference {
    FULL,
    REDUCED,
    OFF,
}

enum class CacheLimitPreset(val bytes: Long, val label: String) {
    MB_500(500L * 1024L * 1024L, "500 MB"),
    GB_1(1024L * 1024L * 1024L, "1 GB"),
    GB_2(2048L * 1024L * 1024L, "2 GB"),
}

@Immutable
data class AppSettings(
    val defaultCodec: VideoCodec = VideoCodec.H264,
    val previewQuality: PreviewQuality = PreviewQuality.AUTO,
    val exportProfile: ExportProfile = ExportProfile.SMOOTH_EDITING,
    val hardwareCompatibilityMode: Boolean = false,
    val animationPreference: AnimationPreference = AnimationPreference.FULL,
    val hapticFeedbackEnabled: Boolean = true,
    val cacheLimit: CacheLimitPreset = CacheLimitPreset.GB_1,
)

interface SettingsRepository {
    val settings: StateFlow<AppSettings>
    fun update(transform: (AppSettings) -> AppSettings)
}

class SharedPrefsSettingsRepository(context: Context) : SettingsRepository {
    private val prefs = context.getSharedPreferences("tenshi_settings", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(loadInitial())
    override val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    override fun update(transform: (AppSettings) -> AppSettings) {
        _settings.update { current ->
            val next = transform(current)
            persist(next)
            next
        }
    }

    private fun loadInitial(): AppSettings {
        return AppSettings(
            defaultCodec = enumValueOrDefault(prefs.getString("default_codec", null), VideoCodec.H264),
            previewQuality = enumValueOrDefault(prefs.getString("preview_quality", null), PreviewQuality.AUTO),
            exportProfile = enumValueOrDefault(prefs.getString("export_profile", null), ExportProfile.SMOOTH_EDITING),
            hardwareCompatibilityMode = prefs.getBoolean("hw_compat_mode", false),
            animationPreference = enumValueOrDefault(prefs.getString("animation_pref", null), AnimationPreference.FULL),
            hapticFeedbackEnabled = prefs.getBoolean("haptic_enabled", true),
            cacheLimit = enumValueOrDefault(prefs.getString("cache_limit", null), CacheLimitPreset.GB_1),
        )
    }

    private fun persist(value: AppSettings) {
        prefs.edit()
            .putString("default_codec", value.defaultCodec.name)
            .putString("preview_quality", value.previewQuality.name)
            .putString("export_profile", value.exportProfile.name)
            .putBoolean("hw_compat_mode", value.hardwareCompatibilityMode)
            .putString("animation_pref", value.animationPreference.name)
            .putBoolean("haptic_enabled", value.hapticFeedbackEnabled)
            .putString("cache_limit", value.cacheLimit.name)
            .apply()
    }

    private inline fun <reified T : Enum<T>> enumValueOrDefault(raw: String?, default: T): T {
        if (raw.isNullOrBlank()) return default
        return runCatching { enumValueOf<T>(raw) }.getOrDefault(default)
    }
}
