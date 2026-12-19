package com.weiboreopen.app.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboEmptyState
import com.weiboreopen.app.design.WeiboErrorState
import com.weiboreopen.app.design.WeiboHapticType
import com.weiboreopen.app.design.WeiboLoadingSkeleton
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.oledThumbnailDimColorFilter
import com.weiboreopen.app.design.rememberWeiboHaptics
import com.weiboreopen.app.design.scaledBodySecondary
import com.weiboreopen.app.media.MediaGridGap
import com.weiboreopen.app.ui.components.EngagementButton
import com.weiboreopen.app.ui.components.InlineAction
import com.weiboreopen.app.ui.components.RichStatusText
import com.weiboreopen.app.ui.components.RichTextActions
import com.weiboreopen.app.ui.components.RingedAuthorAvatar
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIcon
import com.weiboreopen.app.ui.components.WeiboSingleLineText

@Immutable
data class CommentInteractions(
    val text: RichTextActions,
    val actions: DetailCommentActions,
    val onReply: (CommentItem) -> Unit,
)

@Composable
fun CommentFloorItem(
    item: CommentItem,
    interactions: CommentInteractions,
    modifier: Modifier = Modifier,
    showPreviews: Boolean = false,
    rootFloor: CommentItem? = null,
) {
    val preferences = LocalReaderStyle.current.mediaReading
    Row(
        modifier.fillMaxWidth().padding(horizontal = WeiboSpacing.listHorizontal, vertical = WeiboSpacing.small),
        horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.avatarGap),
    ) {
        Box(
            Modifier.size(36.dp).clickable(onClickLabel = "打开作者主页") {
                interactions.text.onUserClick(item.author.id.ifBlank { item.author.name })
            },
            contentAlignment = Alignment.TopCenter,
        ) {
            RingedAuthorAvatar(item.author, 32.dp, Modifier.padding(top = 2.dp))
        }
        Column(Modifier.weight(1f)) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clickable(onClickLabel = "评论操作") {
                        interactions.actions.onShowCommentMenu(CommentMenuTarget(item, rootFloor))
                    },
            ) {
                CommentHeader(item)
                RichStatusText(
                    item.spans,
                    interactions.text,
                    Modifier.padding(top = WeiboSpacing.xSmall),
                    style =
                        LocalReaderStyle.current.scaledBodySecondary().copy(
                            color = LocalWeiboColors.current.textPrimary,
                        ),
                )
                CommentPictures(item, interactions, preferences.showCommentPictures)
                CommentActionsRow(item, interactions)
            }
            if (showPreviews && item.totalReplies > 0) {
                if (preferences.showReplyPreviews) {
                    ReplyPreview(item, interactions)
                } else {
                    ReplyFloorAction(item, interactions)
                }
            }
        }
    }
}

@Composable
private fun CommentPictures(
    item: CommentItem,
    interactions: CommentInteractions,
    showPictures: Boolean,
) {
    if (item.pictures.isEmpty()) return
    val colors = LocalWeiboColors.current
    if (!showPictures) {
        InlineAction(
            "查看 ${item.pictures.size} 张图片",
            Modifier
                .padding(top = WeiboSpacing.xSmall)
                .clip(RoundedCornerShape(WeiboRadius.capsule))
                .background(colors.surfaceElevated)
                .padding(horizontal = WeiboSpacing.small, vertical = 2.dp),
        ) { interactions.actions.onOpenImage(item, 0) }
        return
    }
    val single = item.pictures.size == 1
    val bounds =
        if (single) {
            Modifier.sizeIn(minWidth = 120.dp, minHeight = 72.dp, maxWidth = 290.dp, maxHeight = 300.dp)
        } else {
            Modifier.size(72.dp)
        }
    val filter = oledThumbnailDimColorFilter(colors.isDark)
    FlowRow(
        Modifier.padding(top = WeiboSpacing.small),
        horizontalArrangement = Arrangement.spacedBy(MediaGridGap),
        verticalArrangement = Arrangement.spacedBy(MediaGridGap),
    ) {
        item.pictures.forEachIndexed { index, picture ->
            AsyncImage(
                model = picture.url,
                contentDescription = "查看评论图片 ${index + 1}",
                modifier =
                    bounds
                        .clip(RectangleShape)
                        .background(colors.surfaceElevated)
                        .clickable(role = Role.Button) { interactions.actions.onOpenImage(item, index) },
                colorFilter = filter,
                contentScale = if (single) ContentScale.Fit else ContentScale.Crop,
            )
        }
    }
}

