package io.github.irulune.windroid.core.performance

import io.github.irulune.windroid.core.hardware.GpuFamily
import io.github.irulune.windroid.core.hardware.HardwareProfile
import io.github.irulune.windroid.core.hardware.ThermalState
import io.github.irulune.windroid.core.memory.MemoryPressureLevel
import io.github.irulune.windroid.core.memory.ResourceProfile
import io.github.irulune.windroid.core.model.AppCategory
import io.github.irulune.windroid.core.model.GraphicsBackend
import io.github.irulune.windroid.core.model.PerformancePreset
import io.github.irulune.windroid.core.model.TargetFpsMode

enum class ResolvedGraphicsBackend(val label: String, val wineRenderer: String) {
    DXVK_2("DXVK 2.x (Vulkan 1.3+)", "vulkan"),
    DXVK_1_10("DXVK 1.10 (Vulkan 1.1/1.2)", "vulkan"),
    WINED3D_VULKAN("WineD3D over Vulkan", "vulkan"),
    WINED3D_GL("WineD3D over OpenGL ES / ANGLE", "gl"),
    SOFTWARE_FALLBACK("Software fallback (llvmpipe/GDI)", "gdi"),
}

data class PerformanceConfig(
    val dynamicResolutionScaling: Boolean = true,
    val framePacingEnabled: Boolean = true,
    val thermalReductionEnabled: Boolean = true,
    val targetFpsMode: TargetFpsMode = TargetFpsMode.AUTO,
    val resourceProfile: ResourceProfile = ResourceProfile.BALANCED,
)

data class PerformancePlan(
    val targetFps: Int?,
    val resolutionScale: Float,
    val graphicsBackend: ResolvedGraphicsBackend,
    val framePacingIntervalMs: Long,
    val box64DynarecFastNan: Boolean,
    val box64StrongMem: Int,
    val thermalThrottled: Boolean,
    val reasons: List<String>,
)

/**
 * Selects rendering backends, dynamic resolution scale, and FPS pacing from actual
 * hardware, thermal, and memory signals. Never assumes Adreno/Turnip on MediaTek devices.
 */
object PerformanceAdvisor {
    fun selectBackend(
        hardware: HardwareProfile?,
        requested: GraphicsBackend,
    ): Pair<ResolvedGraphicsBackend, String> {
        val vulkan = hardware?.vulkan
        val gles = hardware?.openGlEs
        val isSoftwareOnly = hardware?.gpuFamily == GpuFamily.SOFTWARE

        if (isSoftwareOnly) {
            return ResolvedGraphicsBackend.SOFTWARE_FALLBACK to
                "Software GPU reported (${hardware.gpuName ?: "unknown"}); avoiding hardware DXVK."
        }

        val canUseDxvk2 = vulkan != null && vulkan.textureCompressionBc && vulkan.atLeast(1, 3)
        val canUseDxvk110 = vulkan != null && vulkan.textureCompressionBc && vulkan.atLeast(1, 1)

        return when (requested) {
            GraphicsBackend.WINED3D -> {
                if (gles != null && gles.atLeast(3, 0)) {
                    ResolvedGraphicsBackend.WINED3D_GL to
                        "User selected WineD3D using OpenGL ES ${gles.majorVersion}.${gles.minorVersion}."
                } else if (vulkan != null) {
                    ResolvedGraphicsBackend.WINED3D_VULKAN to
                        "User selected WineD3D using Vulkan ${vulkan.version}."
                } else {
                    ResolvedGraphicsBackend.WINED3D_GL to "User selected WineD3D over OpenGL fallback."
                }
            }

            GraphicsBackend.DXVK -> when {
                canUseDxvk2 -> ResolvedGraphicsBackend.DXVK_2 to
                    "Vulkan ${vulkan.version} with BC compression supports DXVK 2.x."
                canUseDxvk110 -> ResolvedGraphicsBackend.DXVK_1_10 to
                    "Vulkan ${vulkan.version} with BC compression supports DXVK 1.10."
                else -> {
                    val reason = if (vulkan == null) {
                        "DXVK requested but no Vulkan device detected; falling back safely to WineD3D."
                    } else {
                        "DXVK requested but ${vulkan.deviceName} lacks BC texture compression or Vulkan 1.1+; " +
                            "falling back safely to WineD3D (common on MediaTek Mali drivers)."
                    }
                    ResolvedGraphicsBackend.WINED3D_GL to reason
                }
            }

            GraphicsBackend.AUTO -> when {
                // On MediaTek/Mali without Turnip/BC compression, never force DXVK.
                canUseDxvk2 && hardware.isMediaTek == false -> ResolvedGraphicsBackend.DXVK_2 to
                    "Auto-selected DXVK 2.x on Vulkan ${vulkan.version} with BC compression."
                canUseDxvk110 -> ResolvedGraphicsBackend.DXVK_1_10 to
                    "Auto-selected DXVK 1.10 on Vulkan ${vulkan.version} with BC compression."
                gles != null && gles.atLeast(3, 0) -> ResolvedGraphicsBackend.WINED3D_GL to
                    "Auto-selected WineD3D over OpenGL ES ${gles.majorVersion}.${gles.minorVersion} " +
                    "(${hardware.gpuFamily.label})."
                vulkan != null -> ResolvedGraphicsBackend.WINED3D_VULKAN to
                    "Auto-selected WineD3D over Vulkan ${vulkan.version}."
                else -> ResolvedGraphicsBackend.WINED3D_GL to
                    "Auto-selected WineD3D fallback (no Vulkan report available)."
            }
        }
    }

