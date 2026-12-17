package com.weiboreopen.app.media

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboSheetDragHandle
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.rememberReducedMotion
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIcon

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MediaOptionsSheet(
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    val colors = LocalWeiboColors.current
    val shape = RoundedCornerShape(28.dp)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color.Transparent,
        contentColor = colors.textPrimary,
        dragHandle = null,
    ) {
        Column(
            Modifier
                .padding(10.dp)
                .fillMaxWidth()
                .clip(shape)
                .background(colors.glassSheet)
                .background(Brush.verticalGradient(listOf(colors.glassSheenTop, Color.Transparent)))
                .border(0.75.dp, colors.glassBorder, shape)
                .testTag("media-options")
                .verticalScroll(rememberScrollState())
                .padding(bottom = 12.dp),
        ) {
            WeiboSheetDragHandle()
            content()
        }
    }
}

@Composable
internal fun MediaOption(
    glyph: SocialGlyph,
    label: String,
    enabled: Boolean = true,
    detail: String? = null,
    isSelected: Boolean? = null,
    onClick: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    val tint = if (isSelected == true) colors.accent else colors.textPrimary.copy(alpha = if (enabled) 1f else 0.4f)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .then(
                if (isSelected == null) Modifier else qualitySelection(isSelected),
            ).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SocialIcon(glyph, tint)
        Text(label, Modifier.weight(1f), color = tint, style = WeiboTypography.titleMedium)
        if (detail != null) {
            Text(detail, color = tint, style = WeiboTypography.actionLabel)
            SocialIcon(SocialGlyph.ChevronRight, colors.textSecondary)
        }
    }
}

@Composable
private fun qualitySelection(active: Boolean): Modifier {
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(active) {
        if (active) requester.bringIntoView()
    }
    return Modifier.testTag("videoQuality").semantics { selected = active }.bringIntoViewRequester(requester)
}

private const val INACTIVE_SCALE = 0.88f

@Composable
internal fun MediaSpeedSelector(
    speeds: List<Float>,
    current: Float,
    onSelect: (Float) -> Unit,
) {
    val colors = LocalWeiboColors.current
    val reduced = rememberReducedMotion()
    Row(
        Modifier
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .fillMaxWidth()
            .background(colors.textPrimary.copy(alpha = 0.07f), CircleShape)
            .selectableGroup(),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        speeds.forEach { speed ->
            val active = speed == current
            val source = remember { MutableInteractionSource() }
            val pressed by source.collectIsPressedAsState()
            val scale by animateFloatAsState(
                if (reduced || (active && !pressed)) 1f else INACTIVE_SCALE,
                label = "倍速选中反馈",
            )
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .selectable(active, source, null, role = Role.RadioButton) { onSelect(speed) },
                contentAlignment = Alignment.Center,
            ) {
                if (active) {
                    Box(
                        Modifier
                            .matchParentSize()
                            .padding(horizontal = 1.dp, vertical = 6.dp)
                            .scale(scale)
                            .background(colors.textPrimary, CircleShape),
                    )
                }
                Text(
                    "${speed.toString().removeSuffix(".0")}×",
                    color = if (active) colors.surfaceElevated else colors.textPrimary,
                    style = WeiboTypography.tabularLabel.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                )
            }
        }
    }
}
