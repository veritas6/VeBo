package com.weiboreopen.core

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.HttpURLConnection.HTTP_FORBIDDEN

private const val MAX_MEDIA_REDIRECTS = 3
private val redirectCodes = setOf(301, 302, 303, 307, 308)
private val challengeParts = listOf("passport", "login", "visitor", "captcha", "signin", "sso", "oauth")
private val mediaCredentials =
    listOf("Cookie", "Cookie2", "Authorization", "Proxy-Authorization", "X-XSRF-TOKEN", "XSRF-TOKEN")
private val redirectAuthority = Regex("""^(?:[a-z][a-z0-9+.-]*:)?/{2,}([^/?#]*)""", RegexOption.IGNORE_CASE)

internal fun mediaUrl(
    raw: String?,
    loopbackOrigin: String? = null,
): String? {
    val value = raw?.trim().orEmpty()
    val url =
        when {
            value.startsWith("//") -> "https:$value"
            value.startsWith('/') && loopbackOrigin != null -> "$loopbackOrigin$value"
            else -> value
        }.toHttpUrlOrNull() ?: return null
    return when {
        url.hasUserInfo() -> null
        url.isMediaLoopback(loopbackOrigin?.toHttpUrlOrNull()) -> url.toString()
        url.host.isWeiboMediaHost() ->
            url
                .newBuilder()
                .scheme("https")
                .build()
                .toString()
        else -> null
    }
}

private fun String.isWeiboMediaHost(): Boolean =
    this == "weibo.com" ||
        this == "face.t.sinajs.cn" ||
        endsWith(".weibo.com") ||
        endsWith(".sinaimg.cn") ||
        endsWith(".weibocdn.com")

private fun HttpUrl.isMediaLoopback(origin: HttpUrl?): Boolean =
    host in setOf("127.0.0.1", "10.0.2.2") &&
        host == origin?.host &&
        scheme == origin.scheme &&
        port == origin.port

private fun HttpUrl.isChallengeTarget(): Boolean =
    (host.split('.') + pathSegments).any { part ->
        challengeParts.any { part.startsWith(it, ignoreCase = true) }
    }

private fun HttpUrl.hasUserInfo(): Boolean = username.isNotEmpty() || password.isNotEmpty()

internal class MediaRedirectRejected : IOException("媒体重定向已拒绝")

// OkHttpDataSource's HTTP exception reports the original DataSpec, even for a redirected request.
internal class RedirectedMediaForbidden(
    val signed: Boolean,
) : IOException("媒体服务器拒绝播放")

class SinaRefererInterceptor(
    private val userAgent: () -> String,
    private val loopbackOrigin: String?,
    private val followMediaRedirects: Boolean = false,
) : Interceptor {
    private val configuredOrigin = loopbackOrigin?.toHttpUrlOrNull()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = mediaUrl(request.url.toString(), loopbackOrigin) ?: throw IOException("不支持此媒体地址")
        val prepared =
            request
                .newBuilder()
                .url(url)
                .header("Referer", WEIBO_HOME)
                .header("User-Agent", userAgent())
                .apply { mediaCredentials.forEach { removeHeader(it) } }
                .build()
        if (!followMediaRedirects) return chain.proceed(prepared)
        if (prepared.url.isChallengeTarget()) throw MediaRedirectRejected()
        return proceedWithRedirects(chain, prepared)
    }

    private fun proceedWithRedirects(
        chain: Interceptor.Chain,
        prepared: Request,
    ): Response {
        var request = prepared
        repeat(MAX_MEDIA_REDIRECTS + 1) { hop ->
            val response = chain.proceed(request)
            if (hop > 0 && response.code == HTTP_FORBIDDEN) {
                response.close()
                throw RedirectedMediaForbidden(request.url.hasExpiringMediaSignature())
            }
            if (response.code !in redirectCodes || request.method !in listOf("GET", "HEAD")) return response
            val location = response.use { it.header("Location") }
            if (hop == MAX_MEDIA_REDIRECTS) throw MediaRedirectRejected()
            request = request.newBuilder().url(redirectTarget(request.url, location)).build()
        }
        error("Unreachable redirect state")
    }

    private fun redirectTarget(
        from: HttpUrl,
        location: String?,
    ): HttpUrl {
        val target = location?.takeIf(String::isNotBlank)?.let(from::resolve) ?: throw MediaRedirectRejected()
        val allowed =
            if (from.isMediaLoopback(configuredOrigin)) {
                target.isMediaLoopback(configuredOrigin)
            } else {
                target.host.isWeiboMediaHost() && target.isHttps
            }
        val address = location.trim().replace('\\', '/')
        val authority = redirectAuthority.find(address)?.groupValues?.get(1)
        val hasCredentials = target.hasUserInfo() || '@' in authority.orEmpty()
        if (!allowed || hasCredentials || target.isChallengeTarget()) throw MediaRedirectRejected()
        return target
    }
}
