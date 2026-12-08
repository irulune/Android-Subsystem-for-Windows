package io.github.irulune.windroid.core.runtime

import io.github.irulune.windroid.core.executable.CpuArch
import io.github.irulune.windroid.core.hardware.GpuFamily
import io.github.irulune.windroid.core.hardware.HardwareProfile
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

data class RuntimeComponentPlanItem(
    val component: ComponentId,
    val packageId: String,
    val recommended: Boolean,
    val targetRelativePath: String,
    val note: String,
    val currentState: ComponentState,
)

sealed interface PackageInstallResult {
    data class Installed(
        val component: ComponentId,
        val version: String,
        val sha256: String,
        val targetPath: File,
    ) : PackageInstallResult

    data class Rejected(val reason: String) : PackageInstallResult
}

/**
 * Reproducible provisioning planner & verified package installer for ARM64 Android runtime layers.
 * Never bundles fake binaries and never assumes Qualcomm Adreno/Turnip drivers on MediaTek GPUs.
 */
class RuntimeProvisioner(
    private val layout: RuntimeDirectoryLayout,
) {
    fun buildProvisioningPlan(hardware: HardwareProfile?): List<RuntimeComponentPlanItem> {
        val current = layout.inspectComponents().associateBy { it.component }
        val vulkan = hardware?.vulkan
        val dxvkSupported = vulkan != null && vulkan.textureCompressionBc && vulkan.atLeast(1, 1) &&
            hardware.gpuFamily != GpuFamily.SOFTWARE
        val needBox86 = hardware?.has32BitSupport == true

        return listOf(
            RuntimeComponentPlanItem(
                component = ComponentId.WINE,
                packageId = "asw-wine-wow64-arm64",
                recommended = true,
                targetRelativePath = "wine/bin/wine64",
                note = "ARM64 Wine WoW64 userland supporting 64-bit PE and 32-bit WoW64 without 32-bit Android Zygote.",
                currentState = current[ComponentId.WINE]?.state ?: ComponentState.NotIntegrated,
            ),
            RuntimeComponentPlanItem(
                component = ComponentId.BOX64,
                packageId = "asw-box64-armv8a",
                recommended = true,
                targetRelativePath = "box64/bin/box64",
                note = "x86-64 -> ARMv8.0-A Dynarec translator (primary translator on ARM64 MediaTek devices).",
                currentState = current[ComponentId.BOX64]?.state ?: ComponentState.NotIntegrated,
            ),
            RuntimeComponentPlanItem(
                component = ComponentId.BOX86,
                packageId = "asw-box86-armhf",
                recommended = needBox86,
                targetRelativePath = "box86/bin/box86",
                note = if (needBox86) {
                    "Optional 32-bit ARM host translator; WoW64 + Box64 remains preferred."
                } else {
                    "Not recommended on this 64-bit-only device (no 32-bit ABI support); use Wine WoW64 + Box64."
                },
                currentState = current[ComponentId.BOX86]?.state ?: ComponentState.NotIntegrated,
            ),
            RuntimeComponentPlanItem(
                component = ComponentId.GRAPHICS_DRIVER,
                packageId = if (hardware?.isMediaTek == true) "asw-mesa-angle-gl" else "asw-mesa-wrapper",
                recommended = true,
                targetRelativePath = "mesa/libGL.so",
                note = if (hardware?.isMediaTek == true) {
                    "OpenGL ES / ANGLE / WineD3D GL wrapper for MediaTek Mali GPUs (avoids Qualcomm Turnip assumptions)."
                } else {
                    "Mesa OpenGL wrapper supporting WineD3D GL rendering."
                },
                currentState = current[ComponentId.GRAPHICS_DRIVER]?.state ?: ComponentState.NotIntegrated,
            ),
            RuntimeComponentPlanItem(
                component = ComponentId.DXVK,
                packageId = "asw-dxvk-arm64ec",
                recommended = dxvkSupported,
                targetRelativePath = "dxvk/d3d11.dll",
                note = if (dxvkSupported) {
                    "Vulkan ${vulkan?.version} reports BC texture compression; DXVK compatible."
                } else {
                    "Disabled by default: device lacks Vulkan BC texture compression or Vulkan 1.1+ (expected on Mali); WineD3D GL/Vulkan is safer."
                },
                currentState = current[ComponentId.DXVK]?.state ?: ComponentState.NotIntegrated,
            ),
            RuntimeComponentPlanItem(
                component = ComponentId.DISPLAY_SERVER,
                packageId = "asw-x11-surface-bridge",
                recommended = true,
                targetRelativePath = "display/bin/windroid-x11",
                note = "Embedded X11 display bridge exporting per-window buffers to Android Surfaces.",
                currentState = current[ComponentId.DISPLAY_SERVER]?.state ?: ComponentState.NotIntegrated,
            ),
        )
    }

    /**
     * Installs a user-supplied runtime package `.zip` archive into [layout] for [component].
     * Enforces SHA-256 verification (when [expectedSha256] is provided), Zip-Slip traversal protection,
     * binary/library marker presence, and ARM64 ELF validation where applicable.
     */
    fun installZipPackage(
        component: ComponentId,
        version: String,
        expectedSha256: String? = null,
        archiveStream: InputStream,
    ): PackageInstallResult {
        layout.ensureBaseDirectories()
        val rawBytes = runCatching { archiveStream.readBytes() }.getOrElse {
            return PackageInstallResult.Rejected("Could not read runtime archive: ${it.message}")
        }
        if (rawBytes.isEmpty()) {
            return PackageInstallResult.Rejected("Runtime archive is empty.")
        }

        val sha256 = MessageDigest.getInstance("SHA-256")
            .digest(rawBytes)
            .joinToString("") { "%02x".format(it) }

        if (!expectedSha256.isNullOrBlank() && !sha256.equals(expectedSha256.trim(), ignoreCase = true)) {
            return PackageInstallResult.Rejected(
                "Checksum mismatch for ${component.displayName}: expected ${expectedSha256.take(12)}, got ${sha256.take(12)}.",
            )
        }

        val targetDir = componentRoot(component)
        val stageDir = File(layout.tmpDir, "pkg-${component.name.lowercase()}-${System.nanoTime()}")
        stageDir.mkdirs()

        try {
            var extractedEntries = 0
            ZipInputStream(rawBytes.inputStream()).use { zis ->
                val canonicalStage = stageDir.canonicalFile
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val cleanName = entry.name.trimStart('/', '\\')
                    if (cleanName.isEmpty()) {
                        zis.closeEntry()
                        continue
                    }
                    val dest = File(canonicalStage, cleanName).canonicalFile
                    if (!dest.path.startsWith(canonicalStage.path + File.separator)) {
                        return PackageInstallResult.Rejected("Blocked unsafe archive entry path: ${entry.name}")
                    }
                    if (entry.isDirectory) {
                        dest.mkdirs()
                    } else {
                        dest.parentFile?.mkdirs()
                        dest.outputStream().use { out -> zis.copyTo(out) }
                        if (cleanName.contains("/bin/") || cleanName.startsWith("bin/")) {
                            validateNativeBinary(dest, component)?.let { err ->
                                return PackageInstallResult.Rejected(err)
                            }
                            dest.setExecutable(true)
                        }
                        extractedEntries++
                    }
                    zis.closeEntry()
                }
            }

            if (extractedEntries == 0) {
                return PackageInstallResult.Rejected("Zip archive contained no extractable files.")
            }

            val cleanVersion = version.trim().ifEmpty { "Custom" }
            File(stageDir, "VERSION").writeText(cleanVersion)

            if (targetDir.exists()) targetDir.deleteRecursively()
            targetDir.parentFile?.mkdirs()
            if (!stageDir.renameTo(targetDir)) {
                stageDir.copyRecursively(targetDir, overwrite = true)
                stageDir.deleteRecursively()
            }

            targetDir.walkTopDown().filter { it.isFile && (it.parentFile?.name == "bin") }.forEach {
                it.setExecutable(true)
            }

            val finalStatus = layout.inspectComponents().firstOrNull { it.component == component }?.state
            if (finalStatus !is ComponentState.Ready) {
                val reason = (finalStatus as? ComponentState.Broken)?.reason
                    ?: "Package extracted, but required marker/binary for ${component.displayName} was missing."
                targetDir.deleteRecursively()
                return PackageInstallResult.Rejected(reason)
            }

            return PackageInstallResult.Installed(
                component = component,
                version = cleanVersion,
                sha256 = sha256,
                targetPath = targetDir,
            )
        } finally {
            if (stageDir.exists()) stageDir.deleteRecursively()
        }
    }

    fun removeComponent(component: ComponentId): Boolean {
        val dir = componentRoot(component)
        return if (dir.exists()) dir.deleteRecursively() else true
    }

    private fun componentRoot(component: ComponentId): File = when (component) {
        ComponentId.WINE -> layout.wineDir
        ComponentId.BOX64 -> File(layout.rootDir, "box64")
        ComponentId.BOX86 -> File(layout.rootDir, "box86")
        ComponentId.DXVK -> layout.dxvkDir
        ComponentId.GRAPHICS_DRIVER -> layout.mesaDir
        ComponentId.DISPLAY_SERVER -> File(layout.rootDir, "display")
    }

    private fun validateNativeBinary(file: File, component: ComponentId): String? {
        if (file.length() < 4) return "${file.name} is too small to be a valid binary or launcher script."
        val header = file.inputStream().use { inp ->
            val buf = ByteArray(20)
            val n = inp.read(buf)
            if (n <= 0) ByteArray(0) else buf.copyOf(n)
        }
        val isElf = header.size >= 4 &&
            header[0] == 0x7F.toByte() &&
            header[1] == 'E'.code.toByte() &&
            header[2] == 'L'.code.toByte() &&
            header[3] == 'F'.code.toByte()
        val isShebang = header.size >= 2 && header[0] == '#'.code.toByte() && header[1] == '!'.code.toByte()
        if (!isElf && !isShebang) {
            return "${file.name} is neither an ARM ELF binary nor an executable wrapper script."
        }
        if (isElf && header.size >= 20 && component != ComponentId.BOX86) {
            val machine = (header[18].toInt() and 0xff) or ((header[19].toInt() and 0xff) shl 8)
            val expectedArm64 = 183
            if (machine != expectedArm64) {
                return "${file.name} ELF machine=$machine is not ARM64 (EM_AARCH64=183) required for ${CpuArch.ARM64.label}."
            }
        }
        return null
    }
}
