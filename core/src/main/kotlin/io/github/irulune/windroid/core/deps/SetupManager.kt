package io.github.irulune.windroid.core.deps

import io.github.irulune.windroid.core.deps.cache.PackageListCache
import io.github.irulune.windroid.core.deps.catalog.CatalogSource
import io.github.irulune.windroid.core.deps.catalog.DependencyCatalog
import io.github.irulune.windroid.core.deps.catalog.SourceKind
import io.github.irulune.windroid.core.deps.catalog.TrustLevel
import io.github.irulune.windroid.core.deps.download.DownloadProgress
import io.github.irulune.windroid.core.deps.download.Downloader
import io.github.irulune.windroid.core.deps.install.SetInstaller
import io.github.irulune.windroid.core.deps.net.HttpClient
import io.github.irulune.windroid.core.deps.net.HttpRequest
import io.github.irulune.windroid.core.deps.net.HttpStatusException
import io.github.irulune.windroid.core.deps.pgp.ClearSign
import io.github.irulune.windroid.core.deps.pgp.PgpException
import io.github.irulune.windroid.core.deps.pgp.PgpPublicKey
import io.github.irulune.windroid.core.deps.pgp.TrustedKeys
import io.github.irulune.windroid.core.deps.registry.ApkRecord
import io.github.irulune.windroid.core.deps.registry.DependencyRegistry
import io.github.irulune.windroid.core.deps.registry.InstalledSet
import io.github.irulune.windroid.core.deps.repo.DebPackage
import io.github.irulune.windroid.core.deps.repo.PackagesParser
import io.github.irulune.windroid.core.deps.repo.ReleaseInfo
import io.github.irulune.windroid.core.deps.resolve.ApkAsset
import io.github.irulune.windroid.core.deps.resolve.DependencyResolver
import io.github.irulune.windroid.core.deps.resolve.DeviceFacts
import io.github.irulune.windroid.core.deps.resolve.PlannedPackage
import io.github.irulune.windroid.core.deps.resolve.RepoIndex
import io.github.irulune.windroid.core.deps.resolve.SetupPlan
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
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
@Serializable
data class InstallOptions(val activate: Boolean, val includeApk: Boolean)

/** An install that was started but never finished, kept so it can continue after the app was killed. */
@Serializable
data class PendingSetup(
    val plan: SetupPlan,
    val options: InstallOptions,
    val setId: String,
    val startedAtMillis: Long,
    val attempts: Int = 0,
)

sealed interface UpdateStatus {
    data object NoRuntime : UpdateStatus

    data object UpToDate : UpdateStatus

    data class Newer(val version: String) : UpdateStatus

    /** The same Wine version, built from different packages (for example a component that was added). */
    data class Changed(val version: String) : UpdateStatus
}

