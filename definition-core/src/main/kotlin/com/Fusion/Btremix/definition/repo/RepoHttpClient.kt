package com.Fusion.Btremix.definition.repo

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection

data class RepoResponse(val bytes: ByteArray, val effectiveUrl: String)

fun interface RepoTransport {
    fun fetch(url: String, maxBytes: Long): ByteArray

    fun fetchResponse(url: String, maxBytes: Long): RepoResponse = RepoResponse(fetch(url, maxBytes), url)
}

class HttpUrlConnectionRepoTransport(
    private val userAgent: String,
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 20_000,
    private val allowCleartextHttp: Boolean = false,
) : RepoTransport {
    override fun fetch(url: String, maxBytes: Long): ByteArray = fetchResponse(url, maxBytes).bytes

    override fun fetchResponse(url: String, maxBytes: Long): RepoResponse {
        var current = url
        try {
            repeat(4) { hop ->
                val uri = RepoUrls.checked(current, allowCleartextHttp)
                val connection = uri.toURL().openConnection() as HttpURLConnection
                try {
                    connection.instanceFollowRedirects = false
                    connection.connectTimeout = connectTimeoutMs
                    connection.readTimeout = readTimeoutMs
                    connection.setRequestProperty("User-Agent", userAgent)
                    val status = connection.responseCode
                    if (status in REDIRECTS && hop < 3) {
                        val location = connection.getHeaderField("Location") ?: throw RepoError.Http(status)
                        current = RepoUrls.resolvePackageUrl(current, location, allowCleartextHttp)
                        return@repeat
                    }
                    if (status !in 200..299) throw RepoError.Http(status)
                    if (connection.contentLengthLong > maxBytes) throw RepoError.TooLarge(maxBytes)
                    val output = ByteArrayOutputStream()
                    connection.inputStream.use { input ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            val count = input.read(buffer)
                            if (count == -1) break
                            if (output.size() + count.toLong() > maxBytes) throw RepoError.TooLarge(maxBytes)
                            output.write(buffer, 0, count)
                        }
                    }
                    return RepoResponse(output.toByteArray(), current)
                } finally {
                    connection.disconnect()
                }
            }
            throw RepoError.InvalidUrl()
        } catch (error: IOException) {
            throw RepoError.Network(error)
        }
    }

    private companion object {
        val REDIRECTS = setOf(301, 302, 303, 307, 308)
    }
}
