package com.weiboreopen.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboButtonVariant
import com.weiboreopen.app.design.WeiboEmptyState
import com.weiboreopen.app.design.WeiboErrorState
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboLoadingSkeleton
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.trailingFooterItem
import com.weiboreopen.app.ui.components.CompactSearchField
import com.weiboreopen.app.ui.components.ReadingSelectionContainer
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIcon
import com.weiboreopen.app.ui.components.StatusAction
import com.weiboreopen.app.ui.discover.SegmentedPages
import com.weiboreopen.app.ui.messages.MessageHeader
import com.weiboreopen.app.ui.messages.MessageTime
import com.weiboreopen.core.ApiResult
import com.weiboreopen.core.SentCommentEntity
import com.weiboreopen.core.Status
import com.weiboreopen.core.WeiboResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.time.Instant

private const val ACTIVITY_PAGE_SIZE = 20

internal enum class SavedTab(
    val label: String,
) {
    Favorites("收藏"),
    Likes("赞过"),
    Comments("评论"),
}

@Composable
internal fun MyInteractionsPane(
    back: () -> Unit,
    online: Boolean,
    canFetch: Boolean,
) {
    val app = LocalAppWorkspace.current
    val scope = rememberSourceScope(app)
    var tab by rememberSaveable { mutableStateOf(SavedTab.Favorites) }
    val owners = remember(app, online) { SavedTab.entries.associateWith { activityOwner(app, online, it) } }
    val positions = SavedTab.entries.map { entry -> key(entry) { rememberLazyListState() } }
    val owner = owners.getValue(tab)
    val favorites = rememberActivityCards(owners.getValue(SavedTab.Favorites), StatusAction.Favorite)
    val likes = rememberActivityCards(owners.getValue(SavedTab.Likes), StatusAction.Like)
    ObserveActivityOwners(owners.getValue(SavedTab.Comments), owner, tab, canFetch || tab == SavedTab.Comments)
    SecondaryPaneSurface {
        Column(Modifier.fillMaxSize()) {
            MessageHeader("收藏/赞/评论", SocialGlyph.Back, back, Modifier.background(LocalWeiboColors.current.surface))
            SegmentedPages(
                labels = SavedTab.entries.map { it.label },
                selected = tab.ordinal,
                select = { tab = SavedTab.entries[it] },
                layout = { input, tabs, body ->
                    Column(input.fillMaxSize()) {
                        tabs(Modifier.padding(12.dp))
                        body()
                    }
                },
            ) { index ->
                val page = SavedTab.entries[index]
                val cards =
                    when (page) {
                        SavedTab.Favorites -> favorites
                        SavedTab.Likes -> likes
                        SavedTab.Comments -> emptyList()
                    }
                ActivityPage(page, owners.getValue(page), positions[index], cards, canFetch, scope)
            }
        }
    }
}

@Composable
private fun ActivityPage(
    tab: SavedTab,
    owner: MyActivityOwner,
    position: LazyListState,
    cards: List<PreparedStatusCard>,
    canFetch: Boolean,
    scope: CoroutineScope,
) {
    if (!canFetch && tab != SavedTab.Comments) {
        WeiboEmptyState("登录后可以查看收藏和赞。")
        return
    }
    val app = LocalAppWorkspace.current
    Column(Modifier.fillMaxSize()) {
        ActivitySearchField(tab, owner.query) {
            if (tab == SavedTab.Comments) owner.resetCommentWindow()
            owner.query = it
            scope.launch { position.scrollToItem(0) }
        }
        if (tab == SavedTab.Comments) {
            Text(
                "本机成功发送记录 · 不含其他客户端历史",
                Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                style = WeiboTypography.caption,
                color = LocalWeiboColors.current.textSecondary,
            )
        }
        if (tab != SavedTab.Comments && !owner.loaded && cards.isEmpty()) {
            WeiboLoadingSkeleton()
            return@Column
        }
        MyActivityList(
            owner,
            tab,
            position,
            cards,
            openComment = { row -> scope.launch { openCommentOriginal(app, row) } },
            more = {
                if (tab == SavedTab.Comments) owner.moreComments() else scope.launch { owner.load(tab, true) }
            },
        )
    }
}

