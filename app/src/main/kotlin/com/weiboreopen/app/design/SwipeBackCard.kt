package com.weiboreopen.app.design

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs

private const val CORNER_RAMP_MULTIPLIER = 3f
private const val DARK_SCRIM_FACTOR = 0.75f
private const val CORNER_CLIP_EPSILON = 0.5f
private const val SMOOTHSTEP_FACTOR = 3f

internal enum class SwipeBackOutcome {
    Pop,
    Restore,
}

internal data class SwipeBackGeometry(
    val foregroundTranslationX: Float,
    val foregroundCornerDp: Float,
    val foregroundShadowDp: Float,
    val underlayTranslationX: Float,
    val underlayScale: Float,
    val scrimAlpha: Float,
)

/**
 * Pure, testable math model for V2 unified parallax card swipe-back across all secondary screens.
 */
internal object SwipeBackMath {
    const val POP_PROGRESS_THRESHOLD = 0.30f
    const val POP_VELOCITY_DP_PER_SEC = 650f
    const val EDGE_ZONE_DP = 28f
    const val MAX_CORNER_DP = 20f
    const val MAX_SHADOW_DP = 16f
    const val UNDERLAY_PARALLAX_FRACTION = 0.12f
    const val UNDERLAY_MIN_SCALE = 0.975f
    const val UNDERLAY_PEAK_PROGRESS = 0.15f
    const val MAX_SCRIM_ALPHA = 0.18f
    const val HORIZONTAL_BIAS_RATIO = 1.25f

    fun canStartSwipe(
        startX: Float,
        edgeZonePx: Float,
        allowFullWidthSwipe: Boolean,
    ): Boolean = allowFullWidthSwipe || startX <= edgeZonePx

    fun shouldCaptureHorizontalDrag(
        dx: Float,
        dy: Float,
        touchSlopPx: Float,
        allowLeftSwipe: Boolean = false,
    ): Boolean {
        val horizontal = if (allowLeftSwipe) abs(dx) else dx
        return horizontal > touchSlopPx && horizontal > abs(dy) * HORIZONTAL_BIAS_RATIO
    }

    fun decideOutcome(
        progress: Float,
        velocityPxPerSec: Float,
        velocityThresholdPx: Float,
    ): SwipeBackOutcome {
        val clamped = progress.coerceIn(0f, 1f)
        return if (clamped >= POP_PROGRESS_THRESHOLD || velocityPxPerSec >= velocityThresholdPx) {
            SwipeBackOutcome.Pop
        } else {
            SwipeBackOutcome.Restore
        }
    }

    fun releaseVelocity(
        velocityX: Float,
        widthPx: Float,
        direction: Int,
    ): Float = velocityX * direction / widthPx.coerceAtLeast(1f)

    // Smoothstep on each side of the peak keeps both endpoints and the turn continuous on reversal.
    private fun underlayDepth(progress: Float): Float {
        val phase =
            if (progress < UNDERLAY_PEAK_PROGRESS) {
                progress / UNDERLAY_PEAK_PROGRESS
            } else {
                (1f - progress) / (1f - UNDERLAY_PEAK_PROGRESS)
            }
        return phase * phase * (SMOOTHSTEP_FACTOR - 2f * phase)
    }

    fun geometry(
        progress: Float,
        widthPx: Float,
        direction: Int = 1,
    ): SwipeBackGeometry {
        val dir = if (direction < 0) -1 else 1
        val p = progress.coerceIn(0f, 1f)
        val w = widthPx.coerceAtLeast(0f)
        val cornerRamp = (p * CORNER_RAMP_MULTIPLIER).coerceIn(0f, 1f)
        val depth = underlayDepth(p)
        return SwipeBackGeometry(
            foregroundTranslationX = dir * p * w,
            foregroundCornerDp = MAX_CORNER_DP * cornerRamp,
            foregroundShadowDp = MAX_SHADOW_DP * (1f - p) * cornerRamp,
            underlayTranslationX = -dir * UNDERLAY_PARALLAX_FRACTION * w * depth,
            underlayScale = 1f - (1f - UNDERLAY_MIN_SCALE) * depth,
            scrimAlpha = MAX_SCRIM_ALPHA * (1f - p),
        )
    }
}

