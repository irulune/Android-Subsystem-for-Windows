package io.github.irulune.windroid.core.runtime

import io.github.irulune.windroid.core.error.WinDroidError
import io.github.irulune.windroid.core.executable.CpuArch
import io.github.irulune.windroid.core.hardware.HardwareProfile
import io.github.irulune.windroid.core.input.DesktopInputEvent
import io.github.irulune.windroid.core.input.InputEventSink
import io.github.irulune.windroid.core.memory.ThermometerReading
import io.github.irulune.windroid.core.model.AppProfile
import io.github.irulune.windroid.core.performance.PerformancePlan
import io.github.irulune.windroid.core.performance.ResolvedGraphicsBackend
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Resolves on-device runtime directory structure for unpacked runtime components and Wine prefixes. */
class RuntimeDirectoryLayout(val rootDir: File) {
    val wineDir: File get() = File(rootDir, "wine")
    val wineBin: File get() = File(wineDir, "bin/wine")
    val wine64Bin: File get() = File(wineDir, "bin/wine64")
    val wineServerBin: File get() = File(wineDir, "bin/wineserver")
    val box64Bin: File get() = File(rootDir, "box64/bin/box64")
    val box86Bin: File get() = File(rootDir, "box86/bin/box86")
    val dxvkDir: File get() = File(rootDir, "dxvk")
    val mesaDir: File get() = File(rootDir, "mesa")
    val displayServerBin: File get() = File(rootDir, "display/bin/windroid-x11")
    val prefixesDir: File get() = File(rootDir, "prefixes")
    val tmpDir: File get() = File(rootDir, "tmp")

    fun prefixFor(profileId: String): File = File(prefixesDir, profileId)

    fun ensureBaseDirectories() {
        listOf(rootDir, wineDir, dxvkDir, mesaDir, prefixesDir, tmpDir).forEach { it.mkdirs() }
    }

    fun inspectComponents(): List<ComponentStatus> = listOf(
        inspectBinary(ComponentId.WINE, listOf(wineBin, wine64Bin)),
        inspectBinary(ComponentId.BOX64, listOf(box64Bin)),
        inspectBinary(ComponentId.BOX86, listOf(box86Bin)),
        inspectDir(ComponentId.DXVK, dxvkDir, expectedMarker = "d3d11.dll"),
        inspectDir(ComponentId.GRAPHICS_DRIVER, mesaDir, expectedMarker = "libGL.so"),
        inspectBinary(ComponentId.DISPLAY_SERVER, listOf(displayServerBin)),
    )

    private fun inspectBinary(id: ComponentId, candidates: List<File>): ComponentStatus {
        val present = candidates.firstOrNull { it.isFile }
        val state = when {
            present == null -> ComponentState.NotIntegrated
            !present.canExecute() -> ComponentState.Broken("${present.name} is missing execute permission.")
            else -> ComponentState.Ready(readVersionMarker(present.parentFile?.parentFile) ?: "Installed")
        }
        return ComponentStatus(id, state)
    }

    private fun inspectDir(id: ComponentId, dir: File, expectedMarker: String): ComponentStatus {
        if (!dir.isDirectory) return ComponentStatus(id, ComponentState.NotIntegrated)
        val markerExists = dir.walkTopDown().maxDepth(3).any { it.isFile && it.name.contains(expectedMarker, ignoreCase = true) }
        val state = if (markerExists) {
            ComponentState.Ready(readVersionMarker(dir) ?: "Installed")
        } else {
            ComponentState.NotIntegrated
        }
        return ComponentStatus(id, state)
    }

    private fun readVersionMarker(componentDir: File?): String? {
        val marker = componentDir?.let { File(it, "VERSION") } ?: return null
        return if (marker.isFile) marker.readText().trim().takeIf { it.isNotEmpty() } else null
    }
}

data class RuntimeLaunchSpec(
    val command: List<String>,
    val workingDirectory: File,
    val environment: Map<String, String>,
)

