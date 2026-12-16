package com.weiboreopen.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArticlePreviewTest {
    private val payloads = WeiboPayloads()
    private val target = "https://weibo.com/ttarticle/p/show?id=230940123"
    private val page = """"page_info":{"object_type":"article","page_title":"标题","url":"$target"}"""

    private fun parse(body: String) =
        requireNotNull(payloads.status(WeiboJson.parseToJsonElement("""{"id":1,$body}""")))

    @Test
    fun loopbackSearchKeepsPostAndQuoteCoversOutsideMedia() =
        runBlocking {
            openFixtures().use { server ->
                val api = WeiboAjaxClient(server.origin, allowLoopback = true)
                val response = api.search("articlefixture") as ApiResult.Success
                val posts = WeiboPayloads(server.origin).search(response.payload).posts
                val wide = posts.single { it.id == "1987" }
                val mixed = posts.single { it.id == "1988" }
                assertEquals("${server.origin}/media/cover.jpg", wide.article?.cover)
                assertEquals("https://t.cn/Fixture1", wide.article?.shortUrl)
                assertTrue(wide.media.isEmpty())
                assertTrue(mixed.media.single() is PostMedia.Picture)
                assertEquals("湿地观察笔记", mixed.article?.title)
                assertEquals("${server.origin}/media/avatar.jpg", mixed.repost?.article?.cover)
            }
        }

    @Test
    fun articleIsNeverVideo() {
        assertTrue(parse(page).media.isEmpty())
        assertNull(parse(page.replace("weibo.com", "weibo.com.invalid")).article)
        assertNull(parse(""""page_info":{"page_pic":"https://wx1.sinaimg.cn/a.jpg"}""").article)
        assertNull(parse(page.replace("article", "link").replace("ttlink/p/show", "user")).article)
    }

    @Test
    fun coversAndMixedImagesAreIndependent() {
        val cover = "http:" + "//wx1.sinaimg.cn/a.jpg"
        val mixed = """"mix_media_info":{"items":[{"type":"pic","url":"$cover"}]}"""
        for (value in listOf("\"$cover\"", """{"url":"$cover"}""")) {
            val post = parse(page.dropLast(1) + ""","page_pic":$value},$mixed""")
            assertEquals("https://wx1.sinaimg.cn/a.jpg", post.article?.cover)
            assertTrue(post.media.single() is PostMedia.Picture)
        }
    }

    @Test
    fun repostsOwnTheirArticles() {
        val nested = """"retweeted_status":{"id":2,$page}"""
        assertNull(parse("$page,$nested").article)
        assertEquals("标题", parse("$page,$nested").repost?.article?.title)
        assertEquals("230940124", parse(page.replace("123", "124") + ",$nested").article?.id)
        assertNull(parse("""$page,"retweeted_status":{"deleted":1}""").article)
        val unavailable = parse("""$page,"retweeted_status":{}""")
        val expanded = payloads.expandLongText(unavailable, WeiboJson.parseToJsonElement("""{$page}"""))
        assertNull(expanded.article)
        val valid = parse(""""isLongText":true,$page,$nested""")
        val deleted = WeiboJson.parseToJsonElement("""{"longTextContent":"全文","retweeted_status":{"deleted":1}}""")
        val merged = valid.withCachedLongText(payloads.expandLongText(valid, deleted))
        assertTrue(merged.repost?.isDeleted == true)
        assertNull(merged.article)
    }

    private val short = "https://t.cn/abc"
    private val links = """"url_struct":[{"short_url":"$short","ori_url":"$target","url_title":"标题",
        "url_type_pic":"https://wx1.sinaimg.cn/icon.jpg"}]"""

    @Test
    fun onlyStandaloneUnambiguousTailDisappears() =
        runBlocking {
            val article = requireNotNull(parse(links).article)
            assertNull(article.cover)
            for (body in listOf("标题 $short", "$short 正文", "https://t.cn/b $short", "正文$short", "正文 ${short}d")) {
                val spans = RichText.parse(body, emptyMap())
                val display = spans.articleDisplaySpans(article)
                assertEquals(if (body == "标题 $short") "标题" else body, display.joinToString("") { it.text })
                assertEquals(body, spans.articleDisplaySpans(null).joinToString("") { it.text })
            }
        }

    @Test
    fun sanitizerKeepsAssociationWithoutSourceValues() {
        val raw = WeiboJson.parseToJsonElement("""{"id":1,"text_raw":"私有 $short",$page,$links}""")
        val clean = FixtureSanitizer(emptySet()).sanitize(raw, "show")
        val post = requireNotNull(payloads.status(clean))
        val article = requireNotNull(post.article)
        assertTrue(post.text.endsWith(requireNotNull(article.shortUrl)))
        for (secret in listOf("230940123", "私有", short, "icon.jpg")) {
            assertTrue(secret !in clean.toString())
        }
    }

    @Test
    fun trustedIdAndShortLinkResolveButAnExternalLandingCannotBorrowTheId() {
        val objectInfo =
            """"page_info":{"type":"article","title":"标题","object_id":"1022:230940123","page_url":"$short"}"""
        assertEquals(target, parse(objectInfo).article?.url)
        assertEquals(short, parse(objectInfo).article?.shortUrl)
        assertNull(parse(objectInfo.replace(short, "https://example.org/home")).article)
        assertNull(parse(page.replace("weibo.com", "user@weibo.com")).article)
        assertNull(parse(page.replace("weibo.com", "weibo.com:8443")).article)
    }

    @Test
    fun expansionAndCacheRespectRevision() {
        val post = parse(""""isLongText":true,$page""")
        val full = payloads.expandLongText(post, WeiboJson.parseToJsonElement("""{"longTextContent":"全文",$links}"""))
        assertEquals(short, full.article?.shortUrl)
        val excerpt = post.copy(article = null)
        assertEquals(full.article, excerpt.withCachedLongText(full.toEntity().toStatus()).article)
        assertNull(excerpt.copy(editCount = 1).withCachedLongText(full).article)
        assertEquals(post.article, payloads.expandLongText(post, WeiboJson.parseToJsonElement("{}")).article)
    }
}
