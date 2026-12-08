package io.github.irulune.windroid.core.error

/** Every failure the user can see has a stable code, a plain message and optional technical detail. */
sealed class WinDroidError(val code: String, val message: String, val detail: String? = null) {
    class UnsupportedFile(message: String) : WinDroidError("IMPORT_UNSUPPORTED", message)

    class ImportFailed(message: String, detail: String? = null) :
        WinDroidError("IMPORT_FAILED", message, detail)

    class NotEnoughStorage(neededBytes: Long, freeBytes: Long) : WinDroidError(
        "STORAGE_FULL",
        "There is not enough free storage for this file.",
        "needed=$neededBytes free=$freeBytes",
    )

    class StorageFailure(message: String, detail: String? = null) :
        WinDroidError("STORAGE", message, detail)

    class RuntimeUnavailable(appName: String, detail: String? = null) : WinDroidError(
        "RUNTIME_UNAVAILABLE",
        "$appName can't be launched yet: the Windows runtime is not installed in this environment.",
        detail,
    )

    class RuntimeLaunchFailed(appName: String, detail: String? = null) : WinDroidError(
        "RUNTIME_LAUNCH_FAILED",
        "$appName failed to start in the Windows runtime.",
        detail,
    )

    class DuplicateExecutable(existingName: String, sha256Prefix: String) : WinDroidError(
        "IMPORT_DUPLICATE",
        "This executable matches \"$existingName\" already in your library ($sha256Prefix).",
    )

    class ShortcutInvalid(message: String, detail: String? = null) : WinDroidError(
        "SHORTCUT_INVALID",
        message,
        detail,
    )

    class InstallerFailed(appName: String, exitCode: Int? = null, detail: String? = null) : WinDroidError(
        "INSTALLER_FAILED",
        if (exitCode != null) "$appName installer failed with exit code $exitCode." else "$appName installer failed.",
        detail,
    )

    class InstallerCancelled(appName: String) : WinDroidError(
        "INSTALLER_CANCELLED",
        "Installation of $appName was cancelled. Your imported installer file was preserved.",
    )

    class InstallerTimeout(appName: String, timeoutSeconds: Long) : WinDroidError(
        "INSTALLER_TIMEOUT",
        "$appName installer timed out after ${timeoutSeconds}s.",
    )

    class PrefixError(message: String, detail: String? = null) : WinDroidError(
        "PREFIX_ERROR",
        message,
        detail,
    )
}
