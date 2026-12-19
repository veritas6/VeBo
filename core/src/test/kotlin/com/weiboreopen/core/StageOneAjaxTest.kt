package com.weiboreopen.core

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection.HTTP_FORBIDDEN

class StageOneAjaxTest {
    @Test
    fun `new read endpoints encode their route and query`() =
        runBlocking {
            MockWebServer().use { server ->
                repeat(6) { server.enqueue(MockResponse().setBody("""{"ok":1}""")) }
                val api = WeiboAjaxClient(server.localOrigin, allowLoopback = true)
                api.hotSearch()
                api.search("图片 & 视频", 2)
                api.userProfile("100")
                api.userTimeline("100", 5, "20")
                api.favorites(3)
                api.comments("10", "100", replyTo = "11", order = CommentOrder.Latest)
                assertEquals("/ajax/side/hotSearch", server.takeRequest().path)
                val search = requireNotNull(server.takeRequest().requestUrl)
                assertEquals("/ajax/search/all", search.encodedPath)
                assertEquals("图片 & 视频", search.queryParameter("q"))
                assertEquals("2", search.queryParameter("page"))
                assertEquals("/ajax/profile/info?uid=100", server.takeRequest().path)
                assertEquals("/ajax/statuses/mymblog?uid=100&page=5&feature=0&since_id=20", server.takeRequest().path)
                assertEquals("/ajax/favorites/all_fav?page=3", server.takeRequest().path)
                val comment = requireNotNull(server.takeRequest().requestUrl)
                assertEquals("1", comment.queryParameter("flow"))
                assertEquals("1", comment.queryParameter("fetch_level"))
            }
        }

    @Test
    fun `new writes send JSON forms and multipart through shared client`() =
        runBlocking {
            MockWebServer().use { server ->
                repeat(7) { server.enqueue(MockResponse().setBody("""{"ok":1}""")) }
                val api = WeiboAjaxClient(server.localOrigin, allowLoopback = true)
                api.setFollow("100", true)
                api.setFollow("100", false)
                api.createComment("10", "新 评论", true)
                api.replyComment("10", "11", "回复")
                api.repost("10", "转发")
                api.uploadPicture(byteArrayOf(1, 2, 3), "image/png")
                api.publishStatus("正文", listOf("pic-a", "pic-b"))
                val createFollow = server.takeRequest()
                assertEquals("POST", createFollow.method)
                assertEquals("/ajax/friendships/create", createFollow.path)
                assertEquals("""{"friend_uid":"100"}""", createFollow.body.readUtf8())
                val removeFollow = server.takeRequest()
                assertEquals("POST", removeFollow.method)
                assertEquals("/ajax/friendships/destory", removeFollow.path)
                assertEquals("""{"uid":"100"}""", removeFollow.body.readUtf8())
                val comment = server.takeRequest()
                assertEquals("/ajax/comments/create", comment.path)
                assertEquals("application/x-www-form-urlencoded", comment.getHeader("Content-Type"))
                assertTrue(comment.body.readUtf8().startsWith("id=10&comment="))
                val reply = server.takeRequest()
                assertEquals("/ajax/comments/reply", reply.path)
                assertTrue(reply.body.readUtf8().startsWith("id=10&cid=11&comment="))
                assertEquals("/ajax/statuses/repost", server.takeRequest().path)
                val upload = server.takeRequest()
                assertEquals("/ajax/statuses/uploadPic", upload.path)
                assertTrue(upload.getHeader("Content-Type").orEmpty().startsWith("multipart/form-data;"))
                assertTrue(upload.body.readUtf8().contains("name=\"pic\""))
                val publish = server.takeRequest()
                assertEquals("/ajax/statuses/update", publish.path)
                assertEquals("""{"status":"正文","pic_id":"pic-a,pic-b"}""", publish.body.readUtf8())
            }
        }

