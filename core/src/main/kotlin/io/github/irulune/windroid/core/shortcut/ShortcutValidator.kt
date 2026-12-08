package io.github.irulune.windroid.core.shortcut

import io.github.irulune.windroid.core.error.WinDroidError
import io.github.irulune.windroid.core.importing.ExecutableImporter
import io.github.irulune.windroid.core.installer.WinePrefixManager
import io.github.irulune.windroid.core.library.AppLibrary
import io.github.irulune.windroid.core.model.AppProfile
import io.github.irulune.windroid.core.model.ImportKind
import io.github.irulune.windroid.core.runtime.RuntimeDirectoryLayout

sealed interface ShortcutResolution {
    data class Valid(val profile: AppProfile) : ShortcutResolution
    data class Invalid(val error: WinDroidError.ShortcutInvalid) : ShortcutResolution
}

/** Validates shortcut launch intents so deleted profiles or missing binaries fail cleanly. */
object ShortcutValidator {
    suspend fun resolve(
        profileId: String?,
        library: AppLibrary,
        importer: ExecutableImporter,
        layout: RuntimeDirectoryLayout? = null,
    ): ShortcutResolution {
        val id = profileId?.trim().orEmpty()
        if (id.isEmpty()) {
            return ShortcutResolution.Invalid(
                WinDroidError.ShortcutInvalid("This shortcut does not specify an application profile."),
            )
        }
        library.load()
        val profile = library.apps.value.orEmpty().firstOrNull { it.id == id }
            ?: return ShortcutResolution.Invalid(
                WinDroidError.ShortcutInvalid(
                    "The application for this shortcut is no longer in your ASW library.",
                    "profileId=$id",
                ),
            )

        val file = if (profile.kind == ImportKind.INSTALLER && layout != null) {
            WinePrefixManager(layout).resolveExecutableInPrefix(profile) ?: importer.fileFor(profile)
        } else {
            importer.fileFor(profile)
        }
        if (!file.isFile) {
            return ShortcutResolution.Invalid(
                WinDroidError.ShortcutInvalid(
                    "${profile.name} cannot be launched because its executable file is missing.",
                    "expected=${file.absolutePath}",
                ),
            )
        }

        return ShortcutResolution.Valid(profile)
    }
}
