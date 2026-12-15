package com.weiboreopen.app

import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import com.weiboreopen.app.design.WeiboDesignTheme
import com.weiboreopen.app.ui.discover.DiscoverAction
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
        compose.onNode(hasScrollAction()).performTouchInput {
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
        compose.onNode(hasScrollAction()).performTouchInput {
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
