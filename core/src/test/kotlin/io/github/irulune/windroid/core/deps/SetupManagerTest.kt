package io.github.irulune.windroid.core.deps

import io.github.irulune.windroid.core.deps.catalog.DependencyCatalog
import io.github.irulune.windroid.core.deps.download.Downloader
import io.github.irulune.windroid.core.deps.download.RetryPolicy
import io.github.irulune.windroid.core.deps.pgp.PgpPublicKey
import io.github.irulune.windroid.core.deps.registry.DependencyRegistry
import io.github.irulune.windroid.core.deps.registry.SetStatus
import io.github.irulune.windroid.core.deps.resolve.DeviceFacts
import io.github.irulune.windroid.core.deps.resolve.GpuKind
import io.github.irulune.windroid.core.deps.resolve.ItemState
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private val NOW = Instant.parse("2026-12-10T00:00:00Z").toEpochMilli()
private const val DAY = 86_400_000L

private val device = DeviceFacts(
    androidSdk = 34, appTargetSdk = 28, abis = listOf("arm64-v8a"), pageSizeBytes = 4096,
    totalRamBytes = 5_600_000_000, freeStorageBytes = 40_000_000_000, gpu = GpuKind.MALI,
    vulkanVersion = "1.1.177", vulkanBcTextures = false, isMediaTek = true,
)

private const val APK_URL = "https://github.com/termux/termux-x11/releases/download/nightly/termux-x11-default-release.apk"
private const val GITHUB_URL = "https://api.github.com/repos/termux/termux-x11/releases/tags/nightly"

/** A small Termux-style repository: signed `InRelease`, gzipped `Packages`, and `.deb` files. */
class TestRepo(
    pgp: TestPgp,
    private val dateMillis: Long = NOW,
    private val wineVersion: String = "11.16",
    private val debs: Map<String, ByteArray> = TestRuntime.debs() + ("xkeyboard-config" to xkb()),
    tamperPackageList: Boolean = false,
    apk: ByteArray? = null,
) {
    val resources = HashMap<String, ByteArray>()

    init {
        publish(pgp, "termux-x11", "x11", listOf("hangover-wine", "hangover-libarm64ecfex", "hangover-libwow64fex", "hangover-wowbox64", "xkeyboard-config"), tamperPackageList)
        publish(pgp, "termux-main", "stable", listOf("mesa", "vulkan-loader-android", "proot"), tamperPackageList)
        if (apk != null) {
            resources[GITHUB_URL] = (
                """{"assets":[{"name":"termux-x11-default-release.apk","browser_download_url":"$APK_URL","size":${apk.size},"digest":"sha256:${Hashing.sha256(apk)}"}]}"""
                ).toByteArray()
            resources[APK_URL] = apk
        }
    }

    fun debUrl(name: String): String = resources.keys.first { "/${name}_" in it }

    private fun publish(pgp: TestPgp, repo: String, suite: String, names: List<String>, tamper: Boolean) {
        val base = "https://packages.termux.dev/apt/$repo/"
        val text = names.joinToString("\n\n") { n ->
            val bytes = debs.getValue(n)
            val version = if (n.startsWith("hangover-")) wineVersion else "1.0"
            val depends = when (n) {
                "hangover-wine" -> "mesa, hangover-libarm64ecfex"
                "mesa" -> "vulkan-loader-android"
                else -> ""
            }
            val filename = "pool/main/${n.first()}/$n/${n}_${version}_aarch64.deb"
            resources[base + filename] = bytes
            buildString {
                append("Package: $n\nVersion: $version\nArchitecture: aarch64\nInstalled-Size: 10\n")
                if (depends.isNotEmpty()) append("Depends: $depends\n")
                append("Filename: $filename\nSize: ${bytes.size}\nSHA256: ${Hashing.sha256(bytes)}\nDescription: test package $n\n")
            }
        }
        val gz = TestDeb.gz(text.toByteArray())
        val date = DateTimeFormatter.ofPattern("EEE, d MMM yyyy HH:mm:ss 'UTC'", Locale.US).withZone(ZoneOffset.UTC).format(Instant.ofEpochMilli(dateMillis))
        val release = "Origin: Termux\nSuite: $suite\nDate: $date\nArchitectures: aarch64 arm\nComponents: main\n" +
            "SHA256:\n ${Hashing.sha256(gz)} ${gz.size} main/binary-aarch64/Packages.gz\n"
        resources[base + "dists/$suite/InRelease"] = pgp.clearSign(release).toByteArray()
        resources[base + "dists/$suite/main/binary-aarch64/Packages.gz"] = if (tamper) TestDeb.gz((text + "\n# evil\n").toByteArray()) else gz
    }

    companion object {
        fun xkb(): ByteArray = TestDeb.deb(listOf(TestDeb.file(TestDeb.P + "share/xkeyboard-config-2/rules/base", "rules")))
    }
}

class SetupManagerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val pgp = TestPgp()
    private val root get() = File(tmp.root, "runtime")
    private var selfTests = 0

    private class Rig(val manager: SetupManager, val registry: DependencyRegistry, val http: FakeHttp)

    private fun rig(
        repo: TestRepo,
        trusted: PgpPublicKey = pgp.publicKey,
        folder: File = root,
        selfTest: RuntimeSelfTest = RuntimeSelfTest { _, _ -> SelfTestResult(true, "ok") },
        wrap: (String, () -> Unit) -> Unit = { _, run -> run() },
    ): Rig {
        val http = FakeHttp { r, _ ->
            wrap(r.url) {}
            repo.resources[r.url]?.let { serve(it, r) } ?: FakeResponse(404)
        }
        val registry = DependencyRegistry(folder)
        val counting = RuntimeSelfTest { dir, set -> selfTests++; selfTest.run(dir, set) }
        val manager = SetupManager(
            DependencyCatalog.bundled(), http, folder, registry, counting,
            keys = { trusted }, clock = { NOW },
            downloader = Downloader(http, RetryPolicy(2, 1), sleep = {}, freeSpace = { Long.MAX_VALUE }),
        )
        return Rig(manager, registry, http)
    }

    private val activate = InstallOptions(activate = true, includeApk = false)

    @Test fun fullPipelineVerifiesDownloadsInstallsTestsAndActivates() = runTest {
        val r = rig(TestRepo(pgp))
        val plan = r.manager.prepare(device)
        assertTrue(plan.blockers.toString(), plan.canInstall)
        val set = r.manager.install(plan, activate)
        assertEquals(set.id, r.registry.activeSetId())
        assertTrue(File(r.registry.setDir(set.id), "opt/hangover-wine/bin/wine").canExecute())
        assertTrue(File(root, "downloads").listFiles().orEmpty().none { it.name.endsWith(".deb") })
        assertTrue((r.manager.state.value as SetupState.Succeeded).activated)
        assertNotNull(r.registry.lastRelease("termux-x11"))
        assertNotNull(r.registry.lastRelease("termux-main"))
        assertTrue(r.http.requests.all { it.url.startsWith("https://") })
        assertEquals(1, selfTests)
    }

    @Test fun refusesAPackageListSignedByAnUnknownKey() = runTest {
        val r = rig(TestRepo(pgp), trusted = TestPgp().publicKey)
        val e = expectFailure(SetupException::class.java) { r.manager.prepare(device) }
        assertTrue("signature" in e.message!!)
        assertTrue(r.manager.state.value is SetupState.Failed)
        assertFalse(File(root, "downloads").exists())
    }

    @Test fun refusesAPackageListThatDoesNotMatchItsSignedChecksum() = runTest {
        val r = rig(TestRepo(pgp, tamperPackageList = true))
        val e = expectFailure(SetupException::class.java) { r.manager.prepare(device) }
        assertTrue("signed checksum" in e.message!!)
    }

    @Test fun refusesReplayedFutureAndExpiredLists() = runTest {
        val replay = rig(TestRepo(pgp))
        replay.registry.recordRelease("termux-x11", Instant.ofEpochMilli(NOW + 3_600_000).toString())
        assertTrue("older than one seen before" in expectFailure(SetupException::class.java) { replay.manager.prepare(device) }.message!!)

        val old = rig(TestRepo(pgp, dateMillis = NOW - 200 * DAY), folder = tmp.newFolder())
        assertTrue("older than 180 days" in expectFailure(SetupException::class.java) { old.manager.prepare(device) }.message!!)

        val future = rig(TestRepo(pgp, dateMillis = NOW + 3 * DAY), folder = tmp.newFolder())
        assertTrue("future" in expectFailure(SetupException::class.java) { future.manager.prepare(device) }.message!!)
    }

    @Test fun aCorruptPackageIsDiscardedAndNothingIsInstalled() = runTest {
        val repo = TestRepo(pgp)
        val r = rig(repo)
        val plan = r.manager.prepare(device)
        val url = repo.debUrl("mesa")
        repo.resources[url] = repo.resources.getValue(url).copyOf().also { it[100] = (it[100] + 1).toByte() }
        val e = expectFailure(SetupException::class.java) { r.manager.install(plan, activate) }
        assertTrue("checksum" in e.message!!)
        assertTrue(r.registry.data.value.sets.isEmpty())
        assertTrue(File(root, "sets").listFiles().orEmpty().isEmpty())
        assertNull(r.registry.activeSetId())
    }

    @Test fun aSignedButHostilePackageIsRolledBackAndTheOldRuntimeKeepsWorking() = runTest {
        val good = rig(TestRepo(pgp))
        val first = good.manager.install(good.manager.prepare(device), activate)
        val hostile = TestRepo(pgp, wineVersion = "11.17", debs = TestRuntime.debs(hostile = true) + ("xkeyboard-config" to TestRepo.xkb()))
        val r = rig(hostile)
        val e = expectFailure(SetupException::class.java) { r.manager.install(r.manager.prepare(device, refresh = true), activate) }
        assertTrue("climbs out" in e.message!!)
        assertEquals(first.id, r.registry.activeSetId())
        assertTrue(File(r.registry.setDir(first.id), "opt/hangover-wine/bin/wine").isFile)
        assertEquals(listOf(first.id), File(root, "sets").list().orEmpty().toList())
    }

    @Test fun aFailedStartUpCheckPreventsActivation() = runTest {
        val r = rig(TestRepo(pgp), selfTest = RuntimeSelfTest { _, _ -> SelfTestResult(false, "wine crashed") })
        val e = expectFailure(SetupException::class.java) { r.manager.install(r.manager.prepare(device), activate) }
        assertTrue("start-up check" in e.message!!)
        assertNull(r.registry.activeSetId())
        assertEquals(SetStatus.BROKEN, r.registry.data.value.sets.single().status)
    }

    @Test fun neverSwitchesToANewerVersionWithoutBeingAsked() = runTest {
        val old = rig(TestRepo(pgp))
        val first = old.manager.install(old.manager.prepare(device), activate)
        val newer = rig(TestRepo(pgp, wineVersion = "11.17"))
        val plan = newer.manager.prepare(device, refresh = true)
        assertEquals(UpdateStatus.Newer("11.17"), newer.manager.updateStatus(plan))
        val second = newer.manager.install(plan, InstallOptions(activate = false, includeApk = false))
        assertEquals(first.id, newer.registry.activeSetId())
        newer.registry.activate(second.id)
        newer.registry.removeSet(first.id)
        assertEquals(listOf(second.id), newer.registry.data.value.sets.map { it.id })
        assertEquals(UpdateStatus.UpToDate, newer.manager.updateStatus(plan))
    }

    @Test fun theDisplayAppIsOnlyDownloadedWithConsentAndItsChecksumIsEnforced() = runTest {
        val apk = ByteArray(3000) { (it % 7).toByte() }
        val declined = rig(TestRepo(pgp, apk = apk))
        val plan = declined.manager.prepare(device)
        assertNotNull(plan.apk)
        assertEquals(ItemState.WILL_INSTALL, plan.items.first { it.componentId == "DISPLAY_SERVER" }.state)
        val withoutApk = declined.manager.install(plan, activate)
        assertNull(withoutApk.apk)
        assertTrue(declined.http.requests.none { it.url == APK_URL })

        val repo = TestRepo(pgp, apk = apk)
        val accepted = rig(repo, folder = tmp.newFolder())
        val withApk = accepted.manager.install(accepted.manager.prepare(device), InstallOptions(activate = true, includeApk = true))
        assertEquals(Hashing.sha256(apk), withApk.apk!!.sha256)
        assertTrue(apk.contentEquals((accepted.manager.state.value as SetupState.Succeeded).apkFile!!.readBytes()))

        val bad = TestRepo(pgp, apk = apk)
        val rigBad = rig(bad, folder = tmp.newFolder())
        val badPlan = rigBad.manager.prepare(device)
        bad.resources[APK_URL] = apk.copyOf().also { it[5] = (it[5] + 1).toByte() }
        assertTrue("checksum" in expectFailure(SetupException::class.java) { rigBad.manager.install(badPlan, InstallOptions(true, true)) }.message!!)
    }

    @Test fun cancellingKeepsDownloadsAndALaterRunFinishes() = runTest {
        val repo = TestRepo(pgp)
        var armed = true
        val r = rig(repo, wrap = { url, _ -> if (armed && "/mesa_" in url) { armed = false; throw CancellationException("stop") } })
        val plan = r.manager.prepare(device)
        expectFailure(CancellationException::class.java) { r.manager.install(plan, activate) }
        assertTrue(r.manager.state.value is SetupState.Cancelled)
        assertTrue(r.registry.data.value.sets.isEmpty())
        val set = r.manager.install(plan, activate)
        assertEquals(set.id, r.registry.activeSetId())
    }

    @Test fun blockedPlansRefuseToInstall() = runTest {
        val r = rig(TestRepo(pgp))
        val plan = r.manager.prepare(device.copy(abis = listOf("armeabi-v7a")))
        assertFalse(plan.canInstall)
        val e = expectFailure(SetupException::class.java) { r.manager.install(plan, activate) }
        assertTrue("ARM64" in e.message!!)
    }
}
