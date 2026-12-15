package com.weiboreopen.app

import android.graphics.Bitmap
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.ViewModelProvider
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.Uri
import coil3.annotation.DelicateCoilApi
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.Options
import com.weiboreopen.core.FeedPreferences
import com.weiboreopen.core.engine.FeedSortOrder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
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
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(DelicateCoilApi::class)
class ReadingLateNeighborPositionTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var fetcher: HeldNeighborFetcher
    private val observer = LateNeighborObserver()
    private lateinit var loader: ImageLoader
    private lateinit var model: WeiboAppViewModel
    private val list get() = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))

    @Before
    fun setup() {
        val application = RuntimeEnvironment.getApplication()
        compose.runOnIdle {
            model =
                ViewModelProvider(
                    compose.activity,
                    ViewModelProvider.AndroidViewModelFactory(application),
                )[WeiboAppViewModel::class.java]
            model.initialize(true, true, FixtureReadOptions(readingBc = true))
        }
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            !model.state.value.busy
        }
        check(model.state.value.ready)
        fetcher = HeldNeighborFetcher(requireNotNull(model.fixtureOrigin))
        loader =
            ImageLoader
                .Builder(application)
                .memoryCache(null)
                .diskCache(null)
                .components { add(fetcher) }
                .build()
        SingletonImageLoader.setUnsafe(loader)
        val source = requireNotNull(model.source.value)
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
        if (::fetcher.isInitialized) fetcher.release.complete(Unit)
        compose.runOnIdle { compose.activity.viewModelStore.clear() }
        if (::loader.isInitialized) loader.shutdown()
        SingletonImageLoader.reset()
    }

    @Test
    fun unknownNeighborDecodesOnlyAfterOrderAnchorRestored() {
        val (before, restored) = prepareHeldRestore()
        val events = requests()
        val decoded = releaseAndSample(restored)
        println("late-neighbor before=$before restored=$restored decoded=$decoded events=${observer.events}")
        assertEquals(events, requests())
        checkNotNull(decoded.layout.target) { "target disappeared after actual media layout change" }
        toggle(restored.layout.reverse)
        awaitPremise("second order restore completed and consumed") { observer.consumed == 2 }
        val returned = sample()
        println("late-neighbor returned=$returned events=${observer.events}")
        assertEquals(events, requests())
        assertPosition(before, restored, "restore")
        assertPosition(before, decoded, "after first decode")
        assertPosition(decoded, returned, "switch back")
        assertPosition(before, returned, "round trip")
    }

    @Test
    fun lateNeighborThatLeavesViewportDoesNotDisplaceCompleteAnchor() {
        val (before, restored) = prepareHeldRestore(edge = true)
        val events = requests()
        val neighbor = requireNotNull(restored.layout.neighbor)
        val target = requireNotNull(restored.layout.target)
        premise(neighbor.top == target.top + target.height, "neighbor starts immediately after target")
        fetcher.release.complete(Unit)
        awaitPremise("preview completed and neighbor resized or left visible layout") {
            compose.runOnIdle {
                fetcher.completed.get() > 0 &&
                    observer.geometry()?.let {
                        it.neighbor?.height != neighbor.height && it.target?.height == target.height
                    } == true
            }
        }
        val decoded = sample()
        println("late-neighbor edge before=$before restored=$restored decoded=$decoded events=${observer.events}")
        assertEquals(events, requests())
        assertPosition(before, restored, "edge restore")
        assertPosition(before, decoded, "edge after first decode")
        toggle(restored.layout.reverse)
        awaitPremise("edge order restored twice") { observer.consumed == 2 }
        assertPosition(before, sample(), "edge round trip")
        assertEquals(events, requests())
    }

    @Test
    fun returningFromDraftsRestoresDeparturePositionAfterHeldPreviewRelease() {
        val (_, departure) = prepareHeldRestore(edge = true)
        val events = requests()
        compose.onNodeWithContentDescription("打开侧栏").performClick()
        compose.onNodeWithText("草稿箱").performClick()
        compose.onNodeWithText("还没有草稿").assertExists()
        compose.onNodeWithText("全部关注 ▾").assertDoesNotExist()
        fetcher.release.complete(Unit)
        compose.waitForIdle()
        compose.onNodeWithText("还没有草稿").assertExists()
        compose.onNodeWithText("全部关注 ▾").assertDoesNotExist()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        awaitPremise("feed reappeared with released preview fetched") {
            hasCard(TARGET_TAG) && fetcher.completed.get() > 0
        }
        val neighbor = requireNotNull(departure.layout.neighbor)
        awaitPremise("return layout with decoded preview") {
            compose.runOnIdle {
                observer.geometry()?.let { it.neighbor?.height != neighbor.height && it.target != null } == true
            }
        }
        val returned = sample()
        println("late-neighbor draft departure=$departure returned=$returned events=${observer.events}")
        assertEquals(events, requests())
        assertPosition(departure, returned, "return from drafts")
    }

    @Test
    fun activeReaderScrollReleasesRestoredAnchorBeforeNeighborDecodes() {
        val (before, restored) = prepareHeldRestore()
        list.performTouchInput { swipeUp(startY = height * .6f, endY = height * .5f, durationMillis = 800) }
        val moved = sample()
        assertFormerAnchorReleased(before, moved, "manual scroll")
        premise(moved.layout.neighbor != null && fetcher.completed.get() == 0, "neighbor remains visible and held")
        val decoded = releaseAndSample(restored)
        println("late-neighbor manual moved=$moved decoded=$decoded")
        assertFormerAnchorReleased(before, decoded, "neighbor decoded after reader scroll")
    }

    @Test
    fun decodingBehindDrawerPreservesLastVisiblePosition() {
        val (_, restored) = prepareHeldRestore()
        val events = requests()
        val savedBefore = awaitSavedPosition()
        compose.onNodeWithContentDescription("打开侧栏").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("个人资料").assertExists()
        releaseNeighbor(restored)
        val covered = compose.runOnIdle { requireNotNull(observer.geometry()) }
        // Advance the Android handler past the existing anchor-save debounce, not the image request.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        compose.waitForIdle()
        val savedCovered = readSavedPosition()
        val revealed = firstFullyExposedSample()
        val returned = sample()
        println("drawer-contract before=$restored covered=$covered revealed=$revealed returned=$returned")
        println("drawer-contract persisted before=$savedBefore covered=$savedCovered events=${observer.events}")
        assertEquals(events, requests())
        assertPosition(restored, revealed, "first fully exposed layout")
        assertPosition(restored, returned, "stable return from drawer")
    }

    private fun firstFullyExposedSample(): ReadingSample {
        compose.mainClock.autoAdvance = false
        try {
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            repeat(120) {
                compose.mainClock.advanceTimeByFrame()
                if (compose.onAllNodes(hasText("个人资料")).fetchSemanticsNodes().isEmpty()) {
                    return sample()
                }
            }
            error("NOT_MEASURED: drawer never fully left the composed UI")
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    private fun readSavedPosition(): Pair<String, Int>? =
        runBlocking {
            requireNotNull(model.source.value).database.feed().readAnchor(HOME_FEED)?.let {
                it.anchorStatusId to it.anchorOffsetPx
            }
        }

    private fun awaitSavedPosition(): Pair<String, Int> {
        val expected =
            compose.runOnIdle {
                requireNotNull(observer.list)
                    .layoutInfo
                    .visibleItemsInfo
                    .filter { it.key.toString().startsWith("post:") }
                    .minBy { it.index }
                    .let { it.key.toString().removePrefix("post:") to -it.offset }
            }
        awaitPremise("last visible position stored in Room") {
            shadowOf(Looper.getMainLooper()).idle()
            readSavedPosition() == expected
        }
        return expected
    }

    @Test
    fun closingDrawerBeforeReleaseKeepsClosingPositionWithoutUserScroll() {
        val (_, restored) = prepareHeldRestore(edge = true)
        val events = requests()
        val closed = openAndCloseDrawerWhileHeld(restored)
        assertPosition(restored, closed, "first fully exposed layout before release")
        val neighbor = requireNotNull(closed.layout.neighbor)
        val target = requireNotNull(closed.layout.target)
        fetcher.release.complete(Unit)
        awaitPremise("released preview resized or exited after drawer closed") {
            compose.runOnIdle {
                fetcher.completed.get() > 0 &&
                    observer.geometry()?.let {
                        it.neighbor?.height != neighbor.height && it.target?.height == target.height
                    } == true
            }
        }
        val decoded = sample()
        println("late-neighbor closed=$closed decoded=$decoded")
        assertEquals(events, requests())
        assertPosition(restored, decoded, "release after drawer close")
    }

    @Test
    fun drawerRoundTripDoesNotRearmAnchorCancelledByReaderScroll() {
        val (before, restored) = prepareHeldRestore()
        list.performTouchInput { swipeUp(startY = height * .6f, endY = height * .5f, durationMillis = 800) }
        val moved = sample()
        assertFormerAnchorReleased(before, moved, "manual scroll before drawer")
        val closed = openAndCloseDrawerWhileHeld(moved)
        val decoded = releaseAndSample(restored)
        println("late-neighbor manual drawer closed=$closed decoded=$decoded")
        assertFormerAnchorReleased(before, decoded, "release after manual scroll and drawer")
        assertFormerAnchorReleased(closed, decoded, "drawer must not rearm cancelled retention")
    }

    private fun openAndCloseDrawerWhileHeld(expected: ReadingSample): ReadingSample {
        compose.onNodeWithContentDescription("打开侧栏").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("个人资料").assertExists()
        val closed = firstFullyExposedSample()
        compose.onNodeWithText("个人资料").assertDoesNotExist()
        assertEquals("closing must not move list", expected.layout, closed.layout)
        premise(closed.layout.neighbor != null && fetcher.completed.get() == 0, "preview still held after closing")
        return closed
    }

    private fun assertFormerAnchorReleased(
        before: ReadingSample,
        after: ReadingSample,
        stage: String,
    ) {
        val initial = requireNotNull(before.layout.target).top
        val current = requireNotNull(after.layout.target).top
        assertTrue(
            "$stage must not restore old top $initial, actual=$current",
            abs(current - initial) > tolerance(before.layout),
        )
    }

    private fun prepareHeldRestore(edge: Boolean = false): Pair<ReadingSample, ReadingSample> {
        awaitPremise("synthetic timeline rendered") { observer.list != null && hasCard("fixture_post_8110") }
        val index = list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey](TARGET_KEY)
        list.performScrollToIndex(index)
        awaitPremise("target and held neighbor visible, fetch started") {
            hasCard(TARGET_TAG) && hasCard(NEIGHBOR_TAG) && fetcher.started.get() > 0
        }
        if (edge) approachLowerBoundary()
        val before = sample()
        checkEntry(before)
        val events = requests()
        toggle(before.layout.reverse)
        awaitPremise("real first restore completed and order consumed") { observer.consumed == 1 }
        val restored = sample()
        checkHeldRestore(before, restored)
        assertEquals(events, requests())
        return before to restored
    }

    private fun approachLowerBoundary() {
        val initial = sample().layout
        val target = requireNotNull(initial.target)
        // Leave less free space than the released landscape preview's measured height reduction.
        val desiredTop = initial.viewport - target.height - initial.viewport / 6
        list.performSemanticsAction(SemanticsActions.ScrollBy) { scroll ->
            scroll(0f, (target.top - desiredTop).toFloat())
        }
        compose.waitForIdle()
        val moved = sample().layout
        premise(moved.target?.top == desiredTop, "target moved to edge geometry: $moved")
    }

    private fun releaseAndSample(restored: ReadingSample): ReadingSample {
        releaseNeighbor(restored)
        return sample()
    }

    private fun releaseNeighbor(restored: ReadingSample) {
        fetcher.release.complete(Unit)
        val originalHeight = requireNotNull(restored.layout.neighbor).height
        awaitPremise("real neighbor fetch completed and changed item height") {
            compose.runOnIdle {
                fetcher.completed.get() > 0 &&
                    observer.geometry()?.neighbor?.height?.let {
                        abs(it - originalHeight) > tolerance(restored.layout)
                    } == true
            }
        }
        compose.waitForIdle()
    }

    private fun checkEntry(before: ReadingSample) {
        premise(!before.layout.reverse, "initial forward direction")
        premise(before.layout.backward && before.layout.forward, "both physical directions scrollable")
        premise(before.layout.focus == TARGET_KEY, "center-selected anchor is the long target")
        premise(before.layout.target != null && before.layout.neighbor != null, "both full item heights measured")
        premise(
            before.body != null && before.media.keys == (1..9).toSet(),
            "complete target body and all nine images visible",
        )
        premise(fetcher.completed.get() == 0 && !fetcher.release.isCompleted, "neighbor unknown and held")
    }

    private fun checkHeldRestore(
        before: ReadingSample,
        restored: ReadingSample,
    ) {
        val operation = observer.restores.single()
        println("late-neighbor held before=$before restored=$restored operation=$operation")
        premise(operation.anchor.statusId == TARGET_ID, "actual restored anchor must be target")
        premise(restored.layout.reverse != before.layout.reverse, "actual order changed")
        val target = requireNotNull(restored.layout.target) { "NOT_MEASURED: restored card missing" }
        premise(
            target.top >= 0 && target.top + target.height <= restored.layout.viewport,
            "restored complete card lies within the physical viewport: $target",
        )
        premise(
            restored.body != null && restored.media.keys == (1..9).toSet(),
            "restored baseline includes the complete body and all nine images",
        )
        premise(
            restored.layout.neighbor != null && before.layout.neighbor?.height == restored.layout.neighbor.height,
            "neighbor still occupies its original unknown-size layout",
        )
        premise(fetcher.completed.get() == 0 && !fetcher.release.isCompleted, "decoder still held at restore")
    }

    private fun toggle(reverse: Boolean) {
        val source = requireNotNull(model.source.value)
        val next = if (reverse) FeedSortOrder.NewestFirst else FeedSortOrder.OldestFirst
        runBlocking { source.repository.setFeedPreferences(HOME_FEED, FeedPreferences(next)) }
    }

    private fun hasCard(tag: String): Boolean =
        compose
            .onAllNodes(hasTestTag(tag))
            .fetchSemanticsNodes()
            .singleOrNull()
            ?.boundsInRoot
            ?.height
            ?.let { it > 0 } == true

    private fun sample(): ReadingSample {
        compose.waitForIdle()
        val geometry = compose.runOnIdle { requireNotNull(observer.geometry()) }
        val viewport = list.fetchSemanticsNode().boundsInRoot
        val body =
            compose
                .onAllNodes(hasText("读序锚点丙。", substring = true))
                .fetchSemanticsNodes()
                .singleOrNull()
                ?.boundsInRoot
        val media =
            (1..9)
                .mapNotNull { index ->
                    val selector = hasContentDescription("查看图片 $index") and hasAnyAncestor(hasTestTag(TARGET_TAG))
                    val bounds =
                        compose
                            .onAllNodes(selector, useUnmergedTree = true)
                            .fetchSemanticsNodes()
                            .singleOrNull()
                            ?.boundsInRoot
                    bounds?.takeIf { complete(it, viewport) }?.let { index to it }
                }.toMap()
        return ReadingSample(geometry, viewport, body?.takeIf { complete(it, viewport) }, media)
    }

    private fun complete(
        bounds: Rect,
        viewport: Rect,
    ): Boolean = bounds.height > 0 && bounds.top > viewport.top && bounds.bottom < viewport.bottom

    private fun assertPosition(
        before: ReadingSample,
        after: ReadingSample,
        stage: String,
    ) {
        val limit = tolerance(before.layout)
        assertEquals("$stage viewport", before.viewport, after.viewport)
        val oldCard = requireNotNull(before.layout.target)
        val newCard = requireNotNull(after.layout.target)
        assertEquals("$stage full card height", oldCard.height, newCard.height)
        assertTrue(
            "$stage full card top delta=${newCard.top - oldCard.top}, tolerance=$limit",
            abs(newCard.top - oldCard.top) <= limit,
        )
        val oldBody = requireNotNull(before.body)
        val newBody = requireNotNull(after.body) { "$stage target body no longer fully visible" }
        assertEquals("$stage body height", oldBody.height, newBody.height)
        assertTrue(
            "$stage body delta=${newBody.center.y - oldBody.center.y}, tolerance=$limit",
            abs(newBody.center.y - oldBody.center.y) <= limit,
        )
        for ((index, old) in before.media) {
            val new = requireNotNull(after.media[index]) { "$stage previously complete media $index no longer visible" }
            assertEquals("$stage media $index height", old.height, new.height)
            assertTrue("$stage media $index moved", abs(new.top - old.top) <= limit)
        }
    }

    private fun awaitPremise(
        label: String,
        condition: () -> Boolean,
    ) {
        try {
            compose.waitUntil(8_000) { condition() }
        } catch (error: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError(
                "NOT_MEASURED: $label; events=${observer.events}; " +
                    "started=${fetcher.started}; completed=${fetcher.completed}",
                error,
            )
        }
    }

    private fun premise(
        value: Boolean,
        label: String,
    ) {
        assertTrue("NOT_MEASURED: $label", value)
    }

    private fun requests(): List<String> =
        ShadowLog
            .getLogsForTag("WeiboFixture")
            .map { it.msg }
            .filter { it == "timeline_refresh" || it == "timeline_more" }
}

