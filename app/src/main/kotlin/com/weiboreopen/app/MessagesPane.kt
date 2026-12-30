package com.weiboreopen.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.weiboreopen.app.design.WeiboEmptyState
import com.weiboreopen.app.ui.messages.DirectMessageChatScreen
import com.weiboreopen.app.ui.messages.MessageListState
import com.weiboreopen.app.ui.messages.MessagesAction
import com.weiboreopen.app.ui.messages.MessagesScreen
import com.weiboreopen.app.ui.messages.MessagesUiState
import com.weiboreopen.core.ApiResult
import com.weiboreopen.core.Author
import com.weiboreopen.core.DirectMessageEntry
import com.weiboreopen.core.DirectMessageThread
import com.weiboreopen.core.FailureStage
import com.weiboreopen.core.MessageCategory
import com.weiboreopen.core.NotificationItem
import com.weiboreopen.core.NotificationPage
import com.weiboreopen.core.WeiboMessages
import com.weiboreopen.core.WeiboResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

@Composable
internal fun MessagesPane(
    canFetch: Boolean,
    retapTick: FeedRetap = FeedRetap(),
) {
    val app = LocalAppWorkspace.current
    val prefs by app.model.readerPreferences.collectAsState()
    if (canFetch) {
        val owner = remember(app) { app.messagePage }
        if (LocalHomePageActive.current) LaunchedEffect(owner) { owner.ensureLoaded() }
        val uiState =
            owner.state.copy(
                unread = app.unreadSummary,
                unreadBadges = prefs.feedReading.unreadBadges,
                mutedStatusIds = app.messageFilter.ids,
                threads = owner.state.threads.copy(items = app.displayMessageThreads(owner.state.threads.items)),
                hideSubscriptionThreads = prefs.hideSubscriptionMessages,
            )
        key(app) {
            MessagesScreen(
                state = uiState,
                onAction = owner::perform,
                retapSequence = retapTick.sequence,
                retapRefresh = retapTick.refresh,
            )
        }
    } else {
        androidx.compose.foundation.layout.Column {
            HomeHeader("消息")
            WeiboEmptyState("登录后可以查看评论、@我的微博、赞和私信")
        }
    }
}

internal fun messageExternalUrl(action: MessagesAction): String? =
    when (action) {
        MessagesAction.OpenDirectMessageWeb -> "https://weibo.com/messages"
        else -> null
    }

// A list deletion can invalidate an in-flight read in a different chat controller.
internal class MessageHistoryCache(
    private val mutex: Mutex,
) {
    private class PeerHistory {
        var revision = 0L
        var threadDeleteRevision = 0L
        var sendRevision = 0L
        val deletedMessages = mutableSetOf<String>()
    }

    private val peers = mutableMapOf<String, PeerHistory>()

    // Reads and commits use the same mutex as Room hydration and history updates.
    fun revision(peerUid: String): Long = peers[peerUid]?.revision ?: 0L

    fun hasThreadDeleteSince(
        peerUid: String,
        sinceRevision: Long,
    ): Boolean = (peers[peerUid]?.threadDeleteRevision ?: 0L) > sinceRevision

    fun hasSendSince(
        peerUid: String,
        sinceRevision: Long,
    ): Boolean = (peers[peerUid]?.sendRevision ?: 0L) > sinceRevision

    fun deletedMessages(peerUid: String): Set<String> = peers[peerUid]?.deletedMessages?.toSet().orEmpty()

    fun recordSend(peerUid: String): Long {
        val peer = peers.getOrPut(peerUid) { PeerHistory() }
        peer.revision++
        peer.sendRevision = peer.revision
        return peer.revision
    }

    suspend fun commitThreadDeleted(
        peerUid: String,
        write: suspend () -> Unit,
    ) = mutex.withLock {
        write()
        val peer = peers.getOrPut(peerUid) { PeerHistory() }
        peer.revision++
        peer.threadDeleteRevision = peer.revision
        peer.deletedMessages.clear()
    }

    suspend fun commitMessageDeleted(
        peerUid: String,
        messageId: String,
        write: suspend () -> Unit,
    ) = mutex.withLock {
        write()
        val peer = peers.getOrPut(peerUid) { PeerHistory() }
        peer.revision++
        peer.deletedMessages.add(messageId)
    }
}

