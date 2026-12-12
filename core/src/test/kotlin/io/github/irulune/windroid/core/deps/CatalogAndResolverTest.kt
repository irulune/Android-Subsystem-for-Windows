package io.github.irulune.windroid.core.deps

import io.github.irulune.windroid.core.deps.catalog.CatalogException
import io.github.irulune.windroid.core.deps.catalog.ComponentStatus
import io.github.irulune.windroid.core.deps.catalog.DependencyCatalog
import io.github.irulune.windroid.core.deps.catalog.TrustLevel
import io.github.irulune.windroid.core.deps.repo.DebPackage
import io.github.irulune.windroid.core.deps.repo.DependencyParser
import io.github.irulune.windroid.core.deps.repo.PackagesParser
import io.github.irulune.windroid.core.deps.resolve.ApkAsset
import io.github.irulune.windroid.core.deps.resolve.DependencyResolver
import io.github.irulune.windroid.core.deps.resolve.DeviceFacts
import io.github.irulune.windroid.core.deps.resolve.GpuKind
import io.github.irulune.windroid.core.deps.resolve.ItemState
import io.github.irulune.windroid.core.deps.resolve.RepoIndex
import io.github.irulune.windroid.core.deps.resolve.SetupPlan
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private const val MAIN_URL = "https://packages.termux.dev/apt/termux-main/"
private const val X11_URL = "https://packages.termux.dev/apt/termux-x11/"

private fun gzResource(path: String): String =
    GZIPInputStream(TestPgp::class.java.getResourceAsStream(path)!!).readBytes().toString(Charsets.UTF_8)

private val mali = DeviceFacts(
    androidSdk = 34, appTargetSdk = 28, abis = listOf("arm64-v8a", "armeabi-v7a"), pageSizeBytes = 4096,
    totalRamBytes = 5_600_000_000, freeStorageBytes = 40_000_000_000, gpu = GpuKind.MALI, gpuName = "Mali-G57 MC2",
    vulkanVersion = "1.1.177", vulkanBcTextures = false, glEsVersion = "3.2", isMediaTek = true,
)
private val apkAsset = ApkAsset("nightly", "termux-x11-default-release.apk", "https://github.com/termux/termux-x11/releases/download/nightly/a.apk", 12_000_000, "ab".repeat(32))

private fun miniCatalog(components: String): String = """
{"schema":1,
 "rules":{"archivePrefix":"data/data/com.termux/files/usr","maxReleaseAgeDays":30,"maxDownloadBytes":1000000000,"maxInstalledBytes":9000000000,
          "preferAlternatives":["vulkan-loader-android"]},
 "sources":[
  {"id":"termux-main","kind":"DEBIAN_REPO","name":"Main","tier":"COMMUNITY","trust":"SIGNED_REPOSITORY","baseUrl":"$MAIN_URL","suite":"stable","component":"main","architecture":"aarch64","keyId":"termux-autobuilds"},
  {"id":"termux-x11","kind":"DEBIAN_REPO","name":"X11","tier":"COMMUNITY","trust":"SIGNED_REPOSITORY","baseUrl":"$X11_URL","suite":"x11","component":"main","architecture":"aarch64","keyId":"termux-autobuilds"}],
 "components":[$components]}"""

private const val WINE_APP = """{"id":"WINE","title":"Wine","description":"d","license":"MIT","status":"AVAILABLE","essential":true,"source":"termux-x11","packages":["app"],"versionFrom":"app"}"""

class CatalogTest {
    @Test fun loadsTheBundledCatalog() {
        val catalog = DependencyCatalog.bundled()
        assertTrue(catalog.component("WINE")!!.essential)
        assertEquals(ComponentStatus.NOT_NEEDED, catalog.component("BOX86")!!.status)
        assertEquals(ComponentStatus.UNAVAILABLE, catalog.component("DXVK")!!.status)
        assertEquals(TrustLevel.PROVIDER_DIGEST, catalog.source("termux-x11-app")!!.trust)
    }

    private fun rejects(text: String) {
        assertThrows(CatalogException::class.java) { DependencyCatalog.parse(text) }
    }

