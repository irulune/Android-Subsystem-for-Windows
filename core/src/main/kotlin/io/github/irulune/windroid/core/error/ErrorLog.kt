package io.github.irulune.windroid.core.error

import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
data class ErrorEntry(val timeMillis: Long, val code: String, val message: String, val detail: String? = null)

/** A small on-device log. Nothing is sent anywhere; the user can copy it into a bug report. */
class ErrorLog(
    private val file: File,
    private val capacity: Int = 100,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(ErrorEntry.serializer())
    private val state = MutableStateFlow(load())

    /** Newest first. */
    val entries: StateFlow<List<ErrorEntry>> = state.asStateFlow()

    fun record(error: WinDroidError) =
        append(ErrorEntry(clock(), error.code, error.message, error.detail))

    fun recordCrash(threadName: String, throwable: Throwable) = append(
        ErrorEntry(
            clock(),
            "CRASH",
            throwable.toString(),
            "thread=$threadName\n" + throwable.stackTraceToString().take(8_000),
        ),
    )

    @Synchronized
    fun clear() {
        state.value = emptyList()
        file.delete()
    }

    @Synchronized
    private fun append(entry: ErrorEntry) {
        val updated = (listOf(entry) + state.value).take(capacity)
        state.value = updated
        // Logging must never become a second failure.
        runCatching {
            file.absoluteFile.parentFile?.mkdirs()
            file.writeText(json.encodeToString(serializer, updated))
        }
    }

    private fun load(): List<ErrorEntry> = runCatching {
        if (file.exists()) json.decodeFromString(serializer, file.readText()) else emptyList()
    }.getOrDefault(emptyList())
}
