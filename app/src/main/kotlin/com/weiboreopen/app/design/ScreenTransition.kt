package com.weiboreopen.app.design

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private const val GESTURE_LIMIT = 0.5f
private const val SCALE_CHANGE = 0.08f
private val CornerRadius = 24.dp

@Composable
internal fun rememberScreenTransition(
    backEnabled: Boolean = true,
    onClose: () -> Unit,
): ScreenTransition {
    val scope = rememberCoroutineScope()
    val reduced = rememberUpdatedState(rememberReducedMotion())
    val latestClose by rememberUpdatedState(onClose)
    val transition = remember(scope) { ScreenTransition(scope, reduced) { latestClose() } }
    LaunchedEffect(transition) { transition.enter() }
    PredictiveBackHandler(enabled = backEnabled) { events ->
        try {
            events.collect { transition.follow(it.progress) }
            transition.close()
        } catch (cancelled: CancellationException) {
            transition.restore()
            throw cancelled
        }
    }
    return transition
}

@Stable
internal class ScreenTransition(
    private val scope: CoroutineScope,
    private val reduced: State<Boolean>,
    private val onClose: () -> Unit,
) {
    private val progress = Animatable(if (reduced.value) 0f else 1f)
    private var closing = false

    val visibility: Float get() = 1f - progress.value.coerceIn(0f, 1f)

    fun transform(
        modifier: Modifier,
        shared: () -> Boolean = { false },
    ): Modifier =
        modifier.graphicsLayer {
            // Read progress even while shared so a disposed destination falls back on the next back frame.
            val fraction = progress.value.coerceIn(0f, 1f)
            val amount = if (reduced.value || shared()) 0f else fraction
            val scale = 1f - amount * SCALE_CHANGE
            scaleX = scale
            scaleY = scale
            alpha = ((1f - amount) / (1f - GESTURE_LIMIT)).coerceAtMost(1f)
            clip = amount > 0f
            if (clip) shape = RoundedCornerShape(CornerRadius * amount)
        }

    suspend fun enter() {
        if (!closing) progress.animateTo(0f, Motion.springOrSnap(Motion.Expressive, reduced.value))
    }

    suspend fun follow(fraction: Float) {
        if (!closing && !reduced.value) progress.snapTo(fraction.coerceIn(0f, 1f) * GESTURE_LIMIT)
    }

    fun restore() {
        if (!closing) scope.launch { enter() }
    }

    fun close() = closeWithVelocity(0f)

    fun closeWithVelocity(initialVelocity: Float) {
        if (closing) return
        closing = true
        if (reduced.value) {
            onClose()
        } else {
            scope.launch {
                progress.animateTo(1f, Motion.Expressive.spec(), initialVelocity = initialVelocity)
                onClose()
            }
        }
    }
}
