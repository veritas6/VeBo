package com.weiboreopen.app.ui.detail

import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import com.weiboreopen.app.AppPage
import com.weiboreopen.app.GroupLayout
import com.weiboreopen.app.design.LocalReducedMotion
import com.weiboreopen.app.design.LocalSwipeUnderlay
import com.weiboreopen.app.design.ParallaxSwipeBackContainer
import com.weiboreopen.app.design.SwipeBackOptions
import com.weiboreopen.app.design.SwipeUnderlay
import com.weiboreopen.app.ui.components.RichTextActions
import com.weiboreopen.app.ui.components.StatusCardActions
import com.weiboreopen.app.ui.components.StatusCardItem
import com.weiboreopen.app.ui.profile.GroupManageActions
import com.weiboreopen.app.ui.profile.GroupManageScreen
import com.weiboreopen.app.ui.profile.GroupManageState
import com.weiboreopen.core.Author
import com.weiboreopen.core.FeedGroup
import com.weiboreopen.core.TextSpan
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
class DetailSwipeBackTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun consumedCancelPastThresholdRestoresAndAllowsNextSwipe() {
        var pops = 0
        val underlay = mountCard { pops++ }
        compose.onRoot().performTouchInput {
            down(percentOffset(0.15f, 0.5f))
            moveTo(percentOffset(0.7f, 0.5f))
        }
        compose.runOnIdle { assertTrue(checkNotNull(underlay.geometry)(1000f).foregroundTranslationX > 300f) }
        compose.onRoot().performTouchInput { cancel() }
        assertRestored(underlay)
        assertEquals(0, pops)
        compose.onRoot().performTouchInput { swipeRight() }
        compose.runOnIdle { assertEquals(1, pops) }
    }

    @Test
    fun regrabbingRestoringCardContinuesFromVisiblePosition() {
        val underlay = mountCard { error("Unexpected pop") }
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput {
            down(percentOffset(0.15f, 0.5f))
            moveTo(percentOffset(0.7f, 0.5f))
            cancel()
        }
        compose.mainClock.advanceTimeBy(64)
        val visible = compose.runOnIdle { checkNotNull(underlay.geometry)(1000f).foregroundTranslationX }
        assertTrue(visible > 0f && visible < 550f)
        compose.onRoot().performTouchInput {
            down(percentOffset(0.55f, 0.5f))
            moveTo(percentOffset(0.65f, 0.5f))
        }
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle {
            assertEquals(visible + 100f, checkNotNull(underlay.geometry)(1000f).foregroundTranslationX, 2f)
        }
        compose.onRoot().performTouchInput { cancel() }
        compose.mainClock.autoAdvance = true
        assertRestored(underlay)
    }

    @Test
    fun secondPointerPastThresholdCancelsSwipe() {
        var pops = 0
        val underlay = mountCard { pops++ }
        compose.onRoot().performTouchInput {
            down(0, percentOffset(0.15f, 0.5f))
            moveTo(0, percentOffset(0.7f, 0.5f))
            down(1, center)
            up(1)
            up(0)
        }
        assertRestored(underlay)
        assertEquals(0, pops)
    }

    @Test
    fun predictiveBackCancelRestoresMountedUnderlay() {
        var pops = 0
        val underlay = mountCard { pops++ }
        assertRestored(underlay)
        compose.runOnIdle {
            val dispatcher = compose.activity.onBackPressedDispatcher
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 100f, 0f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(50f, 100f, 0.5f, BackEventCompat.EDGE_LEFT))
        }
        compose.runOnIdle {
            val frame = checkNotNull(underlay.geometry)(1000f)
            assertTrue(frame.underlayTranslationX < 0f && frame.underlayScale < 1f)
            compose.activity.onBackPressedDispatcher.dispatchOnBackCancelled()
        }
        assertRestored(underlay)
        assertEquals(0, pops)
    }

    private fun mountCard(back: () -> Unit): SwipeUnderlay {
        val underlay = SwipeUnderlay()
        compose.setContent {
            CompositionLocalProvider(LocalSwipeUnderlay provides underlay, LocalReducedMotion provides false) {
                ParallaxSwipeBackContainer(onBack = back, options = SwipeBackOptions(animateEnter = false)) { }
            }
        }
        return underlay
    }

    private fun assertRestored(underlay: SwipeUnderlay) {
        compose.runOnIdle {
            val frame = checkNotNull(underlay.geometry)(1000f)
            assertEquals(0f, frame.foregroundTranslationX, 0f)
            assertEquals(0f, frame.underlayTranslationX, 0f)
            assertEquals(1f, frame.underlayScale, 0f)
        }
    }

    @Test
    fun animationKeepsOriginalExitCallbackAcrossRecomposition() {
        val original = AppPage.Profile("first")
        var page by mutableStateOf(original)
        val closed = mutableListOf<AppPage>()
        lateinit var exit: () -> Unit
        compose.setContent {
            val target = page
            CompositionLocalProvider(LocalReducedMotion provides false) {
                ParallaxSwipeBackContainer(
                    onBack = { closed.add(target) },
                    options = SwipeBackOptions(animateEnter = false),
                ) { exit = it }
            }
        }
        compose.runOnIdle {
            exit()
            page = AppPage.Profile("second")
        }
        compose.runOnIdle { assertEquals(listOf(original), closed) }
    }

    @Test
    fun groupOrderSwipeRequiresExplicitDiscard() {
        var pops = 0
        val groups = listOf(FeedGroup("501", "甲组", "20"), FeedGroup("502", "乙组", "20"))
        val state =
            GroupManageState(groups, GroupLayout(), loading = false, error = null, confirmedCreatedIds = emptySet())
        compose.setContent {
            CompositionLocalProvider(LocalReducedMotion provides true) {
                GroupManageScreen(
                    state,
                    GroupManageActions({}, { _, _ -> }, {}, { error("Unexpected save") }, { pops++ }),
                )
            }
        }
        val handle = compose.onNodeWithContentDescription("调整甲组顺序").fetchSemanticsNode()
        val move = handle.config[SemanticsActions.CustomActions].single { it.label == "下移" }
        compose.runOnIdle { assertTrue(move.action()) }
        compose.onRoot().performTouchInput { swipeRight() }
        compose.onNodeWithText("保存分组顺序？").assertExists()
        assertEquals(0, pops)
        compose.onNodeWithText("不保存").performClick()
        compose.runOnIdle { assertEquals(1, pops) }
    }

    @Test
    fun detailScreenSupportsRightSwipeBackOnCommentsTab() {
        var backCount = 0
        compose.setContent {
            MaterialTheme {
                StatusDetailScreen(
                    state = DetailUiState(status = StatusDetailItem(sampleStatus()), activeTab = DetailTab.Comments),
                    actions = sampleActions { backCount++ },
                )
            }
        }
        compose.onRoot().performTouchInput { swipeRight(startX = width * 0.2f, endX = width * 0.85f) }
        compose.waitUntil(3_000) { backCount == 1 }
        assertEquals(1, backCount)
    }

    @Test
    fun detailScreenSupportsLeftSwipeBackOnRepostsTab() {
        var backCount = 0
        compose.setContent {
            MaterialTheme {
                StatusDetailScreen(
                    state = DetailUiState(status = StatusDetailItem(sampleStatus()), activeTab = DetailTab.Reposts),
                    actions = sampleActions { backCount++ },
                )
            }
        }
        compose.onRoot().performTouchInput { swipeLeft(startX = width * 0.8f, endX = width * 0.15f) }
        compose.waitUntil(3_000) { backCount == 1 }
        assertEquals(1, backCount)
    }

    @Test
    fun slowLeftDragStillPopsWithMotionDisabled() {
        var backCount = 0
        compose.setContent {
            CompositionLocalProvider(LocalReducedMotion provides true) {
                StatusDetailScreen(
                    state = DetailUiState(status = StatusDetailItem(sampleStatus()), activeTab = DetailTab.Comments),
                    actions = sampleActions { backCount++ },
                )
            }
        }
        compose.onRoot().performTouchInput {
            swipeLeft(startX = width * 0.8f, endX = width * 0.4f, durationMillis = 1200)
        }
        compose.runOnIdle { assertEquals(1, backCount) }
    }

    private fun sampleStatus() = StatusCardItem("s1", Author("u1", "作者", null), "刚刚", listOf(TextSpan.Plain("详情页正文内容")))

    private fun sampleActions(onBack: () -> Unit) =
        DetailScreenActions(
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
            onBack = onBack,
            onRetry = {},
            onLoadLongText = {},
            onCompose = {},
        )
}
