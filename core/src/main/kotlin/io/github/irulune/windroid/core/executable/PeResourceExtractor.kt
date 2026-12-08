package io.github.irulune.windroid.core.executable

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile

data class ExtractedIconResult(
    val hasIconResource: Boolean,
    val extractedFile: File? = null,
    val format: String? = null,
)

/**
 * Pure-Kotlin PE `.rsrc` resource reader for detecting embedded `RT_GROUP_ICON` / `RT_ICON`
 * entries and extracting PNG- or DIB-encoded Windows application icons when present.
 */
object PeResourceExtractor {
    private const val PE32 = 0x10b
    private const val PE32_PLUS = 0x20b
    private const val RESOURCE_DIR_INDEX = 2
    private const val RT_ICON = 3L
    private val PNG_MAGIC = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())

    private data class PeSection(
        val virtualAddress: Long,
        val virtualSize: Long,
        val rawPointer: Long,
        val rawSize: Long,
    )

    private data class ResourceEntry(
        val id: Long,
        val isSubdir: Boolean,
        val offsetToDataOrDir: Long,
    )

    private data class LocatedResource(
        val rva: Long,
        val size: Long,
    )

    fun hasIconResource(exeFile: File): Boolean = extractBestIconBytes(exeFile) != null

    /**
     * Attempts to extract the highest-quality PNG icon frame (or valid `.ico` payload) from [exeFile].
     * Returns metadata describing whether icon resources exist even if extraction skips non-standard formats.
     */
    fun extractIcon(exeFile: File, targetDir: File, baseName: String = "icon"): ExtractedIconResult {
        val payload = extractBestIconBytes(exeFile) ?: return ExtractedIconResult(hasIconResource = false)
        targetDir.mkdirs()
        val isPng = payload.size >= 4 && payload.copyOfRange(0, 4).contentEquals(PNG_MAGIC)
        val ext = if (isPng) "png" else "ico"
        val outFile = File(targetDir, "$baseName.$ext")
        return runCatching {
            outFile.writeBytes(payload)
            ExtractedIconResult(hasIconResource = true, extractedFile = outFile, format = ext)
        }.getOrDefault(ExtractedIconResult(hasIconResource = true))
    }

    internal fun extractBestIconBytes(exeFile: File): ByteArray? = runCatching {
        if (!exeFile.isFile || exeFile.length() < 64) return null
        RandomAccessFile(exeFile, "r").use { raf ->
            val dos = raf.readAt(0, 64) ?: return null
            if (dos[0] != 'M'.code.toByte() || dos[1] != 'Z'.code.toByte()) return null
            val peOffset = dos.u32(0x3c)
            val coff = raf.readAt(peOffset, 24) ?: return null
            if (coff.u32(0) != 0x4550L) return null

            val numberOfSections = coff.u16(6)
            val optionalHeaderSize = coff.u16(20)
            val optional = raf.readAt(peOffset + 24, optionalHeaderSize) ?: return null
            if (optional.size < 96) return null

            val dataDirStart = when (optional.u16(0)) {
                PE32 -> 96
                PE32_PLUS -> 112
                else -> return null
            }
            val numDirs = optional.u32(dataDirStart - 4)
            if (numDirs <= RESOURCE_DIR_INDEX || optional.size < dataDirStart + (RESOURCE_DIR_INDEX + 1) * 8) {
                return null
            }
            val rsrcRva = optional.u32(dataDirStart + RESOURCE_DIR_INDEX * 8)
            val rsrcSize = optional.u32(dataDirStart + RESOURCE_DIR_INDEX * 8 + 4)
            if (rsrcRva == 0L || rsrcSize == 0L) return null

            val sectionTableOffset = peOffset + 24 + optionalHeaderSize
            val sections = (0 until minOf(numberOfSections, 96)).mapNotNull { idx ->
                val sec = raf.readAt(sectionTableOffset + idx * 40L, 40) ?: return@mapNotNull null
                PeSection(
                    virtualAddress = sec.u32(12),
                    virtualSize = sec.u32(8),
                    rawPointer = sec.u32(20),
                    rawSize = sec.u32(16),
                )
            }

            val rsrcBaseOffset = rvaToOffset(rsrcRva, sections) ?: return null
            val rootEntries = readDirectory(raf, rsrcBaseOffset, rsrcBaseOffset)

            // Collect RT_ICON leaves: map iconId -> (rva, size)
            val iconMap = LinkedHashMap<Long, LocatedResource>()
            val iconTypeDir = rootEntries.firstOrNull { it.isSubdir && it.id == RT_ICON }
            if (iconTypeDir != null) {
                val idEntries = readDirectory(raf, rsrcBaseOffset, rsrcBaseOffset + iconTypeDir.offsetToDataOrDir)
                for (idEntry in idEntries) {
                    val dataLoc = readFirstLeaf(raf, rsrcBaseOffset, idEntry, sections) ?: continue
                    iconMap[idEntry.id] = dataLoc
                }
            }

            if (iconMap.isEmpty()) {
                return null
            }

            // Prefer PNG frames inside RT_ICON (used for high-res Windows Vista+ icons) so Android decodes natively.
            val candidates = iconMap.values.mapNotNull { loc ->
                val off = rvaToOffset(loc.rva, sections) ?: return@mapNotNull null
                val len = loc.size.coerceIn(0L, 512L * 1024L).toInt()
                if (len < 16) return@mapNotNull null
                raf.readAt(off, len)
            }
            val bestPng = candidates
                .filter { it.size >= 4 && it.copyOfRange(0, 4).contentEquals(PNG_MAGIC) }
                .maxByOrNull { it.size }
            if (bestPng != null) return bestPng

            // Otherwise wrap the first valid BMP/DIB frame in a standard single-image .ico container.
            val bestDib = candidates.maxByOrNull { it.size } ?: return null
            return wrapDibAsIco(bestDib)
        }
    }.getOrNull()

    private fun wrapDibAsIco(dib: ByteArray): ByteArray? {
        if (dib.size < 40) return null
        val headerSize = dib.u32(0)
        if (headerSize < 40) return null
        val width = dib.u32(4).toInt().let { if (it in 1..256) it else 32 }
        val height = (dib.u32(8).toInt() / 2).let { if (it in 1..256) it else width }
        val bpp = dib.u16(14)

        val out = ByteArrayOutputStream(22 + dib.size)
        out.write(byteArrayOf(0, 0, 1, 0, 1, 0))
        out.write(if (width >= 256) 0 else width)
        out.write(if (height >= 256) 0 else height)
        out.write(0)
        out.write(0)
        out.write(byteArrayOf(1, 0))
        out.write(byteArrayOf((bpp and 0xff).toByte(), ((bpp ushr 8) and 0xff).toByte()))
        val size = dib.size
        out.write(
            byteArrayOf(
                (size and 0xff).toByte(),
                ((size ushr 8) and 0xff).toByte(),
                ((size ushr 16) and 0xff).toByte(),
                ((size ushr 24) and 0xff).toByte(),
            ),
        )
        out.write(byteArrayOf(22, 0, 0, 0))
        out.write(dib)
        return out.toByteArray()
    }

    private fun readFirstLeaf(
        raf: RandomAccessFile,
        rsrcBase: Long,
        idEntry: ResourceEntry,
        @Suppress("UNUSED_PARAMETER") sections: List<PeSection>,
    ): LocatedResource? {
        val dataEntryOffset = if (idEntry.isSubdir) {
            val langs = readDirectory(raf, rsrcBase, rsrcBase + idEntry.offsetToDataOrDir)
            val firstLang = langs.firstOrNull() ?: return null
            if (firstLang.isSubdir) return null
            rsrcBase + firstLang.offsetToDataOrDir
        } else {
            rsrcBase + idEntry.offsetToDataOrDir
        }
        val entryBytes = raf.readAt(dataEntryOffset, 16) ?: return null
        return LocatedResource(rva = entryBytes.u32(0), size = entryBytes.u32(4))
    }

    private fun readDirectory(raf: RandomAccessFile, @Suppress("UNUSED_PARAMETER") base: Long, dirOffset: Long): List<ResourceEntry> {
        val header = raf.readAt(dirOffset, 16) ?: return emptyList()
        val namedCount = header.u16(12)
        val idCount = header.u16(14)
        val total = minOf(namedCount + idCount, 256)
        val list = ArrayList<ResourceEntry>(total)
        for (i in 0 until total) {
            val e = raf.readAt(dirOffset + 16L + i * 8L, 8) ?: break
            val nameOrId = e.u32(0)
            val rawOffset = e.u32(4)
            val isSubdir = (rawOffset and 0x80000000L) != 0L
            val relOffset = rawOffset and 0x7FFFFFFFL
            list.add(ResourceEntry(id = nameOrId, isSubdir = isSubdir, offsetToDataOrDir = relOffset))
        }
        return list
    }

    private fun rvaToOffset(rva: Long, sections: List<PeSection>): Long? {
        for (sec in sections) {
            val span = maxOf(sec.virtualSize, sec.rawSize)
            if (rva >= sec.virtualAddress && rva < sec.virtualAddress + span) {
                return sec.rawPointer + (rva - sec.virtualAddress)
            }
        }
        return null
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
