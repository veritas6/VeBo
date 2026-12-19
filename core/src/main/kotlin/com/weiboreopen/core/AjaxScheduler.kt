package com.weiboreopen.core

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private typealias Decoder = (Response, Long, List<Session>) -> ApiResult
private typealias Waiter = CancellableContinuation<ApiResult>

private val interactiveReads = setOf("/ajax/statuses/show", "/ajax/statuses/longtext", "/ajax/statuses/buildComments")
private val relationOrderedPaths =
    setOf(
        "/ajax/search/users",
        "/ajax/side/search",
        "/ajax/profile/createGroup",
        "/ajax/profile/updateGroup",
        "/ajax/profile/destroyGroup",
        "/ajax/profile/setGroup",
        "/ajax/profile/getGroupList",
        "/ajax/statuses/filterUser",
        "/ajax/statuses/deleteFilters",
    )

private class Exchange(
    val request: Request,
    val decode: Decoder,
    val writeGeneration: Long,
) {
    val interactive = request.body != null || request.url.encodedPath in interactiveReads
    val orderedGroup =
        when {
            "/direct_messages/" in request.url.encodedPath -> "conversation"
            request.url.encodedPath.startsWith("/ajax/friendships/") -> "relations"
            request.url.encodedPath in relationOrderedPaths -> "relations"
            else -> null
        }
    val waiters = mutableListOf<Waiter>()
    var call: Call? = null
    var sequence = 0L

    fun shares(other: Request): Boolean =
        waiters.isNotEmpty() &&
            request.method == "GET" &&
            other.method == "GET" &&
            request.url == other.url &&
            request.headers == other.headers
}

