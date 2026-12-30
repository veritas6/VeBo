package com.weiboreopen.app

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.weiboreopen.app.ui.compose.ComposeMode
import com.weiboreopen.app.ui.detail.CommentItem
import com.weiboreopen.app.ui.detail.CommentMenuTarget
import com.weiboreopen.app.ui.detail.CommentSort
import com.weiboreopen.app.ui.detail.DetailCommentActions
import com.weiboreopen.app.ui.detail.DetailScreenActions
import com.weiboreopen.app.ui.detail.DetailTab
import com.weiboreopen.app.ui.detail.DetailUiState
import com.weiboreopen.app.ui.detail.QuickReplyOutcome
import com.weiboreopen.app.ui.detail.StatusDetailItem
import com.weiboreopen.app.ui.detail.StatusDetailScreen
import com.weiboreopen.app.ui.detail.SubFloorUiState
import com.weiboreopen.app.ui.detail.commentReportUrl
import com.weiboreopen.app.ui.detail.commentRepostPrefill
import com.weiboreopen.app.ui.detail.plainBody
import com.weiboreopen.core.Author
import com.weiboreopen.core.Comment
import com.weiboreopen.core.CommentOrder
import com.weiboreopen.core.Emoji
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.ReplyFetchOptions
import com.weiboreopen.core.Status
import com.weiboreopen.core.WeiboResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun DetailPane(
    route: AppPage.Detail,
    back: () -> Unit,
    active: Boolean,
) {
    val app = LocalAppWorkspace.current
    val owner = app.detailPages.getOrPut(route) { DetailState(app, route.post) }
    val current = owner.post
    val item = rememberCardItem(current)
    val displayed = app.displayedStatus(current)
    val catalog = rememberEmojiCatalog(app)
    val comments = owner.commentRows.render(owner.comments, catalog)
    val repostCards = owner.repostCards
    val quickDraft = rememberQuickDraft(app, current.id)
    // Media covers the mounted floor. Removing it here would reset the list and replay its enter motion.
    val floor =
        owner.state.subFloor?.let {
            val replies = owner.replyRows.render(owner.replies, catalog)
            it.copy(replies = replies.items, loading = it.loading || replies.source != owner.replies)
        }
    LaunchedEffect(owner) { owner.ensureLoaded() }
    LaunchedEffect(owner, app.commentCount, active) {
        if (active) owner.refreshComments(app.commentCount)
    }
    LaunchedEffect(app.pendingEditHistoryStatusId, current.id) {
        if (app.pendingEditHistoryStatusId == current.id) {
            app.pendingEditHistoryStatusId = null
            owner.loadEditHistory()
        }
    }
    val state =
        owner.state.copy(
            status =
                item?.let {
                    StatusDetailItem(
                        it.copy(engagement = displayed.cardEngagement()),
                        it.spans.takeIf { current.details.isLongTextExpanded },
                        owner.longTextError,
                    )
                },
            comments = comments.items.orEmpty(),
            loading = item == null || owner.state.loading || comments.source != owner.comments,
            reposts = repostCards.map(app::displayedCard),
            repostsLoading = owner.state.repostsLoading || repostCards.size != owner.reposts.size,
            subFloor = floor,
            quickReplyReady = quickDraft.first,
            quickReplyDraft = quickDraft.second,
        )
    StatusDetailScreen(
        state = state,
        actions = owner.screenActions(back, repostCards),
        active = active && app.media == null,
        listState = owner.position,
    )
}

private fun AppWorkspace.displayedCard(prepared: PreparedStatusCard): com.weiboreopen.app.ui.components.StatusCardItem =
    prepared.item.copy(engagement = displayedStatus(prepared.post).cardEngagement())

private const val QUICK_SUMMARY_LIMIT = 160

@Composable
private fun rememberQuickDraft(
    app: AppWorkspace,
    statusId: String,
): Pair<Boolean, com.weiboreopen.core.DraftPost?> {
    val key = quickCommentDraftId(statusId)
    val value by produceState<Pair<Boolean, com.weiboreopen.core.DraftPost?>>(false to null, app, statusId) {
        app.source.editor.awaitQuickComment(statusId)
        app.repository.observeDraft(key).collect { draft -> value = true to draft }
    }
    return value
}

