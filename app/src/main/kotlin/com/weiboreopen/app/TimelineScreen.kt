package com.weiboreopen.app

import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.Motion
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboEmptyState
import com.weiboreopen.app.design.WeiboErrorState
import com.weiboreopen.app.design.WeiboGapFillBanner
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboLoadingSkeleton
import com.weiboreopen.app.design.WeiboPullToRefreshBox
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.rememberReducedMotion
import com.weiboreopen.app.media.LocalTimelineImageMotion
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.core.FeedGroup
import com.weiboreopen.core.FeedPage
import com.weiboreopen.core.RepositoryFeed
import com.weiboreopen.core.TimelineContentFilter
import com.weiboreopen.core.WeiboResult
import com.weiboreopen.core.engine.ContentFilterEngine
import com.weiboreopen.core.engine.FeedReadAnchor
import com.weiboreopen.core.engine.FeedSortOrder
import com.weiboreopen.core.engine.FilterDecision
import com.weiboreopen.core.engine.TimelineEntry
import com.weiboreopen.core.engine.compareStatusIds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal const val HOME_FEED = "home"
private const val ANCHOR_SETTLE_MS = 350L
private const val GAP_FILL_BURST_PAGES = 5
private const val GAP_FILL_PACE_MS = 250L
private const val GAP_LOOKAHEAD_ITEMS = 2
private const val NEW_POST_CHECK_COOLDOWN_MS = 60_000L
private const val NEW_POST_IDLE_RECHECK_MS = 180_000L
internal const val ALL_FOLLOWED_LABEL = "全部关注"
internal const val FEED_SCOPE_ACTION = "切换信息流"

internal data class NewPostCheckPolicy(
    val cooldownMs: Long = NEW_POST_CHECK_COOLDOWN_MS,
    val idleRecheckMs: Long = NEW_POST_IDLE_RECHECK_MS,
    val nowMs: () -> Long = SystemClock::elapsedRealtime,
)

internal val LocalNewPostCheckPolicy = compositionLocalOf { NewPostCheckPolicy() }

private data class PendingNewPosts(
    val page: FeedPage,
    val count: Int,
    val newestPostId: String,
)

internal fun filterTimelineEntries(
    entries: List<TimelineEntry>,
    filter: TimelineContentFilter,
    hideRecentLikes: Boolean = true,
): List<TimelineEntry> =
    entries.filter { entry ->
        when (entry) {
            is TimelineEntry.Gap -> true
            is TimelineEntry.Post ->
                ContentFilterEngine.evaluate(
                    status = entry.status,
                    rules = emptyList(),
                    filterAds = false,
                    contentFilter = filter,
                    hideRecentLikes = hideRecentLikes,
                ) == FilterDecision.Keep
        }
    }

@Composable
internal fun TimelineScreen(
    canFetch: Boolean,
    modifier: Modifier = Modifier,
    homeRetapTick: FeedRetap = FeedRetap(),
) {
    val app = LocalAppWorkspace.current
    Box(modifier.fillMaxSize()) {
        if (canFetch) {
            TimelineGroups(app, homeRetapTick)
        } else {
            Column {
                HomeHeader("微博")
                WeiboEmptyState("登录微博查看关注流") {
                    WeiboButton("官方登录", onClick = { app.navigate(AppPage.Login()) })
                }
            }
        }
    }
}

@Composable
private fun TimelineGroups(
    app: AppWorkspace,
    homeRetapTick: FeedRetap,
) {
    val groupId = app.selectedGroupId
    val groups = app.groups
    val selected = groups.firstOrNull { it.id == groupId }
    if (LocalHomePageActive.current) LaunchedEffect(app) { app.source.request { app.loadGroups() } }
    Column(Modifier.fillMaxSize()) {
        if (groupId != null && selected == null && !app.loadedGroups) {
            HomeHeader(ALL_FOLLOWED_LABEL)
            WeiboLoadingSkeleton(label = "正在读取分组")
        } else {
            key(app, selected?.id) { TimelineGroup(selected, homeRetapTick) }
        }
    }
}

@Composable
private fun TimelineGroup(
    group: FeedGroup?,
    homeRetapTick: FeedRetap,
    modifier: Modifier = Modifier,
) {
    val app = LocalAppWorkspace.current
    val feedKey = group?.let { "group:${it.id}" } ?: HOME_FEED
    val flow =
        remember(app, feedKey) {
            app.observeCards(app.repository.observeFeed(feedKey)) { feed ->
                feed.entries.filterIsInstance<TimelineEntry.Post>().map(TimelineEntry.Post::status)
            }
        }
    val feed by flow.collectAsState(initial = null)
    var contentFilter by rememberSaveable(feedKey) { mutableStateOf(TimelineContentFilter.All) }
    val scope = rememberSourceScope(app)
    val diagnostics = LocalReadingDiagnostics.current
    val checkPolicy = LocalNewPostCheckPolicy.current
    val requests =
        remember(app, group, checkPolicy) {
            TimelineRequests(
                app,
                scope,
                feedKey,
                group,
                enabled = true,
                diagnostics = diagnostics,
                checkPolicy = checkPolicy,
            )
        }
    val batch = feed
    val snapshot = batch?.data
    val list = remember(app, feedKey) { app.positions.getOrPut(feedKey) { LazyListState() } }
    if (LocalHomePageActive.current) {
        ReportIsolatedFeedIds(app, snapshot)
        LaunchedEffect(requests, snapshot != null) {
            if (snapshot != null) requests.loadInitial(snapshot)
        }
        LaunchedEffect(requests, app.publishedCount) { requests.readPublication() }
        LaunchedEffect(list, diagnostics) { diagnostics?.observe(list) }
        DisposableEffect(diagnostics) { onDispose { diagnostics?.stop() } }
        ObserveHomeRetap(feedKey, homeRetapTick, snapshot, list, requests)
    }
    Column(modifier.fillMaxSize()) {
        TimelineHeader(
            group,
            contentFilter,
        ) {
            requests.cancelOrderPosition()
            contentFilter = it
        }
        if (com.weiboreopen.app.design.LocalReaderStyle.current.feedReading.fastScroll) {
            FeedPositionSlider(list, requests::cancelOrderPosition)
        }
        TimelineBody(list, batch, contentFilter, requests, Modifier.weight(1f))
    }
}

