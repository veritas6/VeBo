package com.weiboreopen.app.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalSwipeUnderlay
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.ParallaxSwipeBackContainer
import com.weiboreopen.app.design.SwipeBackOptions
import com.weiboreopen.app.design.SwipeUnderlay
import com.weiboreopen.app.design.WeiboAdaptiveContainer
import com.weiboreopen.app.design.WeiboEmptyState
import com.weiboreopen.app.design.WeiboErrorState
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboHapticType
import com.weiboreopen.app.design.WeiboLoadingSkeleton
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.rememberWeiboHaptics
import com.weiboreopen.app.design.swipeUnderlay
import com.weiboreopen.app.ui.components.EngagementButton
import com.weiboreopen.app.ui.components.LikeEngagementButton
import com.weiboreopen.app.ui.components.LocalReadingSelectionEnabled
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIconButton
import com.weiboreopen.app.ui.components.StatusAction
import com.weiboreopen.app.ui.components.StatusBodyPresentation
import com.weiboreopen.app.ui.components.StatusCardActions
import com.weiboreopen.app.ui.components.StatusCardItem
import com.weiboreopen.app.ui.components.StatusContent
import com.weiboreopen.app.ui.compose.ComposeMode
import com.weiboreopen.app.ui.compose.ComposeSheet
import com.weiboreopen.app.ui.compose.ComposeSheetActions
import com.weiboreopen.app.ui.compose.ComposeUiState
import com.weiboreopen.core.Emoji
import com.weiboreopen.core.PostMedia

private val legacyCommentImage: (List<PostMedia.Picture>, Int) -> Unit = { _, _ -> }

enum class QuickReplyOutcome { Sent, OpenedEditor, Failed }

@Immutable
data class DetailScreenActions(
    val status: StatusCardActions,
    val comments: DetailCommentActions,
    val onBack: () -> Unit,
    val onRetry: () -> Unit,
    val onLoadLongText: (statusId: String) -> Unit,
    val onCompose: (ComposeMode) -> Unit,
    val onSelectTab: (DetailTab) -> Unit = {},
    val onLoadMoreReposts: () -> Unit = {},
    val onLoadMoreLikes: () -> Unit = {},
    val onOpenCommentImage: (List<PostMedia.Picture>, Int) -> Unit = legacyCommentImage,
    val onOpenMoreSheet: (() -> Unit)? = null,
    val onQuickReplySubmit: (suspend (String) -> QuickReplyOutcome)? = null,
    val onQuickReplyDraftChange: (String) -> Unit = {},
    val onQuickReplyExpand: (() -> Unit)? = null,
    val repostActions: Map<String, StatusCardActions> = emptyMap(),
    val onDismissEditHistory: () -> Unit = {},
    val onRetryEditHistory: () -> Unit = {},
    val onLoadMoreEditHistory: () -> Unit = {},
    val onOpenAuthorProfile: ((String) -> Unit)? = null,
    val onCommentRepost: (CommentMenuTarget) -> Unit = {},
    val onCommentCopy: (CommentMenuTarget) -> Unit = {},
    val onCommentReport: (CommentMenuTarget) -> Unit = {},
)

@Immutable
data class DetailCommentActions(
    val onSort: (CommentSort) -> Unit,
    val onLoadMore: () -> Unit,
    val onLike: (CommentItem) -> Unit,
    val onOpenImage: (comment: CommentItem, index: Int) -> Unit,
    val onOpenFloor: (CommentItem) -> Unit,
    val onCloseFloor: () -> Unit,
    /** Called for retries and subsequent pages of the selected thread. */
    val onLoadMoreReplies: (CommentItem) -> Unit,
    val onOpenReply: (floor: CommentItem, reply: CommentItem) -> Unit = { floor, _ -> onOpenFloor(floor) },
    val onShowCommentMenu: (CommentMenuTarget) -> Unit = {},
    val onTargetLocated: (floorId: String, replyId: String) -> Unit = { _, _ -> },
)

@Immutable
data class DetailEditor(
    val state: ComposeUiState,
    val actions: ComposeSheetActions,
    val emojiCatalog: List<Emoji> = emptyList(),
    val recentEmoji: List<String> = emptyList(),
)