internal data class PreparedComments(
    val source: List<Comment>? = null,
    val items: List<CommentItem>? = null,
)

/** Keep rendered rows with the route so a restored scroll state never measures against a temporary empty list. */
internal class DetailCommentRows {
    private var prepared by mutableStateOf(PreparedComments())

    @Composable
    fun render(
        comments: List<Comment>?,
        catalog: EmojiCatalog?,
    ): PreparedComments {
        LaunchedEffect(this, comments, catalog) {
            val items =
                withContext(Dispatchers.Default) {
                    comments?.map { it.toDetailCommentItem(catalog?.entries.orEmpty()) }
                }
            prepared = PreparedComments(comments, items)
        }
        return prepared
    }
}

internal suspend fun Comment.toDetailCommentItem(emojis: Map<String, Emoji>): CommentItem =
    toCommentItem(emojis).withPicturesFrom(this)

private fun CommentItem.withPicturesFrom(comment: Comment): CommentItem =
    copy(
        // The payload parser normalizes URLs and preserves the server's pic_ids order.
        pictures =
            comment.pictureUrls
                .ifEmpty { listOfNotNull(comment.picUrl) }
                .map { PostMedia.Picture(it, null, null) },
        replies = replies.mapIndexed { index, reply -> reply.withPicturesFrom(comment.replies[index]) },
    )