private const val TARGET_ID = "8104"
private const val TARGET_KEY = "post:8104"
private const val TARGET_TAG = "fixture_post_8104"
private const val NEIGHBOR_KEY = "post:8103"
private const val NEIGHBOR_TAG = "fixture_post_8103"
private const val HELD_ASSET = "/media/cover.jpg?reading=8103"

private data class ItemGeometry(
    val top: Int,
    val height: Int,
)

private data class LayoutGeometry(
    val reverse: Boolean,
    val backward: Boolean,
    val forward: Boolean,
    val viewport: Int,
    val focus: String?,
    val target: ItemGeometry?,
    val neighbor: ItemGeometry?,
)

private data class ReadingSample(
    val layout: LayoutGeometry,
    val viewport: Rect,
    val body: Rect?,
    val media: Map<Int, Rect>,
)

private fun tolerance(layout: LayoutGeometry): Int = maxOf(2, (layout.viewport * .01f).roundToInt())

private data class RestoreObservation(
    val anchor: OrderSwitchAnchor,
    val requested: Int,
    val consumed: Float,
    val layout: LayoutGeometry,
)

private class LateNeighborObserver : ReadingDiagnostics {
    var list: LazyListState? = null
        private set
    val restores = mutableListOf<RestoreObservation>()
    val events = mutableListOf<String>()
    var consumed = 0
        private set