@Composable
private fun ObserveHomeRetap(
    feedKey: String,
    homeRetapTick: FeedRetap,
    snapshot: RepositoryFeed?,
    list: LazyListState,
    requests: TimelineRequests,
) {
    val diagnostics = LocalReadingDiagnostics.current
    var handledRetap by remember(feedKey) { mutableStateOf(homeRetapTick.sequence) }
    LaunchedEffect(homeRetapTick.sequence) {
        if (homeRetapTick.sequence > handledRetap) {
            handledRetap = homeRetapTick.sequence
            requests.cancelOrderPosition()
            val order = snapshot?.preferences?.sortOrder ?: FeedSortOrder.NewestFirst
            if (homeRetapTick.refresh) {
                requests.refresh(userTriggered = true, currentTopId = newestStatusId(snapshot))
            }
            retapTopIndex(order, list.layoutInfo.totalItemsCount)?.let { target ->
                diagnostics?.positionOperation(list, ReadingPositionOperation.HomeRetap)
                list.animateScrollToItem(target)
            }
        }
    }
}

@Composable
private fun ReportIsolatedFeedIds(
    app: AppWorkspace,
    snapshot: RepositoryFeed?,
) {
    val scope = app.source.accountScope
    val scopedHeld = LocalReadingDiagnostics.current?.scopedHeldNeighbor
    if (BuildConfig.DEBUG && (scope == "loopback-isolated" || scope == scopedHeld)) {
        LaunchedEffect(snapshot?.entries) {
            val ids =
                snapshot
                    ?.entries
                    .orEmpty()
                    .filterIsInstance<TimelineEntry.Post>()
                    .joinToString(",") { it.status.id }
            android.util.Log.d("WeiboFixture", "isolated_feed_ids=$ids")
        }
    }
}

@Composable
private fun TimelineBody(
    list: LazyListState,
    batch: CardBatch<RepositoryFeed>?,
    contentFilter: TimelineContentFilter,
    requests: TimelineRequests,
    modifier: Modifier = Modifier,
) {
    val input = LocalReadingDiagnostics.current?.timelineInput ?: Modifier
    val triggerRefresh = { requests.refresh(userTriggered = true, currentTopId = newestStatusId(batch?.data)) }
    val reverse = batch?.data?.preferences?.sortOrder == FeedSortOrder.OldestFirst
    val atTop by remember(list, reverse) { derivedStateOf { list.atVisualTop(reverse) } }
    val pendingCount =
        requests.topNewPosts.pending
            ?.count
            ?.takeIf { atTop && requests.refreshBanner == null && !requests.refreshing }
    WeiboPullToRefreshBox(
        isRefreshing = requests.refreshing,
        onRefresh = triggerRefresh,
        enabled = true,
        modifier =
            modifier
                .fillMaxWidth()
                .then(input)
                .timelineScroll(list, requests::cancelOrderPosition),
    ) {
        TimelineListContent(list, batch, contentFilter, requests)
        TimelinePill(
            message = requests.refreshBanner,
            count = pendingCount,
            onClick = { requests.topNewPosts.apply(requests) },
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp),
        )
    }
}

@Composable
private fun TimelineListContent(
    list: LazyListState,
    batch: CardBatch<RepositoryFeed>?,
    contentFilter: TimelineContentFilter,
    requests: TimelineRequests,
) {
    val app = LocalAppWorkspace.current
    val readIds by app.readStatusIdsFlow.collectAsState(initial = emptySet())
    val snapshot = batch?.data
    val hideRecentLikes = com.weiboreopen.app.design.LocalReaderStyle.current.feedReading.hideRecentLikes
    val visibleEntries =
        remember(snapshot?.entries, snapshot?.preferences?.sortOrder, contentFilter, hideRecentLikes) {
            snapshot
                ?.let {
                    filterTimelineEntries(it.entries, contentFilter, hideRecentLikes)
                }.orEmpty()
        }
    when {
        snapshot == null || (snapshot.entries.isEmpty() && requests.refreshing) -> {
            WeiboLoadingSkeleton(label = "正在读取信息流")
        }
        visibleEntries.isEmpty() && requests.refreshError -> {
            WeiboErrorState("暂时无法加载信息流", requests::refresh)
        }
        visibleEntries.isEmpty() -> {
            val emptyText = if (contentFilter == TimelineContentFilter.All) "还没有微博" else "当前筛选下没有匹配的微博"
            WeiboEmptyState(emptyText) {
                if (snapshot.nextCursor != null) {
                    WeiboButton(
                        label = if (requests.loadingMore) "正在加载…" else "加载更早微博",
                        onClick = requests::more,
                        enabled = requests.enabled && !requests.loadingMore,
                    )
                }
            }
        }
        else -> {
            if (trackTimelinePosition()) {
                TimelinePosition(list, snapshot, visibleEntries, contentFilter, requests)
            }
            TimelineEntries(list, batch, visibleEntries, readIds, requests)
        }
    }
}

