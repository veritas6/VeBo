package com.weiboreopen.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ReadingResponseHoldTest {
    @Test
    fun holdsOnlyOneSuccessfulOlderPageOfExplicitTimeOrderSample() =
        runBlocking {
            val started = CompletableDeferred<Unit>()
            val root = File("../fixtures/sanitized")
            LoopbackFixtureServer(onDiagnostic = {
                if (it == "reading_older_hold=started") started.complete(Unit)
            }) { path -> root.resolve(path).readBytes() }.use { server ->
                val api = WeiboAjaxClient(server.origin, allowLoopback = true)
                val payloads = WeiboPayloads(server.origin)
                val client = OkHttpClient()
                val release =
                    Request
                        .Builder()
                        .url("${server.origin}/fixture/reading/release")
                        .post(ByteArray(0).toRequestBody())
                        .build()
                server.failOnce("reading-older-held")
                assertTrue(payloads.feed(api.friends().payload()).posts.any { it.id == "1005" })
                assertFalse(started.isCompleted)
                assertEquals(404, client.newCall(release).execute().use { it.code })
                server.configureReadingBc(false, timeOrder = true)
                val initial = payloads.feed(api.friends().payload())
                assertEquals("8701", initial.nextCursor)
                assertFalse(started.isCompleted)
                val pending = async { api.friends(maxId = initial.nextCursor) }
                withTimeout(5_000) { started.await() }
                assertFalse(pending.isCompleted)
                assertEquals(200, client.newCall(release).execute().use { it.code })
                val older = payloads.feed(pending.await().payload())
                assertEquals(listOf("8699", "8698"), older.posts.map { it.id })
                assertEquals(null, older.nextCursor)
                assertEquals(404, client.newCall(release).execute().use { it.code })
                assertEquals(older, payloads.feed(api.friends(maxId = initial.nextCursor).payload()))
            }
        }
}
