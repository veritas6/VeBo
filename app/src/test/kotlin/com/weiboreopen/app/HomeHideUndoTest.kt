package com.weiboreopen.app

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.ViewModelProvider
import com.weiboreopen.core.RepositoryFeed
import com.weiboreopen.core.engine.TimelineEntry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLog
import kotlin.math.abs
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeHideUndoTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var model: WeiboAppViewModel
    private lateinit var source: AppSource
    private val observer = UndoViewportObserver()

    @Before
    fun setup() {
        val application = RuntimeEnvironment.getApplication()
        compose.runOnIdle {
            model =
                ViewModelProvider(
                    compose.activity,
                    ViewModelProvider.AndroidViewModelFactory(application),
                )[WeiboAppViewModel::class.java]
            model.initialize(true, true, FixtureReadOptions())
        }
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            !model.state.value.busy
        }
        check(model.state.value.ready)
        source = requireNotNull(model.source.value)
        val state = model.state.value
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalReadingDiagnostics provides observer) {
                    WeiboApp(model, source, state)
                }
            }
        }
    }

    @After
    fun cleanup() {
        compose.runOnIdle { compose.activity.viewModelStore.clear() }
    }

    @Test
    fun undoRestoresLocalFeedAndFirstViewportWithoutScrollingOrRefreshing() {
        val original = startHide()
        val hidden = hideAndRead(original)
        val restored = undoAndRead(original)
        println("hide-undo original=$original hidden=$hidden restored=$restored")
        assertEquals("local feed restored, not a refresh", original.ids, restored.ids)
        assertEquals("no refresh or load-more after hide/undo", original.requests, restored.requests)
        assertPosition(original.viewport, restored.first, TARGET)
        assertPosition(original.viewport, restored.first, CONTROL)
        assertPosition(original.viewport, restored.stable, TARGET)
        assertPosition(original.viewport, restored.stable, CONTROL)
    }

    @Test
    fun undoAfterReaderScrollDoesNotRestoreOldViewport() {
        val original = startHide()
        val hidden = hideAndRead(original)
        compose.onNode(hasTestTag("fixture_post_$CONTROL")).performTouchInput {
            swipeUp(startY = height * .8f, endY = height * .4f, durationMillis = 800)
        }
        val moved = currentViewport()
        val hiddenTop = requireNotNull(hidden.controlTop)
        val movedTop = requireNotNull(moved.controlTop)
        assertTrue("reader scroll must move control", abs(movedTop - hiddenTop) > tolerance(moved))
        val restored = undoAndRead(original)
        println("hide-undo active hidden=$hidden moved=$moved restored=$restored")
        assertEquals(original.ids, restored.ids)
        assertEquals(original.requests, restored.requests)
        assertPosition(moved, restored.first, CONTROL)
        assertPosition(moved, restored.stable, CONTROL)
    }

    private fun startHide(): OriginalFeed {
        val list = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
        try {
            compose.waitUntil(8_000) {
                compose.onAllNodes(hasTestTag("fixture_post_$TARGET")).fetchSemanticsNodes().isNotEmpty() &&
                    observer.current()?.count?.let { it >= 2 } == true
            }
        } catch (error: Throwable) {
            val tree = compose.onRoot().printToString()
            val logs = ShadowLog.getLogsForTag("WeiboFixture").map { it.msg }
            throw AssertionError("NOT_MEASURED: ${observer.current()} keys=${observer.keys()} logs=$logs\n$tree", error)
        }
        val ids = feedIds { TARGET in it && CONTROL in it }
        compose.waitUntil(8_000) { observer.current()?.count?.let { it >= ids.size } == true }
        val index = list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey]("post:$TARGET")
        check(index >= 0) { "Missing visible-list target despite local feed: $ids" }
        println("hide-undo entry=${observer.current()} keys=${observer.keys()} ids=$ids index=$index")
        if (observer.current()?.let { it.targetTop != null && it.controlTop != null } != true) {
            list.performScrollToIndex(index)
        }
        try {
            compose.waitUntil(8_000) {
                observer.current()?.let { it.targetTop != null && it.controlTop != null } == true
            }
        } catch (error: AssertionError) {
            throw AssertionError(
                "NOT_MEASURED: ${observer.current()} keys=${observer.keys()} requests=${requests()}",
                error,
            )
        }
        compose.waitForIdle()
        val viewport = currentViewport()
        checkNotNull(viewport.targetTop)
        checkNotNull(viewport.controlTop)
        assertEquals(ids, feedIds { TARGET in it && CONTROL in it })
        val requests = requests()
        assertTrue("real initial fixture feed request", "timeline_refresh" in requests)
        return OriginalFeed(ids, viewport, requests)
    }

    private fun hideAndRead(original: OriginalFeed): UndoViewport {
        val targetMenu = hasContentDescription("更多") and hasAnyAncestor(hasTestTag("fixture_post_$TARGET"))
        compose.onNode(targetMenu).performClick()
        compose.onNodeWithText("隐藏微博").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("fixture_post_$TARGET")).fetchSemanticsNodes().isEmpty() &&
                observer.current()?.let { it.targetTop == null && it.count < original.viewport.count } == true
        }
        val hidden = currentViewport()
        val ids = feedIds { TARGET !in it }
        assertEquals(original.ids.filterNot { it == TARGET }, ids)
        assertTrue("control remains visible", hidden.controlTop != null)
        assertEquals(original.requests, requests())
        compose.onNodeWithText("已隐藏微博").assertExists()
        compose.onNodeWithText("撤销").assertExists()
        return hidden
    }

    private fun undoAndRead(original: OriginalFeed): UndoResult {
        compose.runOnIdle { observer.layouts.clear() }
        compose.onNodeWithText("撤销").performClick()
        compose.waitUntil(5_000) {
            compose.waitForIdle()
            observer.layouts.any { it.count == original.viewport.count }
        }
        val first = compose.runOnIdle { observer.layouts.first { it.count == original.viewport.count } }
        val ids = feedIds { TARGET in it }
        return UndoResult(ids, first, currentViewport(), requests())
    }

    private fun feedIds(matches: (List<String>) -> Boolean): List<String> =
        runBlocking {
            withTimeout(5_000) {
                source.repository
                    .observeFeed(HOME_FEED)
                    .first { feed -> matches(feed.postIds()) }
                    .postIds()
            }
        }

    private fun RepositoryFeed.postIds(): List<String> =
        entries.filterIsInstance<TimelineEntry.Post>().map { it.status.id }

    private fun currentViewport(): UndoViewport = compose.runOnIdle { requireNotNull(observer.current()) }

    private fun requests(): List<String> =
        ShadowLog.getLogsForTag("WeiboFixture").map { it.msg }.filter {
            it == "timeline_refresh" || it == "timeline_more"
        }

    private fun assertPosition(
        expected: UndoViewport,
        actual: UndoViewport,
        id: String,
    ) {
        val before = requireNotNull(expected.top(id)) { "$id was not visible at baseline" }
        val after = requireNotNull(actual.top(id)) { "$id not visible in restored viewport: $actual" }
        assertTrue(
            "$id top delta=${after - before}, tolerance=${tolerance(expected)}",
            abs(after - before) <= tolerance(expected),
        )
    }
}

