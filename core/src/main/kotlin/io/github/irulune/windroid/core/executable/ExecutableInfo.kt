package io.github.irulune.windroid.core.executable

import kotlinx.serialization.Serializable

@Serializable
enum class CpuArch(val label: String) {
    X86("x86 32-bit"),
    X86_64("x86-64"),
    ARM32("ARM 32-bit"),
    ARM64("ARM64"),
    UNKNOWN("Unknown"),
}

@Serializable
enum class FileFormat(val label: String) { PE("Windows executable"), MSI("Windows Installer package") }

@Serializable
enum class Subsystem(val label: String) { GUI("Windowed"), CONSOLE("Console"), OTHER("Other") }

@Serializable
enum class InstallerToolkit(val label: String) {
    NSIS("NSIS"),
    INNO_SETUP("Inno Setup"),
    INSTALLSHIELD("InstallShield"),
}

@Serializable
data class ExecutableInfo(
    val format: FileFormat,
    val arch: CpuArch,
    val subsystem: Subsystem = Subsystem.OTHER,
    val isDotNet: Boolean = false,
    val installerToolkit: InstallerToolkit? = null,
)
