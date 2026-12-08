package io.github.irulune.windroid.core

import io.github.irulune.windroid.core.error.WinDroidError
import io.github.irulune.windroid.core.executable.CpuArch
import io.github.irulune.windroid.core.executable.ExecutableInfo
import io.github.irulune.windroid.core.executable.FileFormat
import io.github.irulune.windroid.core.hardware.GpuFamily
import io.github.irulune.windroid.core.hardware.HardwareProfile
import io.github.irulune.windroid.core.hardware.ThermalState
import io.github.irulune.windroid.core.input.DesktopInputEvent
import io.github.irulune.windroid.core.input.DesktopKey
import io.github.irulune.windroid.core.input.InputSource
import io.github.irulune.windroid.core.input.ModifierState
import io.github.irulune.windroid.core.model.AppCategory
import io.github.irulune.windroid.core.model.AppProfile
import io.github.irulune.windroid.core.model.ImportKind
import io.github.irulune.windroid.core.model.LaunchSettings
import io.github.irulune.windroid.core.model.StoredExecutable
import io.github.irulune.windroid.core.runtime.ComponentId
import io.github.irulune.windroid.core.runtime.ComponentState
import io.github.irulune.windroid.core.runtime.LaunchRequest
import io.github.irulune.windroid.core.runtime.LaunchResult
import io.github.irulune.windroid.core.runtime.ManagedProcessHandle
import io.github.irulune.windroid.core.runtime.ManagedWindowsRuntime
import io.github.irulune.windroid.core.runtime.RuntimeDirectoryLayout
import io.github.irulune.windroid.core.runtime.RuntimeProcessStarter
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RuntimeLifecycleTest {
    @get:Rule val folder = TemporaryFolder()

    private fun sampleProfile(exeFile: File) = AppProfile(
        id = "app-1",
        name = "Notepad++",
        category = AppCategory.DEVELOPMENT,
        kind = ImportKind.PROGRAM,
        executable = StoredExecutable(
            fileName = exeFile.name,
            relativePath = "apps/app-1/${exeFile.name}",
            sizeBytes = exeFile.length(),
            sha256 = "abc123",
            info = ExecutableInfo(FileFormat.PE, CpuArch.X86_64),
        ),
        launch = LaunchSettings(arguments = "--help", environment = mapOf("CUSTOM_VAR" to "1")),
        createdAtMillis = 100L,
    )

    private fun hardware() = HardwareProfile(
        deviceName = "MediaTek MT8781",
        androidRelease = "14",
        sdkLevel = 34,
        socName = "MT8781",
        isMediaTek = true,
        abis = listOf("arm64-v8a"),
        has32BitSupport = false,
        cpuCores = 8,
        maxCpuFrequencyMhz = 2200,
        cpuFeatures = emptySet(),
        totalRamBytes = 6_000_000_000L,
        availableRamBytes = 2_000_000_000L,
        freeStorageBytes = 20_000_000_000L,
        pageSizeBytes = 4096L,
        thermal = ThermalState.NORMAL,
        gpuName = "Mali-G57",
        gpuFamily = GpuFamily.MALI,
        vulkan = null,
    )

    @Test fun reportsUnavailableWhenWineAndBox64BinariesAreAbsent() = runTest {
        val root = folder.newFolder()
        val exe = File(root, "npp.exe").apply { writeBytes(fakePe()) }
        val layout = RuntimeDirectoryLayout(File(root, "runtime"))
        val runtime = ManagedWindowsRuntime(layout, hardwareProvider = ::hardware)

        val statuses = runtime.componentStatus()
        assertTrue(statuses.all { it.state is ComponentState.NotIntegrated })

        val result = runtime.launch(LaunchRequest(sampleProfile(exe), exe)) as LaunchResult.Failed
        assertTrue(result.error is WinDroidError.RuntimeUnavailable)
        assertTrue(result.error.detail!!.contains("Wine"))
        assertTrue(result.error.detail!!.contains("Box64"))
    }

    @Test fun launchesAndForwardsInputWhenRuntimeBinariesAreReady() = runTest {
        val root = folder.newFolder()
        val exe = File(root, "npp.exe").apply { writeBytes(fakePe()) }
        val layout = RuntimeDirectoryLayout(File(root, "runtime"))
        layout.wine64Bin.apply { parentFile!!.mkdirs(); writeText("#!/bin/sh\n"); setExecutable(true) }
        layout.box64Bin.apply { parentFile!!.mkdirs(); writeText("#!/bin/sh\n"); setExecutable(true) }
        File(layout.wineDir, "VERSION").writeText("9.0")

        val receivedInput = mutableListOf<String>()
        var destroyed = false
        val starter = RuntimeProcessStarter { spec, onLine ->
            assertTrue(spec.command.first().endsWith("box64"))
            assertEquals("1", spec.environment["BOX64_DYNAREC"])
            assertEquals("1", spec.environment["CUSTOM_VAR"])
            onLine("wine: starting session")
            object : ManagedProcessHandle {
                override val pid: Long = 42L
                override fun writeInputLine(line: String): Boolean {
                    receivedInput.add(line)
                    return true
                }
                override suspend fun awaitExit(): Int = 0
                override fun destroy() {
                    destroyed = true
                }
            }
        }

        val runtime = ManagedWindowsRuntime(layout, processStarter = starter, hardwareProvider = ::hardware)
        val statuses = runtime.componentStatus()
        assertEquals(ComponentState.Ready("9.0"), statuses.first { it.component == ComponentId.WINE }.state)

        val started = runtime.launch(LaunchRequest(sampleProfile(exe), exe)) as LaunchResult.Started
        runtime.onDesktopInput(
            DesktopInputEvent.KeyDown(
                DesktopKey.ENTER,
                ModifierState(),
                false,
                InputSource.PHYSICAL_KEYBOARD,
                10L,
            ),
        )
        assertEquals(listOf("KEY 1 65293 13"), receivedInput)
        assertEquals(1L, runtime.activeSession.value!!.forwardedEventsCount)
        assertEquals(listOf("wine: starting session"), runtime.activeSession.value!!.outputLines)
        assertEquals(0, started.session.awaitExit())
        started.session.stop()
        assertTrue(destroyed)
    }
}
