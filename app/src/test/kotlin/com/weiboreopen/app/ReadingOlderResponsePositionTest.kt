package com.weiboreopen.app

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.ViewModelProvider
import com.weiboreopen.core.FeedPreferences
import com.weiboreopen.core.engine.FeedSortOrder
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
import java.net.HttpURLConnection
import java.net.URI
import kotlin.math.abs
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReadingOlderResponsePositionTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val list get() = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))

    private lateinit var model: WeiboAppViewModel

    @Before
    fun setup() {
        val app = RuntimeEnvironment.getApplication()
        compose.runOnIdle {
            model =
                ViewModelProvider(
                    compose.activity,
                    ViewModelProvider.AndroidViewModelFactory(app),
                )[WeiboAppViewModel::class.java]
            model.initialize(
                true,
                true,
                FixtureReadOptions(readingTimeOrder = true, readFailure = "reading-older-held"),
            )
        }
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            !model.state.value.busy
        }
        check(model.state.value.ready)
        val source = requireNotNull(model.source.value)
        val state = model.state.value
        compose.setContent { MaterialTheme { WeiboApp(model, source, state) } }
        awaitText("时序样本21，09:21，独立短帖。")
        runBlocking {
            source.repository.setFeedPreferences(HOME_FEED, FeedPreferences(FeedSortOrder.OldestFirst))
        }
        compose.waitUntil(8_000) {
            list
                .fetchSemanticsNode()
                .config[SemanticsProperties.VerticalScrollAxisRange]
                .reverseScrolling
        }
        compose.waitForIdle()
    }

    @After
    fun cleanup() {
        compose.runOnIdle { compose.activity.viewModelStore.clear() }
    }

    @Test
    fun olderPageInsertionAfterGestureSettlesPreservesReadingRows() = verifyInsertion(drag = true)

    @Test
    fun olderPageButtonInsertionWithoutGesturePreservesReadingRows() = verifyInsertion(drag = false)

    private fun verifyInsertion(drag: Boolean) {
        list.performScrollToIndex(if (drag) 4 else 0)
        awaitText(if (drag) "时序样本04，09:04，独立短帖。" else "时序样本01，09:01，独立短帖。")
        val before = stableGeometry()
        val requestsBefore = requests()
        println("older page drag=$drag pre-action events=${events()}")
        assertTrue("hold consumed before tested action", "reading_older_hold=started" !in events())
        if (drag) {
            list.performTouchInput { swipeUp(startY = height * .85f, endY = height * .10f, durationMillis = 1000) }
        } else {
            compose.onNodeWithText("加载更早微博").performClick()
        }
        try {
            compose.waitUntil(5_000) {
                list.fetchSemanticsNode()
                "reading_older_hold=started" in events()
            }
        } catch (error: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("Missing older hold; drag=$drag events=${events()}", error)
        }
        val settled =
            try {
                stableGeometry().also {
                    assertEquals(requestsBefore + "timeline_more", requests())
                    println("older page drag=$drag settled=$it events=${events()}")
                    assertTrue("new page committed during hold", !hasOlderPage())
                    assertEquals(before.viewport, it.viewport)
                }
            } finally {
                releaseResponse()
            }
        try {
            compose.waitUntil(8_000) {
                list.fetchSemanticsNode()
                hasOlderPage()
            }
        } catch (error: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("Older page missing after release; drag=$drag events=${events()}", error)
        }
        val committed = stableGeometry()
        assertEquals(requestsBefore + "timeline_more", requests())
        assertTrue("reading_older_hold=released" in events())
        println("older page drag=$drag before=$before settled=$settled committed=$committed")
        assertPosition(before, settled, comparePosition = !drag)
        assertPosition(settled, committed, comparePosition = true)
        list.performScrollToIndex(0)
        awaitText("时序旧页，08:58，更早二。")
        awaitText("时序旧页，08:59，更早一。")
    }

    private data class Geometry(
        val viewport: Rect,
        val bodies: Map<Int, Rect>,
    )

    private fun stableGeometry(): Geometry {
        compose.waitForIdle()
        val first = geometry()
        compose.waitForIdle()
        val second = geometry()
        assertEquals("layout must be stationary before measuring", first, second)
        assertTrue("need at least two fully visible original bodies", second.bodies.size >= 2)
        return second
    }

    private fun geometry(): Geometry {
        val viewport = list.fetchSemanticsNode().boundsInRoot
        val bodies =
            (8701..8708)
                .mapNotNull { id ->
                    val suffix = id.toString().takeLast(2)
                    val label = "时序样本$suffix，09:$suffix，独立短帖。"
                    val nodes = compose.onAllNodes(hasText(label))
                    val bounds = nodes.fetchSemanticsNodes().singleOrNull()?.boundsInRoot
                    bounds
                        ?.takeIf { it.height > 0 && it.top > viewport.top && it.bottom < viewport.bottom }
                        ?.let { id to it }
                }.toMap()
        return Geometry(viewport, bodies)
    }

    private fun assertPosition(
        before: Geometry,
        after: Geometry,
        comparePosition: Boolean,
    ) {
        assertEquals(before.viewport, after.viewport)
        val common = before.bodies.keys.intersect(after.bodies.keys)
        assertTrue("need a common original body", common.isNotEmpty())
        val tolerance = maxOf(2, (before.viewport.height * .01f).roundToInt())
        for (id in common) {
            val old = before.bodies.getValue(id)
            val new = after.bodies.getValue(id)
            assertEquals(old.height, new.height)
            if (comparePosition) {
                assertTrue(
                    "body $id moved ${new.center.y - old.center.y}px (tolerance $tolerance)",
                    abs(new.center.y - old.center.y) <= tolerance,
                )
            }
        }
        if (comparePosition) assertTrue(after.bodies.keys.containsAll(before.bodies.keys))
    }

    private fun awaitText(
        label: String,
        substring: Boolean = false,
    ) {
        compose.waitUntil(8_000) {
            compose.onAllNodes(hasText(label, substring = substring)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun events(): List<String> = ShadowLog.getLogsForTag("WeiboFixture").map { it.msg }

    private fun requests(): List<String> = events().filter { it == "timeline_refresh" || it == "timeline_more" }

    private fun hasOlderPage(): Boolean =
        events().any { line ->
            val rendered = line.substringAfter("isolated_feed_ids=", "").split(',')
            "8699" in rendered && "8698" in rendered
        }

    private fun releaseResponse() {
        val url = URI.create("${model.fixtureOrigin}/fixture/reading/release").toURL()
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 2_000
            connection.readTimeout = 2_000
            assertEquals(200, connection.responseCode)
        } finally {
            connection.disconnect()
        }
    }
}
