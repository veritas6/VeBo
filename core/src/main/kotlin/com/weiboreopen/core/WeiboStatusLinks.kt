package com.weiboreopen.core

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val MAX_SHORT_LINK_HOPS = 3
private const val MAX_SHORT_LINK_CACHE_ENTRIES = 200
private const val SHORT_LINK_CONNECT_SECONDS = 4L
private const val SHORT_LINK_READ_SECONDS = 4L
private const val SHORT_LINK_CALL_SECONDS = 5L
private const val NOT_STATUS_SENTINEL = ""

private val shortLinkRedirectCodes = setOf(301, 302, 303, 307, 308)
private val statusHosts =
    setOf("weibo.com", "www.weibo.com", "m.weibo.com", "m.weibo.cn", "weibo.cn", "share.api.weibo.cn")
private val sinaUrlHosts = setOf("weibo.cn", "m.weibo.cn", "weibo.com", "www.weibo.com", "m.weibo.com")
private val redirectFollowHosts = statusHosts + "t.cn"
private val statusPathPrefixes = setOf("detail", "status", "statuses")
private val statusChallengeTokens = listOf("passport", "login", "visitor", "captcha", "signin", "sso", "oauth")
private val nonStatusPathSegments =
    setOf(
        "about",
        "album",
        "all",
        "api",
        "app",
        "bio",
        "comment",
        "comments",
        "detail",
        "fans",
        "fav",
        "feed",
        "follow",
        "followers",
        "friends",
        "home",
        "hot",
        "info",
        "like",
        "likes",
        "manage",
        "mid",
        "msg",
        "myfans",
        "myfollow",
        "new",
        "photos",
        "pic",
        "profile",
        "repost",
        "reposts",
        "status",
        "statuses",
        "super_index",
        "top",
        "uid",
        "url",
        "videos",
        "vip",
        "wap",
        "web",
        "wenda",
        "wenda_home",
    )
private val uidSegmentPattern = Regex("""^\d{4,20}$""")
private val directStatusIdPattern = Regex("""^[A-Za-z0-9]{1,32}$""")
private val userPathStatusIdPattern = Regex("""^[A-Za-z0-9]{4,32}$""")
private val sharePathPattern = Regex("""^/share/\d+,([A-Za-z0-9]{4,32})\.html$""", RegexOption.IGNORE_CASE)
private val shortCodeSegmentPattern = Regex("""^[A-Za-z0-9_-]{3,32}$""")

fun extractWeiboStatusId(
    raw: String?,
    loopbackOrigin: String? = null,
): String? {
    val trimmed = raw?.trim().orEmpty()
    return if (trimmed.isEmpty()) {
        null
    } else {
        extractStatusIdFromScheme(trimmed)
            ?: extractStatusIdFromWebUrl(trimmed, loopbackOrigin, allowUnwrap = true)
    }
}

internal fun canonicalWeiboStatusUrlFromScheme(raw: String?): String? =
    raw?.trim()?.let(::extractStatusIdFromScheme)?.let { "https://m.weibo.cn/detail/$it" }

fun isWeiboShortLink(
    raw: String?,
    loopbackOrigin: String? = null,
): Boolean = normalizeShortLinkRequest(raw, loopbackOrigin) != null

private fun extractStatusIdFromScheme(raw: String): String? {
    if (!raw.startsWith("sinaweibo://", ignoreCase = true)) return null
    val body = raw.substring("sinaweibo://".length).substringBefore('#')
    val authority = body.substringBefore('?').trimEnd('/').lowercase()
    val query = body.substringAfter('?', "")
    return if (authority !in setOf("detail", "status") || query.isEmpty()) {
        null
    } else {
        val params = parseSchemeQuery(query)
        listOf("mblogid", "mid", "id").firstNotNullOfOrNull { key ->
            params[key]?.takeIf(::isValidDirectStatusId)
        }
    }
}

private fun parseSchemeQuery(query: String): Map<String, String> =
    buildMap {
        query.split('&').forEach { pair ->
            val key = pair.substringBefore('=').lowercase()
            val value = pair.substringAfter('=', "").trim()
            if (key.isNotEmpty() && value.isNotEmpty() && key !in this) {
                put(key, value)
            }
        }
    }

