package com.weiboreopen.app.ui.detail

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.ReaderStyle
import com.weiboreopen.app.toDetailCommentItem
import com.weiboreopen.app.ui.components.LocalReadingSelectionEnabled
import com.weiboreopen.app.ui.components.RichBodySelectionUiTest
import com.weiboreopen.app.ui.components.RichTextActions
import com.weiboreopen.core.Author
import com.weiboreopen.core.Comment
import com.weiboreopen.core.MediaReadingPreferences
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.TextSpan
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w320dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommentFloorItemTest {
    @get:Rule
    val compose = createComposeRule()

    private val pictures = listOf("z", "a", "b", "c").map { "file:///android_asset/test-comment-$it.png" }
    private val author = Author("fixture-author", "测试作者", null)

    @Test
    fun orderedPicturesAndHiddenPictureButtonOpenTheSameAlbum() {
        val source = Comment("floor", author, "合成评论", emptyList(), picUrl = pictures.first(), pictureUrls = pictures)
        val item = runBlocking { source.toDetailCommentItem(emptyMap()) }
        val showPictures = mutableStateOf(true)
        val opened = mutableListOf<Pair<List<String>, Int>>()
        val interactions =
            CommentInteractions(
                RichTextActions({}, {}, {}),
                DetailCommentActions(
                    onSort = {},
                    onLoadMore = {},
                    onLike = {},
                    onOpenImage = { comment, index -> opened += comment.pictures.map(PostMedia.Picture::url) to index },
                    onOpenFloor = {},
                    onCloseFloor = {},
                    onLoadMoreReplies = {},
                ),
                onReply = {},
            )
        compose.setContent {
            MaterialTheme {
                val mediaReading = MediaReadingPreferences(showCommentPictures = showPictures.value)
                val style = ReaderStyle(mediaReading = mediaReading)
                CompositionLocalProvider(LocalReaderStyle provides style) {
                    CommentFloorItem(item, interactions)
                }
            }
        }
        pictures.indices.forEach { index ->
            compose.onNodeWithContentDescription("查看评论图片 ${index + 1}").assertIsDisplayed().performClick()
        }
        compose.runOnIdle { showPictures.value = false }
        compose.onNodeWithContentDescription("查看评论图片 1").assertDoesNotExist()
        compose.onNodeWithText("查看 4 张图片").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(pictures.indices.map { pictures to it } + listOf(pictures to 0), opened)
        }
    }

    @Test
    fun pictureOnlyReplyHasAnAccessiblePreviewAndOpensItsOwnImage() {
        val reply = Comment("child", author, "", emptyList(), pictureUrls = pictures.take(1))
        val root = Comment("root", author, "主楼", listOf(reply))
        val item = runBlocking { root.toDetailCommentItem(emptyMap()) }
        var opened: String? = null
        val actions =
            DetailCommentActions(
                onSort = {},
                onLoadMore = {},
                onLike = {},
                onOpenImage = { comment, index -> opened = comment.pictures[index].url },
                onOpenFloor = {},
                onCloseFloor = {},
                onLoadMoreReplies = {},
            )
        val interactions = CommentInteractions(RichTextActions({}, {}, {}), actions) {}
        compose.setContent { MaterialTheme { CommentFloorItem(item, interactions, showPreviews = true) } }
        compose
            .onNodeWithContentDescription("查看评论图片 1")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(120.dp)
            .performClick()
        compose.runOnIdle { assertEquals(pictures.first(), opened) }
    }

    @Test
    fun detailMappingKeepsNestedAlbumsAndLegacySingleImages() {
        val reply = Comment("reply", author, "合成回复", emptyList(), pictureUrls = pictures)
        val root = Comment("floor", author, "合成评论", listOf(reply), picUrl = pictures.last(), totalReplies = 1)
        val item = runBlocking { root.toDetailCommentItem(emptyMap()) }
        assertEquals(listOf(pictures.last()), item.pictures.map(PostMedia.Picture::url))
        val mappedReply = item.replies.single()
        assertEquals(pictures, mappedReply.pictures.map(PostMedia.Picture::url))
    }

    @Test
    fun mainCommentOpensMenuWhilePreviewRepliesTargetSubFloorAndInnerControlsStayIsolated() {
        val replyA = sampleReply("r1", "u2", "回复甲", "第一条预览回复")
        val replyB = sampleReply("r2", "u3", "回复乙", "第二条预览回复")
        val floor =
            CommentItem(
                id = "c1",
                author = author,
                spans = listOf(TextSpan.Plain("主评论正文")),
                timeLabel = "12-19 10:00",
                replies = listOf(replyA, replyB),
                replyCount = 3,
            )
        val menuTargets = mutableListOf<CommentMenuTarget>()
        val openedReplies = mutableListOf<Pair<String, String>>()
        val openedFloors = mutableListOf<String>()
        val openedUsers = mutableListOf<String>()
        val replied = mutableListOf<String>()
        val liked = mutableListOf<String>()
        val interactions =
            CommentInteractions(
                RichTextActions(onUserClick = { openedUsers += it }, onTopicClick = {}, onUrlClick = {}),
                DetailCommentActions(
                    onSort = {},
                    onLoadMore = {},
                    onLike = { liked += it.id },
                    onOpenImage = { _, _ -> },
                    onOpenFloor = { openedFloors += it.id },
                    onCloseFloor = {},
                    onLoadMoreReplies = {},
                    onOpenReply = { parent, target -> openedReplies += parent.id to target.id },
                    onShowCommentMenu = { menuTargets += it },
                ),
                onReply = { replied += it.id },
            )
        compose.setContent { MaterialTheme { CommentFloorItem(floor, interactions, showPreviews = true) } }

        compose.onNodeWithText("主评论正文").performClick()
        compose.onNodeWithText("第一条预览回复").performClick()
        compose.onNodeWithText("第二条预览回复").performClick()
        compose.onNodeWithText("查看全部 3 条回复").performClick()
        val avatarMatcher =
            SemanticsMatcher("click 打开作者主页") {
                it.config.getOrNull(SemanticsActions.OnClick)?.label == "打开作者主页"
            }
        compose.onNode(avatarMatcher).performClick()
        compose.onNodeWithText("回复").performClick()
        compose.onNodeWithContentDescription("点赞").performClick()

        compose.runOnIdle {
            assertEquals(listOf(CommentMenuTarget(floor, null)), menuTargets)
            assertEquals(listOf("c1" to "r1", "c1" to "r2"), openedReplies)
            assertEquals(listOf("c1"), openedFloors)
            assertEquals(listOf("fixture-author"), openedUsers)
            assertEquals(listOf("c1"), replied)
            assertEquals(listOf("c1"), liked)
        }
    }

    private fun sampleReply(
        id: String,
        uid: String,
        name: String,
        text: String,
    ) = CommentItem(
        id = id,
        author = Author(uid, name, null),
        spans = listOf(TextSpan.Plain(text)),
        timeLabel = "12-19 10:01",
    )

    @Test
    @Config(shadows = [RichBodySelectionUiTest.SelectionMagnifierShadow::class])
    fun longPressSelectionDoesNotTriggerCommentMenu() {
        val comment =
            CommentItem(
                id = "c2",
                author = author,
                spans = listOf(TextSpan.Plain("长按选择复制正文测试")),
                timeLabel = "12-19 10:10",
            )
        val menuTargets = mutableListOf<CommentMenuTarget>()
        val interactions =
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
                    onShowCommentMenu = { menuTargets += it },
                ),
                onReply = {},
            )
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalReadingSelectionEnabled provides true) {
                    CommentFloorItem(comment, interactions)
                }
            }
        }
        compose.onNodeWithText("长按选择复制正文测试").performTouchInput { longClick() }
        compose.runOnIdle { assertTrue(menuTargets.isEmpty()) }
    }
}
