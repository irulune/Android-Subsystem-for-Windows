package io.github.irulune.windroid.core.installer

import io.github.irulune.windroid.core.executable.InspectionResult
import io.github.irulune.windroid.core.executable.PeInspector
import io.github.irulune.windroid.core.executable.PeResourceExtractor
import io.github.irulune.windroid.core.executable.Subsystem
import io.github.irulune.windroid.core.model.DiscoveredExecutable
import java.io.File

data class DiscoveryResult(
    val candidates: List<DiscoveredExecutable>,
    val suggestedDefault: DiscoveredExecutable?,
    val isAmbiguous: Boolean,
)

/**
 * Scans an application's Wine prefix `drive_c` tree to discover launchable Windows executables
 * while deprioritizing uninstallers, updaters, and redistributable helpers.
 */
object PrefixExecutableScanner {
    private val IGNORED_FILE_PATTERNS = listOf(
        Regex("""^unins\d*\.exe$""", RegexOption.IGNORE_CASE),
        Regex("""^uninstall.*\.exe$""", RegexOption.IGNORE_CASE),
        Regex("""^uninst.*\.exe$""", RegexOption.IGNORE_CASE),
        Regex("""^(setup|install|updater|update|crashreporter|crashpad.*|helper|vcredist.*|dxsetup)\.exe$""", RegexOption.IGNORE_CASE),
        Regex("""^(msiexec|cmd|regedit|notepad|winecfg|explorer|control|taskmgr|regsvr32)\.exe$""", RegexOption.IGNORE_CASE),
    )

    fun snapshotExePaths(prefixDir: File): Set<String> {
        val driveC = File(prefixDir, "drive_c")
        if (!driveC.isDirectory) return emptySet()
        return driveC.walkTopDown()
            .maxDepth(8)
            .filter { it.isFile && it.extension.equals("exe", ignoreCase = true) }
            .map { it.relativeTo(prefixDir).invariantSeparatorsPath }
            .toSet()
    }

    fun discover(
        prefixDir: File,
        appName: String,
        preInstallSnapshot: Set<String> = emptySet(),
    ): DiscoveryResult {
        val driveC = File(prefixDir, "drive_c")
        if (!driveC.isDirectory) {
            return DiscoveryResult(emptyList(), null, isAmbiguous = false)
        }

        val normalizedAppTokens = appName.lowercase()
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 2 }

        val candidates = driveC.walkTopDown()
            .maxDepth(8)
            .filter { it.isFile && it.extension.equals("exe", ignoreCase = true) }
            .mapNotNull { file ->
                val rel = file.relativeTo(prefixDir).invariantSeparatorsPath
                val lowerRel = rel.lowercase()
                if (lowerRel.startsWith("drive_c/windows/") && rel in preInstallSnapshot) {
                    return@mapNotNull null
                }
                val info = (PeInspector.inspect(file) as? InspectionResult.Supported)?.info ?: return@mapNotNull null
                val hasIcon = PeResourceExtractor.hasIconResource(file)
                val fileName = file.name
                val stem = fileName.substringBeforeLast('.').lowercase()
                val isHelperOrUninstall = IGNORED_FILE_PATTERNS.any { it.containsMatchIn(fileName) }

                var score = 0
                if (rel !in preInstallSnapshot) score += 50
                if (lowerRel.startsWith("drive_c/program files")) score += 25
                if (info.subsystem == Subsystem.GUI) score += 30
                if (hasIcon) score += 20
                if (normalizedAppTokens.any { stem.contains(it) }) score += 45
                if (isHelperOrUninstall) score -= 200

                DiscoveredExecutable(
                    relativePathInPrefix = rel,
                    fileName = fileName,
                    displayTitle = fileName.substringBeforeLast('.'),
                    arch = info.arch,
                    subsystem = info.subsystem,
                    sizeBytes = file.length(),
                    hasEmbeddedIcon = hasIcon,
                    score = score,
                )
            }
            .sortedByDescending { it.score }
            .toList()

        val primaryCandidates = candidates.filter { it.score > 0 }
        val suggested = primaryCandidates.firstOrNull() ?: candidates.firstOrNull { !isHelperName(it.fileName) }
        val isAmbiguous = primaryCandidates.size > 1 &&
            (primaryCandidates[0].score - primaryCandidates[1].score) < 25

        return DiscoveryResult(
            candidates = candidates,
            suggestedDefault = suggested,
            isAmbiguous = isAmbiguous,
        )
    }

    private fun isHelperName(fileName: String): Boolean =
        IGNORED_FILE_PATTERNS.any { it.containsMatchIn(fileName) }
}