private fun extractStatusIdFromWebUrl(
    raw: String,
    loopbackOrigin: String?,
    allowUnwrap: Boolean,
): String? {
    val parsed = parseSafeHttpUrl(raw) ?: return null
    val host = parsed.host.lowercase()
    val isLoopback = parsed.matchesOrigin(loopbackOrigin)
    val allowedHost = isLoopback || (parsed.port == HttpUrl.defaultPort(parsed.scheme) && host in statusHosts)
    return when {
        !allowedHost -> null
        allowUnwrap && (isLoopback || host in sinaUrlHosts) && parsed.encodedPath == "/sinaurl" ->
            parsed.queryParameter("u")?.let { extractStatusIdFromWebUrl(it, loopbackOrigin, allowUnwrap = false) }
        host == "share.api.weibo.cn" -> extractShareStatusId(parsed)
        else -> extractStandardStatusId(parsed)
    }
}

private fun extractShareStatusId(url: HttpUrl): String? =
    url.queryParameter("weibo_id")?.trim()?.takeIf(::isValidUserPathStatusId)
        ?: sharePathPattern
            .matchEntire(url.encodedPath)
            ?.groupValues
            ?.get(1)
            ?.takeIf(::isValidUserPathStatusId)

private fun extractStandardStatusId(url: HttpUrl): String? {
    val rawSegments = url.encodedPathSegments
    val segments = if (rawSegments.size > 1 && rawSegments.last().isEmpty()) rawSegments.dropLast(1) else rawSegments
    if (segments.size != 2) return null
    val (first, second) = segments
    return when {
        first.lowercase() in statusPathPrefixes && isValidDirectStatusId(second) -> second
        uidSegmentPattern.matches(first) && isValidUserPathStatusId(second) -> second
        else -> null
    }
}

private fun isValidDirectStatusId(candidate: String): Boolean =
    directStatusIdPattern.matches(candidate) && candidate.lowercase() !in nonStatusPathSegments

private fun isValidUserPathStatusId(candidate: String): Boolean =
    userPathStatusIdPattern.matches(candidate) && candidate.lowercase() !in nonStatusPathSegments

private fun parseSafeHttpUrl(raw: String?): HttpUrl? {
    val trimmed = raw?.trim().orEmpty()
    val normalized = if (trimmed.startsWith("//")) "https:$trimmed" else trimmed
    val parsed = normalized.takeIf(String::isNotEmpty)?.toHttpUrlOrNull() ?: return null
    val clean = parsed.scheme in setOf("http", "https") && parsed.username.isEmpty() && parsed.password.isEmpty()
    return parsed.takeIf { clean }
}

private fun HttpUrl.matchesOrigin(origin: String?): Boolean {
    val target = origin?.toHttpUrlOrNull() ?: return false
    return host.equals(target.host, ignoreCase = true) && scheme == target.scheme && port == target.port
}

private fun normalizeShortLinkRequest(
    raw: String?,
    loopbackOrigin: String?,
): HttpUrl? {
    val parsed = parseSafeHttpUrl(raw) ?: return null
    val rawSegments = parsed.encodedPathSegments
    val segments = if (rawSegments.size > 1 && rawSegments.last().isEmpty()) rawSegments.dropLast(1) else rawSegments
    return if (loopbackOrigin != null) {
        val matchesLoopback =
            parsed.matchesOrigin(loopbackOrigin) &&
                segments.size == 2 &&
                segments[0].equals("t.cn", ignoreCase = true) &&
                shortCodeSegmentPattern.matches(segments[1])
        parsed.takeIf { matchesLoopback }
    } else {
        val matchesPublic =
            parsed.host.equals("t.cn", ignoreCase = true) &&
                parsed.port == HttpUrl.defaultPort(parsed.scheme) &&
                segments.size == 1 &&
                shortCodeSegmentPattern.matches(segments[0])
        if (matchesPublic) parsed.newBuilder().scheme("https").build() else null
    }
}

private fun HttpUrl.normalizeRedirectHop(loopbackOrigin: String?): HttpUrl? {
    val clean = scheme in setOf("http", "https") && username.isEmpty() && password.isEmpty()
    if (!clean || isStatusChallengeTarget()) return null
    return if (loopbackOrigin != null) {
        takeIf { matchesOrigin(loopbackOrigin) }
    } else {
        val allowed =
            host.lowercase() in redirectFollowHosts &&
                port == HttpUrl.defaultPort(scheme)
        if (allowed) newBuilder().scheme("https").build() else null
    }
}

private fun HttpUrl.isStatusChallengeTarget(): Boolean {
    val hostLower = host.lowercase()
    val pathLower = encodedPath.lowercase()
    return statusChallengeTokens.any { token ->
        hostLower.startsWith("$token.") || hostLower.contains(".$token.") || pathLower.contains(token)
    }
}