private class TimelineRequests(
    private val app: AppWorkspace,
    private val scope: CoroutineScope,
    val feedKey: String,
    private val group: FeedGroup?,
    val enabled: Boolean,
    private val diagnostics: ReadingDiagnostics?,
    checkPolicy: NewPostCheckPolicy = NewPostCheckPolicy(),
) {
    private val repository get() = app.repository
    var refreshing by mutableStateOf(false)
        private set
    var loadingMore by mutableStateOf(false)
        private set
    var refreshError by mutableStateOf(false)
        private set
    var refreshBanner by mutableStateOf<String?>(null)
        private set
    var fillingGapId by mutableStateOf<String?>(null)
        private set
    val topNewPosts = TopNewPostsMonitor(app, scope, feedKey, group, checkPolicy)
    private val pausedAutoGaps = mutableSetOf<String>()
    private var bannerToken = 0

    fun loadInitial(feed: RepositoryFeed) {
        val firstVisit = app.firstVisit(feedKey, feed.entries.isEmpty())
        val selected = app.consumeGroupRefresh(group?.id)
        val startup = feed.entries.isEmpty() && group == null && app.consumeStartupRefresh()
        val shouldRefresh = firstVisit || selected || startup
        if (enabled && shouldRefresh) refresh()
    }

    fun readPublication() {
        if (enabled && group == null && app.hasNewPublication()) refresh()
    }

    fun refresh(
        userTriggered: Boolean = false,
        currentTopId: String? = null,
    ) = request(
        refresh = true,
        onSuccess = { result ->
            if (userTriggered && result is WeiboResult.Success) {
                val posts = (result.value as? com.weiboreopen.core.FeedPage)?.visiblePosts.orEmpty()
                val newestAfter = posts.firstOrNull()?.id
                val noNew = newestAfter == null || (currentTopId != null && newestAfter == currentTopId)
                if (noNew) {
                    showRefreshBanner("已是最新内容")
                } else if (currentTopId != null) {
                    val fresh = posts.indexOfFirst { it.id == currentTopId }.takeIf { it > 0 } ?: posts.size
                    showRefreshBanner("已更新 $fresh 条新微博")
                }
            }
        },
    ) { repository.refresh(feedKey, group) }

    private fun showRefreshBanner(text: String) {
        val token = ++bannerToken
        refreshBanner = text
        scope.launch {
            delay(REFRESH_BANNER_MS)
            if (bannerToken == token) refreshBanner = null
        }
    }

    val isIdleForPaging: Boolean
        get() = orderAnchor == null && !loadingMore && !refreshing

    fun more(list: LazyListState? = null) {
        if (!enabled || loadingMore) return
        request(refresh = false) { repository.loadMore(feedKey, group) }
        if (list != null) olderAnchor.capture(list)
    }

    fun fill(
        gapId: String,
        automatic: Boolean = false,
    ) {
        if (!enabled || loadingMore || refreshing) return
        if (automatic && gapId in pausedAutoGaps) return
        if (!automatic) pausedAutoGaps.remove(gapId)
        cancelOrderPosition()
        loadingMore = true
        fillingGapId = gapId
        scope.launch {
            try {
                fillGapBurst(gapId, automatic)
            } finally {
                fillingGapId = null
                loadingMore = false
            }
        }
    }

    private suspend fun fillGapBurst(
        gapId: String,
        automatic: Boolean,
    ) {
        var attempt = 0
        var active = true
        while (active && attempt < GAP_FILL_BURST_PAGES) {
            val outcome = repository.fillGap(feedKey, gapId, group)
            if (outcome is WeiboResult.Failure) {
                pausedAutoGaps.add(gapId)
                if (!automatic) app.notice("暂时无法补齐，请重试")
                active = false
            } else {
                val remaining =
                    repository
                        .observeFeed(feedKey)
                        .first()
                        .entries
                        .any { it is TimelineEntry.Gap && it.gap.gapId == gapId }
                if (!remaining) {
                    pausedAutoGaps.remove(gapId)
                    active = false
                } else if (attempt == GAP_FILL_BURST_PAGES - 1) {
                    pausedAutoGaps.add(gapId)
                    active = false
                } else {
                    delay(GAP_FILL_PACE_MS)
                }
            }
            attempt++
        }
    }

    internal val pausedGaps: Set<String> get() = pausedAutoGaps

    var orderAnchor by mutableStateOf<Pair<FeedSortOrder, OrderSwitchAnchor>?>(null)
        private set

    var retainedOrder by mutableStateOf<OrderLayoutRetention?>(null)

    val hideUndoPosition = HideUndoPosition()
    val olderAnchor = ReverseOlderLoadAnchor()

    private var positionGeneration = 0

    fun cancelOrderPosition() {
        positionGeneration++
        orderAnchor = null
        retainedOrder = null
        hideUndoPosition.clear()
    }

    fun releaseRetainedOrder(retention: OrderLayoutRetention) {
        if (retainedOrder === retention) retainedOrder = null
    }

    fun consumeOrderAnchor() {
        orderAnchor = null
    }

    fun beginOrderSwitch(
        order: FeedSortOrder,
        anchor: OrderSwitchAnchor,
        list: LazyListState,
    ) {
        if (orderAnchor != null) return
        hideUndoPosition.clear()
        positionGeneration++
        retainedOrder = null
        diagnostics?.before(list, anchor)
        orderAnchor = order to anchor
    }

    suspend fun restoreOrder(
        list: LazyListState,
        index: Int,
        anchor: OrderSwitchAnchor,
        returning: Boolean = false,
    ) {
        val generation = positionGeneration
        list.restoreOrderAnchor(index, anchor, diagnostics.takeUnless { returning })
        if (positionGeneration == generation && (returning || orderAnchor?.second == anchor)) {
            retainedOrder = OrderLayoutRetention.start(list, anchor)
        }
    }

    private fun request(
        refresh: Boolean,
        onSuccess: ((WeiboResult<*>) -> Unit)? = null,
        operation: suspend () -> WeiboResult<*>,
    ) {
        if (!enabled || (if (refresh) refreshing else loadingMore)) return
        cancelOrderPosition()
        if (refresh) {
            refreshing = true
            refreshError = false
            topNewPosts.markFresh()
        } else {
            loadingMore = true
        }
        scope.launch {
            try {
                val outcome = operation()
                if (outcome is WeiboResult.Failure) {
                    if (refresh) refreshError = true
                    if (refresh) {
                        scope.launch {
                            app.snackbar.currentSnackbarData?.dismiss()
                            val result = app.snackbar.showSnackbar("暂时无法更新，请重试", actionLabel = "重试")
                            if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) refresh()
                        }
                    } else {
                        app.notice("暂时无法更新，请重试")
                    }
                } else {
                    if (refresh) topNewPosts.markFresh()
                    onSuccess?.invoke(outcome)
                }
            } finally {
                if (refresh) refreshing = false else loadingMore = false
            }
        }
    }
}

