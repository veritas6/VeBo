package com.weiboreopen.core

import com.weiboreopen.core.engine.DlnaCastEngine
import com.weiboreopen.core.engine.FeedReadAnchor
import com.weiboreopen.core.engine.FeedSortOrder
import com.weiboreopen.core.engine.TimelineEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection.HTTP_FORBIDDEN
import java.net.HttpURLConnection.HTTP_GONE
import java.net.HttpURLConnection.HTTP_REQ_TOO_LONG
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class WeiboRepositoryTest {
    @Test
    fun `reopen reads cache and preserves inverse anchor while filling a gap`() =
        runBlocking {
            openFixtures().use { server ->
                val cache = InMemoryTimelineCache()
                val repo = timeline(server.origin, cache)
                val feed = "friends"
                assertTrue(repo.refresh(feed) is WeiboResult.Success)
                assertTrue(repo.loadMore(feed) is WeiboResult.Success)
                assertTrue(repo.loadMore(feed) is WeiboResult.Success)
                repo.setFeedPreferences(feed, FeedPreferences(FeedSortOrder.OldestFirst))
                repo.saveReadAnchor(FeedReadAnchor(feed, "1005", 19, 123))
                val reopened = timeline(server.origin, cache)
                val cached = reopened.observeFeed(feed).first()
                assertEquals("994", cached.postIds().first())
                assertEquals(1, cached.adBlockedCount)
                assertEquals("1005", cached.postIds()[requireNotNull(cached.anchorIndex)])
                assertEquals(19, cached.anchor?.anchorOffsetPx)
                val refresh = reopened.refresh(feed) as WeiboResult.Success
                assertTrue(refresh.value.posts.any { it.id == "1010" })
                assertNull(refresh.value.continuationFailure)
                val filled = reopened.observeFeed(feed).first()
                assertTrue(filled.entries.none { it is TimelineEntry.Gap })
                assertTrue("1010" in filled.postIds())
                assertNull(filled.nextCursor)
                assertEquals("1005", filled.postIds()[requireNotNull(filled.anchorIndex)])
                assertEquals(19, filled.anchor?.anchorOffsetPx)
            }
        }

    @Test
    fun `anchor updates reuse entries while hiding and reordering rebuild them`() =
        runBlocking {
            MockWebServer().use { server ->
                val feed = "friends"
                val cache = InMemoryTimelineCache()
                val posts = listOf("10", "11", "12").map { StatusEntity(it, "fixture", null).toStatus() }
                cache.update(feed) { it.copy(timeline = it.timeline.copy(posts = posts)) }
                val repo = timeline(server.localOrigin, cache)
                val anchor = FeedReadAnchor(feed, "11", 19, 123)
                val moved = anchor.copy(anchorOffsetPx = 37)
                val oldestFirst = FeedPreferences(FeedSortOrder.OldestFirst)
                val results =
                    withTimeout(3_000) {
                        repo
                            .observeFeed(feed)
                            .onEach { value ->
                                when {
                                    value.anchor == null -> repo.saveReadAnchor(anchor)
                                    value.anchor == anchor -> repo.saveReadAnchor(moved)
                                    value.entries.size == 3 -> repo.hide("12")
                                    value.anchorIndex == 0 -> repo.setFeedPreferences(feed, oldestFirst)
                                }
                            }.take(5)
                            .toList()
                    }
                assertSame(results[0].entries, results[1].entries)
                assertSame(results[1].entries, results[2].entries)
                assertEquals(37, results[2].anchor?.anchorOffsetPx)
                assertEquals(listOf(null, 1, 1, 0, 1), results.map { it.anchorIndex })
                assertEquals(listOf("11", "10"), results[3].postIds())
                assertEquals(listOf("10", "11"), results[4].postIds())
            }
        }

    @Test
    fun `failed like exposes the pending value and rolls it back`() =
        runBlocking {
            MockWebServer().use { server ->
                val finishWrite = CountDownLatch(1)
                server.dispatcher =
                    object : Dispatcher() {
                        override fun dispatch(request: RecordedRequest): MockResponse {
                            check(finishWrite.await(3, TimeUnit.SECONDS))
                            return MockResponse().setBody("""{"ok":0,"msg":"操作失败"}""")
                        }
                    }
                val payloads = WeiboPayloads()
                val api = WeiboAjaxClient(server.localOrigin, allowLoopback = true)
                val interactions =
                    PostInteractions(api, payloads) { _, _, _ -> error("failed write must not be stored") }
                val body = WeiboJson.parseToJsonElement("""{"id":12,"liked":false,"attitudes_count":4}""")
                val post = requireNotNull(payloads.status(body))
                val pending = async { interactions.set(post, WriteAction.Like, true) }
                val optimistic = withTimeout(3_000) { interactions.optimistic.first { it.isNotEmpty() } }.applyTo(post)
                assertEquals(true, optimistic.details.liked)
                assertEquals(5, optimistic.attitudesCount)
                finishWrite.countDown()
                assertFalse(pending.await().success)
                assertEquals(post, interactions.optimistic.value.applyTo(post))
            }
        }

    @Test
    fun `refresh initializes pagination for records migrated without a cursor`() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody("""{"data":{"statuses":[{"id":10}],"max_id":"token"}}"""))
                val cache = InMemoryTimelineCache()
                val old = StatusEntity("10", "旧缓存", null).toStatus()
                cache.update("friends") { it.copy(timeline = it.timeline.copy(posts = listOf(old))) }
                val repo = timeline(server.localOrigin, cache)
                repo.refresh("friends")
                assertEquals("token", repo.observeFeed("friends").first().nextCursor)
            }
        }

    @Test
    fun `denied media responses stop recovery and a gone response refreshes once`() =
        runBlocking {
            MockWebServer().use { server ->
                val payload = """{"ok":1,"data":{"id":12,"page_info":{"media_info":{"mp4_hd_url":"/media/b.mp4"}}}}"""
                server.enqueue(MockResponse().setBody(payload))
                val api = WeiboAjaxClient(server.localOrigin, allowLoopback = true)
                val media = MediaRepository(api, WeiboPayloads(server.localOrigin), null, DlnaCastEngine())
                val recovery = VideoUrlRecovery()
                assertFalse(recovery.start(HTTP_FORBIDDEN))
                assertFalse(recovery.start(HTTP_REQ_TOO_LONG))
                assertEquals(0, server.requestCount)
                assertTrue(recovery.start(HTTP_GONE))
                val result = media.refreshVideoUrls("12") as WeiboResult.Success
                assertEquals("/ajax/statuses/show?id=12", server.takeRequest().path)
                assertEquals("${server.localOrigin}/media/b.mp4", recovery.replacement(result.value, 0, "expired"))
                assertFalse(recovery.start(HTTP_GONE))
                assertEquals(1, server.requestCount)
            }
        }

    @Test
    fun refreshLivePhotoMatchesTheCoverAfterPicturesReorder() =
        runBlocking {
            MockWebServer().use { server ->
                val origin = server.localOrigin
                val api = WeiboAjaxClient(origin, allowLoopback = true)
                val media = MediaRepository(api, WeiboPayloads(origin), null, DlnaCastEngine())
                val picture = PostMedia.Picture("$origin/a.jpg?original", "$origin/expired.mp4?Expires=1", null)
                val payload =
                    """
                    {"ok":1,"data":{"id":12,"pic_infos":{
                      "b":{"url":"/b.jpg","video":"/other.mp4"},
                      "a":{"url":"/a.jpg?new","video":"/fresh.mp4?Expires=2"}
                    }}}
                    """.trimIndent()
                server.enqueue(MockResponse().setBody(payload))

                val result = media.refreshLivePhotoUrl("12", picture) as WeiboResult.Success

                assertEquals("$origin/fresh.mp4?Expires=2", result.value)
                assertEquals("/ajax/statuses/show?id=12", server.takeRequest().path)
                assertEquals(1, server.requestCount)
            }
        }

    @Test
    fun `blocked caller dispatcher does not deadlock concurrent refresh mutex release`() {
        MockWebServer().use { server ->
            val firstStarted = CountDownLatch(1)
            val releaseFirst = CountDownLatch(1)
            val count = AtomicInteger(0)
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        if (count.incrementAndGet() == 1) {
                            firstStarted.countDown()
                            check(releaseFirst.await(3, TimeUnit.SECONDS))
                        }
                        return MockResponse().setResponseCode(503)
                    }
                }
            val repo = timeline(server.localOrigin, InMemoryTimelineCache())
            val executor = Executors.newSingleThreadExecutor()
            val singleThread = executor.asCoroutineDispatcher()
            try {
                val first = CoroutineScope(singleThread).launch { repo.refresh("friends") }
                assertTrue(firstStarted.await(3, TimeUnit.SECONDS))
                val second =
                    executor.submit<WeiboResult<FeedPage>> {
                        runBlocking { withTimeout(3_000) { repo.refresh("friends") } }
                    }
                releaseFirst.countDown()
                assertTrue(second.get(5, TimeUnit.SECONDS) is WeiboResult.Failure)
                runBlocking { withTimeout(3_000) { first.join() } }
            } finally {
                singleThread.close()
                executor.shutdownNow()
            }
        }
    }
}

