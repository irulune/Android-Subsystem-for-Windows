package io.github.irulune.windroid.core.deps

import io.github.irulune.windroid.core.deps.catalog.DependencyCatalog
import io.github.irulune.windroid.core.deps.download.Downloader
import io.github.irulune.windroid.core.deps.download.RetryPolicy
import io.github.irulune.windroid.core.deps.install.SetInstaller
import io.github.irulune.windroid.core.deps.registry.DependencyRegistry
import io.github.irulune.windroid.core.deps.resolve.DeviceFacts
import io.github.irulune.windroid.core.deps.resolve.GpuKind
import java.io.File
import java.time.Instant
import java.util.concurrent.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private val RESILIENCE_NOW = Instant.parse("2026-12-10T00:00:00Z").toEpochMilli()
private const val DAY_MS = 86_400_000L

private val resilienceDevice = DeviceFacts(
    androidSdk = 34, appTargetSdk = 28, abis = listOf("arm64-v8a"), pageSizeBytes = 4096,
    totalRamBytes = 5_600_000_000, freeStorageBytes = 40_000_000_000, gpu = GpuKind.MALI,
    vulkanVersion = "1.1.177", vulkanBcTextures = false, isMediaTek = true,
)

/** Stands in for the operating system killing the app: an Error, so no cleanup code runs. */
class ProcessDeath : Error("the process was killed")

class SetupResilienceTest {
    @get:Rule val tmp = TemporaryFolder()

    private val pgp = TestPgp()
    private val root get() = File(tmp.root, "runtime")
    private val activate = InstallOptions(activate = true, includeApk = false)

    private class Rig(val manager: SetupManager, val registry: DependencyRegistry, val http: FakeHttp)

    private fun rig(
        repo: TestRepo,
        clock: () -> Long = { RESILIENCE_NOW },
        wrap: (String) -> Unit = {},
    ): Rig {
        val http = FakeHttp { r, _ ->
            wrap(r.url)
            repo.resources[r.url]?.let { serve(it, r) } ?: FakeResponse(404)
        }
        val registry = DependencyRegistry(root)
        val manager = SetupManager(
            DependencyCatalog.bundled(), http, root, registry, RuntimeSelfTest { _, _ -> SelfTestResult(true, "ok") },
            keys = { pgp.publicKey }, clock = clock,
            downloader = Downloader(http, RetryPolicy(2, 1), sleep = {}, freeSpace = { Long.MAX_VALUE }),
        )
        return Rig(manager, registry, http)
    }

    private fun Rig.listRequests() = http.requests.count { "/dists/" in it.url }

    private fun Rig.debRequests() = http.requests.filter { it.url.endsWith(".deb") }.map { it.url.substringAfterLast('/') }

    @Test fun savedListsAreReusedForAWeekThenRefreshed() = runTest {
        var now = RESILIENCE_NOW
        val r = rig(TestRepo(pgp), clock = { now })
        val first = r.manager.prepare(resilienceDevice)
        assertEquals(4, r.listRequests())
        assertEquals(RESILIENCE_NOW, first.listsCheckedAtMillis)

        now = RESILIENCE_NOW + 6 * DAY_MS
        val second = r.manager.prepare(resilienceDevice)
        assertEquals(4, r.listRequests())
        assertEquals(first.packages, second.packages)
        assertEquals(RESILIENCE_NOW, second.listsCheckedAtMillis)

        now = RESILIENCE_NOW + 8 * DAY_MS
        val third = r.manager.prepare(resilienceDevice)
        assertEquals(8, r.listRequests())
        assertEquals(now, third.listsCheckedAtMillis)

        r.manager.prepare(resilienceDevice, refresh = true)
        assertEquals(12, r.listRequests())
    }

