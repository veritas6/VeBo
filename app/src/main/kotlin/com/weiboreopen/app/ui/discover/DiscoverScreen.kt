package com.weiboreopen.app.ui.discover

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.AppStatusCard
import com.weiboreopen.app.LocalHomeDockPadding
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboAdaptiveContainer
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboButtonVariant
import com.weiboreopen.app.design.WeiboColors
import com.weiboreopen.app.design.WeiboDestructiveDialog
import com.weiboreopen.app.design.WeiboEmptyState
import com.weiboreopen.app.design.WeiboErrorState
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboLoadingSkeleton
import com.weiboreopen.app.design.WeiboPullToRefreshBox
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.pressScaleClickable
import com.weiboreopen.app.design.trailingFooterItem
import com.weiboreopen.app.ui.components.CompactSearchField
import com.weiboreopen.app.ui.components.SearchFieldStyle
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIcon
import com.weiboreopen.app.ui.components.SocialIconButton
import com.weiboreopen.app.ui.profile.UserRelationRow

/** Use [DiscoverUiState.beginSearch] when handling [DiscoverAction.SubmitSearch]. */
@Composable
internal fun DiscoverScreen(
    state: DiscoverUiState,
    onAction: (DiscoverAction) -> Unit,
    lists: DiscoverLists,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val submit: (String) -> Unit = { input ->
        val term = input.trim()
        if (term.isNotEmpty()) {
            focus.clearFocus()
            keyboard?.hide()
            onAction(DiscoverAction.SubmitSearch(term))
        }
    }
    WeiboAdaptiveContainer(modifier.fillMaxSize().background(LocalWeiboColors.current.background).imePadding()) {
        Column(Modifier.fillMaxSize()) {
            CompactSearchField(
                state.query,
                { onAction(DiscoverAction.ChangeQuery(it)) },
                "搜索用户和微博",
                Modifier.padding(horizontal = WeiboSpacing.listHorizontal, vertical = WeiboSpacing.small),
                onSubmit = { submit(state.query) },
                style = SearchFieldStyle(onBack = onBack),
            )
            if (state.isBrowsing && onBack != null) {
                DiscoveryList(state, onAction, submit, lists, standalone = true)
            } else if (state.isBrowsing) {
                BrowsePager(state, lists, onAction, recent = {
                    if (state.recentSearches.isNotEmpty()) RecentSearches(state, onAction, submit)
                }) { page, position ->
                    DiscoveryList(state.copy(browseTab = page), onAction, submit, lists.copy(browse = position))
                }
            } else {
                key(state.visibleSearchQuery) {
                    SearchResults(state, onAction, onSubmit = { submit(state.query) }, lists = lists)
                }
            }
        }
    }
}

@Composable
private fun DiscoveryList(
    state: DiscoverUiState,
    onAction: (DiscoverAction) -> Unit,
    onSelect: (String) -> Unit,
    lists: DiscoverLists,
    modifier: Modifier = Modifier,
    standalone: Boolean = false,
) {
    val cards = lists.hotCards
    val refreshHot = { onAction(DiscoverAction.RefreshHot) }
    val refreshFeed = { onAction(DiscoverAction.RefreshHotFeed) }
    val topicsTab = standalone || state.browseTab == DiscoverBrowseTab.HotTopics
    val refreshing = if (topicsTab) state.hotLoading else state.hotFeedLoading
    val onPullRefresh = if (topicsTab) refreshHot else refreshFeed
    WeiboPullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = onPullRefresh,
        enabled = !state.hideSearchHotTopics,
        modifier = modifier.fillMaxSize(),
    ) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = lists.browse,
            contentPadding = PaddingValues(bottom = LocalHomeDockPadding.current),
        ) {
            if ((standalone || state.hideSearchHotTopics) && state.recentSearches.isNotEmpty()) {
                item(key = "recent", contentType = "section") {
                    RecentSearches(state, onAction, onSelect, compact = standalone)
                }
            }
            if (state.hideSearchHotTopics) return@LazyColumn
            if (standalone) {
                item(key = "ranking", contentType = "heading") {
                    Row(Modifier.padding(start = 16.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "热搜榜",
                            Modifier.weight(1f).semantics { heading() },
                            color = LocalWeiboColors.current.textPrimary,
                            style = WeiboTypography.titleMedium,
                        )
                        SocialIconButton(SocialGlyph.Refresh, refreshHot, label = "刷新热搜榜")
                    }
                }
            }
            if (topicsTab) {
                hotTopics(state, refreshHot, onSelect)
            } else {
                hotFeedItems(state, cards, refreshFeed)
            }
        }
    }
}

