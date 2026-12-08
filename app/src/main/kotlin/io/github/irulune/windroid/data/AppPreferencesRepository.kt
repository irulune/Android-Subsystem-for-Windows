package io.github.irulune.windroid.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.irulune.windroid.core.input.InputSettings
import io.github.irulune.windroid.core.memory.ResourceProfile
import io.github.irulune.windroid.core.model.TargetFpsMode
import io.github.irulune.windroid.core.performance.PerformanceConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

private val Context.windroidDataStore: DataStore<Preferences> by preferencesDataStore(name = "windroid_preferences")

data class PersistedSettings(
    val input: InputSettings = InputSettings(),
    val performance: PerformanceConfig = PerformanceConfig(),
    val darkTheme: Boolean = true,
)

/** DataStore persistence for input preferences, floating ball layout, theme, RAM profile, and performance options. */
class AppPreferencesRepository(private val context: Context) {

    val settings: Flow<PersistedSettings> = context.windroidDataStore.data
        .catch { emit(androidx.datastore.preferences.core.emptyPreferences()) }
        .map { prefs ->
            val profileName = prefs[KEY_RESOURCE_PROFILE]
            val resourceProfile = ResourceProfile.entries.firstOrNull { it.name == profileName }
                ?: ResourceProfile.BALANCED

            val fpsName = prefs[KEY_TARGET_FPS_MODE]
            val targetFpsMode = TargetFpsMode.entries.firstOrNull { it.name == fpsName }
                ?: TargetFpsMode.AUTO

            PersistedSettings(
                input = InputSettings(
                    floatingBallEnabled = prefs[KEY_BALL_ENABLED] ?: true,
                    autoHideWhenHardwareConnected = prefs[KEY_BALL_AUTO_HIDE] ?: true,
                    ballOpacity = (prefs[KEY_BALL_OPACITY] ?: 0.78f).coerceIn(0.25f, 1.0f),
                    ballSizeDp = (prefs[KEY_BALL_SIZE_DP] ?: 52f).coerceIn(36f, 80f),
                    ballXFraction = (prefs[KEY_BALL_X] ?: 0.88f).coerceIn(0f, 1f),
                    ballYFraction = (prefs[KEY_BALL_Y] ?: 0.70f).coerceIn(0f, 1f),
                    trackpadSensitivity = (prefs[KEY_TRACKPAD_SENS] ?: 1.4f).coerceIn(0.3f, 4.0f),
                    tapToClick = prefs[KEY_TAP_TO_CLICK] ?: true,
                    pointerCaptureEnabled = prefs[KEY_POINTER_CAPTURE] ?: false,
                    allowModifierLock = prefs[KEY_ALLOW_MOD_LOCK] ?: true,
                    useSystemOverlay = prefs[KEY_USE_SYSTEM_OVERLAY] ?: false,
                ),
                performance = PerformanceConfig(
                    dynamicResolutionScaling = prefs[KEY_DYNAMIC_RES] ?: true,
                    framePacingEnabled = prefs[KEY_FRAME_PACING] ?: true,
                    thermalReductionEnabled = prefs[KEY_THERMAL_GUARD] ?: true,
                    targetFpsMode = targetFpsMode,
                    resourceProfile = resourceProfile,
                ),
                darkTheme = prefs[KEY_DARK_THEME] ?: true,
            )
        }

    suspend fun saveInputSettings(input: InputSettings) {
        context.windroidDataStore.edit { prefs ->
            prefs[KEY_BALL_ENABLED] = input.floatingBallEnabled
            prefs[KEY_BALL_AUTO_HIDE] = input.autoHideWhenHardwareConnected
            prefs[KEY_BALL_OPACITY] = input.ballOpacity
            prefs[KEY_BALL_SIZE_DP] = input.ballSizeDp
            prefs[KEY_BALL_X] = input.ballXFraction
            prefs[KEY_BALL_Y] = input.ballYFraction
            prefs[KEY_TRACKPAD_SENS] = input.trackpadSensitivity
            prefs[KEY_TAP_TO_CLICK] = input.tapToClick
            prefs[KEY_POINTER_CAPTURE] = input.pointerCaptureEnabled
            prefs[KEY_ALLOW_MOD_LOCK] = input.allowModifierLock
            prefs[KEY_USE_SYSTEM_OVERLAY] = input.useSystemOverlay
        }
    }

    suspend fun savePerformanceConfig(config: PerformanceConfig) {
        context.windroidDataStore.edit { prefs ->
            prefs[KEY_RESOURCE_PROFILE] = config.resourceProfile.name
            prefs[KEY_TARGET_FPS_MODE] = config.targetFpsMode.name
            prefs[KEY_DYNAMIC_RES] = config.dynamicResolutionScaling
            prefs[KEY_FRAME_PACING] = config.framePacingEnabled
            prefs[KEY_THERMAL_GUARD] = config.thermalReductionEnabled
        }
    }

    suspend fun saveDarkTheme(darkTheme: Boolean) {
        context.windroidDataStore.edit { prefs ->
            prefs[KEY_DARK_THEME] = darkTheme
        }
    }

    private companion object {
        val KEY_RESOURCE_PROFILE = stringPreferencesKey("resource_profile")
        val KEY_TARGET_FPS_MODE = stringPreferencesKey("target_fps_mode")
        val KEY_DYNAMIC_RES = booleanPreferencesKey("dynamic_resolution")
        val KEY_FRAME_PACING = booleanPreferencesKey("frame_pacing")
        val KEY_THERMAL_GUARD = booleanPreferencesKey("thermal_guard")
        val KEY_DARK_THEME = booleanPreferencesKey("dark_theme")

        val KEY_BALL_ENABLED = booleanPreferencesKey("ball_enabled")
        val KEY_BALL_AUTO_HIDE = booleanPreferencesKey("ball_auto_hide")
        val KEY_BALL_OPACITY = floatPreferencesKey("ball_opacity")
        val KEY_BALL_SIZE_DP = floatPreferencesKey("ball_size_dp")
        val KEY_BALL_X = floatPreferencesKey("ball_x_fraction")
        val KEY_BALL_Y = floatPreferencesKey("ball_y_fraction")
        val KEY_TRACKPAD_SENS = floatPreferencesKey("trackpad_sensitivity")
        val KEY_TAP_TO_CLICK = booleanPreferencesKey("tap_to_click")
        val KEY_POINTER_CAPTURE = booleanPreferencesKey("pointer_capture")
        val KEY_ALLOW_MOD_LOCK = booleanPreferencesKey("allow_modifier_lock")
        val KEY_USE_SYSTEM_OVERLAY = booleanPreferencesKey("use_system_overlay")
    }
}