    @Test fun savedListsAreVerifiedAgainAndDamagedOnesAreIgnored() = runTest {
        val r = rig(TestRepo(pgp))
        r.manager.prepare(resilienceDevice)
        val packages = File(root, "cache/lists/termux-x11/Packages.gz")
        packages.writeBytes(packages.readBytes().also { it[10] = (it[10] + 1).toByte() })
        File(root, "cache/lists/termux-main/InRelease").writeText("not a signed document")
        val before = r.listRequests()
        val plan = r.manager.prepare(resilienceDevice)
        assertTrue(plan.canInstall)
        assertTrue(r.listRequests() > before)
    }

    @Test fun aFileGoneFromTheServerClearsTheSavedLists() = runTest {
        val repo = TestRepo(pgp)
        val r = rig(repo)
        val plan = r.manager.prepare(resilienceDevice)
        repo.resources.remove(repo.debUrl("mesa"))
        val e = expectFailure(SetupException::class.java) { r.manager.install(plan, activate) }
        assertTrue("saved package lists" in e.message!!)
        assertFalse(File(root, "cache/lists").exists())
        assertNull(r.manager.pending())
    }

    @Test fun aKilledInstallResumesWithoutDownloadingEverythingAgain() = runTest {
        val repo = TestRepo(pgp)
        var armed = true
        val first = rig(repo, wrap = { url -> if (armed && "/mesa_" in url) { armed = false; throw ProcessDeath() } })
        val plan = first.manager.prepare(resilienceDevice)
        expectFailure(ProcessDeath::class.java) { first.manager.install(plan, activate) }
        assertTrue(first.manager.state.value is SetupState.Working) // nothing tidied up after a kill

        val second = rig(repo) // a new process over the same folder
        val pending = second.manager.pending()
        assertNotNull(pending)
        assertEquals(plan.packages, pending!!.plan.packages)
        assertEquals(1, pending.attempts)
        val set = second.manager.resumePending()
        val afterTheKill = plan.packages.dropWhile { it.name != "mesa" }.map { "${it.name}_${it.version}_aarch64.deb" }.toSet()
        assertEquals(afterTheKill, second.debRequests().toSet())
        assertEquals(set.id, second.registry.activeSetId())
        assertNull(second.manager.pending())
    }

    @Test fun automaticResumeStopsAfterRepeatedKills() = runTest {
        val repo = TestRepo(pgp)
        var rig = rig(repo, wrap = { url -> if ("/mesa_" in url) throw ProcessDeath() })
        val plan = rig.manager.prepare(resilienceDevice)
        expectFailure(ProcessDeath::class.java) { rig.manager.install(plan, activate) }
        assertTrue(rig.manager.canAutoResume())
        for (attempt in 2..3) {
            rig = rig(repo, wrap = { url -> if ("/mesa_" in url) throw ProcessDeath() })
            expectFailure(ProcessDeath::class.java) { rig.manager.resumePending() }
            assertEquals(attempt, rig.manager.pending()!!.attempts)
        }
        assertFalse(rig.manager.canAutoResume())
    }

    @Test fun cancellingDiscardsTheRecordButKeepsTheDownloads() = runTest {
        val repo = TestRepo(pgp)
        var armed = true
        val r = rig(repo, wrap = { url -> if (armed && "/mesa_" in url) { armed = false; throw CancellationException("stop") } })
        val plan = r.manager.prepare(resilienceDevice)
        expectFailure(CancellationException::class.java) { r.manager.install(plan, activate) }
        assertNull(r.manager.pending())
        assertTrue(File(root, "downloads/hangover-wine_11.16.deb").isFile)
    }

    @Test fun aCompleteSetAlreadyOnDiskIsAdoptedNotInstalledAgain() = runTest {
        val repo = TestRepo(pgp)
        val first = rig(repo)
        val set = first.manager.install(first.manager.prepare(resilienceDevice), InstallOptions(activate = false, includeApk = false))
        File(root, "registry.json").delete() // the app died after the rename, before the set was recorded

        val second = rig(repo)
        val again = second.manager.install(second.manager.prepare(resilienceDevice), activate)
        assertEquals(set.id, again.id)
        assertTrue(second.debRequests().isEmpty())
        assertEquals(listOf(set.id), second.registry.data.value.sets.map { it.id })
        assertEquals(set.id, second.registry.activeSetId())
        assertEquals(listOf(set.id), File(root, "sets").list().orEmpty().toList())
    }

