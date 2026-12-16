package io.github.irulune.windroid.core.deps

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream

class TarItem(
    val path: String,
    val type: Char,
    val data: ByteArray = ByteArray(0),
    val mode: Int = 420,
    val link: String = "",
)

/** Builds small `.deb` files, including hostile ones, for tests. */
object TestDeb {
    const val P = "./data/data/com.termux/files/usr/"

    fun file(path: String, text: String, mode: Int = 420) = TarItem(path, '0', text.toByteArray(), mode)

    fun dir(path: String) = TarItem(path, '5', mode = 493)

    fun symlink(path: String, target: String) = TarItem(path, '2', link = target, mode = 511)

    fun hardlink(path: String, target: String) = TarItem(path, '1', link = target)

    fun special(path: String) = TarItem(path, '3')

    fun tar(items: List<TarItem>, badChecksum: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        for (item in items) {
            val name = item.path.toByteArray()
            if (name.size > 100) {
                out.write(header("././@LongLink", 'L', name.size + 1, 420, "", false))
                out.write(name)
                out.write(0)
                pad(out, name.size + 1)
            }
            out.write(header(item.path, item.type, item.data.size, item.mode, item.link, badChecksum))
            out.write(item.data)
            pad(out, item.data.size)
        }
        out.write(ByteArray(1024))
        return out.toByteArray()
    }

    fun deb(items: List<TarItem>, compression: String = "xz", rawTar: ByteArray? = null): ByteArray {
        val tar = rawTar ?: tar(items)
        val (name, data) = when (compression) {
            "xz" -> "data.tar.xz" to xz(tar)
            "gz" -> "data.tar.gz" to gz(tar)
            "zst" -> "data.tar.zst" to tar
            else -> "data.tar" to tar
        }
        return ar(
            listOf(
                "debian-binary" to "2.0\n".toByteArray(),
                "control.tar.xz" to xz(tar(emptyList())),
                name to data,
            ),
        )
    }

    fun ar(members: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("!<arch>\n".toByteArray())
        for ((name, data) in members) {
            val header = (name + "/").padEnd(16) + "0".padEnd(12) + "0".padEnd(6) + "0".padEnd(6) +
                "100644".padEnd(8) + data.size.toString().padEnd(10) + "`\n"
            out.write(header.toByteArray())
            out.write(data)
            if (data.size % 2 == 1) out.write('\n'.code)
        }
        return out.toByteArray()
    }

    fun xz(data: ByteArray): ByteArray = ByteArrayOutputStream().also { sink ->
        XZOutputStream(sink, LZMA2Options(1)).use { it.write(data) }
    }.toByteArray()

    fun gz(data: ByteArray): ByteArray = ByteArrayOutputStream().also { sink ->
        GZIPOutputStream(sink).use { it.write(data) }
    }.toByteArray()

    private fun pad(out: ByteArrayOutputStream, size: Int) {
        val rest = size % 512
        if (rest != 0) out.write(ByteArray(512 - rest))
    }

    private fun header(name: String, type: Char, size: Int, mode: Int, link: String, badChecksum: Boolean): ByteArray {
        val h = ByteArray(512)
        fun put(offset: Int, bytes: ByteArray, max: Int) = System.arraycopy(bytes, 0, h, offset, minOf(bytes.size, max))
        fun octal(value: Long, digits: Int) = value.toString(8).padStart(digits, '0').toByteArray()
        put(0, name.toByteArray(), 100)
        put(100, octal(mode.toLong(), 7), 7)
        put(108, octal(0, 7), 7)
        put(116, octal(0, 7), 7)
        put(124, octal(size.toLong(), 11), 11)
        put(136, octal(0, 11), 11)
        h[156] = type.code.toByte()
        put(157, link.toByteArray(), 100)
        put(257, "ustar".toByteArray(), 5)
        put(263, "00".toByteArray(), 2)
        for (i in 148..155) h[i] = 0x20
        val sum = h.sumOf { it.toInt() and 0xff } + if (badChecksum) 1 else 0
        put(148, octal(sum.toLong(), 6), 6)
        h[154] = 0
        h[155] = 0x20
        return h
    }
}