    override fun before(
        list: LazyListState,
        anchor: OrderSwitchAnchor,
    ) {
        events.add("before $anchor ${geometry()}")
    }

    override fun restored(
        list: LazyListState,
        index: Int,
        anchor: OrderSwitchAnchor,
        requested: Int,
        consumed: Float,
    ) {
        restores.add(RestoreObservation(anchor, requested, consumed, requireNotNull(geometry())))
    }

    override fun positionOperation(
        list: LazyListState,
        operation: ReadingPositionOperation,
    ) {
        events.add("$operation ${geometry()}")
        if (operation == ReadingPositionOperation.OrderConsumed) consumed++
    }

    override suspend fun observe(list: LazyListState) {
        this.list = list
    }

    override fun stop() = Unit

    fun geometry(): LayoutGeometry? {
        val state = list ?: return null
        val layout = state.layoutInfo

        fun item(key: String): ItemGeometry? =
            layout.visibleItemsInfo.firstOrNull { it.key == key }?.let { ItemGeometry(layout.physicalTop(it), it.size) }
        return LayoutGeometry(
            layout.reverseLayout,
            state.canScrollBackward,
            state.canScrollForward,
            layout.viewportSize.height,
            state.focusedOrderAnchor()?.statusId?.let { "post:$it" },
            item(TARGET_KEY),
            item(NEIGHBOR_KEY),
        )
    }
}

private class HeldNeighborFetcher(
    private val origin: String,
) : Fetcher.Factory<Uri> {
    val started = AtomicInteger()
    val completed = AtomicInteger()
    val release = CompletableDeferred<Unit>()

    override fun create(
        data: Uri,
        options: Options,
        imageLoader: ImageLoader,
    ): Fetcher? {
        val url = data.toString()
        if (!url.startsWith("$origin/media/")) return null
        return Fetcher {
            if (url == "$origin$HELD_ASSET") {
                started.incrementAndGet()
                release.await()
                completed.incrementAndGet()
            }
            val portrait = "/portrait.jpg" in url
            ImageFetchResult(
                Bitmap
                    .createBitmap(
                        if (portrait) 180 else 320,
                        if (portrait) 320 else 180,
                        Bitmap.Config.ARGB_8888,
                    ).asImage(),
                false,
                DataSource.MEMORY,
            )
        }
    }
}
