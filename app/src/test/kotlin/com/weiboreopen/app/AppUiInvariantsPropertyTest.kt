package com.weiboreopen.app

import com.weiboreopen.app.design.SwipeBackMath
import com.weiboreopen.app.design.SwipeBackOutcome
import com.weiboreopen.app.media.VideoGestureAxis
import com.weiboreopen.app.media.clampBrightness
import com.weiboreopen.app.media.computeSeekPreviewMs
import com.weiboreopen.app.media.computeVolumeIndex
import com.weiboreopen.app.media.lockGestureAxis
import com.weiboreopen.app.media.safePipAspectRatio
import com.weiboreopen.app.ui.compose.ComposeMode
import com.weiboreopen.app.ui.compose.ComposeUiState
import com.weiboreopen.app.ui.compose.MAX_POST_IMAGES
import com.weiboreopen.app.ui.compose.SlotGridGeometry
import com.weiboreopen.app.ui.compose.StaticSlotDragMath
import com.weiboreopen.core.PostVisibility
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Property-based & formal invariant verification suite for V2 UI state machines & gesture math.
 * Converts every past UI/interaction defect class into deterministic randomized invariants.
 */
class AppUiInvariantsPropertyTest {
    @Test
    fun staticSlotDragReorderEliminatesOscillationAndPreservesBijection() {
        val rng = Random(20261212)

        repeat(300) {
            val count = rng.nextInt(1, MAX_POST_IMAGES + 1)
            val tileW = rng.nextFloat() * 120f + 60f
            val tileH = rng.nextFloat() * 100f + 50f
            val gap = rng.nextFloat() * 16f + 2f

            var order = (0 until count).toList()
            val uris = List(count) { "content://photo/$it" }
            var composeState = ComposeUiState(mode = ComposeMode.NewPost, imageUris = uris)

            val geometry = SlotGridGeometry(tileW, tileH, gap)
            // Invariant 4a: Static slot hit-test is invariant to tile permutation (proves zero oscillation/flicker)
            for (slot in 0 until count) {
                val origin = StaticSlotDragMath.slotOrigin(slot, geometry)
                val cx = origin.x + tileW * (0.1f + rng.nextFloat() * 0.8f)
                val cy = origin.y + tileH * (0.1f + rng.nextFloat() * 0.8f)
                assertEquals(slot, StaticSlotDragMath.hitTestSlot(cx, cy, count, geometry))
            }

            // Invariant 4b: Arbitrary move sequences preserve exact permutation bijection
            repeat(12) {
                val from = rng.nextInt(count)
                val to = rng.nextInt(count)
                order = StaticSlotDragMath.moveSlot(order, from, to)
                assertEquals(count, order.size)
                assertEquals((0 until count).toSet(), order.toSet())

                val movedUri = composeState.imageUris[from]
                composeState = composeState.moveImage(from, to)
                assertEquals(count, composeState.imageUris.size)
                assertEquals(uris.toSet(), composeState.imageUris.toSet())
                assertEquals(movedUri, composeState.imageUris[to])
            }

            // Invariant 4c: Out-of-bounds or same-slot move is strictly a no-op
            assertEquals(order, StaticSlotDragMath.moveSlot(order, -1, 0))
            assertEquals(order, StaticSlotDragMath.moveSlot(order, 0, count))
            assertEquals(order, StaticSlotDragMath.moveSlot(order, 0, 0))
        }
    }

    @Test
    fun parallaxSwipeBackGeometryAndThresholdsPreserveMonotonicInvariants() {
        val rng = Random(20261213)

        repeat(300) {
            val widthPx = rng.nextFloat() * 1400f + 320f
            val p1 = rng.nextFloat()
            val p2 = (p1 + rng.nextFloat() * (1f - p1)).coerceIn(0f, 1f)
            val g1 = SwipeBackMath.geometry(p1, widthPx)
            val g2 = SwipeBackMath.geometry(p2, widthPx)

            // Invariant 5a: Monotonic foreground translation & valid corner/shadow bounds
            assertTrue(g1.foregroundTranslationX in 0f..widthPx)
            assertTrue(g2.foregroundTranslationX >= g1.foregroundTranslationX - 1e-3f)
            assertTrue(g1.foregroundCornerDp in 0f..SwipeBackMath.MAX_CORNER_DP)
            assertTrue(g1.foregroundShadowDp in 0f..SwipeBackMath.MAX_SHADOW_DP)

            // The retained page recedes during the initial ramp, then approaches full size.
            assertTrue(g1.underlayScale in SwipeBackMath.UNDERLAY_MIN_SCALE..1f)
            assertTrue(g2.underlayScale in SwipeBackMath.UNDERLAY_MIN_SCALE..1f)
            if (p2 <= SwipeBackMath.UNDERLAY_PEAK_PROGRESS) assertTrue(g2.underlayScale <= g1.underlayScale)
            if (p1 >= SwipeBackMath.UNDERLAY_PEAK_PROGRESS) assertTrue(g2.underlayScale >= g1.underlayScale)
            assertTrue(g1.scrimAlpha in 0f..SwipeBackMath.MAX_SCRIM_ALPHA)
            assertTrue(g2.scrimAlpha <= g1.scrimAlpha + 1e-5f)

            // Invariant 5c: Left-edge swipe is ALWAYS allowed even when full-width swipe is disabled (Tabs 1/2)
            val edgePx = 84f
            val edgeX = rng.nextFloat() * edgePx
            assertTrue(SwipeBackMath.canStartSwipe(edgeX, edgePx, allowFullWidthSwipe = false))

            // Invariant 5d: Pop decision is monotonic in both progress and rightward velocity
            val vThreshold = 1800f
            val v1 = rng.nextFloat() * 3000f - 500f
            val v2 = v1 + rng.nextFloat() * 1000f
            if (SwipeBackMath.decideOutcome(p1, v1, vThreshold) == SwipeBackOutcome.Pop) {
                assertEquals(SwipeBackOutcome.Pop, SwipeBackMath.decideOutcome(p2, v2, vThreshold))
            }
        }
    }

