package com.weiboreopen.app.ui.profile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import com.weiboreopen.app.AppStatusCard
import com.weiboreopen.app.PreparedStatusCard
import com.weiboreopen.app.R
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.TabCenters
import com.weiboreopen.app.design.WeiboAdaptiveContainer
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboButtonVariant
import com.weiboreopen.app.design.WeiboEmptyState
import com.weiboreopen.app.design.WeiboErrorState
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboLoadingSkeleton
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.tabCenter
import com.weiboreopen.app.design.tabIndicator
import com.weiboreopen.app.design.trailingFooterItem
import com.weiboreopen.app.rememberPreparedCards
import com.weiboreopen.app.ui.components.CompactSearchField
import com.weiboreopen.app.ui.components.SearchFieldStyle
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIconButton
import com.weiboreopen.core.PostMedia

/** Pass the app's Weibo image loader so avatar requests use the media allowlist and Referer. */
@Suppress("LongParameterList") // Optional top-bar chrome keeps standalone test callers source-compatible.
@Composable
fun ProfileScreen(
    state: ProfileUiState,
    onAction: (ProfileAction) -> Unit,
    imageLoader: ImageLoader,
    modifier: Modifier = Modifier,
    topBarTitle: String? = null,
    onBack: (() -> Unit)? = null,
    topBarActions: (@Composable () -> Unit)? = null,
) {
    val colors = LocalWeiboColors.current
    var searchOpen by rememberSaveable(state.profile?.id) {
        mutableStateOf(state.inProfileSearchQuery.isNotBlank())
    }
    val searchActive = searchOpen || state.inProfileSearchQuery.isNotBlank()
    val closeSearch = {
        searchOpen = false
        if (state.inProfileSearchQuery.isNotBlank()) onAction(ProfileAction.ClearUserSearch)
    }
    if (topBarTitle != null && onBack != null) {
        BackHandler(enabled = searchActive, onBack = closeSearch)
        Column(modifier.fillMaxSize().background(colors.background)) {
            ProfileTopBar(
                title = topBarTitle,
                profileId = state.profile?.id,
                state = state,
                searchActive = searchActive,
                onOpenSearch = { searchOpen = true },
                onCloseSearch = closeSearch,
                onBack = onBack,
                onAction = onAction,
                actions = topBarActions,
            )
            WeiboHairlineDivider()
            Box(Modifier.weight(1f)) {
                ProfileBody(state, onAction, imageLoader)
            }
        }
    } else {
        ProfileBody(state, onAction, imageLoader, modifier)
    }
    state.profile?.let { profile ->
        ProfileDetailsSheet(profile, state.details, onAction)
    }
}

