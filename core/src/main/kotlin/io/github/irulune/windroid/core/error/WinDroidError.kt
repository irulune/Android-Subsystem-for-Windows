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

    class RuntimeUnavailable(appName: String) : WinDroidError(
        "RUNTIME_UNAVAILABLE",
        "$appName can't be launched yet: the Windows runtime is not part of this version.",
    )
}