// Deletions run on the account scope and can outlive any individual message page.
internal class MessageMutationCoordinator {
    private val deletingThreadPeers = ConcurrentHashMap.newKeySet<String>()
    private val chats = ConcurrentHashMap<String, CopyOnWriteArrayList<DirectChatController>>()
    val cacheMutex = Mutex()
    val historyCache = MessageHistoryCache(cacheMutex)
    private var threadsMutationVersion = 0L

    fun tryBeginThreadDelete(peerId: String): Boolean = deletingThreadPeers.add(peerId)

    fun endThreadDelete(peerId: String) {
        deletingThreadPeers.remove(peerId)
    }

    fun registerChat(
        peerUid: String,
        chat: DirectChatController,
    ) {
        chats.compute(peerUid) { _, current ->
            (current ?: CopyOnWriteArrayList()).also { it.add(chat) }
        }
    }

    fun unregisterChat(
        peerUid: String,
        chat: DirectChatController,
    ) {
        chats.computeIfPresent(peerUid) { _, current ->
            current.remove(chat)
            current.takeIf { it.isNotEmpty() }
        }
    }

    // Called under cacheMutex after persisting a fresh history snapshot.
    fun notifyHistoryUpdated(
        peerUid: String,
        source: DirectChatController,
        updated: List<DirectMessageEntry>,
    ) {
        chats[peerUid]?.forEach { chat ->
            if (chat !== source) chat.onExternalHistoryUpdated(updated)
        }
    }

    // Read and advance only while holding cacheMutex, including inside history commits.
    fun threadsVersion(): Long = threadsMutationVersion

    fun bumpThreadsVersion() {
        threadsMutationVersion++
    }

    suspend fun commitThreadDeleted(
        app: AppWorkspace,
        peerUid: String,
    ) = withContext(NonCancellable) {
        historyCache.commitThreadDeleted(peerUid) {
            app.repository.deleteCachedDirectMessageHistory(peerUid)
            mutateThreads(app) { threads -> threads.filterNot { it.peer.id == peerUid } }
            chats[peerUid]?.forEach { it.onExternalThreadDeleted() }
        }
        app.refreshUnread()
    }

    suspend fun commitMessageDeleted(
        app: AppWorkspace,
        peerUid: String,
        messageId: String,
        fallbackMessages: List<DirectMessageEntry>,
    ) = withContext(NonCancellable) {
        historyCache.commitMessageDeleted(peerUid, messageId) {
            val base = app.repository.cachedDirectMessageHistory(peerUid) ?: fallbackMessages
            val remaining = base.filterNot { it.id == messageId }
            app.repository.saveCachedDirectMessageHistory(peerUid, remaining)
            app.acknowledgeMessageThread(peerUid, remaining)
            val last = remaining.lastOrNull()
            mutateThreads(app) { threads ->
                threads.map { thread ->
                    if (thread.peer.id != peerUid) {
                        thread
                    } else {
                        thread.copy(
                            lastText = last?.text.orEmpty(),
                            lastMessageId = last?.id,
                            updatedAt = last?.createdAt ?: thread.updatedAt,
                        )
                    }
                }
            }
            chats[peerUid]?.forEach { it.onExternalMessageDeleted(remaining) }
        }
    }

    private suspend fun mutateThreads(
        app: AppWorkspace,
        transform: (List<DirectMessageThread>) -> List<DirectMessageThread>,
    ) {
        bumpThreadsVersion()
        val snapshot =
            app.activeMessagePageOrNull()?.threadsForMutation ?: app.repository.cachedDirectMessageThreads() ?: return
        val updated = transform(snapshot)
        app.repository.saveCachedDirectMessageThreads(updated)
        app.observeMessageThreads(updated)
        app.activeMessagePageOrNull()?.applyThreadMutation(updated)
    }
}

