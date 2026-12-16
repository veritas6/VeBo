package com.weiboreopen.app.ui.components

import android.content.ClipData
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.Motion
import com.weiboreopen.app.design.READ_CONTENT_ALPHA
import com.weiboreopen.app.design.TactileCounter
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboHapticType
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.dissolveOnRemoval
import com.weiboreopen.app.design.oledThumbnailDimColorFilter
import com.weiboreopen.app.design.pressScaleClickable
import com.weiboreopen.app.design.rememberReducedMotion
import com.weiboreopen.app.design.rememberWeiboHaptics
import com.weiboreopen.app.design.scaledBodySecondary
import com.weiboreopen.app.media.MediaGrid
import com.weiboreopen.core.Author
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Immutable
data class StatusCardActions(
    val text: RichTextActions,
    val onOpenDetail: (String) -> Unit,
    val onOpenImage: (statusId: String, index: Int) -> Unit,
    val onOpenVideo: (statusId: String, index: Int) -> Unit,
    val onEngagement: (statusId: String, action: StatusAction) -> Unit,
    val onRemovalRequested: (statusId: String, removal: StatusRemoval) -> Unit,
    val onRemovalFinished: (String) -> Unit,
    val onOpenMoreSheet: ((String) -> Unit)? = null,
    val onOpenRepostDetail: ((String) -> Unit)? = null,
    val onLongPressLikeHint: (() -> Unit)? = null,
)

private const val FEED_BODY_LINES = 6
private const val UNDO_DURATION_MILLIS = 4_000L

/** The parent keeps a pending item until onRemovalFinished and owns its undo transaction. */
@Composable
fun StatusCard(
    item: StatusCardItem,
    actions: StatusCardActions,
    modifier: Modifier = Modifier,
    removalPending: Boolean = false,
    readDimmed: Boolean = false,
    header: (@Composable () -> Unit)? = null,
) {
    val removal =
        if (removalPending) {
            key(item.id) {
                val haptics = rememberWeiboHaptics()
                Modifier.dissolveOnRemoval(
                    onStart = { haptics.perform(WeiboHapticType.DestructiveConfirm) },
                    onFinished = { actions.onRemovalFinished(item.id) },
                )
            }
        } else {
            Modifier
        }
    Column(
        modifier
            .fillMaxWidth()
            .then(removal)
            .background(LocalWeiboColors.current.surface)
            .clickable(enabled = !removalPending, onClickLabel = "查看微博详情") {
                actions.onOpenDetail(item.id)
            },
    ) {
        header?.invoke()
        StatusContent(
            item,
            actions,
            maxLines = FEED_BODY_LINES,
            enabled = !removalPending,
            presentation =
                StatusBodyPresentation(
                    expandable = item.isLongText,
                    readDimmed = readDimmed,
                    compactTop = header != null,
                ),
        )
        WeiboHairlineDivider()
    }
}

/** Present from the list's SnackbarHost after removing a row. True means the user chose to restore it. */
suspend fun SnackbarHostState.offerStatusUndo(message: String): Boolean =
    withTimeoutOrNull(UNDO_DURATION_MILLIS) {
        showSnackbar(message, actionLabel = "撤销", duration = SnackbarDuration.Indefinite)
    } == SnackbarResult.ActionPerformed

@Immutable
internal data class StatusBodyPresentation(
    val expandable: Boolean,
    val fullTextLoading: Boolean = false,
    val fullTextError: String? = null,
    val onRetryLongText: () -> Unit = {},
    val readDimmed: Boolean = false,
    val showEngagement: Boolean = true,
    val compactTop: Boolean = false,
)

@Composable
internal fun StatusContent(
    item: StatusCardItem,
    actions: StatusCardActions,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    enabled: Boolean = true,
    presentation: StatusBodyPresentation = StatusBodyPresentation(expandable = item.isLongText),
) {
    val layout = StatusLayoutSpec(maxLines, enabled, presentation)
    if (presentation.showEngagement) {
        FeedTwoColumnStatus(item, actions, layout, modifier)
    } else {
        DetailFullWidthStatus(item, actions, layout, modifier)
    }
}

@Immutable
private data class StatusLayoutSpec(
    val maxLines: Int,
    val enabled: Boolean,
    val presentation: StatusBodyPresentation,
) {
    val textAlpha: Float get() = if (presentation.readDimmed) READ_CONTENT_ALPHA else 1f
}