private class SwipeBackController(
    val progress: Animatable<Float, AnimationVector1D>,
    private val scope: CoroutineScope,
    private val reduced: () -> Boolean,
    private val canDismiss: () -> Boolean,
    private val onBack: State<() -> Unit>,
) {
    var underlayActive by mutableStateOf(false)
        private set
    var dismissing = false
        private set
    var gestureProgress = 0f
        private set
    var direction by mutableIntStateOf(1)
        private set

    fun snap(
        fraction: Float,
        swipeDirection: Int = 1,
    ) {
        if (dismissing) return
        val clamped = fraction.coerceIn(0f, 1f)
        underlayActive = true
        gestureProgress = clamped
        direction = if (swipeDirection < 0) -1 else 1
        if (!reduced()) scope.launch { progress.snapTo(clamped) }
    }

    fun restore(initialVelocity: Float = 0f) {
        if (dismissing) return
        gestureProgress = 0f
        scope.launch {
            progress.animateTo(0f, Motion.springOrSnap(Motion.Expressive, reduced()), initialVelocity)
            underlayActive = false
        }
    }

    fun commitDismiss(initialVelocity: Float = 0f) {
        if (dismissing) return
        if (!canDismiss()) return restore()
        val completeExit = onBack.value
        underlayActive = true
        dismissing = true
        if (reduced()) {
            completeExit()
        } else {
            scope.launch {
                progress.animateTo(
                    targetValue = 1f,
                    animationSpec = Motion.Expressive.spec(),
                    initialVelocity = initialVelocity,
                )
                completeExit()
            }
        }
    }
}

// Only the immediately preceding, already composed page subscribes to the top card.
internal class SwipeUnderlay {
    var geometry by mutableStateOf<((Float) -> SwipeBackGeometry)?>(null)
}

internal val LocalSwipeUnderlay = compositionLocalOf<SwipeUnderlay?> { null }

internal fun Modifier.swipeUnderlay(underlay: SwipeUnderlay?): Modifier =
    if (underlay == null) {
        this
    } else {
        graphicsLayer {
            val frame = underlay.geometry?.invoke(size.width)
            translationX = frame?.underlayTranslationX ?: 0f
            scaleX = frame?.underlayScale ?: 1f
            scaleY = scaleX
        }
    }

internal data class SwipeBackOptions(
    val enabled: Boolean = true,
    val allowFullWidthSwipe: Boolean = true,
    val allowLeftSwipe: Boolean = false,
    val animateEnter: Boolean = true,
)

/**
 * Unified GPU-composited parallax card swipe-back host for secondary screens and subfloor cards.
 */
@Composable
internal fun ParallaxSwipeBackContainer(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    options: SwipeBackOptions = SwipeBackOptions(),
    canDismiss: () -> Boolean = { true },
    content: @Composable (exit: () -> Unit) -> Unit,
) {
    val reduced = rememberReducedMotion()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val latestOnBack = rememberUpdatedState(onBack)
    val latestCanDismiss by rememberUpdatedState(canDismiss)
    val latestReduced by rememberUpdatedState(reduced)
    val latestOptions by rememberUpdatedState(options)
    val controller =
        remember(scope) {
            SwipeBackController(
                progress = Animatable(if (reduced || !options.animateEnter) 0f else 1f),
                scope = scope,
                reduced = { latestReduced },
                canDismiss = { latestCanDismiss() },
                onBack = latestOnBack,
            )
        }
    val underlay = LocalSwipeUnderlay.current.takeUnless { reduced }
    BindSwipeUnderlay(underlay, controller)

    LaunchedEffect(reduced, options.animateEnter) {
        if (controller.dismissing) return@LaunchedEffect
        if (options.animateEnter && !reduced) {
            controller.progress.animateTo(0f, Motion.Expressive.spec())
        } else {
            controller.progress.snapTo(0f)
        }
    }

    SwipeBackPredictiveEffect(options.enabled, { latestOptions.allowLeftSwipe }, controller)

    val edgeZonePx = with(density) { SwipeBackMath.EDGE_ZONE_DP.dp.toPx() }
    val velocityThresholdPx = with(density) { SwipeBackMath.POP_VELOCITY_DP_PER_SEC.dp.toPx() }
    val gesture =
        Modifier.pointerInput(options.enabled, reduced, edgeZonePx, velocityThresholdPx) {
            if (!options.enabled) return@pointerInput
            awaitEachGesture {
                trackSwipeBackGesture(controller, edgeZonePx, velocityThresholdPx, latestOptions)
            }
        }
    SwipeBackCardLayer(
        controller,
        reduced,
        underlay != null,
        modifier.fillMaxSize().then(gesture),
    ) { content { controller.commitDismiss() } }
}

@Composable
private fun BindSwipeUnderlay(
    underlay: SwipeUnderlay?,
    controller: SwipeBackController,
) {
    DisposableEffect(underlay, controller) {
        val geometry: (Float) -> SwipeBackGeometry = { width ->
            val progress = if (controller.underlayActive) controller.progress.value else 0f
            SwipeBackMath.geometry(progress, width, controller.direction)
        }
        underlay?.geometry = geometry
        onDispose { if (underlay?.geometry === geometry) underlay.geometry = null }
    }
}

