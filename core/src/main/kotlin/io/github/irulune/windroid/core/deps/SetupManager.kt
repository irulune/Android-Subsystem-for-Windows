package io.github.irulune.windroid.core.deps

import io.github.irulune.windroid.core.deps.catalog.DependencyCatalog
import io.github.irulune.windroid.core.deps.catalog.SourceKind
import io.github.irulune.windroid.core.deps.catalog.CatalogSource
import io.github.irulune.windroid.core.deps.download.Downloader
import io.github.irulune.windroid.core.deps.install.SetInstaller
import io.github.irulune.windroid.core.deps.net.HttpClient
import io.github.irulune.windroid.core.deps.net.HttpRequest
import io.github.irulune.windroid.core.deps.net.HttpStatusException
import io.github.irulune.windroid.core.deps.pgp.ClearSign
import io.github.irulune.windroid.core.deps.pgp.PgpException
import io.github.irulune.windroid.core.deps.pgp.PgpPublicKey
import io.github.irulune.windroid.core.deps.pgp.TrustedKeys
import io.github.irulune.windroid.core.deps.registry.DependencyRegistry
import io.github.irulune.windroid.core.deps.registry.InstalledSet
import io.github.irulune.windroid.core.deps.repo.PackagesParser
import io.github.irulune.windroid.core.deps.repo.ReleaseInfo
import io.github.irulune.windroid.core.deps.resolve.ApkAsset
import io.github.irulune.windroid.core.deps.resolve.DependencyResolver
import io.github.irulune.windroid.core.deps.resolve.DeviceFacts
import io.github.irulune.windroid.core.deps.resolve.RepoIndex
import io.github.irulune.windroid.core.deps.resolve.SetupPlan
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

class SetupException(message: String, cause: Throwable? = null) : Exception(message, cause)

enum class SetupPhase { CHECKING_SOURCES, PLANNING, DOWNLOADING, INSTALLING, TESTING, ACTIVATING }

sealed interface SetupState {
    data object Idle : SetupState

    data class Working(val phase: SetupPhase, val label: String, val bytesDone: Long = 0, val bytesTotal: Long? = null) : SetupState

    data class Planned(val plan: SetupPlan) : SetupState

    data class Succeeded(val set: InstalledSet, val activated: Boolean, val apkFile: File?) : SetupState

    data class Failed(val message: String, val phase: SetupPhase?) : SetupState

    data object Cancelled : SetupState
}

data class SelfTestResult(val ok: Boolean, val message: String)

/** Starts the freshly installed runtime in the smallest way that proves it can load. */
fun interface RuntimeSelfTest {
    suspend fun run(setDir: File, set: InstalledSet): SelfTestResult
}

/** [includeApk] is the user's explicit consent to the weaker, host-checksum-only verification. */
data class InstallOptions(val activate: Boolean, val includeApk: Boolean)

sealed interface UpdateStatus {
    data object NoRuntime : UpdateStatus

    data object UpToDate : UpdateStatus

    data class Newer(val version: String) : UpdateStatus
}

/**
 * Runs the whole automatic setup: look at the signed package lists, choose a compatible set,
 * download and verify it, install it atomically, test it, and only then (with consent) activate it.
 */
