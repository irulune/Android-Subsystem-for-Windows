package io.github.irulune.windroid.core.deps.net

import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** [rangeStart] asks the server to resume from that byte. */
class HttpRequest(val url: String, val rangeStart: Long? = null)

interface HttpResponse : Closeable {
    val status: Int

    /** Length of this response's body, when the server said. */
    val contentLength: Long?

    /** For a partial response: the size of the whole file, from `Content-Range`. */
    val totalLength: Long?

    val body: InputStream
}

fun interface HttpClient {
    fun open(request: HttpRequest): HttpResponse
}

class HttpStatusException(val status: Int, message: String) : IOException(message) {
    /** Worth trying again later: the server is busy or briefly broken. */
    val retryable: Boolean get() = status == 408 || status == 429 || status >= 500
}

/** HTTPS only. Redirects are followed by the platform, which never downgrades to plain HTTP. */
class JdkHttpClient(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 30_000,
    private val userAgent: String = "AndroidSubsystemForWindows",
) : HttpClient {
    override fun open(request: HttpRequest): HttpResponse {
        val url = URL(request.url)
        if (url.protocol != "https") throw IOException("Refusing a download that is not HTTPS: ${request.url}")
        val connection = url.openConnection() as HttpURLConnection
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", userAgent)
        connection.setRequestProperty("Accept-Encoding", "identity") // raw bytes, so sizes and hashes match
        request.rangeStart?.let { connection.setRequestProperty("Range", "bytes=$it-") }
        val code = try {
            connection.responseCode
        } catch (e: IOException) {
            connection.disconnect()
            throw e
        }
        val length = connection.getHeaderField("Content-Length")?.toLongOrNull()
        val total = connection.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
        return object : HttpResponse {
            override val status: Int = code
            override val contentLength: Long? = length
            override val totalLength: Long? = total
            override val body: InputStream
                get() = if (code in 200..299) connection.inputStream else (connection.errorStream ?: ByteArrayInputStream(ByteArray(0)))

            override fun close() = connection.disconnect()
        }
    }
}
