package io.github.irulune.windroid.core.library

import io.github.irulune.windroid.core.model.AppCategory
import io.github.irulune.windroid.core.model.AppProfile
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

interface AppLibrary {
    /** Null until the stored library has been read. */
    val apps: StateFlow<List<AppProfile>?>

    suspend fun load()

    /** Adds the profile, or replaces the one with the same id. */
    suspend fun save(profile: AppProfile)

    suspend fun remove(id: String)
}

/** Stores the library as one JSON file, replaced atomically on every change. */
class JsonAppLibrary(
    private val file: File,
    private val onCorrupt: (backup: File, cause: Exception) -> Unit = { _, _ -> },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AppLibrary {
    @Serializable
    private data class Document(val version: Int = 1, val apps: List<AppProfile> = emptyList())

    private val mutex = Mutex()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }
    private val state = MutableStateFlow<List<AppProfile>?>(null)
    override val apps: StateFlow<List<AppProfile>?> = state.asStateFlow()

    override suspend fun load() {
        mutex.withLock { current() }
    }

    override suspend fun save(profile: AppProfile) = mutate { apps ->
        if (apps.none { it.id == profile.id }) {
            apps + profile
        } else {
            apps.map { if (it.id == profile.id) profile else it }
        }
    }

    override suspend fun remove(id: String) = mutate { apps -> apps.filterNot { it.id == id } }

    private suspend fun mutate(transform: (List<AppProfile>) -> List<AppProfile>) {
        mutex.withLock {
            val updated = transform(current())
            withContext(ioDispatcher) { write(updated) }
            state.value = updated
        }
    }

    private suspend fun current(): List<AppProfile> =
        state.value ?: withContext(ioDispatcher) { read() }.also { state.value = it }

    private fun read(): List<AppProfile> {
        if (!file.exists()) return emptyList()
        return try {
            json.decodeFromString(Document.serializer(), file.readText()).apps
        } catch (e: IllegalArgumentException) {
            // Keep the unreadable file so nothing is lost, then start clean.
            val backup = File(file.absoluteFile.parentFile, "${file.name}.corrupt-${System.currentTimeMillis()}")
            file.copyTo(backup, overwrite = true)
            onCorrupt(backup, e)
            emptyList()
        }
    }

    private fun write(apps: List<AppProfile>) {
        val parent = file.absoluteFile.parentFile
        parent?.mkdirs()
        val temp = File(parent, "${file.name}.tmp")
        temp.writeText(json.encodeToString(Document.serializer(), Document(apps = apps)))
        Files.move(
            temp.toPath(),
            file.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
        )
    }
}

fun List<AppProfile>.matching(query: String, category: AppCategory?): List<AppProfile> {
    val needle = query.trim()
    return filter { app ->
        (category == null || app.category == category) &&
            (needle.isEmpty() ||
                app.name.contains(needle, ignoreCase = true) ||
                app.executable.fileName.contains(needle, ignoreCase = true))
    }.sortedBy { it.name.lowercase() }
}
