package com.weiboreopen.core

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchSessionTest {
    private val shell =
        """<title>登录验证 - 微博搜索</title><script>var isLogin = true</script>""" +
            """<nav><h2>登录</h2><a href="//passport.weibo.com">登录</a></nav>"""
    private val empty = """<div class="card-no-result">暂无结果</div>"""
    private val card = """<div class="card-user-b" data-uid="101"><a class="name">登录验证</a></div>"""

    private fun MockWebServer.client(): WeiboAjaxClient {
        val session = Session("fixture=local", "local", DESKTOP_USER_AGENT, 1, true)
        return WeiboAjaxClient.forOnlineLoopbackTest(localOrigin, session)
    }

    private fun ok() = MockResponse().setBody("""{"ok":1}""")

    @Test
    fun userPagePreservesIdentityPaginationAndSession() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody(shell + card + """<a class="next" href="/user?page=2">下一页</a>"""))
                server.enqueue(ok())
                val api = server.client()
                val result = SocialRepository(api).searchUsers("登录验证") as WeiboResult.Success
                assertEquals(
                    "101",
                    result.value.users
                        .single()
                        .id,
                )
                assertEquals(2, result.value.nextPage)
                assertNull(api.sessionChallenge.value)
                assertTrue(api.hotSearch() is ApiResult.Success)
                assertEquals(2, server.requestCount)
            }
        }

    @Test
    fun primaryPostSearchHtmlShellDoesNotBlockUserSearch() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody(shell))
                server.enqueue(MockResponse().setBody(empty))
                server.enqueue(MockResponse().setBody(card))
                val api = server.client()
                assertTrue(api.search("测试") is ApiResult.Success)
                assertTrue(SocialRepository(api).searchUsers("测试") is WeiboResult.Success)
                assertNull(api.sessionChallenge.value)
                assertEquals(3, server.requestCount)
            }
        }

    @Test
    fun bothEmptyPagesKeepMainSiteAvailable() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody(shell + empty))
                server.enqueue(ok())
                server.enqueue(MockResponse().setBody(shell + empty))
                server.enqueue(ok())
                val api = server.client()
                val users = SocialRepository(api).searchUsers("登录") as WeiboResult.Success
                assertTrue(users.value.users.isEmpty())
                val posts = api.search("验证") as ApiResult.Success
                assertTrue(WeiboPayloads().search(posts.payload).posts.isEmpty())
                assertNull(api.sessionChallenge.value)
                assertTrue(api.hotSearch() is ApiResult.Success)
                assertEquals(4, server.requestCount)
            }
        }

    @Test
    fun challengeOverridesResultMarkersAndStopsFallback() =
        runBlocking {
            val pages =
                listOf(
                    "<title>安全验证</title><!-- feed_list_item -->",
                    "<form action='/login'></form>$card",
                    "请先登录",
                    "<title>Sina Visitor System</title>$card",
                    "<meta http-equiv='refresh' content='0; URL=https://passport.weibo.com/'>$card",
                )
            for (body in pages) {
                MockWebServer().use { server ->
                    server.enqueue(MockResponse().setBody(body))
                    server.enqueue(ok())
                    val api = server.client()
                    val result = SocialRepository(api).searchUsers("星") as WeiboResult.Failure
                    assertTrue(result.result is ApiResult.SessionChallenge)
                    assertEquals(result.result, api.hotSearch())
                    assertEquals(1, server.requestCount)
                }
            }
        }

    @Test
    fun unknownPagesAndUnrelatedRedirectsFailLocally() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody("<script>isLogin=true</script><div>未知页面</div>"))
                server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/notlogin/help"))
                server.enqueue(ok())
                server.enqueue(MockResponse().setBody("<!-- card-no-result -->未知页面"))
                server.enqueue(ok())
                server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://passport.weibo.com/"))
                val api = server.client()
                val repository = SocialRepository(api)
                repeat(2) {
                    assertTrue(repository.searchUsers("星") is WeiboResult.Failure)
                    assertNull(api.sessionChallenge.value)
                    assertEquals(it + 1, server.requestCount)
                }
                assertTrue(api.search("星") is ApiResult.Failure)
                assertTrue(api.hotSearch() is ApiResult.Success)
                assertTrue(repository.searchUsers("星") is WeiboResult.Failure)
                assertTrue(api.hotSearch() is ApiResult.SessionChallenge)
                assertEquals(6, server.requestCount)
            }
        }

    @Test
    fun searchCannotExpireMainSession() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody(empty).setHeader("Set-Cookie", "XSRF-TOKEN=; Max-Age=0; Path=/"))
                server.enqueue(ok())
                val api = server.client()
                assertTrue(SocialRepository(api).searchUsers("星") is WeiboResult.Success)
                assertTrue(api.hotSearch() is ApiResult.Success)
                assertNull(api.sessionChallenge.value)
            }
        }

    @Test
    fun onlyFirstPageCanResolveAnExactNickname() =
        runBlocking {
            MockWebServer().use { server ->
                val damaged = """<div class="card-user-b">缺少用户资料</div>"""
                val other = """{"ok":1,"data":{"user":{"id":"102","screen_name":"星河"}}}"""
                server.enqueue(MockResponse().setBody(damaged))
                server.enqueue(MockResponse().setBody(other))
                server.enqueue(MockResponse().setBody(damaged))
                server.enqueue(ok())
                val repository = SocialRepository(server.client())
                assertTrue(repository.searchUsers("@星空") is WeiboResult.Failure)
                assertEquals(2, server.requestCount)
                assertTrue(repository.searchUsers("@星空", 2) is WeiboResult.Failure)
                assertEquals(3, server.requestCount)
            }
        }

    @Test
    fun damagedCardCannotBorrowFooterIdentity() {
        val broken = """<div class="card-user"><a class="name">星</a></div><footer><a href="/u/102">河</a></footer>"""
        assertNull(UserSearchHtml.parse(broken))
    }
}