private const val TARGET = "1005"
private const val CONTROL = "1004"

private data class OriginalFeed(
    val ids: List<String>,
    val viewport: UndoViewport,
    val requests: List<String>,
)

private data class UndoResult(
    val ids: List<String>,
    val first: UndoViewport,
    val stable: UndoViewport,
    val requests: List<String>,
)

private data class UndoViewport(
    val count: Int,
    val height: Int,
    val targetTop: Int?,
    val controlTop: Int?,
) {
    fun top(id: String): Int? = if (id == TARGET) targetTop else controlTop
}

private fun tolerance(viewport: UndoViewport): Int = maxOf(2, (viewport.height * .01f).roundToInt())

private class UndoViewportObserver : ReadingDiagnostics {
    private var list: LazyListState? = null
    val layouts = mutableListOf<UndoViewport>()

    override fun before(
        list: LazyListState,
        anchor: OrderSwitchAnchor,
    ) = Unit

    override fun restored(
        list: LazyListState,
        index: Int,
        anchor: OrderSwitchAnchor,
        requested: Int,
        consumed: Float,
    ) = Unit

    override suspend fun observe(list: LazyListState) {
        this.list = list
        snapshotFlow { current() }.collect { it?.let(layouts::add) }
    }

    override fun stop() = Unit

    fun keys(): List<Pair<Any, Int>> =
        list
            ?.layoutInfo
            ?.visibleItemsInfo
            ?.map { it.key to it.size }
            .orEmpty()

    fun current(): UndoViewport? {
        val layout = list?.layoutInfo ?: return null

        fun top(id: String): Int? =
            layout.visibleItemsInfo.firstOrNull { it.key == "post:$id" && it.size > 0 }?.let { layout.physicalTop(it) }
        return UndoViewport(layout.totalItemsCount, layout.viewportSize.height, top(TARGET), top(CONTROL))
    }
}
