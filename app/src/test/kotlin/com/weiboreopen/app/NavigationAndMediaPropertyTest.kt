package com.weiboreopen.app

import androidx.compose.foundation.pager.PagerState
import androidx.compose.ui.geometry.Offset
import com.weiboreopen.app.design.SwipeBackMath
import com.weiboreopen.app.design.SwipeBackOutcome
import com.weiboreopen.app.media.VideoGestureAxis
import com.weiboreopen.app.media.VideoGestures
import com.weiboreopen.app.media.focusBias
import com.weiboreopen.app.media.isLongPicture
import com.weiboreopen.app.media.mediaAspect
import com.weiboreopen.app.media.nextVideoSpeed
import com.weiboreopen.app.media.readingStripBounds
import com.weiboreopen.app.media.videoQualityChoices
import com.weiboreopen.app.media.videoQualityLabel
import com.weiboreopen.app.ui.discover.DiscoverBrowseTab
import com.weiboreopen.core.PictureFocus
import com.weiboreopen.core.Playback
import com.weiboreopen.core.SwipeBackMode
import com.weiboreopen.testing.Shrinkers
import com.weiboreopen.testing.forAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationAndMediaPropertyTest {
    // Suppress frame work only. The real drag sessions still update their targets synchronously.
    private val frozenFrames = CoroutineScope(Dispatchers.Unconfined + Job().apply { cancel() })

    @Test
    fun chainedOrdinarySwipesMoveOneVisibleTabPerRelease() {
        val dragType = Class.forName("com.weiboreopen.app.HomeDrag")
        val constructor = dragType.declaredConstructors.single().apply { isAccessible = true }
        val onSnap: () -> Unit = { error("Unexpected animation") }
        forAll(
            name = "BUG-125 chained releases",
            seed = TABS_SEED,
            generate = { random -> List(CHAIN_LENGTH) { if (random.nextBoolean()) -1f else 1f } },
            shrink = { Shrinkers.shrinkList(it) },
        ) { directions ->
            for (hidden in listOf(true, false)) {
                val tabs = visiblePrimaryTabs(hideHotTab = hidden)
                val primary = listOf(HomeTab.Feed, HomeTab.Messages)
                val expected = if (hidden) primary else primary + HomeTab.Discover
                assertEquals(expected, tabs)
                val pager = PagerState { tabs.size }
                val drawer = HomeDrawerMotion(frozenFrames, true) {}
                val state =
                    HomePagerState(pager, tabs, 0, drawer, frozenFrames, true) { error("Premature activation") }
                var index = 0
                // Release again before the physical pager has advanced from Feed.
                for (direction in directions) {
                    index = (index - direction.toInt()).coerceIn(expected.indices)
                    val drag = constructor.newInstance(state, direction, onSnap) as TabDrag
                    drag.move(direction * ORDINARY_SWIPE)
                    drag.finish(0f)
                    assertEquals(expected[index], state.target)
                    assertEquals(0, state.index)
                    assertEquals(0, pager.currentPage)
                }
                assertNull(adjacentTab(tabs, expected.last(), -1f))
                assertNull(adjacentTab(tabs, HomeTab.Feed, 1f))
            }
        }
    }

    @Test
    fun hotFeedIsTerminalEvenBeforeTheInnerPagerSettles() {
        val type = Class.forName("com.weiboreopen.app.ui.discover.BrowseMotion")
        val constructor = type.declaredConstructors.single().apply { isAccessible = true }
        val start = type.declaredMethods.single { it.name == "start" }.apply { isAccessible = true }
        val select: (Int) -> Unit = { error("Premature activation") }
        forAll(
            name = "BUG-125 terminal hot feed",
            seed = HOT_SEED,
            generate = { it.nextFloat() * ORDINARY_SWIPE + SWITCH_THRESHOLD to it.nextBoolean() },
        ) { (distance, reduced) ->
            val pager = PagerState { DiscoverBrowseTab.entries.size }
            val motion = constructor.newInstance(pager, frozenFrames, select)
            val forward = start.invoke(motion, -1f, reduced) as TabDrag
            forward.move(-distance)
            forward.finish(0f)
            assertNull(start.invoke(motion, -1f, reduced))
            val back = start.invoke(motion, 1f, reduced) as TabDrag
            back.move(distance)
            back.finish(0f)
            assertNull(start.invoke(motion, 1f, reduced))
        }
    }

    @Test
    fun directionPoliciesAndReversalsRespectTheSignOfMotion() {
        forAll(
            name = "BUG-127 direction and release",
            seed = DIRECTION_SEED,
            generate = { it.nextInt(1, MAX_DIMENSION).toFloat() },
        ) { dx ->
            for (mode in SwipeBackMode.entries) {
                assertEquals(mode == SwipeBackMode.Left || mode == SwipeBackMode.Both, mode.accepts(-dx))
                assertEquals(mode == SwipeBackMode.Right || mode == SwipeBackMode.Both, mode.accepts(dx))
                assertFalse(mode.accepts(0f))
            }
            val distance = dx / MAX_DIMENSION
            assertEquals(distance >= SWITCH_THRESHOLD, commitTabSwipe(distance, 0f))
            assertFalse(commitTabSwipe(distance, -REVERSE_FLING))
            assertEquals(
                SwipeBackOutcome.Restore,
                SwipeBackMath.decideOutcome(distance, -REVERSE_FLING, SwipeBackMath.POP_VELOCITY_DP_PER_SEC),
            )
        }
    }

    @Test
    fun boundedMirroredTransformsRestoreBothLayersOnCancel() {
        forAll(
            name = "BUG-127 mirrored geometry",
            seed = GEOMETRY_SEED,
            generate = { it.nextFloat() * PROGRESS_RANGE - 1f to it.nextInt(1, MAX_DIMENSION).toFloat() },
        ) { (progress, width) ->
            val right = SwipeBackMath.geometry(progress, width, 1)
            val left = SwipeBackMath.geometry(progress, width, -1)
            assertEquals(progress.coerceIn(0f, 1f) * width, right.foregroundTranslationX, EPSILON)
            assertEquals(-right.foregroundTranslationX, left.foregroundTranslationX, EPSILON)
            assertEquals(-right.underlayTranslationX, left.underlayTranslationX, EPSILON)
            assertEquals(right.underlayScale, left.underlayScale, EPSILON)
            assertEquals(right.scrimAlpha, left.scrimAlpha, EPSILON)
            assertTrue(right.underlayScale in SwipeBackMath.UNDERLAY_MIN_SCALE..1f)
            assertTrue(right.foregroundCornerDp in 0f..SwipeBackMath.MAX_CORNER_DP)
            assertTrue(right.foregroundShadowDp in 0f..SwipeBackMath.MAX_SHADOW_DP)
            assertTrue(right.scrimAlpha in 0f..SwipeBackMath.MAX_SCRIM_ALPHA)
            for (direction in listOf(-1, 1)) {
                val idle = SwipeBackMath.geometry(0f, width, direction)
                assertEquals(0f, idle.foregroundTranslationX, EPSILON)
                assertEquals(0f, idle.underlayTranslationX, EPSILON)
                assertEquals(1f, idle.underlayScale, EPSILON)
                assertEquals(0f, idle.foregroundCornerDp, EPSILON)
                assertEquals(0f, idle.foregroundShadowDp, EPSILON)
            }
        }
    }

    @Test
    fun dockIgnoresReversingJitterInBothStatesAndResetsAtEdges() {
        forAll(
            name = "BUG-125 floating bar hysteresis",
            seed = DOCK_SEED,
            generate = { random -> List(CHAIN_LENGTH) { random.nextInt(1, DOCK_THRESHOLD).toFloat() } },
            shrink = { Shrinkers.shrinkList(it) },
        ) { samples ->
            val threshold = DOCK_THRESHOLD.toFloat()
            val dock = DockScrollHysteresis(threshold)
            for (distance in samples) {
                assertTrue(dock.scroll(-distance, false))
                assertTrue(dock.scroll(distance, false))
            }
            assertFalse(dock.scroll(-threshold, false))
            for (distance in samples) {
                assertFalse(dock.scroll(distance, false))
                assertFalse(dock.scroll(-distance, false))
            }
            assertTrue(dock.scroll(threshold, true))
            assertTrue(dock.scroll(1f - threshold, false))
            assertFalse(dock.scroll(-1f, false))
            assertTrue(dock.scroll(-threshold, true))
        }
    }

    @Test
    fun platformLabelsOverrideMeasuredSizeAndKeepActiveRendition() {
        forAll(
            name = "BUG-108 quality precedence",
            seed = QUALITY_SEED,
            generate = { it.nextInt(1, MAX_DIMENSION) to it.nextInt(1, MAX_DIMENSION) },
        ) { (pixels, height) ->
            val current = Playback("active", null, height, height, "${pixels}p")
            val duplicate = current.copy(url = "other", platformLabel = "${pixels}P")
            val measured = Playback("measured", null, pixels + 1, pixels + 1)
            val unnamed = Playback("unknown", null, null, null)
            val choices = videoQualityChoices(listOf(duplicate, unnamed, measured, measured), current)
            assertEquals("${pixels}P", current.videoQualityLabel())
            assertEquals(listOf(measured, current), choices)
            val branded = current.copy(platformLabel = "原画")
            assertEquals("原画", branded.videoQualityLabel())
            assertEquals(listOf(branded), videoQualityChoices(listOf(branded, unnamed), branded))
        }
    }

    @Test
    fun quickSpeedCycleReturnsToEveryStartingSpeed() {
        forAll(
            name = "BUG-111 quick speed cycle",
            seed = SPEED_SEED,
            generate = { it.nextInt(SPEEDS.size) to it.nextInt(1, CHAIN_LENGTH) },
        ) { (start, taps) ->
            var speed = SPEEDS[start]
            repeat(taps) { step ->
                speed = nextVideoSpeed(speed)
                assertEquals(SPEEDS[(start + step + 1) % SPEEDS.size], speed, EPSILON)
            }
        }
    }

    @Test
    fun cancelledOrBoostedSeeksNeverCommitButReleaseCommitsOnce() {
        forAll(
            name = "BUG-112 seek cancellation",
            seed = SEEK_SEED,
            generate = { it.nextInt(-MAX_DIMENSION, MAX_DIMENSION) to it.nextInt(1, MAX_DIMENSION) },
        ) { (drag, width) ->
            val gestures = VideoGestures({ error("brightness") }, { error("volume") }, {}, {})
            val commits = mutableListOf<Long>()

            fun dragToPreview() {
                gestures.begin(0L, DURATION_MS)
                gestures.update(VideoGestureAxis.Seek, Offset(drag.toFloat(), 0f), width.toFloat(), width.toFloat())
            }
            dragToPreview()
            gestures.cancel()
            gestures.finish { commits.add(it) }
            dragToPreview()
            gestures.beginSpeedBoost()
            gestures.finish { commits.add(it) }
            assertTrue(commits.isEmpty())
            dragToPreview()
            gestures.finish { commits.add(it) }
            gestures.finish { commits.add(it) }
            val fraction = commits.single().toFloat() / DURATION_MS
            assertEquals((drag.toFloat() / width).coerceIn(0f, 1f), fraction, 1f / DURATION_MS)
        }
    }

    @Test
    fun tallBadgeSwitchesExactlyAtTwoAndAHalfWidths() {
        forAll(
            name = "BUG-116 long picture threshold",
            seed = BADGE_SEED,
            generate = { it.nextInt(1, MAX_DIMENSION) },
            shrink = { Shrinkers.shrinkInt(it).filter { size -> size > 0 } },
        ) { width ->
            val threshold = (width * ASPECT_NUMERATOR + 1) / ASPECT_DENOMINATOR
            assertFalse(isLongPicture(mediaAspect(width, threshold - 1)))
            assertTrue(isLongPicture(mediaAspect(width, threshold)))
            assertTrue(isLongPicture(mediaAspect(width, threshold + 1)))
        }
    }

    @Test
    fun focusBiasStaysInsideTheCroppedAxisAndNeverRecrops() {
        forAll(
            name = "BUG-117 focus crop bounds",
            seed = FOCUS_SEED,
            generate = { random ->
                val focus = PictureFocus(random.nextFloat(), random.nextFloat(), random.nextFloat(), random.nextFloat())
                Triple(focus, random.nextInt(1, MAX_DIMENSION).toFloat(), random.nextInt(1, MAX_DIMENSION).toFloat())
            },
        ) { (focus, source, target) ->
            val bias = focusBias(focus, source, target)
            assertTrue(bias.x in -1f..1f && bias.y in -1f..1f)
            if (source >= target) assertEquals(0f, bias.y, EPSILON)
            if (source <= target) assertEquals(0f, bias.x, EPSILON)
            assertEquals(focusBias(null, source, target), focusBias(focus, source, target, alreadyCropped = true))
        }
    }

    @Test
    fun decodedStripsContainEveryVisibleRowIncludingTheFinalRow() {
        forAll(
            name = "BUG-123 final source strip",
            seed = STRIP_SEED,
            generate = { random ->
                val height = random.nextInt(1, MAX_HEIGHT)
                val visible = random.nextInt(1, height + 1)
                Triple(height, visible, random.nextInt(height - visible + 1))
            },
        ) { (height, visible, offset) ->
            for (top in listOf(0, offset, height - visible)) {
                val bounds = readingStripBounds(height, visible, top + visible / 2)
                assertTrue(bounds.first >= 0 && bounds.last < height)
                assertTrue(top in bounds)
                assertTrue(top + visible - 1 in bounds)
            }
        }
    }

    private companion object {
        const val TABS_SEED = 12501L
        const val HOT_SEED = 12503L
        const val ORDINARY_SWIPE = 0.5f
        const val DIRECTION_SEED = 12701L
        const val GEOMETRY_SEED = 12702L
        const val DOCK_SEED = 12502L
        const val QUALITY_SEED = 10801L
        const val SPEED_SEED = 11101L
        const val SEEK_SEED = 11201L
        const val BADGE_SEED = 11601L
        const val FOCUS_SEED = 11701L
        const val STRIP_SEED = 12301L
        const val CHAIN_LENGTH = 24
        const val MAX_DIMENSION = 4096
        const val MAX_HEIGHT = 100_000
        const val SWITCH_THRESHOLD = 0.25f
        const val REVERSE_FLING = 1500f
        const val PROGRESS_RANGE = 3f
        const val EPSILON = 0.00001f
        const val DOCK_THRESHOLD = 84
        const val DURATION_MS = 10_000L
        const val ASPECT_NUMERATOR = 5
        const val ASPECT_DENOMINATOR = 2
        val SPEEDS = listOf(1f, 1.25f, 1.5f, 2f)
    }
}