@Composable
private fun CommentHeader(item: CommentItem) {
    val colors = LocalWeiboColors.current
    Row(
        horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WeiboSingleLineText(
            item.author.name,
            modifier = Modifier.weight(1f, fill = false),
            color = colors.textPrimary,
            style = WeiboTypography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
        )
        if (item.likedByAuthor) {
            Text(
                "作者赞过",
                modifier =
                    Modifier
                        .background(colors.surfaceElevated, RoundedCornerShape(WeiboRadius.capsule))
                        .padding(horizontal = WeiboSpacing.small, vertical = 2.dp),
                color = colors.textSecondary,
                style = WeiboTypography.caption,
            )
        }
    }
}

@Composable
private fun CommentActionsRow(
    item: CommentItem,
    interactions: CommentInteractions,
) {
    val colors = LocalWeiboColors.current
    val haptics = rememberWeiboHaptics()
    val metadata =
        listOfNotNull(item.timeLabel, item.ipLocation, item.floor?.let { "${it}楼" })
            .filter(String::isNotBlank)
            .joinToString(" · ")
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            metadata,
            modifier = Modifier.weight(1f),
            color = colors.textTertiary,
            style = WeiboTypography.tabularCaption,
        )
        Box(
            Modifier
                .sizeIn(minWidth = 44.dp, minHeight = 36.dp)
                .clickable(role = Role.Button) { interactions.onReply(item) },
            contentAlignment = Alignment.Center,
        ) {
            Text("回复", color = colors.textSecondary, style = WeiboTypography.labelMedium)
        }
        EngagementButton(
            SocialGlyph.Like,
            item.likeCount,
            Modifier.sizeIn(minWidth = 44.dp, minHeight = 36.dp),
            active = item.liked,
        ) {
            haptics.perform(WeiboHapticType.LikeToggle)
            interactions.actions.onLike(item)
        }
    }
}

@Composable
private fun ReplyPreview(
    item: CommentItem,
    interactions: CommentInteractions,
) {
    val colors = LocalWeiboColors.current
    val shape = RoundedCornerShape(WeiboRadius.media)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceElevated)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        item.previewReplies.forEach { reply ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .clickable(role = Role.Button, onClickLabel = "进入楼中楼查看该条回复") {
                        interactions.actions.onOpenReply(item, reply)
                    }.padding(vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    reply.author.name,
                    color = colors.textPrimary,
                    style = WeiboTypography.labelMedium,
                )
                RichStatusText(
                    reply.spans,
                    interactions.text,
                    style = LocalReaderStyle.current.scaledBodySecondary().copy(color = colors.textSecondary),
                    maxLines = 2,
                )
                CommentPictures(reply, interactions, LocalReaderStyle.current.mediaReading.showCommentPictures)
            }
        }
        ReplyFloorAction(item, interactions)
    }
}

@Composable
private fun ReplyFloorAction(
    item: CommentItem,
    interactions: CommentInteractions,
) {
    val accent = LocalWeiboColors.current.accent
    Box(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { interactions.actions.onOpenFloor(item) }
            .padding(vertical = 4.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.xSmall),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "查看全部 ${item.totalReplies} 条回复",
                modifier = Modifier.weight(1f, fill = false),
                color = accent,
                style = WeiboTypography.tabularLabel,
            )
            SocialIcon(SocialGlyph.ChevronRight, accent, Modifier.size(16.dp))
        }
    }
}

@Immutable
internal data class CommentFooterState(
    val empty: Boolean,
    val loading: Boolean,
    val error: String?,
    val hasMore: Boolean,
)

@Composable
internal fun CommentFooter(
    state: CommentFooterState,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    emptyLabel: String = "还没有评论",
    loadingLabel: String = "正在加载评论",
) {
    val colors = LocalWeiboColors.current
    var settledHeight by remember { mutableIntStateOf(0) }
    val reserve = if (state.loading && !state.empty) with(LocalDensity.current) { settledHeight.toDp() } else 0.dp
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = reserve)
            .onSizeChanged { if (!state.loading) settledHeight = it.height }
            .padding(horizontal = WeiboSpacing.large),
    ) {
        when {
            state.error != null -> WeiboErrorState(state.error, onRetry)
            state.loading -> WeiboLoadingSkeleton(label = loadingLabel)
            state.hasMore -> {
                val shape = RoundedCornerShape(WeiboRadius.capsule)
                Box(
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(top = 8.dp, bottom = 16.dp)
                        .heightIn(min = 48.dp)
                        .clip(shape)
                        .background(colors.surfaceElevated)
                        .clickable(role = Role.Button, onClick = onLoadMore)
                        .padding(horizontal = 24.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("加载更多", color = colors.textSecondary, style = WeiboTypography.labelMedium)
                }
            }
            state.empty -> WeiboEmptyState(emptyLabel)
        }
    }
}
