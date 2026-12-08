package io.github.irulune.windroid.core.installer

import io.github.irulune.windroid.core.importing.ExecutableImporter
import io.github.irulune.windroid.core.library.AppLibrary
import io.github.irulune.windroid.core.model.AppProfile
import io.github.irulune.windroid.core.model.PrefixConfig
import io.github.irulune.windroid.core.model.PrefixSharingMode
import io.github.irulune.windroid.core.runtime.RuntimeDirectoryLayout
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class PrefixMetadata(
    val prefixId: String,
    val sharingMode: PrefixSharingMode,
    val ownerProfileIds: List<String>,
    val customInstallSubdir: String = "",
    val createdAtMillis: Long,
)

/**
 * Manages per-application Wine prefixes and enforces strict isolation during creation and uninstall.
 */
class WinePrefixManager(
    private val layout: RuntimeDirectoryLayout,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun prefixDir(prefixId: String): File = layout.prefixFor(prefixId)

    fun driveCDir(prefixId: String): File = File(prefixDir(prefixId), "drive_c")

    /**
     * Ensures standard Wine prefix directories (`drive_c`, `Program Files`, etc.) exist
     * and writes prefix metadata tracking ownership cleanly.
     */
    fun preparePrefix(
        profileId: String,
        config: PrefixConfig = PrefixConfig(prefixId = profileId),
    ): File {
        val sanitizedId = config.prefixId.trim().ifEmpty { profileId }
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val dir = prefixDir(sanitizedId)
        val driveC = File(dir, "drive_c")
        listOf(
            driveC,
            File(driveC, "Program Files"),
            File(driveC, "Program Files (x86)"),
            File(driveC, "users/Public"),
            File(driveC, "windows/system32"),
        ).forEach { it.mkdirs() }

        val custom = config.customInstallSubdir.trim().trim('/', '\\')
        if (custom.isNotEmpty()) {
            File(driveC, custom).mkdirs()
        }

        val metaFile = File(dir, METADATA_FILE)
        val existingMeta = if (metaFile.isFile) {
            runCatching { json.decodeFromString(PrefixMetadata.serializer(), metaFile.readText()) }.getOrNull()
        } else {
            null
        }
        val updatedOwners = ((existingMeta?.ownerProfileIds ?: emptyList()) + profileId).distinct()
        val metadata = PrefixMetadata(
            prefixId = sanitizedId,
            sharingMode = config.sharingMode,
            ownerProfileIds = updatedOwners,
            customInstallSubdir = custom,
            createdAtMillis = existingMeta?.createdAtMillis ?: clock(),
        )
        metaFile.writeText(json.encodeToString(PrefixMetadata.serializer(), metadata))
        return dir
    }

    fun resolveInstallDirectory(prefixId: String, appName: String, customSubdir: String): File {
        val driveC = driveCDir(prefixId)
        val cleanCustom = customSubdir.trim().trim('/', '\\')
        return if (cleanCustom.isNotEmpty()) {
            File(driveC, cleanCustom)
        } else {
            val safeName = appName.replace(Regex("[^a-zA-Z0-9 ._-]"), "_").trim().ifEmpty { "App" }
            File(driveC, "Program Files/$safeName")
        }
    }

    /** Resolves an installed executable inside the prefix, rejecting path traversal attempts. */
    fun resolveExecutableInPrefix(profile: AppProfile): File? {
        val rel = profile.launchExecutableRelativePath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val prefixRoot = prefixDir(profile.effectivePrefixId()).canonicalFile
        val resolved = File(prefixRoot, rel).canonicalFile
        return if (resolved.path.startsWith(prefixRoot.path + File.separator)) resolved else null
    }

    fun resolveWorkingDirectory(profile: AppProfile, executableFile: File): File {
        val configured = profile.launch.workingDirectory.trim()
        if (configured.isNotEmpty()) {
            val prefixRoot = prefixDir(profile.effectivePrefixId()).canonicalFile
            val candidate = if (configured.startsWith("/") || configured.contains(":")) {
                File(configured)
            } else {
                File(driveCDir(profile.effectivePrefixId()), configured)
            }.canonicalFile
            if (candidate.isDirectory && candidate.path.startsWith(prefixRoot.path)) {
                return candidate
            }
        }
        return executableFile.parentFile ?: prefixDir(profile.effectivePrefixId())
    }

    /**
     * Safely uninstalls [profile]: removes its library entry, imported binary, and install logs,
     * and deletes the Wine prefix directory ONLY if no other app in [library] shares that prefixId.
     */
    suspend fun uninstallApp(
        profile: AppProfile,
        library: AppLibrary,
        importer: ExecutableImporter,
    ): UninstallResult {
        library.load()
        val allApps = library.apps.value.orEmpty()
        val prefixId = profile.effectivePrefixId()
        val otherOwners = allApps.filter { it.id != profile.id && it.effectivePrefixId() == prefixId }

        library.remove(profile.id)
        importer.deleteFiles(profile)

        profile.installLogRelativePath?.let { rel ->
            val logFile = File(layout.rootDir, rel)
            if (logFile.canonicalPath.startsWith(layout.logsDir.canonicalPath)) {
                logFile.delete()
            }
        }

        val prefixDir = prefixDir(prefixId)
        val deletedPrefix = if (otherOwners.isEmpty()) {
            if (prefixDir.exists()) prefixDir.deleteRecursively() else true
        } else {
            val metaFile = File(prefixDir, METADATA_FILE)
            if (metaFile.isFile) {
                runCatching {
                    val old = json.decodeFromString(PrefixMetadata.serializer(), metaFile.readText())
                    val updated = old.copy(ownerProfileIds = old.ownerProfileIds.filterNot { it == profile.id })
                    metaFile.writeText(json.encodeToString(PrefixMetadata.serializer(), updated))
                }
            }
            false
        }
        return UninstallResult(
            prefixDeleted = deletedPrefix,
            preservedSharedOwners = otherOwners.map { it.name },
        )
    }

    companion object {
        const val METADATA_FILE = ".asw-prefix.json"
    }
}

data class UninstallResult(
    val prefixDeleted: Boolean,
    val preservedSharedOwners: List<String>,
)
