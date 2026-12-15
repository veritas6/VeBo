package com.weiboreopen.app.media

import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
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
