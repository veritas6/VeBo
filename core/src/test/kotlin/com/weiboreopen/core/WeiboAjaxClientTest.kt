package com.weiboreopen.core

import kotlinx.coroutines.runBlocking
import okhttp3.Cookie
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection.HTTP_MOVED_TEMP

class WeiboAjaxClientTest {
    @Test
    fun `message lists distinguish protocol errors from a successful empty inbox`() =
        runBlocking {
            MockWebServer().use { server ->
                val api = WeiboAjaxClient(server.loopback(), allowLoopback = true)
                val failures =
                    listOf(
                        Triple(404, "not found", FailureStage.Http),
                        Triple(200, """{"ok":0,"msg":"synthetic refusal"}""", FailureStage.Business),
                        Triple(200, "not json", FailureStage.Response),
                        Triple(200, """{"ok":1,"data":{}}""", FailureStage.Schema),
                        Triple(200, """{"ok":1,"data":{"contacts":[{}]}}""", FailureStage.Schema),
                    )
                for ((status, body, stage) in failures) {
                    server.enqueue(MockResponse().setResponseCode(status).setBody(body))
                    val failure = api.directMessageThreads() as WeiboResult.Failure
                    assertEquals(stage, (failure.result as ApiResult.Failure).stage)
                    assertEquals(status, failure.result.status)
                }
                server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"contacts":[]}}"""))
                assertEquals(WeiboResult.Success(emptyList<DirectMessageThread>()), api.directMessageThreads())
                server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"messages":[{"id":"1"}]}}"""))
                val historyFailure = api.directMessageHistory("501") as WeiboResult.Failure
                assertEquals(FailureStage.Schema, (historyFailure.result as ApiResult.Failure).stage)
                server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"messages":[]}}"""))
                assertEquals(WeiboResult.Success(emptyList<DirectMessageEntry>()), api.directMessageHistory("501"))
                server.enqueue(MockResponse().setResponseCode(403))
                val challenge = api.directMessageThreads()
                assertTrue((challenge as WeiboResult.Failure).result is ApiResult.SessionChallenge)
                assertEquals(challenge, api.directMessageThreads())
                assertEquals(9, server.requestCount)
            }
        }

    @Test
    fun `loopback request carries query and ordinary headers without real session data`() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody("{\"ok\":1}"))
                val sample = Session("sample=test", "sample", "test", 0L, true)
                val api = WeiboAjaxClient(server.loopback(), sample, allowLoopback = true)
                val result = api.friends(maxId = "50", sinceId = "15", count = 5)
                assertTrue(result is ApiResult.Success)
                val request = server.takeRequest()
                assertEquals("max_id=50&since_id=15&count=5", request.requestUrl?.query)
                assertNull(request.getHeader("Cookie"))
                assertEquals("XMLHttpRequest", request.getHeader("X-Requested-With"))
            }
        }

    @Test
    fun `official verification redirects and pages stop probing without following redirects`() =
        runBlocking {
            MockWebServer().use { server ->
                val challenges =
                    listOf(
                        redirect("https://passport.weibo.com/sso/signin"),
                        redirect("https://security.weibo.com/verify"),
                        redirect("https://security.weibo.com/"),
                        redirect("/verify"),
                        redirect("/verification/start"),
                        redirect("/challenge?from=profile"),
                        redirect("/login"),
                        MockResponse().setBody("<html>Security verification required</html>"),
                        MockResponse().setBody("<html>Verify your identity</html>"),
                        MockResponse().setBody("<html>security.weibo.com</html>"),
                        MockResponse().setBody("""{"ok":1,"data":{"ok":-100}}"""),
                    )
                for ((index, response) in challenges.withIndex()) {
                    server.enqueue(response)
                    val api = WeiboAjaxClient(server.loopback(), allowLoopback = true)
                    val result = api.friends()
                    assertTrue("challenge case $index", result is ApiResult.SessionChallenge)
                    assertEquals(result, api.sessionChallenge.value)
                    assertEquals(result, api.groups())
                    assertEquals(index + 1, server.requestCount)
                }
            }
        }

    @Test
    fun `ordinary redirect and malformed response leave the next request available`() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(redirect("/statuses/123"))
                server.enqueue(MockResponse().setBody("not json"))
                server.enqueue(MockResponse().setBody("""{"ok":1}"""))
                val api = WeiboAjaxClient(server.loopback(), allowLoopback = true)
                assertEquals(FailureStage.Http, (api.friends() as ApiResult.Failure).stage)
                assertEquals(FailureStage.Response, (api.friends() as ApiResult.Failure).stage)
                assertNull(api.sessionChallenge.value)
                assertTrue(api.groups() is ApiResult.Success)
            }
        }

    private fun redirect(location: String) =
        MockResponse().setResponseCode(HTTP_MOVED_TEMP).addHeader("Location", location)

    @Test
    fun `json authentication refusal keeps HTTP status and stops later calls`() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody("{\"ok\":0,\"msg\":\"请重新登录\"}"))
                val api = WeiboAjaxClient(server.loopback(), allowLoopback = true)
                val result = api.emoji()
                assertTrue(result is ApiResult.SessionChallenge)
                assertEquals(200, result.status)
                assertEquals(result, api.groups())
                assertEquals(1, server.requestCount)
            }
        }

    @Test
    fun `write sends a JSON object with a string id`() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody("{\"ok\":1}"))
                val api = WeiboAjaxClient(server.loopback(), allowLoopback = true)
                assertTrue(api.write("1005", WriteAction.Favorite, enabled = true) is ApiResult.Success)
                val request = server.takeRequest()
                assertEquals("POST", request.method)
                assertEquals("/ajax/statuses/createFavorites", request.path)
                assertEquals("application/json; charset=UTF-8", request.getHeader("Content-Type"))
                assertEquals("{\"id\":\"1005\"}", request.body.readUtf8())
            }
        }

    @Test
    fun `business refusal keeps its code and leaves later requests available`() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody("{\"ok\":0,\"error_code\":10014,\"msg\":\"接口权限受限\"}"))
                server.enqueue(MockResponse().setBody("{\"ok\":0,\"errno\":999,\"message\":\"操作失败\"}"))
                server.enqueue(MockResponse().setBody("{\"ok\":1}"))
                val api = WeiboAjaxClient(server.loopback(), allowLoopback = true)
                val permission = api.write("1005", WriteAction.Like, enabled = true) as ApiResult.Failure
                assertEquals("ok=0 code=10014 接口权限受限", permission.reason)
                val refusal = api.show("sample") as ApiResult.Failure
                assertEquals("ok=0 code=999 操作失败", refusal.reason)
                assertTrue(api.emoji() is ApiResult.Success)
                assertEquals(3, server.requestCount)
            }
        }

    @Test
    fun `comments and group feeds send the Ajax query parameters`() =
        runBlocking {
            MockWebServer().use { server ->
                repeat(4) { server.enqueue(MockResponse().setBody("{\"ok\":1}")) }
                val api = WeiboAjaxClient(server.loopback(), allowLoopback = true)
                api.groups()
                api.group("501", maxId = "12")
                api.comments("1005", "21")
                api.comments("1005", "21", replyTo = "301", maxId = "45")
                assertEquals("is_new_segment=1&fetch_hot=1", server.takeRequest().requestUrl?.query)
                val groupQuery = server.takeRequest().requestUrl?.query
                assertEquals("list_id=501&refresh=4&fast_refresh=1&count=25&max_id=12", groupQuery)
                val params = "uid=21&flow=0&is_reload=1&is_show_bulletin=2&is_mix=0&count=20"
                assertEquals("id=1005&$params&fetch_level=0", server.takeRequest().requestUrl?.query)
                assertEquals("id=301&$params&fetch_level=1&max_id=45", server.takeRequest().requestUrl?.query)
            }
        }

    @Test
    fun `rotated session retains login values and decodes the new token for the header`() {
        val tokenName = "XSRF-TOKEN"
        val sessionName = "WBPSESS"
        val original = Session("sample=example; $tokenName=previous", "previous", "test", 0L, true)
        val refreshed =
            original.withRefreshedCookies(
                listOf(
                    responseCookie(tokenName, "rotated%2Bsample+"),
                    responseCookie(sessionName, "sample"),
                    responseCookie("other", "omitted"),
                ),
            )
        assertEquals("sample=example; $tokenName=rotated%2Bsample+; $sessionName=sample", refreshed.cookieHeader)
        assertEquals("rotated+sample+", refreshed.xsrfToken)
        assertTrue(refreshed.loggedIn)
    }

    @Test
    fun `read probe requests the custom friends feed and the channel feed`() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody("{\"ok\":1}"))
                server.enqueue(
                    MockResponse().setBody(
                        """{"ok":1,"data":{"groups":[{"group":[
                            {"gid":"501","title":"全部关注","type":1},
                            {"gid":"509","title":"特别关注","type":"9"},
                            {"gid":"520","title":"自定义分组","type":20},
                            {"gid":"588","title":"发现频道","type":8888,"containerid":"general-588"}
                        ]}]}}""",
                    ),
                )
                server.enqueue(MockResponse().setBody("""{"ok":1,"statuses":[{"id":101}]}"""))
                server.enqueue(MockResponse().setBody("""{"ok":1,"statuses":[{"id":102},{"id":103}]}"""))
                server.enqueue(
                    MockResponse().setBody(
                        """{"ok":1,"data":{"emoticon":{"common":[
                            {"phrase":"[微笑]","url":"http://face.t.sinajs.cn/a.png"}
                        ]}}}""",
                    ),
                )
                val api = WeiboAjaxClient(server.loopback(), allowLoopback = true)
                val results = mutableListOf<ProbeResult>()
                val report = ProbeRunner(api, WeiboPayloads(), results::add).read()
                repeat(2) { server.takeRequest() }
                assertEquals(
                    "/ajax/feed/friendstimeline?list_id=520&refresh=4&count=25",
                    server.takeRequest().path,
                )
                assertEquals(
                    "/ajax/feed/hottimeline?group_id=588&containerid=general-588" +
                        "&extparam=discover%7Cnew_feed&refresh=4&count=25",
                    server.takeRequest().path,
                )
                assertEquals("/ajax/statuses/config", server.takeRequest().path)
                assertTrue(results.single { it.endpoint == "friendstimeline · 好友分组" }.detail.startsWith("1 条"))
                assertTrue(results.single { it.endpoint == "hottimeline · 频道" }.detail.startsWith("2 条"))
                assertEquals("https://face.t.sinajs.cn/a.png", report.emojis["[微笑]"]?.url)
            }
        }

    @Test
    fun `group timelines prefer known paths and route real Weibo groups by gid prefix`() =
        runBlocking {
            MockWebServer().use { server ->
                repeat(6) { server.enqueue(MockResponse().setBody("{\"ok\":1}")) }
                val api = WeiboAjaxClient(server.loopback(), allowLoopback = true)
                api.groupTimeline(FeedGroup("20", "好友", "20", "/ajax/feed/groupstimeline"), maxId = "12")
                api.groupTimeline(FeedGroup("110019999", "原创", "20", "/ajax/feed/groupstimeline"))
                api.groupTimeline(FeedGroup("100091234567890", "互相关注", "9", "/ajax/feed/friendstimeline"))
                api.groupTimeline(FeedGroup("4987654321", "自建分组", "20", "/ajax/feed/friendstimeline"))
                api.groupTimeline(FeedGroup("100011234567890", "全部关注", "1", "/ajax/feed/groupstimeline"))
                api.groupTimeline(FeedGroup("88", "频道", "8888", "https://example.com/", "container"))
                assertEquals(
                    "/ajax/feed/groupstimeline?list_id=20&refresh=4&fast_refresh=1&count=25&max_id=12",
                    server.takeRequest().path,
                )
                assertEquals(
                    "/ajax/feed/friendstimeline?list_id=110019999&fid=110019999&refresh=4&count=25",
                    server.takeRequest().path,
                )
                assertEquals(
                    "/ajax/feed/groupstimeline?list_id=100091234567890&refresh=4&fast_refresh=1&count=25",
                    server.takeRequest().path,
                )
                assertEquals(
                    "/ajax/feed/groupstimeline?list_id=4987654321&refresh=4&fast_refresh=1&count=25",
                    server.takeRequest().path,
                )
                assertEquals(
                    "/ajax/feed/friendstimeline?list_id=100011234567890&refresh=4&count=25",
                    server.takeRequest().path,
                )
                assertEquals(
                    "/ajax/feed/hottimeline?group_id=88&containerid=container" +
                        "&extparam=discover%7Cnew_feed&refresh=4&count=25",
                    server.takeRequest().path,
                )
            }
        }

    @Test
    fun `channel pagination uses the same channel identifiers and max id`() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody("""{"ok":1,"statuses":[]}"""))
                val api = WeiboAjaxClient(server.loopback(), allowLoopback = true)
                val channel = FeedGroup("88", "频道", "8888", "/ajax/feed/groupstimeline", "container")
                assertTrue(api.groupTimeline(channel, maxId = "24") is ApiResult.Success)
                val request = server.takeRequest()
                assertEquals("GET", request.method)
                assertEquals("/ajax/feed/hottimeline", request.requestUrl?.encodedPath)
                assertEquals("88", request.requestUrl?.queryParameter("group_id"))
                assertEquals("container", request.requestUrl?.queryParameter("containerid"))
                assertEquals("discover|new_feed", request.requestUrl?.queryParameter("extparam"))
                assertEquals("24", request.requestUrl?.queryParameter("max_id"))
                assertNull(request.requestUrl?.queryParameter("list_id"))
            }
        }

    @Test
    fun `friend probe tries the alternate route once after an HTTP failure`() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody("{\"ok\":1}"))
                server.enqueue(
                    MockResponse().setBody(
                        """{"ok":1,"data":[{"gid":"520","title":"好友","type":20,"apipath":"feed/groupstimeline"}]}""",
                    ),
                )
                server.enqueue(MockResponse().setResponseCode(400).setBody("{\"ok\":0}"))
                server.enqueue(MockResponse().setBody("""{"ok":1,"statuses":[{"id":101}]}"""))
                server.enqueue(MockResponse().setBody("{\"ok\":1}"))
                val api = WeiboAjaxClient(server.loopback(), allowLoopback = true)
                val results = mutableListOf<ProbeResult>()
                val report = ProbeRunner(api, WeiboPayloads(), results::add).read()
                assertEquals(5, server.requestCount)
                repeat(2) { server.takeRequest() }
                assertEquals("/ajax/feed/friendstimeline?list_id=520&refresh=4&count=25", server.takeRequest().path)
                assertEquals(
                    "/ajax/feed/groupstimeline?list_id=520&refresh=4&fast_refresh=1&count=25",
                    server.takeRequest().path,
                )
                assertEquals("/ajax/statuses/config", server.takeRequest().path)
                assertEquals(400, results.single { it.endpoint == "friendstimeline · 好友分组" }.status)
                assertEquals(200, results.single { it.endpoint == "groupstimeline · 好友分组备用" }.status)
                assertEquals(ProbeState.Skipped, results.single { it.endpoint == "hottimeline · 频道" }.state)
                assertTrue("friend-group" in report.sanitizedCaptures())
            }
        }

    @Test
    fun `initial challenge carried from uid probe blocks all subsequent automatic requests`() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setResponseCode(403).setBody("{\"ok\":0}"))
                val probeClient = WeiboAjaxClient(server.loopback(), allowLoopback = true)
                val probe = probeClient.currentUserId() as WeiboResult.Failure
                val challenge = probe.result as ApiResult.SessionChallenge
                assertEquals(403, challenge.status)
                assertEquals(1, server.requestCount)

                val rebuilt =
                    WeiboAjaxClient(
                        server.loopback(),
                        allowLoopback = true,
                        initialChallenge = challenge,
                    )
                assertEquals(challenge, rebuilt.sessionChallenge.value)
                assertEquals(challenge, rebuilt.emoji())
                assertEquals(WeiboResult.Failure(challenge), rebuilt.unreadSummary())
                assertEquals(challenge, rebuilt.friends())
                assertEquals(1, server.requestCount)
            }
        }

    private fun responseCookie(
        name: String,
        value: String,
    ): Cookie =
        Cookie
            .Builder()
            .hostOnlyDomain("weibo.com")
            .name(name)
            .value(value)
            .build()

    private fun MockWebServer.loopback(): String = "http://127.0.0.1:$port"
}