/** One queue per transport. Only admission, cancellation and response commits share the lock. */
internal class AjaxScheduler(
    private val base: HttpUrl,
    session: Session?,
    initialChallenge: ApiResult.SessionChallenge?,
    private val online: Boolean,
    minIntervalMs: Long,
) {
    private val lock = Any()
    private val challenge = MutableStateFlow(initialChallenge)
    val sessionChallenge = challenge.asStateFlow()
    private var active = session.takeIf { online }
    private val cookieVersions = mutableMapOf<String, Long>()
    private var sequence = 0L
    private var writeGeneration = 0L
    private val pending = mutableListOf<Exchange>()
    private val running = mutableListOf<Exchange>()
    private val interval = if (online) minIntervalMs.milliseconds else Duration.ZERO
    private var nextStart: TimeMark? = null
    private val timer = CoroutineScope(Dispatchers.IO)
    private var wakeup: Job? = null
    private val client =
        OkHttpClient
            .Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()

    suspend fun execute(
        request: Request,
        decode: Decoder,
    ): ApiResult =
        suspendCancellableCoroutine { waiter ->
            synchronized(lock) {
                val refusal = refusal()
                if (refusal != null) {
                    waiter.resume(refusal)
                } else {
                    if (request.body != null) writeGeneration++
                    val exchange = joinable(request) ?: Exchange(request, decode, writeGeneration).also(pending::add)
                    exchange.waiters.add(waiter)
                    waiter.invokeOnCancellation { unsubscribe(exchange, waiter) }
                    dispatch()
                }
            }
        }

    // A new read after a write must never reuse an earlier response, even if the URL is identical.
    private fun joinable(request: Request): Exchange? {
        if (request.method != "GET") return null
        val currentGen = writeGeneration
        val lastWrite = pending.indexOfLast { it.request.body != null }
        var queued: Exchange? = null
        var i = lastWrite + 1
        while (i < pending.size && queued == null) {
            val candidate = pending[i++]
            if (candidate.writeGeneration == currentGen && candidate.shares(request)) queued = candidate
        }
        return when {
            queued != null -> queued
            lastWrite >= 0 || running.any { it.request.body != null } -> null
            else -> running.find { it.writeGeneration == currentGen && it.shares(request) }
        }
    }

    private fun nextEligible(): Exchange? {
        val ordered = running.mapNotNullTo(mutableSetOf()) { it.orderedGroup }
        var background: Exchange? = null
        for (exchange in pending) {
            val group = exchange.orderedGroup
            if (group != null && !ordered.add(group)) continue
            if (exchange.interactive) return exchange
            if (background == null) background = exchange
        }
        return background?.takeUnless { running.any { !it.interactive } }
    }

    private fun refusal(): ApiResult.SessionChallenge? {
        if (challenge.value == null && online && active?.loggedIn != true) {
            challenge.value = ApiResult.SessionChallenge(null, 0)
        }
        return challenge.value
    }

    private fun unsubscribe(
        exchange: Exchange,
        waiter: Waiter,
    ) {
        synchronized(lock) {
            if (exchange.waiters.remove(waiter) && exchange.waiters.isEmpty()) {
                // Retain the slot until OkHttp reports termination. New readers cannot join a cancelled call.
                if (pending.remove(exchange)) dispatch() else exchange.call?.cancel()
            }
        }
    }

    // One start per interval on average. Only an interaction may borrow the next interval.
    // Keep one of the two slots free for interactions when a background response stalls.
    private fun dispatch() {
        wakeup?.cancel()
        wakeup = null
        while (running.size < MAX_RUNNING && pending.isNotEmpty() && challenge.value == null) {
            val next = nextEligible() ?: return
            val debt = nextStart?.elapsedNow()?.let { -it } ?: Duration.ZERO
            val wait = if (next.interactive) debt - interval else debt
            if (wait.isPositive()) {
                scheduleWakeup(wait)
                return
            }
            pending.remove(next)
            if (next.waiters.any { it.isActive && it.context.isActive }) {
                running.add(next)
                next.sequence = ++sequence
                enqueue(next, active)
                nextStart = TimeSource.Monotonic.markNow() + interval + debt.coerceAtLeast(Duration.ZERO)
            }
        }
    }

    private fun scheduleWakeup(wait: Duration) {
        wakeup =
            timer.launch {
                delay(wait)
                synchronized(lock) {
                    if (isActive) dispatch()
                }
            }
    }

    private fun enqueue(
        exchange: Exchange,
        session: Session?,
    ) {
        val request = exchange.request.newBuilder()
        if (session != null) {
            request.header("Cookie", session.cookieHeader)
            if (exchange.request.header("X-Requested-With") != null) request.header("X-XSRF-TOKEN", session.xsrfToken)
        }
        val start = TimeSource.Monotonic.markNow()
        val call = client.newCall(request.build())
        exchange.call = call
        call.enqueue(
            object : Callback {
                override fun onFailure(
                    call: Call,
                    e: IOException,
                ) {
                    val elapsed = start.elapsedNow().inWholeMilliseconds
                    finish(exchange, ApiResult.Failure(null, elapsed, "网络请求失败", FailureStage.Network))
                }

                override fun onResponse(
                    call: Call,
                    response: Response,
                ) {
                    val elapsed = start.elapsedNow().inWholeMilliseconds
                    response.use {
                        val url = exchange.request.url
                        val cookies =
                            Cookie.parseAll(url, it.headers).filter { cookie ->
                                exchange.request.header("X-Requested-With") != null &&
                                    cookie.name in rotatingCookieNames &&
                                    (url.host == base.host || cookie.matches(base))
                            }
                        val updated = session?.withRefreshedCookies(cookies)
                        var result: ApiResult =
                            ApiResult.Failure(it.code, elapsed, "响应解析失败", FailureStage.Response)
                        var decodedOk = false
                        try {
                            result = exchange.decode(it, elapsed, listOfNotNull(session, updated))
                            decodedOk = true
                        } catch (_: IOException) {
                            result = ApiResult.Failure(it.code, elapsed, "响应读取失败", FailureStage.Response)
                        } finally {
                            finish(exchange, result, if (decodedOk) cookies else emptyList())
                        }
                    }
                }
            },
        )
    }

    private fun finish(
        exchange: Exchange,
        result: ApiResult,
        cookies: List<Cookie> = emptyList(),
    ) {
        val waiters: List<Waiter>
        val blocked: List<Waiter>
        val refusal: ApiResult.SessionChallenge?
        synchronized(lock) {
            if (!running.remove(exchange)) return
            waiters = exchange.waiters.toList()
            // A decoded challenge remains authoritative even if the last waiter just cancelled.
            if (result is ApiResult.SessionChallenge) {
                challenge.value = result
            } else if (waiters.isNotEmpty()) {
                rotate(exchange.sequence, cookies)
            }
            refusal = refusal()
            blocked = if (refusal != null) stopAll() else emptyList()
            dispatch()
        }
        waiters.forEach { it.resume(result) }
        if (refusal != null) blocked.forEach { it.resume(refusal) }
    }

    // Merge only deltas. A late response may still refresh a different cookie.
    private fun rotate(
        version: Long,
        cookies: List<Cookie>,
    ) {
        val fresh = cookies.filter { version >= (cookieVersions[it.name] ?: 0L) }
        fresh.forEach { cookieVersions[it.name] = version }
        active = active?.withRefreshedCookies(fresh)
    }

    private fun stopAll(): List<Waiter> {
        val blocked = (running + pending).flatMap { it.waiters }
        running.forEach { it.call?.cancel() }
        running.clear()
        pending.clear()
        return blocked
    }

    private companion object {
        const val MAX_RUNNING = 2
    }
}