/**
 * Runs the whole automatic setup: look at the signed package lists, choose a compatible set,
 * download and verify it, install it atomically, test it, and only then (with consent) activate it.
 *
 * Everything that costs time is resumable. Verified package lists are reused for a week (and
 * re-verified on every use), downloads continue from their partial files, unpacked packages are
 * remembered, and a complete set that is already on disk is adopted instead of installed again.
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
    private val cache: PackageListCache = PackageListCache(root),
) {
    private val mutableState = MutableStateFlow<SetupState>(SetupState.Idle)
    val state: StateFlow<SetupState> = mutableState.asStateFlow()
    private var phase: SetupPhase? = null
    private val stateJson = Json { encodeDefaults = true; ignoreUnknownKeys = true }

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

    private class LoadedList(val index: RepoIndex, val checkedAtMillis: Long)

    /**
     * Checks the signed package lists and chooses what to install; nothing large is downloaded.
     * Lists verified within the last [io.github.irulune.windroid.core.deps.catalog.CatalogRules.listCacheDays]
     * days are reused (after being verified again) unless [refresh] is set.
     */
    suspend fun prepare(device: DeviceFacts, refresh: Boolean = false): SetupPlan = guarded {
        withContext(Dispatchers.IO) {
            work(SetupPhase.CHECKING_SOURCES, if (refresh) "Refreshing the signed package lists" else "Checking the signed package lists")
            val lists = catalog.sources.filter { it.kind == SourceKind.DEBIAN_REPO }.map { loadIndex(it, refresh) }
            val apk = lookupApk()
            work(SetupPhase.PLANNING, "Choosing compatible versions")
            val plan = DependencyResolver(catalog)
                .resolve(lists.map { it.index }, device, apk)
                .copy(listsCheckedAtMillis = lists.minOfOrNull { it.checkedAtMillis })
            mutableState.value = SetupState.Planned(plan)
            plan
        }
    }

    fun updateStatus(plan: SetupPlan): UpdateStatus {
        val active = registry.activeSet() ?: return UpdateStatus.NoRuntime
        val installed = active.version("WINE")?.let { DebianVersion.parseOrNull(it) } ?: return UpdateStatus.NoRuntime
        val offered = plan.items.firstOrNull { it.componentId == "WINE" }?.version ?: return UpdateStatus.UpToDate
        val newer = DebianVersion.parseOrNull(offered)
        return when {
            newer != null && newer > installed -> UpdateStatus.Newer(offered)
            active.id == setIdFor(plan) -> UpdateStatus.UpToDate
            newer != null && newer.compareTo(installed) == 0 -> UpdateStatus.Changed(offered)
            else -> UpdateStatus.UpToDate
        }
    }

    suspend fun install(plan: SetupPlan, options: InstallOptions): InstalledSet = guarded {
        if (!plan.canInstall) throw SetupException("Setup can't continue: ${plan.blockers.joinToString(" ")}")
        val setId = setIdFor(plan)
        val attempts = (pending()?.takeIf { it.setId == setId }?.attempts ?: 0) + 1
        writePending(PendingSetup(plan, options, setId, clock(), attempts))
        try {
            val set = runInstall(plan, options, setId)
            discardPending()
            set
        } catch (e: Exception) {
            discardPending() // finished, failed or stopped on purpose; only a killed process leaves the record behind
            throw e
        }
    }

    /** An install that was cut short, if any, with everything needed to continue it. */
    fun pending(): PendingSetup? {
        val file = pendingFile()
        if (!file.isFile) return null
        return try {
            stateJson.decodeFromString(PendingSetup.serializer(), file.readText())
        } catch (e: Exception) {
            file.delete()
            null
        }
    }

    /** False after a few automatic attempts, so a crash loop cannot keep restarting the same install. */
    fun canAutoResume(): Boolean = (pending()?.attempts ?: Int.MAX_VALUE) < MAX_AUTO_ATTEMPTS

    suspend fun resumePending(): InstalledSet {
        val saved = pending() ?: throw SetupException("There is no interrupted setup to resume.")
        return install(saved.plan, saved.options)
    }

    fun discardPending() {
        pendingFile().delete()
    }

    fun reset() {
        mutableState.value = SetupState.Idle
    }

    private fun pendingFile() = File(root, "setup-pending.json")

    private fun writePending(pending: PendingSetup) {
        root.mkdirs()
        val temp = File(root, "setup-pending.json.tmp")
        temp.writeText(stateJson.encodeToString(PendingSetup.serializer(), pending))
        Files.move(temp.toPath(), pendingFile().toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    /** The same plan always gets the same id, which is what lets an interrupted install be continued or recognised. */
    private fun setIdFor(plan: SetupPlan): String {
        val digest = Hashing.sha256(plan.packages.sortedBy { it.name }.joinToString("\n") { "${it.name} ${it.version} ${it.sha256}" }.toByteArray()).take(10)
        val wine = clean(plan.items.firstOrNull { it.componentId == "WINE" }?.version ?: "unknown")
        return "hangover-$wine-$digest"
    }

    private fun debName(pkg: PlannedPackage) = "${pkg.name}_${clean(pkg.version)}.deb"

    private suspend fun fetch(url: String, target: File, sha256: String, size: Long?, onProgress: (DownloadProgress) -> Unit): File = try {
        downloader.download(url, target, sha256, size, catalog.rules.maxDownloadBytes, onProgress)
    } catch (e: HttpStatusException) {
        if (e.status == 404 || e.status == 410) {
            cache.clear()
            throw SetupException("A file in the saved package lists is no longer on the server. The saved lists were cleared; scan again to get the current ones.", e)
        }
        throw e
    }

    private suspend fun runInstall(plan: SetupPlan, options: InstallOptions, setId: String): InstalledSet {
        val downloads = File(root, "downloads")
        withContext(Dispatchers.IO) { cleanupStale(setId, plan, downloads) }
        val existing = withContext(Dispatchers.IO) { installer.existing(setId, plan) }
        val unpacked = if (existing == null) installer.finishedPackages(setId) else emptySet()
        val toFetch = if (existing == null) plan.packages.filter { it.name !in unpacked } else emptyList()
        val apk = plan.apk?.takeIf { options.includeApk }
        val total = toFetch.sumOf { it.sizeBytes } + (apk?.sizeBytes ?: 0L)
        var done = 0L
        val files = LinkedHashMap<String, File>()
        for ((index, pkg) in toFetch.withIndex()) {
            val label = "Downloading ${pkg.name} (${index + 1} of ${toFetch.size})"
            val before = done
            work(SetupPhase.DOWNLOADING, label, done, total)
            files[pkg.name] = fetch(pkg.url, File(downloads, debName(pkg)), pkg.sha256, pkg.sizeBytes) {
                mutableState.value = SetupState.Working(SetupPhase.DOWNLOADING, label, before + it.bytesDone, total)
            }
            done += pkg.sizeBytes
        }
        var apkFile: File? = null
        if (apk != null) {
            val label = "Downloading ${apk.name}"
            val before = done
            work(SetupPhase.DOWNLOADING, label, done, total)
            apkFile = fetch(apk.url, File(downloads, clean(apk.name)), apk.sha256, apk.sizeBytes) {
                mutableState.value = SetupState.Working(SetupPhase.DOWNLOADING, label, before + it.bytesDone, total)
            }
        }
        val apkDownloaded = apkFile != null
        val job = currentCoroutineContext()[Job]
        val unpackLabel = if (existing != null) "This version is already installed" else "Unpacking and checking files"
        work(SetupPhase.INSTALLING, unpackLabel, 0, plan.installedBytes)
        var written = 0L
        val installed = existing ?: withContext(Dispatchers.IO) {
            installer.install(
                setId,
                plan,
                files,
                apkDownloaded,
                onBytes = { bytes ->
                    written += bytes
                    mutableState.value = SetupState.Working(SetupPhase.INSTALLING, unpackLabel, written, plan.installedBytes)
                },
                onPackage = { name, skipped -> if (skipped) written += plan.packages.first { it.name == name }.installedBytes },
                checkCancelled = { job?.ensureActive() },
            )
        }
        val recorded = if (apkDownloaded && apk != null && installed.apk == null) {
            installed.copy(apk = ApkRecord(apk.name, apk.tag, apk.sha256, TrustLevel.PROVIDER_DIGEST))
        } else {
            installed
        }
        registry.addSet(recorded)

        work(SetupPhase.TESTING, "Checking that the runtime starts")
        val result = selfTest.run(registry.setDir(setId), recorded)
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
        mutableState.value = SetupState.Succeeded(recorded, activated, apkFile)
        return recorded
    }

    /** Leftovers of other or abandoned installs would otherwise sit on the phone for gigabytes. */
    private fun cleanupStale(setId: String, plan: SetupPlan, downloads: File) {
        File(root, "staging").listFiles()?.filter { it.name != setId }?.forEach { it.deleteRecursively() }
        val keep = HashSet<String>()
        for (pkg in plan.packages) {
            keep.add(debName(pkg))
            keep.add(debName(pkg) + ".part")
        }
        plan.apk?.let {
            keep.add(clean(it.name))
            keep.add(clean(it.name) + ".part")
        }
        downloads.listFiles()?.filter { it.isFile && it.name !in keep }?.forEach { it.delete() }
    }

    private fun clean(text: String): String = text.replace(Regex("[^A-Za-z0-9._-]"), "_").take(60)

    private class Verified(val release: ReleaseInfo, val date: Instant)

    private fun listPath(source: CatalogSource): String = "${source.component}/binary-${source.architecture}/Packages.gz"

    private fun mismatch(source: CatalogSource) = "${source.name}: the package list does not match its signed checksum, so it was discarded"

    private fun loadIndex(source: CatalogSource, refresh: Boolean): LoadedList {
        val base = source.baseUrl ?: throw SetupException("${source.name} has no address")
        val key = source.keyId?.let { keys(it) } ?: throw SetupException("${source.name}: its signing key is not trusted by this app")
        val ttlMillis = catalog.rules.listCacheDays * DAY_MILLIS
        val saved = if (refresh) null else cache.load(source.id)
        if (saved != null && clock() - saved.fetchedAtMillis in 0L until ttlMillis) {
            try {
                val checked = verifyRelease(source, key, saved.inRelease)
                val packages = checkedPackages(source, checked.release, saved.packagesGz)
                return LoadedList(RepoIndex(source.id, base, packages), saved.fetchedAtMillis)
            } catch (e: Exception) {
                // the saved copy is damaged, expired or no longer acceptable: ask the network instead
            }
        }
        val signed = fetchBytes("${base}dists/${source.suite}/InRelease", 2_000_000)
        val checked = verifyRelease(source, key, signed)
        val entry = checked.release.entry(listPath(source)) ?: throw SetupException("${source.name}: the signed list does not include ${listPath(source)}")
        val gz = try {
            fetchBytes("${base}dists/${source.suite}/${listPath(source)}", entry.size)
        } catch (e: SetupException) {
            throw SetupException(mismatch(source), e) // more data than the signed size is a mismatch too
        }
        val packages = checkedPackages(source, checked.release, gz)
        registry.recordRelease(source.id, checked.date.toString())
        val now = clock()
        cache.store(source.id, signed, gz, now)
        return LoadedList(RepoIndex(source.id, base, packages), now)
    }

    private fun verifyRelease(source: CatalogSource, key: PgpPublicKey, signed: ByteArray): Verified {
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
        return Verified(release, date)
    }

    private fun checkedPackages(source: CatalogSource, release: ReleaseInfo, gz: ByteArray): List<DebPackage> {
        val path = listPath(source)
        val entry = release.entry(path) ?: throw SetupException("${source.name}: the signed list does not include $path")
        if (gz.size.toLong() != entry.size || Hashing.sha256(gz) != entry.sha256) throw SetupException(mismatch(source))
        val text = GZIPInputStream(gz.inputStream()).use { readLimited(it, 400L * 1024 * 1024) }
        return PackagesParser.parse(text.toString(Charsets.UTF_8))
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

    private fun readLimited(input: InputStream, maxBytes: Long): ByteArray {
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

    private companion object {
        const val DAY_MILLIS = 86_400_000L
        const val MAX_AUTO_ATTEMPTS = 3
    }
}
