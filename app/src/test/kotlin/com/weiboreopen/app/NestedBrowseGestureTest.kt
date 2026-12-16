package com.weiboreopen.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.LocalReducedMotion
import com.weiboreopen.app.design.ParallaxSwipeBackContainer
import com.weiboreopen.app.design.ReaderStyle
import com.weiboreopen.app.ui.discover.DiscoverAction
import com.weiboreopen.app.ui.discover.DiscoverBrowsePositions
import com.weiboreopen.app.ui.discover.DiscoverBrowseTab
import com.weiboreopen.app.ui.discover.DiscoverLists
import com.weiboreopen.app.ui.discover.DiscoverScreen
import com.weiboreopen.app.ui.discover.DiscoverUiState
import com.weiboreopen.core.FeedReadingPreferences
import com.weiboreopen.core.SwipeBackMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
class NestedBrowseGestureTest {
    @get:Rule val compose = createComposeRule()
    private var tab by mutableStateOf(HomeTab.Feed)
    private var browse by mutableStateOf(DiscoverBrowseTab.HotTopics)
    private val visits = mutableListOf<String>()
    private val positions = DiscoverBrowsePositions()
    private val lists =
        DiscoverLists(LazyListState(), LazyListState(), LazyListState(), emptyList(), emptyList(), positions)

    @Test
    fun innerPagesTakeOneGestureBeforeOuterPagesCanMove() {
        mount(false)
        repeat(3) { swipe(true) }
        repeat(3) { swipe(true) }
        assertEquals(listOf("消息", "热门", "热门动态"), visits)
        swipe(false)
        assertEquals(HomeTab.Discover, tab)
        assertEquals(DiscoverBrowseTab.HotTopics, browse)
        repeat(2) { swipe(false) }
        assertEquals(listOf("消息", "热门", "热门动态", "热搜榜", "消息", "微博"), visits)
    }

    @Test
    fun searchSwitchesInBothDirectionsAndCancelKeepsSelection() {
        mount(true)
        compose.onRoot().performTouchInput {
            down(percentOffset(0.8f, 0.6f))
            moveTo(percentOffset(0.2f, 0.6f))
            cancel()
        }
        compose.waitForIdle()
        assertEquals(DiscoverBrowseTab.HotTopics, browse)
        swipe(true)
        swipe(false)
        assertEquals(listOf("热门动态", "热搜榜"), visits)
    }

    @Test
    fun rightOnlySearchStopsAtLastPageAndHandsBackAtFirst() {
        mount(true, SwipeBackMode.Right)
        swipe(true)
        repeat(3) { swipe(true) }
        assertEquals(listOf("热门动态"), visits)
        swipe(false)
        assertEquals(listOf("热门动态", "热搜榜"), visits)
        swipe(false)
        assertEquals(listOf("热门动态", "热搜榜", "退出搜索"), visits)
    }

    @Test
    fun draggingMovesOnlyResultsNotTheTabStrip() {
        mount(true)
        compose.onAllNodesWithText("热搜榜").assertCountEquals(1)
        val refresh = compose.onNodeWithContentDescription("刷新热搜榜")
        val buttonBounds = refresh.fetchSemanticsNode().boundsInRoot
        val tabNode = compose.onNodeWithText("热门动态")
        val before = tabNode.fetchSemanticsNode().boundsInRoot
        compose.onRoot().performTouchInput {
            down(percentOffset(0.8f, 0.6f))
            moveTo(percentOffset(0.4f, 0.6f), delayMillis = 160)
        }
        compose.waitForIdle()
        assertEquals(before, tabNode.fetchSemanticsNode().boundsInRoot)
        assertEquals(buttonBounds, refresh.fetchSemanticsNode().boundsInRoot)
        compose.onRoot().performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(DiscoverBrowseTab.HotFeed, browse)
        compose.onAllNodesWithText("热门动态").assertCountEquals(1)
        compose.onNodeWithContentDescription("刷新热门动态").assertExists()
    }