@Composable
private fun ActivitySearchField(
    tab: SavedTab,
    query: String,
    onChange: (String) -> Unit,
) {
    CompactSearchField(
        query,
        onChange,
        when (tab) {
            SavedTab.Favorites -> "搜索已加载的收藏"
            SavedTab.Likes -> "搜索已加载的点赞"
            SavedTab.Comments -> "搜索评论"
        },
        Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
    )
}

@Composable
private fun ObserveActivityOwners(
    commentOwner: MyActivityOwner,
    owner: MyActivityOwner,
    tab: SavedTab,
    available: Boolean,
) {
    LaunchedEffect(commentOwner, commentOwner.query, commentOwner.commentLimit, commentOwner.commentRetry) {
        commentOwner.observeComments(commentOwner.query, commentOwner.commentLimit)
    }
    LaunchedEffect(owner, available) {
        if (available && tab != SavedTab.Comments) owner.ensureLoaded(tab)
    }
}

private fun activityOwner(
    app: AppWorkspace,
    online: Boolean,
    tab: SavedTab,
): MyActivityOwner =
    MyActivityOwner(app.repository::observeSentComments, app.repository::observeStatus) { page ->
        if (tab == SavedTab.Favorites) return@MyActivityOwner app.repository.favorites(page)
        val uid =
            if (online) {
                app.ownUid ?: when (val identity = app.source.api.currentUserId()) {
                    is WeiboResult.Success -> identity.value
                    is WeiboResult.Failure -> {
                        reportLikedReadFailure("identity", identity.result)
                        return@MyActivityOwner identity
                    }
                }
            } else {
                FIXTURE_PROFILE_UID
            }
        app.repository.userLikedStatuses(uid, page).also { result ->
            if (result is WeiboResult.Failure) reportLikedReadFailure("page", result.result)
        }
    }

private fun reportLikedReadFailure(
    phase: String,
    failure: ApiResult,
) {
    if (BuildConfig.DEBUG) {
        val stage = if (failure is ApiResult.Failure) failure.stage.name else "SessionChallenge"
        android.util.Log.d("WeiboRead", "liked_read phase=$phase stage=$stage status=${failure.status ?: "none"}")
    }
}