private class TopNewPostsMonitor(
    private val app: AppWorkspace,
    private val scope: CoroutineScope,
    private val feedKey: String,
    private val group: FeedGroup?,
    private val policy: NewPostCheckPolicy,
) {
    var pending by mutableStateOf<PendingNewPosts?>(null)
        private set
    var revealNewestId by mutableStateOf<String?>(null)
        private set
    private var checking = false
    private var applying = false
    private var lastCheckElapsedMs = policy.nowMs()

    fun markFresh() {
        pending = null
        lastCheckElapsedMs = policy.nowMs()
    }

    fun check(
        snapshot: RepositoryFeed,
        contentFilter: TimelineContentFilter,
        hideRecentLikes: Boolean,
        canCheck: Boolean,
    ) {
        val currentNewestId = newestStatusId(snapshot) ?: return
        val now = policy.nowMs()
        val blocked = !canCheck || checking || applying || pending != null
        if (blocked || now - lastCheckElapsedMs < policy.cooldownMs) return
        checking = true
        lastCheckElapsedMs = now
        scope.launch {
            try {
                val result = app.repository.peekLatestPage(group)
                if (result is WeiboResult.Success) {
                    val rules = app.repository.observeMuteRules().first()
                    val filtered =
                        ContentFilterEngine.filterFeed(
                            posts = result.value.posts,
                            rules = rules,
                            hiddenIds = emptySet(),
                            filterAds = snapshot.preferences.filterAds,
                            contentFilter = contentFilter,
                            hideRecentLikes = hideRecentLikes,
                        )
                    val newer = filtered.visiblePosts.filter { compareStatusIds(it.id, currentNewestId) > 0 }
                    val newestId = newer.maxWithOrNull { left, right -> compareStatusIds(left.id, right.id) }?.id
                    if (newer.isNotEmpty() && newestId != null) {
                        pending = PendingNewPosts(result.value, newer.size, newestId)
                    }
                }
            } finally {
                checking = false
            }
        }
    }

    fun apply(requests: TimelineRequests) {
        val ready = pending ?: return
        if (applying || requests.refreshing) return
        applying = true
        pending = null
        lastCheckElapsedMs = policy.nowMs()
        requests.cancelOrderPosition()
        scope.launch {
            try {
                app.repository.applyRefreshPage(feedKey, ready.page)
                revealNewestId = ready.newestPostId
            } finally {
                applying = false
            }
        }
    }

    fun clearReveal() {
        revealNewestId = null
    }
}

@Composable
private fun TimelineHeader(
    group: FeedGroup?,
    filter: TimelineContentFilter,
    onFilter: (TimelineContentFilter) -> Unit,
) {
    val app = LocalAppWorkspace.current
    HomeHeader(
        title = (group?.name ?: ALL_FOLLOWED_LABEL) + " ▾",
        modifier = Modifier.padding(horizontal = 2.dp),
        onTitleClick = { app.groupPickerOpen = true },
        titleClickLabel = FEED_SCOPE_ACTION,
    ) {
        TimelineFilterMenu(filter, onFilter)
        com.weiboreopen.app.ui.components
            .SocialIconButton(SocialGlyph.Search, { app.navigate(AppPage.Search("")) })
    }
}

@Composable
private fun TimelineFilterMenu(
    filter: TimelineContentFilter,
    onFilter: (TimelineContentFilter) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val colors = LocalWeiboColors.current
    val activeIndicator = filter != TimelineContentFilter.All
    Box {
        com.weiboreopen.app.ui.components.SocialIconButton(
            SocialGlyph.Filter,
            { open = true },
            label = "内容筛选",
            tint = if (activeIndicator) colors.accent else colors.textSecondary,
        )
        if (activeIndicator) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .size(6.dp)
                    .background(colors.accent, CircleShape),
            )
        }
        com.weiboreopen.app.design.WeiboDropdownMenu(open, { open = false }) {
            TimelineContentFilter.entries.forEach { option ->
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(if (filter == option) "✓ " + option.label() else option.label()) },
                    onClick = {
                        onFilter(option)
                        open = false
                    },
                )
            }
        }
    }
}

private fun TimelineContentFilter.label(): String =
    when (this) {
        TimelineContentFilter.All -> "全部"
        TimelineContentFilter.OriginalOnly -> "原创"
        TimelineContentFilter.ImagesOnly -> "图片"
        TimelineContentFilter.VideosOnly -> "视频"
    }

private fun TimelineRequests.refreshAfterRestore(app: AppWorkspace) {
    if (enabled && feedKey == HOME_FEED && app.consumeStartupRefresh()) refresh()
}

@Composable
private fun trackTimelinePosition() =
    LocalHomePageActive.current || LocalTimelineVisibility.current == TimelineVisibility.Drawer

@Composable
private fun TimelinePosition(
    list: LazyListState,
    feed: RepositoryFeed,
    entries: List<TimelineEntry>,
    filter: TimelineContentFilter,
    requests: TimelineRequests,
) {
    val app = LocalAppWorkspace.current
    val diagnostics = LocalReadingDiagnostics.current
    val feedKey = requests.feedKey
    val latestFeed by rememberUpdatedState(feed)
    var restored by remember { mutableStateOf(false) }
    ObserveOrderSwitch(list, feed.preferences.sortOrder, requests, restored)
    val switching = requests.orderAnchor
    LaunchedEffect(list, entries, filter, feed.preferences.sortOrder, switching) {
        if (switching == null && restored) return@LaunchedEffect
        val order = feed.preferences.sortOrder
        if (switching != null && switching.first != order) return@LaunchedEffect
        list.awaitTimelineLayout(order)
        val departure = app.pendingFeedReturn
        val returning = departure?.takeIf { it.matches(feedKey, filter) }
        val target = switching?.second ?: returning?.anchor
        if (target != null) {
            feed.visibleIndex(entries, target.statusId)?.let { index ->
                requests.restoreOrder(list, index, target, returning = switching == null)
            }
        } else if (feedKey !in app.restoredFeeds) {
            list.restoreSavedPosition(feed, entries, diagnostics)
        }
        if (switching != null) {
            diagnostics?.positionOperation(list, ReadingPositionOperation.OrderConsumed)
            requests.consumeOrderAnchor()
        }
        if (!restored) {
            app.restoredFeeds.add(feedKey)
            if (app.pendingFeedReturn === departure) app.pendingFeedReturn = null
            restored = true
            requests.refreshAfterRestore(app)
        }
    }
    ObserveSettledAnchor(list, feed, requests, restored)
    RetainOrderPosition(list, requests)
    CaptureFeedDeparture(list, feed, filter, requests)
    RestoreHideUndoPosition(list, feed, entries, requests.hideUndoPosition)
    ObserveOlderAnchor(list, entries, feed.preferences.sortOrder, requests)
    DisposableEffect(list) {
        onDispose {
            if (restored && requests.orderAnchor == null) {
                list.anchorFor(feedKey, latestFeed)?.let(app::saveAnchor)
            }
        }
    }
    ObserveFeedRequests(list, feed, entries, filter, requests, restored)
}

