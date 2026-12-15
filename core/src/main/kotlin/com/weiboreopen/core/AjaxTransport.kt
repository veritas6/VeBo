package com.weiboreopen.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.URLDecoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.time.TimeSource

internal class AjaxTransport private constructor(
    private val base: HttpUrl,
    session: Session?,
    initialChallenge: ApiResult.SessionChallenge?,
    private val webImBase: HttpUrl = WEB_IM_BASE,
    private val minIntervalMs: Long = MIN_INTERVAL_MS,
    val online: Boolean = base.scheme == "https",
) {
    constructor(
        baseUrl: String,
        session: Session?,
        allowLoopback: Boolean,
        initialChallenge: ApiResult.SessionChallenge? = null,
    ) : this(baseUrl.toHttpUrl(), session, initialChallenge) {
        require((online && base.host == "weibo.com") || (allowLoopback && !online && base.host in LOOPBACK_HOSTS))
    }

    private var session = session
    private val rate = Mutex()
    private var lastStart: TimeSource.Monotonic.ValueTimeMark? = null
    private val challenge = MutableStateFlow(initialChallenge)
    val sessionChallenge = challenge.asStateFlow()
    private val client =
        OkHttpClient
            .Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()

    init {
        require(base.username.isEmpty() && base.password.isEmpty() && base.encodedPath == "/")
    }

    private suspend fun awaitRequestInterval() {
        if (!online) return
        val sinceLast = lastStart?.elapsedNow()?.inWholeMilliseconds ?: minIntervalMs
        delay((minIntervalMs - sinceLast).coerceAtLeast(0))
        lastStart = TimeSource.Monotonic.markNow()
    }

    suspend fun commentPost(
        path: String,
        asJson: Boolean,
        fields: List<Pair<String, String>>,
    ): ApiResult =
        if (asJson) {
            send(url(path), jsonBody(fields))
        } else {
            val form = FormBody.Builder().apply { fields.forEach { (key, value) -> add(key, value) } }.build()
            send(url(path), form)
        }

    suspend fun jsonPost(
        path: String,
        vararg fields: Pair<String, String>,
    ): ApiResult = send(url(path), jsonBody(fields.asIterable()))

    suspend fun get(
        path: String,
        vararg params: Pair<String, String?>,
        refererOverride: String? = null,
    ) = send(url(path, *params), referer = refererOverride.takeIf { online } ?: WEIBO_HOME)

    suspend fun searchWebPage(
        query: String,
        page: Int,
    ): ApiResult {
        check(online && webImBase == WEB_IM_BASE)
        val target =
            SEARCH_WEB_BASE
                .newBuilder()
                .addQueryParameter("q", query)
                .apply { if (page > 1) addQueryParameter("page", page.toString()) }
                .build()
        return sendHtml(target, referer = "https://s.weibo.com/") { body, status, elapsed ->
            val payload = SearchHtmlParser.toSearchPayload(body, page)
            ApiResult.Success(status, elapsed, payload)
        }
    }

    private suspend fun sendHtml(
        url: HttpUrl,
        referer: String,
        parse: (body: String, status: Int, elapsed: Long) -> ApiResult,
    ): ApiResult =
        withContext(Dispatchers.IO) {
            rate.withLock {
                challenge.value?.let { return@withLock it }
                val active = session.takeIf { online }
                if (online && active?.loggedIn != true) {
                    return@withLock ApiResult.SessionChallenge(null, 0).also { challenge.value = it }
                }
                awaitRequestInterval()
                val request =
                    Request
                        .Builder()
                        .url(url)
                        .header("Referer", referer)
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                        .header("User-Agent", session?.userAgent?.takeUnless(String::isBlank) ?: DESKTOP_USER_AGENT)
                if (active != null) request.header("Cookie", active.cookieHeader)
                val reply = executeHtml(client, request.build(), active, base, parse)
                session = reply.session ?: session
                reply.result.also { if (it is ApiResult.SessionChallenge) challenge.value = it }
            }
        }

    suspend fun webImGet(
        read: WebImRead,
        vararg params: Pair<String, String?>,
    ): ApiResult = send(webImUrl(read.file, *params), referer = WEB_IM_REFERER)

    suspend fun webImFormPost(
        file: String,
        vararg fields: Pair<String, String>,
    ): ApiResult {
        val builder = FormBody.Builder()
        fields.forEach { (name, value) -> builder.add(name, value) }
        return send(webImUrl(file), builder.build(), WEB_IM_REFERER, WEB_IM_ORIGIN)
    }

    private fun webImUrl(
        file: String,
        vararg params: Pair<String, String?>,
    ): HttpUrl {
        check(online)
        return webImBase
            .newBuilder()
            .addPathSegment(file)
            .queryParams(params)
            .build()
    }

    fun url(
        path: String,
        vararg params: Pair<String, String?>,
    ): HttpUrl =
        base
            .newBuilder()
            .addPathSegments("ajax/$path")
            .queryParams(params)
            .build()

    suspend fun send(
        url: HttpUrl,
        body: RequestBody? = null,
    ): ApiResult {
        require(url.scheme == base.scheme && url.host == base.host && url.port == base.port)
        return send(url, body, WEIBO_HOME)
    }

    private suspend fun send(
        url: HttpUrl,
        body: RequestBody? = null,
        referer: String,
        origin: String? = null,
    ): ApiResult =
        withContext(Dispatchers.IO) {
            rate.withLock {
                challenge.value?.let { return@withLock it }
                val active = session.takeIf { online }
                if (online && active?.loggedIn != true) {
                    return@withLock ApiResult.SessionChallenge(null, 0).also { challenge.value = it }
                }
                awaitRequestInterval()
                val request =
                    Request
                        .Builder()
                        .url(url)
                        .header("X-Requested-With", "XMLHttpRequest")
                        .header("Referer", referer)
                        .header("Accept", "application/json, text/plain, */*")
                        .header("User-Agent", session?.userAgent?.takeUnless(String::isBlank) ?: DESKTOP_USER_AGENT)
                if (active != null) {
                    request.header("Cookie", active.cookieHeader)
                    request.header("X-XSRF-TOKEN", active.xsrfToken)
                }
                if (origin != null) request.header("Origin", origin)
                if (body != null) request.post(body)
                val cookieScope = base.takeUnless { url.host == it.host }
                val reply = execute(client, request.build(), active, cookieScope)
                session = reply.session ?: session
                reply.result.also { if (it is ApiResult.SessionChallenge) challenge.value = it }
            }
        }

    companion object {
        private const val MIN_INTERVAL_MS = 1200L
        private const val WEB_IM_ORIGIN = "https://api.weibo.com"
        private const val WEB_IM_REFERER = "$WEB_IM_ORIGIN/chat"
        private val WEB_IM_BASE = "$WEB_IM_ORIGIN/webim/2/direct_messages/".toHttpUrl()
        private val SEARCH_WEB_BASE = "https://s.weibo.com/weibo".toHttpUrl()
        private val JSON = "application/json; charset=UTF-8".toMediaType()
        private val LOOPBACK_HOSTS = setOf("127.0.0.1", "10.0.2.2")

        fun forOnlineLoopbackTest(
            baseUrl: String,
            session: Session?,
            webImBaseUrl: String,
            initialChallenge: ApiResult.SessionChallenge?,
            minIntervalMs: Long,
        ): AjaxTransport {
            val base = baseUrl.toHttpUrl()
            val webImBase = webImBaseUrl.toHttpUrl()
            require(base.host in LOOPBACK_HOSTS && webImBase.host in LOOPBACK_HOSTS)
            require(webImBase.username.isEmpty() && webImBase.password.isEmpty())
            require(minIntervalMs >= 0)
            return AjaxTransport(base, session, initialChallenge, webImBase, minIntervalMs, online = true)
        }

        private fun jsonBody(fields: Iterable<Pair<String, String>>): RequestBody =
            JsonObject(fields.associate { (key, value) -> key to JsonPrimitive(value) }).toString().toRequestBody(JSON)
    }
}