internal class MyActivityOwner(
    private val readComments: (String, Int) -> Flow<List<SentCommentEntity>>,
    private val observeTarget: (String) -> Flow<Status?> = { emptyFlow() },
    private val readPosts: suspend (Int) -> WeiboResult<com.weiboreopen.core.FeedPage>?,
) {
    var comments by mutableStateOf(emptyList<SentCommentEntity>())
        private set
    var posts by mutableStateOf(emptyList<Status>())
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var hasMore by mutableStateOf(false)
        private set
    var query by mutableStateOf("")
    var commentLimit by mutableIntStateOf(ACTIVITY_PAGE_SIZE)
        private set
    var commentRetry by mutableIntStateOf(0)
        private set
    private var loadedCommentQuery: String? = null
    var loaded by mutableStateOf(false)
        private set
    private var nextPage = 1
    private var generation = 0

    fun observeCommentExcerpt(statusId: String): Flow<String?> =
        observeTarget(statusId)
            .map { it?.takeUnless(Status::isDeleted)?.targetSummary() }
            .flowOn(Dispatchers.Default)

    suspend fun ensureLoaded(tab: SavedTab) {
        if (loaded) return
        load(tab, false)
        loaded = true
    }

    fun resetCommentWindow() {
        commentLimit = ACTIVITY_PAGE_SIZE
    }

    fun moreComments() {
        if (loading) return
        if (error != null) {
            commentRetry++
        } else if (hasMore) {
            commentLimit += ACTIVITY_PAGE_SIZE
        }
    }

    suspend fun observeComments(
        query: String,
        limit: Int,
    ) {
        if (loadedCommentQuery != query) {
            comments = emptyList()
            hasMore = false
            loadedCommentQuery = query
        }
        loading = true
        error = null
        try {
            readComments(query, limit + 1).collect { rows ->
                // Keep the previously loaded tail in the window when newer records arrive above it.
                val previousHead = comments.firstOrNull()?.id
                val addedBefore = rows.indexOfFirst { it.id == previousHead }.coerceAtLeast(0)
                val retainedLimit = maxOf(limit, comments.size + addedBefore)
                if (retainedLimit > limit) {
                    commentLimit = retainedLimit
                    // The extra row was consumed by the larger window; wait for its own lookahead.
                    return@collect
                }
                comments = rows.take(retainedLimit)
                hasMore = rows.size > retainedLimit
                loading = false
            }
        } catch (_: android.database.sqlite.SQLiteException) {
            error = "暂时无法读取本机评论"
        } finally {
            loading = false
        }
    }

    suspend fun load(
        tab: SavedTab,
        append: Boolean,
    ) {
        if (append && loading) return
        val request = ++generation
        if (!append) {
            loaded = false
            posts = emptyList()
            nextPage = 1
            hasMore = false
        }
        loading = true
        error = null
        try {
            val result = readPosts(nextPage)
            if (generation == request) applyPosts(result, tab)
        } catch (_: android.database.sqlite.SQLiteException) {
            if (generation == request) error = "暂时无法读取本机评论"
        } finally {
            if (generation == request) loading = false
        }
    }

    private fun applyPosts(
        result: WeiboResult<com.weiboreopen.core.FeedPage>?,
        tab: SavedTab,
    ) {
        if (result is WeiboResult.Success) {
            val members =
                result.value.visiblePosts.map { post ->
                    val details =
                        if (tab == SavedTab.Favorites) {
                            post.details.copy(favorited = true)
                        } else {
                            post.details.copy(liked = true)
                        }
                    post.copy(details = details)
                }
            posts = (posts + members).distinctBy(Status::id)
            val next = result.value.nextPage ?: (nextPage + 1).takeIf { result.value.nextCursor != null }
            hasMore = next != null
            if (next != null) nextPage = next
        } else {
            error = if (tab == SavedTab.Favorites) "暂时无法读取收藏" else "暂时无法读取点赞记录"
        }
    }
}

@Composable
private fun rememberActivityCards(
    owner: MyActivityOwner,
    action: StatusAction,
): List<PreparedStatusCard> {
    val app = LocalAppWorkspace.current
    val posts = owner.posts.filter { app.activityPostMatches(it, action, owner.query) }
    return rememberPreparedCards(posts)
}

private fun AppWorkspace.activityPostMatches(
    post: Status,
    action: StatusAction,
    query: String,
): Boolean =
    !confirmedRemoved(post.id, action) &&
        (query.isBlank() || post.text.contains(query, true) || post.author.name.contains(query, true))

private suspend fun openCommentOriginal(
    app: AppWorkspace,
    row: SentCommentEntity,
) {
    when (val result = app.repository.detail(row.statusId)) {
        is WeiboResult.Success -> app.navigate(AppPage.Detail(result.value))
        is WeiboResult.Failure -> app.notice("暂时无法打开原微博")
    }
}