    @Test
    fun releaseVelocityPreservesDirectionAndReversalInWidthsPerSecond() {
        assertEquals(SwipeBackOutcome.Restore, SwipeBackMath.decideOutcome(0.55f, -700f, 650f))
        assertEquals(SwipeBackOutcome.Pop, SwipeBackMath.decideOutcome(0.55f, -300f, 650f))
        assertEquals(2f, SwipeBackMath.releaseVelocity(1200f, 600f, 1), 0f)
        assertEquals(2f, SwipeBackMath.releaseVelocity(-1200f, 600f, -1), 0f)
        assertEquals(-0.5f, SwipeBackMath.releaseVelocity(300f, 600f, -1), 0f)
    }

    @Test
    fun retainedPageRestoresFromShallowParallax() {
        val start = SwipeBackMath.geometry(0f, 1000f)
        assertEquals(0f, start.underlayTranslationX, 0f)
        assertEquals(1f, start.underlayScale, 0f)
        val peak = SwipeBackMath.geometry(SwipeBackMath.UNDERLAY_PEAK_PROGRESS, 1000f)
        assertEquals(-120f, peak.underlayTranslationX, 1e-3f)
        assertEquals(0.975f, peak.underlayScale, 1e-3f)
        assertEquals(0.18f, start.scrimAlpha, 1e-3f)
        val end = SwipeBackMath.geometry(1f, 1000f)
        assertEquals(0f, end.underlayTranslationX, 1e-3f)
        assertEquals(1f, end.underlayScale, 1e-3f)
        assertEquals(0f, end.scrimAlpha, 1e-3f)
    }

    @Test
    fun cancellingEitherSwipeDirectionApproachesIdentityWithoutAnEndpointJump() {
        for (direction in listOf(-1, 1)) {
            val almostIdle = SwipeBackMath.geometry(0.0001f, 1000f, direction)
            assertEquals(0f, almostIdle.underlayTranslationX, 0.001f)
            assertEquals(1f, almostIdle.underlayScale, 0.00001f)
            val settled = SwipeBackMath.geometry(0f, 1000f, direction)
            assertEquals(0f, settled.underlayTranslationX, 0f)
            assertEquals(1f, settled.underlayScale, 0f)
        }
    }

    @Test
    fun delayedExitRemovesOnlyItsOwnPageEvenWhenNewPageIsEqual() {
        val exiting = AppPage.Profile("sample")
        val newer = exiting.copy()
        val pages = mutableListOf<AppPage>(exiting, AppPage.Saved, newer)
        assertTrue(pages.removePageByIdentity(exiting))
        assertFalse(pages.removePageByIdentity(exiting))
        assertEquals(2, pages.size)
        assertSame(AppPage.Saved, pages.first())
        assertSame(newer, pages.last())
    }

    @Test
    fun bidirectionalSwipeBackMirrorsGeometryAndCapturesLeftOnlyWhenEnabled() {
        val slop = 24f
        assertFalse(SwipeBackMath.shouldCaptureHorizontalDrag(-80f, 5f, slop, allowLeftSwipe = false))
        assertTrue(SwipeBackMath.shouldCaptureHorizontalDrag(-80f, 5f, slop, allowLeftSwipe = true))
        assertTrue(SwipeBackMath.shouldCaptureHorizontalDrag(80f, 5f, slop, allowLeftSwipe = true))
        assertFalse(SwipeBackMath.shouldCaptureHorizontalDrag(-40f, 50f, slop, allowLeftSwipe = true))

        val right = SwipeBackMath.geometry(0.4f, 1000f, direction = 1)
        val left = SwipeBackMath.geometry(0.4f, 1000f, direction = -1)
        assertEquals(400f, right.foregroundTranslationX, 1e-3f)
        assertEquals(-400f, left.foregroundTranslationX, 1e-3f)
        assertEquals(-right.underlayTranslationX, left.underlayTranslationX, 1e-3f)
        assertEquals(right.foregroundCornerDp, left.foregroundCornerDp, 1e-3f)
        assertEquals(right.scrimAlpha, left.scrimAlpha, 1e-3f)
    }

