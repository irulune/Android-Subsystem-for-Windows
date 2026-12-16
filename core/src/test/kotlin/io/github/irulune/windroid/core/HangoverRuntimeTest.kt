package io.github.irulune.windroid.core

import io.github.irulune.windroid.core.deps.SelfTestResult
import io.github.irulune.windroid.core.deps.registry.DependencyRegistry
import io.github.irulune.windroid.core.deps.registry.InstalledSet
import io.github.irulune.windroid.core.deps.registry.ManualRecord
import io.github.irulune.windroid.core.deps.resolve.GpuKind
import io.github.irulune.windroid.core.deps.resolve.toDeviceFacts
import io.github.irulune.windroid.core.executable.CpuArch
import io.github.irulune.windroid.core.executable.ExecutableInfo
import io.github.irulune.windroid.core.executable.FileFormat
import io.github.irulune.windroid.core.hardware.GpuFamily
import io.github.irulune.windroid.core.hardware.HardwareProfile
import io.github.irulune.windroid.core.hardware.ThermalState
import io.github.irulune.windroid.core.model.AppCategory
import io.github.irulune.windroid.core.model.AppProfile
import io.github.irulune.windroid.core.model.ImportKind
import io.github.irulune.windroid.core.model.LaunchSettings
import io.github.irulune.windroid.core.model.StoredExecutable
import io.github.irulune.windroid.core.runtime.ComponentId
import io.github.irulune.windroid.core.runtime.ComponentState
import io.github.irulune.windroid.core.runtime.HangoverRuntime
import io.github.irulune.windroid.core.runtime.HangoverSelfTest
import io.github.irulune.windroid.core.runtime.LaunchRequest
import io.github.irulune.windroid.core.runtime.LaunchResult
import io.github.irulune.windroid.core.runtime.ManagedProcessHandle
import io.github.irulune.windroid.core.runtime.ManagedWindowsRuntime
import io.github.irulune.windroid.core.runtime.RuntimeDirectoryLayout
import io.github.irulune.windroid.core.runtime.RuntimeLaunchSpec
import io.github.irulune.windroid.core.runtime.RuntimeProcessStarter
import io.github.irulune.windroid.core.runtime.TERMUX_PREFIX
import io.github.irulune.windroid.core.runtime.WineEnvironmentBuilder
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private typealias Reply = Pair<List<String>, Int?>

private class FakeHandle(private val exit: Int?, private val onDestroy: () -> Unit = {}) : ManagedProcessHandle {
    override val pid: Long? = 42L

    override fun writeInputLine(line: String): Boolean = true

    override suspend fun awaitExit(): Int = exit ?: CompletableDeferred<Int>().await()

    override fun destroy() = onDestroy()
}

/** Answers every process start from a script, and remembers what was started. */
private class ScriptedStarter(private val respond: (RuntimeLaunchSpec) -> Reply) : RuntimeProcessStarter {
    val specs = ArrayList<RuntimeLaunchSpec>()
    var destroyed = false
    val spec: RuntimeLaunchSpec? get() = specs.lastOrNull()

    override fun start(spec: RuntimeLaunchSpec, onOutputLine: (String) -> Unit): ManagedProcessHandle {
        specs.add(spec)
        val (lines, exit) = respond(spec)
        lines.forEach(onOutputLine)
        return FakeHandle(exit) { destroyed = true }
    }
}

private fun quiet(): (RuntimeLaunchSpec) -> Reply = { emptyList<String>() to 0 }

/** `wine --version` answers like a healthy Wine; anything else goes to [onOther]. */
private fun healthyWine(onOther: (RuntimeLaunchSpec) -> Reply = { emptyList<String>() to 0 }): (RuntimeLaunchSpec) -> Reply = { spec ->
    if (spec.command.last() == "--version") listOf("wine-11.16 (Hangover 11.16)") to 0 else onOther(spec)
}

class HangoverRuntimeTest {
    @get:Rule val folder = TemporaryFolder()

    private fun layout() = RuntimeDirectoryLayout(folder.newFolder())

    private fun profile(exe: File, arch: CpuArch = CpuArch.X86_64) = AppProfile(
        id = "app-1",
        name = "Notepad++",
        category = AppCategory.DEVELOPMENT,
        kind = ImportKind.PROGRAM,
        executable = StoredExecutable(
            fileName = exe.name,
            relativePath = "apps/app-1/${exe.name}",
            sizeBytes = exe.length(),
            sha256 = "abc123",
            info = ExecutableInfo(FileFormat.PE, arch),
        ),
        launch = LaunchSettings(arguments = "--help", environment = mapOf("CUSTOM_VAR" to "1")),
        createdAtMillis = 100L,
    )