    @Test
    fun `risk control response stops every later read and write route`() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setResponseCode(HTTP_FORBIDDEN))
                val api = WeiboAjaxClient(server.localOrigin, allowLoopback = true)
                val challenge = api.hotSearch()
                assertTrue(challenge is ApiResult.SessionChallenge)
                assertEquals(challenge, api.publishStatus("合成样本"))
                assertEquals(challenge, api.refreshVideoUrls("12"))
                assertEquals(1, server.requestCount)
            }
        }

    @Test
    fun `HTTP 200 error codes are failures without an ok field`() =
        runBlocking {
            MockWebServer().use { server ->
                listOf(
                    """{"error_code":10014}""",
                    """{"errno":"10014"}""",
                    """{"ok":true,"error_code":0,"errno":10014}""",
                ).forEach { server.enqueue(MockResponse().setBody(it)) }
                val api = WeiboAjaxClient(server.localOrigin, allowLoopback = true)
                repeat(3) { assertTrue(api.publishStatus("合成草稿") is ApiResult.Failure) }
            }
        }

    @Test
    fun `explicit login challenge takes priority over non-zero error codes`() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody("""{"ok":-100,"error_code":21327}"""))
                val api = WeiboAjaxClient(server.localOrigin, allowLoopback = true)
                val first = api.publishStatus("合成草稿")
                assertTrue(first is ApiResult.SessionChallenge)
                assertEquals(first, api.sessionChallenge.value)
                assertEquals(first, api.hotSearch())
                assertEquals(1, server.requestCount)
            }
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody("""{"error_code":21327,"msg":"登录状态已失效"}"""))
                val api = WeiboAjaxClient(server.localOrigin, allowLoopback = true)
                val first = api.hotSearch()
                assertTrue(first is ApiResult.SessionChallenge)
                assertEquals(first, api.sessionChallenge.value)
                assertEquals(1, server.requestCount)
            }
        }

    @Test
    fun `write acknowledgments require explicit success or a created id`() {
        val payloads = WeiboPayloads()

        fun decode(body: String) = payloads.writeResult(ApiResult.Success(200, 0, WeiboJson.parseToJsonElement(body)))
        assertTrue(decode("""{"ok":true,"errno":0}""").success)
        assertEquals("42", decode("""{"data":{"id":42}}""").id)
        assertEquals("42", decode("""{"mid":"42"}""").id)
        assertFalse(decode("""{"ok":0,"id":42}""").success)
        assertFalse(decode("""{"ok":1,"error_code":10014,"id":42}""").success)
        assertFalse(decode("""{"id":0}""").success)
        assertFalse(decode("""{"id":true}""").success)
        assertEquals("发送结果待确认，草稿已保留", decode("{}").reason)
    }

    @Test
    fun writeRejectionsOverrideAcknowledgementsAndIdsAtEitherLevel() {
        val payloads = WeiboPayloads()

        fun decode(body: String) = payloads.writeResult(ApiResult.Success(200, 0, WeiboJson.parseToJsonElement(body)))
        val failures =
            listOf(
                """{"ok":1,"data":{"result":{"ok":0,"errno":12}}}""" to WRITE_RESULT_UNCONFIRMED,
                """{"ok":1,"data":{"result":{"success":false}}}""" to WRITE_RESULT_UNCONFIRMED,
                """{"ok":1,"data":{"status":{"id":"42","result":{"success":false}}}}""" to WRITE_RESULT_UNCONFIRMED,
                """{"ok":1,"data":{"comment":{"id":"42","result":{"success":false}}}}""" to WRITE_RESULT_UNCONFIRMED,
                """{"ok":1,"data":{"mblog":{"id":"42","result":{"success":false}}}}""" to WRITE_RESULT_UNCONFIRMED,
                """{"ok":1,"data":{"result":{"result":{"error":"denied"}}}}""" to "denied",
                """{"ok":1,"data":{"result":{"result":{"result":{"result":{"result":{"ok":0}}}}}}}""" to
                    WRITE_RESULT_UNCONFIRMED,
                """{"ok":1,"data":{"status":{"id":"42",""" +
                    """"result":{"result":{"result":{"result":{"result":{"ok":0}}}}}}}}""" to
                    WRITE_RESULT_UNCONFIRMED,
                """{"ok":1,"comment":{"id":42,"ok":0},"data":{}}""" to WRITE_RESULT_UNCONFIRMED,
                """{"ok":1,"result":{"error":"denied"},"data":{"id":42}}""" to "denied",
                """{"data":{"comment":{"id":42,"errno":12}}}""" to WRITE_RESULT_UNCONFIRMED,
                """{"ok":1,"data":{"comment":{"id":42,"ok":0}}}""" to WRITE_RESULT_UNCONFIRMED,
                """{"ok":1,"data":{"status":{"id":42,"ok":0}}}""" to WRITE_RESULT_UNCONFIRMED,
                """{"ok":1,"data":{"mblog":{"id":42,"error":"denied"}}}""" to "denied",
                """{"ok":1,"data":{"error":{"code":12}}}""" to WRITE_RESULT_UNCONFIRMED,
                """{"ok":1,"error":{"msg":"未通过"}}""" to "未通过",
                """{"ok":1,"error":{"message":"已拒绝"}}""" to "已拒绝",
                """{"ok":1,"error":[12]}""" to WRITE_RESULT_UNCONFIRMED,
                """{"ok":1,"error":12}""" to "12",
                """{"ok":1,"data":{"ok":0}}""" to WRITE_RESULT_UNCONFIRMED,
                """{"ok":1,"success":false}""" to WRITE_RESULT_UNCONFIRMED,
                """{"ok":1,"result":false}""" to WRITE_RESULT_UNCONFIRMED,
                """{"ok":1,"data":{"success":false,"msg":"没有权限"}}""" to "没有权限",
                """{"ok":1,"data":{"result":false}}""" to WRITE_RESULT_UNCONFIRMED,
                """{"ok":1,"data":{"error":"无权操作"}}""" to "无权操作",
                """{"ok":1,"data":{"error_code":10014}}""" to WRITE_RESULT_UNCONFIRMED,
                """{"error":"无权操作","data":{"id":42}}""" to "无权操作",
                """{"result":null,"data":{"success":true,"id":42}}""" to WRITE_RESULT_UNCONFIRMED,
                """{"ok":1,"data":{"id":42,"ok":"unknown","message":"写入失败"}}""" to "写入失败",
                """{"result":true}""" to WRITE_RESULT_UNCONFIRMED,
                "{}" to WRITE_RESULT_UNCONFIRMED,
                """{"data":{}}""" to WRITE_RESULT_UNCONFIRMED,
                "[]" to WRITE_RESULT_UNCONFIRMED,
            )
        for ((body, reason) in failures) {
            val result = decode(body)
            assertFalse(body, result.success)
            assertEquals(body, reason, result.reason)
        }
        assertTrue(decode("""{"success":true}""").success)
        assertTrue(decode("""{"data":{"ok":1}}""").success)
        assertTrue(decode("""{"data":{"success":true}}""").success)
    }

    @Test
    fun genericWritesAcceptEmptyErrorsAndStructuredResults() {
        val payloads = WeiboPayloads()
        val emptyErrors = listOf("null", "{}", "[]", "\"  \"", "\"FALSE\"", "\"0\"", "\"0.00\"")
        val valid =
            listOf(
                """{"ok":1,"error":false}""",
                """{"ok":1,"data":{"error":0}}""",
                """{"ok":1,"data":{"result":{"id":"41"}}}""",
                """{"ok":1,"data":{"comment":{"user":{"error":12}}}}""",
                """{"ok":1,"data":{"status":{"user":{"result":{"success":false}}}}}""",
            ) + emptyErrors.map { """{"ok":1,"error":$it}""" }
        for (body in valid) {
            val result = payloads.writeResult(ApiResult.Success(200, 0, WeiboJson.parseToJsonElement(body)))
            assertTrue(body, result.success)
        }
    }

    @Test
    fun uploadsRequireUsablePictureIdsInBothPictureLayouts() {
        val payloads = WeiboPayloads()

        fun upload(body: String) =
            payloads.writeResult(ApiResult.Success(200, 0, WeiboJson.parseToJsonElement(body)), upload = true)
        val keyed = upload("""{"code":"A00006","data":{"pics":{"pic_1":{"pid":"abc"}}}}""")
        assertTrue(keyed.success)
        assertEquals("abc", keyed.id)
        assertEquals("pic", upload("""{"pics":[{"pid":"pic"}]}""").id)
        val invalid =
            listOf(
                """{"pid":false}""",
                """{"data":{"pid":true}}""",
                """{"ok":1,"pid":"0"}""",
                """{"ok":1}""",
                """{"ok":1,"data":{"pics":{"pic_1":{"pid":"abc","error":"denied"}}}}""",
                """{"ok":1,"data":{"pics":[{"pid":"abc","ok":0}]}}""",
                """{"ok":1,"data":{"pics":{"pic_1":{"pid":"abc","result":{"ok":0}}}}}""",
                """{"ok":1,"data":{"pics":[{"pid":"abc","result":{"success":false}}]}}""",
                """{"ok":1,"data":{"pics":{"pic_1":{"pid":"abc",""" +
                    """"result":{"result":{"result":{"result":{"result":{"ok":0}}}}}}}}}""",
                """{"ok":1,"data":{"pics":{"error":"denied","pic_1":{"pid":"abc"}}}}""",
                """{"ok":1,"pics":[{"pid":"abc"},{"ok":0}],"data":{"pid":"abc"}}""",
            )
        for (body in invalid) {
            val result = upload(body)
            assertFalse(body, result.success)
            assertEquals(null, result.id)
        }
    }

    @Test
    fun `unusable online session publishes its challenge before sending`() =
        runBlocking {
            val session = Session("", "", DESKTOP_USER_AGENT, 1, loggedIn = false)
            val api = WeiboAjaxClient(WEIBO_HOME, session)
            val result = api.hotSearch()
            assertTrue(result is ApiResult.SessionChallenge)
            assertEquals(result, api.sessionChallenge.value)
            assertEquals(result, api.publishStatus("合成草稿"))
        }

    @Test
    fun `loopback mutations are visible in subsequent reads`() =
        runBlocking {
            openFixtures().use { server ->
                val api = WeiboAjaxClient(server.origin, allowLoopback = true)
                val payloads = WeiboPayloads(server.origin)
                val original = requireNotNull(payloads.status(api.show("1005").payload()))
                val root = payloads.writeResult(api.createComment(original.id, "新增合成主楼", asJson = true))
                val commentId = requireNotNull(root.comment).id
                val reply = payloads.writeResult(api.replyComment(original.id, commentId, "新增合成回复"))
                val replies = payloads.comments(api.comments(original.id, original.author.id, commentId).payload())
                assertEquals(reply.id, replies.comments.single().id)
                verifyNestedCommentWrites(api, payloads, original, commentId, requireNotNull(reply.id))
                val comments = payloads.comments(api.comments(original.id, original.author.id).payload())
                assertTrue(comments.comments.any { it.id == root.id })
                assertEquals(null, comments.nextCursor)
                assertTrue(api.setCommentLike(commentId, true).success)
                val likedComment =
                    payloads.comments(api.comments(original.id, original.author.id).payload()).comments.single {
                        it.id ==
                            commentId
                    }
                assertTrue(likedComment.liked)
                assertEquals(1, likedComment.likesCount)
                assertTrue(api.setCommentLike(commentId, false).success)
                val unliked =
                    payloads.comments(api.comments(original.id, original.author.id).payload()).comments.single {
                        it.id ==
                            commentId
                    }
                assertFalse(unliked.liked)
                assertEquals(0, unliked.likesCount)
                val repost = payloads.writeResult(api.repost(original.id, "合成转发"))
                assertEquals(original.id, repost.status?.repost?.id)
                val pid =
                    requireNotNull(
                        payloads.writeResult(api.uploadPicture(byteArrayOf(1), "image/jpeg"), upload = true).id,
                    )
                val published = payloads.writeResult(api.publishStatus("发布合成内容", listOf(pid)))
                assertEquals(1, published.status?.media?.size)
                assertEquals(published.id, payloads.status(api.show(requireNotNull(published.id)).payload())?.id)
                assertTrue(payloads.writeResult(api.setFollow(original.author.id, true)).success)
                assertTrue(payloads.userProfile(api.userProfile(original.author.id).payload())?.following == true)
                assertTrue(payloads.writeResult(api.setFollow(original.author.id, false)).success)
                assertFalse(payloads.userProfile(api.userProfile(original.author.id).payload())?.following == true)
                api.write(original.id, WriteAction.Favorite, true)
                api.write(original.id, WriteAction.Like, true)
                val favorite = payloads.favorites(api.favorites().payload()).posts.single { it.id == original.id }
                assertEquals(original.id, favorite.id)
                assertTrue(favorite.details.liked == true && favorite.details.favorited == true)
                api.write(original.id, WriteAction.Favorite, false)
                assertEquals(listOf("1004"), payloads.favorites(api.favorites().payload()).posts.map(Status::id))
            }
        }
}

private suspend fun verifyNestedCommentWrites(
    api: WeiboAjaxClient,
    payloads: WeiboPayloads,
    original: Status,
    commentId: String,
    replyId: String,
) {
    assertEquals(
        original.commentsCount + 2,
        payloads.status(api.show(original.id).payload())?.commentsCount,
    )
    assertTrue(api.setCommentLike(replyId, true).success)
    assertTrue(
        payloads
            .comments(
                api.comments(original.id, original.author.id, commentId).payload(),
            ).comments
            .single()
            .liked,
    )
    assertTrue(api.setCommentLike(replyId, false).success)
    assertFalse(
        payloads
            .comments(
                api.comments(original.id, original.author.id, commentId).payload(),
            ).comments
            .single()
            .liked,
    )
    val deeper = payloads.writeResult(api.replyComment(original.id, "401", "回复已有楼中楼"))
    assertTrue(
        payloads.comments(api.comments(original.id, original.author.id, "301").payload()).comments.any {
            it.id ==
                deeper.id
        },
    )
}

internal fun ApiResult.payload() = (this as ApiResult.Success).payload
