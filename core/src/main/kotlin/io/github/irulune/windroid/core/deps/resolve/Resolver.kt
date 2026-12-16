package io.github.irulune.windroid.core.deps.resolve

import io.github.irulune.windroid.core.deps.DebianVersion
import io.github.irulune.windroid.core.deps.catalog.ComponentStatus
import io.github.irulune.windroid.core.deps.catalog.DependencyCatalog
import io.github.irulune.windroid.core.deps.catalog.TrustLevel
import io.github.irulune.windroid.core.deps.repo.DebDependency
import io.github.irulune.windroid.core.deps.repo.DebPackage
import kotlinx.serialization.Serializable

enum class GpuKind(val label: String) {
    ADRENO("Qualcomm Adreno"),
    MALI("Arm Mali"),
    POWERVR("Imagination PowerVR"),
    XCLIPSE("Samsung Xclipse"),
    SOFTWARE("Software renderer"),
    OTHER("Other GPU"),
    UNKNOWN("Unknown GPU"),
}

/** What the phone can do, as measured by the app. Pure data so the rules can be tested. */
data class DeviceFacts(
    val androidSdk: Int,
    val appTargetSdk: Int?,
    val abis: List<String>,
    val pageSizeBytes: Long,
    val totalRamBytes: Long,
    val freeStorageBytes: Long,
    val gpu: GpuKind,
    val gpuName: String? = null,
    val vulkanVersion: String? = null,
    val vulkanBcTextures: Boolean? = null,
    val glEsVersion: String? = null,
    val isMediaTek: Boolean = false,
)

class DeviceAssessment(val blockers: List<String>, val warnings: List<String>, val graphicsNotes: List<String>)

object DevicePolicy {
    private const val GIB = 1024L * 1024 * 1024

    fun evaluate(d: DeviceFacts): DeviceAssessment {
        val blockers = ArrayList<String>()
        val warnings = ArrayList<String>()
        val graphics = ArrayList<String>()

        if (d.androidSdk < 26) blockers.add("Android 8.0 or newer is required.")
        if ("arm64-v8a" !in d.abis) {
            blockers.add("The runtime needs an ARM64 (arm64-v8a) phone. This device reports: ${d.abis.joinToString().ifEmpty { "nothing" }}.")
        }
        val target = d.appTargetSdk
        if (target != null && target >= 29 && d.androidSdk >= 29) {
            blockers.add(
                "Android blocks running downloaded programs from app storage when an app targets API 29 or newer. " +
                    "This build targets API $target.",
            )
        }
        if (d.totalRamBytes in 1 until (3 * GIB / 2)) {
            blockers.add("At least 2 GB of RAM is needed.")
        } else if (d.totalRamBytes in 1 until (7 * GIB / 2)) {
            warnings.add("Under 4 GB of RAM: Android is likely to close larger programs.")
        }
        if (d.pageSizeBytes > 4096) {
            warnings.add("This phone uses ${d.pageSizeBytes / 1024} KB memory pages. The x86 emulators expect 4 KB pages and may crash.")
        }

        val maker = if (d.isMediaTek) " (MediaTek)" else ""
        when (d.gpu) {
            GpuKind.ADRENO -> graphics.add(
                "Adreno GPU detected. Turnip, Mesa's Adreno driver, is not installed yet, so graphics use Mesa software OpenGL for now.",
            )
            GpuKind.MALI -> graphics.add(
                "Arm Mali GPU$maker detected. Turnip is Adreno-only and is never installed here. " +
                    "Graphics use Mesa software OpenGL, which is slow.",
            )
            else -> graphics.add("${d.gpu.label}: no hardware graphics driver is offered, so Mesa software OpenGL is used.")
        }
        val vulkan = d.vulkanVersion?.split('.')?.mapNotNull { it.toIntOrNull() }
        if (vulkan == null || vulkan.size < 2) {
            graphics.add("No Vulkan driver was found.")
        } else {
            if (vulkan[0] < 1 || (vulkan[0] == 1 && vulkan[1] < 3)) graphics.add("Vulkan ${d.vulkanVersion}: DXVK 2.x needs Vulkan 1.3.")
            if (d.vulkanBcTextures != true) graphics.add("The Vulkan driver does not report BC texture compression, which DXVK needs.")
        }
        return DeviceAssessment(blockers, warnings, graphics)
    }
}

/** A downloaded and verified package index. */
class RepoIndex(val sourceId: String, val baseUrl: String, val packages: List<DebPackage>)

/** A GitHub release file as described by the GitHub API. */
data class ApkAsset(val tag: String, val name: String, val url: String, val sizeBytes: Long?, val sha256: String?)

@Serializable
enum class ItemState { WILL_INSTALL, UNAVAILABLE, NOT_NEEDED }

