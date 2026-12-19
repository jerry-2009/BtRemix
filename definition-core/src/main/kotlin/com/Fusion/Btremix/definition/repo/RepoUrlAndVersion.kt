package com.Fusion.Btremix.definition.repo

import java.net.URI
import java.net.URISyntaxException
import java.security.MessageDigest

object RepoUrls {
    internal fun checked(raw: String, allowCleartextHttp: Boolean): URI {
        val uri = try {
            URI(raw)
        } catch (_: URISyntaxException) {
            throw RepoError.InvalidUrl()
        }
        val validScheme = uri.scheme.equals("https", true) ||
            (allowCleartextHttp && uri.scheme.equals("http", true))
        if (!validScheme || uri.host.isNullOrBlank() || uri.rawUserInfo != null ||
            uri.port !in -1..65535 || uri.rawFragment != null
        ) throw RepoError.InvalidUrl()
        return uri
    }

    fun normalizeIndexUrl(raw: String, allowCleartextHttp: Boolean = false): String {
        val uri = checked(raw.trim(), allowCleartextHttp).normalize()
        val path = uri.rawPath
        val index = if (path.endsWith(".json", true)) path else path.trimEnd('/') + "/index.json"
        val scheme = uri.scheme.lowercase()
        val defaultPort = if (scheme == "https") 443 else 80
        val port = if (uri.port == -1 || uri.port == defaultPort) "" else ":${uri.port}"
        val query = uri.rawQuery?.let { "?$it" }.orEmpty()
        return "$scheme://${uri.host.lowercase()}$port$index$query"
    }

    fun resolvePackageUrl(indexUrl: String, entryUrl: String, allowCleartextHttp: Boolean = false): String {
        val base = checked(indexUrl, allowCleartextHttp)
        if (entryUrl.isBlank()) throw RepoError.InvalidUrl()
        val resolved = try {
            base.resolve(entryUrl)
        } catch (_: IllegalArgumentException) {
            throw RepoError.InvalidUrl()
        }
        return checked(resolved.toString(), allowCleartextHttp && base.scheme.equals("http", true)).toString()
    }
}

object RepoSemVer {
    fun compare(a: String, b: String): Int {
        val left = a.substringBefore('+').split('-', limit = 2)
        val right = b.substringBefore('+').split('-', limit = 2)
        val base = compareParts(left.first(), right.first())
        if (base != 0) return base
        if (left.size != right.size) return right.size.compareTo(left.size)
        return if (left.size == 1) 0 else compareParts(left[1], right[1])
    }

    private fun compareParts(a: String, b: String): Int {
        val left = a.split('.')
        val right = b.split('.')
        for (i in 0 until minOf(left.size, right.size)) {
            val x = left[i]
            val y = right[i]
            val xn = x.all { it in '0'..'9' }
            val yn = y.all { it in '0'..'9' }
            val order = when {
                xn != yn -> yn.compareTo(xn)
                xn && x.length != y.length -> x.length.compareTo(y.length)
                else -> x.compareTo(y)
            }
            if (order != 0) return order
        }
        return left.size.compareTo(right.size)
    }
}

object RepoDigest {
    fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }
}
