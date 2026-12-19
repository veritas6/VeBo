package com.weiboreopen.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WeiboStatusLinksTest {
    @Test
    fun extractsStatusIdsFromSupportedWeiboUrlsAndSchemes() {
        assertEquals("5123456789012345", extractWeiboStatusId("https://m.weibo.cn/detail/5123456789012345"))
        assertEquals("Q2abc123D", extractWeiboStatusId("https://m.weibo.cn/status/Q2abc123D?jumpfrom=weibocom"))
        assertEquals("Q2abc123D", extractWeiboStatusId("https://weibo.com/1401527553/Q2abc123D?refer_flag=100103"))
        assertEquals("5123456789012345", extractWeiboStatusId("https://www.weibo.com/detail/5123456789012345/"))
        assertEquals("Q2abc123D", extractWeiboStatusId("http://weibo.cn/status/Q2abc123D"))
        val shareWithQuery =
            "https://share.api.weibo.cn/share/123456,5123456789012345.html?weibo_id=5123456789012345"
        assertEquals("5123456789012345", extractWeiboStatusId(shareWithQuery))
        assertEquals(
            "5123456789012345",
            extractWeiboStatusId("https://share.api.weibo.cn/share/123456,5123456789012345.html"),
        )
        assertEquals("Q2abc123D", extractWeiboStatusId("sinaweibo://detail?mblogid=Q2abc123D"))
        assertEquals("5123456789012345", extractWeiboStatusId("sinaweibo://detail/?mid=5123456789012345"))
        assertEquals("8902", extractWeiboStatusId("sinaweibo://status?id=8902"))
        assertEquals(
            "Q2abc123D",
            extractWeiboStatusId("https://weibo.cn/sinaurl?u=https%3A%2F%2Fweibo.com%2F1401527553%2FQ2abc123D"),
        )
    }

    @Test
    fun rejectsNonStatusUrlsAndUnsafeInputs() {
        val rejected =
            listOf(
                "https://weibo.com/ttarticle/p/show?id=230940123456",
                "https://m.weibo.cn/p/230940123456",
                "https://weibo.com/u/1401527553",
                "https://weibo.com/1401527553/profile",
                "https://weibo.com/1401527553/follow",
                "https://weibo.com/1401527553/fans",
                "https://weibo.com/1401527553/home",
                "https://weibo.com/messages",
                "https://video.weibo.com/show?fid=1034:123456",
                "https://example.com/detail/5123456789012345",
                "https://user:pass@weibo.com/detail/5123456789012345",
                "https://weibo.com:8443/detail/5123456789012345",
                "https://weibo.com/1401527553/Q2abc123D/extra",
                "sinaweibo://article?object_id=1022:2309405245001",
            )
        rejected.forEach { url ->
            assertNull("Expected null for $url", extractWeiboStatusId(url))
        }
    }

    @Test
    fun urlStructWithSinaweiboDetailSchemeRecoversCanonicalStatusUrl() {
        val raw =
            """
            {
              "id": 9001,
              "mblogid": "RepostOuter",
              "user": {"id": 1001, "screen_name": "转发博主"},
              "text_raw": "http://t.cn/AXTomb",
              "url_struct": [
                {
                  "url_title": "微博正文",
                  "short_url": "http://t.cn/AXTomb",
                  "long_url": "http://t.cn/AXTomb",
                  "ori_url": "sinaweibo://detail?mblogid=TombPost1",
                  "url_type": 0
                }
              ]
            }
            """.trimIndent()
        val post = requireNotNull(WeiboPayloads().status(Json.parseToJsonElement(raw)))
        val card = post.urlCards.single()
        assertEquals("微博正文", card.title)
        assertEquals("https://m.weibo.cn/detail/TombPost1", card.url)
        val spans = runBlocking { RichText.parse(post.text, emptyMap(), post.textIsRaw) }
        val visible = spans.previewDisplaySpans(post.article, post.linkPreview, post.urlCards)
        val accent = visible.filterIsInstance<TextSpan.Accent>().single()
        assertEquals("微博正文 ↗", accent.text)
        assertEquals("https://m.weibo.cn/detail/TombPost1", accent.target)
    }

    @Test
    fun shortLinkResolverFollowsCookielessRedirectsCachesResultAndStopsOnExternalOrChallenge() {
        MockWebServer().use { server ->
            val recorded = mutableListOf<RecordedRequest>()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        recorded.add(request)
                        return when (request.path) {
                            "/t.cn/AXStatus" ->
                                MockResponse()
                                    .setResponseCode(302)
                                    .addHeader("Location", "https://m.weibo.cn/status/5123456789012345")
                            "/t.cn/AXScheme" ->
                                MockResponse()
                                    .setResponseCode(302)
                                    .addHeader("Location", "sinaweibo://detail?mblogid=TombPost1")
                            "/t.cn/AXTwoHop" ->
                                MockResponse()
                                    .setResponseCode(302)
                                    .addHeader("Location", "/hop/next")
                            "/hop/next" ->
                                MockResponse()
                                    .setResponseCode(302)
                                    .addHeader("Location", "https://weibo.com/1401527553/Q2abc123D")
                            "/t.cn/AXExternal" ->
                                MockResponse()
                                    .setResponseCode(302)
                                    .addHeader("Location", "https://example.org/news/42")
                            "/t.cn/AXChallenge" ->
                                MockResponse()
                                    .setResponseCode(302)
                                    .addHeader("Location", "/passport/login")
                            "/t.cn/AXPlain" -> MockResponse().setResponseCode(200).setBody("ok")
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }
            val origin = server.url("/").toString().trimEnd('/')
            val resolver = WeiboShortLinkResolver(loopbackOrigin = origin)

            assertTrue(isWeiboShortLink("$origin/t.cn/AXStatus", origin))
            assertFalse(isWeiboShortLink("https://t.cn/AXStatus", origin))
            assertTrue(isWeiboShortLink("https://t.cn/AXStatus", null))

            runBlocking {
                assertEquals("5123456789012345", resolver.resolveStatusId("$origin/t.cn/AXStatus"))
                // Cached second call should not hit network again.
                assertEquals("5123456789012345", resolver.resolveStatusId("$origin/t.cn/AXStatus"))
                assertEquals("TombPost1", resolver.resolveStatusId("$origin/t.cn/AXScheme"))
                assertEquals("Q2abc123D", resolver.resolveStatusId("$origin/t.cn/AXTwoHop"))
                assertNull(resolver.resolveStatusId("$origin/t.cn/AXExternal"))
                assertNull(resolver.resolveStatusId("$origin/t.cn/AXExternal"))
                assertNull(resolver.resolveStatusId("$origin/t.cn/AXChallenge"))
                assertNull(resolver.resolveStatusId("$origin/t.cn/AXPlain"))
            }

            assertEquals(
                listOf(
                    "/t.cn/AXStatus",
                    "/t.cn/AXScheme",
                    "/t.cn/AXTwoHop",
                    "/hop/next",
                    "/t.cn/AXExternal",
                    "/t.cn/AXChallenge",
                    "/t.cn/AXPlain",
                ),
                recorded.map { it.path },
            )
            recorded.forEach { request ->
                assertNull("Short-link probe must never send Cookie", request.getHeader("Cookie"))
                assertNull("Short-link probe must never send X-XSRF-TOKEN", request.getHeader("X-XSRF-TOKEN"))
            }
        }
    }
}
