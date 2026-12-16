package com.weiboreopen.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.pressScaleClickable

@Immutable
sealed interface StatusShareAction {
    data object CopyText : StatusShareAction

    data object CopyLink : StatusShareAction

    data object SaveLongImage : StatusShareAction

    data object FastRepost : StatusShareAction

    data object SystemShare : StatusShareAction
}

@Immutable
internal data class StatusShareQuickEntry(
    val label: String,
    val glyph: SocialGlyph,
    val action: StatusShareAction,
)

private val ShareCardShape = RoundedCornerShape(16.dp)
private val ShareTileHighlightShape = RoundedCornerShape(14.dp)

@Composable
fun StatusShareSheet(
    item: StatusCardItem,
    permalink: String?,
    onAction: (StatusShareAction) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    canGenerateLongImage: Boolean = true,
) {
    StatusSheetFrame(onDismiss, modifier) {
        StatusShareContent(item, permalink, onAction, onDismiss, canGenerateLongImage)
    }
}

@Composable
internal fun StatusShareContent(
    item: StatusCardItem,
    permalink: String?,
    onAction: (StatusShareAction) -> Unit,
    onDismiss: () -> Unit,
    canGenerateLongImage: Boolean,
    onBack: (() -> Unit)? = null,
) {
    val previewBody =
        remember(item.id, item.spans) {
            item.spans
                .joinToString("") { it.text }
                .trim()
                .ifBlank { "分享这条微博" }
        }
    val quickEntries = rememberShareQuickEntries(permalink, canGenerateLongImage)
    Column(
        Modifier
            .semantics { contentDescription = "微博分享面板" }
            .verticalScroll(rememberScrollState())
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .padding(bottom = 18.dp),
    ) {
        ShareSheetHeader(onDismiss, onBack)
        Spacer(Modifier.height(6.dp))
        SharePreviewCard(item, previewBody, permalink)
        Spacer(Modifier.height(16.dp))
        ShareQuickRow(quickEntries, onAction)
        Spacer(Modifier.height(14.dp))
        WeiboHairlineDivider()
        Spacer(Modifier.height(12.dp))
        SystemShareFallbackButton { onAction(StatusShareAction.SystemShare) }
    }
}

@Composable
private fun rememberShareQuickEntries(
    permalink: String?,
    canGenerateLongImage: Boolean,
): List<StatusShareQuickEntry> =
    remember(permalink, canGenerateLongImage) {
        buildList {
            add(StatusShareQuickEntry("复制正文", SocialGlyph.Copy, StatusShareAction.CopyText))
            if (!permalink.isNullOrBlank()) {
                add(StatusShareQuickEntry("复制链接", SocialGlyph.Link, StatusShareAction.CopyLink))
            }
            if (canGenerateLongImage) {
                add(StatusShareQuickEntry("保存长图", SocialGlyph.Photo, StatusShareAction.SaveLongImage))
            }
            add(StatusShareQuickEntry("快速转发", SocialGlyph.Repost, StatusShareAction.FastRepost))
        }
    }

@Composable
private fun ShareQuickRow(
    entries: List<StatusShareQuickEntry>,
    onAction: (StatusShareAction) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        entries.forEach { entry ->
            ShareQuickTile(
                label = entry.label,
                glyph = entry.glyph,
                modifier = Modifier.weight(1f),
                onClick = { onAction(entry.action) },
            )
        }
    }
}

@Composable
private fun ShareSheetHeader(
    onDismiss: () -> Unit,
    onBack: (() -> Unit)?,
) {
    val colors = LocalWeiboColors.current
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) SocialIconButton(SocialGlyph.Back, onBack, label = "返回更多", tint = colors.textPrimary)
        Text(
            "分享微博",
            Modifier.weight(1f),
            style = WeiboTypography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = colors.textPrimary,
        )
        SocialIconButton(SocialGlyph.Close, onDismiss, label = "关闭分享面板", tint = colors.textSecondary)
    }
}

@Composable
private fun SharePreviewCard(
    item: StatusCardItem,
    previewBody: String,
    permalink: String?,
) {
    val colors = LocalWeiboColors.current
    val fill = if (colors.isDark) Color.White.copy(alpha = 0.06f) else colors.surfaceElevated
    Column(
        Modifier
            .fillMaxWidth()
            .clip(ShareCardShape)
            .background(fill)
            .border(BorderStroke(0.75.dp, colors.glassBorder), ShareCardShape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AuthorAvatar(item.author, 24.dp)
            Text(
                "@${item.author.name}",
                Modifier.weight(1f, fill = false),
                style = WeiboTypography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            VerifiedBadge(item.author.verified, verificationType = item.author.verificationType)
        }
        Text(
            previewBody,
            style = WeiboTypography.bodySecondary,
            color = colors.textSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (!permalink.isNullOrBlank()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                SocialIcon(SocialGlyph.Link, colors.textTertiary, Modifier.size(13.dp))
                Text(
                    permalink,
                    style = WeiboTypography.tabularCaption,
                    color = colors.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ShareQuickTile(
    label: String,
    glyph: SocialGlyph,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    val circleFill = if (colors.isDark) Color.White.copy(alpha = 0.08f) else colors.surfaceElevated
    Column(
        modifier
            .clip(ShareTileHighlightShape)
            .pressScaleClickable(onClick = onClick, role = Role.Button)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Box(
            Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(circleFill)
                .border(BorderStroke(0.75.dp, colors.glassBorder), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            SocialIcon(glyph, colors.textPrimary, Modifier.size(20.dp))
        }
        Text(
            label,
            style = WeiboTypography.caption.copy(fontWeight = FontWeight.SemiBold),
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SystemShareFallbackButton(onClick: () -> Unit) {
    val colors = LocalWeiboColors.current
    val pillFill = if (colors.isDark) Color.White.copy(alpha = 0.08f) else colors.surfaceElevated
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = WeiboSpacing.minTouchTarget)
            .clip(CircleShape)
            .background(pillFill)
            .border(BorderStroke(0.75.dp, colors.glassBorder), CircleShape)
            .pressScaleClickable(onClick = onClick, role = Role.Button)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SocialIcon(SocialGlyph.Share, colors.textPrimary, Modifier.size(17.dp))
        Text(
            "系统分享",
            style = WeiboTypography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = colors.textPrimary,
        )
    }
}
