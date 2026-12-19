package com.weiboreopen.app.ui.components

import com.weiboreopen.core.ArticlePreview
import com.weiboreopen.core.Author
import com.weiboreopen.core.LongImageMediaMode
import com.weiboreopen.core.TextSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LongImageDocumentTest {
    private val item =
        StatusCardItem(
            "item",
            Author("author", "作者", null),
            "今天",
            listOf(
                TextSpan.Plain("甲😀"),
                TextSpan.Accent("@朋友"),
                TextSpan.InlineEmoji("[笑]", "https://example.test/emoji.png"),
            ),
            source = "网页",
        )

    @Test
    fun `flattening includes readable spans and optional quote`() {
        val quote = item.copy(author = Author("quote", "引用作者", null), spans = listOf(TextSpan.Plain("引用内容")))
        val doc = buildLongImageDocument(item.copy(quote = StatusQuote.Visible(quote)))
        assertEquals("作者", doc.authorName)
        assertEquals("今天 · 网页", doc.metaLine)
        assertEquals("甲😀@朋友[笑]", doc.bodyText)
        assertEquals("引用作者", doc.quoteAuthor)
        assertEquals("引用内容", doc.quoteText)
        assertNull(buildLongImageDocument(item.copy(quote = StatusQuote.Unavailable)).quoteText)
    }

    @Test
    fun articleTitlesSurviveWithoutBitmapsAndCopyRetainsTheShortLink() {
        val short = "https://t.cn/abc"
        val article = ArticlePreview("标题", "https://weibo.com/ttarticle/p/show?id=123", "123", shortUrl = short)
        val post = item.copy(article = article, spans = listOf(TextSpan.Plain("正文 "), TextSpan.Accent(short)))
        val quote = item.copy(article = article.copy(title = "原博标题"))
        val doc = buildLongImageDocument(post.copy(quote = StatusQuote.Visible(quote)))
        assertEquals("正文", doc.bodyText)
        assertEquals("标题", doc.articleTitle)
        assertEquals("原博标题", doc.quoteArticleTitle)
        assertEquals("正文 $short", post.spans.joinToString("") { it.text })
    }

    @Test
    fun `character budget rejects overflow without splitting surrogate pairs`() {
        val short = item.copy(spans = listOf(TextSpan.Plain("甲😀")))
        assertEquals("甲😀", buildLongImageDocument(short, 2).bodyText)
        assertThrows(IllegalArgumentException::class.java) { buildLongImageDocument(short, 1) }
    }

    @Test
    fun `thumbnail grid follows weibo column rules without four-image truncation`() {
        assertEquals(emptyList<TileRect>(), computeImageTileRects(0, 100, 12))
        assertEquals(listOf(TileRect(0, 12, 160, 112)), computeImageTileRects(1, 160, 12))

        val twoByTwo =
            listOf(
                TileRect(0, 10, 47, 57, centerCrop = true),
                TileRect(53, 10, 100, 57, centerCrop = true),
                TileRect(0, 63, 47, 110, centerCrop = true),
                TileRect(53, 63, 100, 110, centerCrop = true),
            )
        assertEquals(twoByTwo.take(2), computeImageTileRects(2, 100, 10))
        assertEquals(twoByTwo, computeImageTileRects(4, 100, 10))

        val threeGrid = computeImageTileRects(3, 120, 10, gap = 12)
        assertEquals(3, threeGrid.size)
        assertEquals(threeGrid[0].top, threeGrid[2].top)
        assertTrue(threeGrid.all(TileRect::centerCrop))

        val nineGrid = computeImageTileRects(9, 952, 100)
        assertEquals(6, nineGrid[1].left - nineGrid[0].right)
        assertEquals(6, nineGrid[3].top - nineGrid[0].bottom)
        assertEquals(9, nineGrid.size)
        assertEquals(3, nineGrid.map { it.top }.distinct().size)
        assertEquals(3, nineGrid.map { it.left }.distinct().size)

        assertEquals(MAX_LONG_IMAGE_MEDIA, computeImageTileRects(25, 952, 0).size)
    }

    @Test
    fun `expanded layout stacks full-width images vertically and caps extreme height`() {
        val rects =
            computeImageTileRects(
                imageCount = 3,
                contentWidth = 900,
                startTop = 20,
                gap = 16,
                mode = LongImageMediaMode.Expanded,
                imageDimensions = listOf(900 to 600, 450 to 900, 300 to 6000),
            )
        assertEquals(3, rects.size)
        assertTrue(rects.none(TileRect::centerCrop))
        assertEquals(TileRect(0, 20, 900, 620, centerCrop = false), rects[0])
        assertEquals(TileRect(0, 636, 900, 2436, centerCrop = false), rects[1])
        assertEquals(2452, rects[2].top)
        assertEquals(LONG_IMAGE_EXPANDED_MAX_HEIGHT, rects[2].bottom - rects[2].top)
        assertTrue(rects[2].left > 0)
        assertFalse(rects[2].centerCrop)
    }
}
