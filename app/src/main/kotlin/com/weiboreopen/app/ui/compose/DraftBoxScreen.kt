package com.weiboreopen.app.ui.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboButtonVariant
import com.weiboreopen.app.design.WeiboDestructiveDialog
import com.weiboreopen.app.design.WeiboEmptyState
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIconButton
import com.weiboreopen.core.ContentDeclaration
import com.weiboreopen.core.DraftMode
import com.weiboreopen.core.DraftPost
import com.weiboreopen.core.PostVisibility
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun draftPreview(draft: DraftPost): String =
    draft.text.trim().ifBlank {
        when {
            draft.videoUri != null -> "包含视频"
            draft.imageUris.isNotEmpty() -> "仅包含 ${draft.imageUris.size} 张图片"
            draft.declaration != ContentDeclaration.Unselected || draft.contentWarning -> "包含内容声明"
            else -> "没有正文"
        }
    }

internal fun draftModeLabel(mode: DraftMode): String =
    when (mode) {
        DraftMode.Publish -> "发布"
        DraftMode.Repost -> "转发"
        DraftMode.Comment -> "评论"
        DraftMode.Reply -> "回复"
    }

private val draftTimeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

internal fun draftTimestamp(
    updatedAtMs: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): String = if (updatedAtMs <= 0) "" else draftTimeFormat.withZone(zone).format(Instant.ofEpochMilli(updatedAtMs))

data class DraftBoxActions(
    val onBack: () -> Unit,
    val onRestoreDraft: (DraftPost) -> Unit,
    val onDeleteDraft: (String) -> Unit,
    val onNewPost: () -> Unit,
    val onClearAll: ((Set<String>) -> Unit)? = null,
)

@Composable
fun DraftBoxScreen(
    drafts: List<DraftPost>,
    actions: DraftBoxActions,
    modifier: Modifier = Modifier,
    activeDraftId: String? = null,
) {
    val colors = LocalWeiboColors.current
    var clearIds by rememberSaveable { mutableStateOf<List<String>?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    Column(modifier.fillMaxSize().background(colors.background)) {
        DraftBoxHeader(actions, drafts.isNotEmpty()) { clearIds = drafts.map { it.id } }
        WeiboHairlineDivider()
        if (drafts.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                WeiboEmptyState("还没有草稿")
            }
        } else {
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(bottom = WeiboSpacing.large),
            ) {
                items(items = drafts, key = { it.id }, contentType = { "draft" }) { draft ->
                    val active = draft.id == activeDraftId
                    DraftRow(
                        draft,
                        { actions.onRestoreDraft(draft) },
                        if (active) null else ({ deleteId = draft.id }),
                        active,
                    )
                }
            }
        }
    }
    deleteId?.let { id ->
        WeiboDestructiveDialog("删除这条草稿？", "删除后无法恢复。", "删除", { deleteId = null }, {
            deleteId = null
            actions.onDeleteDraft(id)
        })
    }
    val confirmed = clearIds
    if (confirmed != null && actions.onClearAll != null) {
        WeiboDestructiveDialog("清空全部草稿？", "删除后无法恢复。", "清空", { clearIds = null }, {
            clearIds = null
            actions.onClearAll(confirmed.toSet())
        })
    }
}

@Composable
private fun DraftBoxHeader(
    actions: DraftBoxActions,
    hasDrafts: Boolean,
    onRequestClearAll: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    Row(
        Modifier.fillMaxWidth().background(colors.surface).padding(horizontal = WeiboSpacing.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SocialIconButton(SocialGlyph.Back, actions.onBack)
        Text(
            "草稿箱",
            Modifier.weight(1f),
            style = WeiboTypography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = colors.textPrimary,
        )
        WeiboButton("写微博", actions.onNewPost, Modifier.heightIn(min = 48.dp), WeiboButtonVariant.Ghost)
        if (actions.onClearAll != null && hasDrafts) {
            SocialIconButton(SocialGlyph.Trash, onRequestClearAll, label = "清空", tint = colors.danger)
        }
    }
}

@Composable
private fun DraftRow(
    draft: DraftPost,
    onRestore: () -> Unit,
    onDelete: (() -> Unit)?,
    active: Boolean,
) {
    val colors = LocalWeiboColors.current
    Column(Modifier.fillMaxWidth().background(colors.surface)) {
        Row(
            Modifier.fillMaxWidth().padding(end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .heightIn(min = 52.dp)
                    .clickable(role = Role.Button, onClick = onRestore)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.medium),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DraftAttachmentPreview(draft)
                DraftSummary(draft, active, Modifier.weight(1f))
            }
            if (onDelete != null) SocialIconButton(SocialGlyph.Trash, onDelete, label = "删除", tint = colors.danger)
        }
        WeiboHairlineDivider()
    }
}

@Composable
private fun DraftAttachmentPreview(draft: DraftPost) {
    val size = Modifier.size(52.dp)
    val video = draft.videoUri
    val photo = draft.imageUris.firstOrNull()
    when {
        video != null -> DraftVideoThumbnail(video, size)
        photo != null ->
            AsyncImage(
                model = photo,
                contentDescription = null,
                modifier = size.clip(RectangleShape).background(LocalWeiboColors.current.surfaceElevated),
                contentScale = ContentScale.Crop,
            )
    }
}

@Composable
private fun DraftSummary(
    draft: DraftPost,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(WeiboSpacing.xSmall)) {
        Text(
            draftPreview(draft),
            color = colors.textPrimary,
            style = WeiboTypography.bodyPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        draftTimestamp(draft.updatedAtMs).takeIf(String::isNotEmpty)?.let { timestamp ->
            Text(timestamp, color = colors.textSecondary, style = WeiboTypography.tabularCaption)
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.xSmall),
            verticalArrangement = Arrangement.spacedBy(WeiboSpacing.xSmall),
        ) {
            DraftBadge(draftModeLabel(draft.mode))
            if (active) DraftBadge("正在编辑", emphasized = true)
            if (draft.mode == DraftMode.Publish || draft.visibility != PostVisibility.Public) {
                DraftBadge(draft.visibility?.label ?: "未确认阅读权限")
            }
            if (draft.imageUris.isNotEmpty()) DraftBadge("${draft.imageUris.size} 张图片")
            if (draft.videoUri != null) DraftBadge("视频")
            if (draft.declaration != ContentDeclaration.Unselected) DraftBadge(draft.declaration.declarationBadge)
            if (draft.contentWarning) DraftBadge("不适提醒")
        }
    }
}

@Composable
private fun DraftBadge(
    label: String,
    emphasized: Boolean = false,
) {
    val colors = LocalWeiboColors.current
    Box(
        Modifier
            .background(
                if (emphasized) colors.accentSurface else colors.surfaceElevated,
                RoundedCornerShape(WeiboRadius.capsule),
            ).padding(horizontal = WeiboSpacing.small, vertical = WeiboSpacing.xSmall),
    ) {
        Text(label, color = if (emphasized) colors.accent else colors.textSecondary, style = WeiboTypography.caption)
    }
}