internal fun openFixtures(): LoopbackFixtureServer {
    val root = File("../fixtures/sanitized")
    return LoopbackFixtureServer { path -> root.resolve(path).readBytes() }
}

internal val MockWebServer.localOrigin: String get() = "http://127.0.0.1:$port"

class TimelineBatchTest {
    @Test
    fun exhaustedCap() = verifyCap(null)

    @Test
    fun duplicateCap() = verifyCap("12")

    @Test
    fun canonicalDuplicateCap() = verifyCap("0012")

    @Test
    fun freshCap() = verifyCap("13")

    private fun verifyCap(next: String?) =
        runBlocking {
            val sample = requireNotNull(WeiboPayloads().status(Json.parseToJsonElement("""{"id":1}""")))
            for (size in listOf(499, 500, 501)) {
                for (boundary in listOf("1", "100")) {
                    val rows = List(size) { sample.copy(id = (100 + it).toString()) }
                    val result =
                        TimelineBatchPolicy(maxPages = 1, paceMs = 0).collect(
                            emptyList(),
                            boundary,
                            "12",
                            WeiboResult.Success(FeedPage(rows, next)),
                        ) { error("unexpected fetch $it") } as WeiboResult.Success
                    val expected = if (size > 500) "12" else next?.takeIf { it == "13" }
                    assertEquals("$size boundary=$boundary", expected, result.value.nextCursor)
                    assertEquals(minOf(size, 500), result.value.posts.size)
                    val limited = size == 499 && boundary == "1" && next == "13"
                    assertEquals(if (limited) unrecognizedResponse() else null, result.value.continuationFailure)
                }
            }
        }

