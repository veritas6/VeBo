package com.weiboreopen.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StageOnePayloadsTest {
    @Test
    fun `structured status cache preserves ordered media counters and deleted originals`() =
        runBlocking {
            openFixtures().use { server ->
                val api = WeiboAjaxClient(server.origin, allowLoopback = true)
                val payloads = WeiboPayloads(server.origin)
                val page = payloads.feed(api.friends().payload())
                val video = page.posts.first { it.id == "1005" }
                assertEquals(2, video.videos.size)
                assertEquals(listOf(6, null, 6), video.mediaMeta.map(MediaMeta::durationSeconds))
                assertEquals(listOf(3, 5, 12), listOf(video.repostsCount, video.commentsCount, video.attitudesCount))
                assertEquals("离线样本", video.sourceLabel)
                assertEquals("https://t.cn/fixture", video.urlCards.single().url)
                assertEquals(video, video.toEntity().toStatus())
                assertEquals("旧缓存", StatusEntity("10", "旧缓存", 0L).toStatus().text)
                val second = payloads.feed(api.friends(maxId = page.nextCursor).payload())
                assertEquals(
                    9,
                    second.posts
                        .first { it.id == "998" }
                        .media.size,
                )
                assertTrue(
                    second.posts
                        .first { it.id == "997" }
                        .repost
                        ?.isDeleted == true,
                )
                val third = payloads.feed(api.friends(maxId = second.nextCursor).payload())
                assertEquals(
                    4,
                    third.posts
                        .first()
                        .media.size,
                )
            }
        }

    @Test
    fun `discovery loopback covers all groups search trends and 340 emojis`() =
        runBlocking {
            openFixtures().use { server ->
                val api = WeiboAjaxClient(server.origin, allowLoopback = true)
                val payloads = WeiboPayloads(server.origin)
                val groups = payloads.groups(api.groups().payload())
                assertEquals(
                    setOf(
                        "全部关注",
                        "数码研发",
                        "特别关注",
                        "热门",
                        "合成只读组",
                        "合成未知权限组",
                        "合成仅可改名组",
                        "合成仅可删除组",
                    ),
                    groups.map(FeedGroup::name).toSet(),
                )
                assertEquals(
                    2,
                    payloads.feed(api.groupTimeline(groups.first { it.type == "8888" }).payload()).posts.size,
                )
                assertEquals(2, payloads.feed(api.group("fixture-channel").payload()).posts.size)
                assertEquals(1, payloads.feed(api.groupTimeline(groups.first { it.type == "9" }).payload()).posts.size)
                val trends = payloads.hotSearch(api.hotSearch().payload())
                assertEquals(11, trends.size)
                assertFalse(trends.any(HotSearchItem::isAd))
                assertEquals((1..11).toList(), trends.map(HotSearchItem::rank))
                assertEquals(listOf("沸", "热", "新"), trends.take(3).map(HotSearchItem::labelName))
                assertTrue(payloads.search(api.search("彩条").payload()).posts.any { it.id == "1005" })
                val unknown = WeiboJson.parseToJsonElement("""{"data":{"cards":[{"unrecognized":"sample"}]}}""")
                assertTrue(payloads.search(unknown).posts.isEmpty())
                assertEquals(340, payloads.emojis(api.emoji().payload()).size)
            }
        }

    @Test
    fun `refresh preserves expanded long text from cache until its edit count changes`() {
        val payloads = WeiboPayloads()
        val preview = WeiboJson.parseToJsonElement("""{"id":1,"isLongText":true,"text_raw":"开头","edit_count":1}""")
        val post = requireNotNull(payloads.status(preview))
        val body = WeiboJson.parseToJsonElement("""{"data":{"longTextContent":"开头和全部正文"}}""")
        val full = payloads.expandLongText(post, body).toEntity().toStatus()
        assertEquals("开头和全部正文", post.withCachedLongText(full).text)
        assertEquals("开头", post.copy(editCount = 2).withCachedLongText(full).text)
        assertEquals(post, post.withCachedLongText(full.copy(id = "2")))
        assertEquals(post, post.withCachedLongText(full.copy(mblogId = "another")))
        assertEquals(post, post.withCachedLongText(full.copy(text = " ")))
        assertEquals(post, post.withCachedLongText(full.copy(isDeleted = true)))
        assertEquals(post, post.withCachedLongText(full.copy(details = full.details.copy(isLongText = false))))
    }

    @Test
    fun `profile cards and comment pictures normalize https and parse aliases`() {
        val payloads = WeiboPayloads()
        val post =
            WeiboJson.parseToJsonElement(
                """{"id":1,"url_struct":[{"url_title":"超话","short_url":"http://t.cn/sample",
                "long_url":"http://weibo.com/p/sample","url_type_pic":"http://h5.sinaimg.cn/icon.png"}]}""",
            )
        val card = payloads.status(post)?.urlCards?.single()
        assertEquals("https://weibo.com/p/sample", card?.url)
        assertEquals("https://h5.sinaimg.cn/icon.png", card?.iconUrl)
        val profile =
            WeiboJson.parseToJsonElement(
                """{"data":{"user":{"id":2,"screen_name":"测试",
                "cover_image":"http://h5.sinaimg.cn/c.jpg","follow_me":1}}}""",
            )
        assertEquals("https://h5.sinaimg.cn/c.jpg", payloads.userProfile(profile)?.coverUrl)
        assertTrue(payloads.userProfile(profile)?.followMe == true)
        val response =
            WeiboJson.parseToJsonElement(
                """{"data":[{"id":3,"floor_number":1,"like_counts":2,"total_number":8,"liked":1,
              "isLikedByMblogAuthor":1,"pic_url":"http://h5.sinaimg.cn/comment.jpg","created_at":"2026-11-24T00:00:00Z",
              "reply_comment":{"user":{"screen_name":"示例"}}}]}""",
            )
        val comment = payloads.comments(response).comments.single()
        assertEquals("https://h5.sinaimg.cn/comment.jpg", comment.picUrl)
        assertEquals("示例", comment.replyToAuthor)
        assertEquals(8, comment.totalReplies)
        assertEquals(1, comment.floorNumber)
        assertEquals(2, comment.likesCount)
        assertNotNull(comment.createdAt)
        assertTrue(comment.liked && comment.isLikedByAuthor)
    }
}