internal enum class WebImRead(
    val file: String,
) {
    Contacts("contacts.json"),
    Conversation("conversation.json"),
}

private fun HttpUrl.Builder.queryParams(params: Array<out Pair<String, String?>>): HttpUrl.Builder =
    apply { params.forEach { (name, value) -> if (value != null) addQueryParameter(name, value) } }

private class AjaxReply(
    val result: ApiResult,
    val session: Session? = null,
)

private suspend fun execute(
    client: OkHttpClient,
    request: Request,
    session: Session?,
    cookieScope: HttpUrl?,
): AjaxReply =
    suspendCancellableCoroutine { continuation ->
        val start = TimeSource.Monotonic.markNow()
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(
            object : Callback {
                override fun onFailure(
                    call: Call,
                    e: IOException,
                ) {
                    val elapsed = start.elapsedNow().inWholeMilliseconds
                    continuation.resume(AjaxReply(ApiResult.Failure(null, elapsed, "网络请求失败", FailureStage.Network)))
                }

                override fun onResponse(
                    call: Call,
                    response: Response,
                ) {
                    val elapsed = start.elapsedNow().inWholeMilliseconds
                    val cookies = Cookie.parseAll(request.url, response.headers)
                    val updated =
                        session?.withRefreshedCookies(
                            if (cookieScope == null) cookies else cookies.filter { it.matches(cookieScope) },
                        )
                    val result =
                        try {
                            response.use { decode(it, elapsed, listOfNotNull(session, updated)) }
                        } catch (_: IOException) {
                            ApiResult.Failure(response.code, elapsed, "响应读取失败", FailureStage.Response)
                        }
                    continuation.resume(AjaxReply(result, updated))
                }
            },
        )
    }