internal class MessagesStateOwner(
    private val app: AppWorkspace,
    private val scope: CoroutineScope,
) {
    var state by mutableStateOf(MessagesUiState())
        private set
    private val stateLock = Any()
    private val mutations = app.source.messageMutations
    private val notificationLoads = MessageCategory.entries.associateWith { LoadSlot() }
    private val cursors = mutableMapOf<MessageCategory, String?>()
    private val loaded = mutableSetOf<MessageCategory>()
    private val failedAppend = mutableMapOf<MessageCategory, Boolean>()
    private val attempted = mutableSetOf<MessageCategory>()
    private var cacheJob: Job? = null
    private var pendingStatus: Job? = null

    fun prewarmCache() {
        if (cacheJob == null) cacheJob = scope.launch(Dispatchers.IO) { hydrateCache() }
    }

    fun ensureLoaded() {
        val category = state.activeCategory
        if (category in attempted) return
        prewarmCache()
        val overview = category == MessageCategory.DirectMessages
        if (overview && state.threads.items.isEmpty()) updateState { it.copy(initializingOverview = true) }
        scope.launch {
            try {
                cacheJob?.join()
                if (state.activeCategory != category || !attempted.add(category)) return@launch
                val empty =
                    if (overview) state.threads.items.isEmpty() else state.rawNotifications(category).items.isEmpty()
                if (empty) loadCategory(category, append = false, onlyIfUnloaded = true)
            } finally {
                if (overview) updateState { it.copy(initializingOverview = false) }
            }
        }
    }

    private suspend fun hydrateCache() {
        mutations.cacheMutex.withLock {
            app.repository
                .cachedDirectMessageThreads()
                ?.takeIf { it.isNotEmpty() }
                ?.let(::applyCachedThreads)
        }
        listOf(MessageCategory.Comments, MessageCategory.Mentions, MessageCategory.Likes).forEach { category ->
            app.repository.cachedNotifications(category)?.let { page -> applyCachedNotifications(category, page) }
        }
    }

    private fun applyCachedThreads(cached: List<DirectMessageThread>) {
        updateState { current ->
            if (MessageCategory.DirectMessages in loaded || current.threads.items.isNotEmpty()) {
                current
            } else {
                current.copy(threads = current.threads.copy(items = cached))
            }
        }
    }

    private fun applyCachedNotifications(
        category: MessageCategory,
        page: NotificationPage,
    ) {
        if (page.items.isEmpty()) return
        updateState { current ->
            val existing = current.rawNotifications(category)
            if (category in loaded || existing.items.isNotEmpty()) {
                current
            } else {
                cursors[category] = page.nextCursor
                current.withNotifications(
                    category,
                    existing.copy(items = page.items, hasMore = page.nextCursor != null),
                )
            }
        }
    }

    fun close() = scope.cancel()

    fun resetTabNavigation() {
        pendingStatus?.cancel()
        updateState {
            it.copy(
                activeCategory = MessageCategory.DirectMessages,
                showMutedMessages = false,
                subscriptionOnly = false,
            )
        }
    }

    fun exitMutedMode() {
        updateState { it.copy(showMutedMessages = false) }
    }

    fun perform(action: MessagesAction) {
        when (action) {
            is MessagesAction.SelectCategory -> {
                pendingStatus?.cancel()
                updateState { it.copy(activeCategory = action.category) }
                ensureLoaded()
            }
            is MessagesAction.Refresh -> refresh(action.category)
            is MessagesAction.Retry ->
                scope.launch {
                    failedAppend[action.category]?.let { append -> loadCategory(action.category, append) }
                }
            is MessagesAction.LoadMore -> scope.launch { loadCategory(action.category, append = true) }
            MessagesAction.OpenDirectMessageWeb -> app.openLink(requireNotNull(messageExternalUrl(action)))
            is MessagesAction.OpenStatus -> openStatus(action.id)
            is MessagesAction.OpenUser -> if (action.uid.isNotBlank()) navigateNow(AppPage.Profile(action.uid))
            is MessagesAction.OpenThread -> openThread(action.thread)
            is MessagesAction.DeleteThread -> deleteThread(action.thread)
            MessagesAction.MarkAllRead -> {
                app.acknowledgeMessages()
                app.notice("本机消息已标为已读")
            }
            else -> performFilter(action)
        }
    }

    private fun refresh(category: MessageCategory) {
        attempted.add(category)
        if (category == MessageCategory.DirectMessages) app.invalidateDirectMessageObservation()
        scope.launch {
            app.refreshUnread()
            loadCategory(category, append = false)
        }
    }

    fun tryBeginThreadDelete(peerId: String): Boolean = mutations.tryBeginThreadDelete(peerId)

    fun endThreadDelete(peerId: String) = mutations.endThreadDelete(peerId)

    private fun deleteThread(thread: DirectMessageThread) {
        val peerId = thread.peer.id
        if (!tryBeginThreadDelete(peerId)) return
        app.source.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val result = app.repository.deleteDirectMessageThread(peerId)
                if (result.success) {
                    mutations.commitThreadDeleted(app, peerId)
                    app.notice("私信会话已删除")
                } else {
                    app.notice(result.userFailureMessage("删除私信会话失败，请重试"))
                }
            } finally {
                endThreadDelete(peerId)
            }
        }
    }

    val threadsForMutation: List<DirectMessageThread>?
        get() = state.threads.items.takeIf { it.isNotEmpty() || MessageCategory.DirectMessages in loaded }

    fun applyThreadMutation(updated: List<DirectMessageThread>) {
        updateState { it.copy(threads = it.threads.copy(items = updated)) }
    }

    private suspend fun persistThreads() {
        val latest = state.threads.items
        app.observeMessageThreads(latest)
        app.repository.saveCachedDirectMessageThreads(latest)
    }

    private fun performFilter(action: MessagesAction) {
        when (action) {
            is MessagesAction.ToggleHideSubscriptions -> {
                updateState { it.copy(subscriptionOnly = false) }
                app.model.updateReaderPreferences { it.copy(hideSubscriptionMessages = action.enabled) }
            }
            MessagesAction.ToggleSubscriptionOnly -> updateState { it.copy(subscriptionOnly = !it.subscriptionOnly) }
            MessagesAction.ToggleShowMuted -> updateState { it.copy(showMutedMessages = !it.showMutedMessages) }
            is MessagesAction.RestoreMutedStatus -> {
                if (action.id in app.messageFilter.ids) app.messageFilter.toggle(action.id)
            }
            else -> Unit
        }
    }

    private fun openThread(thread: DirectMessageThread) {
        val rawThread = state.threads.items.firstOrNull { it.peer.id == thread.peer.id } ?: thread
        navigateNow(AppPage.DirectChat(thread.peer, rawThread))
    }

    private fun navigateNow(page: AppPage) {
        pendingStatus?.cancel()
        app.navigate(page)
    }

    private fun openStatus(id: String) {
        if (id.isBlank()) return
        pendingStatus?.cancel()
        pendingStatus =
            scope.launch {
                val result = app.repository.detail(id)
                ensureActive()
                when (result) {
                    is WeiboResult.Success -> app.navigate(AppPage.Detail(result.value))
                    is WeiboResult.Failure -> app.notice(result.result.userFailureMessage("暂时无法打开原微博"))
                }
            }
    }

    private suspend fun loadCategory(
        category: MessageCategory,
        append: Boolean,
        onlyIfUnloaded: Boolean = false,
    ) {
        if (onlyIfUnloaded && category in loaded) return
        if (category == MessageCategory.DirectMessages) {
            loadThreads()
            return
        }
        val current = state.rawNotifications(category)
        val cursor = cursors[category].takeIf { append }
        if (!current.loading && (!append || cursor != null)) {
            fetchNotifications(category, current, cursor, append)
        }
    }

    private suspend fun fetchNotifications(
        category: MessageCategory,
        current: MessageListState<NotificationItem>,
        cursor: String?,
        append: Boolean,
    ) {
        failedAppend.remove(category)
        updateState { latest ->
            latest.withNotifications(
                category,
                latest.rawNotifications(category).copy(loading = true, appending = append, error = null),
            )
        }
        notificationLoads.getValue(category).run(
            fetch = {
                when (val result = app.repository.notifications(category, cursor)) {
                    is WeiboResult.Success -> {
                        val next = result.value.nextCursor?.takeUnless { it == cursor }
                        val items = result.value.items
                        val merged = if (append) (current.items + items).distinctBy(NotificationItem::id) else items
                        val page = NotificationPage(merged, next)
                        app.repository.saveCachedNotifications(category, page)
                        WeiboResult.Success(page)
                    }
                    is WeiboResult.Failure -> result
                }
            },
            finish = {
                val latest = state.rawNotifications(category)
                if (latest.loading) updateNotifications(category, latest.copy(loading = false, appending = false))
            },
        ) { result ->
            when (result) {
                is WeiboResult.Success -> {
                    val page = result.value
                    loaded += category
                    cursors[category] = page.nextCursor
                    val updated = MessageListState(items = page.items, hasMore = page.nextCursor != null)
                    updateNotifications(category, updated)
                }
                is WeiboResult.Failure -> {
                    val latest = state.rawNotifications(category)
                    val message = result.result.userFailureMessage("暂时无法读取消息")
                    if (!append && latest.items.isNotEmpty()) {
                        app.notice(message)
                    } else {
                        failedAppend[category] = append
                        updateNotifications(category, latest.copy(loading = false, appending = false, error = message))
                    }
                }
            }
        }
    }

    internal suspend fun loadThreads(reads: WeiboMessages = app.repository) {
        val mutationAtStart =
            mutations.cacheMutex.withLock {
                if (state.threads.loading || !state.threads.retryAllowed) return
                app.invalidateDirectMessageObservation()
                updateState { it.copy(threads = it.threads.copy(loading = true, error = null)) }
                mutations.threadsVersion()
            }
        try {
            val result = reads.directMessageThreads()
            mutations.cacheMutex.withLock {
                if (mutations.threadsVersion() != mutationAtStart) {
                    updateState { it.copy(threads = it.threads.copy(loading = false)) }
                    return
                }
                when (result) {
                    is WeiboResult.Success -> {
                        loaded += MessageCategory.DirectMessages
                        updateState { it.copy(threads = MessageListState(items = result.value)) }
                        persistThreads()
                    }
                    is WeiboResult.Failure -> {
                        val failure = result.result
                        val retry = messageReadCanRetry(failure)
                        if (!retry) loaded += MessageCategory.DirectMessages
                        reportMessageReadFailure(failure)
                        val error = messageListReadFailure(failure)
                        val updated = state.threads.copy(loading = false, error = error, retryAllowed = retry)
                        updateState { it.copy(threads = updated) }
                    }
                }
            }
        } finally {
            if (state.threads.loading) updateState { it.copy(threads = it.threads.copy(loading = false)) }
        }
    }

    private fun updateNotifications(
        category: MessageCategory,
        updated: MessageListState<NotificationItem>,
    ) {
        updateState { current -> current.withNotifications(category, updated) }
    }

    private fun MessagesUiState.withNotifications(
        category: MessageCategory,
        updated: MessageListState<NotificationItem>,
    ): MessagesUiState =
        when (category) {
            MessageCategory.Comments -> copy(comments = updated)
            MessageCategory.Mentions -> copy(mentions = updated)
            MessageCategory.Likes -> copy(likes = updated)
            MessageCategory.DirectMessages -> this
        }

    private inline fun updateState(transform: (MessagesUiState) -> MessagesUiState) {
        synchronized(stateLock) { state = transform(state) }
    }
}

