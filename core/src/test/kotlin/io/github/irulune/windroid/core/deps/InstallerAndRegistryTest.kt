package io.github.irulune.windroid.core.deps

import io.github.irulune.windroid.core.deps.catalog.DependencyCatalog
import io.github.irulune.windroid.core.deps.catalog.TrustLevel
import io.github.irulune.windroid.core.deps.install.InstallException
import io.github.irulune.windroid.core.deps.install.SetInstaller
import io.github.irulune.windroid.core.deps.registry.DependencyRegistry
import io.github.irulune.windroid.core.deps.registry.InstalledSet
import io.github.irulune.windroid.core.deps.registry.ManualRecord
import io.github.irulune.windroid.core.deps.registry.RegistryException
import io.github.irulune.windroid.core.deps.resolve.ItemState
import io.github.irulune.windroid.core.deps.resolve.PlanItem
import io.github.irulune.windroid.core.deps.resolve.PlannedPackage
import io.github.irulune.windroid.core.deps.resolve.SetupPlan
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Builds a tiny but structurally real Hangover-style runtime out of test `.deb` files. */
object TestRuntime {
    private const val P = TestDeb.P
    private const val WINE_LIB = "opt/hangover-wine/lib/wine/"

    fun elf(machine: Int = 183): ByteArray = ByteArray(64).also {
        it[0] = 0x7f
        it[1] = 'E'.code.toByte()
        it[2] = 'L'.code.toByte()
        it[3] = 'F'.code.toByte()
        it[4] = 2
        it[5] = 1
        it[18] = (machine and 0xff).toByte()
        it[19] = (machine shr 8).toByte()
    }

    private fun bin(path: String, machine: Int = 183) = TarItem(P + path, '0', elf(machine), 493)

    private fun dll(path: String) = TestDeb.file(P + path, "MZ")

    fun debs(wineMachine: Int = 183, omitWowbox: Boolean = false, hostile: Boolean = false): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        val wine = listOf(
            bin("opt/hangover-wine/bin/wine", wineMachine),
            bin("opt/hangover-wine/bin/wineserver"),
            bin(WINE_LIB + "aarch64-unix/ntdll.so"),
            TestDeb.file(P + "opt/hangover-wine/share/wine/nls/c_437.nls", "nls"),
        )
        out["hangover-wine"] = TestDeb.deb(if (hostile) wine + TestDeb.file(P + "../../evil", "x") else wine)
        out["hangover-libarm64ecfex"] = TestDeb.deb(listOf(dll(WINE_LIB + "aarch64-windows/libarm64ecfex.dll")))
        out["hangover-libwow64fex"] = TestDeb.deb(listOf(dll(WINE_LIB + "aarch64-windows/libwow64fex.dll")))
        out["hangover-wowbox64"] = TestDeb.deb(
            if (omitWowbox) listOf(TestDeb.file(P + "share/doc/x", "x")) else listOf(dll(WINE_LIB + "aarch64-windows/wowbox64.dll")),
        )
        out["mesa"] = TestDeb.deb(listOf(bin("lib/libGL.so.1")))
        out["vulkan-loader-android"] = TestDeb.deb(listOf(TestDeb.symlink(P + "lib/libvulkan.so", "/system/lib64/libvulkan.so")))
        out["proot"] = TestDeb.deb(listOf(bin("bin/proot"), bin("libexec/proot/loader")))
        return out
    }

    fun plan(debs: Map<String, ByteArray>): SetupPlan {
        val packages = debs.map { (name, bytes) ->
            PlannedPackage("termux-x11", name, "1.0", "https://example.com/$name.deb", Hashing.sha256(bytes), bytes.size.toLong(), 1000L, null)
        }
        fun item(id: String, title: String) =
            PlanItem(id, title, ItemState.WILL_INSTALL, "1.0", 1000L, "MIT", TrustLevel.SIGNED_REPOSITORY, "Termux", null)
        return SetupPlan(
            packages, null,
            listOf(item("WINE", "Wine (Hangover)"), item("PROOT", "Path mapping (proot)"), item("BOX64", "Box64 (wowbox64)"), item("GRAPHICS_DRIVER", "Mesa")),
            emptyList(), emptyList(), packages.sumOf { it.sizeBytes }, 6000L,
        )
    }

    fun write(dir: File, debs: Map<String, ByteArray>): Map<String, File> =
        debs.mapValues { (name, bytes) -> File(dir, "$name.deb").apply { writeBytes(bytes) } }
}

class InstallerAndRegistryTest {
    @get:Rule val tmp = TemporaryFolder()

    private val catalog = DependencyCatalog.bundled()
    private lateinit var root: File

    @Before fun setUp() {
        root = tmp.newFolder("runtime")
    }

    private fun installer() = SetInstaller(root, catalog, clock = { 1_000L })

    private fun install(setId: String, debs: Map<String, ByteArray> = TestRuntime.debs()): InstalledSet =
        installer().install(setId, TestRuntime.plan(debs), TestRuntime.write(tmp.newFolder(), debs), includeApk = false)

    private fun failing(debs: Map<String, ByteArray>, setId: String = "set-b"): InstallException {
        val files = TestRuntime.write(tmp.newFolder(), debs)
        val error = assertThrows(InstallException::class.java) { installer().install(setId, TestRuntime.plan(debs), files, includeApk = false) }
        assertFalse(File(root, "sets/$setId").exists())
        assertFalse(File(root, "staging/$setId").exists())
        return error
    }

