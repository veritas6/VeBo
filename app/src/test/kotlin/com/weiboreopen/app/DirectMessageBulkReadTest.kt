package com.weiboreopen.app

import android.os.Looper
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.weiboreopen.app.ui.messages.MessagesAction
import com.weiboreopen.core.Author
import com.weiboreopen.core.DirectMessageEntry
import com.weiboreopen.core.DraftMode
import com.weiboreopen.core.DraftPost
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboMessages
import com.weiboreopen.core.WeiboRepository
import com.weiboreopen.core.WeiboResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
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
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DirectMessageBulkReadTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var workspace: AppWorkspace
    private lateinit var server: MockWebServer
    private lateinit var parent: CoroutineScope
    private val chatScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val deleteCalls = CopyOnWriteArrayList<Pair<String, String>>()
    private val writeReplies = ConcurrentLinkedQueue<() -> String>()
    private val historyReplies = ConcurrentLinkedQueue<String>()
    private val unconfirmed = listOf("{}", "[]", """{"ok":1,"data":{"result":false}}""")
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
        val source = AppSource(api, database, WeiboRepository(api, database), parent, "loopback-isolated")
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
    fun overflowMenuOmitsRefreshAndLocalBulkReadWhileKeepingSubscriptionFilters() {
        openMessages()
        compose.onNodeWithContentDescription("普通会话 未读 1 条").assertExists()
        compose.onNodeWithContentDescription("订阅会话 未读 1 条").assertExists()
        openMenu()
        compose.onNodeWithText("刷新消息").assertDoesNotExist()
        compose.onNodeWithText("私信全部已读（本机）").assertDoesNotExist()
        compose.onNodeWithText("隐藏订阅号").assertExists().performClick()
        compose.onNodeWithText("订阅会话").assertDoesNotExist()
        openMenu()
        compose.onNodeWithText("显示订阅号").assertExists().performClick()
        compose.onNodeWithText("订阅会话").assertExists()
    }

    @Test
    fun longPressingThreadDeletesConversationAndClearsHistoryCacheAfterConfirmation() {
        openMessages()
        seedChat()
        assertTrue(cachedRows().second != null)
        compose.onNodeWithText("普通会话").performTouchInput { longClick() }
        compose.onNodeWithText("删除会话").performClick()
        compose.onNodeWithText("删除私信会话？").assertExists()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("普通会话").assertExists()
        assertTrue(deleteCalls.isEmpty())

        compose.onNodeWithText("普通会话").performTouchInput { longClick() }
        compose.onNodeWithText("删除会话").performClick()
        compose.onNodeWithText("删除会话").performClick()

        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("普通会话")).fetchSemanticsNodes().isEmpty()
        }
        awaitNotice("私信会话已删除")
        compose.onNodeWithText("订阅会话").assertExists()
        assertEquals(listOf("/ajax/direct_messages/destroy_batch" to """{"uid":"a"}"""), deleteCalls.toList())
        assertNull(runBlocking { workspace.repository.cachedDirectMessageHistory("a") })
    }

    @Test
    fun chatScreenDeletesSingleMessageAndConversationWithConfirmation() {
        var backed = false
        openChat { backed = true }
        confirmMessageDelete()

        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("普通消息101")).fetchSemanticsNodes().isEmpty()
        }
        assertEquals(listOf("/ajax/direct_messages/destroy" to """{"id":"101"}"""), deleteCalls.toList())
        compose.onNodeWithText("更早消息100").assertExists()
        awaitNotice("私信已删除")
        assertEquals(listOf("100"), cachedMessageIds())

        confirmChatDelete()

        compose.waitUntil(5_000) { backed }
        assertEquals(
            listOf(
                "/ajax/direct_messages/destroy" to """{"id":"101"}""",
                "/ajax/direct_messages/destroy_batch" to """{"uid":"a"}""",
            ),
            deleteCalls.toList(),
        )
        assertNull(runBlocking { workspace.repository.cachedDirectMessageHistory("a") })
    }

    @Test
    fun unconfirmedChatDeletesKeepMessagesAndConversationUntilRetrySucceeds() {
        val owner = workspace.messagePage
        owner.ensureLoaded()
        var backed = false
        openChat { backed = true }
        compose.waitUntil(5_000) {
            val items = owner.state.threads.items
            items.isNotEmpty() && cachedRows().second != null
        }
        val original = cachedRows()
        val threads = owner.state.threads.items
        assertTrue(original.first != null)
        assertTrue(threads.any { it.peer.id == "a" })
        for (receipt in unconfirmed) {
            for (delete in listOf(::confirmMessageDelete, ::confirmChatDelete)) {
                writeReplies.add { receipt }
                delete()
                awaitUnconfirmedNotice()
                compose.onNodeWithText("普通消息101").assertExists()
                compose.onNodeWithText("更早消息100").assertExists()
                assertFalse(backed)
                assertEquals(threads, owner.state.threads.items)
                assertEquals(original, cachedRows())
            }
        }
        confirmMessageDelete()
        awaitNotice("私信已删除")
        compose.onNodeWithText("普通消息101").assertDoesNotExist()
        val remaining = runBlocking { workspace.repository.cachedDirectMessageHistory("a") }
        assertEquals(listOf("100"), remaining?.map { it.id })
        compose.waitUntil(5_000) {
            val cached = runBlocking { workspace.repository.cachedDirectMessageThreads() }
            cached?.singleOrNull { it.peer.id == "a" }?.lastMessageId == "100"
        }
        assertFalse(backed)
        confirmChatDelete()
        compose.waitUntil(5_000) { backed }
        assertNull(runBlocking { workspace.repository.cachedDirectMessageHistory("a") })
        val afterDelete = owner.state.threads.items
        assertTrue(afterDelete.none { it.peer.id == "a" })
        awaitOnlyOtherThreadCached()
    }

    @Test
    fun threadListRetainsCacheOnUnconfirmedDeletesAndDeduplicatesInFlightRequests() {
        openMessages()
        seedChat()
        val original = cachedRows()
        assertTrue(original.first != null && original.second != null)
        val owner = workspace.messagePage
        val threads = owner.state.threads.items
        val thread = threads.single { it.peer.id == "a" }
        val action = MessagesAction.DeleteThread(thread)
        for (receipt in unconfirmed) {
            writeReplies.add { receipt }
            compose.runOnIdle { owner.perform(action) }
            awaitUnconfirmedNotice()
            compose.onNodeWithText("普通会话").assertExists()
            assertTrue(thread in owner.state.threads.items)
            assertEquals(original, cachedRows())
        }
        val gate = RequestGate()
        writeReplies.add { gate.hold(confirmed) }
        try {
            compose.runOnIdle { owner.perform(action) }
            gate.awaitEntry()
            compose.runOnIdle { owner.perform(action) }
        } finally {
            gate.release()
        }
        awaitNotice("私信会话已删除")
        compose.onNodeWithText("普通会话").assertDoesNotExist()
        assertEquals(unconfirmed.size + 1, deleteCalls.size)
        awaitOnlyOtherThreadCached()
        assertNull(runBlocking { workspace.repository.cachedDirectMessageHistory("a") })
    }

    @Test
    fun lateThreadRefreshCannotRestoreDeletedConversation() {
        val cached = runBlocking { workspace.repository.directMessageThreads() as WeiboResult.Success }
        runBlocking { workspace.repository.saveCachedDirectMessageThreads(cached.value) }
        val reads = DelayedReads(workspace.repository)
        val owner = workspace.messagePage
        owner.prewarmCache()
        val refresh = chatScope.launch { owner.loadThreads(reads) }
        try {
            compose.waitUntil(TIMEOUT_MS) { reads.entered.isCompleted && owner.threadItems.isNotEmpty() }
            val thread = owner.threadItems.single { it.peer.id == "a" }
            owner.perform(MessagesAction.DeleteThread(thread))
            awaitNotice("私信会话已删除")
        } finally {
            reads.release.complete(Unit)
        }
        compose.waitUntil(TIMEOUT_MS) { refresh.isCompleted }
        assertFalse(refresh.isCancelled)
        assertFalse(owner.state.threads.loading)
        assertEquals(listOf("b"), owner.threadItems.map { it.peer.id })
        awaitOnlyOtherThreadCached()
    }

    @Test
    fun lateHistoryCannotRestoreDeletedMessage() {
        val chat =
            deleteDuringHistoryRead { controller ->
                compose.runOnIdle { controller.deleteMessage(controller.messages.last()) }
                awaitNotice("私信已删除")
            }
        assertEquals(listOf("100"), chat.messages.map { it.id })
        assertEquals(listOf("100"), cachedMessageIds())
    }

    @Test
    fun threadListDeletionAlsoInvalidatesHistoryAlreadyReturningToChat() {
        openMessages()
        val owner = workspace.messagePage
        val chat =
            deleteDuringHistoryRead {
                owner.perform(MessagesAction.DeleteThread(owner.threadItems.single { it.peer.id == "a" }))
                awaitNotice("私信会话已删除")
            }
        assertTrue(chat.messages.isEmpty())
        assertNull(cachedRows().second)
        awaitOnlyOtherThreadCached()
    }

    private fun deleteDuringHistoryRead(
        source: WeiboMessages = workspace.repository,
        delete: (DirectChatController) -> Unit,
    ): DirectChatController {
        seedChat(source)
        val reads = DelayedReads(source)
        val chat = DirectChatController(workspace, "a", chatScope, reads)
        val initial = chatScope.launch { chat.loadInitial() }
        try {
            compose.waitUntil(TIMEOUT_MS) {
                shadowOf(Looper.getMainLooper()).idle()
                reads.entered.isCompleted && chat.messages.isNotEmpty()
            }
            delete(chat)
        } finally {
            reads.release.complete(Unit)
        }
        compose.waitUntil(TIMEOUT_MS) { initial.isCompleted }
        assertFalse(initial.isCancelled)
        assertFalse(chat.loading)
        return chat
    }

    @Test
    fun chatAndListShareDeleteGuardAndLeavingChatKeepsRoomConsistent() {
        openMessages()
        seedChat()
        val owner = workspace.messagePage
        val thread = owner.threadItems.single { it.peer.id == "a" }
        val chat = DirectChatController(workspace, "a", chatScope)
        val exited = CountDownLatch(1)
        val gate = RequestGate()
        writeReplies.add { gate.hold(confirmed) }
        try {
            compose.runOnIdle {
                chat.deleteThread {
                    chatScope.cancel()
                    exited.countDown()
                }
            }
            gate.awaitEntry()
            compose.runOnIdle { owner.perform(MessagesAction.DeleteThread(thread)) }
        } finally {
            gate.release()
        }
        compose.waitUntil(TIMEOUT_MS) { exited.count == 0L }
        assertEquals(1, deleteCalls.size)
        awaitOnlyOtherThreadCached()
        assertNull(cachedRows().second)
        assertEquals(listOf("b"), owner.threadItems.map { it.peer.id })
    }

    @Test
    fun rebuiltMessagePageSharesDeleteGuardAndRejectsLateChatHistory() {
        openMessages()
        val old = workspace.messagePage
        val action = MessagesAction.DeleteThread(old.threadItems.single { it.peer.id == "a" })
        val gate = RequestGate()
        writeReplies.add { gate.hold(confirmed) }
        try {
            old.perform(action)
            gate.awaitEntry()
            workspace.closeMessagePage()
            val rebuilt = workspace.messagePage
            assertTrue(old !== rebuilt)
            rebuilt.prewarmCache()
            compose.waitUntil(TIMEOUT_MS) { rebuilt.threadItems.any { it.peer.id == "a" } }
            assertFalse(rebuilt.tryBeginThreadDelete("a"))
            rebuilt.perform(action)
            // The original transport serializes requests while the delete response is held.
            val reader = WeiboAjaxClient(server.url("/").toString(), allowLoopback = true)
            val chat =
                deleteDuringHistoryRead(WeiboRepository(reader, workspace.source.database)) { controller ->
                    assertEquals(listOf("100", "101"), controller.messages.map { it.id })
                    gate.release()
                    awaitNotice("私信会话已删除")
                    assertNull(cachedRows().second)
                    assertEquals(listOf("b"), rebuilt.threadItems.map { it.peer.id })
                }
            assertTrue(chat.messages.isEmpty())
            assertNull(cachedRows().second)
            awaitOnlyOtherThreadCached()
            assertEquals(listOf("b"), rebuilt.threadItems.map { it.peer.id })
            assertEquals(1, deleteCalls.size)
        } finally {
            gate.release()
        }
    }

    @Test
    fun oldDeleteMergesWithReopenedHistoryAndCannotResurrectOnNextDelete() {
        withPendingDeleteAcrossReopen { gate ->
            val reader = WeiboAjaxClient(server.url("/").toString(), allowLoopback = true)
            val independent = WeiboRepository(reader, workspace.source.database)
            historyReplies.add(historyBody("100", "101", "102"))
            val reopened = DirectChatController(workspace, "a", chatScope, independent)
            loadChat(reopened)
            assertHistory(reopened, "100", "101", "102")
            gate.release()
            awaitNotice("私信已删除")
            assertHistory(reopened, "100", "102")

            compose.runOnIdle { reopened.deleteMessage(reopened.messages.first()) }
            compose.waitUntil(TIMEOUT_MS) { reopened.messages.map { entry -> entry.id } == listOf("102") }
            assertHistory(reopened, "102")
            assertEquals(listOf("""{"id":"101"}""", """{"id":"100"}"""), deleteCalls.map { call -> call.second })
        }
    }

    @Test
    fun serializedHistoryAfterDeleteAcceptsFreshMessages() {
        assertSerializedHistory(historyBody("100", "102"), "100", "102")
    }

    @Test
    fun serializedHistoryAfterDeleteRejectsSnapshotContainingDeletedMessage() {
        assertSerializedHistory(historyBody("100", "101"), "100")
    }

    private fun assertSerializedHistory(
        response: String,
        vararg expected: String,
    ) {
        withPendingDeleteAcrossReopen { gate ->
            historyReplies.add(response)
            val reads = DelayedReads(workspace.repository)
            val reopened = DirectChatController(workspace, "a", chatScope, reads)
            val initial = chatScope.launch { reopened.loadInitial() }
            try {
                compose.waitUntil(TIMEOUT_MS) {
                    shadowOf(Looper.getMainLooper()).idle()
                    reads.started.isCompleted && reopened.messages.isNotEmpty()
                }
                assertHistory(reopened, "100", "101")
                assertFalse(reads.entered.isCompleted)
                gate.release()
                awaitNotice("私信已删除")
                compose.waitUntil(TIMEOUT_MS) { reads.entered.isCompleted }
                assertHistory(reopened, "100")
            } finally {
                reads.release.complete(Unit)
            }
            compose.waitUntil(TIMEOUT_MS) { initial.isCompleted }
            assertFalse(initial.isCancelled)
            assertFalse(reopened.loading)
            assertHistory(reopened, *expected)
        }
    }

    private fun withPendingDeleteAcrossReopen(checkReopened: (RequestGate) -> Unit) {
        val page = workspace.messagePage
        val oldScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val gate = RequestGate()
        try {
            val old = DirectChatController(workspace, "a", oldScope)
            loadChat(old)
            assertHistory(old, "100", "101")
            writeReplies.add { gate.hold(confirmed) }
            compose.runOnIdle { old.deleteMessage(old.messages.last()) }
            gate.awaitEntry()
            oldScope.cancel()
            workspace.closeMessagePage()
            assertTrue(page !== workspace.messagePage)
            checkReopened(gate)
        } finally {
            oldScope.cancel()
            gate.release()
        }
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
        assertEquals(ids.toList(), cachedMessageIds())
        assertEquals(ids.toList(), chat.messages.map { it.id })
    }

    @Test
    fun parallelThreadDeletesPersistTheLatestList() {
        openMessages()
        val owner = workspace.messagePage
        val actions = owner.threadItems.map { MessagesAction.DeleteThread(it) }
        val gate = RequestGate()
        writeReplies.add { gate.hold(confirmed) }
        try {
            owner.perform(actions.first())
            gate.awaitEntry()
            owner.perform(actions.last())
        } finally {
            gate.release()
        }
        compose.waitUntil(TIMEOUT_MS) {
            owner.threadItems.isEmpty() &&
                runBlocking { workspace.repository.cachedDirectMessageThreads()?.isEmpty() == true }
        }
        assertEquals(actions.size, deleteCalls.size)
    }

    @Test
    fun conflictingPublishReceiptsKeepTheRoomDraftUntilConfirmation() =
        runBlocking {
            val repository = workspace.repository
            val text = "合成草稿"
            val images = listOf("content://fixture/a")
            val saved = DraftPost("keep-draft", DraftMode.Publish, text = text, imageUris = images)
            repository.saveDraft(saved)
            val failures =
                listOf(
                    """{"ok":1,"data":{"ok":0}}""",
                    """{"ok":1,"data":{"result":{"ok":0,"errno":12}}}""",
                    """{"ok":1,"data":{"result":{"success":false}}}""",
                    """{"ok":1,"data":{"status":{"id":"42","result":{"success":false}}}}""",
                    """{"ok":1,"data":{"comment":{"id":"42","result":{"success":false}}}}""",
                    """{"ok":1,"data":{"mblog":{"id":"42","result":{"success":false}}}}""",
                    """{"ok":1,"data":{"result":{"result":{"result":{"result":{"result":{"ok":0}}}}}}}""",
                    """{"ok":1,"data":{"status":{"id":"42",""" +
                        """"result":{"result":{"result":{"result":{"result":{"result":{"ok":0}}}}}}}}}""",
                    """{"ok":1,"comment":{"id":42,"ok":0},"data":{}}""",
                    """{"ok":1,"data":{"success":false}}""",
                    """{"data":{"comment":{"id":42,"errno":12}}}""",
                    """{"ok":1,"data":{"comment":{"id":42,"ok":0}}}""",
                    """{"ok":1,"data":{"status":{"id":42,"ok":0}}}""",
                    """{"ok":1,"data":{"mblog":{"id":42,"error":"denied"}}}""",
                    """{"ok":1,"data":{"error":{"code":12}}}""",
                )
            for (receipt in failures) {
                writeReplies.add { receipt }
                val result = repository.publishStatus(text, draftId = "keep-draft")
                assertFalse(result.success)
                val draft = repository.observeDrafts().first().single()
                assertEquals(saved.copy(updatedAtMs = draft.updatedAtMs), draft)
            }
            assertTrue(repository.publishStatus(text, draftId = "keep-draft").success)
            assertTrue(repository.observeDrafts().first().isEmpty())
        }

    private val MessagesStateOwner.threadItems get() = state.threads.items

    private fun seedChat(source: WeiboMessages = workspace.repository) {
        runBlocking {
            val history = source.directMessageHistory("a") as WeiboResult.Success
            workspace.repository.saveCachedDirectMessageHistory("a", history.value)
        }
    }

    private fun cachedMessageIds() = runBlocking { workspace.repository.cachedDirectMessageHistory("a")?.map { it.id } }

    private fun awaitOnlyOtherThreadCached() {
        compose.waitUntil(5_000) {
            val cached = runBlocking { workspace.repository.cachedDirectMessageThreads() }
            cached?.singleOrNull()?.peer?.id == "b"
        }
    }

    private fun cachedRows() =
        runBlocking {
            val cache = workspace.source.database.messageCache()
            cache.read("dm:threads") to cache.read("dm:chat:a")
        }

    private fun awaitUnconfirmedNotice() {
        awaitNotice("删除结果待确认，请刷新查看")
        compose.runOnIdle { workspace.snackbar.currentSnackbarData?.dismiss() }
        compose.waitUntil(5_000) { workspace.snackbar.currentSnackbarData == null }
    }

    private fun awaitNotice(expected: String) {
        compose.waitUntil(5_000) { workspace.snackbar.currentSnackbarData != null }
        val notice = requireNotNull(workspace.snackbar.currentSnackbarData)
        assertEquals(expected, notice.visuals.message)
    }

    private fun openChat(back: () -> Unit) {
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    DirectChatPane(Author("a", "普通会话", null), back)
                }
            }
        }
        awaitText("普通消息101")
    }

    private fun confirmMessageDelete() {
        compose.onNodeWithText("普通消息101").performTouchInput { longClick() }
        compose.onNodeWithText("复制").assertExists()
        compose.onNodeWithText("删除消息").performClick()
        compose.onNodeWithText("删除这条私信？").assertExists()
        compose.onNodeWithText("删除").performClick()
    }

    private fun confirmChatDelete() {
        openMenu()
        compose.onNodeWithText("删除会话").performClick()
        compose.onNodeWithText("删除私信会话？").assertExists()
        compose.onNodeWithText("删除会话").performClick()
    }

    private fun openMessages() {
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) { MessagesPane(canFetch = true) }
            }
        }
        awaitText("普通消息101")
        compose.waitUntil(TIMEOUT_MS) { cachedRows().first != null }
    }

    private fun openMenu() = compose.onNodeWithContentDescription("更多").performClick()

    private fun awaitText(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun respond(request: RecordedRequest): MockResponse {
        val path = request.requestUrl?.encodedPath.orEmpty()
        val body = request.body.readUtf8()
        return when (path) {
            "/ajax/message/unread" ->
                MockResponse().setBody("""{"ok":1,"data":{"mentions":1,"comments":2,"likes":3,"dm":2}}""")
            "/ajax/direct_messages/contacts" ->
                MockResponse().setBody(
                    """{"ok":1,"data":[${thread("a", "普通会话", "普通消息101", 101, false)},
                        ${thread("b", "订阅会话", "订阅消息", 201, true)}]}""",
                )
            "/ajax/direct_messages/conversation" ->
                historyReplies.poll()?.let { MockResponse().setBody(it) } ?: MockResponse().setBody(
                    """{"ok":1,"data":{"messages":[
                        {"id":"100","text":"更早消息100","sender_id":"a","from_self":false,
                         "created_at":"Mon Nov 23 09:10:00 +0800 2026"},
                        {"id":"101","text":"普通消息101","sender_id":"self","from_self":true,
                         "created_at":"Mon Nov 23 09:20:00 +0800 2026"}]}}""",
                )
            "/ajax/statuses/update" -> nextWriteResponse()
            "/ajax/direct_messages/destroy",
            "/ajax/direct_messages/destroy_batch",
            -> {
                deleteCalls.add(path to body)
                nextWriteResponse()
            }
            else -> MockResponse().setResponseCode(404)
        }
    }

    private fun historyBody(vararg ids: String): String {
        val messages = ids.joinToString(",") { """{"id":"$it","text":"消息$it","sender_id":"a"}""" }
        return """{"ok":1,"data":{"messages":[$messages]}}"""
    }

    private fun nextWriteResponse() = MockResponse().setBody(writeReplies.poll()?.invoke() ?: confirmed)

    private class DelayedReads(
        private val source: WeiboMessages,
    ) : WeiboMessages by source {
        val started = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        override suspend fun directMessageThreads() =
            hold(source.directMessageThreads().also { assertTrue(it is WeiboResult.Success) })

        override suspend fun directMessageHistory(
            peerUid: String,
            cursor: String?,
        ): WeiboResult<List<DirectMessageEntry>> {
            started.complete(Unit)
            return hold(source.directMessageHistory(peerUid, cursor).also { assertTrue(it is WeiboResult.Success) })
        }

        private suspend fun <T> hold(response: T): T {
            entered.complete(Unit)
            release.await()
            return response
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

    private fun thread(
        uid: String,
        name: String,
        text: String,
        id: Int,
        subscription: Boolean,
    ): String =
        """{"user":{"id":"$uid","screen_name":"$name"},"unread_count":1,"is_subscription":$subscription,
            "last_message":{"id":"$id","text":"$text","sender_id":"$uid",
            "created_at":"Mon Nov 23 09:20:00 +0800 2026"}}"""
}
