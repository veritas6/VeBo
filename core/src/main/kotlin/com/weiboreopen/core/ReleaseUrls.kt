package com.weiboreopen.core

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException

private const val HTTPS_PORT = 443
private const val GITHUB = "github.com"
private val projectPath = listOf("veritas6", "VeBo", "releases")
private val releasePagePath = projectPath + "tag"
private val releaseDownloadPath = projectPath + "download"

internal fun isReleasePage(value: String): Boolean {
    val path = projectSegments(value) ?: return false
    return path == projectPath || (path.dropLast(1) == releasePagePath && path.last().isNotBlank())
}

internal fun isReleaseDownload(value: String): Boolean {
    val path = projectSegments(value) ?: return false
    return path.dropLast(2) == releaseDownloadPath && path.last().endsWith(".apk", ignoreCase = true)
}

private fun projectSegments(value: String): List<String>? {
    val url = value.toHttpUrlOrNull() ?: return null
    val safe = url.host == GITHUB && url.isTrusted(value) && url.fragment == null
    return url.pathSegments.takeIf { safe && it.all(::isSafeSegment) }
}

private fun isSafeSegment(segment: String): Boolean =
    segment.isNotBlank() && segment.none { it == '/' || it == '\\' || it.isISOControl() }

internal fun HttpUrl.releaseRedirect(location: String?): HttpUrl {
    val next = location?.let(::resolve) ?: throw IOException("Invalid release redirect")
    if (!next.isTrusted(location)) throw IOException("Untrusted release redirect")
    return next
}

private fun HttpUrl.isTrusted(raw: String): Boolean {
    val trustedHost = host == GITHUB || host.endsWith(".githubusercontent.com")
    return isHttps && port == HTTPS_PORT && trustedHost && username.isEmpty() && password.isEmpty() && validUri(raw)
}

// HttpUrl normalizes empty userinfo away, so inspect the original authority as well.
private fun validUri(raw: String): Boolean =
    try {
        val uri = URI(raw)
        uri.rawUserInfo == null &&
            uri.rawAuthority?.contains('@') != true &&
            !raw.startsWith("///") &&
            (!uri.isAbsolute || uri.host != null)
    } catch (_: URISyntaxException) {
        false
    }
