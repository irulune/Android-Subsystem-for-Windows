package io.github.irulune.windroid.setup

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import io.github.irulune.windroid.core.runtime.ComponentState
import java.io.File

const val TERMUX_X11_PACKAGE = "com.termux.x11"

/**
 * Whether the display app is present. Installed is still reported as a problem, because WinDroid
 * cannot start the display server inside it yet.
 */
fun termuxX11State(context: Context): ComponentState = try {
    context.packageManager.getPackageInfo(TERMUX_X11_PACKAGE, 0)
    ComponentState.Broken("Termux:X11 is installed, but WinDroid cannot start its display server yet.")
} catch (e: PackageManager.NameNotFoundException) {
    ComponentState.NotIntegrated
}

/** Hands a verified APK to Android's own installer. The user has to approve it there. */
fun installApk(context: Context, apk: File): Boolean = try {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, "application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
    true
} catch (e: Exception) {
    false
}
