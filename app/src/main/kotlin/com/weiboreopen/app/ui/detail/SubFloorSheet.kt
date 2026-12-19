package com.weiboreopen.app.ui.detail

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.ParallaxSwipeBackContainer
import com.weiboreopen.app.design.SwipeBackOptions
import com.weiboreopen.app.design.WeiboAdaptiveContainer
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.rememberReducedMotion
import com.weiboreopen.app.design.trailingFooterItem
import com.weiboreopen.app.ui.components.LocalReadingSelectionEnabled
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIconButton
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlin.math.abs

private const val TARGET_HIGHLIGHT_HOLD_MS = 800L
private const val TARGET_HIGHLIGHT_REDUCED_HOLD_MS = 1000L
private const val TARGET_HIGHLIGHT_FADE_MS = 250

@Composable
fun SubFloorSheet(
    floor: CommentItem,
    state: SubFloorUiState,
    interactions: CommentInteractions,
    modifier: Modifier = Modifier,
    active: Boolean = true,
) {
    val colors = LocalWeiboColors.current
    val reducedMotion = rememberReducedMotion()
    val replies = state.replies ?: floor.replies
    val loaded = !state.loading && state.replies != null
    val pinnedPreview = resolvePinnedPreview(state, replies, loaded)
    val targetLocator = resolveSubFloorTarget(state, replies, pinnedPreview)
    val listState = remember(state.floorId) { LazyListState() }
    val highlight =
        rememberSubFloorTargetHighlight(
            state = state,
            loaded = loaded,
            target = targetLocator,
            listState = listState,
            reducedMotion = reducedMotion,
            onLocated = interactions.actions.onTargetLocated,
        )
    ParallaxSwipeBackContainer(
        onBack = interactions.actions.onCloseFloor,
        modifier = modifier,
        options = SwipeBackOptions(enabled = active),
    ) { exit ->
        WeiboAdaptiveContainer(
            Modifier
                .fillMaxSize()
                .background(colors.surface)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        ) {
            Column(Modifier.fillMaxSize().navigationBarsPadding()) {
                SubFloorHeader(exit)
                WeiboHairlineDivider()
                CompositionLocalProvider(LocalReadingSelectionEnabled provides active) {
                    SubFloorReplyList(
                        floor = floor,
                        state = state,
                        replies = replies,
                        pinnedPreview = pinnedPreview,
                        interactions = interactions,
                        highlight = highlight,
                        listState = listState,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                    )
                }
            }
        }
    }
}

private fun resolvePinnedPreview(
    state: SubFloorUiState,
    replies: List<CommentItem>,
    loaded: Boolean,
): CommentItem? {
    val targetId = state.targetReplyId ?: return null
    val targetPresent = replies.any { it.id == targetId }
    return state.targetPreview?.takeIf { loaded && it.id == targetId && !targetPresent }
}

private fun resolveSubFloorTarget(
    state: SubFloorUiState,
    replies: List<CommentItem>,
    pinnedPreview: CommentItem?,
): SubFloorTarget? {
    val targetId = state.targetReplyId ?: return null
    val replyIndex = replies.indexOfFirst { it.id == targetId }
    return when {
        replyIndex >= 0 ->
            SubFloorTarget(
                replyId = targetId,
                key = "reply:$targetId",
                index = 1 + (if (pinnedPreview != null) 1 else 0) + replyIndex,
            )
        pinnedPreview != null ->
            SubFloorTarget(
                replyId = pinnedPreview.id,
                key = "target-preview:${pinnedPreview.id}",
                index = 1,
            )
        else -> null
    }
}