    @Test
    fun immediateReverseDuringSettleStaysInSearch() {
        mount(true)
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput {
            down(percentOffset(0.8f, 0.6f))
            moveTo(percentOffset(0.35f, 0.6f), delayMillis = 120)
            up()
        }
        compose.mainClock.advanceTimeBy(48)
        compose.onRoot().performTouchInput {
            down(percentOffset(0.2f, 0.6f))
            moveTo(percentOffset(0.85f, 0.6f), delayMillis = 140)
            up()
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(DiscoverBrowseTab.HotTopics, browse)
        assertEquals(false, "退出搜索" in visits)
    }

    @Test
    fun rightDragNearTheScreenEdgeCannotSkipTopics() {
        tab = HomeTab.Discover
        browse = DiscoverBrowseTab.HotFeed
        mount(false)
        compose.onRoot().performTouchInput {
            down(percentOffset(0.04f, 0.6f))
            moveTo(percentOffset(0.7f, 0.6f), delayMillis = 210)
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf("热搜榜"), visits)
    }

    @Test
    fun searchHandsLastPageToLeftBack() {
        mount(true, SwipeBackMode.Left)
        swipe(false)
        swipe(true)
        swipe(true)
        assertEquals(listOf("热门动态", "退出搜索"), visits)
    }

    @Test
    fun disabledSearchBackKeepsBothEdgesAndStillPages() {
        mount(true, SwipeBackMode.Off)
        swipe(false)
        swipe(true)
        swipe(true)
        swipe(false)
        assertEquals(listOf("热门动态", "热搜榜"), visits)
    }

    @Test
    fun twoQuickLeftSwipesReachTopicsWithoutReplayingMessages() {
        mount(false)
        burst(2, true)
        assertEquals(HomeTab.Discover, tab)
        assertEquals(DiscoverBrowseTab.HotTopics, browse)
        compose.onNodeWithContentDescription("刷新热搜榜").assertExists()
    }

    @Test
    fun threeQuickSwipesCrossBothPagersInBothDirections() {
        mount(false)
        burst(3, true)
        assertEquals(HomeTab.Discover, tab)
        assertEquals(DiscoverBrowseTab.HotFeed, browse)
        compose.onNodeWithContentDescription("刷新热门动态").assertExists()
        burst(3, false)
        assertEquals(HomeTab.Feed, tab)
        assertEquals(DiscoverBrowseTab.HotTopics, browse)
    }

    @Test
    fun quickSearchSwipePastLastPageReturnsOnlyOnce() {
        mount(true)
        burst(2, true)
        assertEquals(1, visits.count { it == "退出搜索" })
    }

    private fun burst(
        count: Int,
        left: Boolean,
    ) {
        compose.mainClock.autoAdvance = false
        repeat(count) {
            compose.onRoot().performTouchInput {
                down(percentOffset(if (left) 0.8f else 0.2f, 0.6f))
                moveTo(percentOffset(if (left) 0.4f else 0.6f, 0.6f), delayMillis = 80)
                up()
            }
            compose.mainClock.advanceTimeBy(48)
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    private fun mount(
        search: Boolean,
        mode: SwipeBackMode = SwipeBackMode.Both,
    ) {
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalReducedMotion provides false,
                    LocalReaderStyle provides ReaderStyle(feedReading = FeedReadingPreferences(swipeBack = mode)),
                ) {
                    if (search) {
                        ParallaxSwipeBackContainer(onBack = { visits.add("退出搜索") }) { Browse() }
                    } else {
                        val drawer = rememberHomeDrawerMotion(false) {}
                        val state =
                            rememberHomePager(tab, false, drawer) {
                                tab = it
                                visits.add(it.label)
                            }
                        HomeTabPager(state, enabled = true) { page ->
                            if (page == HomeTab.Discover) Browse() else Box(Modifier.fillMaxSize())
                        }
                    }
                }
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun Browse() {
        DiscoverScreen(DiscoverUiState(browseTab = browse), { action ->
            if (action is DiscoverAction.SelectBrowseTab) {
                browse = action.tab
                visits.add(browse.label)
            }
        }, lists)
    }

    private fun swipe(left: Boolean) {
        compose.onRoot().performTouchInput {
            down(percentOffset(if (left) 0.8f else 0.2f, 0.6f))
            moveTo(percentOffset(if (left) 0.2f else 0.8f, 0.6f), delayMillis = 300)
            up()
        }
        compose.waitForIdle()
    }
}
