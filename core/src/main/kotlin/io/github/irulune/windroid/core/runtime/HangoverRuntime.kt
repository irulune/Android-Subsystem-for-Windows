package io.github.irulune.windroid.core.runtime

import io.github.irulune.windroid.core.deps.RuntimeSelfTest
import io.github.irulune.windroid.core.deps.SelfTestResult
import io.github.irulune.windroid.core.deps.install.SetInstaller
import io.github.irulune.windroid.core.deps.registry.InstalledSet
import java.io.File
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

/** Where programs built by Termux believe they are installed. proot makes that path lead to the installed set. */
const val TERMUX_PREFIX = "/data/data/com.termux/files/usr"

private const val NO_SECCOMP_MARKER = "windroid-proot-no-seccomp"

/**
 * A runtime unpacked from Termux's Hangover packages: Wine for ARM64 with the x86 emulators built
 * in. It lives in one folder, so it is found through [RuntimeDirectoryLayout.activeHangover].
 *
 * Termux builds have Termux's own folders compiled in (Wine's server directory is
 * `/data/data/com.termux/files/usr/tmp/.wine-<uid>`, which an app can never create). The environment
 * variable `TMPDIR` is ignored, so the programs run under proot, which makes that path lead to this
 * set and to a writable temp folder of ours.
 */
class HangoverRuntime(val setDir: File) {
    val wineDir: File get() = File(setDir, "opt/hangover-wine")
    val wineBin: File get() = File(wineDir, "bin/wine")
    private val wowBox64: File get() = File(wineDir, "lib/wine/aarch64-windows/wowbox64.dll")
    val prootBin: File get() = File(setDir, "bin/proot")
    private val prootLoader: File get() = File(setDir, "libexec/proot/loader")

    val isUsable: Boolean get() = wineBin.isFile && wineBin.canExecute()

    /** False for a set installed before path mapping existed: Wine would start and then fail on its server folder. */
    val canMapPaths: Boolean get() = prootBin.isFile && prootBin.canExecute() && prootLoader.isFile && prootLoader.canExecute()

    fun manifest(): InstalledSet? = try {
        Json { ignoreUnknownKeys = true }.decodeFromString(InstalledSet.serializer(), File(setDir, SetInstaller.MANIFEST).readText())
    } catch (e: Exception) {
        null
    }

    /**
     * The words that start one of this set's Wine programs (`wine`, `wineserver`): proot, then the
     * bindings, then the program as the Termux build sees it.
     */
    fun launcher(tmpDir: File, program: String = "wine"): List<String> {
        if (!canMapPaths) return listOf(File(wineDir, "bin/$program").absolutePath)
        return listOf(
            prootBin.absolutePath,
            "-b", "${setDir.absolutePath}:$TERMUX_PREFIX",
            "-b", "${tmpDir.absolutePath}:$TERMUX_PREFIX/tmp",
            "$TERMUX_PREFIX/opt/hangover-wine/bin/$program",
        )
    }

    /** Library locations for proot itself and for the programs it starts. */
    fun environment(tmpDir: File): Map<String, String> {
        val env = linkedMapOf(
            "LD_LIBRARY_PATH" to listOf(File(setDir, "lib"), File(wineDir, "lib")).joinToString(":") { it.absolutePath },
            "LIBGL_ALWAYS_SOFTWARE" to "1",
            "LIBGL_DRIVERS_PATH" to File(setDir, "lib/dri").absolutePath,
            "FONTCONFIG_PATH" to File(setDir, "etc/fonts").absolutePath,
            "SSL_CERT_FILE" to File(setDir, "etc/tls/cert.pem").absolutePath,
        )
        if (canMapPaths) {
            env["PROOT_LOADER"] = prootLoader.absolutePath
            env["PROOT_TMP_DIR"] = tmpDir.absolutePath
            if (File(setDir, NO_SECCOMP_MARKER).isFile) env["PROOT_NO_SECCOMP"] = "1"
        }
        return env
    }

    /** Some phones only run proot with its seccomp acceleration off; the self-test remembers that here. */
    fun rememberNoSeccomp() {
        File(setDir, NO_SECCOMP_MARKER).writeText("1")
    }