private suspend fun executeHtml(
    client: OkHttpClient,
    request: Request,
    session: Session?,
    cookieScope: HttpUrl,
    parse: (body: String, status: Int, elapsed: Long) -> ApiResult,
): AjaxReply =
    suspendCancellableCoroutine { continuation ->
        val start = TimeSource.Monotonic.markNow()
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(
            object : Callback {
                override fun onFailure(
                    call: Call,
                    e: IOException,
                ) {
                    val elapsed = start.elapsedNow().inWholeMilliseconds
                    continuation.resume(AjaxReply(ApiResult.Failure(null, elapsed, "网络请求失败", FailureStage.Network)))
                }

                override fun onResponse(
                    call: Call,
                    response: Response,
                ) {
                    val elapsed = start.elapsedNow().inWholeMilliseconds
                    val cookies = Cookie.parseAll(request.url, response.headers)
                    val updated = session?.withRefreshedCookies(cookies.filter { it.matches(cookieScope) })
                    val result =
                        try {
                            response.use { decodeHtml(it, elapsed, parse) }
                        } catch (_: IOException) {
                            ApiResult.Failure(response.code, elapsed, "响应读取失败", FailureStage.Response)
                        }
                    continuation.resume(AjaxReply(result, updated))
                }
            },
        )
    }

private fun decodeHtml(
    response: Response,
    elapsed: Long,
    parse: (body: String, status: Int, elapsed: Long) -> ApiResult,
): ApiResult {
    val status = response.code
    if (status in challengeStatuses || redirectsToChallenge(response)) {
        return ApiResult.SessionChallenge(status, elapsed)
    }
    val body = response.body?.string().orEmpty()
    return when {
        !response.isSuccessful -> ApiResult.Failure(status, elapsed, "请求未成功", FailureStage.Http)
        !body.contains("feed_list_item") && challengePage.containsMatchIn(body) ->
            ApiResult.SessionChallenge(status, elapsed)
        else -> parse(body, status, elapsed)
    }
}

private val rotatingCookieNames = setOf("XSRF-TOKEN", "WBPSESS")

internal fun Session.withRefreshedCookies(cookies: List<Cookie>): Session {
    val updates = cookies.filter { it.name in rotatingCookieNames }
    if (updates.isEmpty()) return this
    val values = cookieValues().toMutableMap()
    val now = System.currentTimeMillis()
    for (cookie in updates) {
        if (cookie.expiresAt <= now || cookie.value.isBlank()) {
            values.remove(cookie.name)
        } else {
            values[cookie.name] = cookie.value
        }
    }
    val header = values.entries.joinToString("; ") { (name, value) -> "$name=$value" }
    val token = values["XSRF-TOKEN"]?.let(::decodeXsrf).orEmpty()
    return Session(header, token, userAgent, savedAtEpochMs, loggedIn && token.isNotBlank())
}

private fun Session.cookieValues(): Map<String, String> =
    cookieHeader.split(';').associate { entry ->
        entry.substringBefore('=').trim() to entry.substringAfter('=', "").trim()
    }

private fun decodeXsrf(value: String): String =
    try {
        val decoded = URLDecoder.decode(value.replace("+", "%2B"), Charsets.UTF_8.name())
        decoded.takeIf { it.all { char -> char in '!'..'~' } } ?: value
    } catch (_: IllegalArgumentException) {
        value
    }

