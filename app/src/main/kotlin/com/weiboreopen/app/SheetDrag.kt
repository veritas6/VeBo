package com.weiboreopen.app

import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import com.weiboreopen.app.design.Motion
import com.weiboreopen.app.design.rememberReducedMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val DISMISS_DP = 96f
private const val FLING_DP = 720f
private const val MIN_FLING_DP = 18f

internal class SheetDrag(
    private val onRelease: SheetDrag.(Float) -> Unit = {},
) {
    var offset by mutableFloatStateOf(0f)
        private set
    var height by mutableFloatStateOf(0f)
        private set
    val scrimFraction get() = if (height > 0f) (1f - offset / height).coerceIn(0f, 1f) else 0f
    private var recovery: Job? = null
    private var releaseVelocity = 0f
    private var closing = false
    var userDragging = false
        private set

    fun release(velocity: Float) {
        if (!userDragging) return
        userDragging = false
        onRelease(velocity)
    }

    fun pull(
        delta: Float,
        index: Int,
        scrollOffset: Int,
    ): Float {
        val atTop = index == 0 && scrollOffset == 0
        val start = offset
        val end = (start + delta).coerceAtLeast(0f)
        val canPull = atTop || userDragging
        if (closing || !canPull || end == start) return 0f
        recovery?.cancel()
        offset = end
        userDragging = offset > 0f
        return offset - start
    }

    fun shouldDismiss(
        velocity: Float,
        density: Float,
    ): Boolean =
        velocity > -FLING_DP * density &&
            (offset >= DISMISS_DP * density || (offset >= MIN_FLING_DP * density && velocity >= FLING_DP * density))

    fun measure(
        heightPx: Float,
        reduced: Boolean,
    ) {
        if (height == 0f && !reduced) offset = heightPx
        height = heightPx
    }

    fun dismiss(
        velocity: Float,
        onDismiss: () -> Unit,
    ) {
        releaseVelocity = velocity
        onDismiss()
    }

    fun setVisible(
        scope: CoroutineScope,
        visible: Boolean,
        reduced: Boolean,
        onHidden: () -> Unit,
    ) {
        closing = !visible
        userDragging = false
        val velocity = if (visible) 0f else releaseVelocity
        releaseVelocity = 0f
        settle(scope, velocity, reduced) { if (!visible) onHidden() }
    }

    fun settle(
        scope: CoroutineScope,
        velocity: Float,
        reduced: Boolean,
        onFinished: () -> Unit = {},
    ) {
        recovery?.cancel()
        val target = if (closing) height else 0f
        if (reduced || offset == target) {
            offset = target
            onFinished()
        } else {
            recovery =
                scope.launch {
                    animate(offset, target, velocity, Motion.Standard.spec()) { value, _ ->
                        offset = value.coerceAtLeast(0f)
                    }
                    onFinished()
                }
        }
    }
}

@Composable
internal fun rememberSheetDrag(onDismiss: () -> Unit): SheetDrag {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    val reduced = rememberReducedMotion()
    val latestDismiss by rememberUpdatedState(onDismiss)
    return remember(scope, density, reduced) {
        SheetDrag { velocity ->
            if (shouldDismiss(velocity, density)) dismiss(velocity, latestDismiss) else settle(scope, velocity, reduced)
        }
    }
}

/** The panel and scrim share one measured travel, including entry, direct manipulation and exit. */
@Composable
internal fun DraggableSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (SheetDrag) -> Unit,
) {
    var retained by remember { mutableStateOf(false) }
    if (!visible && !retained) return
    val scope = rememberCoroutineScope()
    val reduced = rememberReducedMotion()
    val drag = rememberSheetDrag(onDismiss)
    val measured = drag.height > 0f
    LaunchedEffect(visible, drag, measured) {
        if (measured) {
            retained = true
            drag.setVisible(scope, visible, reduced) { retained = false }
        }
    }
    Box(modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = drag.scrimFraction }
                .background(Color.Black.copy(alpha = 0.42f))
                .clickable(onClick = onDismiss),
        )
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .onSizeChanged { drag.measure(it.height.toFloat(), reduced) }
                .graphicsLayer { translationY = drag.offset },
        ) { content(drag) }
    }
}

@Composable
internal fun Modifier.sheetHeader(drag: SheetDrag) =
    draggable(
        state = rememberDraggableState { drag.pull(it, 0, 0) },
        orientation = Orientation.Vertical,
        onDragStopped = { drag.release(it) },
    )

@Composable
internal fun Modifier.sheetList(
    drag: SheetDrag,
    list: LazyListState,
): Modifier =
    nestedScroll(
        remember(drag, list) {
            object : NestedScrollConnection {
                override fun onPreScroll(
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset =
                    if (source == NestedScrollSource.UserInput) {
                        Offset(
                            0f,
                            drag.pull(available.y, list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset),
                        )
                    } else {
                        Offset.Zero
                    }

                override fun onPostScroll(
                    consumed: Offset,
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset = if (available.y > 0f) onPreScroll(available, source) else Offset.Zero

                override suspend fun onPreFling(available: Velocity): Velocity {
                    if (!drag.userDragging) return Velocity.Zero
                    drag.release(available.y)
                    return Velocity(0f, available.y)
                }
            }
        },
    )
