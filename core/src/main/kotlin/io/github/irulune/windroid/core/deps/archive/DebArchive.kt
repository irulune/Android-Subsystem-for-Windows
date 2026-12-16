package io.github.irulune.windroid.core.deps.archive

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream
import org.tukaani.xz.XZInputStream

/** The file is damaged or is not the kind of archive that was expected. */
class ArchiveFormatException(message: String) : IOException(message)

/** The archive would write somewhere it must not, or is bigger than the allowed limits. */
class UnsafeArchiveException(message: String) : IOException(message)

internal val NUL: Char = Char(0)

internal fun InputStream.skipFully(count: Long) {
    var left = count
    while (left > 0) {
        val skipped = skip(left)
        if (skipped > 0) {
            left -= skipped
        } else {
            if (read() < 0) throw ArchiveFormatException("Unexpected end of archive")
            left--
        }
    }
}

/** Fills [buffer] and returns how many bytes were read; fewer than its size only at the end of the stream. */
internal fun InputStream.readUpTo(buffer: ByteArray): Int {
    var total = 0
    while (total < buffer.size) {
        val n = read(buffer, total, buffer.size - total)
        if (n < 0) break
        total += n
    }
    return total
}

/** Reads at most the given number of bytes from [source]; [drain] discards the unread rest. */
internal class BoundedInputStream(private val source: InputStream, private var remaining: Long) : InputStream() {
    override fun read(): Int {
        if (remaining <= 0) return -1
        val b = source.read()
        if (b < 0) throw ArchiveFormatException("Unexpected end of archive")
        remaining--
        return b
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (remaining <= 0) return -1
        val n = source.read(buffer, offset, minOf(length.toLong(), remaining).toInt())
        if (n < 0) throw ArchiveFormatException("Unexpected end of archive")
        remaining -= n
        return n
    }

    fun drain() {
        if (remaining > 0) {
            source.skipFully(remaining)
            remaining = 0
        }
    }
}

object DebArchive {
    private const val AR_MAGIC = "!<arch>\n"
    private const val AR_HEADER = 60

    /**
     * Opens the `data.tar.*` member of a `.deb` and hands the decompressed tar stream to [onTar].
     * Nothing is held in memory beyond the decompressor's window.
     */
    fun readData(deb: InputStream, onTar: (InputStream) -> Unit) {
        val magic = ByteArray(AR_MAGIC.length)
        if (deb.readUpTo(magic) != magic.size || String(magic, Charsets.ISO_8859_1) != AR_MAGIC) {
            throw ArchiveFormatException("This is not a Debian package")
        }
        val header = ByteArray(AR_HEADER)
        var first = true
        while (true) {
            val read = deb.readUpTo(header)
            if (read == 0) throw ArchiveFormatException("The package has no data member")
            if (read < AR_HEADER) throw ArchiveFormatException("Truncated package header")
            if (header[58] != '`'.code.toByte() || header[59] != '\n'.code.toByte()) {
                throw ArchiveFormatException("Corrupt package member header")
            }
            val name = String(header, 0, 16, Charsets.ISO_8859_1).trim().removeSuffix("/")
            val size = String(header, 48, 10, Charsets.ISO_8859_1).trim().toLongOrNull()
                ?: throw ArchiveFormatException("Corrupt package member size")
            if (size < 0) throw ArchiveFormatException("Corrupt package member size")
            val padding = size and 1L
            if (first) {
                if (name != "debian-binary") throw ArchiveFormatException("This is not a Debian package")
                first = false
            }
            val member = BoundedInputStream(deb, size)
            if (name.startsWith("data.tar")) {
                onTar(decompress(name, member))
                member.drain()
                return
            }
            member.drain()
            deb.skipFully(padding)
        }
    }

    private fun decompress(name: String, input: InputStream): InputStream = when {
        name == "data.tar" -> input
        name.endsWith(".xz") -> XZInputStream(input, 128 * 1024) // 128 MiB dictionary limit
        name.endsWith(".gz") -> GZIPInputStream(input)
        else -> throw ArchiveFormatException("Unsupported package compression: $name")
    }
}

enum class TarType { FILE, DIRECTORY, SYMLINK, HARDLINK, OTHER }

class TarEntry(
    val path: String,
    val type: TarType,
    val mode: Int,
    val size: Long,
    val linkTarget: String?,
)

/** A forward-only tar reader for ustar, GNU long names and PAX headers. */
object TarReader {
    private const val BLOCK = 512
    private const val MAX_NAME = 4096
    private const val MAX_PAX = 64 * 1024

