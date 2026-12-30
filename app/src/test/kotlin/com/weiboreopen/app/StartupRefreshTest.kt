package com.weiboreopen.app

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.weiboreopen.core.ReaderPreferencesStore
import com.weiboreopen.core.RepositoryFeed
import com.weiboreopen.core.engine.TimelineEntry
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StartupRefreshTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()
    private val id = UUID.randomUUID().toString().replace("-", "")
    private val storageScope
        get() = requireNotNull(FixtureReadOptions(storageId = id, startupTrial = true).storageScope(true))
    private val active = mutableStateOf<WeiboAppViewModel?>(null)
    private val model get() = requireNotNull(active.value)
    private val source get() = requireNotNull(model.source.value)
    private val list get() = compose.onNode(hasScrollAction())

    @Before
    fun setup() {
        compose.setContent {
            MaterialTheme {
                active.value?.let { current ->
                    key(current) {
                        val source = current.source.collectAsState().value
                        val state = current.state.collectAsState().value
                        WeiboApp(current, requireNotNull(source), state)
                    }
                }
            }
        }
    }

    @After
    fun clean() {
        stop()
        val app = RuntimeEnvironment.getApplication()
        app.deleteDatabase("weibo-$storageScope-v1.db")
        listOf(
            "reader_preferences",
            "appearance",
            "group_layout",
            "group_creation_receipts",
            "local_message_read",
            "local_status_message_filter",
        ).forEach { app.deleteSharedPreferences("$it-$storageScope") }
    }

    @Test
    fun refresh() {
        val ordinary = ReaderPreferencesStore(RuntimeEnvironment.getApplication()).awaitHydration()
        ordinary.update {
            it.copy(feedReading = it.feedReading.copy(refreshOnGroupSwitch = true, refreshOnStartup = true))
        }
        start("seed")
        compose.awaitText(body(9610), timeoutMillis = 8_000, settle = true)
        assertEquals(storageScope, source.accountScope)
        assertFalse(model.readerPreferences.value.feedReading.refreshOnStartup)
        list.performScrollToNode(hasText("加载更早微博"))
        compose.onNodeWithText("加载更早微博").performClick()
        awaitFeed(9600)
        list.performScrollToIndex(4)
        compose.awaitText(body(9606), timeoutMillis = 8_000, settle = true)
        awaitAnchor(9606)
        val before = position(9606)
        val cached = feed().ids()
        assertNull(feed().nextCursor)
        stop()
        val count = events().size
        start("new")
        compose.awaitText(body(9606), timeoutMillis = 8_000, settle = true)
        assertEquals(count, events().size)
        assertEquals(before, position(9606), 2f)
        openPreference().assertIsOff().performClick().assertIsOn()
        returnHome()
        compose.awaitText(body(9606), timeoutMillis = 8_000, settle = true)
        assertEquals(count, events().size)
        val ordinaryAfter =
            ReaderPreferencesStore(
                RuntimeEnvironment.getApplication(),
            ).awaitHydration().preferences.value
        assertTrue(ordinaryAfter.feedReading.refreshOnGroupSwitch)
        assertTrue(ordinaryAfter.feedReading.refreshOnStartup)
        assertFalse(model.readerPreferences.value.feedReading.refreshOnGroupSwitch)
        stop()
        start("new")
        awaitFeed(9611)
        compose.awaitText(body(9606), timeoutMillis = 8_000, settle = true)
        assertEquals(before, position(9606), 2f)
        assertTrue(feed().ids().containsAll(cached))
        assertNull(feed().nextCursor)
        assertEquals(listOf("startup_refresh cursor=first result=ok newest=9611"), events().drop(count))
        compose.onNodeWithText("消息").performClick()
        compose.onNodeWithText("微博").performClick()
        compose.awaitText(body(9606), timeoutMillis = 8_000, settle = true)
        assertEquals(count + 1, events().size)
    }

    @Test
    fun retry() {
        start("seed")
        compose.awaitText(body(9610), timeoutMillis = 8_000, settle = true)
        compose.runOnIdle {
            model.updateReaderPreferences { it.copy(feedReading = it.feedReading.copy(refreshOnStartup = true)) }
        }
        list.performScrollToIndex(4)
        compose.awaitText(body(9606), timeoutMillis = 8_000, settle = true)
        awaitAnchor(9606)
        val before = position(9606)
        val cached = feed()
        stop()
        val count = events().size
        start("reject")
        compose.awaitText("暂时无法更新，请重试", timeoutMillis = 8_000, settle = true)
        assertEquals(listOf("startup_refresh cursor=first result=reject"), events().drop(count))
        assertEquals(cached.ids(), feed().ids())
        assertEquals(cached.nextCursor, feed().nextCursor)
        assertEquals(before, position(9606), 2f)
        compose.onNodeWithText("重试").performClick()
        awaitFeed(9611)
        assertEquals(count + 2, events().size)
        assertEquals(before, position(9606), 2f)
    }

    @Test
    fun coldEmpty() {
        val app = RuntimeEnvironment.getApplication()
        ReaderPreferencesStore(app, "reader_preferences-$storageScope").awaitHydration().update {
            it.copy(feedReading = it.feedReading.copy(refreshOnStartup = true))
        }
        start("new")
        awaitFeed(9611)
        compose.awaitText(body(9611), timeoutMillis = 8_000, settle = true)
        assertEquals(listOf("startup_refresh cursor=first result=ok newest=9611"), events())
    }

    private fun start(stage: String) {
        val app = RuntimeEnvironment.getApplication()
        lateinit var current: WeiboAppViewModel
        compose.runOnIdle {
            current =
                ViewModelProvider(
                    compose.activity,
                    ViewModelProvider.AndroidViewModelFactory(app),
                )[WeiboAppViewModel::class.java]
            assertTrue(current.getApplication<Application>() === app)
            current.initialize(
                true,
                true,
                requireNotNull(startupTrialOptions(listOf(id, "start-refresh-$stage"))),
                startupEntry = StartupEntry().claim(normalLauncher = true),
            )
        }
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            !current.state.value.busy
        }
        check(current.state.value.ready)
        compose.runOnIdle { active.value = current }
        compose.waitForIdle()
    }

    private fun stop() {
        val old = active.value ?: return
        val database = old.source.value?.database
        val job = old.viewModelScope.coroutineContext[Job]
        compose.runOnIdle { active.value = null }
        compose.waitForIdle()
        compose.runOnIdle { old.viewModelScope.cancel() }
        compose.waitUntil(8_000) {
            shadowOf(Looper.getMainLooper()).idle()
            job?.isCompleted == true
        }
        compose.runOnIdle { compose.activity.viewModelStore.clear() }
        check(database?.isOpen != true)
    }

    private fun openPreference() =
        run {
            compose.onNodeWithContentDescription("打开侧栏").performClick()
            compose.onNodeWithText("设置").performClick()
            list.performScrollToNode(hasText("阅读与浏览"))
            compose.onNodeWithText("阅读与浏览").performClick()
            list.performScrollToNode(hasText("启动时自动刷新"))
            compose.onNodeWithContentDescription("启动时自动刷新")
        }

    private fun returnHome() {
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithContentDescription("返回").performClick()
    }

    private fun awaitAnchor(id: Int) {
        compose.waitUntil(8_000) {
            shadowOf(Looper.getMainLooper()).idle()
            runBlocking { source.database.feed().readAnchor(HOME_FEED) }?.anchorStatusId == id.toString()
        }
    }

    private fun feed(): RepositoryFeed =
        runBlocking { withTimeout(5_000) { source.repository.observeFeed(HOME_FEED).first() } }

    private fun RepositoryFeed.ids() = entries.filterIsInstance<TimelineEntry.Post>().map { it.status.id }

    private fun awaitFeed(id: Int) {
        compose.waitUntil(8_000) {
            compose.waitForIdle()
            id.toString() in feed().ids()
        }
        compose.waitForIdle()
    }

    private fun position(id: Int): Float =
        compose
            .onNodeWithText(body(id))
            .fetchSemanticsNode()
            .boundsInRoot.top

    private fun body(id: Int) = "启动刷新样本第 $id 条"

    private fun events() =
        ShadowLog.getLogsForTag("WeiboFixture").mapNotNull { line ->
            line.msg.takeIf { it.startsWith("startup_refresh ") }
        }
}