@Suppress("LongParameterList")
@Composable
private fun SubFloorReplyList(
    floor: CommentItem,
    state: SubFloorUiState,
    replies: List<CommentItem>,
    pinnedPreview: CommentItem?,
    interactions: CommentInteractions,
    highlight: SubFloorHighlightState,
    listState: LazyListState,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    LazyColumn(
        modifier = modifier.testTag("subfloor-list"),
        state = listState,
    ) {
        item(key = "floor:${floor.id}", contentType = "floor") {
            CommentFloorItem(floor, interactions)
            WeiboHairlineDivider()
        }
        if (pinnedPreview != null) {
            item(key = "target-preview:${pinnedPreview.id}", contentType = "reply-target-preview") {
                PinnedReplyPreview(
                    preview = pinnedPreview,
                    floor = floor,
                    interactions = interactions,
                    highlightColor = highlight.colorFor(pinnedPreview.id, colors.accentSurface),
                )
                WeiboHairlineDivider()
            }
        }
        items(items = replies, key = { "reply:${it.id}" }, contentType = { "reply" }) { reply ->
            val background = highlight.colorFor(reply.id, colors.accentSurface)
            CommentFloorItem(
                item = reply,
                interactions = interactions,
                modifier = Modifier.background(background),
                rootFloor = floor,
            )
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

@Composable
private fun SubFloorHeader(onBack: () -> Unit) {
    val colors = LocalWeiboColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .background(colors.surface)
            .statusBarsPadding()
            .padding(horizontal = WeiboSpacing.small),
        horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.xSmall),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SocialIconButton(SocialGlyph.Back, onBack, label = "返回正文")
        Text(
            "评论回复",
            color = colors.textPrimary,
            style = WeiboTypography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        )
    }
}

@Composable
private fun PinnedReplyPreview(
    preview: CommentItem,
    floor: CommentItem,
    interactions: CommentInteractions,
    highlightColor: Color,
) {
    val colors = LocalWeiboColors.current
    Column(Modifier.fillMaxWidth().background(highlightColor).testTag("subfloor-pinned-preview")) {
        Text(
            "所选回复",
            modifier =
                Modifier.padding(
                    start = WeiboSpacing.listHorizontal,
                    end = WeiboSpacing.listHorizontal,
                    top = WeiboSpacing.small,
                ),
            color = colors.textSecondary,
            style = WeiboTypography.caption,
        )
        CommentFloorItem(item = preview, interactions = interactions, rootFloor = floor)
    }
}

private data class SubFloorTarget(
    val replyId: String,
    val key: String,
    val index: Int,
)

private data class SubFloorHighlightState(
    val replyId: String?,
    val alpha: Float,
) {
    fun colorFor(
        id: String,
        accentSurface: Color,
    ): Color = if (id == replyId && alpha > 0f) accentSurface.copy(alpha = alpha) else Color.Transparent
}

@Composable
private fun rememberSubFloorTargetHighlight(
    state: SubFloorUiState,
    loaded: Boolean,
    target: SubFloorTarget?,
    listState: LazyListState,
    reducedMotion: Boolean,
    onLocated: (floorId: String, replyId: String) -> Unit,
): SubFloorHighlightState {
    var highlightedReplyId by remember(state.floorId, state.targetReplyId) { mutableStateOf<String?>(null) }
    var highlightVisible by remember(state.floorId, state.targetReplyId) { mutableStateOf(false) }
    var userScrolled by remember(state.floorId, state.targetReplyId) { mutableStateOf(false) }
    var programmaticScroll by remember(state.floorId, state.targetReplyId) { mutableStateOf(false) }

    LaunchedEffect(listState, state.floorId, state.targetReplyId) {
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
            if (scrolling && !programmaticScroll) userScrolled = true
        }
    }

    LaunchedEffect(state.floorId, state.targetReplyId, state.targetLocated, loaded, target) {
        if (!loaded || target == null || state.targetLocated) return@LaunchedEffect
        val layout =
            snapshotFlow { listState.layoutInfo }
                .first { it.viewportSize.height > 0 && it.totalItemsCount > target.index }
        if (!userScrolled) {
            programmaticScroll = true
            try {
                scrollToSubFloorTarget(listState, layout, target, reducedMotion) { userScrolled }
            } finally {
                programmaticScroll = false
            }
            highlightedReplyId = target.replyId
        }
        onLocated(state.floorId, target.replyId)
    }

    LaunchedEffect(state.floorId, highlightedReplyId, reducedMotion) {
        if (highlightedReplyId == null) {
            highlightVisible = false
            return@LaunchedEffect
        }
        highlightVisible = true
        delay(if (reducedMotion) TARGET_HIGHLIGHT_REDUCED_HOLD_MS else TARGET_HIGHLIGHT_HOLD_MS)
        highlightVisible = false
    }

    val alpha by animateFloatAsState(
        targetValue = if (highlightVisible) 1f else 0f,
        animationSpec = tween(durationMillis = if (reducedMotion || highlightVisible) 0 else TARGET_HIGHLIGHT_FADE_MS),
        label = "subfloorTargetHighlightAlpha",
    )
    return SubFloorHighlightState(highlightedReplyId, alpha)
}

private suspend fun scrollToSubFloorTarget(
    listState: LazyListState,
    layout: androidx.compose.foundation.lazy.LazyListLayoutInfo,
    target: SubFloorTarget,
    reducedMotion: Boolean,
    isUserScrolled: () -> Boolean,
) {
    val existing = layout.visibleItemsInfo.firstOrNull { it.key == target.key }
    val fullyVisible =
        existing != null &&
            existing.offset >= layout.viewportStartOffset &&
            existing.offset + existing.size <= layout.viewportEndOffset
    if (fullyVisible) return
    listState.scrollToItem(target.index)
    val settled =
        snapshotFlow { listState.layoutInfo }
            .first { info -> info.visibleItemsInfo.any { it.key == target.key } }
    val item = settled.visibleItemsInfo.firstOrNull { it.key == target.key }
    val viewportHeight = settled.viewportEndOffset - settled.viewportStartOffset
    val canCenter = item != null && viewportHeight > 0 && item.size < viewportHeight && !isUserScrolled()
    if (canCenter) {
        val desiredOffset = (viewportHeight - item.size) / 2
        val delta = item.offset - desiredOffset
        if (abs(delta) > 1) {
            if (reducedMotion) {
                listState.scrollToItem(target.index, scrollOffset = -desiredOffset)
            } else {
                listState.animateScrollBy(delta.toFloat())
            }
        }
    }
}