    @Test
    fun restrictedDraftAudienceNeverSilentlyBecomesPublic() {
        val rng = Random(20261214)
        var state =
            ComposeUiState(
                mode = ComposeMode.NewPost,
                text = "历史受限草稿",
                imageUris = listOf("content://a", "content://b", "content://c"),
                visibility = null,
            )

        // Invariant 6: Edits, emoji inserts, and drag-reorders MUST NOT turn unknown/restricted visibility into Public
        repeat(100) { step ->
            state =
                when (rng.nextInt(4)) {
                    0 -> state.editText("更新正文 $step")
                    1 -> state.insertEmoji("[微笑]", 0, 0)
                    2 -> state.moveImage(rng.nextInt(state.imageUris.size), rng.nextInt(state.imageUris.size))
                    else -> state.insertText("#话题#", state.text.length, state.text.length)
                }
            assertNull("Unknown/restricted draft must never silently become Public", state.visibility)
            assertFalse("Unknown/restricted draft must remain unsubmittable", state.canSubmit)
        }

        // Only explicit user choice enables submission
        val chosen = state.setVisibility(PostVisibility.OnlyMe)
        assertEquals(PostVisibility.OnlyMe, chosen.visibility)
        assertTrue(chosen.canSubmit)
    }

    @Test
    fun videoGestureMathPreservesSafeBoundsAndHalfScreenPartition() {
        val rng = Random(20261215)

        repeat(300) {
            val width = rng.nextFloat() * 1200f + 400f
            val height = rng.nextFloat() * 1600f + 400f
            val slop = 24f

            // Invariant 7a: Brightness strictly stays in [0.05, 1.0]
            val b = clampBrightness(rng.nextFloat(), rng.nextFloat() * 4000f - 2000f, height)
            assertTrue("Brightness out of safe range: $b", b in 0.05f..1f)

            // Invariant 7b: Volume index strictly stays in [0, maxVolume]
            val maxVol = rng.nextInt(1, 30)
            val vol = computeVolumeIndex(rng.nextInt(0, maxVol + 1), maxVol, rng.nextFloat() * 4000f - 2000f, height)
            assertTrue("Volume out of range: $vol / $maxVol", vol in 0..maxVol)

            // Invariant 7c: Seek preview strictly stays in [0, durationMs]
            val duration = rng.nextLong(1_000L, 3_600_000L)
            val startMs = rng.nextLong(0L, duration)
            val deltaX = rng.nextFloat() * 4000f - 2000f
            val seek = computeSeekPreviewMs(startMs, duration, deltaX, width)
            assertTrue("Seek out of range: $seek / $duration", seek in 0L..duration)

            // Invariant 7d: Strict left-half brightness vs right-half volume partition for vertical drags
            val dy = (if (rng.nextBoolean()) 1f else -1f) * (slop + rng.nextFloat() * 300f + 10f)
            val leftX = 40f + rng.nextFloat() * (width / 2f - 50f)
            val rightX = width / 2f + 10f + rng.nextFloat() * (width / 2f - 50f)
            assertEquals(VideoGestureAxis.Brightness, lockGestureAxis(0f, dy, leftX, width, slop))
            assertEquals(VideoGestureAxis.Volume, lockGestureAxis(0f, dy, rightX, width, slop))

            // Invariant 7e: PiP aspect ratio stays strictly within Android safe [0.43, 2.37] bounds
            val (pw, ph) = safePipAspectRatio(rng.nextInt(-50, 4000), rng.nextInt(-50, 4000))
            val ratio = pw.toDouble() / ph.toDouble()
            assertTrue("PiP ratio $ratio out of Android bounds", ratio in 0.42..2.38)
        }
    }

    @Test
    fun dockScrollHysteresisResistsMicroJitterAndRestoresAtBoundaries() {
        val rng = Random(20261216)
        val threshold = 84f

        repeat(300) {
            val dock = DockScrollHysteresis(threshold)
            // Invariant 8a: Alternating micro-jitter below threshold never flips dock visibility
            repeat(20) { step ->
                val jitter = (if (step % 2 == 0) 1f else -1f) * (rng.nextFloat() * (threshold * 0.8f))
                assertTrue("Micro-jitter must not hide dock", dock.scroll(jitter, atEdge = false))
            }

            // Invariant 8b: Arbitrary scroll stream followed by atEdge=true ALWAYS restores visibility
            repeat(25) {
                dock.scroll(rng.nextFloat() * 400f - 200f, atEdge = false)
            }
            assertTrue("Reaching list boundary must always restore dock", dock.scroll(-500f, atEdge = true))
        }
    }
}