internal fun messageListReadFailure(failure: ApiResult): String =
    if (failure is ApiResult.Failure && failure.status == java.net.HttpURLConnection.HTTP_NOT_FOUND) {
        "暂时无法读取私信列表，可在网页版查看。"
    } else {
        messageReadFailure(failure, "私信列表")
    }

internal fun messageReadFailure(
    failure: ApiResult,
    subject: String,
): String =
    when {
        failure is ApiResult.SessionChallenge -> "请恢复登录后再查看$subject"
        failure is ApiResult.Failure && failure.stage == FailureStage.Network -> "网络连接失败，暂时无法加载$subject"
        else -> failure.userFailureMessage("暂时无法加载$subject")
    }

internal fun messageReadCanRetry(failure: ApiResult): Boolean =
    failure is ApiResult.Failure && failure.status != java.net.HttpURLConnection.HTTP_NOT_FOUND

internal fun messageReadDiagnostic(failure: ApiResult): String {
    val stage = if (failure is ApiResult.Failure) failure.stage.name else "SessionChallenge"
    return "message_read stage=$stage status=${failure.status ?: "none"}"
}

private fun reportMessageReadFailure(failure: ApiResult) {
    if (BuildConfig.DEBUG) android.util.Log.d("WeiboRead", messageReadDiagnostic(failure))
}

