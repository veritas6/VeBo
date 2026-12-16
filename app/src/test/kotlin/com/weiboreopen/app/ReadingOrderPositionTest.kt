package com.weiboreopen.app

import android.content.Intent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReadingOrderPositionTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun geometryDiagnosticsAreExplicitAndIntentCanOnlyBeConsumedOnce() {
        val intent = Intent()
        assertNull(intent.readingDiagnostics)
        intent.putExtra("reading_geometry_once", true)
        assertNotNull(intent.readingDiagnostics)
        assertFalse(intent.hasExtra("reading_geometry_once"))
        assertNull(intent.readingDiagnostics)
    }

    @Test
    fun readingBcDiagnosticsRequireExplicitIsolatedLoopback() {
        val intent = Intent().putExtra("fixture_reading_bc", true).putExtra("reading_geometry_once", true)
        assertNull(intent.readingDiagnostics)
        intent.putExtra("reading_geometry_once", true).putExtra("loopback", true)
        assertNull(intent.readingDiagnostics)
        intent.putExtra("reading_geometry_once", true).putExtra("isolated_loopback", true)
        assertNotNull(intent.readingDiagnostics)
        assertNull(intent.readingDiagnostics)
    }

    @Test
    fun onlyExplicitHeldTrialExposesValidatedScope() {
        val id = "11111111111111111111111111111111"
        val intent =
            Intent()
                .putExtra("loopback", true)
                .putExtra("isolated_loopback", true)
                .putExtra("fixture_reading_bc", true)
                .putExtra("fixture_storage_id", id)
        intent.putExtra("reading_geometry_once", true)
        assertNull(intent.readingDiagnostics?.scopedHeldNeighbor)
        intent.putExtra("fixture_fail_once", "reading-neighbor-held")
        intent.putExtra("reading_geometry_once", true)
        assertEquals("loopback-isolated-$id", intent.readingDiagnostics?.scopedHeldNeighbor)
        intent.putExtra("fixture_storage_id", "bad")
        intent.putExtra("reading_geometry_once", true)
        assertNull(intent.readingDiagnostics)
        intent.removeExtra("fixture_storage_id")
        intent.putExtra("reading_geometry_once", true)
        assertNotNull(intent.readingDiagnostics)
    }

    @Test
    fun changingDirectionTwicePreservesSameCardAndPhysicalPosition() {
        val posts = (1..12).toList()
        val reverse = mutableStateOf(false)
        var anchor: OrderSwitchAnchor? = null
        lateinit var list: LazyListState
        compose.setContent {
            val state =
                rememberLazyListState(
                    initialFirstVisibleItemIndex = 4,
                    initialFirstVisibleItemScrollOffset = 25,
                )
            list = state
            val entries = if (reverse.value) posts.reversed() else posts
            LazyColumn(
                Modifier.height(320.dp).fillMaxWidth(),
                state = state,
                reverseLayout = reverse.value,
                contentPadding = PaddingValues(bottom = HomeDockPadding),
            ) {
                items(entries, key = { "post:$it" }, contentType = { "post" }) { id ->
                    val adjustment = if (reverse.value && id == anchor?.statusId?.toInt()) 36 else 0
                    Box(Modifier.fillMaxWidth().height((70 + id % 3 * 60 + adjustment).dp).testTag("post:$id"))
                }
            }
            LaunchedEffect(reverse.value) {
                anchor?.let { state.restoreOrderAnchor(entries.indexOf(it.statusId.toInt()), it) }
            }
        }
        compose.runOnIdle { anchor = requireNotNull(list.focusedOrderAnchor()) }
        val initial = requireNotNull(anchor)
        val card = compose.onNodeWithTag("post:${initial.statusId}")
        val before = card.fetchSemanticsNode().boundsInRoot.top
        for (direction in listOf(true, false)) {
            compose.runOnIdle { reverse.value = direction }
            compose.waitForIdle()
            compose.runOnIdle {
                assertEquals(initial.statusId, list.focusedOrderAnchor()?.statusId)
            }
            assertEquals(before, card.fetchSemanticsNode().boundsInRoot.top, 2f)
        }
    }

    @Test
    fun clippedLongCardKeepsItsTopAcrossDirectionWithUnequalBoundaryRows() = verifyClippedRoundTrip(false)

    @Test
    fun readingBcPreparationDoesNotConsumeEitherMeasuredSwitch() = verifyClippedRoundTrip(true)

    private fun verifyClippedRoundTrip(prepareReverse: Boolean) {
        val reverse = mutableStateOf(!prepareReverse)
        var anchor: OrderSwitchAnchor? = null
        val logs = CopyOnWriteArrayList<String>()
        val trace = CopyOnWriteArrayList<String>()
        val diagnostics = roundTripDiagnostics(logs, trace, prepareReverse)
        lateinit var list: LazyListState
        compose.setContent {
            val state =
                rememberLazyListState(
                    initialFirstVisibleItemIndex = if (prepareReverse) 1 else 2,
                    initialFirstVisibleItemScrollOffset = 64,
                )
            list = state
            LaunchedEffect(state) { diagnostics.observe(state) }
            val posts = if (reverse.value) listOf(3, 2, 1) else listOf(1, 2, 3)
            LazyColumn(
                Modifier.height(780.dp).fillMaxWidth(),
                state = state,
                reverseLayout = reverse.value,
                contentPadding = PaddingValues(bottom = HomeDockPadding),
            ) {
                if (reverse.value) item(key = "more", contentType = "page") { Box(Modifier.height(48.dp)) }
                items(posts, key = { "post:$it" }, contentType = { "post" }) { id ->
                    Box(Modifier.fillMaxWidth().height((if (id == 2) 630 else 190).dp).testTag("post:$id"))
                }
                if (reverse.value) {
                    item(key = "refresh", contentType = "page") { Box(Modifier.height(31.dp)) }
                } else {
                    item(key = "more", contentType = "page") { Box(Modifier.height(48.dp)) }
                }
            }
            LaunchedEffect(reverse.value) {
                anchor?.let {
                    val index = posts.indexOf(it.statusId.toInt()) + if (reverse.value) 1 else 0
                    state.restoreOrderAnchor(index, it, diagnostics)
                }
            }
        }
        if (prepareReverse) {
            compose.runOnIdle {
                val preparationAnchor = requireNotNull(list.focusedOrderAnchor())
                anchor = preparationAnchor
                diagnostics.before(list, preparationAnchor)
                reverse.value = true
            }
            compose.waitForIdle()
            assertTrue(logs.isEmpty())
            assertTrue(trace.isEmpty())
        }
        compose.runOnIdle { anchor = requireNotNull(list.focusedOrderAnchor()) }
        val initial = requireNotNull(anchor)
        val card = compose.onNodeWithTag("post:${initial.statusId}")
        val before = card.fetchSemanticsNode().boundsInRoot.top
        assertClippedSwitches(list, reverse, diagnostics, logs, initial, before)
        if (prepareReverse) assertTrace(trace) else assertTrue(trace.isEmpty())
    }

    private fun roundTripDiagnostics(
        logs: MutableList<String>,
        trace: MutableList<String>,
        prepareReverse: Boolean,
    ) = GeometryDiagnostics(
        emit = { logs.add(it) },
        startInReverse = prepareReverse,
        traceEmit = if (prepareReverse) ({ trace.add(it) }) else null,
    )

    private fun assertTrace(trace: List<String>) {
        val records =
            trace.map { line ->
                line.split(' ').associate { field -> field.substringBefore('=') to field.substringAfter('=') }
            }
        for (sequence in listOf("1", "2")) {
            val measured = records.filter { it["seq"] == sequence }
            assertEquals("before", measured.first()["phase"])
            assertEquals("stable", measured.last()["phase"])
            val restored = measured.single { it["phase"] == "restored" }
            assertEquals("true", restored["target_visible"])
            assertTrue(restored.getValue("items").contains("0:p:same:"))
            assertTrue(measured.any { it["phase"] == "OrderScrollTo" })
            assertTrue(measured.any { it["phase"] == "OrderScrollBy" })
            val layouts = measured.map { it.getValue("layout_seq").toInt() }
            assertEquals(layouts.sorted(), layouts)
        }
        assertTrue(trace.none { "post:" in it })
    }

    private fun assertClippedSwitches(
        list: LazyListState,
        reverse: androidx.compose.runtime.MutableState<Boolean>,
        diagnostics: GeometryDiagnostics,
        logs: List<String>,
        initial: OrderSwitchAnchor,
        before: Float,
    ) {
        val card = compose.onNodeWithTag("post:${initial.statusId}")
        for (direction in listOf(false, true)) {
            compose.runOnIdle {
                diagnostics.before(list, initial)
                reverse.value = direction
            }
            compose.waitForIdle()
            compose.runOnIdle { assertEquals(initial.statusId, list.focusedOrderAnchor()?.statusId) }
            assertEquals(before, card.fetchSemanticsNode().boundsInRoot.top, 2f)
            compose.waitUntil(timeoutMillis = 5_000) { logs.size == if (direction) 6 else 3 }
        }
        assertGeometryRecords(logs, initial)
        compose.runOnIdle {
            diagnostics.before(list, initial)
            reverse.value = false
        }
        compose.waitForIdle()
        assertEquals(6, logs.size)
    }

    private fun assertGeometryRecords(
        logs: List<String>,
        initial: OrderSwitchAnchor,
    ) {
        val records =
            logs.map { line -> line.split(' ').associate { it.substringBefore('=') to it.substringAfter('=') } }
        val phases = listOf("before", "restored", "stable", "before", "restored", "stable")
        assertEquals(phases, records.map { it["phase"] })
        val fields =
            setOf(
                "seq",
                "phase",
                "ms",
                "reverse",
                "same_card",
                "index_match",
                "target_top_px",
                "top_px",
                "card_height_px",
                "viewport_px",
                "before_padding_px",
                "after_padding_px",
                "start_offset_px",
                "end_offset_px",
                "can_backward",
                "can_forward",
                "scrolling",
                "requested_px",
                "consumed_px",
            )
        for (record in records) {
            assertEquals(fields, record.keys)
            assertTrue(record.getValue("same_card").toBoolean())
            assertTrue(record.getValue("index_match").toBoolean())
            assertEquals(initial.physicalTop.toFloat(), record.getValue("top_px").toFloat(), 2f)
            assertEquals(initial.physicalTop, record.getValue("target_top_px").toInt())
            assertTrue(
                record.filterKeys { it != "phase" }.values.all {
                    it == "true" || it == "false" || it.toDoubleOrNull() != null
                },
            )
        }
        assertEquals(listOf("true", "false", "false", "false", "true", "true"), records.map { it["reverse"] })
    }
}
