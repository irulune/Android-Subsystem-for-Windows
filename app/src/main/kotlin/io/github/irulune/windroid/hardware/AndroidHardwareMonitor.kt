package io.github.irulune.windroid.hardware

import android.app.ActivityManager
import android.content.Context
import android.opengl.GLES20
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import io.github.irulune.windroid.core.hardware.GpuClassifier
import io.github.irulune.windroid.core.hardware.HardwareProfile
import io.github.irulune.windroid.core.hardware.OpenGlEsInfo
import io.github.irulune.windroid.core.hardware.ThermalState
import io.github.irulune.windroid.core.hardware.VulkanInfo
import io.github.irulune.windroid.core.hardware.VulkanReportParser
import io.github.irulune.windroid.core.memory.AdaptiveRamManager
import io.github.irulune.windroid.core.memory.MemorySnapshot
import java.io.File
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLContext
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.egl.EGLSurface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class HardwareSnapshot(
    val profile: HardwareProfile? = null,
    val memory: MemorySnapshot? = null,
    val cpuTempCelsius: Float? = null,
    val processCpuPercent: Float? = null,
    val lastUpdatedMillis: Long = 0L,
)

/**
 * Queries real device capabilities, RAM pressure, OpenGL ES, Vulkan, CPU frequency,
 * and Android thermal status without fabricating metrics.
 */
