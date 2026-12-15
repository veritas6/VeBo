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
import com.weiboreopen.core.FeedGapEntity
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AutoGapFillTest {
    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val application = RuntimeEnvironment.getApplication()
    private val dbName = "auto-gap-fill-${UUID.randomUUID()}.db"
    private val room = WeiboDatabase.open(application, dbName)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var activeWorkspace: AppWorkspace? = null

    // Compose collects Room flows independently of the workspace. Dispose it before closing Room.
    @get:Rule(order = 0)
    val databaseLifetime: ExternalResource =
        object : ExternalResource() {
            override fun after() = tearDown()
        }

    private fun tearDown() {
        activeWorkspace?.let { workspace ->
            workspace.clear()
            runBlocking { workspace.source.retire().join() }
        }
        activeWorkspace = null
        scope.cancel()
        room.close()
        application.deleteDatabase(dbName)
    }

    @Test
    fun visibleMultiPageGapAutoFillsAndClosesWithoutManualTap() {
        val gapRequests = AtomicInteger(0)
        MockWebServer().use { server ->
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.requestUrl?.encodedPath.orEmpty()
                        val maxId = request.requestUrl?.queryParameter("max_id")
                        return when {
                            path == "/ajax/feed/allGroups" ->
                                MockResponse().setBody(
                                    """{"ok":1,"data":{"groups":[]}}""",
                                )
                            path == "/ajax/feed/friendstimeline" && maxId == "109" -> {
                                gapRequests.incrementAndGet()
                                MockResponse().setBody(feedJson(listOf(108 to "自动补齐页一", 105 to "自动补齐页二"), "104"))
                            }
                            path == "/ajax/feed/friendstimeline" && maxId == "104" -> {
                                gapRequests.incrementAndGet()
                                MockResponse().setBody(feedJson(listOf(102 to "自动补齐衔接", 100 to "旧底边界"), "99"))
                            }
                            else -> MockResponse().setBody("""{"ok":1,"data":{"statuses":[]}}""")
                        }
                    }
                }
            server.start()
            seedGap(upper = "110", lower = "100", cursor = "109")
            mountTimeline(server)
            compose.waitUntil(8_000) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                compose.onAllNodes(hasText("自动补齐衔接")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitUntil(8_000) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                runBlocking { room.feed().readGaps(HOME_FEED).isEmpty() }
            }
            assertEquals(2, gapRequests.get())
            compose.onNodeWithText("中间还有未读微博 · 点此补齐").assertDoesNotExist()
        }
    }

    @Test
    fun hugeGapPausesAfterBurstCapAndManualTapContinues() {
        val gapRequests = AtomicInteger(0)
        MockWebServer().use { server ->
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.requestUrl?.encodedPath.orEmpty()
                        val maxId = request.requestUrl?.queryParameter("max_id")?.toIntOrNull()
                        return when {
                            path == "/ajax/feed/allGroups" ->
                                MockResponse().setBody(
                                    """{"ok":1,"data":{"groups":[]}}""",
                                )
                            path == "/ajax/feed/friendstimeline" && maxId != null -> {
                                gapRequests.incrementAndGet()
                                val next = maxId - 10
                                if (next <= 100) {
                                    MockResponse().setBody(feedJson(listOf(100 to "旧底边界"), "99"))
                                } else {
                                    MockResponse().setBody(
                                        feedJson(listOf(next to "大断层样本$next"), (next - 1).toString()),
                                    )
                                }
                            }
                            else -> MockResponse().setBody("""{"ok":1,"data":{"statuses":[]}}""")
                        }
                    }
                }
            server.start()
            seedGap(upper = "200", lower = "100", cursor = "199")
            mountTimeline(server)
            compose.waitUntil(8_000) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                gapRequests.get() == 5 &&
                    compose.onAllNodes(hasText("中间还有未读微博 · 点此补齐")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            assertEquals(5, gapRequests.get())
            assertTrue(runBlocking { room.feed().readGaps(HOME_FEED).isNotEmpty() })
            compose.onNodeWithText("中间还有未读微博 · 点此补齐").assertExists().performClick()
            compose.waitUntil(8_000) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                runBlocking { room.feed().readGaps(HOME_FEED).isEmpty() }
            }
            assertTrue(gapRequests.get() > 5)
        }
    }

    private fun seedGap(
        upper: String,
        lower: String,
        cursor: String,
    ) = runBlocking {
        val dao = room.feed()
        dao.putStatuses(
            listOf(
                StatusEntity(upper, "最新边界", 2_000L),
                StatusEntity(lower, "旧底边界", 1_000L),
            ),
        )
        dao.putEntries(
            listOf(
                FeedEntryEntity(HOME_FEED, upper, upper.toLong()),
                FeedEntryEntity(HOME_FEED, lower, lower.toLong()),
            ),
        )
        dao.putGap(FeedGapEntity(HOME_FEED, upper, lower, cursor, "$HOME_FEED:$upper:$lower"))
        room.feedState().putPreference(
            FeedPreferenceEntity(
                feedKey = HOME_FEED,
                sortOrder = FeedSortOrder.OldestFirst.name,
                filterAds = true,
                nextCursor = null,
                paginationInitialized = true,
            ),
        )
    }

    private fun mountTimeline(server: MockWebServer) {
        val api = WeiboAjaxClient("http://127.0.0.1:${server.port}", allowLoopback = true)
        val source = AppSource(api, room, WeiboRepository(api, room), scope)
        val model = WeiboAppViewModel(application)
        val workspace = AppWorkspace(source, model, SnackbarHostState(), application) {}
        activeWorkspace = workspace
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    TimelineScreen(canFetch = true)
                }
            }
        }
    }

    private fun feedJson(
        posts: List<Pair<Int, String>>,
        maxId: String,
    ): String {
        val items =
            posts.joinToString(",") { (id, text) ->
                """{"id":"$id","idstr":"$id","text":"$text","user":{"id":"1","screen_name":"测试用户"}}"""
            }
        return """{"ok":1,"data":{"statuses":[$items],"max_id":"$maxId"}}"""
    }
}
