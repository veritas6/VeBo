package com.weiboreopen.app.design

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
fun WeiboHairlineDivider(
    modifier: Modifier = Modifier,
    color: Color = LocalWeiboColors.current.borderSubtle,
) {
    val pixel = with(LocalDensity.current) { 1.toDp() }
    Spacer(modifier.fillMaxWidth().height(pixel).background(color))
}

@Composable
internal fun WeiboSheetDragHandle(modifier: Modifier = Modifier) {
    Box(
        modifier.fillMaxWidth().padding(top = WeiboSpacing.medium, bottom = WeiboSpacing.small),
        contentAlignment = Alignment.Center,
    ) {
        Spacer(
            Modifier
                .size(width = 36.dp, height = 4.dp)
                .background(LocalWeiboColors.current.borderStrong.copy(alpha = 0.35f), CircleShape),
        )
    }
}

enum class WeiboButtonVariant {
    Primary,
    Tonal,
    Ghost,
    Danger,
    DangerGhost,
}

@Composable
fun WeiboButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: WeiboButtonVariant = WeiboButtonVariant.Primary,
    enabled: Boolean = true,
) {
    val colors = LocalWeiboColors.current
    val background =
        when (variant) {
            WeiboButtonVariant.Primary -> if (enabled) colors.accent else colors.surfaceElevated
            WeiboButtonVariant.Tonal ->
                if (enabled) colors.surfaceElevated else colors.surfaceElevated.copy(alpha = 0.6f)
            WeiboButtonVariant.Danger -> if (enabled) colors.danger else colors.surfaceElevated
            WeiboButtonVariant.Ghost, WeiboButtonVariant.DangerGhost -> Color.Transparent
        }
    val foreground =
        when {
            !enabled -> colors.textSecondary
            variant == WeiboButtonVariant.Primary -> colors.onAccent
            variant == WeiboButtonVariant.Danger -> colors.onDanger
            variant == WeiboButtonVariant.DangerGhost -> colors.danger
            else -> colors.textPrimary
        }
    val shape = CircleShape
    Box(
        modifier =
            modifier
                .heightIn(min = WeiboSpacing.minTouchTarget)
                .clip(shape)
                .pressScaleClickable(onClick = onClick, enabled = enabled, role = Role.Button)
                .background(background, shape)
                .padding(horizontal = WeiboSpacing.large, vertical = WeiboSpacing.small),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = label, style = WeiboTypography.labelMedium, color = foreground, textAlign = TextAlign.Center)
    }
}

private val SkeletonAvatarSize = 36.dp

@Composable
fun WeiboLoadingSkeleton(
    modifier: Modifier = Modifier,
    label: String = "正在加载",
) {
    val colors = LocalWeiboColors.current
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = label
                    progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
                }.padding(horizontal = WeiboSpacing.listHorizontal, vertical = WeiboSpacing.listVertical),
        horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.avatarGap),
    ) {
        Spacer(
            Modifier
                .size(SkeletonAvatarSize)
                .background(colors.surfaceElevated, RoundedCornerShape(WeiboRadius.capsule)),
        )
        Column(
            modifier = Modifier.weight(1f).padding(top = WeiboSpacing.xSmall),
            verticalArrangement = Arrangement.spacedBy(WeiboSpacing.small),
        ) {
            SkeletonLine(fraction = 0.32f, color = colors.surfacePressed, height = 10.dp)
            SkeletonLine(fraction = 0.94f, color = colors.surfaceElevated)
            SkeletonLine(fraction = 0.64f, color = colors.surfaceElevated)
        }
    }
}

@Composable
private fun SkeletonLine(
    fraction: Float,
    color: Color,
    height: Dp = 8.dp,
) {
    Spacer(
        Modifier
            .fillMaxWidth(fraction)
            .height(height)
            .background(color, CircleShape),
    )
}

@Composable
fun WeiboEmptyState(
    message: String,
    modifier: Modifier = Modifier,
    action: @Composable () -> Unit = {},
) {
    WeiboStateMessage(message = message, modifier = modifier, action = action)
}

@Composable
fun WeiboErrorState(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    retryAllowed: Boolean = true,
    additionalActions: @Composable () -> Unit = {},
) {
    WeiboStateMessage(message = message, modifier = modifier) {
        if (retryAllowed) WeiboButton(label = "重试", onClick = onRetry, variant = WeiboButtonVariant.Tonal)
        additionalActions()
    }
}

@Composable
private fun WeiboStateMessage(
    message: String,
    modifier: Modifier = Modifier,
    action: @Composable () -> Unit = {},
) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = WeiboSpacing.large, vertical = WeiboSpacing.xLarge),
        verticalArrangement = Arrangement.spacedBy(WeiboSpacing.medium),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = message,
            modifier = Modifier.widthIn(max = 360.dp),
            color = LocalWeiboColors.current.textSecondary,
            textAlign = TextAlign.Center,
            style = WeiboTypography.bodySecondary,
        )
        action()
    }
}

@Composable
fun WeiboGapFillBanner(
    label: String,
    loading: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    val shape = RoundedCornerShape(WeiboRadius.capsule)
    val progress =
        if (loading) {
            Modifier.semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }
        } else {
            Modifier
        }
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(shape)
                .pressScaleClickable(onClick = onClick, enabled = !loading, role = Role.Button)
                .background(colors.accentSurface, shape)
                .then(progress)
                .padding(horizontal = WeiboSpacing.large, vertical = WeiboSpacing.small),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = if (loading) "正在补齐未读微博…" else label,
            style = WeiboTypography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = if (loading) colors.textSecondary else colors.accent,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
fun WeiboAdaptiveContainer(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.widthIn(max = WeiboSpacing.readingWidth).fillMaxWidth(), content = content)
    }
}

@Composable
internal fun WeiboDestructiveDialog(
    title: String,
    description: String,
    label: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    val haptics = rememberWeiboHaptics()
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        title = { Text(title, style = WeiboTypography.titleMedium) },
        text = { Text(description, style = WeiboTypography.bodySecondary) },
        dismissButton = {
            WeiboButton("取消", onDismiss, variant = WeiboButtonVariant.Ghost)
        },
        confirmButton = {
            WeiboButton(label, onClick = {
                haptics.perform(WeiboHapticType.DestructiveConfirm)
                onConfirm()
            }, variant = WeiboButtonVariant.Danger)
        },
        containerColor = colors.surface,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        shape = RoundedCornerShape(WeiboRadius.sheet),
    )
}

@Composable
internal fun WeiboDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LocalWeiboColors.current
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        containerColor = colors.glassSheet,
        shape = RoundedCornerShape(WeiboRadius.panel),
        shadowElevation = 10.dp,
        content = content,
    )
}
