package com.weiboreopen.core

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import java.io.IOException
import java.net.HttpURLConnection.HTTP_FORBIDDEN
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

private const val MAX_MEDIA_REDIRECTS = 3
private const val LIVE_PHOTO_WRAPPER_HOST = "video.weibo.com"
private const val LIVE_PHOTO_WRAPPER_PATH = "/media/play"
private const val LIVE_PHOTO_QUERY_NAME = "livephoto"
private const val MAX_COMPIC_HTML_BYTES = 65_536L
private const val MAX_COMPIC_CACHE_ENTRIES = 512
private val redirectCodes = setOf(301, 302, 303, 307, 308)
private val challengeParts = listOf("passport", "login", "visitor", "captcha", "signin", "sso", "oauth")
private val mediaCredentials =
    listOf("Cookie", "Cookie2", "Authorization", "Proxy-Authorization", "X-XSRF-TOKEN", "XSRF-TOKEN")
private val redirectAuthority = Regex("""^(?:[a-z][a-z0-9+.-]*:)?/{2,}([^/?#]*)""", RegexOption.IGNORE_CASE)

@Volatile
private var cachedLoopbackPair: Pair<String, HttpUrl?>? = null

internal fun httpCandidate(raw: String?): String? {
    val trimmed = raw?.trim().orEmpty()
    return when {
        trimmed.startsWith("//") -> "https:$trimmed"
        trimmed.startsWith("https://", ignoreCase = true) || trimmed.startsWith("http://", ignoreCase = true) -> trimmed
        else -> null
    }
}

internal fun parseLoopbackOrigin(loopbackOrigin: String?): HttpUrl? {
    val origin = loopbackOrigin?.takeIf(String::isNotEmpty) ?: return null
    val cached = cachedLoopbackPair
    return if (cached != null && cached.first == origin) {
        cached.second
    } else {
        origin.toHttpUrlOrNull().also { cachedLoopbackPair = origin to it }
    }
}

internal fun mediaUrl(
    raw: String?,
    loopbackOrigin: String? = null,
): String? {
    val value = raw?.trim().orEmpty()
    val candidate =
        when {
            value.isEmpty() -> null
            value.startsWith("//") -> "https:$value"
            value.startsWith('/') -> loopbackOrigin?.let { "$it$value" }
            else -> httpCandidate(value)
        }
    val url = candidate?.toHttpUrlOrNull()?.takeUnless(HttpUrl::hasUserInfo) ?: return null
    return when {
        url.isMediaLoopback(parseLoopbackOrigin(loopbackOrigin)) -> url.toString()
        url.host.isWeiboMediaHost() ->
            if (url.isHttps) {
                url.toString()
            } else {
                url
                    .newBuilder()
                    .scheme("https")
                    .build()
                    .toString()
            }
        else -> null
    }
}

internal data class LivePhotoWrapper(
    val requestUrl: String,
    val mediaUrl: String,
)

internal fun HttpUrl.isLivePhotoWrapper(): Boolean =
    host == LIVE_PHOTO_WRAPPER_HOST && encodedPath == LIVE_PHOTO_WRAPPER_PATH

internal fun parseLivePhotoWrapper(raw: String?): LivePhotoWrapper? {
    val normalizedOuter = mediaUrl(raw, loopbackOrigin = null)
    val outer = normalizedOuter?.toHttpUrlOrNull()?.takeIf(HttpUrl::isLivePhotoWrapper)
    val paramIndex = outer?.singleLivePhotoParamIndex() ?: return null
    val rawInner = outer.queryParameterValue(paramIndex)?.takeIf(String::isNotBlank)
    val normalizedInner = rawInner?.let { mediaUrl(it, loopbackOrigin = null) }
    val validInner =
        normalizedInner
            ?.toHttpUrlOrNull()
            ?.takeUnless { it.isLivePhotoWrapper() || it.isChallengeTarget() }
            ?.let { normalizedInner }
    return validInner?.let { inner ->
        val requestUrl =
            if (rawInner == inner) {
                normalizedOuter
            } else {
                replaceLivePhotoQuery(outer, paramIndex, inner)
            }
        LivePhotoWrapper(requestUrl = requestUrl, mediaUrl = inner)
    }
}

private fun HttpUrl.singleLivePhotoParamIndex(): Int? {
    val matches =
        (0 until querySize).filter { queryParameterName(it).equals(LIVE_PHOTO_QUERY_NAME, ignoreCase = true) }
    return matches.singleOrNull()?.takeIf { queryParameterName(it) == LIVE_PHOTO_QUERY_NAME }
}

private fun HttpUrl.hasLivePhotoQueryParam(): Boolean =
    (0 until querySize).any { queryParameterName(it).equals(LIVE_PHOTO_QUERY_NAME, ignoreCase = true) }

private fun replaceLivePhotoQuery(
    outer: HttpUrl,
    paramIndex: Int,
    normalizedInner: String,
): String {
    val encodedInner = URLEncoder.encode(normalizedInner, Charsets.UTF_8.name()).replace("+", "%20")
    val segments = outer.encodedQuery?.split('&').orEmpty()
    val builder = outer.newBuilder().encodedQuery(null)
    if (segments.size == outer.querySize) {
        segments.forEachIndexed { index, segment ->
            if (index == paramIndex) {
                builder.addEncodedQueryParameter(LIVE_PHOTO_QUERY_NAME, encodedInner)
            } else {
                val eq = segment.indexOf('=')
                if (eq >= 0) {
                    builder.addEncodedQueryParameter(segment.substring(0, eq), segment.substring(eq + 1))
                } else {
                    builder.addEncodedQueryParameter(segment, null)
                }
            }
        }
    } else {
        for (index in 0 until outer.querySize) {
            if (index == paramIndex) {
                builder.addEncodedQueryParameter(LIVE_PHOTO_QUERY_NAME, encodedInner)
            } else {
                builder.addQueryParameter(outer.queryParameterName(index), outer.queryParameterValue(index))
            }
        }
    }
    return builder.build().toString()
}

