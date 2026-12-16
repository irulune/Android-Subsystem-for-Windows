package io.github.irulune.windroid.core.deps.registry

import io.github.irulune.windroid.core.deps.catalog.TrustLevel
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class InstallSource { AUTOMATIC, MANUAL }

@Serializable
enum class SetStatus { INSTALLED, BROKEN }

@Serializable
data class PackageRecord(
    val name: String,
    val version: String,
    val sha256: String,
    val sourceId: String,
    val url: String,
    val sizeBytes: Long,
    val license: String? = null,
)

@Serializable
data class ComponentRecord(
    val componentId: String,
    val displayName: String,
    val version: String?,
    val license: String,
    val sourceName: String?,
    val trust: TrustLevel?,
    val packages: List<String>,
    val downloadBytes: Long,
    val installDir: String,
    val installedAtMillis: Long,
)

@Serializable
data class ApkRecord(val name: String, val tag: String, val sha256: String, val trust: TrustLevel)

/** One complete, self-contained runtime: a folder under `sets/` plus what is known about it. */
@Serializable
data class InstalledSet(
    val id: String,
    val flavor: String,
    val createdAtMillis: Long,
    val components: List<ComponentRecord>,
    val packages: List<PackageRecord>,
    val installedBytes: Long,
    val source: InstallSource = InstallSource.AUTOMATIC,
    val status: SetStatus = SetStatus.INSTALLED,
    val statusNote: String? = null,
    val apk: ApkRecord? = null,
) {
    fun version(componentId: String): String? = components.firstOrNull { it.componentId == componentId }?.version
}

/** A component the user imported by hand through the manual flow. */
@Serializable
data class ManualRecord(
    val componentId: String,
    val version: String?,
    val sha256: String?,
    val importedAtMillis: Long,
    val note: String? = null,
)

@Serializable
data class RegistryData(
    val version: Int = 1,
    val sets: List<InstalledSet> = emptyList(),
    val manual: List<ManualRecord> = emptyList(),
    /** Newest signed index date accepted per source, so an older (replayed) index is refused. */
    val lastRelease: Map<String, String> = emptyMap(),
)

class RegistryException(message: String) : Exception(message)

/**
 * The single record of what is installed, shared by automatic and manual setup. Which set is
 * active is a one-line pointer file, so switching versions (or going back to manual files) is one
 * atomic write and never touches an installed set.
 */
class DependencyRegistry(private val root: File) {
    private val lock = Any()
    private val file = File(root, "registry.json")
    private val pointer = File(root, "active-set")
    private val json = Json { prettyPrint = true; encodeDefaults = true; ignoreUnknownKeys = true }
    private val state = MutableStateFlow(read())

    val data: StateFlow<RegistryData> = state.asStateFlow()

    fun setDir(id: String): File {
        requireSafe(id)
        return File(File(root, "sets"), id)
    }

    fun activeSetId(): String? {
        if (!pointer.isFile) return null
        val id = pointer.readText().trim()
        return if (SAFE_ID.matches(id)) id else null
    }

    fun activeSet(): InstalledSet? = activeSetId()?.let { id -> state.value.sets.firstOrNull { it.id == id } }

    fun addSet(set: InstalledSet) {
        requireSafe(set.id)
        synchronized(lock) { commit(state.value.copy(sets = state.value.sets.filterNot { it.id == set.id } + set)) }
    }

    fun markBroken(id: String, note: String) {
        synchronized(lock) {
            commit(
                state.value.copy(
                    sets = state.value.sets.map { if (it.id == id) it.copy(status = SetStatus.BROKEN, statusNote = note) else it },
                ),
            )
        }
    }

    /** Makes [id] the runtime WinDroid uses. Refuses sets that failed their checks. */
    fun activate(id: String) {
        synchronized(lock) {
            val set = state.value.sets.firstOrNull { it.id == id } ?: throw RegistryException("Unknown runtime version $id")
            if (set.status != SetStatus.INSTALLED) throw RegistryException("This version failed its checks and can't be activated")
            if (!setDir(id).isDirectory) throw RegistryException("The files of $id are missing")
            root.mkdirs()
            val temp = File(root, "active-set.tmp")
            temp.writeText(id)
            Files.move(temp.toPath(), pointer.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
    }

    /** Goes back to the manually imported files. Nothing is deleted. */
    fun deactivate() {
        synchronized(lock) { pointer.delete() }
    }

    fun removeSet(id: String) {
        synchronized(lock) {
            if (activeSetId() == id) throw RegistryException("This version is in use. Switch to another version first.")
            setDir(id).deleteRecursively()
            commit(state.value.copy(sets = state.value.sets.filterNot { it.id == id }))
        }
    }

    fun recordManual(record: ManualRecord) {
        synchronized(lock) {
            commit(state.value.copy(manual = state.value.manual.filterNot { it.componentId == record.componentId } + record))
        }
    }

    fun removeManual(componentId: String) {
        synchronized(lock) { commit(state.value.copy(manual = state.value.manual.filterNot { it.componentId == componentId })) }
    }

    fun lastRelease(sourceId: String): String? = state.value.lastRelease[sourceId]

    fun recordRelease(sourceId: String, isoDate: String) {
        synchronized(lock) { commit(state.value.copy(lastRelease = state.value.lastRelease + (sourceId to isoDate))) }
    }

    private fun commit(new: RegistryData) {
        root.mkdirs()
        val temp = File(root, "registry.json.tmp")
        temp.writeText(json.encodeToString(RegistryData.serializer(), new))
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        state.value = new
    }

    private fun read(): RegistryData {
        if (!file.isFile) return RegistryData()
        return try {
            json.decodeFromString(RegistryData.serializer(), file.readText())
        } catch (e: SerializationException) {
            keepCorruptCopy()
        } catch (e: IllegalArgumentException) {
            keepCorruptCopy()
        }
    }

    private fun keepCorruptCopy(): RegistryData {
        runCatching { file.copyTo(File(root, "registry.json.corrupt-${System.currentTimeMillis()}"), overwrite = true) }
        return RegistryData()
    }

    private fun requireSafe(id: String) {
        if (!SAFE_ID.matches(id)) throw RegistryException("Unsafe version id")
    }

    companion object {
        val SAFE_ID = Regex("[A-Za-z0-9._-]{1,100}")
    }
}
