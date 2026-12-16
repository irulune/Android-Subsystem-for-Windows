package io.github.irulune.windroid.core.deps.install

import io.github.irulune.windroid.core.deps.archive.ArchiveFormatException
import io.github.irulune.windroid.core.deps.archive.DebArchive
import io.github.irulune.windroid.core.deps.archive.TarEntry
import io.github.irulune.windroid.core.deps.archive.TarReader
import io.github.irulune.windroid.core.deps.archive.TarType
import io.github.irulune.windroid.core.deps.archive.UnsafeArchiveException
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardOpenOption

data class ExtractLimits(
    val maxFileBytes: Long = 1L shl 30,
    val maxTotalBytes: Long = 8L shl 30,
    val maxEntries: Int = 500_000,
)

data class ExtractReport(val files: Int, val symlinks: Int, val bytes: Long, val skipped: Int)

private val NUL: Char = Char(0)

/**
 * Unpacks the `.deb` files of a Termux-style repository into one relocatable prefix.
 *
 * Every entry is checked before anything is written: names may not climb out of the target,
 * nothing may be written through a link that leaves the target, links may only point inside the
 * target (or at a few Android system folders), and special files are refused.
 */
class PrefixExtractor(
    root: File,
    private val archivePrefix: String = TERMUX_PREFIX,
    private val limits: ExtractLimits = ExtractLimits(),
    private val excluded: List<String> = DEFAULT_EXCLUDES,
) {
    private val rootPath: Path = run {
        root.mkdirs()
        root.toPath().toRealPath()
    }
    private val prefixParts = archivePrefix.split('/').filter { it.isNotEmpty() }
    private var entries = 0
    private var totalBytes = 0L

    fun extractDeb(deb: InputStream, onBytes: (Long) -> Unit = {}): ExtractReport {
        var files = 0
        var links = 0
        var skipped = 0
        DebArchive.readData(deb) { tar ->
            TarReader.read(tar) { entry, data ->
                if (++entries > limits.maxEntries) throw UnsafeArchiveException("The package has too many entries")
                val parts = normalize(entry.path)
                val inner = innerParts(parts, entry)
                if (inner == null || inner.isEmpty() || isExcluded(inner)) {
                    skipped++
                    return@read
                }
                when (entry.type) {
                    TarType.DIRECTORY -> ensureDirectory(inner)
                    TarType.FILE -> {
                        writeFile(inner, entry, data, onBytes)
                        files++
                    }
                    TarType.SYMLINK -> {
                        writeSymlink(inner, entry.linkTarget ?: throw ArchiveFormatException("Symlink without a target"))
                        links++
                    }
                    TarType.HARDLINK -> {
                        copyHardLink(inner, entry.linkTarget ?: throw ArchiveFormatException("Hard link without a target"))
                        files++
                    }
                    TarType.OTHER -> throw UnsafeArchiveException("Special file in package: ${entry.path}")
                }
            }
        }
        return ExtractReport(files, links, totalBytes, skipped)
    }

    private fun normalize(path: String): List<String> {
        if (path.indexOf(NUL) >= 0 || path.indexOf('\\') >= 0) {
            throw UnsafeArchiveException("Unsafe characters in entry name")
        }
        val parts = path.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.any { it == ".." }) throw UnsafeArchiveException("Entry name climbs out of the package: $path")
        if (parts.size > 128 || path.length > 4096) throw UnsafeArchiveException("Entry name is too long")
        return parts
    }

    /** Parts below the archive prefix, or null for harmless entries above it. */
    private fun innerParts(parts: List<String>, entry: TarEntry): List<String>? {
        if (parts.size >= prefixParts.size && parts.subList(0, prefixParts.size) == prefixParts) {
            return parts.subList(prefixParts.size, parts.size)
        }
        val aboveOnly = entry.type == TarType.DIRECTORY && parts.size < prefixParts.size &&
            parts == prefixParts.subList(0, parts.size)
        if (aboveOnly || parts.isEmpty()) return null
        throw UnsafeArchiveException("Package writes outside $archivePrefix: ${entry.path}")
    }

    private fun isExcluded(inner: List<String>): Boolean {
        val joined = inner.joinToString("/")
        if (joined.startsWith("share/doc/") && inner.last() == "copyright") return false // keep license notices
        if (excluded.any { joined == it.trimEnd('/') || joined.startsWith(it) }) return true
        return joined.endsWith(".a") || joined.endsWith(".la")
    }

    /** Walks down from the root, creating folders, and refuses to leave the root through a link. */
    private fun parentOf(parts: List<String>): Path {
        var current = rootPath
        for (i in 0 until parts.size - 1) {
            current = current.resolve(parts[i])
            if (Files.isSymbolicLink(current)) {
                val real = try {
                    current.toRealPath()
                } catch (e: java.io.IOException) {
                    throw UnsafeArchiveException("Entry goes through a broken link: ${parts.take(i + 1).joinToString("/")}")
                }
                if (!real.startsWith(rootPath) || !Files.isDirectory(real)) {
                    throw UnsafeArchiveException("Entry goes through a link that leaves the package: ${parts.take(i + 1).joinToString("/")}")
                }
                current = real
            } else if (!Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectory(current)
            } else if (!Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
                throw UnsafeArchiveException("A file is in the way of folder ${parts.take(i + 1).joinToString("/")}")
            }
        }
        return current
    }

    private fun ensureDirectory(parts: List<String>) {
        val parent = parentOf(parts)
        val dir = parent.resolve(parts.last())
        if (Files.isSymbolicLink(dir)) return // a link to a folder stands in for it
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectory(dir)
        } else if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            throw UnsafeArchiveException("A file is in the way of folder ${parts.joinToString("/")}")
        }
    }

    private fun clearTarget(target: Path, parts: List<String>) {
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
                throw UnsafeArchiveException("A folder is in the way of ${parts.joinToString("/")}")
            }
            Files.delete(target) // removes a file or the link itself, never what a link points to
        }
    }

    private fun writeFile(parts: List<String>, entry: TarEntry, data: InputStream, onBytes: (Long) -> Unit) {
        if (entry.size > limits.maxFileBytes) {
            throw UnsafeArchiveException("${parts.joinToString("/")} is larger than the allowed file size")
        }
        if (totalBytes + entry.size > limits.maxTotalBytes) {
            throw UnsafeArchiveException("The package unpacks to more than the allowed total size")
        }
        val target = parentOf(parts).resolve(parts.last())
        clearTarget(target, parts)
        Files.newOutputStream(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { out ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val n = data.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                totalBytes += n
                onBytes(n.toLong())
            }
        }
        val file = target.toFile()
        file.setReadable(true, false)
        file.setWritable(true, true)
        if (entry.mode and 0b001_001_001 != 0) file.setExecutable(true, false)
    }

    private fun copyHardLink(parts: List<String>, rawTarget: String) {
        val sourceParts = normalize(rawTarget)
        val inner = innerParts(sourceParts, TarEntry(rawTarget, TarType.FILE, 0, 0, null))
            ?: throw UnsafeArchiveException("Hard link points outside the package")
        val source = parentOf(inner).resolve(inner.last())
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
            throw UnsafeArchiveException("Hard link target is not a file: $rawTarget")
        }
        val target = parentOf(parts).resolve(parts.last())
        clearTarget(target, parts)
        Files.copy(source, target)
    }

    private fun writeSymlink(parts: List<String>, rawTarget: String) {
        val linkDir = Paths.get("", *parts.dropLast(1).toTypedArray())
        val target = rewriteTarget(linkDir, rawTarget)
        val link = parentOf(parts).resolve(parts.last())
        clearTarget(link, parts)
        Files.createSymbolicLink(link, Paths.get(target))
    }

    private fun rewriteTarget(linkDir: Path, raw: String): String {
        if (raw.isEmpty() || raw.indexOf(NUL) >= 0) throw UnsafeArchiveException("Empty link target")
        val absolutePrefix = "/$archivePrefix"
        if (raw == absolutePrefix || raw.startsWith("$absolutePrefix/")) {
            // Termux's absolute prefix becomes a link relative to this link's folder.
            val below = raw.removePrefix(absolutePrefix).split('/').filter { it.isNotEmpty() && it != "." }
            if (below.any { it == ".." }) throw UnsafeArchiveException("Link target climbs out of the package: $raw")
            val destination = Paths.get("", *below.toTypedArray())
            val relative = linkDir.relativize(destination).toString().ifEmpty { "." }
            return relative.replace(File.separatorChar, '/')
        }
        if (raw.startsWith("/")) {
            val allowed = SYSTEM_LINK_PREFIXES.any { raw.startsWith(it) }
            if (!allowed || raw.split('/').any { it == ".." }) {
                throw UnsafeArchiveException("Link points outside the package: $raw")
            }
            return raw
        }
        val resolved = linkDir.resolve(raw).normalize()
        if (resolved.startsWith("..")) {
            throw UnsafeArchiveException("Link climbs out of the package: $raw")
        }
        return raw
    }

    companion object {
        const val TERMUX_PREFIX = "data/data/com.termux/files/usr"

        /** Android's own libraries, which a package may legitimately link to. */
        val SYSTEM_LINK_PREFIXES = listOf("/system/", "/vendor/", "/apex/")

        val DEFAULT_EXCLUDES = listOf(
            "include/",
            "share/man/",
            "share/doc/",
            "share/info/",
            "share/bash-completion/",
            "share/zsh/",
            "share/aclocal/",
            "lib/pkgconfig/",
            "lib/cmake/",
            "share/pkgconfig/",
        )
    }
}
