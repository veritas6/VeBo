package com.weiboreopen.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboButtonVariant
import com.weiboreopen.app.design.WeiboDestructiveDialog
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSheetDragHandle
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.core.PostVisibility

enum class StatusOwnership {
    Own,
    Other,
    Unknown,
}

@Immutable
data class StatusMoreCapabilities(
    val ownership: StatusOwnership = StatusOwnership.Unknown,
    val isFavorited: Boolean = false,
    val isSpecialFollow: Boolean = false,
    val canGenerateLongImage: Boolean = true,
    val sourceLabel: String? = null,
    val hasEditHistory: Boolean = false,
    val messagesMuted: Boolean = false,
)

@Immutable
sealed interface StatusMoreAction {
    data object CopyText : StatusMoreAction

    data object ShareSystem : StatusMoreAction

    data object SaveLongImage : StatusMoreAction

    data object FastRepost : StatusMoreAction

    data object ToggleFavorite : StatusMoreAction

    data object ToggleSpecialFollow : StatusMoreAction

    data object ViewEditHistory : StatusMoreAction

    data class ChangeVisibility(
        val visibility: PostVisibility,
    ) : StatusMoreAction

    data object DeleteOwnPost : StatusMoreAction

    data object HidePost : StatusMoreAction

    data object ToggleMuteMessages : StatusMoreAction

    data object MuteAuthor : StatusMoreAction

    data class MuteSource(
        val source: String,
    ) : StatusMoreAction

    data object MuteKeyword : StatusMoreAction

    data object BlockAuthor : StatusMoreAction
}

@Composable
fun StatusMoreSheet(
    item: StatusCardItem,
    capabilities: StatusMoreCapabilities,
    onAction: (StatusMoreAction) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    StatusSheetFrame(onDismiss, modifier) { StatusMoreContent(item, capabilities, onAction) }
}

