package com.weiboreopen.core

import com.weiboreopen.testing.Shrinkers
import com.weiboreopen.testing.forAll
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import kotlin.random.Random

class PreviewsAndTextPropertyTest {
    private val payloads = WeiboPayloads()

    @Test
    fun `BUG-093 BUG-094 INV-09 INV-10 native beats external article which beats webpage`() {
        forAll("BUG-093/094 INV-09/10 priority", PREVIEW_SEED, generate = { random ->
            random.id() to listOf("type", "object_type").random(random)
        }) { (id, type) ->
            val web = "https://site.example/news/$id"
            val external = "https://site.example/p/230940$id"
            val native = "https://weibo.com/ttarticle/p/show?id=230940$id"
            val page = """{"$type":"webpage","page_title":"动态$id","page_url":"$web"}"""
            val link = """{"url_title":"动态$id","short_url":"https://t.cn/W$id","long_url":"$web"}"""
            val article = """{"$type":"article","url_title":"稿件$id","long_url":"$external"}"""
            val official = """{"url_title":"头条$id","long_url":"$native"}"""
            val priority = preview(page, "$article,$official")
            assertEquals("230940$id", priority.article?.id)
            assertEquals(native, priority.article?.url)
            val fromLink = preview(page, "$link,$article")
            assertEquals(LinkPreviewKind.ExternalArticle, fromLink.linkPreview?.kind)
            assertEquals(external, fromLink.linkPreview?.url)
            val untyped = preview("null", link)
            assertEquals(LinkPreviewKind.Webpage, untyped.linkPreview?.kind)
            assertEquals(web, untyped.linkPreview?.url)
            val declared = """{"type":"article","page_id":"230940$id","page_url":"$external","title":"外链"}"""
            val ambiguous = preview(declared, "")
            assertNull(ambiguous.article)
            assertEquals(external, ambiguous.linkPreview?.url)
            assertNull(articleId(external))
        }
    }

    @Test
    fun `BUG-095 INV-12 remove only a matching isolated tail with at most one original link`() {
        forAll("BUG-095 INV-12 tail", TAIL_SEED, generate = { random ->
            Triple(random.id(), listOf(" ", "。", "\n", "", "字").random(random), random.nextInt(LINK_LIMIT))
        }) { (id, separator, count) ->
            val short = "https://t.cn/Ab$id"
            val target = "https://example.org/$id"
            val preview = LinkPreview(LinkPreviewKind.Webpage, "新闻", target, "example.org", shortUrl = short)
            val article = ArticlePreview("文章", "https://weibo.com/p/230940$id", "230940$id", shortUrl = short)
            val prefix = "正文$separator"
            val tail = TextSpan.Accent("http://t.cn/Ab$id")
            val spans = listOf(TextSpan.Plain(prefix), tail)
            val hide = count <= 1 && separator in listOf(" ", "。", "\n")
            val expected = if (hide) listOf(TextSpan.Plain(prefix.trimEnd())) else spans
            assertEquals(expected, spans.previewDisplaySpans(null, preview, originalLinkCount = count))
            assertEquals(expected, spans.previewDisplaySpans(article, null, originalLinkCount = count))
            val wrong = listOf(TextSpan.Plain("正文 "), TextSpan.Accent("https://t.cn/ab$id"))
            assertEquals(wrong, wrong.previewDisplaySpans(null, preview, originalLinkCount = 1))
            val middle = spans + TextSpan.Plain(" 后文")
            assertEquals(middle, middle.previewDisplaySpans(article, null, originalLinkCount = 1))
        }
    }

    @Test
    fun `BUG-095 INV-12 inline labels are truncated at Unicode code point boundaries`() {
        forAll("BUG-095 INV-12 Unicode", LABEL_SEED, generate = { random ->
            List(random.nextInt(1, TITLE_LIMIT)) { glyphs.random(random) }
        }, shrink = { Shrinkers.shrinkList(it) }) { glyphList ->
            val glyphs = glyphList.ifEmpty { listOf("中") }
            val card = UrlCard(glyphs.joinToString(""), "https://example.org/title", "https://t.cn/Label")
            val spans = listOf(TextSpan.Accent(requireNotNull(card.shortUrl)))
            val rendered = spans.applyInlineLinkLabels(listOf(card)).single() as TextSpan.Accent
            val expected = glyphs.take(LABEL_LIMIT).joinToString("") + if (glyphs.size > LABEL_LIMIT) "…" else ""
            assertEquals("$expected ↗", rendered.text)
            assertEquals(card.url, rendered.target)
            assertTrue(Charsets.UTF_8.newEncoder().canEncode(rendered.text))
        }
    }

