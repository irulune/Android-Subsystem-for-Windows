package io.github.irulune.windroid.core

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
import io.github.irulune.windroid.core.runtime.HangoverSelfTest
import io.github.irulune.windroid.core.runtime.LaunchRequest
import io.github.irulune.windroid.core.runtime.LaunchResult
import io.github.irulune.windroid.core.runtime.ManagedProcessHandle
import io.github.irulune.windroid.core.runtime.ManagedWindowsRuntime
import io.github.irulune.windroid.core.runtime.RuntimeDirectoryLayout
import io.github.irulune.windroid.core.runtime.RuntimeLaunchSpec
import io.github.irulune.windroid.core.runtime.RuntimeProcessStarter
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

private class FakeHandle(private val exit: Int?, private val onDestroy: () -> Unit = {}) : ManagedProcessHandle {
    override val pid: Long? = 42L

    override fun writeInputLine(line: String): Boolean = true

    override suspend fun awaitExit(): Int = exit ?: CompletableDeferred<Int>().await()

    override fun destroy() = onDestroy()
}

private class ScriptedStarter(
    private val lines: List<String> = emptyList(),
    private val exit: Int? = 0,
    private val failToStart: Boolean = false,
) : RuntimeProcessStarter {
    var spec: RuntimeLaunchSpec? = null
    var destroyed = false

    override fun start(spec: RuntimeLaunchSpec, onOutputLine: (String) -> Unit): ManagedProcessHandle {
        if (failToStart) throw IOException("exec failed")
        this.spec = spec
        lines.forEach(onOutputLine)
        return FakeHandle(exit) { destroyed = true }
    }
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

    /** Creates an automatic set and points the layout at it. */
    private fun activate(layout: RuntimeDirectoryLayout, id: String = "set-a", executable: Boolean = true): File {
        val setDir = File(layout.setsDir, id)
        val wine = File(setDir, "opt/hangover-wine/bin/wine")
        wine.parentFile.mkdirs()
        wine.writeText("elf")
        if (executable) wine.setExecutable(true, false)
        File(layout.rootDir, "active-set").writeText(id)
        return setDir
    }

    private fun addManualFiles(layout: RuntimeDirectoryLayout) {
        listOf(layout.box64Bin, layout.wine64Bin).forEach {
            it.parentFile.mkdirs()
            it.writeText("manual")
            it.setExecutable(true, false)
        }
    }

    @Test fun launchesHangoverWineDirectlyWithoutBox64() {
        val l = layout()
        val set = activate(l)
        val file = exe()
        val spec = WineEnvironmentBuilder.build(profile(file), file, l, hardware(), null, null)
        assertEquals(File(set, "opt/hangover-wine/bin/wine").absolutePath, spec.command.first())
        assertEquals(file.absolutePath, spec.command[1])
        assertEquals("--help", spec.command[2])
        assertTrue(spec.command.none { it.contains("box64") })
        assertTrue(spec.environment.keys.none { it.startsWith("BOX64_") })
        assertTrue(spec.environment.getValue("LD_LIBRARY_PATH").startsWith(File(set, "lib").absolutePath))
        assertEquals("1", spec.environment["CUSTOM_VAR"])
    }

    @Test fun installersAlsoRunThroughTheActiveSet() {
        val l = layout()
        val set = activate(l)
        val file = exe()
        val spec = WineEnvironmentBuilder.buildInstaller(profile(file), file, l, hardware(), null, null)
        assertEquals(File(set, "opt/hangover-wine/bin/wine").absolutePath, spec.command.first())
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
    }

    @Test fun switchingBetweenAutomaticAndManualLosesNothing() {
        val l = layout()
        addManualFiles(l)
        val set = activate(l)
        val registry = DependencyRegistry(l.rootDir)
        registry.addSet(InstalledSet("set-a", "HANGOVER", 1L, emptyList(), emptyList(), 0L))
        registry.activate("set-a")
        val file = exe()
        assertTrue(WineEnvironmentBuilder.build(profile(file), file, l, hardware(), null, null).command[0].contains("hangover-wine"))
        registry.deactivate()
        assertEquals(l.box64Bin.absolutePath, WineEnvironmentBuilder.build(profile(file), file, l, hardware(), null, null).command[0])
        assertTrue(l.wine64Bin.isFile && File(set, "opt/hangover-wine/bin/wine").isFile)
        registry.activate("set-a")
        assertTrue(WineEnvironmentBuilder.build(profile(file), file, l, hardware(), null, null).command[0].contains("hangover-wine"))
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
        val starter = ScriptedStarter()
        val runtime = ManagedWindowsRuntime(layout = l, processStarter = starter, hardwareProvider = { hardware() })
        val file = exe()
        val result = runtime.launch(LaunchRequest(profile(file), file))
        assertTrue(result.toString(), result is LaunchResult.Started)
        assertEquals(File(set, "opt/hangover-wine/bin/wine").absolutePath, starter.spec!!.command.first())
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

    private suspend fun selfTest(starter: ScriptedStarter, usable: Boolean = true): io.github.irulune.windroid.core.deps.SelfTestResult {
        val l = layout()
        val set = activate(l, executable = usable)
        return HangoverSelfTest(starter, folder.newFolder(), timeoutMs = 30_000)
            .run(set, InstalledSet("set-a", "HANGOVER", 1L, emptyList(), emptyList(), 0L))
    }

    @Test fun selfTestPassesWhenWineReportsItsVersion() = runTest {
        val starter = ScriptedStarter(lines = listOf("wine-11.16 (Hangover 11.16)"), exit = 0)
        val result = selfTest(starter)
        assertTrue(result.message, result.ok)
        assertEquals(listOf(starter.spec!!.command.first(), "--version"), starter.spec!!.command)
        assertTrue(starter.spec!!.environment.containsKey("LD_LIBRARY_PATH"))
    }

    @Test fun selfTestFailsClearlyWhenWineMisbehaves() = runTest {
        assertFalse(selfTest(ScriptedStarter(lines = listOf("wine-11.16"), exit = 1)).ok)
        assertFalse(selfTest(ScriptedStarter(lines = listOf("CANNOT LINK EXECUTABLE: library libc++_shared.so not found"), exit = 0)).ok)
        assertTrue("could not be started" in selfTest(ScriptedStarter(failToStart = true)).message)
        assertTrue("missing or not executable" in selfTest(ScriptedStarter(), usable = false).message)
    }

    @Test fun selfTestGivesUpWhenWineNeverAnswers() = runTest {
        val starter = ScriptedStarter(exit = null)
        val result = selfTest(starter)
        assertFalse(result.ok)
        assertTrue(starter.destroyed)
        assertTrue("30 seconds" in result.message)
    }
}
