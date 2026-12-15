package com.weiboreopen.app.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.TabCenters
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.formatTactileCount
import com.weiboreopen.app.design.tabCenter
import com.weiboreopen.app.design.tabIndicator
import com.weiboreopen.app.design.trailingFooterItem
import com.weiboreopen.app.ui.components.RingedAuthorAvatar
import com.weiboreopen.app.ui.components.StatusCard
import com.weiboreopen.app.ui.components.StatusEngagement
import com.weiboreopen.core.Author

@Composable
internal fun DetailTabHeader(
    engagement: StatusEngagement,
    state: DetailUiState,
    actions: DetailScreenActions,
    modifier: Modifier = Modifier,
) {
    val centers = remember { TabCenters() }
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier
                    .weight(1f)
                    .detailTabGestures(state.activeTab, actions.onSelectTab, centers)
                    .selectableGroup()
                    .tabIndicator(centers, state.activeTab.ordinal),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DetailTab.entries.forEach { tab ->
                    val count =
                        when (tab) {
                            DetailTab.Comments -> engagement.comments
                            DetailTab.Reposts -> engagement.reposts
                            DetailTab.Likes -> engagement.likes
                        }
                    val label = if (count == 0L) tab.label else "${tab.label} ${formatTactileCount(count)}"
                    DetailTabLabel(
                        label,
                        state.activeTab == tab,
                        Modifier.tabCenter(centers, tab.ordinal),
                    ) { actions.onSelectTab(tab) }
                }
            }
            if (state.activeTab == DetailTab.Comments) CommentOrderMenu(state.sort, actions.comments.onSort)
        }
        WeiboHairlineDivider()
    }
}

@Composable
internal fun Modifier.detailTabGestures(
    selected: DetailTab,
    select: (DetailTab) -> Unit,
    centers: TabCenters,
): Modifier {
    val latestSelect = androidx.compose.runtime.rememberUpdatedState(select)
    if (!com.weiboreopen.app.design.LocalReaderStyle.current.feedReading.swipeDetailTabs) {
        return horizontalScroll(rememberScrollState())
    }
    return pointerInput(selected) {
        var distance = 0f
        try {
            detectHorizontalDragGestures(
                onDragStart = { distance = 0f },
                onDragCancel = centers::release,
                onDragEnd = {
                    centers.release()
                    if (kotlin.math.abs(distance) >= 48.dp.toPx()) {
                        val offset = if (distance < 0f) 1 else -1
                        DetailTab.entries.getOrNull(selected.ordinal + offset)?.let(latestSelect.value)
                    }
                },
                onHorizontalDrag = { change, amount ->
                    change.consume()
                    distance += amount
                    centers.drag(selected.ordinal, -distance / 48.dp.toPx())
                },
            )
        } finally {
            centers.release()
        }
    }
}

@Composable
private fun CommentOrderMenu(
    sort: CommentSort,
    onSort: (CommentSort) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val colors = LocalWeiboColors.current
    val shape = RoundedCornerShape(WeiboRadius.capsule)
    Box {
        Box(
            Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .clip(shape)
                .clickable(role = Role.Button) {
                    open = true
                }.padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (sort ==
                    CommentSort.Hot
                ) {
                    "热门 ▾"
                } else {
                    "最新 ▾"
                },
                modifier =
                    Modifier
                        .background(colors.surfaceElevated, shape)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                style = WeiboTypography.labelMedium,
                color = colors.textSecondary,
            )
        }
        com.weiboreopen.app.design.WeiboDropdownMenu(open, { open = false }) {
            CommentSort.entries.forEach { choice ->
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(choice.label) },
                    onClick = {
                        onSort(choice)
                        open = false
                    },
                )
            }
        }
    }
}

@Composable
private fun DetailTabLabel(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    Box(
        modifier
            .selectable(selected, role = Role.Tab, onClick = onClick)
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style =
                WeiboTypography.tabularLabel.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                ),
            color = if (selected) colors.textPrimary else colors.textSecondary,
            maxLines = 1,
        )
    }
}

internal fun LazyListScope.commentTabItems(
    state: DetailUiState,
    actions: DetailScreenActions,
    interactions: CommentInteractions,
    loadMore: () -> Unit,
) {
    items(items = state.comments, key = { "comment:${it.id}" }, contentType = { "comment" }) { comment ->
        CommentFloorItem(comment, interactions, showPreviews = true)
        WeiboHairlineDivider(Modifier.padding(horizontal = WeiboSpacing.large))
    }
    trailingFooterItem("comment-footer", empty = state.comments.isEmpty(), contentType = "comment-footer") {
        CommentFooter(
            state = CommentFooterState(state.comments.isEmpty(), state.loading, state.error, state.hasMoreComments),
            onRetry = actions.onRetry,
            onLoadMore = loadMore,
        )
    }
}

internal fun LazyListScope.repostTabItems(
    state: DetailUiState,
    actions: DetailScreenActions,
) {
    items(items = state.reposts, key = { "repost:${it.id}" }, contentType = { "repost-item" }) { repost ->
        actions.repostActions[repost.id]?.let { StatusCard(repost, it) }
    }
    trailingFooterItem("repost-footer", empty = state.reposts.isEmpty(), contentType = "repost-footer") {
        CommentFooter(
            CommentFooterState(state.reposts.isEmpty(), state.repostsLoading, state.repostsError, state.hasMoreReposts),
            onRetry = actions.onRetry,
            onLoadMore = actions.onLoadMoreReposts,
            emptyLabel = "还没有转发",
            loadingLabel = "正在加载转发",
        )
    }
}

internal fun LazyListScope.likeTabItems(
    state: DetailUiState,
    actions: DetailScreenActions,
) {
    items(items = state.likes, key = { "like:${it.id}" }, contentType = { "like-item" }) { author ->
        LikeAuthorRow(author, actions.onOpenAuthorProfile ?: actions.status.text.onUserClick)
        WeiboHairlineDivider(Modifier.padding(horizontal = WeiboSpacing.large))
    }
    trailingFooterItem("like-footer", empty = state.likes.isEmpty(), contentType = "like-footer") {
        CommentFooter(
            CommentFooterState(state.likes.isEmpty(), state.likesLoading, state.likesError, state.hasMoreLikes),
            onRetry = actions.onRetry,
            onLoadMore = actions.onLoadMoreLikes,
            emptyLabel = "还没有人点赞",
            loadingLabel = "正在加载点赞",
        )
    }
}

@Composable
private fun LikeAuthorRow(
    author: Author,
    onOpenProfile: (String) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = "打开作者主页") {
                onOpenProfile(author.id.ifBlank { author.name })
            }.sizeIn(minHeight = 48.dp)
            .padding(horizontal = WeiboSpacing.large, vertical = WeiboSpacing.small),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.avatarGap),
    ) {
        RingedAuthorAvatar(author, 36.dp)
        Text(author.name, color = LocalWeiboColors.current.textPrimary, style = WeiboTypography.labelMedium)
    }
}