    @Test
    fun splitInitialPageUsesLastAcceptedIdEvenWithoutContinuation() =
        runBlocking {
            val sample = requireNotNull(WeiboPayloads().status(Json.parseToJsonElement("""{"id":1}""")))
            val rows = List(501) { sample.copy(id = (100 + it).toString()) }
            val result =
                TimelineBatchPolicy(paceMs = 0).collect(
                    emptyList(),
                    "1",
                    null,
                    WeiboResult.Success(FeedPage(rows, null)),
                ) { error("unexpected fetch $it") } as WeiboResult.Success
            assertEquals("101", result.value.nextCursor)
            assertEquals((600 downTo 101).map(Int::toString), result.value.posts.map(Status::id))
        }

    @Test
    fun duplicateLoadMoreStops() =
        runBlocking {
            for (next in listOf("12", "0012")) {
                MockWebServer().use { server ->
                    server.enqueue(page(20..20, "12"))
                    server.enqueue(page(10..10, next))
                    server.enqueue(MockResponse().setResponseCode(503))
                    val repo = timeline(server.localOrigin, InMemoryTimelineCache())
                    repo.refresh("home")
                    assertEquals("12", repo.observeFeed("home").first().nextCursor)
                    val loaded = repo.loadMore("home") as WeiboResult.Success
                    server.takeRequest()
                    assertEquals("12", server.takeRequest().requestUrl?.queryParameter("max_id"))
                    assertNull(repo.observeFeed("home").first().nextCursor)
                    assertNull(loaded.value.nextCursor)
                    repo.loadMore("home")
                    assertEquals(2, server.requestCount)
                }
            }
        }

