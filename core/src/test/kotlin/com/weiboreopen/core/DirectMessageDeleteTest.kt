package com.weiboreopen.core

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection.HTTP_FORBIDDEN
import java.net.HttpURLConnection.HTTP_REQ_TOO_LONG

class DirectMessageDeleteTest {
    private val session = Session("fixture=local", "fixture-token", DESKTOP_USER_AGENT, 1, loggedIn = true)

    @Test
    fun `deleting a direct message or thread mutates loopback state without affecting peers`() =
        runBlocking {
            openFixtures().use { server ->
                val social = SocialRepository(WeiboAjaxClient(server.origin, allowLoopback = true))
                val threads = social.directMessageThreads().value()
                val target = threads.first().peer.id
                val control = threads.last().peer.id
                val controlBefore = social.directMessageHistory(control).value()
                assertTrue(social.sendDirectMessage(target, "即将删除的消息").success)
                val withSent = social.directMessageHistory(target).value()
                val doomed = withSent.last()
                assertEquals("即将删除的消息", doomed.text)

                assertTrue(social.deleteDirectMessage(doomed.id).success)
                val afterSingle = social.directMessageHistory(target).value()
                assertEquals(withSent.dropLast(1), afterSingle)
                assertEquals(controlBefore, social.directMessageHistory(control).value())

                assertTrue(social.deleteDirectMessageThread(target).success)
                assertTrue(social.directMessageThreads().value().none { it.peer.id == target })
                assertTrue(social.directMessageThreads().value().any { it.peer.id == control })
                assertEquals(controlBefore, social.directMessageHistory(control).value())
            }
        }