private val challengeStatuses = setOf(401, 403, 414)
private val redirects = 300..399
private val challengeTarget =
    Regex(
        """passport|login|visitor|captcha|signin|^security\.weibo\.com/|/(?:verify|verification|challenge)(?:/|$)""",
        RegexOption.IGNORE_CASE,
    )
private val challengeMessage = Regex("登录|验证|风控|visitor|captcha|expired", RegexOption.IGNORE_CASE)
private val challengePage =
    Regex(
        """passport|login|visitor|captcha|验证|登录|风控|security\.weibo\.com|security\s+verification|verify\s+your""",
        RegexOption.IGNORE_CASE,
    )
private val sensitiveHint =
    Regex("(?i)https?://|[\\r\\n]|[0-9]{8,}|(?:cookie|token|subp?|wbpsess|authorization)\\s*[=:]")
private val safeErrorCode = Regex("[0-9]{1,7}")
private const val MAX_HINT_LENGTH = 60

private fun decode(
    response: Response,
    elapsed: Long,
    sessions: List<Session>,
): ApiResult {
    val status = response.code
    if (status in challengeStatuses || redirectsToChallenge(response)) {
        return ApiResult.SessionChallenge(status, elapsed)
    }
    return decodeBody(response, elapsed, sessions)
}

private fun redirectsToChallenge(response: Response): Boolean {
    if (response.code !in redirects) return false
    val target = response.header("Location")?.let(response.request.url::resolve)
    return target != null && challengeTarget.containsMatchIn(target.host + target.encodedPath)
}

private fun decodeBody(
    response: Response,
    elapsed: Long,
    sessions: List<Session>,
): ApiResult {
    val status = response.code
    val body = response.body?.string().orEmpty()
    val payload =
        try {
            WeiboJson.parseToJsonElement(body)
        } catch (_: IllegalArgumentException) {
            null
        }
    if (payload !is JsonObject && payload !is JsonArray) {
        return if (challengePage.containsMatchIn(body)) {
            ApiResult.SessionChallenge(status, elapsed)
        } else {
            ApiResult.Failure(status, elapsed, "响应不是 JSON", response.failureStage(FailureStage.Response))
        }
    }
    val fields = payload.fields
    val challengeCode = fields.text("ok") == "-100" || payload.content.fields.text("ok") == "-100"
    val message = fields.text("msg") ?: fields.text("message").orEmpty()
    return when {
        challengeCode || (fields.flag("ok") != true && challengeMessage.containsMatchIn(message)) ->
            ApiResult.SessionChallenge(status, elapsed)
        fields.hasWriteErrorCode() || fields.flag("ok") == false -> {
            ApiResult.Failure(
                status,
                elapsed,
                businessHint(fields, message, sessions),
                response.failureStage(FailureStage.Business),
            )
        }
        !response.isSuccessful -> ApiResult.Failure(status, elapsed, "请求未成功", FailureStage.Http)
        else -> ApiResult.Success(status, elapsed, payload)
    }
}

private fun Response.failureStage(successfulStage: FailureStage): FailureStage =
    if (isSuccessful) successfulStage else FailureStage.Http

internal fun Map<String, JsonElement>.hasWriteErrorCode(): Boolean =
    listOf("error_code", "errno").any {
        text(it)
            ?.trim()
            ?.toBigDecimalOrNull()
            ?.signum()
            ?.let { sign -> sign != 0 } ==
            true
    }

private fun businessHint(
    fields: Map<String, JsonElement>,
    message: String,
    sessions: List<Session>,
): String {
    val code = fields.text("error_code") ?: fields.text("errno") ?: fields.text("code")
    val safeCode = code?.takeIf(safeErrorCode::matches) ?: "-"
    return "ok=0 code=$safeCode ${safeHint(message, sessions)}".trimEnd()
}

private fun safeHint(
    message: String,
    sessions: List<Session>,
): String {
    val secrets = sessions.flatMap { it.cookieValues().values + it.xsrfToken }.filter(String::isNotBlank)
    return if (sensitiveHint.containsMatchIn(message) || secrets.any { message.contains(it) }) {
        "响应提示已省略"
    } else {
        message.take(MAX_HINT_LENGTH)
    }
}
