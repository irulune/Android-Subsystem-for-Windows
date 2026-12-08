package io.github.irulune.windroid.shortcut

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import io.github.irulune.windroid.MainActivity
import io.github.irulune.windroid.R
import io.github.irulune.windroid.core.model.AppProfile

sealed interface PinShortcutResult {
    data object Requested : PinShortcutResult
    data object UnsupportedByLauncher : PinShortcutResult
    data class Failed(val reason: String) : PinShortcutResult
}

/** Creates supported Android home-screen shortcuts that open WinDroid and launch a Windows app profile. */
object ShortcutHelper {
    const val ACTION_LAUNCH_SHORTCUT = "io.github.irulune.windroid.action.LAUNCH_PROFILE"
    const val EXTRA_PROFILE_ID = "profile_id"

    fun createLaunchIntent(context: Context, profileId: String): Intent =
        Intent(context, MainActivity::class.java).apply {
            action = ACTION_LAUNCH_SHORTCUT
            putExtra(EXTRA_PROFILE_ID, profileId)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }

    fun requestPinShortcut(context: Context, profile: AppProfile): PinShortcutResult {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) {
            return PinShortcutResult.UnsupportedByLauncher
        }
        return runCatching {
            val shortcut = ShortcutInfoCompat.Builder(context, "windroid-app-${profile.id}")
                .setShortLabel(profile.name.take(24).ifBlank { profile.executable.fileName.take(24) })
                .setLongLabel("Launch ${profile.name} in WinDroid")
                .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
                .setIntent(createLaunchIntent(context, profile.id))
                .build()

            val requested = ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
            if (requested) PinShortcutResult.Requested else PinShortcutResult.UnsupportedByLauncher
        }.getOrElse { error ->
            PinShortcutResult.Failed(error.message ?: "Shortcut request failed")
        }
    }
}
