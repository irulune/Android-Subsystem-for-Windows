package io.github.irulune.windroid.core.deps.cache

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Keeps the last signed package lists so a scan does not need the network every time. Nothing in
 * here is trusted: every entry is verified again (signature, dates, checksums) each time it is used.
 */
class PackageListCache(root: File) {
    class Entry(val inRelease: ByteArray, val packagesGz: ByteArray, val fetchedAtMillis: Long)

    private val base = File(File(root, "cache"), "lists")

    fun load(sourceId: String): Entry? {
        val dir = folder(sourceId) ?: return null
        val release = File(dir, "InRelease")
        val packages = File(dir, "Packages.gz")
        val stamp = File(dir, "fetched-at")
        if (!release.isFile || !packages.isFile || !stamp.isFile) return null
        val fetched = stamp.readText().trim().toLongOrNull() ?: return null
        return try {
            Entry(release.readBytes(), packages.readBytes(), fetched)
        } catch (e: IOException) {
            null
        }
    }

    fun store(sourceId: String, inRelease: ByteArray, packagesGz: ByteArray, fetchedAtMillis: Long) {
        val dir = folder(sourceId) ?: return
        try {
            dir.mkdirs()
            File(dir, "fetched-at").delete() // an entry without a stamp is never used, so a half-written one is harmless
            write(File(dir, "InRelease"), inRelease)
            write(File(dir, "Packages.gz"), packagesGz)
            write(File(dir, "fetched-at"), fetchedAtMillis.toString().toByteArray())
        } catch (e: IOException) {
            // a cache that cannot be written only makes the next scan slower
        }
    }

    fun clear() {
        base.deleteRecursively()
    }

    private fun folder(sourceId: String): File? = if (SAFE.matches(sourceId)) File(base, sourceId) else null

    private fun write(target: File, bytes: ByteArray) {
        val temp = File(target.path + ".tmp")
        temp.writeBytes(bytes)
        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private companion object {
        val SAFE = Regex("[A-Za-z0-9._-]{1,60}")
    }
}
