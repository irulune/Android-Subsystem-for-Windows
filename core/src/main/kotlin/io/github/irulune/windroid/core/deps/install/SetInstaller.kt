package io.github.irulune.windroid.core.deps.install

import io.github.irulune.windroid.core.deps.Hashing
import io.github.irulune.windroid.core.deps.catalog.ComponentStatus
import io.github.irulune.windroid.core.deps.catalog.DependencyCatalog
import io.github.irulune.windroid.core.deps.catalog.TrustLevel
import io.github.irulune.windroid.core.deps.registry.ApkRecord
import io.github.irulune.windroid.core.deps.registry.ComponentRecord
import io.github.irulune.windroid.core.deps.registry.DependencyRegistry
import io.github.irulune.windroid.core.deps.registry.InstalledSet
import io.github.irulune.windroid.core.deps.registry.PackageRecord
import io.github.irulune.windroid.core.deps.resolve.ItemState
import io.github.irulune.windroid.core.deps.resolve.SetupPlan
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.concurrent.CancellationException
import kotlinx.serialization.json.Json

class InstallException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Builds a runtime set in a staging folder, checks it, and only then renames it into `sets/`.
 *
 * The staging folder remembers which packages are fully unpacked, so an install that was cut short
 * (the app was closed, the phone restarted) continues instead of starting over. A real failure
 * deletes the staging folder, so a half-installed set never exists and any previously installed set
 * is untouched.
 */
class SetInstaller(
    private val root: File,
    private val catalog: DependencyCatalog,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { prettyPrint = true; encodeDefaults = true; ignoreUnknownKeys = true }

    /** A complete, valid set for this plan, if one is already on disk (for example after a crash right after the rename). */
    fun existing(setId: String, plan: SetupPlan): InstalledSet? {
        val dir = File(File(root, "sets"), setId)
        val manifest = File(dir, MANIFEST)
        if (!manifest.isFile) return null
        return try {
            val record = json.decodeFromString(InstalledSet.serializer(), manifest.readText())
            if (record.id != setId) return null
            validate(dir, plan)
            record
        } catch (e: Exception) {
            null
        }
    }

    /** Packages of an unfinished install that are already fully unpacked. */
    fun finishedPackages(setId: String): Set<String> {
        val progress = File(File(File(root, "staging"), setId), PROGRESS)
        if (!progress.isFile) return emptySet()
        return progress.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }

    fun install(
        setId: String,
        plan: SetupPlan,
        debs: Map<String, File>,
        includeApk: Boolean,
        onBytes: (Long) -> Unit = {},
        onPackage: (name: String, skipped: Boolean) -> Unit = { _, _ -> },
        checkCancelled: () -> Unit = {},
    ): InstalledSet {
        if (!DependencyRegistry.SAFE_ID.matches(setId)) throw InstallException("Unsafe version id")
        val finalDir = File(File(root, "sets"), setId)
        if (finalDir.exists()) {
            existing(setId, plan)?.let { return it }
            finalDir.deleteRecursively() // the same plan but damaged: replace it
        }
        val staging = File(File(root, "staging"), setId)
        val progress = File(staging, PROGRESS)
        val finished = LinkedHashSet<String>()
        if (staging.isDirectory && progress.isFile) {
            finished.addAll(finishedPackages(setId))
        } else {
            staging.deleteRecursively()
        }
        staging.mkdirs()
        try {
            val limits = ExtractLimits(maxTotalBytes = catalog.rules.maxInstalledBytes / 10 * 11)
            val extractor = PrefixExtractor(staging, catalog.rules.archivePrefix, limits)
            for (pkg in plan.packages) {
                checkCancelled()
                if (pkg.name in finished) {
                    onPackage(pkg.name, true)
                    continue
                }
                val deb = debs[pkg.name] ?: throw InstallException("${pkg.name} was not downloaded")
                if (Hashing.sha256(deb) != pkg.sha256) throw InstallException("${pkg.name} changed after it was downloaded")
                onPackage(pkg.name, false)
                deb.inputStream().buffered().use { input ->
                    extractor.extractDeb(input) { bytes ->
                        onBytes(bytes)
                        checkCancelled()
                    }
                }
                progress.appendText(pkg.name + "\n")
                finished.add(pkg.name)
            }
            validate(staging, plan)
            progress.delete()
            val record = describe(setId, plan, includeApk)
            File(staging, MANIFEST).writeText(json.encodeToString(InstalledSet.serializer(), record))
            finalDir.parentFile?.mkdirs()
            Files.move(staging.toPath(), finalDir.toPath(), StandardCopyOption.ATOMIC_MOVE)
            return record
        } catch (e: CancellationException) {
            throw e // stopped on purpose: the progress is kept so the install can continue later
        } catch (e: Exception) {
            staging.deleteRecursively()
            if (e is InstallException) throw e
            throw InstallException(e.message ?: "The runtime could not be installed", e)
        }
    }

    /** The files each chosen component needs must exist, and every program must be built for ARM64. */
    fun validate(dir: File, plan: SetupPlan) {
        val installing = plan.items.filter { it.state == ItemState.WILL_INSTALL }.map { it.componentId }.toSet()
        for (component in catalog.components) {
            if (component.status != ComponentStatus.AVAILABLE || component.id !in installing) continue
            for (relative in component.requiredFiles) {
                if (!File(dir, relative).isFile) throw InstallException("${component.title} is incomplete: $relative is missing")
            }
        }
        val rootPath = dir.toPath()
        Files.walk(rootPath).use { stream ->
            stream.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }.forEach { path ->
                val file = path.toFile()
                if (file.canExecute() || file.name.contains(".so")) {
                    val elf = ElfInspector.inspect(file)
                    if (elf != null && !elf.isAarch64) {
                        throw InstallException("${rootPath.relativize(path)} is built for another processor, not ARM64")
                    }
                }
            }
        }
    }

    private fun describe(setId: String, plan: SetupPlan, includeApk: Boolean): InstalledSet {
        val now = clock()
        val components = plan.items.filter { it.state == ItemState.WILL_INSTALL }.map { item ->
            ComponentRecord(
                componentId = item.componentId,
                displayName = item.title,
                version = item.version,
                license = item.license,
                sourceName = item.sourceName,
                trust = item.trust,
                packages = catalog.component(item.componentId)?.packages.orEmpty(),
                downloadBytes = item.downloadBytes,
                installDir = "sets/$setId",
                installedAtMillis = now,
            )
        }
        val packages = plan.packages.map {
            PackageRecord(it.name, it.version, it.sha256, it.sourceId, it.url, it.sizeBytes, it.license)
        }
        val apk = plan.apk?.takeIf { includeApk }?.let { ApkRecord(it.name, it.tag, it.sha256, TrustLevel.PROVIDER_DIGEST) }
        return InstalledSet(
            id = setId,
            flavor = FLAVOR,
            createdAtMillis = now,
            components = components,
            packages = packages,
            installedBytes = plan.installedBytes,
            apk = apk,
        )
    }

    companion object {
        const val FLAVOR = "HANGOVER"
        const val MANIFEST = "windroid-set.json"
        const val PROGRESS = ".windroid-progress"
    }
}