    @Test
    fun coldStartStopsAtOnePageThenBothOrdersCommitOnlyOnceThroughOverlap() =
        runBlocking {
            for (order in FeedSortOrder.entries) {
                MockWebServer().use { server ->
                    server.enqueue(page(10 downTo 9, "tail"))
                    server.enqueue(page(16 downTo 15, "a"))
                    server.enqueue(page(15 downTo 13, "b"))
                    server.enqueue(page(12 downTo 10, "old"))
                    val cache = InMemoryTimelineCache()
                    val repo = timeline(server.localOrigin, cache)
                    repo.setFeedPreferences("home", FeedPreferences(order))
                    repo.refresh("home")
                    assertEquals(1, server.requestCount)
                    val before = cache.writes
                    val result = repo.refresh("home") as WeiboResult.Success
                    assertEquals((16 downTo 10).map(Int::toString), result.value.posts.map(Status::id))
                    assertEquals(4, server.requestCount)
                    assertEquals(before + 1, cache.writes)
                    val feed = repo.observeFeed("home").first()
                    assertEquals("tail", feed.nextCursor)
                    assertTrue(feed.entries.none { it is TimelineEntry.Gap })
                    val ids = (9..16).map(Int::toString)
                    assertEquals(if (order == FeedSortOrder.OldestFirst) ids else ids.reversed(), feed.postIds())
                }
            }
        }

