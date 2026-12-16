package com.weiboreopen.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

class AjaxTransportTest {
    private val tokenName = "XSRF-TOKEN"
    private val sessionName = "WBPSESS"
    private val session = Session("fixture=local; $tokenName=original", "original", DESKTOP_USER_AGENT, 1, true)

    @Test
    fun `interactive reads and writes can pass a slow background request and its queue`() =
        withServer { server, release ->
            val api = server.online()
            val first = start { api.friends() }
            server.next()
            val queued = start { api.groups() }
            assertTrue(withTimeout(2000) { api.longText("1") } is ApiResult.Success)
            assertEquals("/ajax/statuses/longtext", server.next().requestUrl?.encodedPath)
            assertTrue(withTimeout(2000) { api.show("1") } is ApiResult.Success)
            assertTrue(withTimeout(2000) { api.comments("1", "2") } is ApiResult.Success)
            assertTrue(withTimeout(2000) { api.write("1", WriteAction.Like, true) } is ApiResult.Success)
            release.countDown()
            assertTrue(first.await() is ApiResult.Success)
            assertTrue(queued.await() is ApiResult.Success)
            assertEquals(6, server.requestCount)
        }

    @Test
    fun `identical reads share the wire until completion even if the first waiter leaves`() =
        withServer { server, release ->
            val api = server.online()
            val first = start { api.show("1") }
            server.next()
            val second = start { api.refreshVideoUrls("1") }
            val third = start { api.show("1") }
            first.cancelAndJoin()
            release.countDown()
            assertTrue(second.await() is ApiResult.Success)
            assertEquals(second.await(), third.await())
            assertEquals(1, server.requestCount)
            assertTrue(api.show("1") is ApiResult.Success)
            assertEquals(2, server.requestCount)
        }

    @Test
    fun `older reply cannot roll back a newer token or lose a distinct session cookie`() =
        withServer(
            response = { index ->
                when (index) {
                    1 ->
                        success()
                            .addHeader("Set-Cookie", "$tokenName=older; Path=/")
                            .addHeader("Set-Cookie", "$sessionName=rotated; Path=/")
                    2 -> success().addHeader("Set-Cookie", "$tokenName=newer; Path=/")
                    else -> success()
                }
            },
        ) { server, release ->
            val api = server.online()
            val older = start { api.show("1") }
            server.next()
            assertTrue(withTimeout(2000) { api.show("2") } is ApiResult.Success)
            server.next()
            release.countDown()
            assertTrue(older.await() is ApiResult.Success)
            assertTrue(api.groups() is ApiResult.Success)
            val request = server.next()
            assertTrue(request.getHeader("X-XSRF-TOKEN") == "newer")
            assertTrue(request.getHeader("Cookie").orEmpty().contains("$sessionName=rotated"))
        }

    @Test
    fun `challenge stops queued writes and further reads while a slow response is outstanding`() {
        for (status in listOf(401, 403, 414, 200)) {
            val releaseSecond = CountDownLatch(1)
            withServer(
                response = { index ->
                    if (index == 2) check(releaseSecond.await(10, TimeUnit.SECONDS))
                    if (index == 1) MockResponse().setResponseCode(status).setBody("""{"ok":-100}""") else success()
                },
            ) { server, release ->
                val api = server.online()
                val refused = start { api.comments("1", "2") }
                server.next()
                val slow = start { api.friends() }
                server.next()
                val write = start { api.write("1", WriteAction.Like, true) }
                val challenge =
                    try {
                        assertNull(server.takeRequest(100, TimeUnit.MILLISECONDS))
                        release.countDown()
                        withTimeout(2000) { refused.await() }.also {
                            assertEquals(it, withTimeout(2000) { write.await() })
                            assertEquals(it, withTimeout(2000) { slow.await() })
                        }
                    } finally {
                        releaseSecond.countDown()
                    }
                assertTrue(challenge is ApiResult.SessionChallenge)
                assertEquals(status, challenge.status)
                assertEquals(challenge, api.sessionChallenge.value)
                assertEquals(challenge, api.show("3"))
                assertEquals(2, server.requestCount)
            }
        }
    }

