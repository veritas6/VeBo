package com.weiboreopen.app.ui.compose

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.weiboreopen.core.DraftMode
import com.weiboreopen.core.DraftPost
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DraftBoxConfirmTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun cancelPreservesDraftAndOnlyExplicitConfirmationRemovesIt() {
        var drafts by mutableStateOf(listOf(DraftPost("draft-a", DraftMode.Publish, text = "keep me")))
        val deleted = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                DraftBoxScreen(
                    drafts,
                    DraftBoxActions({}, {}, { id ->
                        deleted.add(id)
                        drafts = drafts.filterNot { it.id == id }
                    }, {}),
                )
            }
        }
        compose.onNodeWithContentDescription("删除").performClick()
        compose.onNodeWithText("删除这条草稿？").assertExists()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("keep me").assertExists()
        assertEquals(emptyList<String>(), deleted)
        compose.onNodeWithContentDescription("删除").performClick()
        compose.onNodeWithText("删除").performClick()
        compose.onNodeWithText("还没有草稿").assertExists()
        assertEquals(listOf("draft-a"), deleted)
    }

    @Test
    fun savedActiveDraftIsVisibleAndNotDeletable() {
        val current = DraftPost("current", DraftMode.Publish, text = "active body")
        val other = DraftPost("other", DraftMode.Publish, text = "previous body")
        val opened = mutableListOf<String>()
        val deleted = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                DraftBoxScreen(
                    listOf(current, other),
                    DraftBoxActions({}, { opened.add(it.id) }, { deleted.add(it) }, {}),
                    activeDraftId = current.id,
                )
            }
        }
        compose.onNodeWithText("正在编辑").assertExists()
        compose.onNodeWithText("active body").performClick()
        assertEquals(listOf(current.id), opened)
        assertEquals(1, compose.onAllNodesWithContentDescription("删除").fetchSemanticsNodes().size)
        compose.onNodeWithContentDescription("删除").performClick()
        compose.onNodeWithText("删除").performClick()
        assertEquals(listOf(other.id), deleted)
        compose.onNodeWithText("active body").assertExists()
    }

    @Test
    fun clearConfirmationDoesNotIncludeNewlyArrivingDraft() {
        val first = DraftPost("first", DraftMode.Publish, text = "first draft")
        val newer = DraftPost("new", DraftMode.Publish, text = "new draft")
        var drafts by mutableStateOf(listOf(first))
        val confirmed = mutableListOf<Set<String>>()
        compose.setContent {
            MaterialTheme {
                DraftBoxScreen(
                    drafts,
                    DraftBoxActions({}, {}, {}, {}, { ids ->
                        confirmed.add(ids)
                        drafts = drafts.filterNot { it.id in ids }
                    }),
                )
            }
        }
        compose.onNodeWithContentDescription("清空").performClick()
        compose.runOnIdle { drafts = drafts + newer }
        compose.onNodeWithText("清空").performClick()
        compose.onNodeWithText(newer.text).assertExists()
        compose.onNodeWithText(first.text).assertDoesNotExist()
        assertEquals(listOf(setOf(first.id)), confirmed)
    }
}
