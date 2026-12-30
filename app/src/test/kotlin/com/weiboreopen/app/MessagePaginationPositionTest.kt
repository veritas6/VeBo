package com.weiboreopen.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.weiboreopen.app.ui.messages.MessagesAction
import com.weiboreopen.app.ui.messages.MessagesScreen
import com.weiboreopen.core.MessageCategory
import com.weiboreopen.core.NotificationItem
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MessagePaginationPositionTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var workspace: AppWorkspace
    private lateinit var server: MockWebServer
    private lateinit var parent: CoroutineScope
    private val requests = CopyOnWriteArrayList<Pair<String, String?>>()
    private val trace = NotificationPaginationTrace()
    private var failFirstPage = false
    private var failAppend = true
    private var duplicateFirst = false
    private var unreadHold: Pair<CountDownLatch, CountDownLatch>? = null
    private val opened = CopyOnWriteArrayList<AppPage>()

    @Before
    fun setup() {
        val app = RuntimeEnvironment.getApplication()
        server = MockWebServer()
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = respond(request)
            }
        server.start()
        parent = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val database = openLoopbackDatabase(app, true)
        val api = WeiboAjaxClient(server.url("/").toString(), allowLoopback = true)
        trace.observeClient(api)
        val source = AppSource(api, database, WeiboRepository(api, database), parent, "loopback-isolated")
        workspace = AppWorkspace(source, WeiboAppViewModel(app), SnackbarHostState(), app) { opened.add(it) }
    }

    @After
    fun cleanup() {
        unreadHold?.second?.countDown()
        runBlocking { workspace.source.retire().join() }
        workspace.source.database.close()
        parent.cancel()
        server.close()
    }

    @Test
    fun commentAppendRetryUsesOriginalCursor() = verifyAppend("评论", COMMENTS)

    @Test
    fun mentionAppendRetryUsesOriginalCursor() = verifyAppend("@我的", MENTIONS)

    @Test
    fun likeAppendRetryUsesOriginalCursor() = verifyAppend("赞", LIKES)

    @Test
    fun startupUnreadDoesNotReloadSelectedLikesAndExplicitRefreshStillWorks() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        unreadHold = entered to release
        val owner = MessagesStateOwner(workspace, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate))
        try {
            compose.setContent {
                MaterialTheme {
                    CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                        MessagesScreen(owner.state, owner::perform)
                    }
                }
            }
            val startup = parent.launch { workspace.refreshUnread() }
            compose.runOnIdle { owner.ensureLoaded() }
            compose.waitUntil(5_000) { entered.count == 0L }
            compose.onNodeWithText("赞").performClick()
            release.countDown()
            compose.waitUntil(5_000) { startup.isCompleted }
            compose.awaitText(row(LIKES, 1), onTimeout = ::recordTimeout)
            tapFooter("加载更多")
            compose.awaitText("重试", onTimeout = ::recordTimeout)
            assertEquals(listOf(null, nextCursor(LIKES)), cursors(LIKES))
            tapFooter("重试")
            compose.awaitText(row(LIKES, 3), onTimeout = ::recordTimeout)
            compose.runOnIdle { owner.perform(MessagesAction.Refresh(MessageCategory.Likes)) }
            compose.awaitText("加载更多", onTimeout = ::recordTimeout)
            assertEquals(listOf(null, nextCursor(LIKES), nextCursor(LIKES), null), cursors(LIKES))
        } finally {
            release.countDown()
            compose.runOnIdle { owner.close() }
        }
    }

    @Test
    fun firstPageFailureRetriesFirstPageOnly() {
        failFirstPage = true
        failAppend = false
        openCategory("评论")
        compose.awaitText("重试", onTimeout = ::recordTimeout)
        compose.onNodeWithText("重试").performClick()
        compose.awaitText(row(COMMENTS, 1), onTimeout = ::recordTimeout)
        assertEquals(listOf(null, null), cursors(COMMENTS))
        compose.onNodeWithText("加载更多").assertExists()
    }

    @Test
    fun duplicateNotificationIdsRenderOnceAndKeepOriginalTargets() {
        duplicateFirst = true
        openCategory("评论")
        compose.awaitText("重复通知甲", onTimeout = ::recordTimeout)
        compose.onNodeWithText("重复通知甲").assertExists()
        compose.onNodeWithText("重复通知乙").assertExists()
        compose.onNodeWithText("甲原博").performClick()
        compose.waitUntil(5_000) { opened.size == 1 }
        assertEquals("1005", (opened[0] as AppPage.Detail).post.id)
        compose.onNodeWithText("乙原博").performClick()
        compose.waitUntil(5_000) { opened.size == 2 }
        assertEquals("1004", (opened[1] as AppPage.Detail).post.id)
    }

    private fun verifyAppend(
        label: String,
        path: String,
    ) {
        openCategory(label)
        compose.awaitText(row(path, 1), onTimeout = ::recordTimeout)
        tapFooter("加载更多")
        compose.awaitText("重试", onTimeout = ::recordTimeout)
        assertEquals(listOf(null, nextCursor(path)), cursors(path))
        compose.onNodeWithText(row(path, 1)).assertExists()
        compose.onNodeWithText(row(path, 2)).assertExists()
        compose.onNodeWithContentDescription("返回").performClick()
        val (otherLabel, otherPath) = if (path == COMMENTS) "@我的" to MENTIONS else "评论" to COMMENTS
        compose.onNodeWithText(otherLabel).performClick()
        compose.awaitText(row(otherPath, 1), onTimeout = ::recordTimeout)
        compose.onNodeWithText(row(path, 1)).assertDoesNotExist()
        compose.onNodeWithText(row(path, 2)).assertDoesNotExist()
        compose.onNodeWithText("重试").assertDoesNotExist()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText(label).performClick()
        compose.awaitText("重试", onTimeout = ::recordTimeout)
        compose.onNodeWithText(row(otherPath, 1)).assertDoesNotExist()
        tapFooter("重试")
        compose.waitUntil(5_000) { cursors(path).size == 3 }
        assertEquals(listOf(null, nextCursor(path), nextCursor(path)), cursors(path))
        compose.awaitText(row(path, 3), onTimeout = ::recordTimeout)
        compose.onNodeWithText(row(path, 1)).assertExists()
        compose.onNodeWithText(row(path, 2)).assertExists()
        compose.onNodeWithText("加载更多").assertDoesNotExist()
        assertEquals(listOf(null), cursors(otherPath))
    }

    private fun openCategory(label: String) {
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    MessagesPane(canFetch = true)
                }
            }
        }
        compose.awaitText(label, onTimeout = ::recordTimeout)
        trace.record("click category=$label")
        compose.onNodeWithText(label).performClick()
    }

    private fun tapFooter(label: String) {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(label))
        trace.record("click footer=$label")
        compose.onNodeWithText(label).performClick()
    }

    private fun recordTimeout(
        label: String,
        failure: ComposeTimeoutException,
    ) {
        val detail = runCatching { notificationSnapshot(label) }
        detail.exceptionOrNull()?.let(failure::addSuppressed)
        failure.addSuppressed(AssertionError("${trace.describe()}\n${detail.getOrNull()}"))
    }

    private fun notificationSnapshot(expected: String): String {
        val state = workspace.messagePage.state
        val muted = workspace.messageFilter.ids
        val all = state.copy(mutedStatusIds = emptySet(), showMutedMessages = false).notifications
        val filtered = state.copy(mutedStatusIds = muted).notifications
        val nodes = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).fetchSemanticsNodes()
        val visible =
            nodes
                .asSequence()
                .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                .map { it.text }
                .filter { it.startsWith("通知-") }
                .take(SNAPSHOT_ROWS)
                .toList()
        return "${System.nanoTime()} timeout expected=$expected clock=${compose.mainClock.currentTime} " +
            "active=${state.activeCategory} loading=${all.loading} error=${all.error} hasMore=${all.hasMore} " +
            "submitted=${rowIds(all.items)} filtered=${rowIds(filtered.items)} visible=$visible " +
            "showMuted=${state.showMutedMessages} mutedCount=${muted.size}"
    }

    private fun rowIds(items: List<NotificationItem>) = items.take(SNAPSHOT_ROWS).map { it.id to it.targetStatusId }

    private fun cursors(path: String): List<String?> = requests.filter { it.first == path }.map { it.second }

    private fun respond(request: RecordedRequest): MockResponse {
        val url = requireNotNull(request.requestUrl)
        val path = url.encodedPath
        return when (path) {
            "/ajax/message/unread" -> {
                unreadHold?.let { (entered, release) ->
                    entered.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                }
                json("""{"ok":1,"data":{}}""")
            }
            "/ajax/direct_messages/contacts" -> MockResponse().setResponseCode(404)
            "/ajax/statuses/show" ->
                json(
                    """{"ok":1,"data":{"id":"${url.queryParameter("id")}","user":{"id":6005,"screen_name":"离线"},
                        "text_raw":"原博正文"}}""",
                )
            COMMENTS, MENTIONS, LIKES -> notificationPage(path, url.queryParameter("max_id"))
            else -> MockResponse().setResponseCode(404)
        }
    }

    private fun notificationPage(
        path: String,
        cursor: String?,
    ): MockResponse {
        requests.add(path to cursor)
        val first = cursor == null
        val reject = if (first) failFirstPage else failAppend
        val response =
            when {
                cursor != null && cursor != nextCursor(path) -> MockResponse().setResponseCode(400)
                reject && cursors(path).count { it == cursor } == 1 -> MockResponse().setResponseCode(503)
                duplicateFirst && first && path == COMMENTS -> json(DUPLICATE_PAGE)
                else -> paginatedResponse(path, first)
            }
        trace.record("server $path cursor=$cursor ${response.status}")
        return response
    }

    private fun paginatedResponse(
        path: String,
        first: Boolean,
    ): MockResponse {
        val indexes = if (first) listOf(1, 2) else listOf(2, 3)
        val rows = indexes.joinToString(",") { index -> notification(path, index) }
        val next = if (first) nextCursor(path) else "0"
        return json("""{"ok":1,"data":{"list":[$rows],"max_id":"$next"}}""")
    }

    private fun notification(
        path: String,
        index: Int,
    ): String {
        val id = categoryId(path) + index
        return """{"id":$id,"user":{"id":$id,"screen_name":"离线用户$id"},"text_raw":"${row(path, index)}"}"""
    }

    private fun row(
        path: String,
        index: Int,
    ): String = "通知-${categoryId(path)}-$index"

    private fun nextCursor(path: String): String = "opaque-${categoryId(path)}-next"

    private fun categoryId(path: String): Int =
        when (path) {
            COMMENTS -> 9000
            MENTIONS -> 9100
            LIKES -> 9200
            else -> error("Unknown notification category")
        }

    private fun json(body: String): MockResponse =
        MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    private companion object {
        const val SNAPSHOT_ROWS = 8
        const val COMMENTS = "/ajax/comments/to_me"
        const val MENTIONS = "/ajax/statuses/mentions"
        const val LIKES = "/ajax/attitudes/to_me"
        const val DUPLICATE_PAGE =
            """{"ok":1,"data":{"list":[
                {"id":9001,"user":{"id":6005,"screen_name":"离线甲"},"text_raw":"重复通知甲",
                "status":{"id":1005,"text_raw":"甲原博"}},
                {"id":9001,"user":{"id":6005,"screen_name":"离线甲"},"text_raw":"重复通知甲",
                "status":{"id":1005,"text_raw":"甲原博"}},
                {"id":9002,"user":{"id":6004,"screen_name":"离线乙"},"text_raw":"重复通知乙",
                "status":{"id":1004,"text_raw":"乙原博"}}],"max_id":"0"}}"""
    }
}