    @Test
    fun refreshAndManualTapEachStopAtFiveHundredWithoutSkippingSplitPage() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(page(1..1, "tail"))
                server.enqueue(page(1010 downTo 712, "split"))
                server.enqueue(page(712 downTo 410, "next"))
                server.enqueue(page(712 downTo 410, "next"))
                server.enqueue(page(409 downTo 11, "last"))
                server.enqueue(page(10 downTo 1, "0"))
                val cache = InMemoryTimelineCache()
                val repo = timeline(server.localOrigin, cache)
                repo.refresh("home")
                repo.refresh("home")
                val first = cache.read("home").timeline
                assertEquals(501, first.posts.size)
                val gap = first.gaps.single()
                assertEquals("511", gap.upperStatusId)
                assertEquals("split", gap.nextCursor)
                repo.fillGap("home", gap.gapId)
                val second = cache.read("home").timeline
                assertEquals(1001, second.posts.size)
                assertEquals("11", second.gaps.single().upperStatusId)
                repo.fillGap("home", gap.gapId)
                val final = cache.read("home").timeline
                assertEquals((1010 downTo 1).map(Int::toString), final.posts.map(Status::id))
                assertTrue(final.gaps.isEmpty())
                assertEquals("tail", final.nextCursor)
                assertEquals(4, cache.writes)
                assertEquals(6, server.requestCount)
                val cursors = List(6) { server.takeRequest().requestUrl?.queryParameter("max_id") }
                assertEquals(listOf(null, null, "split", "split", "next", "last"), cursors)
            }
        }

    @Test
    fun partialRefreshAndManualFailureKeepSuccessfulPostsAndRetryTheFailedCursor() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(page(1..1, "tail"))
                server.enqueue(page(7 downTo 6, "a"))
                server.enqueue(MockResponse().setResponseCode(503))
                server.enqueue(page(5 downTo 4, "b"))
                server.enqueue(MockResponse().setResponseCode(503))
                server.enqueue(page(3 downTo 1, "0"))
                val cache = InMemoryTimelineCache()
                val repo = timeline(server.localOrigin, cache)
                repo.refresh("home")
                val partial = repo.refresh("home") as WeiboResult.Success
                assertEquals(503, requireNotNull(partial.value.continuationFailure).result.status)
                val gap = cache.gaps().single()
                assertEquals("a", gap.nextCursor)
                val manual = repo.fillGap("home", gap.gapId) as WeiboResult.Success
                assertEquals(503, requireNotNull(manual.value.continuationFailure).result.status)
                val saved = cache.read("home").timeline
                assertEquals(listOf("7", "6", "5", "4", "1"), saved.posts.map(Status::id))
                assertEquals("b", saved.gaps.single().nextCursor)
                repo.fillGap("home", gap.gapId)
                assertTrue(cache.gaps().isEmpty())
                assertEquals(4, cache.writes)
                val cursors = List(6) { server.takeRequest().requestUrl?.queryParameter("max_id") }
                assertEquals(listOf(null, null, "a", "a", "b", "b"), cursors)
            }
        }

    @Test
    fun applyingPrefetchUsesSelectedGroupAndStopsImmediatelyOnSessionChallenge() =
        runBlocking {
            for (code in listOf(401, 403, 414)) {
                MockWebServer().use { server ->
                    server.enqueue(page(1..1, "tail"))
                    server.enqueue(page(9 downTo 8, "a"))
                    server.enqueue(MockResponse().setResponseCode(code))
                    val cache = InMemoryTimelineCache()
                    val repo = timeline(server.localOrigin, cache)
                    val group = FeedGroup("demo", "测试组")
                    repo.refresh("group:demo", group)
                    val prefetch = repo.peekLatestPage(group) as WeiboResult.Success
                    assertEquals(1, cache.writes)
                    val result = repo.applyRefreshPage("group:demo", prefetch.value, group) as WeiboResult.Success
                    assertTrue(result.value.continuationFailure?.result is ApiResult.SessionChallenge)
                    assertEquals(3, server.requestCount)
                    repeat(3) { assertEquals("demo", server.takeRequest().requestUrl?.queryParameter("list_id")) }
                    assertEquals("a", cache.gaps("group:demo").single().nextCursor)
                    assertEquals(2, cache.writes)
                }
            }
        }

    @Test
    fun pageLimitStopsEmptyPagesAndManualFailureDoesNotEraseTheGap() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(page(1..1, "tail"))
                server.enqueue(page(4..4, "a"))
                server.enqueue(page(IntRange.EMPTY, "b"))
                server.enqueue(page(IntRange.EMPTY, "c"))
                server.enqueue(MockResponse().setResponseCode(503))
                val cache = InMemoryTimelineCache()
                val repo = timeline(server.localOrigin, cache, TimelineBatchPolicy(maxPages = 2, paceMs = 0))
                repo.refresh("home")
                val result = repo.refresh("home") as WeiboResult.Success
                assertTrue(result.value.continuationFailure != null)
                assertEquals(3, server.requestCount)
                val gap = cache.gaps().single()
                assertEquals("b", gap.nextCursor)
                assertTrue(repo.fillGap("home", gap.gapId) is WeiboResult.Failure)
                assertEquals(gap, cache.gaps().single())
                assertEquals(5, server.requestCount)
                assertEquals(2, cache.writes)
            }
        }

    @Test
    fun stalledAndExhaustedCursorsStopWithoutAnUnusableGap() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setResponseCode(503))
                server.enqueue(page(1..1, "tail"))
                server.enqueue(page(4..4, "a"))
                server.enqueue(page(4..4, "b"))
                server.enqueue(page(4..4, "a"))
                server.enqueue(page(9..9, "0"))
                val cache = InMemoryTimelineCache()
                val repo = timeline(server.localOrigin, cache)
                assertTrue(repo.refresh("home") is WeiboResult.Failure)
                assertEquals(0, cache.writes)
                repeat(3) { repo.refresh("home") }
                assertEquals(6, server.requestCount)
                assertTrue(cache.gaps().isEmpty())
                assertEquals(3, cache.writes)
            }
        }

    private fun page(
        ids: IntProgression,
        cursor: String,
    ): MockResponse {
        val rows = ids.joinToString(",") { """{"id":$it,"text":"样本$it"}""" }
        return MockResponse().setBody("""{"ok":1,"data":{"statuses":[$rows],"max_id":"$cursor"}}""")
    }
}

private fun timeline(
    origin: String,
    cache: TimelineCache,
    policy: TimelineBatchPolicy = TimelineBatchPolicy(paceMs = 0),
): TimelineRepository {
    val api = WeiboAjaxClient(origin, allowLoopback = true)
    val payloads = WeiboPayloads(origin)
    val interactions = PostInteractions(api, payloads) { _, _, _ -> }
    return TimelineRepository(
        api,
        payloads,
        cache,
        MutableStateFlow(emptyList()),
        interactions,
        batchPolicy = policy,
    )
}

private fun RepositoryFeed.postIds(): List<String> = entries.filterIsInstance<TimelineEntry.Post>().map { it.status.id }