@Composable
internal fun StatusMoreContent(
    item: StatusCardItem,
    capabilities: StatusMoreCapabilities,
    onAction: (StatusMoreAction) -> Unit,
) {
    var pending by remember(item.id, capabilities.ownership) { mutableStateOf<StatusMoreAction?>(null) }
    var choosingVisibility by remember(item.id, capabilities.ownership) { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = WeiboSpacing.medium)
            .padding(bottom = WeiboSpacing.small),
    ) {
        MoreSection("内容与分享", contentActions(capabilities), onAction)
        WeiboHairlineDivider(Modifier.padding(horizontal = WeiboSpacing.small, vertical = WeiboSpacing.xSmall))
        MoreSection("管理与过滤", managementActions(capabilities)) { action ->
            if (action == StatusMoreAction.DeleteOwnPost || action == StatusMoreAction.BlockAuthor) {
                pending = action
            } else {
                onAction(action)
            }
        }
        if (capabilities.ownership == StatusOwnership.Own) {
            MoreRow("修改可见范围", SocialGlyph.Visibility) { choosingVisibility = true }
        }
    }
    pending?.let { action ->
        val deleting = action == StatusMoreAction.DeleteOwnPost
        WeiboDestructiveDialog(
            if (deleting) "删除微博？" else "拉黑 ${item.author.name}？",
            if (deleting) "删除后无法恢复。" else "确认将该作者加入黑名单。",
            if (deleting) "删除" else "拉黑",
            { pending = null },
            {
                pending = null
                onAction(action)
            },
        )
    }
    if (choosingVisibility) {
        PostVisibilityDialog(onDismiss = { choosingVisibility = false }) {
            choosingVisibility = false
            onAction(StatusMoreAction.ChangeVisibility(it))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StatusSheetFrame(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val colors = LocalWeiboColors.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = modifier.testTag("status-sheet"),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.glassSheet,
        contentColor = colors.textPrimary,
        shape = RoundedCornerShape(topStart = WeiboRadius.sheet, topEnd = WeiboRadius.sheet),
        dragHandle = { WeiboSheetDragHandle() },
    ) { content() }
}

private data class MoreEntry(
    val label: String,
    val action: StatusMoreAction,
    val glyph: SocialGlyph,
    val danger: Boolean = false,
)

private fun contentActions(c: StatusMoreCapabilities): List<MoreEntry> =
    buildList {
        add(MoreEntry("复制正文", StatusMoreAction.CopyText, SocialGlyph.Copy))
        add(MoreEntry("分享", StatusMoreAction.ShareSystem, SocialGlyph.Share))
        if (c.canGenerateLongImage) add(MoreEntry("保存长图", StatusMoreAction.SaveLongImage, SocialGlyph.Photo))
        add(MoreEntry("快速转发", StatusMoreAction.FastRepost, SocialGlyph.Repost))
        add(MoreEntry(if (c.isFavorited) "取消收藏" else "收藏", StatusMoreAction.ToggleFavorite, SocialGlyph.Favorite))
        if (c.hasEditHistory) add(MoreEntry("编辑记录", StatusMoreAction.ViewEditHistory, SocialGlyph.History))
    }

private fun managementActions(c: StatusMoreCapabilities): List<MoreEntry> =
    buildList {
        when (c.ownership) {
            StatusOwnership.Own ->
                add(MoreEntry("删除微博", StatusMoreAction.DeleteOwnPost, SocialGlyph.Trash, danger = true))
            StatusOwnership.Other -> {
                val followLabel = if (c.isSpecialFollow) "取消特别关注" else "特别关注"
                add(MoreEntry(followLabel, StatusMoreAction.ToggleSpecialFollow, SocialGlyph.User))
                add(MoreEntry("屏蔽作者", StatusMoreAction.MuteAuthor, SocialGlyph.User))
                add(MoreEntry("拉黑作者", StatusMoreAction.BlockAuthor, SocialGlyph.Block, danger = true))
            }
            StatusOwnership.Unknown -> Unit
        }
        add(MoreEntry("隐藏微博", StatusMoreAction.HidePost, SocialGlyph.Hidden))
        val messageLabel = if (c.messagesMuted) "恢复此微博消息（本机）" else "屏蔽此微博消息（本机）"
        add(MoreEntry(messageLabel, StatusMoreAction.ToggleMuteMessages, SocialGlyph.Comment))
        c.sourceLabel?.takeIf(String::isNotBlank)?.let {
            add(MoreEntry("屏蔽来源 · $it", StatusMoreAction.MuteSource(it), SocialGlyph.Filter))
        }
        add(MoreEntry("屏蔽关键词", StatusMoreAction.MuteKeyword, SocialGlyph.Filter))
    }

@Composable
private fun MoreSection(
    title: String,
    entries: List<MoreEntry>,
    onAction: (StatusMoreAction) -> Unit,
) {
    Text(
        title,
        Modifier.padding(start = WeiboSpacing.small, top = WeiboSpacing.small, bottom = WeiboSpacing.xSmall),
        color = LocalWeiboColors.current.textSecondary,
        style = WeiboTypography.labelMedium,
    )
    entries.forEach { entry -> MoreRow(entry.label, entry.glyph, entry.danger) { onAction(entry.action) } }
}

@Composable
private fun MoreRow(
    label: String,
    glyph: SocialGlyph? = null,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = WeiboSpacing.menuRow)
            .clip(RoundedCornerShape(WeiboRadius.control))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = WeiboSpacing.small, vertical = WeiboSpacing.xSmall),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.medium),
    ) {
        if (glyph != null) {
            SocialIcon(glyph, if (danger) colors.danger else colors.textSecondary, Modifier.size(18.dp))
        }
        Text(label, color = if (danger) colors.danger else colors.textPrimary, style = WeiboTypography.bodyPrimary)
    }
}

@Composable
internal fun PostVisibilityDialog(
    onDismiss: () -> Unit,
    selected: PostVisibility? = null,
    onSelect: (PostVisibility) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("可见范围") },
        text = {
            Column {
                PostVisibility.entries.forEach { visibility ->
                    MoreRow(
                        if (selected ==
                            visibility
                        ) {
                            "${visibility.label} · 当前"
                        } else {
                            visibility.label
                        },
                    ) { onSelect(visibility) }
                }
            }
        },
        confirmButton = { WeiboButton("取消", onDismiss, variant = WeiboButtonVariant.Ghost) },
        containerColor = LocalWeiboColors.current.surface,
    )
}