@Composable
private fun ObserveFeedRequests(
    list: LazyListState,
    feed: RepositoryFeed,
    entries: List<TimelineEntry>,
    filter: TimelineContentFilter,
    requests: TimelineRequests,
    restored: Boolean,
) {
    if (!LocalHomePageActive.current) return
    ObserveOlderEdge(list, feed, requests, restored)
    ObserveVisibleGaps(list, entries, feed.preferences.sortOrder == FeedSortOrder.OldestFirst, requests, restored)
    ObserveTopNewPosts(list, feed, entries, filter, requests, restored)
}

@Composable
private fun ObserveOlderAnchor(
    list: LazyListState,
    entries: List<TimelineEntry>,
    order: FeedSortOrder,
    requests: TimelineRequests,
) {
    SideEffect { requests.olderAnchor.sync(list, entries, order, requests.loadingMore) }
    LaunchedEffect(list, requests.loadingMore) {
        if (requests.loadingMore) {
            snapshotFlow { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }
                .collect { requests.olderAnchor.capture(list) }
        }
    }
}

@Composable
private fun ObserveOrderSwitch(
    list: LazyListState,
    order: FeedSortOrder,
    requests: TimelineRequests,
    restored: Boolean,
) {
    var appliedOrder by remember(list) { mutableStateOf(order) }
    var lastFocusedAnchor by remember(list) { mutableStateOf<OrderSwitchAnchor?>(null) }
    if (restored && order != appliedOrder) {
        val anchor =
            if (list.layoutInfo.reverseLayout == (appliedOrder == FeedSortOrder.OldestFirst)) {
                list.focusedOrderAnchor() ?: lastFocusedAnchor
            } else {
                lastFocusedAnchor
            }
        appliedOrder = order
        if (anchor != null) requests.beginOrderSwitch(order, anchor, list)
    }
    LaunchedEffect(list, appliedOrder) {
        snapshotFlow {
            if (list.layoutInfo.reverseLayout == (appliedOrder == FeedSortOrder.OldestFirst)) {
                list.focusedOrderAnchor()
            } else {
                null
            }
        }.collect { anchor -> if (anchor != null) lastFocusedAnchor = anchor }
    }
}

@Composable
private fun ObserveSettledAnchor(
    list: LazyListState,
    feed: RepositoryFeed,
    requests: TimelineRequests,
    restored: Boolean,
) {
    val app = LocalAppWorkspace.current
    val diagnostics = LocalReadingDiagnostics.current
    val latestFeed by rememberUpdatedState(feed)
    LaunchedEffect(list, restored) {
        if (!restored) return@LaunchedEffect
        snapshotFlow {
            if (list.isScrollInProgress ||
                requests.orderAnchor != null
            ) {
                null
            } else {
                list.anchorFor(requests.feedKey, latestFeed)
            }
        }.collectLatest { anchor ->
            if (anchor != null) {
                delay(ANCHOR_SETTLE_MS)
                diagnostics?.positionOperation(list, ReadingPositionOperation.AnchorSave)
                app.saveAnchor(anchor)
            }
        }
    }
}

@Composable
private fun RestoreHideUndoPosition(
    list: LazyListState,
    feed: RepositoryFeed,
    entries: List<TimelineEntry>,
    position: HideUndoPosition,
) {
    val app = LocalAppWorkspace.current
    DisposableEffect(list, position) {
        position.list = list
        app.hideUndoPosition = position
        onDispose {
            position.clear()
            position.list = null
            if (app.hideUndoPosition === position) app.hideUndoPosition = null
        }
    }
    SideEffect { position.restore(entries, feed.preferences.sortOrder) }
}

@Composable
private fun CaptureFeedDeparture(
    list: LazyListState,
    feed: RepositoryFeed,
    filter: TimelineContentFilter,
    requests: TimelineRequests,
) {
    val app = LocalAppWorkspace.current
    val latestOrder by rememberUpdatedState(feed.preferences.sortOrder)
    val latestFilter by rememberUpdatedState(filter)
    DisposableEffect(list, requests) {
        val capture = {
            list.focusedOrderAnchor()?.let { anchor ->
                FeedReturnPosition(requests.feedKey, latestOrder, latestFilter, anchor)
            }
        }
        app.captureFeedDeparture = capture
        onDispose {
            if (app.captureFeedDeparture === capture) app.captureFeedDeparture = null
        }
    }
}

@Composable
private fun ObserveOlderEdge(
    list: LazyListState,
    feed: RepositoryFeed,
    requests: TimelineRequests,
    restored: Boolean,
) {
    val latestFeed by rememberUpdatedState(feed)
    val readyToLoad by rememberUpdatedState(restored)
    val preRead = com.weiboreopen.app.design.LocalReaderStyle.current.feedReading.preRead
    var dragging by remember(list) { mutableStateOf(false) }
    var userScroll by remember(list) { mutableStateOf(false) }
    LaunchedEffect(list) {
        list.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> {
                    dragging = true
                    userScroll = true
                }
                is DragInteraction.Stop, is DragInteraction.Cancel -> dragging = false
            }
        }
    }
    val reverse = feed.preferences.sortOrder == FeedSortOrder.OldestFirst
    LaunchedEffect(list, reverse, preRead) {
        var requestedThisScroll = false
        snapshotFlow {
            Triple(
                list.isScrollInProgress,
                userScroll && requests.retainedOrder == null,
                list.nearOlderEdge(preRead, reverse),
            )
        }.collect { (scrolling, userDriven, atEdge) ->
            if (!scrolling) {
                requestedThisScroll = false
                if (!dragging) userScroll = false
            }
            val canRequest =
                readyToLoad &&
                    requests.isIdleForPaging &&
                    !requestedThisScroll &&
                    latestFeed.nextCursor != null
            val activeEdge = scrolling && userDriven && atEdge
            if (activeEdge && canRequest) {
                requestedThisScroll = true
                requests.more(list)
            }
        }
    }
}

