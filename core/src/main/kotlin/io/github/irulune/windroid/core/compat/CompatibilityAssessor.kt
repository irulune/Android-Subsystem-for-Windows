package io.github.irulune.windroid.core.compat

import io.github.irulune.windroid.core.executable.CpuArch
import io.github.irulune.windroid.core.executable.ExecutableInfo
import io.github.irulune.windroid.core.executable.FileFormat
import io.github.irulune.windroid.core.hardware.HardwareProfile
import io.github.irulune.windroid.core.hardware.ThermalState
import io.github.irulune.windroid.core.runtime.ComponentId

enum class Severity { INFO, WARNING, BLOCKER }

data class Finding(val severity: Severity, val message: String)

data class CompatibilityReport(
    val level: CompatibilityLevel,
    val findings: List<Finding>,
    val requiredComponents: List<ComponentId>,
    val status: CompatibilityStatus = CompatibilityStatus.NOT_TESTED,
)

/** Static expectations from the file and the device. This is a forecast, not a test result. */
object CompatibilityAssessor {
    private const val GIB = 1024L * 1024 * 1024

    fun assess(fileName: String, info: ExecutableInfo, hardware: HardwareProfile?): CompatibilityReport {
        val known = KnownApps.match(fileName)
        val findings = mutableListOf<Finding>()
        fun info(message: String) = findings.add(Finding(Severity.INFO, message))
        fun warn(message: String) = findings.add(Finding(Severity.WARNING, message))
        fun block(message: String) = findings.add(Finding(Severity.BLOCKER, message))

        if (known != null) info(known.note)

        when (info.arch) {
            CpuArch.X86_64 -> info("64-bit x86 program: Box64 would translate it to ARM.")
            CpuArch.X86 -> if (hardware != null && !hardware.has32BitSupport) {
                warn("32-bit x86 program on a device without 32-bit support: it depends on Wine's WoW64 mode.")
            } else {
                info("32-bit x86 program: needs Box86 or Wine's WoW64 mode.")
            }
            CpuArch.ARM64 -> info("Native ARM64 Windows build: no x86 translation, given an ARM64 Wine.")
            CpuArch.ARM32 -> block("32-bit ARM Windows programs are not a supported target.")
            CpuArch.UNKNOWN -> if (info.format == FileFormat.MSI) {
                info("Installer package: the installed program's architecture is only known afterwards.")
            } else {
                warn("Unrecognised processor architecture.")
            }
        }
        if (info.isDotNet) warn(".NET program: needs Wine Mono or a .NET runtime inside Wine.")

        if (hardware != null) {
            if (!hardware.isArm64) block("The planned runtime needs an ARM64 (arm64-v8a) device.")
            if (hardware.isMediaTek) {
                info(
                    "MediaTek SoC detected (${hardware.gpuFamily.label}): Turnip/Adreno extensions " +
                        "are not assumed; WineD3D or driver-supported Vulkan paths apply.",
                )
            }
            if (hardware.pageSizeBytes > 4096) {
                warn(
                    "This device uses ${hardware.pageSizeBytes / 1024} KB memory pages. Windows " +
                        "programs expect 4 KB and may crash.",
                )
            }
            // A phone sold as 8 GB reports a little over 7 GiB.
            if (known?.memoryHeavy == true && hardware.totalRamBytes < 7 * GIB) {
                warn("Memory-heavy app on a device with limited RAM.")
            }
            if (hardware.thermal == ThermalState.SEVERE || hardware.thermal == ThermalState.CRITICAL) {
                warn("The device is hot right now, so performance is reduced.")
            }
            val vulkan = hardware.vulkan
            when {
                vulkan == null -> info("No Vulkan driver found: Direct3D apps would rely on WineD3D.")
                !vulkan.textureCompressionBc -> info(
                    "The graphics driver lacks BC texture compression, which DXVK needs. " +
                        "Direct3D apps need WineD3D or a driver wrapper.",
                )
                !vulkan.atLeast(1, 3) -> info(
                    "Vulkan ${vulkan.version}: DXVK 2.0 and later need 1.3, so only DXVK 1.10 could work.",
                )
            }
            hardware.openGlEs?.let { gles ->
                info("OpenGL ES ${gles.majorVersion}.${gles.minorVersion} (${gles.renderer}) available for WineD3D fallback.")
            }
        }

        val emulator = when (info.arch) {
            CpuArch.X86_64, CpuArch.UNKNOWN -> ComponentId.BOX64
            CpuArch.X86 -> if (hardware?.has32BitSupport == true) ComponentId.BOX86 else ComponentId.BOX64
            CpuArch.ARM64, CpuArch.ARM32 -> null
        }

        return CompatibilityReport(
            level = if (findings.any { it.severity == Severity.BLOCKER }) {
                CompatibilityLevel.UNLIKELY
            } else {
                known?.level ?: CompatibilityLevel.UNTESTED
            },
            findings = findings,
            requiredComponents = listOfNotNull(ComponentId.WINE, emulator, ComponentId.DISPLAY_SERVER),
            status = known?.status ?: CompatibilityStatus.NOT_TESTED,
        )
    }
}
