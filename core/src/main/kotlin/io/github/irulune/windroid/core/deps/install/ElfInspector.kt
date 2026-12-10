package io.github.irulune.windroid.core.deps.install

import java.io.File

data class ElfInfo(val is64Bit: Boolean, val machine: Int) {
    val isAarch64: Boolean get() = machine == EM_AARCH64

    companion object {
        const val EM_AARCH64 = 183
    }
}

object ElfInspector {
    /** Returns null when the file is not an ELF binary. Never trusts the file name. */
    fun inspect(file: File): ElfInfo? {
        val head = ByteArray(20)
        val read = try {
            file.inputStream().use { it.read(head) }
        } catch (e: java.io.IOException) {
            return null
        }
        if (read < 20) return null
        if (head[0] != 0x7f.toByte() || head[1] != 'E'.code.toByte() || head[2] != 'L'.code.toByte() || head[3] != 'F'.code.toByte()) {
            return null
        }
        val littleEndian = head[5].toInt() == 1
        val machine = if (littleEndian) {
            (head[18].toInt() and 0xff) or ((head[19].toInt() and 0xff) shl 8)
        } else {
            ((head[18].toInt() and 0xff) shl 8) or (head[19].toInt() and 0xff)
        }
        return ElfInfo(head[4].toInt() == 2, machine)
    }
}
