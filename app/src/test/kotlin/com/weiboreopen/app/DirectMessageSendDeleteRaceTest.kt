package com.weiboreopen.app

import android.os.Looper
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.junit4.createComposeRule
import com.weiboreopen.core.DirectMessageEntry
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboMessages
import com.weiboreopen.core.WeiboRepository
import com.weiboreopen.core.WeiboResult
import kotlinx.coroutines.CompletableDeferred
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DirectMessageSendDeleteRaceTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var workspace: AppWorkspace
    private lateinit var server: MockWebServer
    private lateinit var parent: CoroutineScope
    private val chatScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val sendReplies = ConcurrentLinkedQueue<() -> String>()
    private val deleteReplies = ConcurrentLinkedQueue<() -> String>()
    private val historyReplies = ConcurrentLinkedQueue<String>()
    private val confirmed = """{"ok":1,"result":true}"""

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
        val source = AppSource(api, database, WeiboRepository(api, database), parent, "loopback-send-delete")
        workspace = AppWorkspace(source, WeiboAppViewModel(app), SnackbarHostState(), app) {}
    }

    @After
    fun cleanup() {
        chatScope.cancel()
        runBlocking { workspace.source.retire().join() }
        workspace.source.database.close()
        parent.cancel()
        server.close()
    }

    @Test
    fun sameChatSendThenDeleteAcceptsFreshPostDeleteRefresh() {
        val chat = runSendThenDelete(historyBody("100", "102"))
        assertHistory(chat, "100", "102")
        assertEquals(1, chat.sentCount)
        assertNull(chat.sendError)
        assertNull(chat.readError)
        assertFalse(chat.sentRefreshFailed)
    }

    @Test
    fun sameChatSendThenDeleteRejectsRepeatedAndMixedStaleRetriesUntilCleanHistory() {
        val chat = runSendThenDelete(historyBody("100", "101"))
        assertStaleRetryState(chat)

        for (stale in listOf(historyBody("100", "101"), historyBody("100", "101", "102"))) {
            val before = server.requestCount
            historyReplies.add(stale)
            compose.runOnIdle { chat.retry() }
            compose.waitUntil(TIMEOUT_MS) {
                shadowOf(Looper.getMainLooper()).idle()
                server.requestCount > before && !chat.loading
            }
            assertEquals(before + 1, server.requestCount)
            assertStaleRetryState(chat)
        }

        val beforeRecovery = server.requestCount
        historyReplies.add(historyBody("100", "102"))
        compose.runOnIdle { chat.retry() }
        compose.waitUntil(TIMEOUT_MS) {
            shadowOf(Looper.getMainLooper()).idle()
            server.requestCount > beforeRecovery &&
                !chat.loading &&
                chat.messages.map { it.id } == listOf("100", "102")
        }
        assertEquals(beforeRecovery + 1, server.requestCount)
        assertHistory(chat, "100", "102")
        assertFalse(chat.sentRefreshFailed)
        assertNull(chat.readError)
    }

    @Test
    fun crossControllerInitialReadBeforeSenderRefreshReceivesUpdatedHistory() {
        val senderReads = GatedReloadReads(workspace.repository, gateCallNumber = 1)
        val readerReads = GatedReloadReads(workspace.repository, gateCallNumber = 1)
        val sender = DirectChatController(workspace, "a", chatScope, senderReads)
        val reader = DirectChatController(workspace, "a", chatScope, readerReads)
        val sendGate = RequestGate()
        sendReplies.add { sendGate.hold("""{"ok":1,"data":{"id":"102"}}""") }
        historyReplies.add(historyBody("100", "102"))
        historyReplies.add(historyBody("100", "102"))
        val readerLoad =
            try {
                compose.runOnIdle { sender.send("新消息102") }
                sendGate.awaitEntry()
                val job = chatScope.launch { reader.loadInitial() }
                // Gate after the reader captures its revision, before issuing either history request.
                compose.waitUntil(TIMEOUT_MS) {
                    shadowOf(Looper.getMainLooper()).idle()
                    readerReads.gatedStarted.isCompleted
                }
                sendGate.release()
                compose.waitUntil(TIMEOUT_MS) {
                    shadowOf(Looper.getMainLooper()).idle()
                    senderReads.gatedStarted.isCompleted
                }
                // The sender has recorded the send but its refresh is still blocked.
                assertFalse(job.isCompleted)
                readerReads.releaseGated.complete(Unit)
                compose.waitUntil(TIMEOUT_MS) {
                    shadowOf(Looper.getMainLooper()).idle()
                    job.isCompleted
                }
                assertTrue(reader.messages.isEmpty())
                job
            } finally {
                sendGate.release()
                readerReads.releaseGated.complete(Unit)
                senderReads.releaseGated.complete(Unit)
            }
        assertFalse(readerLoad.isCancelled)
        compose.waitUntil(TIMEOUT_MS) {
            shadowOf(Looper.getMainLooper()).idle()
            !sender.sending && !sender.loading && reader.messages.map { it.id } == listOf("100", "102")
        }
        assertHistory(sender, "100", "102")
        assertHistory(reader, "100", "102")
        assertFalse(reader.loading)
        assertNull(reader.readError)
        assertFalse(reader.sentRefreshFailed)
    }

    private fun assertStaleRetryState(chat: DirectChatController) {
        assertHistory(chat, "100")
        assertEquals(1, chat.sentCount)
        assertTrue(chat.sentRefreshFailed)
        assertNotNull(chat.readError)
        assertTrue(chat.readRetryAllowed)
    }

    @Test
    fun sameChatDeleteBeforeSendShowsNewMessage() {
        val chat = DirectChatController(workspace, "a", chatScope)
        loadChat(chat)
        assertHistory(chat, "100", "101")
        compose.runOnIdle { chat.deleteMessage(chat.messages.last()) }
        awaitNotice("私信已删除")
        assertHistory(chat, "100")

        historyReplies.add(historyBody("100", "102"))
        compose.runOnIdle { chat.send("新消息102") }
        compose.waitUntil(TIMEOUT_MS) {
            shadowOf(Looper.getMainLooper()).idle()
            !chat.sending && !chat.loading && chat.messages.map { it.id } == listOf("100", "102")
        }
        assertHistory(chat, "100", "102")
        assertEquals(1, chat.sentCount)
        assertFalse(chat.sentRefreshFailed)
        assertNull(chat.readError)
    }

    @Test
    fun sameChatSendThenDeleteThreadDoesNotResurrectThread() {
        val reads = GatedReloadReads(workspace.repository)
        val chat = DirectChatController(workspace, "a", chatScope, reads)
        loadChat(chat)
        assertHistory(chat, "100", "101")
        val sendGate = RequestGate()
        val deleteGate = RequestGate()
        sendReplies.add { sendGate.hold("""{"ok":1,"data":{"id":"102"}}""") }
        deleteReplies.add { deleteGate.hold(confirmed) }
        historyReplies.add(historyBody("100", "102"))
        try {
            compose.runOnIdle { chat.send("新消息102") }
            sendGate.awaitEntry()
            compose.runOnIdle { chat.deleteThread {} }
            sendGate.release()
            compose.waitUntil(TIMEOUT_MS) { reads.gatedStarted.isCompleted }
            deleteGate.awaitEntry()
            deleteGate.release()
            awaitNotice("私信会话已删除")
        } finally {
            sendGate.release()
            deleteGate.release()
            reads.releaseGated.complete(Unit)
        }
        compose.waitUntil(TIMEOUT_MS) {
            shadowOf(Looper.getMainLooper()).idle()
            !chat.sending && !chat.loading
        }
        assertTrue(chat.messages.isEmpty())
        val cache = workspace.source.database.messageCache()
        assertNull(runBlocking { cache.read("dm:chat:a") })
        assertFalse(chat.sentRefreshFailed)
        assertNull(chat.readError)
    }

    private fun runSendThenDelete(refreshResponse: String): DirectChatController {
        val reads = GatedReloadReads(workspace.repository)
        val chat = DirectChatController(workspace, "a", chatScope, reads)
        loadChat(chat)
        assertHistory(chat, "100", "101")
        val sendGate = RequestGate()
        val deleteGate = RequestGate()
        sendReplies.add { sendGate.hold("""{"ok":1,"data":{"id":"102"}}""") }
        deleteReplies.add { deleteGate.hold(confirmed) }
        historyReplies.add(refreshResponse)
        try {
            compose.runOnIdle { chat.send("新消息102") }
            sendGate.awaitEntry()
            compose.runOnIdle { chat.deleteMessage(chat.messages.last()) }
            sendGate.release()
            compose.waitUntil(TIMEOUT_MS) { reads.gatedStarted.isCompleted }
            deleteGate.awaitEntry()
            deleteGate.release()
            awaitNotice("私信已删除")
            assertHistory(chat, "100")
        } finally {
            sendGate.release()
            deleteGate.release()
            reads.releaseGated.complete(Unit)
        }
        compose.waitUntil(TIMEOUT_MS) {
            shadowOf(Looper.getMainLooper()).idle()
            !chat.sending && !chat.loading
        }
        return chat
    }

    private fun loadChat(chat: DirectChatController) {
        val initial = chatScope.launch { chat.loadInitial() }
        compose.waitUntil(TIMEOUT_MS) {
            shadowOf(Looper.getMainLooper()).idle()
            initial.isCompleted
        }
        assertFalse(initial.isCancelled)
        assertFalse(chat.loading)
    }

    private fun assertHistory(
        chat: DirectChatController,
        vararg ids: String,
    ) {
        val cached = runBlocking { workspace.repository.cachedDirectMessageHistory("a")?.map { it.id } }
        assertEquals(ids.toList(), cached)
        assertEquals(ids.toList(), chat.messages.map { it.id })
    }

    private fun awaitNotice(expected: String) {
        compose.waitUntil(TIMEOUT_MS) { workspace.snackbar.currentSnackbarData != null }
        val notice = requireNotNull(workspace.snackbar.currentSnackbarData)
        assertEquals(expected, notice.visuals.message)
    }

    private fun respond(request: RecordedRequest): MockResponse =
        when (request.requestUrl?.encodedPath.orEmpty()) {
            "/ajax/message/unread" ->
                MockResponse().setBody("""{"ok":1,"data":{"mentions":1,"comments":2,"likes":3,"dm":2}}""")
            "/ajax/direct_messages/conversation" ->
                MockResponse().setBody(historyReplies.poll() ?: historyBody("100", "101"))
            "/ajax/direct_messages/send" ->
                MockResponse().setBody(sendReplies.poll()?.invoke() ?: confirmed)
            "/ajax/direct_messages/destroy",
            "/ajax/direct_messages/destroy_batch",
            -> MockResponse().setBody(deleteReplies.poll()?.invoke() ?: confirmed)
            else -> MockResponse().setResponseCode(404)
        }

    private fun historyBody(vararg ids: String): String {
        val messages = ids.joinToString(",") { """{"id":"$it","text":"消息$it","sender_id":"a"}""" }
        return """{"ok":1,"data":{"messages":[$messages]}}"""
    }

    private class GatedReloadReads(
        private val source: WeiboMessages,
        private val gateCallNumber: Int = 2,
    ) : WeiboMessages by source {
        private var calls = 0
        val gatedStarted = CompletableDeferred<Unit>()
        val releaseGated = CompletableDeferred<Unit>()

        override suspend fun directMessageHistory(
            peerUid: String,
            cursor: String?,
        ): WeiboResult<List<DirectMessageEntry>> {
            if (++calls == gateCallNumber) {
                gatedStarted.complete(Unit)
                releaseGated.await()
            }
            return source.directMessageHistory(peerUid, cursor)
        }
    }

    private class RequestGate {
        private val entered = CountDownLatch(1)
        private val release = CountDownLatch(1)

        fun hold(response: String): String {
            entered.countDown()
            check(release.await(TIMEOUT_MS, TimeUnit.MILLISECONDS))
            return response
        }

        fun awaitEntry() = assertTrue(entered.await(TIMEOUT_MS, TimeUnit.MILLISECONDS))

        fun release() = release.countDown()
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L
    }
}
