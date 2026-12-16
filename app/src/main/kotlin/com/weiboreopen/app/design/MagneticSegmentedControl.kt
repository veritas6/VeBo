package com.weiboreopen.app.design

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

internal val LocalTabPosition = compositionLocalOf<(() -> Float)?> { null }
internal val LocalDockPosition = compositionLocalOf<(() -> Float)?> { null }

private val SegmentedTrackLight = Color(0xFFEFF3F6)
private const val SEGMENT_SHADOW_ALPHA = 0.06f
private const val SEGMENT_BORDER_LIGHT_ALPHA = 0.06f
private const val SEGMENT_BORDER_DARK_ALPHA = 0.09f
private const val DOCK_PILL_LIGHT_ALPHA = 0.14f
private const val DOCK_PILL_DARK_ALPHA = 0.22f

/** Set [scrollable] for intrinsic widths. A null [onSelect] disables both input and haptics. */
@Composable
fun MagneticSegmentedControl(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: ((Int) -> Unit)?,
    modifier: Modifier = Modifier,
    scrollable: Boolean = false,
    dockContent: (@Composable (Int, Boolean) -> Unit)? = null,
) {
    if (labels.isEmpty()) return

    val floatingDock = dockContent != null
    val reducedMotion = rememberReducedMotion()
    val haptics = rememberWeiboHaptics()
    val scroll = rememberScrollState()
    val widths = remember(labels) { mutableStateMapOf<Int, Int>() }
    val selectedWidth = widths[selectedIndex]?.takeIf { widths.size == labels.size } ?: 0
    val selectedStart = labels.indices.take(selectedIndex.coerceAtLeast(0)).sumOf { widths[it] ?: 0 }
    val scrolling = if (scrollable) Modifier.horizontalScroll(scroll) else Modifier.fillMaxWidth()
    val viewport = scroll.viewportSize
    val inset = with(LocalDensity.current) { WeiboSpacing.xSmall.roundToPx() }
    if (scrollable) {
        LaunchedEffect(selectedStart, selectedWidth, viewport, reducedMotion) {
            scrollSegmentIntoView(scroll, selectedStart, selectedWidth, viewport, inset, reducedMotion)
        }
    }

    val indicator =
        if (selectedWidth > 0) {
            Modifier.segmentIndicator(selectedStart, selectedWidth, reducedMotion, floatingDock, labels.size)
        } else {
            Modifier
        }
    Row(
        modifier =
            modifier
                .segmentedTrack(floatingDock)
                .then(scrolling)
                .selectableGroup()
                .padding(if (floatingDock) WeiboSpacing.xSmall else 3.dp)
                .then(indicator),
    ) {
        key(labels) {
            labels.forEachIndexed { index, label ->
                val space = if (scrollable) Modifier else Modifier.weight(1f)
                MagneticSegment(
                    label = label,
                    selected = index == selectedIndex,
                    enabled = onSelect != null,
                    content = dockContent?.let { content -> @Composable { content(index, index == selectedIndex) } },
                    onSelect = {
                        if (index != selectedIndex) haptics.perform(WeiboHapticType.SegmentSnap)
                        onSelect?.invoke(index)
                    },
                    modifier = space.onSizeChanged { widths[index] = it.width },
                )
            }
        }
    }
}

@Composable
private fun Modifier.segmentedTrack(floatingDock: Boolean): Modifier {
    val colors = LocalWeiboColors.current
    val capsule = RoundedCornerShape(WeiboRadius.capsule)
    if (floatingDock) return clip(capsule)
    val trackColor = if (colors.isDark) colors.surfaceElevated else SegmentedTrackLight
    val borderColor =
        if (colors.isDark) {
            Color.White.copy(alpha = SEGMENT_BORDER_DARK_ALPHA)
        } else {
            Color.Black.copy(alpha = SEGMENT_BORDER_LIGHT_ALPHA)
        }
    return clip(capsule).background(trackColor).border(0.5.dp, borderColor, capsule)
}

