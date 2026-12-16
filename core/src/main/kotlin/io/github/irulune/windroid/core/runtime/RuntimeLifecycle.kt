package io.github.irulune.windroid.core.runtime

import io.github.irulune.windroid.core.deps.registry.DependencyRegistry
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
    val logsDir: File get() = File(rootDir, "logs")
    val packagesDir: File get() = File(rootDir, "packages")
    val tmpDir: File get() = File(rootDir, "tmp")
    val setsDir: File get() = File(rootDir, "sets")
    val downloadsDir: File get() = File(rootDir, "downloads")

    fun prefixFor(profileId: String): File = File(prefixesDir, profileId)

    /** The automatically installed runtime in use, or null when manually imported files are in use. */
    fun activeHangover(): HangoverRuntime? {
        val pointer = File(rootDir, "active-set")
        if (!pointer.isFile) return null
        val id = pointer.readText().trim()
        if (!DependencyRegistry.SAFE_ID.matches(id)) return null
        return HangoverRuntime(File(setsDir, id)).takeIf { it.isUsable }
    }

    fun installLogFile(profileId: String): File = File(logsDir, "install-$profileId.log")

    fun ensureBaseDirectories() {
        listOf(rootDir, wineDir, dxvkDir, mesaDir, prefixesDir, logsDir, packagesDir, tmpDir).forEach { it.mkdirs() }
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
        workingDirectoryOverride: File? = null,
        hangover: HangoverRuntime? = layout.activeHangover(),
    ): RuntimeLaunchSpec {
        val prefix = layout.prefixFor(profile.effectivePrefixId()).apply { mkdirs() }
        val env = buildBaseEnvironment(prefix, layout, profile.executable.info.arch, hardware, performance, ramThermometer)
        if (hangover != null) applyHangover(env, hangover, layout.tmpDir)
        env.putAll(profile.launch.environment)

        val cmd = buildList {
            appendTranslatorAndWine(this, profile.executable.info.arch, layout, hardware, hangover)
            add(executableFile.absolutePath)
            val extraArgs = splitArguments(profile.launch.arguments)
            if (extraArgs.isNotEmpty()) {
                addAll(extraArgs)
            }
        }

        val resolvedWorkDir = workingDirectoryOverride
            ?: profile.launch.workingDirectory.trim().takeIf { it.isNotEmpty() }?.let { dir ->
                File(File(prefix, "drive_c"), dir).takeIf { it.isDirectory }
            }
            ?: executableFile.parentFile
            ?: prefix

        return RuntimeLaunchSpec(
            command = cmd,
            workingDirectory = resolvedWorkDir,
            environment = env,
        )
    }

    /**
     * Constructs an installer command inside [profile]'s Wine prefix.
     * Supports `.msi` packages via Wine's `msiexec /i` and `.exe` installers directly through Wine.
     */
    fun buildInstaller(
        profile: AppProfile,
        installerFile: File,
        layout: RuntimeDirectoryLayout,
        hardware: HardwareProfile?,
        performance: PerformancePlan?,
        ramThermometer: ThermometerReading?,
        installerArguments: String = "",
        customInstallSubdir: String = "",
        targetMsiInstallDir: File? = null,
        hangover: HangoverRuntime? = layout.activeHangover(),
    ): RuntimeLaunchSpec {
        val prefix = layout.prefixFor(profile.effectivePrefixId()).apply { mkdirs() }
        val env = buildBaseEnvironment(prefix, layout, profile.executable.info.arch, hardware, performance, ramThermometer)
        if (hangover != null) applyHangover(env, hangover, layout.tmpDir)
        env.putAll(profile.launch.environment)

        val isMsi = installerFile.extension.equals("msi", ignoreCase = true) ||
            profile.executable.info.format == io.github.irulune.windroid.core.executable.FileFormat.MSI

        val cmd = buildList {
            appendTranslatorAndWine(this, profile.executable.info.arch, layout, hardware, hangover)
            if (isMsi) {
                add("msiexec")
                add("/i")
                add(installerFile.absolutePath)
                if (targetMsiInstallDir != null && customInstallSubdir.isNotBlank()) {
                    val winRelative = customInstallSubdir.trim().trim('/', '\\').replace('/', '\\')
                    add("INSTALLDIR=C:\\$winRelative")
                }
            } else {
                add(installerFile.absolutePath)
            }
            val parsedArgs = splitArguments(installerArguments.ifBlank { profile.launch.arguments })
            if (parsedArgs.isNotEmpty()) {
                addAll(parsedArgs)
            }
        }

        return RuntimeLaunchSpec(
            command = cmd,
            workingDirectory = installerFile.parentFile ?: prefix,
            environment = env,
        )
    }

    fun splitArguments(raw: String): List<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        var quoteChar = '"'
        for (ch in trimmed) {
            when {
                inQuotes && ch == quoteChar -> inQuotes = false
                !inQuotes && (ch == '"' || ch == '\'') -> {
                    inQuotes = true
                    quoteChar = ch
                }
                !inQuotes && ch.isWhitespace() -> {
                    if (current.isNotEmpty()) {
                        tokens.add(current.toString())
                        current.clear()
                    }
                }
                else -> current.append(ch)
            }
        }
        if (current.isNotEmpty()) tokens.add(current.toString())
        return tokens
    }

    private fun buildBaseEnvironment(
        prefix: File,
        layout: RuntimeDirectoryLayout,
        arch: CpuArch,
        hardware: HardwareProfile?,
        performance: PerformancePlan?,
        ramThermometer: ThermometerReading?,
    ): LinkedHashMap<String, String> {
        val env = LinkedHashMap<String, String>()
        env["HOME"] = prefix.absolutePath
        env["WINEPREFIX"] = prefix.absolutePath
        env["TMPDIR"] = layout.tmpDir.absolutePath
        env["WINEDEBUG"] = "-all,+err"
        env["DISPLAY"] = ":0"

        val cpuCount = (hardware?.cpuCores ?: 4).coerceAtLeast(1)
        if (arch == CpuArch.X86_64 || arch == CpuArch.UNKNOWN || (arch == CpuArch.X86 && hardware?.has32BitSupport != true)) {
            env["BOX64_DYNAREC"] = "1"
            env["BOX64_DYNAREC_STRONGMEM"] = (performance?.box64StrongMem ?: 1).toString()
            env["BOX64_DYNAREC_FASTNAN"] = if (performance?.box64DynarecFastNan == true) "1" else "0"
            env["BOX64_LOG"] = "0"
            env["BOX64_NOBANNER"] = "1"
            env["BOX64_MAXCPU"] = cpuCount.toString()
            if (ramThermometer != null && ramThermometer.pressure.severityOrder >= 2) {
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
        return env
    }

    private fun applyHangover(env: MutableMap<String, String>, hangover: HangoverRuntime, tmpDir: File) {
        env.keys.removeAll { it.startsWith("BOX64_") }
        env.putAll(hangover.environment(tmpDir))
    }

    private fun appendTranslatorAndWine(
        cmd: MutableList<String>,
        arch: CpuArch,
        layout: RuntimeDirectoryLayout,
        hardware: HardwareProfile?,
        hangover: HangoverRuntime? = null,
    ) {
        if (hangover != null) {
            // Hangover is Wine for ARM64 with the x86 emulators built in, so nothing goes in front of it.
            cmd.addAll(hangover.launcher(layout.tmpDir))
            return
        }
        val wineExec = when {
            layout.wine64Bin.isFile -> layout.wine64Bin.absolutePath
            else -> layout.wineBin.absolutePath
        }
        if (arch == CpuArch.X86 && hardware?.has32BitSupport == true && layout.box86Bin.isFile) {
            cmd.add(layout.box86Bin.absolutePath)
        } else if (arch != CpuArch.ARM64 && layout.box64Bin.isFile) {
            cmd.add(layout.box64Bin.absolutePath)
        }
        cmd.add(wineExec)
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
    private val displayServerProbe: () -> ComponentState = { ComponentState.NotIntegrated },
) : WindowsRuntime, InputEventSink {

    private val mutableActiveSession = MutableStateFlow<ActiveSessionInfo?>(null)
    val activeSession: StateFlow<ActiveSessionInfo?> = mutableActiveSession.asStateFlow()

    private val mutableSessions = MutableStateFlow<Map<String, ActiveSessionInfo>>(emptyMap())
    val sessions: StateFlow<Map<String, ActiveSessionInfo>> = mutableSessions.asStateFlow()

    private val handlesBySessionId = LinkedHashMap<String, ManagedProcessHandle>()
    private var focusedSessionId: String? = null

    override suspend fun componentStatus(): List<ComponentStatus> =
        layout.activeHangover()?.componentStatuses(displayServerProbe()) ?: layout.inspectComponents()

    suspend fun findMissingComponents(profile: AppProfile): List<ComponentId> {
        val statuses = componentStatus()
        return requiredComponentsFor(profile).filter { required ->
            statuses.firstOrNull { it.component == required }?.state !is ComponentState.Ready
        }
    }

    override suspend fun launch(request: LaunchRequest): LaunchResult {
        if (!request.executableFile.isFile) {
            return LaunchResult.Failed(
                WinDroidError.RuntimeLaunchFailed(
                    request.profile.name,
                    "Executable file missing at ${request.executableFile.absolutePath}",
                ),
            )
        }

        layout.activeHangover()?.let { active ->
            if (!active.canMapPaths) {
                return LaunchResult.Failed(
                    WinDroidError.RuntimeUnavailable(
                        request.profile.name,
                        "The installed runtime is out of date: it was set up before path mapping was added, so Wine cannot " +
                            "create its server folder. Open Settings and run Automatic Setup again.",
                    ),
                )
            }
        }
        val missingRequired = findMissingComponents(request.profile)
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
        val info = ActiveSessionInfo(
            sessionId = sessionId,
            profile = request.profile,
            launchSpec = spec,
            startedAtMillis = clock(),
        )
        mutableSessions.value = mutableSessions.value + (sessionId to info)
        mutableActiveSession.value = info
        focusedSessionId = sessionId

        val handle = try {
            processStarter.start(spec) { line ->
                val cur = mutableSessions.value[sessionId] ?: return@start
                val updated = cur.copy(outputLines = (cur.outputLines + line).takeLast(200))
                mutableSessions.value = mutableSessions.value + (sessionId to updated)
                if (mutableActiveSession.value?.sessionId == sessionId) {
                    mutableActiveSession.value = updated
                }
            }
        } catch (t: Throwable) {
            mutableSessions.value = mutableSessions.value - sessionId
            if (mutableActiveSession.value?.sessionId == sessionId) {
                mutableActiveSession.value = null
            }
            return LaunchResult.Failed(WinDroidError.RuntimeLaunchFailed(request.profile.name, t.toString()))
        }

        handlesBySessionId[sessionId] = handle
        val session = object : RuntimeSession {
            override val id: String = sessionId

            override suspend fun awaitExit(): Int {
                val code = handle.awaitExit()
                handlesBySessionId.remove(sessionId)
                val cur = mutableSessions.value[sessionId]
                if (cur != null) {
                    val updated = cur.copy(exitCode = code)
                    mutableSessions.value = mutableSessions.value + (sessionId to updated)
                    if (mutableActiveSession.value?.sessionId == sessionId) {
                        mutableActiveSession.value = updated
                    }
                }
                return code
            }

            override fun stop() {
                handle.destroy()
                handlesBySessionId.remove(sessionId)
                if (focusedSessionId == sessionId) {
                    focusedSessionId = handlesBySessionId.keys.lastOrNull()
                }
            }
        }
        return LaunchResult.Started(session)
    }

    fun setFocusedSession(sessionId: String?) {
        focusedSessionId = sessionId
        val focusedInfo = sessionId?.let { mutableSessions.value[it] }
        if (focusedInfo != null) {
            mutableActiveSession.value = focusedInfo
        }
    }

    fun stopSession(sessionId: String) {
        handlesBySessionId.remove(sessionId)?.destroy()
        val cur = mutableSessions.value[sessionId]
        if (cur != null && cur.exitCode == null) {
            val updated = cur.copy(exitCode = -1)
            mutableSessions.value = mutableSessions.value + (sessionId to updated)
            if (mutableActiveSession.value?.sessionId == sessionId) {
                mutableActiveSession.value = updated
            }
        }
        if (focusedSessionId == sessionId) {
            focusedSessionId = handlesBySessionId.keys.lastOrNull()
        }
    }

    fun stopAllSessions() {
        val ids = handlesBySessionId.keys.toList()
        ids.forEach { stopSession(it) }
    }

    fun activePid(sessionId: String? = focusedSessionId): Long? =
        sessionId?.let { handlesBySessionId[it]?.pid }

    override fun onDesktopInput(event: DesktopInputEvent) {
        val targetId = focusedSessionId ?: handlesBySessionId.keys.lastOrNull() ?: return
        val handle = handlesBySessionId[targetId] ?: return
        val wire = encodeEventLine(event) ?: return
        if (handle.writeInputLine(wire)) {
            val cur = mutableSessions.value[targetId] ?: return
            val updated = cur.copy(forwardedEventsCount = cur.forwardedEventsCount + 1)
            mutableSessions.value = mutableSessions.value + (targetId to updated)
            if (mutableActiveSession.value?.sessionId == targetId) {
                mutableActiveSession.value = updated
            }
        }
    }

    fun clearEndedSession(sessionId: String? = null) {
        if (sessionId == null) {
            val remainingActive = mutableSessions.value.filterValues { it.exitCode == null }
            mutableSessions.value = remainingActive
            if (mutableActiveSession.value?.exitCode != null) {
                mutableActiveSession.value = remainingActive.values.lastOrNull()
            }
        } else if (handlesBySessionId[sessionId] == null) {
            mutableSessions.value = mutableSessions.value - sessionId
            if (mutableActiveSession.value?.sessionId == sessionId) {
                mutableActiveSession.value = mutableSessions.value.values.lastOrNull()
            }
        }
    }

    fun requiredComponentsFor(profile: AppProfile): List<ComponentId> {
        val arch = profile.executable.info.arch
        if (layout.activeHangover() != null) {
            // Hangover carries FEX for 64-bit x86 inside Wine; only 32-bit x86 needs the Box64 DLL.
            return listOfNotNull(ComponentId.WINE, if (arch == CpuArch.X86) ComponentId.BOX64 else null)
        }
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