private sealed interface ShortLinkHop {
    data class Resolved(
        val statusId: String,
    ) : ShortLinkHop

    data class Next(
        val url: HttpUrl,
    ) : ShortLinkHop

    data object NotStatus : ShortLinkHop
}

class WeiboShortLinkResolver(
    private val loopbackOrigin: String? = null,
    private val customClient: OkHttpClient? = null,
) {
    private val http: OkHttpClient
        get() = customClient ?: sharedClient
    private val cache = ConcurrentHashMap<String, String>()

    suspend fun resolveStatusId(rawUrl: String): String? {
        val direct = extractWeiboStatusId(rawUrl, loopbackOrigin)
        val initial = if (direct == null) normalizeShortLinkRequest(rawUrl, loopbackOrigin) else null
        val key = initial?.toString()
        val cached = key?.let { cache[it] }
        return when {
            direct != null -> direct
            initial == null || key == null -> null
            cached != null -> cached.ifEmpty { null }
            else -> probeAndCache(initial, key)
        }
    }

    private suspend fun probeAndCache(
        initial: HttpUrl,
        cacheKey: String,
    ): String? {
        var current: HttpUrl? = initial
        return try {
            var resolved: String? = null
            var step = 0
            while (current != null && step < MAX_SHORT_LINK_HOPS) {
                step += 1
                when (val outcome = probeSingleHop(current)) {
                    is ShortLinkHop.Resolved -> {
                        resolved = outcome.statusId
                        current = null
                    }
                    is ShortLinkHop.Next -> current = outcome.url
                    ShortLinkHop.NotStatus -> current = null
                }
            }
            storeCache(cacheKey, resolved ?: NOT_STATUS_SENTINEL)
            resolved
        } catch (_: IOException) {
            null
        }
    }

    private suspend fun probeSingleHop(url: HttpUrl): ShortLinkHop {
        val request =
            Request
                .Builder()
                .url(url)
                .get()
                .header("User-Agent", DESKTOP_USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
                .build()
        return http.newCall(request).awaitHeaderHop(url, loopbackOrigin)
    }

    private fun storeCache(
        key: String,
        value: String,
    ) {
        if (cache.size >= MAX_SHORT_LINK_CACHE_ENTRIES) cache.clear()
        cache[key] = value
    }

    companion object {
        private val sharedClient: OkHttpClient by lazy {
            OkHttpClient
                .Builder()
                .cookieJar(CookieJar.NO_COOKIES)
                .connectTimeout(SHORT_LINK_CONNECT_SECONDS, TimeUnit.SECONDS)
                .readTimeout(SHORT_LINK_READ_SECONDS, TimeUnit.SECONDS)
                .callTimeout(SHORT_LINK_CALL_SECONDS, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .build()
        }
    }
}

private suspend fun Call.awaitHeaderHop(
    current: HttpUrl,
    loopbackOrigin: String?,
): ShortLinkHop =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(
            object : Callback {
                override fun onFailure(
                    call: Call,
                    e: IOException,
                ) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }

                override fun onResponse(
                    call: Call,
                    response: Response,
                ) {
                    val outcome =
                        response.use { res ->
                            evaluateHopResponse(current, res.code, res.header("Location"), loopbackOrigin)
                        }
                    if (continuation.isActive) continuation.resume(outcome)
                }
            },
        )
    }

private fun evaluateHopResponse(
    current: HttpUrl,
    code: Int,
    rawLocation: String?,
    loopbackOrigin: String?,
): ShortLinkHop {
    val location = rawLocation?.trim().orEmpty()
    if (code !in shortLinkRedirectCodes || location.isEmpty()) return ShortLinkHop.NotStatus
    val schemeId = extractStatusIdFromScheme(location)
    val resolvedUrl = if (schemeId == null) current.resolve(location) else null
    val webId = resolvedUrl?.let { extractWeiboStatusId(it.toString(), loopbackOrigin) }
    val nextHop = if (schemeId == null && webId == null) resolvedUrl?.normalizeRedirectHop(loopbackOrigin) else null
    return when {
        schemeId != null -> ShortLinkHop.Resolved(schemeId)
        webId != null -> ShortLinkHop.Resolved(webId)
        nextHop != null -> ShortLinkHop.Next(nextHop)
        else -> ShortLinkHop.NotStatus
    }
}
