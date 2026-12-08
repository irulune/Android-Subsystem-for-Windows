package io.github.irulune.windroid.core.executable

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

sealed interface InspectionResult {
    data class Supported(val info: ExecutableInfo) : InspectionResult
    data class Rejected(val reason: String) : InspectionResult
}

/** Reads just enough of a PE or MSI file to know what it would need in order to run. */
object PeInspector {
    private const val MACHINE_I386 = 0x014c
    private const val MACHINE_AMD64 = 0x8664
    private const val MACHINE_ARMNT = 0x01c4
    private const val MACHINE_ARM64 = 0xaa64
    private const val FLAG_DLL = 0x2000
    private const val PE32 = 0x10b
    private const val PE32_PLUS = 0x20b
    private const val CLR_DIRECTORY = 14
    private const val INSTALLER_SCAN_BYTES = 1L shl 20

    private val OLE_MAGIC = intArrayOf(0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1)
        .map { it.toByte() }
        .toByteArray()

    fun inspect(file: File): InspectionResult = try {
        RandomAccessFile(file, "r").use { raf ->
            if (file.extension.equals("msi", ignoreCase = true)) inspectMsi(raf) else inspectPe(raf)
        }
    } catch (e: IOException) {
        InspectionResult.Rejected("The file could not be read: ${e.message}")
    }

    private fun inspectMsi(raf: RandomAccessFile): InspectionResult {
        val header = raf.readAt(0, OLE_MAGIC.size)
        return if (header != null && header.contentEquals(OLE_MAGIC)) {
            InspectionResult.Supported(ExecutableInfo(FileFormat.MSI, CpuArch.UNKNOWN))
        } else {
            InspectionResult.Rejected("This file is named .msi but is not a Windows Installer package.")
        }
    }

    private fun inspectPe(raf: RandomAccessFile): InspectionResult {
        val notPe = InspectionResult.Rejected("This is not a Windows executable.")
        val dos = raf.readAt(0, 64) ?: return notPe
        if (dos[0] != 'M'.code.toByte() || dos[1] != 'Z'.code.toByte()) return notPe

        val peOffset = dos.u32(0x3c)
        val coff = raf.readAt(peOffset, 24) ?: return notPe // "PE\0\0" + COFF header
        if (coff.u32(0) != 0x4550L) return notPe

        if (coff.u16(22) and FLAG_DLL != 0) {
            return InspectionResult.Rejected("This is a library (DLL), not an application.")
        }
        val optional = raf.readAt(peOffset + 24, coff.u16(20)) ?: return notPe
        if (optional.size < 70) return notPe
        val directories = when (optional.u16(0)) {
            PE32 -> 96
            PE32_PLUS -> 112
            else -> return notPe
        }
        val clr = directories + CLR_DIRECTORY * 8
        val isDotNet = optional.size >= clr + 8 &&
            optional.u32(directories - 4) > CLR_DIRECTORY &&
            optional.u32(clr) != 0L

        return InspectionResult.Supported(
            ExecutableInfo(
                format = FileFormat.PE,
                arch = when (coff.u16(4)) {
                    MACHINE_I386 -> CpuArch.X86
                    MACHINE_AMD64 -> CpuArch.X86_64
                    MACHINE_ARMNT -> CpuArch.ARM32
                    MACHINE_ARM64 -> CpuArch.ARM64
                    else -> CpuArch.UNKNOWN
                },
                subsystem = when (optional.u16(68)) {
                    2 -> Subsystem.GUI
                    3 -> Subsystem.CONSOLE
                    else -> Subsystem.OTHER
                },
                isDotNet = isDotNet,
                installerToolkit = detectInstaller(raf),
            ),
        )
    }

    /** Heuristic: common installer builders leave their name near the start of the file. */
    private fun detectInstaller(raf: RandomAccessFile): InstallerToolkit? {
        val head = raf.readAt(0, minOf(raf.length(), INSTALLER_SCAN_BYTES).toInt()) ?: return null
        val text = String(head, Charsets.ISO_8859_1)
        return when {
            "NullsoftInst" in text || "Nullsoft.NSIS" in text -> InstallerToolkit.NSIS
            "Inno Setup" in text -> InstallerToolkit.INNO_SETUP
            "InstallShield" in text -> InstallerToolkit.INSTALLSHIELD
            else -> null
        }
    }

    private fun RandomAccessFile.readAt(offset: Long, count: Int): ByteArray? {
        if (offset < 0 || count < 0 || offset + count > length()) return null
        seek(offset)
        return ByteArray(count).also { readFully(it) }
    }

    private fun ByteArray.u16(at: Int): Int =
        (this[at].toInt() and 0xff) or ((this[at + 1].toInt() and 0xff) shl 8)

    private fun ByteArray.u32(at: Int): Long = u16(at).toLong() or (u16(at + 2).toLong() shl 16)
}
