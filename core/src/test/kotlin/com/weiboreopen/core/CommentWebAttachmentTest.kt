package com.weiboreopen.core

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test

class CommentWebAttachmentTest {
    @Test
    fun commentLikesUseObjectIdentityAndRespectRejection() =
        runBlocking {
            MockWebServer().use { server ->
                val api = WeiboAjaxClient(server.url("/").toString(), allowLoopback = true)
                for (enabled in listOf(true, false)) {
                    server.enqueue(MockResponse().setBody(if (enabled) """{"ok":1}""" else """{"ok":0}"""))
                    assertEquals(enabled, api.setCommentLike("12345", enabled).success)
                    val request = server.takeRequest()
                    val action = if (enabled) "updateLike" else "destroyLike"
                    assertEquals("/ajax/statuses/$action", request.path)
                    assertEquals("POST", request.method)
                    assertEquals("""{"object_id":"12345","object_type":"comment"}""", request.body.readUtf8())
                }
                assertEquals(2, server.requestCount)
            }
        }

    @Test
    fun pictureIdsWithoutMetadataResolveToCdnInReplies() {
        val jpg = "abcdef123y0000000000000000000000"
        val gif = "abcdef123w11111111111g0000000000"
        val body =
            """{"data":[{"id":1,"comments":[{"id":2,"text_raw":"图片 http://t.cn/Photo",
            "url_struct":[{"short_url":"http://t.cn/Photo","pic_ids":["$jpg","../bad","$gif"]}]}]}]}"""
        val page = WeiboPayloads().comments(WeiboJson.parseToJsonElement(body))
        val root = page.comments.single()
        val reply = root.replies.single()
        assertEquals(
            listOf("https://wx2.sinaimg.cn/large/$jpg.jpg", "https://ww2.sinaimg.cn/large/$gif.gif"),
            reply.pictureUrls,
        )
        assertEquals("图片", reply.text)
    }

    @Test
    fun removesOnlyResolvedPictureLinksIncludingNestedReplies() {
        val body =
            """{"data":[{"id":1,"text_raw":"正文 http://t.cn/news http://t.cn/photo",
            "url_struct":[{"short_url":"http://t.cn/news","url_title":"新闻","url_pic":"https://wx1.sinaimg.cn/i"},
            {"short_url":"https://t.cn/photo","pic_ids":["b","a"],"pic_infos":{
            "a":{"large":{"url":"//wx1.sinaimg.cn/a"}},"b":{"bmiddle":{"url":"http://wx1.sinaimg.cn/b"}}}}],
            "comments":[{"id":2,"text_raw":"http://t.cn/keep","url_struct":[{"short_url":"http://t.cn/keep",
            "pic_infos":{"x":{"url":"https://example.org/x"}}}]}]}]}"""
        val comment = WeiboPayloads().comments(WeiboJson.parseToJsonElement(body)).comments.single()
        assertEquals(listOf("https://wx1.sinaimg.cn/b", "https://wx1.sinaimg.cn/a"), comment.pictureUrls)
        assertEquals("正文 http://t.cn/news", comment.text)
        assertEquals("http://t.cn/keep", comment.replies.single().text)
        assertEquals(emptyList<String>(), comment.replies.single().pictureUrls)
    }

    @Test
    fun htmlPictureAnchorDoesNotLeaveEmptyMarkupOrEatOtherLinks() {
        val body =
            """{"data":[{"id":3,"text":"看图 <a href='//t.cn/P'>查看图片</a> <a href='//t.cn/N'>新闻</a>",
            "url_struct":[{"short_url":"http://t.cn/P","pic_infos":{"a":{"url":"//wx1.sinaimg.cn/a"}}}]}]}"""
        val comment = WeiboPayloads().comments(WeiboJson.parseToJsonElement(body)).comments.single()
        assertEquals("看图  <a href='//t.cn/N'>新闻</a>", comment.text)
        assertEquals("https://wx1.sinaimg.cn/a", comment.picUrl)
    }

    @Test
    fun commentCompicLinkAndHtmlAnchorFallbackShareStatusExtractor() {
        val compic = "https://photo.weibo.com/h5/comment/compic_id/1022:2305970123456789abcdef0123456789"
        val pid = "abcdef123y0000000000000000000000"
        val body =
            """{"data":[
              {"id":4,"text_raw":"配图 http://t.cn/Compic",
               "url_struct":[{"short_url":"http://t.cn/Compic","ori_url":"$compic"}]},
              {"id":5,"text_raw":"看图 http://t.cn/HtmlPic",
               "text":"看图 <a data-pid='$pid' href='https://wx2.sinaimg.cn/large/$pid.jpg'>查看图片</a>"}
            ]}"""
        val comments = WeiboPayloads().comments(WeiboJson.parseToJsonElement(body)).comments
        assertEquals("配图", comments[0].text)
        assertEquals(listOf(compic), comments[0].pictureUrls)
        assertEquals("看图", comments[1].text)
        assertEquals(listOf("https://wx2.sinaimg.cn/large/$pid.jpg"), comments[1].pictureUrls)
    }
}
