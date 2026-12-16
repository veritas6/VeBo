package com.weiboreopen.app

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalReducedMotion
import com.weiboreopen.app.ui.components.RichStatusText
import com.weiboreopen.app.ui.components.RichTextActions
import com.weiboreopen.core.TextSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
class HomeTabGestureTest {
    @get:Rule
    val compose = createComposeRule()

    private var tab by mutableStateOf(HomeTab.Feed)
    private var enabled by mutableStateOf(true)
    private val visits = mutableListOf<HomeTab>()
    private val activated = mutableListOf<HomeTab>()
    private var drawerOpen by mutableStateOf(false)
    private lateinit var pager: HomePagerState

    @Test
    fun slowSwipeStartingOnRichTextReachesThePagerWithoutOpeningThePost() {
        var taps = 0
        compose.setContent {
            val drawer = rememberHomeDrawerMotion(drawerOpen) { drawerOpen = it }
            val state = rememberHomePager(tab, false, drawer) { tab = it }
            HomeTabPager(state, enabled = !drawerOpen) { page ->
                if (page == HomeTab.Feed) {
                    Box(Modifier.fillMaxSize().padding(top = 180.dp)) {
                        RichStatusText(
                            listOf(TextSpan.Plain("测试微博内容")),
                            RichTextActions({}, {}, {}),
                            modifier = Modifier.fillMaxWidth().clickable { taps++ },
                        )
                    }
                }
            }
        }
        compose.onNodeWithText("测试微博内容").performTouchInput {
            down(percentOffset(0.85f, 0.5f))
            moveTo(percentOffset(0.55f, 0.5f), delayMillis = 300)
            moveTo(percentOffset(0.2f, 0.5f), delayMillis = 300)
            up()
        }
        compose.runOnIdle {
            assertEquals(HomeTab.Messages, tab)
            assertEquals(0, taps)
        }
    }

    @Test
    fun neighboringPageMovesWithFingerButOnlyActivatesOnceSettled() {
        mount()
        dragLeft()
        compose.runOnIdle {
            assertEquals(0.6f, pager.position, 0.02f)
            assertEquals(listOf(HomeTab.Feed), activated)
        }
        compose.onRoot().performTouchInput { up() }
        compose.runOnIdle {
            assertEquals(1f, pager.position, 0.001f)
            assertEquals(listOf(HomeTab.Feed, HomeTab.Messages), activated)
        }
    }

    @Test
    fun longLeftOpensDrawerWithoutActivatingMessagesAndReversingCancels() {
        mount()
        compose.onRoot().performTouchInput {
            down(percentOffset(0.92f, 0.5f))
            moveTo(percentOffset(0.08f, 0.5f))
            moveTo(percentOffset(0.88f, 0.5f))
            up()
        }
        compose.runOnIdle {
            assertFalse(drawerOpen)
            assertTrue(visits.isEmpty())
        }
        compose.onRoot().performTouchInput {
            down(percentOffset(0.92f, 0.5f))
            moveTo(percentOffset(0.08f, 0.5f))
            up()
        }
        compose.runOnIdle {
            assertTrue(drawerOpen)
            assertEquals(0f, pager.position, 0.001f)
            assertEquals(listOf(HomeTab.Feed), activated)
            assertTrue(visits.isEmpty())
        }
    }

    @Test
    fun onlyTheSettledPageCanReceiveActivityBack() {
        lateinit var dispatcher: OnBackPressedDispatcher
        val backs = mutableListOf<HomeTab>()
        compose.setContent {
            dispatcher = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            val drawer = rememberHomeDrawerMotion(false) { }
            val state = rememberHomePager(tab, hideHotTab = false, drawer = drawer) { tab = it }
            HomeTabPager(state, enabled = true) { entry ->
                BackHandler { backs.add(entry) }
                Box(Modifier.fillMaxSize())
            }
        }
        compose.runOnIdle { dispatcher.onBackPressed() }
        dragLeft()
        compose.runOnIdle { dispatcher.onBackPressed() }
        compose.onRoot().performTouchInput { up() }
        compose.runOnIdle {
            dispatcher.onBackPressed()
            assertEquals(listOf(HomeTab.Feed, HomeTab.Feed, HomeTab.Messages), backs)
        }
    }