@Composable
private fun ObserveVisibleGaps(
    list: LazyListState,
    entries: List<TimelineEntry>,
    reverse: Boolean,
    requests: TimelineRequests,
    restored: Boolean,
) {
    val latestEntries by rememberUpdatedState(entries)
    val latestReverse by rememberUpdatedState(reverse)
    val ready by rememberUpdatedState(restored)
    LaunchedEffect(list, requests) {
        snapshotFlow {
            if (ready && requests.isIdleForPaging) {
                nearestGapForAutoFill(list, latestEntries, latestReverse, requests.pausedGaps)
            } else {
                null
            }
        }.collectLatest { gapId ->
            if (gapId != null) requests.fill(gapId, automatic = true)
        }
    }
}

private fun nearestGapForAutoFill(
    list: LazyListState,
    entries: List<TimelineEntry>,
    reverse: Boolean,
    pausedGaps: Set<String>,
): String? {
    val visible = list.layoutInfo.visibleItemsInfo
    val prefix = if (reverse) 1 else 0
    val range =
        visible.takeIf { it.isNotEmpty() && entries.isNotEmpty() }?.let { items ->
            val minIdx = (items.minOf { it.index } - prefix - GAP_LOOKAHEAD_ITEMS).coerceAtLeast(0)
            val maxIdx = (items.maxOf { it.index } - prefix + GAP_LOOKAHEAD_ITEMS).coerceAtMost(entries.lastIndex)
            (minIdx..maxIdx).takeIf { minIdx <= maxIdx }
        }
    return range?.let { bounds ->
        entries
            .subList(bounds.first, bounds.last + 1)
            .filterIsInstance<TimelineEntry.Gap>()
            .map { it.gap }
            .firstOrNull { !it.isLoading && it.gapId !in pausedGaps }
            ?.gapId
    }
}

@Composable
private fun ObserveTopNewPosts(
    list: LazyListState,
    feed: RepositoryFeed,
    entries: List<TimelineEntry>,
    filter: TimelineContentFilter,
    requests: TimelineRequests,
    restored: Boolean,
) {
    val latestFeed by rememberUpdatedState(feed)
    val latestFilter by rememberUpdatedState(filter)
    val hideRecentLikes = com.weiboreopen.app.design.LocalReaderStyle.current.feedReading.hideRecentLikes
    val latestHideLikes by rememberUpdatedState(hideRecentLikes)
    val policy = LocalNewPostCheckPolicy.current
    val reverse = feed.preferences.sortOrder == FeedSortOrder.OldestFirst
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    fun triggerCheck() {
        val canCheck = restored && requests.enabled && !requests.refreshing && !requests.loadingMore
        requests.topNewPosts.check(latestFeed, latestFilter, latestHideLikes, canCheck)
    }

    LaunchedEffect(list, reverse, restored, policy) {
        if (!restored) return@LaunchedEffect
        snapshotFlow { list.atVisualTop(reverse) && !list.isScrollInProgress }
            .collectLatest { atTop ->
                if (!atTop) return@collectLatest
                triggerCheck()
                while (policy.idleRecheckMs > 0L) {
                    delay(policy.idleRecheckMs)
                    triggerCheck()
                }
            }
    }
    DisposableEffect(lifecycle, list, reverse, restored) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME && list.atVisualTop(reverse)) {
                    triggerCheck()
                }
            }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    ObserveNewPostReveal(list, entries, feed.preferences.sortOrder, requests)
}

@Composable
private fun ObserveNewPostReveal(
    list: LazyListState,
    entries: List<TimelineEntry>,
    order: FeedSortOrder,
    requests: TimelineRequests,
) {
    val revealId = requests.topNewPosts.revealNewestId
    LaunchedEffect(revealId, entries, order) {
        if (revealId != null && entries.any { it is TimelineEntry.Post && it.status.id == revealId }) {
            requests.topNewPosts.clearReveal()
            retapTopIndex(order, list.layoutInfo.totalItemsCount)?.let { target ->
                list.animateScrollToItem(target)
            }
        }
    }
}

private fun LazyListState.atVisualTop(reverse: Boolean): Boolean =
    if (reverse) !canScrollForward else !canScrollBackward

private suspend fun LazyListState.restoreSavedPosition(
    feed: RepositoryFeed,
    entries: List<TimelineEntry>,
    diagnostics: ReadingDiagnostics?,
) {
    val anchor = feed.anchor ?: return
    val index = feed.visibleIndex(entries, anchor.anchorStatusId) ?: return
    diagnostics?.positionOperation(this, ReadingPositionOperation.InitialRestore)
    scrollToItem(index, anchor.anchorOffsetPx)
    awaitMeasuredTarget(index, anchor.anchorStatusId, offset = anchor.anchorOffsetPx)
}

private fun TimelineRequests.retainTextPosition(
    list: LazyListState,
    postId: String,
    change: TimelineTextChange,
) {
    val automatic = change == TimelineTextChange.CacheHit
    val keepExisting = automatic && retainedOrder != null
    if (orderAnchor != null || list.isScrollInProgress || keepExisting) return
    val layout = list.layoutInfo
    val item = layout.visibleItemsInfo.firstOrNull { it.key == "post:$postId" } ?: return
    val top = layout.physicalTop(item)
    if (change == TimelineTextChange.Collapse && top < 0) {
        // The old top can be screens away. Keep the bottom in reverse, or reveal the summary in normal order.
        retainedOrder = null
        if (!layout.reverseLayout) list.requestScrollToItem(item.index)
    } else {
        val anchor = if (automatic) list.focusedOrderAnchor() else OrderSwitchAnchor(postId, top)
        if (anchor != null) retainedOrder = OrderLayoutRetention.start(list, anchor)
    }
}

