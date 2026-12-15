package com.weiboreopen.app

import android.content.Intent
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import coil3.SingletonImageLoader
import com.weiboreopen.core.DESKTOP_USER_AGENT
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboRepository
import com.weiboreopen.core.WeiboResult
import com.weiboreopen.core.weiboImageLoader
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DirectMessageAccountTransitionTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @Before
    @After
    fun resetImageLoader() {
        SingletonImageLoader.reset()
    }

    @Test
    fun leavingActualChatCancelsHeldHistoryWithoutAcknowledgingIt() {
        val app = RuntimeEnvironment.getApplication()
        val readScope = "dm-transition-${UUID.randomUUID()}"
        val database = openLoopbackDatabase(app, isolated = true)
        val history = HeldFirstHistory()
        try {
            MockWebServer().use { server ->
                server.dispatcher = history
                val origin = server.url("/").toString().removeSuffix("/")
                val api = WeiboAjaxClient(origin, allowLoopback = true)
                val source =
                    AppSource(
                        api,
                        database,
                        WeiboRepository(api, database),
                        CoroutineScope(SupervisorJob() + Dispatchers.Default),
                        readScope,
                    )
                try {
                    launchChatWorkspace(source, history, origin)
                } finally {
                    history.release.countDown()
                    runBlocking { source.retire().join() }
                }
            }
        } finally {
            database.close()
        }
    }

    private fun launchChatWorkspace(
        source: AppSource,
        history: HeldFirstHistory,
        origin: String,
    ) {
        val app = RuntimeEnvironment.getApplication()
        val loader = weiboImageLoader(app, origin) { DESKTOP_USER_AGENT }
        SingletonImageLoader.setUnsafe(loader)
        try {
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val model =
                        ViewModelProvider(
                            activity,
                            ViewModelProvider.AndroidViewModelFactory(app),
                        )[WeiboAppViewModel::class.java]
                    activity.setContent {
                        MaterialTheme { WeiboApp(model, source, M0State(false, true, ready = true)) }
                    }
                }
                exerciseChatExit(history)
            }
        } finally {
            loader.shutdown()
        }
    }

    private fun exerciseChatExit(history: HeldFirstHistory) {
        val unread = "$HELD_PEER 未读 1 条"
        val row = compose.onNode(hasText(HELD_PEER) and hasClickAction())
        val back = compose.onNodeWithContentDescription("返回")
        openDirectMessages()
        awaitUnread(unread)
        row.performClick()
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            history.started.count == 0L
        }
        compose.onNodeWithContentDescription("私信内容").assertIsDisplayed()
        back.performClick()
        awaitUnread(unread)
        compose.onNodeWithContentDescription("私信内容").assertDoesNotExist()

        // AjaxTransport serializes reads for this source. The new history can finish only if the old caller let go.
        row.performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(FRESH_MESSAGE).fetchSemanticsNodes().isNotEmpty() }
        history.release.countDown()
        compose.onNodeWithText(FRESH_MESSAGE).assertIsDisplayed()
        compose.onNodeWithText(HELD_MESSAGE).assertDoesNotExist()
        back.performClick()
        awaitThread(HELD_PEER)
        compose.onNodeWithContentDescription(unread).assertDoesNotExist()
    }

    @Test
    fun decodedHistoryCannotResumeAfterAccountSwitchAndReadStateStaysWithItsAccount() {
        val intent =
            Intent(RuntimeEnvironment.getApplication(), MainActivity::class.java)
                .putExtra("loopback", true)
                .putExtra("isolated_loopback", true)
                .putExtra("fixture_storage_id", UUID.randomUUID().toString().replace("-", ""))
                .putExtra("fixture_account_trial", true)
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            lateinit var model: WeiboAppViewModel
            scenario.onActivity { model = ViewModelProvider(it)[WeiboAppViewModel::class.java] }
            awaitAccount(model, ACCOUNT_B)
            openAccountManager()
            selectAccount(ACCOUNT_A)
            awaitAccount(model, ACCOUNT_A)
            val sourceA = requireNotNull(model.source.value)
            val threads = runBlocking { sourceA.repository.directMessageThreads() }
            val thread = (threads as WeiboResult.Success).value.single { it.unreadCount == 1 }
            val peer = thread.peer

            openAccountManager(fromSettings = true)
            switchWithQueuedHistory(sourceA, peer.id)
            awaitAccount(model, ACCOUNT_B)
            assertNotEquals(sourceA.messageReadScope, requireNotNull(model.source.value).messageReadScope)

            leaveSettings(scenario)
            openDirectMessages()
            val unread = "${peer.name} 未读 1 条"
            awaitUnread(unread)
            compose.onNode(hasText(peer.name) and hasClickAction()).performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText(thread.lastText).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription("私信内容").assertIsDisplayed()
            compose.onNodeWithContentDescription("返回").performClick()
            awaitThread(peer.name)
            compose.onNodeWithContentDescription(unread).assertDoesNotExist()

            openAccountManager()
            selectAccount(ACCOUNT_A)
            awaitAccount(model, ACCOUNT_A)
            leaveSettings(scenario)
            openDirectMessages()
            awaitUnread(unread)
            compose.onNodeWithContentDescription("私信内容").assertDoesNotExist()
        }
    }

    private fun switchWithQueuedHistory(
        source: AppSource,
        peerId: String,
    ) {
        val dispatcher = QueuedHistoryDispatcher()
        var returned = false
        // Use the real repository and source Job while holding only its caller's continuation.
        val load =
            source.scope.launch(dispatcher) {
                source.repository.directMessageHistory(peerId)
                returned = true
            }
        try {
            dispatcher.next("start history request").run()
            dispatcher.next("resume after transport JSON decode").run()
            val parsed = dispatcher.next("resume after history conversion")
            selectAccount(ACCOUNT_B)
            assertTrue("the account UI must retire its old source", load.isCancelled)
            parsed.run()
            assertTrue("the retired history must finish cancelling", load.isCompleted)
            assertFalse("the queued history must not return to its caller", returned)
        } finally {
            load.cancel()
            dispatcher.drain()
        }
    }

    private fun openAccountManager(fromSettings: Boolean = false) {
        if (!fromSettings) {
            awaitWorkspaceControl(hasContentDescription("打开侧栏")).performClick()
            compose.onNode(hasText("设置") and hasClickAction()).performClick()
        }
        awaitWorkspaceControl(hasText("账号管理") and hasClickAction()).performClick()
    }

    private fun selectAccount(name: String) {
        compose.onNode(hasText(name) and hasClickAction()).performClick()
    }

    private fun awaitAccount(
        model: WeiboAppViewModel,
        name: String,
    ) {
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            val state = model.state.value
            val active = state.accounts.any { it.active && it.displayName == name }
            state.ready && !state.busy && active && model.source.value != null
        }
    }

    private fun leaveSettings(scenario: ActivityScenario<MainActivity>) {
        awaitWorkspaceControl(hasText("账号管理") and hasClickAction())
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
    }

    private fun openDirectMessages() {
        awaitWorkspaceControl(hasText("消息") and hasClickAction()).performClick()
    }

    private fun awaitWorkspaceControl(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        compose.waitUntil(10_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return compose.onNode(matcher)
    }

    private fun awaitThread(name: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitUnread(description: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private class QueuedHistoryDispatcher : CoroutineDispatcher() {
        private val ready = LinkedBlockingQueue<Runnable>()

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            ready.add(block)
        }

        fun next(stage: String): Runnable = checkNotNull(ready.poll(10, TimeUnit.SECONDS)) { stage }

        fun drain() {
            while (true) (ready.poll() ?: return).run()
        }
    }

    private class HeldFirstHistory : Dispatcher() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        private val requests = AtomicInteger()

        override fun dispatch(request: RecordedRequest): MockResponse =
            when (request.requestUrl?.encodedPath) {
                "/ajax/direct_messages/contacts" ->
                    MockResponse().setBody(
                        """{"ok":1,"data":[{"user":{"id":"200","screen_name":"$HELD_PEER"},"unread_count":1,
                           "last_message":{"id":"101","text":"会话摘要","sender_id":"200",
                           "created_at":"Mon Nov 23 09:20:00 +0800 2026"}}]}""",
                    )
                "/ajax/direct_messages/conversation" -> history()
                else -> MockResponse().setBody("""{"ok":1,"data":[]}""")
            }

        private fun history(): MockResponse {
            val text =
                if (requests.incrementAndGet() == 1) {
                    started.countDown()
                    check(release.await(20, TimeUnit.SECONDS)) { "first history was never released" }
                    HELD_MESSAGE
                } else {
                    FRESH_MESSAGE
                }
            return MockResponse().setBody(
                """{"ok":1,"data":[{"id":"101","text":"$text","sender_id":"200",
                   "created_at":"Mon Nov 23 09:20:00 +0800 2026"}]}""",
            )
        }
    }

    private companion object {
        const val ACCOUNT_A = "合成账号甲"
        const val ACCOUNT_B = "合成账号乙"
        const val HELD_PEER = "离页合成会话"
        const val HELD_MESSAGE = "离页前挂起的历史"
        const val FRESH_MESSAGE = "重进后读取的历史"
    }
}
