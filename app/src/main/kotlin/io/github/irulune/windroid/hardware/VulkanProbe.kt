package io.github.irulune.windroid.hardware

/** Thin JNI bridge to src/main/cpp/vulkan_probe.cpp. */
object VulkanProbe {
    private val loaded: Boolean = runCatching { System.loadLibrary("windroid_probe") }.isSuccess

    /** "key=value" lines describing the first Vulkan device, or null if there is none. */
    fun report(): List<String>? =
        if (loaded) runCatching { nativeProbe()?.toList() }.getOrNull() else null

    private external fun nativeProbe(): Array<String>?
}