@Composable
private fun FeedTwoColumnStatus(
    item: StatusCardItem,
    actions: StatusCardActions,
    layout: StatusLayoutSpec,
    modifier: Modifier = Modifier,
) {
    val showBar = LocalReaderStyle.current.feedReading.showEngagement
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(
                    start = 14.dp,
                    end = 12.dp,
                    top = if (layout.presentation.compactTop) 2.dp else 11.dp,
                    bottom = if (showBar) 2.dp else 12.dp,
                ),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier
                .widthIn(min = 40.dp, max = 40.dp)
                .heightIn(min = 48.dp)
                .clickable(enabled = layout.enabled, onClickLabel = "打开作者主页") {
                    actions.text.onUserClick(item.author.id.ifBlank { item.author.name })
                },
            contentAlignment = Alignment.TopCenter,
        ) {
            RingedAuthorAvatar(item.author, 40.dp, Modifier.padding(top = 2.dp).alpha(layout.textAlpha))
        }
        Column(Modifier.weight(1f)) {
            FeedAuthorHeaderRow(item, actions, layout.enabled, layout.textAlpha)
            StatusPostBody(item, actions, layout, Modifier.padding(top = 2.dp, end = 4.dp), spacing = 8.dp)
            if (showBar) {
                StatusEngagementBar(
                    item.engagement,
                    { action ->
                        if (action == StatusAction.Comment) {
                            actions.onOpenDetail(item.id)
                        } else {
                            actions.onEngagement(item.id, action)
                        }
                    },
                    enabled = layout.enabled,
                    onLongPressLikeHint = actions.onLongPressLikeHint,
                )
            }
        }
    }
}

@Composable
private fun DetailFullWidthStatus(
    item: StatusCardItem,
    actions: StatusCardActions,
    layout: StatusLayoutSpec,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        StatusAuthorLine(item, actions, layout.enabled, layout.textAlpha, showMenu = false)
        StatusPostBody(item, actions, layout, Modifier.padding(top = 10.dp), spacing = 10.dp)
    }
}

@Composable
private fun StatusPostBody(
    item: StatusCardItem,
    actions: StatusCardActions,
    layout: StatusLayoutSpec,
    modifier: Modifier = Modifier,
    spacing: Dp = 8.dp,
) {
    val animateSize = Motion.springOrSnap<androidx.compose.ui.unit.IntSize>(Motion.Standard, rememberReducedMotion())
    Column(modifier, verticalArrangement = Arrangement.spacedBy(spacing)) {
        if (item.visibleSpans.isNotEmpty() || item.isLongText || item.article == null) {
            Column(
                Modifier.animateContentSize(animateSize).alpha(layout.textAlpha),
                verticalArrangement = Arrangement.spacedBy(WeiboSpacing.xSmall),
            ) {
                StatusBody(item, actions, layout)
            }
        }
        StatusMedia(item, actions)
        ArticleCard(item, actions.text, layout.enabled, detail = !layout.presentation.showEngagement)
        StatusQuoteBlock(item.quote, actions, layout)
    }
}