private fun LazyListScope.hotFeedItems(
    state: DiscoverUiState,
    cards: List<com.weiboreopen.app.PreparedStatusCard>,
    onRefresh: () -> Unit,
) {
    items(cards, key = { "hot-feed:${it.item.id}" }, contentType = { "status" }) { HotFeedCard(it) }
    trailingFooterItem("feed-feedback", empty = cards.isEmpty()) {
        val preparing = !state.hotFeedAttempted || state.hotFeedLoading || state.hotFeed.isNotEmpty()
        when {
            cards.isEmpty() && preparing -> WeiboLoadingSkeleton()
            state.hotFeedError != null -> WeiboErrorState(state.hotFeedError, onRefresh)
            cards.isEmpty() -> WeiboEmptyState("暂时没有热门动态，稍后可以刷新。")
        }
    }
}

private fun LazyListScope.hotTopics(
    state: DiscoverUiState,
    onRefresh: () -> Unit,
    onSelect: (String) -> Unit,
) {
    when {
        state.hotTopics.isNotEmpty() -> {
            val lastIndex = state.hotTopics.lastIndex
            itemsIndexed(
                state.hotTopics,
                key = { _, topic -> "hot:${topic.rank}:${topic.word}" },
                contentType = { _, _ -> "topic" },
            ) { index, topic ->
                HotTopic(
                    topic = topic,
                    isFirst = index == 0,
                    isLast = index == lastIndex,
                    onClick = { onSelect(topic.word) },
                )
            }
            if (state.hotError != null) {
                item(key = "hot-feedback", contentType = "feedback") {
                    WeiboErrorState(state.hotError, onRetry = onRefresh)
                }
            }
        }
        state.hotLoading -> loadingRows("hot", "正在加载热搜")
        state.hotError != null ->
            item(key = "hot-error", contentType = "feedback") {
                WeiboErrorState(state.hotError, onRetry = onRefresh)
            }
        else ->
            item(key = "hot-empty", contentType = "feedback") {
                WeiboEmptyState("暂时没有热搜，稍后可以刷新。")
            }
    }
}

private const val RECENT_PREVIEW_COUNT = 3

@Composable
private fun RecentSearches(
    state: DiscoverUiState,
    onAction: (DiscoverAction) -> Unit,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    var clear by rememberSaveable { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val terms = state.recentSearches
    val colors = LocalWeiboColors.current
    Column(
        modifier
            .fillMaxWidth()
            .background(colors.surface)
            .padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "最近搜索",
                Modifier.weight(1f).semantics { heading() },
                style = WeiboTypography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colors.textSecondary,
            )
            SocialIconButton(SocialGlyph.Trash, { clear = true }, label = "清空搜索记录")
        }
        if (compact) {
            RecentChips(terms, onSelect) { onAction(DiscoverAction.DeleteRecent(it)) }
        } else {
            (if (expanded) terms else terms.take(RECENT_PREVIEW_COUNT)).forEach { term ->
                RecentSearchRow(term, { onSelect(term) }, { onAction(DiscoverAction.DeleteRecent(term)) })
            }
        }
        if (!compact && terms.size > RECENT_PREVIEW_COUNT) {
            WeiboButton(
                if (expanded) "收起记录" else "查看全部 ${terms.size} 条",
                { expanded = !expanded },
                modifier = Modifier.fillMaxWidth(),
                variant = WeiboButtonVariant.Ghost,
            )
        }
    }
    WeiboHairlineDivider()
    if (clear) {
        WeiboDestructiveDialog("清空搜索记录？", "将移除本机保存的全部搜索记录。", "确认", { clear = false }, {
            onAction(DiscoverAction.ClearRecent)
            clear = false
        })
    }
}

@Composable
private fun RecentChips(
    terms: List<String>,
    onSelect: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    val colors = LocalWeiboColors.current
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.small),
    ) {
        terms.forEach { term ->
            Row(
                Modifier.clip(CircleShape).background(colors.surfaceElevated),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    term,
                    Modifier
                        .widthIn(min = 48.dp, max = 196.dp)
                        .pressScaleClickable(onClick = { onSelect(term) }, role = Role.Button)
                        .padding(start = 16.dp, top = 14.dp, bottom = 14.dp),
                    style = WeiboTypography.bodyPrimary,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                SocialIconButton(SocialGlyph.Close, { onDelete(term) }, label = "删除搜索记录：$term")
            }
        }
    }
}

@Composable
private fun RecentSearchRow(
    term: String,
    onSelect: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).heightIn(min = 48.dp).pressScaleClickable(onClick = onSelect, role = Role.Button),
            horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SocialIcon(SocialGlyph.History, colors.textTertiary)
            Text(
                term,
                Modifier.weight(1f),
                style = WeiboTypography.bodyPrimary,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        SocialIconButton(SocialGlyph.Close, onDelete, label = "删除搜索记录：$term")
    }
}

private const val RANK_ONE = 1
private const val RANK_THREE = 3
private val TopicBadges = setOf("热", "新", "沸")

internal fun WeiboColors.hotBadgeColor(label: String): Color =
    when (label) {
        "沸" -> danger
        "热" -> favoriteActive
        else -> success
    }