private const val EDITOR_SUMMARY_LIMIT = 160

/** [DetailScreenActions.onCompose] opens a mode by supplying [editor] on recomposition. */
@Composable
fun StatusDetailScreen(
    state: DetailUiState,
    actions: DetailScreenActions,
    modifier: Modifier = Modifier,
    editor: DetailEditor? = null,
    active: Boolean = true,
    listState: LazyListState = rememberLazyListState(),
) {
    val item = state.status
    var menuTarget by remember(item?.status?.id) { mutableStateOf<CommentMenuTarget?>(null) }
    val historyVisible = state.editHistory != null || state.editHistoryLoading
    val swipeBackEnabled =
        active && state.selectedFloor == null && editor == null && !historyVisible && menuTarget == null
    val openCommentMenu: (CommentMenuTarget) -> Unit = { target ->
        actions.comments.onShowCommentMenu(target)
        menuTarget = target
    }
    LoadDetailText(item, actions)
    val floorUnderlay = remember { SwipeUnderlay() }
    ParallaxSwipeBackContainer(
        onBack = actions.onBack,
        modifier =
            modifier.swipeUnderlay(
                floorUnderlay.takeIf { state.subFloor != null && state.selectedFloor != null },
            ),
        options =
            SwipeBackOptions(
                enabled = swipeBackEnabled,
                allowFullWidthSwipe = true,
            ),
    ) { exit ->
        WeiboAdaptiveContainer(
            Modifier
                .fillMaxSize()
                .background(LocalWeiboColors.current.surface)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        ) {
            Column(Modifier.fillMaxSize()) {
                DetailHeader(exit, actions.onOpenMoreSheet)
                CompositionLocalProvider(LocalReadingSelectionEnabled provides (active && menuTarget == null)) {
                    DetailList(state, actions, listState, openCommentMenu, Modifier.weight(1f))
                }
                if (item != null) DetailQuickBar(item.status, state, actions)
            }
        }
    }
    val floor = state.selectedFloor
    val floorState = state.subFloor
    if (item != null && floor != null && floorState != null) {
        CompositionLocalProvider(LocalSwipeUnderlay provides floorUnderlay) {
            SubFloorSheet(
                floor,
                floorState,
                commentInteractions(item.status.id, actions, openCommentMenu),
                active = active && menuTarget == null,
            )
        }
    }
    DetailSecondaryOverlays(state, actions, editor, menuTarget) { menuTarget = null }
}

@Composable
private fun DetailSecondaryOverlays(
    state: DetailUiState,
    actions: DetailScreenActions,
    editor: DetailEditor?,
    menuTarget: CommentMenuTarget?,
    onDismissMenu: () -> Unit,
) {
    val item = state.status
    val historyVisible = state.editHistory != null || state.editHistoryLoading
    if (item != null && menuTarget != null) {
        CommentActionDialog(
            target = menuTarget,
            onDismiss = onDismissMenu,
            onSelect = { action ->
                onDismissMenu()
                dispatchCommentMenuAction(item.status.id, menuTarget, action, actions)
            },
        )
    }
    if (editor != null) {
        ComposeSheet(editor.state, editor.actions, emojiCatalog = editor.emojiCatalog, recentEmoji = editor.recentEmoji)
    }
    if (historyVisible) {
        EditHistoryDialog(
            revisions = state.editHistory.orEmpty(),
            loading = state.editHistoryLoading,
            onDismiss = actions.onDismissEditHistory,
            error = state.editHistoryError,
            onRetry = actions.onRetryEditHistory,
            onLoadMore = actions.onLoadMoreEditHistory.takeIf { state.hasMoreEditHistory },
        )
    }
}

private fun dispatchCommentMenuAction(
    statusId: String,
    target: CommentMenuTarget,
    action: CommentMenuAction,
    actions: DetailScreenActions,
) {
    when (action) {
        CommentMenuAction.Reply ->
            actions.onCompose(ComposeMode.Reply(statusId, target.comment.id, target.comment.author.name))
        CommentMenuAction.Repost -> actions.onCommentRepost(target)
        CommentMenuAction.Copy -> actions.onCommentCopy(target)
        CommentMenuAction.Report -> actions.onCommentReport(target)
    }
}