    @Test
    fun `BUG-096 raw tags survive and balanced URL tokens stop before punctuation and Chinese text`() {
        forAll("BUG-096 literal HTML and URL", TEXT_SEED, generate = { random ->
            Triple(random.id(), listOf("(x)", "[y]", "([z])").random(random), listOf(").", "],", ")];!").random(random))
        }) { (id, bracket, punctuation) ->
            val literal = "<b>文$id</b>&amp;lt;&amp;gt;"
            assertEquals(literal, RichText.plainText(literal, textIsRaw = true))
            assertEquals("文$id&lt;&gt;", RichText.plainText(literal))
            val target = "https://example.org/$id$bracket"
            val text = "$literal $target${punctuation}中文"
            val spans = RichText.parseSync(text, emptyMap(), textIsRaw = true)
            assertEquals(text, spans.joinToString("") { it.text })
            assertEquals(target, spans.filterIsInstance<TextSpan.Accent>().single().text)
            assertEquals(target, RichText.linksIn(text).single().second)
        }
    }

    @Test
    fun `BUG-074 INV-15 follower counts scale exactly and reject overflow and fractional people`() {
        forAll("BUG-074 INV-15 decimals", COUNT_SEED, generate = { random ->
            random.nextLong(1L, COUNT_LIMIT) to random.nextBoolean()
        }) { (count, wan) ->
            val scale = if (wan) WAN_SCALE else YI_SCALE
            val unit = if (wan) "万" else "亿"
            val decimal = count.toString().padStart(scale + 1, '0')
            val number = "${decimal.dropLast(scale)}.${decimal.takeLast(scale)}"
            assertEquals(count, parseFollowerCount("$number$unit"))
            assertNull(parseFollowerCount("${number}1$unit"))
            val commas =
                count
                    .toString()
                    .reversed()
                    .chunked(GROUP_SIZE)
                    .joinToString(",")
                    .reversed()
            assertEquals(count, parseFollowerCount(commas))
            assertEquals(count, parseFollowerCount(commas.replace(',', '，')))
            assertNull(parseFollowerCount("${Long.MAX_VALUE}$unit"))
            assertNull(parseFollowerCount("${Long.MAX_VALUE}$count"))
        }
    }

    @Test
    fun `BUG-071 BUG-072 BUG-074 INV-14 INV-15 search time is total and counts retain units`() {
        forAll("BUG-071/072/074 INV-14/15 search", SEARCH_SEED, generate = { random ->
            val n = random.nextInt(1, MINUTE_LIMIT).toString()
            val huge = listOf(Long.MAX_VALUE.toString(), "9".repeat(HUGE_DIGITS), "${Long.MAX_VALUE}$n")
            Triple(n, huge.random(random), random.nextBoolean())
        }) { (minutes, huge, seconds) ->
            val suffix = if (seconds) "秒前" else "分钟前"
            val text = searchCard("$huge$suffix", "1") + searchCard("${minutes}分钟前", "2")
            val document = searchDocument(text)
            val json = requireNotNull(SearchHtmlParser.parse(document, 1, now))
            val rows = payloads.feed(json).posts
            assertEquals(listOf("1", "2"), rows.map { it.id })
            assertNull(rows.first().createdAt)
            assertEquals(now.minusSeconds(minutes.toLong() * MINUTE), rows.last().createdAt)
            assertEquals(REPOST_COUNT, rows.first().repostsCount)
            assertEquals(COMMENT_COUNT, rows.first().commentsCount)
            assertEquals(LIKE_COUNT, rows.first().attitudesCount)
        }
    }

    @Test
    fun `BUG-071 BUG-072 search challenge controls outrank cards while ordinary login text does not`() {
        val url = "https://s.weibo.com/weibo".toHttpUrl()
        forAll("BUG-071/072 challenge", AUTH_SEED, generate = { it.id() to challenges.random(it) }) { (id, signal) ->
            val ordinary = "<nav>登录</nav>" + searchCard("刚刚", id)
            assertFalse(searchDocument(ordinary).isSearchChallenge(url))
            assertTrue(searchDocument(signal + ordinary).isSearchChallenge(url))
        }
    }