    @Test
    fun `an interactive burst spends the next interval and identical writes are never merged`() =
        withServer { server, release ->
            val interval = 1200L
            val api = server.online(interval)
            val startTime = TimeSource.Monotonic.markNow()
            val first = start { api.write("1", WriteAction.Like, true) }
            assertEquals("POST", server.next().method)
            val second = start { api.write("1", WriteAction.Like, true) }
            assertEquals("POST", server.takeRequest(900, TimeUnit.MILLISECONDS)?.method)
            assertTrue(second.await() is ApiResult.Success)
            val third = start { api.longText("1") }
            assertEquals("/ajax/statuses/longtext", server.next().requestUrl?.encodedPath)
            assertTrue(startTime.elapsedNow() >= interval.milliseconds)
            release.countDown()
            assertTrue(first.await() is ApiResult.Success)
            assertTrue(third.await() is ApiResult.Success)
            assertEquals(3, server.requestCount)
        }

    @Test
    fun `background starts are spaced and cancelled waiters leave no scheduled traffic`() =
        withServer { server, release ->
            val interval = 1200L
            val api = server.online(interval)
            release.countDown()
            val startTime = TimeSource.Monotonic.markNow()
            assertTrue(api.groups() is ApiResult.Success)
            server.next()
            val cancelled = start { api.hotSearch() }
            cancelled.cancelAndJoin()
            val next = start { api.emoji() }
            assertEquals("/ajax/statuses/config", server.next().requestUrl?.encodedPath)
            assertTrue(startTime.elapsedNow() >= interval.milliseconds)
            assertTrue(next.await() is ApiResult.Success)
            assertEquals(2, server.requestCount)
        }

    @Test
    fun `a retired account cannot share a read or latch a challenge on the new client`() =
        withServer(response = { if (it == 1) MockResponse().setResponseCode(403) else success() }) { server, release ->
            val old = server.online()
            val previous = start { old.show("1") }
            server.next()
            val replacement = Session("fixture=replacement", "replacement", DESKTOP_USER_AGENT, 2, true)
            val current = WeiboAjaxClient.forOnlineLoopbackTest(server.localOrigin, replacement)
            assertTrue(withTimeout(2000) { current.show("1") } is ApiResult.Success)
            assertTrue(server.next().getHeader("Cookie") == replacement.cookieHeader)
            release.countDown()
            assertTrue(previous.await() is ApiResult.SessionChallenge)
            assertNull(current.sessionChallenge.value)
            assertTrue(current.show("1") is ApiResult.Success)
            assertEquals(3, server.requestCount)
        }

    @Test
    fun `cancelling the last waiter removes the call and lets the same request start again`() =
        withServer { server, release ->
            val api = server.online()
            val first = start { api.friends() }
            server.next()
            first.cancelAndJoin()
            assertTrue(withTimeout(2000) { api.friends() } is ApiResult.Success)
            release.countDown()
            assertEquals(2, server.requestCount)
        }

    @Test
    fun `queued request takes credentials at admission and token expiry blocks pending reads`() =
        withServer(
            response = { index ->
                val token = if (index == 1) "fresh" else "expired; Max-Age=0"
                success().addHeader("Set-Cookie", "$tokenName=$token; Path=/")
            },
        ) { server, release ->
            val api = server.online()
            val first = start { api.friends() }
            server.next()
            val second = start { api.groups() }
            val blocked = start { api.emoji() }
            release.countDown()
            assertTrue(first.await() is ApiResult.Success)
            assertTrue(second.await() is ApiResult.Success)
            assertTrue(server.next().getHeader("X-XSRF-TOKEN") == "fresh")
            assertTrue(blocked.await() is ApiResult.SessionChallenge)
            assertEquals(blocked.await(), api.sessionChallenge.value)
            assertEquals(2, server.requestCount)
        }

    private fun MockWebServer.online(interval: Long = 0) =
        WeiboAjaxClient.forOnlineLoopbackTest(localOrigin, session, minIntervalMs = interval)

    private fun CoroutineScope.start(request: suspend () -> ApiResult) =
        async(start = CoroutineStart.UNDISPATCHED) { request() }

    private fun MockWebServer.next(): RecordedRequest = requireNotNull(takeRequest(3, TimeUnit.SECONDS))

    private fun success() = MockResponse().setBody("""{"ok":1}""")

    private fun withServer(
        response: (Int) -> MockResponse = { success() },
        block: suspend CoroutineScope.(MockWebServer, CountDownLatch) -> Unit,
    ) = runBlocking {
        MockWebServer().use { server ->
            val release = CountDownLatch(1)
            val count = AtomicInteger()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val index = count.incrementAndGet()
                        if (index == 1) check(release.await(10, TimeUnit.SECONDS))
                        return response(index)
                    }
                }
            try {
                block(server, release)
            } finally {
                release.countDown()
            }
        }
    }
}
