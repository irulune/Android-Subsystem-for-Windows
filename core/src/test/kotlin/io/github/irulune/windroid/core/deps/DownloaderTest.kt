package io.github.irulune.windroid.core.deps

import io.github.irulune.windroid.core.deps.download.ChecksumMismatchException
import io.github.irulune.windroid.core.deps.download.DownloadException
import io.github.irulune.windroid.core.deps.download.DownloadTooLargeException
import io.github.irulune.windroid.core.deps.download.Downloader
import io.github.irulune.windroid.core.deps.download.InsufficientStorageException
import io.github.irulune.windroid.core.deps.download.RetryPolicy
import io.github.irulune.windroid.core.deps.net.HttpClient
import io.github.irulune.windroid.core.deps.net.HttpRequest
import io.github.irulune.windroid.core.deps.net.HttpResponse
import io.github.irulune.windroid.core.deps.net.HttpStatusException
import io.github.irulune.windroid.core.deps.net.JdkHttpClient
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FakeResponse(
    override val status: Int,
    private val data: ByteArray = ByteArray(0),
    override val contentLength: Long? = data.size.toLong(),
    override val totalLength: Long? = null,
    private val failAfter: Int? = null,
) : HttpResponse {
    override val body: InputStream
        get() = object : InputStream() {
            private var pos = 0

            override fun read(): Int = throw UnsupportedOperationException()

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (failAfter != null && pos >= failAfter) throw IOException("connection reset")
                val limit = if (failAfter != null) minOf(data.size, failAfter) else data.size
                if (pos >= limit) return -1
                val n = minOf(length, limit - pos, 1000)
                System.arraycopy(data, pos, buffer, offset, n)
                pos += n
                return n
            }
        }

    override fun close() {}
}

/** Serves [data] like a real server: 200, 206 for ranges, 416 past the end. */
fun serve(data: ByteArray, request: HttpRequest, failAfter: Int? = null): HttpResponse {
    val start = request.rangeStart ?: return FakeResponse(200, data, data.size.toLong(), null, failAfter)
    if (start >= data.size) return FakeResponse(416)
    return FakeResponse(206, data.copyOfRange(start.toInt(), data.size), data.size - start, data.size.toLong(), failAfter)
}

class FakeHttp(private val handler: (HttpRequest, Int) -> HttpResponse) : HttpClient {
    val requests = ArrayList<HttpRequest>()

    override fun open(request: HttpRequest): HttpResponse {
        requests.add(request)
        return handler(request, requests.size)
    }
}

suspend fun <T : Throwable> expectFailure(type: Class<T>, block: suspend () -> Unit): T {
    try {
        block()
    } catch (e: Throwable) {
        if (type.isInstance(e)) return type.cast(e)!!
        throw e
    }
    throw AssertionError("Expected ${type.simpleName}")
}

class DownloaderTest {
    @get:Rule val tmp = TemporaryFolder()

    private val payload = ByteArray(5000) { (it * 31 % 251).toByte() }
    private val sha = Hashing.sha256(payload)
    private val url = "https://example.com/pool/a.deb"
    private val sleeps = ArrayList<Long>()

    private fun downloader(http: HttpClient, free: Long = Long.MAX_VALUE) =
        Downloader(http, RetryPolicy(maxAttempts = 4, baseDelayMs = 1000), sleep = { sleeps.add(it) }, freeSpace = { free })

    @Test fun downloadsAndVerifiesTheChecksum() = runTest {
        val target = File(tmp.root, "a.deb")
        val progress = ArrayList<Long>()
        val result = downloader(FakeHttp { r, _ -> serve(payload, r) }).download(url, target, sha, payload.size.toLong(), 1_000_000) { progress.add(it.bytesDone) }
        assertEquals(target, result)
        assertTrue(payload.contentEquals(target.readBytes()))
        assertFalse(File(target.path + ".part").exists())
        assertEquals(payload.size.toLong(), progress.last())
        assertTrue(progress.size > 1)
    }

    @Test fun rejectsABodyThatDoesNotMatchItsChecksum() = runTest {
        val target = File(tmp.root, "a.deb")
        val tampered = payload.copyOf().also { it[10] = (it[10] + 1).toByte() }
        expectFailure(ChecksumMismatchException::class.java) {
            downloader(FakeHttp { r, _ -> serve(tampered, r) }).download(url, target, sha, payload.size.toLong(), 1_000_000)
        }
        assertFalse(target.exists())
        assertFalse(File(target.path + ".part").exists())
    }

    @Test fun resumesAfterANetworkDrop() = runTest {
        val target = File(tmp.root, "a.deb")
        val http = FakeHttp { r, n -> if (n == 1) serve(payload, r, failAfter = 2000) else serve(payload, r) }
        downloader(http).download(url, target, sha, payload.size.toLong(), 1_000_000)
        assertTrue(payload.contentEquals(target.readBytes()))
        assertEquals(listOf<Long?>(null, 2000L), http.requests.map { it.rangeStart })
        assertEquals(listOf(1000L), sleeps)
    }