/** Constructs deterministic Box64 / Wine / Mesa / DXVK environment variables for a launch. */
object WineEnvironmentBuilder {
    fun build(
        profile: AppProfile,
        executableFile: File,
        layout: RuntimeDirectoryLayout,
        hardware: HardwareProfile?,
        performance: PerformancePlan?,
        ramThermometer: ThermometerReading?,
    ): RuntimeLaunchSpec {
        val prefix = layout.prefixFor(profile.id).apply { mkdirs() }
        val env = LinkedHashMap<String, String>()
        env["HOME"] = prefix.absolutePath
        env["WINEPREFIX"] = prefix.absolutePath
        env["TMPDIR"] = layout.tmpDir.absolutePath
        env["WINEDEBUG"] = "-all,+err"
        env["DISPLAY"] = ":0"

        val cpuCount = (hardware?.cpuCores ?: 4).coerceAtLeast(1)
        val arch = profile.executable.info.arch
        if (arch == CpuArch.X86_64 || arch == CpuArch.UNKNOWN || (arch == CpuArch.X86 && hardware?.has32BitSupport != true)) {
            env["BOX64_DYNAREC"] = "1"
            env["BOX64_DYNAREC_STRONGMEM"] = (performance?.box64StrongMem ?: 1).toString()
            env["BOX64_DYNAREC_FASTNAN"] = if (performance?.box64DynarecFastNan == true) "1" else "0"
            env["BOX64_LOG"] = "0"
            env["BOX64_NOBANNER"] = "1"
            env["BOX64_MAXCPU"] = cpuCount.toString()
            if (ramThermometer != null && ramThermometer.pressure.severityOrder >= 2) {
                // Conserve translation cache footprint under memory pressure.
                env["BOX64_DYNAREC_BIGBLOCK"] = "0"
            }
        }

        if (performance != null) {
            env["WINDROID_TARGET_FPS"] = (performance.targetFps ?: 0).toString()
            env["WINDROID_RES_SCALE"] = "%.2f".format(java.util.Locale.US, performance.resolutionScale)
            when (performance.graphicsBackend) {
                ResolvedGraphicsBackend.DXVK_2, ResolvedGraphicsBackend.DXVK_1_10 -> {
                    env["WINEDLLOVERRIDES"] = "d3d9,d3d10core,d3d11,dxgi=n,b"
                    env["DXVK_STATE_CACHE_PATH"] = File(prefix, "dxvk-cache").apply { mkdirs() }.absolutePath
                }
                ResolvedGraphicsBackend.WINED3D_VULKAN -> {
                    env["WINE_D3D_CONFIG"] = "renderer=vulkan"
                }
                ResolvedGraphicsBackend.WINED3D_GL -> {
                    env["WINE_D3D_CONFIG"] = "renderer=gl"
                    if (hardware?.isMediaTek == true) {
                        env["MESA_GL_VERSION_OVERRIDE"] = "4.3"
                        env["MESA_GLSL_VERSION_OVERRIDE"] = "430"
                    }
                }
                ResolvedGraphicsBackend.SOFTWARE_FALLBACK -> {
                    env["WINE_D3D_CONFIG"] = "renderer=gdi"
                }
            }
        }

        // Apply user-specified environment overrides last.
        env.putAll(profile.launch.environment)

        val wineExec = when {
            layout.wine64Bin.isFile -> layout.wine64Bin.absolutePath
            else -> layout.wineBin.absolutePath
        }
        val cmd = buildList {
            if (arch == CpuArch.X86 && hardware?.has32BitSupport == true && layout.box86Bin.isFile) {
                add(layout.box86Bin.absolutePath)
            } else if (arch != CpuArch.ARM64 && layout.box64Bin.isFile) {
                add(layout.box64Bin.absolutePath)
            }
            add(wineExec)
            add(executableFile.absolutePath)
            val extraArgs = profile.launch.arguments.trim()
            if (extraArgs.isNotEmpty()) {
                addAll(extraArgs.split(Regex("\\s+")))
            }
        }

        return RuntimeLaunchSpec(
            command = cmd,
            workingDirectory = executableFile.parentFile ?: prefix,
            environment = env,
        )
    }
}