    private fun dummySet(id: String) = InstalledSet(id, "HANGOVER", 1L, emptyList(), emptyList(), 0L)

    @Test fun installsAValidSetAtomically() {
        val set = install("set-a")
        val dir = File(root, "sets/set-a")
        assertTrue(File(dir, "opt/hangover-wine/bin/wine").canExecute())
        assertTrue(File(dir, "opt/hangover-wine/lib/wine/aarch64-windows/wowbox64.dll").isFile)
        assertEquals("/system/lib64/libvulkan.so", Files.readSymbolicLink(File(dir, "lib/libvulkan.so").toPath()).toString())
        assertTrue(File(dir, SetInstaller.MANIFEST).isFile)
        assertFalse(File(root, "staging/set-a").exists())
        assertEquals("1.0", set.version("WINE"))
        assertEquals(7, set.packages.size)
        assertEquals("HANGOVER", set.flavor)
    }

    @Test fun rejectsAnIncompleteComponent() {
        assertTrue("Box64" in failing(TestRuntime.debs(omitWowbox = true)).message!!)
    }

    @Test fun rejectsProgramsBuiltForAnotherProcessor() {
        assertTrue("another processor" in failing(TestRuntime.debs(wineMachine = 62)).message!!)
    }

    @Test fun rejectsAPackageThatChangedAfterDownload() {
        val debs = TestRuntime.debs()
        val files = TestRuntime.write(tmp.newFolder(), debs)
        val plan = TestRuntime.plan(debs)
        files.getValue("mesa").appendBytes(byteArrayOf(1))
        val error = assertThrows(InstallException::class.java) { installer().install("set-c", plan, files, includeApk = false) }
        assertTrue("changed after it was downloaded" in error.message!!)
        assertFalse(File(root, "sets/set-c").exists())
    }

    @Test fun aHostilePackageFailsTheInstallAndLeavesNothingBehind() {
        assertTrue("climbs out" in failing(TestRuntime.debs(hostile = true)).message!!)
    }

    @Test fun aFailedInstallLeavesThePreviousSetActiveAndIntact() {
        val registry = DependencyRegistry(root)
        registry.addSet(install("set-a"))
        registry.activate("set-a")
        failing(TestRuntime.debs(hostile = true), "set-b")
        assertEquals("set-a", registry.activeSetId())
        assertTrue(File(root, "sets/set-a/opt/hangover-wine/bin/wine").isFile)
    }

    @Test fun registryTracksActivationAndSurvivesARestart() {
        val registry = DependencyRegistry(root)
        File(root, "sets/a").mkdirs()
        File(root, "sets/b").mkdirs()
        registry.addSet(dummySet("a"))
        registry.addSet(dummySet("b"))
        assertNull(registry.activeSetId())
        registry.activate("a")
        val again = DependencyRegistry(root)
        assertEquals("a", again.activeSetId())
        assertEquals(2, again.data.value.sets.size)
        assertThrows(RegistryException::class.java) { again.removeSet("a") }
        again.activate("b")
        again.removeSet("a")
        assertFalse(File(root, "sets/a").exists())
        assertEquals(listOf("b"), again.data.value.sets.map { it.id })
        again.deactivate()
        assertNull(again.activeSetId())
        assertTrue(File(root, "sets/b").isDirectory)
    }

    @Test fun refusesUnsafeIdsAndBrokenSets() {
        val registry = DependencyRegistry(root)
        File(root, "sets/a").mkdirs()
        registry.addSet(dummySet("a"))
        assertThrows(RegistryException::class.java) { registry.activate("../a") }
        assertThrows(RegistryException::class.java) { registry.setDir("../x") }
        registry.markBroken("a", "self-test failed")
        assertThrows(RegistryException::class.java) { registry.activate("a") }
    }

    @Test fun keepsManualRecordsAndReleaseDatesAndBacksUpACorruptFile() {
        val registry = DependencyRegistry(root)
        registry.recordManual(ManualRecord("WINE", "9.0", "abc", 5L))
        registry.recordRelease("termux-main", "2026-12-09T00:00:00Z")
        val again = DependencyRegistry(root)
        assertEquals("9.0", again.data.value.manual.single().version)
        assertEquals("2026-12-09T00:00:00Z", again.lastRelease("termux-main"))
        File(root, "registry.json").writeText("{broken")
        val third = DependencyRegistry(root)
        assertTrue(third.data.value.sets.isEmpty())
        assertTrue(root.listFiles()!!.any { it.name.startsWith("registry.json.corrupt-") })
    }

    @Test fun manualAndAutomaticSetupSwitchWithoutLosingAnything() {
        val registry = DependencyRegistry(root)
        val manualDir = File(root, "wine").apply { mkdirs() }
        File(manualDir, "marker").writeText("manual install")
        registry.recordManual(ManualRecord("WINE", "9.0", null, 1L))
        registry.addSet(install("set-a"))
        registry.activate("set-a")
        assertEquals("set-a", registry.activeSetId())
        registry.deactivate()
        assertNull(registry.activeSetId())
        assertEquals("manual install", File(manualDir, "marker").readText())
        assertEquals(1, registry.data.value.manual.size)
        assertTrue(File(root, "sets/set-a/opt/hangover-wine/bin/wine").isFile)
        registry.activate("set-a")
        assertEquals("set-a", registry.activeSetId())
    }
}