    @Test
    fun `BUG-075 INV-13 pinned partition is stable and independent wrapper ads survive type disambiguation`() {
        forAll("BUG-075 INV-13 pins", PIN_SEED, generate = { random ->
            List(random.nextInt(1, ROW_LIMIT)) { random.nextInt(1, ID_LIMIT).toString() to random.nextBoolean() }
        }, shrink = { Shrinkers.shrinkList(it) }) { rows ->
            val items =
                rows.joinToString { (id, pinned) ->
                    if (pinned) """{"is_top":1,"mblog":{"id":"$id","mblogtype":2}}""" else """{"id":"$id"}"""
                }
            val marked = """{"is_top":1,"ad_marked":true,"status":{"id":"81","mblogtype":2}}"""
            val paid = """{"is_top":1,"promotion":{"type":1},"mblog":{"id":"82","mblogtype":2}}"""
            val all = listOf(items, marked, paid).filter(String::isNotEmpty).joinToString()
            val page = payloads.profileFirstPage(Json.parseToJsonElement("""{"data":{"list":[$all]}}"""))
            val expected = rows.sortedByDescending { it.second }.distinctBy { it.first }
            assertEquals(expected, page.visiblePosts.map { it.id to it.details.isPinned })
            assertEquals(listOf("81", "82"), page.posts.filter { it.details.ads.isAd }.map { it.id })
        }
    }

    @Test
    fun `INV-16 feed and comment cursors trim whitespace and drop blank and zero sentinels`() {
        forAll("INV-16 cursors", CURSOR_SEED, generate = { random ->
            val id = random.id()
            listOf("", "0", " \t", " 0 ", id, "cursor-$id=", "  $id  ").random(random)
        }) { raw ->
            val expected = raw.trim().takeUnless { it.isEmpty() || it == "0" }
            for (key in listOf("next_cursor", "max_id")) {
                val json = buildJsonObject { put(key, raw) }
                assertEquals(expected, payloads.feed(json).nextCursor)
                assertEquals(expected, payloads.comments(json).nextCursor)
            }
        }
    }

    @Test
    fun `BUG-098 only supported detail routes yield status identifiers`() {
        forAll("BUG-098 detail links", DETAIL_SEED, generate = { it.id() to unsafeHosts.random(it) }) { (id, host) ->
            assertEquals(id, extractWeiboStatusId("https://m.weibo.cn/detail/$id"))
            assertEquals(id, extractWeiboStatusId("sinaweibo://detail?mblogid=$id"))
            assertEquals("Ab$id", extractWeiboStatusId("https://weibo.com/12345/Ab$id"))
            assertNull(extractWeiboStatusId("https://$host/detail/$id"))
            assertNull(extractWeiboStatusId("https://weibo.com/login/$id"))
            assertNull(extractWeiboStatusId("javascript:detail/$id"))
        }
    }

    private fun preview(
        page: String,
        links: String,
    ): Status {
        val raw = """{"id":"1","page_info":$page,"url_struct":[$links]}"""
        val post = requireNotNull(payloads.status(Json.parseToJsonElement(raw)))
        assertTrue(post.article == null || post.linkPreview == null)
        return post
    }

    private fun searchCard(
        time: String,
        id: String,
    ) = """
        <div class="card-wrap" action-type="feed_list_item" mid="$id">
          <p node-type="feed_list_content">登录后查看合成文章$id</p>
          <div class="from"><a>$time</a></div>
          <div class="card-act"><ul><li>转发 1.2万</li><li>评论 3亿</li><li>赞 4,567</li></ul></div>
        </div>
        """.trimIndent()

    private fun Random.id() = nextInt(1, MAX_ID).toString()

    private companion object {
        const val PREVIEW_SEED = 93094L
        const val TAIL_SEED = 95012L
        const val LABEL_SEED = 95112L
        const val TEXT_SEED = 96001L
        const val COUNT_SEED = 74015L
        const val SEARCH_SEED = 71014L
        const val AUTH_SEED = 72001L
        const val PIN_SEED = 75013L
        const val CURSOR_SEED = 16001L
        const val DETAIL_SEED = 98001L
        const val MAX_ID = 100000
        const val LINK_LIMIT = 4
        const val TITLE_LIMIT = 45
        const val LABEL_LIMIT = 18
        const val COUNT_LIMIT = 1000000000000L
        const val WAN_SCALE = 4
        const val YI_SCALE = 8
        const val GROUP_SIZE = 3
        const val MINUTE_LIMIT = 120
        const val HUGE_DIGITS = 25
        const val MINUTE = 60L
        const val REPOST_COUNT = 12000
        const val COMMENT_COUNT = 300000000
        const val LIKE_COUNT = 4567
        const val ROW_LIMIT = 16
        const val ID_LIMIT = 9
        val now: Instant = Instant.parse("2026-01-01T00:00:00Z")
        val glyphs = listOf("中", "A", "😀", "🌧", "𐐷")
        val challenges =
            listOf("<h1>安全验证</h1>", "<input type=password>", "<form action='/login'></form>", "<title>验证码</title>")
        val unsafeHosts = listOf("weibo.com.invalid", "fixture@weibo.com", "weibo.com:8443", "127.0.0.1")
    }
}
