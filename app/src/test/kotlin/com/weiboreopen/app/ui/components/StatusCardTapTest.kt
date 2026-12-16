package com.weiboreopen.app.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.ReaderStyle
import com.weiboreopen.core.ArticlePreview
import com.weiboreopen.core.Author
import com.weiboreopen.core.FeedReadingPreferences
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.TextSpan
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
class StatusCardTapTest {
    @get:Rule
    val compose = createComposeRule()

    private val events = mutableListOf<String>()
    private val original = StatusCardItem("original", Author("a", "原作者", null), "刚刚", listOf(TextSpan.Plain("原文")))
    private val post =
        StatusCardItem(
            "post",
            Author("b", "作者", null),
            "刚刚",
            listOf(TextSpan.Plain("转发正文")),
            quote = StatusQuote.Visible(original),
        )
    private val actions =
        StatusCardActions(
            text = RichTextActions({}, { events += "user $it" }, {}),
            onOpenDetail = { events += "detail $it" },
            onOpenImage = { id, index -> events += "image $id $index" },
            onOpenVideo = { _, _ -> },
            onEngagement = { id, action -> events += "$action $id" },
            onRemovalRequested = { _, _ -> },
            onRemovalFinished = {},
            onOpenMoreSheet = { events += "more $it" },
            onOpenRepostDetail = { events += "quote $it" },
        )
    private val card get() = compose.onNodeWithTag("card")

    @Test
    fun quoteArticleSeparatesTapFromHoldSwipeAndPadding() {
        val article = ArticlePreview("文章标题", "https://weibo.com/ttarticle/p/show?id=123", "123")
        val repost = post.copy(quote = StatusQuote.Visible(original.copy(article = article)))
        val handlers = actions.copy(text = actions.text.copy(onUrlClick = { events += it }))
        compose.setContent { MaterialTheme { StatusCard(repost, handlers, Modifier.testTag("card")) } }
        val target = compose.onNodeWithText(article.title)
        target.performTouchInput { longClick() }
        target.performTouchInput { swipe(centerLeft, centerRight) }
        target.performTouchInput { click() }
        tapQuotePadding()
        assertEvents(article.url, "quote original")
    }

    @Test
    fun marginsAndHeaderGapOpenPostOnceEvenWithEngagementHidden() {
        compose.setContent {
            val style = ReaderStyle(feedReading = FeedReadingPreferences(showEngagement = false))
            CompositionLocalProvider(LocalReaderStyle provides style) {
                MaterialTheme { StatusCard(post, actions, Modifier.testTag("card")) }
            }
        }
        card.performTouchInput { click(Offset(4.dp.toPx(), centerY)) }
        card.performTouchInput { click(Offset(34.dp.toPx(), bottom - 12.dp.toPx())) }
        card.performTouchInput { click(Offset(right - 100.dp.toPx(), 35.dp.toPx())) }
        compose.onNodeWithText("转发正文").performTouchInput { click() }
        assertEvents("detail post", "detail post", "detail post", "detail post")
    }

    @Test
    fun sixLinePreviewExpandsAndCollapsesWithoutOpeningDetail() {
        val body = (1..9).joinToString("\n") { "第 $it 行" }
        compose.setContent {
            var expanded by remember { mutableStateOf(false) }
            val inline = InlineFullText(expanded, loading = false, failed = false) { expanded = !expanded }
            val item = post.copy(spans = listOf(TextSpan.Plain(body)), quote = null, inlineText = inline)
            MaterialTheme { StatusCard(item, actions, Modifier.testTag("card")) }
        }
        compose.onNodeWithText("展开全文").assertExists()
        val previewHeight = card.fetchSemanticsNode().size.height
        compose.onNodeWithText("展开全文").performTouchInput { click() }
        compose.onNodeWithText("收起").assertExists()
        assertTrue(card.fetchSemanticsNode().size.height > previewHeight)
        compose.onNodeWithText(body).performTouchInput { click() }
        compose.onNodeWithText("收起").performTouchInput { click() }
        compose.onNodeWithText("展开全文").assertExists()
        assertEquals(previewHeight, card.fetchSemanticsNode().size.height)
        assertEvents("detail post")
    }

