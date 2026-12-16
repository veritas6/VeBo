package com.weiboreopen.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.weiboreopen.app.ui.messages.MessagesAction
import com.weiboreopen.core.Author
import com.weiboreopen.core.DirectMessageEntry
import com.weiboreopen.core.DirectMessageThread
import com.weiboreopen.core.MessageCategory
import com.weiboreopen.core.NotificationItem
import com.weiboreopen.core.NotificationPage
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboRepository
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
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MessageCacheSwrTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var server: MockWebServer
    private lateinit var parent: CoroutineScope
    private lateinit var workspace: AppWorkspace
    private var holdNetwork: CountDownLatch? = null
    private var failNetwork = false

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
        val database = openLoopbackDatabase(app, isolated = true)
        val api = WeiboAjaxClient(server.url("/").toString(), allowLoopback = true)
        val source = AppSource(api, database, WeiboRepository(api, database), parent, "swr-isolated")
        workspace = AppWorkspace(source, WeiboAppViewModel(app), SnackbarHostState(), app) {}
    }

    @After
    fun cleanup() {
        holdNetwork?.countDown()
        runBlocking { workspace.source.retire().join() }
        workspace.source.database.close()
        parent.cancel()
        server.close()
    }

    @Test
    fun cachedServiceLinksKeepTheirRawTextAndUseTheSameListPresentation() {
        val peer = Author("service", "热搜简报", null)
        val raw = "http://t.cn/fixture"
        val thread = DirectMessageThread(peer, raw, null, lastMessageId = "42")
        val entry = DirectMessageEntry("42", peer.id, raw, null, false)
        runBlocking {
            workspace.repository.saveCachedDirectMessageThreads(listOf(thread))
            workspace.repository.saveCachedDirectMessageHistory(peer.id, listOf(entry))
            assertEquals(listOf(entry), workspace.repository.cachedDirectMessageHistory(peer.id))
            assertEquals(listOf(thread), workspace.repository.cachedDirectMessageThreads())
        }
        holdNetwork = CountDownLatch(1)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    MessagesPane(canFetch = true)
                }
            }
        }
        awaitText(raw)
        compose.onNodeWithText("微博短链接").assertDoesNotExist()
    }

    @Test
    fun cachedOverviewWaitsForManualRefreshEvenAfterRepeatedActivation() {
        seedCache()
        val owner = compose.runOnIdle { workspace.messagePage }
        owner.prewarmCache()
        compose.waitUntil(5_000) { owner.state.threads.items.size == 1 }
        val active = mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalAppWorkspace provides workspace,
                    LocalHomePageActive provides active.value,
                ) {
                    MessagesPane(canFetch = true)
                }
            }
        }
        awaitText("缓存私信预览")
        compose.runOnIdle {
            assertEquals(0, server.requestCount)
            active.value = true
        }
        compose.runOnIdle { active.value = false }
        compose.runOnIdle { active.value = true }
        compose.runOnIdle {
            assertEquals(0, server.requestCount)
            owner.perform(MessagesAction.Refresh(MessageCategory.DirectMessages))
        }
        awaitText("最新私信预览")
    }

    @Test
    fun cachedMessagesRenderImmediatelyWhileRefreshingAndUpdateSilently() {
        seedCache()
        val gate = CountDownLatch(1)
        holdNetwork = gate
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    MessagesPane(canFetch = true)
                }
            }
        }
        // Cached DM thread renders immediately while network is still held (no blank screen).
        awaitText("缓存私信预览")
        // Switching to Comments renders cached comment immediately before network completes.
        compose.onNodeWithText("评论").performClick()
        awaitText("缓存评论正文")
        compose.runOnIdle {
            assertEquals(0, server.requestCount)
            workspace.messagePage.perform(MessagesAction.Refresh(MessageCategory.Comments))
        }
        // Release network and confirm fresh data seamlessly replaces stale cache.
        gate.countDown()
        awaitText("最新评论正文")
        compose.onNodeWithText("最新评论正文").assertExists()
    }

    @Test
    fun failedManualRefreshPreservesCachedMessagesInsteadOfBlankError() {
        seedCache()
        failNetwork = true
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    MessagesPane(canFetch = true)
                }
            }
        }
        awaitText("缓存私信预览")
        compose.onNodeWithText("评论").performClick()
        awaitText("缓存评论正文")
        compose.runOnIdle {
            assertEquals(0, server.requestCount)
            workspace.messagePage.perform(MessagesAction.Refresh(MessageCategory.Comments))
        }
        compose.waitUntil(5_000) { server.requestCount >= 2 && !workspace.messagePage.state.comments.loading }
        compose.onNodeWithText("缓存评论正文").assertExists()
        compose.onNodeWithText("暂时无法读取消息").assertDoesNotExist()
    }

    @Test
    fun clearFeedCacheWipesPersistedMessages() {
        seedCache()
        runBlocking {
            workspace.source.database.clearFeedCache()
            assertNull(workspace.repository.cachedDirectMessageThreads())
            assertNull(workspace.repository.cachedNotifications(MessageCategory.Comments))
        }
    }

    @Test
    fun resetTabNavigationReturnsToOverviewWhileRetainingCachedMessages() {
        seedCache()
        val gate = CountDownLatch(1)
        holdNetwork = gate
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    MessagesPane(canFetch = true)
                }
            }
        }
        awaitText("缓存私信预览")
        compose.onNodeWithText("评论").performClick()
        awaitText("缓存评论正文")
        compose.runOnIdle { workspace.resetMessageTabNavigation() }
        // Back on overview with cached DM threads still intact and zero blank screen.
        awaitText("缓存私信预览")
        compose.onNodeWithText("缓存评论正文").assertDoesNotExist()
        // Switching back to Comments still shows cached comments immediately.
        compose.onNodeWithText("评论").performClick()
        awaitText("缓存评论正文")
    }

    private fun seedCache() {
        runBlocking {
            workspace.repository.saveCachedDirectMessageThreads(
                listOf(
                    DirectMessageThread(
                        peer = Author("7001", "缓存好友", null),
                        lastText = "缓存私信预览",
                        updatedAt = Instant.ofEpochMilli(1_000L),
                    ),
                ),
            )
            workspace.repository.saveCachedNotifications(
                MessageCategory.Comments,
                NotificationPage(
                    items =
                        listOf(
                            NotificationItem(
                                id = "cached-c1",
                                category = MessageCategory.Comments,
                                actor = Author("7002", "缓存评论人", null),
                                text = "缓存评论正文",
                                targetText = "原微博",
                                targetStatusId = "1001",
                                createdAt = Instant.ofEpochMilli(1_000L),
                            ),
                        ),
                    nextCursor = null,
                ),
            )
        }
    }

    private fun awaitText(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun respond(request: RecordedRequest): MockResponse {
        holdNetwork?.await(10, TimeUnit.SECONDS)
        if (failNetwork) return MockResponse().setResponseCode(503)
        return when (request.requestUrl?.encodedPath) {
            "/ajax/message/unread" -> json("""{"ok":1,"data":{}}""")
            "/ajax/direct_messages/contacts" ->
                json(
                    """{"ok":1,"data":{"contacts":[{"user":{"id":"7001","screen_name":"缓存好友"},
                        "last_message":{"id":"m2","text":"最新私信预览"}}]}}""",
                )
            "/ajax/comments/to_me" ->
                json(
                    """{"ok":1,"data":{"list":[{"id":"fresh-c1","user":{"id":"7003","screen_name":"新评论人"},
                        "text_raw":"最新评论正文","status":{"id":"1001","text_raw":"原微博"}}],"max_id":"0"}}""",
                )
            else -> MockResponse().setResponseCode(404)
        }
    }

    private fun json(body: String): MockResponse =
        MockResponse().setHeader("Content-Type", "application/json").setBody(body)
}