    @Test fun acceptsAMinimalCatalogAndRejectsBrokenOnes() {
        assertNotNull(DependencyCatalog.parse(miniCatalog(WINE_APP)))
        val bundled = resource("/dependency-catalog.json")
        rejects(bundled.replace("\"schema\": 1", "\"schema\": 2"))
        rejects(bundled.replace(MAIN_URL, MAIN_URL.replace("https", "http")))
        rejects(bundled.replace("\"termux-autobuilds\"", "\"somebody-else\""))
        rejects("{ not json")
        rejects(miniCatalog(WINE_APP.replace("\"termux-x11\"", "\"nowhere\"")))
        rejects(miniCatalog(WINE_APP.replace("\"versionFrom\":\"app\"", "\"versionFrom\":\"other\"")))
        rejects(miniCatalog(WINE_APP.replace("\"packages\":[\"app\"]", "\"packages\":[]")))
        rejects(miniCatalog(WINE_APP.replace("\"packages\":[\"app\"]", "\"packages\":[\"app\"],\"requiredFiles\":[\"../etc/passwd\"]")))
        rejects(miniCatalog("""{"id":"X","title":"X","description":"d","license":"MIT","status":"UNAVAILABLE"}"""))
        rejects(miniCatalog("$WINE_APP,$WINE_APP"))
    }
}

class ResolverTest {
    private val resolver = DependencyResolver(DependencyCatalog.bundled())

    private fun realIndexes(edit: (DebPackage) -> DebPackage? = { it }) = listOf(
        RepoIndex("termux-main", MAIN_URL, PackagesParser.parse(gzResource("/fixtures/main.Packages.closure.gz")).mapNotNull(edit)),
        RepoIndex("termux-x11", X11_URL, PackagesParser.parse(gzResource("/fixtures/x11.Packages.closure.gz")).mapNotNull(edit)),
    )

    private fun SetupPlan.names() = packages.map { it.name }.toSet()

    @Test fun resolvesTheRealRuntimeForAMaliPhone() {
        val plan = resolver.resolve(realIndexes(), mali, apkAsset)
        assertEquals(emptyList<String>(), plan.blockers)
        assertTrue(plan.canInstall)
        val names = plan.names()
        assertTrue(names.containsAll(listOf("hangover-wine", "hangover-wowbox64", "hangover-libarm64ecfex", "mesa", "vulkan-loader-android", "xkeyboard-config")))
        assertFalse("vulkan-loader-generic" in names)
        assertTrue(names.none { "freedreno" in it || "turnip" in it })
        assertEquals(1, plan.packages.filter { it.name.startsWith("hangover-") }.map { it.version }.distinct().size)
        assertTrue(plan.packages.size in 50..250)
        assertTrue(plan.downloadBytes in 200_000_000..700_000_000)
        assertTrue(plan.packages.all { it.url.startsWith(MAIN_URL) || it.url.startsWith(X11_URL) })
        assertTrue(plan.packages.all { it.sha256.length == 64 })
        assertEquals(ItemState.WILL_INSTALL, plan.items.first { it.componentId == "WINE" }.state)
        assertEquals(ItemState.UNAVAILABLE, plan.items.first { it.componentId == "DXVK" }.state)
        assertEquals(ItemState.NOT_NEEDED, plan.items.first { it.componentId == "BOX86" }.state)
        val graphics = plan.items.first { it.componentId == "GRAPHICS_DRIVER" }.note.orEmpty()
        assertTrue("Mali" in graphics && "Adreno-only" in graphics)
        assertNotNull(plan.apk)
        assertEquals(TrustLevel.PROVIDER_DIGEST, plan.items.first { it.componentId == "DISPLAY_SERVER" }.trust)
    }

    @Test fun neverInstallsTurnipAutomaticallyEvenOnAdreno() {
        val plan = resolver.resolve(realIndexes(), mali.copy(gpu = GpuKind.ADRENO, isMediaTek = false), apkAsset)
        assertTrue(plan.names().none { "freedreno" in it || "turnip" in it })
        assertTrue("Turnip" in plan.items.first { it.componentId == "GRAPHICS_DRIVER" }.note.orEmpty())
    }

