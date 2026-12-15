package com.weiboreopen.app.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.ParallaxSwipeBackContainer
import com.weiboreopen.app.design.SwipeBackOptions
import com.weiboreopen.app.design.WeiboAdaptiveContainer
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.trailingFooterItem
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIconButton

@Composable
fun SubFloorSheet(
    floor: CommentItem,
    state: SubFloorUiState,
    interactions: CommentInteractions,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    val replies = state.replies ?: floor.replies
    ParallaxSwipeBackContainer(
        onBack = interactions.actions.onCloseFloor,
        modifier = modifier,
        options = SwipeBackOptions(allowFullWidthSwipe = true, allowLeftSwipe = true),
    ) { exit ->
        WeiboAdaptiveContainer(
            Modifier
                .fillMaxSize()
                .background(colors.surface)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        ) {
            Column(Modifier.fillMaxSize().navigationBarsPadding()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(colors.surface)
                        .statusBarsPadding()
                        .padding(horizontal = WeiboSpacing.small),
                    horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.xSmall),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SocialIconButton(SocialGlyph.Back, exit, label = "返回正文")
                    Text(
                        "评论回复",
                        color = colors.textPrimary,
                        style = WeiboTypography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
                WeiboHairlineDivider()
                LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                    item(key = "floor:${floor.id}", contentType = "floor") {
                        CommentFloorItem(floor, interactions)
                        WeiboHairlineDivider()
                    }
                    items(items = replies, key = { "reply:${it.id}" }, contentType = { "reply" }) { reply ->
                        CommentFloorItem(reply, interactions)
                        WeiboHairlineDivider(Modifier.padding(horizontal = WeiboSpacing.large))
                    }
                    trailingFooterItem("replies-footer", empty = replies.isEmpty(), contentType = "reply-footer") {
                        val load = { interactions.actions.onLoadMoreReplies(floor) }
                        CommentFooter(
                            CommentFooterState(replies.isEmpty(), state.loading, state.error, state.hasMore),
                            onRetry = load,
                            onLoadMore = load,
                            emptyLabel = "还没有回复",
                        )
                    }
                }
            }
        }
    }
}
