package com.weiboreopen.app.media

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import com.weiboreopen.app.design.rememberReducedMotion

private const val RESIZE_MS = 390
private const val FADE_MS = 270
private const val SLIDE_DIVISOR = 10

@Composable
internal fun QualityTransition(
    selecting: Boolean,
    onBack: () -> Unit,
    content: @Composable (Boolean) -> Unit,
) {
    BackHandler(enabled = selecting, onBack = onBack)
    if (rememberReducedMotion()) {
        content(selecting)
        return
    }
    val motion = updateTransition(selecting, label = "清晰度面板")
    val shield =
        if (motion.currentState != motion.targetState) {
            Modifier.pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }
        } else {
            Modifier
        }
    motion.AnimatedContent(
        modifier = shield,
        contentAlignment = Alignment.BottomCenter,
        transitionSpec = {
            val direction = if (targetState) 1 else -1
            val enter =
                fadeIn(tween(FADE_MS)) +
                    slideInHorizontally(tween(RESIZE_MS)) { direction * it / SLIDE_DIVISOR }
            val exit =
                fadeOut(tween(FADE_MS)) +
                    slideOutHorizontally(tween(RESIZE_MS)) { -direction * it / SLIDE_DIVISOR }
            (enter togetherWith exit).using(SizeTransform { _, _ -> tween(RESIZE_MS) })
        },
    ) { content(it) }
}