@Suppress("TooManyFunctions") // State holder coordinates detail, comments, reposts, likes, replies, and edit history.
internal class DetailState(
    private val app: AppWorkspace,
    initial: Status,
) {
    private val scope = CoroutineScope(app.scope.coroutineContext + SupervisorJob(app.scope.coroutineContext[Job]))
    private val positions = mutableMapOf(DetailTab.Comments to LazyListState())
    val position get() = positions.getValue(state.activeTab)
    val commentRows = DetailCommentRows()
    var replyRows = DetailCommentRows()
        private set
    private var initialized = false
    var repostCards by mutableStateOf(emptyList<PreparedStatusCard>())
        private set
    var post by mutableStateOf(initial)
        private set
    var state by mutableStateOf(
        DetailUiState(
            sort = initialCommentSort(app.model.readerPreferences.value.latestCommentsByDefault),
            loading = true,
        ),
    )
        private set
    var comments by mutableStateOf(emptyList<Comment>())
        private set
    var reposts by mutableStateOf(emptyList<Status>())
        private set
    var replies by mutableStateOf<List<Comment>?>(null)
        private set
    var longTextError by mutableStateOf<String?>(null)
        private set
    private var seenCommentCount: Int? = null
    private var nextComment: String? = null
    private var failedCommentAppend: Boolean? = null
    private var nextReply: String? = null
    private var replyAnchorId: String? = null
    private val repliesLoad = LoadSlot()
    private val repostPages = PageState()
    private val likesPages = PageState()
    private val historyPages = PageState()
    private val repostLoad = LoadSlot()
    private val likesLoad = LoadSlot()
    private val historyLoad = LoadSlot()
    private val commentLoad = LoadSlot()
    private var postRequest: Job? = null
    private var commentsRequest: Job? = null
    private var repliesRequest: Job? = null
    private var repostsRequest: Job? = null
    private var likesRequest: Job? = null
    private var editHistoryRequest: Job? = null

    init {
        scope.launch {
            app.observeCards(snapshotFlow { reposts }) { it }.collect { batch ->
                repostCards = batch.cards.values.toList()
            }
        }
    }

    fun ensureLoaded() {
        if (!initialized) {
            initialized = true
            loadDetail()
        }
    }

    fun close() = scope.cancel()

    fun screenActions(
        back: () -> Unit,
        repostCards: List<PreparedStatusCard>,
    ): DetailScreenActions =
        DetailScreenActions(
            status = app.cardActions(post),
            comments = commentActions(),
            onBack = back,
            onRetry = { retryActiveTab() },
            onLoadLongText = { loadDetail() },
            onCompose = app.source.editor::open,
            onSelectTab = this::selectTab,
            onLoadMoreReposts = this::loadMoreReposts,
            onLoadMoreLikes = this::loadMoreLikes,
            onOpenCommentImage = { pictures, index -> app.media = MediaPage.Images(pictures, index) },
            onOpenMoreSheet = { app.moreSheetPost = post },
            onQuickReplySubmit = ::submitQuickReply,
            onQuickReplyDraftChange = { app.source.editor.saveQuickComment(quickMode(), it) },
            onQuickReplyExpand = { app.source.editor.openQuickComment(quickMode()) },
            repostActions = repostCards.associate { it.post.id to app.cardActions(it.post) },
            onDismissEditHistory = this::dismissEditHistory,
            onRetryEditHistory = this::retryEditHistory,
            onLoadMoreEditHistory = this::loadMoreEditHistory,
            onOpenAuthorProfile = { uid -> if (uid.isNotBlank()) app.navigate(AppPage.Profile(uid)) },
            onCommentRepost = this::repostComment,
            onCommentCopy = this::copyComment,
            onCommentReport = this::reportComment,
        )

    private fun quickMode() =
        com.weiboreopen.app.ui.compose.ComposeMode.Comment(
            post.id,
            com.weiboreopen.core.RichText
                .plainText(post.text, post.textIsRaw)
                .take(QUICK_SUMMARY_LIMIT),
        )

    fun loadDetail() {
        if (postRequest?.isActive == true) return
        longTextError = null
        postRequest = scope.launch { app.repository.detailUpdates(post).collect { applyDetail(it) } }
    }

    private fun applyDetail(result: WeiboResult<Status>) {
        when (result) {
            is WeiboResult.Success -> {
                post = result.value
                longTextError = null
            }
            is WeiboResult.Failure -> {
                if (!post.details.isLongTextExpanded) {
                    longTextError = result.result.userFailureMessage("暂时无法读取全文")
                }
            }
        }
    }

    fun selectTab(tab: DetailTab) {
        if (state.activeTab == tab) return
        // On first use keep the shared post and tab header in place, even on a long post.
        val firstVisit = tab !in positions
        positions.getOrPut(tab) {
            val current = position
            LazyListState(current.firstVisibleItemIndex.coerceAtMost(1), current.firstVisibleItemScrollOffset)
        }
        state = state.copy(activeTab = tab)
        if (firstVisit) {
            when (tab) {
                DetailTab.Comments -> Unit // Initial load and publishes are handled by refreshComments.
                DetailTab.Reposts -> loadReposts(page = 1)
                DetailTab.Likes -> loadLikes(page = 1)
            }
        }
    }

    fun retryActiveTab() {
        when (state.activeTab) {
            DetailTab.Comments -> failedCommentAppend?.let(::loadComments)
            DetailTab.Reposts -> repostPages.failedPage?.let(::loadReposts)
            DetailTab.Likes -> likesPages.failedPage?.let(::loadLikes)
        }
    }

    fun loadMoreReposts() {
        val next = repostPages.loadMorePage() ?: return
        if (!state.repostsLoading) loadReposts(page = next)
    }

    fun loadMoreLikes() {
        val next = likesPages.loadMorePage() ?: return
        if (!state.likesLoading) loadLikes(page = next)
    }

    suspend fun submitQuickReply(text: String): QuickReplyOutcome {
        val editor = app.source.editor
        val draftId = quickCommentDraftId(post.id)
        editor.awaitQuickComment(post.id)
        val saved = app.repository.readDraft(draftId)
        return if (saved?.imageUris?.isNotEmpty() == true || saved?.alsoRepost == true) {
            editor.openQuickComment(quickMode())
            QuickReplyOutcome.OpenedEditor
        } else {
            sendQuickReply(text.trim(), draftId)
        }
    }

    private suspend fun sendQuickReply(
        text: String,
        draftId: String,
    ): QuickReplyOutcome {
        if (text.isEmpty()) return QuickReplyOutcome.Failed
        val result =
            app.source.request {
                app.repository.createComment(
                    post.id,
                    text,
                    draftId = draftId,
                )
            }
        if (result.success) {
            app.notice("评论已发送")
            reloadComments()
            loadDetail()
        } else {
            app.notice("草稿已保留。${result.userFailureMessage("评论未发出，请重试")}")
        }
        return if (result.success) QuickReplyOutcome.Sent else QuickReplyOutcome.Failed
    }

    fun loadEditHistory(
        append: Boolean = false,
        pageOverride: Int? = null,
    ) {
        if (state.editHistoryLoading) return
        val requestedPage = pageOverride ?: if (append) historyPages.loadMorePage() ?: return else 1
        val existing = if (append) state.editHistory.orEmpty() else emptyList()
        if (!append) historyPages.reset()
        state =
            state.copy(
                editHistoryLoading = true,
                editHistory = existing,
                editHistoryError = null,
                hasMoreEditHistory = append && state.hasMoreEditHistory,
            )
        editHistoryRequest =
            historyLoad.launchIn(
                scope,
                fetch = { app.repository.statusEditHistory(post.id, requestedPage) },
                finish = { state = state.copy(editHistoryLoading = false) },
            ) { result ->
                state = applyEditHistoryResult(result, existing, append, requestedPage)
            }
    }

    private fun applyEditHistoryResult(
        result: WeiboResult<com.weiboreopen.core.EditHistoryPage>,
        existing: List<com.weiboreopen.core.StatusEditRevision>,
        append: Boolean,
        requestedPage: Int,
    ): DetailUiState =
        when (result) {
            is WeiboResult.Success -> {
                val pageData = result.value
                val merged = existing + pageData.revisions
                val total = pageData.total
                val next =
                    when {
                        pageData.revisions.isEmpty() -> null
                        total != null && merged.size >= total -> null
                        else -> pageData.nextPage
                    }
                historyPages.onSuccess(next)
                state.copy(
                    editHistory = merged,
                    editHistoryLoading = false,
                    editHistoryError = null,
                    hasMoreEditHistory = next != null,
                )
            }
            is WeiboResult.Failure -> {
                historyPages.onFailure(requestedPage)
                state.copy(
                    editHistory = existing,
                    editHistoryLoading = false,
                    editHistoryError = result.result.userFailureMessage("暂时无法读取编辑记录"),
                    hasMoreEditHistory = append && historyPages.nextPage != null,
                )
            }
        }

    fun loadMoreEditHistory() {
        loadEditHistory(append = true)
    }

    fun retryEditHistory() {
        val retryPage = historyPages.failedPage
        if (retryPage != null && state.editHistory.orEmpty().isNotEmpty()) {
            loadEditHistory(append = true, pageOverride = retryPage)
        } else {
            loadEditHistory(append = false)
        }
    }

    fun dismissEditHistory() {
        editHistoryRequest?.cancel()
        editHistoryRequest = null
        historyPages.reset()
        state =
            state.copy(
                editHistory = null,
                editHistoryLoading = false,
                editHistoryError = null,
                hasMoreEditHistory = false,
            )
    }

    fun refreshComments(publishedCount: Int) {
        if (seenCommentCount == publishedCount) return
        val previouslyLoaded = seenCommentCount != null
        seenCommentCount = publishedCount
        reloadComments()
        if (previouslyLoaded) loadDetail()
    }

    fun reloadComments() {
        val floorId = state.subFloor?.floorId
        loadComments(append = false)
        if (floorId != null) loadReplies(floorId, append = false)
    }

    fun commentActions() =
        DetailCommentActions(
            onSort = { sort ->
                if (sort != state.sort) {
                    nextComment = null
                    state = state.copy(sort = sort, hasMoreComments = false)
                    loadComments(append = false)
                }
            },
            onLoadMore = { if (!state.loading && nextComment != null) loadComments(append = true) },
            onLike = ::likeComment,
            onOpenImage = { comment, index -> app.media = MediaPage.Images(comment.pictures, index) },
            onOpenFloor = { openFloor(it) },
            onCloseFloor = {
                replyAnchorId = null
                repliesRequest?.cancel()
                replies = null
                state = state.copy(subFloor = null)
            },
            onLoadMoreReplies = { if (state.subFloor?.loading != true) loadReplies(it.id, append = nextReply != null) },
            onOpenReply = { floor, reply -> openFloor(floor, reply) },
            onTargetLocated = this::markTargetLocated,
        )

    private fun loadComments(append: Boolean) {
        val cursor = nextComment.takeIf { append }
        commentsRequest?.cancel()
        failedCommentAppend = null
        state = state.copy(loading = true, error = null)
        commentsRequest =
            commentLoad.launchIn(
                scope,
                fetch = { app.repository.comments(post.id, post.author.id, cursor, state.sort.order) },
                finish = { state = state.copy(loading = false) },
            ) { result ->
                when (result) {
                    is WeiboResult.Success -> {
                        val previous = if (append) comments else emptyList()
                        comments = (previous + result.value.comments).distinctBy(Comment::id)
                        nextComment = result.value.nextCursor?.takeUnless { it == cursor }
                        state = state.copy(hasMoreComments = nextComment != null)
                    }
                    is WeiboResult.Failure -> {
                        failedCommentAppend = append
                        state = state.copy(error = result.result.userFailureMessage("暂时无法读取评论"))
                    }
                }
            }
    }

    private fun loadReposts(page: Int) {
        repostsRequest?.cancel()
        state = state.copy(repostsLoading = true, repostsError = null)
        repostsRequest =
            repostLoad.launchIn(
                scope,
                fetch = { app.repository.statusReposts(post.id, page) },
                finish = { state = state.copy(repostsLoading = false) },
            ) { result ->
                when (result) {
                    is WeiboResult.Success -> {
                        val items = result.value.visiblePosts
                        reposts = if (page == 1) items else (reposts + items).distinctBy(Status::id)
                        repostPages.onSuccess(result.value.nextPage)
                        state = state.copy(hasMoreReposts = repostPages.nextPage != null)
                    }
                    is WeiboResult.Failure -> {
                        repostPages.onFailure(page)
                        state = state.copy(repostsError = result.result.userFailureMessage("暂时无法读取转发列表"))
                    }
                }
            }
    }

    private fun loadLikes(page: Int) {
        likesRequest?.cancel()
        state = state.copy(likesLoading = true, likesError = null)
        likesRequest =
            likesLoad.launchIn(
                scope,
                fetch = { app.repository.statusLikes(post.id, page) },
                finish = { state = state.copy(likesLoading = false) },
            ) { result ->
                when (result) {
                    is WeiboResult.Success -> {
                        val authors = result.value.users.map { Author(it.id, it.name, it.avatar) }
                        val merged = if (page == 1) authors else (state.likes + authors).distinctBy(Author::id)
                        likesPages.onSuccess(result.value.nextPage)
                        state = state.copy(likes = merged, hasMoreLikes = likesPages.nextPage != null)
                    }
                    is WeiboResult.Failure -> {
                        likesPages.onFailure(page)
                        state = state.copy(likesError = result.result.userFailureMessage("暂时无法读取点赞列表"))
                    }
                }
            }
    }

    private fun openFloor(
        floor: CommentItem,
        targetReply: CommentItem? = null,
    ) {
        val targetId = targetReply?.id
        replyAnchorId = targetId
        nextReply = null
        replies = null
        replyRows = DetailCommentRows()
        state =
            state.copy(
                subFloor =
                    SubFloorUiState(
                        floorId = floor.id,
                        loading = true,
                        targetReplyId = targetId,
                        targetPreview = targetReply,
                        targetLocated = false,
                    ),
            )
        loadReplies(floor.id, append = false)
    }

    private fun markTargetLocated(
        floorId: String,
        replyId: String,
    ) {
        val current = state.subFloor ?: return
        if (current.floorId == floorId && current.targetReplyId == replyId && !current.targetLocated) {
            state = state.copy(subFloor = current.copy(targetLocated = true))
        }
    }

    private fun repostComment(target: CommentMenuTarget) {
        app.source.editor.openCommentRepost(
            mode = ComposeMode.Repost(post.id, post.targetSummary()),
            commentId = target.comment.id,
            initialText = commentRepostPrefill(target),
        )
    }

    private fun copyComment(target: CommentMenuTarget) {
        val text = target.comment.plainBody()
        when {
            text.isBlank() -> app.notice("这条评论没有可复制的文字")
            app.context.copyPlainText("comment", text) -> app.notice("已复制评论")
            else -> app.notice("当前无法访问剪贴板")
        }
    }

    private fun reportComment(target: CommentMenuTarget) {
        val url = commentReportUrl(target.comment.id)
        if (url == null) {
            app.notice("当前评论暂不支持投诉")
        } else {
            app.openLink(url)
        }
    }

    private fun loadReplies(
        floorId: String,
        append: Boolean,
    ) {
        val cursor = nextReply.takeIf { append }
        if (!append) nextReply = null
        repliesRequest?.cancel()
        val existingFloor = state.subFloor?.takeIf { it.floorId == floorId }
        if (existingFloor == null) {
            replies = null
            replyRows = DetailCommentRows()
        }
        val floorPictures =
            comments
                .firstOrNull { it.id == floorId }
                ?.let { it.pictureUrls.ifEmpty { listOfNotNull(it.picUrl) } }
                .orEmpty()
        val requestAnchor = replyAnchorId
        state =
            state.copy(
                subFloor = (existingFloor ?: SubFloorUiState(floorId)).copy(loading = true, error = null),
            )
        repliesRequest =
            repliesLoad.launchIn(
                scope,
                fetch = {
                    app.repository.replies(
                        post.id,
                        post.author.id,
                        floorId,
                        cursor,
                        state.sort.order,
                        ReplyFetchOptions(anchorId = requestAnchor, rootPictureUrls = floorPictures),
                    )
                },
                finish = {
                    val floor = state.subFloor
                    if (floor?.floorId == floorId && floor.loading) {
                        state = state.copy(subFloor = floor.copy(loading = false))
                    }
                },
            ) { result ->
                val current = state.subFloor?.takeIf { it.floorId == floorId } ?: return@launchIn
                val updated =
                    when (result) {
                        is WeiboResult.Success -> {
                            val previous = if (append) replies.orEmpty() else emptyList()
                            replies = (previous + result.value.comments).distinctBy(Comment::id)
                            nextReply = result.value.nextCursor?.takeUnless { it == cursor }
                            current.copy(loading = false, error = null, hasMore = nextReply != null)
                        }
                        is WeiboResult.Failure ->
                            current.copy(
                                loading = false,
                                error = result.result.userFailureMessage("暂时无法读取回复"),
                            )
                    }
                state = state.copy(subFloor = updated)
            }
    }

    private val commentLikeWrites = mutableSetOf<String>()

    private fun likeComment(item: CommentItem) {
        if (!commentLikeWrites.add(item.id)) return
        scope.launch {
            try {
                val result = app.source.api.setCommentLike(item.id, !item.liked)
                if (result.success) {
                    val count = (item.likeCount + if (item.liked) -1 else 1).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
                    comments = comments.map { it.withLike(item.id, !item.liked, count) }
                    replies = replies?.map { it.withLike(item.id, !item.liked, count) }
                    val currentSub = state.subFloor
                    val preview = currentSub?.targetPreview
                    if (preview != null && preview.id == item.id) {
                        state =
                            state.copy(
                                subFloor =
                                    currentSub.copy(
                                        targetPreview = preview.copy(liked = !item.liked, likeCount = count.toLong()),
                                    ),
                            )
                    }
                } else {
                    app.notice(result.userFailureMessage("评论点赞未完成，请重试"))
                }
            } finally {
                commentLikeWrites.remove(item.id)
            }
        }
    }
}

private fun initialCommentSort(latest: Boolean) = if (latest) CommentSort.Latest else CommentSort.Hot

private val CommentSort.order: CommentOrder
    get() = if (this == CommentSort.Hot) CommentOrder.Hot else CommentOrder.Latest

private fun Comment.withLike(
    target: String,
    enabled: Boolean,
    count: Int,
): Comment =
    if (id == target) {
        copy(liked = enabled, likesCount = count)
    } else {
        copy(replies = replies.map { it.withLike(target, enabled, count) })
    }
