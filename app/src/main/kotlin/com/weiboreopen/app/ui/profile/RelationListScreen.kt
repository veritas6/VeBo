package com.weiboreopen.app.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboAdaptiveContainer
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboButtonVariant
import com.weiboreopen.app.design.WeiboEmptyState
import com.weiboreopen.app.design.WeiboErrorState
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboLoadingSkeleton
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.formatTactileCount
import com.weiboreopen.app.design.trailingFooterItem
import com.weiboreopen.app.ui.components.AuthorAvatar
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.VerifiedBadge
import com.weiboreopen.app.ui.messages.MessageHeader
import com.weiboreopen.core.Author
import com.weiboreopen.core.UserProfile

@Suppress("LongParameterList") // Public screen contract exposes each independent state and callback.
@Composable
fun RelationListScreen(
    title: String,
    users: List<UserProfile>,
    loading: Boolean,
    error: String?,
    hasMore: Boolean,
    position: LazyListState,
    onUserClick: (String) -> Unit,
    onToggleFollow: (String, Boolean) -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    refreshRequired: Boolean,
    modifier: Modifier = Modifier,
    onRefresh: () -> Unit,
) {
    WeiboAdaptiveContainer(modifier.fillMaxSize().background(LocalWeiboColors.current.background)) {
        Column(Modifier.fillMaxSize()) {
            MessageHeader(title, SocialGlyph.Back, onBack)
            LazyColumn(Modifier.fillMaxSize(), state = position) {
                items(users, key = { "user:${it.id}" }, contentType = { "user-row" }) { user ->
                    UserRelationRow(user, { onUserClick(user.id) }, { onToggleFollow(user.id, it) })
                }
                trailingFooterItem("feedback", empty = users.isEmpty()) {
                    when {
                        loading -> WeiboLoadingSkeleton(label = "正在加载用户")
                        refreshRequired ->
                            WeiboErrorState(
                                error ?: "列表已变化，请从第一页刷新后继续阅读。",
                                onRefresh,
                                retryAllowed = false,
                                additionalActions = {
                                    WeiboButton("刷新列表", onRefresh, variant = WeiboButtonVariant.Tonal)
                                },
                            )
                        error != null -> WeiboErrorState(error, onRetry)
                        hasMore ->
                            WeiboButton(
                                "加载更多",
                                onLoadMore,
                                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                WeiboButtonVariant.Ghost,
                            )
                        users.isEmpty() -> WeiboEmptyState("这里暂时还没有用户。")
                    }
                }
            }
        }
    }
}

@Composable
internal fun UserRelationRow(
    user: UserProfile,
    onOpen: () -> Unit,
    onToggleFollow: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val following = user.following
    Row(
        modifier
            .fillMaxWidth()
            .background(LocalWeiboColors.current.surface)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RelationIdentity(
            user,
            Modifier.weight(1f).clickable(onClick = onOpen).heightIn(min = 48.dp),
        )
        WeiboButton(
            label =
                when (following) {
                    true -> "已关注"
                    false -> "关注"
                    null -> "关注状态未知"
                },
            onClick = { following?.let { onToggleFollow(!it) } },
            modifier = Modifier.heightIn(min = 48.dp),
            variant = if (following == false) WeiboButtonVariant.Primary else WeiboButtonVariant.Tonal,
            enabled = following != null,
        )
    }
    WeiboHairlineDivider(Modifier.padding(horizontal = 16.dp))
}

@Composable
private fun RelationIdentity(
    user: UserProfile,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    val author =
        Author(
            id = user.id,
            name = user.name,
            avatar = user.avatar,
            verified = user.verified,
            verificationType = user.verificationType,
            following = user.following,
            followMe = user.followMe,
        )
    Row(
        modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AuthorAvatar(author, 40.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            RelationName(author)
            val bio = user.verifiedReason?.takeIf(String::isNotBlank) ?: user.description
            if (bio.isNotBlank()) {
                Text(
                    bio,
                    style = WeiboTypography.bodySecondary,
                    color = colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val relationship = if (author.isMutualFollow) " · 互相关注" else ""
            Text(
                "粉丝 ${formatTactileCount(user.followersCount)}$relationship",
                style = WeiboTypography.tabularCaption,
                color = colors.textSecondary,
            )
        }
    }
}

@Composable
private fun RelationName(author: Author) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            author.name,
            modifier = Modifier.weight(1f, fill = false),
            style = WeiboTypography.titleMedium,
            color = LocalWeiboColors.current.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        VerifiedBadge(author.verified, verificationType = author.verificationType)
    }
}
