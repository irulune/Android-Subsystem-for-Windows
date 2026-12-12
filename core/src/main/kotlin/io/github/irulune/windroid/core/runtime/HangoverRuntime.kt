package io.github.irulune.windroid.core.runtime

import io.github.irulune.windroid.core.deps.RuntimeSelfTest
import io.github.irulune.windroid.core.deps.SelfTestResult
import io.github.irulune.windroid.core.deps.install.SetInstaller
import io.github.irulune.windroid.core.deps.registry.InstalledSet
import java.io.File
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

/**
 * A runtime unpacked from Termux's Hangover packages: Wine for ARM64 with the x86 emulators built
 * in. It lives in one folder, so it is found through [RuntimeDirectoryLayout.activeHangover].
 */
class HangoverRuntime(val setDir: File) {
    val wineDir: File get() = File(setDir, "opt/hangover-wine")
    val wineBin: File get() = File(wineDir, "bin/wine")
    private val wowBox64: File get() = File(wineDir, "lib/wine/aarch64-windows/wowbox64.dll")

    val isUsable: Boolean get() = wineBin.isFile && wineBin.canExecute()

    fun manifest(): InstalledSet? = try {
        Json { ignoreUnknownKeys = true }.decodeFromString(InstalledSet.serializer(), File(setDir, SetInstaller.MANIFEST).readText())
    } catch (e: Exception) {
        null
    }

    /**
     * Termux builds look for their libraries under Termux's own folder, which an app cannot read.
     * These variables point them at this set instead.
     */
    fun environment(): Map<String, String> = linkedMapOf(
        "LD_LIBRARY_PATH" to listOf(File(setDir, "lib"), File(wineDir, "lib")).joinToString(":") { it.absolutePath },
        "LIBGL_ALWAYS_SOFTWARE" to "1",
        "LIBGL_DRIVERS_PATH" to File(setDir, "lib/dri").absolutePath,
        "FONTCONFIG_PATH" to File(setDir, "etc/fonts").absolutePath,
        "SSL_CERT_FILE" to File(setDir, "etc/tls/cert.pem").absolutePath,
    )

    fun componentStatuses(displayServer: ComponentState): List<ComponentStatus> {
        val record = manifest()
        fun version(id: String): String = record?.version(id) ?: "installed"
        val wine = if (isUsable) ComponentState.Ready(version("WINE")) else ComponentState.Broken("The Wine program is missing or not executable.")
        val box = if (wowBox64.isFile) ComponentState.Ready(version("BOX64")) else ComponentState.NotIntegrated
        val graphics = if (File(setDir, "lib").listFiles()?.any { it.name.startsWith("libGL") } == true) {
            ComponentState.Ready(version("GRAPHICS_DRIVER"))
        } else {
            ComponentState.NotIntegrated
        }
        return listOf(
            ComponentStatus(ComponentId.WINE, wine),
            ComponentStatus(ComponentId.BOX64, box),
            ComponentStatus(ComponentId.BOX86, ComponentState.NotIntegrated),
            ComponentStatus(ComponentId.DXVK, ComponentState.NotIntegrated),
            ComponentStatus(ComponentId.GRAPHICS_DRIVER, graphics),
            ComponentStatus(ComponentId.DISPLAY_SERVER, displayServer),
        )
    }
}

/** Runs `wine --version`: it proves the loader, its libraries and the library path all work. */
class HangoverSelfTest(
    private val starter: RuntimeProcessStarter,
    private val workDir: File,
    private val timeoutMs: Long = 30_000,
) : RuntimeSelfTest {
    override suspend fun run(setDir: File, set: InstalledSet): SelfTestResult {
        val runtime = HangoverRuntime(setDir)
        if (!runtime.isUsable) return SelfTestResult(false, "The Wine program is missing or not executable.")
        workDir.mkdirs()
        val lines = java.util.Collections.synchronizedList(ArrayList<String>())
        val spec = RuntimeLaunchSpec(
            command = listOf(runtime.wineBin.absolutePath, "--version"),
            workingDirectory = workDir,
            environment = runtime.environment() + mapOf(
                "HOME" to workDir.absolutePath,
                "TMPDIR" to workDir.absolutePath,
                "WINEPREFIX" to File(workDir, "selftest-prefix").absolutePath,
            ),
        )
        val handle = try {
            starter.start(spec) { lines.add(it) }
        } catch (t: Throwable) {
            return SelfTestResult(false, "Wine could not be started: ${t.message ?: t.javaClass.simpleName}")
        }
        val exit = withTimeoutOrNull(timeoutMs) { handle.awaitExit() }
        if (exit == null) {
            handle.destroy()
            return SelfTestResult(false, "Wine did not answer within ${timeoutMs / 1000} seconds.")
        }
        val output = synchronized(lines) { lines.joinToString("\n") }.trim()
        return if (exit == 0 && output.startsWith("wine-")) {
            SelfTestResult(true, output.lineSequence().first())
        } else {
            SelfTestResult(false, "wine --version exited with code $exit: ${output.take(300).ifEmpty { "no output" }}")
        }
    }
}
