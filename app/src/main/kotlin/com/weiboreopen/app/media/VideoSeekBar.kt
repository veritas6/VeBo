package com.weiboreopen.app.media

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.Motion
import com.weiboreopen.app.design.rememberReducedMotion

private const val PRESS_MS = 120
private const val RELEASE_MS = 180
private val ThumbSize = 20.dp
private val DisabledThumb = Color(0xFF929299)
private val InactiveTrack = Color(0x66FFFFFF)
private val TimeBubbleBackground = Color(0xD9141418)

/** The thumb and track share the same inset inside the enlarged drag target. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoSeekBar(
    progress: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: (Boolean) -> Unit,
    enabled: Boolean,
    previewLabel: String? = null,
    compact: Boolean = false,
) {
    var dragged by remember { mutableStateOf(false) }
    val reduced = rememberReducedMotion()
    val animation = if (reduced) snap<Dp>() else tween<Dp>(if (dragged) PRESS_MS else RELEASE_MS)
    val diameter by animateDpAsState(
        targetValue = if (dragged) ThumbSize else 8.dp,
        animationSpec = animation,
        label = "视频进度圆点",
    )
    val trackHeight by animateDpAsState(
        targetValue = if (dragged) 8.dp else 4.dp,
        animationSpec = animation,
        label = "视频进度轨道",
    )
    val inset = if (compact) 20.dp else 0.dp
    val foreground = if (enabled) Color.White else DisabledThumb
    val height = if (compact) 88.dp else 72.dp
    Box(Modifier.fillMaxWidth().height(height), contentAlignment = Alignment.BottomCenter) {
        Box(Modifier.offset(y = -height)) {
            SeekPreviewBubble(visible = dragged && previewLabel != null, label = previewLabel.orEmpty())
        }
        Box(Modifier.matchParentSize().semantics(mergeDescendants = true) { contentDescription = "播放进度" }) {
            Slider(
                value = progress,
                onValueChange = onValueChange,
                onValueChangeFinished = { onValueChangeFinished(true) },
                enabled = enabled,
                modifier = Modifier.matchParentSize(),
                thumb = {
                    Canvas(Modifier.offset(y = inset).size(ThumbSize)) {
                        val r = diameter.toPx() / 2f
                        drawCircle(foreground, radius = r)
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
            if (enabled) {
                SeekTouchLayer(
                    onValueChange,
                    onValueChangeFinished,
                    modifier = Modifier.matchParentSize(),
                ) { dragged = it }
            }
        }
    }
}

/** Lock the first pointer through release. Slider retains keyboard and accessibility. */
@Composable
private fun SeekTouchLayer(
    onPreview: (Float) -> Unit,
    onFinish: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onActive: (Boolean) -> Unit,
) {
    val preview by rememberUpdatedState(onPreview)
    val finish by rememberUpdatedState(onFinish)
    val direction = LocalLayoutDirection.current
    Box(
        modifier.systemGestureExclusion().pointerInput(direction) {
            val edge = ThumbSize.toPx() / 2f
            awaitEachGesture {
                val down = awaitFirstDown()
                val span = (size.width - edge * 2f).coerceAtLeast(1f)

                fun update(x: Float) {
                    val value = ((x - edge) / span).coerceIn(0f, 1f)
                    preview(if (direction == LayoutDirection.Rtl) 1f - value else value)
                }
                down.consume()
                onActive(true)
                var released = false
                try {
                    update(down.position.x)
                    while (!released) {
                        val change = awaitPointerEvent().changes.find { it.id == down.id && !it.isConsumed } ?: break
                        released = change.changedToUp()
                        update(change.position.x)
                        change.consume()
                    }
                } finally {
                    onActive(false)
                    finish(released)
                }
            }
        },
    )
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
