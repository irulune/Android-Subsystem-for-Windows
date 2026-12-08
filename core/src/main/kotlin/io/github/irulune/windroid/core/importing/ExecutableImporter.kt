package io.github.irulune.windroid.core.importing

import io.github.irulune.windroid.core.compat.KnownApps
import io.github.irulune.windroid.core.error.WinDroidError
import io.github.irulune.windroid.core.executable.ExecutableInfo
import io.github.irulune.windroid.core.executable.FileFormat
import io.github.irulune.windroid.core.executable.InspectionResult
import io.github.irulune.windroid.core.executable.PeInspector
import io.github.irulune.windroid.core.model.AppCategory
import io.github.irulune.windroid.core.model.AppProfile
import io.github.irulune.windroid.core.model.ImportKind
import io.github.irulune.windroid.core.model.LaunchSettings
import io.github.irulune.windroid.core.model.StoredExecutable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** A file that has been copied and inspected but not yet added to the library. */
data class StagedImport(
    val id: String,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String,
    val info: ExecutableInfo,
    val suggestedName: String,
    val suggestedCategory: AppCategory,
    val suggestedKind: ImportKind,
)

sealed interface StageResult {
    data class Staged(val staged: StagedImport) : StageResult
    data class Failed(val error: WinDroidError) : StageResult
}

/**
 * Copies a chosen .exe or .msi into private storage, because Wine needs a real file path.
 * Files wait in `staging/` until the user confirms, then move to `apps/<id>/`.
 */
