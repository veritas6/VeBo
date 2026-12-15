package com.weiboreopen.core

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebProtocolPayloadTest {
    private val payloads = WeiboPayloads()

    @Test
    fun likedListRejectsMalformedPagesAndKeepsOnlyExplicitPagination() {
        val invalid =
            listOf(
                """{"ok":1,"data":{"items":[]}}""",
                """{"ok":1,"data":{"list":{}}}""",
                """{"ok":1,"data":{"list":[{}]}}""",
                """{"ok":1,"data":{"list":[{"id":1},{}]}}""",
            )
        invalid.forEach { assertNull(payloads.likedPage(json(it))) }
        assertEquals(FeedPage(emptyList(), null), payloads.likedPage(json("""{"data":{"list":[]}}""")))
        val page = requireNotNull(payloads.likedPage(json("""{"data":{"list":[{"mblog":{"id":123}}]}}""")))
        assertEquals(listOf("123"), page.posts.map(Status::id))
        assertNull(page.nextCursor)
        assertNull(page.nextPage)
        val next =
            requireNotNull(
                payloads.likedPage(json("""{"data":{"statuses":[{"id":123}],"next_cursor":"456","next_page":2}}""")),
            )
        assertEquals("456", next.nextCursor)
        assertEquals(2, next.nextPage)
        val terminal =
            requireNotNull(
                payloads.likedPage(json("""{"data":{"list":[{"id":123}],"has_more":0,"max_id":"456"}}""")),
            )
        assertNull(terminal.nextCursor)
    }

    @Test
    fun likedListRequestsFansRelationAndReportsSchemaFailure() =
        runBlocking {
            MockWebServer().use { server ->
                val api = WeiboAjaxClient(server.url("/").toString(), allowLoopback = true)
                server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"list":[{}]}}"""))
                val result = api.userLikedStatuses("6005", 2) as WeiboResult.Failure
                assertEquals(FailureStage.Schema, (result.result as ApiResult.Failure).stage)
                val request = server.takeRequest()
                assertEquals("/ajax/statuses/likelist?uid=6005&relate=fans&page=2", request.path)
                assertEquals(WEIBO_HOME, request.getHeader("Referer"))
            }
        }

    @Test
    fun commentUsesPictureIdOrderAndDropsDuplicatesAndInvalidUrls() {
        val page =
            payloads.comments(
                json(
                    """{"data":{"list":[{"id":5,"pic_ids":["b","bad","a","b"],
                    "pic_infos":{"a":{"large":{"url":"http://wx1.sinaimg.cn/large/a.jpg"}},
                    "bad":{"url":"https://example.test/bad.jpg"},"b":{"url":"https://wx1.sinaimg.cn/large/b.jpg"}}},
                    {"id":6,"pic_url":"http://wx1.sinaimg.cn/large/legacy.jpg"}]}}""",
                ),
            )
        val (ordered, legacy) = page.comments
        assertEquals(
            listOf("https://wx1.sinaimg.cn/large/b.jpg", "https://wx1.sinaimg.cn/large/a.jpg"),
            ordered.pictureUrls,
        )
        assertEquals(ordered.pictureUrls.first(), ordered.picUrl)
        assertEquals(listOf("https://wx1.sinaimg.cn/large/legacy.jpg"), legacy.pictureUrls)
    }

    @Test
    fun pictureDimensionsUseSelectedVariantThenValidRootFallback() {
        val post =
            requireNotNull(
                payloads.status(
                    json(
                        """{"id":5,"user":{"id":7,"verified":true,"verified_type":2,"verified_type_ext":3,
                        "following":1,"follow_me":true},
                        "pic_infos":{"one":{"width":120,"height":240,
                        "largest":{"url":"https://wx1.sinaimg.cn/large/one.jpg","width":"960","height":-1}},
                        "two":{"url":"https://wx1.sinaimg.cn/large/two.jpg","width":0,"height":"invalid"}}}""",
                    ),
                ),
            )
        val (one, two) = post.mediaMeta
        assertEquals(960, one.width)
        assertEquals(240, one.height)
        assertNull(two.width)
        assertNull(two.height)
        assertTrue(post.author.isMutualFollow)
        assertEquals(2, post.author.verificationType)
        assertEquals(3, post.author.verificationTypeExt)
        assertEquals(MediaMeta(isLongPic = true), WeiboJson.decodeFromString<MediaMeta>("""{"isLongPic":true}"""))
    }

    @Test
    fun createCommentIncludesOneNonBlankPictureIdInFormOrJson() =
        runBlocking {
            MockWebServer().use { server ->
                val api = WeiboAjaxClient(server.url("/").toString(), allowLoopback = true)
                repeat(3) { server.enqueue(MockResponse().setBody("""{"ok":1}""")) }
                assertTrue(api.createComment("5", "hello", picId = "picture1") is ApiResult.Success)
                assertEquals("id=5&comment=hello&is_repost=0&pic_id=picture1", server.takeRequest().body.readUtf8())
                assertTrue(api.createComment("5", "hello", asJson = true, picId = "picture2") is ApiResult.Success)
                assertEquals("picture2", json(server.takeRequest().body.readUtf8()).fields.text("pic_id"))
                assertTrue(api.createComment("5", "hello", picId = " ") is ApiResult.Success)
                assertEquals("id=5&comment=hello&is_repost=0", server.takeRequest().body.readUtf8())
            }
        }

    private fun json(body: String) = WeiboJson.parseToJsonElement(body)
}
