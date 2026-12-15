package com.weiboreopen.app

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.LocalReducedMotion
import com.weiboreopen.app.design.ReaderStyle
import com.weiboreopen.app.design.TabCenters
import com.weiboreopen.app.design.WeiboColors
import com.weiboreopen.app.design.tabCenter
import com.weiboreopen.app.design.tabIndicator
import com.weiboreopen.app.ui.detail.DetailTab
import com.weiboreopen.app.ui.detail.detailTabGestures
import com.weiboreopen.core.FeedReadingPreferences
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
class FeedPolishTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun pickerGivesAllRemainingWidthToNameExceptForSelectionCheck() {
        var selected by mutableStateOf(false)
        compose.setContent {
            Box(Modifier.width(300.dp)) { GroupPickerRow("自建分组", selected) { selected = true } }
        }
        val name = compose.onNodeWithText("自建分组", useUnmergedTree = true)
        name.assertWidthIsEqualTo(276.dp)
        compose.onNodeWithText("自建分组").performClick().assertIsSelected()
        name.assertWidthIsEqualTo(250.dp)
    }

    @Test
    fun refreshNoticeIsNeutralAndOnlyPendingPostsAreActionable() {
        var message by mutableStateOf<String?>("已是最新内容")
        var clicks = 0
        compose.setContent {
            Box(Modifier.background(Color.White)) {
                TimelinePill(message, 2, { clicks++ }, Modifier.testTag("pill"))
            }
        }
        compose.onNodeWithText("已是最新内容").assertHasNoClickAction()
        val neutral = samplePill()
        assertTrue(neutral.red > 0.9f && neutral.green > 0.9f && neutral.blue > 0.9f)
        compose.runOnIdle { message = null }
        assertEquals(WeiboColors.Light.accent, samplePill())
        compose.onNodeWithText("加载最新的2条微博").assertHasClickAction().performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun indicatorTracksUnequalWidthsDragAndReducedMotionSelection() {
        val centers = TabCenters()
        var selected by mutableStateOf(0)
        var reduced by mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalReducedMotion provides reduced) {
                Row(Modifier.testTag("tabs").background(Color.White).tabIndicator(centers, selected)) {
                    Box(Modifier.tabCenter(centers, 0).size(60.dp, 48.dp))
                    Box(Modifier.tabCenter(centers, 1).size(100.dp, 48.dp))
                }
            }
        }
        val accent = WeiboColors.Light.accent
        assertEquals(accent, sampleTab(30))
        compose.runOnIdle { centers.drag(0, 0.5f) }
        assertEquals(accent, sampleTab(70))
        assertEquals(Color.White, sampleTab(30))
        compose.runOnIdle {
            centers.release()
            selected = 1
            reduced = true
        }
        assertEquals(accent, sampleTab(110))
        assertEquals(Color.White, sampleTab(70))
    }

    @Test
    fun switchingDetailTabsDuringDragReleasesIndicatorBeforeFingerLifts() {
        val centers =
            TabCenters().apply {
                place(DetailTab.Comments.ordinal, 30f)
                place(DetailTab.Reposts.ordinal, 90f)
                place(DetailTab.Likes.ordinal, 150f)
            }
        val style = ReaderStyle(feedReading = FeedReadingPreferences(swipeDetailTabs = true))
        var selected by mutableStateOf(DetailTab.Comments)
        lateinit var position: () -> Float
        compose.setContent {
            CompositionLocalProvider(LocalReaderStyle provides style, LocalReducedMotion provides false) {
                position = checkNotNull(centers.position(selected.ordinal))
                val modifier = Modifier.testTag("tabs").size(160.dp, 48.dp)
                Box(modifier.detailTabGestures(selected, { selected = it }, centers))
            }
        }
        val tabs = compose.onNodeWithTag("tabs")
        tabs.performTouchInput {
            down(percentOffset(0.8f, 0.5f))
            moveTo(percentOffset(0.55f, 0.5f))
        }
        compose.runOnIdle {
            assertTrue(position() > 30f && position() <= 90f)
            selected = DetailTab.Likes
        }
        compose.runOnIdle { assertEquals(150f, position(), 0.01f) }
        tabs.performTouchInput { up() }
        compose.runOnIdle { assertEquals(DetailTab.Likes, selected) }
    }

    private fun sampleTab(centerDp: Int): Color {
        val bounds = compose.onNodeWithTag("tabs").fetchSemanticsNode().boundsInWindow
        return sample(bounds.left + bounds.width * centerDp / 160, bounds.bottom - 1)
    }

    private fun samplePill(): Color {
        val bounds = compose.onNodeWithTag("pill").fetchSemanticsNode().boundsInWindow
        return sample(bounds.center.x, bounds.top + bounds.height / 8)
    }

    private fun sample(
        x: Float,
        y: Float,
    ): Color =
        compose.runOnIdle {
            val view = compose.activity.window.decorView
            val frame = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(frame))
                Color(frame.getPixel(x.toInt(), y.toInt()))
            } finally {
                frame.recycle()
            }
        }
}