@Composable
internal fun DirectChatPane(
    peer: Author,
    back: () -> Unit,
) = DirectChatPane(peer, null, back)

@Composable
internal fun DirectChatPane(
    peer: Author,
    fallbackSummary: DirectMessageThread?,
    back: () -> Unit,
) {
    val app = LocalAppWorkspace.current
    val context = LocalContext.current
    val scope = rememberSourceScope(app)
    val chat = remember(app, peer.id) { DirectChatController(app, peer.id, scope, fallbackSummary = fallbackSummary) }
    LaunchedEffect(chat) { chat.loadInitial() }
    DirectMessageChatScreen(
        peer = peer,
        messages = chat.messages,
        loading = chat.loading,
        sending = chat.sending,
        sentCount = chat.sentCount,
        error = chat.sendError,
        readError = chat.readError,
        sentRefreshFailed = chat.sentRefreshFailed,
        fallbackSummary = fallbackSummary.takeUnless { chat.threadDeleted },
        onRetry = if (chat.readRetryAllowed) chat::retry else null,
        onSend = chat::send,
        onCopyMessage = { text ->
            context.copyPlainText("私信内容", text)
            app.notice("已复制")
        },
        onOpenLink = app::openContentLink,
        emojis = rememberEmojiCatalog(app)?.entries.orEmpty(),
        onReference = { token ->
            if (token.startsWith('@')) app.openAuthor(token.drop(1)) else app.navigate(AppPage.Search(token.trim('#')))
        },
        onOpenWebMessages = { app.openLink("https://weibo.com/messages") },
        onDeleteMessage = chat::deleteMessage,
        onDeleteThread = { chat.deleteThread(back) },
        onBack = back,
    )
}

