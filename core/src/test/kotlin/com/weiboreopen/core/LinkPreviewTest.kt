package com.weiboreopen.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class LinkPreviewTest {
    private val payloads = WeiboPayloads()

    private fun parse(body: String) =
        requireNotNull(payloads.status(WeiboJson.parseToJsonElement("""{"id":1,$body}""")))

    @Test
    fun externalArticleResolvesSinaweiboSchemeViaUrlStructAndContent1() {
        val casUrl = "https://www.cas.cn/syky/202612/t20261207_5125761.shtml"
        val cover = "http:" + "//wx1.sinaimg.cn/large/cas-cover.jpg"
        val post =
            parse(
                """"text_raw":"气候变暖研究。http://t.cn/AXQxylmt",
                "page_info":{
                    "object_type":"article",
                    "page_id":"2309405245001",
                    "content1":"气候变暖驱动土壤有机碳组分重组机制研究取得进展",
                    "page_url":"sinaweibo://article?object_id=1022:2309405245001",
                    "page_pic":"$cover"
                },
                "url_struct":[{
                    "short_url":"http://t.cn/AXQxylmt",
                    "long_url":"$casUrl",
                    "page_id":"2309405245001",
                    "url_title":"气候变暖驱动土壤有机碳组分重组机制研究取得进展"
                }]""",
            )
        assertNull(post.article)
        val preview = requireNotNull(post.linkPreview)
        assertEquals(LinkPreviewKind.ExternalArticle, preview.kind)
        assertEquals("气候变暖驱动土壤有机碳组分重组机制研究取得进展", preview.title)
        assertEquals(casUrl, preview.url)
        assertEquals("www.cas.cn", preview.sourceHost)
        assertEquals("cas.cn", preview.displayHost)
        assertEquals("https://wx1.sinaimg.cn/large/cas-cover.jpg", preview.cover)
        assertEquals("http://t.cn/AXQxylmt", preview.shortUrl)
    }

    @Test
    fun externalUrlStructPreventsDeclared230940FromForgingNativeArticle() {
        val casUrl = "https://www.cas.cn/syky/202612/t20261210_5126085.shtml"
        val post =
            parse(
                """"text_raw":"有机电化学晶体管。 http://t.cn/AXQxyOku",
                "page_info":{
                    "object_type":"article",
                    "page_id":"2309405245002",
                    "content1":"新型有机电化学晶体管研究进展",
                    "page_url":"http://t.cn/AXQxyOku",
                    "page_pic":{"url":"https://wx2.sinaimg.cn/large/oect.jpg"}
                },
                "url_struct":[{
                    "short_url":"http://t.cn/AXQxyOku",
                    "long_url":"$casUrl",
                    "page_id":"2309405245002"
                }]""",
            )
        assertNull(post.article)
        val preview = requireNotNull(post.linkPreview)
        assertEquals(LinkPreviewKind.ExternalArticle, preview.kind)
        assertEquals(casUrl, preview.url)
        assertEquals("cas.cn", preview.displayHost)
    }

    @Test
    fun nativeArticleUsesContent1SkipsEmptyHtmlAndValidatesCoverFallbacks() {
        val goodCover = "https://wx3.sinaimg.cn/large/valid.jpg"
        val post =
            parse(
                """"page_info":{
                    "object_type":"article",
                    "content1":"<span></span>",
                    "page_title":"有效回退标题",
                    "page_url":"https://media.weibo.cn/article?id=23094098765",
                    "page_pic":{"url":"https://evil.example/a.jpg","large":{"url":"$goodCover"}}
                }""",
            )
        val article = requireNotNull(post.article)
        assertEquals("23094098765", article.id)
        assertEquals("有效回退标题", article.title)
        assertEquals(goodCover, article.cover)
        assertNull(post.linkPreview)

        val mobilePost =
            parse(
                """"page_info":{
                    "object_type":"article",
                    "content1":"主标题优先",
                    "page_title":"次标题",
                    "page_url":"https://m.weibo.cn/p/23094098766"
                }""",
            )
        assertEquals("主标题优先", mobilePost.article?.title)
        assertEquals("23094098766", mobilePost.article?.id)
    }

    @Test
    fun wendaAndWebpageAndUrlStructOnlyFallbackWorkWithoutStealingTypeIcon() {
        val wenda =
            parse(
                """"page_info":{
                    "object_type":"wenda",
                    "page_id":"2310685566",
                    "content1":"如何看待气候变化",
                    "page_url":"sinaweibo://wenda?id=2310685566"
                }""",
            )
        assertEquals(LinkPreviewKind.ExternalArticle, wenda.linkPreview?.kind)
        assertEquals("https://weibo.com/ttwenda/p/show?id=2310685566", wenda.linkPreview?.url)

        val webpage =
            parse(
                """"page_info":{
                    "object_type":"webpage",
                    "content1":"项目文档指南",
                    "content2":"完整安装步骤",
                    "page_url":"https://docs.example.org/guide",
                    "page_pic":"https://wx1.sinaimg.cn/large/doc.jpg"
                }""",
            )
        val webPreview = requireNotNull(webpage.linkPreview)
        assertEquals(LinkPreviewKind.Webpage, webPreview.kind)
        assertEquals("项目文档指南", webPreview.title)
        assertEquals("完整安装步骤", webPreview.subtitle)
        assertEquals("docs.example.org", webPreview.displayHost)

        val urlStructOnly =
            parse(
                """"url_struct":[{
                    "short_url":"http://t.cn/Doc1",
                    "long_url":"https://docs.example.org/spec",
                    "url_title":"设计规范",
                    "url_type":"39",
                    "url_type_pic":"https://wx1.sinaimg.cn/icon.jpg"
                }]""",
            )
        assertEquals(LinkPreviewKind.Webpage, urlStructOnly.linkPreview?.kind)
        assertEquals("设计规范", urlStructOnly.linkPreview?.title)
        assertNull(urlStructOnly.linkPreview?.cover)

        val genericOnly =
            parse(
                """"url_struct":[{
                    "short_url":"http://t.cn/Gen1",
                    "long_url":"https://docs.example.org/gen",
                    "url_title":"网页链接",
                    "url_type":"39"
                }]""",
            )
        assertNull(genericOnly.linkPreview)
    }

    @Test
    fun excludedCardsVideosAndUnsafeUrlsNeverBecomeLinkPreviews() {
        val videoPost =
            parse(
                """"page_info":{
                    "object_type":"video",
                    "page_id":"2304449999",
                    "content1":"视频标题",
                    "page_url":"https://example.org/video",
                    "media_info":{"stream_url":"https://f.weibocdn.com/v.mp4"}
                }""",
            )
        assertNull(videoPost.article)
        assertNull(videoPost.linkPreview)
        assertEquals(1, videoPost.videos.size)

        val webpageWithVideoStream =
            parse(
                """"page_info":{
                    "object_type":"webpage",
                    "content1":"带视频流的卡片",
                    "page_url":"https://example.org/v",
                    "media_info":{"stream_url":"https://f.weibocdn.com/v2.mp4"}
                }""",
            )
        assertNull(webpageWithVideoStream.linkPreview)
        assertEquals(1, webpageWithVideoStream.videos.size)

        for (bad in listOf(
            "javascript:alert(1)",
            "https://user:pass@cas.cn/a",
            "https://cas.cn:8443/a",
            "http://127.0.0.1/a",
            "http://localhost/a",
            "https://192.168.1.1/a",
        )) {
            val unsafe = parse(""""page_info":{"object_type":"article","content1":"标题","page_url":"$bad"}""")
            assertNull("Expected rejection for $bad", unsafe.linkPreview)
        }
    }

    @Test
    fun tailLinkHidingHandlesSchemeEquivalenceChinesePunctuationAndInlineLabels() =
        runBlocking {
            val preview =
                LinkPreview(
                    kind = LinkPreviewKind.ExternalArticle,
                    title = "科研进展",
                    url = "https://www.cas.cn/a.shtml",
                    sourceHost = "www.cas.cn",
                    shortUrl = "https://t.cn/AXQxylmt",
                )
            val cases =
                listOf(
                    "研究取得进展。 http://t.cn/AXQxylmt" to "研究取得进展。",
                    "研究取得进展。http://t.cn/AXQxylmt" to "研究取得进展。",
                    "真的吗？http://t.cn/AXQxylmt" to "真的吗？",
                    "#科技前线# 正文 http://t.cn/AXQxylmt" to "#科技前线# 正文",
                    "研究取得进展。http://t.cn/axqxylmt" to "研究取得进展。http://t.cn/axqxylmt",
                    "正文http://t.cn/AXQxylmt" to "正文http://t.cn/AXQxylmt",
                    "https://t.cn/Other 正文 http://t.cn/AXQxylmt" to "https://t.cn/Other 正文 http://t.cn/AXQxylmt",
                )
            for ((body, expected) in cases) {
                val spans = RichText.parse(body, emptyMap())
                val visible = spans.previewDisplaySpans(null, preview)
                assertEquals("Body: $body", expected, visible.joinToString("") { it.text })
            }

            // Original multi-link count prevents hiding tail link after media link removal.
            val singleAfterMediaStrip = RichText.parse("正文 http://t.cn/AXQxylmt", emptyMap())
            val kept = singleAfterMediaStrip.previewDisplaySpans(null, preview, originalLinkCount = 2)
            assertEquals("正文 http://t.cn/AXQxylmt", kept.joinToString("") { it.text })

            // Inline link label preserves click target while hiding raw t.cn in display text.
            val cards =
                listOf(
                    UrlCard("阅读指南", "https://docs.example.org/guide", "https://t.cn/Guide"),
                    UrlCard("网页链接", "https://docs.example.org/plain", "https://t.cn/Plain"),
                )
            val inlineSpans = RichText.parse("先看 http://t.cn/Guide 再看 http://t.cn/Plain 说明", emptyMap())
            val labeled = inlineSpans.previewDisplaySpans(null, null, cards)
            assertEquals("先看 阅读指南 ↗ 再看 网页链接 ↗ 说明", labeled.joinToString("") { it.text })
            val accents = labeled.filterIsInstance<TextSpan.Accent>()
            assertEquals(
                listOf("https://docs.example.org/guide", "https://docs.example.org/plain"),
                accents.map { it.target },
            )
        }

    @Test
    fun repostOwnershipCacheAndSanitizerHandleExternalArticlesWithoutFalsePositives() {
        val externalPage =
            """"page_info":{
                "object_type":"article",
                "page_id":"231585999",
                "content1":"私有科研标题",
                "content2":"私有摘要",
                "page_url":"sinaweibo://article?object_id=231585999",
                "page_pic":"https://wx1.sinaimg.cn/large/secret.jpg"
            },
            "url_struct":[{
                "short_url":"http://t.cn/Priv1",
                "long_url":"https://www.cas.cn/private/article.shtml",
                "page_id":"231585999",
                "url_title":"私有科研标题"
            }]"""
        val repost = parse("""$externalPage,"retweeted_status":{"id":2,$externalPage}""")
        assertNull(repost.linkPreview)
        assertEquals("私有科研标题", repost.repost?.linkPreview?.title)

        // Room cache round-trip & backward compatibility
        val original = parse(externalPage)
        val roundTrip = original.toEntity().toStatus()
        assertEquals(original.linkPreview, roundTrip.linkPreview)

        // Sanitizer must preserve ExternalArticle shape instead of turning it into a 230940 native article
        val raw = WeiboJson.parseToJsonElement("""{"id":1,"text_raw":"私有正文。http://t.cn/Priv1",$externalPage}""")
        val clean = FixtureSanitizer(emptySet()).sanitize(raw, "show")
        val sanitizedPost = requireNotNull(payloads.status(clean))
        assertNull(sanitizedPost.article)
        val sanitizedPreview = requireNotNull(sanitizedPost.linkPreview)
        assertEquals(LinkPreviewKind.ExternalArticle, sanitizedPreview.kind)
        assertEquals("example.invalid", sanitizedPreview.displayHost)
        for (secret in listOf("cas.cn", "私有科研标题", "私有摘要", "Priv1", "231585999", "secret.jpg")) {
            assertFalse("Sanitized output leaked $secret", secret in clean.toString())
        }
    }
}
