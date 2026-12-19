package com.weiboreopen.app.ui.detail

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.weiboreopen.core.StatusEditRevision
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EditHistoryFeedbackTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun failedHistoryOffersDirectRetryAndOnlySuccessfulEmptyResponseShowsEmptyState() {
        val error = mutableStateOf<String?>("暂时无法读取编辑记录")
        compose.setContent {
            MaterialTheme {
                EditHistoryDialog(emptyList(), false, {}, error.value, { error.value = null })
            }
        }
        compose.onNodeWithText("暂时无法读取编辑记录").assertIsDisplayed()
        compose.onNodeWithText("还没有编辑记录").assertDoesNotExist()
        compose.onNodeWithText("重试").performClick()
        compose.onNodeWithText("暂时无法读取编辑记录").assertDoesNotExist()
        compose.onNodeWithText("还没有编辑记录").assertIsDisplayed()
    }

    @Test
    fun serverOrderRevisionsRenderTimestampVisibilityChangeAndLoadMoreWithoutFakeVersion() {
        var loadMoreClicks = 0
        val editedAt = Instant.parse("2026-12-19T02:25:00Z")
        val visibilityAt = Instant.parse("2026-12-19T02:22:00Z")
        val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())
        val revisions =
            listOf(
                StatusEditRevision(version = null, text = "最新版正文", editedAt = editedAt),
                StatusEditRevision(
                    version = null,
                    text = "将微博设为公开",
                    editedAt = visibilityAt,
                    isVisibilityChange = true,
                ),
            )
        compose.setContent {
            MaterialTheme {
                EditHistoryDialog(
                    revisions = revisions,
                    loading = false,
                    onDismiss = {},
                    onLoadMore = { loadMoreClicks++ },
                )
            }
        }
        compose.onNodeWithText(formatter.format(editedAt)).assertIsDisplayed()
        compose.onNodeWithText("可见范围变更 · ${formatter.format(visibilityAt)}").assertIsDisplayed()
        compose.onNodeWithText("版本 1", substring = true).assertDoesNotExist()
        compose.onNodeWithText("最新版正文").assertIsDisplayed()
        compose.onNodeWithText("将微博设为公开").assertIsDisplayed()
        compose.onNodeWithText("加载更多").performClick()
        assertEquals(1, loadMoreClicks)
    }
}