@Serializable
data class PlanItem(
    val componentId: String,
    val title: String,
    val state: ItemState,
    val version: String?,
    val downloadBytes: Long,
    val license: String,
    val trust: TrustLevel?,
    val sourceName: String?,
    val note: String?,
)

@Serializable
data class PlannedPackage(
    val sourceId: String,
    val name: String,
    val version: String,
    val url: String,
    val sha256: String,
    val sizeBytes: Long,
    val installedBytes: Long,
    val license: String?,
)

@Serializable
data class PlannedApk(
    val sourceId: String,
    val tag: String,
    val name: String,
    val url: String,
    val sizeBytes: Long?,
    val sha256: String,
)

@Serializable
data class SetupPlan(
    val packages: List<PlannedPackage>,
    val apk: PlannedApk?,
    val items: List<PlanItem>,
    val warnings: List<String>,
    val blockers: List<String>,
    val downloadBytes: Long,
    val installedBytes: Long,
    /** When the package lists behind this plan were last fetched from the network. */
    val listsCheckedAtMillis: Long? = null,
) {
    val canInstall: Boolean get() = blockers.isEmpty() && packages.isNotEmpty()
}

/** Chooses one compatible set of packages for this phone. It never picks "newest of everything". */
class DependencyResolver(private val catalog: DependencyCatalog) {
    private class Candidate(val sourceId: String, val baseUrl: String, val pkg: DebPackage, val version: DebianVersion)

