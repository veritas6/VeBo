package com.weiboreopen.core

import org.junit.Assert.assertEquals
import org.junit.Test

class StatusAttachmentTest {
    private val parser = WeiboPayloads()
    private val pid = "abcdef123y0000000000000000000000"
    private val attachment = """{"short_url":"https://t.cn/P","pic_ids":["$pid"]}"""

    private fun parse(json: String) = requireNotNull(parser.status(WeiboJson.parseToJsonElement(json)))

    private fun Status.urls() = media.filterIsInstance<PostMedia.Picture>().map { it.url }

    @Test
    fun playableVideoHidesOnlyItsOwnLinkAndKeepsSource() {
        val post =
            parse(
                """{"id":3,"text_raw":"看 http://t.cn/Other http://t.cn/V",
                "page_info":{"type":"video","media_info":{"object_id":"1034:123","stream_url":"//f.weibocdn.com/v"}},
                "url_struct":[{"short_url":"http://t.cn/Other","object_id":"1034:1234","url_title":"微博视频"},
                {"short_url":"https://t.cn/V","long_url":"https://weibo.com/tv/show/1034:123?from=feed"}]}""",
            )
        assertEquals("看 http://t.cn/Other", post.toEntity().toStatus().displayText)
        assertEquals("看 http://t.cn/Other http://t.cn/V", post.text)
        assertEquals(post.text, post.copy(media = emptyList()).displayText)
    }

    @Test
    fun mixedVideoMatchesByIdAndPreservesUnrelatedLinks() {
        val post =
            parse(
                """{"id":1,"text_raw":"http://t.cn/News http://t.cn/V",
                "mix_media_info":{"items":[{"type":"video","data":{"id":"230444789",
                "media_info":{"stream_url":"//f.weibocdn.com/v"}}}]},
                "url_struct":[{"short_url":"http://t.cn/News","url_title":"新闻"},
                {"short_url":"https://t.cn/V","object_id":"1034:789"}]}""",
            )
        assertEquals("http://t.cn/News", post.displayText)
        assertEquals(post.text, post.copy(urlCards = emptyList()).displayText)
    }

    @Test
    fun quotedVideoWithDirectShortUrlSurvivesExpansion() {
        val outer =
            parse(
                """{"id":3,"text_raw":"http://t.cn/V","retweeted_status":{"id":4,
                "page_info":{"type":"video","page_url":"http://t.cn/V",
                "media_info":{"stream_url":"//f.weibocdn.com/v"}}}}""",
            )
        val body = """{"longTextContent":"正文 <a href='https://t.cn/V'>微博视频</a>"}"""
        val full = parser.expandLongText(requireNotNull(outer.repost), WeiboJson.parseToJsonElement(body))
        assertEquals("正文", full.displayText)
        assertEquals("http://t.cn/V", outer.displayText)
    }

    @Test
    fun outerAttachmentAndQuotedPictureHaveSeparateOwners() {
        val post =
            parse(
                """{"id":1,"text_raw":"截图 http://t.cn/P","url_struct":[$attachment],
                "retweeted_status":{"id":2,"pic_infos":{"a":{"url":"//wx1.sinaimg.cn/a"}}}}""",
            )
        assertEquals("截图", post.displayText)
        assertEquals("截图 http://t.cn/P", post.text)
        assertEquals(post, post.toEntity().toStatus())
        assertEquals(listOf("https://wx2.sinaimg.cn/large/$pid.jpg"), post.urls())
        assertEquals(listOf("https://wx1.sinaimg.cn/a"), requireNotNull(post.repost).urls())
    }

    @Test
    fun longTextCanAddPicturesWithoutReplacingOriginalMedia() {
        val post = parse("""{"id":2,"isLongText":true,"pic_url":"//wx1.sinaimg.cn/base"}""")
        val body =
            """{"data":{"longTextContent":"展开 <a href='http://t.cn/P'>查看图片</a>",
            "urlStruct":[$attachment]}}"""
        val full = parser.expandLongText(post, WeiboJson.parseToJsonElement(body))
        assertEquals("展开", full.displayText)
        assertEquals(listOf("https://wx1.sinaimg.cn/base", "https://wx2.sinaimg.cn/large/$pid.jpg"), full.urls())
        assertEquals(full.urls(), post.withCachedLongText(full).urls())
        assertEquals(post.urls(), post.copy(editCount = 1).withCachedLongText(full).urls())
    }

    @Test
    fun ordinaryAndInvalidLinksSurviveAlongsideMixedMediaAndQuotedDuplicates() {
        val post =
            parse(
                """{"id":1,"text_raw":"http://t.cn/news http://t.cn/bad http://t.cn/P",
                "mix_media_info":{"items":[{"type":"pic","data":{"url":"//wx1.sinaimg.cn/a"}}]},
                "url_struct":[{"short_url":"http://t.cn/news","url_pic":"//wx1.sinaimg.cn/icon"},
                {"short_url":"http://t.cn/bad","pic_ids":["../x"]},$attachment],
                "retweeted_status":{"id":2,"text_raw":"原图 http://t.cn/P","url_struct":[$attachment],
                "pic_infos":{"$pid":{"url":"//wx3.sinaimg.cn/original/$pid.jpg"}}}}""",
            )
        assertEquals("http://t.cn/news http://t.cn/bad", post.displayText)
        assertEquals(listOf("https://wx1.sinaimg.cn/a"), post.urls())
        val original = requireNotNull(post.repost)
        assertEquals("原图", original.displayText)
        assertEquals(listOf("https://wx3.sinaimg.cn/original/$pid.jpg"), original.urls())
    }

    @Test
    fun orderedMetadataWinsOverDerivedUrlsAndDuplicateLinks() {
        val post =
            parse(
                """{"id":2,"pic_ids":["b","$pid"],"pic_infos":{
                "$pid":{"largest":{"url":"//wx1.sinaimg.cn/full","width":40}},
                "b":{"large":{"url":"//wx1.sinaimg.cn/b","width":20}}},"url_struct":[$attachment]}""",
            )
        assertEquals(listOf("https://wx1.sinaimg.cn/b", "https://wx1.sinaimg.cn/full"), post.urls())
        assertEquals(listOf(20, 40), post.mediaMeta.map { it.width })
    }
}
