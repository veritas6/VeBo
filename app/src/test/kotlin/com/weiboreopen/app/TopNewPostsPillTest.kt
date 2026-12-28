package com.weiboreopen.app

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.weiboreopen.core.FeedEntryEntity
import com.weiboreopen.core.FeedPreferenceEntity
import com.weiboreopen.core.StatusEntity
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboDatabase
import com.weiboreopen.core.WeiboRepository
import com.weiboreopen.core.engine.FeedSortOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TopNewPostsPillTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var application: android.app.Application
    private lateinit var room: WeiboDatabase
    private lateinit var scope: CoroutineScope
    private var activeWorkspace: AppWorkspace? = null

    @Before
    fun setUp() {
        application = RuntimeEnvironment.getApplication()
        room = openLoopbackDatabase(application, true)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    @After
    fun tearDown() {
        activeWorkspace?.let { workspace ->
            workspace.clear()
            runBlocking { workspace.source.retire().join() }
        }
        activeWorkspace = null
        scope.cancel()
        room.close()
    }

    @Test
    fun topPillReusesOverlappingPrefetchWithoutExtraRequest() = verifyPill(acrossPages = false)

    @Test
    fun pillReusesPrefetchAndCountsAllNewPostsThroughOverlap() = verifyPill(acrossPages = true)

    private fun verifyPill(acrossPages: Boolean) {
        val timelineCalls = AtomicInteger(0)
        val publishNewer = AtomicBoolean(false)
        val fakeClock = AtomicLong(1_000L)
        MockWebServer().use { server ->
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.requestUrl?.encodedPath.orEmpty()
                        return when (path) {
                            "/ajax/feed/allGroups" -> MockResponse().setBody("""{"ok":1,"data":{"groups":[]}}""")
                            "/ajax/feed/friendstimeline" -> {
                                timelineCalls.incrementAndGet()
                                val cursor = request.requestUrl?.queryParameter("max_id")
                                MockResponse().setBody(responsePage(publishNewer.get(), acrossPages, cursor))
                            }
                            else -> MockResponse().setBody("""{"ok":1,"data":{"statuses":[]}}""")
                        }
                    }
                }
            server.start()
            seedTimeline(FeedSortOrder.OldestFirst)
            mountTimeline(
                server = server,
                policy = NewPostCheckPolicy(cooldownMs = 500L, idleRecheckMs = 50L, nowMs = fakeClock::get),
            )
            compose.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
                compose.onAllNodes(hasText("原有最新")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("加载最新微博").assertDoesNotExist()
            compose.onNodeWithText("加载最新的", substring = true).assertDoesNotExist()

            // First background check finds no newer posts -> pill remains hidden.
            fakeClock.addAndGet(1_000L)
            compose.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
                timelineCalls.get() >= 1
            }
            compose.onNodeWithText("加载最新的", substring = true).assertDoesNotExist()

            // Next background check finds 2 newer posts -> X-style pill appears.
            publishNewer.set(true)
            fakeClock.addAndGet(1_000L)
            compose.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
                compose.onAllNodes(hasText("加载最新的2条微博")).fetchSemanticsNodes().isNotEmpty()
            }
            val callsBeforeApply = timelineCalls.get()
            compose.onNodeWithText("加载最新的2条微博").performClick()

            compose.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
                compose.onAllNodes(hasText("最新动态二")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("加载最新的2条微博").assertDoesNotExist()
            assertEquals(callsBeforeApply + if (acrossPages) 1 else 0, timelineCalls.get())
            if (acrossPages) {
                compose.onNodeWithText("已更新 3 条新微博").assertExists()
                runBlocking { assertEquals(5, room.feed().readFeed(HOME_FEED).size) }
            }
        }
    }

    private fun responsePage(
        newer: Boolean,
        acrossPages: Boolean,
        cursor: String?,
    ): String =
        when {
            !newer -> feedJson(listOf(102 to "原有最新", 101 to "原有次新"))
            !acrossPages -> feedJson(listOf(104 to "最新动态二", 103 to "最新动态一", 102 to "原有最新"))
            cursor == "104" -> feedJson(listOf(103 to "补充动态", 102 to "原有最新"))
            else -> feedJson(listOf(105 to "最新动态二", 104 to "最新动态一"), "104")
        }

    private fun seedTimeline(order: FeedSortOrder) =
        runBlocking {
            val dao = room.feed()
            dao.putStatuses(
                listOf(
                    StatusEntity("102", "原有最新", 2_000L),
                    StatusEntity("101", "原有次新", 1_000L),
                ),
            )
            dao.putEntries(
                listOf(
                    FeedEntryEntity(HOME_FEED, "102", 102L),
                    FeedEntryEntity(HOME_FEED, "101", 101L),
                ),
            )
            room.feedState().putPreference(
                FeedPreferenceEntity(
                    feedKey = HOME_FEED,
                    sortOrder = order.name,
                    filterAds = true,
                    nextCursor = null,
                    paginationInitialized = true,
                ),
            )
        }

    private fun mountTimeline(
        server: MockWebServer,
        policy: NewPostCheckPolicy,
    ) {
        val api = WeiboAjaxClient("http://127.0.0.1:${server.port}", allowLoopback = true)
        val source = AppSource(api, room, WeiboRepository(api, room), scope)
        val model = WeiboAppViewModel(application)
        val workspace = AppWorkspace(source, model, SnackbarHostState(), application) {}
        activeWorkspace = workspace
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalAppWorkspace provides workspace,
                    LocalNewPostCheckPolicy provides policy,
                ) {
                    TimelineScreen(canFetch = true)
                }
            }
        }
    }

    private fun feedJson(
        posts: List<Pair<Int, String>>,
        cursor: String = "0",
    ): String {
        val items =
            posts.joinToString(",") { (id, text) ->
                """{"id":"$id","idstr":"$id","text":"$text","user":{"id":"1","screen_name":"测试用户"}}"""
            }
        return """{"ok":1,"data":{"statuses":[$items],"max_id":"$cursor"}}"""
    }
}
