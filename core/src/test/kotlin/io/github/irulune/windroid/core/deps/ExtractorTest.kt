package io.github.irulune.windroid.core.deps

import io.github.irulune.windroid.core.deps.archive.ArchiveFormatException
import io.github.irulune.windroid.core.deps.archive.UnsafeArchiveException
import io.github.irulune.windroid.core.deps.install.ElfInspector
import io.github.irulune.windroid.core.deps.install.ExtractLimits
import io.github.irulune.windroid.core.deps.install.ExtractReport
import io.github.irulune.windroid.core.deps.install.PrefixExtractor
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PrefixExtractorTest {
    @get:Rule val tmp = TemporaryFolder()

    private val P = TestDeb.P

    private fun extract(
        items: List<TarItem>,
        limits: ExtractLimits = ExtractLimits(),
        compression: String = "xz",
        root: File = tmp.newFolder(),
    ): Pair<File, ExtractReport> {
        val report = PrefixExtractor(root, limits = limits).extractDeb(TestDeb.deb(items, compression).inputStream())
        return root to report
    }

    private fun fails(items: List<TarItem>, limits: ExtractLimits = ExtractLimits()): File {
        val root = tmp.newFolder()
        assertThrows(UnsafeArchiveException::class.java) { extract(items, limits, root = root) }
        return root
    }

    @Test fun unpacksFilesLinksAndPermissions() {
        val (root, report) = extract(
            listOf(
                TestDeb.dir("./data/"),
                TestDeb.dir(P),
                TestDeb.file(P + "bin/tool", "binary", mode = 493),
                TestDeb.file(P + "lib/libx.so.1", "library"),
                TestDeb.symlink(P + "lib/libx.so", "libx.so.1"),
                TestDeb.file(P + "share/xkeyboard-config-2/rules/base", "rules"),
                TestDeb.symlink(P + "share/X11/xkb", "/data/data/com.termux/files/usr/share/xkeyboard-config-2"),
                TestDeb.symlink(P + "lib/libvulkan.so", "/system/lib64/libvulkan.so"),
            ),
        )
        assertEquals("binary", File(root, "bin/tool").readText())
        assertTrue(File(root, "bin/tool").canExecute())
        assertFalse(File(root, "lib/libx.so.1").canExecute())
        assertEquals("libx.so.1", Files.readSymbolicLink(File(root, "lib/libx.so").toPath()).toString())
        assertEquals("../xkeyboard-config-2", Files.readSymbolicLink(File(root, "share/X11/xkb").toPath()).toString())
        assertEquals("rules", File(root, "share/X11/xkb/rules/base").readText())
        assertEquals("/system/lib64/libvulkan.so", Files.readSymbolicLink(File(root, "lib/libvulkan.so").toPath()).toString())
        assertEquals(3, report.files)
        assertEquals(3, report.symlinks)
    }

    @Test fun skipsHeadersDocsAndStaticLibraries() {
        val (root, report) = extract(
            listOf(
                TestDeb.file(P + "include/foo.h", "h"),
                TestDeb.file(P + "share/man/man1/x.1", "m"),
                TestDeb.file(P + "share/doc/pkg/README", "d"),
                TestDeb.file(P + "share/doc/pkg/copyright", "license"),
                TestDeb.file(P + "lib/libfoo.a", "a"),
                TestDeb.file(P + "lib/libfoo.so", "so"),
            ),
        )
        assertFalse(File(root, "include").exists())
        assertFalse(File(root, "share/man").exists())
        assertFalse(File(root, "lib/libfoo.a").exists())
        assertTrue(File(root, "lib/libfoo.so").exists())
        assertFalse(File(root, "share/doc/pkg/README").exists())
        assertEquals("license", File(root, "share/doc/pkg/copyright").readText())
        assertEquals(4, report.skipped)
    }

    @Test fun rejectsPathTraversal() {
        val root = fails(listOf(TestDeb.file(P + "../../../../evil", "x")))
        assertFalse(File(root.parentFile, "evil").exists())
        fails(listOf(TestDeb.file("../evil", "x")))
        fails(listOf(TestDeb.file(P + "lib/../../evil", "x")))
    }

    @Test fun rejectsFilesOutsideThePrefix() {
        fails(listOf(TestDeb.file("./etc/passwd", "x")))
        fails(listOf(TestDeb.file("./data/data/com.termux/files/home/.bashrc", "x")))
    }

    @Test fun rejectsLinksThatLeaveThePackage() {
        fails(listOf(TestDeb.symlink(P + "lib/a", "../../outside")))
        fails(listOf(TestDeb.symlink(P + "lib/a", "/etc/passwd")))
        fails(listOf(TestDeb.symlink(P + "lib/a", "/data/data/com.termux/files/usr/../../x")))
        fails(listOf(TestDeb.symlink(P + "lib/a", "/system/../etc/passwd")))
    }

    @Test fun neverWritesThroughALinkThatLeavesThePackage() {
        fails(listOf(TestDeb.symlink(P + "lib/sys", "/system/lib64"), TestDeb.file(P + "lib/sys/pwn", "x")))
    }

    @Test fun writesThroughLinksThatStayInside() {
        val (root, _) = extract(
            listOf(
                TestDeb.dir(P + "share"),
                TestDeb.symlink(P + "lib/alias", "../share"),
                TestDeb.file(P + "lib/alias/data.txt", "ok"),
            ),
        )
        assertEquals("ok", File(root, "share/data.txt").readText())
    }

    @Test fun enforcesSizeAndEntryLimits() {
        fails(listOf(TestDeb.file(P + "big", "x".repeat(2000))), ExtractLimits(maxFileBytes = 1000))
        fails(
            listOf(TestDeb.file(P + "a", "x".repeat(600)), TestDeb.file(P + "b", "x".repeat(600))),
            ExtractLimits(maxTotalBytes = 1000),
        )
        fails(listOf(TestDeb.file(P + "a", "1"), TestDeb.file(P + "b", "2"), TestDeb.file(P + "c", "3")), ExtractLimits(maxEntries = 2))
    }

    @Test fun refusesSpecialFiles() {
        fails(listOf(TestDeb.special(P + "dev/null")))
    }

    @Test fun copiesHardLinks() {
        val (root, _) = extract(listOf(TestDeb.file(P + "lib/a", "same"), TestDeb.hardlink(P + "lib/b", P + "lib/a")))
        assertEquals("same", File(root, "lib/b").readText())
        assertFalse(Files.isSymbolicLink(File(root, "lib/b").toPath()))
    }

    @Test fun readsLongNames() {
        val long = "lib/" + "d".repeat(60) + "/" + "f".repeat(70) + ".so"
        val (root, _) = extract(listOf(TestDeb.file(P + long, "long")))
        assertEquals("long", File(root, long).readText())
    }

    @Test fun replacesFilesButNotFolders() {
        val (root, _) = extract(listOf(TestDeb.file(P + "a", "one"), TestDeb.file(P + "a", "two")))
        assertEquals("two", File(root, "a").readText())
        fails(listOf(TestDeb.dir(P + "d"), TestDeb.file(P + "d", "x")))
    }

    @Test fun readsGzipAndRejectsUnsupportedCompression() {
        val (root, _) = extract(listOf(TestDeb.file(P + "a", "gz")), compression = "gz")
        assertEquals("gz", File(root, "a").readText())
        assertThrows(ArchiveFormatException::class.java) {
            extract(listOf(TestDeb.file(P + "a", "x")), compression = "zst")
        }
    }

    @Test fun rejectsDamagedArchives() {
        val root = tmp.newFolder()
        val extractor = { PrefixExtractor(root) }
        assertThrows(ArchiveFormatException::class.java) { extractor().extractDeb("not a deb".toByteArray().inputStream()) }
        val badTar = TestDeb.deb(emptyList(), rawTar = TestDeb.tar(listOf(TestDeb.file(P + "a", "x")), badChecksum = true))
        assertThrows(ArchiveFormatException::class.java) { extractor().extractDeb(badTar.inputStream()) }
        val good = TestDeb.deb(listOf(TestDeb.file(P + "a", "x".repeat(5000))))
        assertThrows(IOException::class.java) { extractor().extractDeb(good.copyOf(good.size - 40).inputStream()) }
        val noData = TestDeb.ar(listOf("debian-binary" to "2.0\n".toByteArray()))
        assertThrows(ArchiveFormatException::class.java) { extractor().extractDeb(noData.inputStream()) }
    }

    @Test fun readsElfMachines() {
        fun elf(machine: Int): ByteArray = ByteArray(64).also {
            it[0] = 0x7f
            it[1] = 'E'.code.toByte()
            it[2] = 'L'.code.toByte()
            it[3] = 'F'.code.toByte()
            it[4] = 2
            it[5] = 1
            it[18] = (machine and 0xff).toByte()
            it[19] = (machine shr 8).toByte()
        }
        val arm = tmp.newFile("arm").apply { writeBytes(elf(183)) }
        val x86 = tmp.newFile("x86").apply { writeBytes(elf(62)) }
        val text = tmp.newFile("text").apply { writeText("#!/bin/sh\necho hello world this is not elf at all\n") }
        assertTrue(ElfInspector.inspect(arm)!!.isAarch64)
        assertFalse(ElfInspector.inspect(x86)!!.isAarch64)
        assertNull(ElfInspector.inspect(text))
    }
}
