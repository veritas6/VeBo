package com.weiboreopen.app.ui.detail

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.weiboreopen.app.design.LocalReducedMotion
import com.weiboreopen.app.ui.components.RichTextActions
import com.weiboreopen.app.ui.components.StatusCardActions
import com.weiboreopen.app.ui.components.StatusCardItem
import com.weiboreopen.app.ui.components.StatusEngagement
import com.weiboreopen.app.ui.compose.ComposeMode
import com.weiboreopen.core.Author
import com.weiboreopen.core.TextSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommentActionAndSubFloorTest {
    @get:Rule
    val compose = createComposeRule()

    private val author = Author("6005", "顶楼作者", null)

    @Test
    fun commentHelpersFormatPlainBodyRepostPrefillAndReportUrl() {
        val root =
            CommentItem(
                id = "301",
                author = author,
                spans =
                    listOf(
                        TextSpan.Plain("原评论 "),
                        TextSpan.InlineEmoji("[doge]", "https://face.t.sinajs.cn/d.png"),
                    ),
                timeLabel = "12-19 10:00",
            )
        val reply = sampleComment("401", "6004", "子回复作者", "赞同这个说法")
        val alreadyChained = sampleComment("402", "6004", "子回复作者", "补充一下 //@顶楼作者:原评论")

        assertEquals("原评论 [doge]", root.plainBody())
        assertEquals("//@顶楼作者:原评论 [doge]", commentRepostPrefill(CommentMenuTarget(root)))
        assertEquals(
            "//@子回复作者:赞同这个说法 //@顶楼作者:原评论 [doge]",
            commentRepostPrefill(CommentMenuTarget(reply, root)),
        )
        assertEquals(
            "//@子回复作者:补充一下 //@顶楼作者:原评论",
            commentRepostPrefill(CommentMenuTarget(alreadyChained, root)),
        )
        assertEquals(
            "https://service.account.weibo.com/reportspam?rid=401&type=2&from=1FFFF96039",
            commentReportUrl("401"),
        )
        assertNull(commentReportUrl(""))
        assertNull(commentReportUrl("abc-401"))
        assertNull(commentReportUrl("401&type=1"))
    }

    @Test
    fun statusDetailDialogDispatchesAllFourActionsForRootAndSubFloorComments() {
        val reply = sampleComment("401", "6004", "子回复作者", "楼中楼子回复正文")
        val root = sampleComment("301", author.id, author.name, "主评论正文内容").copy(replies = listOf(reply), replyCount = 1)
        val status = sampleStatus()
        var uiState by mutableStateOf(DetailUiState(status = StatusDetailItem(status), comments = listOf(root)))
        val composed = mutableListOf<ComposeMode>()
        val reposted = mutableListOf<CommentMenuTarget>()
        val copied = mutableListOf<CommentMenuTarget>()
        val reported = mutableListOf<CommentMenuTarget>()

        compose.setContent {
            MaterialTheme {
                StatusDetailScreen(
                    state = uiState,
                    actions = sampleDetailActions(composed::add, reposted::add, copied::add, reported::add),
                )
            }
        }

        compose.onNodeWithText("主评论正文内容").performClick()
        compose.onNodeWithTag("comment-action-dialog").assertIsDisplayed()
        clickDialogAction("转发")
        compose.onNodeWithTag("comment-action-dialog").assertDoesNotExist()

        compose.onNodeWithText("主评论正文内容").performClick()
        clickDialogAction("复制")

        compose.onNodeWithText("主评论正文内容").performClick()
        clickDialogAction("投诉")

        compose.runOnIdle {
            uiState = uiState.copy(subFloor = SubFloorUiState(floorId = "301", replies = listOf(reply)))
        }
        val subFloorReply = hasText("楼中楼子回复正文") and hasAnyAncestor(hasTestTag("subfloor-list"))
        compose.onNode(subFloorReply).performClick()
        compose.onNodeWithTag("comment-action-dialog").assertIsDisplayed()
        clickDialogAction("回复")

        compose.onNode(subFloorReply).performClick()
        clickDialogAction("转发")

        compose.runOnIdle {
            assertEquals(listOf(ComposeMode.Reply("1005", "401", "子回复作者")), composed)
            assertEquals(listOf(CommentMenuTarget(root, null), CommentMenuTarget(reply, root)), reposted)
            assertEquals(listOf(CommentMenuTarget(root, null)), copied)
            assertEquals(listOf(CommentMenuTarget(root, null)), reported)
        }
    }

    @Test
    fun subFloorScrollsToOffscreenTargetReplyOnceAndDoesNotRelocateAfterPagination() {
        val floor = sampleComment("301", author.id, author.name, "顶楼评论").copy(replyCount = 24)
        val replies =
            (1..24).map { index ->
                sampleComment("r$index", "u$index", "用户$index", "第 $index 条子回复正文内容，用于拉高列表高度测试定位")
            }
        val located = mutableListOf<Pair<String, String>>()
        var subState by mutableStateOf(
            SubFloorUiState(
                floorId = "301",
                replies = replies,
                targetReplyId = "r18",
                targetPreview = replies[17],
            ),
        )
        val interactions =
            sampleSubFloorInteractions { floorId, replyId ->
                located += floorId to replyId
                subState = subState.copy(targetLocated = true)
            }

        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalReducedMotion provides true) {
                    SubFloorSheet(floor, subState, interactions)
                }
            }
        }

        compose.waitUntil(5_000) { located.isNotEmpty() }
        compose.onNodeWithText("第 18 条子回复正文内容，用于拉高列表高度测试定位").assertIsDisplayed()
        assertEquals(listOf("301" to "r18"), located)

        compose.runOnIdle {
            subState = subState.copy(replies = replies + sampleComment("r25", "u25", "用户25", "第 25 条追加回复"))
        }
        compose.waitForIdle()
        assertEquals(listOf("301" to "r18"), located)
    }

    @Test
    fun subFloorShowsPinnedPreviewWhenTargetMissingFromPageOneAndDeduplicatesOnLoad() {
        val floor = sampleComment("301", author.id, author.name, "顶楼评论").copy(replyCount = 5)
        val pageOne = listOf(sampleComment("r1", "u1", "第一页回复", "第一页其他回复"))
        val previewTarget = sampleComment("r9", "u9", "预览回复作者", "来自预览但不在第一页的回复")
        var subState by mutableStateOf(
            SubFloorUiState(
                floorId = "301",
                replies = pageOne,
                hasMore = true,
                targetReplyId = "r9",
                targetPreview = previewTarget,
            ),
        )
        val interactions = sampleSubFloorInteractions { _, _ -> subState = subState.copy(targetLocated = true) }

        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalReducedMotion provides true) {
                    SubFloorSheet(floor, subState, interactions)
                }
            }
        }

        compose.onNodeWithTag("subfloor-pinned-preview").assertIsDisplayed()
        compose.onNodeWithText("所选回复").assertIsDisplayed()
        compose.onNodeWithText("来自预览但不在第一页的回复").assertIsDisplayed()

        compose.runOnIdle {
            subState = subState.copy(replies = pageOne + previewTarget, hasMore = false)
        }
        compose.waitForIdle()
        compose.onNodeWithTag("subfloor-pinned-preview").assertDoesNotExist()
        compose.onNodeWithText("来自预览但不在第一页的回复").assertIsDisplayed()
    }

    private fun clickDialogAction(label: String) {
        compose
            .onNode(hasText(label) and hasAnyAncestor(hasTestTag("comment-action-dialog")))
            .assertIsDisplayed()
            .performClick()
    }

    private fun sampleComment(
        id: String,
        uid: String,
        name: String,
        text: String,
    ) = CommentItem(
        id = id,
        author = Author(uid, name, null),
        spans = listOf(TextSpan.Plain(text)),
        timeLabel = "12-19 10:00",
    )

    private fun sampleStatus() =
        StatusCardItem(
            id = "1005",
            author = Author("6001", "博主", null),
            timeLabel = "12-19 09:00",
            spans = listOf(TextSpan.Plain("微博正文")),
            engagement = StatusEngagement(0, 1, 0),
        )

    private fun sampleDetailActions(
        onCompose: (ComposeMode) -> Unit,
        onRepost: (CommentMenuTarget) -> Unit,
        onCopy: (CommentMenuTarget) -> Unit,
        onReport: (CommentMenuTarget) -> Unit,
    ) = DetailScreenActions(
        status =
            StatusCardActions(
                text = RichTextActions({}, {}, {}),
                onOpenDetail = {},
                onOpenImage = { _, _ -> },
                onOpenVideo = { _, _ -> },
                onEngagement = { _, _ -> },
                onRemovalRequested = { _, _ -> },
                onRemovalFinished = {},
            ),
        comments =
            DetailCommentActions(
                onSort = {},
                onLoadMore = {},
                onLike = {},
                onOpenImage = { _, _ -> },
                onOpenFloor = {},
                onCloseFloor = {},
                onLoadMoreReplies = {},
            ),
        onBack = {},
        onRetry = {},
        onLoadLongText = {},
        onCompose = onCompose,
        onCommentRepost = onRepost,
        onCommentCopy = onCopy,
        onCommentReport = onReport,
    )

    private fun sampleSubFloorInteractions(onLocated: (String, String) -> Unit) =
        CommentInteractions(
            RichTextActions({}, {}, {}),
            DetailCommentActions(
                onSort = {},
                onLoadMore = {},
                onLike = {},
                onOpenImage = { _, _ -> },
                onOpenFloor = {},
                onCloseFloor = {},
                onLoadMoreReplies = {},
                onTargetLocated = onLocated,
            ),
            onReply = {},
        )
}