    @Test fun retriesServerErrorsWithBackoffThenGivesUp() = runTest {
        val flaky = FakeHttp { r, n -> if (n <= 2) FakeResponse(503) else serve(payload, r) }
        downloader(flaky).download(url, File(tmp.root, "a.deb"), sha, payload.size.toLong(), 1_000_000)
        assertEquals(listOf(1000L, 2000L), sleeps)

        sleeps.clear()
        val down = FakeHttp { _, _ -> FakeResponse(503) }
        expectFailure(DownloadException::class.java) { downloader(down).download(url, File(tmp.root, "b.deb"), sha, null, 1_000_000) }
        assertEquals(4, down.requests.size)
        assertEquals(listOf(1000L, 2000L, 4000L), sleeps)
    }

    @Test fun doesNotRetryPermanentErrors() = runTest {
        val http = FakeHttp { _, _ -> FakeResponse(404) }
        val e = expectFailure(HttpStatusException::class.java) { downloader(http).download(url, File(tmp.root, "a.deb"), sha, null, 1_000_000) }
        assertEquals(404, e.status)
        assertEquals(1, http.requests.size)
        assertTrue(sleeps.isEmpty())
    }

    @Test fun restartsWhenTheServerIgnoresTheRange() = runTest {
        val target = File(tmp.root, "a.deb")
        val http = FakeHttp { r, n -> if (n == 1) serve(payload, r, failAfter = 1500) else FakeResponse(200, payload) }
        downloader(http).download(url, target, sha, payload.size.toLong(), 1_000_000)
        assertTrue(payload.contentEquals(target.readBytes()))
    }

    @Test fun cancellationKeepsThePartialFileAndLaterResumes() = runTest {
        val target = File(tmp.root, "a.deb")
        val http = FakeHttp { r, _ -> serve(payload, r) }
        expectFailure(CancellationException::class.java) {
            downloader(http).download(url, target, sha, payload.size.toLong(), 1_000_000) {
                if (it.bytesDone >= 2000) throw CancellationException("stop")
            }
        }
        val part = File(target.path + ".part")
        assertTrue(part.length() in 1..4999)
        assertFalse(target.exists())
        val resumeFrom = part.length()
        downloader(http).download(url, target, sha, payload.size.toLong(), 1_000_000)
        assertEquals(resumeFrom, http.requests.last().rangeStart)
        assertTrue(payload.contentEquals(target.readBytes()))
    }

    @Test fun refusesOversizedDownloads() = runTest {
        val declared = FakeHttp { _, _ -> FakeResponse(200, payload, contentLength = 9_000_000_000L) }
        expectFailure(DownloadTooLargeException::class.java) { downloader(declared).download(url, File(tmp.root, "a.deb"), sha, null, 1_000_000) }
        val lying = FakeHttp { _, _ -> FakeResponse(200, payload, contentLength = null) }
        expectFailure(DownloadTooLargeException::class.java) { downloader(lying).download(url, File(tmp.root, "b.deb"), sha, null, 3000) }
        assertFalse(File(tmp.root, "b.deb.part").exists())
    }

    @Test fun checksTheSizeAgainstTheIndex() = runTest {
        val http = FakeHttp { r, _ -> serve(payload, r) }
        expectFailure(ChecksumMismatchException::class.java) { downloader(http).download(url, File(tmp.root, "a.deb"), sha, 4999, 1_000_000) }
    }

    @Test fun reusesAnAlreadyVerifiedFile() = runTest {
        val target = File(tmp.root, "a.deb").apply { writeBytes(payload) }
        val http = FakeHttp { _, _ -> throw AssertionError("no request expected") }
        downloader(http).download(url, target, sha, payload.size.toLong(), 1_000_000)
        assertTrue(http.requests.isEmpty())
    }

    @Test fun checksFreeStorageFirst() = runTest {
        val http = FakeHttp { r, _ -> serve(payload, r) }
        val e = expectFailure(InsufficientStorageException::class.java) {
            downloader(http, free = 100).download(url, File(tmp.root, "a.deb"), sha, payload.size.toLong(), 1_000_000)
        }
        assertEquals(5000L, e.neededBytes)
    }

    @Test fun refusesInsecureUrlsAndMissingChecksums() = runTest {
        assertThrows(IOException::class.java) { JdkHttpClient().open(HttpRequest("http://example.com/a.deb")) }
        expectFailure(IllegalArgumentException::class.java) {
            downloader(FakeHttp { r, _ -> serve(payload, r) }).download(url, File(tmp.root, "a.deb"), "", null, 1000)
        }
    }
}