@Suppress("LongParameterList")
@Composable
private fun ProfileTopBar(
    title: String,
    profileId: String?,
    state: ProfileUiState,
    searchActive: Boolean,
    onOpenSearch: () -> Unit,
    onCloseSearch: () -> Unit,
    onBack: () -> Unit,
    onAction: (ProfileAction) -> Unit,
    actions: (@Composable () -> Unit)?,
) {
    val colors = LocalWeiboColors.current
    if (searchActive && profileId != null) {
        ProfileSearch(
            uid = profileId,
            state = state,
            onAction = onAction,
            onClose = onCloseSearch,
            actions = actions,
        )
    } else {
        Row(
            Modifier.fillMaxWidth().background(colors.surface).padding(horizontal = 4.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SocialIconButton(SocialGlyph.Back, onBack, tint = colors.textPrimary)
            Text(
                title,
                style = WeiboTypography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.weight(1f))
            if (profileId != null) {
                SocialIconButton(
                    glyph = SocialGlyph.Search,
                    onClick = onOpenSearch,
                    label = "搜索主页微博",
                    tint = colors.textPrimary,
                )
            }
            actions?.invoke()
        }
    }
}

@Composable
private fun ProfileBody(
    state: ProfileUiState,
    onAction: (ProfileAction) -> Unit,
    imageLoader: ImageLoader,
    modifier: Modifier = Modifier,
) {
    WeiboAdaptiveContainer(modifier.fillMaxSize().background(LocalWeiboColors.current.background)) {
        val profile = state.profile
        when {
            profile != null ->
                key(profile.id) {
                    ProfileTimeline(profile, state, onAction, imageLoader)
                }
            state.profileLoading -> WeiboLoadingSkeleton(label = "正在加载个人主页")
            state.profileError != null ->
                WeiboErrorState(
                    state.profileError,
                    onRetry = { onAction(ProfileAction.RetryProfile) },
                )
            else -> WeiboEmptyState("暂时无法查看这个主页。")
        }
    }
}

@Composable
private fun ProfileTimeline(
    profile: UserProfileUi,
    state: ProfileUiState,
    onAction: (ProfileAction) -> Unit,
    imageLoader: ImageLoader,
    modifier: Modifier = Modifier,
) {
    val tab = state.visibleTab
    val timeline = state.visibleTimeline
    val scrolls = ProfileTab.entries.map { entry -> key(entry) { rememberLazyListState() } }
    val searching = state.inProfileSearchQuery.isNotBlank()
    val searchScroll = key(state.inProfileSearchQuery) { rememberLazyListState() }
    val source = if (searching) state.inProfileSearch.items else timeline.items
    val album = tab == ProfileTab.Media && !searching
    val cards = rememberProfileCards(state)
    val pictures =
        remember(timeline.items) { timeline.items.flatMap { it.media.filterIsInstance<PostMedia.Picture>() } }
    LazyColumn(modifier.fillMaxSize(), state = if (searching) searchScroll else scrolls[tab.ordinal]) {
        item(key = "profile", contentType = "profile") {
            ProfileHeader(profile, state, onAction, imageLoader)
        }
        item(key = "tabs", contentType = "tabs") {
            ProfileTabs(tab, state.visibleTabs, onAction)
            Spacer(Modifier.height(4.dp))
        }
        if (album) {
            albumRows(pictures, onAction, imageLoader)
            timelineFooter(
                tab,
                timeline.copy(items = if (pictures.isEmpty()) emptyList() else timeline.items),
                onAction,
            )
        } else {
            items(cards, key = { "status:${it.item.id}" }, contentType = { "status" }) { card ->
                if (tab == ProfileTab.Posts && !searching && card.post.details.isPinned) {
                    Row(
                        modifier = Modifier.padding(start = WeiboSpacing.large, top = WeiboSpacing.small),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val color = LocalWeiboColors.current.textSecondary
                        Icon(painterResource(R.drawable.ic_profile_pin), null, Modifier.size(14.dp), tint = color)
                        Text("置顶", style = WeiboTypography.labelMedium, color = color)
                    }
                }
                AppStatusCard(card)
            }
            val preparing = cards.isEmpty() && source.isNotEmpty()
            if (searching) {
                val search = state.inProfileSearch
                searchFooter(
                    search.copy(loading = search.loading || cards.size < source.size),
                    cards.isNotEmpty(),
                    onAction,
                )
            } else {
                timelineFooter(tab, timeline.copy(loading = timeline.loading || preparing), onAction)
            }
        }
    }
}

/** Keep each loaded timeline's prepared rows mounted while another tab or a search covers it. */
@Composable
private fun rememberProfileCards(state: ProfileUiState): List<PreparedStatusCard> {
    var selected = emptyList<PreparedStatusCard>()
    state.visibleTabs.forEach { tab ->
        if (tab == ProfileTab.Media) return@forEach
        val posts = state.copy(tab = tab).visibleTimeline.items
        if (posts.isEmpty()) return@forEach
        val cards = key(tab) { rememberPreparedCards(posts) }
        if (tab == state.visibleTab) selected = cards
    }
    return if (state.inProfileSearchQuery.isNotBlank()) {
        key(state.inProfileSearchQuery) { rememberPreparedCards(state.inProfileSearch.items) }
    } else {
        selected
    }
}

@Composable
private fun ProfileTabs(
    tab: ProfileTab,
    tabs: List<ProfileTab>,
    onAction: (ProfileAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    val centers = remember(tabs) { TabCenters() }
    Column(modifier.fillMaxWidth().background(colors.surface)) {
        WeiboHairlineDivider()
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = WeiboSpacing.medium)
                .selectableGroup()
                .tabIndicator(centers, tabs.indexOf(tab)),
        ) {
            tabs.forEachIndexed { index, option ->
                val selected = option == tab
                Box(
                    Modifier.weight(1f).tabCenter(centers, index).heightIn(min = 48.dp).selectable(
                        selected = selected,
                        role = Role.Tab,
                        onClick = { onAction(ProfileAction.SelectTab(option)) },
                    ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        option.label,
                        style =
                            WeiboTypography.labelMedium.copy(
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                        color = if (selected) colors.textPrimary else colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        WeiboHairlineDivider()
    }
}

private const val ALBUM_COLUMNS = 3

private fun LazyListScope.albumRows(
    pictures: List<PostMedia.Picture>,
    onAction: (ProfileAction) -> Unit,
    imageLoader: ImageLoader,
) {
    val rows = pictures.chunked(ALBUM_COLUMNS).mapIndexed { index, row -> index to row }
    items(rows, key = { "album:${it.first}" }, contentType = { "album-row" }) { (index, row) ->
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            row.forEachIndexed { offset, picture ->
                val pictureIndex = index * ALBUM_COLUMNS + offset
                AsyncImage(
                    model = picture.preferredUrl(LocalReaderStyle.current.mediaReading.pictures.preferSmallImages),
                    imageLoader = imageLoader,
                    contentDescription = "查看图片 ${pictureIndex + 1}",
                    modifier =
                        Modifier
                            .weight(1f)
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(6.dp))
                            .background(LocalWeiboColors.current.surfaceElevated)
                            .clickable {
                                onAction(
                                    ProfileAction.OpenAlbumPicture(pictures, pictureIndex),
                                )
                            },
                    contentScale = ContentScale.Crop,
                )
            }
            repeat(ALBUM_COLUMNS - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
internal fun ProfileSearch(
    uid: String,
    state: ProfileUiState,
    onAction: (ProfileAction) -> Unit,
    modifier: Modifier = Modifier,
    onClose: (() -> Unit)? = null,
    actions: (@Composable () -> Unit)? = null,
) {
    var query by rememberSaveable(uid) { mutableStateOf(state.inProfileSearchQuery) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val submit = {
        val term = query.trim()
        if (term.isNotEmpty()) {
            focus.clearFocus()
            keyboard?.hide()
            onAction(ProfileAction.SearchUserPosts(uid, term))
        }
    }
    val dismiss: () -> Unit = {
        focus.clearFocus()
        keyboard?.hide()
        query = ""
        onClose?.invoke()
    }
    val colors = LocalWeiboColors.current
    val horizontalPadding = if (onClose != null) 4.dp else WeiboSpacing.large
    Row(
        modifier
            .fillMaxWidth()
            .background(colors.surface)
            .padding(horizontal = horizontalPadding, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onClose != null) {
            SocialIconButton(SocialGlyph.Back, dismiss, tint = colors.textPrimary)
        }
        CompactSearchField(
            query = query,
            onChange = {
                query = it
                if (it.isBlank()) onAction(ProfileAction.ClearUserSearch)
            },
            hint = "搜索微博",
            modifier = Modifier.weight(1f),
            onSubmit = submit,
            style = SearchFieldStyle(embedded = true),
        )
        ProfileSearchTrailingAction(
            hasQuery = query.isNotBlank(),
            canCancel = onClose != null,
            onSubmit = submit,
            onCancel = dismiss,
        )
        actions?.invoke()
    }
}

@Composable
private fun ProfileSearchTrailingAction(
    hasQuery: Boolean,
    canCancel: Boolean,
    onSubmit: () -> Unit,
    onCancel: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    val showCancel = canCancel && !hasQuery
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .clickable(enabled = hasQuery || showCancel, role = Role.Button) {
                if (showCancel) onCancel() else onSubmit()
            }.padding(end = if (canCancel) 8.dp else 0.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (showCancel) {
            Text(
                "取消",
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                style = WeiboTypography.labelMedium.copy(fontWeight = FontWeight.Medium),
                color = colors.textSecondary,
            )
        } else {
            Text(
                "搜索",
                modifier =
                    Modifier
                        .clip(RoundedCornerShape(WeiboRadius.capsule))
                        .background(if (hasQuery) colors.accentSurface else colors.surfaceElevated)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                style = WeiboTypography.labelMedium.copy(fontWeight = FontWeight.Medium),
                color = if (hasQuery) colors.accent else colors.textSecondary,
            )
        }
    }
}

private fun LazyListScope.searchFooter(
    timeline: ProfileTimelineUiState,
    hasCards: Boolean,
    onAction: (ProfileAction) -> Unit,
) {
    val settled = !timeline.loading && timeline.error == null && !timeline.hasMore
    if (!settled || timeline.items.isEmpty()) {
        trailingFooterItem("search-footer", empty = !hasCards) {
            if (hasCards) {
                SearchPageFooter(timeline, onAction)
            } else {
                when {
                    timeline.loading -> WeiboLoadingSkeleton(label = "正在搜索主页")
                    timeline.error != null ->
                        WeiboErrorState(timeline.error, onRetry = { onAction(ProfileAction.LoadMoreSearch) })
                    timeline.hasMore -> SearchPageFooter(timeline, onAction)
                    else -> WeiboEmptyState("未找到相关微博")
                }
            }
        }
    }
}

/** The pending page must not shrink the tail of the already visible results. */
@Composable
private fun SearchPageFooter(
    timeline: ProfileTimelineUiState,
    onAction: (ProfileAction) -> Unit,
) {
    Box(
        Modifier.fillMaxWidth().heightIn(min = WeiboSpacing.minTouchTarget + WeiboSpacing.large * 2),
        contentAlignment = Alignment.Center,
    ) {
        when {
            timeline.loading -> WeiboLoadingSkeleton(label = "正在搜索主页")
            timeline.error != null ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = WeiboSpacing.large),
                    horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.small),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        timeline.error,
                        Modifier.weight(1f),
                        style = WeiboTypography.bodySecondary,
                        color = LocalWeiboColors.current.textSecondary,
                    )
                    WeiboButton("重试", { onAction(ProfileAction.LoadMoreSearch) }, variant = WeiboButtonVariant.Tonal)
                }
            timeline.hasMore ->
                WeiboButton("加载更多", { onAction(ProfileAction.LoadMoreSearch) }, variant = WeiboButtonVariant.Tonal)
        }
    }
}

private fun LazyListScope.timelineFooter(
    tab: ProfileTab,
    timeline: ProfileTimelineUiState,
    onAction: (ProfileAction) -> Unit,
) {
    when {
        timeline.loading ->
            item(key = "timeline-loading", contentType = "loading") {
                WeiboLoadingSkeleton(label = "正在加载${tab.label}")
            }
        timeline.error != null ->
            item(key = "timeline-error", contentType = "feedback") {
                WeiboErrorState(timeline.error, onRetry = { onAction(ProfileAction.RetryTimeline(tab)) })
            }
        timeline.hasMore ->
            item(key = "timeline-more", contentType = "more") {
                Box(
                    Modifier.fillMaxWidth().padding(WeiboSpacing.large),
                    contentAlignment = Alignment.Center,
                ) {
                    WeiboButton(
                        "加载更多",
                        onClick = { onAction(ProfileAction.LoadMore(tab)) },
                        variant = WeiboButtonVariant.Tonal,
                    )
                }
            }
        timeline.items.isEmpty() ->
            item(key = "timeline-empty", contentType = "feedback") {
                val message =
                    when (tab) {
                        ProfileTab.Posts -> "这里还没有微博。"
                        ProfileTab.Favorites -> "还没有收藏的微博。"
                        ProfileTab.Media -> "这里还没有图片微博。"
                        ProfileTab.Original -> "这里还没有原创微博。"
                        ProfileTab.Videos -> "这里还没有视频微博。"
                        ProfileTab.Liked -> "还没有赞过的微博。"
                    }
                WeiboEmptyState(message)
            }
    }
}
