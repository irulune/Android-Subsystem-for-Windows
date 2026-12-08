package io.github.irulune.windroid.core.hardware

enum class GpuFamily(val label: String) {
    MALI("Arm Mali"),
    ADRENO("Qualcomm Adreno"),
    POWERVR("Imagination PowerVR"),
    XCLIPSE("Samsung Xclipse"),
    SOFTWARE("Software renderer"),
    OTHER("Other"),
    UNKNOWN("Unknown"),
}

enum class ThermalState(val label: String) {
    NORMAL("Normal"),
    LIGHT("Slightly warm"),
    MODERATE("Warm"),
    SEVERE("Hot, performance reduced"),
    CRITICAL("Critically hot"),
    UNKNOWN("Not reported"),
}

data class VulkanInfo(
    val deviceName: String,
    val vendorId: Int,
    val major: Int,
    val minor: Int,
    val patch: Int,
    val driverVersion: Long,
    val textureCompressionBc: Boolean,
    val geometryShader: Boolean,
    val extensions: Set<String>,
) {
    val version: String get() = "$major.$minor.$patch"

    fun atLeast(wantMajor: Int, wantMinor: Int): Boolean =
        major > wantMajor || (major == wantMajor && minor >= wantMinor)
}

data class OpenGlEsInfo(
    val vendor: String,
    val renderer: String,
    val versionString: String,
    val majorVersion: Int,
    val minorVersion: Int,
) {
    fun atLeast(wantMajor: Int, wantMinor: Int): Boolean =
        majorVersion > wantMajor || (majorVersion == wantMajor && minorVersion >= wantMinor)
}

data class HardwareProfile(
    val deviceName: String,
    val androidRelease: String,
    val sdkLevel: Int,
    val socName: String?,
    val isMediaTek: Boolean,
    val abis: List<String>,
    val has32BitSupport: Boolean,
    val cpuCores: Int,
    val maxCpuFrequencyMhz: Int?,
    val cpuFeatures: Set<String>,
    val totalRamBytes: Long,
    val availableRamBytes: Long,
    val freeStorageBytes: Long,
    val pageSizeBytes: Long,
    val thermal: ThermalState,
    val gpuName: String?,
    val gpuFamily: GpuFamily,
    val vulkan: VulkanInfo?,
    val openGlEs: OpenGlEsInfo? = null,
) {
    val isArm64: Boolean get() = "arm64-v8a" in abis
}

object GpuClassifier {
    fun classify(name: String?, vendorId: Int?): GpuFamily {
        val n = name.orEmpty().lowercase()
        return when {
            "swiftshader" in n || "llvmpipe" in n -> GpuFamily.SOFTWARE
            vendorId == 0x13B5 || "mali" in n || "immortalis" in n -> GpuFamily.MALI
            vendorId == 0x5143 || "adreno" in n -> GpuFamily.ADRENO
            vendorId == 0x1010 || "powervr" in n -> GpuFamily.POWERVR
            vendorId == 0x144D || "xclipse" in n -> GpuFamily.XCLIPSE
            n.isEmpty() && vendorId == null -> GpuFamily.UNKNOWN
            else -> GpuFamily.OTHER
        }
    }
}

/** Parses the "key=value" lines produced by the native Vulkan probe. */
object VulkanReportParser {
    fun parse(lines: List<String>): VulkanInfo? {
        val values = HashMap<String, String>()
        val extensions = HashSet<String>()
        for (line in lines) {
            val key = line.substringBefore('=')
            val value = line.substringAfter('=', "")
            if (key == "ext") extensions.add(value) else values[key] = value
        }
        val version = values["apiVersion"]?.split('.')?.mapNotNull { it.toIntOrNull() }
        if (version == null || version.size != 3) return null
        return VulkanInfo(
            deviceName = values["deviceName"].orEmpty(),
            vendorId = values["vendorId"]?.toIntOrNull() ?: 0,
            major = version[0],
            minor = version[1],
            patch = version[2],
            driverVersion = values["driverVersion"]?.toLongOrNull() ?: 0L,
            textureCompressionBc = values["textureCompressionBC"] == "1",
            geometryShader = values["geometryShader"] == "1",
            extensions = extensions,
        )
    }
}
