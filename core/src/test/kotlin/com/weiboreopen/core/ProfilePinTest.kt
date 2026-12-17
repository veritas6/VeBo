package com.weiboreopen.core

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test

class ProfilePinTest {
    @Test
    fun `wrapped pins survive sanitization without changing common feed semantics`() {
        val data =
            WeiboJson.parseToJsonElement(
                """{"data":{"list":[
                    {"id":"1"},{"is_top":1,"mblog":{"id":"2","mblogtype":2}},{"id":"3","title":"置顶"}
                ]}}""",
            )
        val clean = FixtureSanitizer(emptySet()).sanitize(data, "profile")
        val payloads = WeiboPayloads()
        val profile = payloads.profileFirstPage(clean).visiblePosts
        assertEquals(listOf(true, true, false), profile.map { it.details.isPinned })
        assertEquals(listOf(false, false), payloads.feed(clean).visiblePosts.map { it.details.isPinned })
    }

    @Test
    fun `profile keeps pins before ordinary posts without admitting ads`() =
        runBlocking {
            MockWebServer().use { server ->
                val body =
                    """{"ok":1,"data":{"list":[
                        {"id":"10"},
                        {"id":"2","mblogtype":2,"title":{"text":"置顶"}},
                        {"id":"9"},
                        {"id":"3","isTop":1},
                        {"id":"4","is_top":true,"promotion":{"type":1}},
                        {"id":"5","mblogtype":2,"title":{"text":"广告"}},
                        {"id":"6","isTop":1,"ad_state":1},
                        {"id":"7","mblogtype":2},
                        {"id":"8","isTop":1,"retweeted_status":{"id":"11","ad_marked":true}},
                        {"id":"2"}
                    ]}}"""
                server.enqueue(MockResponse().setBody(body))
                val api = WeiboAjaxClient(server.localOrigin, allowLoopback = true)
                val repo = DiscoveryRepository(api, WeiboPayloads())
                repeat(3) { server.enqueue(MockResponse().setBody(body)) }
                val page = (repo.userTimeline("100") as WeiboResult.Success).value
                assertEquals(listOf("2", "3", "10", "9"), page.visiblePosts.map { it.id })
                assertEquals(listOf(true, true, false, false), page.visiblePosts.map { it.details.isPinned })
                val otherPages =
                    listOf(
                        repo.userTimeline("100", page = 2),
                        repo.userTimeline("100", feature = UserTimelineFilter.Original),
                        repo.userTimeline("100", sinceId = "9"),
                    )
                otherPages.forEach {
                    val posts = (it as WeiboResult.Success).value.visiblePosts
                    assertEquals(listOf("10", "9", "3", "2"), posts.map(Status::id))
                }
            }
        }
}