@Composable
private fun FeedAuthorHeaderRow(
    item: StatusCardItem,
    actions: StatusCardActions,
    enabled: Boolean,
    textAlpha: Float,
) {
    val colors = LocalWeiboColors.current
    val inlineMeta =
        remember(item.timeLabel, item.ipLocation, item.editLabel) {
            listOfNotNull(item.timeLabel, item.ipLocation, item.editLabel)
                .filter(String::isNotBlank)
                .joinToString(" · ")
        }
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                .weight(1f)
                .wrapContentWidth(Alignment.Start)
                .alpha(textAlpha)
                .clickable(enabled = enabled, onClickLabel = "打开作者主页") {
                    actions.text.onUserClick(item.author.id.ifBlank { item.author.name })
                }.padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                item.author.name,
                Modifier.weight(1f, fill = false),
                color = colors.textPrimary,
                style = WeiboTypography.bodyPrimary.copy(fontWeight = FontWeight.Bold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            AuthorBadges(item.author)
            if (inlineMeta.isNotEmpty()) {
                Text(
                    "· $inlineMeta",
                    color = colors.textTertiary,
                    style = WeiboTypography.tabularCaption,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        StatusMenu(item, actions, enabled)
    }
}

@Composable
private fun StatusBody(
    item: StatusCardItem,
    actions: StatusCardActions,
    layout: StatusLayoutSpec,
) {
    val presentation = layout.presentation
    var overflow by remember(item.id, item.visibleSpans, layout.maxLines) { mutableStateOf(false) }
    RichStatusText(
        item.visibleSpans,
        actions.text,
        modifier =
            if (presentation.showEngagement) {
                Modifier.clickable(enabled = layout.enabled, onClickLabel = "打开微博正文") {
                    actions.onOpenDetail(item.id)
                }
            } else {
                Modifier
            },
        maxLines = if (item.inlineText?.expanded == true) Int.MAX_VALUE else layout.maxLines,
        onTextLayout = { overflow = it.hasVisualOverflow || it.lineCount > layout.maxLines },
    )
    val colors = LocalWeiboColors.current
    when {
        presentation.fullTextError != null -> InlineAction("全文加载失败，重试", onClick = presentation.onRetryLongText)
        presentation.fullTextLoading -> Text("正在载入全文…", color = colors.textSecondary, style = WeiboTypography.caption)
        presentation.showEngagement && (presentation.expandable || overflow) -> {
            FullTextAction(item.inlineText, layout.enabled) { actions.onOpenDetail(item.id) }
        }
    }
}

@Composable
private fun FullTextAction(
    inline: InlineFullText?,
    enabled: Boolean,
    openDetail: () -> Unit,
) {
    val label =
        when {
            inline?.loading == true -> "正在载入全文…"
            inline?.failed == true -> "全文加载失败，重试"
            inline?.expanded == true -> "收起"
            else -> "展开全文"
        }
    InlineAction(label, enabled = enabled && inline?.loading != true, onClick = inline?.onToggle ?: openDetail)
}

@Composable
internal fun InlineAction(
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    Text(
        text = label,
        modifier =
            modifier
                .clickable(
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onClick,
                ).padding(vertical = 2.dp),
        color = if (enabled) colors.accent else colors.textTertiary,
        style = WeiboTypography.labelMedium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun StatusAuthorLine(
    item: StatusCardItem,
    actions: StatusCardActions,
    enabled: Boolean,
    textAlpha: Float,
    showMenu: Boolean,
) {
    val colors = LocalWeiboColors.current
    val metadata =
        remember(item.timeLabel, item.ipLocation, item.source, item.editLabel) {
            listOfNotNull(item.timeLabel, item.ipLocation, item.editLabel, item.source)
                .filter(String::isNotBlank)
                .joinToString(" · ")
        }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.avatarGap),
    ) {
        Box(
            Modifier
                .widthIn(
                    min = 36.dp,
                    max = 36.dp,
                ).heightIn(min = 48.dp)
                .clickable(enabled = enabled, onClickLabel = "打开作者主页") {
                    actions.text.onUserClick(item.author.id.ifBlank { item.author.name })
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            RingedAuthorAvatar(item.author, 36.dp, Modifier.alpha(textAlpha))
        }
        Column(
            Modifier
                .weight(1f)
                .heightIn(min = WeiboSpacing.minTouchTarget)
                .alpha(textAlpha)
                .clickable(enabled = enabled, onClickLabel = "打开作者主页") {
                    actions.text.onUserClick(item.author.id.ifBlank { item.author.name })
                },
            verticalArrangement = Arrangement.Center,
        ) {
            AuthorName(item.author)
            if (metadata.isNotEmpty()) {
                Text(
                    metadata,
                    color = colors.textTertiary,
                    style = WeiboTypography.tabularCaption,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (showMenu) StatusMenu(item, actions, enabled)
    }
}

@Composable
private fun AuthorName(author: Author) {
    val colors = LocalWeiboColors.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            author.name,
            Modifier.weight(1f, fill = false),
            color = colors.textPrimary,
            style = WeiboTypography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        AuthorBadges(author)
    }
}

@Composable
private fun AuthorBadges(author: Author) {
    val colors = LocalWeiboColors.current
    VerifiedBadge(author.verified, verificationType = author.verificationType)
    if (author.isMutualFollow) {
        Text(
            "互相关注",
            modifier =
                Modifier
                    .background(colors.surfaceElevated, RoundedCornerShape(WeiboRadius.capsule))
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            color = colors.textSecondary,
            style = WeiboTypography.caption,
        )
    }
}

@Composable
private fun StatusMenu(
    item: StatusCardItem,
    actions: StatusCardActions,
    enabled: Boolean,
) {
    var expanded by remember(item.id) { mutableStateOf(false) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val close = { expanded = false }
    Box {
        SocialIconButton(
            SocialGlyph.More,
            { actions.onOpenMoreSheet?.invoke(item.id) ?: run { expanded = true } },
            enabled = enabled,
            tint = LocalWeiboColors.current.textTertiary,
        )
        com.weiboreopen.app.design.WeiboDropdownMenu(
            expanded = expanded && enabled,
            onDismissRequest = close,
        ) {
            MenuAction("复制文案", close) {
                val text = item.spans.joinToString("") { it.text }
                scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("微博正文", text))) }
            }
            MenuAction("隐藏此条", close) { actions.onRemovalRequested(item.id, StatusRemoval.Hide) }
            MenuAction("屏蔽该作者", close) { actions.onRemovalRequested(item.id, StatusRemoval.MuteAuthor) }
            MenuAction("按关键词屏蔽", close) { actions.onRemovalRequested(item.id, StatusRemoval.MuteKeyword) }
            MenuAction("打开详情", close) { actions.onOpenDetail(item.id) }
        }
    }
}

@Composable
private fun MenuAction(
    label: String,
    close: () -> Unit,
    onClick: () -> Unit,
) {
    DropdownMenuItem(text = { Text(label, style = WeiboTypography.bodySecondary) }, onClick = {
        close()
        onClick()
    })
}

@Composable
private fun StatusMedia(
    item: StatusCardItem,
    actions: StatusCardActions,
) {
    if (item.media.isNotEmpty()) {
        MediaGrid(
            media = item.media,
            onOpenImage = { actions.onOpenImage(item.id, it) },
            onOpenVideo = { actions.onOpenVideo(item.id, it) },
            modifier = thumbnailDimModifier(),
            previewMetadata = item.mediaMetadata,
        )
    }
}

@Composable
private fun StatusQuoteBlock(
    quote: StatusQuote?,
    actions: StatusCardActions,
    layout: StatusLayoutSpec,
) {
    if (quote == null) return
    val colors = LocalWeiboColors.current
    val shape = RoundedCornerShape(12.dp)
    val open = actions.onOpenRepostDetail ?: actions.onOpenDetail
    val click =
        if (quote is StatusQuote.Visible) {
            Modifier.clickable(enabled = layout.enabled, onClickLabel = "打开原微博") { open(quote.status.id) }
        } else {
            Modifier
        }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.surfaceElevated.copy(alpha = 0.60f))
                .border(BorderStroke(0.75.dp, colors.borderSubtle), shape)
                .then(click)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        when (quote) {
            StatusQuote.Unavailable ->
                Text(
                    "原微博已不可见",
                    color = colors.textSecondary,
                    style = WeiboTypography.bodySecondary,
                )
            is StatusQuote.Visible -> {
                val status = quote.status
                QuoteAuthorLine(status.author, layout.textAlpha) {
                    actions.text.onUserClick(status.author.id.ifBlank { status.author.name })
                }
                if (status.visibleSpans.isNotEmpty()) {
                    RichStatusText(
                        status.visibleSpans,
                        actions.text,
                        modifier = Modifier.alpha(layout.textAlpha),
                        style = LocalReaderStyle.current.scaledBodySecondary().copy(color = colors.textPrimary),
                    )
                }
                if (status.isLongText) FullTextAction(status.inlineText, layout.enabled) { open(status.id) }
                StatusMedia(status, actions)
                ArticleCard(status, actions.text, layout.enabled, quoted = true)
            }
        }
    }
}

@Composable
private fun QuoteAuthorLine(
    author: Author,
    textAlpha: Float,
    onClick: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    Row(
        modifier =
            Modifier
                .alpha(textAlpha)
                .clickable(role = Role.Button, onClickLabel = "打开原微博作者主页", onClick = onClick)
                .padding(vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = "@${author.name}",
            modifier = Modifier.weight(1f, fill = false),
            color = colors.accent,
            style = WeiboTypography.labelMedium.copy(fontWeight = FontWeight.Medium),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        AuthorBadges(author)
    }
}

@Composable
internal fun StatusEngagementBar(
    engagement: StatusEngagement,
    onAction: (StatusAction) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onLongPressLikeHint: (() -> Unit)? = null,
) {
    val haptics = rememberWeiboHaptics()
    Row(modifier.fillMaxWidth()) {
        EngagementButton(
            SocialGlyph.Repost,
            engagement.reposts,
            Modifier.weight(1f),
            enabled = enabled,
        ) {
            onAction(StatusAction.Repost)
        }
        EngagementButton(
            SocialGlyph.Comment,
            engagement.comments,
            Modifier.weight(1f),
            enabled = enabled,
        ) {
            onAction(StatusAction.Comment)
        }
        LikeEngagementButton(
            engagement.likes,
            Modifier.weight(1f),
            engagement.liked,
            enabled,
            onLongPressLikeHint,
        ) { onAction(StatusAction.Like) }
        if (LocalReaderStyle.current.feedReading.showFavorite) {
            EngagementButton(
                SocialGlyph.Favorite,
                engagement.favorites,
                Modifier.weight(1f),
                engagement.favorited,
                enabled,
                onClick =
                    rememberEngagementToggle(enabled, engagement.favorited, { onAction(StatusAction.Favorite) }) {
                        haptics.perform(WeiboHapticType.FavoriteToggle)
                    },
            )
        }
    }
}

@Composable
internal fun EngagementButton(
    glyph: SocialGlyph,
    count: Long?,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    EngagementControl(glyph, count, active, modifier.pressScaleClickable(onClick, enabled, Role.Button))
}

// The owner applies accepted toggles optimistically. A rejected write leaves the selection unchanged.
@Composable
private fun rememberEngagementToggle(
    enabled: Boolean,
    active: Boolean,
    onToggle: () -> Unit,
    onAccepted: () -> Unit,
): () -> Unit {
    val canToggle by rememberUpdatedState(enabled)
    var requested by remember { mutableStateOf<Boolean?>(null) }
    if (requested != null) {
        SideEffect {
            if (requested == active) onAccepted()
            requested = null
        }
    }
    return {
        if (canToggle && requested == null) {
            requested = !active
            onToggle()
        }
    }
}

@Composable
internal fun LikeEngagementButton(
    count: Long,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    enabled: Boolean = true,
    onHint: (() -> Unit)? = null,
    onToggle: () -> Unit,
) {
    val haptics = rememberWeiboHaptics()
    val scope = rememberCoroutineScope()
    val reduced = rememberReducedMotion()
    val pulse = remember { Animatable(Motion.RESTING_SCALE) }
    LaunchedEffect(active, reduced) {
        if (!active || reduced) pulse.snapTo(Motion.RESTING_SCALE)
    }
    val toggle =
        rememberEngagementToggle(enabled, active, onToggle) {
            if (active && !reduced) {
                scope.launch {
                    pulse.snapTo(Motion.PRESSED_SCALE)
                    pulse.animateTo(LIKE_PEAK, Motion.FadeFast)
                    pulse.animateTo(Motion.RESTING_SCALE, Motion.Snappy.spec())
                }
            }
            haptics.perform(WeiboHapticType.LikeToggle)
        }
    val click =
        if (LocalReaderStyle.current.longPressToLike) {
            Modifier.combinedClickable(
                enabled = enabled,
                role = Role.Button,
                onClick = { onHint?.invoke() },
                onLongClick = toggle,
                onLongClickLabel = "长按点赞",
                hapticFeedbackEnabled = false,
            )
        } else {
            Modifier.clickable(enabled = enabled, role = Role.Button, onClick = toggle)
        }
    EngagementControl(
        SocialGlyph.Like,
        count,
        active,
        modifier.then(click),
        Modifier.graphicsLayer {
            scaleX = pulse.value
            scaleY = scaleX
        },
    )
}

private const val LIKE_PEAK = 1.08f

@Composable
private fun EngagementControl(
    glyph: SocialGlyph,
    count: Long?,
    active: Boolean,
    modifier: Modifier = Modifier,
    iconModifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    val color =
        when {
            active && glyph == SocialGlyph.Like -> colors.likeActive
            active && glyph == SocialGlyph.Favorite -> colors.favoriteActive
            else -> colors.textSecondary
        }
    Row(
        modifier =
            modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .semantics {
                    contentDescription = glyph.label
                    if (glyph == SocialGlyph.Like || glyph == SocialGlyph.Favorite) selected = active
                },
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (glyph == SocialGlyph.Favorite) {
            val fill =
                animateFloatAsState(
                    if (active) 1f else 0f,
                    Motion.springOrSnap(Motion.Snappy, rememberReducedMotion()),
                    label = "Favorite fill",
                )
            Box {
                SocialIcon(glyph, colors.textSecondary, Modifier.size(16.dp))
                SocialIcon(
                    glyph,
                    colors.favoriteActive,
                    Modifier.size(16.dp).graphicsLayer {
                        alpha = fill.value.coerceIn(0f, 1f)
                    },
                    filled = true,
                )
            }
        } else {
            SocialIcon(glyph, color, iconModifier.size(16.dp), filled = active)
        }
        if (count != null) TactileCounter(count, color = color, hideZero = true)
    }
}

@Composable
internal fun RingedAuthorAvatar(
    author: Author,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    AuthorAvatar(author, size, modifier)
}

@Composable
private fun thumbnailDimModifier(): Modifier {
    if (!LocalWeiboColors.current.isDark) return Modifier
    val filter = remember { oledThumbnailDimColorFilter(true) }
    val layer = rememberGraphicsLayer()
    return Modifier.drawWithContent {
        layer.record { this@drawWithContent.drawContent() }
        layer.colorFilter = filter
        drawLayer(layer)
    }
}
