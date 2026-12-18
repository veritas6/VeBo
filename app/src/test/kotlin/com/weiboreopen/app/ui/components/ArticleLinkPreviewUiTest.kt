package com.weiboreopen.app.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.weiboreopen.app.toCardItem
import com.weiboreopen.core.Author
import com.weiboreopen.core.LinkPreview
import com.weiboreopen.core.LinkPreviewKind
import com.weiboreopen.core.TextSpan
import com.weiboreopen.core.UrlCard
import com.weiboreopen.core.WeiboPayloads
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ArticleLinkPreviewUiTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun externalArticleCoverShowsHostInTopRightTagHidesTailLinkAndOpensTarget() {
        val casUrl = "https://www.cas.cn/syky/202612/t20261207_5125761.shtml"
        val payload =
            Json.parseToJsonElement(
                """{"id":10,"user":{"id":1,"screen_name":"中科院之声"},
                "text_raw":"气候变暖研究取得新进展。http://t.cn/AXQxylmt",
                "page_info":{
                    "object_type":"article",
                    "page_id":"231585001",
                    "content1":"气候变暖驱动土壤有机碳组分重组机制研究取得进展",
                    "page_url":"sinaweibo://article?object_id=231585001",
                    "page_pic":"https://wx1.sinaimg.cn/large/cover.jpg"
                },
                "url_struct":[{
                    "short_url":"http://t.cn/AXQxylmt",
                    "long_url":"$casUrl",
                    "page_id":"231585001"
                }]}""",
            )
        val post = requireNotNull(WeiboPayloads().status(payload))
        val item = runBlocking { post.toCardItem(emptyMap()) }
        val opened = mutableListOf<String>()
        val actions =
            StatusCardActions(
                text = RichTextActions({}, {}, { opened += it }),
                onOpenDetail = {},
                onOpenImage = { _, _ -> },
                onOpenVideo = { _, _ -> },
                onEngagement = { _, _ -> },
                onRemovalRequested = { _, _ -> },
                onRemovalFinished = {},
            )
        compose.setContent { MaterialTheme { StatusCard(item, actions) } }

        assertEquals("气候变暖研究取得新进展。", item.visibleSpans.joinToString("") { it.text })
        assertTrue(item.spans.joinToString("") { it.text }.contains("http://t.cn/AXQxylmt"))
        compose.onNodeWithText("文章 · cas.cn", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("气候变暖驱动土壤有机碳组分重组机制研究取得进展").performClick()
        assertEquals(listOf(casUrl), opened)

        val document = buildLongImageDocument(item)
        assertEquals("文章 · cas.cn", document.articleSource)
        assertEquals("气候变暖驱动土壤有机碳组分重组机制研究取得进展", document.articleTitle)
    }

    @Test
    fun externalArticleWithoutCoverUsesNewspaperWithSourceHostAndWebpageUsesCompactTextCard() {
        val opened = mutableListOf<String>()
        val externalNoCover =
            LinkPreview(
                kind = LinkPreviewKind.ExternalArticle,
                title = "无封面科研文章标题",
                url = "https://www.cas.cn/no-cover.shtml",
                sourceHost = "www.cas.cn",
            )
        val item = StatusCardItem("1", Author("2", "作者", null), "", emptyList(), linkPreview = externalNoCover)
        compose.setContent {
            MaterialTheme {
                ArticleCard(item, RichTextActions({}, {}, { opened += it }), enabled = true)
            }
        }
        compose.onNodeWithText("文章 · cas.cn", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("微博文章", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("无封面科研文章标题").performClick()
        assertEquals(listOf(externalNoCover.url), opened)
    }

    @Test
    fun webpageWithoutCoverAndInlineUrlCardOpenResolvedUrls() {
        val opened = mutableListOf<String>()
        val webpage =
            LinkPreview(
                kind = LinkPreviewKind.Webpage,
                title = "技术文档页面",
                url = "https://docs.example.org/spec",
                sourceHost = "docs.example.org",
            )
        val item =
            StatusCardItem(
                id = "2",
                author = Author("2", "作者", null),
                timeLabel = "",
                spans = listOf(TextSpan.Plain("查看 "), TextSpan.Accent("http://t.cn/Doc1"), TextSpan.Plain(" 详情")),
                linkPreview = webpage,
                urlCards = listOf(UrlCard("在线文档", "https://docs.example.org/inline", "https://t.cn/Doc1")),
            )
        assertEquals("查看 在线文档 ↗ 详情", item.visibleSpans.joinToString("") { it.text })
        compose.setContent {
            MaterialTheme {
                ArticleCard(item, RichTextActions({}, {}, { opened += it }), enabled = true)
            }
        }
        compose.onNodeWithText("docs.example.org", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("技术文档页面").performClick()
        assertEquals(listOf(webpage.url), opened)
    }
}