@Composable
private fun SwipeBackPredictiveEffect(
    enabled: Boolean,
    allowLeftSwipe: () -> Boolean,
    controller: SwipeBackController,
) {
    PredictiveBackHandler(enabled = enabled) { events ->
        try {
            events.collect { event ->
                val dir = if (allowLeftSwipe() && event.swipeEdge == BackEventCompat.EDGE_RIGHT) -1 else 1
                controller.snap(event.progress, dir)
            }
            controller.commitDismiss()
        } catch (cancelled: CancellationException) {
            controller.restore()
            throw cancelled
        }
    }
}

@Composable
private fun SwipeBackCardLayer(
    controller: SwipeBackController,
    reduced: Boolean,
    retained: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val scrimFactor = if (LocalWeiboColors.current.isDark) DARK_SCRIM_FACTOR else 1f
    Box(modifier) {
        if (retained) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = SwipeBackMath.geometry(controller.progress.value, size.width).scrimAlpha * scrimFactor
                    }.background(Color.Black),
            )
        }
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val direction = controller.direction
                    val progress = if (reduced) 0f else controller.progress.value
                    val geom = SwipeBackMath.geometry(progress, size.width, direction)
                    translationX = geom.foregroundTranslationX
                    shadowElevation = geom.foregroundShadowDp.dp.toPx()
                    clip = geom.foregroundCornerDp > CORNER_CLIP_EPSILON
                    if (clip) {
                        shape =
                            if (direction < 0) {
                                RoundedCornerShape(
                                    topEnd = geom.foregroundCornerDp.dp,
                                    bottomEnd = geom.foregroundCornerDp.dp,
                                )
                            } else {
                                RoundedCornerShape(
                                    topStart = geom.foregroundCornerDp.dp,
                                    bottomStart = geom.foregroundCornerDp.dp,
                                )
                            }
                    }
                },
        ) {
            content()
        }
    }
}

private class SwipeDragSession(
    private val down: PointerInputChange,
    private val widthPx: Float,
    private val slopPx: Float,
    private val controller: SwipeBackController,
    private val allowLeftSwipe: Boolean,
) {
    private val tracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
    private var captured = false
    private var released = false
    private var direction = 1

    fun step(change: PointerInputChange?): Boolean {
        // Compose also sends a consumed up when Android cancels the pointer stream.
        if (change == null || change.id != down.id || change.isConsumed) return false
        val dx = change.position.x - down.position.x
        val dy = change.position.y - down.position.y
        val rejected = !captured && isRejected(dx, dy)
        if (!captured && !rejected) {
            captured = SwipeBackMath.shouldCaptureHorizontalDrag(dx, dy, slopPx, allowLeftSwipe)
            if (captured) direction = if (dx < 0f && allowLeftSwipe) -1 else 1
        }
        return when {
            rejected -> false
            captured -> {
                tracker.addPosition(change.uptimeMillis, change.position)
                controller.snap(dx * direction / widthPx.coerceAtLeast(1f), direction)
                released = !change.pressed
                change.consume()
                change.pressed
            }
            else -> change.pressed
        }
    }

    fun finish(velocityThresholdPx: Float) {
        if (!captured) return
        if (!released) return controller.restore()
        val velocityX = tracker.calculateVelocity().x
        val outcome =
            SwipeBackMath.decideOutcome(controller.gestureProgress, velocityX * direction, velocityThresholdPx)
        val velocity = SwipeBackMath.releaseVelocity(velocityX, widthPx, direction)
        when (outcome) {
            SwipeBackOutcome.Pop -> controller.commitDismiss(velocity)
            SwipeBackOutcome.Restore -> controller.restore(velocity)
        }
    }

    private fun isRejected(
        dx: Float,
        dy: Float,
    ): Boolean =
        !SwipeBackMath.shouldCaptureHorizontalDrag(dx, dy, slopPx, allowLeftSwipe) &&
            (abs(dy) > slopPx || (!allowLeftSwipe && dx < -slopPx))
}

private suspend fun AwaitPointerEventScope.trackSwipeBackGesture(
    controller: SwipeBackController,
    edgeZonePx: Float,
    velocityThresholdPx: Float,
    options: SwipeBackOptions,
) {
    val down = awaitFirstDown(requireUnconsumed = false)
    if (controller.dismissing ||
        !SwipeBackMath.canStartSwipe(down.position.x, edgeZonePx, options.allowFullWidthSwipe)
    ) {
        return
    }
    val widthPx = size.width.toFloat()
    val session = SwipeDragSession(down, widthPx, viewConfiguration.touchSlop, controller, options.allowLeftSwipe)
    try {
        var tracking = true
        while (tracking) {
            tracking = session.step(awaitPointerEvent().changes.singleOrNull())
        }
    } finally {
        session.finish(velocityThresholdPx)
    }
}
