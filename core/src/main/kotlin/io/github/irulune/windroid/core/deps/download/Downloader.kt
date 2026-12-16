package io.github.irulune.windroid.core.deps.download

import io.github.irulune.windroid.core.deps.Hashing
import io.github.irulune.windroid.core.deps.net.HttpClient
import io.github.irulune.windroid.core.deps.net.HttpRequest
import io.github.irulune.windroid.core.deps.net.HttpStatusException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class DownloadException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** The bytes do not match the checksum (or size) that the verified index promised. */
class ChecksumMismatchException(message: String) : IOException(message)

class DownloadTooLargeException(message: String) : IOException(message)

class InsufficientStorageException(val neededBytes: Long, val freeBytes: Long) :
    IOException("Not enough free storage: ${neededBytes / 1_000_000} MB needed, ${freeBytes / 1_000_000} MB free")

data class DownloadProgress(val bytesDone: Long, val bytesTotal: Long?)

data class RetryPolicy(val maxAttempts: Int = 4, val baseDelayMs: Long = 1_000, val maxDelayMs: Long = 30_000) {
    /** Exponential backoff: 1 s, 2 s, 4 s ... up to [maxDelayMs]. */
    fun delayFor(attempt: Int): Long = minOf(maxDelayMs, baseDelayMs shl (attempt - 1).coerceIn(0, 20))
}

/**
 * Downloads one file to a `.part` file, resumes it after interruptions, and only renames it into
 * place once its SHA-256 matches. A file is never used before it is verified.
 */
class Downloader(
    private val http: HttpClient,
    private val retry: RetryPolicy = RetryPolicy(),
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val freeSpace: (File) -> Long = { it.usableSpace },
) {
    private class Attempt(var resumed: Boolean = false)

    suspend fun download(
        url: String,
        target: File,
        sha256: String,
        expectedSize: Long?,
        maxBytes: Long,
        onProgress: (DownloadProgress) -> Unit = {},
    ): File = withContext(Dispatchers.IO) {
        require(sha256.length == 64 && sha256.all { it in '0'..'9' || it in 'a'..'f' }) {
            "A SHA-256 checksum is required; refusing to download without one"
        }
        target.absoluteFile.parentFile?.mkdirs()
        if (target.isFile && Hashing.sha256(target) == sha256) {
            onProgress(DownloadProgress(target.length(), target.length()))
            return@withContext target
        }
        val part = File(target.path + ".part")
        var lastFailure: IOException? = null
        for (attempt in 1..retry.maxAttempts) {
            val state = Attempt()
            try {
                transfer(url, part, sha256, expectedSize, maxBytes, state, onProgress)
                Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                return@withContext target
            } catch (e: CancellationException) {
                throw e // the partial file is kept so the download can resume later
            } catch (e: DownloadTooLargeException) {
                part.delete()
                throw e
            } catch (e: InsufficientStorageException) {
                throw e
            } catch (e: ChecksumMismatchException) {
                part.delete()
                if (!state.resumed) throw e // a clean download that does not match means the source is wrong
                lastFailure = e
            } catch (e: HttpStatusException) {
                if (e.status == 416) {
                    part.delete() // our partial file no longer fits the server's file: start over
                } else if (!e.retryable) {
                    throw e
                }
                lastFailure = e
            } catch (e: IOException) {
                lastFailure = e // dropped connection or short body: keep the partial file and resume
            }
            if (attempt < retry.maxAttempts) sleep(retry.delayFor(attempt))
        }
        throw DownloadException("The download failed after ${retry.maxAttempts} attempts: ${lastFailure?.message}", lastFailure)
    }

    /** Removes a leftover partial download. */
    fun discardPartial(target: File) {
        File(target.path + ".part").delete()
    }

    private suspend fun transfer(
        url: String,
        part: File,
        sha256: String,
        expectedSize: Long?,
        maxBytes: Long,
        state: Attempt,
        onProgress: (DownloadProgress) -> Unit,
    ) {
        if (expectedSize != null && part.length() > expectedSize) part.delete()
        val offset = part.length()
        if (expectedSize != null && offset == expectedSize) {
            verify(part, sha256)
            return
        }
        http.open(HttpRequest(url, if (offset > 0) offset else null)).use { response ->
            val append = when (response.status) {
                200 -> false // a fresh body, even if we asked to resume
                206 -> offset > 0
                else -> throw HttpStatusException(response.status, "The server answered ${response.status} for $url")
            }
            state.resumed = append
            val base = if (append) offset else 0L
            val total = response.totalLength ?: response.contentLength?.let { base + it }
            if (total != null) {
                if (total > maxBytes) throw DownloadTooLargeException("The file is ${total / 1_000_000} MB, more than the allowed ${maxBytes / 1_000_000} MB")
                if (expectedSize != null && total != expectedSize) {
                    throw ChecksumMismatchException("The server's file is $total bytes but the verified index says $expectedSize")
                }
            }
            val needed = (total ?: expectedSize ?: 0L) - base
            val free = freeSpace(part.absoluteFile.parentFile ?: part)
            if (needed > free) throw InsufficientStorageException(needed, free)

            var written = base
            FileOutputStream(part, append).use { output ->
                response.body.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        written += n
                        if (written > maxBytes || (expectedSize != null && written > expectedSize)) {
                            throw DownloadTooLargeException("The server sent more data than the verified index allows")
                        }
                        onProgress(DownloadProgress(written, total ?: expectedSize))
                    }
                }
            }
            val promised = expectedSize ?: total
            if (promised != null && written < promised) throw IOException("The download ended early ($written of $promised bytes)")
        }
        verify(part, sha256)
    }

    private fun verify(part: File, sha256: String) {
        if (Hashing.sha256(part) != sha256) throw ChecksumMismatchException("The downloaded file does not match its checksum")
    }
}