    private fun hardware() = HardwareProfile(
        deviceName = "MediaTek MT8781", androidRelease = "14", sdkLevel = 34, socName = "MT8781", isMediaTek = true,
        abis = listOf("arm64-v8a"), has32BitSupport = false, cpuCores = 8, maxCpuFrequencyMhz = 2200, cpuFeatures = emptySet(),
        totalRamBytes = 6_000_000_000L, availableRamBytes = 2_000_000_000L, freeStorageBytes = 20_000_000_000L, pageSizeBytes = 4096L,
        thermal = ThermalState.NORMAL, gpuName = "Mali-G57", gpuFamily = GpuFamily.MALI, vulkan = null,
    )

    private fun exe(): File = folder.newFile("setup.exe").apply { writeText("MZ") }

    private fun executable(file: File) {
        file.parentFile.mkdirs()
        file.writeText("elf")
        file.setExecutable(true, false)
    }

    /** Creates an automatic set and points the layout at it. */
    private fun activate(layout: RuntimeDirectoryLayout, id: String = "set-a", executable: Boolean = true, withProot: Boolean = true): File {
        val setDir = File(layout.setsDir, id)
        val wine = File(setDir, "opt/hangover-wine/bin/wine")
        wine.parentFile.mkdirs()
        wine.writeText("elf")
        if (executable) wine.setExecutable(true, false)
        if (withProot) {
            executable(File(setDir, "bin/proot"))
            executable(File(setDir, "libexec/proot/loader"))
        }
        File(layout.rootDir, "active-set").writeText(id)
        return setDir
    }

    private fun addManualFiles(layout: RuntimeDirectoryLayout) {
        listOf(layout.box64Bin, layout.wine64Bin).forEach { executable(it) }
    }

    private fun mappedLauncher(set: File, tmp: File, program: String = "wine") = listOf(
        File(set, "bin/proot").absolutePath,
        "-b", "${set.absolutePath}:$TERMUX_PREFIX",
        "-b", "${tmp.absolutePath}:$TERMUX_PREFIX/tmp",
        "$TERMUX_PREFIX/opt/hangover-wine/bin/$program",
    )

    @Test fun launchesHangoverWineThroughPathMappingWithoutBox64() {
        val l = layout()
        val set = activate(l)
        val file = exe()
        val spec = WineEnvironmentBuilder.build(profile(file), file, l, hardware(), null, null)
        assertEquals(mappedLauncher(set, l.tmpDir), spec.command.take(6))
        assertEquals(file.absolutePath, spec.command[6])
        assertEquals("--help", spec.command[7])
        assertTrue(spec.command.none { it.contains("box64") })
        assertTrue(spec.environment.keys.none { it.startsWith("BOX64_") })
        assertTrue(spec.environment.getValue("LD_LIBRARY_PATH").startsWith(File(set, "lib").absolutePath))
        assertEquals(File(set, "libexec/proot/loader").absolutePath, spec.environment["PROOT_LOADER"])
        assertEquals(l.tmpDir.absolutePath, spec.environment["PROOT_TMP_DIR"])
        assertFalse(spec.environment.containsKey("PROOT_NO_SECCOMP"))
        assertEquals("1", spec.environment["CUSTOM_VAR"])
    }

    @Test fun installersAlsoRunThroughTheActiveSet() {
        val l = layout()
        val set = activate(l)
        val file = exe()
        val spec = WineEnvironmentBuilder.buildInstaller(profile(file), file, l, hardware(), null, null)
        assertEquals(mappedLauncher(set, l.tmpDir), spec.command.take(6))
    }

    @Test fun manualFilesKeepWorkingExactlyAsBeforeWhenNothingIsActive() {
        val l = layout()
        addManualFiles(l)
        val file = exe()
        val spec = WineEnvironmentBuilder.build(profile(file), file, l, hardware(), null, null)
        assertEquals(l.box64Bin.absolutePath, spec.command[0])
        assertEquals(l.wine64Bin.absolutePath, spec.command[1])
        assertTrue(spec.environment.keys.any { it.startsWith("BOX64_") })
        assertFalse(spec.environment.containsKey("LD_LIBRARY_PATH"))
        assertFalse(spec.environment.containsKey("PROOT_LOADER"))
    }