    fun resolve(indexes: List<RepoIndex>, device: DeviceFacts, apk: ApkAsset?): SetupPlan {
        val assessment = DevicePolicy.evaluate(device)
        val blockers = assessment.blockers.toMutableList()
        val warnings = assessment.warnings.toMutableList()
        val rules = catalog.rules
        val allowed = rules.allowedArchitectures.toSet()
        val prefer = rules.preferAlternatives

        val byName = HashMap<String, MutableList<Candidate>>()
        val providers = HashMap<String, MutableList<Candidate>>()
        for (index in indexes) {
            for (p in index.packages) {
                if (p.architecture !in allowed) continue
                val version = DebianVersion.parseOrNull(p.version) ?: continue
                val candidate = Candidate(index.sourceId, index.baseUrl, p, version)
                byName.getOrPut(p.name) { ArrayList() }.add(candidate)
                for (virtual in p.provides) providers.getOrPut(virtual) { ArrayList() }.add(candidate)
            }
        }
        byName.values.forEach { list -> list.sortByDescending { it.version } }

        // Decide which components can be installed before any dependency is chosen.
        val unavailable = HashMap<String, String>()
        var apkPlan: PlannedApk? = null
        val roots = ArrayList<Candidate>()
        for (component in catalog.components.filter { it.status == ComponentStatus.AVAILABLE }) {
            val missing = component.packages.firstOrNull { name -> byName[name]?.any { it.sourceId == component.source } != true }
            if (missing != null) {
                unavailable[component.id] = "$missing is not in the ${component.source} index."
                continue
            }
            val apkSource = component.apkSource
            if (apkSource != null) {
                val sourceName = catalog.source(apkSource)?.name ?: "app"
                if (apk == null) {
                    unavailable[component.id] = "The $sourceName release could not be looked up."
                } else if (apk.sha256 == null) {
                    unavailable[component.id] = "The release lists no checksum, so the download could not be verified."
                } else {
                    apkPlan = PlannedApk(apkSource, apk.tag, apk.name, apk.url, apk.sizeBytes, apk.sha256)
                }
                if (component.id in unavailable) continue
            }
            for (name in component.packages) roots.add(byName.getValue(name).first { it.sourceId == component.source })
        }
        for (component in catalog.components.filter { it.essential && it.id in unavailable }) {
            blockers.add("${component.title} can't be set up: ${unavailable.getValue(component.id)}")
        }

        // Dependency closure.
        val selected = LinkedHashMap<String, Candidate>()
        val queue = ArrayDeque<Candidate>()
        fun select(c: Candidate) {
            if (selected.putIfAbsent(c.pkg.name, c) == null) queue.addLast(c)
        }
        fun satisfied(dep: DebDependency): Boolean {
            val bound = dep.version?.let { DebianVersion.parseOrNull(it) }
            val direct = selected[dep.name]
            if (direct != null && direct.version.satisfies(dep.operator, bound)) return true
            return dep.operator == null && selected.values.any { dep.name in it.pkg.provides }
        }
        fun candidateFor(dep: DebDependency): Candidate? {
            val bound = dep.version?.let { DebianVersion.parseOrNull(it) }
            val direct = byName[dep.name]?.firstOrNull { it.version.satisfies(dep.operator, bound) }
            if (direct != null) return direct
            if (dep.operator != null) return null
            return providers[dep.name]?.sortedWith(compareBy({ if (it.pkg.name in prefer) 0 else 1 }, { it.pkg.name }))?.firstOrNull()
        }
        roots.forEach { select(it) }
        val unresolved = ArrayList<String>()
        while (queue.isNotEmpty()) {
            val parent = queue.removeFirst()
            for (group in parent.pkg.depends) {
                if (group.any { satisfied(it) }) continue
                val pick = group.sortedBy { if (it.name in prefer) 0 else 1 }.firstNotNullOfOrNull { candidateFor(it) }
                if (pick == null) {
                    unresolved.add("${parent.pkg.name} needs ${group.joinToString(" or ") { render(it) }}")
                } else {
                    select(pick)
                }
            }
        }
        unresolved.forEach { blockers.add("Missing dependency: $it") }

        for (group in rules.sameVersion) {
            val versions = group.mapNotNull { selected[it]?.pkg?.version }.distinct()
            if (versions.size > 1) {
                blockers.add("The repository is mid-update: ${group.joinToString()} have different versions (${versions.joinToString()}). Try again later.")
            }
        }

        val packages = selected.values.map {
            PlannedPackage(
                sourceId = it.sourceId,
                name = it.pkg.name,
                version = it.pkg.version,
                url = it.baseUrl + it.pkg.filename,
                sha256 = it.pkg.sha256,
                sizeBytes = it.pkg.size,
                installedBytes = it.pkg.installedSizeBytes,
                license = it.pkg.license,
            )
        }
        val downloadBytes = packages.sumOf { it.sizeBytes } + (apkPlan?.sizeBytes ?: 0L)
        val installedBytes = packages.sumOf { it.installedBytes }
        if (downloadBytes > rules.maxDownloadBytes) blockers.add("The download is larger than the allowed ${rules.maxDownloadBytes / 1_000_000} MB.")
        if (installedBytes > rules.maxInstalledBytes) blockers.add("The installed size is larger than the allowed ${rules.maxInstalledBytes / 1_000_000} MB.")
        val needed = (downloadBytes + installedBytes) / 10 * 11 // downloads stay until the install succeeds
        if (device.freeStorageBytes in 0L until needed) {
            blockers.add("Not enough free storage: about ${needed / 1_000_000} MB is needed, ${device.freeStorageBytes / 1_000_000} MB is free.")
        }

        val rootNames = catalog.components.flatMap { it.packages }.toSet()
        val items = ArrayList<PlanItem>()
        for (c in catalog.components) {
            val source = c.source?.let { catalog.source(it) } ?: c.apkSource?.let { catalog.source(it) }
            if (c.status != ComponentStatus.AVAILABLE) {
                val state = if (c.status == ComponentStatus.NOT_NEEDED) ItemState.NOT_NEEDED else ItemState.UNAVAILABLE
                items.add(PlanItem(c.id, c.title, state, null, 0L, c.license, null, null, c.reason))
            } else if (c.id in unavailable) {
                items.add(PlanItem(c.id, c.title, ItemState.UNAVAILABLE, null, 0L, c.license, null, source?.name, unavailable[c.id]))
            } else {
                val apkBytes = if (c.apkSource != null) apkPlan?.sizeBytes ?: 0L else 0L
                val own = c.packages.mapNotNull { selected[it]?.pkg?.size }.sum() + apkBytes
                val note = when (c.id) {
                    "GRAPHICS_DRIVER" -> assessment.graphicsNotes.joinToString(" ")
                    "DISPLAY_SERVER" -> "Installed as a separate Android app. The download is checked against GitHub's checksum only, " +
                        "and Android will ask you to approve the install."
                    else -> c.description
                }
                val trust = if (c.apkSource != null) catalog.source(c.apkSource)?.trust else source?.trust
                val version = c.versionFrom?.let { selected[it]?.pkg?.version } ?: apkPlan?.tag
                items.add(PlanItem(c.id, c.title, ItemState.WILL_INSTALL, version, own, c.license, trust, source?.name, note))
            }
        }
        val support = selected.values.filter { it.pkg.name !in rootNames }
        if (support.isNotEmpty()) {
            items.add(
                PlanItem(
                    "SUPPORT_LIBS", "Supporting libraries (${support.size})", ItemState.WILL_INSTALL, null,
                    support.sumOf { it.pkg.size }, "Various open-source licenses", TrustLevel.SIGNED_REPOSITORY,
                    "Termux repositories", "Libraries the components above depend on.",
                ),
            )
        }
        return SetupPlan(packages, apkPlan, items, warnings, blockers, downloadBytes, installedBytes)
    }

    private fun render(d: DebDependency) = if (d.operator != null) "${d.name} (${d.operator} ${d.version})" else d.name
}
