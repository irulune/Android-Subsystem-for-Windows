package io.github.irulune.windroid.core

import io.github.irulune.windroid.core.hardware.GpuFamily
import io.github.irulune.windroid.core.hardware.HardwareProfile
import io.github.irulune.windroid.core.hardware.OpenGlEsInfo
import io.github.irulune.windroid.core.hardware.ThermalState
import io.github.irulune.windroid.core.hardware.VulkanReportParser
import io.github.irulune.windroid.core.memory.MemoryPressureLevel
import io.github.irulune.windroid.core.memory.ResourceProfile
import io.github.irulune.windroid.core.model.AppCategory
import io.github.irulune.windroid.core.model.GraphicsBackend
import io.github.irulune.windroid.core.model.PerformancePreset
import io.github.irulune.windroid.core.model.TargetFpsMode
import io.github.irulune.windroid.core.performance.FpsTracker
import io.github.irulune.windroid.core.performance.PerformanceAdvisor
import io.github.irulune.windroid.core.performance.PerformanceConfig
import io.github.irulune.windroid.core.performance.ResolvedGraphicsBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformanceEngineTest {
    private val maliVulkanNoBc = VulkanReportParser.parse(
        listOf(
            "deviceName=Mali-G57 MC2",
            "apiVersion=1.1.177",
            "vendorId=5045",
            "textureCompressionBC=0",
            "geometryShader=1",
        ),
    )!!

    private val maliGles = OpenGlEsInfo(
        vendor = "ARM",
        renderer = "Mali-G57 MC2",
        versionString = "OpenGL ES 3.2 v1.r32p1",
        majorVersion = 3,
        minorVersion = 2,
    )

    private val mediaTekPhone = HardwareProfile(
        deviceName = "MediaTek Helio G99",
        androidRelease = "14",
        sdkLevel = 34,
        socName = "MT8781",
        isMediaTek = true,
        abis = listOf("arm64-v8a"),
        has32BitSupport = false,
        cpuCores = 8,
        maxCpuFrequencyMhz = 2200,
        cpuFeatures = emptySet(),
        totalRamBytes = 6_000_000_000L,
        availableRamBytes = 2_000_000_000L,
        freeStorageBytes = 20_000_000_000L,
        pageSizeBytes = 4096L,
        thermal = ThermalState.NORMAL,
        gpuName = "Mali-G57 MC2",
        gpuFamily = GpuFamily.MALI,
        vulkan = maliVulkanNoBc,
        openGlEs = maliGles,
    )

    @Test fun fallsBackSafelyOnMediaTekWithoutBcCompression() {
        val (backend, reason) = PerformanceAdvisor.selectBackend(mediaTekPhone, GraphicsBackend.DXVK)
        assertEquals(ResolvedGraphicsBackend.WINED3D_GL, backend)
        assertTrue("MediaTek" in reason)
    }

    @Test fun generalAppsTarget30FpsAndCreativeTarget60Fps() {
        val generalPlan = PerformanceAdvisor.buildPlan(
            category = AppCategory.UTILITIES,
            hardware = mediaTekPhone,
            requestedBackend = GraphicsBackend.AUTO,
            preset = PerformancePreset.BALANCED,
            config = PerformanceConfig(),
        )
        assertEquals(30, generalPlan.targetFps)
        assertEquals(ResolvedGraphicsBackend.WINED3D_GL, generalPlan.graphicsBackend)

        val creativePlan = PerformanceAdvisor.buildPlan(
            category = AppCategory.CREATIVE,
            hardware = mediaTekPhone,
            requestedBackend = GraphicsBackend.AUTO,
            preset = PerformancePreset.BALANCED,
            config = PerformanceConfig(),
        )
        assertEquals(60, creativePlan.targetFps)
    }

    @Test fun thermalAndMemoryPressureReduceResolutionAndFps() {
        val hotPhone = mediaTekPhone.copy(thermal = ThermalState.SEVERE)
        val plan = PerformanceAdvisor.buildPlan(
            category = AppCategory.CREATIVE,
            hardware = hotPhone,
            requestedBackend = GraphicsBackend.AUTO,
            preset = PerformancePreset.BALANCED,
            config = PerformanceConfig(
                dynamicResolutionScaling = true,
                thermalReductionEnabled = true,
                targetFpsMode = TargetFpsMode.AUTO,
                resourceProfile = ResourceProfile.BALANCED,
            ),
            memoryPressure = MemoryPressureLevel.HIGH,
        )
        assertTrue(plan.thermalThrottled)
        assertEquals(30, plan.targetFps)
        assertTrue(plan.resolutionScale <= 0.75f)
    }

    @Test fun fpsTrackerNeverFabricatesWithoutFramesAndComputesCadence() {
        val tracker = FpsTracker(windowMillis = 1_000L)
        assertNull(tracker.currentFps())
        assertNull(tracker.recordFrame(0L))
        // 30 frames spaced 33.333ms apart -> ~30 FPS
        var lastFps: Float? = null
        for (i in 1..30) {
            lastFps = tracker.recordFrame(i * 33_333_333L)
        }
        assertTrue(lastFps != null && lastFps in 29.0f..31.0f)
    }
}
