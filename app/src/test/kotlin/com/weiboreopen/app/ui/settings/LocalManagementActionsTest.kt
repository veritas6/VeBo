package com.weiboreopen.app.ui.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.weiboreopen.core.AdSignals
import com.weiboreopen.core.Author
import com.weiboreopen.core.BrowseHistoryItem
import com.weiboreopen.core.PostDetails
import com.weiboreopen.core.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LocalManagementActionsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun historyCancelKeepsBothEntriesAndRemoveOnlyDeletesOne() {
        var items by mutableStateOf(listOf(history("1", "第一条记录"), history("2", "第二条记录")))
        compose.setContent {
            MaterialTheme {
                BrowseHistoryScreen(
                    items,
                    {},
                    { id -> items = items.filterNot { it.status.id == id } },
                    { items = emptyList() },
                    {},
                )
            }
        }
        compose.onNodeWithText("清空").performClick()
        compose.onNodeWithText("将删除本机全部浏览记录，不影响微博。").assertExists()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("第一条记录").assertExists()
        compose.onNodeWithText("第二条记录").assertExists()
        compose.onAllNodesWithContentDescription("移除此条浏览记录")[0].performClick()
        compose.onNodeWithText("仅移除本地浏览记录，不影响微博。").assertExists()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("第一条记录").assertExists()
        compose.onNodeWithText("第二条记录").assertExists()
        compose.onAllNodesWithContentDescription("移除此条浏览记录")[0].performClick()
        compose.onNodeWithText("删除").performClick()
        compose.onNodeWithText("第一条记录").assertDoesNotExist()
        compose.onNodeWithText("第二条记录").assertExists()
    }

    @Test
    fun emptyAccountsHaveOneAddActionBelowExplanation() {
        var additions = 0
        compose.setContent {
            MaterialTheme {
                AccountManageScreen(emptyList(), {}, { additions++ }, {}, {}, {})
            }
        }
        assertEquals(1, compose.onAllNodesWithText("添加账号").fetchSemanticsNodes().size)
        val explanation = compose.onNodeWithText("还没有账号，可添加一个账号开始使用。").fetchSemanticsNode().boundsInRoot
        val add = compose.onNodeWithText("添加账号")
        assertTrue(add.fetchSemanticsNode().boundsInRoot.top >= explanation.bottom)
        add.performClick()
        compose.runOnIdle { assertEquals(1, additions) }
    }

    private fun history(
        id: String,
        body: String,
    ): BrowseHistoryItem =
        BrowseHistoryItem(
            Status(
                id,
                id,
                Author("test-$id", "测试作者", null),
                body,
                null,
                PostDetails(false, AdSignals(false, null, null, null, false, false), false, false),
                emptyList(),
                null,
            ),
            0,
        )
}