interface ManagedProcessHandle {
    val pid: Long?
    fun writeInputLine(line: String): Boolean
    suspend fun awaitExit(): Int
    fun destroy()
}

fun interface RuntimeProcessStarter {
    fun start(spec: RuntimeLaunchSpec, onOutputLine: (String) -> Unit): ManagedProcessHandle
}

/** Default JVM ProcessBuilder runner used when native runtime binaries are unpacked in filesDir. */
class SystemRuntimeProcessStarter(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : RuntimeProcessStarter {
    override fun start(spec: RuntimeLaunchSpec, onOutputLine: (String) -> Unit): ManagedProcessHandle {
        val pb = ProcessBuilder(spec.command)
            .directory(spec.workingDirectory)
            .redirectErrorStream(true)
        pb.environment().putAll(spec.environment)
        val process = pb.start()
        val writer = process.outputStream.bufferedWriter()
        val exitDeferred = CompletableDeferred<Int>()

        scope.launch {
            runCatching {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { onOutputLine(it) }
                }
            }
            val code = runCatching { process.waitFor() }.getOrDefault(-1)
            exitDeferred.complete(code)
        }

        return object : ManagedProcessHandle {
            override val pid: Long? = resolvePid(process)
            override fun writeInputLine(line: String): Boolean = runCatching {
                writer.write(line)
                writer.newLine()
                writer.flush()
                true
            }.getOrDefault(false)

            override suspend fun awaitExit(): Int = exitDeferred.await()
            override fun destroy() {
                runCatching { writer.close() }
                process.destroy()
            }
        }
    }

    private fun resolvePid(process: Process): Long? = runCatching {
        process.javaClass.getMethod("pid").invoke(process) as? Long
    }.getOrNull() ?: runCatching {
        Regex("""pid=(\d+)""").find(process.toString())?.groupValues?.getOrNull(1)?.toLongOrNull()
    }.getOrNull()
}

data class ActiveSessionInfo(
    val sessionId: String,
    val profile: AppProfile,
    val launchSpec: RuntimeLaunchSpec,
    val startedAtMillis: Long,
    val outputLines: List<String> = emptyList(),
    val forwardedEventsCount: Long = 0L,
    val exitCode: Int? = null,
)

/**
 * Full-lifecycle WindowsRuntime implementation backed by RuntimeDirectoryLayout and
 * RuntimeProcessStarter. Honestly reports missing binaries instead of pretending to run apps.
 */
