package com.weiboreopen.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.TextLayoutResult
import com.weiboreopen.app.design.WeiboDesignTheme
import com.weiboreopen.app.ui.discover.DiscoverAction
import com.weiboreopen.app.ui.discover.DiscoverBrowsePositions
import com.weiboreopen.app.ui.discover.DiscoverBrowseTab
import com.weiboreopen.app.ui.discover.DiscoverLists
import com.weiboreopen.app.ui.discover.DiscoverScreen
import com.weiboreopen.app.ui.discover.DiscoverUiState
import com.weiboreopen.app.ui.discover.HotTopicRow
import com.weiboreopen.app.ui.messages.MessageListState
import com.weiboreopen.app.ui.messages.MessagesAction
import com.weiboreopen.app.ui.messages.MessagesScreen
import com.weiboreopen.app.ui.messages.MessagesUiState
import com.weiboreopen.core.Author
import com.weiboreopen.core.MessageCategory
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
class PullToRefreshConsistencyTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val discoveryList = hasScrollAction() and SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)

    @Test
    fun standaloneSearchHasOneHeaderAndOnlyTheRanking() {
        var closed = false
        val actions = mutableListOf<DiscoverAction>()
        val hidden = mutableStateOf(false)
        val lists = DiscoverLists(LazyListState(), LazyListState(), LazyListState(), emptyList(), emptyList())
        compose.setContent {
            WeiboDesignTheme(darkTheme = true) {
                DiscoverScreen(
                    DiscoverUiState(
                        recentSearches = listOf("星空", "海边", "晚风", "月光"),
                        hotTopics = listOf(HotTopicRow(1, "星河", "1200", null)),
                        hideSearchHotTopics = hidden.value,
                    ),
                    { actions.add(it) },
                    lists,
                    onBack = { closed = true },
                )
            }
        }
        compose.onNodeWithContentDescription("搜索用户和微博").assertExists()
        compose.onNodeWithText("搜索微博").assertDoesNotExist()
        compose.onNodeWithText("热门动态").assertDoesNotExist()
        compose.onNodeWithText("星河").assertExists()
        val heading = mutableListOf<TextLayoutResult>()
        val topic = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("热搜榜").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(heading) }
        val topicText = compose.onNodeWithText("星河", useUnmergedTree = true)
        topicText.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(topic) }
        val topicStyle = topic[0].layoutInput.style
        val headingStyle = heading[0].layoutInput.style
        assertEquals(topicStyle.color, headingStyle.color)
        compose.runOnIdle { hidden.value = true }
        compose.onNodeWithText("热搜榜").assertDoesNotExist()
        compose.onNodeWithText("查看全部 4 条").assertDoesNotExist()
        val first = compose.onNodeWithText("星空")
        val second = compose.onNodeWithText("海边")
        assertEquals(first.fetchSemanticsNode().boundsInRoot.top, second.fetchSemanticsNode().boundsInRoot.top)
        first.performClick()
        compose.onNodeWithContentDescription("删除搜索记录：海边").performClick()
        assertEquals(listOf(DiscoverAction.SubmitSearch("星空"), DiscoverAction.DeleteRecent("海边")), actions)
        compose.onNodeWithContentDescription("返回").performClick()
        compose.runOnIdle { assertTrue(closed) }
    }

    @Test
    fun hotSearchKeepsOneRowWithAndWithoutRankings() {
        val hidden = mutableStateOf(false)
        val lists = DiscoverLists(LazyListState(), LazyListState(), LazyListState(), emptyList(), emptyList())
        val actions = mutableListOf<DiscoverAction>()
        compose.setContent {
            WeiboDesignTheme(darkTheme = false) {
                DiscoverScreen(
                    DiscoverUiState(
                        recentSearches = listOf("星空", "海边", "晚风", "月光"),
                        hideSearchHotTopics = hidden.value,
                    ),
                    { actions.add(it) },
                    lists,
                )
            }
        }
        for (hide in listOf(false, true)) {
            compose.runOnIdle { hidden.value = hide }
            compose.onNodeWithText("查看全部 4 条").assertDoesNotExist()
            val first = compose.onNodeWithText("星空").fetchSemanticsNode().boundsInRoot
            val second = compose.onNodeWithText("海边").fetchSemanticsNode().boundsInRoot
            assertEquals(first.top, second.top)
            assertTrue(second.left > first.left)
        }
        compose.onNodeWithContentDescription("清空搜索记录").performClick()
        compose.onNodeWithText("确认").performClick()
        assertTrue(DiscoverAction.ClearRecent in actions)
    }

    @Test
    fun shortHotFeedDoesNotClampTheTopicViewport() {
        val positions = DiscoverBrowsePositions()
        val tab = mutableStateOf(DiscoverBrowseTab.HotTopics)
        val topics = (1..40).map { HotTopicRow(it, "榜单项目$it", "1200", null) }
        val topicsList = positions[DiscoverBrowseTab.HotTopics]
        val lists = DiscoverLists(topicsList, LazyListState(), LazyListState(), emptyList(), emptyList())
        compose.setContent {
            MaterialTheme {
                WeiboDesignTheme(darkTheme = false) {
                    DiscoverScreen(
                        state = DiscoverUiState(browseTab = tab.value, hotTopics = topics),
                        onAction = {},
                        lists = lists.copy(browse = positions[tab.value]),
                    )
                }
            }
        }
        compose.onNode(discoveryList).performScrollToIndex(12)
        compose.runOnIdle {
            assertEquals(12, topicsList.firstVisibleItemIndex)
            tab.value = DiscoverBrowseTab.HotFeed
        }
        compose.runOnIdle {
            assertEquals(0, positions[tab.value].firstVisibleItemIndex)
            tab.value = DiscoverBrowseTab.HotTopics
        }
        compose.runOnIdle { assertEquals(12, positions[tab.value].firstVisibleItemIndex) }
    }

    @Test
    fun discoverHotTopicsSupportsPullToRefresh() {
        val actions = mutableListOf<DiscoverAction>()
        compose.setContent {
            MaterialTheme {
                WeiboDesignTheme(darkTheme = false) {
                    DiscoverScreen(
                        state =
                            DiscoverUiState(
                                browseTab = DiscoverBrowseTab.HotTopics,
                                hotTopics = listOf(HotTopicRow(1, "城市散步路线", "1200", "沸")),
                            ),
                        onAction = actions::add,
                        lists =
                            DiscoverLists(
                                browse = LazyListState(),
                                posts = LazyListState(),
                                users = LazyListState(),
                                searchCards = emptyList(),
                                hotCards = emptyList(),
                            ),
                    )
                }
            }
        }
        compose.onNode(discoveryList).performTouchInput {
            swipeDown(startY = height * 0.15f, endY = height * 0.85f, durationMillis = 400)
        }
        compose.waitForIdle()
        assertTrue(DiscoverAction.RefreshHot in actions)
    }

    @Test
    fun discoverHotFeedSupportsPullToRefresh() {
        val actions = mutableListOf<DiscoverAction>()
        compose.setContent {
            MaterialTheme {
                WeiboDesignTheme(darkTheme = false) {
                    DiscoverScreen(
                        state = DiscoverUiState(browseTab = DiscoverBrowseTab.HotFeed),
                        onAction = actions::add,
                        lists =
                            DiscoverLists(
                                browse = LazyListState(),
                                posts = LazyListState(),
                                users = LazyListState(),
                                searchCards = emptyList(),
                                hotCards = emptyList(),
                            ),
                    )
                }
            }
        }
        compose.onNode(discoveryList).performTouchInput {
            swipeDown(startY = height * 0.15f, endY = height * 0.85f, durationMillis = 400)
        }
        compose.waitForIdle()
        assertTrue(DiscoverAction.RefreshHotFeed in actions)
    }

    @Test
    fun messagesNotificationsSupportsPullToRefresh() {
        val actions = mutableListOf<MessagesAction>()
        compose.setContent {
            MaterialTheme {
                WeiboDesignTheme(darkTheme = false) {
                    MessagesScreen(
                        state =
                            MessagesUiState(
                                activeCategory = MessageCategory.Comments,
                                comments =
                                    MessageListState(
                                        items =
                                            listOf(
                                                com.weiboreopen.core.NotificationItem(
                                                    id = "1",
                                                    category = MessageCategory.Comments,
                                                    actor = Author("1", "好友", null),
                                                    text = "你好",
                                                    targetText = "原帖",
                                                    targetStatusId = "10",
                                                    createdAt = null,
                                                ),
                                            ),
                                    ),
                            ),
                        onAction = actions::add,
                    )
                }
            }
        }
        compose.onNode(hasScrollAction()).performTouchInput {
            swipeDown(startY = height * 0.15f, endY = height * 0.85f, durationMillis = 400)
        }
        compose.waitForIdle()
        assertTrue(MessagesAction.Refresh(MessageCategory.Comments) in actions)
    }
}