@Composable
private fun LoadDetailText(
    item: StatusDetailItem?,
    actions: DetailScreenActions,
) {
    LaunchedEffect(item?.status?.id, item?.needsLongText) {
        if (item != null && item.needsLongText && item.longTextError == null) {
            actions.onLoadLongText(item.status.id)
        }
    }
}

@Composable
private fun DetailHeader(
    onBack: () -> Unit,
    onMore: (() -> Unit)?,
) {
    val colors = LocalWeiboColors.current
    Column(Modifier.fillMaxWidth().background(colors.surface).statusBarsPadding()) {
        Row(
            modifier = Modifier.padding(horizontal = WeiboSpacing.small),
            horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.xSmall),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SocialIconButton(SocialGlyph.Back, onBack, Modifier.size(48.dp), tint = colors.textPrimary)
            Text(
                "微博正文",
                Modifier.weight(1f),
                color = colors.textPrimary,
                style = WeiboTypography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            )
            if (onMore !=
                null
            ) {
                SocialIconButton(SocialGlyph.More, onMore, Modifier.size(48.dp), tint = colors.textPrimary)
            }
        }
        WeiboHairlineDivider()
    }
}

@Composable
private fun DetailList(
    state: DetailUiState,
    actions: DetailScreenActions,
    listState: LazyListState,
    onShowCommentMenu: (CommentMenuTarget) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxWidth()) {
        val detail = state.status
        if (detail == null) {
            MissingStatus(state, actions.onRetry)
        } else {
            StatusTabList(detail, state, actions, listState, onShowCommentMenu)
        }
    }
}

@Composable
private fun StatusTabList(
    detail: StatusDetailItem,
    state: DetailUiState,
    actions: DetailScreenActions,
    listState: LazyListState,
    onShowCommentMenu: (CommentMenuTarget) -> Unit,
) {
    val status = detail.status
    val interactions =
        remember(status.id, actions, onShowCommentMenu) { commentInteractions(status.id, actions, onShowCommentMenu) }
    val loadMoreComments = rememberCommentAppendAction(state, listState, actions.comments.onLoadMore)
    RetainDetailTailOnResize(listState)
    LazyColumn(
        Modifier.fillMaxWidth(),
        state = listState,
        contentPadding = PaddingValues(bottom = WeiboSpacing.large),
    ) {
        item(key = "status:${status.id}", contentType = "status") {
            StatusContent(
                if (detail.displaySpans === status.spans) status else status.copy(spans = detail.displaySpans),
                detailStatusActions(status, actions),
                presentation =
                    StatusBodyPresentation(
                        expandable = false,
                        showEngagement = false,
                        fullTextLoading = detail.needsLongText && detail.longTextError == null,
                        fullTextError = detail.longTextError,
                        onRetryLongText = { actions.onLoadLongText(status.id) },
                    ),
            )
            WeiboHairlineDivider()
        }
        item(key = "detail-tabs", contentType = "detail-tabs") {
            DetailTabHeader(status.engagement, state, actions)
        }
        when (state.activeTab) {
            DetailTab.Comments -> commentTabItems(state, actions, interactions, loadMoreComments)
            DetailTab.Reposts -> repostTabItems(state, actions)
            DetailTab.Likes -> likeTabItems(state, actions)
        }
    }
}

@Composable
private fun rememberCommentAppendAction(
    state: DetailUiState,
    list: LazyListState,
    loadMore: () -> Unit,
): () -> Unit {
    var anchor by remember(list, state.activeTab, state.sort) { mutableStateOf<Pair<Int, Int>?>(null) }

    fun position() = list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset

    LaunchedEffect(state.loading, state.error, state.activeTab, state.sort) {
        if (state.loading) return@LaunchedEffect
        val requestedAt = anchor ?: return@LaunchedEffect
        anchor = null
        // The error footer is taller than the append button. Reveal its full
        // height only if the reader has stayed where they requested more.
        if (state.error != null && requestedAt == position() && !list.isScrollInProgress) {
            list.requestScrollToItem(list.layoutInfo.totalItemsCount - 1)
        }
    }
    return {
        anchor = position()
        loadMore()
    }
}

