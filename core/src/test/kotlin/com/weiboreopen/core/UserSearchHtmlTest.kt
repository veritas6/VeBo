package com.weiboreopen.core

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UserSearchHtmlTest {
    @Test
    fun searchDistinguishesFollowerCountsFromOtherStatsAndMissingData() {
        val stats =
            listOf(
                "<p>关注 80 <span>粉丝：<a>12.3万</a></span> 微博 88</p>",
                "<p><a href='/u/102/fans'>1,234</a> 粉丝</p>",
                "<p>粉丝&nbsp;<strong>0</strong></p>",
                "<p>粉丝 暂无 微博 32</p>",
                "<div class='info'><span>粉丝</span><b>1.02亿</b></div>",
                "<p>简介：粉丝 42</p>",
                "<div class='desc'><span>粉丝 666</span></div>",
                "<div>粉丝数：<em>3，456</em></div>",
            )
        val html =
            stats
                .mapIndexed { index, stat ->
                    """<div class="card-user-b" data-uid="${101 + index}"><a class="name">粉丝 99</a>$stat</div>"""
                }.joinToString("")
        val users = SocialPayloads(null).users(requireNotNull(UserSearchHtml.parse(html))).users
        assertEquals(listOf(123000L, 1234L, 0L, null, 102000000L, null, null, 3456L), users.map { it.followersCount })
    }

    private fun MockWebServer.repository(): SocialRepository {
        val session = Session("fixture=local", "local", DESKTOP_USER_AGENT, 1, true)
        return SocialRepository(WeiboAjaxClient.forOnlineLoopbackTest(localOrigin, session))
    }

    @Test
    fun publicSearchUsesUserPageAndStopsOnChallenge() =
        runBlocking {
            MockWebServer().use { server ->
                val card = """<div class="card-user-b"><a href="/u/101" class="name">星空</a><b>关注</b></div>"""
                server.enqueue(MockResponse().setBody(card))
                server.enqueue(MockResponse().setResponseCode(403))
                val repository = server.repository()
                val first = repository.searchUsers("星 & 空") as WeiboResult.Success
                val user = first.value.users.single()
                assertEquals(false, user.following)
                val request = requireNotNull(server.takeRequest().requestUrl)
                assertEquals("/user", request.encodedPath)
                assertEquals("星 & 空", request.queryParameter("q"))
                val next = repository.searchUsers("星 & 空", 2) as WeiboResult.Failure
                assertTrue(next.result is ApiResult.SessionChallenge)
                assertEquals("2", server.takeRequest().requestUrl?.queryParameter("page"))
                assertTrue(repository.searchUsers("星") is WeiboResult.Failure)
                assertEquals(2, server.requestCount)
            }
        }

    @Test
    fun unknownMarkupCanResolveAnExactPublicNickname() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setBody("""<div class="card-user-b">未知结构</div>"""))
                val body = """{"ok":1,"data":{"user":{"id":"101","screen_name":"星空","following":false}}}"""
                server.enqueue(MockResponse().setBody(body))
                val result = server.repository().searchUsers("@星空") as WeiboResult.Success
                val user = result.value.users.single()
                assertEquals("星空", user.name)
                assertEquals("/user", server.takeRequest().requestUrl?.encodedPath)
                val lookup = requireNotNull(server.takeRequest().requestUrl)
                assertEquals("/ajax/profile/info", lookup.encodedPath)
                assertEquals("星空", lookup.queryParameter("screen_name"))
            }
        }

    @Test
    fun mixedRelationshipsAndHighlightedNamesSurviveUserSearch() {
        val html =
            """
            <div class="card card-user-b"><a href="//weibo.com/u/101"><img src="//tvax1.sinaimg.cn/a.jpg"></a>
            <a class="name"><em>星</em>空</a><a action-type="follow" action-data="uid=101">关注</a></div>
            <div class="card card-user-b"><a class="name" href="/u/102">星河</a><span>已关注</span></div>
            <div class="card card-user-b"><a class="name" href="/u/102">星河</a></div>
            <div class="card card-user-b"><a class="name" href="//weibo.com/alias">星光</a>
            <span usercard="id=103"></span></div>
            """.trimIndent()
        val page = SocialPayloads(null).users(requireNotNull(UserSearchHtml.parse(html)))
        assertEquals(listOf("101", "102", "103"), page.users.map { it.id })
        assertEquals("星空", page.users.first().name)
        assertEquals("https://tvax1.sinaimg.cn/a.jpg", page.users.first().avatar)
        assertEquals(listOf(false, true, null), page.users.map { it.following })
    }

    @Test
    fun unrecognizedMarkupIsNotAnEmptyResult() {
        assertNull(UserSearchHtml.parse("<div>未知页面</div>"))
        assertNull(UserSearchHtml.parse("""<div class="card-user-b">缺少用户资料</div>"""))
        val empty = requireNotNull(UserSearchHtml.parse("""<div class="card-no-result">未找到相关用户</div>"""))
        assertEquals(emptyList<UserProfile>(), SocialPayloads(null).users(empty).users)
    }
}