class ExecutableImporter(
    private val libraryRoot: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val freeSpace: () -> Long = { libraryRoot.apply { mkdirs() }.usableSpace },
) {
    private val staging = File(libraryRoot, "staging")
    private val apps = File(libraryRoot, "apps")

    suspend fun stage(
        displayName: String,
        sizeBytes: Long?,
        open: () -> InputStream?,
        onProgress: (copiedBytes: Long) -> Unit = {},
    ): StageResult = withContext(ioDispatcher) {
        val fileName = sanitizeFileName(displayName)
        val extension = fileName.substringAfterLast('.', "").lowercase()
        if (extension != "exe" && extension != "msi") {
            return@withContext StageResult.Failed(
                WinDroidError.UnsupportedFile("Choose a .exe or .msi file. \"$displayName\" is neither."),
            )
        }
        val free = freeSpace()
        if (sizeBytes != null && sizeBytes + SPARE_BYTES > free) {
            return@withContext StageResult.Failed(WinDroidError.NotEnoughStorage(sizeBytes, free))
        }

        val id = newId()
        val directory = File(staging, id)
        val target = File(directory, fileName)
        var keep = false
        try {
            directory.mkdirs()
            val digest = MessageDigest.getInstance("SHA-256")
            var copied = 0L
            val source = open() ?: throw IOException("The file provider returned no data.")
            source.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        copied += read
                        onProgress(copied)
                    }
                }
            }
            when (val inspection = PeInspector.inspect(target)) {
                is InspectionResult.Rejected ->
                    StageResult.Failed(WinDroidError.UnsupportedFile(inspection.reason))
                is InspectionResult.Supported -> {
                    keep = true
                    val hash = digest.digest().joinToString("") { "%02x".format(it) }
                    StageResult.Staged(describe(id, fileName, copied, hash, inspection.info))
                }
            }
        } catch (e: IOException) {
            StageResult.Failed(WinDroidError.ImportFailed("The file could not be copied.", e.toString()))
        } catch (e: SecurityException) {
            StageResult.Failed(WinDroidError.ImportFailed("WinDroid may not read this file.", e.toString()))
        } finally {
            if (!keep) directory.deleteRecursively()
        }
    }

    /** Moves a confirmed import into the library and returns its profile. */
    suspend fun confirm(
        staged: StagedImport,
        name: String,
        category: AppCategory,
        kind: ImportKind,
        launch: LaunchSettings = LaunchSettings(),
        prefix: io.github.irulune.windroid.core.model.PrefixConfig = io.github.irulune.windroid.core.model.PrefixConfig(prefixId = staged.id),
        nowMillis: Long = System.currentTimeMillis(),
    ): AppProfile = withContext(ioDispatcher) {
        apps.mkdirs()
        val destination = File(apps, staged.id)
        if (!File(staging, staged.id).renameTo(destination)) {
            throw IOException("Could not move the imported file into the library.")
        }
        val storedExeFile = File(destination, staged.fileName)
        val extractedIconRel = if (kind == ImportKind.PROGRAM) {
            io.github.irulune.windroid.core.executable.PeResourceExtractor.extractIcon(storedExeFile, destination, "app-icon")
                .extractedFile
                ?.relativeTo(libraryRoot)
                ?.invariantSeparatorsPath
        } else {
            null
        }
        AppProfile(
            id = staged.id,
            name = name.trim().ifEmpty { staged.suggestedName },
            category = category,
            kind = kind,
            executable = StoredExecutable(
                fileName = staged.fileName,
                relativePath = "apps/${staged.id}/${staged.fileName}",
                sizeBytes = staged.sizeBytes,
                sha256 = staged.sha256,
                info = staged.info,
            ),
            launch = launch,
            createdAtMillis = nowMillis,
            installState = if (kind == ImportKind.PROGRAM) {
                io.github.irulune.windroid.core.model.InstallationState.PORTABLE
            } else {
                io.github.irulune.windroid.core.model.InstallationState.NOT_INSTALLED
            },
            prefix = prefix,
            extractedIconRelativePath = extractedIconRel,
        )
    }

    suspend fun discard(staged: StagedImport) {
        withContext(ioDispatcher) { File(staging, staged.id).deleteRecursively() }
    }

    /** Removes imports abandoned by an earlier process. Call once at startup. */
    suspend fun clearStaging() {
        withContext(ioDispatcher) { staging.listFiles()?.forEach { it.deleteRecursively() } }
    }

    suspend fun deleteFiles(profile: AppProfile) {
        withContext(ioDispatcher) { File(apps, profile.id).deleteRecursively() }
    }

    fun fileFor(profile: AppProfile): File = File(libraryRoot, profile.executable.relativePath)

    private fun describe(
        id: String,
        fileName: String,
        size: Long,
        sha256: String,
        info: ExecutableInfo,
    ): StagedImport {
        val known = KnownApps.match(fileName)
        val stem = fileName.substringBeforeLast('.')
        val looksLikeInstaller = info.format == FileFormat.MSI ||
            info.installerToolkit != null ||
            stem.contains("setup", ignoreCase = true) ||
            stem.contains("install", ignoreCase = true)
        return StagedImport(
            id = id,
            fileName = fileName,
            sizeBytes = size,
            sha256 = sha256,
            info = info,
            suggestedName = known?.displayName ?: stem,
            suggestedCategory = known?.category ?: AppCategory.OTHER,
            suggestedKind = if (looksLikeInstaller) ImportKind.INSTALLER else ImportKind.PROGRAM,
        )
    }

    private companion object {
        const val SPARE_BYTES = 64L * 1024 * 1024
    }
}

/** The name comes from another app's file provider, so it is untrusted. */
internal fun sanitizeFileName(name: String): String {
    val cleaned = name.substringAfterLast('/').substringAfterLast('\\')
        .map { if (it.isLetterOrDigit() || it in " ._+-()[]") it else '_' }
        .joinToString("")
        .trim()
        .trimStart('.')
    val extension = cleaned.substringAfterLast('.', "").take(10)
    val stem = (if ('.' in cleaned) cleaned.substringBeforeLast('.') else cleaned)
        .take(100)
        .ifEmpty { "app" }
    return if (extension.isEmpty()) stem else "$stem.$extension"
}
