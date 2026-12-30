package com.weiboreopen.app

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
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
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GroupSwitchRefreshTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var model: WeiboAppViewModel
    private lateinit var source: AppSource

    @Before
    fun setup() {
        compose.runOnIdle {
            model =
                ViewModelProvider(
                    compose.activity,
                    ViewModelProvider.AndroidViewModelFactory(RuntimeEnvironment.getApplication()),
                )[WeiboAppViewModel::class.java]
            model.initialize(
                true,
                true,
                FixtureReadOptions(
                    storageId = UUID.randomUUID().toString().replace("-", ""),
                    readFailure = "group-switch-refresh",
                ),
            )
        }
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            !model.state.value.busy
        }
        check(model.state.value.ready)
        source = requireNotNull(model.source.value)
        val state = model.state.value
        compose.setContent { MaterialTheme { WeiboApp(model, source, state) } }
        compose.awaitText("全部关注 ▾", timeoutMillis = 8_000, settle = true)
        compose.awaitText("两段 AVC 测试画面。", substring = true, timeoutMillis = 8_000, settle = true)
    }

    @After
    fun cleanup() {
        compose.runOnIdle { compose.activity.viewModelStore.clear() }
    }

    @Test
    fun refreshAndPosition() {
        choose("全部关注", "数码研发")
        compose.awaitText(body("501", 9310), timeoutMillis = 8_000, settle = true)
        pageToEnd("501")
        val cached = feed("501")
        assertEquals(13, cached.ids().size)
        assertEquals(null, cached.nextCursor)
        val baselineY = scrollTo("501", 9306)
        choose("数码研发", "特别关注")
        compose.awaitText(body("509", 9410), timeoutMillis = 8_000, settle = true)
        choose("特别关注", "数码研发")
        compose.awaitText(body("501", 9306), timeoutMillis = 8_000, settle = true)
        assertPosition(baselineY, position("501", 9306))
        assertEquals(listOf("501:first:ok", "501:9301:ok", "509:first:ok"), requests())
        openPreference().assertIsOff().performClick().assertIsOn()
        returnToHome()
        compose.awaitText(body("501", 9306), timeoutMillis = 8_000, settle = true)
        assertEquals(3, requests().size)
        choose("数码研发", "特别关注")
        awaitFeed("509", 9411)
        choose("特别关注", "数码研发")
        awaitFeed("501", 9311)
        compose.awaitText(body("501", 9306), timeoutMillis = 8_000, settle = true)
        assertPosition(baselineY, position("501", 9306))
        assertTrue(feed("501").ids().containsAll(cached.ids()))
        assertEquals(null, feed("501").nextCursor)
        choose("数码研发", "数码研发")
        compose.waitForIdle()
        assertEquals(5, requests().size)
        choose("数码研发", "合成只读组")
        awaitFeed("503", 9510)
        assertEquals(1, requests().count { it == "503:first:ok" })
        compose.onNodeWithText("消息").performClick()
        compose.onNodeWithText("微博").performClick()
        compose.awaitText(body("503", 9510), timeoutMillis = 8_000, settle = true)
        assertEquals(6, requests().size)
    }

    @Test
    fun switchRaceAndRetry() {
        openPreference().assertIsOff().performClick().assertIsOn()
        returnToHome()
        choose("全部关注", "数码研发")
        compose.awaitText(body("501", 9310), timeoutMillis = 8_000, settle = true)
        choose("数码研发", "特别关注")
        compose.awaitText(body("509", 9410), timeoutMillis = 8_000, settle = true)
        control("arm?group=501&mode=hold")
        choose("特别关注", "数码研发")
        compose.waitUntil(5_000) { "501:first:hold" in requests() }
        choose("数码研发", "特别关注")
        control("release")
        awaitFeed("509", 9411)
        assertEquals(2, requests().count { it == "509:first:ok" })
        assertTrue(feed("509").ids().none { it.startsWith("93") })
        val b = feed("509").ids()
        control("arm?group=501&mode=reject")
        choose("特别关注", "数码研发")
        compose.waitUntil(5_000) { "501:first:reject" in requests() }
        compose.awaitText("暂时无法更新，请重试", timeoutMillis = 8_000, settle = true)
        compose.onNodeWithText("数码研发 ▾").assertExists()
        compose.onNodeWithText("全部关注 ▾").assertDoesNotExist()
        assertTrue(feed("501").ids().contains("9310"))
        assertEquals(b, feed("509").ids())
        compose.waitForIdle()
        assertEquals(1, requests().count { it == "501:first:reject" })
        compose.onNodeWithText("重试").performClick()
        compose.waitUntil(5_000) { requests().count { it == "501:first:ok" } == 2 }
        awaitFeed("501", 9312)
        assertEquals(b, feed("509").ids())
    }

    private fun openPreference() =
        run {
            compose.onNodeWithContentDescription("打开侧栏").performClick()
            compose.onNodeWithText("设置").performClick()
            compose.onNode(hasScrollAction()).performScrollToNode(hasText("阅读与浏览"))
            compose.onNodeWithText("阅读与浏览").performClick()
            compose.onNode(hasScrollAction()).performScrollToNode(hasText("切换分组时自动刷新"))
            compose.onNodeWithContentDescription("切换分组时自动刷新")
        }

    @Test
    fun togglingSortOrderInSettingsSyncsAcrossGroups() {
        choose("全部关注", "数码研发")
        compose.awaitText(body("501", 9310), timeoutMillis = 8_000, settle = true)
        compose.onNodeWithContentDescription("打开侧栏").performClick()
        compose.onNodeWithText("设置").performClick()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("阅读与浏览"))
        compose.onNodeWithText("阅读与浏览").performClick()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("默认阅读顺序"))
        compose.onNodeWithText("默认阅读顺序").performClick()
        compose.onNodeWithText("逆序 · 从旧到新", substring = true).performClick()
        returnToHome()
        compose.waitUntil(5_000) {
            feed("501").preferences.sortOrder == com.weiboreopen.core.engine.FeedSortOrder.OldestFirst
        }
        choose("数码研发", "特别关注")
        awaitFeed("509", 9410)
        compose.awaitText(body("509", 9401), timeoutMillis = 8_000, settle = true)
        assertEquals(
            com.weiboreopen.core.engine.FeedSortOrder.OldestFirst,
            feed("509").preferences.sortOrder,
        )
    }

    private fun returnToHome() {
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithContentDescription("返回").performClick()
    }

    private fun choose(
        from: String,
        to: String,
    ) {
        val title = compose.onNodeWithText("$from ▾")
        title
            .assert(
                SemanticsMatcher("Click action switches feed scope") {
                    it.config.getOrNull(SemanticsActions.OnClick)?.label == "切换信息流"
                },
            ).performClick()
        compose.onNodeWithText("切换信息流").assertExists()
        compose.onNodeWithContentDescription("管理分组").assertExists()
        compose
            .onNode(
                hasScrollAction() and
                    hasAnyAncestor(hasContentDescription("信息流选择面板")),
            ).performScrollToNode(hasText(to))
        compose.onNodeWithText(to, substring = false).performClick()
        compose.awaitText("$to ▾", timeoutMillis = 8_000, settle = true)
    }

    private fun pageToEnd(group: String) {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("加载更早微博"))
        compose.onNodeWithText("加载更早微博").performClick()
        awaitFeed(group, 9300)
    }

    private fun scrollTo(
        group: String,
        id: Int,
    ): Float {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(body(group, id)))
        return position(group, id)
    }

    private fun position(
        group: String,
        id: Int,
    ): Float =
        compose
            .onNodeWithText(body(group, id))
            .fetchSemanticsNode()
            .boundsInRoot.top

    private fun assertPosition(
        expected: Float,
        actual: Float,
    ) {
        assertTrue("group read position $expected -> $actual", abs(actual - expected) <= 2)
    }

    private fun feed(group: String): RepositoryFeed =
        runBlocking {
            withTimeout(5_000) { source.repository.observeFeed("group:$group").first() }
        }

    private fun awaitFeed(
        group: String,
        id: Int,
    ) {
        try {
            compose.waitUntil(8_000) {
                compose.waitForIdle()
                id.toString() in feed(group).ids()
            }
        } catch (error: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("Missing $group/$id, ids=${feed(group).ids()}, requests=${requests()}", error)
        }
        compose.waitForIdle()
    }

    private fun RepositoryFeed.ids() = entries.filterIsInstance<TimelineEntry.Post>().map { it.status.id }

    private fun body(
        group: String,
        id: Int,
    ) = "切组试次 $group 第 $id 条"

    private fun requests(): List<String> =
        ShadowLog.getLogsForTag("WeiboFixture").mapNotNull { line ->
            val match = Regex("group_refresh group=(\\d+) cursor=(\\w+) result=(\\w+)").matchEntire(line.msg)
            match?.groupValues?.drop(1)?.joinToString(":")
        }

    private fun control(action: String) {
        val connection =
            URI
                .create("${model.fixtureOrigin}/fixture/group-refresh/$action")
                .toURL()
                .openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            assertEquals(200, connection.responseCode)
        } finally {
            connection.disconnect()
        }
    }
}
