package com.weiboreopen.app.design

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import kotlin.math.abs

private const val TEN_THOUSAND = 10_000L
private const val HUNDRED_MILLION = 100_000_000L
private const val TENTHS = 10

fun formatTactileCount(count: Long): String {
    if (count in (-TEN_THOUSAND + 1)..<TEN_THOUSAND) return count.toString()

    val roundUpToYi = HUNDRED_MILLION - TEN_THOUSAND / TENTHS / 2
    val useYi = count <= -roundUpToYi || count >= roundUpToYi
    val unit = if (useYi) HUNDRED_MILLION else TEN_THOUSAND
    val tenth = unit / TENTHS
    val tenths = abs(count / unit) * TENTHS + (abs(count % unit) + tenth / 2) / tenth
    val sign = if (count < 0) "-" else ""
    val fraction = tenths % TENTHS
    val whole = tenths / TENTHS
    val digits = if (fraction == 0L) whole.toString() else "$whole.$fraction"
    val suffix = if (useYi) "亿" else "万"
    return "$sign$digits$suffix"
}

@Composable
fun TactileCounter(
    count: Long,
    modifier: Modifier = Modifier,
    style: TextStyle = WeiboTypography.tabularCaption,
    color: Color = LocalWeiboColors.current.textSecondary,
    hideZero: Boolean = false,
) {
    val displayed = if (hideZero && count == 0L) "" else formatTactileCount(count)
    val tabularStyle = style.copy(fontFeatureSettings = WeiboTypography.tabularCaption.fontFeatureSettings)
    if (rememberReducedMotion()) {
        if (displayed.isNotEmpty()) CounterText(displayed, tabularStyle, color, hideZero, modifier)
    } else {
        AnimatedContent(
            targetState = count,
            modifier = modifier.clearAndSetSemantics { if (displayed.isNotEmpty()) text = AnnotatedString(displayed) },
            transitionSpec = { counterRoll() },
            contentAlignment = Alignment.CenterStart,
            contentKey = ::formatTactileCount,
            label = "Tactile counter",
        ) { value ->
            if (!hideZero || value != 0L) CounterText(formatTactileCount(value), tabularStyle, color, hideZero)
        }
    }
}

@Composable
private fun CounterText(
    displayed: String,
    style: TextStyle,
    color: Color,
    addSpacing: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(modifier) {
        if (addSpacing) Spacer(Modifier.width(4.dp))
        Text(text = displayed, color = color, style = style, maxLines = 1)
    }
}

private fun AnimatedContentTransitionScope<Long>.counterRoll(): ContentTransform {
    val direction =
        if (targetState > initialState) {
            AnimatedContentTransitionScope.SlideDirection.Up
        } else {
            AnimatedContentTransitionScope.SlideDirection.Down
        }
    val enter = slideIntoContainer(direction, Motion.Counter.spec())
    val exit = slideOutOfContainer(direction, Motion.Counter.spec())
    return (enter togetherWith exit).using(SizeTransform(clip = true) { _, _ -> Motion.Counter.spec() })
}

@Composable
fun Modifier.pressScaleClickable(
    onClick: () -> Unit,
    enabled: Boolean = true,
    role: Role? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    hapticFeedbackEnabled: Boolean = true,
): Modifier {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val reducedMotion = rememberReducedMotion()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled && !reducedMotion) Motion.PRESSED_SCALE else Motion.RESTING_SCALE,
        animationSpec = Motion.springOrSnap(Motion.Snappy, reducedMotion),
        label = "Press scale",
    )
    val click =
        if (onLongClick != null) {
            Modifier.combinedClickable(
                interactionSource = interactionSource,
                indication = ripple(),
                enabled = enabled,
                role = role,
                onClick = onClick,
                onLongClick = onLongClick,
                onLongClickLabel = onLongClickLabel,
                hapticFeedbackEnabled = hapticFeedbackEnabled,
            )
        } else {
            Modifier.clickable(
                interactionSource = interactionSource,
                indication = ripple(),
                enabled = enabled,
                role = role,
                onClick = onClick,
            )
        }
    return sizeIn(minWidth = WeiboSpacing.minTouchTarget, minHeight = WeiboSpacing.minTouchTarget)
        .then(click)
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
}
