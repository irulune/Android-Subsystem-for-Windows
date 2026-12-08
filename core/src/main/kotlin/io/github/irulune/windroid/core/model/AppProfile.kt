package io.github.irulune.windroid.core.model

import io.github.irulune.windroid.core.executable.CpuArch
import io.github.irulune.windroid.core.executable.ExecutableInfo
import io.github.irulune.windroid.core.executable.Subsystem
import kotlinx.serialization.Serializable

@Serializable
enum class AppCategory(val label: String) {
    DEVELOPMENT("Development"),
    PRODUCTIVITY("Productivity"),
    CREATIVE("Creative"),
    UTILITIES("Utilities"),
    GAMES("Games"),
    OTHER("Other"),
}

/** Whether the imported file is the app itself or something that installs it. */
@Serializable
enum class ImportKind(val label: String) { PROGRAM("Program"), INSTALLER("Installer") }

/** Persistent installation state of a library entry (distinct from live process/window state). */
@Serializable
enum class InstallationState(val label: String) {
    PORTABLE("Portable"),
    NOT_INSTALLED("Not installed"),
    INSTALLING("Installing"),
    INSTALLED("Installed"),
    FAILED("Installation failed"),
}

@Serializable
enum class PrefixSharingMode(val label: String) {
    ISOLATED("Isolated per-app prefix"),
    SHARED_EXPLICIT("Shared prefix (explicit opt-in)"),
}

@Serializable
data class PrefixConfig(
    val prefixId: String,
    val sharingMode: PrefixSharingMode = PrefixSharingMode.ISOLATED,
    val sharedWithNote: String? = null,
    val customInstallSubdir: String = "",
)

@Serializable
data class DiscoveredExecutable(
    val relativePathInPrefix: String,
    val fileName: String,
    val displayTitle: String,
    val arch: CpuArch = CpuArch.UNKNOWN,
    val subsystem: Subsystem = Subsystem.GUI,
    val sizeBytes: Long = 0L,
    val hasEmbeddedIcon: Boolean = false,
    val score: Int = 0,
)

@Serializable
enum class WindowSizingMode(val label: String) {
    RESIZABLE("Resizable"),
    FIXED_SIZE("Fixed aspect/size"),
}

@Serializable
data class WindowPreference(
    val sizingMode: WindowSizingMode = WindowSizingMode.RESIZABLE,
    val preferredWidthPx: Int = 960,
    val preferredHeightPx: Int = 640,
    val minWidthPx: Int = 380,
    val minHeightPx: Int = 260,
) {
    val aspectRatio: Float
        get() = if (preferredHeightPx > 0) preferredWidthPx.toFloat() / preferredHeightPx else 1.5f
}

@Serializable
enum class GraphicsBackend(val label: String) {
    AUTO("Automatic"),
    DXVK("DXVK"),
    WINED3D("WineD3D"),
}

@Serializable
enum class PerformancePreset(val label: String) {
    BALANCED("Balanced"),
    PERFORMANCE("Performance"),
    COMPATIBILITY("Compatibility"),
}

@Serializable
enum class TargetFpsMode(val label: String, val fps: Int?) {
    AUTO("Auto (30/60)", null),
    GENERAL_30("30 FPS (General)", 30),
    CREATIVE_60("60 FPS (Creative)", 60),
    UNLIMITED("Uncapped", null),
}

@Serializable
data class LaunchSettings(
    val arguments: String = "",
    val workingDirectory: String = "",
    val environment: Map<String, String> = emptyMap(),
    val graphicsBackend: GraphicsBackend = GraphicsBackend.AUTO,
    val performancePreset: PerformancePreset = PerformancePreset.BALANCED,
    val targetFpsMode: TargetFpsMode = TargetFpsMode.AUTO,
    val dynamicResolution: Boolean = true,
)

/** A file copied into private storage. [relativePath] is relative to the library root. */
@Serializable
data class StoredExecutable(
    val fileName: String,
    val relativePath: String,
    val sizeBytes: Long,
    val sha256: String,
    val info: ExecutableInfo,
)

@Serializable
data class AppProfile(
    val id: String,
    val name: String,
    val category: AppCategory,
    val kind: ImportKind,
    val executable: StoredExecutable,
    val launch: LaunchSettings = LaunchSettings(),
    val createdAtMillis: Long,
    val lastLaunchedAtMillis: Long? = null,
    val installState: InstallationState = if (kind == ImportKind.PROGRAM) {
        InstallationState.PORTABLE
    } else {
        InstallationState.NOT_INSTALLED
    },
    val prefix: PrefixConfig? = null,
    val launchExecutableRelativePath: String? = null,
    val discoveredExecutables: List<DiscoveredExecutable> = emptyList(),
    val installLogRelativePath: String? = null,
    val extractedIconRelativePath: String? = null,
    val windowPreference: WindowPreference = WindowPreference(),
) {
    fun effectivePrefixId(): String = prefix?.prefixId?.takeIf { it.isNotBlank() } ?: id

    fun isReadyToLaunch(): Boolean = when (kind) {
        ImportKind.PROGRAM -> true
        ImportKind.INSTALLER -> installState == InstallationState.INSTALLED && !launchExecutableRelativePath.isNullOrBlank()
    }
}