class ManagedWindowsRuntime(
    private val layout: RuntimeDirectoryLayout,
    private val processStarter: RuntimeProcessStarter = SystemRuntimeProcessStarter(),
    private val hardwareProvider: () -> HardwareProfile? = { null },
    private val performanceProvider: (AppProfile) -> PerformancePlan? = { null },
    private val thermometerProvider: () -> ThermometerReading? = { null },
    private val clock: () -> Long = System::currentTimeMillis,
) : WindowsRuntime, InputEventSink {

    private val mutableActiveSession = MutableStateFlow<ActiveSessionInfo?>(null)
    val activeSession: StateFlow<ActiveSessionInfo?> = mutableActiveSession.asStateFlow()

    private var currentHandle: ManagedProcessHandle? = null

    override suspend fun componentStatus(): List<ComponentStatus> = layout.inspectComponents()

    override suspend fun launch(request: LaunchRequest): LaunchResult {
        if (!request.executableFile.isFile) {
            return LaunchResult.Failed(
                WinDroidError.RuntimeLaunchFailed(
                    request.profile.name,
                    "Executable file missing at ${request.executableFile.absolutePath}",
                ),
            )
        }

        val statuses = componentStatus()
        val missingRequired = requiredComponentsFor(request.profile).filter { required ->
            statuses.firstOrNull { it.component == required }?.state !is ComponentState.Ready
        }
        if (missingRequired.isNotEmpty()) {
            val detail = "Missing or non-executable runtime components: " +
                missingRequired.joinToString { it.displayName }
            return LaunchResult.Failed(WinDroidError.RuntimeUnavailable(request.profile.name, detail))
        }

        layout.ensureBaseDirectories()
        val hardware = hardwareProvider()
        val perf = performanceProvider(request.profile)
        val therm = thermometerProvider()
        val spec = WineEnvironmentBuilder.build(
            profile = request.profile,
            executableFile = request.executableFile,
            layout = layout,
            hardware = hardware,
            performance = perf,
            ramThermometer = therm,
        )

        val sessionId = "${request.profile.id}-${clock()}"
        mutableActiveSession.value = ActiveSessionInfo(
            sessionId = sessionId,
            profile = request.profile,
            launchSpec = spec,
            startedAtMillis = clock(),
        )

        val handle = try {
            processStarter.start(spec) { line ->
                val cur = mutableActiveSession.value
                if (cur != null && cur.sessionId == sessionId) {
                    mutableActiveSession.value = cur.copy(
                        outputLines = (cur.outputLines + line).takeLast(200),
                    )
                }
            }
        } catch (t: Throwable) {
            mutableActiveSession.value = null
            return LaunchResult.Failed(WinDroidError.RuntimeLaunchFailed(request.profile.name, t.toString()))
        }

        currentHandle = handle
        val session = object : RuntimeSession {
            override val id: String = sessionId

            override suspend fun awaitExit(): Int {
                val code = handle.awaitExit()
                val cur = mutableActiveSession.value
                if (cur != null && cur.sessionId == sessionId) {
                    mutableActiveSession.value = cur.copy(exitCode = code)
                }
                if (currentHandle === handle) currentHandle = null
                return code
            }

            override fun stop() {
                handle.destroy()
                if (currentHandle === handle) currentHandle = null
            }
        }
        return LaunchResult.Started(session)
    }

    override fun onDesktopInput(event: DesktopInputEvent) {
        val handle = currentHandle ?: return
        val wire = encodeEventLine(event) ?: return
        if (handle.writeInputLine(wire)) {
            val cur = mutableActiveSession.value ?: return
            mutableActiveSession.value = cur.copy(forwardedEventsCount = cur.forwardedEventsCount + 1)
        }
    }

    fun clearEndedSession() {
        if (currentHandle == null) mutableActiveSession.value = null
    }

    private fun requiredComponentsFor(profile: AppProfile): List<ComponentId> {
        val arch = profile.executable.info.arch
        val hardware = hardwareProvider()
        val translator = when (arch) {
            CpuArch.ARM64, CpuArch.ARM32 -> null
            CpuArch.X86 -> if (hardware?.has32BitSupport == true) ComponentId.BOX86 else ComponentId.BOX64
            CpuArch.X86_64, CpuArch.UNKNOWN -> ComponentId.BOX64
        }
        return listOfNotNull(ComponentId.WINE, translator)
    }

    private fun encodeEventLine(event: DesktopInputEvent): String? = when (event) {
        is DesktopInputEvent.KeyDown -> "KEY 1 ${event.key.x11KeySym} ${event.key.winVk}"
        is DesktopInputEvent.KeyUp -> "KEY 0 ${event.key.x11KeySym} ${event.key.winVk}"
        is DesktopInputEvent.TextInput -> "TEXT ${event.text.replace("\n", " ")}"
        is DesktopInputEvent.MouseMove -> "MOVE ${event.deltaX} ${event.deltaY} ${if (event.isRelative) 1 else 0}"
        is DesktopInputEvent.MouseButtonEvent -> "BTN ${event.button.x11Button} ${if (event.pressed) 1 else 0}"
        is DesktopInputEvent.MouseScroll -> "SCROLL ${event.deltaHorizontal} ${event.deltaVertical}"
        is DesktopInputEvent.FocusChanged -> "FOCUS ${if (event.hasFocus) 1 else 0}"
    }
}