    @Test
    fun inlineQuoteToggleLeavesPaddingAndAuthorTargetsIntact() {
        compose.setContent {
            var expanded by remember { mutableStateOf(false) }
            val quote =
                original.copy(
                    spans = listOf(TextSpan.Plain(if (expanded) "原文全文" else "原文")),
                    isLongText = true,
                    inlineText = InlineFullText(expanded, loading = false, failed = false) { expanded = !expanded },
                )
            MaterialTheme { StatusCard(post.copy(quote = StatusQuote.Visible(quote)), actions) }
        }
        compose.onNodeWithText("展开全文").performTouchInput { click() }
        compose.onNodeWithText("原文全文", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("@原作者").performTouchInput { click() }
        tapQuotePadding()
        compose.onNodeWithText("收起").performTouchInput { click() }
        compose.onNodeWithText("原文全文", useUnmergedTree = true).assertDoesNotExist()
        assertEvents("user a", "quote original")
    }

    @Test
    fun quotePaddingAuthorExpansionAndMediaKeepTheirOwnTargets() {
        val picture = PostMedia.Picture("file:///offline-picture.jpg", null, null)
        val quote = original.copy(isLongText = true, media = listOf(picture))
        compose.setContent {
            MaterialTheme { StatusCard(post.copy(quote = StatusQuote.Visible(quote)), actions) }
        }
        tapQuotePadding()
        compose.onNodeWithText("@原作者").performTouchInput { click() }
        compose.onNodeWithText("展开全文").performTouchInput { click() }
        compose.onNodeWithContentDescription("查看图片 1").performTouchInput { click() }
        assertEvents("quote original", "user a", "quote original", "image original 0")
    }

    @Test
    fun detailDoesNotReopenItselfAndQuoteCanUseRegularDetailCallback() {
        compose.setContent {
            MaterialTheme {
                StatusContent(
                    post,
                    actions.copy(onOpenRepostDetail = null),
                    Modifier.testTag("card"),
                    presentation = StatusBodyPresentation(expandable = false, showEngagement = false),
                )
            }
        }
        card.performTouchInput { click(Offset(4.dp.toPx(), centerY)) }
        compose.onNodeWithText("转发正文").performTouchInput { click() }
        tapQuotePadding()
        assertEvents("detail original")
    }

    @Test
    fun childTapsAndLongPressNeverTriggerAnExtraOpen() {
        compose.setContent {
            CompositionLocalProvider(LocalReaderStyle provides ReaderStyle(longPressToLike = true)) {
                MaterialTheme { StatusCard(post, actions, Modifier.testTag("card")) }
            }
        }
        card.performTouchInput { click(Offset(34.dp.toPx(), 35.dp.toPx())) }
        compose.onNodeWithText("作者").performTouchInput { click() }
        compose.onNodeWithContentDescription("更多").performTouchInput { click() }
        compose.onNodeWithContentDescription("转发").performTouchInput { click() }
        compose.onNodeWithContentDescription("评论").performTouchInput { click() }
        compose.onNodeWithContentDescription("点赞").performTouchInput { longClick() }
        compose.onNodeWithContentDescription("收藏").performTouchInput { click() }
        assertEvents("user b", "user b", "more post", "Repost post", "detail post", "Like post", "Favorite post")
    }

    @Test
    fun scrollStartingInEmptyGutterDoesNotNavigate() {
        val scroll = ScrollState(0)
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(scroll)) {
                    StatusCard(post, actions, Modifier.testTag("card"))
                    Spacer(Modifier.height(1000.dp))
                }
            }
        }
        card.performTouchInput {
            val start = Offset(34.dp.toPx(), bottom - 12.dp.toPx())
            swipe(start, start.copy(y = 12.dp.toPx()))
        }
        compose.runOnIdle { assertTrue(scroll.value > 0) }
        assertEvents()
    }

    private fun tapQuotePadding() {
        val quote = SemanticsMatcher("打开原微博") { it.config.getOrNull(SemanticsActions.OnClick)?.label == "打开原微博" }
        compose.onNode(quote).performTouchInput { click(Offset(right - 6.dp.toPx(), centerY)) }
    }

    private fun assertEvents(vararg expected: String) {
        compose.runOnIdle { assertEquals(expected.toList(), events) }
    }
}