    @Test fun switchingBetweenAutomaticAndManualLosesNothing() {
        val l = layout()
        addManualFiles(l)
        val set = activate(l)
        val registry = DependencyRegistry(l.rootDir)
        registry.addSet(InstalledSet("set-a", "HANGOVER", 1L, emptyList(), emptyList(), 0L))
        registry.activate("set-a")
        val file = exe()
        fun usesHangover() = WineEnvironmentBuilder.build(profile(file), file, l, hardware(), null, null).command
            .any { it.endsWith("opt/hangover-wine/bin/wine") }
        assertTrue(usesHangover())
        registry.deactivate()
        assertEquals(l.box64Bin.absolutePath, WineEnvironmentBuilder.build(profile(file), file, l, hardware(), null, null).command[0])
        assertTrue(l.wine64Bin.isFile && File(set, "opt/hangover-wine/bin/wine").isFile)
        registry.activate("set-a")
        assertTrue(usesHangover())
    }

    @Test fun ignoresPointersToUnusableOrUnsafeSets() {
        val l = layout()
        activate(l, executable = false)
        assertNull(l.activeHangover())
        File(l.rootDir, "active-set").writeText("../evil")
        assertNull(l.activeHangover())
        File(l.rootDir, "active-set").writeText("missing-set")
        assertNull(l.activeHangover())
    }

    @Test fun statusAndRequirementsFollowTheActiveSet() = runTest {
        val l = layout()
        activate(l)
        val runtime = ManagedWindowsRuntime(layout = l, hardwareProvider = { hardware() }, displayServerProbe = { ComponentState.Broken("not wired") })
        val statuses = runtime.componentStatus()
        assertTrue(statuses.first { it.component == ComponentId.WINE }.state is ComponentState.Ready)
        assertTrue(statuses.first { it.component == ComponentId.BOX64 }.state is ComponentState.NotIntegrated)
        assertTrue(statuses.first { it.component == ComponentId.DISPLAY_SERVER }.state is ComponentState.Broken)
        val file = exe()
        assertEquals(listOf(ComponentId.WINE), runtime.requiredComponentsFor(profile(file, CpuArch.X86_64)))
        assertEquals(listOf(ComponentId.WINE), runtime.requiredComponentsFor(profile(file, CpuArch.ARM64)))
        assertEquals(listOf(ComponentId.WINE, ComponentId.BOX64), runtime.requiredComponentsFor(profile(file, CpuArch.X86)))
    }

    @Test fun launchGoesThroughHangoverWithoutAnyManualComponents() = runTest {
        val l = layout()
        val set = activate(l)
        val starter = ScriptedStarter(quiet())
        val runtime = ManagedWindowsRuntime(layout = l, processStarter = starter, hardwareProvider = { hardware() })
        val file = exe()
        val result = runtime.launch(LaunchRequest(profile(file), file))
        assertTrue(result.toString(), result is LaunchResult.Started)
        assertEquals(mappedLauncher(set, l.tmpDir), starter.spec!!.command.take(6))
    }

    @Test fun anOutOfDateSetWithoutPathMappingIsRefusedWithAClearStatus() = runTest {
        val l = layout()
        val set = activate(l, withProot = false)
        assertFalse(HangoverRuntime(set).canMapPaths)
        assertEquals(listOf(File(set, "opt/hangover-wine/bin/wine").absolutePath), HangoverRuntime(set).launcher(l.tmpDir))
        assertFalse(HangoverRuntime(set).environment(l.tmpDir).containsKey("PROOT_LOADER"))
        val starter = ScriptedStarter(quiet())
        val runtime = ManagedWindowsRuntime(layout = l, processStarter = starter, hardwareProvider = { hardware() })
        val wine = runtime.componentStatus().first { it.component == ComponentId.WINE }.state
        assertTrue(wine is ComponentState.Broken)
        val file = exe()
        assertTrue(runtime.launch(LaunchRequest(profile(file), file)) is LaunchResult.Failed)
        assertTrue(starter.specs.isEmpty())
    }

