package io.github.irulune.windroid.core.deps.resolve

import io.github.irulune.windroid.core.hardware.GpuFamily
import io.github.irulune.windroid.core.hardware.HardwareProfile

/** Turns what the app measured into the plain facts the resolver reasons about. */
fun HardwareProfile.toDeviceFacts(appTargetSdk: Int?): DeviceFacts = DeviceFacts(
    androidSdk = sdkLevel,
    appTargetSdk = appTargetSdk,
    abis = abis,
    pageSizeBytes = pageSizeBytes,
    totalRamBytes = totalRamBytes,
    freeStorageBytes = freeStorageBytes,
    gpu = when (gpuFamily) {
        GpuFamily.ADRENO -> GpuKind.ADRENO
        GpuFamily.MALI -> GpuKind.MALI
        GpuFamily.POWERVR -> GpuKind.POWERVR
        GpuFamily.XCLIPSE -> GpuKind.XCLIPSE
        GpuFamily.SOFTWARE -> GpuKind.SOFTWARE
        GpuFamily.UNKNOWN -> GpuKind.UNKNOWN
        else -> GpuKind.OTHER
    },
    gpuName = gpuName ?: vulkan?.deviceName,
    vulkanVersion = vulkan?.version,
    vulkanBcTextures = vulkan?.textureCompressionBc,
    glEsVersion = openGlEs?.let { "${it.majorVersion}.${it.minorVersion}" },
    isMediaTek = isMediaTek,
)
