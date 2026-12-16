package io.github.irulune.windroid.core.deps.catalog

import io.github.irulune.windroid.core.deps.pgp.TrustedKeys
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

class CatalogException(message: String) : Exception(message)

@Serializable
enum class SourceKind { DEBIAN_REPO, GITHUB_RELEASE }

@Serializable
enum class SourceTier(val label: String) {
    OFFICIAL_UPSTREAM("Official upstream"),
    MAINTAINED_ANDROID_BUILD("Maintained Android build"),
    COMPATIBILITY_PROJECT("Compatibility project"),
    COMMUNITY("Community"),
}

/** How strongly a download can be checked before it is used. */
@Serializable
enum class TrustLevel(val label: String) {
    SIGNED_REPOSITORY("Signed repository"),
    PROVIDER_DIGEST("Checksum from the download host only"),
    MANUAL("Imported by you"),
}

@Serializable
data class CatalogSource(
    val id: String,
    val kind: SourceKind,
    val name: String,
    val tier: SourceTier,
    val trust: TrustLevel,
    val baseUrl: String? = null,
    val suite: String? = null,
    val component: String? = null,
    val architecture: String? = null,
    val keyId: String? = null,
    val repo: String? = null,
    val tag: String? = null,
    val asset: String? = null,
)

@Serializable
enum class ComponentStatus { AVAILABLE, UNAVAILABLE, NOT_NEEDED }

@Serializable
data class CatalogComponent(
    val id: String,
    val title: String,
    val description: String,
    val license: String,
    val status: ComponentStatus,
    val essential: Boolean = false,
    val source: String? = null,
    val packages: List<String> = emptyList(),
    val versionFrom: String? = null,
    val requiredFiles: List<String> = emptyList(),
    val apkSource: String? = null,
    val reason: String? = null,
)

@Serializable
data class CatalogRules(
    val archivePrefix: String,
    val maxReleaseAgeDays: Int,
    val maxDownloadBytes: Long,
    val maxInstalledBytes: Long,
    val sameVersion: List<List<String>> = emptyList(),
    val preferAlternatives: List<String> = emptyList(),
    val allowedArchitectures: List<String> = listOf("aarch64", "all"),
    /** How many days a verified package list may be reused without asking the network. */
    val listCacheDays: Int = 7,
)

/** Where runtime components come from. Data, not code, so it can change without a new release. */
@Serializable
data class DependencyCatalog(
    val schema: Int,
    val rules: CatalogRules,
    val sources: List<CatalogSource>,
    val components: List<CatalogComponent>,
) {
    fun source(id: String): CatalogSource? = sources.firstOrNull { it.id == id }

    fun component(id: String): CatalogComponent? = components.firstOrNull { it.id == id }

    private fun validate() {
        fun fail(message: String): Nothing = throw CatalogException(message)
        if (schema != SCHEMA) fail("Unsupported catalog version $schema")
        if (sources.map { it.id }.toSet().size != sources.size) fail("Duplicate source id")
        if (components.map { it.id }.toSet().size != components.size) fail("Duplicate component id")
        if (rules.maxReleaseAgeDays <= 0 || rules.maxDownloadBytes <= 0 || rules.maxInstalledBytes <= 0 || rules.listCacheDays <= 0) fail("Limits must be positive")
        for (s in sources) {
            when (s.kind) {
                SourceKind.DEBIAN_REPO -> {
                    val base = s.baseUrl ?: fail("${s.id}: missing baseUrl")
                    if (!base.startsWith("https://") || !base.endsWith("/")) fail("${s.id}: baseUrl must be an https folder URL")
                    if (s.suite.isNullOrBlank() || s.component.isNullOrBlank() || s.architecture.isNullOrBlank()) {
                        fail("${s.id}: suite, component and architecture are required")
                    }
                    if (s.trust != TrustLevel.SIGNED_REPOSITORY) fail("${s.id}: repositories must be signed")
                    val key = s.keyId ?: fail("${s.id}: missing keyId")
                    if (TrustedKeys.byId(key) == null) fail("${s.id}: unknown signing key $key")
                }
                SourceKind.GITHUB_RELEASE -> {
                    val repo = s.repo
                    if (repo.isNullOrBlank() || !repo.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+"))) fail("${s.id}: bad repo")
                    if (s.tag.isNullOrBlank() || s.asset.isNullOrBlank()) fail("${s.id}: tag and asset are required")
                    if (s.trust == TrustLevel.SIGNED_REPOSITORY) fail("${s.id}: release assets cannot claim a signed repository")
                }
            }
        }
        for (c in components) {
            if (c.status != ComponentStatus.AVAILABLE) {
                if (c.reason.isNullOrBlank()) fail("${c.id}: a reason is required")
                continue
            }
            if (c.packages.isNotEmpty()) {
                val src = source(c.source ?: fail("${c.id}: missing source")) ?: fail("${c.id}: unknown source ${c.source}")
                if (src.kind != SourceKind.DEBIAN_REPO) fail("${c.id}: packages need a repository source")
            }
            val apk = c.apkSource
            if (apk != null && source(apk)?.kind != SourceKind.GITHUB_RELEASE) fail("${c.id}: unknown apkSource")
            if (c.packages.isEmpty() && apk == null) fail("${c.id}: nothing to install")
            val versionFrom = c.versionFrom
            if (versionFrom != null && versionFrom !in c.packages) fail("${c.id}: versionFrom is not one of its packages")
            if (c.requiredFiles.any { it.startsWith("/") || ".." in it.split('/') }) fail("${c.id}: unsafe required file path")
        }
    }

    companion object {
        const val SCHEMA = 1
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): DependencyCatalog {
            val catalog = try {
                json.decodeFromString(serializer(), text)
            } catch (e: SerializationException) {
                throw CatalogException("The catalog could not be read: ${e.message}")
            } catch (e: IllegalArgumentException) {
                throw CatalogException("The catalog could not be read: ${e.message}")
            }
            catalog.validate()
            return catalog
        }

        fun bundled(): DependencyCatalog {
            val stream = DependencyCatalog::class.java.getResourceAsStream("/dependency-catalog.json")
                ?: throw CatalogException("The bundled catalog is missing")
            return parse(stream.use { it.readBytes().toString(Charsets.UTF_8) })
        }
    }
}