internal class DirectChatController(
    private val app: AppWorkspace,
    private val peerId: String,
    private val scope: CoroutineScope,
    private val reads: WeiboMessages = app.repository,
    private val fallbackSummary: DirectMessageThread? = null,
) {
    var messages by mutableStateOf(emptyList<DirectMessageEntry>())
        private set
    var loading by mutableStateOf(true)
        private set
    var sending by mutableStateOf(false)
        private set
    var sentCount by mutableStateOf(0)
        private set
    var sendError by mutableStateOf<String?>(null)
        private set
    var readError by mutableStateOf<String?>(null)
        private set
    var readRetryAllowed by mutableStateOf(true)
        private set
    var sentRefreshFailed by mutableStateOf(false)
        private set
    var threadDeleted by mutableStateOf(false)
        private set
    private var deleting = false
    private var latestReloadToken = 0L
    private val mutations = app.source.messageMutations
    private val history = mutations.historyCache

    init {
        mutations.registerChat(peerId, this)
        scope.coroutineContext[Job]?.invokeOnCompletion { mutations.unregisterChat(peerId, this) }
    }

    // Called under cacheMutex. Keep pending reads eligible to deliver newer messages.
    fun onExternalMessageDeleted(remaining: List<DirectMessageEntry>) {
        messages = remaining
    }

    fun onExternalThreadDeleted() {
        messages = emptyList()
        threadDeleted = true
        sentRefreshFailed = false
        readError = null
        loading = false
    }

    fun onExternalHistoryUpdated(updated: List<DirectMessageEntry>) {
        messages = updated
        readRetryAllowed = true
        sentRefreshFailed = false
        readError = null
    }

    suspend fun loadInitial() {
        val revision = mutations.cacheMutex.withLock { history.revision(peerId) }
        coroutineScope {
            launch(Dispatchers.Main.immediate) {
                mutations.cacheMutex.withLock {
                    if (history.revision(peerId) != revision || messages.isNotEmpty()) return@withLock
                    val cached = app.repository.cachedDirectMessageHistory(peerId)
                    if (!cached.isNullOrEmpty()) {
                        messages = cached
                        if (!loading && !sentRefreshFailed) readError = null
                    }
                }
            }
            reload(initialRevision = revision)
        }
    }

    fun retry() {
        if (loading || sending) return
        loading = true
        readError = null
        scope.launch { reload() }
    }

    fun send(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || sending) return
        sending = true
        sendError = null
        scope.launch {
            try {
                val result = app.repository.sendDirectMessage(peerId, trimmed)
                if (result.success) {
                    val postSendRevision = mutations.cacheMutex.withLock { history.recordSend(peerId) }
                    sentCount++
                    reload(afterSend = true, initialRevision = postSendRevision)
                } else {
                    sendError = result.userFailureMessage("私信发送失败，请重试")
                }
            } finally {
                sending = false
            }
        }
    }

    fun deleteMessage(entry: DirectMessageEntry) {
        if (deleting || !mutations.tryBeginThreadDelete(peerId)) return
        deleting = true
        app.source.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val result = app.repository.deleteDirectMessage(entry.id)
                if (result.success) {
                    mutations.commitMessageDeleted(app, peerId, entry.id, messages)
                    app.notice("私信已删除")
                } else {
                    app.notice(result.userFailureMessage("删除私信失败，请重试"))
                }
            } finally {
                deleting = false
                mutations.endThreadDelete(peerId)
            }
        }
    }

    fun deleteThread(onDeleted: () -> Unit) {
        if (deleting || !mutations.tryBeginThreadDelete(peerId)) return
        deleting = true
        app.source.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val result = app.repository.deleteDirectMessageThread(peerId)
                if (!result.success) {
                    app.notice(result.userFailureMessage("删除私信会话失败，请重试"))
                    return@launch
                }
                mutations.commitThreadDeleted(app, peerId)
                app.notice("私信会话已删除")
            } finally {
                deleting = false
                mutations.endThreadDelete(peerId)
            }
            if (scope.isActive) onDeleted()
        }
    }

    private suspend fun reload(
        afterSend: Boolean = false,
        initialRevision: Long? = null,
    ) {
        val (revision, token) =
            mutations.cacheMutex.withLock {
                val startRevision = initialRevision ?: history.revision(peerId)
                startRevision to ++latestReloadToken
            }
        loading = true
        readError = null
        try {
            val result = reads.directMessageHistory(peerId)
            mutations.cacheMutex.withLock {
                when {
                    token != latestReloadToken -> Unit
                    history.hasThreadDeleteSince(peerId, revision) -> onExternalThreadDeleted()
                    history.hasSendSince(peerId, revision) -> {
                        messages = app.repository.cachedDirectMessageHistory(peerId).orEmpty()
                        loading = false
                    }
                    isStaleHistory(revision, result) -> handleStaleHistory(afterSend, result)
                    else -> applyHistory(result, afterSend)
                }
            }
        } finally {
            if (token == latestReloadToken) loading = false
        }
    }

    private fun isStaleHistory(
        revision: Long,
        result: WeiboResult<List<DirectMessageEntry>>,
    ): Boolean =
        when (result) {
            is WeiboResult.Success -> {
                // Any snapshot still containing a server-confirmed deleted ID is stale, including on retries.
                val deleted = history.deletedMessages(peerId)
                result.value.any { it.id in deleted }
            }
            is WeiboResult.Failure -> history.revision(peerId) != revision
        }

    private suspend fun handleStaleHistory(
        afterSend: Boolean,
        result: WeiboResult<List<DirectMessageEntry>>,
    ) {
        messages = app.repository.cachedDirectMessageHistory(peerId).orEmpty()
        if (afterSend || sentRefreshFailed) {
            sentRefreshFailed = true
            readRetryAllowed = if (result is WeiboResult.Failure) messageReadCanRetry(result.result) else true
            readError =
                when (result) {
                    is WeiboResult.Failure -> {
                        reportMessageReadFailure(result.result)
                        messageReadFailure(result.result, "私信记录")
                    }
                    is WeiboResult.Success -> "暂时无法刷新最新私信，请重试"
                }
        }
        loading = false
    }

    private suspend fun applyHistory(
        result: WeiboResult<List<DirectMessageEntry>>,
        afterSend: Boolean,
    ) {
        when (result) {
            is WeiboResult.Success -> {
                messages = result.value
                readRetryAllowed = true
                sentRefreshFailed = false
                app.acknowledgeMessageThread(
                    peerId = peerId,
                    history = result.value,
                    fallbackThread = fallbackSummary,
                    serverConfirmedEmpty = result.value.isEmpty(),
                )
                app.repository.saveCachedDirectMessageHistory(peerId, result.value)
                mutations.notifyHistoryUpdated(peerId, this, result.value)
            }
            is WeiboResult.Failure -> {
                reportMessageReadFailure(result.result)
                readRetryAllowed = messageReadCanRetry(result.result)
                sentRefreshFailed = sentRefreshFailed || afterSend
                readError = directChatReadError(app, result.result, messages.isNotEmpty(), sentRefreshFailed)
            }
        }
        loading = false
    }
}

private fun directChatReadError(
    app: AppWorkspace,
    failure: ApiResult,
    hasCachedMessages: Boolean,
    sentRefreshFailed: Boolean,
): String? {
    val message = messageReadFailure(failure, "私信记录")
    return if (hasCachedMessages && !sentRefreshFailed) {
        app.notice(message)
        null
    } else {
        message
    }
}
