package io.github.irulune.windroid.core.importing

import io.github.irulune.windroid.core.compat.CompatibilityAssessor
import io.github.irulune.windroid.core.compat.CompatibilityReport
import io.github.irulune.windroid.core.error.WinDroidError
import io.github.irulune.windroid.core.hardware.HardwareProfile
import io.github.irulune.windroid.core.library.AppLibrary
import io.github.irulune.windroid.core.model.AppCategory
import io.github.irulune.windroid.core.model.AppProfile
import io.github.irulune.windroid.core.model.ImportKind
import io.github.irulune.windroid.core.model.LaunchSettings
import java.io.InputStream

enum class DuplicateKind(val label: String) {
    EXACT_SHA256("Identical file (SHA-256 match)"),
    SAME_FILE_NAME("Same file name"),
}

data class DuplicateMatch(
    val existingProfile: AppProfile,
    val kind: DuplicateKind,
)

data class StagedAssessment(
    val staged: StagedImport,
    val compatibility: CompatibilityReport,
    val duplicate: DuplicateMatch?,
)

sealed interface StageAssessmentResult {
    data class Ready(val assessment: StagedAssessment) : StageAssessmentResult
    data class Failed(val error: WinDroidError) : StageAssessmentResult
}

sealed interface ConfirmImportResult {
    data class Saved(val profile: AppProfile) : ConfirmImportResult
    data class Failed(val error: WinDroidError) : ConfirmImportResult
}

/** Coordinates staging, PE/MSI inspection, compatibility assessment, duplicate checks, and saving. */
class ImportCoordinator(
    private val importer: ExecutableImporter,
    private val library: AppLibrary,
) {
    suspend fun stageAndAssess(
        displayName: String,
        sizeBytes: Long?,
        hardware: HardwareProfile?,
        open: () -> InputStream?,
        onProgress: (copiedBytes: Long) -> Unit = {},
    ): StageAssessmentResult {
        return when (val result = importer.stage(displayName, sizeBytes, open, onProgress)) {
            is StageResult.Failed -> StageAssessmentResult.Failed(result.error)
            is StageResult.Staged -> {
                library.load()
                val existing = library.apps.value.orEmpty()
                val staged = result.staged
                val duplicate = findDuplicate(staged, existing)
                val compatibility = CompatibilityAssessor.assess(staged.fileName, staged.info, hardware)
                StageAssessmentResult.Ready(
                    StagedAssessment(
                        staged = staged,
                        compatibility = compatibility,
                        duplicate = duplicate,
                    ),
                )
            }
        }
    }

    suspend fun confirmImport(
        staged: StagedImport,
        name: String,
        category: AppCategory,
        kind: ImportKind,
        launch: LaunchSettings = LaunchSettings(),
        allowDuplicate: Boolean = false,
        prefix: io.github.irulune.windroid.core.model.PrefixConfig = io.github.irulune.windroid.core.model.PrefixConfig(prefixId = staged.id),
        nowMillis: Long = System.currentTimeMillis(),
    ): ConfirmImportResult {
        library.load()
        val existing = library.apps.value.orEmpty()
        val duplicate = findDuplicate(staged, existing)
        if (!allowDuplicate && duplicate?.kind == DuplicateKind.EXACT_SHA256) {
            importer.discard(staged)
            return ConfirmImportResult.Failed(
                WinDroidError.DuplicateExecutable(
                    duplicate.existingProfile.name,
                    staged.sha256.take(12),
                ),
            )
        }
        return runCatching {
            val profile = importer.confirm(staged, name, category, kind, launch, prefix, nowMillis)
            library.save(profile)
            ConfirmImportResult.Saved(profile)
        }.getOrElse { error ->
            importer.discard(staged)
            ConfirmImportResult.Failed(
                WinDroidError.ImportFailed("Could not save the imported application.", error.toString()),
            )
        }
    }

    suspend fun discard(staged: StagedImport) {
        importer.discard(staged)
    }

    suspend fun deleteApp(profile: AppProfile) {
        library.remove(profile.id)
        importer.deleteFiles(profile)
    }

    private fun findDuplicate(staged: StagedImport, existing: List<AppProfile>): DuplicateMatch? {
        val exact = existing.firstOrNull { it.executable.sha256.equals(staged.sha256, ignoreCase = true) }
        if (exact != null) return DuplicateMatch(exact, DuplicateKind.EXACT_SHA256)
        val sameName = existing.firstOrNull {
            it.executable.fileName.equals(staged.fileName, ignoreCase = true)
        }
        return sameName?.let { DuplicateMatch(it, DuplicateKind.SAME_FILE_NAME) }
    }
}