@Composable
internal fun MyActivityList(
    owner: MyActivityOwner,
    tab: SavedTab,
    position: LazyListState,
    cards: List<PreparedStatusCard>,
    openComment: (SentCommentEntity) -> Unit,
    more: () -> Unit,
) {
    val preparingFavorites =
        if (tab == SavedTab.Favorites) {
            val app = LocalAppWorkspace.current
            cards.size < owner.posts.count { app.activityPostMatches(it, StatusAction.Favorite, owner.query) }
        } else {
            false
        }
    LazyColumn(Modifier.fillMaxSize(), state = position) {
        val empty =
            if (tab == SavedTab.Comments) {
                val rows = owner.comments
                items(rows, key = { it.id }, contentType = { "sent-comment" }) { row ->
                    val excerptFlow = remember(owner, row.statusId) { owner.observeCommentExcerpt(row.statusId) }
                    val excerpt by excerptFlow.collectAsState(initial = null)
                    SentCommentCard(row, excerpt) { openComment(row) }
                }
                rows.isEmpty()
            } else {
                items(cards, key = { it.item.id }, contentType = { "saved-status" }) { AppStatusCard(it) }
                cards.isEmpty()
            }
        trailingFooterItem("feedback", empty = empty) {
            when {
                tab == SavedTab.Favorites && cards.isNotEmpty() ->
                    FavoritePageFooter(owner, preparingFavorites, more)
                owner.loading && (tab != SavedTab.Comments || !owner.hasMore) -> WeiboLoadingSkeleton()
                owner.error != null -> WeiboErrorState(requireNotNull(owner.error), more)
                owner.hasMore -> SecondaryLoadMore(more, enabled = !owner.loading)
                cards.isEmpty() && owner.comments.isEmpty() -> WeiboEmptyState(emptyActivityMessage(tab, owner.query))
            }
        }
    }
}

@Composable
private fun SentCommentCard(
    row: SentCommentEntity,
    excerpt: String?,
    open: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    Column(Modifier.fillMaxWidth().background(colors.surface)) {
        Column(
            Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = "查看原微博", onClick = open)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(WeiboSpacing.small),
        ) {
            MessageTime(Instant.ofEpochMilli(row.sentAtMs))
            ReadingSelectionContainer {
                Text(row.text, style = WeiboTypography.bodyPrimary, color = colors.textPrimary)
            }
            CommentOriginalPreview(excerpt)
        }
        WeiboHairlineDivider()
    }
}

@Composable
private fun CommentOriginalPreview(excerpt: String?) {
    val colors = LocalWeiboColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = WeiboSpacing.minTouchTarget)
            .background(colors.surfaceElevated, RoundedCornerShape(WeiboRadius.quote))
            .padding(horizontal = WeiboSpacing.medium, vertical = WeiboSpacing.small),
        horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(WeiboSpacing.xSmall)) {
            Text("查看原微博", style = WeiboTypography.labelMedium, color = colors.textPrimary)
            if (!excerpt.isNullOrBlank()) {
                Text(
                    excerpt,
                    style = WeiboTypography.bodySecondary,
                    color = colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        SocialIcon(SocialGlyph.ChevronRight, colors.textSecondary, Modifier.size(16.dp))
    }
}

@Composable
private fun FavoritePageFooter(
    owner: MyActivityOwner,
    preparing: Boolean,
    more: () -> Unit,
) {
    val loading = owner.loading || preparing
    if (!loading && owner.error == null && !owner.hasMore) return
    Box(
        Modifier.fillMaxWidth().heightIn(min = WeiboSpacing.minTouchTarget + WeiboSpacing.large * 2),
        contentAlignment = Alignment.Center,
    ) {
        when {
            loading -> WeiboLoadingSkeleton()
            owner.error != null ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = WeiboSpacing.large),
                    horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.small),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        requireNotNull(owner.error),
                        Modifier.weight(1f),
                        style = WeiboTypography.bodySecondary,
                        color = LocalWeiboColors.current.textSecondary,
                    )
                    WeiboButton("重试", more, variant = WeiboButtonVariant.Tonal)
                }
            owner.hasMore -> SecondaryLoadMore(more)
        }
    }
}

private fun emptyActivityMessage(
    tab: SavedTab,
    query: String,
): String =
    when {
        query.isNotBlank() -> "没有符合条件的记录"
        tab == SavedTab.Likes -> "还没有赞过的微博。"
        tab == SavedTab.Favorites -> "还没有收藏的微博。"
        else -> "没有符合条件的记录"
    }