@Composable
private fun HotTopic(
    topic: HotTopicRow,
    isFirst: Boolean,
    isLast: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    val featured = topic.rank <= RANK_THREE
    Column(
        modifier
            .fillMaxWidth()
            .background(colors.surface),
    ) {
        if (isFirst) WeiboHairlineDivider()
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .pressScaleClickable(onClick = onClick, role = Role.Button)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                topic.rank.toString(),
                modifier = Modifier.widthIn(min = 24.dp),
                color =
                    when {
                        topic.rank == RANK_ONE -> colors.accent
                        featured -> colors.textPrimary
                        else -> colors.textTertiary
                    },
                style =
                    WeiboTypography.tabularLabel.copy(
                        fontWeight = if (featured) FontWeight.Bold else FontWeight.Medium,
                    ),
                textAlign = TextAlign.Center,
            )
            Text(
                topic.word,
                modifier = Modifier.weight(1f),
                color = colors.textPrimary,
                style =
                    WeiboTypography.bodyPrimary.copy(
                        fontWeight = if (featured) FontWeight.Medium else FontWeight.Normal,
                    ),
            )
            topic.heatText?.let {
                Text(it, color = colors.textTertiary, style = WeiboTypography.tabularCaption)
            }
            topic.badgeText?.takeIf { it in TopicBadges }?.let { HotBadge(it) }
        }
        if (!isLast) WeiboHairlineDivider(Modifier.padding(start = 52.dp)) else WeiboHairlineDivider()
    }
}

@Composable
private fun HotBadge(
    label: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    Text(
        label,
        modifier = modifier,
        color = colors.hotBadgeColor(label),
        style = WeiboTypography.caption.copy(fontWeight = FontWeight.SemiBold),
    )
}

@Composable
private fun SearchResults(
    state: DiscoverUiState,
    onAction: (DiscoverAction) -> Unit,
    onSubmit: () -> Unit,
    lists: DiscoverLists,
    modifier: Modifier = Modifier,
) {
    val query = state.visibleSearchQuery
    if (query == null) {
        PostSearchResults(state, onSubmit, lists, modifier)
        return
    }
    DiscoverPages(
        SearchResultTab.entries.map { it.label },
        state.searchTab.ordinal,
        { onAction(DiscoverAction.SelectSearchTab(SearchResultTab.entries[it])) },
        modifier,
    ) { index ->
        if (SearchResultTab.entries[index] == SearchResultTab.Users) {
            UserSearchResults(state, onAction, onSubmit, lists.users)
        } else {
            PostSearchResults(state, onSubmit, lists)
        }
    }
}

@Composable
private fun UserSearchResults(
    state: DiscoverUiState,
    onAction: (DiscoverAction) -> Unit,
    onRetry: () -> Unit,
    listState: LazyListState,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(bottom = LocalHomeDockPadding.current),
    ) {
        items(state.visibleUsers, key = { "user:${it.id}" }, contentType = { "user-row" }) { user ->
            UserRelationRow(user, {
                onAction(DiscoverAction.OpenUser(user.id))
            }, { onAction(DiscoverAction.ToggleFollowUser(user.id, it)) })
        }
        when {
            state.usersSearching -> loadingRows("users", "正在搜索用户")
            state.usersError != null ->
                item(key = "users-error", contentType = "feedback") {
                    WeiboErrorState(state.usersError, onRetry)
                }
            state.visibleUsers.isEmpty() ->
                item(key = "users-empty", contentType = "feedback") {
                    WeiboEmptyState("没有找到相关用户，换个关键词试试。")
                }
        }
    }
}

@Composable
private fun PostSearchResults(
    state: DiscoverUiState,
    onSubmit: () -> Unit,
    lists: DiscoverLists,
    modifier: Modifier = Modifier,
) {
    val query = state.visibleSearchQuery
    val results = lists.searchCards
    LazyColumn(
        modifier.fillMaxSize(),
        state = lists.posts,
        contentPadding = PaddingValues(bottom = LocalHomeDockPadding.current),
    ) {
        when {
            query == null ->
                item(key = "submit", contentType = "action") {
                    WeiboButton(
                        "搜索当前关键词",
                        onSubmit,
                        modifier = Modifier.padding(horizontal = WeiboSpacing.listHorizontal),
                    )
                }
            state.searching || (results.isEmpty() && state.searchResults.isNotEmpty()) ->
                loadingRows(
                    "search",
                    "正在搜索微博",
                )
            state.searchError != null ->
                item(key = "search-error", contentType = "feedback") {
                    WeiboErrorState(state.searchError, onRetry = onSubmit)
                }
            results.isEmpty() ->
                item(
                    key = "search-empty",
                    contentType = "feedback",
                ) { WeiboEmptyState("没有找到相关微博，换个关键词试试。") }
            else -> items(results, key = { "result:${it.item.id}" }, contentType = { "status" }) { AppStatusCard(it) }
        }
    }
}

private const val SKELETON_ROWS = 4

private fun LazyListScope.loadingRows(
    prefix: String,
    label: String,
) {
    items(SKELETON_ROWS, key = { "$prefix-loading-$it" }, contentType = { "loading" }) {
        WeiboLoadingSkeleton(label = label)
    }
}
