package com.weiboreopen.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailPagesFixtureTest {
    @Test
    fun shortIdentifiersResolveBothAuthorsIndependently() =
        runBlocking {
            openFixtures().use { server ->
                server.failOnce("short-id")
                val api = client(server)
                val payloads = WeiboPayloads(server.origin)
                val first = payloads.feed(api.friends().payload())
                val second = payloads.feed(api.friends(maxId = requireNotNull(first.nextCursor)).payload())
                val repost = second.visiblePosts.first { it.id == "1000" }
                val original = requireNotNull(repost.repost)
                assertEquals("RepostA1000", repost.mblogId)
                assertEquals("OriginalB999", original.mblogId)
                assertEquals("6000", repost.author.id)
                assertEquals("5999", original.author.id)
                assertEquals(repost.id, payloads.status(api.show(repost.mblogId).payload())?.id)
                assertEquals(original.id, payloads.status(api.show(original.mblogId).payload())?.id)
            }
        }

    @Test
    fun `detail sample has two distinct complete pages and an unchanged control post`() =
        runBlocking {
            openFixtures().use { server ->
                val api = client(server)
                val social = SocialRepository(api)
                val payloads = WeiboPayloads(server.origin)
                val ordinaryLikes = social.statusLikes("1005").value()
                val ordinaryReposts = social.statusReposts("1005").value()
                val controlLikes = social.statusLikes("1004").value()
                val controlReposts = social.statusReposts("1004").value()
                server.configureDetailPages(true)
                val likesFirst = social.statusLikes("1005").value()
                val likesSecond = social.statusLikes("1005", 2).value()
                assertEquals((8201..8210).map(Int::toString), likesFirst.users.map(UserProfile::id))
                assertEquals((8211..8214).map(Int::toString), likesSecond.users.map(UserProfile::id))
                assertEquals(2, likesFirst.nextPage)
                assertEquals(null, likesSecond.nextPage)
                val repostsFirst = social.statusReposts("1005").value()
                val repostsSecond = social.statusReposts("1005", 2).value()
                assertEquals((8401..8410).map(Int::toString), repostsFirst.posts.map(Status::id))
                assertEquals((8411..8414).map(Int::toString), repostsSecond.posts.map(Status::id))
                assertEquals(2, repostsFirst.nextPage)
                assertEquals(null, repostsSecond.nextPage)
                val reposts = repostsFirst.posts + repostsSecond.posts
                assertEquals((8301..8314).map(Int::toString), reposts.map { it.author.id })
                assertTrue(reposts.all { it.repost?.id == "1005" })
                assertEquals(controlLikes, social.statusLikes("1004").value())
                assertEquals(controlReposts, social.statusReposts("1004").value())
                assertEquals("8214", payloads.userProfile(api.userProfile("8214").payload())?.id)
                assertEquals("8314", payloads.userProfile(api.userProfile("8314").payload())?.id)
                assertEquals("8414", payloads.status(api.show("8414").payload())?.id)
                server.configureDetailPages(false)
                assertEquals(ordinaryLikes, social.statusLikes("1005").value())
                assertEquals(ordinaryReposts, social.statusReposts("1005").value())
            }
        }

    @Test
    fun `page faults are scoped to the enabled target and rejected only once`() =
        runBlocking {
            openFixtures().use { server ->
                val social = SocialRepository(client(server))
                server.failOnce("detail-likes-2")
                assertTrue(social.statusLikes("1005", 2) is WeiboResult.Success)
                server.configureDetailPages(true)
                assertTrue(social.statusLikes("1004", 2) is WeiboResult.Success)
                assertEquals(
                    (8201..8210).map(Int::toString),
                    social
                        .statusLikes("1005", 1)
                        .value()
                        .users
                        .map(UserProfile::id),
                )
                assertEquals(
                    (8411..8414).map(Int::toString),
                    social
                        .statusReposts("1005", 2)
                        .value()
                        .posts
                        .map(Status::id),
                )
                assertTrue(social.statusLikes("1005", 2) is WeiboResult.Failure)
                assertEquals(
                    (8211..8214).map(Int::toString),
                    social
                        .statusLikes("1005", 2)
                        .value()
                        .users
                        .map(UserProfile::id),
                )
                server.failOnce("detail-reposts-2")
                assertEquals(
                    (8401..8410).map(Int::toString),
                    social
                        .statusReposts("1005", 1)
                        .value()
                        .posts
                        .map(Status::id),
                )
                assertTrue(social.statusReposts("1005", 2) is WeiboResult.Failure)
                assertEquals(
                    (8411..8414).map(Int::toString),
                    social
                        .statusReposts("1005", 2)
                        .value()
                        .posts
                        .map(Status::id),
                )
            }
        }

    @Test
    fun `comment cursor faults preserve both orderings and normal sample`() =
        runBlocking {
            openFixtures().use { server ->
                val api = client(server)
                val payloads = WeiboPayloads(server.origin)
                val ordinary = payloads.comments(api.comments("1005", "6005").payload())
                val control = payloads.comments(api.comments("1004", "6004").payload())
                server.failOnce("detail-comments-hot-2")
                assertEquals(ordinary, payloads.comments(api.comments("1005", "6005").payload()))
                server.configureDetailPages(true)
                verifyCommentOrder(server, CommentOrder.Hot, (8501..8522).toList())
                verifyCommentOrder(server, CommentOrder.Latest, (8522 downTo 8501).toList())
                assertEquals(control, payloads.comments(api.comments("1004", "6004").payload()))
                server.configureDetailPages(false)
                assertEquals(ordinary, payloads.comments(api.comments("1005", "6005").payload()))
            }
        }

    @Test
    fun bodyFidelitySampleServesMatchingParentAndSeparateReply() =
        runBlocking {
            openFixtures().use { server ->
                val api = client(server)
                val payloads = WeiboPayloads(server.origin)
                val ordinary = payloads.comments(api.comments("1005", "6005").payload())
                val ordinaryReplies = payloads.comments(api.comments("1005", "6005", replyTo = "301").payload())
                val control = payloads.comments(api.comments("1004", "6004").payload())
                server.failOnce("body-fidelity")
                val floor = payloads.comments(api.comments("1005", "6005").payload()).comments.single()
                val child = payloads.comments(api.comments("1005", "6005", replyTo = "301").payload()).comments.single()
                assertEquals("301", floor.id)
                assertEquals("401", child.id)
                assertEquals(floor.replies.single(), child)
                assertEquals("A<br>B &amp; C", RichText.plainText(floor.text, floor.textIsRaw))
                assertEquals("A\nB & C", RichText.plainText(child.text, child.textIsRaw))
                assertEquals(control, payloads.comments(api.comments("1004", "6004").payload()))
                server.failOnce(null)
                assertEquals(ordinary, payloads.comments(api.comments("1005", "6005").payload()))
                assertEquals(
                    ordinaryReplies,
                    payloads.comments(api.comments("1005", "6005", replyTo = "301").payload()),
                )
            }
        }

    @Test
    fun legacyCachedStatusWithoutSourceKeepsHtmlInterpretation() {
        val payload = Json.parseToJsonElement("""{"id":8901,"text":"A<br>B &amp; C"}""")
        val parsed = requireNotNull(WeiboPayloads().status(payload))
        val encoded = WeiboJson.encodeToString(parsed.copy(textIsRaw = true))
        val old = Json.parseToJsonElement(encoded) as JsonObject
        val decoded = WeiboJson.decodeFromString<Status>(JsonObject(old - "textIsRaw").toString())
        assertEquals("A\nB & C", RichText.plainText(decoded.text, decoded.textIsRaw))
    }

    private suspend fun verifyCommentOrder(
        server: LoopbackFixtureServer,
        order: CommentOrder,
        expected: List<Int>,
    ) {
        val api = client(server)
        val payloads = WeiboPayloads(server.origin)
        val selector = if (order == CommentOrder.Hot) "detail-comments-hot-2" else "detail-comments-latest-2"
        server.failOnce(selector)
        val first = payloads.comments(api.comments("1005", "6005", order = order).payload())
        val cursor = first.nextCursor
        assertEquals(expected.take(20).map(Int::toString), first.comments.map(Comment::id))
        assertEquals(expected[19].toString(), cursor)
        val other = if (order == CommentOrder.Hot) CommentOrder.Latest else CommentOrder.Hot
        val otherFirst = payloads.comments(api.comments("1005", "6005", order = other).payload())
        val otherTail = api.comments("1005", "6005", maxId = otherFirst.nextCursor, order = other)
        assertTrue(otherTail is ApiResult.Success)
        assertTrue(api.comments("1005", "6005", maxId = cursor, order = order) is ApiResult.Failure)
        val second = payloads.comments(api.comments("1005", "6005", maxId = cursor, order = order).payload())
        assertEquals(expected.drop(20).map(Int::toString), second.comments.map(Comment::id))
        assertEquals(null, second.nextCursor)
    }

    private fun client(server: LoopbackFixtureServer) = WeiboAjaxClient(server.origin, allowLoopback = true)

    private fun <T> WeiboResult<T>.value(): T = (this as WeiboResult.Success).value
}