    @Test fun deviceFactsComeFromTheHardwareProfile() {
        val facts = hardware().toDeviceFacts(appTargetSdk = 28)
        assertEquals(GpuKind.MALI, facts.gpu)
        assertTrue(facts.isMediaTek)
        assertEquals(28, facts.appTargetSdk)
        assertEquals(listOf("arm64-v8a"), facts.abis)
    }

    @Test fun registryCanForgetManualRecords() {
        val registry = DependencyRegistry(folder.newFolder())
        registry.recordManual(ManualRecord("WINE", "9.0", null, 1L))
        registry.recordManual(ManualRecord("BOX64", "0.3", null, 2L))
        registry.removeManual("WINE")
        assertEquals(listOf("BOX64"), registry.data.value.manual.map { it.componentId })
    }

    private class Fixture(val setDir: File, val workDir: File)

    private fun fixture(usable: Boolean = true, withProot: Boolean = true) =
        Fixture(activate(layout(), executable = usable, withProot = withProot), folder.newFolder())

    private suspend fun Fixture.run(starter: ScriptedStarter): SelfTestResult =
        HangoverSelfTest(starter, workDir, timeoutMs = 30_000, serverTimeoutMs = 20_000)
            .run(setDir, InstalledSet("set-a", "HANGOVER", 1L, emptyList(), emptyList(), 0L))

    @Test fun selfTestPassesWhenWineAndItsServerStart() = runTest {
        val f = fixture()
        val starter = ScriptedStarter(healthyWine())
        val result = f.run(starter)
        assertTrue(result.message, result.ok)
        assertEquals(mappedLauncher(f.setDir, f.workDir) + "--version", starter.specs.first().command)
        assertTrue(starter.specs.first().environment.containsKey("PROOT_LOADER"))
        assertEquals(listOf("--version", "-p", "-k"), starter.specs.map { it.command.last() })
        assertEquals(mappedLauncher(f.setDir, f.workDir, "wineserver") + "-p", starter.specs[1].command)
        assertFalse(File(f.setDir, "windroid-proot-no-seccomp").exists())
    }

    @Test fun selfTestFailsClearlyWhenWineMisbehaves() = runTest {
        assertFalse(fixture().run(ScriptedStarter { listOf("wine-11.16") to 1 }).ok)
        assertFalse(fixture().run(ScriptedStarter { listOf("CANNOT LINK EXECUTABLE: library libc++_shared.so not found") to 0 }).ok)
        assertTrue("could not be started" in fixture().run(ScriptedStarter { throw IOException("exec failed") }).message)
        assertTrue("missing or not executable" in fixture(usable = false).run(ScriptedStarter(quiet())).message)
    }

    @Test fun selfTestNeedsPathMapping() = runTest {
        val starter = ScriptedStarter(quiet())
        val result = fixture(withProot = false).run(starter)
        assertFalse(result.ok)
        assertTrue("proot" in result.message)
        assertTrue(starter.specs.isEmpty())
    }

    @Test fun selfTestGivesUpWhenWineNeverAnswers() = runTest {
        val starter = ScriptedStarter { emptyList<String>() to null }
        val result = fixture().run(starter)
        assertFalse(result.ok)
        assertTrue(starter.destroyed)
        assertTrue("30 seconds" in result.message)
    }

    @Test fun selfTestCatchesWineBeingUnableToCreateItsServerFolder() = runTest {
        val f = fixture()
        val denied = "wine: chdir to /data/data/com.termux/files/usr/tmp/.wine-10678/server-fe54-11a074 : Permission denied"
        val result = f.run(ScriptedStarter(healthyWine { listOf(denied) to 1 }))
        assertFalse(result.ok)
        assertTrue(result.message, "server folder" in result.message)
        assertFalse(File(f.setDir, "windroid-proot-no-seccomp").exists())
    }

    @Test fun selfTestRetriesWithoutSeccompAndRemembersWhatWorked() = runTest {
        val f = fixture()
        val starter = ScriptedStarter { spec ->
            if (spec.environment["PROOT_NO_SECCOMP"] == "1") healthyWine()(spec) else listOf("proot: ptrace: Operation not permitted") to 1
        }
        val result = f.run(starter)
        assertTrue(result.message, result.ok)
        assertTrue("without seccomp" in result.message)
        assertTrue(File(f.setDir, "windroid-proot-no-seccomp").isFile)
        assertEquals("1", HangoverRuntime(f.setDir).environment(f.workDir)["PROOT_NO_SECCOMP"])
    }
}
