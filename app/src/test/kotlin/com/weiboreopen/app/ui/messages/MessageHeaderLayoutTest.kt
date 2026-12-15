package com.weiboreopen.app.ui.messages

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.weiboreopen.core.MessageCategory
import com.weiboreopen.core.UnreadSummary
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
class MessageHeaderLayoutTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun notificationTitleAndCountFitBetweenVisibleActions() {
        var category by mutableStateOf(MessageCategory.Mentions)
        val unread = UnreadSummary(comments = 12, mentions = 12, likes = 12)
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(360.dp)) {
                    MessagesScreen(MessagesUiState(activeCategory = category, unread = unread), {})
                }
            }
        }
        for (item in listOf(MessageCategory.Mentions, MessageCategory.Comments, MessageCategory.Likes)) {
            compose.runOnIdle { category = item }
            val label = MessagesUiState(unread = unread).categoryLabel(item)
            val title = compose.onNodeWithText(label).fetchSemanticsNode().boundsInRoot
            val back = compose.onNodeWithContentDescription("返回").fetchSemanticsNode().boundsInRoot
            val search = compose.onNodeWithContentDescription("搜索").fetchSemanticsNode().boundsInRoot
            assertTrue(title.width > back.width)
            assertTrue(title.height <= back.height)
            assertTrue(back.right <= title.left)
            assertTrue(title.right <= search.left)
            assertTrue(search.width >= back.width)
        }
    }
}