    @Test
    fun drawerDismissDragCancelsOnReversalAndClosesWithoutClickingAnItem() {
        var taps = 0
        drawerOpen = true
        compose.setContent {
            val drawer = rememberHomeDrawerMotion(drawerOpen) { drawerOpen = it }
            Box(Modifier.fillMaxSize().drawerDismissDrag(drawer)) {
                Box(Modifier.fillMaxSize().clickable { taps++ })
            }
        }
        dragLeft()
        compose.onRoot().performTouchInput {
            moveTo(percentOffset(0.8f, 0.5f))
            up()
        }
        compose.runOnIdle { assertTrue(drawerOpen) }
        dragLeft()
        compose.onRoot().performTouchInput { up() }
        compose.runOnIdle {
            assertFalse(drawerOpen)
            assertEquals(0, taps)
        }
    }

    @Test
    fun clickableRowsSwitchOnlyAfterReleaseAndNeverOnCancel() {
        var taps = 0
        mount(Modifier.clickable { taps++ })
        dragLeft()
        compose.runOnIdle { assertTrue(visits.isEmpty()) }
        compose.onRoot().performTouchInput { cancel() }
        compose.runOnIdle { assertTrue(visits.isEmpty()) }
        dragLeft()
        compose.onRoot().performTouchInput { up() }
        compose.runOnIdle {
            assertEquals(listOf(HomeTab.Messages), visits)
            assertEquals(0, taps)
        }
    }

    @Test
    fun draggingPastAnOuterTabCannotClickThePostUnderTheFinger() {
        var taps = 0
        mount(Modifier.clickable { taps++ })
        compose.onRoot().performTouchInput {
            down(percentOffset(0.2f, 0.5f))
            moveTo(percentOffset(0.8f, 0.5f))
            up()
        }
        compose.runOnIdle {
            assertTrue(drawerOpen)
            drawerOpen = false
            tab = HomeTab.Discover
        }
        compose.waitForIdle()
        dragLeft()
        compose.onRoot().performTouchInput { up() }
        compose.runOnIdle {
            assertTrue(visits.isEmpty())
            assertEquals(0, taps)
        }
    }

    @Test
    fun verticalStartSecondPointerAndCoveringPanelCancelNavigation() {
        mount()
        compose.onRoot().performTouchInput {
            down(percentOffset(0.8f, 0.7f))
            moveTo(percentOffset(0.76f, 0.5f))
            moveTo(percentOffset(0.2f, 0.5f))
            up()
            down(0, percentOffset(0.8f, 0.5f))
            moveTo(0, percentOffset(0.2f, 0.5f))
            down(1, center)
            up(1)
            up(0)
        }
        dragLeft()
        compose.runOnIdle { enabled = false }
        compose.waitForIdle()
        compose.onRoot().performTouchInput { up() }
        compose.runOnIdle { assertTrue(visits.isEmpty()) }
    }

    @Test
    fun childHorizontalControlGetsFirstChance() {
        var dragged = false
        mount(Modifier.pointerInput(Unit) { detectHorizontalDragGestures { _, _ -> dragged = true } })
        dragLeft()
        compose.onRoot().performTouchInput { up() }
        compose.runOnIdle {
            assertTrue(dragged)
            assertTrue(visits.isEmpty())
        }
    }

    @Test
    fun reducedMotionStillSupportsBackAndForth() {
        mount(reduced = true)
        dragLeft()
        compose.onRoot().performTouchInput { up() }
        compose.waitForIdle()
        compose.onRoot().performTouchInput {
            down(percentOffset(0.2f, 0.5f))
            moveTo(percentOffset(0.8f, 0.5f))
            up()
        }
        compose.runOnIdle { assertEquals(listOf(HomeTab.Messages, HomeTab.Feed), visits) }
    }

    private fun dragLeft() {
        compose.onRoot().performTouchInput {
            down(percentOffset(0.8f, 0.5f))
            moveTo(percentOffset(0.2f, 0.5f))
        }
    }

    private fun mount(
        child: Modifier = Modifier,
        reduced: Boolean = false,
    ) {
        compose.setContent {
            CompositionLocalProvider(LocalReducedMotion provides reduced) {
                val drawer = rememberHomeDrawerMotion(drawerOpen) { drawerOpen = it }
                pager =
                    rememberHomePager(tab, hideHotTab = false, drawer = drawer) {
                        visits.add(it)
                        tab = it
                    }
                HomeTabPager(pager, enabled && !drawerOpen) { page ->
                    if (LocalHomePageActive.current) LaunchedEffect(page) { activated.add(page) }
                    Box(child.fillMaxSize())
                }
            }
        }
    }
}
