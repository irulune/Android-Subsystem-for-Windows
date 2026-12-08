package io.github.irulune.windroid.core

import io.github.irulune.windroid.core.compat.CompatibilityAssessor
import io.github.irulune.windroid.core.compat.CompatibilityLevel
import io.github.irulune.windroid.core.compat.KnownApps
import io.github.irulune.windroid.core.executable.CpuArch
import io.github.irulune.windroid.core.executable.ExecutableInfo
import io.github.irulune.windroid.core.executable.FileFormat
import io.github.irulune.windroid.core.hardware.GpuClassifier
import io.github.irulune.windroid.core.hardware.GpuFamily
import io.github.irulune.windroid.core.hardware.HardwareProfile
import io.github.irulune.windroid.core.hardware.ThermalState
import io.github.irulune.windroid.core.hardware.VulkanReportParser
import io.github.irulune.windroid.core.runtime.ComponentId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompatibilityTest {
    private val x64 = ExecutableInfo(FileFormat.PE, CpuArch.X86_64)

    private val vulkan = VulkanReportParser.parse(
        listOf(
            "deviceName=Mali-G57 MC2",
            "apiVersion=1.1.177",
            "vendorId=5045",
            "textureCompressionBC=0",
            "geometryShader=1",
            "ext=VK_KHR_swapchain",
        ),
    )!!

    private val phone = HardwareProfile(
        deviceName = "Test phone",
        androidRelease = "14",
        sdkLevel = 34,
        socName = "MediaTek MT6789",
        isMediaTek = true,
        abis = listOf("arm64-v8a"),
        has32BitSupport = true,
        cpuCores = 8,
        maxCpuFrequencyMhz = 2200,
        cpuFeatures = emptySet(),
        totalRamBytes = 6_000_000_000,
        availableRamBytes = 2_000_000_000,
        freeStorageBytes = 20_000_000_000,
        pageSizeBytes = 4096,
        thermal = ThermalState.NORMAL,
        gpuName = vulkan.deviceName,
        gpuFamily = GpuFamily.MALI,
        vulkan = vulkan,
    )

    @Test fun parsesTheProbeReport() {
        assertEquals("1.1.177", vulkan.version)
        assertEquals(setOf("VK_KHR_swapchain"), vulkan.extensions)
        assertEquals(GpuFamily.MALI, GpuClassifier.classify(vulkan.deviceName, vulkan.vendorId))
    }

    @Test fun matchesKnownAppsWithoutConfusingObsidianAndObs() {
        assertEquals("Obsidian", KnownApps.match("Obsidian.1.9.exe")?.displayName)
        assertEquals("OBS Studio", KnownApps.match("OBS-Studio-31.exe")?.displayName)
        assertEquals("Visual Studio Code", KnownApps.match("VSCodeUserSetup-x64.exe")?.displayName)
        assertEquals("Visual Studio", KnownApps.match("vs_community.exe")?.displayName)
        assertEquals(null, KnownApps.match("mystery.exe"))
    }

    @Test fun describesA64BitAppOnAMaliPhone() {
        val report = CompatibilityAssessor.assess("mystery.exe", x64, phone)
        assertEquals(CompatibilityLevel.UNTESTED, report.level)
        assertEquals(
            listOf(ComponentId.WINE, ComponentId.BOX64, ComponentId.DISPLAY_SERVER),
            report.requiredComponents,
        )
        assertTrue(report.findings.any { "DXVK" in it.message })
    }

    @Test fun blocksDevicesThatAreNotArm64() {
        val report = CompatibilityAssessor.assess("npp.exe", x64, phone.copy(abis = listOf("armeabi-v7a")))
        assertEquals(CompatibilityLevel.UNLIKELY, report.level)
    }
}