    @Test fun leftoversFromOtherRunsAreCleanedUp() = runTest {
        File(root, "staging/old-run").apply { mkdirs() }.resolve("file").writeText("x")
        File(root, "downloads").mkdirs()
        File(root, "downloads/stale.deb").writeText("x")
        File(root, "downloads/stale.deb.part").writeText("x")
        val r = rig(TestRepo(pgp))
        r.manager.install(r.manager.prepare(resilienceDevice), activate)
        assertFalse(File(root, "staging/old-run").exists())
        assertTrue(File(root, "downloads").listFiles().orEmpty().isEmpty())
    }

    @Test fun sameWineWithDifferentComponentsIsOfferedAsAnUpdate() = runTest {
        val first = rig(TestRepo(pgp))
        first.manager.install(first.manager.prepare(resilienceDevice), activate)
        assertEquals(UpdateStatus.UpToDate, first.manager.updateStatus(first.manager.prepare(resilienceDevice)))

        val rebuilt = TestRuntime.debs().toMutableMap().apply {
            put("mesa", TestDeb.deb(listOf(TestDeb.file(TestDeb.P + "lib/libGL.so.1", "rebuilt"))))
        }
        val second = rig(TestRepo(pgp, debs = rebuilt + ("xkeyboard-config" to TestRepo.xkb())))
        val plan = second.manager.prepare(resilienceDevice, refresh = true)
        assertEquals(UpdateStatus.Changed("11.16"), second.manager.updateStatus(plan))
    }

    private fun installerFixture(): Triple<SetInstaller, Map<String, File>, io.github.irulune.windroid.core.deps.resolve.SetupPlan> {
        val debs = TestRuntime.debs()
        val files = TestRuntime.write(tmp.newFolder(), debs)
        return Triple(SetInstaller(root, DependencyCatalog.bundled(), clock = { 1L }), files, TestRuntime.plan(debs))
    }

    @Test fun anInstallKilledWhileUnpackingContinuesWhereItStopped() {
        val (installer, files, plan) = installerFixture()
        var started = 0
        try {
            installer.install("set-r", plan, files, false, onPackage = { _, skipped -> if (!skipped && ++started == 3) throw ProcessDeath() })
            throw AssertionError("expected the simulated kill")
        } catch (e: ProcessDeath) {
            // the staging folder is deliberately left as a killed process would leave it
        }
        val done = plan.packages.take(2).map { it.name }.toSet()
        assertEquals(done, installer.finishedPackages("set-r"))

        val skipped = ArrayList<String>()
        val unpacked = ArrayList<String>()
        installer.install("set-r", plan, files, false, onPackage = { name, wasSkipped -> if (wasSkipped) skipped.add(name) else unpacked.add(name) })
        assertEquals(done, skipped.toSet())
        assertEquals(plan.packages.drop(2).map { it.name }.toSet(), unpacked.toSet())
        assertTrue(File(root, "sets/set-r/opt/hangover-wine/bin/wine").isFile)
        assertFalse(File(root, "staging/set-r").exists())
    }

    @Test fun cancellingAnInstallKeepsItsProgress() {
        val (installer, files, plan) = installerFixture()
        var stop = false
        try {
            installer.install(
                "set-c", plan, files, false,
                onPackage = { name, _ -> if (name == plan.packages[2].name) stop = true },
                checkCancelled = { if (stop) throw CancellationException("stop") },
            )
            throw AssertionError("expected the cancellation")
        } catch (e: CancellationException) {
            // expected
        }
        assertTrue(File(root, "staging/set-c").isDirectory)
        assertEquals(plan.packages.take(2).map { it.name }.toSet(), installer.finishedPackages("set-c"))
        installer.install("set-c", plan, files, false)
        assertTrue(File(root, "sets/set-c/opt/hangover-wine/bin/wine").isFile)
    }
}
