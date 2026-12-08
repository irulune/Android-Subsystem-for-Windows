package io.github.irulune.windroid.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Builds the smallest header PeInspector will accept. */
fun fakePe(
    machine: Int = 0x8664,
    dll: Boolean = false,
    subsystem: Int = 2,
    dotNet: Boolean = false,
    pe32Plus: Boolean = true,
    trailer: String = "",
): ByteArray {
    val peOffset = 128
    val optionalSize = if (pe32Plus) 240 else 224
    val bytes = ByteArray(peOffset + 24 + optionalSize)
    val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    bytes[0] = 'M'.code.toByte()
    bytes[1] = 'Z'.code.toByte()
    buffer.putInt(0x3c, peOffset)
    buffer.putInt(peOffset, 0x4550)
    buffer.putShort(peOffset + 4, machine.toShort())
    buffer.putShort(peOffset + 20, optionalSize.toShort())
    buffer.putShort(peOffset + 22, (if (dll) 0x2002 else 0x0002).toShort())
    val optional = peOffset + 24
    buffer.putShort(optional, (if (pe32Plus) 0x20b else 0x10b).toShort())
    buffer.putShort(optional + 68, subsystem.toShort())
    val directories = optional + if (pe32Plus) 112 else 96
    buffer.putInt(directories - 4, 16)
    if (dotNet) buffer.putInt(directories + 14 * 8, 0x2000)
    return bytes + trailer.toByteArray(Charsets.ISO_8859_1)
}
