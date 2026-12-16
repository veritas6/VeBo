package com.weiboreopen.app.media

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.Motion
import com.weiboreopen.app.design.rememberReducedMotion

private const val MIN_VISIBLE_THUMB_RADIUS = 0.5f
private val DisabledThumb = Color(0xFF929299)
private val InactiveTrack = Color(0x66FFFFFF)
private val TimeBubbleBackground = Color(0xD9141418)

/**
 * V2 tactile video seekbar:
 * - Idle: ultra-thin 2.dp track with zero visible thumb to avoid obstructing video frames.
 * - Dragging: track springs to 6.dp, 12.dp white thumb appears, and a floating time pill shows exact seek time.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoSeekBar(
    progress: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    enabled: Boolean,
    previewLabel: String? = null,
    compact: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val dragged by interaction.collectIsDraggedAsState()
    val reduced = rememberReducedMotion()
    val diameter by animateDpAsState(
        targetValue = if (dragged) 12.dp else 0.dp,
        animationSpec = Motion.springOrSnap(Motion.Snappy, reduced),
        label = "视频进度圆点",
    )
    val trackHeight by animateDpAsState(
        targetValue = if (dragged) 6.dp else 2.dp,
        animationSpec = Motion.springOrSnap(Motion.Snappy, reduced),
        label = "视频进度轨道",
    )
    val inset = if (compact) 16.dp else 0.dp
    val foreground = if (enabled) Color.White else DisabledThumb
    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        SeekPreviewBubble(visible = dragged && previewLabel != null, label = previewLabel.orEmpty())
        Slider(
            value = progress,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "播放进度" },
            interactionSource = interaction,
            thumb = {
                Canvas(Modifier.offset(y = inset).size(14.dp)) {
                    val r = diameter.toPx() / 2f
                    if (r > MIN_VISIBLE_THUMB_RADIUS) drawCircle(foreground, radius = r)
                }
            },
            track = { slider ->
                Canvas(Modifier.offset(y = inset).fillMaxWidth().height(trackHeight)) {
                    val leftToRight = layoutDirection == LayoutDirection.Ltr
                    val start = Offset(if (leftToRight) 0f else size.width, center.y)
                    val end = Offset(if (leftToRight) size.width else 0f, center.y)
                    val position = start + (end - start) * slider.value
                    drawLine(InactiveTrack, start, end, size.height, StrokeCap.Round)
                    if (slider.value > 0f) drawLine(foreground, start, position, size.height, StrokeCap.Round)
                }
            },
        )
    }
}

@Composable
private fun SeekPreviewBubble(
    visible: Boolean,
    label: String,
) {
    AnimatedVisibility(visible = visible, enter = fadeIn(Motion.FadeFast), exit = fadeOut(Motion.FadeFast)) {
        Box(
            Modifier
                .padding(bottom = 4.dp)
                .background(TimeBubbleBackground, CircleShape)
                .padding(horizontal = 10.dp, vertical = 3.dp),
        ) {
            Text(
                label,
                color = Color.White,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            )
        }
    }
}
