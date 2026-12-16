package com.weiboreopen.app.media

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.weiboreopen.app.design.LocalReducedMotion
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.SingleExoPlayerManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThumbnailViewerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val pictures = List(3) { PostMedia.Picture("file:///fixture-$it.png", null, null) }
    private val visible = mutableStateOf(false)
    private val mounted = mutableStateOf(true)
    private var size = IntSize.Zero

    @Test
    fun gridLookupTracksParentMotionWithoutResizingSquaresOrKeepingOffscreenTargets() {
        val cache = MediaGeometryCache()
        val shift = mutableStateOf(0)
        compose.setContent {
            CompositionLocalProvider(LocalMediaGeometryCache provides cache) {
                Box(Modifier.fillMaxSize().onSizeChanged { size = it }) {
                    MediaGrid(pictures, {}, {}, modifier = Modifier.offset { IntOffset(0, shift.value) })
                }
            }
        }
        compose.onNodeWithContentDescription("查看图片 1").performClick()
        val grid = compose.runOnIdle { requireNotNull(cache.sourceGrid) }
        val initial = compose.runOnIdle { requireNotNull(grid.find(2, pictures[2].url, size, false)).bounds }
        assertEquals(initial.width, initial.height, 1f)
        compose.runOnIdle { shift.value = 48 }
        compose.runOnIdle {
            val moved = requireNotNull(grid.find(2, pictures[2].url, size, false)).bounds
            assertEquals(initial.top + 48f, moved.top, 1f)
            assertEquals(initial.width, moved.width, 1f)
            shift.value = size.height
        }
        compose.runOnIdle { assertNull(grid.find(2, pictures[2].url, size, false)) }
    }

    @Test fun swipeTargetsThirdMountedTileAndDisposalReleasesGrid() {
        val manager = SingleExoPlayerManager(RuntimeEnvironment.getApplication(), "http://127.0.0.1") { "test" }
        val cache = MediaGeometryCache()
        try {
            showGrid(cache, manager)
            compose.onNodeWithContentDescription("查看图片 1").performClick()
            val grid = compose.runOnIdle { requireNotNull(cache.sourceGrid) }
            val first = requireNotNull(grid.find(0, pictures[0].url, size, false))
            val third = requireNotNull(grid.find(2, pictures[2].url, size, false))
            assertTrue(first.covered)
            assertFalse(third.covered)
            repeat(2) {
                compose.onRoot().performTouchInput { swipeLeft() }
                compose.waitForIdle()
            }
            assertFalse(first.covered)
            assertTrue(third.covered)
            compose.onNodeWithContentDescription("关闭").performClick()
            compose.runOnIdle {
                assertFalse(third.covered)
                assertNull(cache.sourceGrid)
                mounted.value = false
            }
            compose.runOnIdle { assertNull(grid.find(2, pictures[2].url, size, false)) }
        } finally {
            compose.runOnIdle { manager.release() }
        }
    }

    @Test
    fun tallImageScrollsToBottomBeforeAnotherUpwardSwipeCanCloseIt() {
        val manager = SingleExoPlayerManager(RuntimeEnvironment.getApplication(), "http://127.0.0.1") { "test" }
        val cache = MediaGeometryCache()
        try {
            showGrid(cache, manager, tall = true)
            compose.onNodeWithContentDescription("查看图片 1").performClick()
            compose.waitForIdle()
            compose.onRoot().performTouchInput { swipeUp(durationMillis = 900) }
            compose.runOnIdle { assertTrue(visible.value) }
            compose.onRoot().performTouchInput { swipeUp(durationMillis = 900) }
            compose.runOnIdle { assertFalse(visible.value) }
        } finally {
            compose.runOnIdle { manager.release() }
        }
    }

    @Test
    fun verticalDragRevealsSourceBeforeReleaseAndNeverLeavesAnEmptyTile() {
        val manager = SingleExoPlayerManager(RuntimeEnvironment.getApplication(), "http://127.0.0.1") { "test" }
        val cache = MediaGeometryCache()
        try {
            showGrid(cache, manager)
            compose.onNodeWithContentDescription("查看图片 1").performClick()
            val grid = compose.runOnIdle { requireNotNull(cache.sourceGrid) }
            val first = requireNotNull(grid.find(0, pictures[0].url, size, false))
            assertTrue(first.covered)
            compose.onRoot().performTouchInput {
                down(center)
                moveTo(percentOffset(0.5f, 0.75f), delayMillis = 200)
            }
            compose.runOnIdle { assertFalse(first.covered) }
            compose.mainClock.autoAdvance = false
            compose.onRoot().performTouchInput { up() }
            compose.mainClock.advanceTimeBy(80)
            assertTrue(visible.value)
            assertFalse(first.covered)
            compose.mainClock.autoAdvance = true
            compose.runOnIdle {
                assertFalse(visible.value)
                assertFalse(first.covered)
            }
        } finally {
            compose.mainClock.autoAdvance = true
            compose.runOnIdle { manager.release() }
        }
    }

    @Test
    fun closingDuringPagerDragScalesBothPagesTogetherAndUncoversThumbnail() {
        val manager = SingleExoPlayerManager(RuntimeEnvironment.getApplication(), "http://127.0.0.1") { "test" }
        val cache = MediaGeometryCache()
        try {
            showGrid(cache, manager)
            compose.onNodeWithContentDescription("查看图片 1").performClick()
            val grid = compose.runOnIdle { requireNotNull(cache.sourceGrid) }
            val first = requireNotNull(grid.find(0, pictures[0].url, size, false))
            assertTrue(first.covered)
            compose.onRoot().performTouchInput {
                down(center)
                moveTo(percentOffset(0.4f, 0.5f), delayMillis = 100)
                moveTo(percentOffset(0.25f, 0.5f), delayMillis = 100)
            }
            val images = compose.onAllNodesWithContentDescription("全屏图片")
            assertTrue(images.fetchSemanticsNodes().count { it.boundsInRoot.width > 0f } >= 2)
            compose.mainClock.autoAdvance = false
            compose.onNodeWithContentDescription("关闭").performSemanticsAction(SemanticsActions.OnClick)
            compose.mainClock.advanceTimeBy(80)
            val pages = images.fetchSemanticsNodes().map { it.boundsInRoot }.filter { it.width > 0f }
            assertTrue(pages.size >= 2)
            assertTrue(pages.all { it.top > 0f && it.top == pages.first().top })
            assertFalse(first.covered)
            compose.onRoot().performTouchInput { up() }
            compose.mainClock.autoAdvance = true
            compose.runOnIdle {
                assertFalse(visible.value)
                assertNull(cache.sourceGrid)
            }
        } finally {
            compose.mainClock.autoAdvance = true
            compose.runOnIdle { manager.release() }
        }
    }

    private fun showGrid(
        cache: MediaGeometryCache,
        manager: SingleExoPlayerManager,
        tall: Boolean = false,
    ) {
        compose.setContent {
            CompositionLocalProvider(LocalMediaGeometryCache provides cache, LocalReducedMotion provides false) {
                Box(Modifier.fillMaxSize().onSizeChanged { size = it }) {
                    if (mounted.value) {
                        MediaGrid(pictures, {
                            if (tall) {
                                val tile = cache.sourceGrid?.find(0, pictures[0].url, size, false)
                                requireNotNull(tile).aspect = size.width / (size.height * 1.4f)
                            }
                            visible.value = true
                        }, {})
                    }
                    if (visible.value) {
                        FullScreenImageViewer(
                            pictures,
                            0,
                            manager,
                            ImageViewerActions({ visible.value = false }, {}, {}),
                        )
                    }
                }
            }
        }
    }
}