private fun String.isWeiboMediaHost(): Boolean =
    this == "weibo.com" ||
        this == "face.t.sinajs.cn" ||
        endsWith(".weibo.com") ||
        endsWith(".sinaimg.cn") ||
        endsWith(".weibocdn.com")

private fun HttpUrl.isMediaLoopback(origin: HttpUrl?): Boolean =
    origin != null &&
        (host == "127.0.0.1" || host == "10.0.2.2") &&
        host == origin.host &&
        scheme == origin.scheme &&
        port == origin.port

private fun HttpUrl.isChallengeTarget(): Boolean =
    (host.split('.') + pathSegments).any { part ->
        challengeParts.any { part.startsWith(it, ignoreCase = true) }
    }

private fun HttpUrl.hasUserInfo(): Boolean = username.isNotEmpty() || password.isNotEmpty()

internal class MediaRedirectRejected(
    val challenge: Boolean = false,
) : IOException("媒体重定向已拒绝")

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
    private val resolvedCommentPictures = ConcurrentHashMap<String, String>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = mediaUrl(request.url.toString(), loopbackOrigin) ?: throw IOException("不支持此媒体地址")
        val parsed = url.toHttpUrlOrNull() ?: throw IOException("不支持此媒体地址")
        val targetUrl =
            if (parsed.isLivePhotoWrapper() && parsed.hasLivePhotoQueryParam()) {
                parseLivePhotoWrapper(url)?.requestUrl ?: throw MediaRedirectRejected()
            } else {
                url
            }
        val prepared =
            request
                .newBuilder()
                .url(targetUrl)
                .header("Referer", WEIBO_HOME)
                .header("User-Agent", userAgent())
                .apply { mediaCredentials.forEach { removeHeader(it) } }
                .build()
        return when {
            prepared.method in listOf("GET", "HEAD") && prepared.url.isCommentPicturePage(configuredOrigin) ->
                resolveCommentPicture(chain, prepared)
            !followMediaRedirects -> chain.proceed(prepared)
            prepared.url.isChallengeTarget() -> throw MediaRedirectRejected(challenge = true)
            else -> proceedWithRedirects(chain, prepared)
        }
    }

    private fun resolveCommentPicture(
        chain: Interceptor.Chain,
        prepared: Request,
    ): Response {
        val key = prepared.url.toString()
        val cached = resolvedCommentPictures[key]
        if (cached != null) {
            return proceedResolved(chain, prepared.newBuilder().url(cached).build())
        }
        val pageRequest =
            prepared
                .newBuilder()
                .get()
                .removeHeader("Range")
                .build()
        val response = chain.proceed(pageRequest)
        return if (!response.isSuccessful || !response.isHtmlContent()) {
            response
        } else {
            val html = readHtmlSnippet(response)
            val target = extractCommentPictureUrl(html) ?: throw MediaRedirectRejected()
            if (resolvedCommentPictures.size >= MAX_COMPIC_CACHE_ENTRIES) resolvedCommentPictures.clear()
            resolvedCommentPictures[key] = target
            proceedResolved(chain, prepared.newBuilder().url(target).build())
        }
    }

    private fun Response.isHtmlContent(): Boolean {
        val bodySubtype = body?.contentType()?.subtype
        val headerSubtype =
            header("Content-Type")
                ?.substringAfter('/', "")
                ?.substringBefore(';')
                ?.trim()
        return (bodySubtype ?: headerSubtype).equals("html", ignoreCase = true)
    }

    private fun readHtmlSnippet(response: Response): String =
        response.use { page ->
            val source = page.body?.source() ?: return@use ""
            source.request(MAX_COMPIC_HTML_BYTES)
            source.buffer.clone().readUtf8()
        }

    private fun proceedResolved(
        chain: Interceptor.Chain,
        request: Request,
    ): Response =
        if (!followMediaRedirects) {
            chain.proceed(request)
        } else if (request.url.isChallengeTarget()) {
            throw MediaRedirectRejected(challenge = true)
        } else {
            proceedWithRedirects(chain, request)
        }

    private fun extractCommentPictureUrl(html: String): String? =
        Jsoup
            .parse(html)
            .select("img[src]")
            .firstNotNullOfOrNull { element ->
                val raw = element.attr("src").trim()
                val normalized = mediaUrl(raw, loopbackOrigin) ?: return@firstNotNullOfOrNull null
                val parsed = normalized.toHttpUrlOrNull() ?: return@firstNotNullOfOrNull null
                val validHost = parsed.isDirectWeiboPhoto() || parsed.isMediaLoopback(configuredOrigin)
                if (!validHost || parsed.isChallengeTarget()) return@firstNotNullOfOrNull null
                val upgraded = upgradeSinaImageToLarge(normalized)
                mediaUrl(upgraded, loopbackOrigin)?.takeUnless { it.toHttpUrlOrNull()?.isChallengeTarget() == true }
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
        val isChallenge = target.isChallengeTarget()
        if (!allowed || hasCredentials || isChallenge) {
            throw MediaRedirectRejected(challenge = isChallenge && allowed && !hasCredentials)
        }
        return target
    }
}
