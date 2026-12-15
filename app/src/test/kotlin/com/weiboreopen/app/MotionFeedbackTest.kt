package com.weiboreopen.app

import android.view.HapticFeedbackConstants
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.weiboreopen.app.design.MagneticSegmentedControl
import com.weiboreopen.app.design.RefreshThreshold
import com.weiboreopen.app.ui.components.LikeEngagementButton
import com.weiboreopen.app.ui.components.StatusEngagement
import com.weiboreopen.app.ui.components.StatusEngagementBar
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MotionFeedbackTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun dockLayersAndPressRespectProgressAndMotion() {
        assertEquals(0.94f, DockLayer.Pill.scale(0f))
        assertEquals(0.86f, DockLayer.Fab.scale(0f))
        assertEquals(1f, DockLayer.Fab.scale(1f))
        assertEquals(listOf(0f, 2.5f, 5f, 10f), listOf(-1f, .25f, .5f, 1.1f).map(::dockShadowDp))
        assertEquals(0.97f, fabPressScale(true, false))
        assertEquals(1f, fabPressScale(true, true))
        assertEquals(1f, fabPressScale(false, false))
    }

    @Test fun fabWaitsForRevealStaggerUnlessMotionIsReduced() {
        var visible by mutableStateOf(false)
        var delayed = false
        var reduced = false
        compose.setContent {
            delayed = rememberFabScrollVisible(visible, reduced = false)
            reduced = rememberFabScrollVisible(visible, reduced = true)
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle {
            visible = true
            // Start the stagger on the next frame even with autoAdvance disabled.
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeBy(32)
        compose.runOnIdle {
            assertEquals(false, delayed)
            assertEquals(true, reduced)
        }
        compose.mainClock.advanceTimeBy(64)
        compose.runOnIdle { assertEquals(true, delayed) }
        compose.mainClock.autoAdvance = true
    }

    @Test fun thresholdMustDropStrictlyBelowRearmPoint() {
        val gate = RefreshThreshold()
        val samples = listOf(.99f, 1f, 1.1f, .85f, 1f, .84f, 1.01f)
        assertEquals(listOf(1, 6), samples.indices.filter { gate.crossed(samples[it]) })
    }

    @Test fun activeDockRetapStillDispatchesWithoutTick() {
        val events = mutableListOf<Int>()
        val taps = mutableListOf<Int>()
        val view = recordingView(events)
        compose.setContent {
            CompositionLocalProvider(LocalView provides view) {
                MagneticSegmentedControl(listOf("首页", "消息"), 0, taps::add, dockContent = { i, _ ->
                    androidx.compose.material3.Text(if (i == 0) "首页" else "消息")
                })
            }
        }
        compose.onNodeWithText("首页").performClick()
        compose.onNodeWithText("消息").performClick()
        compose.runOnIdle {
            assertEquals(listOf(0, 1), taps)
            assertEquals(listOf(HapticFeedbackConstants.CLOCK_TICK), events)
        }
    }

    @Test fun disabledDockIgnoresTapsAndHaptics() {
        val events = mutableListOf<Int>()
        val taps = mutableListOf<Int>()
        val view = recordingView(events)
        var visible by mutableStateOf(true)
        val onSelect: (Int) -> Unit = { taps.add(it) }
        compose.setContent {
            CompositionLocalProvider(LocalView provides view) {
                MagneticSegmentedControl(
                    labels = listOf("首页", "消息"),
                    selectedIndex = 0,
                    onSelect = onSelect.takeIf { visible },
                    dockContent = { i, _ -> androidx.compose.material3.Text(if (i == 0) "首页" else "消息") },
                )
            }
        }
        compose.runOnIdle { visible = false }
        compose.onNodeWithText("消息").assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(emptyList<Int>(), taps)
            assertEquals(emptyList<Int>(), events)
        }
    }

    @Test fun disabledAndRejectedLikesStaySilent() {
        val events = mutableListOf<Int>()
        val view = recordingView(events)
        var enabled by mutableStateOf(true)
        var calls = 0
        compose.setContent {
            CompositionLocalProvider(LocalView provides view) {
                LikeEngagementButton(1, enabled = enabled) { calls++ }
            }
        }
        val button = compose.onNodeWithContentDescription("点赞")
        val tap = button.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnIdle {
            tap()
            tap()
        }
        compose.runOnIdle {
            assertEquals(1, calls)
            assertEquals(emptyList<Int>(), events)
            enabled = false
        }
        button.assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(1, calls)
            assertEquals(emptyList<Int>(), events)
        }
    }

    @Test fun repeatedFavoriteWhileWriteIsPendingDoesNotTickAgain() {
        val events = mutableListOf<Int>()
        val view = recordingView(events)
        var saved by mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalView provides view) {
                StatusEngagementBar(StatusEngagement(favorited = saved), onAction = { saved = true })
            }
        }
        val button = compose.onNodeWithContentDescription("收藏")
        button.performClick().assertIsSelected()
        button.performClick().assertIsSelected()
        compose.runOnIdle { assertEquals(listOf(HapticFeedbackConstants.CONFIRM), events) }
    }

    @Test fun optimisticLikeAndFailureRollbackHaveOnlyOneTick() {
        val events = mutableListOf<Int>()
        val view = recordingView(events)
        var liked by mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalView provides view) {
                LikeEngagementButton(if (liked) 2 else 1, active = liked) { liked = true }
            }
        }
        val button = compose.onNodeWithContentDescription("点赞")
        button.performClick().assertIsSelected()
        button.performClick().assertIsSelected()
        compose.runOnIdle { liked = false }
        button.assertIsNotSelected()
        compose.runOnIdle { assertEquals(listOf(HapticFeedbackConstants.TEXT_HANDLE_MOVE), events) }
    }

    private fun recordingView(events: MutableList<Int>) =
        object : FrameLayout(compose.activity) {
            override fun performHapticFeedback(feedbackConstant: Int) = events.add(feedbackConstant)
        }
}