    fun read(input: InputStream, onEntry: (TarEntry, InputStream) -> Unit) {
        val header = ByteArray(BLOCK)
        var longName: String? = null
        var longLink: String? = null
        var pax: Map<String, String> = emptyMap()
        while (true) {
            val n = input.readUpTo(header)
            if (n == 0) return
            if (n < BLOCK) throw ArchiveFormatException("Truncated tar header")
            if (header.all { it == 0.toByte() }) return
            verifyChecksum(header)

            val flag = header[156].toInt().toChar()
            var size = number(header, 124, 12)
            if (size < 0) throw ArchiveFormatException("Corrupt tar entry size")
            val padding = (BLOCK - size % BLOCK) % BLOCK

            when (flag) {
                'L', 'K' -> {
                    val text = cString(readSmall(input, size, MAX_NAME), 0, size.toInt())
                    input.skipFully(padding)
                    if (flag == 'L') longName = text else longLink = text
                    continue
                }
                'x' -> {
                    pax = parsePax(readSmall(input, size, MAX_PAX))
                    input.skipFully(padding)
                    continue
                }
                'g' -> {
                    input.skipFully(size + padding)
                    continue
                }
            }

            val path = longName ?: pax["path"] ?: ustarName(header)
            val link = (longLink ?: pax["linkpath"] ?: cString(header, 157, 100)).ifEmpty { null }
            pax["size"]?.toLongOrNull()?.let { size = it }
            longName = null
            longLink = null
            pax = emptyMap()
            val type = when (flag) {
                '0', NUL, '7' -> TarType.FILE
                '1' -> TarType.HARDLINK
                '2' -> TarType.SYMLINK
                '5' -> TarType.DIRECTORY
                else -> TarType.OTHER
            }
            val mode = number(header, 100, 8).toInt() and 0xfff
            val entrySize = if (type == TarType.FILE) size else 0L
            val entryPadding = (BLOCK - entrySize % BLOCK) % BLOCK
            val entry = TarEntry(path, type, mode, entrySize, link)
            if (type == TarType.FILE) {
                val data = BoundedInputStream(input, size)
                onEntry(entry, data)
                data.drain()
                input.skipFully(entryPadding)
            } else {
                onEntry(entry, EMPTY)
                input.skipFully(size + padding)
            }
        }
    }

    private val EMPTY = object : InputStream() {
        override fun read(): Int = -1
    }

    private fun readSmall(input: InputStream, size: Long, max: Int): ByteArray {
        if (size > max) throw ArchiveFormatException("Oversized tar metadata record")
        val data = ByteArray(size.toInt())
        if (input.readUpTo(data) != data.size) throw EOFException("Truncated tar metadata")
        return data
    }

    private fun verifyChecksum(header: ByteArray) {
        var sum = 0L
        for (i in header.indices) sum += if (i in 148..155) 0x20 else (header[i].toInt() and 0xff)
        val stored = number(header, 148, 8)
        if (sum != stored) throw ArchiveFormatException("Corrupt tar header (checksum mismatch)")
    }

    private fun cString(bytes: ByteArray, offset: Int, length: Int): String {
        var end = offset
        while (end < offset + length && end < bytes.size && bytes[end] != 0.toByte()) end++
        return String(bytes, offset, end - offset, Charsets.UTF_8)
    }

    private fun ustarName(header: ByteArray): String {
        val name = cString(header, 0, 100)
        val isUstar = String(header, 257, 5, Charsets.ISO_8859_1) == "ustar"
        val prefix = if (isUstar) cString(header, 345, 155) else ""
        return if (prefix.isEmpty()) name else "$prefix/$name"
    }

    private fun number(header: ByteArray, offset: Int, length: Int): Long {
        if (header[offset].toInt() and 0x80 != 0) {
            var value = (header[offset].toInt() and 0x7f).toLong()
            for (i in 1 until length) {
                if (value > (Long.MAX_VALUE shr 8)) throw ArchiveFormatException("Tar number out of range")
                value = (value shl 8) or (header[offset + i].toLong() and 0xff)
            }
            return value
        }
        val text = String(header, offset, length, Charsets.ISO_8859_1).trim { it == ' ' || it == NUL }
        if (text.isEmpty()) return 0
        return text.toLongOrNull(8) ?: throw ArchiveFormatException("Corrupt tar number")
    }

    private fun parsePax(data: ByteArray): Map<String, String> {
        val out = HashMap<String, String>()
        var pos = 0
        while (pos < data.size) {
            val space = (pos until data.size).firstOrNull { data[it] == ' '.code.toByte() } ?: break
            val length = String(data, pos, space - pos, Charsets.ISO_8859_1).toIntOrNull() ?: break
            if (length <= 0 || pos + length > data.size) break
            val record = String(data, space + 1, pos + length - space - 2, Charsets.UTF_8) // minus space and newline
            val eq = record.indexOf('=')
            if (eq > 0) out[record.substring(0, eq)] = record.substring(eq + 1)
            pos += length
        }
        return out
    }
}