    @Test
    fun `direct message delete posts JSON endpoints and rejects error payloads`() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody("""{"id":991,"result":true}"""))
                server.enqueue(MockResponse().setBody("""{"result":true}"""))
                server.enqueue(MockResponse().setBody("""{"result":false,"error":"无权删除"}"""))
                server.start()
                val api = WeiboAjaxClient(server.url("/").toString().trimEnd('/'), allowLoopback = true)
                val social = SocialRepository(api)

                assertTrue(social.deleteDirectMessage("991").success)
                val singleReq = server.takeRequest()
                assertEquals("POST", singleReq.method)
                assertEquals("/ajax/direct_messages/destroy", singleReq.requestUrl?.encodedPath)
                assertEquals("""{"id":"991"}""", singleReq.body.readUtf8())

                assertTrue(social.deleteDirectMessageThread("6005").success)
                val batchReq = server.takeRequest()
                assertEquals("POST", batchReq.method)
                assertEquals("/ajax/direct_messages/destroy_batch", batchReq.requestUrl?.encodedPath)
                assertEquals("""{"uid":"6005"}""", batchReq.body.readUtf8())

                val failed = social.deleteDirectMessage("992")
                assertFalse(failed.success)
                assertEquals("无权删除", failed.reason)
            }
        }

    @Test
    fun webImDeletesUseAuthenticatedForms() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody("""{"id":991}"""))
                server.enqueue(MockResponse().setBody("""{"data":{"result":true}}"""))
                val social = SocialRepository(WeiboAjaxClient.forOnlineLoopbackTest(server.localOrigin, session))

                assertTrue(social.deleteDirectMessage("991").success)
                assertWebImForm(server.takeRequest(), "destroy.json", "id=991")
                assertTrue(social.deleteDirectMessageThread("6005").success)
                assertWebImForm(server.takeRequest(), "destroy_batch.json", "uid=6005")
            }
        }

    private fun assertWebImForm(
        request: RecordedRequest,
        file: String,
        body: String,
    ) {
        assertEquals("POST", request.method)
        assertEquals("/webim/2/direct_messages/$file", request.path)
        assertEquals("application/x-www-form-urlencoded", request.getHeader("Content-Type"))
        assertEquals(body, request.body.readUtf8())
        assertTrue(request.getHeader("Cookie") == session.cookieHeader)
        assertTrue(request.getHeader("X-XSRF-TOKEN") == session.xsrfToken)
        assertEquals("https://api.weibo.com", request.getHeader("Origin"))
        assertEquals("https://api.weibo.com/chat", request.getHeader("Referer"))
        assertEquals("XMLHttpRequest", request.getHeader("X-Requested-With"))
    }

    @Test
    fun webImDeletesRejectAmbiguousOrContradictoryReceipts() =
        runBlocking {
            val receipts =
                listOf(
                    "{}" to DELETE_RESULT_UNCONFIRMED,
                    "[]" to DELETE_RESULT_UNCONFIRMED,
                    """{"data":{}}""" to DELETE_RESULT_UNCONFIRMED,
                    """{"msg":"操作未完成"}""" to "操作未完成",
                    """{"ok":1,"result":false}""" to DELETE_RESULT_UNCONFIRMED,
                    """{"ok":1,"data":{"ok":0}}""" to DELETE_RESULT_UNCONFIRMED,
                    """{"ok":1,"data":{"result":false}}""" to DELETE_RESULT_UNCONFIRMED,
                    """{"ok":1,"data":{"success":null}}""" to DELETE_RESULT_UNCONFIRMED,
                    """{"ok":1,"data":{"errno":12,"message":"删除失败"}}""" to "删除失败",
                    """{"ok":1,"error_code":10014}""" to null,
                    """{"result":false,"error":"无权删除"}""" to "无权删除",
                    """{"id":991,"result":false}""" to DELETE_RESULT_UNCONFIRMED,
                    """{"id":992}""" to DELETE_RESULT_UNCONFIRMED,
                    """{"id":992,"data":{"id":991}}""" to DELETE_RESULT_UNCONFIRMED,
                    """{"ok":1,"idstr":"991","id":992}""" to DELETE_RESULT_UNCONFIRMED,
                    """{"ok":1,"id":0}""" to DELETE_RESULT_UNCONFIRMED,
                    """{"ok":1,"data":{"id":991,"mid":false}}""" to DELETE_RESULT_UNCONFIRMED,
                    """{"ok":1,"idstr":""}""" to DELETE_RESULT_UNCONFIRMED,
                    """{"ok":1,"mid":"invalid"}""" to DELETE_RESULT_UNCONFIRMED,
                    """{"ok":1,"id":992}""" to DELETE_RESULT_UNCONFIRMED,
                    """{"result":true,"id":992}""" to DELETE_RESULT_UNCONFIRMED,
                    """{"ok":1,"data":{"id":992}}""" to DELETE_RESULT_UNCONFIRMED,
                    """{"ok":1,"result":{}}""" to DELETE_RESULT_UNCONFIRMED,
                )
            MockWebServer().use { server ->
                val social = SocialRepository(WeiboAjaxClient.forOnlineLoopbackTest(server.localOrigin, session))
                for ((body, reason) in receipts) {
                    server.enqueue(MockResponse().setBody(body))
                    val result = social.deleteDirectMessage("991")
                    assertFalse(body, result.success)
                    assertFalse(body, result.sessionChallenge)
                    if (reason != null) assertEquals(body, reason, result.reason)
                }
                assertEquals(receipts.size, server.requestCount)
            }
        }

    @Test
    fun webImDeleteAcceptsConsistentIdsOrExplicitSuccessWithoutIds() =
        runBlocking {
            MockWebServer().use { server ->
                val social = SocialRepository(WeiboAjaxClient.forOnlineLoopbackTest(server.localOrigin, session))
                for (body in listOf(
                    """{"id":991,"result":true}""",
                    """{"ok":1,"result":true}""",
                    """{"idstr":"991","data":{"id":991,"mid":"991"}}""",
                    """{"id":null,"data":{"mid":"991"}}""",
                )) {
                    server.enqueue(MockResponse().setBody(body))
                    assertTrue(body, social.deleteDirectMessage("991").success)
                }
            }
        }

    @Test
    fun threadDeleteRequiresAnExplicitFlagEvenWhenIdMatchesPeer() =
        runBlocking {
            MockWebServer().use { server ->
                val social = SocialRepository(WeiboAjaxClient.forOnlineLoopbackTest(server.localOrigin, session))
                for (body in listOf("""{"id":992}""", """{"id":6005}""", """{"ok":1,"result":{"id":6005}}""")) {
                    server.enqueue(MockResponse().setBody(body))
                    val result = social.deleteDirectMessageThread("6005")
                    assertFalse(body, result.success)
                    assertEquals(DELETE_RESULT_UNCONFIRMED, result.reason)
                }
            }
        }

    @Test
    fun rejectedGroupCannotBeConfirmedByItsIdAndName() =
        runBlocking {
            MockWebServer().use { server ->
                val social = SocialRepository(WeiboAjaxClient(server.localOrigin, allowLoopback = true))
                for (body in listOf(
                    """{"ok":1,"data":{"success":false,"gid":"456","name":"example"}}""",
                    """{"ok":1,"group":{"ok":0},"data":{"gid":"456","name":"example"}}""",
                    """{"ok":1,"group":{"result":{"success":false}},"data":{"gid":"456","name":"example"}}""",
                    """{"ok":1,"group":{"result":{"result":{"result":{"result":{"result":{"ok":0}}}}}},""" +
                        """"data":{"gid":"456","name":"example"}}""",
                    """{"ok":1,"data":{"result":{"success":false},"gid":"456","name":"example"}}""",
                    """{"ok":1,"data":{"group":{"result":{"ok":0},"gid":"456","name":"example"}}}""",
                    """{"ok":1,"data":{"group":{"errno":12,"gid":"456","name":"example"}}}""",
                )) {
                    server.enqueue(MockResponse().setBody(body))
                    assertTrue(body, social.createFriendGroup("example") is WeiboResult.Failure)
                }
                val valid = """{"ok":1,"data":{"group":{"result":{"id":"1"},"gid":"456","name":"example"}}}"""
                server.enqueue(MockResponse().setBody(valid))
                assertEquals("456", social.createFriendGroup("example").value().id)
            }
        }

    @Test
    fun sentMessagesRejectContradictoryEnvelopeReceiptsAlongsideData() {
        val payloads = SocialPayloads(null)
        for (key in listOf("message", "direct_message")) {
            val body = """{"ok":1,"$key":{"result":{"id":"1"}},"data":{"id":"42"}}"""
            assertFalse(body, payloads.sentMessage(WeiboJson.parseToJsonElement(body)).success)
        }
    }

    @Test
    fun webImDeleteChallengesBlockSubsequentRequests() =
        runBlocking {
            for (status in listOf(HTTP_FORBIDDEN, HTTP_REQ_TOO_LONG)) {
                MockWebServer().use { server ->
                    server.enqueue(MockResponse().setResponseCode(status))
                    server.enqueue(MockResponse().setBody("""{"ok":1}"""))
                    val api = WeiboAjaxClient.forOnlineLoopbackTest(server.localOrigin, session)
                    val social = SocialRepository(api)
                    val result = social.deleteDirectMessage("991")
                    assertFalse(result.success)
                    assertTrue(result.sessionChallenge)
                    val challenge = requireNotNull(api.sessionChallenge.value)
                    assertEquals(status, challenge.status)
                    val blocked = social.deleteDirectMessageThread("6005")
                    assertFalse(blocked.success)
                    assertTrue(blocked.sessionChallenge)
                    assertEquals(challenge, api.hotSearch())
                    assertEquals(1, server.requestCount)
                }
            }
        }

    @Test
    fun onlineTestTransportRejectsExternalHostsOnEitherRoute() {
        val external = "https://evil.example/"
        val local = "http://127.0.0.1/"
        assertThrows(IllegalArgumentException::class.java) {
            WeiboAjaxClient.forOnlineLoopbackTest(external, session, local)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WeiboAjaxClient.forOnlineLoopbackTest(local, session, external)
        }
    }

    private fun <T> WeiboResult<T>.value(): T = (this as WeiboResult.Success).value
}
