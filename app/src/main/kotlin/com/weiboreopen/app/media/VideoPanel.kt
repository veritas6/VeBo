package com.weiboreopen.app.media

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboPalette
import com.weiboreopen.app.design.WeiboSheetDragHandle
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.colors
import com.weiboreopen.app.design.rememberReducedMotion
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIconButton

internal enum class VideoPanel { Options, Clips, Quality }

private const val RISE_MS = 620
private const val LOWER_MS = 320
private const val FADE_MS = 180
private const val OVERSHOOT = 0.49f
private val PanelWidth = 308.dp
private val Margin = 10.dp

@Composable
internal fun Modifier.videoPanelInset(
    panel: VideoPanel?,
    pip: Boolean,
): Modifier {
    val open = panel != null && !pip
    val wide = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val target = if (wide && open) PanelWidth + Margin + Margin else 0.dp
    val width by animateDpAsState(target, tween(if (open) RISE_MS else LOWER_MS), label = "画面避让")
    return padding(end = if (rememberReducedMotion() || !wide || pip) target else width)
}

@Composable
internal fun VideoPanelHost(
    panel: VideoPanel?,
    count: Int,
    dismiss: () -> Unit,
    content: @Composable (VideoPanel, (Boolean) -> Unit) -> Unit,
) {
    var quality by remember(panel) { mutableStateOf(false) }
    val back = { if (quality) quality = false else dismiss() }
    BackHandler(panel != null, back)
    val reduced = rememberReducedMotion()
    val wide = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val active = if (quality) VideoPanel.Quality else panel
    MediaChrome(active != null) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.24f))
                .clickable(remember { MutableInteractionSource() }, null, onClickLabel = "关闭", onClick = back),
        )
    }
    AnimatedContent(
        targetState = active,
        label = "视频菜单",
        transitionSpec = {
            val lowering = targetState == null || initialState == VideoPanel.Quality
            val enter =
                if (lowering) {
                    fadeIn(tween(LOWER_MS))
                } else {
                    slideInVertically(tween(RISE_MS, easing = ::rise)) { it }
                }
            val exit = if (lowering) slideOutVertically(tween(LOWER_MS)) { it } else fadeOut(tween(FADE_MS))
            if (reduced) {
                EnterTransition.None togetherWith ExitTransition.None
            } else {
                (enter togetherWith exit).apply { targetContentZIndex = if (lowering) -1f else 1f }.using(null)
            }
        },
    ) { page ->
        if (page != null) {
            val shield = if (page != active) Modifier.blockTouches() else Modifier
            CompositionLocalProvider(LocalWeiboColors provides WeiboPalette.Blue.colors(dark = true)) {
                Box(
                    shield.fillMaxSize().safeDrawingPadding().padding(Margin),
                    contentAlignment = Alignment.BottomEnd,
                ) {
                    val size = if (wide) Modifier.width(PanelWidth).fillMaxHeight() else Modifier.fillMaxWidth()
                    Column(size.videoGlass().testTag("media-options")) {
                        VideoPanelHeader(page, count, wide, back, dismiss)
                        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
                            content(page) { quality = it }
                        }
                    }
                }
            }
        }
    }
}

private fun rise(fraction: Float): Float {
    val t = fraction - 1f
    return 1f + t * t * ((1f + OVERSHOOT) * t + OVERSHOOT)
}

private fun Modifier.blockTouches(): Modifier =
    pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }

@Composable
private fun Modifier.videoGlass(): Modifier {
    val colors = LocalWeiboColors.current
    val shape = RoundedCornerShape(28.dp)
    return clip(shape)
        .background(colors.glassSheet.copy(alpha = 0.83f))
        .background(Brush.verticalGradient(listOf(colors.glassSheenTop, Color.Transparent)))
        .border(0.75.dp, colors.glassBorder, shape)
        .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
}

@Composable
private fun VideoPanelHeader(
    page: VideoPanel,
    count: Int,
    wide: Boolean,
    back: () -> Unit,
    dismiss: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    var distance by remember { mutableFloatStateOf(0f) }
    val threshold = with(LocalDensity.current) { 40.dp.toPx() }
    Column(
        Modifier.draggable(
            rememberDraggableState { distance += it },
            if (wide) Orientation.Horizontal else Orientation.Vertical,
            onDragStarted = { distance = 0f },
            onDragStopped = { if (distance > threshold) back() },
        ),
    ) {
        if (!wide) WeiboSheetDragHandle()
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (page == VideoPanel.Quality) {
                SocialIconButton(
                    SocialGlyph.Back,
                    back,
                    Modifier.size(48.dp),
                    label = "返回播放设置",
                    tint = colors.textPrimary,
                )
            }
            val title =
                when (page) {
                    VideoPanel.Options -> "播放设置"
                    VideoPanel.Clips -> "本条微博 · $count 段"
                    VideoPanel.Quality -> "清晰度"
                }
            Text(
                title,
                Modifier.weight(1f).padding(start = 12.dp),
                color = colors.textPrimary,
                style = WeiboTypography.titleMedium,
            )
            SocialIconButton(
                SocialGlyph.Close,
                dismiss,
                Modifier.size(48.dp),
                label = "关闭菜单",
                tint = colors.textPrimary,
            )
        }
    }
}
