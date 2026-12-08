package io.github.irulune.windroid.core.model

import io.github.irulune.windroid.core.executable.ExecutableInfo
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
data class LaunchSettings(
    val arguments: String = "",
    val environment: Map<String, String> = emptyMap(),
    val graphicsBackend: GraphicsBackend = GraphicsBackend.AUTO,
    val performancePreset: PerformancePreset = PerformancePreset.BALANCED,
)

/** A file copied into WinDroid's private storage. [relativePath] is relative to the library root. */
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
)
