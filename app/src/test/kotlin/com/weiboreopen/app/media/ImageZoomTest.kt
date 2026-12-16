package com.weiboreopen.app.media

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ImageZoomTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun readingStripsCoverEveryViewportIncludingTheLastLine() {
        for (center in 1200..13200 step 37) {
            val rows = readingStripBounds(14400, 2400, center)
            assertTrue(center - 1200 in rows)
            assertTrue(center + 1199 in rows)
            assertTrue(rows.first >= 0 && rows.last < 14400 && rows.count() <= 4800)
        }
        assertEquals(14399, readingStripBounds(14400, 2400, 13200).last)
    }

    @Test
    fun tallPictureStartsAtTopAndKeepsTheReadingPositionAfterZoom() {
        lateinit var zoom: ImageZoom
        compose.setContent {
            zoom =
                ImageZoom(rememberCoroutineScope()) { true }.apply {
                    viewport = MediaSize(400f, 800f)
                    aspect = 0.25f
                }
        }
        compose.runOnIdle {
            assertEquals(400f, zoom.boundedOffset.y, 0.01f)
            val point = Offset(200f, 200f)
            zoom.transform(1f, point, Offset(0f, -500f))
            assertEquals(-100f, zoom.boundedOffset.y, 0.01f)
            zoom.toggle(point)
            assertEquals(50f, zoom.boundedOffset.y, 0.01f)
            zoom.toggle(point)
            assertEquals(-100f, zoom.boundedOffset.y, 0.01f)
            zoom.transform(1f, point, Offset(0f, -600f))
            assertEquals(-400f, zoom.boundedOffset.y, 0.01f)
            zoom.reset()
            assertEquals(400f, zoom.boundedOffset.y, 0.01f)
        }
    }

    @Test
    fun cancelledHorizontalProbeKeepsReadingOffsetUntilAnotherPageSettles() {
        lateinit var zoom: ImageZoom
        compose.setContent {
            val pager = rememberPagerState { 2 }
            zoom = rememberPageZoom("tall", pager, 0, reduced = true)
            HorizontalPager(pager, Modifier.fillMaxSize()) { Box(Modifier.fillMaxSize()) }
        }
        compose.runOnIdle {
            zoom.viewport = MediaSize(400f, 800f)
            zoom.aspect = 0.25f
            zoom.transform(1f, Offset.Zero, Offset(0f, -500f))
        }
        compose.onRoot().performTouchInput {
            down(center)
            moveTo(percentOffset(0.3f, 0.5f))
        }
        compose.runOnIdle { assertEquals(-100f, zoom.boundedOffset.y, 0.01f) }
        compose.onRoot().performTouchInput { cancel() }
        compose.runOnIdle { assertEquals(-100f, zoom.boundedOffset.y, 0.01f) }
        compose.onRoot().performTouchInput { swipeLeft() }
        compose.runOnIdle { assertEquals(400f, zoom.boundedOffset.y, 0.01f) }
    }

    @Test
    fun fastReversalOverridesDistanceInBothDismissDirections() {
        val thresholds = DismissThresholds(96f, 36f, 720f)
        for (direction in listOf(-1f, 1f)) {
            assertFalse(thresholds.shouldDismiss(130f * direction, -800f * direction))
            assertTrue(thresholds.shouldDismiss(130f * direction, -100f * direction))
            assertTrue(thresholds.shouldDismiss(40f * direction, 800f * direction))
            assertFalse(thresholds.shouldDismiss(20f * direction, 800f * direction))
        }
    }

    @Test
    fun regrabKeepsVisibleOffsetAndStopsRollback() {
        lateinit var dismissal: ViewerDismissal
        compose.setContent { dismissal = ViewerDismissal(rememberCoroutineScope(), reduced = false) }
        compose.mainClock.autoAdvance = false
        compose.runOnIdle {
            dismissal.drag(Offset(0f, -80f), totalY = -80f)
            dismissal.restore()
        }
        compose.mainClock.advanceTimeBy(64)
        val visible = compose.runOnIdle { dismissal.translationY }
        assertTrue(visible > -80f && visible < 0f)
        compose.runOnIdle { dismissal.drag(Offset(0f, -10f), totalY = -10f) }
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle { assertEquals(visible - 10f, dismissal.translationY, 0.01f) }
    }

    @Test
    fun reducedDragPreservesScaleAndSquareCornersEvenAtFullTravel() {
        lateinit var dismissal: ViewerDismissal
        compose.setContent { dismissal = ViewerDismissal(rememberCoroutineScope(), reduced = true) }
        compose.runOnIdle {
            dismissal.drag(Offset(10f, 380f), totalY = 400f)
            assertEquals(400f, dismissal.translationY, 0f)
            assertEquals(1f, dismissal.contentScale(800f), 0f)
            assertEquals(0f, dismissal.contentCornerDp(800f), 0f)
            dismissal.restore()
            assertEquals(0f, dismissal.translationY, 0f)
        }
    }

    @Test
    fun doubleTapOutRestoresPinchBoundsAfterSpring() = verifyPinchAfterDoubleTap(reduced = false)

    @Test
    fun doubleTapOutRestoresPinchBoundsAfterSnap() = verifyPinchAfterDoubleTap(reduced = true)

    private fun verifyPinchAfterDoubleTap(reduced: Boolean) {
        lateinit var zoom: ImageZoom
        compose.setContent {
            val scope = rememberCoroutineScope()
            zoom =
                ImageZoom(scope) { reduced }.apply {
                    viewport = MediaSize(400f, 800f)
                    aspect = 2f
                }
        }
        val anchor = Offset(300f, 350f)
        compose.runOnIdle { zoom.toggle(anchor) }
        compose.runOnIdle {
            assertEquals(2.5f, zoom.scale, 0f)
            assertTrue(zoom.boundedOffset.y > 0f)
            zoom.toggle(anchor)
        }
        compose.runOnIdle {
            assertEquals(1f, zoom.scale, 0f)
            zoom.transform(2f, anchor, Offset.Zero)
            assertEquals(MediaOffset(-100f, 0f), zoom.boundedOffset)
        }
    }

    @Test
    fun offCenterAnchorStaysFixedAndPinchInterruptsSpring() {
        lateinit var zoom: ImageZoom
        compose.setContent {
            val scope = rememberCoroutineScope()
            zoom = ImageZoom(scope) { false }.apply { viewport = MediaSize(400f, 800f) }
        }
        compose.mainClock.autoAdvance = false
        val anchor = Offset(300f, 350f)
        compose.runOnIdle { zoom.toggle(anchor) }
        compose.mainClock.advanceTimeBy(80)
        compose.runOnIdle {
            assertTrue(zoom.scale > 1f && zoom.scale < 2.5f)
            assertEquals(100f, 100f * zoom.scale + zoom.boundedOffset.x, 0.01f)
            assertEquals(-50f, -50f * zoom.scale + zoom.boundedOffset.y, 0.01f)
            zoom.transform(1.1f, anchor, Offset.Zero)
        }
        val interrupted = zoom.scale
        compose.mainClock.advanceTimeBy(600)
        compose.runOnIdle {
            assertEquals(interrupted, zoom.scale, 0f)
            zoom.toggle(anchor)
        }
        compose.mainClock.advanceTimeBy(80)
        compose.runOnIdle { zoom.toggle(anchor) }
        compose.mainClock.advanceTimeBy(600)
        compose.runOnIdle { assertEquals(2.5f, zoom.scale, 0.01f) }
    }
}