    fun componentStatuses(displayServer: ComponentState): List<ComponentStatus> {
        val record = manifest()
        fun version(id: String): String = record?.version(id) ?: "installed"
        val wine = when {
            !isUsable -> ComponentState.Broken("The Wine program is missing or not executable.")
            !canMapPaths -> ComponentState.Broken(
                "This runtime was installed before path mapping was added, so Wine cannot create its server folder. " +
                    "Run Automatic Setup again to update it.",
            )
            else -> ComponentState.Ready(version("WINE"))
        }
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

/**
 * Starts the freshly installed runtime in the smallest way that proves it works on this phone: `wine --version`
 * (loader, libraries, proot) and then a Wine server is started and stopped, which is the step that needs
 * Termux's folders to be mapped. If proot only works without seccomp acceleration, that is remembered.
 */
class HangoverSelfTest(
    private val starter: RuntimeProcessStarter,
    private val workDir: File,
    private val timeoutMs: Long = 30_000,
    private val serverTimeoutMs: Long = 20_000,
) : RuntimeSelfTest {
    private class Outcome(val exit: Int?, val output: String, val startError: String?)

    override suspend fun run(setDir: File, set: InstalledSet): SelfTestResult {
        val runtime = HangoverRuntime(setDir)
        if (!runtime.isUsable) return SelfTestResult(false, "The Wine program is missing or not executable.")
        if (!runtime.canMapPaths) return SelfTestResult(false, "The path-mapping tool (proot) is missing from this runtime.")
        workDir.mkdirs()
        try {
            val first = attempt(runtime, emptyMap())
            if (first.ok) return first
            val second = attempt(runtime, mapOf("PROOT_NO_SECCOMP" to "1"))
            if (second.ok) {
                runtime.rememberNoSeccomp()
                return SelfTestResult(true, second.message + " (proot without seccomp acceleration)")
            }
            return first
        } finally {
            File(workDir, "selftest-prefix").deleteRecursively()
        }
    }

    private suspend fun attempt(runtime: HangoverRuntime, extraEnvironment: Map<String, String>): SelfTestResult {
        val environment = runtime.environment(workDir) + mapOf(
            "HOME" to workDir.absolutePath,
            "TMPDIR" to workDir.absolutePath,
            "WINEPREFIX" to File(workDir, "selftest-prefix").absolutePath,
        ) + extraEnvironment
        val version = runProgram(runtime, "wine", listOf("--version"), environment, timeoutMs)
        version.startError?.let { return SelfTestResult(false, "Wine could not be started: $it") }
        if (version.exit == null) return SelfTestResult(false, "Wine did not answer within ${timeoutMs / 1000} seconds.")
        if (version.exit != 0 || !version.output.startsWith("wine-")) {
            return SelfTestResult(false, "wine --version exited with code ${version.exit}: ${version.output.take(300).ifEmpty { "no output" }}")
        }
        val server = runProgram(runtime, "wineserver", listOf("-p"), environment, serverTimeoutMs)
        runProgram(runtime, "wineserver", listOf("-k"), environment, serverTimeoutMs) // always stop it again
        if (SERVER_PROBLEM.containsMatchIn(server.output)) {
            return SelfTestResult(false, "Wine could not create its server folder: ${server.output.take(300)}")
        }
        return SelfTestResult(true, version.output.lineSequence().first())
    }

    private suspend fun runProgram(
        runtime: HangoverRuntime,
        program: String,
        args: List<String>,
        environment: Map<String, String>,
        limitMs: Long,
    ): Outcome {
        val lines = java.util.Collections.synchronizedList(ArrayList<String>())
        val spec = RuntimeLaunchSpec(
            command = runtime.launcher(workDir, program) + args,
            workingDirectory = workDir,
            environment = environment,
        )
        val handle = try {
            starter.start(spec) { lines.add(it) }
        } catch (t: Throwable) {
            return Outcome(null, "", t.message ?: t.javaClass.simpleName)
        }
        val exit = withTimeoutOrNull(limitMs) { handle.awaitExit() }
        if (exit == null) handle.destroy()
        return Outcome(exit, synchronized(lines) { lines.joinToString("\n") }.trim(), null)
    }

    private companion object {
        val SERVER_PROBLEM = Regex("Permission denied|chdir to|cannot use directory|cannot create|failed to create", RegexOption.IGNORE_CASE)
    }
}
