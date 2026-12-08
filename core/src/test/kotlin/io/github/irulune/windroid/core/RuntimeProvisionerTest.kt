package io.github.irulune.windroid.core

import io.github.irulune.windroid.core.hardware.GpuFamily
import io.github.irulune.windroid.core.hardware.HardwareProfile
import io.github.irulune.windroid.core.hardware.ThermalState
import io.github.irulune.windroid.core.hardware.VulkanInfo
import io.github.irulune.windroid.core.runtime.ComponentId
import io.github.irulune.windroid.core.runtime.ComponentState
import io.github.irulune.windroid.core.runtime.PackageInstallResult
import io.github.irulune.windroid.core.runtime.RuntimeDirectoryLayout
import io.github.irulune.windroid.core.runtime.RuntimeProvisioner
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RuntimeProvisionerTest {
    @get:Rule val folder = TemporaryFolder()

    private fun fakeArm64Elf(): ByteArray {
        val b = ByteArray(24)
        b[0] = 0x7F.toByte()
        b[1] = 'E'.code.toByte()
        b[2] = 'L'.code.toByte()
        b[3] = 'F'.code.toByte()
        b[18] = (183 and 0xff).toByte()
        b[19] = (183 ushr 8).toByte()
        return b
    }

    private fun fakeZip(entries: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            entries.forEach { (name, content) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(content)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    @Test fun provisioningPlanDisablesDxvkAndBox86On64BitOnlyMediaTekMaliWithoutBcCompression() {
        val layout = RuntimeDirectoryLayout(folder.newFolder())
        val provisioner = RuntimeProvisioner(layout)
        val mediaTek = HardwareProfile(
            socName = "MT6833",
            abis = listOf("arm64-v8a"),
            gpuFamily = GpuFamily.MALI,
            gpuName = "Mali-G57 MC2",
            totalRamBytes = 6L * 1024 * 1024 * 1024,
            availableRamBytes = 3L * 1024 * 1024 * 1024,
            cpuCores = 8,
            vulkan = VulkanInfo("1.1.0", "Mali-G57 MC2", textureCompressionBc = false),
            thermal = ThermalState.LIGHT,
        )

        val plan = provisioner.buildProvisioningPlan(mediaTek).associateBy { it.component }
        assertTrue(plan.getValue(ComponentId.WINE).recommended)
        assertTrue(plan.getValue(ComponentId.BOX64).recommended)
        assertFalse(plan.getValue(ComponentId.BOX86).recommended)
        assertFalse(plan.getValue(ComponentId.DXVK).recommended)
        assertTrue(plan.getValue(ComponentId.GRAPHICS_DRIVER).note.contains("Mali", ignoreCase = true))
    }

    @Test fun validatesChecksumElfArchitectureZipSlipAndInstallsReadyComponent() {
        val layout = RuntimeDirectoryLayout(folder.newFolder())
        val provisioner = RuntimeProvisioner(layout)

        val zipSlipBytes = fakeZip(mapOf("../../evil.sh" to "#!/bin/sh\n".toByteArray()))
        val slipResult = provisioner.installZipPackage(ComponentId.BOX64, "0.3.2", archiveStream = ByteArrayInputStream(zipSlipBytes))
        assertTrue(slipResult is PackageInstallResult.Rejected)

        val badElf = ByteArray(24).apply {
            this[0] = 0x7F; this[1] = 'E'.code.toByte(); this[2] = 'L'.code.toByte(); this[3] = 'F'.code.toByte()
            this[18] = 62
        }
        val wrongArchZip = fakeZip(mapOf("bin/box64" to badElf))
        val wrongResult = provisioner.installZipPackage(ComponentId.BOX64, "0.3.2", archiveStream = ByteArrayInputStream(wrongArchZip))
        assertTrue(wrongResult is PackageInstallResult.Rejected)

        val validZip = fakeZip(mapOf("bin/box64" to fakeArm64Elf()))
        val expectedHash = MessageDigest.getInstance("SHA-256").digest(validZip).joinToString("") { "%02x".format(it) }
        val okResult = provisioner.installZipPackage(
            ComponentId.BOX64,
            "0.3.2-arm64",
            expectedSha256 = expectedHash,
            archiveStream = ByteArrayInputStream(validZip),
        )
        assertTrue(okResult is PackageInstallResult.Installed)
        val status = layout.inspectComponents().first { it.component == ComponentId.BOX64 }
        assertEquals(ComponentState.Ready("0.3.2-arm64"), status.state)
    }
}
