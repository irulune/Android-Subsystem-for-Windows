package io.github.irulune.windroid.core

import io.github.irulune.windroid.core.executable.CpuArch
import io.github.irulune.windroid.core.executable.FileFormat
import io.github.irulune.windroid.core.executable.InspectionResult
import io.github.irulune.windroid.core.executable.InstallerToolkit
import io.github.irulune.windroid.core.executable.PeInspector
import io.github.irulune.windroid.core.executable.Subsystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PeInspectorTest {
    @get:Rule val folder = TemporaryFolder()

    private fun inspect(name: String, bytes: ByteArray) =
        PeInspector.inspect(folder.newFile(name).apply { writeBytes(bytes) })

    private fun info(bytes: ByteArray) = (inspect("a.exe", bytes) as InspectionResult.Supported).info

    @Test fun readsA64BitWindowedProgram() {
        val info = info(fakePe())
        assertEquals(CpuArch.X86_64, info.arch)
        assertEquals(Subsystem.GUI, info.subsystem)
        assertEquals(false, info.isDotNet)
    }

    @Test fun readsA32BitDotNetConsoleProgram() {
        val info = info(fakePe(machine = 0x14c, subsystem = 3, dotNet = true, pe32Plus = false))
        assertEquals(CpuArch.X86, info.arch)
        assertEquals(Subsystem.CONSOLE, info.subsystem)
        assertEquals(true, info.isDotNet)
    }

    @Test fun detectsAnNsisInstaller() {
        assertEquals(InstallerToolkit.NSIS, info(fakePe(trailer = "NullsoftInst")).installerToolkit)
    }

    @Test fun rejectsLibrariesTextAndTruncatedFiles() {
        assertTrue(inspect("lib.exe", fakePe(dll = true)) is InspectionResult.Rejected)
        assertTrue(inspect("text.exe", "hello".toByteArray()) is InspectionResult.Rejected)
        assertTrue(inspect("cut.exe", fakePe().copyOf(140)) is InspectionResult.Rejected)
    }

    @Test fun checksTheMsiSignature() {
        val magic = intArrayOf(0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1).map { it.toByte() }
        val real = inspect("real.msi", magic.toByteArray() + ByteArray(64))
        assertEquals(FileFormat.MSI, (real as InspectionResult.Supported).info.format)
        assertTrue(inspect("fake.msi", fakePe()) is InspectionResult.Rejected)
    }
}