@Composable
private fun MagneticSegment(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    content: (@Composable () -> Unit)? = null,
) {
    val colors = LocalWeiboColors.current
    val floatingDock = content != null
    val minHeight = if (floatingDock) WeiboSpacing.minTouchTarget else 36.dp
    Box(
        modifier =
            modifier
                .sizeIn(minWidth = WeiboSpacing.minTouchTarget, minHeight = minHeight)
                .clip(RoundedCornerShape(WeiboRadius.capsule))
                .selectable(selected = selected, enabled = enabled, role = Role.Tab) {
                    if (enabled && (!selected || floatingDock)) onSelect()
                }.padding(
                    horizontal = if (content == null) 8.dp else 2.dp,
                    vertical = if (floatingDock) WeiboSpacing.xSmall else 6.dp,
                ),
        contentAlignment = Alignment.Center,
    ) {
        if (content != null) {
            content()
        } else {
            Text(
                text = label,
                style =
                    WeiboTypography.labelMedium.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                color = if (selected) colors.textPrimary else colors.textSecondary,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun Modifier.segmentIndicator(
    start: Int,
    width: Int,
    reducedMotion: Boolean,
    floatingDock: Boolean,
    count: Int,
): Modifier {
    val position = if (floatingDock) LocalDockPosition.current else LocalTabPosition.current
    val spec = Motion.springOrSnap<Float>(Motion.Snappy, reducedMotion)
    val animatedStart by animateFloatAsState(start.toFloat(), spec, label = "Segment start")
    val animatedWidth by animateFloatAsState(width.toFloat(), spec, label = "Segment width")
    val colors = LocalWeiboColors.current
    val pillColor =
        when {
            floatingDock ->
                colors.accent.copy(alpha = if (colors.isDark) DOCK_PILL_DARK_ALPHA else DOCK_PILL_LIGHT_ALPHA)
            colors.isDark -> colors.surfacePressed
            else -> colors.surface
        }
    return drawBehind {
        // The floating dock has equal-weight slots. Read the pager only in draw, without an extra spring.
        val filledWidth = if (position == null) animatedWidth.coerceAtLeast(0f) else size.width / count
        val offset = position?.let { it().coerceIn(0f, count - 1f) * filledWidth } ?: animatedStart
        val left = if (layoutDirection == LayoutDirection.Ltr) offset else size.width - offset - filledWidth
        val inset = if (floatingDock) 2.dp.toPx() else 1.dp.toPx()
        val pillWidth = (filledWidth - 2 * inset).coerceAtLeast(0f)
        val pillHeight = (size.height - 2 * inset).coerceAtLeast(0f)
        val corner = CornerRadius((size.height / 2 - inset).coerceAtLeast(0f))
        if (!floatingDock && !colors.isDark) {
            drawRoundRect(
                color = Color.Black.copy(alpha = SEGMENT_SHADOW_ALPHA),
                topLeft = Offset(left + inset, inset + 1.dp.toPx()),
                size = Size(pillWidth, pillHeight),
                cornerRadius = corner,
            )
        }
        drawRoundRect(
            color = pillColor,
            topLeft = Offset(left + inset, inset),
            size = Size(pillWidth, pillHeight),
            cornerRadius = corner,
        )
    }
}

private suspend fun scrollSegmentIntoView(
    scroll: androidx.compose.foundation.ScrollState,
    selectedStart: Int,
    selectedWidth: Int,
    viewport: Int,
    inset: Int,
    reducedMotion: Boolean,
) {
    if (selectedWidth == 0 || viewport == 0) return
    val destination = (selectedStart + inset + (selectedWidth - viewport) / 2).coerceIn(0, scroll.maxValue)
    if (destination != scroll.value) {
        scroll.animateScrollTo(destination, Motion.springOrSnap(Motion.Snappy, reducedMotion))
    }
}
