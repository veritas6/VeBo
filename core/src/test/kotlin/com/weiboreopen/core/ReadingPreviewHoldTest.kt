package com.weiboreopen.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

class ReadingPreviewHoldTest {
    @Test
    fun explicitReadingSampleHoldsOnlyExactPreviewUntilReleased() =
        runBlocking {
            val started = CompletableDeferred<Unit>()
            val sent = CompletableDeferred<Unit>()
            val events = ConcurrentLinkedQueue<String>()
            val root = File("../fixtures/sanitized")
            val cover = root.resolve("media/cover.jpg").readBytes()
            LoopbackFixtureServer(onDiagnostic = {
                events.add(it)
                if (it == "reading_neighbor_hold=started") started.complete(Unit)
                if (it.startsWith("reading_neighbor_response=sent")) sent.complete(Unit)
            }) { path -> root.resolve(path).readBytes() }.use { server ->
                val client = OkHttpClient()
                val target = "${server.origin}/media/cover.jpg?reading=8103"
                val api = WeiboAjaxClient(server.origin, allowLoopback = true)
                val payloads = WeiboPayloads(server.origin)
                val release =
                    Request
                        .Builder()
                        .url("${server.origin}/fixture/reading-neighbor/release")
                        .post(ByteArray(0).toRequestBody())
                        .build()
                server.failOnce("reading-neighbor-held")
                assertArrayEquals(cover, get(client, target))
                assertFalse(started.isCompleted)
                assertEquals(404, client.newCall(release).execute().use { it.code })
                server.configureReadingBc(true)
                assertEquals(404, client.newCall(release).execute().use { it.code })
                val initial = payloads.feed(api.friends().payload())
                assertEquals((8110 downTo 8100).map(Int::toString), initial.posts.map { it.id })
                val pending = async(Dispatchers.IO) { get(client, target) }
                withTimeout(5_000) { started.await() }
                assertFalse(pending.isCompleted)
                assertArrayEquals(cover, get(client, "${server.origin}/media/cover.jpg?reading=8104"))
                assertArrayEquals(cover, get(client, "$target&other=1"))
                assertArrayEquals(cover, get(client, "${server.origin}/media/cover.jpg"))
                assertFalse(pending.isCompleted)
                assertEquals(initial, payloads.feed(api.friends().payload()))
                assertEquals(200, client.newCall(release).execute().use { it.code })
                assertArrayEquals(cover, pending.await())
                withTimeout(5_000) { sent.await() }
                assertArrayEquals(cover, get(client, target))
                assertEquals(404, client.newCall(release).execute().use { it.code })
                assertEquals(1, events.count { it == "reading_neighbor_hold=started" })
                assertEquals(1, events.count { it == "reading_neighbor_hold=released" })
                assertTrue(events.any { it == "reading_neighbor_response=sent bytes=${cover.size}" })
            }
        }