@Composable
private fun RetainOrderPosition(
    list: LazyListState,
    requests: TimelineRequests,
) {
    val covered = LocalTimelineVisibility.current == TimelineVisibility.Covered
    val retention = requests.retainedOrder
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    SideEffect {
        if (covered) requests.cancelOrderPosition()
    }
    LaunchedEffect(list, retention, covered) {
        if (retention != null && !covered) {
            retention.observe(list) { requests.retainedOrder === retention }
            requests.releaseRetainedOrder(retention)
        }
    }
    DisposableEffect(requests, lifecycle) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_STOP) requests.cancelOrderPosition()
            }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            requests.cancelOrderPosition()
        }
    }
}

private fun RepositoryFeed.visibleIndex(
    entries: List<TimelineEntry>,
    id: String,
): Int? = visibleAnchorIndex(entries, id, preferences.sortOrder)

private const val PRE_READ_DISTANCE = 2

private fun LazyListState.nearOlderEdge(
    preRead: Boolean,
    reverse: Boolean,
): Boolean =
    if (reverse) {
        !canScrollBackward ||
            (preRead && (layoutInfo.visibleItemsInfo.firstOrNull()?.index ?: Int.MAX_VALUE) <= PRE_READ_DISTANCE)
    } else {
        !canScrollForward ||
            (
                preRead &&
                    (layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >=
                    layoutInfo.totalItemsCount - 1 - PRE_READ_DISTANCE
            )
    }

internal data class OrderSwitchAnchor(
    val statusId: String,
    val physicalTop: Int,
)

internal data class FeedReturnPosition(
    val feedKey: String,
    val order: FeedSortOrder,
    val filter: TimelineContentFilter,
    val anchor: OrderSwitchAnchor,
) {
    fun matches(
        key: String,
        contentFilter: TimelineContentFilter,
    ): Boolean = feedKey == key && filter == contentFilter
}

internal fun LazyListState.focusedOrderAnchor(): OrderSwitchAnchor? {
    val layout = layoutInfo
    val center = (layout.viewportStartOffset + layout.viewportEndOffset) / 2
    val focused =
        layout.visibleItemsInfo
            .asSequence()
            .filter { it.key.toString().startsWith("post:") }
            .minByOrNull { item -> kotlin.math.abs(center - center.coerceIn(item.offset, item.offset + item.size)) }
            ?: return null
    return OrderSwitchAnchor(
        focused.key.toString().removePrefix("post:"),
        layout.physicalTop(focused),
    )
}

private suspend fun LazyListState.awaitTimelineLayout(order: FeedSortOrder) {
    snapshotFlow { layoutInfo }.first {
        it.visibleItemsInfo.isNotEmpty() && it.reverseLayout == (order == FeedSortOrder.OldestFirst)
    }
}

internal suspend fun LazyListState.restoreOrderAnchor(
    index: Int,
    anchor: OrderSwitchAnchor,
    diagnostics: ReadingDiagnostics? = null,
) {
    // Keep the same absolute top edge, even if the measured card height changes.
    diagnostics?.positionOperation(this, ReadingPositionOperation.OrderScrollTo)
    scrollToItem(index)
    val key = "post:${anchor.statusId}"
    val layout = awaitMeasuredTarget(index, anchor.statusId)
    val item = layout.visibleItemsInfo.firstOrNull { it.key == key } ?: return
    val delta = layout.physicalTop(item) - anchor.physicalTop
    val requested = if (layout.reverseLayout) -delta else delta
    diagnostics?.positionOperation(this, ReadingPositionOperation.OrderScrollBy)
    val consumed = scrollBy(requested.toFloat())
    diagnostics?.restored(this, index, anchor, requested, consumed)
}

internal fun androidx.compose.foundation.lazy.LazyListLayoutInfo.physicalTop(
    item: androidx.compose.foundation.lazy.LazyListItemInfo,
): Int =
    if (reverseLayout) {
        viewportSize.height - beforeContentPadding - item.offset - item.size
    } else {
        item.offset + beforeContentPadding
    }

private fun LazyListState.anchorFor(
    feedKey: String,
    feed: RepositoryFeed,
): FeedReadAnchor? {
    val visible =
        layoutInfo.visibleItemsInfo
            .filter { it.key.toString().startsWith("post:") }
            .minByOrNull { it.index } ?: return null
    val statusId = visible.key.toString().removePrefix("post:")
    return if (feed.entries.any { it is TimelineEntry.Post && it.status.id == statusId }) {
        FeedReadAnchor(feedKey, statusId, -visible.offset, 0)
    } else {
        null
    }
}

private fun isFixtureTimeline(
    scope: String,
    scopedHeld: String?,
): Boolean = BuildConfig.DEBUG && (scope == "loopback" || scope == "loopback-isolated" || scope == scopedHeld)

private fun Modifier.fixtureTag(
    enabled: Boolean,
    id: String,
): Modifier = if (enabled) testTag("fixture_post_$id") else this

@Suppress("LongParameterList") // Feed entries render filtered items with read markers and pagination actions.
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun TimelineEntries(
    list: LazyListState,
    batch: CardBatch<RepositoryFeed>,
    entries: List<TimelineEntry>,
    readIds: Set<String>,
    requests: TimelineRequests,
) {
    val feed = batch.data
    val reverse = feed.preferences.sortOrder == FeedSortOrder.OldestFirst
    val scope = LocalAppWorkspace.current.source.accountScope
    val fixture = isFixtureTimeline(scope, LocalReadingDiagnostics.current?.scopedHeldNeighbor)
    val imageMotion = rememberTimelineImageMotion(list)
    var keepOlderEndReserve by remember(requests.feedKey) { mutableStateOf(false) }
    if (feed.nextCursor != null) keepOlderEndReserve = true
    LazyColumn(
        imageMotion.observe(
            Modifier
                .fillMaxSize()
                .background(LocalWeiboColors.current.surface)
                .then(if (fixture) Modifier.semantics { testTagsAsResourceId = true } else Modifier),
        ),
        state = list,
        reverseLayout = reverse,
        contentPadding = PaddingValues(bottom = LocalHomeDockPadding.current),
    ) {
        if (reverse) {
            item(key = "older-end", contentType = "page") {
                if (feed.nextCursor != null) {
                    TimelineMore(
                        enabled = requests.enabled && !requests.loadingMore,
                        loading = requests.loadingMore,
                        onLoadMore = { requests.more(list) },
                    )
                } else {
                    Spacer(Modifier.fillMaxWidth().height(if (keepOlderEndReserve) 48.dp else 1.dp))
                }
            }
        }
        items(entries, key = ::timelineEntryKey, contentType = {
            if (it is TimelineEntry.Post) "post" else "gap"
        }) { entry ->
            TimelineEntryItem(entry, batch, imageMotion, fixture, readIds, requests, list)
        }
        if (!reverse && feed.nextCursor != null) {
            item(key = "older-end", contentType = "page") {
                TimelineMore(
                    enabled = requests.enabled && !requests.loadingMore,
                    loading = requests.loadingMore,
                    onLoadMore = { requests.more(list) },
                )
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun TimelineEntryItem(
    entry: TimelineEntry,
    batch: CardBatch<RepositoryFeed>,
    imageMotion: TimelineImageMotion,
    fixture: Boolean,
    readIds: Set<String>,
    requests: TimelineRequests,
    list: LazyListState,
) {
    when (entry) {
        is TimelineEntry.Post ->
            CompositionLocalProvider(LocalTimelineImageMotion provides imageMotion.isMoving) {
                val card =
                    rememberTimelineCard(batch.cards.getValue(entry.status.id)) { change ->
                        requests.retainTextPosition(list, entry.status.id, change)
                    }
                AppStatusCard(
                    card,
                    modifier = Modifier.fixtureTag(fixture, entry.status.id),
                    readDimmed = entry.status.id in readIds,
                )
            }
        is TimelineEntry.Gap ->
            Column(Modifier.fillMaxWidth()) {
                WeiboGapFillBanner(
                    label = "中间还有未读微博 · 点此补齐",
                    loading = entry.gap.isLoading || requests.fillingGapId == entry.gap.gapId,
                    onClick = { requests.fill(entry.gap.gapId) },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
                WeiboHairlineDivider()
            }
    }
}

private const val REFRESH_BANNER_MS = 1800L

internal fun retapTopIndex(
    order: FeedSortOrder,
    totalItems: Int,
): Int? =
    when {
        totalItems <= 0 -> null
        order == FeedSortOrder.OldestFirst -> totalItems - 1
        else -> 0
    }

internal fun newestStatusId(feed: RepositoryFeed?): String? {
    val entries = feed?.entries ?: return null
    val newest =
        if (feed.preferences.sortOrder == FeedSortOrder.OldestFirst) {
            entries.lastOrNull { it is TimelineEntry.Post }
        } else {
            entries.firstOrNull { it is TimelineEntry.Post }
        }
    return (newest as? TimelineEntry.Post)?.status?.id
}

private data class TimelineNotice(
    val text: String,
    val actionable: Boolean,
)

@Composable
internal fun TimelinePill(
    message: String?,
    count: Int?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    val fade = if (rememberReducedMotion()) snap<Float>() else Motion.FadeFast
    val notice =
        when {
            message != null -> TimelineNotice(message, false)
            count != null && count > 0 -> TimelineNotice("加载最新的${count}条微博", true)
            else -> null
        }
    AnimatedContent(
        targetState = notice,
        modifier = modifier,
        contentAlignment = Alignment.TopCenter,
        transitionSpec = { (fadeIn(fade) togetherWith fadeOut(fade)).using(null) },
        label = "TimelinePill",
    ) { item ->
        if (item != null) {
            val action =
                if (item.actionable && item == notice) {
                    Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                }
            val ink = if (item.actionable) colors.onAccent else colors.textPrimary
            Surface(
                modifier = action,
                shape = CircleShape,
                color = if (item.actionable) colors.accent else colors.glassSurface,
                shadowElevation = 6.dp,
            ) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (item.actionable) Text("↑", color = ink, style = WeiboTypography.labelMedium)
                    Text(
                        item.text,
                        color = ink,
                        style = WeiboTypography.tabularLabel.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }
    }
}

@Composable
private fun FeedPositionSlider(
    list: LazyListState,
    onStart: () -> Unit,
) {
    val total = list.layoutInfo.totalItemsCount
    if (total <= 1) return
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val diagnostics = LocalReadingDiagnostics.current
    var drag by remember { mutableStateOf<Float?>(null) }
    androidx.compose.material3.Slider(
        value = drag ?: list.firstVisibleItemIndex.toFloat().coerceAtMost((total - 1).toFloat()),
        onValueChange = {
            onStart()
            drag = it
        },
        onValueChangeFinished = {
            val index = drag?.toInt()?.coerceIn(0, list.layoutInfo.totalItemsCount.coerceAtLeast(1) - 1)
            drag = null
            if (index != null) {
                scope.launch {
                    diagnostics?.positionOperation(list, ReadingPositionOperation.Slider)
                    list.scrollToItem(index)
                }
            }
        },
        valueRange = 0f..(total - 1).toFloat(),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    )
}

private fun timelineEntryKey(entry: TimelineEntry): String =
    when (entry) {
        is TimelineEntry.Post -> "post:${entry.status.id}"
        is TimelineEntry.Gap -> "gap:${entry.gap.gapId}"
    }

@Composable
private fun TimelineMore(
    enabled: Boolean,
    loading: Boolean,
    onLoadMore: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onLoadMore)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (loading) "正在加载更早微博…" else "加载更早微博",
            color = if (enabled) colors.accent else colors.textTertiary,
            style = WeiboTypography.labelMedium,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}