class SetupManager(
    private val catalog: DependencyCatalog,
    private val http: HttpClient,
    private val root: File,
    private val registry: DependencyRegistry,
    private val selfTest: RuntimeSelfTest,
    private val keys: (String) -> PgpPublicKey? = { TrustedKeys.byId(it) },
    private val clock: () -> Long = System::currentTimeMillis,
    private val downloader: Downloader = Downloader(http),
    private val installer: SetInstaller = SetInstaller(root, catalog, clock),
) {
    private val mutableState = MutableStateFlow<SetupState>(SetupState.Idle)
    val state: StateFlow<SetupState> = mutableState.asStateFlow()
    private var phase: SetupPhase? = null

    private fun work(phase: SetupPhase, label: String, done: Long = 0, total: Long? = null) {
        this.phase = phase
        mutableState.value = SetupState.Working(phase, label, done, total)
    }

    private suspend fun <T> guarded(block: suspend () -> T): T {
        try {
            return block()
        } catch (e: CancellationException) {
            mutableState.value = SetupState.Cancelled
            throw e
        } catch (e: SetupException) {
            mutableState.value = SetupState.Failed(e.message ?: "Setup failed", phase)
            throw e
        } catch (e: Exception) {
            val message = e.message ?: e.javaClass.simpleName
            mutableState.value = SetupState.Failed(message, phase)
            throw SetupException(message, e)
        }
    }

    /** Fetches and verifies every package list, then chooses what to install. Nothing is downloaded yet. */
    suspend fun prepare(device: DeviceFacts): SetupPlan = guarded {
        withContext(Dispatchers.IO) {
            work(SetupPhase.CHECKING_SOURCES, "Checking the signed package lists")
            val indexes = catalog.sources.filter { it.kind == SourceKind.DEBIAN_REPO }.map { loadIndex(it) }
            val apk = lookupApk()
            work(SetupPhase.PLANNING, "Choosing compatible versions")
            val plan = DependencyResolver(catalog).resolve(indexes, device, apk)
            mutableState.value = SetupState.Planned(plan)
            plan
        }
    }

    fun updateStatus(plan: SetupPlan): UpdateStatus {
        val active = registry.activeSet() ?: return UpdateStatus.NoRuntime
        val installed = active.version("WINE")?.let { DebianVersion.parseOrNull(it) } ?: return UpdateStatus.NoRuntime
        val offered = plan.items.firstOrNull { it.componentId == "WINE" }?.version ?: return UpdateStatus.UpToDate
        val newer = DebianVersion.parseOrNull(offered)
        return if (newer != null && newer > installed) UpdateStatus.Newer(offered) else UpdateStatus.UpToDate
    }

    suspend fun install(plan: SetupPlan, options: InstallOptions): InstalledSet = guarded {
        if (!plan.canInstall) throw SetupException("Setup can't continue: ${plan.blockers.joinToString(" ")}")
        val downloads = File(root, "downloads")
        val withApk = options.includeApk && plan.apk != null
        val total = plan.packages.sumOf { it.sizeBytes } + (if (withApk) plan.apk?.sizeBytes ?: 0L else 0L)
        var done = 0L
        val files = LinkedHashMap<String, File>()
        for ((index, pkg) in plan.packages.withIndex()) {
            val label = "Downloading ${pkg.name} (${index + 1} of ${plan.packages.size})"
            val before = done
            work(SetupPhase.DOWNLOADING, label, done, total)
            val target = File(downloads, "${pkg.name}_${clean(pkg.version)}.deb")
            downloader.download(pkg.url, target, pkg.sha256, pkg.sizeBytes, catalog.rules.maxDownloadBytes) {
                mutableState.value = SetupState.Working(SetupPhase.DOWNLOADING, label, before + it.bytesDone, total)
            }
            done += pkg.sizeBytes
            files[pkg.name] = target
        }
        var apkFile: File? = null
        val apk = plan.apk
        if (withApk && apk != null) {
            val label = "Downloading ${apk.name}"
            val before = done
            work(SetupPhase.DOWNLOADING, label, done, total)
            apkFile = downloader.download(apk.url, File(downloads, clean(apk.name)), apk.sha256, apk.sizeBytes, catalog.rules.maxDownloadBytes) {
                mutableState.value = SetupState.Working(SetupPhase.DOWNLOADING, label, before + it.bytesDone, total)
            }
        }

        work(SetupPhase.INSTALLING, "Unpacking and checking files", 0, plan.installedBytes)
        val setId = "hangover-${clean(plan.items.firstOrNull { it.componentId == "WINE" }?.version ?: "unknown")}-${clock()}"
        val set = withContext(Dispatchers.IO) {
            installer.install(setId, plan, files, apkFile != null) {
                mutableState.value = SetupState.Working(SetupPhase.INSTALLING, "Unpacking and checking files", it, plan.installedBytes)
            }
        }
        registry.addSet(set)

        work(SetupPhase.TESTING, "Checking that the runtime starts")
        val result = selfTest.run(registry.setDir(setId), set)
        if (!result.ok) {
            registry.markBroken(setId, result.message)
            throw SetupException("The new runtime did not pass its start-up check, so it was not activated: ${result.message}")
        }
        var activated = false
        if (options.activate) {
            work(SetupPhase.ACTIVATING, "Switching to the new runtime")
            registry.activate(setId)
            activated = true
        }
        files.values.forEach { it.delete() } // the unpacked copy is what counts now
        mutableState.value = SetupState.Succeeded(set, activated, apkFile)
        set
    }

    fun reset() {
        mutableState.value = SetupState.Idle
    }

    private fun clean(text: String): String = text.replace(Regex("[^A-Za-z0-9._-]"), "_").take(60)

    private fun loadIndex(source: CatalogSource): RepoIndex {
        val base = source.baseUrl ?: throw SetupException("${source.name} has no address")
        val key = source.keyId?.let { keys(it) } ?: throw SetupException("${source.name}: its signing key is not trusted by this app")
        val signed = fetchBytes("${base}dists/${source.suite}/InRelease", 2_000_000)
        val verified = try {
            ClearSign.verify(signed.toString(Charsets.UTF_8), listOf(key))
        } catch (e: PgpException) {
            throw SetupException("${source.name}: the package list's signature is not valid (${e.message}). Nothing was downloaded.", e)
        }
        val release = ReleaseInfo.parse(verified.text)
        val date = release.date ?: throw SetupException("${source.name}: the signed package list has no date")
        checkFresh(source, release, date)
        val arch = source.architecture ?: throw SetupException("${source.name} has no architecture")
        if (arch !in release.architectures) throw SetupException("${source.name} does not offer $arch packages")
        val path = "${source.component}/binary-$arch/Packages.gz"
        val entry = release.entry(path) ?: throw SetupException("${source.name}: the signed list does not include $path")
        val mismatch = "${source.name}: the package list does not match its signed checksum, so it was discarded"
        val gz = try {
            fetchBytes("${base}dists/${source.suite}/$path", entry.size)
        } catch (e: SetupException) {
            throw SetupException(mismatch, e) // more data than the signed size is a mismatch too
        }
        if (gz.size.toLong() != entry.size || Hashing.sha256(gz) != entry.sha256) throw SetupException(mismatch)
        val text = GZIPInputStream(gz.inputStream()).use { readLimited(it, 400L * 1024 * 1024) }
        registry.recordRelease(source.id, date.toString())
        return RepoIndex(source.id, base, PackagesParser.parse(text.toString(Charsets.UTF_8)))
    }

    private fun checkFresh(source: CatalogSource, release: ReleaseInfo, date: Instant) {
        val now = Instant.ofEpochMilli(clock())
        if (date.isAfter(now.plus(1, ChronoUnit.DAYS))) {
            throw SetupException("${source.name}: the package list is dated in the future. Check your phone's clock.")
        }
        if (date.isBefore(now.minus(catalog.rules.maxReleaseAgeDays.toLong(), ChronoUnit.DAYS))) {
            throw SetupException("${source.name}: the package list is older than ${catalog.rules.maxReleaseAgeDays} days")
        }
        val validUntil = release.validUntil
        if (validUntil != null && validUntil.isBefore(now)) throw SetupException("${source.name}: the package list has expired")
        val previous = registry.lastRelease(source.id)?.let { runCatching { Instant.parse(it) }.getOrNull() }
        if (previous != null && date.isBefore(previous)) {
            throw SetupException("${source.name}: the package list is older than one seen before. It may have been replaced; refusing to use it.")
        }
    }

    private fun lookupApk(): ApkAsset? {
        val component = catalog.components.firstOrNull { it.apkSource != null } ?: return null
        val source = component.apkSource?.let { catalog.source(it) } ?: return null
        val repo = source.repo ?: return null
        return try {
            val json = Json.parseToJsonElement(fetchBytes("https://api.github.com/repos/$repo/releases/tags/${source.tag}", 4_000_000).toString(Charsets.UTF_8)).jsonObject
            val asset = json["assets"]?.jsonArray?.map { it.jsonObject }?.firstOrNull { it["name"]?.jsonPrimitive?.contentOrNull == source.asset } ?: return null
            val url = asset["browser_download_url"]?.jsonPrimitive?.contentOrNull ?: return null
            val digest = asset["digest"]?.jsonPrimitive?.contentOrNull?.removePrefix("sha256:")?.lowercase()
            val valid = digest?.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
            ApkAsset(source.tag ?: "", source.asset ?: "", url, asset["size"]?.jsonPrimitive?.longOrNull, valid)
        } catch (e: IOException) {
            null // a missing release only makes the display server unavailable
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    private fun fetchBytes(url: String, maxBytes: Long): ByteArray {
        http.open(HttpRequest(url)).use { response ->
            if (response.status != 200) throw HttpStatusException(response.status, "The server answered ${response.status} for $url")
            val declared = response.contentLength
            if (declared != null && declared > maxBytes) throw SetupException("$url is larger than expected")
            return response.body.use { readLimited(it, maxBytes) }
        }
    }

    private fun readLimited(input: java.io.InputStream, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw SetupException("A download was larger than expected")
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }
}