    fun buildPlan(
        category: AppCategory,
        hardware: HardwareProfile?,
        requestedBackend: GraphicsBackend,
        preset: PerformancePreset,
        config: PerformanceConfig,
        memoryPressure: MemoryPressureLevel = MemoryPressureLevel.NORMAL,
    ): PerformancePlan {
        val reasons = mutableListOf<String>()
        val (backend, backendReason) = selectBackend(hardware, requestedBackend)
        reasons.add(backendReason)

        val baseTargetFps: Int? = when (config.targetFpsMode) {
            TargetFpsMode.GENERAL_30 -> 30
            TargetFpsMode.CREATIVE_60 -> 60
            TargetFpsMode.UNLIMITED -> null
            TargetFpsMode.AUTO -> if (category == AppCategory.CREATIVE) 60 else 30
        }

        val thermal = hardware?.thermal ?: ThermalState.UNKNOWN
        val thermalThrottled = config.thermalReductionEnabled &&
            (thermal == ThermalState.MODERATE || thermal == ThermalState.SEVERE || thermal == ThermalState.CRITICAL)

        val targetFps = when {
            baseTargetFps == null -> null
            config.resourceProfile == ResourceProfile.BATTERY_SAVER -> minOf(baseTargetFps, 30)
            thermal == ThermalState.CRITICAL -> minOf(baseTargetFps, 24)
            thermal == ThermalState.SEVERE -> minOf(baseTargetFps, 30)
            else -> baseTargetFps
        }
        if (targetFps != baseTargetFps && targetFps != null) {
            reasons.add("Target FPS reduced to $targetFps due to ${thermal.label} / ${config.resourceProfile.label}.")
        } else if (targetFps != null) {
            reasons.add("Target FPS goal set to $targetFps FPS (${category.label}).")
        }

        var scale = 1.0f
        if (config.dynamicResolutionScaling) {
            if (preset == PerformancePreset.PERFORMANCE) scale = minOf(scale, 0.90f)
            if (config.resourceProfile == ResourceProfile.BATTERY_SAVER) scale = minOf(scale, 0.80f)
            if (thermalThrottled) {
                scale = when (thermal) {
                    ThermalState.MODERATE -> minOf(scale, 0.85f)
                    ThermalState.SEVERE -> minOf(scale, 0.75f)
                    ThermalState.CRITICAL -> minOf(scale, 0.67f)
                    ThermalState.NORMAL, ThermalState.LIGHT, ThermalState.UNKNOWN -> scale
                }
                reasons.add("Dynamic resolution scaled to ${(scale * 100).toInt()}% for thermal protection.")
            }
            if (memoryPressure >= MemoryPressureLevel.HIGH) {
                scale = minOf(scale, 0.75f)
                reasons.add("Resolution scaled to ${(scale * 100).toInt()}% to reduce surface memory under RAM pressure.")
            }
        }

        val framePacingMs = if (config.framePacingEnabled && targetFps != null && targetFps > 0) {
            (1000L / targetFps).coerceAtLeast(8L)
        } else {
            0L
        }

        val strongMem = when (preset) {
            PerformancePreset.COMPATIBILITY -> 1
            PerformancePreset.BALANCED -> 1
            PerformancePreset.PERFORMANCE -> 0
        }

        return PerformancePlan(
            targetFps = targetFps,
            resolutionScale = scale,
            graphicsBackend = backend,
            framePacingIntervalMs = framePacingMs,
            box64DynarecFastNan = preset == PerformancePreset.PERFORMANCE && !thermalThrottled,
            box64StrongMem = strongMem,
            thermalThrottled = thermalThrottled,
            reasons = reasons,
        )
    }
}

/** Measures real frame cadence from actual render/present timestamps. Never fabricates FPS. */
class FpsTracker(private val windowMillis: Long = 1_000L) {
    private val frameTimestampsNanos = ArrayDeque<Long>()

    @Synchronized
    fun recordFrame(timestampNanos: Long): Float? {
        frameTimestampsNanos.addLast(timestampNanos)
        val cutoff = timestampNanos - windowMillis * 1_000_000L
        while (frameTimestampsNanos.size > 2 && frameTimestampsNanos.first() < cutoff) {
            frameTimestampsNanos.removeFirst()
        }
        return currentFps()
    }

    @Synchronized
    fun currentFps(): Float? {
        if (frameTimestampsNanos.size < 2) return null
        val spanNanos = frameTimestampsNanos.last() - frameTimestampsNanos.first()
        if (spanNanos <= 0L) return null
        return ((frameTimestampsNanos.size - 1) * 1_000_000_000.0 / spanNanos).toFloat()
    }

    @Synchronized
    fun reset() {
        frameTimestampsNanos.clear()
    }
}