    @Test
    fun scopedPreviewUsesSameAssetAndOnlyItsOwnRelease() =
        runBlocking {
            val oldStarted = CompletableDeferred<Unit>()
            val bothWaiting = CompletableDeferred<Unit>()
            val waiting = AtomicInteger()
            val root = File("../fixtures/sanitized")
            val cover = root.resolve("media/cover.jpg").readBytes()
            LoopbackFixtureServer(onDiagnostic = {
                if (it == "reading_neighbor_hold=waiting trial=$OLD_TRIAL") oldStarted.complete(Unit)
                if (it == "reading_neighbor_hold=waiting trial=$CURRENT_TRIAL" && waiting.incrementAndGet() == 2) {
                    bothWaiting.complete(Unit)
                }
            }) { path -> root.resolve(path).readBytes() }.use { server ->
                val client = OkHttpClient()
                val api = WeiboAjaxClient(server.origin, allowLoopback = true)
                val payloads = WeiboPayloads(server.origin)
                val original = "${server.origin}/media/cover.jpg?reading=8103"
                val current = "$original&trial=$CURRENT_TRIAL"
                server.configureReadingBc(true)
                val baseline = payloads.feed(api.friends().payload())
                server.failOnce("reading-neighbor-held", OLD_TRIAL)
                val old = async(Dispatchers.IO) { get(client, "$original&trial=$OLD_TRIAL") }
                withTimeout(5_000) { oldStarted.await() }
                assertEquals(200, release(client, server.origin, "trial=$OLD_TRIAL"))
                assertArrayEquals(cover, old.await())
                server.failOnce("reading-neighbor-held", CURRENT_TRIAL)
                val scoped = payloads.feed(api.friends().payload())
                assertEquals(current, neighborUrl(scoped))
                assertEquals(scoped, payloads.feed(api.friends().payload()))
                assertOnlyNeighborUrlChanges(baseline, scoped, current)
                assertArrayEquals(cover, get(client, original))
                assertArrayEquals(cover, get(client, "$original&trial=$OLD_TRIAL"))
                assertArrayEquals(cover, get(client, "$current&other=1"))
                assertEquals(0, waiting.get())
                assertEquals(404, release(client, server.origin, "trial=$CURRENT_TRIAL"))
                val first = async(Dispatchers.IO) { get(client, current) }
                assertEquals(404, release(client, server.origin, "trial=$CURRENT_TRIAL&other=1"))
                val second = async(Dispatchers.IO) { get(client, current) }
                withTimeout(5_000) { bothWaiting.await() }
                assertEquals(404, release(client, server.origin, "trial=$OLD_TRIAL"))
                assertEquals(404, release(client, server.origin, ""))
                assertFalse(first.isCompleted)
                assertFalse(second.isCompleted)
                assertEquals(200, release(client, server.origin, "trial=$CURRENT_TRIAL"))
                assertArrayEquals(cover, first.await())
                assertArrayEquals(cover, second.await())
                assertEquals(404, release(client, server.origin, "trial=$CURRENT_TRIAL"))
                assertArrayEquals(cover, get(client, current))
            }
        }

    @Test
    fun invalidScopeDoesNotArmLegacyGateAndOrdinarySampleIsUnchanged() =
        runBlocking {
            val root = File("../fixtures/sanitized")
            val cover = root.resolve("media/cover.jpg").readBytes()
            val events = ConcurrentLinkedQueue<String>()
            LoopbackFixtureServer(onDiagnostic = { events.add(it) }) { path ->
                root.resolve(path).readBytes()
            }.use { server ->
                val client = OkHttpClient()
                val api = WeiboAjaxClient(server.origin, allowLoopback = true)
                val payloads = WeiboPayloads(server.origin)
                server.configureReadingBc(true)
                val baseline = payloads.feed(api.friends().payload())
                server.failOnce("reading-neighbor-held", "invalid")
                assertEquals(baseline, payloads.feed(api.friends().payload()))
                assertArrayEquals(cover, get(client, neighborUrl(baseline)))
                assertEquals(404, release(client, server.origin, ""))
                assertTrue(events.none { it == "reading_neighbor_hold=started" })
                server.failOnce(null, CURRENT_TRIAL)
                assertEquals(baseline, payloads.feed(api.friends().payload()))
            }
        }

    private fun release(
        client: OkHttpClient,
        origin: String,
        query: String,
    ): Int =
        client
            .newCall(
                Request
                    .Builder()
                    .url("$origin/fixture/reading-neighbor/release?$query")
                    .post(ByteArray(0).toRequestBody())
                    .build(),
            ).execute()
            .use { it.code }

    private fun neighborUrl(feed: FeedPage): String {
        val post = feed.posts.single { it.id == "8103" }
        return (post.media.single() as PostMedia.Picture).url
    }

    private fun assertOnlyNeighborUrlChanges(
        baseline: FeedPage,
        scoped: FeedPage,
        url: String,
    ) {
        val expected =
            baseline.posts.map { post ->
                if (post.id == "8103") {
                    val picture = post.media.single() as PostMedia.Picture
                    post.copy(media = listOf(picture.copy(url = url)))
                } else {
                    post
                }
            }
        assertEquals(baseline.copy(posts = expected), scoped)
    }

    private companion object {
        const val CURRENT_TRIAL = "11111111111111111111111111111111"
        const val OLD_TRIAL = "22222222222222222222222222222222"
    }

    private fun get(
        client: OkHttpClient,
        url: String,
    ): ByteArray =
        client.newCall(Request.Builder().url(url).build()).execute().use {
            assertEquals(200, it.code)
            requireNotNull(it.body).bytes()
        }
}
