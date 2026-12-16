package com.weiboreopen.core

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection.HTTP_FORBIDDEN
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class DetailPostsTest {
    private val payloads = WeiboPayloads()
    private val preview =
        requireNotNull(
            payloads.status(
                WeiboJson.parseToJsonElement(
                    """{"id":"71","mblogid":"ShortId","user":{"id":"9"},"isLongText":true,
                    "text_raw":"开头","edit_count":1}""",
                ),
            ),
        )

    @Test
    fun cacheHitDeliversBodyBeforeShowAndKeepsItWithFreshCounts() =
        withPosts { server, posts, cache ->
            cache.current = payloads.expandLongText(preview, WeiboJson.parseToJsonElement(FULL))
            assertEquals("完整正文", posts.cachedExpandedPost(preview)?.text)
            assertNull(posts.cachedExpandedPost(preview.copy(editCount = 2)))
            assertNull(posts.cachedExpandedPost(preview.copy(author = preview.author.copy(id = "other"))))
            assertEquals(0, server.requestCount)
            server.enqueue(show())
            val counts = mutableListOf<Int>()
            val updates = posts.detailUpdates(preview).onEach { counts += server.requestCount }.toList()
            assertEquals(listOf(0, 1), counts)
            assertEquals(listOf("完整正文", "完整正文"), updates.map { (it as WeiboResult.Success).value.text })
            assertEquals(8, cache.current?.commentsCount)
            assertEquals("/ajax/statuses/show?id=ShortId", server.takeRequest().path)
        }

    @Test
    fun missRequestsOnlyLongTextBeforePublishingAndSkipsRepeatForSameRevision() =
        withPosts { server, posts, cache ->
            server.enqueue(MockResponse().setBody(FULL))
            server.enqueue(show())
            val counts = mutableListOf<Int>()
            val updates = posts.detailUpdates(preview).onEach { counts += server.requestCount }.toList()
            assertEquals(listOf(1, 2), counts)
            assertEquals("/ajax/statuses/longtext?id=ShortId", server.takeRequest().path)
            assertEquals("/ajax/statuses/show?id=ShortId", server.takeRequest().path)
            assertEquals("完整正文", (updates.first() as WeiboResult.Success).value.text)
            assertEquals(8, (updates.last() as WeiboResult.Success).value.commentsCount)
            assertEquals("开头", cache.excerpt?.text)
            assertTrue(posts.expandedPost(preview) is WeiboResult.Success)
            assertEquals(2, server.requestCount)
        }

    @Test
    fun showWithNewEditReplacesCachedBodyAndDoesNotReuseOldExcerpt() =
        withPosts { server, posts, cache ->
            cache.current = payloads.expandLongText(preview, WeiboJson.parseToJsonElement(FULL))
            server.enqueue(show(edit = 2))
            server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"longTextContent":"新版全文"}}"""))
            val updates = posts.detailUpdates(preview).toList()
            assertEquals("新版全文", (updates.last() as WeiboResult.Success).value.text)
            assertEquals(2, cache.current?.editCount)
            assertEquals(2, cache.excerpt?.editCount)
            assertNull(posts.cachedExpandedPost(preview))
            assertTrue(posts.expandedPost(preview) is WeiboResult.Failure)
            assertEquals(2, server.requestCount)
        }

    @Test
    fun offlineReopenUsesSameRevisionAndChallengeStillPropagates() =
        withPosts { server, posts, cache ->
            val full = payloads.expandLongText(preview, WeiboJson.parseToJsonElement(FULL))
            cache.current = full
            server.enqueue(MockResponse().setResponseCode(HTTP_FORBIDDEN))
            val denial = posts.detail(preview.mblogId, preview.id) as WeiboResult.Failure
            assertTrue(denial.result is ApiResult.SessionChallenge)
            assertEquals(1, server.requestCount)
            val offline = WeiboAjaxClient(server.localOrigin, allowLoopback = true)
            server.shutdown()
            val reopened = DetailPosts(offline, payloads, cache) {}
            assertEquals(WeiboResult.Success(full), reopened.detail(preview.mblogId, preview.id))
            assertEquals(WeiboResult.Success(full), reopened.expandedPost(preview))
            assertTrue(reopened.detail("Other", preview.id) is WeiboResult.Failure)
        }

    @Test
    fun invalidBodyOrMismatchedMetadataNeverBecomesCachedFullText() =
        withPosts { server, posts, cache ->
            listOf(
                """{"text_raw":"开头","truncated":true}""",
                """{"longTextContent":" "}""",
                """{"longTextContent":"其他内容","idstr":"99"}""",
                """{"longTextContent":"其他内容","mblogid":"Other"}""",
                """{"longTextContent":"其他内容","edit_count":2}""",
            ).forEach { data ->
                server.enqueue(MockResponse().setBody("""{"ok":1,"data":$data}"""))
                assertTrue(posts.expandedPost(preview) is WeiboResult.Failure)
                assertNull(cache.current)
            }
        }

    @Test
    fun challengeStopsBeforeShowAndIsNotHiddenByOfflineFallback() =
        withPosts { server, posts, _ ->
            server.enqueue(MockResponse().setResponseCode(HTTP_FORBIDDEN))
            val failure = posts.detailUpdates(preview).toList().single() as WeiboResult.Failure
            assertTrue(failure.result is ApiResult.SessionChallenge)
            assertEquals(1, server.requestCount)
        }

    @Test
    fun overlappingRequestsShareOneFetchAndRejectLateBodyAfterNewerEdit() =
        withPosts { server, posts, cache ->
            val release = CountDownLatch(1)
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        check(release.await(5, TimeUnit.SECONDS))
                        return MockResponse().setBody(FULL)
                    }
                }
            kotlinx.coroutines.coroutineScope {
                val first = async(start = CoroutineStart.UNDISPATCHED) { posts.expandedPost(preview) }
                checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                val second = async(start = CoroutineStart.UNDISPATCHED) { posts.expandedPost(preview) }
                cache.current = preview.copy(editCount = 2)
                release.countDown()
                assertTrue(first.await() is WeiboResult.Failure)
                assertTrue(second.await() is WeiboResult.Failure)
                assertEquals(2, cache.current?.editCount)
                assertEquals(1, server.requestCount)
            }
        }

    private fun show(edit: Int = 1) =
        MockResponse().setBody(
            """{"ok":1,"id":"71","mblogid":"ShortId","user":{"id":"9"},"isLongText":true,
            "text":"摘要","edit_count":$edit,"comments_count":8}""",
        )

    private fun withPosts(block: suspend (MockWebServer, DetailPosts, MemoryCache) -> Unit) =
        runBlocking {
            MockWebServer().use { server ->
                val api = WeiboAjaxClient(server.localOrigin, allowLoopback = true)
                val cache = MemoryCache()
                block(server, DetailPosts(api, payloads, cache) {}, cache)
            }
        }

    private class MemoryCache : DetailCache {
        var current: Status? = null
        var excerpt: Status? = null

        override suspend fun read(id: String) = current?.takeIf { it.id == id }

        override suspend fun update(
            preview: Status,
            transform: (Status?) -> Status?,
        ): Status? {
            val next = transform(current) ?: return null
            if (next != current) {
                val rows = next.detailRows(current, preview)
                current = rows.first().toStatus()
                rows.getOrNull(1)?.let { excerpt = it.toStatus() }
            }
            return next
        }
    }

    private companion object {
        const val FULL = """{"ok":1,"data":{"longTextContent":"完整正文"}}"""
    }
}