class AndroidHardwareMonitor(
    private val context: Context,
    private val ramManager: AdaptiveRamManager,
    private val runtimePidProvider: () -> Long? = { null },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableSnapshot = MutableStateFlow(HardwareSnapshot())
    val snapshot: StateFlow<HardwareSnapshot> = mutableSnapshot.asStateFlow()

    @Volatile private var cachedVulkan: VulkanInfo? = null
    @Volatile private var vulkanProbed = false
    @Volatile private var cachedOpenGlEs: OpenGlEsInfo? = null
    @Volatile private var glesProbed = false
    @Volatile private var cachedCpuFeatures: Set<String>? = null
    @Volatile private var cachedMaxCpuMhz: Int? = null
    @Volatile private var cpuFreqProbed = false
    @Volatile private var isForeground = true

    private var pollingJob: Job? = null
    private var thermalListenerRegistered = false
    private var lastCpuTimeMs: Long = -1L
    private var lastWallTimeMs: Long = -1L

    fun startMonitoring() {
        registerThermalListener()
        if (pollingJob?.isActive == true) return
        pollingJob = scope.launch {
            while (isActive) {
                refreshNow()
                val interval = ramManager.state.value.decision.monitoringIntervalMs.coerceAtLeast(1_500L)
                delay(interval)
            }
        }
    }

    fun setForeground(foreground: Boolean) {
        isForeground = foreground
        if (foreground) {
            scope.launch { refreshNow() }
        }
    }

    fun refreshAsync() {
        scope.launch { refreshNow() }
    }

    fun trimCaches() {
        // Release cached non-essential string sets so memory pressure frees heap objects.
        cachedCpuFeatures = null
    }

    @Synchronized
    fun refreshNow(): HardwareSnapshot {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)

        val debugMem = Debug.MemoryInfo()
        Debug.getMemoryInfo(debugMem)
        val appPssBytes = debugMem.totalPss.toLong().coerceAtLeast(0L) * 1024L

        val pageSize = runCatching { Os.sysconf(OsConstants._SC_PAGESIZE) }.getOrDefault(4096L)
        val runtimeRss = runtimePidProvider()?.let { readProcessRssBytes(it, pageSize) }

        val memorySnapshot = MemorySnapshot(
            totalSystemRamBytes = memInfo.totalMem.coerceAtLeast(1L),
            availableSystemRamBytes = memInfo.availMem.coerceAtLeast(0L),
            lowMemoryThresholdBytes = memInfo.threshold.coerceAtLeast(0L),
            systemLowMemory = memInfo.lowMemory,
            appPssBytes = appPssBytes,
            runtimeRssBytes = runtimeRss,
            trimLevel = ramManager.state.value.snapshot?.trimLevel ?: 0,
            isAppForeground = isForeground,
            timestampMillis = System.currentTimeMillis(),
        )
        ramManager.updateSnapshot(memorySnapshot)

        val vulkan = probeVulkanOnce()
        val gles = probeOpenGlEsOnce()
        val socName = detectSocName()
        val isMediaTek = isMediaTekHardware(socName)
        val gpuName = vulkan?.deviceName?.takeIf { it.isNotBlank() } ?: gles?.renderer
        val gpuFamily = GpuClassifier.classify(gpuName, vulkan?.vendorId)
        val (thermalState, tempC) = detectThermal()

        val profile = HardwareProfile(
            deviceName = listOf(Build.MANUFACTURER, Build.MODEL)
                .filter { it.isNotBlank() }
                .joinToString(" ")
                .ifBlank { Build.DEVICE },
            androidRelease = Build.VERSION.RELEASE ?: "Unknown",
            sdkLevel = Build.VERSION.SDK_INT,
            socName = socName,
            isMediaTek = isMediaTek,
            abis = Build.SUPPORTED_ABIS.toList(),
            has32BitSupport = Build.SUPPORTED_32_BIT_ABIS.isNotEmpty(),
            cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1),
            maxCpuFrequencyMhz = probeMaxCpuMhzOnce(),
            cpuFeatures = probeCpuFeaturesOnce(),
            totalRamBytes = memorySnapshot.totalSystemRamBytes,
            availableRamBytes = memorySnapshot.availableSystemRamBytes,
            freeStorageBytes = context.filesDir.usableSpace,
            pageSizeBytes = pageSize,
            thermal = thermalState,
            gpuName = gpuName,
            gpuFamily = gpuFamily,
            vulkan = vulkan,
            openGlEs = gles,
        )

        val cpuPct = sampleProcessCpuPercent(profile.cpuCores)
        val snap = HardwareSnapshot(
            profile = profile,
            memory = memorySnapshot,
            cpuTempCelsius = tempC,
            processCpuPercent = cpuPct,
            lastUpdatedMillis = memorySnapshot.timestampMillis,
        )
        mutableSnapshot.value = snap
        return snap
    }

    private fun probeVulkanOnce(): VulkanInfo? {
        if (!vulkanProbed) {
            cachedVulkan = VulkanProbe.report()?.let { VulkanReportParser.parse(it) }
            vulkanProbed = true
        }
        return cachedVulkan
    }

    private fun probeOpenGlEsOnce(): OpenGlEsInfo? {
        if (glesProbed) return cachedOpenGlEs
        glesProbed = true
        cachedOpenGlEs = runCatching { queryEglOpenGlEs() }.getOrNull()
        return cachedOpenGlEs
    }

    private fun queryEglOpenGlEs(): OpenGlEsInfo? {
        val egl = EGLContext.getEGL() as? EGL10 ?: return null
        val display: EGLDisplay = egl.eglGetDisplay(EGL10.EGL_DEFAULT_DISPLAY)
        if (display === EGL10.EGL_NO_DISPLAY) return null
        val version = IntArray(2)
        if (!egl.eglInitialize(display, version)) return null

        var surface: EGLSurface = EGL10.EGL_NO_SURFACE
        var eglContext: EGLContext = EGL10.EGL_NO_CONTEXT
        return try {
            val configSpec = intArrayOf(
                EGL10.EGL_RENDERABLE_TYPE, 4,
                EGL10.EGL_SURFACE_TYPE, EGL10.EGL_PBUFFER_BIT,
                EGL10.EGL_RED_SIZE, 8,
                EGL10.EGL_GREEN_SIZE, 8,
                EGL10.EGL_BLUE_SIZE, 8,
                EGL10.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfig = IntArray(1)
            if (!egl.eglChooseConfig(display, configSpec, configs, 1, numConfig) || numConfig[0] <= 0) {
                return null
            }
            val config = configs[0] ?: return null
            val contextAttribs = intArrayOf(0x3098 /* EGL_CONTEXT_CLIENT_VERSION */, 2, EGL10.EGL_NONE)
            eglContext = egl.eglCreateContext(display, config, EGL10.EGL_NO_CONTEXT, contextAttribs)
            if (eglContext === EGL10.EGL_NO_CONTEXT) return null

            val surfaceAttribs = intArrayOf(EGL10.EGL_WIDTH, 1, EGL10.EGL_HEIGHT, 1, EGL10.EGL_NONE)
            surface = egl.eglCreatePbufferSurface(display, config, surfaceAttribs)
            if (surface === EGL10.EGL_NO_SURFACE) return null

            if (!egl.eglMakeCurrent(display, surface, surface, eglContext)) return null

            val vendor = GLES20.glGetString(GLES20.GL_VENDOR).orEmpty()
            val renderer = GLES20.glGetString(GLES20.GL_RENDERER).orEmpty()
            val verStr = GLES20.glGetString(GLES20.GL_VERSION).orEmpty()
            val match = Regex("""(\d+)\.(\d+)""").find(verStr)
            val maj = match?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 2
            val min = match?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
            OpenGlEsInfo(
                vendor = vendor,
                renderer = renderer,
                versionString = verStr,
                majorVersion = maj,
                minorVersion = min,
            )
        } finally {
            egl.eglMakeCurrent(display, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_SURFACE, EGL10.EGL_NO_CONTEXT)
            if (surface !== EGL10.EGL_NO_SURFACE) egl.eglDestroySurface(display, surface)
            if (eglContext !== EGL10.EGL_NO_CONTEXT) egl.eglDestroyContext(display, eglContext)
            egl.eglTerminate(display)
        }
    }

    private fun detectSocName(): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val mfg = Build.SOC_MANUFACTURER.takeIf { it.isNotBlank() && it != Build.UNKNOWN }
            val model = Build.SOC_MODEL.takeIf { it.isNotBlank() && it != Build.UNKNOWN }
            val joined = listOfNotNull(mfg, model).joinToString(" ").trim()
            if (joined.isNotEmpty()) return joined
        }
        val procHw = runCatching {
            File("/proc/cpuinfo").useLines { lines ->
                lines.firstOrNull { it.startsWith("Hardware") }
                    ?.substringAfter(':')
                    ?.trim()
            }
        }.getOrNull()
        return procHw?.takeIf { it.isNotBlank() } ?: Build.HARDWARE.takeIf { it.isNotBlank() }
    }

    private fun isMediaTekHardware(socName: String?): Boolean {
        val candidates = listOfNotNull(socName, Build.HARDWARE, Build.BOARD).joinToString(" ").lowercase()
        return "mediatek" in candidates || Regex("""\bmt\d{4}""").containsMatchIn(candidates)
    }

    private fun probeMaxCpuMhzOnce(): Int? {
        if (cpuFreqProbed) return cachedMaxCpuMhz
        cpuFreqProbed = true
        cachedMaxCpuMhz = runCatching {
            val sysCpu = File("/sys/devices/system/cpu")
            val maxKhz = sysCpu.listFiles()
                ?.filter { it.isDirectory && it.name.matches(Regex("""cpu\d+""")) }
                ?.mapNotNull { cpuDir ->
                    File(cpuDir, "cpufreq/cpuinfo_max_freq")
                        .takeIf { it.canRead() }
                        ?.readText()
                        ?.trim()
                        ?.toIntOrNull()
                }
                ?.maxOrNull()
            maxKhz?.div(1000)
        }.getOrNull()
        return cachedMaxCpuMhz
    }

    private fun probeCpuFeaturesOnce(): Set<String> {
        cachedCpuFeatures?.let { return it }
        val parsed = runCatching {
            File("/proc/cpuinfo").useLines { lines ->
                lines.firstOrNull { it.startsWith("Features") }
                    ?.substringAfter(':')
                    ?.trim()
                    ?.split(Regex("""\s+"""))
                    ?.filter { it.isNotEmpty() }
                    ?.toSet()
                    ?: emptySet()
            }
        }.getOrDefault(emptySet())
        cachedCpuFeatures = parsed
        return parsed
    }

    private fun detectThermal(): Pair<ThermalState, Float?> {
        val tempC = readSysfsCpuTempCelsius()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val state = when (pm?.currentThermalStatus) {
                PowerManager.THERMAL_STATUS_NONE -> ThermalState.NORMAL
                PowerManager.THERMAL_STATUS_LIGHT -> ThermalState.LIGHT
                PowerManager.THERMAL_STATUS_MODERATE -> ThermalState.MODERATE
                PowerManager.THERMAL_STATUS_SEVERE -> ThermalState.SEVERE
                PowerManager.THERMAL_STATUS_CRITICAL,
                PowerManager.THERMAL_STATUS_EMERGENCY,
                PowerManager.THERMAL_STATUS_SHUTDOWN,
                -> ThermalState.CRITICAL
                else -> ThermalState.UNKNOWN
            }
            if (state != ThermalState.UNKNOWN) return state to tempC
        }
        val inferred = when {
            tempC == null -> ThermalState.UNKNOWN
            tempC >= 80f -> ThermalState.CRITICAL
            tempC >= 70f -> ThermalState.SEVERE
            tempC >= 58f -> ThermalState.MODERATE
            tempC >= 46f -> ThermalState.LIGHT
            else -> ThermalState.NORMAL
        }
        return inferred to tempC
    }

    private fun readSysfsCpuTempCelsius(): Float? = runCatching {
        val thermalRoot = File("/sys/class/thermal")
        val zones = thermalRoot.listFiles()
            ?.filter { it.isDirectory && it.name.startsWith("thermal_zone") }
            .orEmpty()
        var bestTemp: Float? = null
        for (zone in zones) {
            val type = File(zone, "type").takeIf { it.canRead() }?.readText()?.trim()?.lowercase() ?: continue
            if ("cpu" in type || "soc" in type || "mtkts" in type || "ap" in type) {
                val raw = File(zone, "temp").takeIf { it.canRead() }?.readText()?.trim()?.toFloatOrNull() ?: continue
                val c = if (raw > 1000f) raw / 1000f else raw
                if (c in 10f..120f && (bestTemp == null || c > bestTemp)) {
                    bestTemp = c
                }
            }
        }
        bestTemp
    }.getOrNull()

    private fun readProcessRssBytes(pid: Long, pageSize: Long): Long? = runCatching {
        val statm = File("/proc/$pid/statm")
        if (!statm.canRead()) return null
        val parts = statm.readText().trim().split(Regex("""\s+"""))
        val residentPages = parts.getOrNull(1)?.toLongOrNull() ?: return null
        residentPages * pageSize
    }.getOrNull()

    private fun sampleProcessCpuPercent(cores: Int): Float? {
        val nowWall = SystemClock.elapsedRealtime()
        val nowCpu = Process.getElapsedCpuTime()
        if (lastWallTimeMs <= 0L || lastCpuTimeMs < 0L || nowWall <= lastWallTimeMs) {
            lastWallTimeMs = nowWall
            lastCpuTimeMs = nowCpu
            return null
        }
        val wallDelta = (nowWall - lastWallTimeMs).coerceAtLeast(1L)
        val cpuDelta = (nowCpu - lastCpuTimeMs).coerceAtLeast(0L)
        lastWallTimeMs = nowWall
        lastCpuTimeMs = nowCpu
        return ((cpuDelta.toFloat() / (wallDelta * cores).toFloat()) * 100f).coerceIn(0f, 100f)
    }

    private fun registerThermalListener() {
        if (thermalListenerRegistered || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        runCatching {
            pm.addThermalStatusListener(
                PowerManager.OnThermalStatusChangedListener {
                    scope.launch { refreshNow() }
                },
            )
            thermalListenerRegistered = true
        }
    }
}
