package com.weiboreopen.app

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.ViewModelProvider
import com.weiboreopen.core.FeedPreferences
import com.weiboreopen.core.StatusEntity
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReadingTimeDirectionTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var model: WeiboAppViewModel
    private val list get() = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))

    @Before
    fun setup() {
        val app = RuntimeEnvironment.getApplication()
        compose.runOnIdle {
            model =
                ViewModelProvider(
                    compose.activity,
                    ViewModelProvider.AndroidViewModelFactory(app),
                )[WeiboAppViewModel::class.java]
            model.initialize(true, true, FixtureReadOptions(readingTimeOrder = true))
        }
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            !model.state.value.busy
        }
        check(model.state.value.ready)
        val source = requireNotNull(model.source.value)
        val state = model.state.value
        compose.setContent { MaterialTheme { WeiboApp(model, source, state) } }
        awaitPost(8721)
    }

    @After
    fun cleanup() {
        compose.runOnIdle { compose.activity.viewModelStore.clear() }
    }

    @Test
    fun newerPostsAreAboveAnchorAndDownwardFingerReachesNewer() {
        list.performScrollToIndex(8)
        awaitPost(8711)
        assertChronology(8712, 8711, 8710)
        val before = y(8711)
        compose.onNodeWithContentDescription("内容筛选").performClick()
        compose.onNodeWithText("原创").assertExists()
        compose.onNodeWithText("切换为逆序（旧→新）").assertDoesNotExist()
        compose.onNodeWithText("已净化", substring = true).assertDoesNotExist()
        compose.onNodeWithText("✓ 全部").performClick()
        setReverseOrder()
        awaitReverseScroll()
        awaitPost(8711)
        compose.waitForIdle()
        assertChronology(8712, 8711, 8710)
        assertEquals(before, y(8711), 2f)
        val events = requests()
        val initialNewest = visibleIds().max()
        list.performTouchInput { swipeDown(startY = height * .25f, endY = height * .62f, durationMillis = 650) }
        compose.waitUntil(8_000) { visibleIds().max() > initialNewest }
        val newer = visibleIds().max()
        list.performTouchInput { swipeUp(startY = height * .62f, endY = height * .25f, durationMillis = 650) }
        compose.waitUntil(8_000) { visibleIds().max() < newer }
        assertEquals(visibleIds().sortedDescending(), visibleIds())
        assertEquals(events, requests())
    }

    @Test
    fun inlinePreviewKeepsReverseCardTopAndDoesNotPage() {
        enterReverse()
        val body = (1..9).joinToString("\n") { "本地正文第 $it 行" }
        val dao = requireNotNull(model.source.value).database.feed()
        runBlocking { dao.putStatuses(listOf(StatusEntity("8711", body, null))) }
        list.performScrollToIndex(10)
        compose.waitUntil(8_000) { compose.onAllNodes(hasText("展开全文")).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        val before = y(8711)
        val events = requests()
        compose.onNodeWithText("展开全文").performClick()
        compose.onNodeWithText("收起").assertExists()
        assertEquals(before, y(8711), 2f)
        compose.onNodeWithText("收起").performClick()
        compose.onNodeWithText("展开全文").assertExists()
        assertEquals(before, y(8711), 2f)
        assertEquals(events, requests())
    }

    @Test
    fun olderPageRequestedAtBottomInsertsBelowWithoutMovingReadingRow() {
        enterReverse()
        list.performScrollToIndex(0)
        awaitPost(8701)
        val before = y(8701)
        val events = requests()
        compose.onNodeWithText("加载更早微博").performClick()
        awaitFeedIds(8699, 8698)
        awaitPost(8701)
        assertEquals(before, y(8701), 2f)
        assertEquals(events + "timeline_more", requests())
        list.performScrollToIndex(0)
        awaitPost(8698)
        assertChronology(8701, 8699, 8698)
    }

    @Test
    fun latestRefreshRequestedAtTopInsertsAboveWithoutMovingReadingRow() {
        enterReverse()
        list.performScrollToIndex(21)
        awaitPost(8721)
        compose.onNodeWithText("加载最新微博").assertDoesNotExist()
        val before = y(8721)
        val events = requests()
        list.performTouchInput { swipeDown(startY = height * .18f, endY = height * .85f, durationMillis = 900) }
        awaitFeedIds(8723, 8722)
        awaitPost(8721)
        assertEquals(before, y(8721), 2f)
        assertEquals(events + "timeline_refresh", requests())
        list.performScrollToIndex(23)
        awaitPost(8723)
        assertChronology(8723, 8722, 8721)
    }

    @Test
    fun actualEdgeDragsRequestExactlyOnePageAndOneRefresh() {
        enterReverse()
        // Reach the physical bottom without using the older-page button.
        list.performScrollToIndex(4)
        val before = requests()
        list.performTouchInput { swipeUp(startY = height * .85f, endY = height * .10f, durationMillis = 1000) }
        awaitFeedIds(8699, 8698)
        assertEquals(before + "timeline_more", requests())
        // Reach the physical top and pull down to refresh latest posts.
        list.performScrollToIndex(23)
        awaitPost(8721)
        val trace = requests()
        list.performTouchInput { swipeDown(startY = height * .18f, endY = height * .85f, durationMillis = 900) }
        awaitFeedIds(8723, 8722)
        assertEquals(trace + "timeline_refresh", requests())
        list.performScrollToIndex(25)
        awaitPost(8723)
        assertChronology(8723, 8722, 8721)
    }

    private fun enterReverse() {
        list.performScrollToIndex(8)
        setReverseOrder()
        awaitReverseScroll()
        awaitPost(8711)
        compose.waitForIdle()
    }

    private fun setReverseOrder() {
        val source = requireNotNull(model.source.value)
        runBlocking {
            source.repository.setFeedPreferences(HOME_FEED, FeedPreferences(FeedSortOrder.OldestFirst))
        }
    }

    private fun awaitReverseScroll() {
        compose.waitUntil(8_000) {
            list
                .fetchSemanticsNode()
                .config[SemanticsProperties.VerticalScrollAxisRange]
                .reverseScrolling
        }
    }

    private fun awaitFeedIds(vararg ids: Int) {
        try {
            compose.waitUntil(8_000) {
                // Pump the production UI tree as the asynchronous Room/card batch arrives.
                visibleIds()
                ShadowLog.getLogsForTag("WeiboFixture").any { line ->
                    val rendered = line.msg.substringAfter("isolated_feed_ids=", "").split(',')
                    ids.all { it.toString() in rendered }
                }
            }
        } catch (error: androidx.compose.ui.test.ComposeTimeoutException) {
            val events = ShadowLog.getLogsForTag("WeiboFixture").map { it.msg }
            throw AssertionError("Missing ${ids.toList()}; events=$events", error)
        }
        compose.waitForIdle()
    }

    private fun assertChronology(
        newer: Int,
        middle: Int,
        older: Int,
    ) {
        val positions = listOf(y(newer), y(middle), y(older))
        assertTrue("newer must be physically above older: $positions", positions.zipWithNext().all { (a, b) -> a < b })
    }

    private fun visibleIds(): List<Int> =
        (8698..8723)
            .mapNotNull { id ->
                val nodes = compose.onAllNodes(hasTestTag("fixture_post_$id"))
                val node = nodes.fetchSemanticsNodes().singleOrNull()
                val bounds = node?.boundsInRoot
                bounds?.takeIf { it.height > 0 }?.let { id to it.top }
            }.sortedBy { it.second }
            .map { it.first }

    private fun y(id: Int): Float =
        compose
            .onNodeWithTag("fixture_post_$id")
            .fetchSemanticsNode()
            .boundsInRoot.top

    private fun awaitPost(id: Int) {
        compose.waitUntil(8_000) {
            val nodes = compose.onAllNodes(hasTestTag("fixture_post_$id"))
            val bounds = nodes.fetchSemanticsNodes().singleOrNull()?.boundsInRoot
            bounds != null && bounds.height > 0
        }
    }

    private fun requests(): List<String> =
        ShadowLog
            .getLogsForTag("WeiboFixture")
            .map { it.msg }
            .filter { it == "timeline_refresh" || it == "timeline_more" }
}