    @Test fun blocksPhonesThatCannotRunTheRuntime() {
        assertTrue(resolver.resolve(realIndexes(), mali.copy(abis = listOf("armeabi-v7a")), apkAsset).blockers.any { "ARM64" in it })
        assertTrue(resolver.resolve(realIndexes(), mali.copy(appTargetSdk = 34), apkAsset).blockers.any { "API 29" in it })
        assertTrue(resolver.resolve(realIndexes(), mali.copy(freeStorageBytes = 500_000_000), apkAsset).blockers.any { "Not enough free storage" in it })
        assertTrue(resolver.resolve(realIndexes(), mali.copy(androidSdk = 24), apkAsset).blockers.isNotEmpty())
        assertFalse(resolver.resolve(realIndexes(), mali.copy(abis = listOf("x86_64")), apkAsset).canInstall)
    }

    @Test fun warnsButStillAllowsSmallRamAndBigPages() {
        val plan = resolver.resolve(realIndexes(), mali.copy(totalRamBytes = 3_000_000_000, pageSizeBytes = 16384), apkAsset)
        assertTrue(plan.canInstall)
        assertEquals(2, plan.warnings.size)
    }

    @Test fun refusesAHalfUpdatedWineSet() {
        val plan = resolver.resolve(realIndexes { if (it.name == "hangover-wowbox64") it.copy(version = "99.0") else it }, mali, apkAsset)
        assertTrue(plan.blockers.any { "mid-update" in it })
        assertFalse(plan.canInstall)
    }

    @Test fun reportsMissingDependenciesAndMissingEssentials() {
        val noLlvm = resolver.resolve(realIndexes { if (it.name == "libllvm") null else it }, mali, apkAsset)
        assertTrue(noLlvm.blockers.any { "Missing dependency" in it && "libllvm" in it })
        val noWine = resolver.resolve(realIndexes { if (it.name == "hangover-wine") null else it }, mali, apkAsset)
        assertTrue(noWine.blockers.any { "Wine (Hangover) can't be set up" in it })
    }

    @Test fun displayServerNeedsAChecksumedRelease() {
        val noDigest = resolver.resolve(realIndexes(), mali, apkAsset.copy(sha256 = null))
        assertEquals(ItemState.UNAVAILABLE, noDigest.items.first { it.componentId == "DISPLAY_SERVER" }.state)
        assertEquals(null, noDigest.apk)
        assertTrue(noDigest.canInstall)
        val offline = resolver.resolve(realIndexes(), mali, null)
        assertEquals(ItemState.UNAVAILABLE, offline.items.first { it.componentId == "DISPLAY_SERVER" }.state)
        assertTrue(offline.canInstall)
    }
}

class ResolverRulesTest {
    private val catalog = DependencyCatalog.parse(miniCatalog(WINE_APP))

    private fun pkg(name: String, version: String = "1.0", depends: String = "", provides: String = "", arch: String = "aarch64") = DebPackage(
        name, version, arch, DependencyParser.parse(depends), DependencyParser.parseProvides(provides),
        "pool/$name.deb", 100, "a".repeat(64), 1000, null, null, null,
    )

    private fun plan(vararg packages: DebPackage): SetupPlan = DependencyResolver(catalog).resolve(
        listOf(
            RepoIndex("termux-main", MAIN_URL, listOf(pkg("vulkan-loader-android"))),
            RepoIndex("termux-x11", X11_URL, packages.toList()),
        ),
        mali, null,
    )

    @Test fun picksThePreferredAlternativeAndFollowsVirtualPackages() {
        val p = plan(pkg("app", depends = "loader-generic | vulkan-loader-android, gl"), pkg("loader-generic"), pkg("glimpl", provides = "gl"))
        val names = p.packages.map { it.name }
        assertTrue("vulkan-loader-android" in names)
        assertFalse("loader-generic" in names)
        assertTrue("glimpl" in names)
    }

    @Test fun honoursVersionConstraints() {
        assertEquals(emptyList<String>(), plan(pkg("app", depends = "lib (<< 2)"), pkg("lib", version = "1.5")).blockers)
        val tooNew = plan(pkg("app", depends = "lib (<< 2)"), pkg("lib", version = "2.0"))
        assertTrue(tooNew.blockers.any { "lib (<< 2)" in it })
    }

    @Test fun ignoresOtherArchitecturesAndSurvivesCycles() {
        assertEquals(emptyList<String>(), plan(pkg("app", depends = "a"), pkg("a", depends = "b"), pkg("b", depends = "a")).blockers)
        val wrongArch = plan(pkg("app", depends = "armonly"), pkg("armonly", arch = "arm"))
        assertTrue(wrongArch.blockers.any { "armonly" in it })
    }
}
