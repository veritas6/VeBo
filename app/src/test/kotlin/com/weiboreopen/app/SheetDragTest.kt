package com.weiboreopen.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalReducedMotion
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
class SheetDragTest {
    @get:Rule val compose = createComposeRule()

    private var dismissals = 0
    private lateinit var list: LazyListState
    private lateinit var drag: SheetDrag

    private fun mountSheet() {
        val open = mutableStateOf(0)
        compose.setContent {
            CompositionLocalProvider(LocalReducedMotion provides false) {
                key(open.value) {
                    drag =
                        rememberSheetDrag {
                            dismissals++
                            open.value++
                        }
                    list = rememberLazyListState()
                    Column {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(80.dp)
                                .testTag("handle")
                                .sheetHeader(drag),
                        )
                        LazyColumn(Modifier.height(360.dp).testTag("rows").sheetList(drag, list), state = list) {
                            items(30, key = { it }, contentType = { "row" }) {
                                Box(Modifier.fillMaxWidth().height(60.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    @Test fun headerAndLazyListCanDismissButListScrollsFirst() {
        mountSheet()
        compose.onNodeWithTag("handle").performTouchInput {
            swipe(center, center.copy(y = centerY + 180.dp.toPx()), 240)
        }
        compose.runOnIdle { assertEquals(1, dismissals) }
        val rows = compose.onNodeWithTag("rows")
        rows.performScrollToIndex(10)
        rows.performTouchInput { swipeUp() }
        val afterUp = compose.runOnIdle { list.firstVisibleItemIndex }
        assertTrue(afterUp > 10)
        rows.performTouchInput { swipe(center, center.copy(y = centerY + 110.dp.toPx()), 500) }
        compose.runOnIdle {
            assertTrue(list.firstVisibleItemIndex < afterUp)
            assertEquals(1, dismissals)
        }
        rows.performScrollToIndex(0)
        rows.performTouchInput { swipeDown() }
        compose.runOnIdle { assertEquals(2, dismissals) }
    }

    @Test fun nonTopListScrollsWhileHeaderRebounds() {
        mountSheet()
        val rows = compose.onNodeWithTag("rows")
        rows.performScrollToIndex(10)
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("handle").performTouchInput {
            swipe(center, center.copy(y = centerY + 60.dp.toPx()), 400)
        }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            assertFalse(drag.userDragging)
            assertTrue(drag.offset > 0f)
        }
        rows.performTouchInput {
            down(center)
            moveBy(Offset(0f, 40.dp.toPx()))
            moveBy(Offset(0f, 40.dp.toPx()))
        }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            assertTrue(list.firstVisibleItemIndex < 10)
            assertFalse(drag.userDragging)
            assertTrue(drag.offset > 0f)
        }
        rows.performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.runOnIdle {
            assertEquals(0f, drag.offset)
            assertEquals(0, dismissals)
        }
    }

    @Test fun releaseContinuesToBottomWithVelocityAndScrimThenReopensCleanly() {
        val visible = mutableStateOf(true)
        compose.setContent {
            CompositionLocalProvider(LocalReducedMotion provides false) {
                DraggableSheet(visible.value, { visible.value = false }) { state ->
                    drag = state
                    Box(Modifier.fillMaxWidth().height(400.dp))
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        val start =
            compose.runOnIdle {
                val half = drag.height / 2f
                drag.pull(half, 0, 0)
                assertEquals(0.5f, drag.scrimFraction, 0.001f)
                drag.release(4f * drag.height)
                Snapshot.sendApplyNotifications()
                assertEquals(half, drag.offset, 0f)
                half
            }
        compose.mainClock.advanceTimeBy(64)
        compose.runOnIdle {
            assertFalse(visible.value)
            assertTrue(drag.offset > start && drag.offset < drag.height)
            assertTrue(drag.scrimFraction > 0f && drag.scrimFraction < 0.5f)
        }
        compose.mainClock.advanceTimeBy(800)
        compose.runOnIdle {
            assertEquals(0f, drag.scrimFraction, 0f)
            visible.value = true
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.autoAdvance = true
        compose.runOnIdle {
            assertEquals(0f, drag.offset, 0f)
            assertEquals(1f, drag.scrimFraction, 0f)
        }
    }

    @Test fun listGetsScrollUntilAtTopAndUpwardReversalReturnsRemainder() {
        val drag = SheetDrag()
        assertEquals(0f, drag.pull(40f, 1, 0))
        assertEquals(0f, drag.pull(40f, 0, 1))
        assertEquals(40f, drag.pull(40f, 0, 0))
        assertEquals(-40f, drag.pull(-90f, 0, 0))
        assertEquals(0f, drag.offset)
        assertEquals(0f, drag.pull(-10f, 0, 0))
    }

    @Test fun releaseReturnsBothScrollDirectionsToTheNonTopListBeforeTheFirstSpringFrame() {
        val drag = SheetDrag()
        drag.pull(50f, 0, 0)
        drag.release(0f)
        assertEquals(50f, drag.offset)
        assertEquals(0f, drag.pull(20f, 1, 0))
        assertEquals(0f, drag.pull(-20f, 0, 1))
        assertEquals(50f, drag.offset)
        assertEquals(-20f, drag.pull(-20f, 0, 0))
    }

    @Test fun settleUsesDistanceAndDirectionalVelocity() {
        val drag = SheetDrag()
        assertFalse(drag.shouldDismiss(1200f, 1f))
        drag.pull(30f, 0, 0)
        assertFalse(drag.shouldDismiss(50f, 1f))
        assertTrue(drag.shouldDismiss(1200f, 1f))
        drag.pull(100f, 0, 0)
        assertTrue(drag.shouldDismiss(0f, 1f))
        assertFalse(drag.shouldDismiss(-1200f, 1f))
        assertFalse(drag.shouldDismiss(0f, 2f))
    }
}