@Composable
private fun MissingStatus(
    state: DetailUiState,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().padding(WeiboSpacing.large).navigationBarsPadding()) {
        when {
            state.error != null -> WeiboErrorState(state.error, onRetry)
            state.loading -> WeiboLoadingSkeleton()
            else -> WeiboEmptyState("微博已不可见")
        }
    }
}

private fun detailStatusActions(
    status: StatusCardItem,
    actions: DetailScreenActions,
): StatusCardActions =
    actions.status.copy(
        onOpenMoreSheet =
            actions.onOpenMoreSheet?.let { open -> { _: String -> open() } }
                ?: actions.status.onOpenMoreSheet,
        onEngagement = { id, action ->
            if (id == status.id) {
                onStatusAction(status, action, actions)
            } else {
                actions.status.onEngagement(id, action)
            }
        },
    )

@Composable
private fun DetailQuickBar(
    item: StatusCardItem,
    state: DetailUiState,
    actions: DetailScreenActions,
) {
    val colors = LocalWeiboColors.current
    val haptics = rememberWeiboHaptics()
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("detailQuickReplyBar")
            .background(colors.surface)
            .navigationBarsPadding()
            .imePadding()
            .padding(bottom = WeiboSpacing.small),
    ) {
        WeiboHairlineDivider()
        QuickReplyComposer(item.id, state, actions) { commentChip, draft ->
            Row(
                modifier =
                    Modifier.fillMaxWidth().padding(
                        horizontal = WeiboSpacing.medium,
                        vertical = WeiboSpacing.small,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.xSmall),
            ) {
                if (commentChip != null) {
                    CommentChip(Modifier.weight(1f), draft, commentChip)
                } else {
                    CommentChip(Modifier.weight(1f), draft) { onStatusAction(item, StatusAction.Comment, actions) }
                }
                EngagementButton(
                    SocialGlyph.Repost,
                    item.engagement.reposts,
                    Modifier.widthIn(min = 48.dp),
                ) { onStatusAction(item, StatusAction.Repost, actions) }
                LikeEngagementButton(
                    item.engagement.likes,
                    Modifier.widthIn(min = 48.dp),
                    active = item.engagement.liked,
                    onHint = actions.status.onLongPressLikeHint,
                ) { onStatusAction(item, StatusAction.Like, actions) }
                EngagementButton(
                    SocialGlyph.Favorite,
                    item.engagement.favorites,
                    Modifier.widthIn(min = 48.dp),
                    active = item.engagement.favorited,
                ) {
                    haptics.perform(WeiboHapticType.FavoriteToggle)
                    onStatusAction(item, StatusAction.Favorite, actions)
                }
            }
        }
    }
}

private fun onStatusAction(
    item: StatusCardItem,
    action: StatusAction,
    actions: DetailScreenActions,
) {
    when (action) {
        StatusAction.Comment -> actions.onCompose(ComposeMode.Comment(item.id, composeSummary(item)))
        StatusAction.Repost -> actions.onCompose(ComposeMode.Repost(item.id, composeSummary(item)))
        StatusAction.Like, StatusAction.Favorite -> actions.status.onEngagement(item.id, action)
    }
}

private fun composeSummary(item: StatusCardItem): String =
    item.spans
        .joinToString("") {
            it.text
        }.take(EDITOR_SUMMARY_LIMIT)

private fun commentInteractions(
    statusId: String,
    actions: DetailScreenActions,
    onShowCommentMenu: (CommentMenuTarget) -> Unit,
): CommentInteractions {
    val base =
        if (actions.onOpenCommentImage === legacyCommentImage) {
            actions.comments
        } else {
            actions.comments.copy(onOpenImage = {
                comment,
                index,
                ->
                actions.onOpenCommentImage(comment.pictures, index)
            })
        }
    val comments = base.copy(onShowCommentMenu = onShowCommentMenu)
    return CommentInteractions(actions.status.text, comments) { comment ->
        actions.onCompose(ComposeMode.Reply(statusId, comment.id, comment.author.name))
    }
}
